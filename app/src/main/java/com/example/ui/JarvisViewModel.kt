package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.HandModelManager
import com.example.data.SettingsRepository
import com.example.data.TrackingStateBus
import com.example.model.GestureType
import com.example.model.InstalledAppInfo
import com.example.model.ModelDownloadState
import com.example.model.ServiceRuntimeState
import com.example.model.TrackingSettings
import com.example.model.VoiceMatchResult
import com.example.service.HandTrackingForegroundService
import com.example.voice.VoiceAppMatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class JarvisViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsRepository = SettingsRepository(appContext)
    private val modelManager = HandModelManager(appContext)

    val settings: StateFlow<TrackingSettings> = settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = TrackingSettings(),
    )

    val runtimeState: StateFlow<ServiceRuntimeState> = TrackingStateBus.runtimeState
    val modelState: StateFlow<ModelDownloadState> = modelManager.state

    private val _permissions = MutableStateFlow(PermissionHelper.inspect(appContext))
    val permissions: StateFlow<PermissionSnapshot> = _permissions.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    private val _appSearchQuery = MutableStateFlow("")
    val appSearchQuery: StateFlow<String> = _appSearchQuery.asStateFlow()

    val filteredApps: StateFlow<List<InstalledAppInfo>> = combine(
        _installedApps,
        _appSearchQuery,
    ) { apps, query ->
        val trimmed = query.trim().lowercase()
        if (trimmed.isEmpty()) {
            apps
        } else {
            apps.filter { app ->
                app.label.lowercase().contains(trimmed) ||
                    app.packageName.lowercase().contains(trimmed) ||
                    app.customAliases.any { it.lowercase().contains(trimmed) }
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    private val _fuzzyTestQuery = MutableStateFlow("")
    val fuzzyTestQuery: StateFlow<String> = _fuzzyTestQuery.asStateFlow()

    val fuzzyTestMatch: StateFlow<VoiceMatchResult?> = combine(
        _fuzzyTestQuery,
        _installedApps,
    ) { query, apps ->
        if (query.isBlank()) null else VoiceAppMatcher.matchBestApp(query, apps)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = null,
    )

    init {
        modelManager.refreshState()
        viewModelScope.launch {
            settingsRepository.customAliasesFlow.collect { aliasMap ->
                _installedApps.value = settingsRepository.loadInstalledLaunchableApps(aliasMap)
            }
        }
    }

    fun refreshPermissions() {
        val snap = PermissionHelper.inspect(appContext)
        _permissions.value = snap
        modelManager.refreshState()
    }

    fun fetchHandModel() {
        viewModelScope.launch {
            modelManager.downloadModel()
        }
    }

    fun toggleTrackingService() {
        val currentlyActive = runtimeState.value.isTrackingActive
        if (currentlyActive) {
            HandTrackingForegroundService.stop(appContext)
        } else {
            refreshPermissions()
            if (_permissions.value.coreReady) {
                HandTrackingForegroundService.start(appContext)
            }
        }
    }

    fun toggleClutchPause() {
        if (runtimeState.value.isTrackingActive) {
            HandTrackingForegroundService.togglePause(appContext)
        }
    }

    fun updateAppSearchQuery(query: String) {
        _appSearchQuery.value = query
    }

    fun updateFuzzyTestQuery(query: String) {
        _fuzzyTestQuery.value = query
    }

    fun saveAliasesForApp(packageName: String, commaSeparatedInput: String) {
        val parsed = commaSeparatedInput
            .split(',', '\n', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        viewModelScope.launch {
            settingsRepository.setAliasesForPackage(packageName, parsed)
        }
    }

    fun updateSettings(transform: (TrackingSettings) -> TrackingSettings) {
        viewModelScope.launch {
            settingsRepository.updateSettings(transform)
        }
    }

    fun toggleGestureEnabled(gesture: GestureType, enabled: Boolean) {
        updateSettings { current ->
            val updated = current.enabledGestures.toMutableSet()
            if (enabled) updated.add(gesture) else updated.remove(gesture)
            current.copy(enabledGestures = updated)
        }
    }

    fun resetSettingsToDefault() {
        viewModelScope.launch {
            settingsRepository.resetSettings()
        }
    }
}
