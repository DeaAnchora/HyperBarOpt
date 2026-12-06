package io.hyperbar.opt.core;

import org.junit.Test;
import static org.junit.Assert.*;
import static io.hyperbar.opt.core.ConfigModel.Mode;

public class RuntimeStateTest {
    @Test public void heartbeatExpiresAndNeverMatchesAnotherPackage() {
        long now = 50_000;
        RuntimeState r = new RuntimeState("example.active", Mode.HIDE_BAR, "测试", true,
                34, 0x200, false, true, 0, false, true, "revision").heartbeat(now);
        assertTrue(r.matches("example.active", now + RuntimeState.MAX_AGE_MS));
        assertFalse(r.matches("example.other", now));
        assertFalse(r.activeNow(now - 1));
        assertFalse(r.activeNow(now + RuntimeState.MAX_AGE_MS + 1));
        assertFalse(RuntimeState.empty().activeNow(now));
    }
    @Test public void runtimeJsonRoundTripPreservesDecisionAndSafetyGuards() {
        RuntimeState original = new RuntimeState("example.ime", Mode.NORMAL, "输入法可见", false,
                35, 0, true, true, 1234, true, true, "config");
        RuntimeState copy = RuntimeState.fromJson(original.toJson());
        assertTrue(original.sameDecision(copy));
        assertTrue(copy.imeVisible);
        assertTrue(copy.navHiddenByApp);
        assertTrue(copy.systemServerHookActive);
        assertEquals(1234, copy.updatedAt);
        assertFalse(RuntimeState.fromJson("broken json").systemServerHookActive);
    }
}
