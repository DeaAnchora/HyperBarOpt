package io.hyperbar.opt;

import android.Manifest;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.EdgeToEdge;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.android.material.appbar.MaterialToolbar;
import io.hyperbar.opt.core.ConfigModel;
import io.hyperbar.opt.core.ConfigModel.Mode;
import io.hyperbar.opt.core.ConfigStore;
import io.hyperbar.opt.core.ModuleProbe;
import io.hyperbar.opt.core.RuntimeState;
import io.hyperbar.opt.scan.BatchScanService;
import io.hyperbar.opt.scan.BatchScanState;
import io.hyperbar.opt.scan.ScanPolicy;
import java.text.Collator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;

public final class MainActivity extends AppCompatActivity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService packageReader = Executors.newSingleThreadExecutor();
    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { if (started) reload(); }
    };
    private final Runnable ticker = new Runnable() {
        @Override public void run() { reload(); main.postDelayed(this, 6000); }
    };
    private ConfigModel config = ConfigModel.defaults();
    private RuntimeState runtime = RuntimeState.empty();
    private String revision = "", query = "", migrationAttemptedRevision = "";
    private boolean started, observing, binding, writing, showSystem, loading = true, loadFailed;
    private int filter;
    private List<App> installed = List.of(), shown = List.of();
    private List<ScanPolicy.Target> scanTargets = List.of();
    private boolean resumed, scanStarting, cleaningDetector, cleanupAttempted, restoringScanConfig, scanRestoreAttempted;
    private ArrayList<String> permissionPackages;
    private boolean permissionCloseApps, permissionSkipManual;
    private final BatchScanState.Listener scanListener = state -> {
        scanStarting = false;
        renderScan();
        if (!state.running) reload();
        showScanSummary();
    };
    private final androidx.activity.result.ActivityResultLauncher<String> notificationPermission = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> {
                ArrayList<String> packages = permissionPackages;
                permissionPackages = null;
                if (packages == null) return;
                if (!granted) Toast.makeText(this, "通知未授权，仍可在模块界面停止扫描", Toast.LENGTH_SHORT).show();
                startScan(packages, permissionCloseApps, permissionSkipManual);
            });
    private Apps adapter;
    private LinearLayout header;
    private TextView status, permission, detector, live, count, scanProgress;
    private MaterialButton grant, fallback, scanButton, stopScan, closeDetector;
    private MaterialSwitch enabled, auto, ime;
    private record App(ApplicationInfo info, String label, boolean system, boolean launchable,
                       boolean game, boolean landscapeLauncher) { String pkg() { return info.packageName; } }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            permissionPackages = state.getStringArrayList("scanPermissionPackages");
            permissionCloseApps = state.getBoolean("scanPermissionCloseApps", true);
            permissionSkipManual = state.getBoolean("scanPermissionSkipManual", true);
        }
        EdgeToEdge.enable(this);
        LinearLayout root = column(0);
        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.app_name);
        toolbar.getMenu().add("清空自动识别缓存");
        toolbar.getMenu().add("使用说明");
        toolbar.setOnMenuItemClickListener(item -> {
            if ("清空自动识别缓存".contentEquals(item.getTitle())) new MaterialAlertDialogBuilder(this)
                    .setTitle("清空自动识别缓存？").setMessage("手动配置会保留。可通过一键自动扫描重新识别底部栏。")
                    .setNegativeButton("取消", null).setPositiveButton("清空", (d, w) -> mutate(ConfigModel::clearCache)).show();
            else instructions();
            return true;
        });
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(60)));
        RecyclerView list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setClipToPadding(false);
        list.setItemAnimator(null);
        header = buildHeader();
        adapter = new Apps();
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, wi) -> {
            Insets system = wi.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            Insets keyboard = wi.getInsets(WindowInsetsCompat.Type.ime());
            v.setPadding(system.left, system.top, system.right, 0);
            list.setPadding(0, 0, 0, Math.max(system.bottom, keyboard.bottom) + dp(12));
            return WindowInsetsCompat.CONSUMED;
        });
        reload();
        loadApps();
    }
    @Override protected void onStart() {
        super.onStart();
        started = true;
        BatchScanState.addListener(scanListener);
        renderScan();
        observing = ConfigStore.observeAppSettings(this, observer);
        main.post(ticker);
    }
    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        reload();
        if (!cleanupAttempted && !BatchScanState.current().running && ConfigStore.tempDetectorActive(this)) {
            cleanupAttempted = true;
            closeIdleDetector(true);
        }
        showScanSummary();
    }
    @Override protected void onPause() { resumed = false; super.onPause(); }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putStringArrayList("scanPermissionPackages", permissionPackages);
        out.putBoolean("scanPermissionCloseApps", permissionCloseApps);
        out.putBoolean("scanPermissionSkipManual", permissionSkipManual);
    }
    @Override protected void onStop() {
        started = false;
        BatchScanState.removeListener(scanListener);
        main.removeCallbacks(ticker);
        if (observing) {
            observing = false;
            getContentResolver().unregisterContentObserver(observer);
        }
        super.onStop();
    }
    @Override protected void onDestroy() { packageReader.shutdownNow(); super.onDestroy(); }

    private LinearLayout buildHeader() {
        LinearLayout all = column(16);
        all.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
        TextView intro = title("运行概览", 24);
        all.addView(intro);
        TextView subtitle = text("按应用调整手势提示线，保留全面屏手势。", 14);
        muted(subtitle); all.addView(subtitle);
        LinearLayout dash = card(all);
        status = title("模块状态", 16); dash.addView(status);
        permission = text("", 14); withGap(dash, permission, 10);
        grant = button("一键 Root 授权", v -> perform(() -> ConfigStore.grantWithRoot(this), "授权成功"));
        withGap(dash, grant, 4);
        detector = text("", 14); withGap(dash, detector, 10);
        closeDetector = new MaterialButton(this);
        closeDetector.setText("立即关闭无障碍服务");
        closeDetector.setBackgroundTintList(ColorStateList.valueOf(color(androidx.appcompat.R.attr.colorError)));
        closeDetector.setTextColor(color(com.google.android.material.R.attr.colorOnError));
        closeDetector.setOnClickListener(v -> closeIdleDetector(false));
        withGap(dash, closeDetector, 4);
        scanButton = new MaterialButton(this);
        scanButton.setText("一键自动扫描适配");
        scanButton.setOnClickListener(v -> chooseScan());
        withGap(dash, scanButton, 4);
        scanProgress = text("", 14);
        withGap(dash, scanProgress, 4);
        stopScan = button("停止扫描", v -> requestScanStop());
        withGap(dash, stopScan, 4);
        live = text("", 14); withGap(dash, live, 8);
        LinearLayout controls = card(all);
        controls.addView(title("全局设置", 17));
        enabled = toggle(controls, "启用小白条优化", (c, value) -> c.controls(value, c.autoEnabled, c.fallbackModeWithoutA11y, c.imeRestore));
        auto = toggle(controls, "自动识别底部栏", (c, value) -> c.controls(c.enabled, value, c.fallbackModeWithoutA11y, c.imeRestore));
        ime = toggle(controls, "键盘弹出时恢复正常", (c, value) -> c.controls(c.enabled, c.autoEnabled, c.fallbackModeWithoutA11y, value));
        fallback = button("", v -> chooseFallback()); withGap(controls, fallback, 4);
        withGap(all, title("应用配置", 20), 20);
        TextInputLayout searchBox = new TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        searchBox.setHint("搜索应用名称或包名"); searchBox.setEndIconMode(TextInputLayout.END_ICON_CLEAR_TEXT);
        TextInputEditText edit = new TextInputEditText(searchBox.getContext()); edit.setSingleLine();
        searchBox.addView(edit, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        withGap(all, searchBox, 8);
        edit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { query = s.toString().trim().toLowerCase(Locale.ROOT); filterApps(); }
            @Override public void afterTextChanged(Editable e) {}
        });
        ChipGroup chips = new ChipGroup(this); chips.setSingleSelection(true); chips.setSelectionRequired(true);
        Chip first = chip("全部"), manual = chip("已手动配置"), detected = chip("已自动识别");
        chips.addView(first); chips.addView(manual); chips.addView(detected); chips.check(first.getId());
        chips.setOnCheckedStateChangeListener((group, ids) -> {
            if (!ids.isEmpty()) filter = ids.get(0) == manual.getId() ? 1 : ids.get(0) == detected.getId() ? 2 : 0;
            filterApps();
        });
        all.addView(chips);
        Chip system = chip("显示系统应用");
        system.setOnCheckedChangeListener((v, checked) -> { showSystem = checked; filterApps(); });
        all.addView(system);
        count = text("正在读取应用列表…", 13); muted(count); all.addView(count);
        return all;
    }
    private void loadApps() {
        packageReader.execute(() -> {
            var pm = getPackageManager();
            List<App> apps = new ArrayList<>();
            List<ApplicationInfo> applications;
            try {
                applications = pm.getInstalledApplications(0);
            } catch (RuntimeException e) {
                main.post(() -> {
                    if (isDestroyed()) return;
                    loading = false;
                    loadFailed = true;
                    filterApps();
                    renderScan();
                });
                return;
            }
            for (ApplicationInfo info : applications) {
                if (Thread.currentThread().isInterrupted()) return;
                String label;
                try { label = pm.getApplicationLabel(info).toString(); } catch (RuntimeException e) { label = info.packageName; }
                boolean system = (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                boolean game = info.category == ApplicationInfo.CATEGORY_GAME || (info.flags & ApplicationInfo.FLAG_IS_GAME) != 0;
                boolean launchable = false, landscapeLauncher = false;
                if (!system) try {
                    var launch = pm.getLaunchIntentForPackage(info.packageName);
                    launchable = launch != null && launch.getComponent() != null;
                    if (launchable) {
                        var resolved = pm.resolveActivity(launch, 0);
                        landscapeLauncher = resolved != null && resolved.activityInfo != null
                                && ScanPolicy.isLandscapeOrientation(resolved.activityInfo.screenOrientation);
                    }
                } catch (RuntimeException ignored) { }
                apps.add(new App(info, label, system, launchable, game, landscapeLauncher));
            }
            Collator zh = Collator.getInstance(Locale.SIMPLIFIED_CHINESE);
            apps.sort((a,b) -> { int comp = zh.compare(a.label(), b.label()); return comp == 0 ? a.pkg().compareTo(b.pkg()) : comp; });
            List<ScanPolicy.Target> targets = new ArrayList<>();
            for (App app : apps) targets.add(new ScanPolicy.Target(app.pkg(), app.system(), app.launchable(),
                    app.game(), app.landscapeLauncher()));
            main.post(() -> {
                if (isDestroyed()) return;
                installed = apps;
                scanTargets = targets;
                loading = false;
                filterApps();
                renderScan();
            });
        });
    }
    private void reload() {
        if (isDestroyed() || status == null) return;
        try {
            ConfigStore.Snapshot snap = ConfigStore.read(this);
            RuntimeState next = ConfigStore.runtime(this);
            boolean changed = !revision.equals(snap.revision);
            boolean newDecision = !next.sameDecision(runtime);
            revision = snap.revision; config = snap.model; runtime = next;
            boolean active = runtime.activeNow(System.currentTimeMillis());
            status.setText(active ? "系统框架 Hook 已激活" : "尚未收到系统框架心跳");
            boolean authorized = ConfigStore.hasWritePermission(this);
            if (authorized && snap.needsSchemaMigration && !snap.revision.equals(migrationAttemptedRevision)) {
                migrationAttemptedRevision = snap.revision;
                var app = getApplicationContext();
                ConfigStore.APP_WRITER.execute(() -> {
                    try {
                        if (ConfigStore.persistSchemaMigration(app)) main.post(this::reload);
                    } catch (RuntimeException e) { android.util.Log.w("HyperBarOpt", "无法持久化配置迁移", e); }
                });
            }
            recoverScanConfigIfIdle();
            permission.setText(authorized ? "配置写入权限：已授权" : "配置写入权限：未授权");
            grant.setVisibility(authorized ? View.GONE : View.VISIBLE);
            renderScan();
            String self = "\n应用自检：" + (ModuleProbe.isSelfHooked() ? "已注入" : "未注入（此作用域可选）");
            if (!active) live.setText("请在 LSPosed 中勾选「系统框架」和「系统界面」并重启手机。" + self);
            else if (runtime.foregroundPkg.isEmpty()) live.setText("等待前台应用状态" + self);
            else live.setText("当前或最近前台：" + labelFor(runtime.foregroundPkg) + " · " + runtime.effectiveMode.label + "\n" + runtime.reason + self);
            binding = true;
            try {
                enabled.setChecked(config.enabled); auto.setChecked(config.autoEnabled); ime.setChecked(config.imeRestore);
                fallback.setText("未扫描应用默认策略：" + config.fallbackModeWithoutA11y.label);
            } finally { binding = false; }
            if (changed) filterApps(true);
            else if (newDecision && adapter != null && !shown.isEmpty()) adapter.notifyItemRangeChanged(1, shown.size());
        } catch (RuntimeException e) { status.setText("无法读取全局配置"); }
    }
    private void recoverScanConfigIfIdle() {
        if (restoringScanConfig || scanStarting || BatchScanState.current().running) return;
        if (!ConfigStore.hasTempScanDisabled(this)) {
            scanRestoreAttempted = false;
            return;
        }
        if (scanRestoreAttempted) return;
        restoringScanConfig = scanRestoreAttempted = true;
        var app = getApplicationContext();
        ConfigStore.APP_WRITER.execute(() -> {
            boolean restored;
            try { restored = BatchScanService.restoreIdleScanConfig(app); }
            catch (RuntimeException e) { restored = false; }
            boolean ok = restored;
            main.post(() -> {
                restoringScanConfig = false;
                if (isDestroyed()) return;
                reload();
                if (!ok) Toast.makeText(this, "未能恢复扫描前的模块状态，请检查写入权限后重新打开应用", Toast.LENGTH_LONG).show();
            });
        });
    }
    private String labelFor(String pkg) {
        try { var pm = getPackageManager(); return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString(); }
        catch (Exception e) { return pkg; }
    }
    private void filterApps() { filterApps(false); }
    private void filterApps(boolean rebindRows) {
        if (adapter == null) return;
        List<App> next = new ArrayList<>();
        for (App a : installed) {
            boolean manual = config.manualModes.containsKey(a.pkg());
            if (!showSystem && a.system() && !manual) continue;
            if (filter == 1 && !manual || filter == 2 && (manual || !config.autoCache.containsKey(a.pkg()))) continue;
            if (!query.isEmpty() && !a.label().toLowerCase(Locale.ROOT).contains(query) && !a.pkg().toLowerCase(Locale.ROOT).contains(query)) continue;
            next.add(a);
        }
        List<App> previous = shown;
        // Include the permanent header at position 0 in both snapshots.
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return previous.size() + 1; }
            @Override public int getNewListSize() { return next.size() + 1; }
            @Override public boolean areItemsTheSame(int oldPos, int newPos) {
                if (oldPos == 0 || newPos == 0) return oldPos == newPos;
                return previous.get(oldPos - 1).pkg().equals(next.get(newPos - 1).pkg());
            }
            @Override public boolean areContentsTheSame(int oldPos, int newPos) {
                return oldPos == 0 || (!rebindRows && previous.get(oldPos - 1) == next.get(newPos - 1));
            }
        }, false); // Filtering keeps the original sort order.
        shown = next;
        diff.dispatchUpdatesTo(adapter);
        count.setText(loading ? "正在读取应用列表…" : loadFailed ? "无法读取应用列表"
                : next.isEmpty() ? "没有符合条件的应用" : "共 " + next.size() + " 个应用");
    }
    private void renderScan() {
        BatchScanState state = BatchScanState.current();
        boolean busy = state.running || scanStarting;
        List<String> launchable = ScanPolicy.targets(scanTargets, config, false, false);
        int cached = 0;
        for (String pkg : launchable) if (config.autoCache.containsKey(pkg)) cached++;
        boolean detectorOn = ConfigStore.detectorEnabled(this);
        detector.setText((loading ? "底部栏识别：正在读取可启动用户应用…" : loadFailed ? "底部栏识别：无法读取应用列表"
                : "底部栏识别：已缓存 " + cached + " / " + launchable.size() + " 个可启动用户应用（平时无需开启无障碍）")
                + (detectorOn && !busy ? "\n检测到无障碍服务仍处于开启状态" : ""));
        closeDetector.setVisibility(detectorOn && !busy ? View.VISIBLE : View.GONE);
        closeDetector.setEnabled(!cleaningDetector);
        scanButton.setVisibility(busy ? View.GONE : View.VISIBLE);
        scanButton.setEnabled(!loading && !loadFailed && !launchable.isEmpty() && !cleaningDetector
                && !restoringScanConfig && permissionPackages == null);
        enabled.setEnabled(!busy && !restoringScanConfig);
        scanProgress.setVisibility(busy ? View.VISIBLE : View.GONE);
        scanProgress.setText(state.running ? "已完成 " + state.completed + "/" + state.total
                + (state.currentLabel.isEmpty() ? "" : " · " + state.currentLabel) + "\n" + state.stageText : "正在启动扫描…");
        stopScan.setVisibility(state.running ? View.VISIBLE : View.GONE);
        stopScan.setEnabled(!state.cancelling);
    }
    private void closeIdleDetector(boolean onlyIfTemporary) {
        if (cleaningDetector || scanStarting || BatchScanState.current().running) return;
        cleaningDetector = true;
        renderScan();
        var app = getApplicationContext();
        ConfigStore.APP_WRITER.execute(() -> {
            boolean ok;
            try { ok = BatchScanService.closeIdleDetector(app, onlyIfTemporary); }
            catch (RuntimeException e) { ok = false; }
            boolean closed = ok;
            main.post(() -> {
                cleaningDetector = false;
                if (isDestroyed()) return;
                reload();
                if (!closed || !onlyIfTemporary) Toast.makeText(this, closed ? "无障碍检测服务已关闭"
                        : "无障碍服务未能关闭，请检查 Root 授权或在系统设置中关闭", Toast.LENGTH_LONG).show();
            });
        });
    }
    private void chooseScan() {
        if (scanStarting || BatchScanState.current().running || cleaningDetector || restoringScanConfig) return;
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = column(20);
        body.addView(title("一键自动扫描适配", 21));
        withGap(body, text("逐个启动应用，临时开启无障碍检测。需要 Root；建议保持屏幕解锁，扫描时不要切换应用。", 14), 8);
        withGap(body, text("已自动排除横屏游戏/横屏应用；扫描期间会临时恢复系统默认状态检测，结束后自动还原。", 14), 6);
        withGap(body, text("逐个确认页面是否稳定；遇到隐私弹窗、登录页或未进入主页时保持系统默认。关闭「跳过已手动配置的应用」会清除被扫描应用的手动配置。", 14), 6);
        MaterialSwitch close = new MaterialSwitch(this), skip = new MaterialSwitch(this);
        close.setText("扫描完立即关闭应用（保留原最近任务与前台服务）");
        skip.setText("跳过已手动配置的应用");
        close.setChecked(true);
        skip.setChecked(true);
        withGap(body, close, 8);
        withGap(body, skip, 4);
        MaterialButton fresh = button("", v -> {
            dialog.dismiss();
            confirmPermissionsAndScan(ScanPolicy.targets(scanTargets, config, skip.isChecked(), true), close.isChecked(), skip.isChecked());
        });
        MaterialButton custom = button("自选应用扫描…", v -> {
            dialog.dismiss();
            chooseScanApps(ScanPolicy.targets(scanTargets, config, skip.isChecked(), false), close.isChecked(), skip.isChecked());
        });
        MaterialButton all = button("", v -> {
            dialog.dismiss();
            confirmPermissionsAndScan(ScanPolicy.targets(scanTargets, config, skip.isChecked(), false), close.isChecked(), skip.isChecked());
        });
        MaterialButton retry = button("", v -> {
            dialog.dismiss();
            confirmPermissionsAndScan(ScanPolicy.retryTargets(scanTargets, config, skip.isChecked()), close.isChecked(), skip.isChecked());
        });
        Runnable updateCounts = () -> {
            int n = ScanPolicy.targets(scanTargets, config, skip.isChecked(), true).size();
            int m = ScanPolicy.targets(scanTargets, config, skip.isChecked(), false).size();
            fresh.setText("仅扫描未识别的用户应用（" + n + " 个）\n推荐 · 支持断点续扫");
            all.setText("重新扫描全部用户应用（" + m + " 个）");
            fresh.setEnabled(n > 0);
            all.setEnabled(m > 0);
            custom.setEnabled(m > 0);
            int k = ScanPolicy.retryTargets(scanTargets, config, skip.isChecked()).size();
            retry.setText("重试未进入主页的应用（" + k + " 个）");
            retry.setEnabled(k > 0);
            retry.setVisibility(ScanPolicy.retryTargets(scanTargets, config, false).isEmpty() ? View.GONE : View.VISIBLE);
        };
        skip.setOnCheckedChangeListener((v, checked) -> updateCounts.run());
        updateCounts.run();
        withGap(body, fresh, 8);
        withGap(body, retry, 4);
        withGap(body, custom, 4);
        withGap(body, all, 4);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(body);
        dialog.setContentView(scroll);
        dialog.show();
    }
    private void chooseScanApps(List<String> targets, boolean closeApps, boolean skipManual) {
        var eligible = new java.util.HashSet<>(targets);
        List<App> apps = new ArrayList<>();
        for (App app : installed) if (eligible.contains(app.pkg())) apps.add(app);
        CharSequence[] labels = new CharSequence[apps.size()];
        boolean[] checked = new boolean[apps.size()];
        for (int i = 0; i < apps.size(); i++) labels[i] = apps.get(i).label() + "\n" + apps.get(i).pkg();
        var dialog = new MaterialAlertDialogBuilder(this).setTitle("自选应用扫描")
                .setMultiChoiceItems(labels, checked, (d, i, selected) -> {
                    checked[i] = selected;
                    boolean any = false;
                    for (boolean value : checked) any |= value;
                    ((androidx.appcompat.app.AlertDialog) d).getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(any);
                }).setNegativeButton("取消", null).setPositiveButton("开始扫描", (d, w) -> {
                    List<String> selected = new ArrayList<>();
                    for (int i = 0; i < apps.size(); i++) if (checked[i]) selected.add(apps.get(i).pkg());
                    confirmPermissionsAndScan(selected, closeApps, skipManual);
                }).show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(false);
    }
    private void confirmPermissionsAndScan(List<String> targets, boolean closeApps, boolean skipManual) {
        if (targets.isEmpty() || scanStarting || cleaningDetector || restoringScanConfig
                || permissionPackages != null || BatchScanState.current().running) return;
        ArrayList<String> packages = new ArrayList<>(targets);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            permissionPackages = packages;
            permissionCloseApps = closeApps;
            permissionSkipManual = skipManual;
            renderScan();
            Toast.makeText(this, "允许通知可查看进度并停止扫描；拒绝也能继续", Toast.LENGTH_SHORT).show();
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
        } else startScan(packages, closeApps, skipManual);
    }
    private void startScan(ArrayList<String> packages, boolean closeApps, boolean skipManual) {
        if (isDestroyed() || scanStarting || restoringScanConfig || BatchScanState.current().running) return;
        Intent intent = new Intent(this, BatchScanService.class).setAction(BatchScanService.ACTION_START)
                .putStringArrayListExtra(BatchScanService.EXTRA_PACKAGES, packages)
                .putExtra(BatchScanService.EXTRA_CLOSE_NEW_APPS, closeApps)
                .putExtra(BatchScanService.EXTRA_SKIP_MANUAL, skipManual);
        try {
            startForegroundService(intent);
            scanStarting = true;
        } catch (RuntimeException e) {
            Toast.makeText(this, "系统未允许启动扫描，请回到主界面后重试", Toast.LENGTH_LONG).show();
        }
        renderScan();
    }
    private void requestScanStop() {
        if (!BatchScanState.current().running) return;
        try { startService(new Intent(this, BatchScanService.class).setAction(BatchScanService.ACTION_STOP)); }
        catch (RuntimeException e) { Toast.makeText(this, "无法停止扫描，请重试", Toast.LENGTH_SHORT).show(); }
    }
    private void showScanSummary() {
        if (!resumed || isFinishing() || isDestroyed()) return;
        BatchScanState result = BatchScanState.takeSummary();
        if (result == null) return;
        StringBuilder message = new StringBuilder(result.stageText).append(" · 已完成 ").append(result.completed).append('/').append(result.total)
                .append("\n隐藏小白条：").append(result.hideBarCount)
                .append("\n隐藏白条背景：").append(result.transparentBgCount)
                .append("\n保持正常（已适配/SDK35+ 等）：").append(result.normalCount)
                .append("\n未检测或未进入主页（保持系统默认）：").append(result.keepDefaultCount);
        if (result.skippedCount > 0) message.append("\n跳过：").append(result.skippedCount);
        message.append('\n');
        if (result.detectorWasEnabled) message.append("无障碍检测服务在扫描前已开启，本次未更改；可在运行概览中关闭。");
        else if (result.detectorClosedCleanly) message.append("无障碍检测服务已自动关闭（或未开启）。");
        else message.append("无障碍检测服务未能确认关闭，请检查运行概览。");
        if (!result.error.isEmpty()) message.append("\n\n").append(result.error);
        List<BatchScanState.ItemResult> details = new ArrayList<>(result.results);
        details.sort(java.util.Comparator.comparingInt(item -> item.mode() == null ? 0 : item.keepDefault() ? 1 : 2));
        int limit = Math.min(8, details.size());
        for (int i = 0; i < limit; i++) {
            var item = details.get(i);
            message.append("\n\n").append(item.label()).append(" · ")
                    .append(item.mode() == null ? "跳过" : item.keepDefault() ? "保持系统默认" : item.mode().label)
                    .append('\n').append(item.detail());
        }
        if (details.size() > limit) message.append("\n\n另有 ").append(details.size() - limit).append(" 条结果。");
        new MaterialAlertDialogBuilder(this).setTitle("自动扫描完成").setMessage(message).setPositiveButton("关闭", null).show();
    }
    private void chooseFallback() {
        Mode[] choices = {Mode.TRANSPARENT_BG, Mode.HIDE_BAR, Mode.NORMAL};
        int selected = java.util.Arrays.asList(choices).indexOf(config.fallbackModeWithoutA11y);
        new MaterialAlertDialogBuilder(this).setTitle("未扫描应用默认策略")
                .setSingleChoiceItems(new String[]{choices[0].label, choices[1].label, choices[2].label}, selected, (d, i) -> {
                    d.dismiss(); mutate(c -> c.controls(c.enabled, c.autoEnabled, choices[i], c.imeRestore));
                }).setNegativeButton("取消", null).show();
    }
    private void chooseMode(App app) {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout body = column(20);
        body.addView(title(app.label(), 21));
        TextView p = text(app.pkg(), 13); muted(p); withGap(body, p, 2);
        Mode current = config.configuredMode(app.pkg());
        for (Mode choice : Mode.values()) {
            MaterialButton action = button(choice.label + (current == choice ? "（当前）" : ""), v -> {
                dialog.dismiss(); mutate(c -> c.withMode(app.pkg(), choice));
            });
            withGap(body, action, 4);
        }
        dialog.setContentView(body); dialog.show();
    }
    private void instructions() {
        new MaterialAlertDialogBuilder(this).setTitle("使用说明").setMessage("在 LSPosed 中启用本模块，勾选系统框架和系统界面，然后重启一次。使用全面屏手势导航，并授权写入系统设置。\n\n点击「一键自动扫描适配」，授予 Root 后，模块会逐个启动目标应用，并仅在扫描期间临时启用无障碍。扫描可随时停止，已保存的结果可用于断点续扫。平时无需常驻无障碍；若仍显示开启，请点「立即关闭无障碍服务」。服务分析组件结构和位置，仅在内存中匹配首次打开的门禁关键词，不保存或上传界面文本；通过协议或登录后，可重试未进入主页的应用。\n\n在控制中心编辑并添加「小白条模式」，点击后切换当前或最近前台应用的配置。锁屏、分屏和三键导航不做优化。")
                .setPositiveButton("关闭", null).show();
    }
    private void mutate(UnaryOperator<ConfigModel> change) { perform(() -> ConfigStore.mutate(this, change), "配置已保存"); }
    private void perform(BooleanSupplier action, String success) {
        if (writing) { reload(); Toast.makeText(this, "正在保存，请稍候", Toast.LENGTH_SHORT).show(); return; }
        writing = true;
        ConfigStore.APP_WRITER.execute(() -> {
            boolean ok;
            try { ok = action.getAsBoolean(); } catch (RuntimeException e) { ok = false; }
            boolean saved = ok;
            main.post(() -> {
                writing = false;
                if (isDestroyed()) return;
                reload(); Toast.makeText(this, saved ? success : "操作未完成，请检查 Root 授权或系统写入权限", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private class Apps extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @Override public int getItemCount() { return shown.size() + 1; }
        @Override public int getItemViewType(int position) { return position == 0 ? 0 : 1; }
        @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup group, int kind) {
            if (kind == 0) return new RecyclerView.ViewHolder(header) {};
            return new Row();
        }
        @Override public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            if (holder instanceof Row row) row.bind(shown.get(position - 1));
        }
    }
    private final class Row extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name, pkg, badge, detail;
        Row() {
            super(new MaterialCardView(MainActivity.this));
            MaterialCardView card = (MaterialCardView) itemView;
            card.setCardElevation(0); card.setRadius(dp(16)); card.setStrokeWidth(dp(1));
            card.setStrokeColor(color(com.google.android.material.R.attr.colorOutlineVariant));
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(-1, -2);
            lp.setMargins(dp(16), dp(4), dp(16), dp(4)); card.setLayoutParams(lp);
            LinearLayout row = new LinearLayout(MainActivity.this); row.setGravity(Gravity.TOP); row.setPadding(dp(12), dp(12), dp(12), dp(12));
            card.addView(row);
            icon = new ImageView(MainActivity.this); row.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));
            LinearLayout lines = column(0);
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(0, -2, 1); rl.setMarginStart(dp(12)); row.addView(lines, rl);
            name = title("", 16); lines.addView(name);
            pkg = text("", 12); muted(pkg); lines.addView(pkg);
            badge = text("", 12); badge.setPadding(dp(8), dp(3), dp(8), dp(3));
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-2, -2); bl.topMargin = dp(5); lines.addView(badge, bl);
            detail = text("", 12); muted(detail); withGap(lines, detail, 4);
        }
        void bind(App a) {
            try { icon.setImageDrawable(a.info().loadIcon(getPackageManager())); } catch (RuntimeException e) { icon.setImageResource(R.mipmap.ic_launcher); }
            name.setText(a.label()); pkg.setText(a.pkg());
            Mode manual = config.configuredMode(a.pkg());
            ConfigModel.AutoCacheEntry cached = config.autoCache.get(a.pkg());
            boolean keepDefault = cached != null && cached.keepDefault;
            boolean current = runtime.matches(a.pkg(), System.currentTimeMillis()) && revision.equals(runtime.configRevision);
            var preview = ScanPolicy.preview(config, a.pkg(), a.info().targetSdkVersion);
            Mode display = keepDefault ? Mode.NORMAL : manual != Mode.AUTO ? manual : current ? runtime.effectiveMode : preview.mode;
            badge.setText((keepDefault || manual == Mode.AUTO ? "自动 · " : "手动 · ") + (display == Mode.TRANSPARENT_BG ? "隐藏背景" : display == Mode.NORMAL ? "正常" : display.label));
            int bg = display == Mode.HIDE_BAR ? com.google.android.material.R.attr.colorTertiaryContainer : display == Mode.TRANSPARENT_BG ? com.google.android.material.R.attr.colorPrimaryContainer : com.google.android.material.R.attr.colorSecondaryContainer;
            int fg = display == Mode.HIDE_BAR ? com.google.android.material.R.attr.colorOnTertiaryContainer : display == Mode.TRANSPARENT_BG ? com.google.android.material.R.attr.colorOnPrimaryContainer : com.google.android.material.R.attr.colorOnSecondaryContainer;
            android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
            shape.setCornerRadius(dp(12)); shape.setColor(color(bg)); badge.setBackground(shape); badge.setTextColor(color(fg));
            String reason = keepDefault ? preview.reason : current ? runtime.reason : manual != Mode.AUTO ? "手动指定" : "预判：" + preview.reason;
            detail.setText(reason + (cached == null || cached.detail.isEmpty() ? "" : " · " + cached.detail));
            itemView.setOnClickListener(v -> chooseMode(a));
        }
    }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private int color(int attr) { return MaterialColors.getColor(this, attr, 0xff52638b); }
    private void muted(TextView v) { v.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant)); }
    private TextView text(String s, int sp) { TextView t = new TextView(this); t.setText(s); t.setTextSize(sp); return t; }
    private TextView title(String s, int sp) { TextView t = text(s, sp); t.setTypeface(null, Typeface.BOLD); return t; }
    private LinearLayout column(int padding) {
        LinearLayout c = new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(padding), dp(padding), dp(padding), dp(padding)); return c;
    }
    private void withGap(LinearLayout parent, View child, int gap) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.topMargin = dp(gap); parent.addView(child, p);
    }
    private LinearLayout card(LinearLayout parent) {
        MaterialCardView card = new MaterialCardView(this); card.setCardElevation(0); card.setRadius(dp(20));
        card.setStrokeWidth(dp(1)); card.setStrokeColor(color(com.google.android.material.R.attr.colorOutlineVariant));
        LinearLayout content = column(16); card.addView(content); withGap(parent, card, 12); return content;
    }
    private MaterialButton button(String label, View.OnClickListener listener) {
        MaterialButton b = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        b.setText(label); b.setOnClickListener(listener); return b;
    }
    private Chip chip(String label) { Chip c = new Chip(this); c.setId(View.generateViewId()); c.setText(label); c.setCheckable(true); return c; }
    private interface ToggleChange { ConfigModel apply(ConfigModel c, boolean checked); }
    private MaterialSwitch toggle(LinearLayout parent, String label, ToggleChange change) {
        MaterialSwitch sw = new MaterialSwitch(this); sw.setText(label); sw.setMinHeight(dp(48));
        sw.setOnCheckedChangeListener((v, checked) -> { if (!binding) mutate(c -> change.apply(c, checked)); });
        parent.addView(sw, new LinearLayout.LayoutParams(-1, -2)); return sw;
    }
}
