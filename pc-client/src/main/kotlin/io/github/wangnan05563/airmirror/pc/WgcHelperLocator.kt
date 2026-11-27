package io.github.wangnan05563.airmirror.pc

import java.io.File

/**
 * 查找可选的 Windows Graphics Capture helper。
 *
 * helper 是独立的原生程序，缺失或版本不匹配时上层直接回退 GDI/BitBlt，
 * 不影响主 PC 客户端启动。
 */
object WgcHelperLocator {
    fun resolve(): File? {
        val candidates = ArrayList<File>()
        System.getProperty("airmirror.wgcHelper")?.takeIf { it.isNotBlank() }?.let { candidates += File(it) }
        System.getenv("AIRMIRROR_WGC_HELPER")?.takeIf { it.isNotBlank() }?.let { candidates += File(it) }
        val appHome = File(System.getProperty("app.home") ?: System.getenv("APP_HOME") ?: System.getProperty("user.dir"))
        val userDir = File(System.getProperty("user.dir"))
        for (root in listOf(appHome, userDir)) {
            candidates += File(root, "airmirror-wgc-helper.exe")
            candidates += File(root, "wgc-helper.exe")
            candidates += File(root, "wgc-helper/airmirror-wgc-helper.exe")
        }
        candidates.firstOrNull { it.isFile }?.let { return it }
        val path = System.getenv("PATH") ?: return null
        for (dir in path.split(File.pathSeparatorChar)) {
            for (name in listOf("airmirror-wgc-helper.exe", "wgc-helper.exe")) {
                val file = File(dir, name)
                if (file.isFile) return file
            }
        }
        return null
    }
}
