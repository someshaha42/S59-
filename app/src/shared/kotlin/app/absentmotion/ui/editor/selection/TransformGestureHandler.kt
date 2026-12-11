package app.absentmotion.ui.editor.selection

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.positionChanged

/**
 * Minimal pointer representation enabling pure-Kotlin JVM testing of the gesture state machine.
 */
data class PointerSample(
    val id: Long,
    val position: Offset,
    val pressed: Boolean,
)

/**
 * Callbacks invoked by [TransformGestureProcessor] for hit testing and transform application.
 */
interface TransformGestureCallbacks {
    fun isOnCornerControl(position: Offset): Boolean
    fun isInsideCentralArea(position: Offset): Boolean
    fun canStartTwoFinger(p1: Offset, p2: Offset): Boolean
    fun onPositionBegin()
    fun onPositionDrag(totalDelta: Offset)
    fun onTwoFingerBegin()
    fun onTwoFingerTransform(scaleFactor: Float, rotationDeltaDeg: Float)
    fun onCommitCurrentTransform()
    fun onSingleTap(position: Offset)
    fun onSessionComplete(cancelled: Boolean)
}

/**
 * Pure Kotlin gesture state machine implementing InShot-inspired transform exclusivity and pointer locking:
 * - Single-finger drag starting in the central interior area moves Position ONLY.
 * - Two-finger pinch/rotate applies Uniform Zoom + 360° Rotation simultaneously with Position LOCKED.
 * - Releasing one finger from a two-finger gesture locks out all movement until ALL pointers release.
 * - Corner controls are excluded so they remain completely independent.
 */
class TransformGestureProcessor(
    val state: TransformState,
    private val callbacks: TransformGestureCallbacks,
) {
    private var hadActiveTransform = false
    private var committedOnLock = false

    fun onPointerBatch(
        pointers: List<PointerSample>,
        touchSlop: Float,
        externallyCancelled: Boolean = false,
    ): Boolean {
        val pressed = pointers.filter { it.pressed }
        if (pressed.isEmpty()) {
            val shouldTap = !hadActiveTransform &&
                !state.movedPastSlop &&
                state.maxFingerCount == 1 &&
                (state.mode == GestureMode.PendingSingle || state.mode == GestureMode.PendingOutside)
            val tapAt = state.downPosition
            if (hadActiveTransform && !committedOnLock) {
                callbacks.onSessionComplete(cancelled = externallyCancelled)
            } else {
                if (externallyCancelled && committedOnLock) {
                    callbacks.onSessionComplete(cancelled = true)
                } else {
                    state.reset()
                }
            }
            hadActiveTransform = false
            committedOnLock = false
            if (shouldTap && !externallyCancelled) {
                callbacks.onSingleTap(tapAt)
            }
            return false
        }

        state.maxFingerCount = maxOf(state.maxFingerCount, pressed.size)

        when (state.mode) {
            GestureMode.LockedUntilAllReleased -> {
                // Intentionally ignore remaining finger(s) until ALL pointers are released.
                return hadActiveTransform
            }

            GestureMode.TwoFingerTransform -> {
                val p1 = pressed.firstOrNull { it.id == state.primaryPointerId }
                val p2 = pressed.firstOrNull { it.id == state.secondaryPointerId }
                if (p1 == null || p2 == null || pressed.size < 2) {
                    // One finger lifted: lock immediately so remaining finger CANNOT convert into Position drag.
                    state.mode = GestureMode.LockedUntilAllReleased
                    committedOnLock = true
                    callbacks.onCommitCurrentTransform()
                    return true
                }
                val currentVec = p2.position - p1.position
                val currentDist = currentVec.getDistance()
                val scaleFactor = if (currentDist > 0.5f) {
                    (currentDist / state.initialFingerDistance).coerceAtLeast(0.01f)
                } else {
                    state.scaleFactor
                }
                if (currentDist >= MIN_ROTATION_SPAN_PX && state.prevFingerVector.getDistance() >= MIN_ROTATION_SPAN_PX) {
                    val stepDeg = TransformMath.angleDeltaDegrees(state.prevFingerVector, currentVec)
                    state.cumulativeRotationDeg += stepDeg
                    state.prevFingerVector = currentVec
                }
                callbacks.onTwoFingerTransform(scaleFactor, state.cumulativeRotationDeg)
                return true
            }

            GestureMode.CentralPosition -> {
                // Do not switch gesture modes if an extra finger touches down while dragging.
                val primary = pressed.firstOrNull { it.id == state.primaryPointerId }
                if (primary == null) {
                    state.mode = GestureMode.LockedUntilAllReleased
                    committedOnLock = true
                    callbacks.onCommitCurrentTransform()
                    return true
                }
                callbacks.onPositionDrag(primary.position - state.downPosition)
                return true
            }

            GestureMode.Idle -> {
                hadActiveTransform = false
                committedOnLock = false
                if (pressed.size == 1) {
                    val p = pressed[0]
                    state.primaryPointerId = p.id
                    state.downPosition = p.position
                    state.mode = when {
                        callbacks.isOnCornerControl(p.position) -> GestureMode.LockedUntilAllReleased
                        callbacks.isInsideCentralArea(p.position) -> GestureMode.PendingSingle
                        else -> GestureMode.PendingOutside
                    }
                } else {
                    tryStartTwoFinger(pressed[0], pressed[1])
                }
                return false
            }

            GestureMode.PendingSingle, GestureMode.PendingOutside -> {
                if (pressed.size >= 2) {
                    val p1 = pressed.firstOrNull { it.id == state.primaryPointerId } ?: pressed[0]
                    val p2 = pressed.firstOrNull { it.id != p1.id } ?: pressed[1]
                    if (tryStartTwoFinger(p1, p2)) {
                        return true
                    }
                    return false
                }
                val p = pressed.firstOrNull { it.id == state.primaryPointerId } ?: pressed[0]
                if ((p.position - state.downPosition).getDistance() > touchSlop) {
                    state.movedPastSlop = true
                    if (state.mode == GestureMode.PendingSingle) {
                        state.mode = GestureMode.CentralPosition
                        hadActiveTransform = true
                        callbacks.onPositionBegin()
                        callbacks.onPositionDrag(p.position - state.downPosition)
                        return true
                    } else {
                        // Single-finger drag outside central area must NOT move the selected object.
                        state.mode = GestureMode.LockedUntilAllReleased
                    }
                }
                return false
            }
        }
    }

    private fun tryStartTwoFinger(p1: PointerSample, p2: PointerSample): Boolean {
        if (!callbacks.canStartTwoFinger(p1.position, p2.position)) {
            state.mode = GestureMode.PendingOutside
            return false
        }
        val vec = p2.position - p1.position
        state.primaryPointerId = p1.id
        state.secondaryPointerId = p2.id
        state.initialFingerDistance = vec.getDistance().coerceAtLeast(MIN_SPAN_PX)
        state.prevFingerVector = vec
        state.cumulativeRotationDeg = 0f
        state.scaleFactor = 1f
        state.movedPastSlop = true
        state.mode = GestureMode.TwoFingerTransform
        hadActiveTransform = true
        callbacks.onTwoFingerBegin()
        return true
    }

    companion object {
        private const val MIN_SPAN_PX = 8f
        private const val MIN_ROTATION_SPAN_PX = 4f
    }
}

/**
 * Bridges Compose [AwaitPointerEventScope] into [TransformGestureProcessor] for an active selection gesture.
 */
internal suspend fun AwaitPointerEventScope.runSelectionTransformGesture(
    initialEvent: PointerEvent,
    processor: TransformGestureProcessor,
) {
    val slop = viewConfiguration.touchSlop
    var shouldConsume = false
    for (batch in initialEvent.toSampleBatches()) {
        shouldConsume = processor.onPointerBatch(
            pointers = batch,
            touchSlop = slop,
        ) || shouldConsume
    }
    if (shouldConsume) {
        initialEvent.changes.forEach { if (it.positionChanged()) it.consume() }
    }

    while (true) {
        val event = awaitPointerEvent()
        val cancelled = event.changes.none { it.pressed } && event.changes.any { it.isConsumed }
        val batches = event.toSampleBatches()
        shouldConsume = false
        batches.forEachIndexed { index, batch ->
            val isFinalBatch = index == batches.lastIndex
            shouldConsume = processor.onPointerBatch(
                pointers = batch,
                touchSlop = slop,
                externallyCancelled = isFinalBatch && cancelled,
            ) || shouldConsume
        }
        if (shouldConsume) {
            event.changes.forEach { if (it.positionChanged()) it.consume() }
        }
        if (event.changes.none { it.pressed }) break
    }
}

private fun PointerEvent.toSamples(): List<PointerSample> =
    changes.map { PointerSample(id = it.id.value, position = it.position, pressed = it.pressed) }

internal fun PointerEvent.toSampleBatches(): List<List<PointerSample>> {
    val timestamps = changes.flatMap { change -> change.historical.map { it.uptimeMillis } }
        .distinct()
        .sorted()
    if (timestamps.isEmpty()) return listOf(toSamples())
    val batches = ArrayList<List<PointerSample>>(timestamps.size + 1)
    for (ts in timestamps) {
        val batch = changes.mapNotNull { change ->
            val wasPressed = change.previousPressed || change.historical.isNotEmpty()
            if (!wasPressed) return@mapNotNull null
            val hist = change.historical.lastOrNull { it.uptimeMillis <= ts }
            PointerSample(
                id = change.id.value,
                position = hist?.position ?: change.previousPosition,
                pressed = true,
            )
        }
        if (batch.isNotEmpty()) batches.add(batch)
    }
    batches.add(toSamples())
    return batches
}
