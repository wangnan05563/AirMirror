package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.DeviceIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * T06827：PC 发送端的长期身份密钥要能跨重启复用（否则每次升级/重启都要在大屏重新确认），
 * 且落在临时目录里可测；损坏时宁可换一把新key，也不拿解释不了的数据当身份。
 */
class PcIdentityTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun keyFile(dir: File): File = File(dir, "device-key")

    @Test
    fun theSameKeySurvivesARestart() {
        val dir = folder.newFolder("airmirror-pc")
        val first = PcIdentity.deviceIdentity(dir)
        val second = PcIdentity.deviceIdentity(dir)
        assertEquals(first.publicSpki.toList(), second.publicSpki.toList())
        assertEquals(first.privatePkcs8.toList(), second.privatePkcs8.toList())
        // 首次调用把目录建出来并落盘
        assertTrue(keyFile(dir).isFile)
        assertEquals(PcIdentity.devicePublicKeyHex(dir), DeviceIdentity.toHex(first.publicSpki))
    }

    @Test
    fun aPersistedKeyCanStillProveTheTranscriptAfterReload() {
        val dir = folder.newFolder("airmirror-pc")
        val original = PcIdentity.deviceIdentity(dir)
        val reloaded = PcIdentity.deviceIdentity(dir)
        val challenge = DeviceIdentity.challenge(
            "pc-id",
            original.publicSpki,
            io.github.wangnan05563.airmirror.protocol.KeyExchange.generate().publicSpki,
        )
        val proof = DeviceIdentity.sign(reloaded, challenge)
        assertTrue("私钥落盘后重建仍要签得出、验得过", DeviceIdentity.verify(original.publicSpki, challenge, proof))
    }

    @Test
    fun aDamagedKeyFileIsReplacedWithAFreshOne() {
        val dir = folder.newFolder("airmirror-pc")
        keyFile(dir).writeText("这不是十六进制")
        val fresh = PcIdentity.deviceIdentity(dir)
        val saved = keyFile(dir).readText().trim().split(':')
        assertEquals("坏文件要整把重写，不能只补一半", 2, saved.size)
        assertEquals(fresh.publicSpki.toList(), DeviceIdentity.fromHex(saved[1])?.toList())
        assertEquals(fresh.privatePkcs8.toList(), DeviceIdentity.fromHex(saved[0])?.toList())
    }

    @Test
    fun aTruncatedFileDoesNotYieldAPartialIdentity() {
        val dir = folder.newFolder("airmirror-pc")
        PcIdentity.deviceIdentity(dir)
        val saved = keyFile(dir).readText()
        keyFile(dir).writeText(saved.substringBefore(':'))
        assertNotEquals("只有一半私钥时不能沿用旧公钥", saved.substringAfter(':'), PcIdentity.devicePublicKeyHex(dir))
        assertTrue(keyFile(dir).readText().contains(":"))
    }
}
