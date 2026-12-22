package com.grepdroid.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.IOException

class MediaStoreScanner(private val context: Context) {

    /**
     * Selection fragment excluding media the user can't normally see: pending
     * (still being written) on API 29+ and trashed on API 30+. Empty on older
     * devices so the surrounding query stays valid.
     */
    private fun visibilitySelection(): String = buildString {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            append("${MediaStore.MediaColumns.IS_PENDING} = 0")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (isNotEmpty()) append(" AND ")
            append("${MediaStore.MediaColumns.IS_TRASHED} = 0")
        }
    }

    /**
     * True when a scan sees every image on the phone, so an indexed image missing from it
     * was really deleted. False without permission, when the user shared only some photos
     * (Android 14+), or when the media library is empty, e.g. while it's being rebuilt.
     */
    fun canSeeAllImages(): Boolean =
        hasReadPermission(Manifest.permission.READ_MEDIA_IMAGES) &&
            hasAny(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)

    /** See [canSeeAllImages]. */
    fun canSeeAllVideos(): Boolean =
        hasReadPermission(Manifest.permission.READ_MEDIA_VIDEO) &&
            hasAny(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)

    private fun hasReadPermission(mediaPermission: String): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) mediaPermission
        else Manifest.permission.READ_EXTERNAL_STORAGE
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasAny(collection: Uri): Boolean =
        context.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), null, null, null)
            ?.use { it.moveToFirst() } ?: false

    /** A failed query must not look like an empty gallery. */
    private fun Cursor?.orThrow(): Cursor = this ?: throw IOException("Couldn't read the media library")

    data class ImageBucket(val bucketId: Long, val bucketName: String, val imageCount: Int)

    fun getAvailableBuckets(): List<ImageBucket> {
        val bucketMap = mutableMapOf<Long, Pair<String, Int>>()

        val projection = arrayOf(
            MediaStore.Images.Media.BUCKET_ID,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME
        )

        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            buildString {
                append("${MediaStore.Images.Media.BUCKET_ID} IS NOT NULL")
                val vis = visibilitySelection()
                if (vis.isNotEmpty()) append(" AND $vis")
            },
            null,
            null
        )?.use { cursor ->
            val bucketIdCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_ID)
            val bucketNameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(bucketIdCol)
                val name = cursor.getString(bucketNameCol) ?: "Unknown"
                val existing = bucketMap[id]
                bucketMap[id] = if (existing != null) {
                    existing.first to (existing.second + 1)
                } else {
                    name to 1
                }
            }
        }

        return bucketMap.map { (id, pair) -> ImageBucket(id, pair.first, pair.second) }
            .sortedByDescending { it.imageCount }
    }

    fun scanImages(bucketIds: Set<Long>? = null): Flow<List<ImageItem>> = flow {
        val images = mutableListOf<ImageItem>()

        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_MODIFIED
        )

        val vis = visibilitySelection()
        val selection = if (bucketIds != null && bucketIds.isNotEmpty()) {
            val placeholders = bucketIds.joinToString(",") { "?" }
            buildString {
                append("${MediaStore.Images.Media.BUCKET_ID} IN ($placeholders)")
                if (vis.isNotEmpty()) append(" AND $vis")
            }
        } else {
            buildString {
                append("${MediaStore.Images.Media.BUCKET_ID} IS NOT NULL")
                if (vis.isNotEmpty()) append(" AND $vis")
            }
        }
        val selectionArgs = if (bucketIds != null && bucketIds.isNotEmpty()) {
            bucketIds.map { it.toString() }.toTypedArray()
        } else {
            null
        }

        val sortOrder = "${MediaStore.Images.Media.DATE_MODIFIED} DESC"

        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            sortOrder
        ).orThrow().use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val dateColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                val name = cursor.getString(nameColumn) ?: "Unknown"
                val dateModified = cursor.getLong(dateColumn)

                images.add(
                    ImageItem(
                        mediaStoreId = id,
                        displayName = name,
                        dateModified = dateModified,
                        contentUri = ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            id
                        ).toString()
                    )
                )
            }
        }

        emit(images)
    }

    data class ImageItem(
        val mediaStoreId: Long,
        val displayName: String,
        val dateModified: Long,
        val contentUri: String
    )

    data class VideoBucket(val bucketId: Long, val bucketName: String, val videoCount: Int)

    data class VideoItem(
        val mediaStoreId: Long,
        val displayName: String,
        val dateModified: Long,
        val contentUri: String,
        val durationMs: Long
    )

    fun getAvailableVideoBuckets(): List<VideoBucket> {
        val bucketMap = mutableMapOf<Long, Pair<String, Int>>()

        val projection = arrayOf(
            MediaStore.Video.Media.BUCKET_ID,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME
        )

        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            buildString {
                append("${MediaStore.Video.Media.BUCKET_ID} IS NOT NULL")
                val vis = visibilitySelection()
                if (vis.isNotEmpty()) append(" AND $vis")
            },
            null,
            null
        )?.use { cursor ->
            val bucketIdCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_ID)
            val bucketNameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(bucketIdCol)
                val name = cursor.getString(bucketNameCol) ?: "Unknown"
                val existing = bucketMap[id]
                bucketMap[id] = if (existing != null) {
                    existing.first to (existing.second + 1)
                } else {
                    name to 1
                }
            }
        }

        return bucketMap.map { (id, pair) -> VideoBucket(id, pair.first, pair.second) }
            .sortedByDescending { it.videoCount }
    }

    fun scanVideos(bucketIds: Set<Long>? = null): Flow<List<VideoItem>> = flow {
        val videos = mutableListOf<VideoItem>()

        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DURATION
        )

        val vis = visibilitySelection()
        val selection = if (bucketIds != null && bucketIds.isNotEmpty()) {
            val placeholders = bucketIds.joinToString(",") { "?" }
            buildString {
                append("${MediaStore.Video.Media.BUCKET_ID} IN ($placeholders)")
                if (vis.isNotEmpty()) append(" AND $vis")
            }
        } else {
            buildString {
                append("${MediaStore.Video.Media.BUCKET_ID} IS NOT NULL")
                if (vis.isNotEmpty()) append(" AND $vis")
            }
        }

        val selectionArgs = if (bucketIds != null && bucketIds.isNotEmpty()) {
            bucketIds.map { it.toString() }.toTypedArray()
        } else {
            null
        }

        val sortOrder = "${MediaStore.Video.Media.DATE_MODIFIED} DESC"

        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            sortOrder
        ).orThrow().use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val dateColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
            val durationColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                val name = cursor.getString(nameColumn) ?: "Unknown"
                val dateModified = cursor.getLong(dateColumn)
                val durationMs = cursor.getLong(durationColumn)

                videos.add(
                    VideoItem(
                        mediaStoreId = id,
                        displayName = name,
                        dateModified = dateModified,
                        contentUri = ContentUris.withAppendedId(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            id
                        ).toString(),
                        durationMs = durationMs
                    )
                )
            }
        }

        emit(videos)
    }
}
