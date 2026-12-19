package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccessibilityNotificationTimeoutTest {
    @Test
    fun eventNotificationTimeoutIsZeroForImmediateAccessibilityEvents() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val component = ComponentName(context, ChatGptDiagnosticAccessibilityService::class.java)
        val info = context.packageManager.getServiceInfo(component, PackageManager.GET_META_DATA)
        val resourceId = info.metaData.getInt(AccessibilityService.SERVICE_META_DATA)
        val parser = context.resources.getXml(resourceId)
        try {
            var timeout = -1
            while (parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    timeout = parser.getAttributeIntValue(
                        "http://schemas.android.com/apk/res/android",
                        "notificationTimeout",
                        -1
                    )
                    break
                }
                parser.next()
            }
            assertEquals(0, timeout)
        } finally {
            parser.close()
        }
    }
}