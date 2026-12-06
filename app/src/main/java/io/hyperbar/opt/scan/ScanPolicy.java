package io.hyperbar.opt.scan;

import android.content.pm.ActivityInfo;
import io.hyperbar.opt.core.ConfigModel;
import io.hyperbar.opt.core.ModeResolver;
import io.hyperbar.opt.detect.GateSignals;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class ScanPolicy {
    static final long APP_TIMEOUT = 10_000L;
    static final String TIMEOUT_REASON = "启动超时或未进入主页，保持系统默认";
    private static final String[] SPLASH = {"splash", "launchad", "startupad", "advert", "adactivity", "loading", "init"};
    private static final String[] PRIVACY = {"privacy", "policy", "agreement", "protocol", "terms", "consent", "disclaimer"};
    private static final String[] LOGIN = {"login", "signin", "signup", "register", "auth", "oauth", "verify", "captcha", "phoneverify"};
    private static final String[] GUIDE = {"welcome", "guide", "onboarding", "intro", "wizard", "tutorial", "firstlaunch", "setup"};
    static final String LANDSCAPE_REASON = "横屏游戏或横屏应用，跳过检测并保持系统默认";
    private static final Pattern REAL_ACTIVITY = Pattern.compile("\\brealActivity=\\s*(?:ComponentInfo)?\\{?([\\w.]+)/[^\\s}]+");
    private static final Pattern LRU_PROCESS = Pattern.compile("(?<!\\S)\\d+:([\\w.]+)(?::[\\w.$.-]+)?/\\w+(?=\\s|[)]|$)");
    private static final Pattern ACTIVE_LRU_STATE = Pattern.compile("(?:^|[\\s/])(?:TOP|BTOP|FGS|BFGS|PER)(?=[\\s/]|$)");
    private static final Pattern CACHED_LRU_ADJ = Pattern.compile("(?:^|\\s)(?:cch(?:[-+]\\S*)?|empty|svcb)(?=\\s|$)");
    private ScanPolicy() {}

    public record Target(String pkg, boolean system, boolean launchable, boolean game, boolean landscapeLauncher) {
        public Target(String pkg, boolean system, boolean launchable) { this(pkg, system, launchable, false, false); }
    }

    public static boolean isLandscapeOrientation(int orientation) {
        return switch (orientation) {
            case ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
                    ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE -> true;
            default -> false;
        };
    }

    public static List<String> targets(List<Target> apps, ConfigModel config, boolean skipManual, boolean onlyUncached) {
        Set<String> selected = new LinkedHashSet<>();
        for (Target app : apps) {
            String pkg = app.pkg();
            if (app.system() || !app.launchable() || app.landscapeLauncher() || ModeResolver.isProtected(pkg)) continue;
            if (skipManual && config.manualModes.containsKey(pkg)) continue;
            if (onlyUncached && config.autoCache.containsKey(pkg)) continue;
            selected.add(pkg);
        }
        return new ArrayList<>(selected);
    }

    public static List<String> retryTargets(List<Target> apps, ConfigModel config, boolean skipManual) {
        List<String> selected = targets(apps, config, skipManual, false);
        selected.removeIf(pkg -> {
            var entry = config.autoCache.get(pkg);
            return entry == null || !entry.keepDefault;
        });
        return selected;
    }

    public static ModeResolver.Decision preview(ConfigModel config, String pkg, int targetSdk) {
        ConfigModel.AutoCacheEntry entry = config.autoCache.get(pkg);
        return ModeResolver.decide(config, pkg, targetSdk,
                entry != null && Boolean.TRUE.equals(entry.windowAdapted),
                entry != null && Boolean.TRUE.equals(entry.navHiddenByApp), false);
    }

    public static ModeResolver.Decision previewForScan(ConfigModel saved, String pkg, int targetSdk) {
        return preview(saved.controls(true, true, saved.fallbackModeWithoutA11y, saved.imeRestore), pkg, targetSdk);
    }

    public static boolean looksLikeSplash(String activityClass, boolean hasBottomTabBar) {
        return !hasBottomTabBar && contains(activityName(activityClass), SPLASH);
    }

    public static boolean looksLikeGateActivity(String activityClass, boolean hasBottomTabBar) {
        return !activityGateReason(activityClass, hasBottomTabBar).isEmpty();
    }

    private static String activityGateReason(String activityClass, boolean hasBottomTabBar) {
        if (hasBottomTabBar) return "";
        String name = activityName(activityClass);
        if (contains(name, PRIVACY)) return "停留在隐私或用户协议页面";
        if (contains(name, LOGIN)) return GateSignals.LOGIN_REASON;
        if (contains(name, GUIDE)) return GateSignals.GUIDE_REASON;
        return "";
    }

    private static String activityName(String activityClass) {
        // Only match the class name, never the package (e.g. com.welcome.app.MainActivity).
        return activityClass == null ? "" : activityClass.substring(activityClass.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean contains(String name, String[] tokens) {
        for (String token : tokens) if (name.contains(token)) return true;
        return false;
    }

    static boolean permissionWindow(String pkg) {
        return pkg != null && (pkg.contains("permissioncontroller") || pkg.equals("com.lbe.security.miui") || pkg.equals("lbe.security.miui"));
    }

    enum Outcome { WAIT, MAIN_PAGE, FULLSCREEN, KEEP_DEFAULT }
    record Frame(String activePkg, String activityClass, int windowId, boolean hasBottomTabBar,
                 boolean dialogWindow, int visibleNodeCount, String gateReason, Boolean adapted, Boolean navHidden,
                 boolean landscape) {}
    private record Signature(String activityClass, int windowId, boolean hasBottomTabBar, Boolean adapted, Boolean navHidden) {}
    private record Gate(String pkg, int windowId, String reason) {}
    private record Span<T>(T key, long sinceMs) {
        boolean held(long now, long duration) { return now - sinceMs >= duration; }
    }
    record State(Span<Signature> window, Span<Signature> mainPage, Span<Gate> permission,
                 Span<Gate> contentGate, Span<Gate> activityGate, Span<String> landscape) {
        static final State INITIAL = new State(null, null, null, null, null, null);
    }
    record Evaluation(State state, Outcome outcome, String detail) {}

    private static <T> Span<T> track(Span<T> previous, T key, long elapsedMs) {
        if (key == null) return null;
        return previous != null && key.equals(previous.key()) ? previous : new Span<>(key, elapsedMs);
    }

    private static boolean held(Span<?> span, long now, long duration) {
        return span != null && span.held(now, duration);
    }

    // Pure transition: a missing/foreign/blocked observation breaks main-page continuity.
    static Evaluation evaluate(String pkg, Frame frame, State previous, long elapsedMs) {
        boolean target = frame != null && pkg.equals(frame.activePkg());
        Span<String> landscape = track(previous.landscape(), target && frame.landscape() ? pkg : null, elapsedMs);
        if (held(landscape, elapsedMs, 800)) return new Evaluation(State.INITIAL, Outcome.KEEP_DEFAULT, LANDSCAPE_REASON);
        if (elapsedMs >= APP_TIMEOUT) return new Evaluation(State.INITIAL, Outcome.KEEP_DEFAULT, TIMEOUT_REASON);
        if (landscape != null) {
            // Don't classify a landscape frame as a main page or fullscreen video while the cutoff is pending.
            return new Evaluation(new State(null, null, null, null, null, landscape), Outcome.WAIT, "");
        }
        if (frame == null) return new Evaluation(State.INITIAL, Outcome.WAIT, "");
        String activityReason = target ? activityGateReason(frame.activityClass(), frame.hasBottomTabBar()) : "";
        String contentReason = target ? frame.gateReason() : "";
        if (target && frame.dialogWindow() && contentReason.isEmpty()) contentReason = GateSignals.DIALOG_REASON;
        boolean clearWindow = target && !frame.dialogWindow() && contentReason.isEmpty() && activityReason.isEmpty()
                && !looksLikeSplash(frame.activityClass(), frame.hasBottomTabBar());
        boolean usableMainPage = clearWindow && (frame.hasBottomTabBar() || frame.visibleNodeCount() >= 5);
        Signature signature = clearWindow ? new Signature(frame.activityClass(), frame.windowId(),
                frame.hasBottomTabBar(), frame.adapted(), frame.navHidden()) : null;
        State state = new State(
                track(previous.window(), signature, elapsedMs),
                track(previous.mainPage(), usableMainPage ? signature : null, elapsedMs),
                track(previous.permission(), permissionWindow(frame.activePkg())
                        ? new Gate(frame.activePkg(), frame.windowId(), "弹出系统权限窗口") : null, elapsedMs),
                track(previous.contentGate(), contentReason.isEmpty() ? null
                        : new Gate(pkg, frame.windowId(), contentReason), elapsedMs),
                track(previous.activityGate(), activityReason.isEmpty() ? null
                        : new Gate(pkg, frame.windowId(), frame.activityClass()), elapsedMs), null);
        if (elapsedMs >= 2600) {
            if (held(state.permission(), elapsedMs, 1600)) return keepDefault(state, state.permission().key().reason());
            if (elapsedMs >= 2800 && held(state.contentGate(), elapsedMs, 2200)) return keepDefault(state, contentReason);
            if (held(state.activityGate(), elapsedMs, 2800)) return keepDefault(state, contentReason.isEmpty() ? activityReason : contentReason);
            boolean tabs = frame.hasBottomTabBar();
            if (elapsedMs >= (tabs ? 2800 : 3600) && held(state.mainPage(), elapsedMs, tabs ? 1200 : 1800)) {
                return new Evaluation(state, Outcome.MAIN_PAGE, "");
            }
            if (elapsedMs >= 5000 && Boolean.TRUE.equals(frame.navHidden()) && held(state.window(), elapsedMs, 2000)) {
                return new Evaluation(state, Outcome.FULLSCREEN, "应用主动隐藏导航栏，全屏窗口已稳定");
            }
        }
        return new Evaluation(state, Outcome.WAIT, "");
    }

    private static Evaluation keepDefault(State state, String reason) {
        return new Evaluation(state, Outcome.KEEP_DEFAULT, "首次打开" + reason + "，保持系统默认");
    }

    public static Set<String> parseRecentPackages(String stdout) {
        Set<String> packages = new LinkedHashSet<>();
        if (stdout != null) {
            var activity = REAL_ACTIVITY.matcher(stdout);
            while (activity.find()) packages.add(activity.group(1));
        }
        return packages;
    }

    public static Set<String> parseActiveLruPackages(String stdout) {
        Set<String> packages = new LinkedHashSet<>();
        if (stdout == null) return packages;
        for (String line : stdout.split("\\R")) {
            var process = LRU_PROCESS.matcher(line);
            if (!process.find()) continue;
            // Only read the state column before the process. Reasons after the process may mention other states.
            var cached = CACHED_LRU_ADJ.matcher(line).region(0, process.start());
            var state = ACTIVE_LRU_STATE.matcher(line).region(0, process.start());
            if (!cached.find() && state.find()) packages.add(process.group(1));
        }
        return packages;
    }
}
