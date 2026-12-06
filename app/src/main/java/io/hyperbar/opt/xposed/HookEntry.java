package io.hyperbar.opt.xposed;

import java.util.concurrent.atomic.AtomicBoolean;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class HookEntry implements IXposedHookLoadPackage {
    private static final AtomicBoolean FRAMEWORK = new AtomicBoolean(), UI = new AtomicBoolean(), SELF = new AtomicBoolean();
    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam p) {
        try {
            if ("android".equals(p.packageName) && ("android".equals(p.processName) || "system_server".equals(p.processName))
                    && FRAMEWORK.compareAndSet(false, true)) {
                new FrameworkHooks(p.classLoader);
                XposedBridge.log("HyperBarOpt: framework entry installed");
            } else if ("com.android.systemui".equals(p.packageName) && p.packageName.equals(p.processName)
                    && UI.compareAndSet(false, true)) {
                new SystemUiHooks(p.classLoader);
            } else if ("io.hyperbar.opt".equals(p.packageName) && p.packageName.equals(p.processName)
                    && SELF.compareAndSet(false, true)) {
                Class<?> probe = Class.forName("io.hyperbar.opt.core.ModuleProbe", false, p.classLoader);
                XposedBridge.hookMethod(Reflect.method(probe, "isSelfHooked"), XC_MethodReplacement.returnConstant(true));
            }
        } catch (Throwable e) { Reflect.log("load " + p.packageName, e); }
    }
}
