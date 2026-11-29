package com.example.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.GestureType
import com.example.model.InstalledAppInfo
import com.example.model.TrackingSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private val Context.jarvisDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "jarvis_air_settings",
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val INNER_BOX_INSET_X = floatPreferencesKey("inner_box_inset_x")
        val INNER_BOX_INSET_Y = floatPreferencesKey("inner_box_inset_y")

        // v2: the One Euro filter now works in screen-normalised units, so old pixel-space values
        // (beta 0.55) are meaningless. New keys make everyone start from the corrected defaults.
        val ONE_EURO_MIN_CUTOFF = floatPreferencesKey("one_euro_min_cutoff_v2")
        val ONE_EURO_BETA = floatPreferencesKey("one_euro_beta_v2")
        val STICKY_RADIUS_DP = floatPreferencesKey("sticky_radius_dp")
        val CLOSE_RANGE_PADDING = floatPreferencesKey("close_range_padding")
        val BATTERY_SAVER = booleanPreferencesKey("battery_saver")
        val DWELL_CLICK_MS = longPreferencesKey("dwell_click_ms")

        val PINCH_LONG_PRESS_MS = longPreferencesKey("pinch_long_press_ms")
        val OK_HOLD_MS = longPreferencesKey("ok_hold_ms")
        val SHAKA_HOLD_MS = longPreferencesKey("shaka_hold_ms")
        val CLUTCH_HOLD_MS = longPreferencesKey("clutch_hold_ms")
        val GESTURE_COOLDOWN_MS = longPreferencesKey("gesture_cooldown_ms")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val DISABLED_GESTURES = stringSetPreferencesKey("disabled_gestures")
        val VOICE_ALIASES_JSON = stringPreferencesKey("voice_aliases_json")
    }

    private fun readSettings(prefs: Preferences): TrackingSettings {
        val d = TrackingSettings()
        val disabledNames = prefs[Keys.DISABLED_GESTURES].orEmpty()
        val enabled = GestureType.entries.filterTo(mutableSetOf()) { it.name !in disabledNames }
        return TrackingSettings(
            innerBoxInsetX = (prefs[Keys.INNER_BOX_INSET_X] ?: d.innerBoxInsetX).coerceIn(0.05f, 0.35f),
            innerBoxInsetY = (prefs[Keys.INNER_BOX_INSET_Y] ?: d.innerBoxInsetY).coerceIn(0.05f, 0.35f),
            oneEuroMinCutoff = (prefs[Keys.ONE_EURO_MIN_CUTOFF] ?: d.oneEuroMinCutoff).coerceIn(0.3f, 3.0f),
            oneEuroBeta = (prefs[Keys.ONE_EURO_BETA] ?: d.oneEuroBeta).coerceIn(2f, 40f),
            stickyRadiusDp = (prefs[Keys.STICKY_RADIUS_DP] ?: d.stickyRadiusDp).coerceIn(0f, 16f),
            closeRangePadding = (prefs[Keys.CLOSE_RANGE_PADDING] ?: d.closeRangePadding).coerceIn(0f, 0.45f),
            batterySaver = prefs[Keys.BATTERY_SAVER] ?: d.batterySaver,
            dwellClickMs = (prefs[Keys.DWELL_CLICK_MS] ?: d.dwellClickMs).let { if (it <= 0L) 0L else it.coerceIn(500L, 2500L) },
            pinchLongPressMs = (prefs[Keys.PINCH_LONG_PRESS_MS] ?: d.pinchLongPressMs).coerceIn(280L, 900L),
            okHoldMs = (prefs[Keys.OK_HOLD_MS] ?: d.okHoldMs).coerceIn(250L, 1200L),
            shakaHoldMs = (prefs[Keys.SHAKA_HOLD_MS] ?: d.shakaHoldMs).coerceIn(180L, 900L),
            clutchHoldMs = (prefs[Keys.CLUTCH_HOLD_MS] ?: d.clutchHoldMs).coerceIn(800L, 2500L),
            gestureCooldownMs = (prefs[Keys.GESTURE_COOLDOWN_MS] ?: d.gestureCooldownMs).coerceIn(250L, 1200L),
            hapticsEnabled = prefs[Keys.HAPTICS_ENABLED] ?: d.hapticsEnabled,
            enabledGestures = enabled,
        )
    }

    val settingsFlow: Flow<TrackingSettings> = context.jarvisDataStore.data.map { prefs ->
        readSettings(prefs)
    }

    val customAliasesFlow: Flow<Map<String, List<String>>> = context.jarvisDataStore.data.map { prefs ->
        parseAliasesJson(prefs[Keys.VOICE_ALIASES_JSON])
    }

    suspend fun updateSettings(transform: (TrackingSettings) -> TrackingSettings) {
        context.jarvisDataStore.edit { prefs ->
            val updated = transform(readSettings(prefs))
            prefs[Keys.INNER_BOX_INSET_X] = updated.innerBoxInsetX
            prefs[Keys.INNER_BOX_INSET_Y] = updated.innerBoxInsetY
            prefs[Keys.ONE_EURO_MIN_CUTOFF] = updated.oneEuroMinCutoff
            prefs[Keys.ONE_EURO_BETA] = updated.oneEuroBeta
            prefs[Keys.STICKY_RADIUS_DP] = updated.stickyRadiusDp
            prefs[Keys.CLOSE_RANGE_PADDING] = updated.closeRangePadding
            prefs[Keys.BATTERY_SAVER] = updated.batterySaver
            prefs[Keys.DWELL_CLICK_MS] = updated.dwellClickMs
            prefs[Keys.PINCH_LONG_PRESS_MS] = updated.pinchLongPressMs
            prefs[Keys.OK_HOLD_MS] = updated.okHoldMs
            prefs[Keys.SHAKA_HOLD_MS] = updated.shakaHoldMs
            prefs[Keys.CLUTCH_HOLD_MS] = updated.clutchHoldMs
            prefs[Keys.GESTURE_COOLDOWN_MS] = updated.gestureCooldownMs
            prefs[Keys.HAPTICS_ENABLED] = updated.hapticsEnabled
            val disabled = GestureType.entries
                .filter { it !in updated.enabledGestures }
                .mapTo(mutableSetOf()) { it.name }
            prefs[Keys.DISABLED_GESTURES] = disabled
        }
    }

    suspend fun resetSettings() {
        updateSettings { TrackingSettings() }
    }

    suspend fun setAliasesForPackage(packageName: String, aliases: List<String>) {
        val cleaned = aliases
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
        context.jarvisDataStore.edit { prefs ->
            val map = parseAliasesJson(prefs[Keys.VOICE_ALIASES_JSON]).toMutableMap()
            if (cleaned.isEmpty()) {
                map.remove(packageName)
            } else {
                map[packageName] = cleaned
            }
            prefs[Keys.VOICE_ALIASES_JSON] = encodeAliasesJson(map)
        }
    }

    suspend fun loadInstalledLaunchableApps(
        aliasesByPackage: Map<String, List<String>>,
    ): List<InstalledAppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolved = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        val seen = HashSet<String>()
        val result = ArrayList<InstalledAppInfo>(resolved.size)
        for (info in resolved) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == context.packageName || !seen.add(pkg)) continue
            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
            if (label.isEmpty()) continue
            result += InstalledAppInfo(
                packageName = pkg,
                label = label,
                customAliases = aliasesByPackage[pkg].orEmpty(),
            )
        }
        result.sortedBy { it.label.lowercase() }
    }

    companion object {
        fun parseAliasesJson(raw: String?): Map<String, List<String>> {
            if (raw.isNullOrBlank()) return emptyMap()
            return runCatching {
                val root = JSONObject(raw)
                val out = LinkedHashMap<String, List<String>>()
                val keys = root.keys()
                while (keys.hasNext()) {
                    val pkg = keys.next()
                    val arr = root.optJSONArray(pkg) ?: continue
                    val list = ArrayList<String>(arr.length())
                    for (i in 0 until arr.length()) {
                        val value = arr.optString(i).trim()
                        if (value.isNotEmpty()) list += value
                    }
                    if (list.isNotEmpty()) out[pkg] = list
                }
                out
            }.getOrDefault(emptyMap())
        }

        fun encodeAliasesJson(map: Map<String, List<String>>): String {
            val root = JSONObject()
            for ((pkg, aliases) in map) {
                val arr = JSONArray()
                aliases.forEach { arr.put(it) }
                root.put(pkg, arr)
            }
            return root.toString()
        }
    }
}
