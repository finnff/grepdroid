package com.grepdroid.repository

import com.grepdroid.data.FolderSelection
import com.grepdroid.data.FtsQuery
import com.grepdroid.data.FuzzyQuery
import com.grepdroid.data.MediaStoreScanner
import com.grepdroid.data.OcrProcessor
import com.grepdroid.data.SpeechEngine
import com.grepdroid.data.SpeechTranscriber
import com.grepdroid.data.UserPreferences
import com.grepdroid.data.VideoProcessor
import com.grepdroid.data.db.ImageDao
import com.grepdroid.data.db.ImageHit
import com.grepdroid.data.db.MAX_SQL_IDS
import com.grepdroid.data.db.OCR_VERSION
import com.grepdroid.data.db.OutdatedItem
import com.grepdroid.data.db.ScannedVideo
import com.grepdroid.data.db.ScoredImageHit
import com.grepdroid.data.db.ScoredVideoHit
import com.grepdroid.data.db.VideoDao
import com.grepdroid.data.db.VideoHit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class ScanProgress(
    val processed: Int = 0,
    val total: Int = 0,
    val estimatedSecondsRemaining: Long? = null,
    /** What's being worked on, when it isn't plain OCR (e.g. "Transcribing speech"). */
    val label: String? = null
) {
    val fraction: Float get() = if (total == 0) 0f else processed.toFloat() / total
}

class ImageRepository(
    private val dao: ImageDao,
    private val mediaStoreScanner: MediaStoreScanner,
    private val ocrProcessor: OcrProcessor,
    private val userPreferences: UserPreferences? = null,
    private val dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
    private val videoDao: VideoDao? = null,
    private val videoProcessor: VideoProcessor? = null,
    private val speechEngine: SpeechEngine? = null
) {

    private val scanSemaphore = Semaphore(4)
    private val videoScanSemaphore = Semaphore(2)
    private var scanJob: Job? = null
    private var regenJob: Job? = null
    private val scope = CoroutineScope(dispatcher)

    private val scanLock = Any()
    private var scanRunning = false

    /** Set when files may have changed during a scan, so it should look again. */
    @Volatile
    private var changesPending = false

    @Volatile
    private var stoppedByUser = false

    /**
     * Address and date of files that couldn't be read. They're tried again when the app
     * restarts, on a manual scan or when they change, not every time the app is opened.
     */
    private val unreadable = ConcurrentHashMap.newKeySet<Pair<String, Long>>()

    private val _scanProgress = MutableStateFlow(ScanProgress())
    val scanProgress: StateFlow<ScanProgress> = _scanProgress.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    /** Every image matching [query], in no particular order. */
    fun search(query: String): Flow<List<ImageHit>> =
        FtsQuery.sanitize(query)?.let { match ->
            dao.search(match).emptyOnError().flowOn(Dispatchers.IO)
        } ?: flowOf(emptyList())

    fun fuzzySearch(query: String): Flow<List<ScoredImageHit>> = flow {
        emit(FuzzyQuery.images(query)?.let { dao.searchFuzzy(it) }.orEmpty())
    }.emptyOnError().flowOn(Dispatchers.IO)

    /** Every video matching [query], in no particular order. */
    fun searchVideos(query: String): Flow<List<VideoHit>> =
        FtsQuery.sanitize(query)?.let { match ->
            (videoDao?.search(match) ?: flowOf(emptyList())).emptyOnError().flowOn(Dispatchers.IO)
        } ?: flowOf(emptyList())

    fun fuzzySearchVideos(query: String): Flow<List<ScoredVideoHit>> = flow {
        emit(FuzzyQuery.videos(query)?.let { videoDao?.searchFuzzy(it) }.orEmpty())
    }.emptyOnError().flowOn(Dispatchers.IO)

    /** A failed search shows no results instead of crashing the app. */
    private fun <T> Flow<List<T>>.emptyOnError(): Flow<List<T>> = catch {
        it.printStackTrace()
        emit(emptyList())
    }

    fun getAllTracked() = dao.getAllTracked().flowOn(Dispatchers.IO)

    fun getTotalScannedCount(): Flow<Int> = dao.getTotalCount().flowOn(Dispatchers.IO)

    fun getTotalScannedVideoCount(): Flow<Int> =
        videoDao?.getTotalCount()?.flowOn(Dispatchers.IO) ?: flowOf(0)

    fun getAvailableBuckets(): List<MediaStoreScanner.ImageBucket> =
        mediaStoreScanner.getAvailableBuckets()

    fun getAvailableVideoBuckets(): List<MediaStoreScanner.VideoBucket> =
        mediaStoreScanner.getAvailableVideoBuckets()

    /** Null when the choice made in an older version can't be converted right now. */
    fun getImageFolders(): FolderSelection? {
        val prefs = userPreferences ?: return FolderSelection()
        prefs.imageFolders?.let { return it }
        val available = getAvailableBuckets().map { it.bucketId }.toSet()
        return convertOldSelection(prefs.oldSelectedBucketIds, available)?.also {
            if (mediaStoreScanner.canSeeAllImages()) prefs.imageFolders = it
        }
    }

    fun setImageFolders(folders: FolderSelection) {
        userPreferences?.imageFolders = folders
    }

    /** See [getImageFolders]. */
    fun getVideoFolders(): FolderSelection? {
        val prefs = userPreferences ?: return FolderSelection()
        prefs.videoFolders?.let { return it }
        val available = getAvailableVideoBuckets().map { it.bucketId }.toSet()
        return convertOldSelection(prefs.oldSelectedVideoBucketIds, available)?.also {
            if (mediaStoreScanner.canSeeAllVideos()) prefs.videoFolders = it
        }
    }

    fun setVideoFolders(folders: FolderSelection) {
        userPreferences?.videoFolders = folders
    }

    /**
     * Every folder that's there now but wasn't ticked counts as unticked. Only stored once
     * the app can see all folders, or the hidden ones would later be taken for new.
     */
    private fun convertOldSelection(ticked: Set<Long>, available: Set<Long>): FolderSelection? = when {
        ticked.isEmpty() -> FolderSelection()
        available.isEmpty() -> null
        else -> FolderSelection(unticked = available - ticked)
    }

    fun getIndexVideos(): Boolean = userPreferences?.indexVideos ?: false

    fun setIndexVideos(value: Boolean) {
        userPreferences?.indexVideos = value
    }

    /**
     * Looks for new, changed and deleted files, and only shows progress when there's
     * something to do. During a scan it makes that scan look again soon instead.
     */
    fun checkForChanges() {
        if (stoppedByUser || regenJob?.isActive == true) return
        synchronized(scanLock) {
            if (scanRunning) {
                changesPending = true
                return
            }
        }
        launchScan(showAtOnce = false)
    }

    /** Lets [checkForChanges] scan again after [cancelScan]; for when the app is opened anew. */
    fun allowAutomaticScans() {
        stoppedByUser = false
    }

    fun startScan() {
        stoppedByUser = false
        unreadable.clear()
        launchScan(showAtOnce = true)
    }

    private fun launchScan(showAtOnce: Boolean) {
        // Capture any in-flight scan so the new one waits for it to actually
        // stop before starting. Without cancelAndJoin, a cancel()+start()
        // sequence (e.g. confirming a new folder selection) could let two
        // scans overlap and race on _scanProgress / the OCR semaphores.
        val prior = scanJob
        scanJob = scope.launch {
            prior?.cancelAndJoin()
            regenJob?.cancelAndJoin()
            synchronized(scanLock) {
                scanRunning = true
                changesPending = false
            }
            if (showAtOnce) showProgress(ScanProgress())
            try {
                do {
                    scanImages()
                    if (userPreferences?.indexVideos == true && videoDao != null && videoProcessor != null) {
                        scanVideos()
                        if (userPreferences.transcribeSpeech) transcribeVideos()
                    }
                    // Last, because it can take hours and new files shouldn't have to wait for it.
                    rereadImages()
                    if (userPreferences?.indexVideos == true) rereadVideos()
                    val again = synchronized(scanLock) {
                        changesPending.also {
                            changesPending = false
                            scanRunning = it
                        }
                    }
                } while (again)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // E.g. the gallery couldn't be read. What's indexed so far stays; the
                // next scan picks up the rest.
                e.printStackTrace()
            } finally {
                synchronized(scanLock) { scanRunning = false }
                _isScanning.value = false
            }
        }
    }

    private fun showProgress(progress: ScanProgress) {
        _scanProgress.value = progress
        _isScanning.value = true
    }

    private suspend fun scanImages() {
        val folders = getImageFolders() ?: return
        val canSeeAll = mediaStoreScanner.canSeeAllImages()
        val allImages = mediaStoreScanner.scanImages(folders).first()
        val trackedImages = dao.getAllTracked().first()
        val trackedIds = trackedImages.associate { it.mediaStoreId to it.dateModified }

        val toScan = allImages.filter { image ->
            val existingDate = trackedIds[image.mediaStoreId]
            existingDate != image.dateModified && (image.contentUri to image.dateModified) !in unreadable
        }

        val currentIds = allImages.map { it.mediaStoreId }.toSet()
        val deletedIds = trackedImages
            .map { it.mediaStoreId }
            .filter { it !in currentIds }
        // Without full access, a missing image may just be hidden from us, not deleted.
        if (canSeeAll) {
            deletedIds.chunked(MAX_SQL_IDS).forEach { dao.deleteByIds(it) }
        }

        val totalImages = toScan.size
        if (totalImages == 0) return

        val processed = AtomicInteger(0)
        val scanStartTime = System.currentTimeMillis()

        showProgress(ScanProgress(0, totalImages))

        coroutineScope {
            for (image in toScan) {
                launch {
                    scanSemaphore.withPermit {
                        val text = ocrProcessor.extractTextFromUri(image.contentUri)
                        if (text == null) {
                            // Not stored, so it's tried again later.
                            unreadable += image.contentUri to image.dateModified
                        } else {
                            dao.upsert(
                                com.grepdroid.data.db.ScannedImage(
                                    mediaStoreId = image.mediaStoreId,
                                    contentUri = image.contentUri,
                                    displayName = image.displayName,
                                    dateModified = image.dateModified,
                                    extractedText = text,
                                    scannedAt = System.currentTimeMillis(),
                                    ocrVersion = OCR_VERSION
                                )
                            )
                        }

                        val count = processed.incrementAndGet()
                        val elapsedMs = System.currentTimeMillis() - scanStartTime
                        val eta = if (count >= 3) {
                            val avgMs = elapsedMs.toDouble() / count
                            val remaining = totalImages - count
                            (avgMs * remaining / 1000).toLong()
                        } else {
                            null
                        }
                        _scanProgress.value = ScanProgress(count, totalImages, eta)
                    }
                }
            }
        }

        _scanProgress.value = ScanProgress(totalImages, totalImages, 0)
    }

    private suspend fun scanVideos() {
        val processor = videoProcessor ?: return
        val dao = videoDao ?: return

        val folders = getVideoFolders() ?: return
        val canSeeAll = mediaStoreScanner.canSeeAllVideos()
        val allVideos = mediaStoreScanner.scanVideos(folders).first()
        val trackedVideos = dao.getAllTracked().first()
        val trackedIds = trackedVideos.associate { it.mediaStoreId to it.dateModified }

        val toScan = allVideos.filter { video ->
            val existingDate = trackedIds[video.mediaStoreId]
            existingDate != video.dateModified && (video.contentUri to video.dateModified) !in unreadable
        }

        val currentIds = allVideos.map { it.mediaStoreId }.toSet()
        val deletedIds = trackedVideos
            .map { it.mediaStoreId }
            .filter { it !in currentIds }
        if (canSeeAll) {
            deletedIds.chunked(MAX_SQL_IDS).forEach { dao.deleteByIds(it) }
            // Drop the cached thumbnail for each removed video so cacheDir
            // doesn't accumulate orphaned thumb_<id>.jpg files over time.
            deletedIds.forEach { processor.deleteThumbnail(it) }
        }

        val totalVideos = toScan.size
        if (totalVideos == 0) return

        val processed = AtomicInteger(0)
        val scanStartTime = System.currentTimeMillis()

        showProgress(ScanProgress(0, totalVideos))

        coroutineScope {
            for (video in toScan) {
                launch {
                    videoScanSemaphore.withPermit {
                        val result = processor.process(video.contentUri, video.mediaStoreId)
                        if (result?.textWasRead != true) unreadable += video.contentUri to video.dateModified
                        if (result != null) {
                            dao.upsert(
                                ScannedVideo(
                                    mediaStoreId = video.mediaStoreId,
                                    contentUri = video.contentUri,
                                    displayName = video.displayName,
                                    durationMs = result.durationMs,
                                    dateModified = video.dateModified,
                                    extractedText = result.concatenatedText,
                                    frameTimestampsJson = result.framesJson,
                                    thumbnailPath = result.thumbnailPath,
                                    scannedAt = System.currentTimeMillis(),
                                    // Still indexed when it can't be read, because its speech may
                                    // be; version 0 makes later scans try its text again.
                                    ocrVersion = if (result.textWasRead) OCR_VERSION else 0
                                )
                            )
                        }

                        val count = processed.incrementAndGet()
                        val elapsedMs = System.currentTimeMillis() - scanStartTime
                        val eta = if (count >= 2) {
                            val avgMs = elapsedMs.toDouble() / count
                            val remaining = totalVideos - count
                            (avgMs * remaining / 1000).toLong()
                        } else {
                            null
                        }
                        _scanProgress.value = ScanProgress(count, totalVideos, eta)
                    }
                }
            }
        }

        _scanProgress.value = ScanProgress(totalVideos, totalVideos, 0)
    }

    /** Reads images again that were indexed by an older version of the text recognition. */
    private suspend fun rereadImages() =
        reread(dao.getOutdated(OCR_VERSION), scanSemaphore, "Improving image text") { image ->
            val text = ocrProcessor.extractTextFromUri(image.contentUri)
            if (text != null) {
                dao.updateText(image.mediaStoreId, image.dateModified, text, System.currentTimeMillis(), OCR_VERSION)
            }
            text != null
        }

    /** See [rereadImages]. */
    private suspend fun rereadVideos() {
        val processor = videoProcessor ?: return
        val dao = videoDao ?: return
        reread(dao.getOutdated(OCR_VERSION), videoScanSemaphore, "Improving video text") { video ->
            val result = processor.process(video.contentUri, video.mediaStoreId)?.takeIf { it.textWasRead }
            if (result != null) {
                dao.updateText(
                    video.mediaStoreId, video.dateModified, result.concatenatedText, result.framesJson,
                    System.currentTimeMillis(), OCR_VERSION
                )
            }
            result != null
        }
    }

    /**
     * What's done is stored right away, so a stopped pass continues where it was. Stops early
     * when there may be new files, and pauses while the phone is hot. [read] returns whether
     * the item could be read.
     */
    private suspend fun reread(
        outdated: List<OutdatedItem>,
        semaphore: Semaphore,
        label: String,
        read: suspend (OutdatedItem) -> Boolean
    ) {
        val items = outdated.filter { (it.contentUri to it.dateModified) !in unreadable }
        if (items.isEmpty()) return
        val processed = AtomicInteger(0)
        val startTime = System.currentTimeMillis()
        showProgress(ScanProgress(0, items.size, label = label))
        coroutineScope {
            for (item in items) {
                launch {
                    semaphore.withPermit {
                        while (speechEngine?.isOverheating() == true && !changesPending) {
                            _scanProgress.update { it.copy(label = "Phone is hot, pausing") }
                            delay(15_000)
                        }
                        if (changesPending) return@withPermit
                        if (!read(item)) unreadable += item.contentUri to item.dateModified
                        val count = processed.incrementAndGet()
                        val elapsedMs = System.currentTimeMillis() - startTime
                        val eta = if (count >= 3) (elapsedMs.toDouble() / count * (items.size - count) / 1000).toLong() else null
                        _scanProgress.value = ScanProgress(count, items.size, eta, label)
                    }
                }
            }
        }
    }

    /**
     * Transcribes every indexed video that hasn't been yet (new ones, and all existing
     * ones the first time this runs), newest first, one at a time. Skipped until the
     * speech model has been downloaded. Waits while the phone is overheating, and
     * re-opens the recognizer with more or fewer threads when the charger is plugged
     * in or out.
     */
    private suspend fun transcribeVideos() {
        val engine = speechEngine ?: return
        val dao = videoDao ?: return
        if (!engine.model.isReady) return
        val todo = dao.getUntranscribed()
        if (todo.isEmpty()) return

        val label = "Transcribing speech"
        val startTime = System.currentTimeMillis()
        var pausedMs = 0L
        showProgress(ScanProgress(0, todo.size, label = label))
        var transcriber: SpeechTranscriber? = null
        try {
            for ((index, video) in todo.withIndex()) {
                // Deleted mid-batch: stop, leaving the rest untouched for after a re-download.
                if (!engine.model.isReady) return
                if (changesPending) return
                if (engine.isOverheating()) {
                    val pauseStart = System.currentTimeMillis()
                    _scanProgress.value = _scanProgress.value.copy(label = "Phone is hot, pausing transcription")
                    while (engine.isOverheating() && !changesPending) delay(15_000)
                    pausedMs += System.currentTimeMillis() - pauseStart
                    _scanProgress.value = _scanProgress.value.copy(label = label)
                }
                val threads = engine.preferredThreads()
                val current = transcriber?.takeIf { it.threads == threads } ?: run {
                    transcriber?.close()
                    transcriber = null
                    try {
                        engine.open(threads).also { transcriber = it }
                    } catch (e: Throwable) {
                        // E.g. not enough memory for the model. Try again next scan
                        // rather than crash the app.
                        e.printStackTrace()
                        return
                    }
                }

                val now = System.currentTimeMillis()
                try {
                    // A video without an audio track is "done" with an empty transcript.
                    val transcript = current.transcribe(video.contentUri)
                    dao.updateTranscript(
                        video.mediaStoreId,
                        transcript?.text.orEmpty(),
                        transcript?.segmentsJson.orEmpty(),
                        now
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.printStackTrace()
                    dao.updateTranscript(video.mediaStoreId, "", "", ScannedVideo.TRANSCRIBE_FAILED)
                }

                val count = index + 1
                val workedMs = System.currentTimeMillis() - startTime - pausedMs
                val eta = if (count >= 2) (workedMs.toDouble() / count * (todo.size - count) / 1000).toLong() else null
                _scanProgress.value = ScanProgress(count, todo.size, eta, label)
            }
        } finally {
            transcriber?.close()
        }
    }

    /**
     * One-off repair pass: for every tracked video whose thumbnail file is
     * missing (or whose path was never populated), decode a single frame and
     * store a fresh thumbnail in filesDir. Unlike a normal scan this touches
     * videos regardless of dateModified, so it recovers thumbnails lost to
     * cacheDir eviction. Reports progress on the scan channel so the UI bar
     * shows it and [cancelScan] can abort it.
     */
    fun regenerateMissingVideoThumbnails() {
        val processor = videoProcessor ?: return
        val dao = videoDao ?: return
        regenJob = scope.launch {
            scanJob?.cancelAndJoin()
            _isScanning.value = true
            _scanProgress.value = ScanProgress()
            try {
                val tracked = dao.getThumbnails()
                val missing = tracked.filter {
                    it.thumbnailPath.isBlank() || !java.io.File(it.thumbnailPath).exists()
                }
                val total = missing.size
                if (total == 0) {
                    _scanProgress.value = ScanProgress(0, 0)
                    return@launch
                }
                val processed = AtomicInteger(0)
                val startTime = System.currentTimeMillis()
                _scanProgress.value = ScanProgress(0, total)
                coroutineScope {
                    for (v in missing) {
                        launch {
                            videoScanSemaphore.withPermit {
                                val path = processor.regenerateThumbnail(v.contentUri, v.mediaStoreId)
                                if (path != null) {
                                    dao.updateThumbnailPath(v.mediaStoreId, path)
                                }
                                val count = processed.incrementAndGet()
                                val elapsedMs = System.currentTimeMillis() - startTime
                                val eta = if (count >= 2) {
                                    val avgMs = elapsedMs.toDouble() / count
                                    ((total - count) * avgMs / 1000).toLong()
                                } else null
                                _scanProgress.value = ScanProgress(count, total, eta)
                            }
                        }
                    }
                }
                _scanProgress.value = ScanProgress(total, total, 0)
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun cancelScan() {
        stoppedByUser = true
        scanJob?.cancel()
        regenJob?.cancel()
        _isScanning.value = false
        _scanProgress.value = ScanProgress()
    }

    suspend fun getScannedImage(mediaStoreId: Long) = dao.getById(mediaStoreId)

    suspend fun getScannedVideo(mediaStoreId: Long) = videoDao?.getById(mediaStoreId)
}
