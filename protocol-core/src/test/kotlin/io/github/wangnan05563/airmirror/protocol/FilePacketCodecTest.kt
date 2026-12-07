package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** T08576：文件任务载荷的严格编解码与旧端忽略口径。 */
class FilePacketCodecTest {

    private val taskId = "0123456789abcdef0123456789abcdef"

    @Test
    fun `offer 往返保留中文名与目录`() {
        val packet = FilePacketCodec.Packet(
            op = FilePacketCodec.OP_OFFER,
            taskId = taskId,
            name = "季度 报告&汇总.xlsx",
            dir = "文档/2026",
            size = 1024L,
        )
        val decoded = FilePacketCodec.decode(packet.encode())!!
        assertEquals(FilePacketCodec.OP_OFFER, decoded.op)
        assertEquals(taskId, decoded.taskId)
        assertEquals("季度 报告&汇总.xlsx", decoded.name)
        assertEquals("文档/2026", decoded.dir)
        assertEquals(1024L, decoded.size)
        assertEquals(packet, decoded)
    }

    @Test
    fun `目录列表结果往返含目录项`() {
        val packet = FilePacketCodec.Packet(
            op = FilePacketCodec.OP_LIST_RESULT,
            path = "下载",
            count = 2,
            entries = listOf(
                FilePacketCodec.Entry("照片", true, 0),
                FilePacketCodec.Entry("a b.txt", false, 42),
            ),
        )
        val decoded = FilePacketCodec.decode(packet.encode())!!
        assertEquals("下载", decoded.path)
        assertEquals(2, decoded.entries.size)
        assertTrue(decoded.entries[0].dir)
        assertEquals("a b.txt", decoded.entries[1].name)
        assertEquals(42L, decoded.entries[1].size)
    }

    @Test
    fun `块数据按二进制体传输`() {
        val body = ByteArray(4096) { (it % 251).toByte() }
        val packet = FilePacketCodec.Packet(
            op = FilePacketCodec.OP_CHUNK,
            taskId = taskId,
            seq = 7L,
            offset = 28_672L,
            body = body,
        )
        val decoded = FilePacketCodec.decode(packet.encode())!!
        assertEquals(7L, decoded.seq)
        assertEquals(28_672L, decoded.offset)
        assertArrayEquals(body, decoded.body)
    }

    @Test
    fun `未知 op 返回 null 交由调用方忽略`() {
        assertNull(FilePacketCodec.decode("v=1&op=file_future".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun `重复字段整帧拒绝`() {
        val payload = "v=1&op=file_list&path=a&path=b".toByteArray(Charsets.US_ASCII)
        expectReject(payload)
    }

    @Test
    fun `非 ASCII 头整帧拒绝`() {
        val payload = "v=1&op=file_list&path=中文".toByteArray(Charsets.UTF_8)
        expectReject(payload)
    }

    @Test
    fun `非法 taskId 整帧拒绝`() {
        val payload = "v=1&op=file_accept&taskId=bad!&offset=0".toByteArray(Charsets.US_ASCII)
        expectReject(payload)
    }

    @Test
    fun `非法失败码整帧拒绝`() {
        val payload = "v=1&op=file_error&taskId=$taskId&code=Bad%20Code".toByteArray(Charsets.US_ASCII)
        expectReject(payload)
    }

    @Test
    fun `块缺 seq 拒绝`() {
        val payload = "v=1&op=file_chunk&taskId=$taskId&offset=0".toByteArray(Charsets.US_ASCII)
        expectReject(payload)
    }

    @Test
    fun `空载荷拒绝`() {
        expectReject(ByteArray(0))
    }

    @Test
    fun `可读文案不包含异常或路径`() {
        val message = FileErrorCode.readable(FileErrorCode.IO_ERROR)
        assertTrue(message.isNotBlank())
        assertTrue(!message.contains("/"))
        assertTrue(!message.contains("Exception"))
        assertTrue(!message.contains("java."))
    }

    private fun expectReject(payload: ByteArray) {
        try {
            FilePacketCodec.decode(payload)
            fail("应当拒绝：${String(payload, Charsets.UTF_8)}")
        } catch (_: FilePacketCodec.FilePacketException) {
            // 期望路径
        }
    }
}
