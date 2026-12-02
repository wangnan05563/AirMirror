package io.github.wangnan05563.airmirror.pairing

import androidx.test.core.app.ApplicationProvider
import io.github.wangnan05563.airmirror.protocol.DeviceIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * T06112：TrustRegistry 的版本化落盘要在 Pairing 启动时真正生效，
 * 不能只有内存单测。迁移成功写回 v3；迁移失败留下空表并回到每次确认。
 * T06827：v3 起每行带身份锚公钥，v1/v2 记录只能迁成「未锚定」，重新确认才补上锚。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PairingMigrationTest {

    private var clock = 1_000_000L
    private val keyA = "a1".repeat(33)
    private val secret: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    /** Robolectric 不支持 KeyGenParameterSpec；注入固定密钥，生产仍走 AndroidKeyStore。 */
    private fun store(): DeviceStore = DeviceStore(
        ApplicationProvider.getApplicationContext(),
        PinVault { secret },
        { PinVault { secret } },
    )

    @Test
    fun legacySnapshotIsMigratedAndPersistedAsV3WithoutAnAnchor() {
        val store = store()
        store.saveTrustedSnapshot("phone-a\t小明的手机\t$clock")
        val pairing = Pairing(store, now = { clock })
        assertTrue(store.trustedSnapshot().startsWith("# AirMirror TrustRegistry v3\n"))
        assertEquals(
            "# AirMirror TrustRegistry v3\nphone-a\t${PairingLink.escape("小明的手机")}\t$clock\t-",
            store.trustedSnapshot(),
        )
        // 迁移不带公钥：条目还在，但不再免费放行，直到大屏重新确认一次。
        assertEquals(TrustRegistry.Verdict.ASK, pairing.trust.decide("phone-a", keyA).verdict)
        assertEquals(TrustRegistry.Verdict.ASK, pairing.trust.decide("phone-a", "").verdict)

        pairing.gate.confirm("phone-a", "小明的手机", deviceKey = keyA)
        pairing.persistTrusted()
        assertTrue(store.trustedSnapshot().contains(keyA))
        assertEquals(TrustRegistry.Verdict.TRUSTED, Pairing(store, now = { clock }).trust.decide("phone-a", keyA).verdict)
    }

    @Test
    fun unknownSchemaFallsBackToAskAndDoesNotKeepRetryingTheBadFile() {
        val store = store()
        store.saveTrustedSnapshot("# AirMirror TrustRegistry v9\nphone-a\t小明的手机\t$clock")
        val pairing = Pairing(store, now = { clock })
        assertTrue(pairing.trust.trusted().isEmpty())
        assertEquals(TrustRegistry.Verdict.ASK, pairing.trust.decide("phone-a", keyA).verdict)
        assertEquals("# AirMirror TrustRegistry v3", store.trustedSnapshot())
    }

    @Test
    fun clearTrustedWritesAnEmptyV3Snapshot() {
        val store = store()
        store.saveTrustedSnapshot("phone-a\t小明的手机\t$clock")
        val pairing = Pairing(store, now = { clock })
        assertTrue(pairing.trust.trusted().isNotEmpty())
        pairing.clearTrusted()
        assertTrue(pairing.trust.trusted().isEmpty())
        assertEquals("# AirMirror TrustRegistry v3", store.trustedSnapshot())
    }

    @Test
    fun renameAndRevokeArePersistedImmediately() {
        val store = store()
        val pairing = Pairing(store, now = { clock })
        pairing.trust.allow("phone-a", "小明的手机", permanent = true, deviceKey = keyA)
        pairing.persistTrusted()

        assertTrue(pairing.renameTrusted("phone-a", "书房手机"))
        assertTrue(store.trustedSnapshot().contains(PairingLink.escape("书房手机")))
        assertEquals("书房手机", Pairing(store, now = { clock }).trust.trusted().single().name)
        assertFalse(pairing.renameTrusted("phone-x", "不存在"))
        assertFalse(pairing.renameTrusted("phone-a", "   "))
        assertFalse(pairing.renameTrusted("phone-a", "超".repeat(25)))

        assertFalse(pairing.revokeTrusted("phone-a"))
        assertEquals("# AirMirror TrustRegistry v3", store.trustedSnapshot())
        assertTrue(Pairing(store, now = { clock }).trust.trusted().isEmpty())
    }

    @Test
    fun revokeReportsAnActiveTrustedSession() {
        val store = store()
        val pairing = Pairing(store, now = { clock })
        pairing.trust.allow("phone-a", "小明的手机", permanent = true, deviceKey = keyA)
        assertTrue(pairing.trust.acquireSession("phone-a"))
        assertTrue(pairing.revokeTrusted("phone-a"))
        assertNull(pairing.trust.active())
    }

    /** T06827：发送端的长期私钥要能跨进程重启复用，且公钥十六进制与登记给大屏的那份一致。 */
    @Test
    fun deviceIdentityKeySurvivesARestart() {
        val store = store()
        val first = store.deviceIdentity()
        assertTrue("SPKI 要能进 AUTH 载荷：${first.publicSpki.size}B", first.publicSpki.size <= DeviceIdentity.MAX_KEY_BYTES)
        val again = store().deviceIdentity()
        assertEquals(first.publicSpki.toList(), again.publicSpki.toList())
        assertEquals(first.privatePkcs8.toList(), again.privatePkcs8.toList())
        assertEquals(DeviceIdentity.toHex(first.publicSpki), store.devicePublicKeyHex())

        val challenge = DeviceIdentity.challenge("phone-a", first.publicSpki, keyA.toByteArray(Charsets.UTF_8))
        assertTrue(DeviceIdentity.verify(again.publicSpki, challenge, DeviceIdentity.sign(again, challenge)))
    }

}
