package app.absentmotion.media

import app.absentmotion.export.FrameInterpolation
import app.absentmotion.export.MotionBlur
import app.absentmotion.export.Smoothing
import app.absentmotion.model.FramePair
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.needs
import app.absentmotion.model.pairAround

data class SmoothFrame(
    val before: Long,
    val pair: FramePair,
    val after: Long,
    val soft: Float,
    val blur: Boolean,
)

fun Layer.smoothFrame(
    mappedMs: Double,
    scene: Scene,
    stamps: LongArray,
    fps: Int,
    rate: Double,
    smoothing: Smoothing,
    fallbackPts: () -> Long,
): SmoothFrame? {
    if (!smoothing.active || stamps.isEmpty()) return null
    val around = pairAround(mappedMs, scene, stamps)
    val wantBlur = smoothing.blur != MotionBlur.Off
    if (around == null) {
        if (!wantBlur) return null
        val p = fallbackPts()
        return SmoothFrame(p, FramePair(p, p, 0f), p, smoothing.blur.soft, true)
    }
    val wantInterp = smoothing.method != FrameInterpolation.Off && needs(around, mappedMs, scene, fps, rate)
    if (!wantInterp && !wantBlur) return null
    val pair = if (wantInterp) around.pair else FramePair(around.pair.a, around.pair.a, 0f)
    val aIdx = stamps.binarySearch(pair.a).let { if (it >= 0) it else (-it - 2).coerceAtLeast(0) }
    val bIdx = stamps.binarySearch(pair.b).let { if (it >= 0) it else (-it - 1).coerceIn(0, stamps.lastIndex) }
    val before = stamps[(aIdx - 1).coerceAtLeast(0)]
    val after = stamps[(bIdx + 1).coerceAtMost(stamps.lastIndex)]
    return SmoothFrame(before, pair, after, smoothing.blur.soft, wantBlur)
}
