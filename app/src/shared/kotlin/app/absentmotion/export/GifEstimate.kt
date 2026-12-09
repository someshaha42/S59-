package app.absentmotion.export

class GifEstimate(val bytes: Long)

fun gifSampleEstimate(width: Int, height: Int, frames: Int, samples: List<ByteArray>): GifEstimate {
    if (samples.isEmpty() || frames <= 0 || width <= 0 || height <= 0) return GifEstimate(0L)
    val coder = GifFrameCoder(width, height)
    val encodedBytes = samples.sumOf { rgba -> coder.encode(rgba, 4).size.toLong() }
    val perFrame = encodedBytes.toDouble() / samples.size
    return GifEstimate((perFrame * frames).toLong().coerceAtLeast(1L))
}
