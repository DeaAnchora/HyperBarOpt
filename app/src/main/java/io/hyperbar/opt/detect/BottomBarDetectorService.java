package io.hyperbar.opt.detect;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public final class BottomBarDetectorService extends AccessibilityService {
    private static final int LIMIT = 400;
    private static final long INSPECTION_TIMEOUT_MS = 1500;
    private static final String[] KNOWN = {"bottomnavigation", "tablayout", "tabwidget", "navigationbarview", "bottomtab", "bottombar", "radiogroup"};
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile BottomBarDetectorService activeInstance;
    private String activityPkg = "", activityClass = "";
    private int activityWindowId = -1;

    public record Inspection(boolean connected, String activePkg, String activityClass, int windowId,
                             boolean hasBottomTabBar, boolean dialogWindow, int visibleNodeCount,
                             int clickableNodeCount, String gateReason, String detail, boolean landscape) {
        private static Inspection empty(boolean connected, String detail) {
            return new Inspection(connected, "", "", -1, false, false, 0, 0, "", detail, false);
        }
    }
    private record Node(AccessibilityNodeInfo view, boolean parentClickable) {}
    private record Result(boolean hasBottomTabBar, boolean dialogWindow, int visibleNodeCount,
                          int clickableNodeCount, String gateReason, String detail) {}

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        activeInstance = this;
    }
    private void disconnect() { if (activeInstance == this) activeInstance = null; }
    @Override public boolean onUnbind(Intent intent) { disconnect(); return super.onUnbind(intent); }
    @Override public void onDestroy() { disconnect(); super.onDestroy(); }
    @Override public void onInterrupt() { }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        // Events never traverse the tree or save a result.
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || event.getPackageName() == null) return;
        String pkg = event.getPackageName().toString();
        String name = event.getClassName() == null ? "" : event.getClassName().toString();
        int windowId = event.getWindowId();
        if (!name.isEmpty() && !name.startsWith("android.widget.") && !name.startsWith("android.view.")) {
            activityPkg = pkg;
            activityClass = name;
            activityWindowId = windowId;
        } else if (!pkg.equals(activityPkg) || windowId != activityWindowId) {
            activityPkg = pkg;
            activityClass = "";
            activityWindowId = windowId;
        }
    }
    public static boolean isConnected() { return activeInstance != null; }
    public static void requestDisableSelf() {
        BottomBarDetectorService instance = activeInstance;
        if (instance == null) return;
        onMain(() -> {
            if (activeInstance == instance) {
                try { instance.disableSelf(); }
                catch (RuntimeException e) { Log.w("HyperBarOpt", "无法主动关闭无障碍检测服务", e); }
            }
        }, INSPECTION_TIMEOUT_MS);
    }
    public static Inspection inspectActiveWindow(String expectedPkg) {
        return inspectActiveWindow(expectedPkg, INSPECTION_TIMEOUT_MS);
    }
    public static Inspection inspectActiveWindow(String expectedPkg, long budgetMs) {
        BottomBarDetectorService instance = activeInstance;
        if (instance == null) return Inspection.empty(false, "检测服务未连接");
        AtomicReference<Inspection> result = new AtomicReference<>();
        boolean finished = onMain(() -> result.set(activeInstance == instance
                ? instance.inspect(expectedPkg) : Inspection.empty(false, "检测服务未连接")),
                Math.min(budgetMs, INSPECTION_TIMEOUT_MS));
        return finished && result.get() != null ? result.get()
                : Inspection.empty(isConnected(), "检测窗口超时");
    }
    private static boolean onMain(Runnable action, long timeoutMs) {
        if (timeoutMs <= 0) return false;
        if (Looper.myLooper() == Looper.getMainLooper()) { action.run(); return true; }
        CountDownLatch latch = new CountDownLatch(1);
        Runnable task = () -> { try { action.run(); } finally { latch.countDown(); } };
        if (!MAIN.post(task)) return false;
        try { return latch.await(timeoutMs, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        finally { MAIN.removeCallbacks(task); }
    }
    private Inspection inspect(String expectedPkg) {
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
            if (root == null) return Inspection.empty(true, "未读取到活动窗口");
            CharSequence rootPkg = root.getPackageName();
            String pkg = rootPkg == null ? "" : rootPkg.toString();
            int windowId = root.getWindowId();
            String cls = pkg.equals(activityPkg) && windowId == activityWindowId ? activityClass : "";
            if (!pkg.equals(expectedPkg)) return new Inspection(true, pkg, cls, windowId,
                    false, false, 0, 0, "", "前台窗口非目标应用", false);
            WindowManager wm = getSystemService(WindowManager.class);
            boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
            if (wm != null) {
                Rect bounds = wm.getCurrentWindowMetrics().getBounds();
                landscape |= bounds.width() > bounds.height();
            }
            if (landscape) return new Inspection(true, pkg, cls, windowId,
                    false, false, 0, 0, "", "检测到横屏窗口", true);
            if (wm == null) return Inspection.empty(true, "无法读取屏幕尺寸");
            Result found = scan(root, wm.getMaximumWindowMetrics().getBounds(), getResources().getDisplayMetrics().density);
            return new Inspection(true, pkg, cls, windowId, found.hasBottomTabBar(), found.dialogWindow(),
                    found.visibleNodeCount(), found.clickableNodeCount(), found.gateReason(), found.detail(), false);
        } catch (RuntimeException e) {
            Log.w("HyperBarOpt", "窗口结构检测失败");
            return Inspection.empty(true, "窗口检测异常");
        } finally { if (root != null) root.recycle(); }
    }
    // The caller owns root; all children acquired here are released here.
    private static Result scan(AccessibilityNodeInfo root, Rect screen, float d) {
        ArrayDeque<Node> queue = new ArrayDeque<>();
        List<Rect> candidates = new ArrayList<>();
        int acquired = 1, visibleNodeCount = 0, clickableNodeCount = 0;
        final int w = screen.width(), h = screen.height();
        Rect rootBounds = new Rect();
        root.getBoundsInScreen(rootBounds);
        boolean dialogWindow = rootBounds.height() < h * .85f || rootBounds.width() < w * .90f;
        boolean knownBottomBar = false;
        GateSignals gate = new GateSignals();
        try {
            queue.add(new Node(root, false));
            while (!queue.isEmpty()) {
                Node item = queue.removeLast();
                AccessibilityNodeInfo view = item.view();
                try {
                    Rect b = new Rect();
                    view.getBoundsInScreen(b);
                    b.offset(-screen.left, -screen.top);
                    int children = view.getChildCount();
                    boolean clickable = view.isClickable();
                    boolean positionMatches = false;
                    if (view.isVisibleToUser()) {
                        visibleNodeCount++;
                        if (clickable) clickableNodeCount++;
                        if (dialogWindow || !knownBottomBar) {
                            gate.observe(view.getText());
                            gate.observe(view.getContentDescription());
                            gate.observe(view.getHintText());
                        }
                        if (!knownBottomBar && b.bottom >= h - 40 * d && b.top >= h * .78f && b.width() >= w * .55f && b.height() >= 30 * d && b.height() <= 110 * d) {
                            CharSequence cs = view.getClassName();
                            String name = cs == null ? "" : cs.toString().toLowerCase(Locale.ROOT);
                            for (String token : KNOWN) if (name.contains(token)) { knownBottomBar = true; break; }
                        }
                        positionMatches = !knownBottomBar && b.top >= h * .82f && b.bottom >= h - 44 * d && b.height() >= 28 * d
                                && b.height() <= 96 * d && b.width() >= 36 * d && b.width() <= w * .55f
                                && (clickable || item.parentClickable());
                    }
                    boolean singleLayer = children <= LIMIT - acquired;
                    for (int i = children - 1; i >= 0 && acquired < LIMIT; i--) {
                        AccessibilityNodeInfo child = view.getChild(i);
                        acquired++;
                        if (child != null) {
                            queue.add(new Node(child, clickable));
                            if (positionMatches && child.getChildCount() != 0) singleLayer = false;
                        }
                    }
                    if (positionMatches && singleLayer) candidates.add(b);
                } finally { if (view != root) view.recycle(); }
            }
        } finally {
            while (!queue.isEmpty()) {
                AccessibilityNodeInfo view = queue.removeLast().view();
                if (view != root) view.recycle();
            }
        }
        int count = knownBottomBar ? 0 : bottomTabCount(candidates, w, d);
        boolean hasBottomTabBar = knownBottomBar || count > 0;
        String detail = knownBottomBar ? "命中已知底部导航组件" : count > 0
                ? "命中底部横向 Tab 行（" + count + " 项）" : "未检测到底部 Tab 栏";
        return new Result(hasBottomTabBar, dialogWindow, visibleNodeCount, clickableNodeCount,
                gate.reason(dialogWindow, hasBottomTabBar), detail);
    }

    private static int bottomTabCount(List<Rect> candidates, int w, float d) {
        candidates.sort(Comparator.comparingInt(Rect::centerY));
        for (int i = 0; i < candidates.size(); i++) {
            List<Rect> row = new ArrayList<>();
            int y = candidates.get(i).centerY();
            for (int j = i; j < candidates.size() && candidates.get(j).centerY() - y <= 24 * d; j++) row.add(candidates.get(j));
            row.sort(Comparator.comparingInt((Rect r) -> r.left).thenComparingInt(r -> -r.right));
            int count = 0, left = 0, right = Integer.MIN_VALUE;
            for (Rect r : row) {
                if (r.left < right) continue;
                if (count == 0) left = r.left;
                count++; right = r.right;
            }
            if (count >= 2 && count <= 6 && right - left >= w * .55f) return count;
        }
        return 0;
    }
}
