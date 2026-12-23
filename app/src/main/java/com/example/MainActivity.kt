package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ai.configureAppCheck
import com.example.model.CaptureSourceMode
import com.example.ui.MainViewModel
import com.example.ui.components.LanguagePickerSheet
import com.example.ui.screens.LiveStudioScreen
import com.example.ui.screens.OverlaySettingsScreen
import com.example.ui.screens.QuickTranslateScreen
import com.example.ui.theme.TarjimTheme

private enum class AppTab(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    LIVE_STUDIO(
        route = "live_studio",
        labelRes = R.string.nav_live_studio,
        selectedIcon = Icons.Rounded.Subtitles,
        unselectedIcon = Icons.Outlined.Subtitles
    ),
    QUICK_TRANSLATE(
        route = "quick_translate",
        labelRes = R.string.nav_quick_translate,
        selectedIcon = Icons.Rounded.Translate,
        unselectedIcon = Icons.Outlined.Translate
    ),
    OVERLAY_SETTINGS(
        route = "overlay_settings",
        labelRes = R.string.nav_overlay_settings,
        selectedIcon = Icons.Rounded.Layers,
        unselectedIcon = Icons.Outlined.Layers
    )
}

private enum class PickerTarget { SOURCE, TARGET }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Mandatory Firebase App Check wiring before Compose UI or ViewModels
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            TarjimTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    TarjimApp()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TarjimApp(viewModel: MainViewModel = viewModel()) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val navController = rememberNavController()

    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val liveState by viewModel.liveState.collectAsStateWithLifecycle()
    val permissionStatus by viewModel.permissionStatus.collectAsStateWithLifecycle()
    val quickInput by viewModel.quickInputText.collectAsStateWithLifecycle()
    val quickState by viewModel.quickState.collectAsStateWithLifecycle()

    var activePicker by remember { mutableStateOf<PickerTarget?>(null) }

    // Refresh permissions whenever returning from Android System Overlay settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (!granted) {
            Toast.makeText(
                context,
                context.getString(R.string.error_audio_permission_needed),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissions()
    }

    val overlaySettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissions()
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            viewModel.startProjectionLiveService(
                mode = preferences.captureMode,
                resultCode = result.resultCode,
                projectionData = result.data!!
            )
        } else {
            Toast.makeText(
                context,
                "لم يتم تفعيل التقاط الشاشة والصوت الداخلي.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val openOverlaySettings: () -> Unit = {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        overlaySettingsLauncher.launch(intent)
    }

    val startOrStopLive: () -> Unit = {
        if (liveState.isRunning) {
            viewModel.stopLiveService()
        } else {
            val needsAudio = preferences.captureMode != CaptureSourceMode.SCREEN_TEXT_ONLY
            if (needsAudio && !permissionStatus.hasAudioPermission) {
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            } else if (!permissionStatus.hasOverlayPermission) {
                Toast.makeText(
                    context,
                    context.getString(R.string.error_overlay_permission_needed),
                    Toast.LENGTH_LONG
                ).show()
                openOverlaySettings()
            } else if (preferences.captureMode == CaptureSourceMode.MICROPHONE) {
                viewModel.startMicrophoneLiveService()
            } else {
                val mpManager = context.getSystemService(MediaProjectionManager::class.java)
                projectionLauncher.launch(mpManager.createScreenCaptureIntent())
            }
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: AppTab.LIVE_STUDIO.route

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Column {
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar {
                        AppTab.entries.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(AppTab.LIVE_STUDIO.route) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("nav_${tab.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(modifier = Modifier.fillMaxHeight()) {
                        AppTab.entries.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(AppTab.LIVE_STUDIO.route) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("nav_${tab.route}")
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    NavHost(
                        navController = navController,
                        startDestination = AppTab.LIVE_STUDIO.route
                    ) {
                        composable(AppTab.LIVE_STUDIO.route) {
                            LiveStudioScreen(
                                preferences = preferences,
                                liveState = liveState,
                                permissionStatus = permissionStatus,
                                onRequestOverlayPermission = openOverlaySettings,
                                onRequestAudioPermission = {
                                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                },
                                onRequestNotificationPermission = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        notificationPermissionLauncher.launch(
                                            Manifest.permission.POST_NOTIFICATIONS
                                        )
                                    }
                                },
                                onOpenSourcePicker = { activePicker = PickerTarget.SOURCE },
                                onOpenTargetPicker = { activePicker = PickerTarget.TARGET },
                                onSwapLanguages = viewModel::swapLanguages,
                                onSelectCaptureMode = viewModel::setCaptureMode,
                                onSelectSpeedMode = viewModel::setSpeedMode,
                                onStartOrStopLive = startOrStopLive,
                                onCaptureScreenNow = viewModel::triggerScreenTranslateNow,
                                onSpeakCaption = { text ->
                                    viewModel.speak(text, preferences.targetLangCode)
                                },
                                onClearHistory = viewModel::clearLiveHistory,
                                onDismissError = viewModel::clearLiveError
                            )
                        }

                        composable(AppTab.QUICK_TRANSLATE.route) {
                            QuickTranslateScreen(
                                preferences = preferences,
                                inputText = quickInput,
                                quickState = quickState,
                                onInputChanged = viewModel::onQuickInputChanged,
                                onTranslateText = viewModel::translateQuickText,
                                onImageSelected = viewModel::translatePickedImage,
                                onClear = viewModel::clearQuickTranslate,
                                onSpeak = { text ->
                                    viewModel.speak(text, preferences.targetLangCode)
                                },
                                onOpenSourcePicker = { activePicker = PickerTarget.SOURCE },
                                onOpenTargetPicker = { activePicker = PickerTarget.TARGET },
                                onSwapLanguages = viewModel::swapLanguages
                            )
                        }

                        composable(AppTab.OVERLAY_SETTINGS.route) {
                            OverlaySettingsScreen(
                                preferences = preferences,
                                onFontSizeChange = viewModel::setFontSize,
                                onOpacityChange = viewModel::setOverlayOpacity,
                                onShowOriginalChange = viewModel::setShowOriginalText,
                                onAutoScreenTextChange = viewModel::setAutoTranslateScreenText
                            )
                        }
                    }
                }
            }
        }
    }

    activePicker?.let { target ->
        LanguagePickerSheet(
            title = if (target == PickerTarget.SOURCE) "اختر لغة المصدر" else "اختر لغة الترجمة",
            includeAutoDetect = target == PickerTarget.SOURCE,
            selectedCode = if (target == PickerTarget.SOURCE) {
                preferences.sourceLangCode
            } else {
                preferences.targetLangCode
            },
            onSelect = { lang ->
                if (target == PickerTarget.SOURCE) {
                    viewModel.setSourceLanguage(lang.code)
                } else {
                    viewModel.setTargetLanguage(lang.code)
                }
            },
            onDismiss = { activePicker = null }
        )
    }
}
