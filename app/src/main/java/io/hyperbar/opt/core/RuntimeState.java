package io.hyperbar.opt.core;

import org.json.JSONException;
import org.json.JSONObject;
import static io.hyperbar.opt.core.ConfigModel.Mode;

public final class RuntimeState {
    public static final long MAX_AGE_MS = 18_000L;
    public final String foregroundPkg, reason, configRevision;
    public final Mode effectiveMode;
    public final boolean windowAdapted, navHiddenByApp, systemServerHookActive, imeVisible, eligible;
    public final int targetSdk, vsysui;
    public final long updatedAt;

    public RuntimeState(String pkg, Mode mode, String reason, boolean adapted, int targetSdk, int vsysui,
                        boolean navHidden, boolean active, long updatedAt, boolean imeVisible, boolean eligible,
                        String configRevision) {
        foregroundPkg = pkg; effectiveMode = mode; this.reason = reason; windowAdapted = adapted;
        this.targetSdk = targetSdk; this.vsysui = vsysui; navHiddenByApp = navHidden;
        systemServerHookActive = active; this.updatedAt = updatedAt; this.imeVisible = imeVisible;
        this.eligible = eligible; this.configRevision = configRevision;
    }
    public static RuntimeState empty() {
        return new RuntimeState("", Mode.NORMAL, "等待系统窗口状态", false, -1, 0, false, false, 0, false, false, "");
    }
    public RuntimeState heartbeat(long time) {
        return new RuntimeState(foregroundPkg, effectiveMode, reason, windowAdapted, targetSdk, vsysui,
                navHiddenByApp, true, time, imeVisible, eligible, configRevision);
    }
    public boolean activeNow(long now) {
        return systemServerHookActive && updatedAt > 0 && now >= updatedAt && now - updatedAt <= MAX_AGE_MS;
    }
    public boolean matches(String pkg, long now) { return !foregroundPkg.isEmpty() && foregroundPkg.equals(pkg) && activeNow(now); }
    public boolean sameDecision(RuntimeState old) {
        return old != null && foregroundPkg.equals(old.foregroundPkg) && effectiveMode == old.effectiveMode
                && reason.equals(old.reason) && windowAdapted == old.windowAdapted && targetSdk == old.targetSdk
                && vsysui == old.vsysui && navHiddenByApp == old.navHiddenByApp && imeVisible == old.imeVisible
                && eligible == old.eligible && configRevision.equals(old.configRevision);
    }
    public String toJson() {
        try {
            return new JSONObject().put("foregroundPkg", foregroundPkg).put("effectiveMode", effectiveMode.name())
                    .put("reason", reason).put("windowAdapted", windowAdapted).put("targetSdk", targetSdk)
                    .put("vsysui", vsysui).put("navHiddenByApp", navHiddenByApp)
                    .put("systemServerHookActive", systemServerHookActive).put("updatedAt", updatedAt)
                    .put("imeVisible", imeVisible).put("eligible", eligible).put("configRevision", configRevision).toString();
        } catch (JSONException e) { throw new IllegalStateException(e); }
    }
    public static RuntimeState fromJson(String raw) {
        if (raw == null) return empty();
        try {
            JSONObject j = new JSONObject(raw);
            return new RuntimeState(j.optString("foregroundPkg"), Mode.parse(j.optString("effectiveMode"), Mode.NORMAL),
                    j.optString("reason"), j.optBoolean("windowAdapted"), j.optInt("targetSdk", -1), j.optInt("vsysui"),
                    j.optBoolean("navHiddenByApp"), j.optBoolean("systemServerHookActive"), j.optLong("updatedAt"),
                    j.optBoolean("imeVisible"), j.optBoolean("eligible"), j.optString("configRevision"));
        } catch (JSONException e) { return empty(); }
    }
}
