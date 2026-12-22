package com.grepdroid.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow
import androidx.sqlite.db.SupportSQLiteQuery

data class TrackedVideo(
    val mediaStoreId: Long,
    val dateModified: Long
)

data class UntranscribedVideo(
    val mediaStoreId: Long,
    val contentUri: String
)

data class VideoThumbnail(
    val mediaStoreId: Long,
    val contentUri: String,
    val thumbnailPath: String
)

/** In characters, of at most 4 bytes each: stays well below the ~2 MB row limit. */
internal const val TEXT_CHUNK = 256 * 1024

/** Joins the pieces [read] returns for each 1-based start position until one comes up short. */
private inline fun readInChunks(read: (start: Int) -> String): String = buildString {
    var start = 1
    while (true) {
        val chunk = read(start)
        append(chunk)
        // SQLite counts an emoji as one character, Kotlin as two.
        if (chunk.codePointCount(0, chunk.length) < TEXT_CHUNK) break
        start += TEXT_CHUNK
    }
}

@Dao
interface VideoDao {

    /** Every match, unordered. [match] must come from [com.grepdroid.data.FtsQuery]. */
    @Query("SELECT mediaStoreId, contentUri, displayName, durationMs, dateModified, thumbnailPath, transcript != '' AS hasSpeech FROM scanned_videos WHERE mediaStoreId IN (SELECT rowid FROM scanned_videos_fts WHERE scanned_videos_fts MATCH :match)")
    fun search(match: String): Flow<List<VideoHit>>

    @Query("SELECT mediaStoreId, dateModified FROM scanned_videos")
    fun getAllTracked(): Flow<List<TrackedVideo>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(video: ScannedVideo)

    /** At most [MAX_SQL_IDS] ids at a time. */
    @Query("DELETE FROM scanned_videos WHERE mediaStoreId IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("SELECT mediaStoreId, contentUri, thumbnailPath FROM scanned_videos")
    suspend fun getThumbnails(): List<VideoThumbnail>

    @Query("UPDATE scanned_videos SET thumbnailPath = :path WHERE mediaStoreId = :mediaStoreId")
    suspend fun updateThumbnailPath(mediaStoreId: Long, path: String)

    /**
     * The whole row. Its text is read in pieces, because Android can't read a row over
     * ~2 MB in one go and a long, text-heavy video can exceed that.
     */
    @Transaction
    suspend fun getById(mediaStoreId: Long): ScannedVideo? =
        getWithoutText(mediaStoreId)?.copy(
            extractedText = readInChunks { extractedTextChunk(mediaStoreId, it, TEXT_CHUNK) },
            frameTimestampsJson = readInChunks { frameTimestampsChunk(mediaStoreId, it, TEXT_CHUNK) },
            transcript = readInChunks { transcriptChunk(mediaStoreId, it, TEXT_CHUNK) },
            transcriptSegmentsJson = readInChunks { transcriptSegmentsChunk(mediaStoreId, it, TEXT_CHUNK) }
        )

    @Query("SELECT mediaStoreId, contentUri, displayName, durationMs, dateModified, '' AS extractedText, '' AS frameTimestampsJson, thumbnailPath, scannedAt, '' AS transcript, '' AS transcriptSegmentsJson, transcribedAt, ocrVersion FROM scanned_videos WHERE mediaStoreId = :mediaStoreId")
    suspend fun getWithoutText(mediaStoreId: Long): ScannedVideo?

    @Query("SELECT substr(extractedText, :start, :count) FROM scanned_videos WHERE mediaStoreId = :mediaStoreId")
    suspend fun extractedTextChunk(mediaStoreId: Long, start: Int, count: Int): String

    @Query("SELECT substr(frameTimestampsJson, :start, :count) FROM scanned_videos WHERE mediaStoreId = :mediaStoreId")
    suspend fun frameTimestampsChunk(mediaStoreId: Long, start: Int, count: Int): String

    @Query("SELECT substr(transcript, :start, :count) FROM scanned_videos WHERE mediaStoreId = :mediaStoreId")
    suspend fun transcriptChunk(mediaStoreId: Long, start: Int, count: Int): String

    @Query("SELECT substr(transcriptSegmentsJson, :start, :count) FROM scanned_videos WHERE mediaStoreId = :mediaStoreId")
    suspend fun transcriptSegmentsChunk(mediaStoreId: Long, start: Int, count: Int): String

    @Query("SELECT mediaStoreId, contentUri, dateModified FROM scanned_videos WHERE ocrVersion < :version ORDER BY dateModified DESC")
    suspend fun getOutdated(version: Int): List<OutdatedItem>

    /** Leaves the transcript alone. Does nothing if the video was indexed again with another [dateModified] in the meantime. */
    @Query("UPDATE scanned_videos SET extractedText = :text, frameTimestampsJson = :framesJson, scannedAt = :scannedAt, ocrVersion = :version WHERE mediaStoreId = :mediaStoreId AND dateModified = :dateModified")
    suspend fun updateText(mediaStoreId: Long, dateModified: Long, text: String, framesJson: String, scannedAt: Long, version: Int)

    @Query("SELECT mediaStoreId, contentUri FROM scanned_videos WHERE transcribedAt = 0 ORDER BY dateModified DESC")
    suspend fun getUntranscribed(): List<UntranscribedVideo>

    @Query("UPDATE scanned_videos SET transcript = :transcript, transcriptSegmentsJson = :segmentsJson, transcribedAt = :transcribedAt WHERE mediaStoreId = :mediaStoreId")
    suspend fun updateTranscript(mediaStoreId: Long, transcript: String, segmentsJson: String, transcribedAt: Long)

    /** Every match, unordered. [query] must come from [com.grepdroid.data.FuzzyQuery]. */
    @RawQuery
    suspend fun searchFuzzy(query: SupportSQLiteQuery): List<ScoredVideoHit>

    @Query("SELECT COUNT(*) FROM scanned_videos")
    fun getTotalCount(): Flow<Int>
}
