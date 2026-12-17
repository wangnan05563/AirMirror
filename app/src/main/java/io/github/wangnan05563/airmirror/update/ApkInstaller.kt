package io.github.wangnan05563.airmirror.update

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File

/** 下载包与本机已装版本的签名关系：系统只允许同证书的包覆盖安装。 */
enum class ApkSignatureState {
    /** 同证书，可以直接拉起安装器 */
    Match,

    /** 证书不同（常见于从调试包换成正式包），只能先卸载旧版本 */
    Mismatch,

    /** 解析不了或读不到证书（未签名/半截包），不能冒险交给安装器 */
    Unknown,
}

/** 安装前的最终判定：界面只按这一组结论说话，避免把「装不上」的包交给系统。 */
enum class ApkInstallGuard {
    /** 同包名、版本不降、签名一致，可以拉起系统安装器 */
    Ok,

    /** APK 不是 AirMirror（包名不符），拒绝安装 */
    NotOurPackage,

    /** 线上包 versionCode 低于本机，系统会拒绝降级安装 */
    Downgrade,

    /** 签名不一致，必须卸载旧版本后重装 */
    SignatureMismatch,

    /** 未签名、半截包或解析失败 */
    InvalidPackage,
}

/**
 * 拉起系统安装器。Android 8.0 起必须先由用户为「未知来源」单独授权，
 * 因此把「能否安装」与「去授权的设置页」都收在这里，界面只负责按结论说话。
 */
object ApkInstaller {

    fun needsInstallPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()

    fun permissionSettings(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))

    /**
     * 安装前一次性判定：包名、版本码、签名三件事都过才返回 [ApkInstallGuard.Ok]。
     * 这样界面不会先弹「未知来源」再去装一个注定被系统拒绝的包。
     */
    @Suppress("DEPRECATION")
    fun guard(context: Context, apk: File): ApkInstallGuard {
        val archive = runCatching { packageArchiveInfo(context, apk) }.getOrNull()
            ?: return ApkInstallGuard.InvalidPackage
        val installed = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull() ?: return ApkInstallGuard.InvalidPackage
        return decideGuard(
            expectedPackage = context.packageName,
            actualPackage = archive.packageName,
            incomingCode = archive.longVersionCodeCompat(),
            installedCode = installed.longVersionCodeCompat(),
            signature = signatureState(context, apk),
        )
    }

    /** 纯函数，便于 JVM 单测覆盖包名/降级/签名三类分支。 */
    fun decideGuard(
        expectedPackage: String,
        actualPackage: String?,
        incomingCode: Long,
        installedCode: Long,
        signature: ApkSignatureState,
    ): ApkInstallGuard = when {
        actualPackage != expectedPackage -> ApkInstallGuard.NotOurPackage
        incomingCode < installedCode -> ApkInstallGuard.Downgrade
        signature == ApkSignatureState.Mismatch -> ApkInstallGuard.SignatureMismatch
        signature != ApkSignatureState.Match -> ApkInstallGuard.InvalidPackage
        else -> ApkInstallGuard.Ok
    }

    /**
     * 装之前先自检：系统安装器遇到「未签名/证书不同」只会给一句「软件包似乎无效」或
     * 「与现有应用签名不一致」，用户根本不知道该干什么。这里提前判出来，换成能执行的提示。
     */
    fun signatureState(context: Context, apk: File): ApkSignatureState {
        val archive = runCatching { packageArchiveInfo(context, apk) }.getOrNull()
            ?: return ApkSignatureState.Unknown
        val incoming = signerBytes(archive) ?: return ApkSignatureState.Unknown
        val installed = runCatching {
            context.packageManager.getPackageInfo(context.packageName, signatureFlags())
        }.getOrNull() ?: return ApkSignatureState.Unknown
        val current = signerBytes(installed) ?: return ApkSignatureState.Unknown
        return if (incoming.contentEquals(current)) ApkSignatureState.Match else ApkSignatureState.Mismatch
    }

    /**
     * 取签名要按系统版本选通道：API 28+ 必须读 GET_SIGNING_CERTIFICATES，
     * 只看旧的 GET_SIGNATURES 会把 v2/v3 单签包误判成「没有签名」而挡住正常更新。
     */
    private fun packageArchiveInfo(context: Context, apk: File): PackageInfo? =
        context.packageManager.getPackageArchiveInfo(apk.absolutePath, signatureFlags())

    private fun signatureFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

    @Suppress("DEPRECATION")
    private fun signerBytes(info: PackageInfo): ByteArray? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return null
            val signers = if (signing.hasMultipleSigners()) {
                signing.apkContentsSigners
            } else {
                signing.signingCertificateHistory
            }
            return signers?.firstOrNull()?.toByteArray()
        }
        return info.signatures?.firstOrNull()?.toByteArray()
    }

    /** 签名不同只能卸载重装：直接拉起系统的「卸载应用」页，省得用户自己去设置里翻。 */
    fun uninstallIntent(context: Context): Intent =
        Intent(Intent.ACTION_DELETE, Uri.parse("package:" + context.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 当前已安装包的 versionCode；读不到时返回 0，调用方按「未知」处理即可。 */
    fun installedVersionCode(context: Context): Long = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCodeCompat()
    }.getOrDefault(0L)

    fun install(context: Context, file: File): Intent {
        val uri = ApkProvider.uriFor(context, file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, MIME_APK)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // 部分 ROM 上同时装了网盘/浏览器，ACTION_VIEW 会先弹「打开方式」让用户挑应用，
        // 更新流程平白多一步，选错还会跳到网盘。系统包安装器的 Activity 是固定的，
        // 能解析到就显式指定，解析不到再退回原来的 ACTION_VIEW 让系统自己选。
        installerComponent(context.packageManager)?.let { intent.component = it }
        return intent
    }

    /** 常见 ROM 的系统包安装器入口；存在才用，避免在缺少该组件的机型上把意图定死。 */
    private fun installerComponent(pm: PackageManager): ComponentName? =
        INSTALLER_COMPONENTS.firstOrNull { component ->
            runCatching { pm.getActivityInfo(component, 0) }.isSuccess
        }

    private val INSTALLER_COMPONENTS = listOf(
        ComponentName("com.samsung.android.packageinstaller", INSTALL_START_CLASS),
        ComponentName("com.google.android.packageinstaller", INSTALL_START_CLASS),
        ComponentName("com.android.packageinstaller", INSTALL_START_CLASS),
    )

    private const val MIME_APK = "application/vnd.android.package-archive"
    private const val INSTALL_START_CLASS = "com.android.packageinstaller.InstallStart"
}

@Suppress("DEPRECATION")
private fun PackageInfo.longVersionCodeCompat(): Long =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else versionCode.toLong()