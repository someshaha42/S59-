package app.absentmotion.engine

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.HardwareBuffer
import android.view.Surface
import app.absentmotion.model.CROP_ID
import app.absentmotion.model.DrawTool
import app.absentmotion.model.Easing
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaFillMode
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.content
import app.absentmotion.model.cropBox
import app.absentmotion.model.cropIndex
import app.absentmotion.model.effectProperty
import app.absentmotion.model.effects
import app.absentmotion.model.finiteFloat
import app.absentmotion.model.mediaCrop
import app.absentmotion.model.nestedTime
import app.absentmotion.model.strokes
import app.absentmotion.model.textAlign
import app.absentmotion.model.textSize
import app.absentmotion.model.valueAt
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

class NativeEngine(internal val backend: Backend = Backend.GL) : AutoCloseable {
    enum class Backend { GL }

    private var closed = false
    private val nextTargetId = AtomicLong(1L)
    private val targets = ConcurrentHashMap<Long, Surface>()
    private val encoderBlitters = ConcurrentHashMap<Long, EglBitmapBlitter>()
    private val pictures = ConcurrentHashMap<String, Bitmap>()
    private val videoFrames = ConcurrentHashMap<String, Bitmap>()
    private var encoderScratchBitmap: Bitmap? = null
    @Volatile private var scene: Scene? = null
    @Volatile private var cameraView = true
    @Volatile private var accurateBlur = false

    val failed: Boolean get() = closed
    val info: String get() = """{"backend":"gl","displayTiming":true,"device":"Android GLES 3.2/Canvas"}"""

    fun attach(surface: Surface, forEncoder: Boolean): Long {
        val id = nextTargetId.getAndIncrement()
        if (forEncoder) {
            encoderBlitters[id] = EglBitmapBlitter(surface)
        } else {
            targets[id] = surface
        }
        return id
    }

    fun detach(target: Long) {
        targets.remove(target)
        encoderBlitters.remove(target)?.close()
    }

    fun timing(target: Long): String = """{"drawMs":1.0}"""

    fun setScene(xml: String, keepHeld: Boolean = false) {
        scene = runCatching { Scene.parse(xml) }.getOrNull()
    }

    internal fun setScene(node: XmlNode, cache: File?, keepHeld: Boolean = false) {
        scene = Scene(node)
    }

    fun loadEffect(xml: String): String = ""

    fun forgetHeld() {}

    val maxPictureSize: Int get() = 32768

    fun setPicture(uri: String, bitmap: Bitmap?, layerId: Long = 0, crop: Rect? = null): Boolean {
        val key = pictureKey(uri, layerId)
        if (bitmap == null) {
            pictures.remove(key)?.recycle()
            if (layerId == 0L) pictures.remove(uri)?.recycle()
            return true
        }
        if (bitmap.isRecycled) return false
        val copy = runCatching {
            val validCrop = crop?.takeIf {
                it.left >= 0 && it.top >= 0 && it.right <= bitmap.width && it.bottom <= bitmap.height &&
                    it.width() > 0 && it.height() > 0 &&
                    (it.left != 0 || it.top != 0 || it.right != bitmap.width || it.bottom != bitmap.height)
            }
            if (validCrop != null) {
                Bitmap.createBitmap(bitmap, validCrop.left, validCrop.top, validCrop.width(), validCrop.height())
            } else {
                bitmap.copy(Bitmap.Config.ARGB_8888, false)
            }
        }.getOrNull() ?: return false
        pictures.put(key, copy)?.recycle()
        return true
    }

    fun setPicture(
        uri: String,
        buffer: HardwareBuffer,
        layerId: Long = 0,
        opaque: Boolean = true,
        standard: Int = 0,
        range: Int = 0,
        crop: Rect? = null,
    ): Boolean = false

    fun setVideoFrame(
        uri: String,
        bitmap: Bitmap,
        layerId: Long,
        pts: Long,
        crop: Rect? = null,
    ): Boolean {
        if (bitmap.isRecycled) return false
        val copy = runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return false
        videoFrames.put("${pictureKey(uri, layerId)}#$pts", copy)?.recycle()
        return setPicture(uri, bitmap, layerId, crop)
    }

    fun setVideoFrame(
        uri: String,
        buffer: HardwareBuffer,
        layerId: Long,
        pts: Long,
        standard: Int = 0,
        range: Int = 0,
        crop: Rect? = null,
    ): Boolean = false

    fun interpolateVideo(
        uri: String,
        layerId: Long,
        pts: LongArray,
        t: Float,
        method: Int,
        soft: Float,
        blur: Boolean,
        flowParams: FloatArray,
        made: Bitmap?,
    ): Boolean {
        val chosen = if (made != null && !made.isRecycled) made else {
            val pick = if (t < 0.5f) pts.getOrElse(1) { pts.firstOrNull() ?: 0L } else pts.getOrElse(2) { pts.lastOrNull() ?: 0L }
            videoFrames["${pictureKey(uri, layerId)}#$pick"]
        } ?: return true
        return setPicture(uri, chosen, layerId)
    }

    fun moshStart(uri: String, layerId: Long, pts: LongArray, mosh: FloatArray, flow: FloatArray): Int = 0

    fun moshFrame(
        uri: String,
        layerId: Long,
        step: Int,
        bitmap: Bitmap,
        crop: Rect? = null,
    ): Boolean = setPicture(uri, bitmap, layerId, crop)

    fun moshFrame(
        uri: String,
        layerId: Long,
        step: Int,
        buffer: HardwareBuffer,
        standard: Int = 0,
        range: Int = 0,
        crop: Rect? = null,
    ): Boolean = false

    fun videoTrail(uri: String, layerId: Long, shown: Long, tags: LongArray, step: Float): LongArray = LongArray(0)

    fun setTrailBudget(layerMb: Int) {}

    fun videoTrailFrame(
        uri: String,
        layerId: Long,
        tag: Long,
        bitmap: Bitmap,
        crop: Rect? = null,
    ): Boolean = setPicture(uri, bitmap, layerId, crop)

    fun videoTrailFrame(
        uri: String,
        layerId: Long,
        tag: Long,
        buffer: HardwareBuffer,
        standard: Int = 0,
        range: Int = 0,
        crop: Rect? = null,
    ): Boolean = false

    fun renderSceneBitmap(
        width: Int,
        height: Int,
        timeMs: Double,
        scale: Float,
        dx: Float,
        dy: Float,
        background: Int,
        selectedId: Long,
        handles: Int,
        view: PreviewView,
    ): Bitmap? {
        if (width <= 0 || height <= 0) return null
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        drawPreviewToCanvas(Canvas(bmp), timeMs, scale, dx, dy, background, view)
        return bmp
    }

    fun renderScene(
        target: Long,
        timeMs: Double,
        scale: Float,
        dx: Float,
        dy: Float,
        background: Int,
        selectedId: Long,
        handles: Int,
        view: PreviewView,
    ): Int {
        val surface = targets[target] ?: return 1
        if (!surface.isValid) return 1
        val canvas = try {
            surface.lockCanvas(null)
        } catch (_: Throwable) {
            return 1
        } ?: return 1
        try {
            drawPreviewToCanvas(canvas, timeMs, scale, dx, dy, background, view)
        } finally {
            runCatching { surface.unlockCanvasAndPost(canvas) }
        }
        return 0
    }

    private fun drawPreviewToCanvas(
        canvas: Canvas,
        timeMs: Double,
        scale: Float,
        dx: Float,
        dy: Float,
        background: Int,
        view: PreviewView,
    ) {
        canvas.drawColor(background)
        val doc = scene
        if (doc != null) {
            canvas.save()
            canvas.translate(dx, dy)
            canvas.scale(scale, scale)
            drawSceneContent(
                canvas = canvas,
                doc = doc,
                timeMs = timeMs.roundToInt(),
                solo = view.solo,
                soloIds = view.soloIds.toSet(),
                gridSpacing = view.gridSpacing,
                drawBackground = true,
            )
            canvas.restore()
        }
        if (view.guides.isNotEmpty() && doc != null) {
            val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFFF7043.toInt()
                strokeWidth = 2f
            }
            for (g in view.guides) {
                if (g.vertical) {
                    val x = dx + g.at * scale
                    canvas.drawLine(x, 0f, x, canvas.height.toFloat(), guidePaint)
                } else {
                    val y = dy + g.at * scale
                    canvas.drawLine(0f, y, canvas.width.toFloat(), y, guidePaint)
                }
            }
        }
    }

    fun setCameraView(on: Boolean) {
        cameraView = on
    }

    fun setAccurateBlur(on: Boolean) {
        accurateBlur = on
    }

    fun renderFrame(target: Long, timeMs: Double, background: Int, presentTimeNs: Long): Int {
        val blitter = encoderBlitters[target]
        if (blitter != null) {
            val bmp = ensureEncoderBitmap(blitter.width, blitter.height)
            drawFrameToCanvas(Canvas(bmp), bmp.width, bmp.height, timeMs, background)
            workCounter.incrementAndGet()
            return if (blitter.drawBitmap(bmp, presentTimeNs)) 0 else 1
        }
        val surface = targets[target] ?: return 1
        if (!surface.isValid) return 1
        val canvas = try {
            surface.lockCanvas(null)
        } catch (_: Throwable) {
            return 1
        } ?: return 1
        try {
            drawFrameToCanvas(canvas, canvas.width, canvas.height, timeMs, background)
            workCounter.incrementAndGet()
        } finally {
            runCatching { surface.unlockCanvasAndPost(canvas) }
        }
        return 0
    }

    fun renderBuffer(buffer: HardwareBuffer, timeMs: Double, background: Int): Int {
        val w = buffer.width.coerceAtLeast(1)
        val h = buffer.height.coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawFrameToCanvas(Canvas(bmp), w, h, timeMs, background)
        storeBufferBitmap(buffer, bmp)
        workCounter.incrementAndGet()
        return 0
    }

    fun releaseBuffers() {
        encoderScratchBitmap?.recycle()
        encoderScratchBitmap = null
        clearBufferBitmaps()
    }

    fun trim() {}

    val displayTiming: Boolean get() = true
    val openGl: Boolean get() = true

    private fun ensureEncoderBitmap(width: Int, height: Int): Bitmap {
        val existing = encoderScratchBitmap
        if (existing != null && !existing.isRecycled && existing.width == width && existing.height == height) {
            return existing
        }
        existing?.recycle()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            encoderScratchBitmap = it
        }
    }

    private fun drawFrameToCanvas(canvas: Canvas, width: Int, height: Int, timeMs: Double, background: Int) {
        canvas.drawColor(background)
        val doc = scene ?: return
        val sx = width.toFloat() / doc.width.coerceAtLeast(1)
        val sy = height.toFloat() / doc.height.coerceAtLeast(1)
        canvas.save()
        canvas.scale(sx, sy)
        drawSceneContent(canvas, doc, timeMs.roundToInt(), 0, emptySet(), 0f, drawBackground = true)
        canvas.restore()
    }

    fun layerQuad(layerId: Long, timeMs: Double): FloatArray? {
        val doc = scene ?: return null
        val t = timeMs.roundToInt()
        val layer = doc.layerAt(layerId, t) ?: return null
        val (w, h) = layerSize(layer)
        val hw = w / 2f
        val hh = h / 2f
        val matrix = computeLayerMatrix(doc, layer, t)
        val pts = floatArrayOf(-hw, -hh, hw, -hh, hw, hh, -hw, hh)
        matrix.mapPoints(pts)
        return pts
    }

    fun propertyNumbers(layerId: Long, effect: Int, name: String, timeMs: Double): FloatArray? = null

    fun layerMatrix(layerId: Long, timeMs: Double): FloatArray? {
        val doc = scene ?: return null
        val t = timeMs.roundToInt()
        val layer = doc.layerAt(layerId, t) ?: return null
        val matrix = computeLayerMatrix(doc, layer, t)
        val values = FloatArray(9)
        matrix.getValues(values)
        return values + values
    }

    fun layerBounds(layerId: Long, timeMs: Double): FloatArray? {
        val q = layerQuad(layerId, timeMs) ?: return null
        val minX = minOf(q[0], q[2], q[4], q[6])
        val minY = minOf(q[1], q[3], q[5], q[7])
        val maxX = maxOf(q[0], q[2], q[4], q[6])
        val maxY = maxOf(q[1], q[3], q[5], q[7])
        return floatArrayOf(minX, minY, maxX, maxY)
    }

    fun layerOutline(layerId: Long, timeMs: Double): String? = null

    fun hitTest(x: Float, y: Float, timeMs: Double): Long {
        val doc = scene ?: return 0L
        val t = timeMs.roundToInt()
        for (layer in doc.layers.asReversed()) {
            if (!layer.activeAt(t)) continue
            val quad = layerQuad(layer.id, timeMs) ?: continue
            if (pointInQuad(x, y, quad)) return layer.id
        }
        return 0L
    }

    fun still(timeMs: Double, width: Int, height: Int): ByteArray? = renderBitmapBytes(timeMs, width, height)

    fun previewStill(timeMs: Double, width: Int, height: Int, accurateBlur: Boolean): ByteArray? =
        renderBitmapBytes(timeMs, width, height)

    fun shapeIcon(xml: String, size: Int, color: Int): ByteArray? {
        if (size <= 0) return null
        val doc = runCatching { Scene.parse(xml) }.getOrNull()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            val layer = doc?.layers?.firstOrNull()
            if (doc != null && layer != null) {
                val fit = min(size.toFloat() / doc.width.coerceAtLeast(1), size.toFloat() / doc.height.coerceAtLeast(1))
                canvas.save()
                canvas.translate((size - doc.width * fit) / 2f, (size - doc.height * fit) / 2f)
                canvas.scale(fit, fit)
                val at = layer.at(0, doc.fps)
                drawShapeLayer(canvas, at, overrideColor = color)
                canvas.restore()
            } else {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
                val pad = size * 0.18f
                canvas.drawRoundRect(pad, pad, size - pad, size - pad, size * 0.12f, size * 0.12f, paint)
            }
            val out = ByteArray(size * size * 4)
            bmp.copyPixelsToBuffer(ByteBuffer.wrap(out))
            return out
        } finally {
            bmp.recycle()
        }
    }

    override fun close() {
        closed = true
        targets.clear()
        encoderBlitters.values.forEach { runCatching { it.close() } }
        encoderBlitters.clear()
        encoderScratchBitmap?.recycle()
        encoderScratchBitmap = null
        clearBufferBitmaps()
        pictures.values.forEach { it.recycle() }
        pictures.clear()
        videoFrames.values.forEach { it.recycle() }
        videoFrames.clear()
    }

    private fun pictureKey(uri: String, layerId: Long): String = if (layerId == 0L) uri else "$layerId|$uri"

    private fun findPicture(uri: String, layerId: Long): Bitmap? =
        pictures[pictureKey(uri, layerId)] ?: pictures[uri]

    private fun renderBitmapBytes(timeMs: Double, width: Int, height: Int): ByteArray? {
        if (width <= 0 || height <= 0) return null
        val doc = scene ?: return null
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            val sx = width.toFloat() / doc.width.coerceAtLeast(1)
            val sy = height.toFloat() / doc.height.coerceAtLeast(1)
            canvas.save()
            canvas.scale(sx, sy)
            drawSceneContent(canvas, doc, timeMs.roundToInt(), 0, emptySet(), 0f, drawBackground = true)
            canvas.restore()
            val out = ByteArray(width * height * 4)
            bmp.copyPixelsToBuffer(ByteBuffer.wrap(out))
            return out
        } finally {
            bmp.recycle()
        }
    }

    private data class LayerFxState(
        val matrix: Matrix = Matrix(),
        val alphaMul: Float = 1f,
        val exposureStops: Float = 0f,
        val glowIntensity: Float = 0f,
        val blurStrength: Float = 0f,
        val overlayColor: Int? = null,
        val overlayAmount: Float = 0f,
        val wipeStart: Float? = null,
        val wipeAngle: Float = 0f,
        val radialProgress: Float? = null,
        val radialDirection: Float = 0f,
        val radialStart: Float = 0f,
    )

    private fun evaluateLayerEffects(layer: Layer, timeMs: Int): LayerFxState {
        var alphaMul = 1f
        var exposureStops = 0f
        var glowIntensity = 0f
        var blurStrength = 0f
        var overlayColor: Int? = null
        var overlayAmount = 0f
        var wipeStart: Float? = null
        var wipeAngle = 0f
        var radialProgress: Float? = null
        var radialDirection = 0f
        var radialStart = 0f
        val matrix = Matrix()
        val sec = (timeMs - layer.startTime) / 1000.0
        val t = layer.t

        fun XmlNode.num(name: String, default: Float): Float =
            effectProperty(name)?.valueAt(t)?.finiteFloat() ?: default

        for (fx in layer.effects) {
            if (fx["hidden"] == "true") continue
            when (fx["id"]) {
                "absent.pulsesize" -> {
                    val shrink = fx.num("shrink", 0.92f)
                    val grow = fx.num("grow", 1.08f)
                    val freq = fx.num("frequency", 1f)
                    val s = (shrink + (grow - shrink) * (0.5 + 0.5 * sin(2.0 * PI * freq * sec))).toFloat()
                    matrix.preScale(s, s)
                }
                "absent.swing" -> {
                    val a1 = fx.num("angle1", -6f)
                    val a2 = fx.num("angle2", 6f)
                    val freq = fx.num("freq", 2f)
                    val angle = (a1 + (a2 - a1) * (0.5 + 0.5 * sin(2.0 * PI * freq * sec))).toFloat()
                    matrix.preRotate(-angle)
                }
                "absent.oscillate" -> {
                    val angleDeg = fx.num("angle", 90f)
                    val mag = fx.num("magnitude", 20f)
                    val freq = fx.num("frequency", 1f)
                    val disp = (mag * sin(2.0 * PI * freq * sec)).toFloat()
                    val rad = Math.toRadians(angleDeg.toDouble())
                    matrix.preTranslate((disp * cos(rad)).toFloat(), (disp * sin(rad)).toFloat())
                }
                "absent.spin" -> {
                    val rpm = fx.num("rpm", 60f)
                    val angle = ((rpm / 60.0) * 360.0 * sec).toFloat()
                    matrix.preRotate(-angle)
                }
                "absent.autoshake" -> {
                    val mag = fx.num("magnitude", 0f)
                    val freq = fx.num("frequency", 14f)
                    if (mag > 0f) {
                        val dx = (mag * sin(2.0 * PI * freq * sec + 0.7)).toFloat()
                        val dy = (mag * cos(2.0 * PI * freq * 1.13 * sec + 1.9)).toFloat()
                        matrix.preTranslate(dx, dy)
                    }
                }
                "absent.twirl" -> {
                    val strength = fx.num("strength", 0f)
                    if (abs(strength) > 0.001f) {
                        matrix.preRotate(strength * 180f)
                    }
                }
                "absent.glitch" -> {
                    val intensity = fx.num("intensity", 0f)
                    if (intensity > 0f) {
                        val jitter = (intensity * 18f * sin(sec * 73.0)).toFloat()
                        matrix.preTranslate(jitter, 0f)
                    }
                }
                "absent.blur" -> blurStrength = max(blurStrength, fx.num("strength", 0f))
                "absent.directionalblur" -> blurStrength = max(blurStrength, fx.num("blurLength", 0f) * 0.4f)
                "absent.radialblur" -> blurStrength = max(blurStrength, fx.num("zoom", 0f) * 40f)
                "absent.spinblur" -> blurStrength = max(blurStrength, fx.num("sweep", 0f))
                "absent.smear" -> blurStrength = max(blurStrength, fx.num("length", 0f) * 0.15f)
                "absent.dissolve" -> alphaMul *= (1f - fx.num("progress", 0f)).coerceIn(0f, 1f)
                "absent.solid" -> {
                    val amt = fx.num("amount", 0f).coerceIn(0f, 1f)
                    if (amt > 0f) {
                        overlayColor = parseHexColor(fx.effectProperty("color")?.valueAt(t))
                        overlayAmount = amt
                    }
                }
                "absent.exposure" -> exposureStops += fx.num("stops", 0f)
                "absent.lightglow" -> glowIntensity = max(glowIntensity, fx.num("intensity", 0f))
                "absent.wipe" -> {
                    wipeStart = fx.num("start", 0f).coerceIn(0f, 1f)
                    wipeAngle = fx.num("angle", 0f)
                }
                "absent.radialwipe" -> {
                    radialProgress = fx.num("progress", 0f).coerceIn(0f, 360f)
                    radialDirection = fx.num("direction", 0f)
                    radialStart = fx.num("start", 0f)
                }
            }
        }
        return LayerFxState(
            matrix = matrix,
            alphaMul = alphaMul,
            exposureStops = exposureStops,
            glowIntensity = glowIntensity,
            blurStrength = blurStrength,
            overlayColor = overlayColor,
            overlayAmount = overlayAmount,
            wipeStart = wipeStart,
            wipeAngle = wipeAngle,
            radialProgress = radialProgress,
            radialDirection = radialDirection,
            radialStart = radialStart,
        )
    }

    private fun drawSceneContent(
        canvas: Canvas,
        doc: Scene,
        timeMs: Int,
        solo: Int,
        soloIds: Set<Long>,
        gridSpacing: Float,
        drawBackground: Boolean,
        depth: Int = 0,
    ) {
        if (depth > 4) return
        canvas.save()
        canvas.clipRect(0f, 0f, doc.width.toFloat(), doc.height.toFloat())
        if (drawBackground) {
            val bg = doc.bgColor
            if (bg != 0) {
                val bgPaint = Paint().apply { color = bg }
                canvas.drawRect(0f, 0f, doc.width.toFloat(), doc.height.toFloat(), bgPaint)
            }
        }

        for (layer in doc.layers) {
            if (!layer.activeAt(timeMs)) continue
            if (solo != 0 && soloIds.isNotEmpty() && layer.id !in soloIds) continue
            val at = layer.at(timeMs, doc.fps)
            val fx = evaluateLayerEffects(at, timeMs)
            if (fx.alphaMul <= 0.001f) continue
            if (fx.wipeStart != null && fx.wipeStart >= 0.999f) continue
            if (fx.radialProgress != null && fx.radialProgress >= 359.9f) continue

            val matrix = computeLayerMatrix(doc, at, timeMs)
            matrix.preConcat(fx.matrix)
            val (w, h) = layerSize(at)
            val hw = w / 2f
            val hh = h / 2f

            canvas.save()
            canvas.concat(matrix)

            applyFxClips(canvas, fx, hw, hh)

            val needLayer = fx.alphaMul < 0.999f || fx.exposureStops != 0f || fx.glowIntensity > 0f || fx.blurStrength > 0.5f || fx.overlayAmount > 0.001f
            var saveCount = -1
            if (needLayer) {
                val layerPaint = Paint().apply {
                    this.alpha = (fx.alphaMul.coerceIn(0f, 1f) * 255).roundToInt()
                    val lift = if (fx.exposureStops != 0f || fx.glowIntensity > 0f) {
                        val mult = (2f.pow(fx.exposureStops * 0.5f) * (1f + fx.glowIntensity * 0.12f)).coerceIn(0.1f, 6f)
                        val bias = (fx.glowIntensity * 12f).coerceIn(0f, 180f)
                        ColorMatrixColorFilter(
                            ColorMatrix(
                                floatArrayOf(
                                    mult, 0f, 0f, 0f, bias,
                                    0f, mult, 0f, 0f, bias,
                                    0f, 0f, mult, 0f, bias,
                                    0f, 0f, 0f, 1f, 0f,
                                ),
                            ),
                        )
                    } else null
                    if (lift != null) colorFilter = lift
                    if (fx.blurStrength > 0.5f) {
                        runCatching { maskFilter = BlurMaskFilter(fx.blurStrength.coerceAtMost(48f), BlurMaskFilter.Blur.NORMAL) }
                    }
                }
                val bound = max(w, h) * 1.5f + 128f
                saveCount = canvas.saveLayer(-bound, -bound, bound, bound, layerPaint)
            }

            when (layer.kind) {
                "shape", "image", "video" -> drawShapeLayer(canvas, at)
                "drawing" -> drawDrawingLayer(canvas, at)
                "embedScene" -> drawNestedSceneLayer(canvas, at, doc, timeMs, depth)
                "text" -> drawTextLayer(canvas, at)
                "nullobj" -> {
                    val nullAlpha = (at.opacity.coerceIn(0f, 1f) * 153).roundToInt()
                    if (nullAlpha > 0) {
                        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = 0xFFFFFFFF.toInt()
                            this.alpha = nullAlpha
                            style = Paint.Style.STROKE
                            strokeWidth = 2f
                        }
                        canvas.drawRect(-40f, -40f, 40f, 40f, p)
                    }
                }
            }

            if (fx.overlayColor != null && fx.overlayAmount > 0.001f) {
                val ovPaint = Paint().apply {
                    color = fx.overlayColor
                    alpha = (Color.alpha(fx.overlayColor) * fx.overlayAmount.coerceIn(0f, 1f)).roundToInt()
                }
                canvas.drawRect(-hw, -hh, hw, hh, ovPaint)
            }

            if (saveCount != -1) canvas.restoreToCount(saveCount)
            canvas.restore()
        }

        if (gridSpacing > 1f) {
            val gridPaint = Paint().apply {
                color = 0x33FFFFFF
                strokeWidth = 1f
            }
            var x = gridSpacing
            while (x < doc.width) {
                canvas.drawLine(x, 0f, x, doc.height.toFloat(), gridPaint)
                x += gridSpacing
            }
            var y = gridSpacing
            while (y < doc.height) {
                canvas.drawLine(0f, y, doc.width.toFloat(), y, gridPaint)
                y += gridSpacing
            }
        }
        canvas.restore()
    }

    private fun applyFxClips(canvas: Canvas, fx: LayerFxState, hw: Float, hh: Float) {
        val wipe = fx.wipeStart
        if (wipe != null && wipe > 0.001f) {
            val diag = hypot(hw, hh) * 2f + 16f
            val path = Path()
            val rad = Math.toRadians(fx.wipeAngle.toDouble())
            val nx = cos(rad).toFloat()
            val ny = sin(rad).toFloat()
            val tx = -ny
            val ty = nx
            val edge = (wipe * 2f - 1f)
            val cx = nx * edge * hw
            val cy = ny * edge * hh
            val ex = cx + nx * diag
            val ey = cy + ny * diag
            path.moveTo(cx - tx * diag, cy - ty * diag)
            path.lineTo(cx + tx * diag, cy + ty * diag)
            path.lineTo(ex + tx * diag, ey + ty * diag)
            path.lineTo(ex - tx * diag, ey - ty * diag)
            path.close()
            canvas.clipPath(path)
        }
        val radial = fx.radialProgress
        if (radial != null && radial > 0.01f) {
            val visibleSweep = (360f - radial).coerceIn(0f, 360f)
            val r = hypot(hw, hh) * 2f + 16f
            val path = Path().apply {
                moveTo(0f, 0f)
                val startDeg = -90f + fx.radialStart
                val sweep = if (fx.radialDirection >= 0.5f) -visibleSweep else visibleSweep
                arcTo(RectF(-r, -r, r, r), startDeg, sweep, false)
                close()
            }
            canvas.clipPath(path)
        }
    }

    private fun drawDrawingLayer(canvas: Canvas, layer: Layer) {
        val alpha = (layer.opacity.coerceIn(0f, 1f) * 255).roundToInt()
        if (alpha <= 0) return
        val strokeList = layer.strokes
        if (strokeList.isEmpty()) return
        val hasEraser = strokeList.any { it.tool == DrawTool.Eraser }
        val layerSave = if (hasEraser) {
            canvas.saveLayer(null, Paint().apply { this.alpha = alpha })
        } else {
            -1
        }
        val effectiveAlphaScale = if (hasEraser) 255 else alpha
        for (stroke in strokeList) {
            if (stroke.points.isEmpty()) continue
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                if (stroke.tool == DrawTool.Eraser) {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
                    style = if (stroke.area) Paint.Style.FILL else Paint.Style.STROKE
                    strokeWidth = stroke.width
                } else {
                    color = stroke.color
                    this.alpha = (Color.alpha(stroke.color) * effectiveAlphaScale / 255).coerceIn(0, 255)
                    style = if (stroke.tool == DrawTool.Fill) Paint.Style.FILL else Paint.Style.STROKE
                    strokeWidth = stroke.width
                    if (stroke.hardness < 0.99f && stroke.width > 1f) {
                        val softRadius = ((1f - stroke.hardness) * stroke.width * 0.35f).coerceAtLeast(0.5f)
                        runCatching { maskFilter = BlurMaskFilter(softRadius, BlurMaskFilter.Blur.NORMAL) }
                    }
                }
            }
            if (stroke.points.size == 1) {
                val p = stroke.points[0]
                paint.style = Paint.Style.FILL
                canvas.drawCircle(p.x, p.y, stroke.width / 2f, paint)
            } else {
                val path = Path().apply {
                    moveTo(stroke.points[0].x, stroke.points[0].y)
                    for (i in 1 until stroke.points.size) {
                        lineTo(stroke.points[i].x, stroke.points[i].y)
                    }
                    if (stroke.tool == DrawTool.Fill || (stroke.tool == DrawTool.Eraser && stroke.area)) close()
                }
                canvas.drawPath(path, paint)
            }
        }
        if (layerSave != -1) canvas.restoreToCount(layerSave)
    }

    private fun drawNestedSceneLayer(canvas: Canvas, layer: Layer, hostDoc: Scene, hostTimeMs: Int, depth: Int) {
        val nested = layer.nested ?: return
        val alpha = (layer.opacity.coerceIn(0f, 1f) * 255).roundToInt()
        if (alpha <= 0) return
        val nestedTimeMs = layer.nestedTime(hostTimeMs.toDouble(), hostDoc.fps, quantize = false).ms
        if (nestedTimeMs < 0.0) return
        val nw = nested.width.coerceAtLeast(1).toFloat()
        val nh = nested.height.coerceAtLeast(1).toFloat()
        val (lw, lh) = layerSize(layer)
        val sx = lw / nw
        val sy = lh / nh
        val save = if (alpha < 255) {
            canvas.saveLayer(-lw / 2f, -lh / 2f, lw / 2f, lh / 2f, Paint().apply { this.alpha = alpha })
        } else {
            canvas.save()
        }
        canvas.translate(-lw / 2f, -lh / 2f)
        canvas.scale(sx, sy)
        drawSceneContent(
            canvas = canvas,
            doc = nested,
            timeMs = nestedTimeMs.roundToInt(),
            solo = 0,
            soloIds = emptySet(),
            gridSpacing = 0f,
            drawBackground = nested.bgColor != 0,
            depth = depth + 1,
        )
        canvas.restoreToCount(save)
    }

    private fun drawShapeLayer(canvas: Canvas, layer: Layer, overrideColor: Int? = null) {
        val alpha = (layer.opacity.coerceIn(0f, 1f) * 255).roundToInt()
        if (alpha <= 0 && overrideColor == null) return
        val (w, h) = layerSize(layer)
        val hw = w / 2f
        val hh = h / 2f
        val fillUri = layer.node["fillImage"] ?: layer.node["fillVideo"]
        val bmp = if (overrideColor == null && fillUri != null) findPicture(fillUri, layer.id) else null
        if (bmp != null && !bmp.isRecycled) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha }
            val cropBox = if (layer.cropIndex >= 0 && layer.effects[layer.cropIndex]["hidden"] != "true") layer.cropBox() else null
            val mediaCrop = layer.mediaCrop
            val srcLeft = ((mediaCrop?.left ?: 0f) + (cropBox?.left ?: 0f) * ((mediaCrop?.width ?: 1f))).coerceIn(0f, 0.99f)
            val srcTop = ((mediaCrop?.top ?: 0f) + (cropBox?.top ?: 0f) * ((mediaCrop?.height ?: 1f))).coerceIn(0f, 0.99f)
            val srcRight = ((mediaCrop?.left ?: 0f) + (1f - (cropBox?.right ?: 0f)) * ((mediaCrop?.width ?: 1f))).coerceIn(srcLeft + 0.01f, 1f)
            val srcBottom = ((mediaCrop?.top ?: 0f) + (1f - (cropBox?.bottom ?: 0f)) * ((mediaCrop?.height ?: 1f))).coerceIn(srcTop + 0.01f, 1f)
            val srcRect = Rect(
                (srcLeft * bmp.width).roundToInt().coerceIn(0, bmp.width - 1),
                (srcTop * bmp.height).roundToInt().coerceIn(0, bmp.height - 1),
                (srcRight * bmp.width).roundToInt().coerceIn(1, bmp.width),
                (srcBottom * bmp.height).roundToInt().coerceIn(1, bmp.height),
            )
            val mode = layer.mediaFill?.mode ?: MediaFillMode.Fill
            val dstRect = if (mode == MediaFillMode.Stretch) {
                RectF(-hw, -hh, hw, hh)
            } else {
                val srcW = srcRect.width().coerceAtLeast(1).toFloat()
                val srcH = srcRect.height().coerceAtLeast(1).toFloat()
                val sx = w / srcW
                val sy = h / srcH
                val scale = if (mode == MediaFillMode.Fit) min(sx, sy) else max(sx, sy)
                val dw = srcW * scale / 2f
                val dh = srcH * scale / 2f
                RectF(-dw, -dh, dw, dh)
            }
            canvas.save()
            canvas.clipPath(buildShapePath(layer, hw, hh))
            canvas.drawBitmap(bmp, srcRect, dstRect, paint)
            canvas.restore()
            drawLayerStroke(canvas, layer, hw, hh, alpha, overrideColor)
            return
        }
        val fillColor = overrideColor ?: if (layer.fillType == "none") 0 else layer.fillColor
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColor
            this.alpha = if (overrideColor != null) Color.alpha(overrideColor) else (Color.alpha(fillColor) * alpha / 255)
            style = Paint.Style.FILL
        }
        if (paint.alpha > 0) {
            drawShapeGeometry(canvas, layer, hw, hh, paint)
        }
        drawLayerStroke(canvas, layer, hw, hh, alpha, overrideColor)
    }

    private fun drawLayerStroke(canvas: Canvas, layer: Layer, hw: Float, hh: Float, alpha: Int, overrideColor: Int?) {
        val strokeNode = layer.node.child("stroke")
        if (strokeNode != null && overrideColor == null) {
            val strokeColor = parseHexColor(strokeNode.child("color")?.get("value") ?: strokeNode["color"]) ?: 0xFFFFFFFF.toInt()
            val strokeSize = strokeNode.child("size")?.get("value")?.toFloatOrNull() ?: strokeNode["size"]?.toFloatOrNull() ?: 4f
            if (strokeSize > 0f) {
                val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = strokeColor
                    this.alpha = (Color.alpha(strokeColor) * alpha / 255)
                    style = Paint.Style.STROKE
                    strokeWidth = strokeSize
                }
                drawShapeGeometry(canvas, layer, hw, hh, strokePaint)
            }
        }
    }

    private fun buildShapePath(layer: Layer, hw: Float, hh: Float): Path = Path().apply {
        when (layer.shape) {
            ".circle", ".oval" -> addOval(RectF(-hw, -hh, hw, hh), Path.Direction.CW)
            ".roundrect" -> {
                val r = (layer.prop("roundness")?.getOrNull(0) ?: 0.25f) * min(hw, hh)
                addRoundRect(RectF(-hw, -hh, hw, hh), r, r, Path.Direction.CW)
            }
            ".triangle" -> {
                moveTo(0f, -hh)
                lineTo(hw, hh)
                lineTo(-hw, hh)
                close()
            }
            ".star" -> {
                val points = (layer.prop("pointCount")?.getOrNull(0) ?: 5f).roundToInt().coerceIn(3, 24)
                val innerRatio = (layer.prop("innerRadius")?.getOrNull(0) ?: 0.45f).coerceIn(0.1f, 0.95f)
                val total = points * 2
                for (i in 0 until total) {
                    val angle = -PI / 2.0 + i * PI / points
                    val rx = if (i % 2 == 0) hw else hw * innerRatio
                    val ry = if (i % 2 == 0) hh else hh * innerRatio
                    val px = (cos(angle) * rx).toFloat()
                    val py = (sin(angle) * ry).toFloat()
                    if (i == 0) moveTo(px, py) else lineTo(px, py)
                }
                close()
            }
            ".poly", ".polygon" -> {
                val sides = (layer.prop("sides")?.getOrNull(0) ?: 6f).roundToInt().coerceIn(3, 24)
                for (i in 0 until sides) {
                    val angle = -PI / 2.0 + i * 2.0 * PI / sides
                    val px = (cos(angle) * hw).toFloat()
                    val py = (sin(angle) * hh).toFloat()
                    if (i == 0) moveTo(px, py) else lineTo(px, py)
                }
                close()
            }
            else -> addRect(-hw, -hh, hw, hh, Path.Direction.CW)
        }
    }

    private fun drawShapeGeometry(canvas: Canvas, layer: Layer, hw: Float, hh: Float, paint: Paint) {
        when (layer.shape) {
            ".circle", ".oval" -> canvas.drawOval(RectF(-hw, -hh, hw, hh), paint)
            ".roundrect" -> {
                val r = (layer.prop("roundness")?.getOrNull(0) ?: 0.25f) * min(hw, hh)
                canvas.drawRoundRect(RectF(-hw, -hh, hw, hh), r, r, paint)
            }
            ".triangle", ".star", ".poly", ".polygon" -> canvas.drawPath(buildShapePath(layer, hw, hh), paint)
            else -> canvas.drawRect(-hw, -hh, hw, hh, paint)
        }
    }

    private fun drawTextLayer(canvas: Canvas, layer: Layer) {
        val text = layer.content
        if (text.isEmpty()) return
        val alpha = (layer.opacity.coerceIn(0f, 1f) * 255).roundToInt()
        if (alpha <= 0) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = layer.fillColor
            this.alpha = (Color.alpha(layer.fillColor) * alpha / 255)
            textSize = layer.textSize * 3f
            typeface = Typeface.DEFAULT
            textAlign = when (layer.textAlign) {
                "center" -> Paint.Align.CENTER
                "right" -> Paint.Align.RIGHT
                else -> Paint.Align.LEFT
            }
        }
        val lines = text.split('\n')
        val lineHeight = paint.fontSpacing
        val startY = -((lines.size - 1) * lineHeight) / 2f - (paint.ascent() + paint.descent()) / 2f
        val x = when (paint.textAlign) {
            Paint.Align.LEFT -> -(layer.node["wrapWidth"]?.toFloatOrNull() ?: 320f) / 2f
            Paint.Align.RIGHT -> (layer.node["wrapWidth"]?.toFloatOrNull() ?: 320f) / 2f
            else -> 0f
        }
        lines.forEachIndexed { idx, line ->
            canvas.drawText(line, x, startY + idx * lineHeight, paint)
        }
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

    private fun computeLayerMatrix(doc: Scene, layer: Layer, timeMs: Int): Matrix =
        Matrix().apply { setValues(app.absentmotion.ui.editor.selection.TransformMath.computeLayerMatrixValues(doc, layer, timeMs)) }

    private fun pointInQuad(x: Float, y: Float, q: FloatArray): Boolean {
        var signs = 0
        for (i in 0 until 4) {
            val ax = q[2 * i]
            val ay = q[2 * i + 1]
            val bx = q[2 * ((i + 1) % 4)]
            val by = q[2 * ((i + 1) % 4) + 1]
            val cross = (bx - ax) * (y - ay) - (by - ay) * (x - ax)
            if (cross > 0f) signs = signs or 1 else if (cross < 0f) signs = signs or 2
            if (signs == 3) return false
        }
        return true
    }

    private fun parseHexColor(value: String?): Int? {
        if (value.isNullOrBlank()) return null
        return runCatching { Color.parseColor(value.trim()) }.getOrNull()
    }

    companion object {
        fun ease(easing: String, us: FloatArray): FloatArray =
            FloatArray(us.size) { i -> ease(easing, us[i]) }

        fun blipTimes(text: String, speed: Float, pause: Float, every: Int): FloatArray {
            if (text.isEmpty()) return FloatArray(0)
            val cps = speed.coerceAtLeast(1f)
            val step = every.coerceAtLeast(1)
            val out = ArrayList<Float>()
            var t = 0f
            var spoke = 0
            for (ch in text) {
                if (!ch.isWhitespace()) {
                    if (spoke % step == 0) out += t
                    spoke++
                }
                t += 1f / cps
                if (ch == '.' || ch == ',' || ch == '!' || ch == '?') t += pause.coerceAtLeast(0f)
            }
            return out.toFloatArray()
        }

        fun ease(easing: String, u: Float): Float {
            if (easing.isEmpty()) return u
            val x = u.coerceIn(0f, 1f)
            val parsed = Easing.parse(easing)
            val reversed = parsed.prefixes.count { it == "reverse" } % 2 == 1
            val t = if (reversed) 1f - x else x
            val raw = evalBaseEase(parsed, t)
            return if (reversed) 1f - raw else raw
        }

        private fun evalBaseEase(parsed: Easing, t: Float): Float {
            return when (parsed.type) {
                "linear" -> t
                "cubicBezier" -> parsed.copy(prefixes = emptyList()).at(t)
                "step" -> {
                    val length = (parsed.p.getOrNull(0) ?: 0.25f).coerceIn(0.02f, 1f)
                    val smoothing = (parsed.p.getOrNull(1) ?: 0f).coerceIn(0f, 1f)
                    if (t >= 1f) return 1f
                    if (length >= 1f - 1e-4f) return 0f
                    val n = kotlin.math.floor((1f - 1e-4f) / length).toInt().coerceAtLeast(1)
                    val idx = (t / length).toInt().coerceIn(0, n)
                    val base = idx.toFloat() / n
                    if (smoothing <= 1e-4f || idx >= n) base
                    else {
                        val frac = ((t - idx * length) / length).coerceIn(0f, 1f)
                        val rampStart = 1f - smoothing
                        if (frac <= rampStart) base
                        else {
                            val s = ((frac - rampStart) / smoothing).coerceIn(0f, 1f)
                            val smooth = s * s * (3f - 2f * s)
                            base + smooth / n
                        }
                    }
                }
                "elasticStep" -> {
                    val length = (parsed.p.getOrNull(0) ?: 0.2f).coerceIn(0.02f, 1f)
                    val overshoot = (parsed.p.getOrNull(1) ?: 0.5f).coerceIn(0f, 1f)
                    if (t >= 1f) return 1f
                    if (length >= 1f - 1e-4f) return 0f
                    val n = kotlin.math.floor((1f - 1e-4f) / length).toInt().coerceAtLeast(1)
                    val idx = (t / length).toInt().coerceIn(0, n)
                    val base = idx.toFloat() / n
                    if (idx == 0 || overshoot <= 1e-4f) base
                    else {
                        val stepSpan = min(length, 1f - idx * length).coerceAtLeast(1e-4f)
                        val s = ((t - idx * length) / stepSpan).coerceIn(0f, 1f)
                        base + (1f / n) * overshoot * (1f - s).pow(1.5f) * sin(5f * PI.toFloat() * s)
                    }
                }
                "bounce" -> {
                    val length = (parsed.p.getOrNull(0) ?: 0.3f).coerceIn(0.02f, 1f)
                    val bounciness = (parsed.p.getOrNull(1) ?: 0.8f).coerceIn(0f, 1f)
                    if (t <= 0f) return 0f
                    if (t >= 1f) return 1f
                    val t0 = length / 2f
                    if (t < t0) {
                        val u0 = t / t0
                        return u0 * u0
                    }
                    if (bounciness <= 1e-4f) return 1f
                    val xApex1 = length * (1f + bounciness) / 2f
                    var start = t0
                    var w = length * bounciness
                    var h = bounciness
                    for (k in 0 until 64) {
                        if (w < 1e-4f || h < 1e-4f) return 1f
                        val end = start + w
                        if (t <= end || end >= 1f) {
                            val mid = start + w / 2f
                            val uNorm = ((t - mid) / (w / 2f)).coerceIn(-1f, 1f)
                            val fade = if (t <= xApex1 || xApex1 >= 1f - 1e-4f) 1f
                            else {
                                val f = ((t - xApex1) / (1f - xApex1)).coerceIn(0f, 1f)
                                1f - f * f
                            }
                            return 1f - h * fade * (1f - uNorm * uNorm)
                        }
                        start = end
                        w *= bounciness
                        h *= bounciness
                    }
                    1f
                }
                "elastic" -> {
                    val half = (parsed.p.getOrNull(0) ?: 0.25f).coerceIn(0.02f, 0.98f)
                    val decay = (parsed.p.getOrNull(2) ?: 0.5f).coerceIn(0f, 1f)
                    val strength = (parsed.p.getOrNull(3) ?: 1f).coerceIn(0f, 1f)
                    if (t <= 0f) return 0f
                    if (t >= 1f) return 1f
                    val env = (1f - t).pow(1f + 15f * decay * decay)
                    val wave = cos(PI * t / half).toFloat()
                    if (t < half / 2f) 1f - env * wave else 1f - strength * env * wave
                }
                "cyclic" -> {
                    val period = (parsed.p.getOrNull(0) ?: 0.2857143f).coerceIn(0.02f, 1f)
                    val sharpness = (parsed.p.getOrNull(1) ?: 0f).coerceIn(0f, 1f)
                    val crest = (parsed.p.getOrNull(2) ?: 0.5f).coerceIn(0.02f, 0.98f)
                    val floor = (parsed.p.getOrNull(3) ?: 0f).coerceIn(0f, 1f)
                    val phase = ((t % period) / period).coerceIn(0f, 1f)
                    val ramp = if (phase <= crest) phase / crest else (1f - phase) / (1f - crest)
                    val expPower = 1f / (1f + 4f * sharpness)
                    val shaped = if (ramp <= 0.5f) {
                        0.5f * (2f * ramp).coerceIn(0f, 1f).pow(expPower)
                    } else {
                        1f - 0.5f * (2f * (1f - ramp)).coerceIn(0f, 1f).pow(expPower)
                    }
                    val wave = (0.5 - 0.5 * cos(PI * shaped)).toFloat()
                    floor + (1f - floor) * wave
                }
                "random" -> {
                    val frequency = (parsed.p.getOrNull(0) ?: 0.5f).coerceIn(0f, 1f)
                    val magnitude = (parsed.p.getOrNull(1) ?: 0.5f).coerceIn(0f, 1f)
                    val seed = (parsed.p.getOrNull(2) ?: 0.5f).coerceIn(0f, 1f)
                    val attenuation = (parsed.p.getOrNull(3) ?: 0.5f).coerceIn(0f, 1f)
                    val warp = (parsed.p.getOrNull(4) ?: 0.5f).coerceIn(0f, 1f)
                    val tilt = (parsed.p.getOrNull(5) ?: 0f).coerceIn(0f, 1f)
                    if (t <= 0f) return 0f
                    if (t >= 1f) return 1f - tilt
                    val warpExp = 2.0.pow((0.5 - warp) * 2.0).toFloat()
                    val tw = t.pow(warpExp)
                    val segments = (2f + frequency * 28f).coerceAtLeast(2f)
                    val pos = tw * segments
                    val idx = kotlin.math.floor(pos).toInt()
                    val frac = pos - idx
                    val smoothFrac = frac * frac * (3f - 2f * frac)
                    fun hash(i: Int): Float {
                        if (i <= 0 || i >= kotlin.math.ceil(segments).toInt()) return 0f
                        val s = sin(i * 127.1 + seed * 311.7) * 43758.5453123
                        return ((s - kotlin.math.floor(s)) * 2.0 - 1.0).toFloat()
                    }
                    val n0 = hash(idx)
                    val n1 = hash(idx + 1)
                    val noise = n0 + (n1 - n0) * smoothFrac
                    val fadeStart = attenuation.coerceIn(0f, 0.99f)
                    val ampFade = if (t <= fadeStart) 1f else 1f - ((t - fadeStart) / (1f - fadeStart)).coerceIn(0f, 1f)
                    val base = (1f - tilt) * tw
                    base + noise * magnitude * 0.45f * ampFade
                }
                else -> t
            }
        }

        fun fontOpens(bytes: ByteArray, faces: Int): Boolean = bytes.isNotEmpty()

        fun shapeOutline(scene: String, t: Float, rounded: Boolean): String? = null

        fun frameDebug(poison: Int): IntArray = IntArray(0)

        fun usePipelineCache(cacheDir: File, version: Int) {
            val dir = File(cacheDir, "gpu-$version")
            cacheDir.listFiles { f -> f.isDirectory && f.name.startsWith("gpu-") && f != dir }?.forEach { it.deleteRecursively() }
            if (!dir.isDirectory) dir.mkdirs()
        }

        private val workCounter = AtomicLong(0L)
        private val bufferBitmaps = java.util.WeakHashMap<HardwareBuffer, Bitmap>()

        internal fun storeBufferBitmap(buffer: HardwareBuffer, bitmap: Bitmap) {
            synchronized(bufferBitmaps) {
                bufferBitmaps.put(buffer, bitmap)?.recycle()
            }
        }

        internal fun bufferBitmapFor(buffer: HardwareBuffer): Bitmap? =
            synchronized(bufferBitmaps) { bufferBitmaps[buffer] }

        internal fun clearBufferBitmaps() {
            synchronized(bufferBitmaps) {
                bufferBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
                bufferBitmaps.clear()
            }
        }

        fun worked(): Long = workCounter.get()
    }
}
