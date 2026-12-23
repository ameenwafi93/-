package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.CaptureSourceMode
import com.example.model.OverlayPreferences
import com.example.model.SpeedMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.tarjimDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "tarjim_preferences"
)

class PreferencesRepository(private val context: Context) {

    private object Keys {
        val SOURCE_LANG = stringPreferencesKey("source_lang_code")
        val TARGET_LANG = stringPreferencesKey("target_lang_code")
        val CAPTURE_MODE = stringPreferencesKey("capture_mode")
        val SPEED_MODE = stringPreferencesKey("speed_mode")
        val FONT_SIZE_SP = floatPreferencesKey("subtitle_font_size_sp")
        val OVERLAY_OPACITY = floatPreferencesKey("overlay_opacity")
        val SHOW_ORIGINAL = booleanPreferencesKey("show_original_text")
        val AUTO_SCREEN_TEXT = booleanPreferencesKey("auto_translate_screen_text")
        val OVERLAY_EXPANDED = booleanPreferencesKey("is_overlay_expanded")
    }

    val preferencesFlow: Flow<OverlayPreferences> = context.tarjimDataStore.data.map { prefs ->
        OverlayPreferences(
            sourceLangCode = prefs[Keys.SOURCE_LANG] ?: "auto",
            targetLangCode = prefs[Keys.TARGET_LANG] ?: "ar",
            captureMode = prefs[Keys.CAPTURE_MODE]?.let { name ->
                runCatching { CaptureSourceMode.valueOf(name) }.getOrNull()
            } ?: CaptureSourceMode.INTERNAL_AUDIO_AND_SCREEN,
            speedMode = prefs[Keys.SPEED_MODE]?.let { name ->
                runCatching { SpeedMode.valueOf(name) }.getOrNull()
            } ?: SpeedMode.FAST,
            subtitleFontSizeSp = (prefs[Keys.FONT_SIZE_SP] ?: 18f).coerceIn(13f, 28f),
            overlayOpacity = (prefs[Keys.OVERLAY_OPACITY] ?: 0.88f).coerceIn(0.45f, 0.98f),
            showOriginalText = prefs[Keys.SHOW_ORIGINAL] ?: true,
            autoTranslateScreenText = prefs[Keys.AUTO_SCREEN_TEXT] ?: true,
            isOverlayExpanded = prefs[Keys.OVERLAY_EXPANDED] ?: true
        )
    }

    suspend fun updateSourceLang(code: String) {
        context.tarjimDataStore.edit { it[Keys.SOURCE_LANG] = code }
    }

    suspend fun updateTargetLang(code: String) {
        context.tarjimDataStore.edit { it[Keys.TARGET_LANG] = code }
    }

    suspend fun swapLanguages() {
        context.tarjimDataStore.edit { prefs ->
            val currentSource = prefs[Keys.SOURCE_LANG] ?: "auto"
            val currentTarget = prefs[Keys.TARGET_LANG] ?: "ar"
            if (currentSource == "auto") {
                prefs[Keys.SOURCE_LANG] = currentTarget
                prefs[Keys.TARGET_LANG] = if (currentTarget == "ar") "en" else "ar"
            } else {
                prefs[Keys.SOURCE_LANG] = currentTarget
                prefs[Keys.TARGET_LANG] = currentSource
            }
        }
    }

    suspend fun updateCaptureMode(mode: CaptureSourceMode) {
        context.tarjimDataStore.edit { it[Keys.CAPTURE_MODE] = mode.name }
    }

    suspend fun updateSpeedMode(mode: SpeedMode) {
        context.tarjimDataStore.edit { it[Keys.SPEED_MODE] = mode.name }
    }

    suspend fun updateFontSize(sizeSp: Float) {
        context.tarjimDataStore.edit { it[Keys.FONT_SIZE_SP] = sizeSp.coerceIn(13f, 28f) }
    }

    suspend fun updateOverlayOpacity(opacity: Float) {
        context.tarjimDataStore.edit { it[Keys.OVERLAY_OPACITY] = opacity.coerceIn(0.45f, 0.98f) }
    }

    suspend fun updateShowOriginalText(show: Boolean) {
        context.tarjimDataStore.edit { it[Keys.SHOW_ORIGINAL] = show }
    }

    suspend fun updateAutoTranslateScreenText(auto: Boolean) {
        context.tarjimDataStore.edit { it[Keys.AUTO_SCREEN_TEXT] = auto }
    }

    suspend fun updateOverlayExpanded(expanded: Boolean) {
        context.tarjimDataStore.edit { it[Keys.OVERLAY_EXPANDED] = expanded }
    }
}
