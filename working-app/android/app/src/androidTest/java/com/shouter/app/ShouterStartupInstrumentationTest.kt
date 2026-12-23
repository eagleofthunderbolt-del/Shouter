package com.shouter.app

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShouterStartupInstrumentationTest {
    @Test
    fun installedPackageAndLaunchIntentAreAvailable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("com.shouter.app", context.packageName)
        assertNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
    }

    @Test
    fun mainActivityStartsOnTheEmulator() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertNotNull(activity.window)
                assertNotNull(activity.window.decorView)
            }
        }
    }

    @Test
    fun nativeDeveloperCommandProtocolIsAvailableInTheInstalledApp() {
        assertEquals(
            ShouterDeveloperProtocol.Command.FULL_STATUS,
            ShouterDeveloperProtocol.Command.fromWireName("full_status")
        )
        assertEquals(
            ShouterDeveloperProtocol.Command.RUN_SELF_TEST,
            ShouterDeveloperProtocol.Command.fromWireName("run_self_test")
        )
        assertEquals(null, ShouterDeveloperProtocol.Command.fromWireName("unknown"))
        assertEquals(true, ShouterDeveloperProtocol.isValidRequestId("90e60ee9-a943-445d-ac33-9f9aaa02f0d4"))
    }
}
