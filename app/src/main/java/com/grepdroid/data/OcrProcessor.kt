package com.grepdroid.data

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import kotlin.math.abs

class OcrProcessor(private val context: Context) {

    private val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    /** The text in an image, or null when the image couldn't be read. */
    suspend fun extractTextFromUri(contentUri: String): String? = withContext(Dispatchers.IO) {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open(contentUri).use { BitmapFactory.decodeStream(it, null, bounds) }
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width <= 0 || height <= 0) throw IOException("Not a readable image")
            if (minOf(width, height) < OcrSections.MIN_SIDE) return@withContext ""
            val rotation = readOrientationDegrees(contentUri)

            val sections = if (OcrSections.isNeeded(width, height)) openRegions(contentUri) else null
            if (sections != null) {
                readInSections(sections, width, height, rotation)
            } else {
                val options = BitmapFactory.Options().apply { inSampleSize = OcrSections.sampleSize(width, height) }
                val bitmap = open(contentUri).use { BitmapFactory.decodeStream(it, null, options) }
                    ?: throw IOException("Failed to decode bitmap")
                try {
                    recognize(InputImage.fromBitmap(bitmap, rotation)).text
                } finally {
                    bitmap.recycle()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /** The text in [image], or null when recognition failed. */
    suspend fun extractText(image: InputImage): String? =
        try {
            recognize(image).text
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }

    private suspend fun recognize(image: InputImage): Text = textRecognizer.process(image).await()

    private fun open(contentUri: String): InputStream =
        context.contentResolver.openInputStream(Uri.parse(contentUri)) ?: throw IOException("Cannot open content URI")

    /** Null for formats that can only be decoded whole, such as GIF. */
    @Suppress("DEPRECATION") // The replacement needs Android 12.
    private fun openRegions(contentUri: String): BitmapRegionDecoder? =
        try {
            open(contentUri).use { BitmapRegionDecoder.newInstance(it, false) }
        } catch (e: IOException) {
            null
        }

    /** Reads a very long image piece by piece, because shrinking it to fit makes its text unreadable. */
    private suspend fun readInSections(decoder: BitmapRegionDecoder, width: Int, height: Int, rotation: Int): String {
        val options = BitmapFactory.Options().apply { inSampleSize = OcrSections.sectionSampleSize(width, height) }
        val vertical = height >= width
        val kept = mutableListOf<Pair<String, Float>>()
        try {
            for (section in OcrSections.split(width, height)) {
                val region = if (vertical) Rect(0, section.start, width, section.end)
                else Rect(section.start, 0, section.end, height)
                val bitmap = decoder.decodeRegion(region, options) ?: throw IOException("Failed to decode region")
                val text = try {
                    recognize(InputImage.fromBitmap(bitmap, rotation))
                } finally {
                    bitmap.recycle()
                }
                for (line in text.textBlocks.flatMap { it.lines }) {
                    // Sections overlap, so a line near an edge is seen twice; the section that
                    // has most of it keeps it. Right at the border both may, and then the copy
                    // is dropped. Sideways sections can cut through a line, so there both
                    // halves are kept.
                    val box = line.boundingBox
                    var centre = 0f
                    if (vertical && rotation == 0 && box != null) {
                        centre = section.start + box.exactCenterY() * options.inSampleSize
                        val height = box.height() * options.inSampleSize
                        if (centre < section.ownStart - height / 2f || centre > section.ownEnd + height / 2f) continue
                        if (kept.any { (text, at) -> text == line.text && abs(at - centre) < height / 2f }) continue
                    }
                    kept += line.text to centre
                }
            }
        } finally {
            decoder.recycle()
        }
        return kept.joinToString("\n") { it.first }
    }

    /**
     * EXIF orientation that [BitmapFactory] ignores but ML Kit needs to read
     * the image upright. Returns clockwise degrees (0/90/180/270) for content
     * URIs, 0 on any error or for formats without orientation metadata.
     */
    private fun readOrientationDegrees(contentUri: String): Int =
        try {
            context.contentResolver.openFileDescriptor(Uri.parse(contentUri), "r")?.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                when (exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        } catch (e: Exception) {
            e.printStackTrace()
            0
        }

    fun cleanup() {
        textRecognizer.close()
    }
}
