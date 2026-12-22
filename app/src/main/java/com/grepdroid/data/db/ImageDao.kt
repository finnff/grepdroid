package com.grepdroid.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow
import androidx.sqlite.db.SupportSQLiteQuery

data class TrackedImage(
    val mediaStoreId: Long,
    val dateModified: Long
)

/** An item whose text was read by an older [OCR_VERSION]. */
data class OutdatedItem(
    val mediaStoreId: Long,
    val contentUri: String,
    val dateModified: Long
)

/** Before Android 12, SQLite accepts at most 999 values in one statement. */
const val MAX_SQL_IDS = 900

@Dao
interface ImageDao {
    
    /** Every match, unordered. [match] must come from [com.grepdroid.data.FtsQuery]. */
    @Query("SELECT mediaStoreId, contentUri, displayName, dateModified FROM scanned_images WHERE mediaStoreId IN (SELECT rowid FROM scanned_images_fts WHERE scanned_images_fts MATCH :match)")
    fun search(match: String): Flow<List<ImageHit>>
    
    @Query("SELECT mediaStoreId, dateModified FROM scanned_images")
    fun getAllTracked(): Flow<List<TrackedImage>>
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(image: ScannedImage)
    
    @Query("SELECT mediaStoreId, contentUri, dateModified FROM scanned_images WHERE ocrVersion < :version ORDER BY dateModified DESC")
    suspend fun getOutdated(version: Int): List<OutdatedItem>

    /** Does nothing if the image was indexed again with another [dateModified] in the meantime. */
    @Query("UPDATE scanned_images SET extractedText = :text, scannedAt = :scannedAt, ocrVersion = :version WHERE mediaStoreId = :mediaStoreId AND dateModified = :dateModified")
    suspend fun updateText(mediaStoreId: Long, dateModified: Long, text: String, scannedAt: Long, version: Int)

    /** At most [MAX_SQL_IDS] ids at a time. */
    @Query("DELETE FROM scanned_images WHERE mediaStoreId IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM scanned_images WHERE mediaStoreId NOT IN (:ids)")
    suspend fun deleteNotIn(ids: List<Long>)
    
    @Query("SELECT * FROM scanned_images WHERE mediaStoreId = :mediaStoreId")
    suspend fun getById(mediaStoreId: Long): ScannedImage?

    /** Every match, unordered. [query] must come from [com.grepdroid.data.FuzzyQuery]. */
    @RawQuery
    suspend fun searchFuzzy(query: SupportSQLiteQuery): List<ScoredImageHit>

    @Query("SELECT COUNT(*) FROM scanned_images")
    fun getTotalCount(): Flow<Int>
}
