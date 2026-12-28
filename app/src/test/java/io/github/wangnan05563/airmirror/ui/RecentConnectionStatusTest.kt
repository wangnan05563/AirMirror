package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentConnectionStatusTest {

    @Test
    fun `历史设备先显示检测中，窗口结束后未命中转离线`() {
        val tracker = RecentConnectionTracker()
        tracker.reset(listOf("fp-a", "fp-b"))
        assertEquals(RecentConnectionStatus.State.CHECKING, tracker.stateOf("fp-a"))
        assertEquals("检测中…", RecentConnectionStatus.label(tracker.stateOf("fp-a")))

        assertTrue(tracker.settle())
        assertEquals(RecentConnectionStatus.State.OFFLINE, tracker.stateOf("fp-a"))
        assertEquals(RecentConnectionStatus.State.OFFLINE, tracker.stateOf("fp-b"))
        assertEquals("离线", RecentConnectionStatus.label(tracker.stateOf("fp-a")))
        assertFalse("已经收口后重复 settle 不应再次触发重绘", tracker.settle())
    }

    @Test
    fun `发现回调让历史设备在线，丢失后回到离线，未知设备被忽略`() {
        val tracker = RecentConnectionTracker()
        tracker.reset(listOf("fp-a"))

        assertFalse(tracker.onSeen("fp-unknown"))
        assertTrue(tracker.onSeen("fp-a"))
        assertEquals(RecentConnectionStatus.State.ONLINE, tracker.stateOf("fp-a"))
        assertEquals("在线", RecentConnectionStatus.label(tracker.stateOf("fp-a")))
        assertFalse("重复命中同一台设备不应重复重绘", tracker.onSeen("fp-a"))

        tracker.settle()
        assertEquals("已经在线时窗口结束不能被打回离线", RecentConnectionStatus.State.ONLINE, tracker.stateOf("fp-a"))

        assertTrue(tracker.onLost("fp-a"))
        assertEquals(RecentConnectionStatus.State.OFFLINE, tracker.stateOf("fp-a"))
        assertFalse(tracker.onLost("fp-a"))
    }

    @Test
    fun `重扫时重置为检测中，离线设备迟到命中可升级为在线`() {
        val tracker = RecentConnectionTracker()
        tracker.reset(listOf("fp-a"))
        tracker.settle()
        assertEquals(RecentConnectionStatus.State.OFFLINE, tracker.stateOf("fp-a"))

        assertTrue(tracker.onSeen("fp-a"))
        assertEquals(RecentConnectionStatus.State.ONLINE, tracker.stateOf("fp-a"))

        tracker.reset(listOf("fp-a"))
        assertEquals(RecentConnectionStatus.State.CHECKING, tracker.stateOf("fp-a"))
        assertEquals("不在历史列表里的指纹按离线处理", RecentConnectionStatus.State.OFFLINE, tracker.stateOf("fp-missing"))
    }

    @Test
    fun `多个发现源中单个源 lost 不立即离线，全部撤回后才离线`() {
        val tracker = RecentConnectionTracker()
        tracker.reset(listOf("fp-a"))
        assertTrue(tracker.onSeen("fp-a", "nsd"))
        assertFalse("同一设备另一个源命中不应重复重绘", tracker.onSeen("fp-a", "udp"))
        assertFalse("nsd 丢失但 udp 仍在线时不能判离线", tracker.onLost("fp-a", "nsd"))
        assertEquals(RecentConnectionStatus.State.ONLINE, tracker.stateOf("fp-a"))
        assertFalse("未命中的来源发 lost 不应影响当前在线状态", tracker.onLost("fp-a", "unknown"))
        assertEquals(RecentConnectionStatus.State.ONLINE, tracker.stateOf("fp-a"))
        assertTrue(tracker.onLost("fp-a", "udp"))
        assertEquals(RecentConnectionStatus.State.OFFLINE, tracker.stateOf("fp-a"))
        assertFalse(tracker.onLost("fp-a", "udp"))
    }
}