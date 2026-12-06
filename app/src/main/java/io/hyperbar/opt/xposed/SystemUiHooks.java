package io.hyperbar.opt.xposed;

import android.app.AndroidAppHelper;
import android.app.KeyguardManager;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import io.hyperbar.opt.core.ConfigModel.Mode;
import io.hyperbar.opt.core.ConfigStore;
import io.hyperbar.opt.core.ModeResolver;
import io.hyperbar.opt.core.RuntimeState;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import static io.hyperbar.opt.xposed.Reflect.*;

final class SystemUiHooks {
    private static final int OEM_HIDE = 0x1000, NAV = WindowInsets.Type.navigationBars();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Class<?> controllerType;
    private volatile Context context;
    private volatile ConfigStore.Snapshot config;
    private volatile RuntimeState runtime = RuntimeState.empty();
    private volatile boolean gestural;
    private volatile String pkg = "";
    private volatile boolean ime, appHidesNav;
    private volatile int nativeAppearance;
    private volatile boolean legacyWithoutPackage;
    private boolean skipBackgroundHook, forcedBg, appliedHide;
    private int nativeBg = -1, transparent = 0;
    private Method background;
    private WeakReference<Object> controller = new WeakReference<>(null), transitions = new WeakReference<>(null), navBar = new WeakReference<>(null);
    private WeakReference<View> legacyHandle = new WeakReference<>(null);
    private final Runnable refresh = this::refresh;

    SystemUiHooks(ClassLoader loader) {
        controllerType = find("com.android.systemui.navigationbar.HomeHandleVisibilityController", loader);
        boolean hasController = false;
        if (controllerType != null) {
            try {
                Method callback = attributes(controllerType);
                if (callback == null) throw new NoSuchMethodException("HomeHandle attributes");
                XposedBridge.hookMethod(callback, attributesHook(true));
                hasController = true;
                try {
                    XposedBridge.hookMethod(method(controllerType, "computeShouldHide"), new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            try { if (Boolean.FALSE.equals(p.getResult()) && shouldHide(p.thisObject)) p.setResult(true); }
                            catch (Throwable e) { log("ui compute hide", e); }
                        }
                    });
                } catch (Throwable e) { log("ui optional compute hide", e); }
            } catch (Throwable e) { log("ui home handle", e); }
        }
        installNavigationBar(loader, hasController);
        installBackground(loader);
    }
    private static Method attributes(Class<?> owner) {
        for (Method m : owner.getDeclaredMethods()) {
            Class<?>[] s = m.getParameterTypes();
            if (!m.getName().equals("onSystemBarAttributesChanged") || s.length < 6 || s[0] != int.class
                    || s[1] != int.class || !s[2].isArray() || s[3] != boolean.class || s[4] != int.class) continue;
            if (s.length == 6 && s[5] == boolean.class) return m; // Android 12
            if ((s.length == 7 || s.length == 8) && (s[5] == int.class || s[5].getName().equals("android.view.InsetsVisibilities"))
                    && s[6] == String.class && (s.length == 7 || s[7].isArray())) return m;
        }
        return null;
    }
    private void installNavigationBar(ClassLoader loader, boolean hasController) {
        Object found = first(find("com.android.systemui.navigationbar.views.NavigationBar", loader),
                find("com.android.systemui.navigationbar.NavigationBar", loader));
        if (!(found instanceof Class<?> owner)) return;
        try {
            Method callback = attributes(owner);
            if (callback != null) XposedBridge.hookMethod(callback, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if ((Integer) p.args[0] != 0 || num(field(p.thisObject, "mDisplayId"), 0) != 0) return;
                        navBar = new WeakReference<>(p.thisObject);
                        if (!hasController) accept(p, false);
                        queueRefresh();
                    } catch (Throwable e) { log("ui nav attributes", e); }
                }
            });
        } catch (Throwable e) { log("ui navbar callback", e); }
    }
    private XC_MethodHook attributesHook(boolean oem) {
        return new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                try { accept(p, oem); }
                catch (Throwable e) { log("ui attributes", e); }
            }
        };
    }
    private void accept(XC_MethodHook.MethodHookParam p, boolean oem) {
        if ((Integer) p.args[0] != 0) return;
        legacyWithoutPackage = !oem && p.args.length == 6;
        pkg = p.args.length >= 7 && p.args[6] instanceof String ? (String) p.args[6] : "";
        nativeAppearance = (Integer) p.args[1];
        ime = Boolean.TRUE.equals(p.args[3]);
        Object visible = p.args[5];
        appHidesNav = visible instanceof Integer ? (((Integer) visible) & NAV) == 0
                : visible instanceof Boolean ? (Boolean) visible : Boolean.FALSE.equals(call(visible, "getVisibility", 1));
        if (oem) controller = new WeakReference<>(p.thisObject);
        if (context == null) {
            Object v = oem ? call(p.thisObject, "getHomeHandleView") : first(field(p.thisObject, "mView"), call(p.thisObject, "getView"));
            Context c = v instanceof View ? ((View) v).getContext() : AndroidAppHelper.currentApplication();
            if (c != null) attach(c);
        }
        if (oem && shouldHide(p.thisObject)) {
            p.args[1] = nativeAppearance | OEM_HIDE;
            appliedHide = true;
        }
        queueRefresh();
    }
    private synchronized void attach(Context c) {
        if (context != null) return;
        context = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        ContentObserver observer = new ContentObserver(main) {
            @Override public void onChange(boolean selfChange) { reload(); }
        };
        try {
            context.getContentResolver().registerContentObserver(ConfigStore.CONFIG_URI, false, observer);
            context.getContentResolver().registerContentObserver(ConfigStore.RUNTIME_URI, false, observer);
            context.getContentResolver().registerContentObserver(Settings.Secure.getUriFor("navigation_mode"), false, observer);
        } catch (Throwable e) { log("ui observer", e); }
        reload();
    }
    private void reload() {
        try {
            config = ConfigStore.read(context);
            runtime = ConfigStore.runtime(context);
            int id = context.getResources().getIdentifier("config_navBarInteractionMode", "integer", "android");
            gestural = Settings.Secure.getInt(context.getContentResolver(), "navigation_mode", id == 0 ? -1 : context.getResources().getInteger(id)) == 2;
            queueRefresh();
        } catch (Throwable e) { log("ui config", e); }
    }
    private void queueRefresh() { if (!main.hasCallbacks(refresh)) main.post(refresh); }
    private boolean systemSurface(Object ctrl, String app) {
        if (ModeResolver.isSystemSurface(app)) return true;
        if (ctrl != null) {
            if (yes(call(field(ctrl, "keyguardStateController"), "isShowing"))) return true;
        } else {
            Context c = context;
            KeyguardManager km = c == null ? null : c.getSystemService(KeyguardManager.class);
            if (km != null && km.isKeyguardLocked()) return true;
        }
        Object shade = field(ctrl, "notificationShade"), cc = field(ctrl, "controlCenter");
        if (yes(call(shade, "getExpanded")) || yes(field(shade, "expanded")) || yes(field(cc, "expanded"))
                || yes(call(cc, "getExpanded")) || yes(call(call(cc, "getContainer"), "isExpanded"))) return true;
        Object ccExpansion = call(field(cc, "expandStateForWindow"), "getValue");
        if (yes(ccExpansion) || (ccExpansion instanceof Number n && n.floatValue() > 0f)) return true;
        Object nav = navBar.get();
        Object panel = field(nav, "mPanelExpansionInteractor");
        return yes(field(nav, "mPanelExpanded")) || yes(call(panel, "isFullyExpanded"))
                || yes(call(field(nav, "mShadeViewController"), "isExpanded"));
    }
    private Mode mode(Object ctrl) {
        ConfigStore.Snapshot c = config;
        RuntimeState r = runtime;
        String app = legacyWithoutPackage ? r.foregroundPkg : pkg;
        if (c == null || !c.model.enabled || !gestural || systemSurface(ctrl, app)) return Mode.NORMAL;
        boolean matches = r.matches(app, System.currentTimeMillis());
        if (matches && !r.eligible) return Mode.NORMAL;
        if (c.model.imeRestore && (ime || (matches && r.imeVisible))) return Mode.NORMAL;
        // A matching framework window is authoritative; never drive an unrelated app's handle.
        if (!matches) return Mode.NORMAL;
        Mode manual = c.model.configuredMode(app);
        if (manual != Mode.AUTO) return manual;
        var cached = c.model.autoCache.get(app);
        if (cached != null && cached.keepDefault) return Mode.NORMAL;
        if (!c.model.autoEnabled || appHidesNav) return Mode.NORMAL;
        if (c.revision.equals(r.configRevision)) return r.effectiveMode;
        return ModeResolver.decide(c.model, app, r.targetSdk, r.windowAdapted, r.navHiddenByApp, r.imeVisible).mode;
    }
    private boolean shouldHide(Object ctrl) { return mode(ctrl) == Mode.HIDE_BAR; }

    private void installBackground(ClassLoader loader) {
        for (String name : new String[]{"com.android.systemui.shared.statusbar.phone.BarTransitions", "com.android.systemui.statusbar.phone.BarTransitions"}) {
            Class<?> type = find(name, loader);
            if (type == null) continue;
            try {
                try {
                    // HyperOS 4 OS4.0.8.0 uses applyModeBackground and maps MODE_TRANSPARENT to 0.
                    background = method(type, "applyModeBackground", int.class, boolean.class);
                    transparent = 0;
                } catch (NoSuchMethodException e) {
                    background = method(type, "transitionTo", int.class, boolean.class);
                    transparent = 0; // AOSP; probe ROM's public mode names below when available.
                    for (String methodName : new String[]{"modeToString", "modeToString$1"}) {
                        try {
                            Method label = method(type, methodName, int.class);
                            for (int n : new int[]{0, 4}) if ("MODE_TRANSPARENT".equals(label.invoke(null, n))) { transparent = n; break; }
                            break;
                        } catch (Throwable ignored) { }
                    }
                }
                XposedBridge.hookMethod(background, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        try {
                            if (skipBackgroundHook || !p.thisObject.getClass().getName().contains("NavigationBarTransitions")) return;
                            Object v = field(p.thisObject, "mView");
                            if (!(v instanceof View) || ((View) v).getDisplay() == null || ((View) v).getDisplay().getDisplayId() != 0) return;
                            transitions = new WeakReference<>(p.thisObject);
                            nativeBg = (Integer) p.args[0];
                            forcedBg = clearsBackground(mode(controller.get()));
                            if (forcedBg) p.args[0] = transparent;
                        } catch (Throwable e) { log("ui nav background", e); }
                    }
                });
                return;
            } catch (Throwable e) { log("ui background signature", e); }
        }
    }
    private static boolean clearsBackground(Mode mode) { return mode == Mode.TRANSPARENT_BG || mode == Mode.HIDE_BAR; }
    private void refresh() {
        try {
            Object ctrl = first(controller.get(), staticField(controllerType, "instance"));
            if (pkg.isEmpty() && !legacyWithoutPackage && !appliedHide && !forcedBg) return;
            Mode mode = mode(ctrl);
            boolean hide = mode == Mode.HIDE_BAR;
            if (ctrl != null) {
                if (hide != appliedHide) {
                    appliedHide = hide;
                    Handler handler = field(ctrl, "mainHandler") instanceof Handler h ? h : main;
                    Runnable change = () -> {
                        try { call(ctrl, "updateHomeHandleTransparent", shouldHide(ctrl) || (nativeAppearance & OEM_HIDE) != 0); }
                        catch (Throwable e) { log("ui native animation", e); }
                    };
                    if (handler.getLooper().isCurrentThread()) change.run(); else handler.post(change);
                }
            } else {
                // AOSP fallback: only the handle drawable's view, never its gesture-capture container.
                Object v = first(field(navBar.get(), "mView"), call(navBar.get(), "getView"));
                Object dispatcher = call(v, "getHomeHandle");
                Object current = call(dispatcher, "getCurrentView");
                if (current instanceof View handle) {
                    View prior = legacyHandle.get();
                    if (prior != null && prior != handle) prior.setTransitionAlpha(1f);
                    if (hide && prior != handle) handle.setTransitionAlpha(0f);
                    if (!hide && prior == handle) handle.setTransitionAlpha(1f);
                    legacyHandle = new WeakReference<>(hide ? handle : null);
                    appliedHide = hide;
                }
            }
            Object target = transitions.get();
            if (target == null) {
                target = first(field(navBar.get(), "mNavigationBarTransitions"), field(navBar.get(), "mBarTransitions"));
                if (target != null && background != null && background.getDeclaringClass().isInstance(target)) {
                    transitions = new WeakReference<>(target);
                    nativeBg = num(field(field(target, "mBarBackground"), "mMode"), num(field(target, "mMode"), -1));
                }
            }
            boolean force = clearsBackground(mode);
            if (target != null && background != null && nativeBg >= 0 && force != forcedBg) {
                skipBackgroundHook = true;
                try { background.invoke(target, force ? transparent : nativeBg, true); forcedBg = force; }
                finally { skipBackgroundHook = false; }
            }
        } catch (Throwable e) { log("ui refresh", e); }
    }
}
