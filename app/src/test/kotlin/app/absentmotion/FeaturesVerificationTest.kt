package app.absentmotion

import app.absentmotion.export.AudioFormat
import app.absentmotion.export.BackgroundBlack
import app.absentmotion.export.Container
import app.absentmotion.export.ExportKind
import app.absentmotion.export.ExportSettings
import app.absentmotion.export.Mp3Encoder
import app.absentmotion.export.VideoResolutions
import app.absentmotion.export.defaultSettings
import app.absentmotion.export.fixedFormat
import app.absentmotion.media.pictureLimit
import app.absentmotion.media.pictureSample
import app.absentmotion.model.Layer
import app.absentmotion.model.MotionSlot
import app.absentmotion.model.Scene
import app.absentmotion.model.TransitionKind
import app.absentmotion.model.XmlNode
import app.absentmotion.model.cutBetween
import app.absentmotion.model.formatColor
import app.absentmotion.model.motion
import app.absentmotion.model.parseColor
import app.absentmotion.model.resolveTransitionCuts
import app.absentmotion.model.withTransition
import app.absentmotion.ui.home.DefaultHiddenTools
import app.absentmotion.ui.home.DefaultToolOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeaturesVerificationTest {

    @Test
    fun testDefaultBlackBackgroundAndRemovedBlurFallback() {
        assertEquals(BackgroundBlack, parseColor("blur"))
        assertEquals(BackgroundBlack, parseColor("BLUR"))
        assertEquals(BackgroundBlack, parseColor("#01000000"))
        assertEquals("#ff000000", formatColor(BackgroundBlack))

        val defaultScene = Scene(XmlNode("scene", linkedMapOf("title" to "Default")))
        assertEquals(BackgroundBlack, defaultScene.bgColor)

        val scene = Scene.create("BlackProject", 1080, 1920, 30, BackgroundBlack)
        assertEquals(BackgroundBlack, scene.bgColor)
    }

    @Test
    fun testExportResolutionsAndToolDefaultsAndUncappedImports() {
        assertEquals(listOf(1080, 720), VideoResolutions.map { it.shortSide })
        assertEquals(listOf("trim", "extract"), DefaultToolOrder)
        assertTrue(DefaultHiddenTools.isEmpty())
        assertEquals(16384, pictureLimit(16384, 1080))
        assertEquals(1, pictureSample(8000, Int.MAX_VALUE))
    }

    @Test
    fun testExportDefaultsLockedToMp4AndMp3() {
        val scene = Scene.create("ExportTest", 1080, 1920, 30, 0xFF000000.toInt())
        val videoDefaults = defaultSettings(ExportKind.Video, scene)
        assertEquals(Container.Mp4, videoDefaults.container)

        val audioDefaults = defaultSettings(ExportKind.Audio, scene)
        assertEquals(AudioFormat.Mp3, audioDefaults.audioFormat)

        val fixed = ExportSettings(1080, 30).fixedFormat()
        assertEquals(Container.Mp4, fixed.container)
    }

    @Test
    fun testTransitionBypassSingleClipAndOverlap() {
        val layer1 = Layer(
            XmlNode(
                "shape",
                linkedMapOf("id" to "100", "label" to "Clip1", "startTime" to "0", "endTime" to "1000"),
            ),
        )
        val layer2 = Layer(
            XmlNode(
                "audio",
                linkedMapOf("id" to "200", "label" to "AudioClip", "startTime" to "0", "endTime" to "1000"),
            ),
        )
        val scene = Scene.create("Transitions", 1080, 1920, 30, 0xFF000000.toInt())
            .add(layer1)
            .add(layer2)

        // Single clip transition
        val cutsSingle = scene.resolveTransitionCuts(100L, false, emptySet(), 500)
        assertNotNull(cutsSingle)
        assertTrue(cutsSingle!!.isNotEmpty())

        val resSingle = scene.withTransition(100L, 100L, TransitionKind.CrossDissolve, 500)
        assertNotNull(resSingle.scene.layer(100L)?.motion(MotionSlot.Out))

        // Cut between any clips (even with identical times or non-visual audio)
        val cut = scene.cutBetween(100L, 200L)
        assertNotNull(cut)

        // Multiple selection cuts
        val multiCuts = scene.resolveTransitionCuts(null, true, setOf(100L, 200L), 500)
        assertNotNull(multiCuts)
        assertEquals(1, multiCuts!!.size)

        val resPair = scene.withTransition(100L, 200L, TransitionKind.PushLeft, 400)
        assertNotNull(resPair.scene.layer(100L)?.motion(MotionSlot.Out))
        assertNotNull(resPair.scene.layer(200L)?.motion(MotionSlot.In))
    }

    @Test
    fun testMp3EncoderGeneratesValidMpegFrames() {
        val rate = 44100
        val channels = 2
        val kbps = 128
        val encoder = Mp3Encoder(rate, channels, kbps)

        // 1152 stereo samples = 2304 shorts
        val pcm = ShortArray(1152 * channels) { (Math.sin(it * 0.1) * 16000).toInt().toShort() }
        val encoded = encoder.encode(pcm, 1152)

        assertTrue(encoded.isNotEmpty())
        // MP3 syncword check: first two bytes must start with 0xFF, 0xFB (MPEG-1 Layer III, no CRC)
        assertEquals(0xFF.toByte(), encoded[0])
        assertEquals(0xFB.toByte(), encoded[1])

        val flushed = encoder.flush()
        assertTrue(flushed.isEmpty() || (flushed[0] == 0xFF.toByte() && flushed[1] == 0xFB.toByte()))

        val tag = encoder.tag()
        assertTrue(tag.isNotEmpty())
        assertEquals('I'.code.toByte(), tag[0])
        assertEquals('D'.code.toByte(), tag[1])
        assertEquals('3'.code.toByte(), tag[2])

        encoder.close()
    }
}
