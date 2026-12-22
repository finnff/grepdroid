package com.grepdroid.data

import androidx.sqlite.db.SimpleSQLiteQuery

/**
 * Builds the SQL behind fuzzy search. Matching and scoring happen inside SQLite, so the
 * extracted text never has to be loaded into the app.
 *
 * Scores: 100 when the text contains the query as typed, 99 when it contains every word,
 * otherwise 40-78 depending on how many of the words it contains.
 */
object FuzzyQuery {

    fun images(query: String): SimpleSQLiteQuery? = build(
        query,
        table = "scanned_images",
        resultColumns = "mediaStoreId, contentUri, displayName, dateModified",
        textColumns = listOf("extractedText")
    )

    fun videos(query: String): SimpleSQLiteQuery? = build(
        query,
        table = "scanned_videos",
        resultColumns = "mediaStoreId, contentUri, displayName, durationMs, dateModified, " +
            "thumbnailPath, transcript != '' AS hasSpeech",
        textColumns = listOf("extractedText", "transcript")
    )

    /** Null when [query] is blank. */
    private fun build(
        query: String,
        table: String,
        resultColumns: String,
        textColumns: List<String>
    ): SimpleSQLiteQuery? {
        val words = query.lowercase().split("\\s+".toRegex()).filter { it.isNotEmpty() }
        if (words.isEmpty()) return null

        val args = mutableListOf<String>()
        fun contains(text: String): String {
            val params = caseForms(text).map { form ->
                args += "%${escapeLike(form)}%"
                "?${args.size}"
            }
            return textColumns.flatMap { column -> params.map { "$column LIKE $it ESCAPE '\\'" } }
                .joinToString(" OR ", "(", ")")
        }

        val phrase = contains(words.joinToString(" "))
        val distinctWords = words.distinct()
        val found = distinctWords.joinToString(" + ") { contains(it) }
        val total = distinctWords.size
        val sql = """
            SELECT $resultColumns,
                CASE WHEN $phrase THEN 100
                     WHEN ($found) = $total THEN 99
                     ELSE 40 + 39 * ($found) / $total END AS matchPercent
            FROM $table
            WHERE ($found) > 0
        """.trimIndent()
        return SimpleSQLiteQuery(sql, args.toTypedArray())
    }

    /** LIKE only ignores case for ASCII, so other scripts are searched in each likely casing. */
    private fun caseForms(text: String): Set<String> =
        if (text.all { it.code < 128 }) setOf(text)
        else setOf(text, text.uppercase(), text.replaceFirstChar { it.uppercase() })

    private fun escapeLike(s: String): String =
        s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
}
