package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.hei.shouter.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiagnosticServiceManifestTest {
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private val context: Context
        get() = instrumentation.targetContext

    @Test
    fun diagnosticServiceIsRegisteredBehindTheSystemBindingPermission() {
        val component = ComponentName(context, ChatGptDiagnosticAccessibilityService::class.java)
        val serviceInfo = context.packageManager.getServiceInfo(
            component,
            PackageManager.GET_META_DATA
        )

        assertEquals(
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
            serviceInfo.permission
        )
        assertTrue(serviceInfo.exported)
        assertNotNull(serviceInfo.metaData)
        assertTrue(
            serviceInfo.metaData.containsKey(AccessibilityService.SERVICE_META_DATA)
        )
    }

    @Test
    fun diagnosticConfigurationIsRestrictedToWindowStateMetadata() {
        val component = ComponentName(context, ChatGptDiagnosticAccessibilityService::class.java)
        val serviceInfo = context.packageManager.getServiceInfo(
            component,
            PackageManager.GET_META_DATA
        )
        val resourceId = serviceInfo.metaData.getInt(AccessibilityService.SERVICE_META_DATA)
        val parser = context.resources.getXml(resourceId)

        try {
            var eventTypes = 0
            var canRetrieveWindowContent = true
            var canRequestFilterKeyEvents = true
            var packageNames: String? = null

            while (parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    eventTypes = parser.getAttributeIntValue(
                        ANDROID_NAMESPACE,
                        "accessibilityEventTypes",
                        0
                    )
                    canRetrieveWindowContent = parser.getAttributeBooleanValue(
                        ANDROID_NAMESPACE,
                        "canRetrieveWindowContent",
                        true
                    )
                    canRequestFilterKeyEvents = parser.getAttributeBooleanValue(
                        ANDROID_NAMESPACE,
                        "canRequestFilterKeyEvents",
                        true
                    )
                    packageNames = parser.getAttributeValue(
                        ANDROID_NAMESPACE,
                        "packageNames"
                    )
                    break
                }
                parser.next()
            }

            assertEquals(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, eventTypes)
            assertFalse(canRetrieveWindowContent)
            assertFalse(canRequestFilterKeyEvents)
            assertEquals(DiagnosticObservationGate.CHATGPT_PACKAGE, packageNames)
        } finally {
            parser.close()
        }
    }

    @Test
    fun freshInstallOwnerControlsStartWithObservationOffAndConsentUnset() {
        context.getSharedPreferences("shouter_runtime", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        context.getSharedPreferences("shouter_owner_control", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)

        try {
            val preferences = ShouterRuntimePreferences(context)
            assertFalse(preferences.masterEnabled())
            assertFalse(preferences.accessibilityDisclosureAccepted())
            assertFalse(preferences.autoFollowConfigured())
        } finally {
            activity.finish()
        }
    }

    @Test
    fun ownerControlsActivityCanLaunchInTheEmulator() {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)

        try {
            assertNotNull(activity)
            assertEquals(MainActivity::class.java.name, activity.javaClass.name)
        } finally {
            activity.finish()
        }
    }

    companion object {
        private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
    }
}
