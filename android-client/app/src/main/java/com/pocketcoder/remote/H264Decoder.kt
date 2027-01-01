package com.pocketcoder.remote

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import com.pocketcoder.protocol.*
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Hardware decoding straight to a Surface; no JPEG/Bitmap allocation or playback prebuffer. */
internal fun decodeVideo(input: InputStream, surface: Surface, codec: VideoCodec, running: () -> Boolean, onSize: (Int, Int) -> Unit, onPacket: (VideoPacket) -> Unit = {}, onDecoded: (Long) -> Unit = {}) {
    val reader = VideoReader(input)
    val first = reader.next() ?: throw IOException("Empty video stream")
    val nals = nalUnits(first.bytes)
    val parameters = codec.parameterSets.map { type -> nals.firstOrNull { codec.type(it) == type } ?: throw IOException("Missing ${codec.id} parameter set $type") }
    val format = MediaFormat.createVideoFormat(codec.mime, reader.header.width, reader.header.height).apply {
        // MediaCodec wants HEVC parameter sets joined in one buffer, H.264 ones in separate buffers.
        if (codec == VideoCodec.HEVC) setByteBuffer("csd-0", ByteBuffer.wrap(parameters.fold(ByteArray(0)) { all, nal -> all + annexB(nal) }))
        else parameters.forEachIndexed { index, nal -> setByteBuffer("csd-$index", ByteBuffer.wrap(annexB(nal))) }
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2_097_152)
        setInteger(MediaFormat.KEY_FRAME_RATE, reader.header.fps)
        setFloat(MediaFormat.KEY_OPERATING_RATE, reader.header.fps.toFloat())
        setInteger(MediaFormat.KEY_PRIORITY, 0)
        if (Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
    }
    val decoder = MediaCodec.createDecoderByType(codec.mime)
    val draining = AtomicBoolean(true)
    val error = AtomicReference<Exception?>()
    var outputThread: Thread? = null
    val lastOutput = AtomicLong(System.nanoTime())
    val fedSinceOutput = AtomicInteger()
    // Data keeps arriving but nothing comes out: reconnecting is the only way to get a fresh keyframe.
    fun checkFrozen() {
        if (fedSinceOutput.get() >= 20 && System.nanoTime() - lastOutput.get() > FROZEN_NS) throw VideoFrozenException()
    }
    val received = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    try {
        decoder.configure(format, surface, null, 0)
        decoder.start()
        outputThread = Thread({
            val info = MediaCodec.BufferInfo()
            var firstFrame = true
            try {
                while (draining.get() && running()) {
                    var latest = decoder.dequeueOutputBuffer(info, 10000)
                    var latestPts = info.presentationTimeUs
                    if (latest < 0) continue
                    lastOutput.set(System.nanoTime()); fedSinceOutput.set(0)
                    // If rendering fell behind, discard old decoded frames and render the latest.
                    for (i in 0 until 7) {
                        val next = decoder.dequeueOutputBuffer(info, 0)
                        if (next < 0) break
                        decoder.releaseOutputBuffer(latest, false)
                        received.remove(latestPts)
                        latest = next; latestPts = info.presentationTimeUs
                    }
                    received.remove(latestPts)?.let { onDecoded((System.nanoTime() - it) / 1_000_000) }
                    decoder.releaseOutputBuffer(latest, true)
                    if (firstFrame) { firstFrame = false; onSize(reader.header.width, reader.header.height) }
                }
            } catch (e: Exception) { if (draining.get() && running()) error.set(e) }
        }, "pocketcoder-video-render").also { it.start() }
        var packet: VideoPacket? = first
        var number = 0L
        while (running() && surface.isValid) {
            val frame = packet ?: break
            val receivedAt = System.nanoTime()
            onPacket(frame)
            checkFrozen()
            error.get()?.let { throw IOException("Video decoder failed", it) }
            var index = decoder.dequeueInputBuffer(10000)
            val waiting = System.nanoTime()
            while (index < 0 && running()) {
                if (System.nanoTime() - waiting > FROZEN_NS) throw VideoFrozenException()
                error.get()?.let { throw IOException("Video decoder failed", it) }
                index = decoder.dequeueInputBuffer(10000)
            }
            if (index < 0 || !running()) break
            val buffer = decoder.getInputBuffer(index) ?: throw IOException("Missing video input buffer")
            buffer.clear()
            if (buffer.remaining() < frame.bytes.size) throw IOException("Encoded frame too large")
            buffer.put(frame.bytes)
            val pts = number++ * 1_000_000L / reader.header.fps
            if (received.size > 256) received.clear()
            received[pts] = receivedAt
            decoder.queueInputBuffer(index, 0, frame.bytes.size, pts, 0)
            fedSinceOutput.incrementAndGet()
            packet = reader.next()
        }
        if (running()) throw IOException("Video stream ended")
    } finally {
        draining.set(false)
        outputThread?.join(1500)
        try { decoder.stop() } catch (_: Exception) { }
        decoder.release()
    }
}

private const val FROZEN_NS = 2_500_000_000L
internal class VideoFrozenException : IOException("화면 갱신이 멈춰 영상을 다시 시작합니다")

/** Software HEVC decoding would be slower than hardware H.264, so only real hardware support counts. */
internal fun hardwareHevc(): Boolean = try {
    android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
        !info.isEncoder && info.supportedTypes.any { it.equals("video/hevc", true) } &&
            if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated else !info.name.startsWith("OMX.google.") && !info.name.startsWith("c2.android.")
    }
} catch (_: Exception) { false }
