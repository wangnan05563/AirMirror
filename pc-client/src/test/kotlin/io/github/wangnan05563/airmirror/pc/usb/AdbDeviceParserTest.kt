package io.github.wangnan05563.airmirror.pc.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T09278：adb 输出解析、设备识别、adb 动作参数与 adb 定位。 */
class AdbDeviceParserTest {

    @Test
    fun `parses adb devices long output including daemon banner and mixed states`() {
        val output = """
            * daemon not running; starting now at tcp:5037
            * daemon started successfully
            List of devices attached
            testphone01            device product:testboard model:Pixel_8 device:testboard transport_id:1
            emulator-5554          device product:sdk_gphone64_x86_64 model:sdk_gphone64_x86_64 device:emu64xa transport_id:2
            unauth01               unauthorized usb:1-1 transport_id:3
            9A0X12YZ               offline transport_id:4
            192.168.1.5:5555       device product:x model:y device:z transport_id:5

        """.trimIndent()
        val devices = AdbDeviceParser.parseDevices(output)
        assertEquals(5, devices.size)
        val phone = devices[0]
        assertEquals("testphone01", phone.serial)
        assertEquals(AdbDeviceState.DEVICE, phone.state)
        assertEquals("Pixel 8", phone.model)
        assertEquals("testboard", phone.product)
        assertEquals("1", phone.transportId)
        assertFalse(phone.isNetwork)

        assertEquals("sdk gphone64 x86 64", devices[1].model)
        assertEquals(AdbDeviceState.UNAUTHORIZED, devices[2].state)
        assertEquals("1-1", devices[2].usb)
        assertEquals(AdbDeviceState.OFFLINE, devices[3].state)
        assertTrue("tcp 端口设备不算 USB 连接", devices[4].isNetwork)
    }

    @Test
    fun `parses no permissions line with spaces and ignores noise`() {
        val output = """
            List of devices attached
            ???????? no permissions (user in plugdev group; are your udev rules wrong?); see [http://developer.android.com/tools/device.html]
            adb: cannot connect to daemon
        """.trimIndent()
        val devices = AdbDeviceParser.parseDevices(output)
        assertEquals(1, devices.size)
        assertEquals("????????", devices[0].serial)
        assertEquals(AdbDeviceState.NO_PERMISSIONS, devices[0].state)
    }

    @Test
    fun `empty adb output yields empty list`() {
        assertTrue(AdbDeviceParser.parseDevices("List of devices attached\n\n").isEmpty())
        assertTrue(AdbDeviceParser.parseDevices("").isEmpty())
    }

    @Test
    fun `parses getprop key value lines`() {
        val props = AdbDeviceParser.parseProperties(
            """
            [ro.product.manufacturer]: [Google]
            [ro.product.model]: [sdk_gphone64_x86_64]
            [ro.build.version.release]: [14]
            [ro.build.version.sdk]: [34]
            [ro.build.characteristics]: [default]
            [persist.sys.timezone]: [Asia/Shanghai]
            """.trimIndent(),
        )
        assertEquals("Google", props["ro.product.manufacturer"])
        assertEquals("34", props["ro.build.version.sdk"])
        assertEquals("default", props["ro.build.characteristics"])
    }

    @Test
    fun `describes a capable android phone with vendor model and system`() {
        val device = AdbDevice("testphone01", AdbDeviceState.DEVICE, "Pixel 8")
        val desc = AdbDeviceParser.describe(
            device,
            mapOf(
                "ro.product.manufacturer" to "google",
                "ro.product.model" to "Pixel 8",
                "ro.build.version.release" to "12",
                "ro.build.version.sdk" to "31",
                "ro.build.characteristics" to "default",
            ),
            airMirrorInstalled = true,
        )
        assertEquals("Google", desc.vendor)
        assertEquals("Pixel 8", desc.model)
        assertEquals("Android 12 (API 31)", desc.system)
        assertTrue(desc.castingCapable)
        assertEquals("", desc.unsupportedReason)
        assertEquals("Google Pixel 8", desc.displayName)
    }

    @Test
    fun `vendor is omitted from display name when model already contains it`() {
        val desc = UsbDeviceDescriptor("s", "Xiaomi", "Xiaomi 14", "Android 14", true)
        assertEquals("Xiaomi 14", desc.displayName)
    }

    @Test
    fun `tv devices and devices without AirMirror are unsupported with clear reasons`() {
        val device = AdbDevice("TV123", AdbDeviceState.DEVICE, "BRAVIA")
        val tv = AdbDeviceParser.describe(
            device,
            mapOf(
                "ro.product.manufacturer" to "Sony",
                "ro.product.model" to "BRAVIA",
                "ro.build.version.release" to "11",
                "ro.build.version.sdk" to "30",
                "ro.build.characteristics" to "tv,default",
            ),
            airMirrorInstalled = true,
        )
        assertFalse(tv.castingCapable)
        assertTrue(tv.unsupportedReason.contains("TV"))

        val noApp = AdbDeviceParser.describe(
            device,
            mapOf(
                "ro.product.manufacturer" to "Sony",
                "ro.product.model" to "Xperia",
                "ro.build.version.release" to "13",
                "ro.build.version.sdk" to "33",
                "ro.build.characteristics" to "default",
            ),
            airMirrorInstalled = false,
        )
        assertFalse(noApp.castingCapable)
        assertTrue(noApp.unsupportedReason.contains("未安装 AirMirror"))
    }

    @Test
    fun `adb locator prefers explicit env then sdk dir then path`() {
        val env = mapOf(
            "ANDROID_HOME" to """C:\sdk""",
            "PATH" to """C:\bin;C:\tools""",
        )
        val candidates = AdbLocator.candidates(env, "Windows 11")
        assertEquals("""C:\sdk\platform-tools\adb.exe""", candidates[0])
        assertTrue(candidates.contains("""C:\bin\adb.exe"""))
        assertTrue(candidates.contains("""C:\tools\adb.exe"""))

        val located = AdbLocator.locate(env, "Windows 11") { it == """C:\tools\adb.exe""" }
        assertEquals("""C:\tools\adb.exe""", located)

        val explicit = mapOf("AIRMIRROR_ADB" to "/custom/adb", "ANDROID_HOME" to "/sdk")
        assertEquals("/custom/adb", AdbLocator.candidates(explicit, "Linux").first())
        assertEquals("/custom/adb", AdbLocator.locate(explicit, "Linux") { it == "/custom/adb" })
        assertNull(AdbLocator.locate(emptyMap(), "Linux") { false })
    }

    @Test
    fun `adb client drives device list props package check reverse and sender launch`() {
        val calls = ArrayList<List<String>>()
        val responses = ArrayDeque<AdbResult>()
        fun enqueue(result: AdbResult) {
            responses.addLast(result)
        }
        val runner = AdbRunner { _, args, _ ->
            calls += args
            responses.removeFirst()
        }
        val adb = AdbClient("adb", runner)

        enqueue(AdbResult(0, "List of devices attached\nemu-1 device transport_id:1\n", ""))
        val listed = adb.listDevices()
        assertTrue(listed.ok)
        assertEquals(1, AdbDeviceParser.parseDevices(listed.stdout).size)
        assertEquals(listOf("devices", "-l"), calls.last())

        enqueue(AdbResult(0, "[ro.product.manufacturer]: [Google]\n[ro.product.model]: [Pixel 8]\n", ""))
        assertEquals("Pixel 8", adb.readProperties("emu-1")["ro.product.model"])
        assertEquals(listOf("-s", "emu-1", "shell", "getprop"), calls.last())

        enqueue(AdbResult(0, "package:/data/app/base.apk\n", ""))
        assertTrue(adb.isAppInstalled("emu-1"))
        assertEquals(listOf("-s", "emu-1", "shell", "pm", "path", AdbClient.TARGET_PACKAGE), calls.last())

        enqueue(AdbResult(0, "", "")) // 先清理同端口旧映射（幂等）
        enqueue(AdbResult(0, "41523\n", ""))
        assertTrue(adb.setupReverse("emu-1", 41523))
        assertEquals(listOf("-s", "emu-1", "reverse", "--remove", "tcp:41523"), calls[calls.size - 2])
        assertEquals(listOf("-s", "emu-1", "reverse", "tcp:41523", "tcp:41523"), calls.last())

        enqueue(AdbResult(0, "", "")) // remove 旧映射
        enqueue(AdbResult(0, "", "error: cannot bind listener: Address already in use"))
        assertFalse("adb reverse 报错不算成功", adb.setupReverse("emu-1", 41523))

        enqueue(AdbResult(0, "Starting: Intent { cmp=io.github.wangnan05563.airmirror/.ui.SenderActivity }\n", ""))
        assertTrue(adb.launchSender("emu-1", "127.0.0.1", 41523, "012345"))
        assertEquals(
            listOf(
                "-s", "emu-1", "shell", "am", "start",
                "-n", "io.github.wangnan05563.airmirror/.ui.SenderActivity",
                "--es", "io.github.wangnan05563.airmirror.TARGET_HOST", "127.0.0.1",
                "--ei", "io.github.wangnan05563.airmirror.TARGET_PORT", "41523",
                "--es", "io.github.wangnan05563.airmirror.TARGET_CREDENTIAL", "012345",
            ),
            calls.last(),
        )

        enqueue(AdbResult(0, "Error: Activity class {io.github.wangnan05563.airmirror/.ui.SenderActivity} does not exist.\n", ""))
        assertFalse("am start 输出 Error 必须判失败", adb.launchSender("emu-1", "127.0.0.1", 41523, "012345"))

        enqueue(AdbResult(0, "SecurityException: Permission Denial", ""))
        assertFalse(adb.launchSender("emu-1", "127.0.0.1", 41523, "012345"))

        enqueue(AdbResult(0, "41523\n", ""))
        adb.removeReverse("emu-1", 41523)
        assertEquals(listOf("-s", "emu-1", "reverse", "--remove", "tcp:41523"), calls.last())

        enqueue(AdbResult(0, "", ""))
        adb.forceStopSender("emu-1")
        assertEquals(listOf("-s", "emu-1", "shell", "am", "force-stop", AdbClient.TARGET_PACKAGE), calls.last())
    }

    @Test
    fun `adb monitor polls devices and reports snapshot with timestamp`() {
        var polls = 0
        val runner = AdbRunner { _, args, _ ->
            polls++
            assertEquals(listOf("devices", "-l"), args)
            AdbResult(0, "List of devices attached\nemu-1 device product:a model:Phone_X device:d transport_id:1\n", "")
        }
        val received = ArrayList<List<AdbDevice>>()
        val times = ArrayList<Long>()
        val monitor = AdbUsbMonitor("adb", runner, intervalMs = 10_000L) { devices, now ->
            received += devices
            times += now
        }
        monitor.pollOnce(1234L)
        assertEquals(1, polls)
        assertEquals(1, received.size)
        assertEquals("Phone X", received[0][0].model)
        assertEquals(1234L, times[0])

        monitor.pollOnce(5678L)
        assertEquals(2, received.size)
        assertEquals(5678L, times[1])
    }

    @Test
    fun `adb monitor keeps quiet when adb command fails`() {
        val runner = AdbRunner { _, _, _ -> AdbResult(1, "", "device not found") }
        var called = false
        val monitor = AdbUsbMonitor("adb", runner) { _, _ -> called = true }
        monitor.pollOnce()
        assertFalse("查询失败保留上次快照，不向协调器推空快照", called)
    }
}