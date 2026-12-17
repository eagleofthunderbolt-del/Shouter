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
import org.hei.shouter.R
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.Switch
import android.widget.TextView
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
    fun diagnosticConfigurationUsesSingleNodeTextChangeEventsWithoutTreeTraversal() {
        val component = ComponentName(context, ChatGptDiagnosticAccessibilityService::class.java)
        val serviceInfo = context.packageManager.getServiceInfo(
            component,
            PackageManager.GET_META_DATA
        )
        val resourceId = serviceInfo.metaData.getInt(AccessibilityService.SERVICE_META_DATA)
        val parser = context.resources.getXml(resourceId)

        try {
            var eventTypes = 0
            var canRetrieveWindowContent = false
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

            assertEquals(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, eventTypes)
            assertTrue(canRetrieveWindowContent)
            assertFalse(canRequestFilterKeyEvents)
            assertEquals("com.openai.chatgpt", packageNames)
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
    fun ownerCanEnableMasterOnlyAfterAcceptingDisclosureAndRevokeItSafely() {
        resetOwnerPreferences()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            val master = activity.findViewById<Switch>(R.id.master_switch)
            val consent = activity.findViewById<CheckBox>(R.id.accessibility_consent)
            assertFalse(master.isChecked)
            assertFalse(consent.isChecked)

            instrumentation.runOnMainSync { master.performClick() }
            assertFalse(ShouterRuntimePreferences(context).masterEnabled())

            instrumentation.runOnMainSync { consent.performClick() }
            assertTrue(ShouterRuntimePreferences(context).accessibilityDisclosureAccepted())
            instrumentation.runOnMainSync { master.performClick() }
            assertTrue(ShouterRuntimePreferences(context).masterEnabled())

            instrumentation.runOnMainSync { consent.performClick() }
            assertFalse(ShouterRuntimePreferences(context).accessibilityDisclosureAccepted())
            assertFalse(ShouterRuntimePreferences(context).masterEnabled())
        } finally {
            activity.finish()
        }
    }

    @Test
    fun autoFollowRequiresAnExplicitChoiceAndPersistsBothValues() {
        resetOwnerPreferences()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            val on = activity.findViewById<RadioButton>(R.id.auto_follow_on)
            val off = activity.findViewById<RadioButton>(R.id.auto_follow_off)
            assertFalse(ShouterRuntimePreferences(context).autoFollowConfigured())

            instrumentation.runOnMainSync { on.performClick() }
            assertTrue(ShouterRuntimePreferences(context).autoFollowConfigured())
            assertTrue(ShouterRuntimePreferences(context).autoFollowEnabled())

            instrumentation.runOnMainSync { off.performClick() }
            assertTrue(ShouterRuntimePreferences(context).autoFollowConfigured())
            assertFalse(ShouterRuntimePreferences(context).autoFollowEnabled())
        } finally {
            activity.finish()
        }
    }

    private fun resetOwnerPreferences() {
        context.getSharedPreferences("shouter_runtime", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("shouter_owner_control", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun aSingleAccessibilityNodeExposesItsOwnTextWithoutChildTraversal() {
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        val expectedText = "Earlier response\n> //Shouter-NotifyOwner (Need help)"
        val sourceView = TextView(activity).apply { text = expectedText }
        instrumentation.runOnMainSync { activity.setContentView(sourceView) }

        try {
            val node = android.view.accessibility.AccessibilityNodeInfo.obtain(sourceView)
                ?: throw AssertionError("Could not create accessibility node info")
            try {
                assertEquals(expectedText, node.text.toString())
                assertEquals(0, node.childCount)
            } finally {
                @Suppress("DEPRECATION")
                node.recycle()
            }

            val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            try {
                event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT
                assertEquals(
                    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                    event.eventType
                )
                assertEquals(
                    AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT,
                    event.contentChangeTypes
                )
            } finally {
                @Suppress("DEPRECATION")
                event.recycle()
            }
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
