package io.github.wangnan05563.airmirror.p2a

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import io.github.wangnan05563.airmirror.protocol.ControlErrorCode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class P2AInjectionPolicyTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun cleanup() {
        P2AAccessibilityService.setConnectedForTest(false)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            null,
        )
    }

    @Test
    fun `api below 24 is unsupported`() {
        assertFalse(P2AInjectionPolicy.apiSupported(23))
        assertTrue(P2AInjectionPolicy.apiSupported(24))
    }

    @Test
    fun `disabled accessibility service is revoked`() {
        P2AAccessibilityService.setConnectedForTest(false)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "",
        )
        assertEquals(ControlErrorCode.ACCESSIBILITY_REVOKED.wire, P2AInjectionPolicy.denial(context, true, false))
    }

    @Test
    fun `enabled and connected service allows injection`() {
        val component = ComponentName(context, P2AAccessibilityService::class.java)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            component.flattenToString(),
        )
        P2AAccessibilityService.setConnectedForTest(true)
        assertTrue(P2AInjectionPolicy.isServiceEnabled(context))
        assertNull(P2AInjectionPolicy.denial(context, screenInteractive = true, keyguardLocked = false))
    }

    @Test
    fun `lock or background blocks injection`() {
        val component = ComponentName(context, P2AAccessibilityService::class.java)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            component.flattenToString(),
        )
        P2AAccessibilityService.setConnectedForTest(true)
        assertEquals(ControlErrorCode.DESKTOP_LOCKED.wire, P2AInjectionPolicy.denial(context, false, false))
        assertEquals(ControlErrorCode.DESKTOP_LOCKED.wire, P2AInjectionPolicy.denial(context, true, true))
    }

    @Test
    fun `service is registered for accessibility binding`() {
        val intent = android.content.Intent("android.accessibilityservice.AccessibilityService")
        val services = context.packageManager.queryIntentServices(intent, 0)
        assertTrue(
            services.any {
                it.serviceInfo.name == P2AAccessibilityService::class.java.name
            },
        )
    }

    @Test
    fun `xml declares gestures without window content`() {
        val parser = context.resources.getXml(io.github.wangnan05563.airmirror.R.xml.airmirror_accessibility)
        var found = false
        while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != org.xmlpull.v1.XmlPullParser.START_TAG) continue
            val ns = "http://schemas.android.com/apk/res/android"
            assertEquals("false", parser.getAttributeValue(ns, "canRetrieveWindowContent"))
            assertEquals("true", parser.getAttributeValue(ns, "canPerformGestures"))
            found = true
        }
        assertTrue(found)
    }
}
