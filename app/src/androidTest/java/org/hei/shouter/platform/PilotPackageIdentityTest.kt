package org.hei.shouter.platform

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PilotPackageIdentityTest {
    @Test
    fun debugPilotUsesAnIsolatedApplicationId() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("org.hei.shouter.pilot", context.packageName)
    }
}