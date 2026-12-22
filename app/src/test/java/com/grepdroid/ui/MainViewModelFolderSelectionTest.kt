package com.grepdroid.ui

import com.grepdroid.data.FolderSelection
import com.grepdroid.data.MediaStoreScanner
import com.grepdroid.data.UserPreferences
import com.grepdroid.data.OcrProcessor
import com.grepdroid.data.db.ImageDao
import com.grepdroid.data.db.TrackedImage
import com.grepdroid.repository.ImageRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Tests for folder picker selection logic in MainViewModel.
 *
 * Mock setup: 4 folders (buckets) with IDs 1, 2, 3, 4.
 * "Camera" (100 images), "Screenshots" (50), "Downloads" (25), "WhatsApp" (10).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelFolderSelectionTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private val mockDao: ImageDao = mock()
    private val mockScanner: MediaStoreScanner = mock()
    private val mockOcr: OcrProcessor = mock()

    private val fakeBuckets = listOf(
        MediaStoreScanner.ImageBucket(1L, "Camera", 100),
        MediaStoreScanner.ImageBucket(2L, "Screenshots", 50),
        MediaStoreScanner.ImageBucket(3L, "Downloads", 25),
        MediaStoreScanner.ImageBucket(4L, "WhatsApp", 10)
    )
    private val allBucketIds = fakeBuckets.map { it.bucketId }.toSet()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        whenever(mockDao.getTotalCount()).thenReturn(flowOf(0))
        whenever(mockDao.getAllTracked()).thenReturn(flowOf(emptyList()))
        whenever(mockScanner.getAvailableBuckets()).thenReturn(fakeBuckets)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** Creates a fake UserPreferences backed by in-memory vars, optionally with a choice stored by version 2.3 or older. */
    private fun createFakePrefs(folders: FolderSelection? = null, oldTicked: Set<Long> = emptySet()): UserPreferences {
        val prefs = mock<UserPreferences>()
        var imageFolders = folders
        var videoFolders: FolderSelection? = null
        var indexVideos = false
        whenever(prefs.imageFolders).thenAnswer { imageFolders }
        doAnswer { imageFolders = it.getArgument(0); null }.whenever(prefs).imageFolders = anyOrNull()
        whenever(prefs.videoFolders).thenAnswer { videoFolders }
        doAnswer { videoFolders = it.getArgument(0); null }.whenever(prefs).videoFolders = anyOrNull()
        whenever(prefs.indexVideos).thenAnswer { indexVideos }
        doAnswer { indexVideos = it.getArgument(0); null }.whenever(prefs).indexVideos = any()
        whenever(prefs.oldSelectedBucketIds).thenReturn(oldTicked)
        whenever(prefs.useFuzzySearch).thenReturn(false)
        whenever(prefs.gridColumns).thenReturn(3)
        whenever(prefs.sortOrder).thenReturn("ALPHABETICAL")
        return prefs
    }

    /** Creates a ViewModel with all dispatchers pointing to the test dispatcher. */
    private fun createViewModel(prefs: UserPreferences): MainViewModel {
        val repo = ImageRepository(mockDao, mockScanner, mockOcr, prefs, testDispatcher)
        return MainViewModel(repo, prefs, ioDispatcher = testDispatcher)
    }

    // ---------------------------------------------------------------
    // loadBuckets - opening the folder picker
    // ---------------------------------------------------------------

    @Test
    fun `loadBuckets - fresh app (no stored selection) shows all folders checked`() = runTest {
        val prefs = createFakePrefs()
        val vm = createViewModel(prefs)

        vm.loadBuckets()

        val state = vm.uiState.value
        assertTrue("Folder picker should be visible", state.showFolderPicker)
        assertEquals("All 4 buckets should be available", 4, state.availableBuckets.size)
        assertEquals("All bucket IDs should be selected", allBucketIds, state.selectedBucketIds)
    }

    @Test
    fun `loadBuckets - with subset stored shows only those checked`() = runTest {
        val prefs = createFakePrefs(FolderSelection(setOf(2L, 4L)))
        val vm = createViewModel(prefs)

        vm.loadBuckets()

        val state = vm.uiState.value
        assertEquals("Only stored buckets should be selected", setOf(1L, 3L), state.selectedBucketIds)
    }

    @Test
    fun `loadBuckets - a folder created since the last choice is ticked`() = runTest {
        // Folder 4 appeared after folder 3 was unticked.
        val vm = createViewModel(createFakePrefs(FolderSelection(setOf(3L))))

        vm.loadBuckets()

        assertEquals(setOf(1L, 2L, 4L), vm.uiState.value.selectedBucketIds)
    }

    @Test
    fun `choice from an older version - folders that weren't ticked stay unticked, later ones are new`() = runTest {
        whenever(mockScanner.canSeeAllImages()).thenReturn(true)
        val prefs = createFakePrefs(oldTicked = setOf(1L, 2L, 3L))
        val vm = createViewModel(prefs)

        vm.loadBuckets()
        assertEquals(setOf(1L, 2L, 3L), vm.uiState.value.selectedBucketIds)
        assertEquals(FolderSelection(setOf(4L)), prefs.imageFolders)

        whenever(mockScanner.getAvailableBuckets()).thenReturn(fakeBuckets + MediaStoreScanner.ImageBucket(5L, "New", 1))
        vm.loadBuckets()
        assertEquals(setOf(1L, 2L, 3L, 5L), vm.uiState.value.selectedBucketIds)
    }

    @Test
    fun `choice from an older version - not stored while some folders are hidden`() = runTest {
        whenever(mockScanner.canSeeAllImages()).thenReturn(false)
        whenever(mockScanner.getAvailableBuckets()).thenReturn(fakeBuckets.take(2))
        val prefs = createFakePrefs(oldTicked = setOf(1L))
        val repo = ImageRepository(mockDao, mockScanner, mockOcr, prefs, testDispatcher)

        assertEquals(FolderSelection(setOf(2L)), repo.getImageFolders())
        assertEquals(null, prefs.imageFolders)
    }

    @Test
    fun `choice from an older version - nothing is scanned or removed when folders can't be read`() = runTest {
        whenever(mockScanner.canSeeAllImages()).thenReturn(true)
        whenever(mockScanner.getAvailableBuckets()).thenReturn(emptyList())
        whenever(mockDao.getAllTracked()).thenReturn(flowOf(listOf(TrackedImage(1L, 1L))))
        val prefs = createFakePrefs(oldTicked = setOf(1L))
        val vm = createViewModel(prefs)

        vm.startScan()
        vm.loadBuckets()
        vm.confirmBucketSelection()

        verify(mockScanner, never()).scanImages(any())
        verify(mockDao, never()).deleteByIds(any())
        assertEquals(null, prefs.imageFolders)
    }

    // ---------------------------------------------------------------
    // selectAllBuckets - "All folders" toggle
    // ---------------------------------------------------------------

    @Test
    fun `selectAll - when none selected, selects all`() = runTest {
        val prefs = createFakePrefs()
        val vm = createViewModel(prefs)
        vm.loadBuckets()

        // Deselect everything first
        vm.selectAllBuckets() // all -> empty
        assertEquals("Precondition - nothing selected", emptySet<Long>(), vm.uiState.value.selectedBucketIds)

        vm.selectAllBuckets()

        assertEquals("All should be selected", allBucketIds, vm.uiState.value.selectedBucketIds)
    }

    @Test
    fun `selectAll - when all selected, deselects all`() = runTest {
        val prefs = createFakePrefs()
        val vm = createViewModel(prefs)
        vm.loadBuckets()
        assertEquals("Precondition - all selected", allBucketIds, vm.uiState.value.selectedBucketIds)

        vm.selectAllBuckets()

        assertEquals("All should be deselected", emptySet<Long>(), vm.uiState.value.selectedBucketIds)
    }

    @Test
    fun `selectAll - when some selected, selects all`() = runTest {
        val prefs = createFakePrefs(FolderSelection(setOf(3L, 4L)))
        val vm = createViewModel(prefs)
        vm.loadBuckets()
        assertEquals("Precondition - 2 selected", setOf(1L, 2L), vm.uiState.value.selectedBucketIds)

        vm.selectAllBuckets()

        assertEquals("All should be selected", allBucketIds, vm.uiState.value.selectedBucketIds)
    }

    @Test
    fun `selectAll toggle round-trip - all on then all off then all on`() = runTest {
        val prefs = createFakePrefs()
        val vm = createViewModel(prefs)
        vm.loadBuckets()

        // Start: all selected
        assertEquals(allBucketIds, vm.uiState.value.selectedBucketIds)

        // Toggle off
        vm.selectAllBuckets()
        assertEquals(emptySet<Long>(), vm.uiState.value.selectedBucketIds)

        // Toggle on
        vm.selectAllBuckets()
        assertEquals(allBucketIds, vm.uiState.value.selectedBucketIds)
    }

    // ---------------------------------------------------------------
    // toggleBucket - individual folder toggle
    // ---------------------------------------------------------------

    @Test
    fun `toggleBucket - adds bucket when not selected`() = runTest {
        val prefs = createFakePrefs()
        val vm = createViewModel(prefs)
        vm.loadBuckets()
        // Deselect all first
        vm.selectAllBuckets()

        vm.toggleBucket(2L)

        assertEquals(setOf(2L), vm.uiState.value.selectedBucketIds)
    }

    @Test
    fun `toggleBucket - removes bucket when already selected`() = runTest {
        val prefs = createFakePrefs()
        val vm = createViewModel(prefs)
        vm.loadBuckets()
        // All are selected initially

        vm.toggleBucket(3L)

        assertEquals(setOf(1L, 2L, 4L), vm.uiState.value.selectedBucketIds)
    }

    @Test
    fun `toggleBucket - removing last bucket results in empty set`() = runTest {
        val prefs = createFakePrefs(FolderSelection(setOf(2L, 3L, 4L)))
        val vm = createViewModel(prefs)
        vm.loadBuckets()

        vm.toggleBucket(1L)

        assertEquals("Should be empty after removing last", emptySet<Long>(), vm.uiState.value.selectedBucketIds)
    }

    // ---------------------------------------------------------------
    // confirmBucketSelection - saving and starting scan
    // ---------------------------------------------------------------

    @Test
    fun `confirm - all selected scans everything`() = runTest {
        val prefs = createFakePrefs(FolderSelection(setOf(1L, 99L)))
        val vm = createViewModel(prefs)
        vm.loadBuckets()
        vm.toggleBucket(1L)
        whenever(mockScanner.scanImages(any())).thenReturn(flowOf(emptyList()))

        vm.confirmBucketSelection()

        assertEquals(FolderSelection(), prefs.imageFolders)
        verify(mockScanner).scanImages(FolderSelection())
        assertFalse("Picker should be dismissed", vm.uiState.value.showFolderPicker)
    }

    @Test
    fun `confirm - subset selected stores the unticked folders, keeping ones that are away`() = runTest {
        val prefs = createFakePrefs(FolderSelection(setOf(1L, 99L)))
        val vm = createViewModel(prefs)
        vm.loadBuckets()
        vm.toggleBucket(1L)
        vm.toggleBucket(3L)
        vm.toggleBucket(4L)
        whenever(mockScanner.scanImages(any())).thenReturn(flowOf(emptyList()))

        vm.confirmBucketSelection()

        assertEquals(FolderSelection(setOf(3L, 4L, 99L)), prefs.imageFolders)
    }

    @Test
    fun `confirm - nothing selected means no images, and keeps the video settings`() = runTest {
        whenever(mockScanner.getAvailableVideoBuckets()).thenReturn(listOf(
            MediaStoreScanner.VideoBucket(7L, "Camera", 3), MediaStoreScanner.VideoBucket(8L, "Movies", 2)
        ))
        val prefs = createFakePrefs()
        val vm = createViewModel(prefs)
        vm.loadBuckets()
        vm.selectAllBuckets()
        vm.toggleIndexVideos()
        vm.toggleVideoBucket(8L)
        whenever(mockScanner.scanImages(any())).thenReturn(flowOf(emptyList()))

        vm.confirmBucketSelection()

        assertTrue(prefs.imageFolders!!.none)
        assertTrue(prefs.indexVideos)
        assertEquals(FolderSelection(setOf(8L)), prefs.videoFolders)
        for (id in allBucketIds + 5L) assertFalse(id in prefs.imageFolders!!)

        vm.loadBuckets()
        assertEquals(emptySet<Long>(), vm.uiState.value.selectedBucketIds)

        vm.toggleBucket(2L)
        vm.confirmBucketSelection()
        assertEquals(FolderSelection(setOf(1L, 3L, 4L)), prefs.imageFolders)
    }

    @Test
    fun `confirm - triggers scan after saving`() = runTest {
        val prefs = createFakePrefs()
        val vm = createViewModel(prefs)
        vm.loadBuckets()

        whenever(mockScanner.scanImages(any())).thenReturn(flowOf(emptyList()))

        vm.confirmBucketSelection()

        // Scan should have been triggered
        verify(mockScanner, atLeast(1)).scanImages(any())
    }

    // ---------------------------------------------------------------
    // dismissFolderPicker - cancelling without saving
    // ---------------------------------------------------------------

    @Test
    fun `dismiss - restores previously saved selection`() = runTest {
        val prefs = createFakePrefs(FolderSelection(setOf(3L, 4L)))
        val vm = createViewModel(prefs)
        vm.loadBuckets()

        // User makes changes but doesn't confirm
        vm.toggleBucket(3L)
        assertEquals(setOf(1L, 2L, 3L), vm.uiState.value.selectedBucketIds)

        vm.dismissFolderPicker()

        assertEquals("Should restore stored selection", setOf(1L, 2L), vm.uiState.value.selectedBucketIds)
        assertFalse("Picker should be hidden", vm.uiState.value.showFolderPicker)
    }

    @Test
    fun `dismiss - with empty stored (meaning all) restores all checked`() = runTest {
        val prefs = createFakePrefs()
        val vm = createViewModel(prefs)
        vm.loadBuckets()

        // User deselects some but then dismisses
        vm.toggleBucket(1L)

        vm.dismissFolderPicker()

        assertEquals("Should restore all-selected", allBucketIds, vm.uiState.value.selectedBucketIds)
    }

    // ---------------------------------------------------------------
    // Round-trip scenarios
    // ---------------------------------------------------------------

    @Test
    fun `confirm then reopen - round trip preserves subset selection`() = runTest {
        val prefs = createFakePrefs()
        val vm = createViewModel(prefs)

        // Open, select only 1 and 2
        vm.loadBuckets()
        vm.selectAllBuckets() // deselect all
        vm.toggleBucket(1L)
        vm.toggleBucket(2L)

        whenever(mockScanner.scanImages(any())).thenReturn(flowOf(emptyList()))
        vm.confirmBucketSelection()

        // Reopen
        vm.loadBuckets()

        assertEquals("Should show previously confirmed selection", setOf(1L, 2L), vm.uiState.value.selectedBucketIds)
    }

    @Test
    fun `confirm all then reopen - should show all checked`() = runTest {
        val prefs = createFakePrefs()
        val vm = createViewModel(prefs)

        vm.loadBuckets()
        // All already selected, confirm
        whenever(mockScanner.scanImages(any())).thenReturn(flowOf(emptyList()))
        vm.confirmBucketSelection()

        // Reopen
        vm.loadBuckets()

        assertEquals("All should be checked on reopen", allBucketIds, vm.uiState.value.selectedBucketIds)
    }
}
