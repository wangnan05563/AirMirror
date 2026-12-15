package io.github.wangnan05563.airmirror.update

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 安装前判定是纯函数：五种结论各自对应一句用户能执行的话，
 * 任何一类判错都会把「明明能装」的包挡掉，或把注定失败的包丢给系统安装器。
 */
class ApkInstallGuardTest {

    private val pkg = "io.github.wangnan05563.airmirror"

    @Test
    fun `同包名同版本同签名可以安装`() {
        assertEquals(
            ApkInstallGuard.Ok,
            ApkInstaller.decideGuard(pkg, pkg, incomingCode = 100L, installedCode = 100L, signature = ApkSignatureState.Match),
        )
    }

    @Test
    fun `包名不符直接拒绝`() {
        assertEquals(
            ApkInstallGuard.NotOurPackage,
            ApkInstaller.decideGuard(pkg, "com.example.fake", 200L, 100L, ApkSignatureState.Match),
        )
    }

    @Test
    fun `版本码更低判为降级`() {
        assertEquals(
            ApkInstallGuard.Downgrade,
            ApkInstaller.decideGuard(pkg, pkg, 99L, 100L, ApkSignatureState.Match),
        )
    }

    @Test
    fun `签名不一致要求先卸载`() {
        assertEquals(
            ApkInstallGuard.SignatureMismatch,
            ApkInstaller.decideGuard(pkg, pkg, 100L, 100L, ApkSignatureState.Mismatch),
        )
    }

    @Test
    fun `读不到签名视为无效包`() {
        assertEquals(
            ApkInstallGuard.InvalidPackage,
            ApkInstaller.decideGuard(pkg, pkg, 100L, 100L, ApkSignatureState.Unknown),
        )
    }

    @Test
    fun `包名缺失也不会被当成自家包`() {
        assertEquals(
            ApkInstallGuard.NotOurPackage,
            ApkInstaller.decideGuard(pkg, null, 100L, 100L, ApkSignatureState.Match),
        )
    }
}