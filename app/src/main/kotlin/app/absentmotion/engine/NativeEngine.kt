package app.absentmotion.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.HardwareBuffer
import android.view.Surface
import app.absentmotion.model.Easing
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.content
import app.absentmotion.model.font
import app.absentmotion.model.textAlign
import app.absentmotion.model.textSize
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

class NativeEngine(internal val backend: Backend) : AutoCloseable {
    enum class Backend { GRAPHITE, GANESH, GL }

    private var closed = false
    private val nextTargetId = AtomicLong(1L)
    private val targets = ConcurrentHashMap<Long, Surface>()
    private val encoderBlitters = ConcurrentHashMap<Long, EglBitmapBlitter>()
    private val pictures = ConcurrentHashMap<String, Bitmap>()
    private var encoderScratchBitmap: Bitmap? = null
    @Volatile private var scene: Scene? = null
    @Volatile private var cameraView = true
    @Volatile private var accurateBlur = false

    val failed: Boolean get() = closed
    val info: String get() = """{"backend":"gl","displayTiming":true,"device":"Android GLES2/Canvas"}"""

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
        if (!keepHeld) {
            // keep pictures cached unless explicitly cleared
        }
        scene = runCatching { Scene.parse(xml) }.getOrNull()
    }

    internal fun setScene(node: XmlNode, cache: File?, keepHeld: Boolean = false) {
        scene = Scene(node)
    }

    fun loadEffect(xml: String): String = ""

    fun forgetHeld() {}

    val maxPictureSize: Int get() = 4096

    fun setPicture(uri: String, bitmap: Bitmap?, layerId: Long = 0): Boolean {
        val key = pictureKey(uri, layerId)
        if (bitmap == null) {
            pictures.remove(key)?.recycle()
            if (layerId == 0L) pictures.remove(uri)?.recycle()
            return true
        }
        val copy = runCatching {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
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
        layerId: Long,
        pts: Long,
        buffer: HardwareBuffer,
        standard: Int = 0,
        range: Int = 0,
        crop: Rect? = null,
    ): Boolean = false

    fun interpolateVideo(
        uri: String,
        layerId: Long,
        frames: LongArray,
        t: Float,
        mode: Int,
        soft: Boolean,
        blur: Float,
        params: FloatArray,
        made: Bitmap? = null,
    ): Boolean = false

    fun moshStart(uri: String, layerId: Long, pts: LongArray, mosh: FloatArray, flow: FloatArray): Int = 0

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
        drawSceneContent(canvas, doc, timeMs.roundToInt(), 0, emptySet(), 0f)
        canvas.restore()
    }

    fun layerQuad(layerId: Long, timeMs: Double): FloatArray? {
        val doc = scene ?: return null
        val layer = doc.layerAt(layerId, timeMs.roundToInt()) ?: return null
        val (w, h) = layerSize(layer)
        val hw = w / 2f
        val hh = h / 2f
        val matrix = computeLayerMatrix(doc, layer, timeMs.roundToInt())
        val pts = floatArrayOf(-hw, -hh, hw, -hh, hw, hh, -hw, hh)
        matrix.mapPoints(pts)
        return pts
    }

    fun propertyNumbers(layerId: Long, effect: Int, name: String, timeMs: Double): FloatArray? = null

    fun layerMatrix(layerId: Long, timeMs: Double): FloatArray? {
        val doc = scene ?: return null
        val layer = doc.layerAt(layerId, timeMs.roundToInt()) ?: return null
        val matrix = computeLayerMatrix(doc, layer, timeMs.roundToInt())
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

    fun modelJoints(layerId: Long, timeMs: Double): FloatArray? = null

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

    fun setModel(uri: String, mesh: app.absentmotion.media.Mesh?): Boolean = false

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
            drawSceneContent(canvas, doc, timeMs.roundToInt(), 0, emptySet(), 0f)
            canvas.restore()
            val out = ByteArray(width * height * 4)
            bmp.copyPixelsToBuffer(ByteBuffer.wrap(out))
            return out
        } finally {
            bmp.recycle()
        }
    }

    private fun drawSceneContent(
        canvas: Canvas,
        doc: Scene,
        timeMs: Int,
        solo: Int,
        soloIds: Set<Long>,
        gridSpacing: Float,
    ) {
        canvas.save()
        canvas.clipRect(0f, 0f, doc.width.toFloat(), doc.height.toFloat())
        val bg = doc.bgColor
        if (bg != 0) {
            val bgPaint = Paint().apply { color = bg }
            canvas.drawRect(0f, 0f, doc.width.toFloat(), doc.height.toFloat(), bgPaint)
        } else {
            drawCheckerboard(canvas, doc.width.toFloat(), doc.height.toFloat())
        }

        for (layer in doc.layers) {
            if (!layer.activeAt(timeMs)) continue
            if (solo != 0 && soloIds.isNotEmpty() && layer.id !in soloIds) continue
            val at = layer.at(timeMs, doc.fps)
            val matrix = computeLayerMatrix(doc, at, timeMs)
            canvas.save()
            canvas.concat(matrix)
            when (layer.kind) {
                "shape", "image", "video", "embedScene", "draw" -> drawShapeLayer(canvas, at)
                "text" -> drawTextLayer(canvas, at)
                "nullobj" -> {
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = 0x99FFFFFF.toInt()
                        style = Paint.Style.STROKE
                        strokeWidth = 2f
                    }
                    canvas.drawRect(-40f, -40f, 40f, 40f, p)
                }
            }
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

    private fun drawCheckerboard(canvas: Canvas, w: Float, h: Float) {
        val light = Paint().apply { color = 0xFF222228.toInt() }
        val dark = Paint().apply { color = 0xFF1A1A20.toInt() }
        canvas.drawRect(0f, 0f, w, h, dark)
        val step = max(24f, min(w, h) / 16f)
        var row = 0
        var y = 0f
        while (y < h) {
            var col = row % 2
            var x = 0f
            while (x < w) {
                if (col % 2 == 0) canvas.drawRect(x, y, min(w, x + step), min(h, y + step), light)
                x += step
                col++
            }
            y += step
            row++
        }
    }

    private fun drawShapeLayer(canvas: Canvas, layer: Layer, overrideColor: Int? = null) {
        val alpha = (layer.opacity.coerceIn(0f, 1f) * 255).roundToInt()
        if (alpha <= 0 && overrideColor == null) return
        val (w, h) = layerSize(layer)
        val hw = w / 2f
        val hh = h / 2f
        val fillUri = layer.node["fillImage"] ?: layer.node["fillVideo"]
        val bmp = if (overrideColor == null && fillUri != null) findPicture(fillUri, layer.id) else null
        if (bmp != null) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha }
            canvas.drawBitmap(bmp, null, RectF(-hw, -hh, hw, hh), paint)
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

    private fun drawShapeGeometry(canvas: Canvas, layer: Layer, hw: Float, hh: Float, paint: Paint) {
        when (layer.shape) {
            ".circle", ".oval" -> canvas.drawOval(RectF(-hw, -hh, hw, hh), paint)
            ".roundrect" -> {
                val r = (layer.prop("roundness")?.getOrNull(0) ?: 0.25f) * min(hw, hh)
                canvas.drawRoundRect(RectF(-hw, -hh, hw, hh), r, r, paint)
            }
            ".triangle" -> {
                val path = Path().apply {
                    moveTo(0f, -hh)
                    lineTo(hw, hh)
                    lineTo(-hw, hh)
                    close()
                }
                canvas.drawPath(path, paint)
            }
            ".star" -> {
                val points = (layer.prop("pointCount")?.getOrNull(0) ?: 5f).roundToInt().coerceIn(3, 24)
                val innerRatio = (layer.prop("innerRadius")?.getOrNull(0) ?: 0.45f).coerceIn(0.1f, 0.95f)
                val path = Path()
                val total = points * 2
                for (i in 0 until total) {
                    val angle = -PI / 2.0 + i * PI / points
                    val rx = if (i % 2 == 0) hw else hw * innerRatio
                    val ry = if (i % 2 == 0) hh else hh * innerRatio
                    val px = (cos(angle) * rx).toFloat()
                    val py = (sin(angle) * ry).toFloat()
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                path.close()
                canvas.drawPath(path, paint)
            }
            ".poly", ".polygon" -> {
                val sides = (layer.prop("sides")?.getOrNull(0) ?: 6f).roundToInt().coerceIn(3, 24)
                val path = Path()
                for (i in 0 until sides) {
                    val angle = -PI / 2.0 + i * 2.0 * PI / sides
                    val px = (cos(angle) * hw).toFloat()
                    val py = (sin(angle) * hh).toFloat()
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                path.close()
                canvas.drawPath(path, paint)
            }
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
        val sz = layer.prop("size")
        if (sz != null && sz.size >= 2) {
            return (sz[0] * 2f).coerceAtLeast(4f) to (sz[1] * 2f).coerceAtLeast(4f)
        }
        return 200f to 200f
    }

    private fun computeLayerMatrix(doc: Scene, layer: Layer, timeMs: Int): Matrix {
        val m = Matrix()
        val parentId = layer.node["parent"]?.toLongOrNull()
        if (parentId != null && parentId != 0L && parentId != layer.id) {
            val parent = doc.layerAt(parentId, timeMs)
            if (parent != null) {
                m.set(computeLayerMatrix(doc, parent, timeMs))
            }
        }
        val loc = layer.location
        val piv = layer.pivot
        val sc = layer.scale
        val sx = sc.getOrElse(0) { 1f }
        val sy = sc.getOrElse(1) { sx }
        val rot = layer.rotation
        m.preTranslate(loc.getOrElse(0) { 0f }, loc.getOrElse(1) { 0f })
        m.preRotate(rot)
        m.preScale(sx, sy)
        m.preTranslate(-piv.getOrElse(0) { 0f }, -piv.getOrElse(1) { 0f })
        return m
    }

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
            return when (parsed.type) {
                "linear" -> x
                "cubicBezier" -> parsed.at(x)
                "step" -> {
                    val steps = (parsed.p.getOrNull(0) ?: 4f).roundToInt().coerceAtLeast(1)
                    kotlin.math.floor(x * steps) / steps
                }
                "bounce" -> {
                    val bounces = (parsed.p.getOrNull(0) ?: 3f).coerceAtLeast(1f)
                    val decay = (parsed.p.getOrNull(1) ?: 2f).coerceAtLeast(0.1f)
                    if (x >= 1f) 1f else 1f - abs(cos(x * PI * bounces)).toFloat() * (1f - x).pow(decay)
                }
                "elastic" -> {
                    if (x <= 0f) 0f else if (x >= 1f) 1f else {
                        val amp = (parsed.p.getOrNull(0) ?: 1f).coerceAtLeast(0.1f)
                        val period = (parsed.p.getOrNull(1) ?: 0.3f).coerceAtLeast(0.05f)
                        (2.0.pow(-10.0 * x) * sin((x - period / 4.0) * (2.0 * PI) / period) * amp + 1.0).toFloat()
                    }
                }
                "cycle" -> {
                    val cycles = parsed.p.getOrNull(0) ?: 1f
                    (0.5 - 0.5 * cos(x * 2.0 * PI * cycles)).toFloat()
                }
                else -> x
            }
        }

        fun captionCpuLevel(): Int = 0

        fun fontOpens(bytes: ByteArray, faces: Int): Boolean = bytes.isNotEmpty()

        fun shapeOutline(scene: String, t: Float, rounded: Boolean): String? = null

        fun vulkanDevice(): String? = null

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
