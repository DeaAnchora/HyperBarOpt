package io.hyperbar.opt.core;

import org.junit.Test;
import static org.junit.Assert.*;
import static io.hyperbar.opt.core.ConfigModel.Mode;

public class ConfigModelTest {
    @Test public void roundTripPreservesAllConfigurationFieldsAndQuotedText() {
        String detail = "底栏 '发现' \"排行\"\n下一行\\path";
        ConfigModel original = ConfigModel.defaults().controls(false, false, Mode.HIDE_BAR, false)
                .withMode("test.one", Mode.NORMAL).withMode("test.two", Mode.TRANSPARENT_BG)
                .withCache("test.one", new ConfigModel.AutoCacheEntry(true, 1_900_000_000_001L, detail))
                .withCache("test.two", new ConfigModel.AutoCacheEntry(false, 20, "未检测到"));
        ConfigModel parsed = ConfigModel.fromJson(original.toJson());
        assertEquals(2, parsed.schemaVersion);
        assertFalse(parsed.enabled); assertFalse(parsed.autoEnabled); assertFalse(parsed.imeRestore);
        assertEquals(Mode.HIDE_BAR, parsed.fallbackModeWithoutA11y);
        assertEquals(original.manualModes, parsed.manualModes);
        assertTrue(parsed.autoCache.get("test.one").hasBottomTabBar);
        assertFalse(parsed.autoCache.get("test.two").hasBottomTabBar);
        assertEquals(1_900_000_000_001L, parsed.autoCache.get("test.one").detectedAt);
        assertEquals(detail, parsed.autoCache.get("test.one").detail);
    }
    @Test public void optionalWindowFlagsRoundTripIncludingFalseAndPartialEntries() throws Exception {
        ConfigModel config = ConfigModel.defaults()
                .withCache("both", new ConfigModel.AutoCacheEntry(true, 1, "", false, true))
                .withCache("partial", new ConfigModel.AutoCacheEntry(false, 2, "", true, null));
        var json = new org.json.JSONObject(config.toJson()).getJSONObject("autoCache");
        assertFalse(json.getJSONObject("both").getBoolean("windowAdapted"));
        assertTrue(json.getJSONObject("both").getBoolean("navHiddenByApp"));
        assertFalse(json.getJSONObject("partial").has("navHiddenByApp"));
        ConfigModel restored = ConfigModel.fromJson(config.toJson());
        assertEquals(Boolean.FALSE, restored.autoCache.get("both").windowAdapted);
        assertEquals(Boolean.TRUE, restored.autoCache.get("both").navHiddenByApp);
        assertEquals(Boolean.TRUE, restored.autoCache.get("partial").windowAdapted);
        assertNull(restored.autoCache.get("partial").navHiddenByApp);
    }
    @Test public void legacyAndInvalidWindowFlagsRemainUnknown() throws Exception {
        String json = "{\"autoCache\":{\"legacy\":{\"hasBottomTabBar\":true,\"detectedAt\":7},"
                + "\"invalid\":{\"hasBottomTabBar\":false,\"windowAdapted\":\"true\",\"navHiddenByApp\":null}}}";
        ConfigModel config = ConfigModel.fromJson(json);
        assertTrue(config.autoCache.get("legacy").hasBottomTabBar);
        assertEquals(7, config.autoCache.get("legacy").detectedAt);
        for (var entry : config.autoCache.values()) {
            assertNull(entry.windowAdapted);
            assertNull(entry.navHiddenByApp);
            assertFalse(entry.keepDefault);
        }
        var saved = new org.json.JSONObject(config.toJson()).getJSONObject("autoCache");
        assertFalse(saved.getJSONObject("legacy").has("windowAdapted"));
        assertFalse(saved.getJSONObject("legacy").has("navHiddenByApp"));
    }
    @Test public void keepDefaultRoundTripsAndOnlyTrueIsSerialized() throws Exception {
        var config = ConfigModel.defaults()
                .withCache("blocked", new ConfigModel.AutoCacheEntry(false, 3, "弹出隐私或用户协议窗口", null, null, true))
                .withCache("three", new ConfigModel.AutoCacheEntry(true, 4, ""))
                .withCache("five", new ConfigModel.AutoCacheEntry(false, 5, "", false, true))
                .withCache("six", new ConfigModel.AutoCacheEntry(false, 6, "", false, false, false));
        var json = new org.json.JSONObject(config.toJson());
        var cache = json.getJSONObject("autoCache");
        assertEquals(Boolean.TRUE, cache.getJSONObject("blocked").get("keepDefault"));
        for (String pkg : new String[]{"three", "five", "six"}) {
            assertFalse(config.autoCache.get(pkg).keepDefault);
            assertFalse(cache.getJSONObject(pkg).has("keepDefault"));
        }
        cache.getJSONObject("three").put("keepDefault", false);
        cache.getJSONObject("five").put("keepDefault", "true");
        var restored = ConfigModel.fromJson(json.toString()).autoCache;
        assertTrue(restored.get("blocked").keepDefault);
        assertEquals("弹出隐私或用户协议窗口", restored.get("blocked").detail);
        assertFalse(restored.get("three").keepDefault);
        assertFalse(restored.get("five").keepDefault);
    }
    @Test public void legacyFallbackMigratesButKeepsManualModesAndCache() throws Exception {
        String json = """
                {"enabled":false,"autoEnabled":false,"imeRestore":false,"fallbackModeWithoutA11y":"TRANSPARENT_BG",
                 "manualModes":{"example.manual":"HIDE_BAR"},
                 "autoCache":{"example.cached":{"hasBottomTabBar":true,"detectedAt":7,"windowAdapted":true,"detail":"检查结果"}}}
                """;
        assertTrue(ConfigModel.needsSchemaMigration(json));
        ConfigModel migrated = ConfigModel.fromJson(json);
        assertEquals(2, migrated.schemaVersion);
        assertEquals(Mode.NORMAL, migrated.fallbackModeWithoutA11y);
        assertFalse(migrated.enabled || migrated.autoEnabled || migrated.imeRestore);
        assertEquals(Mode.HIDE_BAR, migrated.configuredMode("example.manual"));
        var cache = migrated.autoCache.get("example.cached");
        assertTrue(cache.hasBottomTabBar);
        assertEquals(7, cache.detectedAt);
        assertEquals(Boolean.TRUE, cache.windowAdapted);
        assertEquals("检查结果", cache.detail);
        String saved = migrated.toJson();
        assertEquals(2, new org.json.JSONObject(saved).getInt("schemaVersion"));
        assertFalse(ConfigModel.needsSchemaMigration(saved));
        assertEquals(Mode.NORMAL, ConfigModel.fromJson(saved).fallbackModeWithoutA11y);
        assertTrue(ConfigModel.needsSchemaMigration("{\"schemaVersion\":1}"));
    }
    @Test public void defaultsAreNormalAndCurrentOrNewerExplicitFallbackIsPreserved() {
        assertEquals(2, ConfigModel.defaults().schemaVersion);
        assertEquals(Mode.NORMAL, ConfigModel.defaults().fallbackModeWithoutA11y);
        for (int version : new int[]{2, 3}) {
            String json = "{\"schemaVersion\":" + version + ",\"fallbackModeWithoutA11y\":\"TRANSPARENT_BG\"}";
            assertFalse(ConfigModel.needsSchemaMigration(json));
            ConfigModel parsed = ConfigModel.fromJson(json);
            assertEquals(version, parsed.schemaVersion);
            assertEquals(Mode.TRANSPARENT_BG, parsed.fallbackModeWithoutA11y);
            assertEquals(version, parsed.clearCache().withMode("app", Mode.HIDE_BAR).schemaVersion);
            ConfigModel edited = parsed.controls(true, true, Mode.HIDE_BAR, true);
            assertEquals(Mode.HIDE_BAR, ConfigModel.fromJson(edited.toJson()).fallbackModeWithoutA11y);
        }
    }
    @Test public void withoutCacheOnlyRemovesRequestedEntryAndLeavesManualOverrides() {
        var entry = new ConfigModel.AutoCacheEntry(false, 12, "");
        var before = ConfigModel.defaults().withMode("target", Mode.HIDE_BAR)
                .withCache("target", entry).withCache("other", entry);
        var after = before.withoutCache("target");
        assertEquals(java.util.Map.of("other", entry), after.autoCache);
        assertEquals(Mode.HIDE_BAR, after.configuredMode("target"));
        assertSame(after, after.withoutCache("target"));
        assertTrue(before.autoCache.containsKey("target"));
    }
    @Test public void malformedOrMissingJsonReturnsDefaults() {
        for (String input : new String[]{null, "", "[", "{}"}) {
            ConfigModel parsed = ConfigModel.fromJson(input);
            assertTrue(parsed.enabled && parsed.autoEnabled && parsed.imeRestore);
            assertEquals(Mode.NORMAL, parsed.fallbackModeWithoutA11y);
            assertTrue(parsed.manualModes.isEmpty() && parsed.autoCache.isEmpty());
        }
    }
    @Test public void invalidModesAndMalformedCacheEntriesAreIgnored() {
        ConfigModel parsed = ConfigModel.fromJson("{\"fallbackModeWithoutA11y\":\"AUTO\",\"manualModes\":{\"a\":\"X\",\"b\":\"AUTO\",\"c\":\"NORMAL\"},\"autoCache\":{\"a\":{},\"b\":false}}");
        assertEquals(Mode.NORMAL, parsed.fallbackModeWithoutA11y);
        assertEquals(1, parsed.manualModes.size()); assertEquals(Mode.NORMAL, parsed.configuredMode("c"));
        assertTrue(parsed.autoCache.isEmpty());
    }
    @Test public void autoRemovesOverrideAndClearKeepsManualEntries() {
        ConfigModel c = ConfigModel.defaults().withMode("a", Mode.HIDE_BAR)
                .withCache("a", new ConfigModel.AutoCacheEntry(false, 12, ""));
        assertEquals(Mode.AUTO, c.withMode("a", Mode.AUTO).configuredMode("a"));
        assertEquals(Mode.HIDE_BAR, c.clearCache().configuredMode("a"));
        assertTrue(c.clearCache().autoCache.isEmpty());
        assertEquals(Mode.AUTO, Mode.AUTO.next().next().next().next());
    }
}
