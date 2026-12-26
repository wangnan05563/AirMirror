package io.github.wangnan05563.airmirror.pc.usb

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** T09278：USB 连接行为的持久化、默认值与命令行解析。 */
class UsbConnectBehaviorTest {

    private fun tempFile() = Files.createTempDirectory("usb-connect-test").resolve("usb-connect.properties")

    @Test
    fun `default behavior is manual confirm`() {
        val store = UsbConnectionPreferenceStore(tempFile())
        assertEquals(UsbConnectBehavior.MANUAL_CONFIRM, store.load().behavior)
    }

    @Test
    fun `behavior keys round trip and unknown keys fall back safely`() {
        assertEquals(UsbConnectBehavior.AUTO_CAST, UsbConnectBehavior.fromKey("auto_cast"))
        assertEquals(UsbConnectBehavior.MANUAL_CONFIRM, UsbConnectBehavior.fromKey("manual_confirm"))
        assertEquals(UsbConnectBehavior.FILE_ONLY, UsbConnectBehavior.fromKey("file_only"))
        assertNull(UsbConnectBehavior.fromKey("unknown"))
        assertNull(UsbConnectBehavior.fromKey(null))

        assertEquals(UsbConnectBehavior.AUTO_CAST, UsbConnectBehavior.fromCli("auto"))
        assertEquals(UsbConnectBehavior.AUTO_CAST, UsbConnectBehavior.fromCli("AUTO_CAST"))
        assertEquals(UsbConnectBehavior.MANUAL_CONFIRM, UsbConnectBehavior.fromCli("manual"))
        assertEquals(UsbConnectBehavior.FILE_ONLY, UsbConnectBehavior.fromCli("file"))
        assertNull(UsbConnectBehavior.fromCli("bogus"))
    }

    @Test
    fun `store persists behavior and survives corrupt file`() {
        val file = tempFile()
        val store = UsbConnectionPreferenceStore(file)
        store.save(UsbConnectionPreferences(UsbConnectBehavior.AUTO_CAST))
        assertEquals(UsbConnectBehavior.AUTO_CAST, UsbConnectionPreferenceStore(file).load().behavior)

        Files.writeString(file, "connect_behavior=not_a_real_value\n")
        assertEquals(
            "损坏或未知的枚举值必须回落默认值，不能阻断启动",
            UsbConnectBehavior.MANUAL_CONFIRM,
            UsbConnectionPreferenceStore(file).load().behavior,
        )
    }

    @Test
    fun `controller updates memory and disk atomically`() {
        val file = tempFile()
        val controller = UsbConnectionSettingsController(UsbConnectionPreferenceStore(file))
        assertEquals(UsbConnectBehavior.MANUAL_CONFIRM, controller.behavior())

        controller.setBehavior(UsbConnectBehavior.FILE_ONLY)
        assertEquals(UsbConnectBehavior.FILE_ONLY, controller.behavior())
        assertEquals(UsbConnectBehavior.FILE_ONLY, UsbConnectionPreferenceStore(file).load().behavior)

        val reloaded = UsbConnectionSettingsController(UsbConnectionPreferenceStore(file))
        assertEquals(UsbConnectBehavior.FILE_ONLY, reloaded.behavior())
    }
}