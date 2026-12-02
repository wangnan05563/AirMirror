package io.github.wangnan05563.airmirror.compat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * T06833 第 4 项：API 31/32/34 兼容契约锁定。
 *
 * 工程没有为每个 SDK 单独写分支：31/32 走 <33 的通知分支，33+ 才请求 POST_NOTIFICATIONS，
 * 34+ 的前台服务类型由 Manifest 的 mediaProjection / connectedDevice 声明兜底；
 * 精确闹钟没有使用，因此不应声明 SCHEDULE_EXACT_ALARM。本测试把这些契约钉死，
 * 防止以后把权限或服务类型删掉而测试仍绿。
 */
class ApiCompatContractTest {

    private fun root(): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(8) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile ?: return@repeat
        }
        throw AssertionError("未定位到项目根，cwd=${System.getProperty("user.dir")}")
    }

    private fun source(path: String): String {
        val file = File(root(), path)
        assertTrue("缺少文件：$path", file.isFile)
        return file.readText()
    }

    @Test
    fun `manifest declares notification and foreground service permissions for api 33 plus`() {
        val manifest = source("app/src/main/AndroidManifest.xml")
        for (permission in listOf(
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
            "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE",
        )) {
            assertTrue("Manifest 缺少 $permission", manifest.contains(permission))
        }
        assertTrue("CaptureService 必须是 mediaProjection 类型", manifest.contains("foregroundServiceType=\"mediaProjection\""))
        assertTrue("ReceiverService 必须是 connectedDevice 类型", manifest.contains("foregroundServiceType=\"connectedDevice\""))
        assertFalse("没有使用精确闹钟，不应声明 SCHEDULE_EXACT_ALARM", manifest.contains("SCHEDULE_EXACT_ALARM"))
    }

    @Test
    fun `p2a foreground service handles api 33 notification denial and api 26 channel split`() {
        val service = source("app/src/main/java/io/github/wangnan05563/airmirror/p2a/P2AForegroundService.kt")
        assertTrue("33+ 必须检查 POST_NOTIFICATIONS", service.contains("SDK_INT >= 33"))
        assertTrue("通知被拒必须返回拒绝码", service.contains("Manifest.permission.POST_NOTIFICATIONS"))
        assertTrue("26 以下没有渠道，必须走无渠道 Builder", service.contains("SDK_INT >= 26"))
        assertTrue("P2A 渠道必须固定", service.contains("airmirror_control"))
    }

    @Test
    fun `receiver service creates its own low importance channel`() {
        val service = source("app/src/main/java/io/github/wangnan05563/airmirror/receiver/ReceiverService.kt")
        assertTrue("接收端必须使用 NotificationChannel", service.contains("NotificationChannel("))
        assertTrue("接收端渠道必须是低打扰", service.contains("IMPORTANCE_LOW"))
    }
}
