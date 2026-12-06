package io.hyperbar.opt.core;

import org.junit.Test;
import static org.junit.Assert.*;
import static io.hyperbar.opt.core.ConfigModel.Mode;

public class ModeResolverTest {
    private static final String APP = "com.example.editor";
    private final ConfigModel defaults = ConfigModel.defaults();
    private ConfigModel cached(boolean tab) { return defaults.withCache(APP, new ConfigModel.AutoCacheEntry(tab, 1234, "检测结果")); }
    private Mode mode(ConfigModel c, String pkg, int sdk, boolean adapted, boolean hidden, boolean ime) {
        return ModeResolver.decide(c, pkg, sdk, adapted, hidden, ime).mode;
    }
    @Test public void legacyAppWithTabsHidesHandleAndBackground() {
        assertEquals(Mode.HIDE_BAR, mode(cached(true), APP, 1, false, false, false));
        assertEquals(Mode.HIDE_BAR, mode(cached(true), APP, 34, false, false, false));
    }
    @Test public void edgeToEdgeAppWithTabsStaysNormal() {
        assertEquals(Mode.NORMAL, mode(cached(true), APP, 35, false, false, false));
        assertEquals(Mode.NORMAL, mode(cached(true), APP, 37, false, false, false));
        assertEquals(Mode.NORMAL, mode(cached(true), APP, -1, false, false, false));
    }
    @Test public void noTabsMakesBackgroundTransparentAcrossSdkRanges() {
        for (int sdk : new int[]{-1, 31, 34, 35, 37}) assertEquals(Mode.TRANSPARENT_BG, mode(cached(false), APP, sdk, false, false, false));
    }
    @Test public void adaptedAndSelfHiddenWinInAuto() {
        assertTrue(ModeResolver.isAdapted(0x200, 0));
        assertTrue(ModeResolver.isAdapted(0, 0x08000000));
        assertFalse(ModeResolver.isAdapted(0x100, 0x1000));
        assertEquals(Mode.NORMAL, mode(cached(true), APP, 34, true, false, false));
        assertEquals(Mode.NORMAL, mode(cached(false), APP, 35, false, true, false));
    }
    @Test public void manualPrecedesAutoButNotImeOrGlobalSwitch() {
        ConfigModel c = defaults.withMode(APP, Mode.HIDE_BAR).controls(true, false, Mode.NORMAL, true);
        assertEquals(Mode.HIDE_BAR, mode(c, APP, 37, true, true, false));
        assertEquals(Mode.NORMAL, mode(c, APP, 37, true, true, true));
        assertEquals(Mode.HIDE_BAR, mode(c.controls(true, false, Mode.NORMAL, false), APP, 37, true, true, true));
        assertEquals(Mode.NORMAL, mode(c.controls(false, false, Mode.NORMAL, false), APP, 37, true, true, false));
    }
    @Test public void noCacheUsesConfiguredFallback() {
        assertEquals(Mode.NORMAL, mode(defaults, APP, 34, false, false, false));
        assertEquals(Mode.HIDE_BAR, mode(defaults.controls(true, true, Mode.HIDE_BAR, true), APP, 34, false, false, false));
        assertEquals(Mode.NORMAL, mode(defaults.controls(true, false, Mode.HIDE_BAR, true), APP, 34, false, false, false));
    }
    @Test public void legacyMigrationMakesUnscannedAppsNativeWithoutAffectingOverridesOrCache() {
        var migrated = ConfigModel.fromJson("""
                {"fallbackModeWithoutA11y":"TRANSPARENT_BG","manualModes":{"manual.app":"HIDE_BAR"},
                 "autoCache":{"cached.app":{"hasBottomTabBar":false}}}
                """);
        assertEquals(Mode.NORMAL, mode(migrated, APP, 34, false, false, false));
        assertEquals(Mode.HIDE_BAR, mode(migrated, "manual.app", 34, false, false, false));
        assertEquals(Mode.TRANSPARENT_BG, mode(migrated, "cached.app", 34, false, false, false));
    }
    @Test public void scanPauseSuppressesBothManualAndCachedOptimizations() {
        var original = cached(true).withMode("manual.app", Mode.TRANSPARENT_BG);
        var paused = original.controls(false, original.autoEnabled, original.fallbackModeWithoutA11y, original.imeRestore);
        assertEquals(Mode.NORMAL, mode(paused, APP, 34, false, false, false));
        assertEquals(Mode.NORMAL, mode(paused, "manual.app", 34, false, false, false));
        var restored = paused.controls(true, paused.autoEnabled, paused.fallbackModeWithoutA11y, paused.imeRestore);
        assertEquals(Mode.HIDE_BAR, mode(restored, APP, 34, false, false, false));
        assertEquals(Mode.TRANSPARENT_BG, mode(restored, "manual.app", 34, false, false, false));
    }
    @Test public void keepDefaultAlwaysWinsAndReportsTheReason() {
        for (Mode fallback : new Mode[]{Mode.HIDE_BAR, Mode.TRANSPARENT_BG, Mode.NORMAL}) {
            for (int sdk : new int[]{-1, 34, 35}) {
                for (boolean hasTabs : new boolean[]{true, false}) {
                    var config = defaults.controls(true, true, fallback, true)
                            .withCache(APP, new ConfigModel.AutoCacheEntry(hasTabs, 1, "", null, null, true));
                    var result = ModeResolver.decide(config, APP, sdk, false, false, false);
                    assertEquals(Mode.NORMAL, result.mode);
                    assertEquals("未进入主页，保持系统默认", result.reason);
                    assertEquals(Mode.NORMAL, mode(config.withMode(APP, Mode.HIDE_BAR), APP, sdk, true, true, false));
                }
            }
        }
    }
    @Test public void protectedAppsNeedAnExplicitOverride() {
        assertEquals(Mode.NORMAL, mode(defaults, "com.miui.home", 34, false, false, false));
        assertTrue(ModeResolver.isProtected("com.example.InputMethod"));
        assertEquals(Mode.HIDE_BAR, mode(defaults.withMode("com.miui.home", Mode.HIDE_BAR), "com.miui.home", 34, false, false, false));
    }
}
