package io.github.wangnan05563.airmirror.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.wangnan05563.airmirror.pairing.DeviceStore
import io.github.wangnan05563.airmirror.privacy.Redactor
import io.github.wangnan05563.airmirror.ui.ReceiverActivity
import io.github.wangnan05563.airmirror.update.UpdateNotifier
import io.github.wangnan05563.airmirror.update.UpdatePrefs

/**
 * 开机自启（PRD FS-13）：用户开关默认开启。系统拦截 Activity 拉起时
 * 至少保留前台服务常驻，待连接页底部也常驻手动打开提示。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // 覆盖安装成功：旧的待安装包记录必须一起清掉，否则下次启动会重复提示「更新已下载」
        if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            UpdatePrefs.clear(context)
            UpdateNotifier.cancel(context)
        }
        if (!DeviceStore(context).autoStartEnabled()) {
            Log.i(TAG, "auto start disabled, skip $action")
            return
        }
        val started = runCatching { ReceiverService.start(context) }
            .onFailure { Log.w(TAG, "foreground service not started: ${Redactor.throwable(it)}") }
            .isSuccess
        val opened = runCatching {
            context.startActivity(
                Intent(context, ReceiverActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
        }.onFailure { Log.w(TAG, "receiver page not opened: ${Redactor.throwable(it)}") }.isSuccess
        Log.i(TAG, "auto start $action service=$started page=$opened")
    }

    private companion object {
        const val TAG = "AirMirrorBoot"
    }
}