package io.hyperbar.opt.scan;

import io.hyperbar.opt.core.ConfigModel;
import io.hyperbar.opt.core.ConfigModel.AutoCacheEntry;
import io.hyperbar.opt.core.ConfigModel.Mode;
import io.hyperbar.opt.scan.ScanPolicy.Frame;
import io.hyperbar.opt.scan.ScanPolicy.Outcome;
import io.hyperbar.opt.scan.ScanPolicy.Target;
import static io.hyperbar.opt.scan.ScanPolicy.Outcome.*;
import org.junit.Test;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

public final class ScanPolicyTest {
    @Test public void onlyLaunchableUserAppsInInputOrderAndWithoutDuplicates() {
        var config = ConfigModel.defaults().withMode("manual", Mode.HIDE_BAR)
                .withCache("cached", new AutoCacheEntry(true, 10, ""));
        var apps = List.of(new Target("cached", false, true), new Target("system", true, true),
                new Target("manual", false, true), new Target("headless", false, false),
                new Target("io.hyperbar.opt", false, true), new Target("fresh", false, true), new Target("fresh", false, true));
        assertEquals(List.of("fresh"), ScanPolicy.targets(apps, config, true, true));
        assertEquals(List.of("manual", "fresh"), ScanPolicy.targets(apps, config, false, true));
        assertEquals(List.of("cached", "fresh"), ScanPolicy.targets(apps, config, true, false));
        assertEquals(List.of("cached", "manual", "fresh"), ScanPolicy.targets(apps, config, false, false));
    }

    @Test public void landscapeLaunchersAreExcludedWhetherOrNotDeclaredAsGames() {
        var config = ConfigModel.defaults().withCache("land.game", new AutoCacheEntry(false, 1, "", null, null, true));
        var apps = List.of(new Target("land.game", false, true, true, true),
                new Target("land.app", false, true, false, true), new Target("portrait.game", false, true, true, false),
                new Target("portrait.app", false, true, false, false));
        assertEquals(List.of("portrait.game", "portrait.app"), ScanPolicy.targets(apps, config, false, false));
        assertTrue(ScanPolicy.retryTargets(apps, config, false).isEmpty());
    }

    @Test public void onlyExplicitLandscapeOrientationsAreMatched() {
        for (int orientation : new int[]{0, 6, 8, 11}) assertTrue(ScanPolicy.isLandscapeOrientation(orientation));
        for (int orientation : new int[]{-1, 1, 2, 4, 5, 7, 9, 10, 12, 13, 14}) assertFalse(ScanPolicy.isLandscapeOrientation(orientation));
    }

    @Test public void retryIncludesOnlyEligibleKeepDefaultAppsAndRespectsSkipManual() {
        var blocked = new AutoCacheEntry(false, 1, "", null, null, true);
        var config = ConfigModel.defaults().withCache("blocked", blocked).withCache("manual", blocked)
                .withCache("gone", blocked).withCache("headless", blocked).withMode("manual", Mode.HIDE_BAR)
                .withCache("scanned", new AutoCacheEntry(false, 1, ""));
        var apps = List.of(new Target("blocked", false, true), new Target("manual", false, true),
                new Target("headless", false, false), new Target("scanned", false, true), new Target("fresh", false, true));
        assertEquals(List.of("blocked"), ScanPolicy.retryTargets(apps, config, true));
        assertEquals(List.of("blocked", "manual"), ScanPolicy.retryTargets(apps, config, false));
    }

    @Test public void previewUsesWindowFlagsButKeepsLegacyRulesAndManualPrecedence() {
        var config = ConfigModel.defaults().withCache("legacy", new AutoCacheEntry(true, 1, ""))
                .withCache("adapted", new AutoCacheEntry(true, 1, "", true, false))
                .withCache("hidden", new AutoCacheEntry(false, 1, "", null, true))
                .withCache("no.tabs", new AutoCacheEntry(false, 1, "", false, false));
        assertEquals(Mode.HIDE_BAR, ScanPolicy.preview(config, "legacy", 34).mode);
        assertEquals(Mode.NORMAL, ScanPolicy.preview(config, "legacy", 35).mode);
        assertEquals(Mode.NORMAL, ScanPolicy.preview(config, "adapted", 34).mode);
        assertEquals(Mode.NORMAL, ScanPolicy.preview(config, "hidden", 34).mode);
        assertEquals(Mode.TRANSPARENT_BG, ScanPolicy.preview(config, "no.tabs", 34).mode);
        assertEquals(Mode.NORMAL, ScanPolicy.preview(config, "not.scanned", 34).mode);
        assertEquals(Mode.HIDE_BAR, ScanPolicy.preview(config.withMode("hidden", Mode.HIDE_BAR), "hidden", 34).mode);
    }

    @Test public void previewForScanClassifiesUsingEnabledAutoWithoutChangingLiveConfig() {
        var config = ConfigModel.defaults().controls(false, false, Mode.NORMAL, true)
                .withCache("tabs", new AutoCacheEntry(true, 1, ""))
                .withCache("no.tabs", new AutoCacheEntry(false, 1, ""))
                .withCache("landscape", new AutoCacheEntry(false, 1, ScanPolicy.LANDSCAPE_REASON, null, null, true));
        assertEquals(Mode.NORMAL, ScanPolicy.preview(config, "tabs", 34).mode);
        assertEquals(Mode.HIDE_BAR, ScanPolicy.previewForScan(config, "tabs", 34).mode);
        assertEquals(Mode.NORMAL, ScanPolicy.previewForScan(config, "tabs", 35).mode);
        assertEquals(Mode.TRANSPARENT_BG, ScanPolicy.previewForScan(config, "no.tabs", 34).mode);
        assertEquals(Mode.NORMAL, ScanPolicy.previewForScan(config, "landscape", 34).mode);
        assertFalse(config.enabled || config.autoEnabled);
    }

    @Test public void splashClassifierUsesActivityNameAndBottomBarSignal() {
        for (String cls : List.of("SplashActivity", "LoadingScreen", "InitActivity", "LaunchAd", "StartupAd", "com.example.AdvertActivity", "com.example.AdActivity", "Splash$Inner")) {
            assertTrue(cls, ScanPolicy.looksLikeSplash(cls, false));
            assertFalse(cls, ScanPolicy.looksLikeSplash(cls, true));
        }
        assertFalse(ScanPolicy.looksLikeSplash("com.welcome.app.MainActivity", false));
        assertFalse(ScanPolicy.looksLikeSplash("", false));
        assertFalse(ScanPolicy.looksLikeSplash(null, false));
    }

    @Test public void gateClassifierUsesOnlyTheLastClassSegment() {
        for (String cls : List.of("PrivacyActivity", "Terms", "ConsentActivity", "SignUpActivity", "OAuthActivity",
                "PhoneVerifyActivity", "CaptchaActivity", "WelcomeActivity", "GuideScreen", "FirstLaunchActivity")) {
            assertTrue(cls, ScanPolicy.looksLikeGateActivity(cls, false));
            assertFalse(cls, ScanPolicy.looksLikeGateActivity(cls, true));
        }
        assertFalse(ScanPolicy.looksLikeGateActivity("com.login.privacy.welcome.MainActivity", false));
    }

    private static final String APP = "com.example.app";
    private static Frame frame(String cls, int window, boolean tabs, int nodes, Boolean adapted, Boolean hidden) {
        return new Frame(APP, cls, window, tabs, false, nodes, "", adapted, hidden, false);
    }
    private static final class Trace {
        ScanPolicy.State state = ScanPolicy.State.INITIAL;
        String detail;
        Outcome at(long elapsed, Frame frame) {
            var evaluation = ScanPolicy.evaluate(APP, frame, state, elapsed);
            state = evaluation.state();
            detail = evaluation.detail();
            return evaluation.outcome();
        }
    }

    @Test public void antutuHiddenNavigationSplashNeverEarlyExits() {
        var trace = new Trace();
        var splash = frame("SplashActivity", 1, false, 2, true, true);
        assertEquals(WAIT, trace.at(200, splash));
        assertEquals(WAIT, trace.at(1000, splash));
        assertEquals(WAIT, trace.at(5000, splash));
        assertEquals(KEEP_DEFAULT, trace.at(10000, splash));
        assertEquals(ScanPolicy.TIMEOUT_REASON, trace.detail);
    }

    @Test public void blank1688ColdStartDoesNotCountTowardsHomeStability() {
        var trace = new Trace();
        var blank = frame("MainActivity", 1, false, 2, false, false);
        var main = frame("MainActivity", 1, false, 12, false, false);
        assertEquals(WAIT, trace.at(200, blank));
        assertEquals(WAIT, trace.at(3000, blank));
        assertEquals(WAIT, trace.at(4000, main));
        assertEquals(WAIT, trace.at(5799, main));
        assertEquals(MAIN_PAGE, trace.at(5800, main));
    }

    @Test public void homeRequiresBothLaunchFloorAndContinuousStability() {
        for (boolean tabs : new boolean[]{true, false}) {
            var trace = new Trace();
            var main = frame("HomeActivity", 2, tabs, tabs ? 3 : 5, null, null);
            long floor = tabs ? 2800 : 3600;
            long duration = tabs ? 1200 : 1800;
            assertEquals(WAIT, trace.at(200, main));
            assertEquals(WAIT, trace.at(2599, main));
            assertEquals(WAIT, trace.at(floor - 1, main));
            assertEquals(MAIN_PAGE, trace.at(floor, main));
            trace = new Trace();
            assertEquals(WAIT, trace.at(4000, main));
            assertEquals(WAIT, trace.at(4000 + duration - 1, main));
            assertEquals(MAIN_PAGE, trace.at(4000 + duration, main));
        }
    }

    @Test public void everySignatureChangeResetsTheStableWindow() {
        var trace = new Trace();
        assertEquals(WAIT, trace.at(3000, frame("Landing", 1, false, 8, null, null)));
        assertEquals(WAIT, trace.at(4400, frame("Home", 1, false, 8, null, null)));
        assertEquals(WAIT, trace.at(5800, frame("Home", 2, false, 8, null, null)));
        assertEquals(WAIT, trace.at(6800, frame("Home", 2, true, 8, null, null)));
        assertEquals(WAIT, trace.at(7800, frame("Home", 2, true, 8, false, null)));
        var main = frame("Home", 2, true, 8, false, false);
        assertEquals(WAIT, trace.at(8700, main));
        assertEquals(WAIT, trace.at(9899, main));
        assertEquals(MAIN_PAGE, trace.at(9900, main));
    }

    @Test public void missingOrForeignWindowAndTransientDialogBreakHomeContinuity() {
        var main = frame("Home", 1, true, 8, false, false);
        for (Frame interruption : new Frame[]{null,
                new Frame("other.app", "Home", 1, true, false, 8, "", false, false, false),
                new Frame(APP, "Home", 1, true, true, 8, "", false, false, false)}) {
            var trace = new Trace();
            assertEquals(WAIT, trace.at(3000, main));
            assertEquals(WAIT, trace.at(4000, interruption));
            assertEquals(WAIT, trace.at(4400, main));
            assertEquals(WAIT, trace.at(5599, main));
            assertEquals(MAIN_PAGE, trace.at(5600, main));
        }
    }

    @Test public void sustainedContentGatesReportSpecificReasonsOrGenericDialog() {
        for (String reason : List.of("弹出隐私或用户协议窗口", "停留在登录或注册页面", "停留在首次引导页面", "弹出权限申请窗口", "")) {
            boolean dialog = reason.isEmpty() || reason.startsWith("弹出");
            var gate = new Frame(APP, "Home", 1, dialog, dialog, 20, reason, true, true, false);
            var trace = new Trace();
            assertEquals(WAIT, trace.at(300, gate));
            assertEquals(WAIT, trace.at(2599, gate));
            assertEquals(WAIT, trace.at(2799, gate));
            assertEquals(KEEP_DEFAULT, trace.at(2800, gate));
            assertEquals("首次打开" + (reason.isEmpty() ? "弹出浮窗或对话框" : reason) + "，保持系统默认", trace.detail);
        }
    }

    @Test public void activityOnlyGatesNeed2800MillisecondsOfContinuity() {
        for (String cls : List.of("PrivacyActivity", "LoginActivity", "OnboardingActivity")) {
            var trace = new Trace();
            var gate = frame(cls, 3, false, 20, true, true);
            assertEquals(WAIT, trace.at(400, gate));
            assertEquals(WAIT, trace.at(3199, gate));
            assertEquals(KEEP_DEFAULT, trace.at(3200, gate));
        }
    }

    @Test public void permissionWindowNeeds1600MillisecondsAndLaunchFloor() {
        for (String controller : List.of("com.google.android.permissioncontroller", "com.lbe.security.miui")) {
            var trace = new Trace();
            var permission = new Frame(controller, "GrantPermissionsActivity", 4, false, false, 0, "", null, null, false);
            assertEquals(WAIT, trace.at(400, permission));
            assertEquals(WAIT, trace.at(2599, permission));
            assertEquals(KEEP_DEFAULT, trace.at(2600, permission));
            assertTrue(trace.detail.contains("系统权限窗口"));
            trace = new Trace();
            assertEquals(WAIT, trace.at(3000, permission));
            assertEquals(WAIT, trace.at(4599, permission));
            assertEquals(KEEP_DEFAULT, trace.at(4600, permission));
        }
    }

    @Test public void sparseFullscreenRequiresAStableHiddenNavWindowAfterFiveSeconds() {
        var trace = new Trace();
        var video = frame("PlayerActivity", 4, false, 1, false, false);
        var fullscreen = frame("PlayerActivity", 4, false, 1, false, true);
        assertEquals(WAIT, trace.at(1000, video));
        assertEquals(WAIT, trace.at(3200, fullscreen));
        assertEquals(WAIT, trace.at(5000, fullscreen));
        assertEquals(WAIT, trace.at(5199, fullscreen));
        assertEquals(FULLSCREEN, trace.at(5200, fullscreen));
        trace = new Trace();
        assertEquals(WAIT, trace.at(1000, fullscreen));
        assertEquals(WAIT, trace.at(4999, fullscreen));
        assertEquals(FULLSCREEN, trace.at(5000, fullscreen));
    }

    @Test public void launchFailureOrUnstableWindowTimesOutToKeepDefault() {
        var main = frame("Home", 2, true, 8, false, false);
        var blank = frame("Loading", 1, false, 2, false, false);
        for (Frame frame : new Frame[]{null, main, blank}) {
            var trace = new Trace();
            assertEquals(WAIT, trace.at(9999, frame));
            assertEquals(KEEP_DEFAULT, trace.at(10000, frame));
            assertEquals(ScanPolicy.TIMEOUT_REASON, trace.detail);
        }
    }

    @Test public void landscapeTargetCutsOffAt800msEvenAcrossActivityChangesAndDuringSplash() {
        var trace = new Trace();
        var splash = new Frame(APP, "Splash", 1, false, false, 0, "", null, null, true);
        var home = new Frame(APP, "Home", 2, true, false, 8, "", false, false, true);
        assertEquals(WAIT, trace.at(200, splash));
        assertEquals(WAIT, trace.at(999, home));
        assertEquals(KEEP_DEFAULT, trace.at(1000, home));
        assertEquals(ScanPolicy.LANDSCAPE_REASON, trace.detail);
    }

    @Test public void missingForeignOrPortraitFrameResetsLandscapeTimer() {
        var landscape = new Frame(APP, "Home", 1, true, false, 8, "", null, null, true);
        for (Frame interruption : new Frame[]{null, frame("Home", 1, true, 8, null, null),
                new Frame("other.app", "Home", 1, true, false, 8, "", null, null, true)}) {
            var trace = new Trace();
            assertEquals(WAIT, trace.at(200, landscape));
            assertEquals(WAIT, trace.at(600, interruption));
            assertEquals(WAIT, trace.at(1000, landscape));
            assertEquals(WAIT, trace.at(1799, landscape));
            assertEquals(KEEP_DEFAULT, trace.at(1800, landscape));
        }
    }

    @Test public void firstLandscapeFrameDoesNotFinishAPreviouslyStablePortraitPage() {
        var trace = new Trace();
        var portrait = frame("Home", 1, true, 12, false, false);
        var landscape = new Frame(APP, "Home", 1, true, false, 12, "", false, false, true);
        assertEquals(WAIT, trace.at(1000, portrait));
        assertEquals(WAIT, trace.at(2799, portrait));
        assertEquals(WAIT, trace.at(2800, landscape));
        assertEquals(KEEP_DEFAULT, trace.at(3600, landscape));
        assertEquals(ScanPolicy.LANDSCAPE_REASON, trace.detail);
    }

    @Test public void recentPackagesOnlyUsesRealActivityAndDeduplicates() {
        String dump = """
                ACTIVITY MANAGER RECENT TASKS (dumpsys activity recents)
                  * Recent #0: Task{37 #3 A=10234:ignored.affinity}
                    intent={act=android.intent.action.MAIN cmp=ignored.intent/.Alias}
                    realActivity={com.example.editor/.Main}
                    origActivity={ignored.original/.Alias}
                  * Recent #1: Task{38 #4}
                    realActivity=com.example.music/.Player
                  * Recent #2: Task{39 #5}
                    realActivity=ComponentInfo{com.example.editor/com.example.editor.Other}
                  * Recent #3: Task{40 #6}
                    realActivity=null
                """;
        assertEquals(Set.of("com.example.editor", "com.example.music"), ScanPolicy.parseRecentPackages(dump));
        assertTrue(ScanPolicy.parseRecentPackages(null).isEmpty());
        assertTrue(ScanPolicy.parseRecentPackages("(nothing)").isEmpty());
    }

    @Test public void lruProtectsOnlyActiveStatesStripsSuffixesAndIgnoresCachedReasons() {
        String dump = """
                ACTIVITY MANAGER LRU PROCESSES (dumpsys activity lru)
                  Proc # 0: fg     T/A/TOP  LCM  t: 0 123:com.example.top/u0a101 (top-activity)
                  Proc # 1: fg     T/A/BTOP LCM  t: 0 124:com.example.btop/u0a102
                  Proc # 2: prcp   F/S/FGS  LCM  t: 0 18929:com.omarea.vtools/u0a381 (fg-service)
                  Proc # 3: prcp   F/S/BFGS LCM  t: 0 126:com.example.vpn:tunnel/u0a104
                  Proc # 4: prcp   F/S/PER  LCM  t: 0 127:com.example.music:player/u0a105
                  Proc # 5: prcp   F/S/PER  LCM  t: 0 128:com.example.music/u0a105
                  Proc # 6: cch-empty b/ /CEM LCM t: 0 129:com.cache.empty/u0a106 (last TOP process)
                  Proc # 7: svcb   b/ /SVC  LCM t: 0 130:com.cache.svcb/u0a107
                  Proc # 8: empty  b/ /CEM  LCM t: 0 131:com.cache.inactive/u0a108
                  Proc # 9: cch-act b/ /CAC  LCM t: 0 132:com.cache.active/u0a109
                  Proc #10: svcb   b/ /PER  LCM t: 0 133:com.cache.svcb.per/u0a110
                  Proc #11: fg     S/A/PERCEPTIBLE LCM t: 0 134:com.cache.partialmatch/u0a111
                  Proc #12: fg     S/A/SVC  LCM t: 0 135:com.cache.TOP/u0a112
                """;
        assertEquals(Set.of("com.example.top", "com.example.btop", "com.omarea.vtools", "com.example.vpn", "com.example.music"),
                ScanPolicy.parseActiveLruPackages(dump.replace("\n", "\r\n")));
        assertTrue(ScanPolicy.parseActiveLruPackages(null).isEmpty());
        assertTrue(ScanPolicy.parseActiveLruPackages("Permission Denial").isEmpty());
    }

    @Test public void permissionControllersAreRecognized() {
        assertTrue(ScanPolicy.permissionWindow("com.google.android.permissioncontroller"));
        assertTrue(ScanPolicy.permissionWindow("com.lbe.security.miui"));
        assertFalse(ScanPolicy.permissionWindow("com.example.app"));
    }
}
