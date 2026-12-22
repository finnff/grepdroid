package com.grepdroid.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.grepdroid.data.FtsQuery
import com.grepdroid.data.FuzzyQuery
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Search against the real SQLite on the device. */
@RunWith(AndroidJUnit4::class)
class SearchDatabaseTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: GrepdroidDatabase

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, GrepdroidDatabase::class.java).build()
    }

    @After
    fun teardown() = db.close()

    private suspend fun addImage(id: Long, text: String) =
        db.imageDao().upsert(ScannedImage(id, "content://$id", "$id.jpg", id, text, 0))

    private suspend fun addVideo(id: Long, text: String, transcript: String = "") =
        db.videoDao().upsert(ScannedVideo(id, "content://$id", "$id.mp4", 1000, id, text, "[]", "", 0, transcript))

    private suspend fun images(query: String) =
        db.imageDao().search(FtsQuery.sanitize(query)!!).first().map { it.mediaStoreId }.toSet()

    private suspend fun videos(query: String) =
        db.videoDao().search(FtsQuery.sanitize(query)!!).first().map { it.mediaStoreId }.toSet()

    private suspend fun fuzzy(query: String) =
        db.imageDao().searchFuzzy(FuzzyQuery.images(query)!!).associate { it.image.mediaStoreId to it.matchPercent }

    @Test
    fun everyMatchIsReturned() = runTest {
        for (id in 1L..300L) { addImage(id, "total $id"); addVideo(id, "total $id") }
        val all = (1L..300L).toSet()
        assertEquals(all, images("total"))
        assertEquals(all, videos("total"))
        assertEquals(all, fuzzy("total").keys)
        assertEquals(all, db.videoDao().searchFuzzy(FuzzyQuery.videos("total")!!).map { it.video.mediaStoreId }.toSet())
    }

    @Test
    fun textIsFoundAsTyped() = runTest {
        val texts = listOf(
            "I don't know", "mail jan.de-vries@example.com now", "Total €12.50 paid", "on 12-03-2024 at 14:30",
            "order AB-1234", "say “hello” (world)", "über München", "ein CAFÉ in Paris", "this OR that NEAR here",
            "50% off *today*", "ПРИВЕТ мир"
        )
        texts.forEachIndexed { i, text -> addImage(i + 1L, text) }
        val expected = mapOf(
            "don't" to 1L, "don’t" to 1L, "jan.de-vries@example.com" to 2L, "jan.de" to 2L, "12.50" to 3L, "€12.50" to 3L,
            "12-03-2024" to 4L, "14:30" to 4L, "AB-1234" to 5L, "ab-12" to 5L, "\"hello\"" to 6L, "“hello”" to 6L,
            "(world)" to 6L, "ÜBER" to 7L, "uber" to 7L, "munchen" to 7L, "café" to 8L, "Café" to 8L, "cafe" to 8L,
            "OR" to 9L, "this OR" to 9L, "NEAR" to 9L, "50%" to 10L, "*today*" to 10L, "привет" to 11L
        )
        for ((query, id) in expected) assertTrue("$query -> ${images(query)}", id in images(query))
    }

    @Test
    fun wordsWithPunctuationMustMatchInOrder() = runTest {
        addImage(1, "price 12.50")
        addImage(2, "50 items for 12")
        assertEquals(setOf(1L), images("12.50"))
    }

    @Test
    fun indexFollowsUpdatesAndDeletes() = runTest {
        addImage(1, "CAFÉ one")
        addImage(1, "two")
        addVideo(1, "x")
        db.videoDao().updateTranscript(1, "gesprochen über", "[]", 5)
        assertEquals(emptySet<Long>(), images("cafe"))
        assertEquals(setOf(1L), images("two"))
        assertEquals(setOf(1L), videos("uber"))
        assertTrue(db.videoDao().search("\"x*\"").first().single().hasSpeech)
        db.imageDao().deleteByIds(listOf(1))
        assertEquals(emptySet<Long>(), images("two"))
    }

    @Test
    fun fuzzyScores() = runTest {
        addImage(1, "the red car")
        addImage(2, "car that is red")
        addImage(3, "red bike")
        addImage(4, "blue boat")
        addImage(5, "ÜBER uns")
        addImage(6, "100% sure")
        assertEquals(mapOf(1L to 100, 2L to 99, 3L to 59), fuzzy("Red  car "))
        assertEquals(mapOf(5L to 100), fuzzy("über"))
        assertEquals(mapOf(6L to 100), fuzzy("0%"))
    }

    @Test
    fun oneHugeVideoDoesNotBreakSearch() = runTest {
        // Over the ~2 MB Android can read per row, with characters that need 1 to 4 bytes.
        val huge = "groot é€😀 ".repeat(200_000)
        val row = ScannedVideo(1, "content://1", "1.mp4", 1000, 1, huge, "[$huge]", "thumb", 7, "transcript", "[$huge", 9)
        db.videoDao().upsert(row)
        addVideo(2, "groot maar kort")

        assertEquals(setOf(1L, 2L), videos("groot"))
        assertEquals(2, db.videoDao().searchFuzzy(FuzzyQuery.videos("groot")!!).size)
        assertEquals(2, db.videoDao().getThumbnails().size)
        assertTrue(row == db.videoDao().getById(1))
    }

    @Test
    fun rereadTextReplacesTheOldTextOnly() = runTest {
        addImage(1, "old")
        addVideo(2, "old", transcript = "spoken")
        assertEquals(listOf(1L), db.imageDao().getOutdated(OCR_VERSION).map { it.mediaStoreId })
        assertEquals(listOf(2L), db.videoDao().getOutdated(OCR_VERSION).map { it.mediaStoreId })

        // The file changed and was indexed again while the old version was being read.
        db.imageDao().updateText(1, 999, "stale", 5, OCR_VERSION)
        assertEquals(setOf(1L), images("old"))

        db.imageDao().updateText(1, 1, "better", 5, OCR_VERSION)
        db.videoDao().updateText(2, 2, "better", "[]", 5, OCR_VERSION)
        assertEquals(emptySet<Long>(), images("old") + videos("old"))
        assertEquals(setOf(1L), images("better"))
        assertEquals(setOf(2L), videos("better"))
        assertEquals(setOf(2L), videos("spoken"))
        assertEquals(0, db.imageDao().getOutdated(OCR_VERSION).size + db.videoDao().getOutdated(OCR_VERSION).size)
    }

    @Test
    fun largestDeleteBatchIsAccepted() = runTest {
        addImage(1, "a")
        db.imageDao().deleteByIds((1L..MAX_SQL_IDS).toList())
        assertEquals(0, db.imageDao().getTotalCount().first())
    }

    @Test
    fun upgradingKeepsEverythingAndRebuildsTheIndex() = runTest {
        for (oldVersion in 2..4) {
            val name = "upgrade-test-$oldVersion"
            context.deleteDatabase(name)
            createOldDatabase(name, oldVersion)
            val upgraded = Room.databaseBuilder(context, GrepdroidDatabase::class.java, name)
                .addMigrations(*GrepdroidDatabase.MIGRATIONS)
                .build()
            try {
                // Room also checks the migrated tables against the current entities here.
                fun match(query: String) = FtsQuery.sanitize(query)!!
                assertEquals("CAFÉ don't", upgraded.imageDao().getById(1)!!.extractedText)
                assertEquals(listOf(1L), upgraded.imageDao().getOutdated(OCR_VERSION).map { it.mediaStoreId })
                assertEquals(listOf(2L), upgraded.videoDao().getOutdated(OCR_VERSION).map { it.mediaStoreId })
                for (query in listOf("cafe", "don't")) {
                    assertEquals(listOf(1L), upgraded.imageDao().search(match(query)).first().map { it.mediaStoreId })
                    assertEquals(listOf(2L), upgraded.videoDao().search(match(query)).first().map { it.mediaStoreId })
                }
                // The triggers that keep the index up to date are back.
                upgraded.imageDao().upsert(ScannedImage(1, "c", "n", 1, "nieuw", 0))
                assertEquals(0, upgraded.imageDao().search(match("cafe")).first().size)
                assertEquals(1, upgraded.imageDao().search(match("nieuw")).first().size)
            } finally {
                upgraded.close()
                context.deleteDatabase(name)
            }
        }
    }

    /** The tables exactly as versions 2, 3 and 4 of the database created them. */
    private fun createOldDatabase(name: String, version: Int) {
        val file = context.getDatabasePath(name).apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            val speech = version >= 3
            val tokenizer = if (version >= 4) "tokenize=unicode61, " else ""
            old.execSQL("CREATE TABLE `scanned_images` (`mediaStoreId` INTEGER NOT NULL, `contentUri` TEXT NOT NULL, `displayName` TEXT NOT NULL, `dateModified` INTEGER NOT NULL, `extractedText` TEXT NOT NULL, `scannedAt` INTEGER NOT NULL, PRIMARY KEY(`mediaStoreId`))")
            old.execSQL("CREATE VIRTUAL TABLE `scanned_images_fts` USING FTS4(`extractedText` TEXT NOT NULL, ${tokenizer}content=`scanned_images`)")
            old.execSQL("CREATE TABLE `scanned_videos` (`mediaStoreId` INTEGER NOT NULL, `contentUri` TEXT NOT NULL, `displayName` TEXT NOT NULL, `durationMs` INTEGER NOT NULL, `dateModified` INTEGER NOT NULL, `extractedText` TEXT NOT NULL, `frameTimestampsJson` TEXT NOT NULL, `thumbnailPath` TEXT NOT NULL, `scannedAt` INTEGER NOT NULL, " +
                (if (speech) "`transcript` TEXT NOT NULL DEFAULT '', `transcriptSegmentsJson` TEXT NOT NULL DEFAULT '', `transcribedAt` INTEGER NOT NULL DEFAULT 0, " else "") +
                "PRIMARY KEY(`mediaStoreId`))")
            old.execSQL("CREATE VIRTUAL TABLE `scanned_videos_fts` USING FTS4(`extractedText` TEXT NOT NULL, " +
                (if (speech) "`transcript` TEXT NOT NULL, " else "") + "${tokenizer}content=`scanned_videos`)")
            for (table in listOf("scanned_images", "scanned_videos")) {
                val columns = if (speech && table == "scanned_videos") listOf("extractedText", "transcript") else listOf("extractedText")
                val names = columns.joinToString { "`$it`" }
                val values = columns.joinToString { "NEW.`$it`" }
                val trigger = "room_fts_content_sync_${table}_fts"
                old.execSQL("CREATE TRIGGER ${trigger}_BEFORE_UPDATE BEFORE UPDATE ON `$table` BEGIN DELETE FROM `${table}_fts` WHERE `docid`=OLD.`rowid`; END")
                old.execSQL("CREATE TRIGGER ${trigger}_BEFORE_DELETE BEFORE DELETE ON `$table` BEGIN DELETE FROM `${table}_fts` WHERE `docid`=OLD.`rowid`; END")
                old.execSQL("CREATE TRIGGER ${trigger}_AFTER_UPDATE AFTER UPDATE ON `$table` BEGIN INSERT INTO `${table}_fts`(`docid`, $names) VALUES (NEW.`rowid`, $values); END")
                old.execSQL("CREATE TRIGGER ${trigger}_AFTER_INSERT AFTER INSERT ON `$table` BEGIN INSERT INTO `${table}_fts`(`docid`, $names) VALUES (NEW.`rowid`, $values); END")
            }
            old.execSQL("INSERT INTO scanned_images VALUES (1, 'content://1', 'a.jpg', 5, 'CAFÉ don''t', 0)")
            old.execSQL("INSERT INTO scanned_videos (mediaStoreId, contentUri, displayName, durationMs, dateModified, extractedText, frameTimestampsJson, thumbnailPath, scannedAt) VALUES (2, 'content://2', 'b.mp4', 1, 5, 'CAFÉ don''t', '[]', '', 0)")
            old.version = version
        }
    }
}
