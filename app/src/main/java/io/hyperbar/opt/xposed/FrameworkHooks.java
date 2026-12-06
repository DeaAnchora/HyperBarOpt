package io.hyperbar.opt.xposed;

import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Rect;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.WindowInsets;
import android.view.WindowManager;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.function.Consumer;
import io.hyperbar.opt.core.ConfigModel.Mode;
import io.hyperbar.opt.core.ConfigStore;
import io.hyperbar.opt.core.ModeResolver;
import io.hyperbar.opt.core.RuntimeState;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import static io.hyperbar.opt.xposed.Reflect.*;

final class FrameworkHooks {
    private static final int NAV = WindowInsets.Type.navigationBars(), IME = WindowInsets.Type.ime();
    private static final long MIN_WRITE = 400, HEARTBEAT = 6_000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final InsetsAccess insets;
    private volatile Handler io;
    private volatile Context context;
    private volatile ConfigStore.Snapshot config;
    private volatile boolean gestural;
    private volatile RuntimeState pending = RuntimeState.empty();
    private volatile WeakReference<Object> display = new WeakReference<>(null), policy = new WeakReference<>(null);
    private RuntimeState published;
    private long lastWrite;
    private final Runnable write = this::publish;
    private final Runnable heartbeat = this::heartbeat;
    private XC_MethodHook.Unhook insetsHook;

    FrameworkHooks(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> window = Class.forName("com.android.server.wm.WindowState", false, loader);
        Class<?> state = Class.forName("android.view.InsetsState", false, loader);
        Class<?> source = Class.forName("android.view.InsetsSource", false, loader);
        insets = new InsetsAccess(state, source);
        Class<?> ip = find("com.android.server.wm.InsetsPolicy", loader);
        if (ip != null) {
            try { installInsets(method(ip, "enforceInsetsPolicyForTarget", window, state), 0); }
            catch (Throwable e) { log("framework signature fallback", e); }
        }
        if (insetsHook == null) {
            // Older AOSP: the window dispatch path returns the fully adjusted InsetsState.
            try { installInsets(method(window, "getInsetsState", boolean.class), -1); }
            catch (Throwable ignored) { installInsets(method(window, "getInsetsState"), -1); }
        }
        try {
            Class<?> dp = Class.forName("com.android.server.wm.DisplayPolicy", false, loader);
            XposedBridge.hookMethod(method(dp, "updateSystemBarAttributes"), new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object dc = field(p.thisObject, "mDisplayContent");
                        if (isDefault(dc)) {
                            remember(dc, p.thisObject);
                            // Clear stale app actions for focused, non-fullscreen apps. System overlays keep the recent app for QS.
                            Object focus = field(dc, "mCurrentFocus");
                            if (focus != null && field(focus, "mAttrs") instanceof WindowManager.LayoutParams a
                                    && a.type >= 1 && a.type <= 99 && num(call(focus, "getWindowingMode"), -1) != 1) {
                                ConfigStore.Snapshot c = config;
                                String pkg = packageOf(focus, a);
                                if (c != null && !ModeResolver.isSystemSurface(pkg))
                                    report(pkg, ModeResolver.normal("非全屏窗口，保持正常"), -1, 0, false, false, false, false, c);
                            }
                        }
                    } catch (Throwable e) { log("framework display", e); }
                }
            });
        } catch (Throwable e) { log("framework optional display hook", e); }
    }

    private void installInsets(Method entry, int targetIndex) {
        insetsHook = XposedBridge.hookMethod(entry, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                try {
                    Object target = targetIndex < 0 ? p.thisObject : p.args[targetIndex];
                    Object dc = targetIndex < 0 ? call(target, "getDisplayContent") : field(p.thisObject, "mDisplayContent");
                    if (!isDefault(dc)) return;
                    Object dp = targetIndex < 0 ? field(dc, "mDisplayPolicy") : field(p.thisObject, "mPolicy");
                    remember(dc, dp);
                    Object base = p.getResult();
                    ConfigStore.Snapshot c = config;
                    if (target == null || base == null || c == null || !(field(target, "mAttrs") instanceof WindowManager.LayoutParams a)) return;
                    if (a.type < 1 || a.type > 99) return;
                    String pkg = packageOf(target, a);
                    if (pkg == null || pkg.isEmpty()) return;
                    boolean fullscreen = num(call(target, "getWindowingMode"), -1) == 1;
                    Object keyguard = field(dp, "mService");
                    Object wm = first(field(dc, "mWmService"), keyguard);
                    boolean locked = yes(call(field(wm, "mPolicy"), "isKeyguardShowing"));
                    boolean eligible = fullscreen && gestural && !locked;
                    int vsysui = num(field(a, "subtreeSystemUiVisibility"), 0) | num(field(a, "systemUiVisibility"), 0);
                    boolean adapted = ModeResolver.isAdapted(vsysui, a.flags);
                    int sdk = num(field(field(field(field(target, "mActivityRecord"), "info"), "applicationInfo"), "targetSdkVersion"), -1);
                    Object requested = call(target, "isRequestedVisible", NAV);
                    if (!(requested instanceof Boolean) && !insets.hasTypedSource) requested = call(target, "getRequestedVisibility", 1);
                    int requestedTypes = num(call(target, "getRequestedVisibleTypes"), -1);
                    boolean hidden = requested instanceof Boolean ? !yes(requested) : requestedTypes != -1 && (requestedTypes & NAV) == 0;
                    boolean ime = insets.imeVisible(base);
                    if (!ime) {
                        Object raw = call(field(dc, "mInsetsStateController"), "getRawInsetsState");
                        if (raw != null && raw != base) ime = insets.imeVisible(raw);
                    }
                    ModeResolver.Decision decision = eligible ? ModeResolver.decide(c.model, pkg, sdk, adapted, hidden, ime)
                            : ModeResolver.normal(!gestural ? "当前不是全面屏手势导航" : locked ? "锁屏，保持正常" : "非全屏窗口，保持正常");
                    // Pausing optimization restores native insets, but still reports the real window flags below.
                    if (decision.mode == Mode.HIDE_BAR || decision.mode == Mode.TRANSPARENT_BG) {
                        Object next = insets.withoutNavigationFrame(base);
                        if (next != base) p.setResult(next);
                    }
                    Object current = field(dc, "mCurrentFocus");
                    if (current == target || yes(call(target, "isFocused")) || (current == null && a.type == 1 && field(dc, "mFocusedApp") == field(target, "mActivityRecord") && field(target, "mActivityRecord") != null)) {
                        // Keep the last real app available when QS or the launcher has system focus.
                        if (!ModeResolver.isSystemSurface(pkg) || c.model.manualModes.containsKey(pkg))
                            report(pkg, decision, sdk, vsysui, adapted, hidden, ime, eligible, c);
                    }
                } catch (Throwable e) { log("framework insets", e); }
            }
        });
    }

    private static String packageOf(Object window, WindowManager.LayoutParams a) {
        Object owning = call(window, "getOwningPackage");
        return owning instanceof String && !((String) owning).isEmpty() ? (String) owning : a.packageName;
    }
    private static boolean isDefault(Object dc) { return num(call(dc, "getDisplayId"), num(field(dc, "mDisplayId"), -1)) == 0; }
    private void remember(Object dc, Object dp) {
        if (display.get() != dc) display = new WeakReference<>(dc);
        if (dp != null && policy.get() != dp) policy = new WeakReference<>(dp);
        if (io != null) return;
        Object ctx = field(field(dc, "mWmService"), "mContext");
        if (!(ctx instanceof Context)) return;
        synchronized (this) {
            if (io != null) return;
            context = (Context) ctx;
            HandlerThread thread = new HandlerThread("HyperBarOpt-settings", android.os.Process.THREAD_PRIORITY_BACKGROUND);
            thread.start();
            Handler worker = new Handler(thread.getLooper());
            io = worker;
            worker.post(this::observe);
        }
    }
    private void observe() {
        try {
            ContentObserver observer = new ContentObserver(io) {
                @Override public void onChange(boolean selfChange) { loadConfig(); }
            };
            context.getContentResolver().registerContentObserver(ConfigStore.CONFIG_URI, false, observer);
            context.getContentResolver().registerContentObserver(Settings.Secure.getUriFor("navigation_mode"), false, observer);
            context.registerReceiver(new android.content.BroadcastReceiver() {
                @Override public void onReceive(Context c, android.content.Intent intent) { loadConfig(); }
            }, new android.content.IntentFilter("android.intent.action.USER_SWITCHED"), null, io);
        } catch (Throwable e) { log("framework observer", e); }
        loadConfig();
        heartbeat();
    }
    private void loadConfig() {
        try {
            ConfigStore.Snapshot previous = config, next = ConfigStore.read(context);
            config = next;
            boolean refreshAllApps = previous == null || previous.model.enabled != next.model.enabled
                    || previous.model.fallbackModeWithoutA11y != next.model.fallbackModeWithoutA11y;
            int interaction = context.getResources().getIdentifier("config_navBarInteractionMode", "integer", "android");
            int resourceMode = interaction == 0 ? -1 : context.getResources().getInteger(interaction);
            int setting = Settings.Secure.getInt(context.getContentResolver(), "navigation_mode", resourceMode);
            gestural = setting == 2;
            refresh(refreshAllApps);
        } catch (Throwable e) { log("framework config", e); }
    }
    private void refresh(boolean allApps) {
        Object dp = policy.get();
        Object dph = field(dp, "mHandler");
        (dph instanceof Handler ? (Handler) dph : main).post(() -> {
            try {
                Object dc = display.get(), activePolicy = policy.get();
                Object wm = field(dc, "mWmService"), lock = field(wm, "mGlobalLock");
                if (lock == null || dc == null) return;
                synchronized (lock) {
                    call(dc, "setLayoutNeeded");
                    Object focus = field(dc, "mCurrentFocus");
                    call(focus, "notifyInsetsChanged");
                    Object top = field(activePolicy, "mTopFullscreenOpaqueWindowState");
                    if (top != null && top != focus) call(top, "notifyInsetsChanged");
                    if (allApps) {
                        // Refresh background app windows too on scan pause/restore, but not for every cache write.
                        Consumer<Object> refreshAppWindow = window -> {
                            if (window != focus && window != top
                                    && field(window, "mAttrs") instanceof WindowManager.LayoutParams attrs
                                    && attrs.type >= 1 && attrs.type <= 99) call(window, "notifyInsetsChanged");
                        };
                        call(dc, "forAllWindows", refreshAppWindow, true);
                    }
                    call(wm, "requestTraversal");
                    call(activePolicy, "updateSystemBarAttributes");
                }
            } catch (Throwable e) { log("framework refresh", e); }
        });
    }
    private void report(String pkg, ModeResolver.Decision d, int sdk, int vsysui, boolean adapted,
                        boolean hidden, boolean ime, boolean eligible, ConfigStore.Snapshot c) {
        RuntimeState next = new RuntimeState(pkg, d.mode, d.reason, adapted, sdk, vsysui, hidden, true, 0, ime, eligible, c.revision);
        if (next.sameDecision(pending)) return;
        pending = next;
        Handler h = io;
        if (h != null && !h.hasCallbacks(write)) h.post(write);
    }
    private void heartbeat() {
        try { publish(); } finally { if (io != null) io.postDelayed(heartbeat, HEARTBEAT); }
    }
    private void publish() {
        try {
            long now = SystemClock.uptimeMillis(), age = now - lastWrite;
            RuntimeState state = pending;
            if (lastWrite != 0 && age < MIN_WRITE) {
                io.removeCallbacks(write); io.postDelayed(write, MIN_WRITE - age); return;
            }
            if (lastWrite != 0 && age < HEARTBEAT - MIN_WRITE && state.sameDecision(published)) return;
            if (ConfigStore.writeRuntime(context, state.heartbeat(System.currentTimeMillis()))) published = state;
            lastWrite = now;
        } catch (Throwable e) { log("framework telemetry", e); }
    }

    private static final class InsetsAccess {
        final Constructor<?> cloneState, cloneSource;
        final Method count, at, getSource, type, visible, frame, visibleFrame, add, sourceFrame;
        final boolean hasTypedSource;
        InsetsAccess(Class<?> state, Class<?> source) throws ReflectiveOperationException {
            cloneState = constructor(state, state); cloneSource = constructor(source, source);
            type = optional(source, "getType");
            count = optional(state, "sourceSize"); at = optional(state, "sourceAt", int.class);
            hasTypedSource = type != null && count != null && at != null;
            getSource = optional(state, "peekSource", int.class);
            visible = method(source, "isVisible"); sourceFrame = optional(source, "getFrame");
            Method intFrame = optional(source, "setFrame", int.class, int.class, int.class, int.class);
            frame = intFrame != null ? intFrame : method(source, "setFrame", Rect.class);
            visibleFrame = method(source, "setVisibleFrame", Rect.class);
            add = method(state, "addSource", source);
            if (!hasTypedSource && getSource == null)
                throw new NoSuchMethodException("Unsupported InsetsState sources");
        }
        static Method optional(Class<?> owner, String name, Class<?>... args) {
            try { return method(owner, name, args); } catch (ReflectiveOperationException ignored) { return null; }
        }
        boolean visibleIme(Object src) throws ReflectiveOperationException {
            if (src == null || !yes(visible.invoke(src))) return false;
            Object bounds = sourceFrame == null ? null : sourceFrame.invoke(src);
            return !(bounds instanceof Rect) || ((Rect) bounds).height() > 0;
        }
        boolean imeVisible(Object state) throws ReflectiveOperationException {
            if (!hasTypedSource) return visibleIme(getSource.invoke(state, 19)); // Android 12 ITYPE_IME
            int n = (Integer) count.invoke(state);
            for (int i = 0; i < n; i++) {
                Object src = at.invoke(state, i);
                if (src != null && num(type.invoke(src), 0) == IME && visibleIme(src)) return true;
            }
            return false;
        }
        Object withoutNavigationFrame(Object state) throws ReflectiveOperationException {
            Object copy = null;
            int n = hasTypedSource ? (Integer) count.invoke(state) : 2;
            for (int i = 0; i < n; i++) {
                // Android 12–13 public navigationBars maps to internal primary and extra nav bars.
                Object src = hasTypedSource ? at.invoke(state, i) : getSource.invoke(state, i == 0 ? 1 : 21);
                if (src == null || (hasTypedSource && num(type.invoke(src), 0) != NAV)) continue;
                if (copy == null) copy = cloneState.newInstance(state);
                Object isolated = cloneSource.newInstance(src);
                if (frame.getParameterCount() == 4) frame.invoke(isolated, 0, 0, 0, 0);
                else frame.invoke(isolated, new Rect());
                visibleFrame.invoke(isolated, new Rect());
                add.invoke(copy, isolated);
            }
            return copy == null ? state : copy;
        }
    }
}
