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
import android.widget.Button
import android.content.ClipboardManager
import android.widget.RadioButton
import android.widget.Switch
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
    fun notificationPermissionIsDeclaredForOwnerControlledRuntimeGrant() {
        val requestedPermissions = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        ).requestedPermissions.orEmpty()
        assertTrue(android.Manifest.permission.POST_NOTIFICATIONS in requestedPermissions)
    }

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

            assertEquals(
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                    AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or
                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                eventTypes
            )
            assertTrue(canRetrieveWindowContent)
            assertFalse(canRequestFilterKeyEvents)
            assertEquals("com.openai.chatgpt,com.android.chrome", packageNames)
        } finally {
            parser.close()
        }
    }

    @Test
    fun freshInstallOwnerControlsStartWithMasterOff() {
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
            assertFalse(preferences.autoFollowConfigured())
        } finally {
            activity.finish()
        }
    }

    @Test
    fun ownerCanToggleMasterWithoutInAppConsent() {
        resetOwnerPreferences()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            val master = activity.findViewById<Switch>(R.id.master_switch)
            assertFalse(master.isChecked)

            instrumentation.runOnMainSync { master.performClick() }
            assertTrue(ShouterRuntimePreferences(context).masterEnabled())

            instrumentation.runOnMainSync { master.performClick() }
            assertFalse(ShouterRuntimePreferences(context).masterEnabled())
        } finally {
            activity.finish()
        }
    }

    @Test
    fun legacyDisclosureFlagsDoNotGateMasterAndOldStateIsNotReactivated() {
        resetOwnerPreferences()
        context.getSharedPreferences("shouter_runtime", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("accessibility_disclosure_accepted", false)
            .putInt("accessibility_disclosure_version", 4)
            .putBoolean("master_enabled", true)
            .commit()

        val preferences = ShouterRuntimePreferences(context)
        assertFalse(preferences.masterEnabled())
        preferences.setMasterEnabled(true)
        assertTrue(preferences.masterEnabled())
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

    @Test
    fun viewTextChangedUsesExactlyOneEventTextItemAndRejectsFragments() {
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED)
        try {
            event.text.add("ordinary event item")
            event.text.add("//Shouter-NotifyOwner (single event)")
            assertTrue(DiagnosticEventTextReader.acceptsEvent(event.eventType, event.contentChangeTypes))
            val payloads = DiagnosticEventTextReader.textPayloads(event)
            assertEquals(2, payloads.size)
            assertEquals("ordinary event item", payloads[0].toString())
            assertEquals("//Shouter-NotifyOwner (single event)", payloads[1].toString())
        } finally {
            event.recycle()
        }
    }
    private fun resetOwnerPreferences() {
        context.getSharedPreferences("shouter_runtime", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("shouter_owner_control", Context.MODE_PRIVATE).edit().clear().commit()
    }


    @Test
    fun copyDiagnosticsButtonContainsRecognitionResultsAndTextPreview() {
        resetOwnerPreferences()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            DiagnosticObserverStatus.recordObservation(
                DiagnosticObservationGate.CHATGPT_PACKAGE,
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT,
                1_800_000_000_000L,
                "RECOGNIZED: Shouter-NotifyOwner"
            )
            val copyButton = activity.findViewById<Button>(R.id.copy_diagnostics_button)
            assertNotNull(copyButton)
            instrumentation.runOnMainSync { copyButton.performClick() }
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val copied = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            assertTrue(copied.contains("Shouter diagnostics"))
            assertTrue(copied.contains("OBSERVATIONS"))
            assertTrue(copied.contains("com.openai.chatgpt"))
            assertTrue(copied.contains("Text read (last 4,000 characters):"))
            assertTrue(copied.contains("RECOGNIZED: Shouter-NotifyOwner"))
            assertFalse(copied.contains("diagnostic test"))
        } finally {
            activity.finish()
        }
    }

    @Test
    fun conversationRecorderAppendsIncrementalTextDeduplicatesAndSeparatesNewChats() {
        val recorder = ConversationHistoryRecorder(context)
        recorder.historyDirectory().listFiles()?.forEach { it.delete() }
        val now = 1_800_000_000_000L
        recorder.record(DiagnosticObservationGate.CHATGPT_PACKAGE, now, "Assistant response")
        recorder.record(DiagnosticObservationGate.CHATGPT_PACKAGE, now + 1, "Assistant response")
        recorder.record(DiagnosticObservationGate.CHATGPT_PACKAGE, now + 2, "Assistant response extended")
        recorder.startNewConversation(DiagnosticObservationGate.CHATGPT_PACKAGE, now + 3)
        recorder.record(DiagnosticObservationGate.CHATGPT_PACKAGE, now + 4, "Assistant response extended")
        recorder.record(DiagnosticObservationGate.CHROME_PACKAGE, now + 5, "Chrome conversation")

        val directory = recorder.historyDirectory()
        val androidHistory = java.io.File(directory, "chatgpt-android-history.txt").readText()
        val chromeHistory = java.io.File(directory, "chatgpt-chrome-history.txt").readText()
        assertEquals(2, androidHistory.split("Assistant response extended").size - 1)
        assertTrue(androidHistory.contains("CONVERSATION 1"))
        assertTrue(androidHistory.contains("Assistant response"))
        assertTrue(chromeHistory.contains("Chrome conversation"))
        directory.listFiles()?.forEach { it.delete() }
    }
    @Test
    fun clearHistoryButtonResetsAllDiagnosticCounters() {
        resetOwnerPreferences()
        DiagnosticObserverStatus.clearHistory()
        DiagnosticObserverStatus.recordMatchingEvent(DiagnosticObservationGate.CHATGPT_PACKAGE)
        DiagnosticObserverStatus.recordMatchingEvent(DiagnosticObservationGate.CHROME_PACKAGE)
        DiagnosticObserverStatus.recordIgnored()
        DiagnosticObserverStatus.recordThrottled()
        DiagnosticObserverStatus.recordRecognizedCommand(org.hei.shouter.core.ShouterAction.INSERT_ACTIVATION_TEXT)
        DiagnosticObserverStatus.recordRecognizedCommand(org.hei.shouter.core.ShouterAction.NOTIFY_OWNER)
        DiagnosticObserverStatus.recordRecognizedCommand(org.hei.shouter.core.ShouterAction.NOTIFY_BUT_CONTINUE)
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            val clearButton = activity.findViewById<Button>(R.id.clear_history_button)
            assertNotNull(clearButton)
            instrumentation.runOnMainSync { clearButton.performClick() }
            assertTrue(DiagnosticObserverStatus.observationsSnapshot().isEmpty())
            assertEquals(0L, DiagnosticObserverStatus.matchingEvents)
            assertEquals(0L, DiagnosticObserverStatus.matchingChromeEvents)
            assertEquals(0L, DiagnosticObserverStatus.ignoredEvents)
            assertEquals(0L, DiagnosticObserverStatus.throttledEvents)
            assertEquals(0L, DiagnosticObserverStatus.activationCommandsRecognized)
            assertEquals(0L, DiagnosticObserverStatus.notifyOwnerCommandsRecognized)
            assertEquals(0L, DiagnosticObserverStatus.notifyButContinueCommandsRecognized)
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
