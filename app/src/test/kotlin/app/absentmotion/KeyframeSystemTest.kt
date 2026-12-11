package app.absentmotion

import app.absentmotion.editor.LiveRecording
import app.absentmotion.editor.RecordedSample
import app.absentmotion.editor.navigationStops
import app.absentmotion.editor.simplifyRecording
import app.absentmotion.editor.withWorldLocation
import app.absentmotion.engine.NativeEngine
import app.absentmotion.model.CameraFov
import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.MotionSlot
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.formatFloats
import app.absentmotion.model.isKeyframed
import app.absentmotion.model.keyframes
import app.absentmotion.model.withAnimation
import app.absentmotion.model.withKeyframes
import app.absentmotion.model.withKeyframesMoved
import app.absentmotion.model.withValueAt
import app.absentmotion.ui.editor.selection.TransformMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyframeSystemTest {

    private fun shapeLayer(id: Long = 10L): Layer = Layer(
        XmlNode("shape", linkedMapOf("id" to "$id", "label" to "Box", "startTime" to "0", "endTime" to "2000", "s" to ".rect")),
    )
        .withTransform("location", 540f, 960f, 0f)
        .withTransform("scale", 1f, 1f)
        .withRotation(0f)

    private fun testScene(vararg layers: Layer): Scene =
        layers.fold(Scene.create("KeyframeTest", 1080, 1920, 30, 0xFF000000.toInt())) { acc, l -> acc.add(l) }

    @Test
    fun autoKeyframingGeneratesNewKeyframesWhenPlayheadMoves() {
        var layer = shapeLayer()
            .at(0, 30)
            .withKeyframeToggled(PropRef.Location, "540,960,0")
            .withKeyframeToggled(PropRef.Scale, "1,1")
            .withKeyframeToggled(PropRef.Rotation, "0")

        assertEquals(1, layer.keyframes(PropRef.Location).size)

        // Move playhead to 1000ms and modify location/scale/rotation without toggling add-keyframe
        layer = layer.at(1000, 30)
            .withTransform("location", 700f, 820f, 0f)
            .withTransform("scale", 1.5f, 1.5f)
            .withRotation(45f)

        assertEquals(2, layer.keyframes(PropRef.Location).size)
        assertEquals(2, layer.keyframes(PropRef.Scale).size)
        assertEquals(2, layer.keyframes(PropRef.Rotation).size)
        assertEquals(700f, layer.at(1000, 30).location[0], 1e-3f)
        assertEquals(820f, layer.at(1000, 30).location[1], 1e-3f)
        assertEquals(1.5f, layer.at(1000, 30).scale[0], 1e-3f)
        assertEquals(45f, layer.at(1000, 30).rotation, 1e-3f)

        // Move to 2000ms and modify again
        layer = layer.at(2000, 30).withTransform("location", 900f, 600f, 0f)
        assertEquals(3, layer.keyframes(PropRef.Location).size)
        assertEquals(listOf(0, 1000, 2000), layer.keyframeTimes(includeGenerated = false))
    }

    @Test
    fun samePositionUpdatesReplaceExistingKeyframeWithoutDuplicates() {
        var layer = shapeLayer()
            .at(0, 30)
            .withKeyframeToggled(PropRef.Location, "540,960,0")

        // Move to frame 10 (~333ms -> t=0.16666667f, formatted as 0.166667 in XML)
        val ms = 333
        layer = layer.at(ms, 30).withTransform("location", 600f, 900f, 0f)
        assertEquals(2, layer.keyframes(PropRef.Location).size)

        // Modify repeatedly at exact same frame while preserving easing
        layer = layer.at(ms, 30).withEasing(PropRef.Location, app.absentmotion.model.Easing("cubicBezier", listOf(0.2f, 0f, 0.8f, 1f)))
        val easedAtMs = layer.at(ms, 30).keyframes(PropRef.Location)[1].e

        repeat(10) { idx ->
            layer = layer.at(ms, 30).withTransform("location", 610f + idx * 5f, 910f + idx * 3f, 0f)
        }
        val keys = layer.keyframes(PropRef.Location)
        assertEquals(2, keys.size)
        assertEquals(655f, layer.at(ms, 30).location[0], 1e-3f)
        assertEquals(937f, layer.at(ms, 30).location[1], 1e-3f)
        assertEquals(easedAtMs, keys[1].e)

        // Legacy duplicate keyframes inside same snap window collapse cleanly on next edit
        val baseLoc = layer.element(PropRef.Location)!!
        val duplicated = baseLoc.withKeyframes(
            baseLoc.keyframes + baseLoc.keyframes[1].copy(t = baseLoc.keyframes[1].t + 1e-6f, v = "999,999,0"),
        )
        val deduped = duplicated.withValueAt(layer.at(ms, 30).t, formatFloats(floatArrayOf(777f, 888f, 0f)), layer.at(ms, 30).snap)
        assertEquals(2, deduped.keyframes.size)
        assertEquals(777f, deduped.keyframes[1].v.split(',')[0].toFloat(), 1e-3f)
    }

    @Test
    fun continuousMultiFrameLiveRecordingCapturesCurvedTrajectoryAndTwoFingerBackToStart() {
        var scene = testScene(shapeLayer())
        val rec = LiveRecording(scene, key = "selection-transform", overwrite = false)

        // Frame 1..10 circular/curved finger trajectory using live currentLayer updates
        for (frame in 1..10) {
            val ms = scene.frameStart(frame)
            val dx = frame * 18f
            val dy = sin(frame / 10.0 * PI).toFloat() * 60f
            val next = scene.update(10L, ms) { cur ->
                scene.withWorldLocation(cur, ms) { _, _ -> (540f + dx) to (960f + dy) }
            }
            val captured = rec.capture(scene, next, frame, fresh = setOf(10L))
            assertTrue("Expected capture to succeed on frame $frame", captured)
            scene = rec.render(next, simplify = false)
        }

        val finalized = rec.render(scene, simplify = true)
        val locKeys = finalized.layer(10L)!!.keyframes(PropRef.Location)
        assertTrue("Expected dense smooth trajectory, got ${locKeys.size} keys", locKeys.size >= 5)

        // Two-finger scale & rotation returning cleanly back to 1.0x scale mid-gesture
        val start = shapeLayer().at(0, 30).withKeyframeToggled(PropRef.Scale, "1,1")
        val zoomedOut = TransformMath.applyUniformZoomAndRotation(
            startLayer = start,
            scaleFactor = 1.6f,
            rotationDeltaDeg = 30f,
            targetLayer = start.at(500, 30),
            applyScale = true,
            applyRotation = true,
        )
        assertEquals(1.6f, zoomedOut.at(500, 30).scale[0], 1e-3f)
        val returnedToOne = TransformMath.applyUniformZoomAndRotation(
            startLayer = start,
            scaleFactor = 1.0f,
            rotationDeltaDeg = 45f,
            targetLayer = zoomedOut.at(1000, 30),
            applyScale = true,
            applyRotation = true,
        )
        assertEquals(1.0f, returnedToOne.at(1000, 30).scale[0], 1e-3f)
        assertEquals(3, returnedToOne.keyframes(PropRef.Scale).size)

        // RDP simplification preserves fine curve detail
        val samples = (0..10).map { f ->
            val v = formatFloats(floatArrayOf(f * 10f, sin(f * 0.6f) * 2f, 0f))
            RecordedSample(f, f / 60f, v, f / 60f - 1e-4f, f / 60f + 1e-4f)
        }
        val simplified = simplifyRecording(samples, 0.15f)
        assertTrue(simplified.size > 4)
    }

    @Test
    fun engineEasingCurvesAreAccurateAndSmooth() {
        // Bounce hits apex at (length*(1+b)/2, 1-b)
        val bounce = "bounce 0.3 0.8"
        assertEquals(0f, NativeEngine.ease(bounce, 0f), 1e-4f)
        assertEquals(1f, NativeEngine.ease(bounce, 1f), 1e-4f)
        assertEquals(0.2f, NativeEngine.ease(bounce, 0.27f), 1e-3f)

        // Elastic hits dipValue at min(1, 2*half)
        val elastic = "elastic 0.25 1 0.5 1"
        assertEquals(0f, NativeEngine.ease(elastic, 0f), 1e-4f)
        assertEquals(1f, NativeEngine.ease(elastic, 1f), 1e-4f)
        val expectedDip = 1f - 1f * (1f - 0.5f).pow(1f + 15f * 0.25f)
        assertEquals(expectedDip, NativeEngine.ease(elastic, 0.5f), 1e-3f)

        // Step produces discrete plateaus before length and finishes at 1
        val step = "step 0.25 0"
        assertEquals(0f, NativeEngine.ease(step, 0.1f), 1e-4f)
        assertEquals(1f / 3f, NativeEngine.ease(step, 0.3f), 1e-3f)
        assertEquals(1f, NativeEngine.ease(step, 1f), 1e-4f)

        // Cyclic matches period and crest (5 parameters: period, sharpness, crest, floor, unused)
        val cyclic = "cyclic 0.5 0 0.5 0.2 0"
        assertEquals(0.2f, NativeEngine.ease(cyclic, 0f), 1e-3f)
        assertEquals(1.0f, NativeEngine.ease(cyclic, 0.25f), 1e-3f)
        assertEquals(0.2f, NativeEngine.ease(cyclic, 0.499f), 1e-3f)

        // ElasticStep & Random stay finite and smooth
        for (i in 0..20) {
            val u = i / 20f
            assertTrue(NativeEngine.ease("elasticStep 0.2 0.5", u).isFinite())
            assertTrue(NativeEngine.ease("random 0.5 0.5 0.5 0.5 0.5 0", u).isFinite())
        }

        // Reverse prefix mirrors around (0.5, 0.5)
        val revBounce = NativeEngine.ease("reverse $bounce", 0.73f)
        assertEquals(1f - NativeEngine.ease(bounce, 0.27f), revBounce, 1e-4f)
    }

    @Test
    fun kButtonFilterShowsOnlyAnimationAndTransformKeyframesAndMovesOnlyThem() {
        var rich = shapeLayer()
            .at(400, 30).withKeyframeToggled(PropRef.Location, "540,960,0")
            .at(1200, 30).withTransform("location", 700f, 960f, 0f)
            .at(800, 30).withKeyframeToggled(PropRef.Rotation, "0")
            .at(600, 30).withKeyframeToggled(PropRef.Opacity, "1")
            .at(900, 30).withKeyframeToggled(PropRef.FillColor, "#ffffffff")

        // Add an ungenerated Effect with keyframe at 700ms and shape property keyframe at 1100ms
        val fxNode = XmlNode(
            "effect",
            linkedMapOf("id" to "absent.blur", "hidden" to "false"),
            listOf(
                XmlNode("property", linkedMapOf("name" to "strength", "type" to "float"))
                    .withKeyframes(listOf(Keyframe(0.35f, "10.0"))),
            ),
        )
        val propNode = XmlNode("property", linkedMapOf("name" to "cornerRadius", "type" to "float"))
            .withKeyframes(listOf(Keyframe(0.55f, "20.0")))
        rich = rich.copy(node = rich.node.copy(children = rich.node.children + fxNode + propNode))

        // Add Animation In ("blur": generates Fade keyframes on opacity gen="in" at 0..500 AND blur effect gen="in" at 0..500)
        val scene = testScene(rich).withAnimation(10L, MotionSlot.In, "blur", 500)
        val animated = scene.layer(10L)!!

        val filtered = animated.animationAndTransformKeyframeTimes()

        // Animation keyframes (0, 500) and Transform keyframes (400, 800, 1200) MUST be visible
        assertTrue(0 in filtered)
        assertTrue(500 in filtered)
        assertTrue(400 in filtered)
        assertTrue(800 in filtered)
        assertTrue(1200 in filtered)

        // Manual Opacity (600), FillColor (900), regular Effect (700), shape property (1100) MUST be hidden
        assertFalse(600 in filtered)
        assertFalse(700 in filtered)
        assertFalse(900 in filtered)
        assertFalse(1100 in filtered)

        // Also test camera FOV included in Transform filter
        val cam = Layer(
            XmlNode("camera", linkedMapOf("id" to "20", "label" to "Cam", "startTime" to "0", "endTime" to "2000")),
        ).at(1000, 30).withKeyframeToggled(CameraFov, "60")
        assertEquals(listOf(1000), cam.animationAndTransformKeyframeTimes())

        // Dragging a keyframe at 600ms -> 1500ms with K filter ON:
        // Put BOTH a Transform Scale keyframe AND the existing hidden manual Opacity keyframe at 600ms
        val sharedLayer = animated.at(600, 30).withKeyframeToggled(PropRef.Scale, "1,1")
            .at(600, 30).withTransform("scale", 2f, 2f)
        val fromFrame = scene.frameAt(600)
        val toFrame = scene.frameAt(1500)
        val movedFiltered = sharedLayer.withKeyframesMoved(fromFrame, toFrame, scene, animationAndTransformOnly = true)

        // Scale moved from fromFrame (600ms) -> toFrame (~1500ms), while hidden manual Opacity at fromFrame stayed on fromFrame!
        val movedFrames = movedFiltered.animationAndTransformKeyframeTimes().map { scene.frameAt(it) }
        assertTrue(toFrame in movedFrames)
        assertFalse(fromFrame in movedFrames)
        assertTrue(fromFrame in movedFiltered.keyframes(PropRef.Opacity).filter { it.gen == null }.map { scene.frameAt(movedFiltered.timeOf(it.t)) })

        // navigationStops with animationAndTransformOnly excludes hidden frames
        val stops = scene.navigationStops(animated, animationAndTransformOnly = true)
        assertFalse(scene.frameAt(600) in stops)
        assertFalse(scene.frameAt(700) in stops)
        assertFalse(scene.frameAt(900) in stops)
        assertTrue(scene.frameAt(400) in stops)
        assertTrue(scene.frameAt(500) in stops)
    }
}
