package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.content.pm.PackageManager
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

/**
 * 投屏二维码解码口径：相机预览帧直接送入 ZXing core，与生成端共用同一套格式与字符集。
 *
 * T09180 把扫码从“系统相机拍一张再识别”改为 [QrScanActivity] 实时预览连续识别，
 * 这里只保留纯解码逻辑，方便 JVM 单测用合成 Y 平面覆盖四个旋转方向。
 */
object QrDecoder {

    /** 是否具备相机硬件；没有相机的设备仍可回退投屏码。 */
    fun hasCamera(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    /**
     * 相机预览帧解码：data 为 NV21/YUV_420_888 的 Y 平面（前 width*height 字节有效）。
     * 二维码本身旋转不影响定位，但电视画面倾斜/过小靠 TRY_HARDER 提高一次识别率。
     */
    fun decodeYuv(data: ByteArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || data.size < width * height) return null
        return runCatching {
            val source = PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false)
            val binary = BinaryBitmap(HybridBinarizer(source))
            reader().decode(binary).text
        }.getOrNull()
    }

    private fun reader(): MultiFormatReader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.CHARACTER_SET to "UTF-8",
            ),
        )
    }
}