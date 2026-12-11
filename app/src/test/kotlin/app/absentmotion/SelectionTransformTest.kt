package app.absentmotion

import androidx.compose.ui.geometry.Offset
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.ui.editor.selection.GestureMode
import app.absentmotion.ui.editor.selection.PointerSample
import app.absentmotion.ui.editor.selection.SelectionQuad
import app.absentmotion.ui.editor.selection.TransformGestureCallbacks
import app.absentmotion.ui.editor.selection.TransformGestureProcessor
import app.absentmotion.ui.editor.selection.TransformMath
import app.absentmotion.ui.editor.selection.TransformState
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionTransformTest {

    private fun testScene(layer: Layer): Scene =
        Scene.create("TransformTest", 1080, 1920, 30, 0xFF000000.toInt()).add(layer)

    private fun shapeLayer(
        id: Long = 10L,
        x: Float = 540f,
        y: Float = 960f,
        sx: Float = 1f,
        sy: Float = 1f,
        rotDeg: Float = 0f,
        halfW: Float = 150f,
        halfH: Float = 100f,
    ): Layer = Layer(
        XmlNode("shape", linkedMapOf("id" to "$id", "label" to "Box", "startTime" to "0", "endTime" to "2000", "s" to ".rect")),
    )
        .withTransform("location", x, y, 0f)
        .withTransform("scale", sx, sy)
        .withRotation(rotDeg)
        .withProp("size", "vec2", halfW, halfH)

    private class Harness(
        val quad: SelectionQuad,
        var cornerCenter: Offset? = null,
        var cornerRadius: Float = 32f,
    ) {
        val state = TransformState()
        var positionMoves = 0
        var lastPositionDelta: Offset = Offset.Zero
        var twoFingerUpdates = 0
        var lastScaleFactor: Float = 1f
        var lastRotationDeg: Float = 0f
        var commits = 0
        var completes = 0
        var taps = 0

        val processor = TransformGestureProcessor(
            state = state,
            callbacks = object : TransformGestureCallbacks {
                override fun isOnCornerControl(position: Offset): Boolean {
                    val c = cornerCenter ?: return false
                    return (position - c).getDistance() <= cornerRadius
                }

                override fun isInsideCentralArea(position: Offset): Boolean =
                    quad.contains(position)

                override fun canStartTwoFinger(p1: Offset, p2: Offset): Boolean {
                    val pad = 28f
                    val mid = (p1 + p2) / 2f
                    return quad.contains(p1, pad) || quad.contains(p2, pad) || quad.contains(mid, pad)
                }

                override fun onPositionBegin() {}

                override fun onPositionDrag(totalDelta: Offset) {
                    positionMoves++
                    lastPositionDelta = totalDelta
                }

                override fun onTwoFingerBegin() {}

                override fun onTwoFingerTransform(scaleFactor: Float, rotationDeltaDeg: Float) {
                    twoFingerUpdates++
                    lastScaleFactor = scaleFactor
                    lastRotationDeg = rotationDeltaDeg
                }

                override fun onCommitCurrentTransform() {
                    commits++
                }

                override fun onSingleTap(position: Offset) {
                    taps++
                }

                override fun onSessionComplete(cancelled: Boolean) {
                    completes++
                }
            },
        )
    }

    @Test
    fun pinchZoomChangesUniformScaleOnlyAndLocksPosition() {
        val start = shapeLayer(x = 500f, y = 700f, sx = 1.5f, sy = 1.5f, rotDeg = 25f)
        val transformed = TransformMath.applyUniformZoomAndRotation(
            startLayer = start,
            scaleFactor = 2.0f,
            rotationDeltaDeg = 0f,
        )
        assertEquals(500f, transformed.location[0], 1e-3f)
        assertEquals(700f, transformed.location[1], 1e-3f)
        assertEquals(3.0f, transformed.scale[0], 1e-3f)
        assertEquals(3.0f, transformed.scale[1], 1e-3f)
        assertEquals(25f, transformed.rotation, 1e-3f)
    }

    @Test
    fun uniformScalePreservesNonSquareAndFlippedAspectRatiosWithoutStretching() {
        val (sx1, sy1) = TransformMath.computeUniformScale(-1.6f, 0.8f, 2.5f)
        assertEquals(-4.0f, sx1, 1e-3f)
        assertEquals(2.0f, sy1, 1e-3f)
        assertEquals(abs(sx1) / abs(sy1), 2.0f, 1e-4f)

        // Clamping at max bound preserves original aspect ratio too
        val (sxMax, syMax) = TransformMath.computeUniformScale(2.0f, 1.0f, 100f)
        assertEquals(50f, sxMax, 1e-3f)
        assertEquals(25f, syMax, 1e-3f)
        assertEquals(sxMax / syMax, 2.0f, 1e-4f)
    }

    @Test
    fun twoFingerSimultaneousZoomRotateAndTranslateLocksPositionCompletely() {
        val quad = SelectionQuad(Offset(100f, 100f), Offset(300f, 100f), Offset(300f, 300f), Offset(100f, 300f))
        val h = Harness(quad)

        // Finger 1 & 2 down at distance 100 horizontally
        h.processor.onPointerBatch(
            listOf(PointerSample(1L, Offset(150f, 200f), true)),
            touchSlop = 16f,
        )
        h.processor.onPointerBatch(
            listOf(
                PointerSample(1L, Offset(150f, 200f), true),
                PointerSample(2L, Offset(250f, 200f), true),
            ),
            touchSlop = 16f,
        )
        assertEquals(GestureMode.TwoFingerTransform, h.state.mode)

        // Move BOTH fingers right by +400px while expanding distance 2x and rotating 90deg clockwise
        h.processor.onPointerBatch(
            listOf(
                PointerSample(1L, Offset(600f, 100f), true),
                PointerSample(2L, Offset(600f, 300f), true),
            ),
            touchSlop = 16f,
        )

        assertEquals(0, h.positionMoves)
        assertEquals(1, h.twoFingerUpdates)
        assertEquals(2.0f, h.lastScaleFactor, 1e-3f)
        assertEquals(90.0f, h.lastRotationDeg, 1e-3f)
    }

    @Test
    fun continuousRotationAcross360DegreesWithoutWrapJump() {
        val quad = SelectionQuad(Offset(0f, 0f), Offset(400f, 0f), Offset(400f, 400f), Offset(0f, 400f))
        val h = Harness(quad)
        val center = Offset(200f, 200f)
        fun fingerAt(deg: Float): Offset {
            val r = Math.toRadians(deg.toDouble())
            return center + Offset((cos(r) * 100.0).toFloat(), (sin(r) * 100.0).toFloat())
        }

        h.processor.onPointerBatch(
            listOf(
                PointerSample(1L, center, true),
                PointerSample(2L, fingerAt(0f), true),
            ),
            touchSlop = 16f,
        )
        // Step through 450 degrees in 45-degree increments (crossing 180 and 360)
        for (deg in 45..450 step 45) {
            h.processor.onPointerBatch(
                listOf(
                    PointerSample(1L, center, true),
                    PointerSample(2L, fingerAt(deg.toFloat()), true),
                ),
                touchSlop = 16f,
            )
        }
        assertEquals(450f, h.lastRotationDeg, 1e-2f)
        assertEquals(0, h.positionMoves)
    }

    @Test
    fun liftingOneFingerLocksGestureUntilAllPointersReleased() {
        val quad = SelectionQuad(Offset(100f, 100f), Offset(300f, 100f), Offset(300f, 300f), Offset(100f, 300f))
        val h = Harness(quad)

        // Start 2-finger gesture
        h.processor.onPointerBatch(
            listOf(
                PointerSample(1L, Offset(150f, 200f), true),
                PointerSample(2L, Offset(250f, 200f), true),
            ),
            touchSlop = 16f,
        )
        h.processor.onPointerBatch(
            listOf(
                PointerSample(1L, Offset(140f, 200f), true),
                PointerSample(2L, Offset(260f, 200f), true),
            ),
            touchSlop = 16f,
        )
        assertEquals(GestureMode.TwoFingerTransform, h.state.mode)

        // Lift finger 2 while finger 1 stays down
        h.processor.onPointerBatch(
            listOf(
                PointerSample(1L, Offset(140f, 200f), true),
                PointerSample(2L, Offset(260f, 200f), false),
            ),
            touchSlop = 16f,
        )
        assertEquals(GestureMode.LockedUntilAllReleased, h.state.mode)
        assertEquals(1, h.commits)

        // Dragging remaining finger 1 across the screen MUST NOT trigger Position drag or transform
        h.processor.onPointerBatch(
            listOf(PointerSample(1L, Offset(450f, 550f), true)),
            touchSlop = 16f,
        )
        assertEquals(GestureMode.LockedUntilAllReleased, h.state.mode)
        assertEquals(0, h.positionMoves)

        // Releasing ALL fingers resets state to Idle
        h.processor.onPointerBatch(
            listOf(PointerSample(1L, Offset(450f, 550f), false)),
            touchSlop = 16f,
        )
        assertEquals(GestureMode.Idle, h.state.mode)

        // Fresh pointer down inside central area CAN now perform single-finger Position drag
        h.processor.onPointerBatch(listOf(PointerSample(3L, Offset(200f, 200f), true)), touchSlop = 16f)
        h.processor.onPointerBatch(listOf(PointerSample(3L, Offset(260f, 240f), true)), touchSlop = 16f)
        assertEquals(GestureMode.CentralPosition, h.state.mode)
        assertEquals(1, h.positionMoves)
        assertEquals(Offset(60f, 40f), h.lastPositionDelta)
    }

    @Test
    fun singleFingerCentralDragChangesOnlyPosition() {
        val start = shapeLayer(x = 300f, y = 400f, sx = 1.4f, sy = 1.4f, rotDeg = 37f)
        val scene = testScene(start)
        val moved = TransformMath.applyPositionDelta(scene, start, 0, 120f, -85f)

        assertEquals(420f, moved.location[0], 1e-3f)
        assertEquals(315f, moved.location[1], 1e-3f)
        assertEquals(1.4f, moved.scale[0], 1e-3f)
        assertEquals(1.4f, moved.scale[1], 1e-3f)
        assertEquals(37f, moved.rotation, 1e-3f)
    }

    @Test
    fun addingSecondFingerDuringActivePositionDragDoesNotSwitchModes() {
        val quad = SelectionQuad(Offset(100f, 100f), Offset(300f, 100f), Offset(300f, 300f), Offset(100f, 300f))
        val h = Harness(quad)

        h.processor.onPointerBatch(listOf(PointerSample(1L, Offset(200f, 200f), true)), touchSlop = 16f)
        h.processor.onPointerBatch(listOf(PointerSample(1L, Offset(250f, 200f), true)), touchSlop = 16f)
        assertEquals(GestureMode.CentralPosition, h.state.mode)

        // Second finger touches down mid-drag
        h.processor.onPointerBatch(
            listOf(
                PointerSample(1L, Offset(280f, 210f), true),
                PointerSample(2L, Offset(150f, 150f), true),
            ),
            touchSlop = 16f,
        )
        assertEquals(GestureMode.CentralPosition, h.state.mode)
        assertEquals(0, h.twoFingerUpdates)
        assertEquals(Offset(80f, 10f), h.lastPositionDelta)
    }

    @Test
    fun singleFingerDragOutsideCentralAreaDoesNotMoveObject() {
        val quad = SelectionQuad(Offset(100f, 100f), Offset(300f, 100f), Offset(300f, 300f), Offset(100f, 300f))
        val h = Harness(quad)

        h.processor.onPointerBatch(listOf(PointerSample(1L, Offset(20f, 20f), true)), touchSlop = 16f)
        h.processor.onPointerBatch(listOf(PointerSample(1L, Offset(90f, 90f), true)), touchSlop = 16f)
        assertEquals(0, h.positionMoves)
        assertEquals(0, h.twoFingerUpdates)
        assertEquals(GestureMode.LockedUntilAllReleased, h.state.mode)
    }

    @Test
    fun cornerControlTouchDoesNotTriggerCentralDrag() {
        val quad = SelectionQuad(Offset(100f, 100f), Offset(300f, 100f), Offset(300f, 300f), Offset(100f, 300f))
        val h = Harness(quad, cornerCenter = Offset(100f, 100f), cornerRadius = 32f)

        h.processor.onPointerBatch(listOf(PointerSample(1L, Offset(108f, 108f), true)), touchSlop = 16f)
        h.processor.onPointerBatch(listOf(PointerSample(1L, Offset(160f, 160f), true)), touchSlop = 16f)
        assertEquals(GestureMode.LockedUntilAllReleased, h.state.mode)
        assertEquals(0, h.positionMoves)
    }

    @Test
    fun selectionQuadRemainsAlignedAfterRepeatedZoomAndRotationAcrossLayerTypes() {
        val textLayer = Layer(
            XmlNode("text", linkedMapOf("id" to "20", "label" to "Title", "startTime" to "0", "endTime" to "2000", "wrapWidth" to "300")),
            childrenOnly = Unit,
        )
        val imageLayer = shapeLayer(id = 10L, x = 540f, y = 960f, sx = 1f, sy = 1f, rotDeg = 0f, halfW = 100f, halfH = 50f)
        val rotatedScaled = TransformMath.applyUniformZoomAndRotation(imageLayer, scaleFactor = 2f, rotationDeltaDeg = 90f)
        val scene = testScene(rotatedScaled)

        val rawQuad = TransformMath.computeLayerQuad(scene, 10L, 0)
        assertNotNull(rawQuad)
        val sq = SelectionQuad.fromSceneQuad(rawQuad, scale = 1f, offset = Offset.Zero)!!

        // At 90deg clockwise and 2x scale: local (-200, -100) rotated +90deg -> (100, -200)? Wait:
        // halfW=100, halfH=50, 2x => 200 x 100 half-extents => total width=400, height=200 rotated 90deg => 200x400
        assertEquals(540f, sq.center.x, 1e-2f)
        assertEquals(960f, sq.center.y, 1e-2f)
        val edge0 = hypot(sq.topRight.x - sq.topLeft.x, sq.topRight.y - sq.topLeft.y)
        val edge1 = hypot(sq.bottomRight.x - sq.topRight.x, sq.bottomRight.y - sq.topRight.y)
        assertEquals(400f, edge0, 1e-2f)
        assertEquals(200f, edge1, 1e-2f)
        assertTrue(sq.contains(Offset(540f, 960f)))
        assertFalse(sq.contains(Offset(100f, 100f)))

        // Verify text layer quad also computes cleanly
        val textScene = Scene.create("TextScene", 1080, 1920, 30, 0xFF000000.toInt()).add(
            textLayer.withTransform("location", 300f, 400f, 0f).withRotation(45f),
        )
        val textQuad = SelectionQuad.fromSceneQuad(TransformMath.computeLayerQuad(textScene, 20L, 0), 1f, Offset.Zero)
        assertNotNull(textQuad)
        assertEquals(300f, textQuad!!.center.x, 1e-2f)
        assertEquals(400f, textQuad.center.y, 1e-2f)
    }

    @Test
    fun noOpTwoFingerTransformDoesNotMutateOrAddKeyframes() {
        val start = shapeLayer(x = 300f, y = 400f, sx = 1.5f, sy = 1.5f, rotDeg = 20f)
        val unchanged = TransformMath.applyUniformZoomAndRotation(start, scaleFactor = 1.0f, rotationDeltaDeg = 0.0f)
        assertEquals(start.node, unchanged.node)
    }

    @Test
    fun threeDTiltAndZRotationProducesProjectedSelectionQuad() {
        val tilted = shapeLayer(id = 30L, x = 540f, y = 960f, sx = 1f, sy = 1f, rotDeg = 45f, halfW = 150f, halfH = 100f)
            .withTilt(35f, -20f)
        val scene = testScene(tilted)
        val rawQuad = TransformMath.computeLayerQuad(scene, 30L, 0)
        assertNotNull(rawQuad)
        val sq = SelectionQuad.fromSceneQuad(rawQuad, scale = 1f, offset = Offset.Zero)
        assertNotNull(sq)
        assertEquals(540f, sq!!.center.x, 10f)
        assertEquals(960f, sq.center.y, 10f)
    }

    private fun Layer(node: XmlNode, childrenOnly: Unit): Layer = Layer(node)
}
