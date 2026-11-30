package com.example

import android.Manifest
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.JarvisViewModel
import com.example.ui.PermissionHelper
import com.example.ui.screens.AliasesScreen
import com.example.ui.screens.ControlScreen
import com.example.ui.screens.TuningScreen
import com.example.ui.screens.TutorialScreen
import com.example.ui.theme.HudCyan
import com.example.ui.theme.JarvisAirTheme

private enum class ConsoleTab(
    val labelRes: Int,
    val icon: ImageVector,
    val tag: String,
    val fallbackLabel: String? = null,
) {
    CONTROL(R.string.nav_control, Icons.Outlined.PanTool, "tab_control"),
    LEARN(0, Icons.Filled.School, "tab_learn", fallbackLabel = "Learn"),
    ALIASES(R.string.nav_aliases, Icons.Filled.RecordVoiceOver, "tab_aliases"),
    TUNING(R.string.nav_tuning, Icons.Filled.Tune, "tab_tuning"),
}

@Composable
private fun ConsoleTab.label(): String = fallbackLabel ?: stringResource(labelRes)

class MainActivity : ComponentActivity() {

    private val viewModel: JarvisViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            JarvisAirTheme {
                JarvisConsoleApp(viewModel = viewModel)
            }
        }
    }
}

@Composable
private fun JarvisConsoleApp(viewModel: JarvisViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val runtimeState by viewModel.runtimeState.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val modelState by viewModel.modelState.collectAsStateWithLifecycle()
    val filteredApps by viewModel.filteredApps.collectAsStateWithLifecycle()
    val searchQuery by viewModel.appSearchQuery.collectAsStateWithLifecycle()
    val fuzzyTestQuery by viewModel.fuzzyTestQuery.collectAsStateWithLifecycle()
    val fuzzyTestMatch by viewModel.fuzzyTestMatch.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableStateOf(ConsoleTab.CONTROL) }

    // Refresh permission & Accessibility status whenever user returns from Android Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { viewModel.refreshPermissions() }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { viewModel.refreshPermissions() }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { viewModel.refreshPermissions() }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 680.dp

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        tonalElevation = 0.dp,
                    ) {
                        ConsoleTab.entries.forEach { tab ->
                            val selected = tab == selectedTab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { selectedTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = tab.icon,
                                        contentDescription = tab.label(),
                                    )
                                },
                                label = { Text(tab.label()) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = HudCyan,
                                    selectedTextColor = HudCyan,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                ),
                                modifier = Modifier.testTag(tab.tag),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useNavigationRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight(),
                    ) {
                        ConsoleTab.entries.forEach { tab ->
                            val selected = tab == selectedTab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { selectedTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = tab.icon,
                                        contentDescription = tab.label(),
                                    )
                                },
                                label = { Text(tab.label()) },
                                modifier = Modifier.testTag(tab.tag),
                            )
                        }
                    }
                }

                when (selectedTab) {
                    ConsoleTab.CONTROL -> {
                        ControlScreen(
                            runtimeState = runtimeState,
                            permissions = permissions,
                            modelState = modelState,
                            enabledGestures = settings.enabledGestures,
                            onToggleTracking = viewModel::toggleTrackingService,
                            onToggleClutch = viewModel::toggleClutchPause,
                            onRequestCamera = {
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            },
                            onRequestMic = {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            onRequestNotifications = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notificationPermissionLauncher.launch(
                                        Manifest.permission.POST_NOTIFICATIONS,
                                    )
                                }
                            },
                            onOpenAccessibilitySettings = {
                                context.startActivity(PermissionHelper.accessibilitySettingsIntent())
                            },
                            onOpenOverlaySettings = {
                                context.startActivity(PermissionHelper.overlaySettingsIntent(context))
                            },
                            onFetchModel = viewModel::fetchHandModel,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    ConsoleTab.LEARN -> {
                        TutorialScreen(modifier = Modifier.weight(1f))
                    }

                    ConsoleTab.ALIASES -> {
                        AliasesScreen(
                            apps = filteredApps,
                            searchQuery = searchQuery,
                            fuzzyTestQuery = fuzzyTestQuery,
                            fuzzyTestMatch = fuzzyTestMatch,
                            onSearchQueryChange = viewModel::updateAppSearchQuery,
                            onFuzzyTestQueryChange = viewModel::updateFuzzyTestQuery,
                            onSaveAliases = viewModel::saveAliasesForApp,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    ConsoleTab.TUNING -> {
                        TuningScreen(
                            settings = settings,
                            onUpdateSettings = viewModel::updateSettings,
                            onToggleGesture = viewModel::toggleGestureEnabled,
                            onResetDefaults = viewModel::resetSettingsToDefault,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}
