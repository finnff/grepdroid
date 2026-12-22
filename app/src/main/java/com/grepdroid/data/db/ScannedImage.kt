package com.grepdroid.data.db

import androidx.room.*

@Entity(tableName = "scanned_images")
data class ScannedImage(
    @PrimaryKey
    val mediaStoreId: Long,
    val contentUri: String,
    val displayName: String,
    val dateModified: Long,
    val extractedText: String,
    val scannedAt: Long
)

// unicode61 ignores accents and the case of every letter, not just A-Z.
@Fts4(contentEntity = ScannedImage::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "scanned_images_fts")
data class ScannedImageFts(
    val extractedText: String
)

@Entity(tableName = "scanned_videos")
data class ScannedVideo(
    @PrimaryKey
    val mediaStoreId: Long,
    val contentUri: String,
    val displayName: String,
    val durationMs: Long,
    val dateModified: Long,
    val extractedText: String,
    val frameTimestampsJson: String,
    val thumbnailPath: String,
    val scannedAt: Long,
    /** Everything said in the video, one line per speech segment. Kept apart from the OCR text. */
    @ColumnInfo(defaultValue = "")
    val transcript: String = "",
    /** JSON `[{"t":startMs,"e":endMs,"text":...}]`, one entry per speech segment. */
    @ColumnInfo(defaultValue = "")
    val transcriptSegmentsJson: String = "",
    /** 0 = not transcribed yet, [TRANSCRIBE_FAILED] = audio couldn't be read, otherwise when it was done. */
    @ColumnInfo(defaultValue = "0")
    val transcribedAt: Long = 0
) {
    companion object {
        const val TRANSCRIBE_FAILED = -1L
    }
}

@Fts4(contentEntity = ScannedVideo::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "scanned_videos_fts")
data class ScannedVideoFts(
    val extractedText: String,
    val transcript: String
)
