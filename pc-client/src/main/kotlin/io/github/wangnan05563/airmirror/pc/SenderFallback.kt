package io.github.wangnan05563.airmirror.pc

/**
 * 发送端回退与档位文案。
 *
 * 独立出来只为一件事：回退原因必须由调用方给出，而不是由 runLegacy 猜测。
 * 历史缺陷是 FFmpeg 明明在跑（首帧/中途无帧、子进程退出、CONFIG 残缺）却被报成
 * 「未找到 FFmpeg」，同一份日志前后自相矛盾，低帧率因此无法归因。
 */
internal object SenderFallback {
    const val NO_FFMPEG = "no-ffmpeg"
    const val NO_FIRST_FRAME = "no-first-frame"
    const val CAPTURE_STALLED = "capture-stalled"
    const val CAPTURE_EXITED = "capture-exited"
    const val INVALID_CONFIG = "invalid-config"
    const val UNKNOWN = "unknown"

    fun legacyText(reason: String, width: Int, height: Int, fps: Int): String =
        "回退 JCodec（低帧率，原因=" + reason + "）：" + width + "x" + height + "@" + fps

    /** 请求档 → 生效档，让接收端上限或采集能力夹住档位这件事本身可自证。 */
    fun gearText(
        reqWidth: Int,
        reqHeight: Int,
        reqFps: Int,
        reqBitrateKbps: Int,
        width: Int,
        height: Int,
        fps: Int,
        bitrateKbps: Int,
        generation: Long,
        source: String = "未知",
    ): String {
        val req = "$reqWidth" + "x$reqHeight@$reqFps ${reqBitrateKbps}kbps"
        val now = "$width" + "x$height@$fps ${bitrateKbps}kbps"
        // 实测里接收端会把码率往上抬（6000→12000），那种情况不能叫「夹住」。
        val state = when {
            req == now -> "未夹住"
            width <= reqWidth && height <= reqHeight && fps <= reqFps && bitrateKbps <= reqBitrateKbps -> "已夹住"
            else -> "被上调"
        }
        val by = if (state == "已夹住") source else "无"
        return "档位对照 请求 $req → 生效 $now（$state，压制方=$by，上限代次 $generation）"
    }

    /** 机器可读的档位来源（T06908）：GUI/CLI 的 [stats] 与端到端断言共用，不另造第二套口径。 */
    fun gearSignal(
        reqWidth: Int,
        reqHeight: Int,
        reqFps: Int,
        reqBitrateKbps: Int,
        width: Int,
        height: Int,
        fps: Int,
        bitrateKbps: Int,
        source: String = "unknown",
    ): String {
        val req = "$reqWidth" + "x$reqHeight@$reqFps"
        val now = "$width" + "x$height@$fps"
        val same = width == reqWidth && height == reqHeight && fps == reqFps && bitrateKbps == reqBitrateKbps
        val capped = width <= reqWidth && height <= reqHeight && fps <= reqFps && bitrateKbps <= reqBitrateKbps
        val by = if (same) "none" else if (capped) source else "raised"
        return "req=$req eff=$now by=$by"
    }
}
