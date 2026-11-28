package io.github.wangnan05563.airmirror.p2a

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class P2AFgsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `projection grant is required before foreground service`() {
        assertEquals(P2AFgsPolicy.PROJECTION_DENIED, P2AFgsPolicy.denial(context, projectionGranted = false))
    }

    @Test
    fun `notification permission denial maps to foreground service denied`() {
        val app = context as Application
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertEquals(
            P2AFgsPolicy.FOREGROUND_SERVICE_DENIED,
            P2AFgsPolicy.denial(context, projectionGranted = true),
        )
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertNull(P2AFgsPolicy.denial(context, projectionGranted = true))
    }

    @Test
    fun `p2a channel is airmirror_control and notification is persistent with stop action`() {
        P2AForegroundNotification.ensureChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = manager.getNotificationChannel(P2AFgsPolicy.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)

        val notification = P2AForegroundNotification.build(context, P2AFgsPolicy.P2A_TEXT, p2a = true)
        assertEquals(P2AFgsPolicy.P2A_TEXT, notification.extras.getString(Notification.EXTRA_TEXT))
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals("停止共享", notification.actions.first().title.toString())
        assertFalse(notification.extras.getString(Notification.EXTRA_TEXT) == P2AFgsPolicy.A2P_TEXT)
    }

    @Test
    fun `a2p keeps original copy`() {
        val notification = P2AForegroundNotification.build(context, P2AFgsPolicy.A2P_TEXT, p2a = false)
        assertEquals("AirMirror 正在投屏", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(P2AFgsPolicy.A2P_TEXT, notification.extras.getString(Notification.EXTRA_TEXT))
    }
}
