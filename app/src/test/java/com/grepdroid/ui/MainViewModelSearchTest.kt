package com.grepdroid.ui

import com.grepdroid.data.db.ImageHit
import com.grepdroid.data.db.VideoHit
import com.grepdroid.repository.ImageRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Sorting, filtering and the "is this the answer yet?" state of search. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelSearchTest {

    private val dispatcher = StandardTestDispatcher()
    private val repository: ImageRepository = mock()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        whenever(repository.isScanning).thenReturn(kotlinx.coroutines.flow.MutableStateFlow(false))
        whenever(repository.scanProgress)
            .thenReturn(kotlinx.coroutines.flow.MutableStateFlow(com.grepdroid.repository.ScanProgress()))
        whenever(repository.getTotalScannedCount()).thenReturn(flowOf(0))
        whenever(repository.getTotalScannedVideoCount()).thenReturn(flowOf(0))
        whenever(repository.search(any())).thenReturn(flowOf(emptyList()))
        whenever(repository.searchVideos(any())).thenReturn(flowOf(emptyList()))
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun image(id: Long, date: Long = id, name: String = "img$id") = ImageHit(id, "content://$id", name, date)
    private fun video(id: Long, date: Long = id) = VideoHit(id, "content://$id", "vid$id", 1000, date, "", false)

    private fun MainViewModel.sortBy(order: SortOrder) {
        while (uiState.value.sortOrder != order) cycleSortOrder()
    }

    private val MainViewModel.ids get() = uiState.value.searchResults.map { it.id }

    /** Same as the "No results found" condition in SearchScreen. */
    private val MainViewModel.showsNoResults
        get() = uiState.value.let { it.searchResults.isEmpty() && it.searchQuery.isNotBlank() && !it.isSearchPending }

    @Test
    fun `newest and oldest cover every match, not the first 50`() = runTest(dispatcher) {
        // Lowest ids are the oldest, like on a real phone.
        whenever(repository.search(any())).thenReturn(flowOf((1L..2000L).map { image(it) }))
        whenever(repository.searchVideos(any())).thenReturn(flowOf((2001L..2100L).map { video(it) }))
        val vm = MainViewModel(repository, ioDispatcher = dispatcher)
        vm.onSearchQueryChange("total")

        vm.sortBy(SortOrder.NEWEST_FIRST)
        advanceTimeBy(400)
        assertEquals((2100L downTo 1L).toList(), vm.ids)

        vm.sortBy(SortOrder.OLDEST_FIRST)
        runCurrent()
        assertEquals((1L..2100L).toList(), vm.ids)
    }

    @Test
    fun `oldest is the exact reverse of newest when dates are equal`() = runTest(dispatcher) {
        whenever(repository.search(any())).thenReturn(flowOf(listOf(image(2, 10), image(3, 10), image(1, 10), image(4, 5))))
        val vm = MainViewModel(repository, ioDispatcher = dispatcher)
        vm.onSearchQueryChange("a")
        vm.sortBy(SortOrder.NEWEST_FIRST)
        advanceTimeBy(400)
        assertEquals(listOf(3L, 2L, 1L, 4L), vm.ids)
        vm.sortBy(SortOrder.OLDEST_FIRST)
        runCurrent()
        assertEquals(listOf(4L, 1L, 2L, 3L), vm.ids)
    }

    @Test
    fun `results always say which search they answer`() = runTest(dispatcher) {
        whenever(repository.search(any())).thenReturn(flowOf(listOf(image(1))))
        val vm = MainViewModel(repository, ioDispatcher = dispatcher)
        vm.onSearchQueryChange("one")
        advanceTimeBy(400)
        assertFalse(vm.uiState.value.isSearchPending)

        vm.onSearchQueryChange("one two")
        assertTrue(vm.uiState.value.isSearchPending)
        assertEquals("one", vm.lastSearchQuery)

        advanceTimeBy(400)
        assertFalse(vm.uiState.value.isSearchPending)
        assertEquals("one two", vm.lastSearchQuery)
    }

    @Test
    fun `clearing and quickly retyping the same query finds it again`() = runTest(dispatcher) {
        whenever(repository.search(any())).thenReturn(flowOf(listOf(image(1))))
        val vm = MainViewModel(repository, ioDispatcher = dispatcher)
        vm.onSearchQueryChange("one")
        advanceTimeBy(400)

        // Whether or not the app gets a moment in between.
        for (pause in listOf(0L, 1L, 100L)) {
            vm.clearSearch()
            if (pause > 0) advanceTimeBy(pause)
            vm.onSearchQueryChange("one")
            assertFalse(vm.showsNoResults)
            advanceTimeBy(400)
            assertEquals("pause $pause", listOf(1L), vm.ids)
            assertFalse(vm.uiState.value.isSearchPending)
        }
    }

    @Test
    fun `no results is only claimed once the search is done`() = runTest(dispatcher) {
        val done = CompletableDeferred<Unit>()
        val slow: Flow<List<ImageHit>> = flow { done.await(); emit(emptyList()) }
        whenever(repository.search(any())).thenReturn(slow)
        val vm = MainViewModel(repository, ioDispatcher = dispatcher)
        vm.onSearchQueryChange("nothing")
        assertFalse(vm.showsNoResults)
        advanceTimeBy(5000)
        assertFalse(vm.showsNoResults)
        done.complete(Unit)
        runCurrent()
        assertTrue(vm.showsNoResults)
    }

    @Test
    fun `clearing the query clears the results`() = runTest(dispatcher) {
        whenever(repository.search(any())).thenReturn(flowOf(listOf(image(1))))
        val vm = MainViewModel(repository, ioDispatcher = dispatcher)
        vm.onSearchQueryChange("one")
        advanceTimeBy(400)
        vm.clearSearch()
        advanceTimeBy(1)
        assertEquals(emptyList<Long>(), vm.ids)
        assertFalse(vm.showsNoResults)
    }
}
