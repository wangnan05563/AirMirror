package io.github.wangnan05563.airmirror.pairing

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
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
 * T06832 第 3 项：PIN 落盘只剩密文，老数据可迁移、坏数据必须失效。
 *
 * 密钥由测试注入固定 AES key：生产走 AndroidKeyStore，而 Robolectric 的密钥库不支持
 * `KeyGenParameterSpec`，默认构造只会落到「拿不到密钥就不落盘」那条分支。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PinVaultTest {

    private val record = PinCode.Record("1234", failures = 2, lockedUntil = 1_700_000_000_000L, peerMask = "192.168.1.*")
    private val legacy = PinStateCodec.encode(record)
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun context(): Context = ApplicationProvider.getApplicationContext()
    private fun prefs(): SharedPreferences =
        context().getSharedPreferences("airmirror-pairing", Context.MODE_PRIVATE)

    private fun vault(secret: SecretKey = key): PinVault = PinVault { secret }

    @Before
    fun clearStore() {
        prefs().edit().clear().commit()
    }

    @Test
    fun `落盘只剩十六进制密文，明文记录与明文头都不再出现`() {
        val store = DeviceStore(context(), vault())
        store.savePinState(legacy)
        val onDisk = prefs().getString(KEY_V2, "").orEmpty()

        assertTrue("落盘应是纯十六进制密文：$onDisk", onDisk.isNotEmpty() && onDisk.all { it in HEX })
        assertTrue("落盘不应再含明文快照整行", !onDisk.contains(legacy))
        assertTrue("落盘不应再含明文头", !onDisk.contains(PinStateCodec.HEADER))
        assertNull("落盘不应再是可解析的 v1 记录", PinStateCodec.decode(onDisk))
        assertEquals(legacy, store.pinState())
        assertNull("写入即不再保留明文键", prefs().getString(KEY_V1, null))
    }

    @Test
    fun `同一密钥下换实例仍能还原PIN与锁定账`() {
        DeviceStore(context(), vault()).savePinState(legacy)
        val reopened = DeviceStore(context(), vault()).pinState()
        assertEquals(record, PinStateCodec.decode(reopened))
    }

    @Test
    fun `v1明文快照读出后即被改写成密文并清掉明文键`() {
        prefs().edit().putString(KEY_V1, legacy).commit()
        val store = DeviceStore(context(), vault())

        assertEquals(legacy, store.pinState())
        assertNotNull("首次读取就该迁成密文", prefs().getString(KEY_V2, null))
        assertTrue(prefs().getString(KEY_V2, "").orEmpty().all { it in HEX })
        assertNull("迁完必须清掉明文键", prefs().getString(KEY_V1, null))
    }

    @Test
    fun `换密钥后读不出旧密文，也不会回写明文`() {
        DeviceStore(context(), vault()).savePinState(legacy)
        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        assertEquals("", DeviceStore(context(), vault(otherKey)).pinState())
        assertEquals("", prefs().getString(KEY_V1, "").orEmpty())
    }

    @Test
    fun `篡改密文只得到空值，GCM校验不做乐观放行`() {
        DeviceStore(context(), vault()).savePinState(legacy)
        val sealed = prefs().getString(KEY_V2, "").orEmpty()
        val last = if (sealed.last() == 'a') 'b' else 'a'
        prefs().edit().putString(KEY_V2, sealed.dropLast(1) + last).commit()

        assertEquals("", DeviceStore(context(), vault()).pinState())
    }

    @Test
    fun `默认构造在密钥不可用时不落任何明文`() {
        val store = DeviceStore(context())
        store.savePinState(legacy)

        assertEquals("", prefs().getString(KEY_V1, "").orEmpty())
        val onDisk = prefs().getString(KEY_V2, "").orEmpty()
        assertTrue("要么不落盘，要么只能是密文", onDisk.isEmpty() || onDisk.all { it in HEX })
    }

    private companion object {
        const val KEY_V1 = "pin_state_v1"
        const val KEY_V2 = "pin_state_v2"
        const val HEX = "0123456789abcdef"
    }
}
