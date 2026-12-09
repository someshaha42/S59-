package app.absentmotion.library

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.Result
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.GenericMultipleBarcodeReader
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.qrcode.QRCodeReader

internal const val ProjectQrMaxSide = 2000
private const val ProjectQrSmallSide = 320
private val qrHints = mapOf(DecodeHintType.TRY_HARDER to true)

internal fun projectQrLinks(pixels: IntArray, width: Int, height: Int): List<String> = emptyList()

private fun readQrCodes(source: LuminanceSource): Array<Result> {
    val bitmap = BinaryBitmap(HybridBinarizer(source))
    val multiple = try {
        QRCodeMultiReader().decodeMultiple(bitmap, qrHints)
    } catch (_: ReaderException) {
        emptyArray()
    }
    if (multiple.isNotEmpty()) return multiple
    return try {
        GenericMultipleBarcodeReader(QRCodeReader()).decodeMultiple(bitmap, qrHints)
    } catch (_: ReaderException) {
        emptyArray()
    }
}

private fun scaledSide(side: Int, longest: Int): Int =
    (side.toLong() * ProjectQrMaxSide / longest).toInt().coerceAtLeast(1)

private fun scalePixels(pixels: IntArray, width: Int, height: Int, targetWidth: Int, targetHeight: Int): IntArray =
    IntArray(targetWidth * targetHeight) { index ->
        val x = ((index % targetWidth * 2L + 1) * width / (2L * targetWidth)).toInt()
        val y = ((index / targetWidth * 2L + 1) * height / (2L * targetHeight)).toInt()
        pixels[y * width + x]
    }

private fun onWhite(argb: Int): Int {
    val alpha = argb ushr 24
    fun channel(shift: Int) = 255 - (255 - (argb ushr shift and 255)) * alpha / 255
    return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}
