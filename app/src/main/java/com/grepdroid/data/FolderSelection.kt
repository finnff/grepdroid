package com.grepdroid.data

/**
 * Which folders are scanned. Remembers the folders that were unticked rather than the
 * ticked ones, so a folder created later is scanned too, unless [none] is.
 */
data class FolderSelection(
    val unticked: Set<Long> = emptySet(),
    val none: Boolean = false
) {
    operator fun contains(bucketId: Long) = !none && bucketId !in unticked

    /** The selection after [ticked] was chosen from the [available] folders. */
    fun update(available: Set<Long>, ticked: Set<Long>): FolderSelection = when {
        // Nothing could be chosen, e.g. because the folders couldn't be read.
        available.isEmpty() -> this
        ticked.containsAll(available) -> FolderSelection()
        // Folders that aren't there right now, such as on a removed SD card, stay unticked.
        else -> FolderSelection(unticked - available + (available - ticked), none = available.none { it in ticked })
    }
}
