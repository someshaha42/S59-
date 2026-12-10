package app.absentmotion.media

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import app.absentmotion.ai.AudioCopy
import app.absentmotion.library.openableUri
import app.absentmotion.platform.PlatformFeatures
import app.absentmotion.platform.intOr
import app.absentmotion.platform.numberOf
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.roundToInt

internal fun mediaVersion(context: Context, uri: String): String? = if (PlatformFeatures.desktop) {
    runCatching {
        val file = File(java.net.URI(uri))
        if (file.isFile) "${file.length()}:${file.lastModified()}" else null
    }.getOrNull()
} else fileVersion(context.contentResolver, Uri.parse(uri))

private fun videoTrack(extractor: MediaExtractor): Pair<Int, MediaFormat> =
    (0 until extractor.trackCount).map { it to extractor.getTrackFormat(it) }
        .first { it.second.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }

internal fun visibleSize(format: MediaFormat): Pair<Int, Int> {
    val width = format.getInteger(MediaFormat.KEY_WIDTH)
    val height = format.getInteger(MediaFormat.KEY_HEIGHT)
    if (!format.containsKey("crop-right") || !format.containsKey("crop-bottom")) return width to height
    return (format.getInteger("crop-right") - format.intOr("crop-left", 0) + 1) to
        (format.getInteger("crop-bottom") - format.intOr("crop-top", 0) + 1)
}

internal class VideoPlan(val width: Int, val height: Int, val fps: Int, val open: () -> MediaCodec)

private const val END_SLACK_US = 500_000L

internal fun transcode(
    context: Context,
    uri: String,
    out: File,
    cancelled: () -> Boolean,
    plan: (visibleWidth: Int, visibleHeight: Int, fps: Int) -> VideoPlan,
    rotation: Int = 0,
    sound: AudioCopy? = null,
    startUs: Long = 0,
    endUs: Long = Long.MAX_VALUE,
    progress: (Float) -> Unit,
    hold: () -> Boolean = { false },
): Boolean {
    val extractor = MediaExtractor()
    var decoder: MediaCodec? = null
    var encoder: MediaCodec? = null
    var gl: TranscodeGl? = null
    var frames: SurfaceTexture? = null
    var decoderSurface: Surface? = null
    var muxer: MediaMuxer? = null
    val thread = HandlerThread("am-transcode-frames").apply { start() }
    try {
        extractor.setDataSource(context, Uri.parse(openableUri(uri)), null)
        val (track, format) = videoTrack(extractor)
        extractor.selectTrack(track)
        if (startUs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val firstUs = if (startUs > 0 && endUs != Long.MAX_VALUE) shownFrom(extractor, startUs, endUs) else startUs
        val (visibleWidth, visibleHeight) = visibleSize(format)
        val fps = (if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) format.numberOf(MediaFormat.KEY_FRAME_RATE)?.toFloat() ?: 30f else 30f).roundToInt().coerceIn(1, 120)
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        val spanUs = if (durationUs > 0) min(endUs, durationUs) - startUs else 0L
        val target = plan(visibleWidth, visibleHeight, fps)
        val gapUs = if (target.fps < fps) 1_000_000L / target.fps else 0L
        encoder = target.open()
        gl = TranscodeGl(encoder.createInputSurface(), target.width, target.height)
        val available = Semaphore(0)
        frames = SurfaceTexture(gl.texture).apply { setOnFrameAvailableListener({ available.release() }, Handler(thread.looper)) }
        decoderSurface = Surface(frames)
        format.setInteger(MediaFormat.KEY_ROTATION, 0)
        format.requestSdr()
        decoder = openDecoder(format, decoderSurface)
        encoder.start()
        muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        if (rotation != 0) muxer.setOrientationHint(rotation)
        var nextUs = Long.MIN_VALUE / 2
        val info = MediaCodec.BufferInfo()
        val matrix = FloatArray(16)
        var inputDone = false
        var decodeDone = false
        var muxTrack = -1
        var encoded = false
        var heard = System.nanoTime()
        fun drain(wait: Boolean): Boolean {
            var quiet = System.nanoTime()
            while (true) {
                val index = encoder.dequeueOutputBuffer(info, if (wait) 10_000 else 0)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        muxTrack = muxer.addTrack(encoder.outputFormat)
                        sound?.format?.let { sound.track = muxer.addTrack(it) }
                        muxer.start()
                        quiet = System.nanoTime()
                    }
                    index >= 0 -> {
                        quiet = System.nanoTime()
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && muxTrack >= 0) {
                            muxer.writeSampleData(muxTrack, encoder.getOutputBuffer(index)!!, info)
                            sound?.copyUntil(muxer, info.presentationTimeUs)
                        }
                        encoder.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { encoded = true; return true }
                    }
                    else -> if (!wait) return false else {
                        if (cancelled()) return false
                        check(System.nanoTime() - quiet < TimeUnit.SECONDS.toNanos(10)) { "the encoder did not finish transcoding" }
                    }
                }
            }
        }
        while (!decodeDone) {
            if (cancelled()) return false
            if (hold()) heard = System.nanoTime()
            if (!inputDone) {
                val index = decoder.dequeueInputBuffer(5_000)
                if (index >= 0) {
                    val pastEnd = endUs != Long.MAX_VALUE && extractor.sampleTime > endUs + END_SLACK_US
                    val size = if (pastEnd) -1 else extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                    if (size < 0) { decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                    else { decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0); extractor.advance() }
                }
            }
            val index = decoder.dequeueOutputBuffer(info, 5_000)
            if (index < 0) check(System.nanoTime() - heard < TimeUnit.SECONDS.toNanos(10)) { "the decoder stopped transcoding" }
            else {
                heard = System.nanoTime()
                val pts = info.presentationTimeUs
                val shown = info.size > 0 && (startUs <= 0 || pts >= firstUs) && pts < endUs && (gapUs == 0L || pts + 2_000 >= nextUs)
                if (shown && gapUs > 0) nextUs = if (pts - nextUs > gapUs) pts + gapUs else nextUs + gapUs
                decodeDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                decoder.releaseOutputBuffer(index, shown)
                if (shown) {
                    check(available.tryAcquire(2, TimeUnit.SECONDS)) { "the decoder did not deliver frame $pts" }
                    frames.updateTexImage()
                    frames.getTransformMatrix(matrix)
                    gl.draw(matrix, (pts - startUs).coerceAtLeast(0) * 1000)
                    if (spanUs > 0) progress(((pts - startUs).toFloat() / spanUs).coerceIn(0f, 0.99f))
                }
                if (decodeDone) encoder.signalEndOfInputStream()
            }
            drain(false)
        }
        if (!encoded && !drain(true)) return false
        if (muxTrack >= 0) sound?.copyUntil(muxer, Long.MAX_VALUE)
        muxer.stop()
        return true
    } finally {
        runCatching { decoder?.stop() }; decoder?.release()
        decoderSurface?.release()
        frames?.release()
        gl?.close()
        runCatching { encoder?.stop() }; encoder?.release()
        runCatching { muxer?.release() }
        extractor.release()
        thread.quitSafely()
    }
}

internal fun transcodeJoined(
    context: Context,
    inputs: List<Pair<String, Int>>,
    startsUs: LongArray,
    out: File,
    width: Int,
    height: Int,
    sound: AudioCopy?,
    cancelled: () -> Boolean,
    open: () -> MediaCodec,
    progress: (Float) -> Unit,
): Boolean {
    var encoder: MediaCodec? = null
    var gl: TranscodeGl? = null
    var frames: SurfaceTexture? = null
    var surface: Surface? = null
    var muxer: MediaMuxer? = null
    val thread = HandlerThread("am-join-frames").apply { start() }
    try {
        encoder = open()
        gl = TranscodeGl(encoder.createInputSurface(), width, height)
        val available = Semaphore(0)
        frames = SurfaceTexture(gl.texture).apply { setOnFrameAvailableListener({ available.release() }, Handler(thread.looper)) }
        surface = Surface(frames)
        encoder.start()
        muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val info = MediaCodec.BufferInfo()
        val matrix = FloatArray(16)
        var muxTrack = -1
        var encoded = false
        val totalUs = startsUs.last().coerceAtLeast(1)
        fun drain(wait: Boolean): Boolean {
            var quiet = System.nanoTime()
            while (true) {
                val index = encoder.dequeueOutputBuffer(info, if (wait) 10_000 else 0)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        muxTrack = muxer.addTrack(encoder.outputFormat)
                        sound?.format?.let { sound.track = muxer.addTrack(it) }
                        muxer.start()
                        quiet = System.nanoTime()
                    }
                    index >= 0 -> {
                        quiet = System.nanoTime()
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && muxTrack >= 0) {
                            muxer.writeSampleData(muxTrack, encoder.getOutputBuffer(index)!!, info)
                            sound?.copyUntil(muxer, info.presentationTimeUs)
                        }
                        encoder.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { encoded = true; return true }
                    }
                    else -> if (!wait) return false else {
                        if (cancelled()) return false
                        check(System.nanoTime() - quiet < TimeUnit.SECONDS.toNanos(10)) { "the encoder did not finish the joined video" }
                    }
                }
            }
        }
        var lastUs = -1L
        for ((index, input) in inputs.withIndex()) {
            val extractor = MediaExtractor()
            var decoder: MediaCodec? = null
            try {
                extractor.setDataSource(context, Uri.parse(openableUri(input.first)), null)
                val (track, format) = videoTrack(extractor)
                extractor.selectTrack(track)
                val (visibleWidth, visibleHeight) = visibleSize(format)
                format.setInteger(MediaFormat.KEY_ROTATION, 0)
                format.requestSdr()
                decoder = openDecoder(format, surface)
                val startUs = maxOf(startsUs[index], lastUs + 1)
                var inputDone = false
                var decodeDone = false
                var heard = System.nanoTime()
                while (!decodeDone) {
                    if (cancelled()) return false
                    if (!inputDone) {
                        val slot = decoder.dequeueInputBuffer(5_000)
                        if (slot >= 0) {
                            val size = extractor.readSampleData(decoder.getInputBuffer(slot)!!, 0)
                            if (size < 0) { decoder.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                            else { decoder.queueInputBuffer(slot, 0, size, extractor.sampleTime, 0); extractor.advance() }
                        }
                    }
                    val slot = decoder.dequeueOutputBuffer(info, 5_000)
                    if (slot < 0) check(System.nanoTime() - heard < TimeUnit.SECONDS.toNanos(10)) { "the decoder stopped making the joined video" }
                    else {
                        heard = System.nanoTime()
                        val at = startUs + info.presentationTimeUs.coerceAtLeast(0)
                        val shown = info.size > 0 && at > lastUs
                        decodeDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        decoder.releaseOutputBuffer(slot, shown)
                        if (shown) {
                            check(available.tryAcquire(2, TimeUnit.SECONDS)) { "the decoder did not deliver frame $at" }
                            frames.updateTexImage()
                            frames.getTransformMatrix(matrix)
                            gl.draw(matrix, at * 1000, input.second, visibleWidth, visibleHeight)
                            lastUs = at
                            progress((at.toFloat() / totalUs).coerceIn(0f, 0.99f))
                        }
                    }
                    drain(false)
                }
            } finally {
                runCatching { decoder?.stop() }; decoder?.release()
                extractor.release()
            }
        }
        check(lastUs >= 0) { "no frames were decoded" }
        encoder.signalEndOfInputStream()
        if (!encoded && !drain(true)) return false
        if (muxTrack >= 0) sound?.copyUntil(muxer, Long.MAX_VALUE)
        muxer.stop()
        return true
    } finally {
        surface?.release()
        frames?.release()
        gl?.close()
        runCatching { encoder?.stop() }; encoder?.release()
        runCatching { muxer?.release() }
        thread.quitSafely()
    }
}

private fun shownFrom(extractor: MediaExtractor, startUs: Long, endUs: Long): Long {
    val first = firstShownUs(generateSequence { extractor.sampleTime.takeIf { it >= 0 && it <= endUs + END_SLACK_US }?.also { extractor.advance() } }, startUs, endUs)
    extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
    return first
}

internal fun firstShownUs(samples: Sequence<Long>, startUs: Long, endUs: Long): Long {
    var before = Long.MIN_VALUE
    for (t in samples) {
        if (t in startUs until endUs) return startUs
        if (t < startUs) before = maxOf(before, t)
    }
    return if (before == Long.MIN_VALUE) startUs else before
}

private class TranscodeGl(private val surface: Surface, private val width: Int, private val height: Int) : Closeable {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var context = EGL14.EGL_NO_CONTEXT
    private var window = EGL14.EGL_NO_SURFACE
    private var program = 0
    var texture = 0
        private set
    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)).position(0) }

    init {
        try {
            check(EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0)) { "EGL is unavailable" }
            val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
            val count = IntArray(1)
            val wanted = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
            )
            check(EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, count, 0) && count[0] > 0) { "no recordable EGL config" }
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            window = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
            check(EGL14.eglMakeCurrent(display, window, window, context)) { "cannot use the EGL surface" }
            program = link(VERTEX, FRAGMENT)
            texture = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    fun draw(matrix: FloatArray, timeNs: Long) {
        paint(matrix, 0, 0, width, height)
        present(timeNs)
    }

    fun draw(matrix: FloatArray, timeNs: Long, turn: Int, sourceWidth: Int, sourceHeight: Int) {
        val turned = turn % 180 != 0
        val w = (if (turned) sourceHeight else sourceWidth).coerceAtLeast(1)
        val h = (if (turned) sourceWidth else sourceHeight).coerceAtLeast(1)
        val scale = min(width.toFloat() / w, height.toFloat() / h)
        val shownWidth = (w * scale).roundToInt().coerceIn(1, width)
        val shownHeight = (h * scale).roundToInt().coerceIn(1, height)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val turning = when (turn) {
            90 -> floatArrayOf(0f, 1f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 1f, 0f, 0f, 1f)
            180 -> floatArrayOf(-1f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
            270 -> floatArrayOf(0f, -1f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)
            else -> null
        }
        paint(
            turning?.let { FloatArray(16).also { out -> android.opengl.Matrix.multiplyMM(out, 0, matrix, 0, it, 0) } } ?: matrix,
            (width - shownWidth) / 2, (height - shownHeight) / 2, shownWidth, shownHeight,
        )
        present(timeNs)
    }

    private fun paint(matrix: FloatArray, x: Int, y: Int, width: Int, height: Int) {
        GLES20.glViewport(x, y, width, height)
        GLES20.glUseProgram(program)
        val corner = GLES20.glGetAttribLocation(program, "corner")
        GLES20.glEnableVertexAttribArray(corner)
        GLES20.glVertexAttribPointer(corner, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "transform"), 1, false, matrix, 0)
        val dx = 0.25f / width
        val dy = 0.25f / height
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "across"), matrix[0] * dx, matrix[1] * dx)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "down"), matrix[4] * dy, matrix[5] * dy)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun present(timeNs: Long) {
        EGLExt.eglPresentationTimeANDROID(display, window, timeNs)
        check(EGL14.eglSwapBuffers(display, window)) { "cannot hand a frame to the encoder" }
    }

    override fun close() {
        if (texture != 0) GLES20.glDeleteTextures(1, intArrayOf(texture), 0)
        if (program != 0) GLES20.glDeleteProgram(program)
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        surface.release()
    }

    private fun link(vertex: String, fragment: String): Int {
        fun shader(type: Int, code: String) = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, code)
            GLES20.glCompileShader(it)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { GLES20.glGetShaderInfoLog(it) }
        }
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, shader(GLES20.GL_VERTEX_SHADER, vertex))
            GLES20.glAttachShader(it, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
            GLES20.glLinkProgram(it)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(it, GLES20.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { GLES20.glGetProgramInfoLog(it) }
        }
    }

    private companion object {
        const val VERTEX = """
attribute vec2 corner;
uniform mat4 transform;
varying vec2 uv;
void main() {
    gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
    uv = (transform * vec4(corner, 0.0, 1.0)).xy;
}
"""
        const val FRAGMENT = """#extension GL_OES_EGL_image_external : require
precision mediump float;
uniform samplerExternalOES frame;
uniform vec2 across;
uniform vec2 down;
varying vec2 uv;
void main() {
    gl_FragColor = 0.25 * (texture2D(frame, uv + across + down) + texture2D(frame, uv + across - down)
        + texture2D(frame, uv - across + down) + texture2D(frame, uv - across - down));
}
"""
    }
}
