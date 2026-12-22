package com.grepdroid.repository

import com.grepdroid.data.MediaStoreScanner
import com.grepdroid.data.OcrProcessor
import com.grepdroid.data.ProcessedVideo
import com.grepdroid.data.UserPreferences
import com.grepdroid.data.VideoProcessor
import com.grepdroid.data.db.ImageDao
import com.grepdroid.data.db.ImageHit
import com.grepdroid.data.db.OCR_VERSION
import com.grepdroid.data.db.OutdatedItem
import com.grepdroid.data.db.ScannedImage
import com.grepdroid.data.db.ScannedVideo
import com.grepdroid.data.db.TrackedImage
import com.grepdroid.data.db.TrackedVideo
import com.grepdroid.data.db.VideoDao
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class ImageRepositoryTest {

    private val mockDao: ImageDao = mock()
    private val mockMediaStoreScanner: MediaStoreScanner = mock()
    private val mockOcrProcessor: OcrProcessor = mock()
    private val mockVideoDao: VideoDao = mock()
    private val mockVideoProcessor: VideoProcessor = mock()

    @Before
    fun nothingToReread() = runBlocking {
        whenever(mockDao.getOutdated(any())).thenReturn(emptyList())
        whenever(mockVideoDao.getOutdated(any())).thenReturn(emptyList())
        Unit
    }

    @Test
    fun `detects new images - should scan when no tracked images exist`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val allImages = listOf(
                MediaStoreScanner.ImageItem(1L, "new1.jpg", 1000L, "content://1"),
                MediaStoreScanner.ImageItem(2L, "new2.jpg", 2000L, "content://2")
            )

            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(allImages))
            whenever(mockDao.getAllTracked()).thenReturn(flowOf(emptyList()))
            whenever(mockOcrProcessor.extractTextFromUri(any())).thenReturn("extracted text")

            val repo = ImageRepository(mockDao, mockMediaStoreScanner, mockOcrProcessor, dispatcher = testDispatcher)
            repo.startScan()
            advanceUntilIdle()

            verify(mockOcrProcessor, atLeast(1)).extractTextFromUri(any())
            verify(mockDao, atLeast(1)).upsert(any())
        }
    }

    @Test
    fun `detects modified images - should scan when date changes`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val allImages = listOf(
                MediaStoreScanner.ImageItem(1L, "modified.jpg", 9999L, "content://1")
            )
            val trackedImages = listOf(TrackedImage(1L, 1000L))

            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(allImages))
            whenever(mockDao.getAllTracked()).thenReturn(flowOf(trackedImages))
            whenever(mockOcrProcessor.extractTextFromUri(any())).thenReturn("extracted text")

            val repo = ImageRepository(mockDao, mockMediaStoreScanner, mockOcrProcessor, dispatcher = testDispatcher)
            repo.startScan()
            advanceUntilIdle()

            verify(mockOcrProcessor, atLeast(1)).extractTextFromUri(any())
            verify(mockDao, atLeast(1)).upsert(any())
        }
    }

    @Test
    fun `detects deleted images - should remove when image not in gallery`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val allImages = listOf(
                MediaStoreScanner.ImageItem(2L, "kept.jpg", 2000L, "content://2")
            )
            val trackedImages = listOf(
                TrackedImage(1L, 1000L),
                TrackedImage(2L, 2000L)
            )

            whenever(mockMediaStoreScanner.canSeeAllImages()).thenReturn(true)
            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(allImages))
            whenever(mockDao.getAllTracked()).thenReturn(flowOf(trackedImages))

            val repo = ImageRepository(mockDao, mockMediaStoreScanner, mockOcrProcessor, dispatcher = testDispatcher)
            repo.startScan()
            advanceUntilIdle()

            verify(mockDao).deleteByIds(listOf(1L))
        }
    }

    @Test
    fun `does not rescan unchanged images - same date means no rescan`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val allImages = listOf(
                MediaStoreScanner.ImageItem(1L, "unchanged.jpg", 1000L, "content://1")
            )
            val trackedImages = listOf(TrackedImage(1L, 1000L))

            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(allImages))
            whenever(mockDao.getAllTracked()).thenReturn(flowOf(trackedImages))

            val repo = ImageRepository(mockDao, mockMediaStoreScanner, mockOcrProcessor, dispatcher = testDispatcher)
            repo.startScan()
            advanceUntilIdle()

            verify(mockOcrProcessor, never()).extractTextFromUri(any())
            verify(mockDao, never()).upsert(any())
        }
    }

    @Test
    fun `upserts ScannedImage with correct fields`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val allImages = listOf(
                MediaStoreScanner.ImageItem(1L, "test.jpg", 1000L, "content://media/external/images/media/1")
            )

            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(allImages))
            whenever(mockDao.getAllTracked()).thenReturn(flowOf(emptyList()))
            whenever(mockOcrProcessor.extractTextFromUri(any())).thenReturn("Hello World")

            val repo = ImageRepository(mockDao, mockMediaStoreScanner, mockOcrProcessor, dispatcher = testDispatcher)
            repo.startScan()
            advanceUntilIdle()

            verify(mockDao).upsert(any<ScannedImage>())
        }
    }

    @Test
    fun `search sanitizes query and delegates to dao`() {
        val results = flowOf(listOf(ImageHit(1L, "", "", 0)))
        whenever(mockDao.search("\"test*\"")).thenReturn(results)

        val repository = ImageRepository(mockDao, mockMediaStoreScanner, mockOcrProcessor)
        repository.search("test")

        verify(mockDao).search("\"test*\"")
    }

    @Test
    fun `search with FTS-hostile query still delegates sanitized value to dao`() {
        val results = flowOf(listOf(ImageHit(1L, "", "", 0)))
        whenever(mockDao.search("\"a b\" \"(c*\"")).thenReturn(results)

        val repository = ImageRepository(mockDao, mockMediaStoreScanner, mockOcrProcessor)
        val flow = repository.search("a*b (c")

        assertNotNull(flow)
        verify(mockDao).search("\"a b\" \"(c*\"")
    }

    @Test
    fun `search with blank query returns empty flow without touching dao`() {
        val repository = ImageRepository(mockDao, mockMediaStoreScanner, mockOcrProcessor)
        val flow = repository.search("")

        assertNotNull(flow)
        verify(mockDao, never()).search(any())
    }

    @Test
    fun `searchVideos with blank query returns empty flow without touching videoDao`() {
        val repository = ImageRepository(
            mockDao, mockMediaStoreScanner, mockOcrProcessor, videoDao = mockVideoDao
        )
        val flow = repository.searchVideos("")

        assertNotNull(flow)
        verify(mockVideoDao, never()).search(any())
    }

    @Test
    fun `removes video row and thumbnail when tracked video disappears from gallery`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val currentVideos = listOf(
                MediaStoreScanner.VideoItem(2L, "kept.mp4", 2000L, "content://2", 1000L)
            )
            val trackedVideos = listOf(
                TrackedVideo(1L, 1000L),
                TrackedVideo(2L, 2000L)
            )
            val mockPrefs = mock<UserPreferences>()
            whenever(mockPrefs.indexVideos).thenReturn(true)

            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(emptyList()))
            whenever(mockDao.getAllTracked()).thenReturn(flowOf(emptyList()))
            whenever(mockMediaStoreScanner.canSeeAllVideos()).thenReturn(true)
            whenever(mockMediaStoreScanner.scanVideos(any())).thenReturn(flowOf(currentVideos))
            whenever(mockVideoDao.getAllTracked()).thenReturn(flowOf(trackedVideos))
            whenever(mockVideoProcessor.process(any(), any())).thenReturn(
                ProcessedVideo(durationMs = 1000L, frames = emptyList(), thumbnailPath = "x")
            )

            val repo = ImageRepository(
                mockDao,
                mockMediaStoreScanner,
                mockOcrProcessor,
                mockPrefs,
                dispatcher = testDispatcher,
                videoDao = mockVideoDao,
                videoProcessor = mockVideoProcessor
            )
            repo.startScan()
            advanceUntilIdle()

            verify(mockVideoDao).deleteByIds(listOf(1L))
            verify(mockVideoProcessor).deleteThumbnail(1L)
        }
    }

    @Test
    fun `keeps the index when the app can't see every image`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            whenever(mockMediaStoreScanner.canSeeAllImages()).thenReturn(false)
            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(emptyList()))
            whenever(mockDao.getAllTracked()).thenReturn(flowOf(listOf(TrackedImage(1L, 1000L))))

            val repo = ImageRepository(mockDao, mockMediaStoreScanner, mockOcrProcessor, dispatcher = testDispatcher)
            repo.startScan()
            advanceUntilIdle()

            verify(mockDao, never()).deleteByIds(any())
        }
    }

    @Test
    fun `keeps the index and thumbnails when the app can't see every video`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val mockPrefs = mock<UserPreferences>()
            whenever(mockPrefs.indexVideos).thenReturn(true)
            whenever(mockMediaStoreScanner.canSeeAllImages()).thenReturn(true)
            whenever(mockMediaStoreScanner.canSeeAllVideos()).thenReturn(false)
            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(emptyList()))
            whenever(mockDao.getAllTracked()).thenReturn(flowOf(emptyList()))
            whenever(mockMediaStoreScanner.scanVideos(any())).thenReturn(flowOf(emptyList()))
            whenever(mockVideoDao.getAllTracked()).thenReturn(flowOf(listOf(TrackedVideo(1L, 1000L))))

            val repo = ImageRepository(
                mockDao, mockMediaStoreScanner, mockOcrProcessor, mockPrefs,
                dispatcher = testDispatcher, videoDao = mockVideoDao, videoProcessor = mockVideoProcessor
            )
            repo.startScan()
            advanceUntilIdle()

            verify(mockMediaStoreScanner).scanVideos(any())
            verify(mockVideoDao, never()).deleteByIds(any())
            verify(mockVideoProcessor, never()).deleteThumbnail(any())
        }
    }

    @Test
    fun `a failed gallery query keeps the index and later scans still work`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            whenever(mockMediaStoreScanner.canSeeAllImages()).thenReturn(true)
            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flow { throw java.io.IOException("no cursor") })
            whenever(mockDao.getAllTracked()).thenReturn(flowOf(listOf(TrackedImage(1L, 1000L))))
            whenever(mockOcrProcessor.extractTextFromUri(any())).thenReturn("text")

            val repo = ImageRepository(mockDao, mockMediaStoreScanner, mockOcrProcessor, dispatcher = testDispatcher)
            repo.startScan()
            advanceUntilIdle()

            verify(mockDao, never()).deleteByIds(any())
            assertFalse(repo.isScanning.value)

            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(
                flowOf(listOf(MediaStoreScanner.ImageItem(2L, "new.jpg", 2000L, "content://2")))
            )
            repo.startScan()
            advanceUntilIdle()

            verify(mockDao).upsert(any())
        }
    }

    @Test
    fun `deletes many images in batches SQLite accepts`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val gone = (1L..2500L).toList()
            whenever(mockMediaStoreScanner.canSeeAllImages()).thenReturn(true)
            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(emptyList()))
            whenever(mockDao.getAllTracked()).thenReturn(flowOf(gone.map { TrackedImage(it, 1L) }))

            val repo = ImageRepository(mockDao, mockMediaStoreScanner, mockOcrProcessor, dispatcher = testDispatcher)
            repo.startScan()
            advanceUntilIdle()

            val batches = argumentCaptor<List<Long>>()
            verify(mockDao, atLeast(1)).deleteByIds(batches.capture())
            assertTrue(batches.allValues.all { it.size <= 999 })
            assertEquals(gone, batches.allValues.flatten())
        }
    }

    @Test
    fun `an image that can't be read is not stored, so the next scan retries it`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(
                flowOf(listOf(MediaStoreScanner.ImageItem(1L, "a.jpg", 1000L, "content://1")))
            )
            whenever(mockDao.getAllTracked()).thenReturn(flowOf(emptyList()))
            whenever(mockOcrProcessor.extractTextFromUri(any())).thenReturn(null, "text")

            val repo = ImageRepository(mockDao, mockMediaStoreScanner, mockOcrProcessor, dispatcher = testDispatcher)
            repo.startScan()
            advanceUntilIdle()
            verify(mockDao, never()).upsert(any())

            repo.startScan()
            advanceUntilIdle()
            val stored = argumentCaptor<ScannedImage>()
            verify(mockDao).upsert(stored.capture())
            assertEquals("text", stored.firstValue.extractedText)
            assertEquals(OCR_VERSION, stored.firstValue.ocrVersion)
        }
    }

    @Test
    fun `older entries are read again after new files, keeping the old text when that fails`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val mockPrefs = mock<UserPreferences>()
            whenever(mockPrefs.indexVideos).thenReturn(true)
            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(
                flowOf(listOf(MediaStoreScanner.ImageItem(3L, "new.jpg", 3000L, "content://3")))
            )
            whenever(mockMediaStoreScanner.scanVideos(any())).thenReturn(flowOf(emptyList()))
            whenever(mockDao.getAllTracked()).thenReturn(flowOf(emptyList()))
            whenever(mockVideoDao.getAllTracked()).thenReturn(flowOf(emptyList()))
            whenever(mockDao.getOutdated(OCR_VERSION)).thenReturn(
                listOf(OutdatedItem(1L, "content://1", 1000L), OutdatedItem(2L, "content://2", 2000L))
            )
            whenever(mockVideoDao.getOutdated(OCR_VERSION)).thenReturn(listOf(OutdatedItem(4L, "content://4", 4000L)))
            whenever(mockOcrProcessor.extractTextFromUri("content://1")).thenReturn("better")
            whenever(mockOcrProcessor.extractTextFromUri("content://2")).thenReturn(null)
            whenever(mockOcrProcessor.extractTextFromUri("content://3")).thenReturn("new")
            // Mocked, because unit tests have no real org.json to build framesJson with.
            val reread = mock<ProcessedVideo>()
            whenever(reread.concatenatedText).thenReturn("better video")
            whenever(reread.framesJson).thenReturn("[]")
            whenever(reread.textWasRead).thenReturn(true)
            whenever(mockVideoProcessor.process(any(), any())).thenReturn(reread)

            val repo = ImageRepository(
                mockDao, mockMediaStoreScanner, mockOcrProcessor, mockPrefs,
                dispatcher = testDispatcher, videoDao = mockVideoDao, videoProcessor = mockVideoProcessor
            )
            repo.startScan()
            advanceUntilIdle()

            inOrder(mockDao, mockVideoDao) {
                verify(mockDao).upsert(any())
                verify(mockDao).updateText(eq(1L), eq(1000L), eq("better"), any(), eq(OCR_VERSION))
                verify(mockVideoDao).updateText(eq(4L), eq(4000L), eq("better video"), eq("[]"), any(), eq(OCR_VERSION))
            }
            verify(mockDao, never()).updateText(eq(2L), any(), any(), any(), any())
            verify(mockVideoDao, never()).upsert(any())
            assertFalse(repo.isScanning.value)
        }
    }

    @Test
    fun `a video that can't be decoded is indexed without counting its text as read`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val mockPrefs = mock<UserPreferences>()
            whenever(mockPrefs.indexVideos).thenReturn(true)
            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(emptyList()))
            whenever(mockDao.getAllTracked()).thenReturn(flowOf(emptyList()))
            whenever(mockMediaStoreScanner.scanVideos(any())).thenReturn(
                flowOf(listOf(MediaStoreScanner.VideoItem(1L, "a.mp4", 1000L, "content://1", 1000L)))
            )
            whenever(mockVideoDao.getAllTracked()).thenReturn(flowOf(emptyList()))
            whenever(mockVideoDao.getOutdated(any())).thenReturn(listOf(OutdatedItem(1L, "content://1", 1000L)))
            val undecodable = mock<ProcessedVideo>()
            whenever(undecodable.concatenatedText).thenReturn("")
            whenever(undecodable.framesJson).thenReturn("[]")
            whenever(undecodable.thumbnailPath).thenReturn("")
            whenever(undecodable.textWasRead).thenReturn(false)
            whenever(mockVideoProcessor.process(any(), any())).thenReturn(undecodable)

            val repo = ImageRepository(
                mockDao, mockMediaStoreScanner, mockOcrProcessor, mockPrefs,
                dispatcher = testDispatcher, videoDao = mockVideoDao, videoProcessor = mockVideoProcessor
            )
            repo.startScan()
            advanceUntilIdle()

            val stored = argumentCaptor<ScannedVideo>()
            verify(mockVideoDao).upsert(stored.capture())
            assertEquals(0, stored.firstValue.ocrVersion)
            verify(mockVideoDao, never()).updateText(any(), any(), any(), any(), any(), any())
        }
    }

    private fun image(id: Long) = MediaStoreScanner.ImageItem(id, "$id.jpg", id, "content://$id")

    /** A repository whose index is the images that were stored so far. */
    private suspend fun repoWithIndex(dispatcher: kotlinx.coroutines.CoroutineDispatcher, stored: MutableList<ScannedImage>): ImageRepository {
        whenever(mockDao.getAllTracked()).thenAnswer { flowOf(stored.map { TrackedImage(it.mediaStoreId, it.dateModified) }) }
        whenever(mockDao.upsert(any())).thenAnswer { stored += it.getArgument<ScannedImage>(0); Unit }
        return ImageRepository(mockDao, mockMediaStoreScanner, mockOcrProcessor, dispatcher = dispatcher)
    }

    @Test
    fun `returning to the app indexes new files, and shows nothing when there are none`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val stored = mutableListOf<ScannedImage>()
            val repo = repoWithIndex(testDispatcher, stored)
            whenever(mockOcrProcessor.extractTextFromUri(any())).thenReturn("text")
            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(listOf(image(1))))
            val shown = mutableListOf<Boolean>()
            val job = launch { repo.isScanning.collect { shown += it } }

            repo.checkForChanges()
            advanceUntilIdle()
            assertEquals(listOf(1L), stored.map { it.mediaStoreId })
            assertEquals(listOf(false, true, false), shown)

            repo.checkForChanges()
            advanceUntilIdle()
            assertEquals(listOf(false, true, false), shown)

            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(listOf(image(2), image(1))))
            repo.checkForChanges()
            advanceUntilIdle()
            assertEquals(listOf(1L, 2L), stored.map { it.mediaStoreId })
            job.cancel()
        }
    }

    @Test
    fun `new files don't wait for a long re-read, which then continues`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val stored = mutableListOf<ScannedImage>()
            val repo = repoWithIndex(testDispatcher, stored)
            val outdated = (100L until 200L).map { OutdatedItem(it, "content://$it", it) }.toMutableList()
            val order = mutableListOf<String>()
            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(emptyList()))
            whenever(mockDao.getOutdated(any())).thenAnswer { outdated.toList() }
            whenever(mockDao.updateText(any(), any(), any(), any(), any())).thenAnswer { call ->
                outdated.removeAll { it.mediaStoreId == call.getArgument<Long>(0) }; Unit
            }
            mockOcrProcessor.stub {
                onBlocking { extractTextFromUri(any()) } doSuspendableAnswer {
                    delay(1000)
                    order += it.getArgument<String>(0)
                    "text"
                }
            }

            repo.checkForChanges()
            advanceTimeBy(5500)
            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(listOf(image(1))))
            repo.checkForChanges()
            advanceUntilIdle()

            assertTrue("read after ${order.indexOf("content://1")}", order.indexOf("content://1") in 20..24)
            assertEquals(101, order.size)
            assertEquals(101, order.toSet().size)
            assertFalse(repo.isScanning.value)
        }
    }

    @Test
    fun `a stopped scan stays stopped until the app is opened anew or a scan is started`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val stored = mutableListOf<ScannedImage>()
            val repo = repoWithIndex(testDispatcher, stored)
            whenever(mockOcrProcessor.extractTextFromUri(any())).thenReturn("text")
            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(listOf(image(1))))
            repo.startScan()
            repo.cancelScan()
            repo.checkForChanges()
            advanceUntilIdle()
            assertEquals(0, stored.size)

            repo.allowAutomaticScans()
            repo.checkForChanges()
            advanceUntilIdle()
            assertEquals(1, stored.size)
        }
    }

    @Test
    fun `an unreadable file isn't tried on every return to the app, only on a manual scan`() {
        val testDispatcher = StandardTestDispatcher()
        runTest(testDispatcher) {
            val repo = repoWithIndex(testDispatcher, mutableListOf())
            whenever(mockOcrProcessor.extractTextFromUri(any())).thenReturn(null)
            whenever(mockMediaStoreScanner.scanImages(any())).thenReturn(flowOf(listOf(image(1))))
            repeat(3) { repo.checkForChanges(); advanceUntilIdle() }
            verify(mockOcrProcessor, times(1)).extractTextFromUri(any())
            repo.startScan()
            advanceUntilIdle()
            verify(mockOcrProcessor, times(2)).extractTextFromUri(any())
        }
    }
}
