package io.github.wangnan05563.airmirror.ui

import java.io.File

/**
 * 单测截图输出目录。
 *
 * 默认写到 `app/build/test-screenshots/<docsRelative>`：普通单测/发布构建不再重刷已提交的
 * `docs/assets` 下 PNG，避免测试跑完后工作区变脏、阻断下一次 release 的干净工作树校验。
 * 确实需要更新文档截图时，设置环境变量 `AIRMIRROR_UPDATE_DOCS_SCREENSHOTS=1`
 * （或 JVM 参数 `-Dairmirror.updateDocsScreenshots=true`）再跑对应测试，才会写回 docs/assets。
 */
internal object ScreenshotOutput {
    fun dir(projectRoot: File, docsRelative: String): File {
        val updateDocs = System.getenv("AIRMIRROR_UPDATE_DOCS_SCREENSHOTS") == "1" ||
            System.getProperty("airmirror.updateDocsScreenshots") == "true"
        val base = if (updateDocs) {
            File(projectRoot, "docs/assets/$docsRelative")
        } else {
            File(projectRoot, "app/build/test-screenshots/$docsRelative")
        }
        base.mkdirs()
        return base
    }
}