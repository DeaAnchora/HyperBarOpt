package io.hyperbar.opt.core;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.Uri;
import android.provider.Settings;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

public final class ConfigStore {
    public static final String KEY_CONFIG = "hyperbar_opt_config", KEY_RUNTIME = "hyperbar_opt_runtime";
    public static final Uri CONFIG_URI = Settings.Global.getUriFor(KEY_CONFIG), RUNTIME_URI = Settings.Global.getUriFor(KEY_RUNTIME);
    public static final String DETECTOR = "io.hyperbar.opt.detect.BottomBarDetectorService";
    private static final String TEMP_SCAN_PREV_ENABLED = "temp_scan_prev_enabled";
    public static final ExecutorService APP_WRITER = Executors.newSingleThreadExecutor(r -> new Thread(r, "HyperBarOpt-config"));
    private ConfigStore() {}

    public static final class Snapshot {
        public final ConfigModel model;
        public final String revision;
        public final boolean needsSchemaMigration;
        Snapshot(String raw) {
            model = ConfigModel.fromJson(raw);
            revision = raw == null ? "default" : raw.length() + ":" + Integer.toHexString(raw.hashCode());
            needsSchemaMigration = ConfigModel.needsSchemaMigration(raw);
        }
    }
    // Activity and tile already poll; a restricted provider must not crash either component.
    public static boolean observeAppSettings(Context c, ContentObserver observer) {
        var resolver = c.getContentResolver();
        boolean registered = false;
        try {
            resolver.registerContentObserver(CONFIG_URI, false, observer);
            registered = true;
            resolver.registerContentObserver(RUNTIME_URI, false, observer);
            return true;
        } catch (SecurityException | IllegalArgumentException e) {
            if (registered) resolver.unregisterContentObserver(observer);
            Log.w("HyperBarOpt", "无法监听配置变更，将定时刷新", e);
            return false;
        }
    }
    public static Snapshot read(Context c) { return new Snapshot(Settings.Global.getString(c.getContentResolver(), KEY_CONFIG)); }
    public static RuntimeState runtime(Context c) { return RuntimeState.fromJson(Settings.Global.getString(c.getContentResolver(), KEY_RUNTIME)); }
    public static boolean writeRuntime(Context c, RuntimeState runtime) {
        return Settings.Global.putString(c.getContentResolver(), KEY_RUNTIME, runtime.toJson());
    }
    /** Re-read under the write lock: never overwrite a newer user edit or ask for Root here. */
    public static synchronized boolean persistSchemaMigration(Context c) {
        if (!hasWritePermission(c)) return false;
        Snapshot snap = read(c);
        return !snap.needsSchemaMigration
                || Settings.Global.putString(c.getContentResolver(), KEY_CONFIG, snap.model.toJson());
    }

    // Activity, scanner and tile share the same read-modify-write lock.
    public static synchronized boolean mutate(Context c, UnaryOperator<ConfigModel> change) {
        Snapshot snap = read(c);
        ConfigModel before = snap.model;
        ConfigModel after = change.apply(before);
        if (before == after && !snap.needsSchemaMigration) return true;
        String json = after.toJson();
        if (!snap.needsSchemaMigration && json.equals(before.toJson())) return true;
        try {
            if (Settings.Global.putString(c.getContentResolver(), KEY_CONFIG, json)) return true;
        } catch (SecurityException denied) { /* Fallback is scoped to this setting. */ }
        return rootCommand("settings put global " + KEY_CONFIG + " " + shellQuote(json), 20);
    }
    public static String shellQuote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }
    public static boolean hasWritePermission(Context c) {
        return c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }
    public static boolean grantWithRoot(Context c) {
        return rootCommand("pm grant " + shellQuote(c.getPackageName()) + " android.permission.WRITE_SECURE_SETTINGS", 20);
    }
    public static boolean detectorEnabled(Context c) {
        ComponentName detector = new ComponentName(c.getPackageName(), DETECTOR);
        for (String service : enabledServices(c)) {
            if (detector.equals(ComponentName.unflattenFromString(service))) return true;
        }
        return false;
    }
    private static String[] enabledServices(Context c) {
        String current = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return current == null ? new String[0] : current.split(":");
    }
    public static boolean enableDetectorWithRoot(Context c) {
        Set<String> services = new LinkedHashSet<>();
        ComponentName component = new ComponentName(c.getPackageName(), DETECTOR);
        for (String s : enabledServices(c)) {
            if (!s.isEmpty() && !component.equals(ComponentName.unflattenFromString(s))) services.add(s);
        }
        services.add(component.flattenToString());
        return rootCommand("settings --user current put secure enabled_accessibility_services " + shellQuote(String.join(":", services))
                + " && settings --user current put secure accessibility_enabled 1", 10);
    }
    public static boolean disableDetectorWithRoot(Context c) {
        ComponentName component = new ComponentName(c.getPackageName(), DETECTOR);
        var remaining = new java.util.ArrayList<String>();
        boolean removed = false;
        for (String s : enabledServices(c)) {
            if (component.equals(ComponentName.unflattenFromString(s))) removed = true;
            else if (!s.isEmpty()) remaining.add(s);
        }
        if (!removed) return true;
        String command = remaining.isEmpty()
                ? "settings --user current delete secure enabled_accessibility_services && settings --user current put secure accessibility_enabled 0"
                : "settings --user current put secure enabled_accessibility_services " + shellQuote(String.join(":", remaining));
        return rootCommand(command, 8);
    }
    public static boolean tempDetectorActive(Context c) {
        return c.getSharedPreferences("scan", Context.MODE_PRIVATE).getBoolean("temp_a11y_active", false);
    }
    public static boolean setTempDetectorActive(Context c, boolean active) {
        // Persist before touching secure settings so a process death can be recovered.
        return c.getSharedPreferences("scan", Context.MODE_PRIVATE).edit().putBoolean("temp_a11y_active", active).commit();
    }
    public static boolean saveTempScanDisabled(Context c, boolean prevEnabled) {
        return c.getSharedPreferences("scan", Context.MODE_PRIVATE).edit()
                .putBoolean(TEMP_SCAN_PREV_ENABLED, prevEnabled).commit();
    }
    public static boolean hasTempScanDisabled(Context c) {
        return c.getSharedPreferences("scan", Context.MODE_PRIVATE).contains(TEMP_SCAN_PREV_ENABLED);
    }
    public static boolean consumeTempScanPrevEnabled(Context c) {
        var prefs = c.getSharedPreferences("scan", Context.MODE_PRIVATE);
        boolean prevEnabled = prefs.getBoolean(TEMP_SCAN_PREV_ENABLED, false);
        if (!prefs.edit().remove(TEMP_SCAN_PREV_ENABLED).commit()) {
            // Keep the recovery marker visible in-process too if the disk write failed.
            saveTempScanDisabled(c, prevEnabled);
            throw new IllegalStateException("无法清除扫描恢复标记");
        }
        return prevEnabled;
    }
    public static synchronized boolean restoreTempScanEnabled(Context c) {
        if (!hasTempScanDisabled(c)) return true;
        boolean prevEnabled = c.getSharedPreferences("scan", Context.MODE_PRIVATE)
                .getBoolean(TEMP_SCAN_PREV_ENABLED, false);
        if (!mutate(c, fresh -> fresh.enabled == prevEnabled ? fresh
                : fresh.controls(prevEnabled, fresh.autoEnabled, fresh.fallbackModeWithoutA11y, fresh.imeRestore))) return false;
        // Clear only after a successful restore so dashboard recovery can retry after a failure.
        consumeTempScanPrevEnabled(c);
        return true;
    }
    public static boolean hasRoot() {
        String output = rootOutput("id", 12);
        return output != null && output.trim().matches("(?s)^uid=0(?:\\(|\\s|$).*");
    }
    public static boolean rootCommand(String cmd, int timeoutSec) {
        return runRoot(cmd, timeoutSec, false) != null;
    }
    /** Returns stdout on success, or null on failure/timeout (an empty stdout is valid). */
    public static String rootOutput(String cmd, int timeoutSec) {
        return runRoot(cmd, timeoutSec, true);
    }
    private static String runRoot(String cmd, int timeoutSec, boolean capture) {
        Process process = null;
        Thread reader = null;
        File discard = new File("/dev/null");
        try {
            ProcessBuilder builder = new ProcessBuilder("su", "-c", cmd).redirectError(discard);
            if (!capture) builder.redirectOutput(discard);
            Process child = process = builder.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSec);
            var output = new java.util.concurrent.atomic.AtomicReference<String>();
            if (capture) {
                reader = new Thread(() -> {
                    try (var input = child.getInputStream(); var bytes = new ByteArrayOutputStream()) {
                        byte[] buffer = new byte[4096];
                        for (int n; (n = input.read(buffer)) != -1;) {
                            if (bytes.size() + n > 1_048_576) return;
                            bytes.write(buffer, 0, n);
                        }
                        output.set(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
                    } catch (IOException ignored) { }
                }, "HyperBarOpt-root-stdout");
                reader.setDaemon(true);
                reader.start();
            }
            if (!child.waitFor(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS) || child.exitValue() != 0) return null;
            if (!capture) return "";
            if (reader.isAlive()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) return null;
                TimeUnit.NANOSECONDS.timedJoin(reader, remaining);
            }
            return reader.isAlive() ? null : output.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); return null;
        } catch (IOException | SecurityException e) { return null; }
        finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            if (reader != null && reader.isAlive()) reader.interrupt();
        }
    }
}
