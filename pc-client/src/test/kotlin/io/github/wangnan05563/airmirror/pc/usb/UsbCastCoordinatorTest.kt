package io.github.wangnan05563.airmirror.pc.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T09278：USB 直连投屏状态机（识别 → 自动/手动触发 → 通道/拉起 → 会话 → 拔出/超时/重试/行为切换）。 */
class UsbCastCoordinatorTest {

    private class FakeHost : UsbCastCoordinator.Host {
        var ensureResult = true
        var ensureCalls = 0
        var port = 41523
        var code = "123456"
        val stopped = ArrayList<String>()
        override fun ensureReceiver(): Boolean {
            ensureCalls++
            return ensureResult
        }
        override fun receiverPort(): Int = port
        override fun currentCode(): String = code
        override fun stopActiveSession(reason: String) {
            stopped += reason
        }
    }

    private class FakeTransport : UsbCastCoordinator.Transport {
        var probeHandler: (AdbDevice) -> UsbDeviceDescriptor? = { device ->
            UsbDeviceDescriptor(device.serial, "Google", "Pixel 8", "Android 14 (API 34)", castingCapable = true)
        }
        var reverseOk = true
        var launchOk = true
        var probes = 0
        val reverses = ArrayList<Pair<String, Int>>()
        val removed = ArrayList<Pair<String, Int>>()
        val launches = ArrayList<Triple<String, String, String>>()
        val forced = ArrayList<String>()
        override fun probe(device: AdbDevice): UsbDeviceDescriptor? {
            probes++
            return probeHandler(device)
        }
        override fun setupReverse(serial: String, port: Int): Boolean {
            reverses += serial to port
            return reverseOk
        }
        override fun removeReverse(serial: String, port: Int) {
            removed += serial to port
        }
        override fun launchSender(serial: String, host: String, port: Int, credential: String): Boolean {
            launches += Triple(serial, host, "$port:$credential")
            return launchOk
        }
        override fun forceStopSender(serial: String) {
            forced += serial
        }
    }

    private val serial = "testphone01"
    private val attachedPhone = AdbDevice(serial, AdbDeviceState.DEVICE, "Pixel 8")

    private fun fixture(
        behavior: UsbConnectBehavior,
        timeoutMs: Long = 20_000L,
    ): Triple<UsbCastCoordinator, FakeHost, FakeTransport> {
        val host = FakeHost()
        val transport = FakeTransport()
        val coordinator = UsbCastCoordinator(
            host = host,
            transport = transport,
            initialBehavior = behavior,
            connectTimeoutMs = timeoutMs,
        )
        return Triple(coordinator, host, transport)
    }

    @Test
    fun `manual mode detects device shows ready and starts only after click`() {
        val (coordinator, host, transport) = fixture(UsbConnectBehavior.MANUAL_CONFIRM)
        val status = coordinator.onDevices(listOf(attachedPhone), atMs = 1_000L)
        assertEquals(UsbCastPhase.READY, status.phase)
        assertEquals("Google Pixel 8", status.deviceName)
        assertTrue(status.canStart)
        assertTrue(status.displayText().contains("开始 USB 投屏"))
        assertTrue("手动确认模式下检测到设备不应擅自建通道", transport.reverses.isEmpty())
        assertEquals(0, host.ensureCalls)

        assertTrue(coordinator.startManual(2_000L))
        val connecting = coordinator.status()
        assertEquals(UsbCastPhase.CONNECTING, connecting.phase)
        assertTrue(connecting.canStop)
        assertFalse(connecting.canStart)
        assertTrue(connecting.displayText().contains("等待手机确认录屏"))
        assertEquals(listOf(serial to 41523), transport.reverses)
        assertEquals(listOf(Triple(serial, "127.0.0.1", "41523:123456")), transport.launches)
        assertEquals(1, host.ensureCalls)

        val casting = coordinator.onHostSessionOpened("Pixel 8", atMs = 3_500L)
        assertEquals(UsbCastPhase.CASTING, casting.phase)
        assertTrue(casting.canStop)
        assertTrue(casting.displayText().contains("USB 投屏中：Google Pixel 8"))
        assertTrue("应给出通道建立耗时证据", casting.message.contains("1500ms"))
    }

    @Test
    fun `auto mode establishes channel immediately on insert`() {
        val (coordinator, _, transport) = fixture(UsbConnectBehavior.AUTO_CAST)
        val status = coordinator.onDevices(listOf(attachedPhone), atMs = 5_000L)
        assertEquals(UsbCastPhase.CONNECTING, status.phase)
        assertEquals(1, transport.reverses.size)
        assertEquals(1, transport.launches.size)
        assertEquals(UsbCastPhase.CASTING, coordinator.onHostSessionOpened("Pixel 8", 6_200L).phase)
    }

    @Test
    fun `auto mode retries once after consent timeout then fails with retry affordance`() {
        val (coordinator, _, transport) = fixture(UsbConnectBehavior.AUTO_CAST, timeoutMs = 20_000L)
        coordinator.onDevices(listOf(attachedPhone), atMs = 1_000L)
        assertEquals(UsbCastPhase.CONNECTING, coordinator.status().phase)
        assertEquals(1, transport.launches.size)

        // 刚到超时线：先自动重试一次（force-stop 旧页面 + 重建通道 + 重新拉起）
        val afterRetry = coordinator.tick(21_000L)
        assertEquals(UsbCastPhase.CONNECTING, afterRetry.phase)
        assertEquals(2, transport.launches.size)
        assertEquals(2, transport.reverses.size)
        assertEquals(listOf(serial), transport.forced)

        // 重试后仍未收到画面：失败并允许手动重试
        val failed = coordinator.tick(41_000L)
        assertEquals(UsbCastPhase.FAILED, failed.phase)
        assertTrue(failed.message.contains("未收到手机画面"))
        assertTrue(failed.canStart)
        assertTrue(failed.displayText().contains("USB 投屏失败"))

        // 失败状态在后续轮询中不被覆盖（错误提示不会一闪而过）
        assertEquals(UsbCastPhase.FAILED, coordinator.onDevices(listOf(attachedPhone), 45_000L).phase)

        // 手动重试成功
        assertTrue(coordinator.startManual(50_000L))
        assertEquals(3, transport.launches.size)
        assertEquals("自动重试 + 超时收尾 + 手动重试各 force-stop 一次", 3, transport.forced.size)
        assertTrue("超时失败时已移除 reverse", transport.removed.contains(serial to 41523))
        val casting = coordinator.onHostSessionOpened("Pixel 8", 51_000L)
        assertEquals(UsbCastPhase.CASTING, casting.phase)
    }

    @Test
    fun `auto mode can succeed on the automatic retry`() {
        val (coordinator, _, transport) = fixture(UsbConnectBehavior.AUTO_CAST, timeoutMs = 20_000L)
        coordinator.onDevices(listOf(attachedPhone), atMs = 0L)
        coordinator.tick(20_000L)
        assertEquals(2, transport.launches.size)
        assertEquals(UsbCastPhase.CASTING, coordinator.onHostSessionOpened("Pixel 8", 22_000L).phase)
    }

    @Test
    fun `unplugging while casting stops the session shows friendly notice and removes reverse`() {
        val (coordinator, host, transport) = fixture(UsbConnectBehavior.AUTO_CAST)
        coordinator.onDevices(listOf(attachedPhone), atMs = 1_000L)
        coordinator.onHostSessionOpened("Pixel 8", 2_000L)

        val unplugged = coordinator.onDevices(emptyList(), atMs = 10_000L)
        assertEquals(UsbCastPhase.STOPPED, unplugged.phase)
        assertTrue(unplugged.message.contains("USB 数据线已断开，投屏已停止"))
        assertTrue(unplugged.displayText().contains("USB 投屏已停止"))
        assertEquals(listOf("usb_removed"), host.stopped)
        assertEquals(listOf(serial to 41523), transport.removed)

        // 空快照的后续轮询保留断开提示，不立刻抹掉
        assertEquals(UsbCastPhase.STOPPED, coordinator.onDevices(emptyList(), 11_500L).phase)
    }

    @Test
    fun `unplugging during connecting also stops cleanly`() {
        val (coordinator, host, _) = fixture(UsbConnectBehavior.AUTO_CAST)
        coordinator.onDevices(listOf(attachedPhone), 1_000L)
        val status = coordinator.onDevices(emptyList(), 2_000L)
        assertEquals(UsbCastPhase.STOPPED, status.phase)
        assertEquals(listOf("usb_removed"), host.stopped)
    }

    @Test
    fun `replug after disconnect re-evaluates the new device`() {
        val (coordinator, _, transport) = fixture(UsbConnectBehavior.AUTO_CAST)
        coordinator.onDevices(listOf(attachedPhone), 1_000L)
        coordinator.onDevices(emptyList(), 2_000L)
        val reattached = coordinator.onDevices(listOf(attachedPhone), 3_000L)
        assertEquals(UsbCastPhase.CONNECTING, reattached.phase)
        assertEquals(2, transport.launches.size)
    }

    @Test
    fun `empty snapshot while merely ready returns to idle`() {
        val (coordinator, _, _) = fixture(UsbConnectBehavior.MANUAL_CONFIRM)
        assertEquals(UsbCastPhase.READY, coordinator.onDevices(listOf(attachedPhone), 1_000L).phase)
        assertEquals(UsbCastPhase.IDLE, coordinator.onDevices(emptyList(), 2_000L).phase)
    }

    @Test
    fun `file only mode never touches adb reverse or sender`() {
        val (coordinator, host, transport) = fixture(UsbConnectBehavior.FILE_ONLY)
        val status = coordinator.onDevices(listOf(attachedPhone), 1_000L)
        assertEquals(UsbCastPhase.FILE_ONLY, status.phase)
        assertFalse(status.canStart)
        assertTrue(status.displayText().contains("仅文件传输"))
        assertTrue(transport.reverses.isEmpty())
        assertTrue(transport.launches.isEmpty())
        assertEquals(0, host.ensureCalls)
        assertFalse("仅文件传输模式下点击开始按钮不应生效", coordinator.startManual(2_000L))
    }

    @Test
    fun `switching behavior takes effect immediately`() {
        val (coordinator, host, transport) = fixture(UsbConnectBehavior.FILE_ONLY)
        coordinator.onDevices(listOf(attachedPhone), 1_000L)
        assertEquals(UsbCastPhase.FILE_ONLY, coordinator.status().phase)

        val manual = coordinator.setBehavior(UsbConnectBehavior.MANUAL_CONFIRM, 2_000L)
        assertEquals(UsbCastPhase.READY, manual.phase)
        assertTrue(manual.canStart)

        val auto = coordinator.setBehavior(UsbConnectBehavior.AUTO_CAST, 3_000L)
        assertEquals(UsbCastPhase.CONNECTING, auto.phase)
        assertEquals(1, transport.launches.size)
        coordinator.onHostSessionOpened("Pixel 8", 4_000L)

        // 投屏中切到仅文件传输：立即停会话并切状态
        val fileOnly = coordinator.setBehavior(UsbConnectBehavior.FILE_ONLY, 5_000L)
        assertEquals(UsbCastPhase.FILE_ONLY, fileOnly.phase)
        assertEquals(listOf("usb_file_only"), host.stopped)
        assertEquals(listOf(serial), transport.forced)
        assertTrue(transport.removed.contains(serial to 41523))
        assertFalse("切到仅文件传输后不再接受旧投屏 peer", coordinator.acceptsPeer("Pixel 8"))
        assertTrue(fileOnly.displayText().contains("仅文件传输"))

        // 手动/自动切换在投屏中不打断当前会话
        coordinator.setBehavior(UsbConnectBehavior.AUTO_CAST, 6_000L)
        coordinator.onHostSessionOpened("Pixel 8", 7_000L)
        assertEquals(UsbCastPhase.CASTING, coordinator.status().phase)
        coordinator.setBehavior(UsbConnectBehavior.MANUAL_CONFIRM, 8_000L)
        assertEquals(UsbCastPhase.CASTING, coordinator.status().phase)
    }

    @Test
    fun `unauthorized offline and no permission devices get actionable guidance`() {
        val (coordinator, _, transport) = fixture(UsbConnectBehavior.AUTO_CAST)

        val unauthorized = coordinator.onDevices(listOf(AdbDevice(serial, AdbDeviceState.UNAUTHORIZED, "Pixel 8")), 1_000L)
        assertEquals(UsbCastPhase.DEVICE_NOT_READY, unauthorized.phase)
        assertTrue(unauthorized.displayText().contains("请在手机上允许 USB 调试"))
        assertTrue(transport.launches.isEmpty())

        val granted = coordinator.onDevices(listOf(attachedPhone), 2_000L)
        assertEquals("授权完成后自动进入投屏流程", UsbCastPhase.CONNECTING, granted.phase)

        val (offlineCoord, _, _) = fixture(UsbConnectBehavior.MANUAL_CONFIRM)
        val offline = offlineCoord.onDevices(listOf(AdbDevice(serial, AdbDeviceState.OFFLINE, "Pixel 8")), 1_000L)
        assertEquals(UsbCastPhase.DEVICE_NOT_READY, offline.phase)
        assertTrue(offline.displayText().contains("离线"))

        val (noPermCoord, _, _) = fixture(UsbConnectBehavior.MANUAL_CONFIRM)
        val noPerm = noPermCoord.onDevices(listOf(AdbDevice(serial, AdbDeviceState.NO_PERMISSIONS, "Pixel 8")), 1_000L)
        assertEquals(UsbCastPhase.DEVICE_NOT_READY, noPerm.phase)
        assertTrue(noPerm.displayText().contains("权限"))
    }

    @Test
    fun `unsupported devices explain why without launching anything`() {
        val (coordinator, _, transport) = fixture(UsbConnectBehavior.AUTO_CAST)
        transport.probeHandler = { device ->
            UsbDeviceDescriptor(device.serial, "Sony", "BRAVIA", "Android 11", castingCapable = false, unsupportedReason = "Android TV / 盒子仅作为接收端，不能作为投屏发送端")
        }
        val status = coordinator.onDevices(listOf(attachedPhone), 1_000L)
        assertEquals(UsbCastPhase.UNSUPPORTED, status.phase)
        assertTrue(status.displayText().contains("不支持投屏"))
        assertTrue(status.displayText().contains("Android TV"))
        assertTrue(transport.reverses.isEmpty())
        assertTrue(transport.launches.isEmpty())

        val (noAppCoord, _, noAppTransport) = fixture(UsbConnectBehavior.MANUAL_CONFIRM)
        noAppTransport.probeHandler = { device ->
            UsbDeviceDescriptor(device.serial, "Google", "Pixel 8", "Android 14", castingCapable = false, unsupportedReason = "手机未安装 AirMirror")
        }
        val noApp = noAppCoord.onDevices(listOf(attachedPhone), 1_000L)
        assertEquals(UsbCastPhase.UNSUPPORTED, noApp.phase)
        assertTrue(noApp.displayText().contains("未安装 AirMirror"))
        assertFalse(noApp.canStart)
    }

    @Test
    fun `network adb devices are ignored by usb path`() {
        val (coordinator, _, transport) = fixture(UsbConnectBehavior.AUTO_CAST)
        val networkPhone = AdbDevice("192.168.1.5:5555", AdbDeviceState.DEVICE, "Pixel 8")
        val status = coordinator.onDevices(listOf(networkPhone), 1_000L)
        assertEquals(UsbCastPhase.IDLE, status.phase)
        assertEquals(0, transport.probes)
        assertTrue(transport.launches.isEmpty())
    }

    @Test
    fun `failure stages each surface a clear message`() {
        val (coordinator, host, transport) = fixture(UsbConnectBehavior.MANUAL_CONFIRM)
        host.ensureResult = false
        coordinator.onDevices(listOf(attachedPhone), 1_000L)
        assertTrue(coordinator.startManual(2_000L))
        val receiverFailed = coordinator.status()
        assertEquals(UsbCastPhase.FAILED, receiverFailed.phase)
        assertTrue(receiverFailed.displayText().contains("接收服务启动失败"))
        assertTrue(receiverFailed.canStart)

        host.ensureResult = true
        transport.reverseOk = false
        assertTrue(coordinator.startManual(3_000L))
        val reverseFailed = coordinator.status()
        assertEquals(UsbCastPhase.FAILED, reverseFailed.phase)
        assertTrue(reverseFailed.displayText().contains("adb reverse"))

        transport.reverseOk = true
        transport.launchOk = false
        assertTrue(coordinator.startManual(4_000L))
        val launchFailed = coordinator.status()
        assertEquals(UsbCastPhase.FAILED, launchFailed.phase)
        assertTrue(launchFailed.displayText().contains("无法在手机上打开"))
        assertTrue(launchFailed.canStart)
        assertTrue("拉起失败要回滚 reverse", transport.removed.contains(serial to 41523))
        assertFalse("失败后清空 peer 绑定", coordinator.acceptsPeer("Pixel 8"))
    }

    @Test
    fun `probe failure asks for replug and stops hammering adb`() {
        val (coordinator, _, transport) = fixture(UsbConnectBehavior.MANUAL_CONFIRM)
        transport.probeHandler = { null }
        val first = coordinator.onDevices(listOf(attachedPhone), 1_000L)
        assertEquals(UsbCastPhase.FAILED, first.phase)
        assertTrue(first.displayText().contains("无法读取 USB 设备信息"))
        coordinator.onDevices(listOf(attachedPhone), 2_500L)
        coordinator.onDevices(listOf(attachedPhone), 4_000L)
        assertEquals("探测失败后不逐轮重复 getprop", 1, transport.probes)
        // 重插后重新探测
        coordinator.onDevices(emptyList(), 5_000L)
        transport.probeHandler = { device ->
            UsbDeviceDescriptor(device.serial, "Google", "Pixel 8", "Android 14", castingCapable = true)
        }
        assertEquals(UsbCastPhase.READY, coordinator.onDevices(listOf(attachedPhone), 6_000L).phase)
    }

    @Test
    fun `session events outside usb connecting state are ignored and phone-stop is reported`() {
        val (coordinator, _, _) = fixture(UsbConnectBehavior.MANUAL_CONFIRM)
        coordinator.onDevices(listOf(attachedPhone), 1_000L)
        // Wi-Fi 等其他会话建立不应把 USB 状态改成投屏中
        assertEquals(UsbCastPhase.READY, coordinator.onHostSessionOpened("Other Phone", 2_000L).phase)
        assertEquals(UsbCastPhase.READY, coordinator.onHostSessionClosed("Other Phone", 3_000L).phase)

        coordinator.startManual(4_000L)
        coordinator.onHostSessionOpened("Pixel 8", 5_000L)
        val ended = coordinator.onHostSessionClosed("Pixel 8", 9_000L)
        assertEquals(UsbCastPhase.STOPPED, ended.phase)
        assertTrue(ended.message.contains("手机已停止投屏"))
        assertTrue("会话结束后可重新开始", ended.canStart)
    }

    @Test
    fun `stop button ends session and allows restart`() {
        val (coordinator, host, transport) = fixture(UsbConnectBehavior.AUTO_CAST)
        coordinator.onDevices(listOf(attachedPhone), 1_000L)
        coordinator.onHostSessionOpened("Pixel 8", 2_000L)
        val stopped = coordinator.stopManual()
        assertEquals(UsbCastPhase.STOPPED, stopped.phase)
        assertTrue(stopped.message.contains("已停止"))
        assertTrue(stopped.canStart)
        assertEquals(listOf("usb_user_stop"), host.stopped)
        assertEquals(listOf(serial), transport.forced)
        assertTrue(transport.removed.contains(serial to 41523))
        assertFalse(coordinator.acceptsPeer("Pixel 8"))

        assertTrue(coordinator.startManual(10_000L))
        assertEquals(2, transport.launches.size)
        assertEquals(2, transport.reverses.size)
    }

    @Test
    fun `stop during connecting cleans sender reverse and peer binding`() {
        val (coordinator, host, transport) = fixture(UsbConnectBehavior.AUTO_CAST)
        coordinator.onDevices(listOf(attachedPhone), 1_000L)
        assertEquals(UsbCastPhase.CONNECTING, coordinator.status().phase)
        assertEquals(UsbCastPhase.STOPPED, coordinator.stopManual().phase)
        assertEquals(listOf("usb_user_stop"), host.stopped)
        assertEquals(listOf(serial), transport.forced)
        assertTrue(transport.removed.contains(serial to 41523))
        assertFalse(coordinator.acceptsPeer("Pixel 8"))
    }

    @Test
    fun `usb session only accepts expected peer model and ignores mismatched open or close`() {
        val (coordinator, _, _) = fixture(UsbConnectBehavior.AUTO_CAST)
        coordinator.onDevices(listOf(attachedPhone), 1_000L)
        assertTrue(coordinator.acceptsPeer("pixel 8"))
        assertFalse(coordinator.acceptsPeer("Other Phone"))
        assertFalse(coordinator.acceptsPeer(""))
        assertEquals("不匹配的 peer 不得进入 CASTING", UsbCastPhase.CONNECTING, coordinator.onHostSessionOpened("Other Phone", 2_000L).phase)
        assertEquals(UsbCastPhase.CASTING, coordinator.onHostSessionOpened("Pixel 8", 3_000L).phase)
        assertEquals("其它 peer 的关闭回调不得结束当前会话", UsbCastPhase.CASTING, coordinator.onHostSessionClosed("Other Phone", 4_000L).phase)
        assertEquals(UsbCastPhase.STOPPED, coordinator.onHostSessionClosed("pixel 8", 5_000L).phase)
    }

    @Test
    fun `device becoming offline during connecting aborts busy session and clears peer`() {
        val (coordinator, host, _) = fixture(UsbConnectBehavior.AUTO_CAST)
        coordinator.onDevices(listOf(attachedPhone), 1_000L)
        assertEquals(UsbCastPhase.CONNECTING, coordinator.status().phase)
        val offline = coordinator.onDevices(listOf(AdbDevice(serial, AdbDeviceState.OFFLINE, "Pixel 8")), 2_000L)
        assertEquals(UsbCastPhase.DEVICE_NOT_READY, offline.phase)
        assertTrue(offline.displayText().contains("离线"))
        assertEquals(listOf("usb_not_ready"), host.stopped)
        assertFalse(coordinator.acceptsPeer("Pixel 8"))
        // 设备恢复后自动重新尝试，而不是停留在旧的 DEVICE_NOT_READY 文案
        assertEquals(UsbCastPhase.CONNECTING, coordinator.onDevices(listOf(attachedPhone), 3_000L).phase)
        assertEquals(UsbCastPhase.CASTING, coordinator.onHostSessionOpened("Pixel 8", 4_000L).phase)
    }

    @Test
    fun `phone process dying before adb drops off still ends with usb disconnected notice`() {
        val (coordinator, host, _) = fixture(UsbConnectBehavior.AUTO_CAST)
        coordinator.onDevices(listOf(attachedPhone), 1_000L)
        coordinator.onHostSessionOpened("Pixel 8", 2_000L)

        // 真机拔线时序：接收端先看到 socket 关闭，随后 adb 快照里设备才消失
        val phoneClosed = coordinator.onHostSessionClosed("Pixel 8", 5_000L)
        assertEquals(UsbCastPhase.STOPPED, phoneClosed.phase)
        assertEquals(UsbCastCoordinator.MSG_PHONE_STOPPED, phoneClosed.message)

        val afterDetach = coordinator.onDevices(emptyList(), 6_500L)
        assertEquals(UsbCastPhase.STOPPED, afterDetach.phase)
        assertEquals(UsbCastCoordinator.MSG_USB_DISCONNECTED, afterDetach.message)
        assertTrue(afterDetach.displayText().contains("USB 数据线已断开"))
        assertTrue("已经关闭的会话不再重复 stop", host.stopped.isEmpty())
    }

    @Test
    fun `shutdown stops active session and removes reverse mapping`() {
        val (coordinator, host, transport) = fixture(UsbConnectBehavior.AUTO_CAST)
        coordinator.onDevices(listOf(attachedPhone), 1_000L)
        coordinator.onHostSessionOpened("Pixel 8", 2_000L)
        val status = coordinator.shutdown()
        assertEquals(UsbCastPhase.IDLE, status.phase)
        assertEquals(listOf("usb_host_close"), host.stopped)
        assertEquals(listOf(serial), transport.forced)
        assertEquals(listOf(serial to 41523), transport.removed)
    }

    @Test
    fun `unavailable status displays clear message`() {
        val (coordinator, _, _) = fixture(UsbConnectBehavior.MANUAL_CONFIRM)
        val status = coordinator.markUnavailable("未检测到 adb")
        assertEquals(UsbCastPhase.UNAVAILABLE, status.phase)
        assertTrue(status.displayText().contains("USB 投屏不可用"))
        assertTrue(status.displayText().contains("未检测到 adb"))
    }
}