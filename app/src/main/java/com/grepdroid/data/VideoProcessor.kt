package com.grepdroid.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class FrameOcr(val timestampMs: Long, val text: String)

data class ProcessedVideo(
    val durationMs: Long,
    val frames: List<FrameOcr>,
    val thumbnailPath: String,
    /** False when the picture couldn't be decoded, so whether there's text is unknown. */
    val textWasRead: Boolean = true
) {
    val concatenatedText: String get() = frames.joinToString("\n") { it.text }.trim()

    val framesJson: String get() {
        val arr = JSONArray()
        for (f in frames) {
            if (f.text.isBlank()) continue
            arr.put(JSONObject().put("t", f.timestampMs).put("text", f.text))
        }
        return arr.toString()
    }
}

class VideoProcessor(
    private val context: Context,
    private val ocrProcessor: OcrProcessor,
    private val frameIntervalMs: Long = DEFAULT_FRAME_INTERVAL_MS,
    private val maxFrameDimension: Int = 1280
) {

    suspend fun process(contentUri: String, mediaStoreId: Long): ProcessedVideo? =
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, Uri.parse(contentUri))
                val durationMs = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION
                )?.toLongOrNull() ?: 0L

                if (durationMs <= 0L) return@withContext null

                val texts = readFrames(retriever, contentUri, durationMs)
                val frames = fillGaps(texts, durationMs, frameIntervalMs)

                val thumbnail = retrieveScaledFrame(retriever, 0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                val thumbPath = thumbnail?.let { saveThumbnail(it, mediaStoreId) } ?: ""
                thumbnail?.recycle()

                ProcessedVideo(
                    durationMs = durationMs,
                    frames = frames,
                    thumbnailPath = thumbPath,
                    textWasRead = texts.isNotEmpty()
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                null
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                }
            }
        }

    /** What each frame says, by time. Empty when none could be read. */
    private suspend fun readFrames(
        retriever: MediaMetadataRetriever,
        contentUri: String,
        durationMs: Long
    ): Map<Long, String> {
        val texts = mutableMapOf<Long, String>()
        try {
            VideoFrames.read(context, contentUri, frameIntervalMs) { timeMs, image, rotation ->
                ocrProcessor.extractText(InputImage.fromMediaImage(image, rotation))?.let { texts[timeMs] = it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Slower, but handles more formats, e.g. 10-bit HDR.
            e.printStackTrace()
            texts.clear()
            for (timeMs in 0 until durationMs step frameIntervalMs) {
                currentCoroutineContext().ensureActive()
                val bitmap = retrieveScaledFrame(retriever, timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                if (bitmap == null) {
                    // Don't try every second of a long video this phone can't decode.
                    if (texts.isEmpty() && timeMs >= 2 * frameIntervalMs) break
                    continue
                }
                try {
                    ocrProcessor.extractText(InputImage.fromBitmap(bitmap, 0))?.let { texts[timeMs] = it }
                } finally {
                    bitmap.recycle()
                }
            }
        }
        return texts
    }

    private fun retrieveScaledFrame(retriever: MediaMetadataRetriever, timeUs: Long, option: Int): Bitmap? {
        return try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    timeUs,
                    option,
                    maxFrameDimension,
                    maxFrameDimension
                ) ?: retriever.getFrameAtTime(timeUs, option)
            } else {
                retriever.getFrameAtTime(timeUs, option)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun saveThumbnail(bitmap: Bitmap, mediaStoreId: Long): String {
        val dir = File(context.filesDir, "video_thumbs").apply { mkdirs() }
        val file = File(dir, "thumb_$mediaStoreId.jpg")
        return try {
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
            file.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
            ""
        }
    }

    fun deleteThumbnail(mediaStoreId: Long) {
        val file = File(File(context.filesDir, "video_thumbs"), "thumb_$mediaStoreId.jpg")
        if (file.exists()) file.delete()
    }

    /**
     * Regenerates only the thumbnail for a video (no OCR), used by the
     * "repair missing thumbnails" pass. Samples a frame ~10% into the clip for
     * a more representative still than the very first frame, writing it to
     * filesDir via [saveThumbnail].
     */
    suspend fun regenerateThumbnail(contentUri: String, mediaStoreId: Long): String? =
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, Uri.parse(contentUri))
                val durationMs = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION
                )?.toLongOrNull() ?: 0L
                val timeUs = if (durationMs > 0L) durationMs * 100L else 0L
                val bitmap = retrieveScaledFrame(retriever, timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return@withContext null
                val path = saveThumbnail(bitmap, mediaStoreId)
                bitmap.recycle()
                path.takeIf { it.isNotBlank() }
            } catch (e: Exception) {
                e.printStackTrace()
                null
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                }
            }
        }

    companion object {
        /** Gap between OCR'd frames; also how long each search hit is assumed to stay on screen. */
        const val DEFAULT_FRAME_INTERVAL_MS = 1000L

        /** One entry per interval; where nothing new was read, the last text is still on screen. */
        internal fun fillGaps(texts: Map<Long, String>, durationMs: Long, intervalMs: Long): List<FrameOcr> {
            var current = ""
            return (0 until durationMs step intervalMs).map { timeMs ->
                texts[timeMs]?.let { current = it }
                FrameOcr(timeMs, current)
            }
        }

        fun parseFrames(framesJson: String): List<FrameOcr> {
            if (framesJson.isBlank()) return emptyList()
            return try {
                val arr = JSONArray(framesJson)
                val out = mutableListOf<FrameOcr>()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    out.add(FrameOcr(obj.getLong("t"), obj.getString("text")))
                }
                out
            } catch (e: Exception) {
                e.printStackTrace()
                emptyList()
            }
        }
        /**
         * Decodes a single downscaled frame for the grid press-and-hold preview.
         * Returns null on any failure so the caller keeps showing the static
         * thumbnail. Uses [MediaMetadataRetriever.getScaledFrameAtTime] on API
         * 27+; on API 26 falls back to a full decode plus a manual downscale.
         */
        fun decodePreviewFrame(
            retriever: MediaMetadataRetriever,
            timeUs: Long,
            maxDimension: Int = 256
        ): Bitmap? = try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    maxDimension,
                    maxDimension
                ) ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?.let { scaleDown(it, maxDimension) }
            } else {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?.let { scaleDown(it, maxDimension) }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }

        private fun scaleDown(src: Bitmap, maxDimension: Int): Bitmap {
            val maxSide = maxOf(src.width, src.height)
            if (maxSide <= maxDimension) return src
            val ratio = maxDimension.toFloat() / maxSide
            val scaled = Bitmap.createScaledBitmap(
                src,
                (src.width * ratio).toInt().coerceAtLeast(1),
                (src.height * ratio).toInt().coerceAtLeast(1),
                true
            )
            if (scaled !== src) src.recycle()
            return scaled
        }
    }
}
