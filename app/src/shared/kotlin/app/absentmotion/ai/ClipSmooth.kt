package app.absentmotion.ai

import android.content.Context
import android.media.MediaFormat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import app.absentmotion.R
import app.absentmotion.editor.EditorState
import app.absentmotion.engine.EngineThread
import app.absentmotion.export.FrameInterpolation
import app.absentmotion.export.MotionBlur
import app.absentmotion.export.SmoothLevel
import app.absentmotion.export.Smoothing
import app.absentmotion.i18n.AppText
import app.absentmotion.media.YuvEncoder
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.fpsText
import app.absentmotion.model.mediaLengthMs
import app.absentmotion.model.trimmedTo
import app.absentmotion.model.withEdgeMotions
import app.absentmotion.platform.intOr
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.Closeable
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

internal const val MAX_SMOOTH_FRAMES = 9000

internal class SmoothPlan(
    val seconds: Double,
    val frames: Int,
    val fps: Int,
    val width: Int,
    val height: Int,
    val bytes: Long,
)

internal class AiSmooth private constructor(
    val level: SmoothLevel,
    private val net: AiNet,
) : Closeable {
    suspend fun between(first: IntArray, second: IntArray, width: Int, height: Int, t: Float): IntArray =
        net.interpolate(first, second, width, height, t, level.padding)

    override fun close() = net.close()

    companion object {
        fun installed(context: Context, level: SmoothLevel): Boolean = level.model.installed(context)

        suspend fun download(context: Context, level: SmoothLevel, progress: (Float) -> Unit) =
            level.model.download(context, progress)

        fun gmac(level: SmoothLevel, frames: Double, width: Int, height: Int): Double =
            level.model.gmacPerMegapixel * width.toDouble() * height / 1_000_000.0 * frames

        fun open(context: Context, level: SmoothLevel): AiSmooth =
            AiSmooth(level, AiNet.open(context, level.model))
    }
}

internal fun Layer.smoothSource(previous: AiMark?): Layer =
    if (previous?.original != null) withoutAiMark(AiKind.Smooth) else this

internal fun smoothPlan(layer: Layer, media: MediaDeclaration, fps: Int, smoothing: Smoothing): SmoothPlan? {
    if (!smoothing.active) return null
    val seconds = layer.matteSeconds(media)
    if (seconds <= 0.0) return null
    val sourceFps = media.fps
    if (sourceFps != null && smoothing.blur == MotionBlur.Off) {
        val speed = layer.mediaFill?.speed ?: 1f
        if (sourceFps * speed >= fps * 0.99f) return null
    }
    val width = (media.width.takeIf { it > 0 } ?: 1280) and 1.inv()
    val height = (media.height.takeIf { it > 0 } ?: 720) and 1.inv()
    val frames = ceil(seconds * fps).toInt().coerceAtLeast(1)
    val bytes = matteBytes(seconds, width.coerceAtLeast(2), height.coerceAtLeast(2))
    return SmoothPlan(seconds, frames, fps, width.coerceAtLeast(2), height.coerceAtLeast(2), bytes)
}

internal fun smoothFacts(layer: Layer, plan: SmoothPlan, fps: Int): Map<String, String> = mapOf(
    "inTime" to "${layer.mediaFill?.inTime ?: 0}",
    "outTime" to "${layer.mediaFill?.outTime ?: Int.MAX_VALUE}",
    "fps" to "$fps",
    "frames" to "${plan.frames}",
)

internal fun Layer.withSmoothed(
    resultUri: String,
    sourceUri: String,
    option: String,
    original: MediaDeclaration,
    base: Layer,
    facts: Map<String, String>,
): Layer = copy(node = base.node.with("fillVideo", resultUri))
    .withAiMark(AiKind.Smooth, sourceUri, resultUri, option, original, extra = facts)

internal fun smoothingOf(option: String?): Smoothing? {
    if (option.isNullOrBlank()) return null
    val parts = option.split(':')
    val method = FrameInterpolation.entries.firstOrNull { it.name.equals(parts.getOrNull(0), ignoreCase = true) }
        ?: return null
    val level = SmoothLevel.entries.firstOrNull { it.name.equals(parts.getOrNull(1), ignoreCase = true) }
        ?: SmoothLevel.Medium
    val blur = MotionBlur.entries.firstOrNull { it.name.equals(parts.getOrNull(2), ignoreCase = true) }
        ?: MotionBlur.Off
    return Smoothing(method, level, blur)
}

internal object ClipSmooth {
    suspend fun run(
        context: Context,
        engine: EngineThread,
        layer: Layer,
        media: MediaDeclaration,
        fps: Int,
        smoothing: Smoothing,
        progress: AiProgress,
    ): AiMedia {
        val fill = checkNotNull(layer.mediaFill?.takeIf { it.video }) { AppText.get(R.string.ai_select_video_layer) }
        val plan = checkNotNull(smoothPlan(layer, media, fps, smoothing)) { AppText.get(R.string.smooth_nothing) }
        check(plan.seconds <= MAX_MATTE_SECONDS && plan.frames <= MAX_SMOOTH_FRAMES) {
            AppText.get(R.string.smooth_too_many_frames, MAX_SMOOTH_FRAMES.toString())
        }
        val width = max(2, plan.width and 1.inv())
        val height = max(2, plan.height and 1.inv())
        val file = aiFile(context, "mp4")
        val bitrate = (width.toLong() * height * fps / 5).toInt().coerceIn(1_000_000, 50_000_000)
        val clipScene = Scene.create("smooth", width, height, fps, 0).withMedia(media).add(
            layer.withTimes(0, (plan.seconds * 1000).roundToInt().coerceAtLeast(1)),
        )
        var encoder: YuvEncoder? = null
        var success = false
        try {
            progress(0f, AppText.get(R.string.smooth_frame, "0", "${plan.frames}"))
            engine.exportSession(clipScene, smoothing, fps) {
                val out = YuvEncoder.open(file, width, height, fps.coerceIn(1, 240), bitrate).also { encoder = it }
                for (k in 0 until plan.frames) {
                    currentCoroutineContext().ensureActive()
                    val timeMs = (k * 1000L / fps).toInt()
                    val rgba = still(timeMs, width, height) ?: ByteArray(width * height * 4)
                    out.write(k * 1_000_000L / fps) { image ->
                        val planes = image.planes
                        val yBuf = planes[0].buffer
                        val uBuf = planes[1].buffer
                        val vBuf = planes[2].buffer
                        rgbaToYuv420(rgba, width, height, yBuf, planes[0].rowStride, planes[0].pixelStride, uBuf, planes[1].rowStride, planes[1].pixelStride, vBuf, planes[2].rowStride, planes[2].pixelStride)
                    }
                    progress((k + 1f) / plan.frames * 0.95f, AppText.get(R.string.smooth_frame, "${k + 1}", "${plan.frames}"))
                }
                progress(0.98f, AppText.get(R.string.smooth_saving))
                out.finish()
            }
            val durationUs = (plan.seconds * 1_000_000).toLong().coerceAtLeast(1L)
            return aiMedia(
                context,
                file,
                "video/mp4",
                mapOf(
                    "width" to "$width",
                    "height" to "$height",
                    "orientation" to "${media.orientation}",
                    "duration" to "$durationUs",
                    "fps" to fpsText(fps.toFloat()),
                ),
            ).also { success = true }
        } finally {
            runCatching { encoder?.close() }
            if (!success) file.delete()
        }
    }
}

private fun rgbaToYuv420(
    rgba: ByteArray,
    width: Int,
    height: Int,
    yBuf: ByteBuffer,
    yRow: Int,
    yPx: Int,
    uBuf: ByteBuffer,
    uRow: Int,
    uPx: Int,
    vBuf: ByteBuffer,
    vRow: Int,
    vPx: Int,
) {
    for (j in 0 until height) {
        val rowOffset = j * yRow
        val uvRowOffset = (j / 2) * uRow
        val vRowOffset = (j / 2) * vRow
        for (i in 0 until width) {
            val idx = (j * width + i) * 4
            val r = rgba[idx].toInt() and 0xFF
            val g = rgba[idx + 1].toInt() and 0xFF
            val b = rgba[idx + 2].toInt() and 0xFF
            val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
            yBuf.put(rowOffset + i * yPx, y.coerceIn(16, 235).toByte())
            if ((j and 1) == 0 && (i and 1) == 0) {
                val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                uBuf.put(uvRowOffset + (i / 2) * uPx, u.coerceIn(16, 240).toByte())
                vBuf.put(vRowOffset + (i / 2) * vPx, v.coerceIn(16, 240).toByte())
            }
        }
    }
}

internal class SmoothChange(val id: Long, val node: XmlNode)

internal class SmoothKeeper(
    private val context: Context,
    private val state: EditorState,
    private val tools: AiTools,
) {
    var asking by mutableStateOf<SmoothChange?>(null)

    suspend fun watch() {
        snapshotFlow { state.scene }
            .distinctUntilChanged()
            .collect { scene ->
                val activeAsk = asking
                if (activeAsk != null && scene.layer(activeAsk.id) == null) {
                    asking = null
                }
            }
    }

    fun redo(change: SmoothChange) {
        tools.apply(AiAction.Smooth, confirmed = true, target = change.id)
    }
}

internal fun Scene.trimmedClip(layer: Layer, start: Int, end: Int): Layer =
    layer.trimmedTo(start, end, mediaLengthMs(layer))

internal fun Scene.withClip(id: Long, layer: Layer, from: Scene = this): Scene =
    update(id) { layer }
