package app.absentmotion.tools

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

const val MIN_CUT_US = 100_000L
const val KEY_SLACK_US = 2_000L
const val VIDEO_TAIL_US = 2_000_000L
const val FALLBACK_SOUND_KBPS = 128
const val TRIM_BITS_PER_PIXEL = 0.15

data class ExtractChoice(val mp3: Boolean = false, val kbps: Int = FALLBACK_SOUND_KBPS)

data class AudioJob(val mp3: Boolean, val kbps: Int, val copy: Boolean) {
    val extension: String get() = if (mp3) "mp3" else "m4a"
    val mime: String get() = if (mp3) "audio/mpeg" else "audio/mp4"
}

fun canCopySound(src: CompressSource, choice: ExtractChoice): Boolean = src.audio && src.audioAac && !choice.mp3

fun planAudio(src: CompressSource, choice: ExtractChoice): AudioJob {
    if (choice.kbps <= 0 && canCopySound(src, choice)) return AudioJob(false, src.audioKbps.takeIf { it > 0 } ?: FALLBACK_SOUND_KBPS, true)
    return AudioJob(choice.mp3, choice.kbps.takeIf { it > 0 } ?: FALLBACK_SOUND_KBPS, false)
}

fun estimateAudio(job: AudioJob, durationUs: Long): Long = (job.kbps * 125.0 * durationUs.coerceAtLeast(0) / 1_000_000).toLong() + 4_096

data class TrimRange(val startUs: Long, val endUs: Long) {
    val lengthUs: Long get() = endUs - startUs
}

fun fullRange(durationUs: Long, maxSpanUs: Long = Long.MAX_VALUE): TrimRange = TrimRange(0, min(durationUs.coerceAtLeast(0), maxSpanUs))

fun moveStart(range: TrimRange, startUs: Long, durationUs: Long, maxSpanUs: Long = Long.MAX_VALUE): TrimRange {
    val gap = min(MIN_CUT_US, durationUs.coerceAtLeast(0))
    val floor = max(0L, range.endUs - maxSpanUs)
    return TrimRange(startUs.coerceIn(floor, max(floor, range.endUs - gap)), range.endUs)
}

fun moveEnd(range: TrimRange, endUs: Long, durationUs: Long, maxSpanUs: Long = Long.MAX_VALUE): TrimRange {
    val gap = min(MIN_CUT_US, durationUs.coerceAtLeast(0))
    val top = min(durationUs.coerceAtLeast(0), if (maxSpanUs == Long.MAX_VALUE) Long.MAX_VALUE else range.startUs + maxSpanUs)
    return TrimRange(range.startUs, endUs.coerceIn(min(range.startUs + gap, top), top))
}

fun nearestKeyframe(timeUs: Long, keys: LongArray): Long {
    if (keys.isEmpty()) return timeUs
    val found = keys.binarySearch(timeUs)
    if (found >= 0) return keys[found]
    val at = -found - 1
    val before = keys.getOrNull(at - 1)
    val after = keys.getOrNull(at)
    return when {
        before == null -> after ?: timeUs
        after == null -> before
        timeUs - before <= after - timeUs -> before
        else -> after
    }
}

fun stepKeyframe(timeUs: Long, keys: LongArray, forward: Boolean): Long {
    if (keys.isEmpty()) return timeUs
    val found = keys.binarySearch(timeUs)
    val at = if (found >= 0) found else -found - 1
    return if (forward) keys.getOrNull(if (found >= 0) at + 1 else at) ?: timeUs else keys.getOrNull(at - 1) ?: timeUs
}

class CopyWindow(private val fromUs: Long, private val toUs: Long, private val tracks: Int, private val lastVideoUs: Long? = null) {
    private val ended = HashSet<Int>()

    val done: Boolean get() = ended.size == tracks

    fun take(track: Int, video: Boolean, timeUs: Long, sync: Boolean): Boolean {
        if (timeUs > toUs && (!video || sync || timeUs > toUs + VIDEO_TAIL_US)) ended += track
        if (track in ended || timeUs < fromUs - KEY_SLACK_US) return false
        if (!video || lastVideoUs == null || lastVideoUs < fromUs - KEY_SLACK_US) return timeUs <= toUs
        if (timeUs == lastVideoUs) ended += track
        return true
    }
}

fun lastDecodedUs(samples: Sequence<Pair<Long, Boolean>>, toUs: Long): Long? {
    var last: Long? = null
    for ((timeUs, sync) in samples) {
        if (timeUs > toUs && (sync || timeUs > toUs + VIDEO_TAIL_US)) break
        if (timeUs <= toUs) last = timeUs
    }
    return last
}

data class TrimJob(val range: TrimRange, val copy: Boolean)

fun snapStart(timeUs: Long, keys: LongArray, endUs: Long): Long {
    if (keys.isEmpty()) return timeUs
    val near = nearestKeyframe(timeUs, keys)
    if (near <= endUs - MIN_CUT_US) return near
    return stepKeyframe(near, keys, false).takeIf { it <= endUs - MIN_CUT_US } ?: timeUs
}

fun onKeyframe(timeUs: Long, keys: LongArray): Boolean = keys.isNotEmpty() && abs(nearestKeyframe(timeUs, keys) - timeUs) <= KEY_SLACK_US

fun planTrim(range: TrimRange, keys: LongArray, fast: Boolean): TrimJob = TrimJob(range, fast && onKeyframe(range.startUs, keys))

fun trimVideoJob(src: CompressSource): VideoJob {
    val fps = min(src.fps.roundToInt().coerceIn(1, 240), 60)
    val (w, h) = scaledToShort(src.width, src.height, 0)
    val (audio, copy) = sound(src, FALLBACK_SOUND_KBPS, keepAac = true)
    val bitrate = min(sourceVideoBitrate(src), bitsFor(w, h, fps, TRIM_BITS_PER_PIXEL)).coerceAtLeast(MIN_VIDEO_BITRATE)
    return VideoJob(w, h, fps, bitrate, audio, copy, 0)
}

fun estimateTrim(src: CompressSource, job: TrimJob): Long {
    val length = job.range.lengthUs.coerceAtLeast(0)
    if (job.copy) return if (src.durationUs > 0) (src.bytes.toDouble() * length / src.durationUs).toLong() else src.bytes
    return estimateVideo(trimVideoJob(src), length)
}

fun clock(us: Long): String {
    val tenths = (us.coerceAtLeast(0) + 50_000) / 100_000
    val total = tenths / 10
    val fraction = tenths % 10
    return if (total >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d.%d", total / 3600, total / 60 % 60, total % 60, fraction)
    else String.format(Locale.ROOT, "%d:%02d.%d", total / 60, total % 60, fraction)
}

fun clockWhole(us: Long): String {
    val total = (us.coerceAtLeast(0) + 500_000) / 1_000_000
    return if (total >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", total / 3600, total / 60 % 60, total % 60)
    else String.format(Locale.ROOT, "%d:%02d", total / 60, total % 60)
}
