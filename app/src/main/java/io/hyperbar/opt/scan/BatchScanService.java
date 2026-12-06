package io.hyperbar.opt.scan;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import io.hyperbar.opt.MainActivity;
import io.hyperbar.opt.R;
import io.hyperbar.opt.core.ConfigModel;
import io.hyperbar.opt.core.ConfigModel.Mode;
import io.hyperbar.opt.core.ConfigStore;
import io.hyperbar.opt.core.ModeResolver;
import io.hyperbar.opt.core.RuntimeState;
import io.hyperbar.opt.detect.BottomBarDetectorService;
import io.hyperbar.opt.scan.BatchScanState.ItemResult;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class BatchScanService extends Service {
    public static final String ACTION_START = "io.hyperbar.opt.scan.START", ACTION_STOP = "io.hyperbar.opt.scan.STOP";
    public static final String EXTRA_PACKAGES = "packages", EXTRA_CLOSE_NEW_APPS = "closeNewApps", EXTRA_SKIP_MANUAL = "skipManual";
    private static final String CHANNEL = "batch_scan";
    private static final int NOTIFICATION_ID = 110;
    private static final long WAKE_TIMEOUT = 25 * 60_000L, POLL_INTERVAL = 400L, SETTLE_MS = 350L;
    private static final Object DETECTOR_LOCK = new Object(), SCAN_CONFIG_LOCK = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Job job; // Main thread only.

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            if (job != null) job.cancel(); else stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (job != null) return START_NOT_STICKY;
        List<String> requested = ACTION_START.equals(action) ? intent.getStringArrayListExtra(EXTRA_PACKAGES) : null;
        if (requested == null || requested.isEmpty()) { stopSelf(startId); return START_NOT_STICKY; }
        Job next = new Job(new ArrayList<>(new LinkedHashSet<>(requested)), intent.getBooleanExtra(EXTRA_CLOSE_NEW_APPS, true),
                intent.getBooleanExtra(EXTRA_SKIP_MANUAL, true));
        try {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "自动适配扫描", NotificationManager.IMPORTANCE_LOW);
            channel.setSound(null, null);
            channel.enableVibration(false);
            channel.setShowBadge(false);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
            startForeground(NOTIFICATION_ID, notification(next.snapshot(true, "正在准备扫描", "", true, false)));
            job = next;
            next.progress("正在检查 Root 权限");
            new Thread(next::run, "HyperBarOpt-scan").start();
        } catch (RuntimeException e) {
            Log.w("HyperBarOpt", "无法启动扫描前台服务", e);
            BatchScanState.publish(next.snapshot(false, "无法开始扫描", "系统不允许启动扫描前台服务", true, false));
            job = null;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
        return START_NOT_STICKY;
    }
    @Override public void onDestroy() {
        if (job != null) job.cancel();
        super.onDestroy();
    }
    @Override public void onTimeout(int startId, int fgsType) {
        if (job != null) job.cancel();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private Notification notification(BatchScanState state) {
        int pi = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        Intent stop = new Intent(this, BatchScanService.class).setAction(ACTION_STOP);
        String progress = "已完成 " + state.completed + "/" + state.total;
        String message = state.currentLabel.isEmpty() ? state.stageText : state.currentLabel;
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_tile)
                .setContentTitle(state.cancelling ? "正在停止扫描" : "正在自动扫描适配")
                .setContentText(progress + " · " + message).setProgress(state.total, state.completed, false)
                .setOnlyAlertOnce(true).setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 0, open, pi))
                .addAction(new Notification.Action.Builder(null, "停止扫描", PendingIntent.getService(this, 0, stop, pi)).build())
                .build();
    }
    private void updateNotification(BatchScanState state) {
        main.post(() -> {
            if (job == null || BatchScanState.current() != state) return;
            try { getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification(state)); }
            catch (RuntimeException e) { Log.w("HyperBarOpt", "无法更新扫描通知", e); }
        });
    }

    /** Used by the dashboard for an explicit close or recovery after process death. Call off-main. */
    public static boolean closeIdleDetector(Context context, boolean onlyIfTemporary) {
        synchronized (DETECTOR_LOCK) {
            if (BatchScanState.current().running) return false;
            if (onlyIfTemporary && !ConfigStore.tempDetectorActive(context)) return true;
            return closeDetector(context);
        }
    }
    /** Used off-main by the dashboard after an interrupted scan. */
    public static boolean restoreIdleScanConfig(Context context) {
        synchronized (SCAN_CONFIG_LOCK) {
            return BatchScanState.current().running || ConfigStore.restoreTempScanEnabled(context);
        }
    }
    private static boolean closeDetector(Context context) {
        BottomBarDetectorService.requestDisableSelf();
        ConfigStore.disableDetectorWithRoot(context);
        long end = SystemClock.elapsedRealtime() + 1500;
        while (ConfigStore.detectorEnabled(context) || BottomBarDetectorService.isConnected()) {
            if (SystemClock.elapsedRealtime() >= end) return false;
            SystemClock.sleep(100);
        }
        // If recovery fails, retain the marker so the next dashboard launch can retry.
        if (ConfigStore.tempDetectorActive(context)) ConfigStore.setTempDetectorActive(context, false);
        return true;
    }
    private void returnToDashboard(boolean root) {
        if (root && ConfigStore.rootCommand("am start --user current -n io.hyperbar.opt/.MainActivity -f 0x20000000", 5)) return;
        try {
            startActivity(new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        } catch (RuntimeException e) { Log.w("HyperBarOpt", "无法自动返回主界面", e); }
    }

    private final class Job {
        final List<String> packages;
        final boolean closeNewApps, skipManual;
        final List<ItemResult> results = new ArrayList<>();
        volatile boolean cancelled;
        String currentPkg = "", currentLabel = "";

        Job(List<String> packages, boolean closeNewApps, boolean skipManual) {
            this.packages = packages;
            this.closeNewApps = closeNewApps;
            this.skipManual = skipManual;
        }
        synchronized BatchScanState snapshot(boolean running, String stage, String error, boolean clean, boolean wasEnabled) {
            return new BatchScanState(running, cancelled, packages.size(), currentPkg, currentLabel, stage, error, clean, wasEnabled, results);
        }
        synchronized void progress(String stage) {
            BatchScanState state = snapshot(true, cancelled ? "正在停止并清理…" : stage, "", false, false);
            BatchScanState.publish(state);
            updateNotification(state);
        }
        synchronized void cancel() { if (!cancelled) { cancelled = true; progress("正在停止并清理…"); } }
        synchronized void current(String pkg, String label) {
            currentPkg = pkg;
            currentLabel = label;
            progress("正在检测前台窗口");
        }
        synchronized void record(ItemResult result) { results.add(result); progress("已保存当前结果"); }

        void run() {
            boolean root = false, wasAlreadyEnabled = false, temporary = false, clean = true;
            boolean pauseAttempted = false;
            String error = "";
            PowerManager.WakeLock wake = null;
            try {
                if (cancelled) return;
                root = ConfigStore.hasRoot();
                if (!root) throw new ScanFailure("未获得 Root 权限，请在 Root 管理器中授权后重试");
                if (cancelled) return;
                progress("正在读取最近任务和活跃前台进程");
                Set<String> preProtected = collectProtectedPackages();
                if (cancelled) return;
                progress("正在连接临时无障碍检测服务");
                synchronized (DETECTOR_LOCK) {
                    if (cancelled) return;
                    boolean recoveredTemporary = ConfigStore.tempDetectorActive(BatchScanService.this);
                    wasAlreadyEnabled = ConfigStore.detectorEnabled(BatchScanService.this) && !recoveredTemporary;
                    temporary = !wasAlreadyEnabled;
                    if (temporary) {
                        if (!ConfigStore.setTempDetectorActive(BatchScanService.this, true)) throw new ScanFailure("无法保存无障碍清理标记");
                        if (!ConfigStore.enableDetectorWithRoot(BatchScanService.this)) throw new ScanFailure("无法临时开启无障碍检测服务");
                    }
                }
                long connectDeadline = SystemClock.elapsedRealtime() + 5000;
                while (!cancelled && !BottomBarDetectorService.isConnected() && SystemClock.elapsedRealtime() < connectDeadline) SystemClock.sleep(100);
                if (cancelled) return;
                if (!BottomBarDetectorService.isConnected()) throw new ScanFailure("无障碍检测服务未在 5 秒内连接");

                progress("正在临时恢复系统默认导航栏");
                synchronized (SCAN_CONFIG_LOCK) {
                    if (!ConfigStore.restoreTempScanEnabled(BatchScanService.this)) {
                        throw new ScanFailure("无法还原上次扫描前的模块状态");
                    }
                    boolean prevEnabled = ConfigStore.read(BatchScanService.this).model.enabled;
                    if (prevEnabled) {
                        pauseAttempted = true;
                        if (!ConfigStore.saveTempScanDisabled(BatchScanService.this, prevEnabled)) {
                            throw new ScanFailure("无法保存模块恢复标记");
                        }
                        if (!ConfigStore.mutate(BatchScanService.this,
                                c -> c.controls(false, c.autoEnabled, c.fallbackModeWithoutA11y, c.imeRestore))) {
                            throw new ScanFailure("无法临时暂停小白条优化");
                        }
                    }
                }
                if (pauseAttempted) SystemClock.sleep(SETTLE_MS);
                if (cancelled) return;
                PowerManager pm = getSystemService(PowerManager.class);
                wake = pm.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE, "HyperBarOpt:BatchScan");
                wake.setReferenceCounted(false);
                wake.acquire(WAKE_TIMEOUT);
                long wakeDeadline = SystemClock.elapsedRealtime() + WAKE_TIMEOUT;
                int scanned = 0;
                for (String pkg : packages) {
                    if (cancelled) break;
                    if (SystemClock.elapsedRealtime() >= wakeDeadline - 30_000L) {
                        throw new ScanFailure("已接近本次扫描安全时限，请选择「仅扫描未识别的用户应用」继续");
                    }
                    if (!BottomBarDetectorService.isConnected()) throw new ScanFailure("无障碍检测服务已断开，请重新扫描");
                    int before = results.size();
                    scanOne(pkg, preProtected);
                    if (closeNewApps && !cancelled && results.size() > before
                            && results.get(before).mode() != null && ++scanned % 10 == 0) {
                        ConfigStore.rootCommand("am kill-all", 5);
                    }
                }
            } catch (ScanFailure e) {
                error = e.getMessage();
            } catch (RuntimeException e) {
                Log.w("HyperBarOpt", "批量扫描失败", e);
                error = "扫描遇到系统错误，请重试";
            } finally {
                try {
                    progress("正在恢复模块状态并清理无障碍服务");
                    if (temporary) synchronized (DETECTOR_LOCK) { clean = closeDetector(BatchScanService.this); }
                    else clean = !wasAlreadyEnabled && !ConfigStore.detectorEnabled(BatchScanService.this);
                } catch (RuntimeException e) {
                    clean = false;
                    Log.w("HyperBarOpt", "扫描后无法关闭无障碍服务", e);
                } finally {
                    try { if (wake != null && wake.isHeld()) wake.release(); }
                    catch (RuntimeException e) { Log.w("HyperBarOpt", "无法释放扫描亮屏锁", e); }
                }
                if (pauseAttempted) {
                    boolean restored = false;
                    try {
                        synchronized (SCAN_CONFIG_LOCK) {
                            restored = ConfigStore.restoreTempScanEnabled(BatchScanService.this);
                        }
                    } catch (RuntimeException e) {
                        Log.w("HyperBarOpt", "扫描后无法恢复模块状态", e);
                    }
                    if (!restored) error += (error.isEmpty() ? "" : "\n") + "模块开关未能恢复，回到主界面后将自动重试";
                }
                final boolean detectorClean = clean, detectorWasEnabled = wasAlreadyEnabled;
                final String failure = error;
                try { returnToDashboard(root); }
                finally {
                    main.post(() -> {
                        BatchScanState.publish(snapshot(false, !failure.isEmpty() ? "扫描未完成" : cancelled ? "扫描已停止" : "扫描完成",
                                failure, detectorClean, detectorWasEnabled));
                        job = null;
                        stopForeground(STOP_FOREGROUND_REMOVE);
                        stopSelf();
                    });
                }
            }
        }

        private Set<String> collectProtectedPackages() throws ScanFailure {
            String recents = ConfigStore.rootOutput("dumpsys activity recents", 5);
            String lru = ConfigStore.rootOutput("dumpsys activity lru", 5);
            if (recents == null || recents.trim().isEmpty() || lru == null || lru.trim().isEmpty()
                    || recents.contains("Permission Denial") || lru.contains("Permission Denial")) {
                if (closeNewApps) throw new ScanFailure("无法读取最近任务或活跃前台进程；请重试或关闭扫描后自动关闭应用");
                // Without a trustworthy snapshot, use ordinary launches and never force-stop.
                return new LinkedHashSet<>(packages);
            }
            Set<String> protectedPackages = ScanPolicy.parseRecentPackages(recents);
            protectedPackages.addAll(ScanPolicy.parseActiveLruPackages(lru));
            return protectedPackages;
        }

        private boolean startApp(ComponentName component, boolean excludeFromRecents) {
            String target = " -n " + ConfigStore.shellQuote(component.flattenToShortString()) + " 2>&1";
            String command = "am start --user current";
            if (excludeFromRecents && startSucceeded(ConfigStore.rootOutput(command + " --activity-exclude-from-recents" + target, 5))) {
                return true;
            }
            return !cancelled && startSucceeded(ConfigStore.rootOutput(command + target, 5));
        }

        private boolean startSucceeded(String output) {
            // Some Android versions print an Activity Manager error without a nonzero shell exit code.
            if (output == null) return false;
            for (String line : output.split("\\R")) {
                String message = line.trim();
                if (message.startsWith("Error") || message.startsWith("Exception")
                        || message.startsWith("SecurityException") || message.startsWith("Unknown option")) return false;
            }
            return true;
        }

        private void scanOne(String pkg, Set<String> preProtected) throws ScanFailure {
            PackageManager pm = getPackageManager();
            if (ModeResolver.isProtected(pkg)) { record(new ItemResult(pkg, pkg, null, "不支持扫描系统保护应用")); return; }
            ApplicationInfo info;
            try { info = pm.getApplicationInfo(pkg, 0); }
            catch (PackageManager.NameNotFoundException e) { record(new ItemResult(pkg, pkg, null, "应用已卸载或不可用")); return; }
            String label = pm.getApplicationLabel(info).toString();
            current(pkg, label);
            if ((info.flags & ApplicationInfo.FLAG_SYSTEM) != 0) { record(new ItemResult(pkg, label, null, "不支持扫描系统应用")); return; }
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            ComponentName component = launch == null ? null : launch.getComponent();
            if (component == null || !pkg.equals(component.getPackageName())) {
                record(new ItemResult(pkg, label, null, "没有可用的启动入口"));
                return;
            }
            var resolved = pm.resolveActivity(launch, 0);
            boolean game = info.category == ApplicationInfo.CATEGORY_GAME || (info.flags & ApplicationInfo.FLAG_IS_GAME) != 0;
            if (resolved != null && resolved.activityInfo != null
                    && ScanPolicy.isLandscapeOrientation(resolved.activityInfo.screenOrientation)) {
                record(new ItemResult(pkg, label, null, (game ? "横屏游戏" : "横屏应用") + "，已跳过检测"));
                return;
            }
            if (cancelled) return;
            boolean[] manualSkipped = {false};
            if (!ConfigStore.mutate(BatchScanService.this, fresh -> {
                if (skipManual && fresh.manualModes.containsKey(pkg)) {
                    manualSkipped[0] = true;
                    return fresh;
                }
                ConfigModel reset = fresh.withoutCache(pkg);
                return skipManual ? reset : reset.withMode(pkg, Mode.AUTO);
            })) throw new ScanFailure("无法重置应用的旧配置：" + label);
            if (manualSkipped[0]) {
                record(new ItemResult(pkg, label, null, "已跳过手动配置的应用"));
                return;
            }
            if (cancelled) return;
            boolean protectedApp = preProtected.contains(pkg);
            String scanRevision = ConfigStore.read(BatchScanService.this).revision;
            try {
                long start = SystemClock.elapsedRealtime(), startedAt = System.currentTimeMillis();
                boolean launched = startApp(component, !protectedApp);
                ConfigModel.AutoCacheEntry entry = launched ? waitForWindow(pkg, start, startedAt, scanRevision)
                        : keepDefault("无法启动应用，保持系统默认");
                if (cancelled || entry == null) return;
                try { info = pm.getApplicationInfo(pkg, 0); }
                catch (PackageManager.NameNotFoundException e) { record(new ItemResult(pkg, label, null, "应用已卸载或不可用")); return; }
                if (pm.getLaunchIntentForPackage(pkg) == null) {
                    record(new ItemResult(pkg, label, null, "没有可用的启动入口"));
                    return;
                }
                ConfigModel[] saved = new ConfigModel[1];
                if (!ConfigStore.mutate(BatchScanService.this, fresh -> saved[0] = fresh.withCache(pkg, entry))) {
                    record(new ItemResult(pkg, label, null, "无法写入自动适配缓存"));
                    return;
                }
                var decision = ScanPolicy.previewForScan(saved[0], pkg, info.targetSdkVersion);
                record(new ItemResult(pkg, label, decision.mode, entry.keepDefault,
                        entry.keepDefault ? entry.detail : decision.reason + " · " + entry.detail));
            } finally {
                // rootCommand waits for the shell to exit (or its safety timeout).
                if (closeNewApps && !protectedApp) {
                    boolean stopped = ConfigStore.rootCommand("am force-stop --user current " + ConfigStore.shellQuote(pkg), 5);
                    SystemClock.sleep(SETTLE_MS);
                    if (!stopped) throw new ScanFailure("无法关闭本次扫描应用：" + label + "。为避免后台应用堆积，已停止扫描。");
                }
            }
        }

        private ConfigModel.AutoCacheEntry waitForWindow(String pkg, long start, long startedAt, String scanRevision) {
            long deadline = start + ScanPolicy.APP_TIMEOUT;
            var state = ScanPolicy.State.INITIAL;
            while (!cancelled) {
                long pollStart = SystemClock.elapsedRealtime();
                long remaining = deadline - pollStart;
                if (remaining <= 0) break;
                ScanPolicy.Frame frame = null;
                String detail = "";
                var inspection = BottomBarDetectorService.inspectActiveWindow(pkg, remaining);
                if (cancelled) return null;
                if (inspection.connected()) {
                    Boolean adapted = null, hidden = null;
                    if (pkg.equals(inspection.activePkg()) && !inspection.landscape()) {
                        RuntimeState runtime = ConfigStore.runtime(BatchScanService.this);
                        if (runtime.matches(pkg, System.currentTimeMillis()) && runtime.updatedAt >= startedAt
                                && scanRevision.equals(runtime.configRevision)) {
                            adapted = runtime.windowAdapted;
                            hidden = runtime.navHiddenByApp;
                        }
                    }
                    frame = new ScanPolicy.Frame(inspection.activePkg(), inspection.activityClass(), inspection.windowId(),
                            inspection.hasBottomTabBar(), inspection.dialogWindow(), inspection.visibleNodeCount(),
                            inspection.gateReason(), adapted, hidden, inspection.landscape());
                    detail = inspection.detail();
                }
                long elapsed = SystemClock.elapsedRealtime() - start;
                var evaluation = ScanPolicy.evaluate(pkg, frame, state, elapsed);
                state = evaluation.state();
                long wallTime = System.currentTimeMillis();
                switch (evaluation.outcome()) {
                    case KEEP_DEFAULT: return keepDefault(evaluation.detail());
                    case MAIN_PAGE: return new ConfigModel.AutoCacheEntry(frame.hasBottomTabBar(), wallTime,
                            detail, frame.adapted(), frame.navHidden(), false);
                    case FULLSCREEN: return new ConfigModel.AutoCacheEntry(false, wallTime,
                            evaluation.detail(), frame.adapted(), true, false);
                    case WAIT: break;
                }
                long sleep = Math.min(pollStart + POLL_INTERVAL, deadline) - SystemClock.elapsedRealtime();
                if (sleep > 0 && !cancelled) SystemClock.sleep(sleep);
            }
            return cancelled ? null : keepDefault(ScanPolicy.TIMEOUT_REASON);
        }

        private ConfigModel.AutoCacheEntry keepDefault(String detail) {
            return new ConfigModel.AutoCacheEntry(false, System.currentTimeMillis(), detail, null, null, true);
        }
    }
    private static final class ScanFailure extends Exception { ScanFailure(String message) { super(message); } }
}
