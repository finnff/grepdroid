package com.grepdroid.data.db

import androidx.room.Embedded

/**
 * What the result grid needs to show one image.
 *
 * Lists never load the extracted text: a search can match thousands of rows, and a
 * single row over ~2 MB (a long, text-heavy video) can't be read at all, which would
 * make the whole query fail.
 */
data class ImageHit(
    val mediaStoreId: Long,
    val contentUri: String,
    val displayName: String,
    val dateModified: Long
)

/** What the result grid needs to show one video. See [ImageHit]. */
data class VideoHit(
    val mediaStoreId: Long,
    val contentUri: String,
    val displayName: String,
    val durationMs: Long,
    val dateModified: Long,
    val thumbnailPath: String,
    val hasSpeech: Boolean
)

data class ScoredImageHit(@Embedded val image: ImageHit, val matchPercent: Int)

data class ScoredVideoHit(@Embedded val video: VideoHit, val matchPercent: Int)
