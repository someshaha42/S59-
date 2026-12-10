package app.absentmotion.media

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.HardwareBuffer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal interface DecodedFrame : Closeable {
    val timestamp: Long
    val cropRect: Rect
    val hardwareBuffer: HardwareBuffer?
    val bitmap: Bitmap? get() = null
}

internal interface DecodedFrames : Closeable {
    val surface: Surface
    fun poll(timeoutNanos: Long): DecodedFrame?
    fun drain()
}

internal fun decodedFrames(width: Int, height: Int, count: Int): DecodedFrames =
    SurfaceTextureFrames(width, height, count)

private class BitmapFrame(
    override val timestamp: Long,
    override val cropRect: Rect,
    override val bitmap: Bitmap,
) : DecodedFrame {
    override val hardwareBuffer: HardwareBuffer? get() = null
    override fun close() {
        if (!bitmap.isRecycled) bitmap.recycle()
    }
}

private class SurfaceTextureFrames(width: Int, height: Int, private val count: Int) : DecodedFrames {
    private val srcW = width.coerceAtLeast(1)
    private val srcH = height.coerceAtLeast(1)
    private val scale = min(1f, MAX_DECODED_SIDE.toFloat() / max(srcW, srcH))
    private val outW = (srcW * scale).roundToInt().coerceAtLeast(1)
    private val outH = (srcH * scale).roundToInt().coerceAtLeast(1)

    private val thread = HandlerThread("am-video-gl").apply { start() }
    private val handler = Handler(thread.looper)
    private val frames = LinkedBlockingQueue<DecodedFrame>()
    private val closed = AtomicBoolean(false)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var oesTex = 0
    private var outTex = 0
    private var fbo = 0
    private var program = 0
    private var aPosLoc = -1
    private var aTexLoc = -1
    private var uTexLoc = -1
    private var uTexMatrixLoc = -1
    private lateinit var surfaceTexture: SurfaceTexture
    override lateinit var surface: Surface
        private set

    private val stMatrix = FloatArray(16)
    private val pixelBuf: ByteBuffer = ByteBuffer.allocateDirect(outW * outH * 4).order(ByteOrder.nativeOrder())
    private val quadPos: FloatBuffer = floatBufferOf(
        -1f, -1f,
         1f, -1f,
        -1f,  1f,
         1f,  1f,
    )
    private val quadTex: FloatBuffer = floatBufferOf(
        0f, 1f,
        1f, 1f,
        0f, 0f,
        1f, 0f,
    )

    init {
        var initError: Throwable? = null
        val ready = CountDownLatch(1)
        handler.post {
            try {
                initGl()
            } catch (t: Throwable) {
                initError = t
                releaseGl()
            } finally {
                ready.countDown()
            }
        }
        ready.await()
        initError?.let { err ->
            thread.quitSafely()
            throw err
        }
    }

    private fun initGl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display != EGL14.EGL_NO_DISPLAY) { "EGL display unavailable" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL initialize failed" }

        val configAttribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        check(EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
            "No matching EGL config"
        }
        val config = configs[0]!!

        context = EGL14.eglCreateContext(
            display,
            config,
            EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE),
            0,
        )
        if (context == EGL14.EGL_NO_CONTEXT) {
            context = EGL14.eglCreateContext(
                display,
                config,
                EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
                0,
            )
        }
        check(context != EGL14.EGL_NO_CONTEXT) { "EGL context creation failed" }

        eglSurface = EGL14.eglCreatePbufferSurface(
            display,
            config,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
            0,
        )
        check(eglSurface != EGL14.EGL_NO_SURFACE) { "EGL pbuffer creation failed" }
        check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "EGL makeCurrent failed" }

        val textures = IntArray(2)
        GLES20.glGenTextures(2, textures, 0)
        oesTex = textures[0]
        outTex = textures[1]

        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, outTex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, outW, outH, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)

        val fbos = IntArray(1)
        GLES20.glGenFramebuffers(1, fbos, 0)
        fbo = fbos[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, outTex, 0)
        check(GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) {
            "Video decode FBO incomplete"
        }

        program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        aPosLoc = GLES20.glGetAttribLocation(program, "aPos")
        aTexLoc = GLES20.glGetAttribLocation(program, "aTex")
        uTexLoc = GLES20.glGetUniformLocation(program, "uTex")
        uTexMatrixLoc = GLES20.glGetUniformLocation(program, "uTexMatrix")

        surfaceTexture = SurfaceTexture(oesTex).apply {
            setDefaultBufferSize(srcW, srcH)
            setOnFrameAvailableListener({ st -> onFrame(st) }, handler)
        }
        surface = Surface(surfaceTexture)
    }

    private fun onFrame(st: SurfaceTexture) {
        if (closed.get()) return
        if (EGL14.eglGetCurrentContext() != context) {
            if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) return
        }
        runCatching {
            st.updateTexImage()
            val ts = st.timestamp
            st.getTransformMatrix(stMatrix)

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
            GLES20.glViewport(0, 0, outW, outH)
            GLES20.glUseProgram(program)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
            GLES20.glUniform1i(uTexLoc, 0)
            GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, stMatrix, 0)

            quadPos.position(0)
            GLES20.glEnableVertexAttribArray(aPosLoc)
            GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, quadPos)

            quadTex.position(0)
            GLES20.glEnableVertexAttribArray(aTexLoc)
            GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 0, quadTex)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(aPosLoc)
            GLES20.glDisableVertexAttribArray(aTexLoc)

            pixelBuf.rewind()
            GLES20.glReadPixels(0, 0, outW, outH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixelBuf)
            pixelBuf.rewind()

            val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(pixelBuf)
            while (frames.size >= maxOf(count, 6)) {
                frames.poll()?.close()
            }
            frames.offer(BitmapFrame(ts, Rect(0, 0, outW, outH), bmp))
        }
    }

    override fun poll(timeoutNanos: Long): DecodedFrame? =
        if (timeoutNanos <= 0L) frames.poll() else frames.poll(timeoutNanos, TimeUnit.NANOSECONDS)

    override fun drain() {
        generateSequence { frames.poll() }.forEach { it.close() }
    }

    private fun releaseGl() {
        if (::surface.isInitialized) runCatching { surface.release() }
        if (::surfaceTexture.isInitialized) runCatching {
            surfaceTexture.setOnFrameAvailableListener(null)
            surfaceTexture.release()
        }
        if (program != 0) { GLES20.glDeleteProgram(program); program = 0 }
        if (fbo != 0) { GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0); fbo = 0 }
        if (oesTex != 0 || outTex != 0) {
            GLES20.glDeleteTextures(2, intArrayOf(oesTex, outTex), 0)
            oesTex = 0
            outTex = 0
        }
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) { EGL14.eglDestroySurface(display, eglSurface); eglSurface = EGL14.EGL_NO_SURFACE }
            if (context != EGL14.EGL_NO_CONTEXT) { EGL14.eglDestroyContext(display, context); context = EGL14.EGL_NO_CONTEXT }
            EGL14.eglTerminate(display)
            display = EGL14.EGL_NO_DISPLAY
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val done = CountDownLatch(1)
        val posted = handler.post {
            try { releaseGl() } finally { done.countDown() }
        }
        if (posted) done.await(1500L, TimeUnit.MILLISECONDS)
        thread.quitSafely()
        drain()
    }

    private companion object {
        const val MAX_DECODED_SIDE = 1280

        const val VERTEX_SHADER = """
            attribute vec2 aPos;
            attribute vec2 aTex;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vTexCoord = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;
            }
        """

        const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTex;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uTex, vTexCoord);
            }
        """

        fun floatBufferOf(vararg values: Float): FloatBuffer =
            ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(values)
                position(0)
            }

        fun buildProgram(vsSource: String, fsSource: String): Int {
            val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSource)
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSource)
            val prog = GLES20.glCreateProgram()
            GLES20.glAttachShader(prog, vs)
            GLES20.glAttachShader(prog, fs)
            GLES20.glLinkProgram(prog)
            val status = IntArray(1)
            GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            if (status[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(prog)
                GLES20.glDeleteProgram(prog)
                error("Shader link failed: $log")
            }
            return prog
        }

        fun compileShader(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                error("Shader compile failed: $log")
            }
            return shader
        }
    }
}

internal object NdkImages {
    fun open(width: Int, height: Int, count: Int): Long = 0L
    fun surface(handle: Long): Surface? = null
    fun poll(handle: Long, timeoutMs: Long): Long = 0L
    fun drain(handle: Long) {}
    fun close(handle: Long) {}
    fun timestamp(image: Long): Long = 0L
    fun crop(image: Long, out: IntArray) {}
    fun buffer(image: Long): HardwareBuffer? = null
    fun release(image: Long) {}
}
