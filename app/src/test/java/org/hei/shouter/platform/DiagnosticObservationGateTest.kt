package org.hei.shouter.platform

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticObservationGateTest {
    @Test fun rejectsWhenMasterIsOff() {
        assertFalse(DiagnosticObservationGate.accepts(false, DiagnosticObservationGate.CHATGPT_PACKAGE))
    }

    @Test fun rejectsEveryNonChatGptPackage() {
        assertFalse(DiagnosticObservationGate.accepts(true, "com.example.other"))
    }

    @Test fun rejectsNullPackage() {
        assertFalse(DiagnosticObservationGate.accepts(true, null))
    }

    @Test fun preferenceReadFailureFailsClosed() {
        assertFalse(DiagnosticObservationGate.preferencesAllowObservation {
            throw IllegalStateException("preference read failed")
        })
    }

    @Test fun acceptsSupportedPackageWhenMasterIsOnWithoutInAppConsent() {
        assertTrue(DiagnosticObservationGate.accepts(true, DiagnosticObservationGate.CHATGPT_PACKAGE))
        assertTrue(DiagnosticObservationGate.accepts(true, DiagnosticObservationGate.CHROME_PACKAGE))
        assertTrue(DiagnosticObservationGate.accepts(true, DiagnosticObservationGate.VIA_BROWSER_PACKAGE))
    }
}
