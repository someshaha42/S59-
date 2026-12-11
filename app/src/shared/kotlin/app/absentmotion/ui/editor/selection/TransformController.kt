package app.absentmotion.ui.editor.selection

import androidx.compose.ui.geometry.Offset
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.chain
import app.absentmotion.editor.place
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
     * Unchanged properties are left untouched so pinching alone does not create spurious
     * rotation keyframes and rotating alone does not create spurious scale keyframes.
     */
    fun applyUniformZoomAndRotation(
        startLayer: Layer,
        scaleFactor: Float,
        rotationDeltaDeg: Float,
        parentMirrorSign: Float = 1f,
        targetLayer: Layer = startLayer,
        applyScale: Boolean = abs(scaleFactor - 1f) >= 1e-4f,
        applyRotation: Boolean = abs(rotationDeltaDeg) >= 1e-3f,
    ): Layer {
        var result = targetLayer
        if (applyScale) {
            val sc = startLayer.scale
            val sx0 = sc.getOrElse(0) { 1f }
            val sy0 = sc.getOrElse(1) { sx0 }
            val (newSx, newSy) = computeUniformScale(sx0, sy0, scaleFactor)
            result = result.withTransform("scale", newSx, newSy)
        }
        if (applyRotation) {
            val newRot = startLayer.rotation + rotationDeltaDeg * parentMirrorSign
            result = result.withRotation(newRot)
        }
        return result
    }

    /**
     * Computes the exact transformed layer quad `[x0, y0, x1, y1, x2, y2, x3, y3]` in scene coordinates
     * matching `NativeEngine.layerQuad` (including 3D X/Y/Z perspective rotation) for zero-lag SelectionFrame alignment.
     */
    fun computeLayerQuad(scene: Scene, layerId: Long, timeMs: Int): FloatArray? {
        val layer = scene.layerAt(layerId, timeMs) ?: return null
        val (w, h) = layerSize(layer)
        val hw = w / 2f
        val hh = h / 2f
        val matrix = computeLayerMatrixValues(scene, layer, timeMs)
        val pts = floatArrayOf(-hw, -hh, hw, -hh, hw, hh, -hw, hh)
        mapProjectivePoints(matrix, pts)
        return pts
    }

    /**
     * Computes a 3x3 row-major projective matrix (compatible with `android.graphics.Matrix.setValues`)
     * applying pivot, scale, 3D X/Y tilt + Z rotation (`Rz(rot) * Ry(-tiltY) * Rx(-tiltX)`),
     * translation, recursive parent transforms, and perspective projection.
     */
    fun computeLayerMatrixValues(doc: Scene, layer: Layer, timeMs: Int): FloatArray {
        val (w, h) = layerSize(layer)
        val hw = w / 2f
        val hh = h / 2f
        val world = computeWorld4x4(doc, layer, timeMs)
        val ox = world[3]
        val oy = world[7]
        val r20 = world[8]
        val r21 = world[9]
        if (abs(r20) < 1e-6f && abs(r21) < 1e-6f) {
            return floatArrayOf(
                world[0], world[1], ox,
                world[4], world[5], oy,
                0f, 0f, 1f,
            )
        }
        val maxDz = abs(r20) * hw + abs(r21) * hh
        val focal = maxOf(maxOf(doc.width.toFloat(), doc.height.toFloat()) * 1.4f, maxDz * 1.35f, 1f)
        val k0 = r20 / focal
        val k1 = r21 / focal
        return floatArrayOf(
            world[0] + ox * k0, world[1] + ox * k1, ox,
            world[4] + oy * k0, world[5] + oy * k1, oy,
            k0, k1, 1f,
        )
    }

    private fun mapProjectivePoints(m: FloatArray, pts: FloatArray) {
        var i = 0
        while (i + 1 < pts.size) {
            val x = pts[i]
            val y = pts[i + 1]
            val w = m[6] * x + m[7] * y + m[8]
            val invW = if (abs(w) > 1e-5f) 1f / w else 1f / 1e-5f
            pts[i] = (m[0] * x + m[1] * y + m[2]) * invW
            pts[i + 1] = (m[3] * x + m[4] * y + m[5]) * invW
            i += 2
        }
    }

    internal fun layerSize(layer: Layer): Pair<Float, Float> {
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

    private fun computeWorld4x4(doc: Scene, layer: Layer, timeMs: Int, depth: Int = 0): FloatArray {
        val local = local4x4(layer)
        val parentId = layer.node["parent"]?.toLongOrNull()
        if (parentId != null && parentId != 0L && parentId != layer.id && depth < 16) {
            val parent = doc.layerAt(parentId, timeMs)
            if (parent != null) {
                return mul4x4(computeWorld4x4(doc, parent, timeMs, depth + 1), local)
            }
        }
        return local
    }

    private fun local4x4(layer: Layer): FloatArray {
        val loc = layer.location
        val piv = layer.pivot
        val sc = layer.scale
        val sx = sc.getOrElse(0) { 1f }
        val sy = sc.getOrElse(1) { sx }
        val lx = loc.getOrElse(0) { 0f }
        val ly = loc.getOrElse(1) { 0f }
        val lz = loc.getOrElse(2) { 0f }
        val px = piv.getOrElse(0) { 0f }
        val py = piv.getOrElse(1) { 0f }
        val pz = piv.getOrElse(2) { 0f }
        val tilt = layer.tilt
        val rx = -tilt.getOrElse(0) { 0f } * (PI / 180.0)
        val ry = -tilt.getOrElse(1) { 0f } * (PI / 180.0)
        val rz = layer.rotation * (PI / 180.0)

        val cx = cos(rx).toFloat()
        val sxR = sin(rx).toFloat()
        val cy = cos(ry).toFloat()
        val syR = sin(ry).toFloat()
        val cz = cos(rz).toFloat()
        val szR = sin(rz).toFloat()

        // R = Rz(rot) * Ry(-tiltY) * Rx(-tiltX)
        // Ry * Rx:
        // [ cy,  syR*sxR, syR*cx ]
        // [ 0,   cx,     -sxR    ]
        // [ -syR, cy*sxR, cy*cx  ]
        val m00 = cy
        val m01 = syR * sxR
        val m02 = syR * cx
        val m10 = 0f
        val m11 = cx
        val m12 = -sxR
        val m20 = -syR
        val m21 = cy * sxR
        val m22 = cy * cx

        // Rz * (Ry * Rx)
        val r00 = cz * m00 - szR * m10
        val r01 = cz * m01 - szR * m11
        val r02 = cz * m02 - szR * m12
        val r10 = szR * m00 + cz * m10
        val r11 = szR * m01 + cz * m11
        val r12 = szR * m02 + cz * m12
        val r20 = m20
        val r21 = m21
        val r22 = m22

        // Apply S(sx, sy, 1) * T(-px, -py, -pz) on the right, T(lx, ly, lz) on the left
        val a00 = r00 * sx
        val a01 = r01 * sy
        val a02 = r02
        val a10 = r10 * sx
        val a11 = r11 * sy
        val a12 = r12
        val a20 = r20 * sx
        val a21 = r21 * sy
        val a22 = r22

        return floatArrayOf(
            a00, a01, a02, lx - a00 * px - a01 * py - a02 * pz,
            a10, a11, a12, ly - a10 * px - a11 * py - a12 * pz,
            a20, a21, a22, lz - a20 * px - a21 * py - a22 * pz,
            0f, 0f, 0f, 1f,
        )
    }

    private fun mul4x4(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (row in 0..3) {
            val r = row * 4
            for (col in 0..3) {
                out[r + col] = a[r] * b[col] +
                    a[r + 1] * b[4 + col] +
                    a[r + 2] * b[8 + col] +
                    a[r + 3] * b[12 + col]
            }
        }
        return out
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
    private var sessionStartWorldX: Float = 0f
    private var sessionStartWorldY: Float = 0f
    private var hasMovedInSession: Boolean = false
    private var hasScaledInSession: Boolean = false
    private var hasRotatedInSession: Boolean = false
    private var activeSnapAxes: Pair<SnapAxis, SnapAxis>? = null

    fun beginPosition(snapAxes: Pair<SnapAxis, SnapAxis>? = null) {
        val layer = editorState.selected ?: return
        val scene = editorState.scene
        sessionLayer = layer
        sessionScene = scene
        val world = scene.place(layer, editorState.sampleMs)
        sessionStartWorldX = world.x
        sessionStartWorldY = world.y
        hasMovedInSession = false
        hasScaledInSession = false
        hasRotatedInSession = false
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
        if (sessionLayer == null) return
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
        if (abs(dx) >= 1e-4f || abs(dy) >= 1e-4f) hasMovedInSession = true
        if (!hasMovedInSession) return
        val ms = editorState.sampleMs
        val targetX = sessionStartWorldX + dx
        val targetY = sessionStartWorldY + dy
        editorState.editSelected(key = SELECTION_TRANSFORM_KEY) { currentLayer ->
            editorState.scene.withWorldLocation(currentLayer, ms) { _, _ -> targetX to targetY }
        }
    }

    fun beginTwoFinger() {
        val layer = editorState.selected ?: return
        val scene = editorState.scene
        sessionLayer = layer
        sessionScene = scene
        activeSnapAxes = null
        hasMovedInSession = false
        hasScaledInSession = false
        hasRotatedInSession = false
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
        if (abs(scaleFactor - 1f) >= 1e-4f) hasScaledInSession = true
        if (abs(rotationDeltaDeg) >= 1e-3f) hasRotatedInSession = true
        if (!hasScaledInSession && !hasRotatedInSession) return
        val applyScale = hasScaledInSession
        val applyRotation = hasRotatedInSession
        editorState.editSelected(key = SELECTION_TRANSFORM_KEY) { currentLayer ->
            TransformMath.applyUniformZoomAndRotation(
                startLayer = start,
                scaleFactor = scaleFactor,
                rotationDeltaDeg = rotationDeltaDeg,
                parentMirrorSign = sessionMirrorSign,
                targetLayer = currentLayer,
                applyScale = applyScale,
                applyRotation = applyRotation,
            )
        }
    }

    fun commitActiveStep() {
        editorState.snapGuides = emptyList()
        activeSnapAxes = null
        hasMovedInSession = false
        hasScaledInSession = false
        hasRotatedInSession = false
        sessionLayer = null
        sessionScene = null
        editorState.endGesture()
    }

    fun finishSession(cancelled: Boolean) {
        editorState.snapGuides = emptyList()
        activeSnapAxes = null
        hasMovedInSession = false
        hasScaledInSession = false
        hasRotatedInSession = false
        sessionLayer = null
        sessionScene = null
        if (cancelled) {
            editorState.cancelGesture(SELECTION_TRANSFORM_KEY)
        }
        editorState.endGesture()
        transformState.reset()
    }
}
