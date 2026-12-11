package app.absentmotion.ui.editor.selection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Exclusive gesture modes for the InShot-inspired Selection & Transform engine.
 */
enum class GestureMode {
    /** No active gesture; awaiting a fresh pointer-down sequence. */
    Idle,

    /** Single finger touched inside the selected object's central interior area; within touch slop. */
    PendingSingle,

    /** Single finger touched outside the selected object; cannot trigger position movement. */
    PendingOutside,

    /** Locked to single-finger Position movement only; zoom and rotation are unchanged. */
    CentralPosition,

    /** Locked to two-finger Uniform Zoom + 360° Rotation; position translation is completely disabled. */
    TwoFingerTransform,

    /**
     * Locked after a finger lifts from a multi-finger gesture (or when touching a corner control).
     * Remaining fingers are ignored until ALL active pointers have been released.
     */
    LockedUntilAllReleased,
}

/**
 * Immutable snapshot of an object's transform parameters at the start of a gesture.
 */
data class TransformSnapshot(
    val locationX: Float,
    val locationY: Float,
    val locationZ: Float,
    val scaleX: Float,
    val scaleY: Float,
    val rotationDeg: Float,
)

/**
 * Transformed rectangular bounds of the selected canvas object in screen coordinates.
 */
data class SelectionQuad(
    val topLeft: Offset,
    val topRight: Offset,
    val bottomRight: Offset,
    val bottomLeft: Offset,
) {
    val corners: List<Offset>
        get() = listOf(topLeft, topRight, bottomRight, bottomLeft)

    val center: Offset
        get() = (topLeft + bottomRight) / 2f

    /**
     * Returns true if [point] lies inside this transformed quad (or within [paddingPx] of its edges).
     */
    fun contains(point: Offset, paddingPx: Float = 0f): Boolean {
        val pts = corners
        var sign = 0
        var inside = true
        for (i in 0..3) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val cross = (b.x - a.x) * (point.y - a.y) - (b.y - a.y) * (point.x - a.x)
            val s = if (cross > 0f) 1 else if (cross < 0f) -1 else 0
            if (s != 0) {
                if (sign != 0 && s != sign) {
                    inside = false
                    break
                }
                sign = s
            }
        }
        if (inside) return true
        if (paddingPx <= 0f) return false
        for (i in 0..3) {
            if (distanceToSegment(point, pts[i], pts[(i + 1) % 4]) <= paddingPx) return true
        }
        return false
    }

    companion object {
        fun fromSceneQuad(quad: FloatArray?, scale: Float, offset: Offset): SelectionQuad? {
            if (quad == null || quad.size < 8) return null
            val pts = List(4) { i ->
                val x = quad[2 * i]
                val y = quad[2 * i + 1]
                if (!x.isFinite() || !y.isFinite()) return null
                Offset(x * scale + offset.x, y * scale + offset.y)
            }
            return SelectionQuad(pts[0], pts[1], pts[2], pts[3])
        }
    }
}

/**
 * Descriptor for an independent corner control touch target on the Selection Frame.
 */
data class SelectionCornerControl(
    val id: String,
    val cornerIndex: Int,
    val contentDescription: String,
    val touchRadiusPx: Float,
    val onClick: () -> Unit,
)

/**
 * Observable gesture and transform tracking state for a single selection interaction session.
 */
class TransformState {
    var mode by mutableStateOf(GestureMode.Idle)
    var scaleFactor by mutableFloatStateOf(1f)
    var cumulativeRotationDeg by mutableFloatStateOf(0f)

    internal var primaryPointerId: Long? = null
    internal var secondaryPointerId: Long? = null
    internal var downPosition: Offset = Offset.Zero
    internal var initialFingerDistance: Float = 1f
    internal var prevFingerVector: Offset = Offset.Zero
    internal var maxFingerCount: Int = 0
    internal var movedPastSlop: Boolean = false
    internal var startSnapshot: TransformSnapshot? = null

    val isTransforming: Boolean
        get() = mode == GestureMode.CentralPosition || mode == GestureMode.TwoFingerTransform

    fun reset() {
        mode = GestureMode.Idle
        scaleFactor = 1f
        cumulativeRotationDeg = 0f
        primaryPointerId = null
        secondaryPointerId = null
        downPosition = Offset.Zero
        initialFingerDistance = 1f
        prevFingerVector = Offset.Zero
        maxFingerCount = 0
        movedPastSlop = false
        startSnapshot = null
    }
}

private fun distanceToSegment(p: Offset, a: Offset, b: Offset): Float {
    val abx = b.x - a.x
    val aby = b.y - a.y
    val lenSq = abx * abx + aby * aby
    if (lenSq < 1e-6f) return hypot(p.x - a.x, p.y - a.y)
    val t = (((p.x - a.x) * abx + (p.y - a.y) * aby) / lenSq).coerceIn(0f, 1f)
    val projX = a.x + abx * t
    val projY = a.y + aby * t
    return hypot(p.x - projX, p.y - projY)
}

internal fun FloatArray?.sameQuadValues(other: FloatArray?): Boolean =
    if (this == null || other == null) this === other
    else size == other.size && indices.all { abs(this[it] - other[it]) < 1e-4f }
