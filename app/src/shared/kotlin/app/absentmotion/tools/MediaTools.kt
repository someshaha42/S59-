package app.absentmotion.tools

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import app.absentmotion.R
import app.absentmotion.export.ExportError
import app.absentmotion.i18n.txt
import app.absentmotion.library.openableUri
import app.absentmotion.media.Stamps
import app.absentmotion.platform.PlatformFeatures
import app.absentmotion.platform.asImageBitmap
import app.absentmotion.platform.extractAudioOnDesktop
import app.absentmotion.platform.scaledFrame
import app.absentmotion.platform.trimCopyOnDesktop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

private const val STILL_SIDE = 480

private fun needSound(picked: PickedMedia) {
    if (!picked.source.audio) throw ExportError(txt(R.string.tools_no_sound))
}

private fun nonEmpty(out: File) {
    if (out.length() <= 0) throw ExportError(txt(R.string.tools_nothing_made))
}

suspend fun extractAudio(context: Context, picked: PickedMedia, job: AudioJob, progress: (Float) -> Unit): Compressed = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val out = File(compressFolder(app).apply { mkdirs() }, outputName(picked, job.extension, "audio"))
    val uri = picked.uri.toString()
    val durationUs = picked.source.durationUs
    var finished = false
    try {
        needSound(picked)
        when {
            PlatformFeatures.desktop -> extractAudioOnDesktop(uri, job, durationUs, out, progress)
            job.copy -> copyRange(app, uri, 0, Long.MAX_VALUE, false, 0, out, progress, durationUs)
            else -> encodeSound(app, uri, durationUs, job.kbps, out, job.mp3, 0) { progress(it) }
        }
        nonEmpty(out)
        finished = true
        Compressed(out, job.mime, false)
    } finally {
        if (!finished) out.delete()
    }
}

suspend fun trimVideo(context: Context, picked: PickedMedia, job: TrimJob, progress: (Float) -> Unit): Compressed = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val folder = compressFolder(app).apply { mkdirs() }
    val out = File(folder, outputName(picked, "mp4", "trimmed"))
    val sound = File(folder, "sound.m4a")
    val uri = picked.uri.toString()
    val range = job.range
    var finished = false
    try {
        val copied = job.copy && try {
            if (PlatformFeatures.desktop) trimCopyOnDesktop(uri, range.startUs, range.endUs, out, progress)
            else copyRange(app, uri, range.startUs, range.endUs, true, picked.rotation, out, progress, range.lengthUs)
            true
        } catch (_: CannotCopy) { false }
        if (!copied) {
            val plan = encodable(trimVideoJob(picked.source))
            val encoded = plan.audioKbps > 0 && !plan.copyAudio && !PlatformFeatures.desktop
            if (encoded) encodeSound(app, uri, range.lengthUs, plan.audioKbps, sound, false, range.startUs) { progress(it * 0.1f) }
            val soundFrom = if (plan.audioKbps <= 0) null else if (encoded) Uri.fromFile(sound).toString() else uri
            val start = if (encoded) 0.1f else 0f
            runVideo(app, uri, plan, picked.rotation, soundFrom, out, range.lengthUs, range.startUs, range.endUs, soundRanged = !encoded) { progress(start + (1 - start) * it) }
        }
        nonEmpty(out)
        finished = true
        Compressed(out, "video/mp4", true)
    } finally {
        sound.delete()
        if (!finished) out.delete()
    }
}

suspend fun keyframeTimes(context: Context, uri: Uri): LongArray = withContext(Dispatchers.IO) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, uri, null)
        val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
        extractor.selectTrack(track)
        val keys = Stamps()
        var count = 0
        while (extractor.sampleTime >= 0) {
            if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) keys.add(extractor.sampleTime)
            if (++count % 4096 == 0) currentCoroutineContext().ensureActive()
            if (!extractor.advance()) break
        }
        keys.sortedDistinct()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        LongArray(0)
    } finally {
        extractor.release()
    }
}

suspend fun videoStills(context: Context, uri: Uri, timesUs: List<Long>, side: Int = STILL_SIDE, exact: Boolean = false): List<ImageBitmap?> = withContext(Dispatchers.IO) {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, Uri.parse(openableUri(uri.toString())))
        timesUs.map { time ->
            currentCoroutineContext().ensureActive()
            runCatching {
                retriever.scaledFrame(time, if (exact) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side)?.asImageBitmap()
            }.getOrNull()
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        timesUs.map { null }
    } finally {
        retriever.release()
    }
}
