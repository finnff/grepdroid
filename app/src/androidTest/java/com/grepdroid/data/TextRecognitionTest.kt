package com.grepdroid.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Reads real images and videos with the real text recognition. */
@RunWith(AndroidJUnit4::class)
class TextRecognitionTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "text-recognition-test").apply { mkdirs() }
    private val ocr = OcrProcessor(context)
    private val words = listOf("amber", "bridge", "candle", "dragon", "engine", "forest", "garden", "hammer", "island", "jungle")

    @After
    fun cleanUp() {
        ocr.cleanup()
        dir.deleteRecursively()
        VideoProcessor(context, ocr).deleteThumbnail(VIDEO_ID)
    }

    private fun uri(file: File) = Uri.fromFile(file).toString()

    private fun textImage(width: Int, lines: List<String>, textSize: Float, lineHeight: Int): File {
        val bitmap = Bitmap.createBitmap(width, (lines.size + 1) * lineHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap).apply { drawColor(Color.WHITE) }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.textSize = textSize; color = Color.BLACK }
        lines.forEachIndexed { i, line -> canvas.drawText(line, 40f, (i + 1f) * lineHeight, paint) }
        return File(dir, "image.png").also { file ->
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    @Test
    fun everyLineOfALongScreenshotIsReadOnce() = runBlocking {
        val lines = List(200) { "${words[it % 10]} number ${1000 + it * 7}" }
        val text = ocr.extractTextFromUri(uri(textImage(1080, lines, textSize = 34f, lineHeight = 70)))!!
        val counts = lines.map { line -> Regex.fromLiteral(line.substringAfterLast(' ')).findAll(text).count() }
        assertTrue("found ${counts.count { it > 0 }} of ${lines.size}", counts.count { it > 0 } >= 190)
        // A line on a border between sections may be read slightly differently by each.
        assertTrue("read twice: ${counts.count { it > 1 }}", counts.count { it > 1 } <= 2)
    }

    @Test
    fun anUnreadableImageIsNotTheSameAsAnImageWithoutText() = runBlocking {
        assertNull(ocr.extractTextFromUri(uri(File(dir, "broken.jpg").apply { writeText("not an image") })))
        assertNull(ocr.extractTextFromUri(uri(File(dir, "missing.jpg"))))
        assertEquals("", ocr.extractTextFromUri(uri(textImage(600, listOf(""), textSize = 30f, lineHeight = 300))))
        assertEquals("", ocr.extractTextFromUri(uri(textImage(20, listOf(""), textSize = 5f, lineHeight = 10))))
    }

    private fun checkVideo(asset: String) = runBlocking {
        val file = File(dir, asset)
        InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val video = VideoProcessor(context, ocr).process(uri(file), VIDEO_ID)!!
        assertEquals(words.indices.map { it * 1000L }, video.frames.map { it.timestampMs })
        // Each word is on screen for one second, and only the very first frame is a keyframe.
        assertEquals(words, video.frames.map { it.text.trim().lowercase() })
        assertTrue(File(video.thumbnailPath).length() > 0)
    }

    @Test
    fun textBetweenKeyframesIsRead() = checkVideo("words.mp4")

    @Test
    fun rotatedVideoIsReadUpright() = checkVideo("words_rotated.mp4")

    @Test
    fun tenBitVideoIsRead() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, 640, 360).apply {
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
        }
        assumeTrue(MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format) != null)
        checkVideo("words_10bit.mp4")
    }

    private companion object {
        const val VIDEO_ID = -42L
    }
}
