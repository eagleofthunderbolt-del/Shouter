package org.hei.shouter.platform

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShouterRuntimePreferencesTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun clearStores() {
        context.getSharedPreferences("shouter_runtime", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("shouter_owner_control", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun absentLegacyStateDefaultsMasterOffAndLeavesAutoFollowUnchosen() {
        clearStores()
        val preferences = ShouterRuntimePreferences(context)
        preferences.migrateLegacyStateIfNeeded()
        assertFalse(preferences.masterEnabled())
        assertFalse(preferences.autoFollowConfigured())
        preferences.setAutoFollowEnabled(true)
        assertTrue(preferences.autoFollowConfigured())
        assertTrue(ShouterRuntimePreferences(context).autoFollowEnabled())
    }

    @Test fun legacyActiveStateMigratesMasterOn() {
        clearStores()
        context.getSharedPreferences("shouter_owner_control", Context.MODE_PRIVATE)
            .edit().putBoolean("owner_pause_active", false).commit()
        val preferences = ShouterRuntimePreferences(context)
        preferences.migrateLegacyStateIfNeeded()
        assertTrue(preferences.masterEnabled())
    }

    @Test fun legacyPausedStateMigratesMasterOff() {
        clearStores()
        context.getSharedPreferences("shouter_owner_control", Context.MODE_PRIVATE)
            .edit().putBoolean("owner_pause_active", true).commit()
        val preferences = ShouterRuntimePreferences(context)
        preferences.migrateLegacyStateIfNeeded()
        assertFalse(preferences.masterEnabled())
    }

    @Test fun corruptWrongTypedLegacyStateFailsClosedAndPersistsMasterOff() {
        clearStores()
        context.getSharedPreferences("shouter_owner_control", Context.MODE_PRIVATE)
            .edit().putString("owner_pause_active", "not-a-boolean").commit()
        val preferences = ShouterRuntimePreferences(context)
        preferences.migrateLegacyStateIfNeeded()
        assertFalse(preferences.masterEnabled())
        assertFalse(ShouterRuntimePreferences(context).masterEnabled())
    }

    @Test fun corruptRuntimePreferencesFailClosed() {
        clearStores()
        context.getSharedPreferences("shouter_runtime", Context.MODE_PRIVATE).edit()
            .putString("master_enabled", "corrupt")
            .putString("auto_follow_enabled", "corrupt")
            .putString("accessibility_disclosure_accepted", "corrupt")
            .commit()
        val preferences = ShouterRuntimePreferences(context)
        preferences.migrateLegacyStateIfNeeded()
        assertFalse(preferences.masterEnabled())
        assertFalse(preferences.autoFollowConfigured())
        assertFalse(preferences.autoFollowEnabled())
        assertFalse(preferences.accessibilityDisclosureAccepted())
    }

    @Test fun withdrawingAccessibilityConsentTurnsMasterOff() {
        clearStores()
        val preferences = ShouterRuntimePreferences(context)
        preferences.migrateLegacyStateIfNeeded()
        assertFalse(preferences.accessibilityDisclosureAccepted())
        preferences.setAccessibilityDisclosureAccepted(true)
        assertTrue(preferences.accessibilityDisclosureAccepted())
        preferences.setMasterEnabled(true)
        assertTrue(preferences.masterEnabled())
        preferences.setAccessibilityDisclosureAccepted(false)
        assertFalse(preferences.accessibilityDisclosureAccepted())
        assertFalse(preferences.masterEnabled())
    }

    @Test fun masterStatePersistsAcrossRuntimeRecreation() {
        clearStores()
        val preferences = ShouterRuntimePreferences(context)
        preferences.migrateLegacyStateIfNeeded()
        preferences.setMasterEnabled(true)
        assertTrue(ShouterRuntimePreferences(context).masterEnabled())
        ShouterRuntimePreferences(context).setMasterEnabled(false)
        assertFalse(ShouterRuntimePreferences(context).masterEnabled())
    }
}
