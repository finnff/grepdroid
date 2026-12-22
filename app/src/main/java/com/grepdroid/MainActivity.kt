package com.grepdroid

import androidx.activity.compose.BackHandler
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.grepdroid.ui.MainViewModel
import com.grepdroid.ui.navigation.Screen
import com.grepdroid.ui.navigation.getScreenRoute
import com.grepdroid.ui.screen.ImageViewerScreen
import com.grepdroid.ui.screen.SearchScreen
import com.grepdroid.ui.screen.VideoViewerScreen
import com.grepdroid.ui.theme.GrepdroidTheme

class MainActivity : ComponentActivity() {

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val anyGranted = permissions.values.any { it }
        if (anyGranted) {
            (application as GrepdroidApp).repository.startScan()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Rotating the screen isn't opening the app anew.
        if (savedInstanceState == null) (application as GrepdroidApp).repository.allowAutomaticScans()
        requestPermissionsIfNeeded()

        setContent {
            GrepdroidTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    GrepdroidAppContent()
                }
            }
        }
    }

    /** Also runs when returning to the app, e.g. after taking a photo. */
    override fun onStart() {
        super.onStart()
        if (canReadSomeMedia()) (application as GrepdroidApp).repository.checkForChanges()
    }

    private fun canReadSomeMedia(): Boolean {
        val permissions = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            }
        }
        return permissions.any { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    }

    private fun requestPermissionsIfNeeded() {
        val fullAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

        val allGranted = fullAccess.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

        if (!allGranted) {
            // Asking for "selected photos" access too makes Android 14+ report it as such,
            // instead of briefly pretending the app has full access.
            val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                fullAccess + Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            } else {
                fullAccess
            }
            permissionLauncher.launch(permissions)
        }
    }

    @Composable
    fun GrepdroidAppContent() {
        val app = remember { application as GrepdroidApp }
        val viewModel: MainViewModel = viewModel(factory = MainViewModelFactory(app.repository, app.userPreferences, app.speechModel))
        val gridState = rememberLazyGridState()

        var currentRoute by remember { mutableStateOf(getScreenRoute(Screen.Search)) }
        var selectedImageId by remember { mutableStateOf<Long?>(null) }
        var selectedImage by remember { mutableStateOf<com.grepdroid.data.db.ScannedImage?>(null) }
        var selectedVideoId by remember { mutableStateOf<Long?>(null) }
        var selectedVideo by remember { mutableStateOf<com.grepdroid.data.db.ScannedVideo?>(null) }
        var searchQueryAtTap by remember { mutableStateOf("") }

        LaunchedEffect(selectedImageId) {
            if (selectedImageId != null) {
                selectedImage = app.repository.getScannedImage(selectedImageId!!)
            }
        }

        LaunchedEffect(selectedVideoId) {
            if (selectedVideoId != null) {
                selectedVideo = app.repository.getScannedVideo(selectedVideoId!!)
            }
        }

        when {
            currentRoute == getScreenRoute(Screen.Search) -> {
                SearchScreen(
                    onNavigateToImage = { id ->
                        searchQueryAtTap = viewModel.lastSearchQuery
                        selectedImageId = id
                        currentRoute = Screen.ImageViewer.createRoute(id)
                    },
                    onNavigateToVideo = { id ->
                        searchQueryAtTap = viewModel.lastSearchQuery
                        selectedVideoId = id
                        currentRoute = Screen.VideoViewer.createRoute(id)
                    },
                    viewModel = viewModel,
                    gridState = gridState
                )
            }
            selectedImageId != null -> {
                val onBackToSearch = {
                    currentRoute = getScreenRoute(Screen.Search)
                    selectedImageId = null
                    selectedImage = null
                }
                BackHandler(onBack = onBackToSearch)
                ImageViewerScreen(
                    mediaStoreId = selectedImageId!!,
                    onBack = onBackToSearch,
                    image = selectedImage
                )
            }
            selectedVideoId != null -> {
                val onBackToSearch = {
                    currentRoute = getScreenRoute(Screen.Search)
                    selectedVideoId = null
                    selectedVideo = null
                }
                BackHandler(onBack = onBackToSearch)
                VideoViewerScreen(
                    mediaStoreId = selectedVideoId!!,
                    searchQuery = searchQueryAtTap,
                    onBack = onBackToSearch,
                    video = selectedVideo
                )
            }
        }
    }
}

class MainViewModelFactory(
    private val repository: com.grepdroid.repository.ImageRepository,
    private val userPreferences: com.grepdroid.data.UserPreferences,
    private val speechModel: com.grepdroid.data.SpeechModel
) : androidx.lifecycle.ViewModelProvider.Factory {
    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return com.grepdroid.ui.MainViewModel(repository, userPreferences, speechModel = speechModel) as T
    }
}
