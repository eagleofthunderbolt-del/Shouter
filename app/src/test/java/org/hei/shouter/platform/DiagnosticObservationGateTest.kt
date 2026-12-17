package org.hei.shouter.platform

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticObservationGateTest {
    @Test fun rejectsWhenMasterIsOff() {
        assertFalse(
            DiagnosticObservationGate.accepts(
                masterEnabled = false,
                disclosureAccepted = true,
                eventPackageName = DiagnosticObservationGate.CHATGPT_PACKAGE
            )
        )
    }

    @Test fun rejectsWhenDisclosureIsNotAccepted() {
        assertFalse(
            DiagnosticObservationGate.accepts(
                masterEnabled = true,
                disclosureAccepted = false,
                eventPackageName = DiagnosticObservationGate.CHATGPT_PACKAGE
            )
        )
    }

    @Test fun rejectsEveryNonChatGptPackage() {
        assertFalse(
            DiagnosticObservationGate.accepts(
                masterEnabled = true,
                disclosureAccepted = true,
                eventPackageName = "com.example.other"
            )
        )
    }

    @Test fun rejectsNullPackage() {
        assertFalse(
            DiagnosticObservationGate.accepts(
                masterEnabled = true,
                disclosureAccepted = true,
                eventPackageName = null
            )
        )
    }

    @Test fun acceptsOnlyExplicitlyEnabledAndConsentedChatGptEvents() {
        assertTrue(
            DiagnosticObservationGate.accepts(
                masterEnabled = true,
                disclosureAccepted = true,
                eventPackageName = DiagnosticObservationGate.CHATGPT_PACKAGE
            )
        )
    }
}
