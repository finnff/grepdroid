package com.grepdroid.data

import android.content.Context
import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Reads what a video shows at every multiple of an interval by decoding it once from
 * start to end. That is much faster than seeking to each exact moment, and unlike
 * jumping between keyframes it doesn't miss what appears in between.
 */
internal object VideoFrames {

    private const val DEQUEUE_TIMEOUT_US = 10_000L

    /** A decoder that produces nothing for this long is stuck. */
    private const val STALL_MS = 10_000L

    private val HDR_TRANSFERS = setOf(MediaFormat.COLOR_TRANSFER_ST2084, MediaFormat.COLOR_TRANSFER_HLG)

    /**
     * Calls [onFrame] with the first frame in each interval; the image is only valid during
     * the call. [onFrame] isn't called for intervals in which no new frame starts, as happens
     * in screen recordings of a still screen. Throws when this phone can't decode the video
     * this way.
     */
    suspend fun read(
        context: Context,
        contentUri: String,
        intervalMs: Long,
        onFrame: suspend (timeMs: Long, image: Image, rotationDegrees: Int) -> Unit
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var reader: ImageReader? = null
        val callbacks = HandlerThread("video-frames").apply { start() }
        try {
            extractor.setDataSource(context, Uri.parse(contentUri), null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw IOException("No video track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
            // Text recognition can't read HDR frames directly.
            if (format.containsKey(MediaFormat.KEY_COLOR_TRANSFER) &&
                format.getInteger(MediaFormat.KEY_COLOR_TRANSFER) in HDR_TRANSFERS
            ) throw IOException("HDR video")
            // Without this, phones decode at about playback speed to save power.
            format.setInteger(MediaFormat.KEY_PRIORITY, 1)
            format.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
            // The caller gets the rotation; the frames themselves stay as they're stored.
            format.setInteger(MediaFormat.KEY_ROTATION, 0)
            // Otherwise some phones hand out frames compressed in a format of their own.
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatYUV420Flexible)

            // Decoding to a surface keeps frames in graphics memory, so only the few that are
            // read get copied out.
            val frames = ImageReader.newInstance(
                format.getInteger(MediaFormat.KEY_WIDTH), format.getInteger(MediaFormat.KEY_HEIGHT),
                ImageFormat.YUV_420_888, 2
            )
            reader = frames
            val arrived = Semaphore(0)
            frames.setOnImageAvailableListener({ arrived.release() }, Handler(callbacks.looper))
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, frames.surface, null, 0)
            decoder.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var nextUs = 0L
            var lastOutputAt = System.currentTimeMillis()
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val i = decoder.dequeueInputBuffer(0)
                    if (i >= 0) {
                        val n = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = decoder.dequeueOutputBuffer(info, if (inputDone) DEQUEUE_TIMEOUT_US else 1_000L)
                if (o < 0) {
                    if (System.currentTimeMillis() - lastOutputAt > STALL_MS) throw IOException("Video decoder stalled")
                    continue
                }
                val wanted = info.size > 0 && info.presentationTimeUs >= nextUs
                // Asking for the pixels of such a compressed frame crashes the whole app.
                if (wanted && !isReadable(decoder.getOutputFormat(o))) throw IOException("Unreadable frame format")
                decoder.releaseOutputBuffer(o, wanted)
                if (wanted) {
                    if (!arrived.tryAcquire(STALL_MS, TimeUnit.MILLISECONDS)) throw IOException("Video frame didn't arrive")
                    val intervalUs = intervalMs * 1000
                    val slot = info.presentationTimeUs / intervalUs
                    frames.acquireNextImage().use { onFrame(slot * intervalMs, it, rotation) }
                    nextUs = (slot + 1) * intervalUs
                }
                lastOutputAt = System.currentTimeMillis()
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            codec?.release()
            reader?.close()
            callbacks.quitSafely()
            extractor.release()
        }
    }

    private fun isReadable(output: MediaFormat) = output.containsKey(MediaFormat.KEY_COLOR_FORMAT) &&
        output.getInteger(MediaFormat.KEY_COLOR_FORMAT) != CodecCapabilities.COLOR_FormatSurface
}
