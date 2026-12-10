package app.absentmotion.export

import app.absentmotion.R
import app.absentmotion.i18n.UiText
import app.absentmotion.i18n.txt
import app.absentmotion.platform.Context
import app.absentmotion.platform.Uri
import app.absentmotion.engine.EngineThread
import app.absentmotion.model.Scene
import app.absentmotion.model.mediaName
import app.absentmotion.model.writeUtf8
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.OutputStream

class ExportResult(val uris: List<Uri>, val mime: String, val where: String, val verification: Verification? = null)

class Exporter(context: Context, private val engine: EngineThread, private val store: ExportStore) {
    private val context = context.applicationContext

    suspend fun export(kind: ExportKind, scene: Scene, s: ExportSettings, frame: Int, name: String, note: (UiText) -> Unit = {}, progress: (Float) -> Unit): ExportResult {
        val saved = ArrayList<Uri>()
        ExportRun.running = true
        try {
            return withContext(Dispatchers.Default) {
                when (kind) {
                    ExportKind.Video -> s.fixedFormat(app.absentmotion.platform.platformSdk).let { f ->
                        formatProblem(f, false, app.absentmotion.platform.platformSdk)?.let { throw ExportError(it) }
                        var mix: AudioMix? = null
                        var looks: FrameLooks? = null
                        val written = retryingEncoder(note) {
                            progress(0f)
                            mix = ExportAudio.mixFor?.invoke(scene, f.audio.effectiveRate)
                            closingUnlessAbandoned(mix) {
                                direct(saved, name, f.container.ext, f.container.mime, "Movies/$AppFolder") { fd, checkStorage ->
                                    watched { alive ->
                                        cool { thermal ->
                                            exportVideo(engine, scene, f, fd, mix, thermal.hot, { thermal.pauseMs() }, note, { looks = it }, checkStorage = checkStorage) { alive(); progress(it) }
                                        }
                                    }
                                }
                            }
                        }
                        note(txt(R.string.export_note_checking))
                        written.verified(kind, scene, f, mix != null, looks).unreadable(mix, scene)
                    }
                    ExportKind.Audio -> {
                        val mix = ExportAudio.mixFor?.invoke(scene, audioRate(s)) ?: throw ExportError(txt(R.string.export_error_no_sound))
                        closingUnlessAbandoned(mix) {
                            direct(saved, name, s.audioFormat.ext, s.audioFormat.mime, "Music/$AppFolder") { fd, checkStorage ->
                                watched { alive -> exportAudio(s, (scene.totalTime + 1) * 1000L, mix, fd, checkStorage) { alive(); progress(it) } }
                            }.verified(kind, scene, s, true).unreadable(mix, scene)
                        }
                    }
                    ExportKind.Gif -> {
                        exportSize(scene, s.shortSide, even = false).let { (w, h) -> checkPicture(w, h) }
                        direct(saved, name, "gif", "image/gif", "Pictures/$AppFolder") { fd, checkStorage ->
                            watched { alive -> cool { gif(scene, s, fdStream(fd), it::pauseMs, checkStorage) { p -> alive(); progress(p) } } }
                        }.verified(kind, scene, s, false)
                    }
                    ExportKind.Frame -> {
                        val shape = s.copy(image = ImageKind.Png)
                        imageProblem(shape.image, android.os.Build.VERSION.SDK_INT)?.let { throw ExportError(it) }
                        checkPicture(scene.width, scene.height)
                        val pixels = engine.exportSession(scene) { still(scene.frameStart(frame), scene.width, scene.height) } ?: throw ExportError(txt(R.string.export_error_draw_still))
                        save(saved, null, "$name.${shape.image.ext}", shape.image.mime) { encode(pixels, scene.width, scene.height, shape, it) }
                        ExportResult(saved, shape.image.mime, store.location("Pictures/$AppFolder")).verified(kind, scene, shape, false)
                    }
                    ExportKind.Xml -> {
                        save(saved, null, "$name.xml", "text/xml") { it.writeUtf8(scene::writeXml) }
                        ExportResult(saved, "text/xml", store.location("Documents/$AppFolder"))
                    }
                }
            }
        } catch (t: Throwable) {
            val error = storageFailure(t) { storage(kind, s) }
            withContext(NonCancellable + Dispatchers.IO) { synchronized(saved) { saved.toList() }.forEach { runCatching { store.delete(it) } } }
            throw error ?: plainCodecError(t)
        } finally {
            ExportRun.running = false
        }
    }

    fun storage(kind: ExportKind, settings: ExportSettings): ExportSpace =
        store.storage(kind.outputMime(settings))

    private fun plainCodecError(t: Throwable): Throwable {
        if (t is ExportError || t is kotlinx.coroutines.CancellationException) return t
        if (generateSequence(t) { it.cause }.take(16).none(::codecFailed)) return t
        android.util.Log.w("AMExport", "a media codec failed", t)
        return ExportError(txt(R.string.export_error_codec_busy), t)
    }

    private suspend fun save(saved: MutableList<Uri>, folder: String?, name: String, mime: String, write: (java.io.OutputStream) -> Unit) =
        withContext(Dispatchers.IO) { saved.add(store.save(folder, name, mime, write)) }

    private suspend fun checkPicture(width: Int, height: Int) {
        val side = engine.maxPictureSize()
        exportCheck(width <= side && height <= side && stillFits(width, height)) { txt(R.string.export_error_too_large, "${width}x$height") }
    }

    private suspend fun direct(saved: MutableList<Uri>, name: String, ext: String, mime: String, where: String, make: suspend (java.io.FileDescriptor, () -> Unit) -> Unit): ExportResult {
        val file = withContext(NonCancellable + Dispatchers.IO) {
            try {
                store.open(null, "$name.$ext", mime)
            } catch (e: Exception) {
                throw storageFailure(e) { store.storage(mime) } ?: e
            }
        }
        try {
            currentCoroutineContext().ensureActive()
            make(file.fd) { store.storage(mime).requireStorage() }
            withContext(Dispatchers.IO) { saved.add(file.publish()) }
        } catch (t: Throwable) {
            val error = storageFailure(t) { store.storage(mime) }
            if (!abandoned(t)) withContext(NonCancellable + Dispatchers.IO) { file.discard() }
            throw error ?: t
        }
        return ExportResult(saved, mime, store.location(where))
    }

    private suspend fun ExportResult.verified(kind: ExportKind, scene: Scene, s: ExportSettings, hasAudio: Boolean, looks: FrameLooks? = null): ExportResult {
        val check = expectationFor(kind, scene, s, hasAudio, looks)?.let { verifyExport(context, uris.first(), it) }
            ?: pictureExpectationFor(kind, scene, s)?.let { verifyPicture(context, uris.first(), it) }
        return if (check == null) this else ExportResult(uris, mime, where, check)
    }

    private fun ExportResult.unreadable(mix: AudioMix?, scene: Scene): ExportResult {
        val names = (mix as? app.absentmotion.audio.OfflineMix)?.unreadable?.toList().orEmpty().map { scene.mediaName(it) }
        if (names.isEmpty()) return this
        val checked = verification ?: Verification(emptyList(), 0, null, null, 0)
        return ExportResult(uris, mime, where, checked.copy(problems = checked.problems + txt(R.string.export_sound_unreadable, names.joinToString(", "))))
    }

    private suspend fun <T> cool(block: suspend (ThermalMonitor) -> T): T {
        val thermal = ThermalMonitor.of(context)
        thermal.start()
        try {
            android.util.Log.i("AMExport", "thermal ${thermal.refresh()} pause=${thermal.pauseMs()}")
            return block(thermal)
        } finally {
            thermal.stop()
        }
    }

    private suspend fun gif(scene: Scene, s: ExportSettings, out: OutputStream, pauseMs: () -> Long, checkStorage: () -> Unit, progress: (Float) -> Unit) {
        val (width, height) = exportSize(scene, s.shortSide, even = false)
        val frames = frameCount(scene, s.fps)
        val lanes = workLanes(width.toLong() * height * 6)
        val coders = java.util.concurrent.ConcurrentLinkedQueue<GifFrameCoder>()
        engine.exportSession(scene) {
            out.buffered().use { stream ->
                val writer = GifWriter(stream, width, height)
                coroutineScope {
                    val coding = ArrayDeque<Deferred<ByteArray>>()
                    for (k in 0 until frames) {
                        currentCoroutineContext().ensureActive()
                        val pixels = still(frameTimeMs(scene, s.fps, k), width, height) ?: throw ExportError(txt(R.string.export_error_draw_frame, k.toString()))
                        val delay = writer.delay((k + 1) * 1000L / s.fps)
                        coding += async(Dispatchers.Default) {
                            val coder = coders.poll() ?: GifFrameCoder(width, height)
                            try { coder.encode(ImageEncode.flatten(pixels, s.background, pixels), delay) } finally { coders.offer(coder) }
                        }
                        while (coding.size >= lanes) writer.write(coding.removeFirst().await())
                        progress((k + 1f - coding.size) / frames)
                        if (k % 30 == 0) checkStorage()
                        pauseMs().takeIf { it > 0 }?.let { kotlinx.coroutines.delay(it) }
                    }
                    while (coding.isNotEmpty()) {
                        writer.write(coding.removeFirst().await())
                        progress((frames - coding.size).toFloat() / frames)
                    }
                }
                writer.finish()
            }
        }
    }

    private fun encode(pixels: ByteArray, width: Int, height: Int, settings: ExportSettings, out: OutputStream) {
        val buffered = out.buffered(1 shl 16)
        app.absentmotion.platform.encodeRgba(pixels, width, height, settings, null, buffered)
        buffered.flush()
    }
}

internal const val StallMs = 60_000L
private const val StallGraceMs = 5_000L

internal class ExportStalled(val abandoned: Boolean = false) : Exception()

internal fun abandoned(t: Throwable): Boolean = generateSequence(t) { it.cause }.take(16).any { c -> (sequenceOf(c) + c.suppressed).any { it is ExportStalled && it.abandoned } }

internal inline fun <T> closingUnlessAbandoned(resource: Any?, block: () -> T): T {
    var keep = false
    try {
        return block()
    } catch (t: Throwable) {
        keep = abandoned(t)
        throw t
    } finally {
        if (!keep) (resource as? java.io.Closeable)?.close()
    }
}

internal fun workLanes(bytesEach: Long, cores: Int = Runtime.getRuntime().availableProcessors(), memory: Long = Runtime.getRuntime().maxMemory()): Int =
    minOf(cores - 1L, minOf(memory / 4, 96L shl 20) / bytesEach.coerceAtLeast(1)).toInt().coerceIn(1, 8)

internal suspend fun <T> retryingEncoder(note: (UiText) -> Unit, attempt: suspend () -> T): T = try {
    attempt()
} catch (t: Throwable) {
    if (!encoderTrouble(t)) throw t
    val blamed = EncoderTrouble.last
    EncoderTrouble.blameLast()
    runCatching { android.util.Log.w("AMExport", "the encoder failed, trying once more with another one", t) }
    note(txt(R.string.export_note_retry))
    try {
        attempt()
    } catch (again: Throwable) {
        if (again is kotlinx.coroutines.CancellationException) throw again
        blamed?.let { EncoderTrouble.bad -= it }
        t.addSuppressed(again)
        throw t
    }
}

internal fun encoderTrouble(t: Throwable): Boolean =
    generateSequence(t) { it.cause }.take(16).any { it is ExportStalled && !it.abandoned || codecFailed(it) }

internal fun codecFailed(t: Throwable): Boolean = t is android.media.MediaCodec.CodecException ||
    t.javaClass == IllegalStateException::class.java && t.stackTrace.firstOrNull()?.className == "android.media.MediaCodec"

internal suspend fun <T> watched(stallMs: Long = StallMs, block: suspend (alive: () -> Unit) -> T): T {
    val last = java.util.concurrent.atomic.AtomicLong(System.nanoTime() + 2 * stallMs * 1_000_000L)
    val alive: () -> Unit = { last.accumulateAndGet(System.nanoTime()) { a, b -> maxOf(a, b) } }
    val work = CoroutineScope(Dispatchers.Default).async { block(alive) }
    var worked = app.absentmotion.platform.exportWork()
    try {
        while (!work.isCompleted) {
            withTimeoutOrNull(minOf(1_000L, stallMs)) { work.join() }
            app.absentmotion.platform.exportWork().let { if (it != worked) { worked = it; alive() } }
            if (!work.isCompleted && System.nanoTime() - last.get() > stallMs * 1_000_000L) {
                work.cancel()
                val ended = withTimeoutOrNull(StallGraceMs) { work.join() } != null
                throw ExportError(txt(if (app.absentmotion.platform.PlatformFeatures.desktop) R.string.export_error_stalled_computer else R.string.export_error_stalled, (stallMs / 1000).toString()), ExportStalled(abandoned = !ended))
            }
        }
        return work.await()
    } catch (e: kotlinx.coroutines.CancellationException) {
        work.cancel()
        if (withContext(NonCancellable) { withTimeoutOrNull(StallGraceMs) { work.join() } } == null) e.addSuppressed(ExportStalled(abandoned = true))
        throw e
    } finally {
        work.cancel()
    }
}
