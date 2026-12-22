package com.grepdroid.ui

import android.content.Context
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.grepdroid.data.MediaStoreScanner
import com.grepdroid.data.OcrProcessor
import com.grepdroid.data.db.GrepdroidDatabase
import com.grepdroid.data.db.ScannedImage
import com.grepdroid.repository.ImageRepository
import com.grepdroid.ui.screen.SearchScreen
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

/** The real search screen, view model and database, with made-up images. */
@RunWith(AndroidJUnit4::class)
class SearchScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: GrepdroidDatabase
    private lateinit var viewModel: MainViewModel
    private val gridState = LazyGridState()

    /**
     * Makes results arrive a few frames after the tap that asked for them, as they can on a
     * busy phone. Scrolling before they arrive is what used to show the wrong end of the list.
     */
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val slowDispatcher = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            executor.schedule(block, 50, TimeUnit.MILLISECONDS)
        }
    }
    private var showSearch by mutableStateOf(true)

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, GrepdroidDatabase::class.java).build()
        runBlocking { for (id in 1L..200L) add(id) }
        viewModel = MainViewModel(
            ImageRepository(db.imageDao(), MediaStoreScanner(context), OcrProcessor(context), videoDao = db.videoDao()),
            ioDispatcher = slowDispatcher
        )
        compose.setContent {
            if (showSearch) SearchScreen({}, {}, viewModel, gridState)
        }
    }

    @After
    fun teardown() {
        db.close()
        executor.shutdown()
    }

    private suspend fun add(id: Long) =
        db.imageDao().upsert(ScannedImage(id, "content://none/$id", "img%03d.jpg".format(id), id, "total", 0))

    private fun waitFor(condition: () -> Boolean) = compose.waitUntil(10_000, condition)

    private fun search(query: String) {
        compose.runOnUiThread { viewModel.onSearchQueryChange(query) }
        waitFor { !viewModel.uiState.value.isSearchPending }
        compose.waitForIdle()
    }

    private fun sortBy(order: SortOrder) {
        while (viewModel.uiState.value.sortOrder != order) {
            compose.onNodeWithContentDescription("Sort", substring = true).performClick()
            waitFor { !viewModel.uiState.value.isSearchPending }
        }
        compose.waitForIdle()
    }

    /** Id of the image actually drawn top-left. */
    private fun topId(): Long =
        (gridState.layoutInfo.visibleItemsInfo.first { it.index == 0 }.key as String).substringAfter("-").toLong()

    private fun scrollTo(index: Int) {
        compose.runOnUiThread { runBlocking { gridState.scrollToItem(index) } }
        compose.waitForIdle()
        assertTrue(gridState.firstVisibleItemIndex > 0)
    }

    @Test
    fun changingTheSortOrderShowsTheRightEnd() {
        search("total")
        repeat(3) {
            sortBy(SortOrder.NEWEST_FIRST)
            assertEquals(0, gridState.firstVisibleItemIndex)
            assertEquals(200L, topId())
            scrollTo(60)
            sortBy(SortOrder.OLDEST_FIRST)
            assertEquals(0, gridState.firstVisibleItemIndex)
            assertEquals(1L, topId())
        }
    }

    @Test
    fun returningToTheResultsKeepsThePosition() {
        search("total")
        scrollTo(60)
        val before = gridState.firstVisibleItemIndex
        compose.runOnUiThread { showSearch = false }
        compose.waitForIdle()
        compose.runOnUiThread { showSearch = true }
        compose.waitForIdle()
        assertEquals(before, gridState.firstVisibleItemIndex)
    }

    @Test
    fun newMatchesShowUpAtTheTopButDontMoveAScrolledList() {
        search("total")
        sortBy(SortOrder.NEWEST_FIRST)
        runBlocking { add(201) }
        waitFor { viewModel.uiState.value.searchResults.size == 201 }
        compose.waitForIdle()
        assertEquals(201L, topId())

        scrollTo(60)
        fun topKey() = gridState.layoutInfo.visibleItemsInfo.first { it.index == gridState.firstVisibleItemIndex }.key
        val key = topKey()
        runBlocking { for (id in 202L..204L) add(id) }
        waitFor { viewModel.uiState.value.searchResults.size == 204 }
        compose.waitForIdle()
        assertEquals(key, topKey())
    }

    @Test
    fun clearingAndRetypingTheSameQueryFindsItAgain() {
        search("total")
        compose.runOnUiThread { viewModel.clearSearch() }
        search("total")
        compose.onNodeWithText("200 results").assertExists()
        compose.onNodeWithText("No results found").assertDoesNotExist()
        search("absent")
        compose.onNodeWithText("No results found").assertExists()
    }
}
