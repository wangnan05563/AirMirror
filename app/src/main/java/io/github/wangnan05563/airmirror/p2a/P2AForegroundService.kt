package io.github.wangnan05563.airmirror.p2a

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import io.github.wangnan05563.airmirror.sender.CaptureService

/**
 * Android 14 P2A 前台服务口径：
 * - 类型必须是 mediaProjection，并在拿到系统授权后、首帧编码前 startForeground；
 * - 通知渠道固定 airmirror_control，常驻且带“停止共享”；
 * - 通知权限被关时入口置灰，不降级后台偷录。
 */
object P2AFgsPolicy {
    const val CHANNEL_ID = "airmirror_control"
    const val CHANNEL_NAME = "屏幕共享"
    const val P2A_TEXT = "正在共享屏幕给 PC · 点击停止"
    const val A2P_TEXT = "私有通道传输中"

    const val PROJECTION_DENIED = "projection_denied"
    const val FOREGROUND_SERVICE_DENIED = "foreground_service_denied"

    /** 返回拒绝码；null 表示可以启动前台服务。 */
    fun denial(context: Context, projectionGranted: Boolean): String? {
        if (!projectionGranted) return PROJECTION_DENIED
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return FOREGROUND_SERVICE_DENIED
        }
        return null
    }

    fun text(p2a: Boolean): String = if (p2a) P2A_TEXT else A2P_TEXT
}

object P2AForegroundNotification {
    const val NOTIFICATION_ID = 0x50413241 // "P2A"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(P2AFgsPolicy.CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    P2AFgsPolicy.CHANNEL_ID,
                    P2AFgsPolicy.CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "PC 远程查看 Android 屏幕"
                    setShowBadge(false)
                },
            )
        }
    }

    fun build(context: Context, contentText: String, p2a: Boolean): Notification {
        ensureChannel(context)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(context, P2AFgsPolicy.CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        val stop = PendingIntent.getService(
            context,
            0,
            Intent(context, CaptureService::class.java).setAction(CaptureService.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0),
        )
        val icon = android.R.drawable.ic_menu_close_clear_cancel
        if (Build.VERSION.SDK_INT >= 20) {
            builder.addAction(Notification.Action.Builder(icon, "停止共享", stop).build())
        } else {
            @Suppress("DEPRECATION")
            builder.addAction(icon, "停止共享", stop)
        }
        return builder
            .setContentTitle(if (p2a) "AirMirror 正在共享屏幕" else "AirMirror 正在投屏")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .build()
    }

    /** @return false 表示前台服务启动被系统拒绝（入口应显示 foreground_service_denied）。 */
    fun start(service: Service, contentText: String, p2a: Boolean): Boolean = try {
        val notification = build(service, contentText, p2a)
        if (Build.VERSION.SDK_INT >= 29) {
            service.startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } else {
            service.startForeground(NOTIFICATION_ID, notification)
        }
        true
    } catch (_: Throwable) {
        false
    }

    fun stop(service: Service) {
        runCatching { service.stopForeground(Service.STOP_FOREGROUND_REMOVE) }
    }
}
