package com.grepdroid.data

import android.content.Context
import android.content.SharedPreferences

class UserPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("grepdroid_prefs", Context.MODE_PRIVATE)

    /** Null until chosen in this version of the app; see [oldSelectedBucketIds]. */
    var imageFolders: FolderSelection?
        get() = getFolders(KEY_UNTICKED_IMAGE_FOLDERS, KEY_NO_IMAGE_FOLDERS)
        set(value) = setFolders(KEY_UNTICKED_IMAGE_FOLDERS, KEY_NO_IMAGE_FOLDERS, value)

    /** Null until chosen in this version of the app; see [oldSelectedVideoBucketIds]. */
    var videoFolders: FolderSelection?
        get() = getFolders(KEY_UNTICKED_VIDEO_FOLDERS, KEY_NO_VIDEO_FOLDERS)
        set(value) = setFolders(KEY_UNTICKED_VIDEO_FOLDERS, KEY_NO_VIDEO_FOLDERS, value)

    /** Up to version 2.3 the ticked folders were stored instead, with empty meaning all. */
    val oldSelectedBucketIds: Set<Long> get() = getIds(KEY_BUCKET_IDS).orEmpty()

    /** See [oldSelectedBucketIds]. */
    val oldSelectedVideoBucketIds: Set<Long> get() = getIds(KEY_VIDEO_BUCKET_IDS).orEmpty()

    private fun getIds(key: String): Set<Long>? =
        prefs.getStringSet(key, null)?.mapNotNull { it.toLongOrNull() }?.toSet()

    private fun getFolders(untickedKey: String, noneKey: String): FolderSelection? =
        getIds(untickedKey)?.let { FolderSelection(it, prefs.getBoolean(noneKey, false)) }

    private fun setFolders(untickedKey: String, noneKey: String, value: FolderSelection?) {
        prefs.edit()
            .putStringSet(untickedKey, value?.unticked?.map { it.toString() }?.toSet())
            .putBoolean(noneKey, value?.none ?: false)
            .apply()
    }

    var useFuzzySearch: Boolean
        get() = prefs.getBoolean(KEY_FUZZY_SEARCH, false)
        set(value) {
            prefs.edit().putBoolean(KEY_FUZZY_SEARCH, value).apply()
        }

    var gridColumns: Int
        get() = prefs.getInt(KEY_GRID_COLUMNS, 3)
        set(value) {
            prefs.edit().putInt(KEY_GRID_COLUMNS, value).apply()
        }

    var sortOrder: String
        get() = prefs.getString(KEY_SORT_ORDER, "BEST_MATCH") ?: "BEST_MATCH"
        set(value) {
            prefs.edit().putString(KEY_SORT_ORDER, value).apply()
        }

    var indexVideos: Boolean
        get() = prefs.getBoolean(KEY_INDEX_VIDEOS, false)
        set(value) {
            prefs.edit().putBoolean(KEY_INDEX_VIDEOS, value).apply()
        }

    var defaultGalleryPackage: String?
        get() = prefs.getString(KEY_DEFAULT_GALLERY_PKG, null)
        set(value) {
            prefs.edit().putString(KEY_DEFAULT_GALLERY_PKG, value).apply()
        }

    var defaultVideoPlayerPackage: String?
        get() = prefs.getString(KEY_DEFAULT_VIDEO_PLAYER_PKG, null)
        set(value) {
            prefs.edit().putString(KEY_DEFAULT_VIDEO_PLAYER_PKG, value).apply()
        }

    var mediaFilter: String
        get() = prefs.getString(KEY_MEDIA_FILTER, "BOTH") ?: "BOTH"
        set(value) {
            prefs.edit().putString(KEY_MEDIA_FILTER, value).apply()
        }

    var hideRepeatedLines: Boolean
        get() = prefs.getBoolean(KEY_HIDE_REPEATED_LINES, false)
        set(value) {
            prefs.edit().putBoolean(KEY_HIDE_REPEATED_LINES, value).apply()
        }

    /** Transcribe the speech in indexed videos (needs the speech model downloaded). */
    var transcribeSpeech: Boolean
        get() = prefs.getBoolean(KEY_TRANSCRIBE_SPEECH, false)
        set(value) {
            prefs.edit().putBoolean(KEY_TRANSCRIBE_SPEECH, value).apply()
        }

    companion object {
        private const val KEY_BUCKET_IDS = "selected_bucket_ids"
        private const val KEY_UNTICKED_IMAGE_FOLDERS = "unticked_image_folders"
        private const val KEY_NO_IMAGE_FOLDERS = "no_image_folders"
        private const val KEY_UNTICKED_VIDEO_FOLDERS = "unticked_video_folders"
        private const val KEY_NO_VIDEO_FOLDERS = "no_video_folders"
        private const val KEY_FUZZY_SEARCH = "use_fuzzy_search"
        private const val KEY_GRID_COLUMNS = "grid_columns"
        private const val KEY_SORT_ORDER = "sort_order"
        private const val KEY_INDEX_VIDEOS = "index_videos"
        private const val KEY_VIDEO_BUCKET_IDS = "selected_video_bucket_ids"
        private const val KEY_DEFAULT_GALLERY_PKG = "default_gallery_pkg"
        private const val KEY_DEFAULT_VIDEO_PLAYER_PKG = "default_video_player_pkg"
        private const val KEY_MEDIA_FILTER = "media_filter"
        private const val KEY_HIDE_REPEATED_LINES = "hide_repeated_lines"
        private const val KEY_TRANSCRIBE_SPEECH = "transcribe_speech"
    }
}
