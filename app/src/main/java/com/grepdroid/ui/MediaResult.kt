package com.grepdroid.ui

import com.grepdroid.data.db.ImageHit
import com.grepdroid.data.db.VideoHit

sealed class MediaResult {
    abstract val id: Long
    abstract val contentUri: String
    abstract val displayName: String
    abstract val dateModified: Long
    abstract val matchPercent: Int?

    data class Image(
        val image: ImageHit,
        override val matchPercent: Int? = null
    ) : MediaResult() {
        override val id: Long get() = image.mediaStoreId
        override val contentUri: String get() = image.contentUri
        override val displayName: String get() = image.displayName
        override val dateModified: Long get() = image.dateModified
    }

    data class Video(
        val video: VideoHit,
        override val matchPercent: Int? = null
    ) : MediaResult() {
        override val id: Long get() = video.mediaStoreId
        override val contentUri: String get() = video.contentUri
        override val displayName: String get() = video.displayName
        override val dateModified: Long get() = video.dateModified
        val durationMs: Long get() = video.durationMs
        val thumbnailPath: String get() = video.thumbnailPath
        val hasSpeech: Boolean get() = video.hasSpeech
    }
}
