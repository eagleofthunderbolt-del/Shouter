package org.hei.shouter.platform

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedPreferencesOwnerPauseStoreTest {
    @Test
    fun pauseAndOneShotClearancePersistAcrossStoreRecreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences("shouter_owner_control", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val firstStore = SharedPreferencesOwnerPauseStore(context)
        assertFalse(firstStore.isPausedForOwner())
        firstStore.setPausedForOwner(true)

        val recreatedStore = SharedPreferencesOwnerPauseStore(context)
        assertTrue(recreatedStore.isPausedForOwner())
        assertTrue(recreatedStore.grantExplicitOwnerClearance())

        val afterClearanceRequest = SharedPreferencesOwnerPauseStore(context)
        assertTrue(afterClearanceRequest.isPausedForOwner())
        assertTrue(afterClearanceRequest.consumeExplicitOwnerClearance())
        assertFalse(afterClearanceRequest.isPausedForOwner())
        assertFalse(afterClearanceRequest.consumeExplicitOwnerClearance())
    }
}
