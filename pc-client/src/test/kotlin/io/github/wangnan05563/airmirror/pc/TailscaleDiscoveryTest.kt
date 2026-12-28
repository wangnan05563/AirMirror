package io.github.wangnan05563.airmirror.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tailscale 状态解析、端口探测与型号名匹配的 JVM 单测；不要求本机安装 Tailscale。 */
class TailscaleDiscoveryTest {

    private val sampleStatus = """
        100.89.158.109   desktop-g10o4nl    107038953@  windows  -
        100.82.110.120   derp-cn            107038953@  linux    -
        100.110.216.110  galaxy-x9   107038953@  android  -
        100.103.11.53    xiaomi-23073rpbfc  107038953@  android  offline, last seen 308d ago
        100.82.117.61    win-20260220ins    107038953@  windows  offline, last seen 16d ago

        # Health check:
        #     - Some peers are advertising routes but --accept-routes is false
    """.trimIndent()

    @Test
    fun `只解析在线 Android peer 并忽略离线与其他系统`() {
        val peers = TailscaleDiscovery.parseAndroidPeers(sampleStatus)
        assertEquals(1, peers.size)
        assertEquals("galaxy-x9", peers.single().hostname)
        assertEquals("100.110.216.110", peers.single().ip)
    }

    @Test
    fun `扫描仅返回端口可达的设备`() {
        val probed = mutableListOf<String>()
        val discovery = TailscaleDiscovery(
            port = 41523,
            executable = null,
            statusTextProvider = { sampleStatus },
            probe = { host, port, _ ->
                probed += "$host:$port"
                host == "100.110.216.110"
            },
            now = { 1_000L },
        )
        val devices = discovery.scan()
        assertEquals(listOf("100.110.216.110:41523"), probed)
        assertEquals(1, devices.size)
        assertEquals("galaxy-x9", devices.single().hostname)
        assertEquals("100.110.216.110", devices.single().host)
        assertEquals(41523, devices.single().port)
    }

    @Test
    fun `端口不可达时不产出设备`() {
        val discovery = TailscaleDiscovery(
            executable = null,
            statusTextProvider = { sampleStatus },
            probe = { _, _, _ -> false },
        )
        assertTrue(discovery.scan().isEmpty())
    }

    @Test
    fun `没有 tailscale 环境时扫描安全返回空列表`() {
        val discovery = TailscaleDiscovery(executable = null, statusTextProvider = null)
        assertTrue(discovery.scan().isEmpty())
        assertTrue(discovery.scanResult() is TailscaleDiscovery.ScanResult.Failure)
    }

    @Test
    fun `tailscale command failure is reported as failure rather than empty device list`() {
        val discovery = TailscaleDiscovery(executable = "/definitely/missing/tailscale", statusTextProvider = null)
        val result = discovery.scanResult()
        assertTrue("执行失败必须返回 Failure，不能当空列表", result is TailscaleDiscovery.ScanResult.Failure)
    }

    @Test
    fun `valid status without reachable android peers is a successful empty scan`() {
        val noPeers = TailscaleDiscovery(
            executable = null,
            statusTextProvider = { "100.89.158.109 desktop windows -\n" },
        )
        val success = noPeers.scanResult() as TailscaleDiscovery.ScanResult.Success
        assertTrue(success.devices.isEmpty())

        val unreachable = TailscaleDiscovery(
            executable = null,
            statusTextProvider = { sampleStatus },
            probe = { _, _, _ -> false },
        )
        assertTrue((unreachable.scanResult() as TailscaleDiscovery.ScanResult.Success).devices.isEmpty())
    }

    @Test
    fun `型号名匹配兼容 Tailscale 主机名与手机型号`() {
        assertTrue(deviceNamesMatch("Galaxy X9", "galaxy-x9"))
        assertTrue(deviceNamesMatch("galaxy-x9", "Galaxy X9"))
        assertTrue(deviceNamesMatch("Pixel 8", "pixel-8"))
        assertFalse(deviceNamesMatch("Galaxy X9", "OtherPhone"))
        assertFalse(deviceNamesMatch("", "Galaxy X9"))
    }
}