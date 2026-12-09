package app.absentmotion.export

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import app.absentmotion.R
import app.absentmotion.i18n.txt
import java.io.FileDescriptor
import java.nio.ByteBuffer

internal interface SampleSink {
    val negativeTimes: Boolean get() = true

    fun addTrack(format: MediaFormat): Int
    fun start()
    fun write(track: Int, data: ByteBuffer, info: MediaCodec.BufferInfo)
    fun end(track: Int) {}
    fun queued(track: Int): Long = 0
    fun stop()
    fun release()
}

internal class Interleaver(private val emit: (track: Int, data: ByteArray, timeUs: Long, key: Boolean) -> Unit) {
    private class Sample(val data: ByteArray, val timeUs: Long, val key: Boolean)

    private val queues = ArrayList<ArrayDeque<Sample>>()
    private val ended = ArrayList<Boolean>()
    private val bytes = ArrayList<Long>()

    fun addTrack() {
        queues += ArrayDeque<Sample>()
        ended += false
        bytes += 0L
    }

    fun add(track: Int, data: ByteArray, timeUs: Long, key: Boolean) {
        queues[track].addLast(Sample(data, timeUs, key))
        bytes[track] += data.size.toLong()
        flush(all = false)
    }

    fun end(track: Int) {
        ended[track] = true
        flush(all = false)
    }

    fun queued(track: Int): Long = bytes[track]

    fun flush(all: Boolean) {
        while (all || queues.indices.none { queues[it].isEmpty() && !ended[it] }) {
            val next = queues.indices.filter { queues[it].isNotEmpty() }.minByOrNull { queues[it].first().timeUs } ?: return
            val sample = queues[next].removeFirst()
            bytes[next] -= sample.data.size.toLong()
            emit(next, sample.data, sample.timeUs, sample.key)
        }
    }
}

internal class MuxerSink private constructor(
    private val create: () -> MediaMuxer,
    private val rotation: Int = 0,
    existing: MediaMuxer? = null,
) : SampleSink {
    constructor(muxer: MediaMuxer) : this({ muxer }, 0, muxer)
    constructor(fd: FileDescriptor, format: Int, rotation: Int = 0) : this({ MediaMuxer(fd, format) }, rotation)
    constructor(path: String, format: Int = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, rotation: Int = 0) : this({ MediaMuxer(path, format) }, rotation)

    private var muxer: MediaMuxer? = existing
    private val pendingFormats = ArrayList<MediaFormat>()
    private var started = false
    private var stopped = false

    override val negativeTimes: Boolean get() = muxerTakesNegativeTimes(Build.VERSION.SDK_INT)

    override fun addTrack(format: MediaFormat): Int {
        val m = muxer
        if (m != null) return m.addTrack(format)
        pendingFormats += format
        return pendingFormats.lastIndex
    }

    override fun start() {
        val m = muxer ?: create().also { created ->
            if (rotation != 0) created.setOrientationHint(rotation)
            for (f in pendingFormats) created.addTrack(f)
            pendingFormats.clear()
            muxer = created
        }
        m.start()
        started = true
    }

    override fun write(track: Int, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        muxer?.writeSampleData(track, data, info)
    }

    override fun stop() {
        val m = muxer ?: return
        if (started && !stopped) {
            stopped = true
            m.stop()
        }
    }

    override fun release() {
        pendingFormats.clear()
        val m = muxer ?: return
        muxer = null
        if (started && !stopped) {
            stopped = true
            runCatching { m.stop() }
        }
        runCatching { m.release() }
    }
}

internal fun openSink(container: Container, fd: FileDescriptor, fps: Int, bt601: Boolean = false, rotation: Int = 0): SampleSink = when (container) {
    Container.Mp4 -> MuxerSink(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, rotation)
}

internal const val MuxBudgetBytes = 8L shl 20

internal class Mux(
    private val sink: SampleSink, private val tracks: Int, private val budget: Long = Long.MAX_VALUE,
    private val stopped: () -> Boolean = { false }, private val onError: (Throwable) -> Unit,
) {
    val negativeTimes: Boolean get() = sink.negativeTimes

    private var added = 0
    private var started = false
    private var broken = false
    private var released = false
    private val early = ArrayList<Triple<Int, ByteBuffer, MediaCodec.BufferInfo>>()
    private val earlyBytes = HashMap<Int, Long>()
    private val endedEarly = ArrayList<Int>()

    private inline fun <T> guarded(otherwise: T, op: () -> T): T {
        if (broken) return otherwise
        return try { op() } catch (t: Exception) { broken = true; onError(t); otherwise }
    }

    @Synchronized private fun full(track: Int): Boolean =
        !broken && !released && (if (started) sink.queued(track) else earlyBytes[track] ?: 0L) > budget

    @Synchronized fun addTrack(format: MediaFormat): Int = guarded(-1) {
        val id = sink.addTrack(format)
        if (++added == tracks) {
            sink.start()
            started = true
            for ((track, data, info) in early) sink.write(track, data, info)
            early.clear()
            earlyBytes.clear()
            endedEarly.forEach(sink::end)
        }
        id
    }

    fun write(track: Int, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        while (full(track) && !stopped()) Thread.sleep(5)
        put(track, data, info)
    }

    @Synchronized private fun put(track: Int, data: ByteBuffer, info: MediaCodec.BufferInfo) = guarded(Unit) {
        if (started) return@guarded sink.write(track, data, info)
        val copy = ByteBuffer.allocate(info.size)
        copy.put(data.duplicate().apply { position(info.offset); limit(info.offset + info.size) }).flip()
        early += Triple(track, copy, MediaCodec.BufferInfo().also { it.size = info.size; it.presentationTimeUs = info.presentationTimeUs; it.flags = info.flags })
        earlyBytes[track] = (earlyBytes[track] ?: 0L) + info.size
    }

    @Synchronized fun end(track: Int) = guarded(Unit) {
        if (started) sink.end(track) else endedEarly += track
    }

    @Synchronized fun finish() {
        exportCheck(started) { txt(R.string.export_error_no_video) }
        sink.stop()
    }

    @Synchronized fun release() {
        if (!released) { released = true; runCatching { sink.release() } }
    }
}
