package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * T08576：文件任务会话的传输、取消、失败与清理闭环。
 *
 * 两个 session 通过内存队列互连，测试逐帧泵送而不是直接同步递归，
 * 这样既能复现网络线程的真实交错，也能在传输中途插入取消与篡改。
 */
class FileTransferSessionTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var aShare: File
    private lateinit var bShare: File
    private lateinit var aDownload: File
    private lateinit var bDownload: File
    private lateinit var a: FileTransferSession
    private lateinit var b: FileTransferSession
    private val queue = ArrayDeque<() -> Unit>()
    private var aAuthorized = true
    private var bAuthorized = true

    @Before
    fun setUp() {
        aShare = temp.newFolder("a-share")
        bShare = temp.newFolder("b-share")
        aDownload = temp.newFolder("a-download")
        bDownload = temp.newFolder("b-download")
        a = FileTransferSession(
            shareRoot = aShare,
            downloadRoot = aDownload,
            authorized = { aAuthorized },
            send = { payload -> b.onPayload(payload); true },
            chunkSize = CHUNK,
            dispatch = { block -> synchronized(queue) { queue.addLast(block) } },
        )
        b = FileTransferSession(
            shareRoot = bShare,
            downloadRoot = bDownload,
            authorized = { bAuthorized },
            send = { payload -> a.onPayload(payload); true },
            chunkSize = CHUNK,
            dispatch = { block -> synchronized(queue) { queue.addLast(block) } },
        )
    }

    @Test
    fun `上传成功并校验临时文件已清理`() {
        val src = newSource("payload.bin", 20_000)
        val id = a.upload(src, "")!!
        pump()

        val task = a.tasksSnapshot().first { it.id == id }
        assertEquals(FileTransferSession.Status.COMPLETED, task.status)
        assertArrayEquals(src.readBytes(), File(bShare, "payload.bin").readBytes())
        assertTempClean(bShare)
    }

    @Test
    fun `下载成功且保留中文文件名`() {
        File(bShare, "说明 文档.txt").writeText("hello 文件")
        val id = a.requestDownload("说明 文档.txt")!!
        pump()

        val task = a.tasksSnapshot().first { it.id == id }
        assertEquals(FileTransferSession.Status.COMPLETED, task.status)
        assertEquals("hello 文件", File(aDownload, "说明 文档.txt").readText())
        assertTempClean(aDownload)
    }

    @Test
    fun `对端未授权时上传被拒且不落盘`() {
        bAuthorized = false
        val src = newSource("secret.bin", 8_000)
        val id = a.upload(src, "")!!
        pump()

        val task = a.tasksSnapshot().first { it.id == id }
        assertEquals(FileTransferSession.Status.FAILED, task.status)
        assertEquals(FileErrorCode.NOT_AUTHORIZED, task.errorCode)
        assertFalse(File(bShare, "secret.bin").exists())
        assertTempClean(bShare)
    }

    @Test
    fun `传输中途取消后两端任务取消且无临时文件`() {
        val src = newSource("big.bin", 200_000)
        val id = a.upload(src, "")!!
        pump(20)
        a.cancel(id)
        pump()

        val task = a.tasksSnapshot().first { it.id == id }
        assertEquals(FileTransferSession.Status.CANCELLED, task.status)
        val remote = b.tasksSnapshot().firstOrNull { it.id == id }
        assertTrue(remote == null || remote.status == FileTransferSession.Status.CANCELLED)
        assertFalse(File(bShare, "big.bin").exists())
        assertTempClean(bShare)
    }

    @Test
    fun `中途关闭文件授权立即终止接收`() {
        val src = newSource("revoked.bin", 200_000)
        val id = a.upload(src, "")!!
        pump(20)
        bAuthorized = false
        pump()

        val task = a.tasksSnapshot().first { it.id == id }
        assertEquals(FileTransferSession.Status.FAILED, task.status)
        assertEquals(FileErrorCode.NOT_AUTHORIZED, task.errorCode)
        assertFalse(File(bShare, "revoked.bin").exists())
        assertTempClean(bShare)
    }

    @Test
    fun `摘要不匹配时失败并删除临时文件`() {
        val src = newSource("tampered.bin", 12_000)
        val id = a.upload(src, "")!!
        var guard = 0
        while (guard++ < 10_000) {
            val progress = a.tasksSnapshot().first { it.id == id }
            if (progress.status != FileTransferSession.Status.WAITING &&
                progress.status != FileTransferSession.Status.RUNNING
            ) {
                break
            }
            if (progress.status == FileTransferSession.Status.RUNNING &&
                progress.transferredBytes >= src.length()
            ) {
                break
            }
            pumpOne()
        }
        // 发送端已发 done、接收端还没处理时篡改落盘内容，模拟传输损坏。
        val part = File(bShare, "${FileTransferSession.TEMP_DIR}/$id.part")
        assertTrue(part.exists())
        part.writeBytes(ByteArray(10))
        pump()

        val task = a.tasksSnapshot().first { it.id == id }
        assertEquals(FileTransferSession.Status.FAILED, task.status)
        assertEquals(FileErrorCode.HASH_MISMATCH, task.errorCode)
        assertFalse(File(bShare, "tampered.bin").exists())
        assertTempClean(bShare)
    }

    @Test
    fun `路径穿越与非法目标目录被拒`() {
        val src = newSource("ok.bin", 4096)
        val id = a.upload(src, "../outside")!!
        pump()
        val task = a.tasksSnapshot().first { it.id == id }
        assertEquals(FileTransferSession.Status.FAILED, task.status)
        assertEquals(FileErrorCode.BAD_PATH, task.errorCode)

        val downloadId = a.requestDownload("../secret.txt")!!
        pump()
        val download = a.tasksSnapshot().first { it.id == downloadId }
        assertEquals(FileTransferSession.Status.FAILED, download.status)
        assertEquals(FileErrorCode.NOT_FOUND, download.errorCode)
    }

    @Test
    fun `目录列表只返回相对名并遵循授权`() {
        File(bShare, "子目录").mkdirs()
        File(bShare, "a.txt").writeText("x")
        var listed: List<FilePacketCodec.Entry> = emptyList()
        var code = ""
        a.onListResult = { _, entries, errorCode ->
            listed = entries
            code = errorCode
        }

        a.requestList("")
        pump()
        assertEquals("", code)
        assertTrue(listed.any { it.name == "子目录" && it.dir })
        assertTrue(listed.any { it.name == "a.txt" && !it.dir })

        bAuthorized = false
        a.requestList("")
        pump()
        assertEquals(FileErrorCode.NOT_AUTHORIZED, code)
    }

    @Test
    fun `已有活动任务时拒绝第二个上传`() {
        val src = newSource("first.bin", 200_000)
        val id = a.upload(src, "")!!
        pump(8)
        var notice = ""
        a.onNotice = { notice = it }
        assertNull(a.upload(newSource("second.bin", 1000), ""))
        assertEquals(FileErrorCode.readable(FileErrorCode.BUSY), notice)
        a.cancel(id)
        pump()
    }

    @Test
    fun `关闭会话清理所有进行中任务与临时文件`() {
        val src = newSource("closed.bin", 200_000)
        val id = a.upload(src, "")!!
        pump(20)
        b.close()
        pump()
        a.close()

        val task = a.tasksSnapshot().first { it.id == id }
        assertEquals(FileTransferSession.Status.CANCELLED, task.status)
        assertTempClean(bShare)
        assertTempClean(aDownload)
    }

    private fun newSource(name: String, size: Int): File =
        File(temp.root, name).apply { writeBytes(ByteArray(size) { (it % 253).toByte() }) }

    private fun pump(limit: Int = 20_000) {
        repeat(limit) {
            if (!pumpOne()) return
        }
    }

    private fun pumpOne(): Boolean {
        val block = synchronized(queue) { queue.removeFirstOrNull() } ?: return false
        block()
        return true
    }

    private fun assertTempClean(root: File) {
        val tempDir = File(root, FileTransferSession.TEMP_DIR)
        assertTrue(
            "临时目录不应残留：${tempDir.listFiles()?.joinToString()}",
            tempDir.listFiles().isNullOrEmpty(),
        )
    }

    private companion object {
        const val CHUNK = 4096
    }
}
