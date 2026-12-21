package dev.ghosticus.vectorlayers

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import dev.ghosticus.vectorlayers.data.ImageImporter
import dev.ghosticus.vectorlayers.ui.AppTheme
import dev.ghosticus.vectorlayers.ui.AppViewModel
import dev.ghosticus.vectorlayers.ui.ExportScreen
import dev.ghosticus.vectorlayers.ui.LibraryScreen
import dev.ghosticus.vectorlayers.ui.ReviewScreen
import dev.ghosticus.vectorlayers.ui.Screen
import dev.ghosticus.vectorlayers.ui.SetupScreen

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppTheme { AppRoot(vm) } }
    }

    override fun onStop() {
        vm.flushInBackground()
        super.onStop()
    }
}

@Composable
private fun AppRoot(vm: AppViewModel) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        if (vm.library == null) vm.refreshLibrary()
        vm.messages.collect { snackbar.showSnackbar(it) }
    }
    // The system document picker grants access to the chosen file only; no storage permission is needed.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { vm.onImagePicked(it) }
    val import = { picker.launch(ImageImporter.MIME_TYPES) }
    val packageImportPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { vm.onPackagePicked(it) }
    val importPackage = { packageImportPicker.launch(arrayOf("*/*")) }
    val packageExportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        vm.onPackageExportDestination(it)
    }
    val exportPackage: (String) -> Unit = { id ->
        vm.requestPackageExport(id) { suggestedName -> packageExportPicker.launch(suggestedName) }
    }
    BackHandler(enabled = vm.screen != Screen.LIBRARY) { vm.back() }
    Crossfade(targetState = vm.screen, label = "screen") { screen ->
        when (screen) {
            Screen.LIBRARY -> LibraryScreen(vm, snackbar, import, importPackage, exportPackage)
            Screen.SETUP -> SetupScreen(vm, snackbar, import)
            Screen.REVIEW -> ReviewScreen(vm, snackbar, exportPackage)
            Screen.EXPORT -> ExportScreen(vm, snackbar)
        }
    }
}
