package io.hyperbar.opt.core;

import org.json.JSONException;
import org.json.JSONObject;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ConfigModel {
    public static final int SCHEMA_VERSION = 2;

    public enum Mode {
        AUTO("自动识别"), HIDE_BAR("隐藏小白条"), TRANSPARENT_BG("隐藏白条背景"), NORMAL("保持正常");
        public final String label;
        Mode(String label) { this.label = label; }
        public static Mode parse(String value, Mode fallback) {
            try { return valueOf(value); } catch (RuntimeException e) { return fallback; }
        }
        public Mode next() { return values()[(ordinal() + 1) % values().length]; }
    }

    public static final class AutoCacheEntry {
        public final boolean hasBottomTabBar;
        public final boolean keepDefault;
        public final long detectedAt;
        public final String detail;
        public final Boolean windowAdapted, navHiddenByApp;
        public AutoCacheEntry(boolean hasBottomTabBar, long detectedAt, String detail) {
            this(hasBottomTabBar, detectedAt, detail, null, null);
        }
        public AutoCacheEntry(boolean hasBottomTabBar, long detectedAt, String detail,
                              Boolean windowAdapted, Boolean navHiddenByApp) {
            this(hasBottomTabBar, detectedAt, detail, windowAdapted, navHiddenByApp, false);
        }
        public AutoCacheEntry(boolean hasBottomTabBar, long detectedAt, String detail,
                              Boolean windowAdapted, Boolean navHiddenByApp, boolean keepDefault) {
            this.hasBottomTabBar = hasBottomTabBar;
            this.keepDefault = keepDefault;
            this.detectedAt = detectedAt;
            this.detail = detail == null ? "" : detail;
            this.windowAdapted = windowAdapted;
            this.navHiddenByApp = navHiddenByApp;
        }
    }

    public final int schemaVersion;
    public final boolean enabled, autoEnabled, imeRestore;
    public final Mode fallbackModeWithoutA11y;
    public final Map<String, Mode> manualModes;
    public final Map<String, AutoCacheEntry> autoCache;

    private ConfigModel(int schemaVersion, boolean enabled, boolean autoEnabled, Mode fallback, boolean imeRestore,
                        Map<String, Mode> manual, Map<String, AutoCacheEntry> cache) {
        this.schemaVersion = schemaVersion;
        this.enabled = enabled;
        this.autoEnabled = autoEnabled;
        this.imeRestore = imeRestore;
        this.fallbackModeWithoutA11y = fallback == null || fallback == Mode.AUTO ? Mode.NORMAL : fallback;
        Map<String, Mode> cleaned = new LinkedHashMap<>();
        manual.forEach((pkg, mode) -> { if (pkg != null && !pkg.isEmpty() && mode != null && mode != Mode.AUTO) cleaned.put(pkg, mode); });
        this.manualModes = Collections.unmodifiableMap(cleaned);
        this.autoCache = Collections.unmodifiableMap(new LinkedHashMap<>(cache));
    }

    public static ConfigModel defaults() {
        return new ConfigModel(SCHEMA_VERSION, true, true, Mode.NORMAL, true, Collections.emptyMap(), Collections.emptyMap());
    }

    public Mode configuredMode(String pkg) { return manualModes.getOrDefault(pkg, Mode.AUTO); }
    public ConfigModel controls(boolean enabled, boolean autoEnabled, Mode fallback, boolean imeRestore) {
        return new ConfigModel(schemaVersion, enabled, autoEnabled, fallback, imeRestore, manualModes, autoCache);
    }
    public ConfigModel withMode(String pkg, Mode mode) {
        Map<String, Mode> next = new LinkedHashMap<>(manualModes);
        if (mode == Mode.AUTO) next.remove(pkg); else next.put(pkg, mode);
        return new ConfigModel(schemaVersion, enabled, autoEnabled, fallbackModeWithoutA11y, imeRestore, next, autoCache);
    }
    public ConfigModel withCache(String pkg, AutoCacheEntry entry) {
        Map<String, AutoCacheEntry> next = new LinkedHashMap<>(autoCache);
        next.put(pkg, entry);
        return new ConfigModel(schemaVersion, enabled, autoEnabled, fallbackModeWithoutA11y, imeRestore, manualModes, next);
    }
    public ConfigModel withoutCache(String pkg) {
        if (!autoCache.containsKey(pkg)) return this;
        Map<String, AutoCacheEntry> next = new LinkedHashMap<>(autoCache);
        next.remove(pkg);
        return new ConfigModel(schemaVersion, enabled, autoEnabled, fallbackModeWithoutA11y, imeRestore, manualModes, next);
    }
    public ConfigModel clearCache() {
        return new ConfigModel(schemaVersion, enabled, autoEnabled, fallbackModeWithoutA11y, imeRestore, manualModes, Collections.emptyMap());
    }

    static boolean needsSchemaMigration(String input) {
        if (input == null || input.isEmpty()) return false;
        try { return new JSONObject(input).optInt("schemaVersion", 1) < SCHEMA_VERSION; }
        catch (JSONException e) { return false; }
    }

    public static ConfigModel fromJson(String input) {
        if (input == null || input.isEmpty()) return defaults();
        try {
            JSONObject json = new JSONObject(input);
            Map<String, Mode> manual = new LinkedHashMap<>();
            JSONObject m = json.optJSONObject("manualModes");
            if (m != null) for (Iterator<String> it = m.keys(); it.hasNext();) {
                String pkg = it.next();
                Mode mode = Mode.parse(m.optString(pkg), Mode.AUTO);
                if (mode != Mode.AUTO) manual.put(pkg, mode);
            }
            Map<String, AutoCacheEntry> cache = new LinkedHashMap<>();
            JSONObject a = json.optJSONObject("autoCache");
            if (a != null) for (Iterator<String> it = a.keys(); it.hasNext();) {
                String pkg = it.next();
                JSONObject entry = a.optJSONObject(pkg);
                if (entry != null && entry.opt("hasBottomTabBar") instanceof Boolean) {
                    cache.put(pkg, new AutoCacheEntry(entry.optBoolean("hasBottomTabBar"),
                            entry.optLong("detectedAt", 0), entry.optString("detail", ""),
                            optionalBoolean(entry, "windowAdapted"), optionalBoolean(entry, "navHiddenByApp"),
                            Boolean.TRUE.equals(optionalBoolean(entry, "keepDefault"))));
                }
            }
            int parsedSchema = json.optInt("schemaVersion", 1);
            Mode fallback = parsedSchema < SCHEMA_VERSION ? Mode.NORMAL
                    : Mode.parse(json.optString("fallbackModeWithoutA11y"), Mode.NORMAL);
            return new ConfigModel(Math.max(parsedSchema, SCHEMA_VERSION), json.optBoolean("enabled", true),
                    json.optBoolean("autoEnabled", true), fallback, json.optBoolean("imeRestore", true), manual, cache);
        } catch (JSONException e) { return defaults(); }
    }

    private static Boolean optionalBoolean(JSONObject json, String key) {
        return json.opt(key) instanceof Boolean value ? value : null;
    }

    public String toJson() {
        try {
            JSONObject m = new JSONObject(), a = new JSONObject();
            for (Map.Entry<String, Mode> e : manualModes.entrySet()) m.put(e.getKey(), e.getValue().name());
            for (Map.Entry<String, AutoCacheEntry> e : autoCache.entrySet()) {
                AutoCacheEntry v = e.getValue();
                JSONObject entry = new JSONObject().put("hasBottomTabBar", v.hasBottomTabBar)
                        .put("detectedAt", v.detectedAt).put("detail", v.detail);
                if (v.windowAdapted != null) entry.put("windowAdapted", v.windowAdapted);
                if (v.navHiddenByApp != null) entry.put("navHiddenByApp", v.navHiddenByApp);
                if (v.keepDefault) entry.put("keepDefault", true);
                a.put(e.getKey(), entry);
            }
            return new JSONObject().put("schemaVersion", schemaVersion).put("enabled", enabled).put("autoEnabled", autoEnabled)
                    .put("fallbackModeWithoutA11y", fallbackModeWithoutA11y.name()).put("imeRestore", imeRestore)
                    .put("manualModes", m).put("autoCache", a).toString();
        } catch (JSONException e) { throw new IllegalStateException(e); }
    }
}
