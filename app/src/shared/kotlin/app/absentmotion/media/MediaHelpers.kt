package app.absentmotion.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import app.absentmotion.R
import app.absentmotion.editor.grouped
import app.absentmotion.editor.mediaHalf
import app.absentmotion.i18n.AppText
import app.absentmotion.library.openableUri
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.MediaFillMode
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.effects
import app.absentmotion.model.floats
import app.absentmotion.model.formatFloats
import app.absentmotion.model.mediaLengthMs
import app.absentmotion.model.trimmedTo
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun tempMediaFile(context: Context, extension: String): File {
    val directory = File(checkNotNull(context.getExternalFilesDir(null)) { "Media storage unavailable" }, "media")
    check(directory.isDirectory || directory.mkdirs()) { "Unable to create media storage directory" }
    return File(directory, "${UUID.randomUUID()}.$extension")
}

internal class AudioCopy(context: Context, uri: String, private val fromUs: Long = 0, private val toUs: Long = Long.MAX_VALUE) : Closeable {
    private val extractor = MediaExtractor()
    val format: MediaFormat?
    var track = -1
    private val buffer: ByteBuffer
    private val info = MediaCodec.BufferInfo()
    private var ended = false

    init {
        extractor.setDataSource(context, Uri.parse(openableUri(uri)), null)
        val index = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        format = index?.let(extractor::getTrackFormat)
        index?.let(extractor::selectTrack)
        if (index != null && fromUs > 0) extractor.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        ended = index == null
        buffer = ByteBuffer.allocateDirect(format?.takeIf { it.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE) }?.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)?.coerceAtLeast(65_536) ?: 1_048_576)
    }

    fun copyUntil(muxer: MediaMuxer, pts: Long) {
        while (!ended && track >= 0) {
            if (extractor.sampleTrackIndex < 0) { ended = true; return }
            val time = extractor.sampleTime
            if (time - fromUs > pts) return
            if (time < 0) { extractor.advance(); continue }
            if (time >= toUs) { ended = true; return }
            if (time < fromUs) { extractor.advance(); continue }
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) { ended = true; return }
            info.set(0, size, time - fromUs, if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            muxer.writeSampleData(track, buffer, info)
            extractor.advance()
        }
    }

    override fun close() = extractor.release()
}

internal fun Yuv.argb(outWidth: Int, outHeight: Int, standard: Int = 0, fullRange: Boolean = false): IntArray =
    IntArray(outWidth * outHeight).also { argbInto(it, outWidth, outHeight, standard, fullRange) }

internal fun Yuv.argbInto(out: IntArray, outWidth: Int, outHeight: Int, standard: Int = 0, fullRange: Boolean = false) {
    val kr = if (standard == 1) 0.2126f else if (standard == 6) 0.2627f else 0.299f
    val kb = if (standard == 1) 0.0722f else if (standard == 6) 0.0593f else 0.114f
    val kg = 1 - kr - kb
    val ys = if (fullRange) 1f else 255f / 219
    val cs = if (fullRange) 1f else 255f / 224
    val yo = if (fullRange) 0f else 16f
    for (j in 0 until outHeight) {
        val sy = ((j + 0.5f) * height / outHeight).toInt().coerceIn(0, height - 1) + top
        val cy = sy / 2
        for (i in 0 until outWidth) {
            val sx = ((i + 0.5f) * width / outWidth).toInt().coerceIn(0, width - 1) + left
            val cx = sx / 2
            val luma = ((y.get(sy * yRow + sx * yPixel).toInt() and 0xFF) - yo) * ys
            val cb = ((u.get(cy * uvRow + cx * uvPixel).toInt() and 0xFF) - 128) * cs
            val cr = ((v.get(cy * uvRow + cx * uvPixel).toInt() and 0xFF) - 128) * cs
            val r = luma + 2 * (1 - kr) * cr
            val b = luma + 2 * (1 - kb) * cb
            val g = luma - (2 * kr * (1 - kr) * cr + 2 * kb * (1 - kb) * cb) / kg
            out[j * outWidth + i] = (0xFF shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
        }
    }
}

private fun channel(v: Float): Int = v.roundToInt().coerceIn(0, 255)

private fun turnedIndex(x: Int, y: Int, w: Int, h: Int, quarters: Int): Int = when (quarters) {
    1 -> x * h + (h - 1 - y)
    2 -> (h - 1 - y) * w + (w - 1 - x)
    else -> (w - 1 - x) * h + y
}

internal fun Bitmap.turned(degrees: Int): Bitmap {
    val quarters = Math.floorMod(degrees / 90, 4)
    if (quarters == 0) return this
    val w = width
    val h = height
    val source = IntArray(w * h).also { getPixels(it, 0, w, 0, 0, w, h) }
    val target = IntArray(w * h)
    for (y in 0 until h) for (x in 0 until w) target[turnedIndex(x, y, w, h, quarters)] = source[y * w + x]
    val out = Bitmap.createBitmap(if (quarters == 2) w else h, if (quarters == 2) h else w, Bitmap.Config.ARGB_8888)
    out.setHasAlpha(true)
    out.isPremultiplied = isPremultiplied
    out.setPixels(target, 0, out.width, 0, 0, out.width, out.height)
    return out
}

internal fun uprightToFrame(x: Float, y: Float, width: Float, height: Float, turn: Int): Pair<Float, Float> = when (turn) {
    90 -> y to height - x
    180 -> width - x to height - y
    270 -> width - y to x
    else -> x to y
}

internal fun displayTurn(orientation: Int): Int = ((orientation % 360) + 360) % 360 / 90 * 90

internal fun matteLuma(alpha: Int): Int = 16 + (alpha * 219 + 127) / 255

private val MatteFollowedEffects = setOf(
    "absent.autoshake", "absent.bend", "absent.box", "absent.brokenglass", "absent.bulge", "absent.pagecurl", "absent.scatterrepeat",
    "absent.circularripple", "absent.cross", "absent.cube", "absent.curl",
    "absent.cylinder", "absent.puppet", "absent.displacementmap", "absent.echo", "absent.ellipsoid", "absent.facetrack",
    "absent.flip", "absent.fractalwarp", "absent.glass", "absent.glitch",
    "absent.gridrepeat", "absent.heart", "absent.hexagontilerotate", "absent.hexagontileshift",
    "absent.hexagontiling", "absent.hexprism", "absent.hollowbox", "absent.innerbulge",
    "absent.kaleidoscope", "absent.linearrepeat", "absent.liquidglass", "absent.magnifybackground", "absent.mirror",
    "absent.movealongpath", "absent.noisedisplace", "absent.octahedron", "absent.offset",
    "absent.ominoglass", "absent.oscillate", "absent.parenthelper", "absent.polar", "absent.polardisplacement",
    "absent.pulsesize", "absent.pyramid", "absent.radialrepeat",
    "absent.randomdisplace", "absent.randomjitter", "absent.rasterextrude", "absent.rastertransform", "absent.reorient360", "absent.ring",
    "absent.repeat", "absent.repeatalongpath", "absent.ripple", "absent.scaleassist", "absent.scatter3d", "absent.stabilizer", "absent.scatterfield", "absent.fracture3d", "absent.videofeedback",
    "absent.shutterblur", "absent.spherize", "absent.spin", "absent.squeeze",
    "absent.starpolyhedron", "absent.starprism", "absent.stretch", "absent.stretchaxis",
    "absent.swing", "absent.tile", "absent.tilerotate", "absent.tiles",
    "absent.tileshift", "absent.torus", "absent.tunnel", "absent.turbulentdisplace",
    "absent.twirl", "absent.viewer360", "absent.wavewarp",
)

private val MatteTimeAttributes = listOf("startTime", "endTime", "inTime", "outTime", "speed", "loop", "loopIn", "parent")
private val MatteFollowedChildren = setOf("transform", "speedMap", "timeRemap", "gain", "effect")
private const val MATTE_EDGE = "matteEdge"
private const val LUMA_KEY = "absent.lumakey"

private fun keyNumber(name: String, value: String) = XmlNode("property", linkedMapOf("name" to name, "type" to "float", "value" to value))

private fun lumaKey(edge: Boolean) = XmlNode("effect", linkedMapOf("id" to LUMA_KEY, "hidden" to "false"), listOf(
    keyNumber("threshold", if (edge) "0.416667" else "0.03"),
    keyNumber("softness", if (edge) "0.166667" else "0.94"),
))

private fun XmlNode.isMatteSize() = name == "property" && this["name"] == "size"

private fun XmlNode.isFollowedEffect() = this["id"] == "absent.timequant" || this["id"] in MatteFollowedEffects

private fun Layer.matteSize(frameWidth: Int, frameHeight: Int): XmlNode {
    val mode = mediaFill?.mode ?: MediaFillMode.Fill
    val fallback = if (shape == ".stamp") 150f else 100f
    fun half(value: String?): String {
        val size = floats(value, floatArrayOf(fallback, fallback))
        return formatFloats(mediaHalf(abs(size[0]), abs(size[1]), frameWidth, frameHeight, mode))
    }
    val size = node.children.firstOrNull { it.name == "property" && it["name"] == "size" }
    return XmlNode("property", linkedMapOf("name" to "size", "type" to "vec2"), size?.children?.filter { it.name == "kf" }?.map { it.with("v", half(it["v"])) }.orEmpty())
        .let { if (it.children.isEmpty()) it.with("value", half(size?.get("value"))) else it }
}

private fun Layer.followingOriginal(original: Layer): Layer {
    val frame = node["matteFrame"]?.split(',')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 && it.all { v -> v > 0 } }
    val size = if (frame != null) original.matteSize(frame[0], frame[1]) else node.children.firstOrNull { it.isMatteSize() }
    val opacity = node.child("transform")?.child("opacity")
    val placement = original.node.child("transform")?.let { it.copy(children = it.children.filterNot { c -> c.name == "opacity" }) }
    val transform = if (opacity == null) placement else (placement ?: XmlNode("transform")).let { it.copy(children = it.children + opacity) }
    val moving = original.effects.filter { it.isFollowedEffect() }
    val key = effects.firstOrNull { it["id"] == LUMA_KEY } ?: lumaKey(node[MATTE_EDGE] != null)
    val own = effects.filter { it !== key && !it.isFollowedEffect() }
    val kept = node.children.filterNot { it.name in MatteFollowedChildren || it.isMatteSize() }
    val attrs = MatteTimeAttributes.fold(node) { acc, name -> acc.with(name, original.node[name]) }.with("noiseId", "${original.id}")
    return copy(node = attrs.copy(children = listOfNotNull(transform, original.node.child("speedMap"), original.node.child("timeRemap"), size, node.child("gain")) + kept + moving + key + own))
}

internal fun Scene.withVideoMatte(original: Layer, matte: MediaDeclaration, frameWidth: Int, frameHeight: Int, matteId: Long, groupId: Long): Scene? {
    if (original.shape.isEmpty() || original.mediaFill?.video != true || layer(original.id) == null) return null
    val attrs = linkedMapOf("id" to "$matteId", "label" to AppText.get(R.string.model_layer_mask))
    attrs += listOf("s" to ".rect", "fillType" to "media", "fillVideo" to matte.uri, "mediaFillMode" to "stretch", "matteFrame" to "$frameWidth,$frameHeight", MATTE_EDGE to "1")
    val node = Layer(XmlNode("shape", attrs, listOf(XmlNode("gain", linkedMapOf("value" to "0"))))).followingOriginal(original).node
    val children = this.node.children.flatMap { if (it.name in Scene.LAYER_TAGS && Layer(it).id == original.id) listOf(it, node) else listOf(it) }
    val withMatte = Scene(this.node.copy(children = children)).withMedia(matte)
    return withMatte.grouped(setOf(original.id, matteId), "mask", groupId, original.label.ifEmpty { AppText.get(R.string.model_layer_video) })
}

internal fun Layer.shiftedMedia(by: Int): Layer {
    val fill = mediaFill
    if (by == 0 || fill == null) return this
    val inTime = (fill.inTime.toLong() + by).coerceAtLeast(0)
    val looped = node["loopIn"]?.toLongOrNull()?.takeIf { it <= fill.inTime && node["loop"] == "true" }?.let { node.with("loopIn", "${(it + inTime - fill.inTime).coerceAtLeast(0)}") } ?: node
    val moved = looped.with("inTime", "$inTime").let { n ->
        val delta = (inTime - fill.inTime) * 1_000_000.0
        val map = n.child("speedMap")
        if (map == null || delta == 0.0) n
        else n.withChild("speedMap", map.copy(children = map.children.map { k ->
            k["t"]?.toDoubleOrNull()?.takeIf { k.name == "kf" && it.isFinite() }?.let { k.with("t", String.format(Locale.US, "%.6f", it + delta)) } ?: k
        }))
    }
    val seconds = (inTime - fill.inTime) / 1000.0
    val remap = moved.child("timeRemap")
    fun later(value: String?): String? = value?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.6f", it + seconds) }
    val timed = if (remap == null || seconds == 0.0) moved else moved.withChild("timeRemap", remap.copy(children = remap.children.map { k ->
        later(k["v"].takeIf { k.name == "kf" })?.let { k.with("v", it) } ?: k
    }).let { r -> later(r["value"])?.let { r.with("value", it) } ?: r })
    return copy(node = if (fill.outTime == Int.MAX_VALUE) timed else timed.with("outTime", "${(fill.outTime.toLong() + by).coerceIn(0L, Int.MAX_VALUE - 1L)}"))
}

internal fun Scene.trimmedClip(layer: Layer, start: Int, end: Int): Layer =
    layer.trimmedTo(start, end, mediaLengthMs(layer))

internal fun Scene.withClip(id: Long, layer: Layer, from: Scene = this): Scene =
    update(id) { layer }
