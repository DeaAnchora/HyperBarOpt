package io.hyperbar.opt.core;

import java.util.Locale;
import java.util.Set;
import static io.hyperbar.opt.core.ConfigModel.Mode;

public final class ModeResolver {
    public static final int LAYOUT_HIDE_NAVIGATION = 0x200;
    public static final int FLAG_TRANSLUCENT_NAVIGATION = 0x08000000;
    private static final Set<String> PROTECTED = Set.of("android", "com.android.systemui", "com.miui.home",
            "com.miui.securitycenter", "com.xiaomi.subscreencenter", "com.android.settings", "io.hyperbar.opt",
            "com.android.launcher3", "com.mi.android.globallauncher", "com.miui.aod", "com.android.permissioncontroller",
            "com.google.android.permissioncontroller");

    public static boolean isProtected(String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        String lower = pkg.toLowerCase(Locale.ROOT);
        return PROTECTED.contains(lower) || lower.contains("inputmethod") || lower.contains("xiaomi.type")
                || lower.contains("sogou") || lower.contains("baidu.input") || lower.contains("iflytek");
    }
    public static boolean isSystemSurface(String pkg) {
        return pkg == null || pkg.isEmpty() || "android".equals(pkg) || "com.android.systemui".equals(pkg)
                || "com.miui.home".equals(pkg) || "com.mi.android.globallauncher".equals(pkg)
                || "com.android.launcher3".equals(pkg) || "com.miui.aod".equals(pkg);
    }
    public static boolean isAdapted(int vsysui, int flags) {
        return (vsysui & LAYOUT_HIDE_NAVIGATION) != 0 || (flags & FLAG_TRANSLUCENT_NAVIGATION) != 0;
    }
    public static final class Decision {
        public final Mode mode;
        public final String reason;
        Decision(Mode mode, String reason) { this.mode = mode; this.reason = reason; }
    }
    private ModeResolver() {}
    public static Decision decide(ConfigModel c, String pkg, int targetSdk, boolean adapted,
                                  boolean navHiddenByApp, boolean imeVisible) {
        ConfigModel.AutoCacheEntry cache = c.autoCache.get(pkg);
        if (cache != null && cache.keepDefault) return normal("未进入主页，保持系统默认");
        if (!c.enabled) return normal("模块已停用");
        Mode manual = c.configuredMode(pkg);
        if (manual == Mode.AUTO && isProtected(pkg)) return normal("系统保护应用");
        if (c.imeRestore && imeVisible) return normal("输入法可见，恢复正常");
        if (manual != Mode.AUTO) return new Decision(manual, "手动指定");
        if (!c.autoEnabled) return normal("自动识别已停用");
        if (navHiddenByApp) return normal("应用主动隐藏导航栏");
        if (adapted) return normal("已适配导航栏沉浸 (LAYOUT_HIDE_NAVIGATION)");
        if (cache != null) {
            if (!cache.hasBottomTabBar) return new Decision(Mode.TRANSPARENT_BG, "底部无 Tab 栏，隐藏白条背景");
            if (targetSdk >= 35) return normal("targetSdk>=35 且含底部栏，保持正常");
            if (targetSdk >= 1) return new Decision(Mode.HIDE_BAR, "未适配沉浸且检测到原生底部栏");
            return normal("检测到底部栏，但目标 SDK 未知，保持正常");
        }
        return new Decision(c.fallbackModeWithoutA11y, "等待底部布局检测（使用默认回退策略）");
    }
    public static Decision normal(String reason) { return new Decision(Mode.NORMAL, reason); }
}
