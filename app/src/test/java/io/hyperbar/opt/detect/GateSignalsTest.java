package io.hyperbar.opt.detect;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public final class GateSignalsTest {
    @Test public void privacyRequiresBothAnAgreementAndAnActionAcrossVisibleNodes() {
        GateSignals gate = new GateSignals();
        gate.observe("阅读我们的 USER AGREEMENT 或隐私政策");
        assertEquals("", gate.reason(false, false));
        gate.observe("Decline");
        assertEquals(GateSignals.PRIVACY_REASON, gate.reason(false, false));
        assertEquals(GateSignals.PRIVACY_REASON, gate.reason(true, true));
    }

    @Test public void tabsPreventTextFalsePositivesUnlessThereIsAnOverlay() {
        GateSignals gate = new GateSignals();
        gate.observe("我的");
        gate.observe("立即登录");
        assertEquals(GateSignals.LOGIN_REASON, gate.reason(false, false));
        assertEquals("", gate.reason(false, true));
        assertEquals(GateSignals.DIALOG_REASON, gate.reason(true, true));
        gate.observe("去授权");
        assertEquals(GateSignals.PERMISSION_REASON, gate.reason(true, true));
        assertEquals("", gate.reason(false, true));
    }

    @Test public void guidesAndGenericDialogsAreRecognizedButPlainLoginIsNotAStandaloneWall() {
        GateSignals gate = new GateSignals();
        gate.observe("登录");
        assertEquals("", gate.reason(false, false));
        assertEquals(GateSignals.DIALOG_REASON, gate.reason(true, false));
        gate.observe("Get Started");
        assertEquals(GateSignals.GUIDE_REASON, gate.reason(false, false));
    }
}
