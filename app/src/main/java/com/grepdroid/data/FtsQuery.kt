package com.grepdroid.data

/**
 * Turns free-text input into a safe SQLite FTS4 `MATCH` expression.
 *
 * Several characters are query syntax (`"`, `*`, `(`, `:`, a leading `-`, ...), as are the
 * words OR and NEAR, and a mistyped one raises "malformed MATCH expression". Every word is
 * therefore quoted, which leaves only `"`, `*` and `^` to remove.
 *
 * Quoting also makes punctuation work. The index splits text at punctuation, so `don't` is
 * stored as `don` + `t`; a quoted word is split the same way and matches those parts next
 * to each other. The last word gets a trailing `*` so partial typing still matches.
 *
 *   hello world  ->  "hello" "world*"
 *   don't        ->  "don't*"
 *   a*b (c)      ->  "a b" "(c*"
 */
object FtsQuery {

    private val SYNTAX = "[\"*^]".toRegex()

    /**
     * Returns an injection-safe FTS4 MATCH expression for [query], or null when
     * the query contains no usable term (the caller should emit no results
     * rather than run a meaningless MATCH).
     */
    fun sanitize(query: String): String? {
        val words = query
            .split("\\s+".toRegex())
            .map { it.replace(SYNTAX, " ") }
            .filter { word -> word.any { it.isLetterOrDigit() } }

        if (words.isEmpty()) return null

        return words.mapIndexed { index, word ->
            // The star only works directly after a letter or digit.
            if (index == words.lastIndex) "\"${word.trimEnd { !it.isLetterOrDigit() }}*\"" else "\"$word\""
        }.joinToString(" ")
    }
}
