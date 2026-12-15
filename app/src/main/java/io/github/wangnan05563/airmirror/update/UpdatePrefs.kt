package io.github.wangnan05563.airmirror.update

import android.content.Context
import java.io.File

/**
 * 更新包下载完成后的待安装记录。
 *
 * 下载完成后用户可能直接退出，Activity 的线程和回调都不再可靠；把「文件 + 版本」落到
 * SharedPreferences，下次启动还能提示安装，避免出现「已经下完却永远装不上」的断链。
 */
object UpdatePrefs {

    data class Pending(val path: String, val versionName: String, val versionCode: Long)

    fun save(context: Context, file: File, versionName: String, versionCode: Long) {
        prefs(context).edit()
            .putString(KEY_PATH, file.absolutePath)
            .putString(KEY_NAME, versionName)
            .putLong(KEY_CODE, versionCode)
            .apply()
    }

    /** 只返回文件仍在的记录；缓存被系统清掉时顺手清掉这条记录。 */
    fun pending(context: Context): Pending? {
        val prefs = prefs(context)
        val path = prefs.getString(KEY_PATH, null) ?: return null
        val file = File(path)
        if (!file.isFile) {
            clear(context)
            return null
        }
        return Pending(
            path = path,
            versionName = prefs.getString(KEY_NAME, "").orEmpty(),
            versionCode = prefs.getLong(KEY_CODE, 0L),
        )
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private const val FILE = "airmirror-update"
    private const val KEY_PATH = "pending_path"
    private const val KEY_NAME = "pending_name"
    private const val KEY_CODE = "pending_code"
}