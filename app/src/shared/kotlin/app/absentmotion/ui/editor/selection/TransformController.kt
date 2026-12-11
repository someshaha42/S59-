package app.absentmotion.ui.editor.selection

import androidx.compose.ui.geometry.Offset
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.chain
import app.absentmotion.editor.withWorldLocation
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.content
import app.absentmotion.model.strokes
import app.absentmotion.model.textSize
import app.absentmotion.ui.editor.panels.SnapAxis
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

internal const val SELECTION_TRANSFORM_KEY = "selection-transform"

/**
 * Pure, reusable transform math and Scene/Layer bridge for the Selection & Transform system.
 * Supports strictly three operations:
 * 1. Single-finger Position movement (scale & rotation locked).
 * 2. Two-finger Uniform Zoom (aspect ratio preserved, never independent X/Y stretch).
 * 3. Two-finger 360° Rotation (simultaneous with zoom; position completely locked).
 */
object TransformMath {
    const val MIN_SCALE_MAGNITUDE = 0.02f
    const val MAX_SCALE_MAGNITUDE = 50f

    /**
     * Computes uniform scale (sx, sy) from a starting scale pair and pinch [scaleFactor].
     * Preserves original aspect ratio and flip signs (+/-) and never stretches X or Y independently.
     */
    fun computeUniformScale(
        startScaleX: Float,
        startScaleY: Float,
        scaleFactor: Float,
        minMagnitude: Float = MIN_SCALE_MAGNITUDE,
        maxMagnitude: Float = MAX_SCALE_MAGNITUDE,
    ): Pair<Float, Float> {
        val safeFactor = if (scaleFactor.isFinite() && scaleFactor > 0f) scaleFactor else 1f
        val magX = abs(startScaleX)
        val magY = abs(startScaleY)
        val refMag = max(magX, magY)
        if (refMag < 1e-5f) {
            val clamped = (0.05f * safeFactor).coerceIn(minMagnitude, maxMagnitude)
            val sxSign = if (startScaleX < 0f) -1f else 1f
            val sySign = if (startScaleY < 0f) -1f else 1f
            return (sxSign * clamped) to (sySign * clamped)
        }
        val clampedFactor = safeFactor.coerceIn(minMagnitude / refMag, maxMagnitude / refMag)
        return (startScaleX * clampedFactor) to (startScaleY * clampedFactor)
    }

    /**
     * Computes the signed shortest-arc angle delta in degrees from vector [from] to vector [to]
     * in screen coordinates (+X right, +Y down -> clockwise positive).
     * Avoids ±180° wrap jumps so multi-turn 360°+ rotation remains continuous.
     */
    fun angleDeltaDegrees(from: Offset, to: Offset): Float {
        val cross = from.x * to.y - from.y * to.x
        val dot = from.x * to.x + from.y * to.y
        if (abs(cross) < 1e-7f && abs(dot) < 1e-7f) return 0f
        return (atan2(cross.toDouble(), dot.toDouble()) * (180.0 / PI)).toFloat()
    }

    /**
     * Returns +1f normally, or -1f if the ancestor parent chain has an odd number of axis flips.
     */
    fun parentMirrorSign(scene: Scene, layer: Layer, timeMs: Int): Float =
        scene.chain(layer).drop(1).fold(1f) { acc, ancestor ->
            val sc = ancestor.at(timeMs, scene.fps).scale
            val sx = sc.getOrElse(0) { 1f }
            val sy = sc.getOrElse(1) { sx }
            if (sx * sy < 0f) -acc else acc
        }

    /**
     * Applies ONLY position translation in scene coordinates relative to [startLayer].
     * Scale and rotation remain untouched.
     */
    fun applyPositionDelta(
        scene: Scene,
        startLayer: Layer,
        timeMs: Int,
        sceneDeltaX: Float,
        sceneDeltaY: Float,
    ): Layer = scene.withWorldLocation(startLayer, timeMs) { x, y ->
        (x + sceneDeltaX) to (y + sceneDeltaY)
    }

    /**
     * Applies ONLY uniform zoom and rotation simultaneously relative to [startLayer].
     * Position (location) is completely locked and never modified.
     */
    fun applyUniformZoomAndRotation(
        startLayer: Layer,
        scaleFactor: Float,
        rotationDeltaDeg: Float,
        parentMirrorSign: Float = 1f,
    ): Layer {
        val sc = startLayer.scale
        val sx0 = sc.getOrElse(0) { 1f }
        val sy0 = sc.getOrElse(1) { sx0 }
        val (newSx, newSy) = computeUniformScale(sx0, sy0, scaleFactor)
        val newRot = startLayer.rotation + rotationDeltaDeg * parentMirrorSign
        return startLayer
            .withTransform("scale", newSx, newSy)
            .withRotation(newRot)
    }

    /**
     * Computes the exact transformed layer quad `[x0, y0, x1, y1, x2, y2, x3, y3]` in scene coordinates
     * matching `NativeEngine.layerQuad` for zero-lag SelectionFrame alignment.
     */
    fun computeLayerQuad(scene: Scene, layerId: Long, timeMs: Int): FloatArray? {
        val layer = scene.layerAt(layerId, timeMs) ?: return null
        val (w, h) = layerSize(layer)
        val hw = w / 2f
        val hh = h / 2f
        val matrix = computeLayerAffine(scene, layer, timeMs)
        val pts = floatArrayOf(-hw, -hh, hw, -hh, hw, hh, -hw, hh)
        matrix.mapPoints(pts)
        return pts
    }

    private fun layerSize(layer: Layer): Pair<Float, Float> {
        if (layer.kind == "text") {
            val w = (layer.node["wrapWidth"]?.toFloatOrNull() ?: 400f).coerceAtLeast(80f)
            val lines = max(1, layer.content.count { it == '\n' } + 1)
            val h = max(60f, lines * layer.textSize * 3.6f)
            return w to h
        }
        if (layer.kind == "drawing") {
            val pts = layer.strokes.flatMap { it.points }
            if (pts.isNotEmpty()) {
                val maxAbsX = pts.maxOf { abs(it.x) }.coerceAtLeast(80f)
                val maxAbsY = pts.maxOf { abs(it.y) }.coerceAtLeast(80f)
                return (maxAbsX * 2f) to (maxAbsY * 2f)
            }
        }
        if (layer.kind == "embedScene") {
            val sz = layer.prop("size")
            if (sz != null && sz.size >= 2) {
                return (sz[0] * 2f).coerceAtLeast(4f) to (sz[1] * 2f).coerceAtLeast(4f)
            }
            val nested = layer.nested
            if (nested != null) return nested.width.toFloat() to nested.height.toFloat()
        }
        val sz = layer.prop("size")
        if (sz != null && sz.size >= 2) {
            return (sz[0] * 2f).coerceAtLeast(4f) to (sz[1] * 2f).coerceAtLeast(4f)
        }
        return 200f to 200f
    }

    private data class Affine2D(
        val a: Float = 1f,
        val b: Float = 0f,
        val tx: Float = 0f,
        val c: Float = 0f,
        val d: Float = 1f,
        val ty: Float = 0f,
    ) {
        fun postConcat(other: Affine2D): Affine2D = Affine2D(
            a = a * other.a + b * other.c,
            b = a * other.b + b * other.d,
            tx = a * other.tx + b * other.ty + tx,
            c = c * other.a + d * other.c,
            d = c * other.b + d * other.d,
            ty = c * other.tx + d * other.ty + ty,
        )

        fun mapPoints(pts: FloatArray) {
            var i = 0
            while (i + 1 < pts.size) {
                val x = pts[i]
                val y = pts[i + 1]
                pts[i] = a * x + b * y + tx
                pts[i + 1] = c * x + d * y + ty
                i += 2
            }
        }
    }

    private fun computeLayerAffine(doc: Scene, layer: Layer, timeMs: Int, depth: Int = 0): Affine2D {
        var m = Affine2D()
        val parentId = layer.node["parent"]?.toLongOrNull()
        if (parentId != null && parentId != 0L && parentId != layer.id && depth < 16) {
            val parent = doc.layerAt(parentId, timeMs)
            if (parent != null) {
                m = computeLayerAffine(doc, parent, timeMs, depth + 1)
            }
        }
        val loc = layer.location
        val piv = layer.pivot
        val sc = layer.scale
        val sx = sc.getOrElse(0) { 1f }
        val sy = sc.getOrElse(1) { sx }
        val rad = layer.rotation * (PI / 180.0)
        val cosR = cos(rad).toFloat()
        val sinR = sin(rad).toFloat()
        val lx = loc.getOrElse(0) { 0f }
        val ly = loc.getOrElse(1) { 0f }
        val px = piv.getOrElse(0) { 0f }
        val py = piv.getOrElse(1) { 0f }
        // Equivalent to preTranslate(lx, ly); preRotate(rot); preScale(sx, sy); preTranslate(-px, -py)
        val a = cosR * sx
        val b = -sinR * sy
        val c = sinR * sx
        val d = cosR * sy
        val local = Affine2D(
            a = a,
            b = b,
            tx = lx - a * px - b * py,
            c = c,
            d = d,
            ty = ly - c * px - d * py,
        )
        return m.postConcat(local)
    }
}

/**
 * Coordinates Selection Frame transform mutations against [EditorState].
 */
internal class TransformController(
    private val editorState: EditorState,
    val transformState: TransformState = TransformState(),
) {
    private var sessionLayer: Layer? = null
    private var sessionScene: Scene? = null
    private var sessionMirrorSign: Float = 1f
    private var activeSnapAxes: Pair<SnapAxis, SnapAxis>? = null

    fun beginPosition(snapAxes: Pair<SnapAxis, SnapAxis>? = null) {
        val layer = editorState.selected ?: return
        val scene = editorState.scene
        sessionLayer = layer
        sessionScene = scene
        activeSnapAxes = snapAxes
        editorState.snapGuides = emptyList()
        val loc = layer.location
        val sc = layer.scale
        transformState.startSnapshot = TransformSnapshot(
            locationX = loc.getOrElse(0) { 0f },
            locationY = loc.getOrElse(1) { 0f },
            locationZ = loc.getOrElse(2) { 0f },
            scaleX = sc.getOrElse(0) { 1f },
            scaleY = sc.getOrElse(1) { sc.getOrElse(0) { 1f } },
            rotationDeg = layer.rotation,
        )
    }

    fun updatePosition(totalScreenDelta: Offset, previewScale: Float) {
        val start = sessionLayer ?: return
        val baseScene = sessionScene ?: return
        if (previewScale <= 1e-6f) return
        val rawDx = totalScreenDelta.x / previewScale
        val rawDy = totalScreenDelta.y / previewScale
        val axes = activeSnapAxes
        val (dx, dy) = if (axes != null) {
            val sx = axes.first.map(rawDx)
            val sy = axes.second.map(rawDy)
            editorState.snapGuides = axes.first.guidesAt(sx) + axes.second.guidesAt(sy)
            sx to sy
        } else {
            rawDx to rawDy
        }
        val ms = editorState.sampleMs
        editorState.editSelected(key = SELECTION_TRANSFORM_KEY) {
            TransformMath.applyPositionDelta(baseScene, start, ms, dx, dy)
        }
    }

    fun beginTwoFinger() {
        val layer = editorState.selected ?: return
        val scene = editorState.scene
        sessionLayer = layer
        sessionScene = scene
        activeSnapAxes = null
        editorState.snapGuides = emptyList()
        sessionMirrorSign = TransformMath.parentMirrorSign(scene, layer, editorState.sampleMs)
        val loc = layer.location
        val sc = layer.scale
        transformState.startSnapshot = TransformSnapshot(
            locationX = loc.getOrElse(0) { 0f },
            locationY = loc.getOrElse(1) { 0f },
            locationZ = loc.getOrElse(2) { 0f },
            scaleX = sc.getOrElse(0) { 1f },
            scaleY = sc.getOrElse(1) { sc.getOrElse(0) { 1f } },
            rotationDeg = layer.rotation,
        )
    }

    fun updateTwoFinger(scaleFactor: Float, rotationDeltaDeg: Float) {
        val start = sessionLayer ?: return
        editorState.snapGuides = emptyList()
        transformState.scaleFactor = scaleFactor
        transformState.cumulativeRotationDeg = rotationDeltaDeg
        editorState.editSelected(key = SELECTION_TRANSFORM_KEY) {
            TransformMath.applyUniformZoomAndRotation(
                startLayer = start,
                scaleFactor = scaleFactor,
                rotationDeltaDeg = rotationDeltaDeg,
                parentMirrorSign = sessionMirrorSign,
            )
        }
    }

    fun commitActiveStep() {
        editorState.snapGuides = emptyList()
        activeSnapAxes = null
        sessionLayer = null
        sessionScene = null
        editorState.endGesture()
    }

    fun finishSession(cancelled: Boolean) {
        editorState.snapGuides = emptyList()
        activeSnapAxes = null
        sessionLayer = null
        sessionScene = null
        if (cancelled) {
            editorState.cancelGesture(SELECTION_TRANSFORM_KEY)
        }
        editorState.endGesture()
        transformState.reset()
    }
}
