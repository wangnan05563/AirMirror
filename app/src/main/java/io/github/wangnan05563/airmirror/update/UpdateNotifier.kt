package io.github.wangnan05563.airmirror.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File

/**
 * 更新包下载完成通知。
 *
 * 用户退出页面后，Activity 不能保证还活着；通知是唯一还能把「安装」入口递到用户手里的通道。
 * 点击通知直接拉起系统安装器，不经过 App 主页，避免「回到 App 还要再点一次检查更新」。
 */
object UpdateNotifier {

    fun notifyReady(context: Context, file: File, versionName: String) {
        if (!canPost(context)) return
        createChannel(context)
        val install = PendingIntent.getActivity(
            context,
            REQUEST_INSTALL,
            ApkInstaller.install(context, file),
            pendingFlags(),
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        val notification = builder
            .setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setContentTitle("AirMirror 更新已下载")
            .setContentText("点此安装 $versionName")
            .setContentIntent(install)
            .setAutoCancel(true)
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, notification)
        }
    }

    fun cancel(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        }
    }

    private fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "应用更新", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "更新包下载完成后提醒安装"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun pendingFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

    private const val CHANNEL_ID = "airmirror-update"
    private const val NOTIFICATION_ID = 41524
    private const val REQUEST_INSTALL = 41525
}