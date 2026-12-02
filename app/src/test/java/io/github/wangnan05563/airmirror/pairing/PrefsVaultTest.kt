package io.github.wangnan05563.airmirror.pairing

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * T06923：`airmirror-pairing.xml` 里除 PIN 外的身份字段也必须只剩密文。
 *
 * 每个用途一个 AndroidKeyStore 别名；测试注入固定密钥，验证加密、老明文迁移、
 * 解不开时失败关闭（不保留明文、不把旧密文当有效值）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrefsVaultTest {

    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun context(): Context = ApplicationProvider.getApplicationContext()
    private fun prefs(): SharedPreferences =
        context().getSharedPreferences("airmirror-pairing", Context.MODE_PRIVATE)

    private fun store(secret: SecretKey = key): DeviceStore = DeviceStore(
        context(),
        PinVault { secret },
        { PinVault { secret } },
    )

    @Before
    fun clearStore() {
        prefs().edit().clear().commit()
    }

    @Test
    fun `device id falls back to ciphertext only and clears legacy plaintext`() {
        prefs().edit().putString("device_id", "am-legacy-identity").commit()
        val store = store()
        assertEquals("am-legacy-identity", store.deviceId())

        val sealed = prefs().getString("device_id_v2", "").orEmpty()
        assertTrue("device_id 落盘应是纯十六进制密文：$sealed", sealed.isNotEmpty() && sealed.all { it in HEX })
        assertNull("迁移后不应再留明文键", prefs().getString("device_id", null))
        assertEquals("am-legacy-identity", store().deviceId())
    }

    @Test
    fun `trusted and recent snapshots are encrypted and migrated`() {
        prefs().edit()
            .putString("trusted", "# AirMirror TrustRegistry v3\nphone-a\t小明的手机\t1\t-")
            .putString("recent_targets", "am-a|6d696e67|192.168.1.5|41523|100")
            .commit()

        val first = store()
        assertTrue(first.trustedSnapshot().contains("phone-a"))
        assertTrue(first.recentTargets().contains("41523"))

        assertOnlyCiphertext("trusted_v2")
        assertOnlyCiphertext("recent_targets_v2")
        assertNull("迁移后不应再留 trusted 明文", prefs().getString("trusted", null))
        assertNull("迁移后不应再留 recent 明文", prefs().getString("recent_targets", null))

        val reopened = store()
        assertTrue(reopened.trustedSnapshot().contains("phone-a"))
        assertTrue(reopened.recentTargets().contains("41523"))
    }

    @Test
    fun `device identity private key is never persisted in clear`() {
        val first = store().deviceIdentity()
        val sealed = prefs().getString("device_identity_key_v2", "").orEmpty()
        assertTrue("身份私钥落盘应是纯十六进制密文", sealed.isNotEmpty() && sealed.all { it in HEX })
        assertFalse("落盘不得含私钥 hex 片段", sealed.contains(io.github.wangnan05563.airmirror.protocol.DeviceIdentity.toHex(first.privatePkcs8).take(24)))
        assertNull("不应再写旧明文键", prefs().getString("device_identity_key", null))

        val again = store().deviceIdentity()
        assertEquals(first.publicSpki.toList(), again.publicSpki.toList())
        assertEquals(first.privatePkcs8.toList(), again.privatePkcs8.toList())
    }

    @Test
    fun `legacy identity migrates to ciphertext without losing the key`() {
        val legacy = io.github.wangnan05563.airmirror.protocol.DeviceIdentity.generate()
        prefs().edit().putString(
            "device_identity_key",
            io.github.wangnan05563.airmirror.protocol.DeviceIdentity.toHex(legacy.privatePkcs8) + ":" +
                io.github.wangnan05563.airmirror.protocol.DeviceIdentity.toHex(legacy.publicSpki),
        ).commit()

        val migrated = store().deviceIdentity()
        assertEquals(legacy.publicSpki.toList(), migrated.publicSpki.toList())
        assertOnlyCiphertext("device_identity_key_v2")
        assertNull(prefs().getString("device_identity_key", null))
    }

    @Test
    fun `wrong key fails closed for identity and trust without writing plaintext`() {
        val other = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        store().saveTrustedSnapshot("# AirMirror TrustRegistry v3\nphone-a\t小明的手机\t1\t-")
        val originalIdentity = store().deviceIdentity()

        val reopened = store(other)
        assertTrue("解不开的可信列表应按空表处理", reopened.trustedSnapshot().isEmpty())
        assertFalse(
            "身份密钥解不开时应换新身份，不得回退到旧私钥",
            reopened.deviceIdentity().privatePkcs8.contentEquals(originalIdentity.privatePkcs8),
        )
        assertFalse("任何情况下都不得新增明文键", prefs().contains("device_identity_key"))
    }

    @Test
    fun `key unavailability never persists plaintext`() {
        val noKey = DeviceStore(context(), PinVault { null }, { PinVault { null } })
        val id = noKey.deviceId()
        assertTrue(id.startsWith("am-"))
        assertNull("无密钥时 device_id 不落明文", prefs().getString("device_id", null))
        assertNull("无密钥时也不应留空 v2 伪装成功", prefs().getString("device_id_v2", null))

        noKey.saveTrustedSnapshot("# AirMirror TrustRegistry v3\nphone-a\t小明的手机\t1\t-")
        assertNull(prefs().getString("trusted", null))
        assertNull(prefs().getString("trusted_v2", null))
    }

    @Test
    fun `last cast target is encrypted and migrated`() {
        val record = LastCastTarget.Record("fp-device-1", "客厅电视", 1_750_000_000_000L)
        prefs().edit().putString("last_cast_target", LastCastTarget.encode(record)).commit()

        val first = store().lastCastTarget()
        assertEquals(record, first)
        assertOnlyCiphertext("last_cast_target_v2")
        assertNull("迁移后不应再留 last_cast_target 明文", prefs().getString("last_cast_target", null))

        assertEquals(record, store().lastCastTarget())
    }

    private fun assertOnlyCiphertext(keyName: String) {
        val sealed = prefs().getString(keyName, "").orEmpty()
        assertTrue("$keyName 落盘应是纯十六进制密文：$sealed", sealed.isNotEmpty() && sealed.all { it in HEX })
        assertFalse("$keyName 不应含明文头", sealed.contains("# AirMirror"))
        assertNotNull(sealed)
    }

    private companion object {
        const val HEX = "0123456789abcdef"
    }
}
