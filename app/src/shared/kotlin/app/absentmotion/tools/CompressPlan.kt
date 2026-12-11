package app.absentmotion.tools

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class CompressSource(
    val video: Boolean, val bytes: Long, val width: Int, val height: Int,
    val fps: Float = 30f, val durationUs: Long = 0, val audio: Boolean = false, val audioAac: Boolean = false, val audioKbps: Int = 0,
)

data class VideoJob(val width: Int, val height: Int, val fps: Int, val bitrate: Int, val audioKbps: Int, val copyAudio: Boolean, val limitBytes: Long) {
    val fits: Boolean get() = bitrate >= MIN_VIDEO_BITRATE
}

const val MIN_VIDEO_BITRATE = 150_000
val SoundKbps = listOf(64, 128, 192)

fun scaledToShort(width: Int, height: Int, shortSide: Int): Pair<Int, Int> {
    val short = min(width, height)
    val scale = if (shortSide <= 0 || short <= shortSide) 1.0 else shortSide.toDouble() / short
    fun even(v: Double) = max(2, (v / 2).roundToInt() * 2)
    return even(width * scale) to even(height * scale)
}

fun bitsFor(width: Int, height: Int, fps: Int, perPixel: Double): Int = (width.toDouble() * height * fps * perPixel).roundToInt()

fun sourceVideoBitrate(src: CompressSource): Int {
    if (src.durationUs <= 0) return Int.MAX_VALUE
    val total = src.bytes * 8.0 * 1_000_000 / src.durationUs
    return (total - src.audioKbps * 1000.0).coerceIn(MIN_VIDEO_BITRATE.toDouble(), Int.MAX_VALUE.toDouble()).toInt()
}

internal fun sound(src: CompressSource, kbps: Int, keepAac: Boolean = false): Pair<Int, Boolean> = when {
    !src.audio || kbps <= 0 -> 0 to false
    src.audioAac && (keepAac || src.audioKbps in 1..kbps) -> (if (src.audioKbps > 0) src.audioKbps else kbps) to true
    else -> kbps to false
}

fun estimateVideo(job: VideoJob, durationUs: Long): Long {
    val bytes = ((job.bitrate.toLong() + job.audioKbps * 1000L) * durationUs.coerceAtLeast(0) / 8_000_000.0 * 1.01).roundToLong() + 30_000
    return if (job.limitBytes > 0) min(bytes, job.limitBytes) else bytes
}
