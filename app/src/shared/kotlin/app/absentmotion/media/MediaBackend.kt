package app.absentmotion.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import app.absentmotion.platform.scaledFrame
import app.absentmotion.platform.tileFrame
import java.nio.ByteBuffer

internal interface Demuxer {
    val trackCount: Int
    val sampleTime: Long
    val hasSample: Boolean
    val sampleFlags: Int
    fun getTrackFormat(index: Int): MediaFormat
    fun selectTrack(index: Int)
    fun advance(): Boolean
    fun readSampleData(buffer: ByteBuffer, offset: Int): Int
    fun seekTo(timeUs: Long, mode: Int)
    fun release()
}

internal interface FrameGrabber {
    fun extractMetadata(key: Int): String?
    fun scaledFrame(timeUs: Long, option: Int, width: Int, height: Int): Bitmap?
    fun tileFrame(timeUs: Long, nearUs: Long, width: Int, height: Int): Bitmap? = scaledFrame(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, width, height)
    fun release()
}

internal fun Demuxer.hasTrack(kind: String): Boolean = (0 until trackCount).any { track ->
    getTrackFormat(track).getString(MediaFormat.KEY_MIME)?.startsWith(kind) == true
}

internal fun openDemuxer(context: Context, uri: Uri, kind: String): Demuxer {
    val extractor = MediaExtractor()
    try { extractor.setDataSource(context, uri, null) } catch (e: Exception) { extractor.release(); throw e }
    return SystemDemuxer(extractor)
}

internal fun openGrabber(context: Context, uri: Uri): FrameGrabber {
    val retriever = MediaMetadataRetriever()
    try { retriever.setDataSource(context, uri) } catch (e: Exception) { retriever.release(); throw e }
    return SystemGrabber(retriever)
}

internal fun firstFrame(context: Context, uri: Uri, size: Int): Bitmap? = openGrabber(context, uri).run {
    try { scaledFrame(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size, size) } finally { release() }
}

private class SystemDemuxer(private val extractor: MediaExtractor) : Demuxer {
    override val trackCount get() = extractor.trackCount
    override val sampleTime get() = extractor.sampleTime
    override val hasSample get() = if (android.os.Build.VERSION.SDK_INT >= 28) extractor.sampleSize >= 0 else extractor.sampleTime >= 0
    override val sampleFlags get() = extractor.sampleFlags
    override fun getTrackFormat(index: Int): MediaFormat = extractor.getTrackFormat(index)
    override fun selectTrack(index: Int) = extractor.selectTrack(index)
    override fun advance() = extractor.advance()
    override fun readSampleData(buffer: ByteBuffer, offset: Int) = extractor.readSampleData(buffer, offset)
    override fun seekTo(timeUs: Long, mode: Int) = extractor.seekTo(timeUs, mode)
    override fun release() = extractor.release()
}

private class SystemGrabber(private val retriever: MediaMetadataRetriever) : FrameGrabber {
    override fun extractMetadata(key: Int): String? = retriever.extractMetadata(key)
    override fun scaledFrame(timeUs: Long, option: Int, width: Int, height: Int): Bitmap? = retriever.scaledFrame(timeUs, option, width, height)
    override fun tileFrame(timeUs: Long, nearUs: Long, width: Int, height: Int): Bitmap? = retriever.tileFrame(timeUs, nearUs, width, height)
    override fun release() = retriever.release()
}
