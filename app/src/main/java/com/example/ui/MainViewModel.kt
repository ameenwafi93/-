package com.example.ui

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.GeminiTranslator
import com.example.data.PreferencesRepository
import com.example.data.TranslationSessionManager
import com.example.model.CaptureSourceMode
import com.example.model.LiveSessionState
import com.example.model.OverlayPreferences
import com.example.model.SpeedMode
import com.example.service.LiveTranslationService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "MainViewModel"

data class PermissionStatus(
    val hasOverlayPermission: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val hasNotificationPermission: Boolean = true
)

sealed interface QuickTranslateUiState {
    data object Idle : QuickTranslateUiState
    data object Loading : QuickTranslateUiState
    data class Streaming(val translatedText: String) : QuickTranslateUiState
    data class Success(
        val originalText: String,
        val translatedText: String,
        val detectedLanguage: String = ""
    ) : QuickTranslateUiState
    data class Error(val message: String) : QuickTranslateUiState
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val preferencesRepository = PreferencesRepository(application)

    val preferences: StateFlow<OverlayPreferences> = preferencesRepository.preferencesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = OverlayPreferences()
        )

    val liveState: StateFlow<LiveSessionState> = TranslationSessionManager.state

    private val _permissionStatus = MutableStateFlow(PermissionStatus())
    val permissionStatus: StateFlow<PermissionStatus> = _permissionStatus.asStateFlow()

    private val _quickInputText = MutableStateFlow("")
    val quickInputText: StateFlow<String> = _quickInputText.asStateFlow()

    private val _quickState = MutableStateFlow<QuickTranslateUiState>(QuickTranslateUiState.Idle)
    val quickState: StateFlow<QuickTranslateUiState> = _quickState.asStateFlow()

    private var activeQuickJob: Job? = null

    init {
        refreshPermissions()
    }

    fun refreshPermissions() {
        val ctx = getApplication<Application>()
        val overlay = Settings.canDrawOverlays(ctx)
        val audio = ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        _permissionStatus.update {
            PermissionStatus(
                hasOverlayPermission = overlay,
                hasAudioPermission = audio,
                hasNotificationPermission = notif
            )
        }
    }

    fun setSourceLanguage(code: String) {
        viewModelScope.launch { preferencesRepository.updateSourceLang(code) }
    }

    fun setTargetLanguage(code: String) {
        viewModelScope.launch { preferencesRepository.updateTargetLang(code) }
    }

    fun swapLanguages() {
        viewModelScope.launch { preferencesRepository.swapLanguages() }
    }

    fun setCaptureMode(mode: CaptureSourceMode) {
        viewModelScope.launch { preferencesRepository.updateCaptureMode(mode) }
    }

    fun setSpeedMode(mode: SpeedMode) {
        viewModelScope.launch { preferencesRepository.updateSpeedMode(mode) }
    }

    fun setFontSize(sizeSp: Float) {
        viewModelScope.launch { preferencesRepository.updateFontSize(sizeSp) }
    }

    fun setOverlayOpacity(opacity: Float) {
        viewModelScope.launch { preferencesRepository.updateOverlayOpacity(opacity) }
    }

    fun setShowOriginalText(show: Boolean) {
        viewModelScope.launch { preferencesRepository.updateShowOriginalText(show) }
    }

    fun setAutoTranslateScreenText(auto: Boolean) {
        viewModelScope.launch { preferencesRepository.updateAutoTranslateScreenText(auto) }
    }

    fun startMicrophoneLiveService() {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, LiveTranslationService::class.java).apply {
            action = LiveTranslationService.ACTION_START
            putExtra(LiveTranslationService.EXTRA_CAPTURE_MODE, CaptureSourceMode.MICROPHONE.name)
        }
        ContextCompat.startForegroundService(ctx, intent)
    }

    fun startProjectionLiveService(
        mode: CaptureSourceMode,
        resultCode: Int,
        projectionData: Intent
    ) {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, LiveTranslationService::class.java).apply {
            action = LiveTranslationService.ACTION_START
            putExtra(LiveTranslationService.EXTRA_CAPTURE_MODE, mode.name)
            putExtra(LiveTranslationService.EXTRA_PROJECTION_RESULT_CODE, resultCode)
            putExtra(LiveTranslationService.EXTRA_PROJECTION_DATA, projectionData)
        }
        ContextCompat.startForegroundService(ctx, intent)
    }

    fun stopLiveService() {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, LiveTranslationService::class.java).apply {
            action = LiveTranslationService.ACTION_STOP
        }
        ctx.startService(intent)
    }

    fun triggerScreenTranslateNow() {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, LiveTranslationService::class.java).apply {
            action = LiveTranslationService.ACTION_CAPTURE_SCREEN
        }
        ctx.startService(intent)
    }

    fun clearLiveHistory() {
        TranslationSessionManager.clearHistory()
    }

    fun clearLiveError() {
        TranslationSessionManager.clearError()
    }

    fun speak(text: String, languageCode: String) {
        TranslationSessionManager.speakText(getApplication(), text, languageCode)
    }

    fun onQuickInputChanged(value: String) {
        _quickInputText.value = value
    }

    fun clearQuickTranslate() {
        activeQuickJob?.cancel()
        _quickInputText.value = ""
        _quickState.value = QuickTranslateUiState.Idle
    }

    fun translateQuickText() {
        val input = _quickInputText.value.trim()
        if (input.isEmpty()) return

        activeQuickJob?.cancel()
        activeQuickJob = viewModelScope.launch {
            _quickState.value = QuickTranslateUiState.Loading
            val prefs = preferences.value
            try {
                var finalOutput = ""
                GeminiTranslator.streamTextTranslation(
                    textToTranslate = input,
                    sourceLangCode = prefs.sourceLangCode,
                    targetLangCode = prefs.targetLangCode,
                    speedMode = prefs.speedMode
                ).collect { partial ->
                    if (partial.isNotEmpty()) {
                        finalOutput = partial
                        _quickState.value = QuickTranslateUiState.Streaming(partial)
                    }
                }
                if (finalOutput.isNotBlank()) {
                    _quickState.value = QuickTranslateUiState.Success(
                        originalText = input,
                        translatedText = finalOutput.trim()
                    )
                } else {
                    _quickState.value = QuickTranslateUiState.Error("لم يرجع المحرك أي نص مترجم.")
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Quick text translation timed out", e)
                _quickState.value = QuickTranslateUiState.Error("انتهت مهلة الاتصال. يرجى المحاولة مرة أخرى.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Quick text translation failed", e)
                _quickState.value = QuickTranslateUiState.Error(
                    e.localizedMessage ?: "تعذرت الترجمة حالياً. تحقق من الاتصال."
                )
            }
        }
    }

    fun translatePickedImage(uri: Uri) {
        activeQuickJob?.cancel()
        activeQuickJob = viewModelScope.launch {
            _quickState.value = QuickTranslateUiState.Loading
            val prefs = preferences.value
            try {
                val bitmap = withContext(Dispatchers.IO) { decodeScaledBitmap(uri) }
                if (bitmap == null) {
                    _quickState.value = QuickTranslateUiState.Error("تعذر قراءة الصورة المختارة.")
                    return@launch
                }
                val result = try {
                    GeminiTranslator.translateImage(
                        bitmap = bitmap,
                        sourceLangCode = prefs.sourceLangCode,
                        targetLangCode = prefs.targetLangCode
                    )
                } finally {
                    if (!bitmap.isRecycled) bitmap.recycle()
                }

                if (result.hasContent) {
                    if (result.originalText.isNotBlank()) {
                        _quickInputText.value = result.originalText
                    }
                    _quickState.value = QuickTranslateUiState.Success(
                        originalText = result.originalText,
                        translatedText = result.translatedText,
                        detectedLanguage = result.detectedLanguage
                    )
                } else {
                    _quickState.value = QuickTranslateUiState.Error("لم يتم العثور على نص واضح داخل الصورة.")
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Image translation timed out", e)
                _quickState.value = QuickTranslateUiState.Error("انتهت مهلة قراءة الصورة. حاول مرة أخرى.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Image translation failed", e)
                _quickState.value = QuickTranslateUiState.Error(
                    e.localizedMessage ?: "تعذرت ترجمة الصورة."
                )
            }
        }
    }

    private fun decodeScaledBitmap(uri: Uri): Bitmap? {
        val resolver = getApplication<Application>().contentResolver
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(resolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val maxDim = maxOf(info.size.width, info.size.height)
                if (maxDim > 1280) {
                    val scale = 1280f / maxDim
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1)
                    )
                }
                decoder.isMutableRequired = false
            }
        } else {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        } ?: return null

        val maxDim = maxOf(raw.width, raw.height)
        if (maxDim <= 1280) return raw
        val scale = 1280f / maxDim
        val scaled = Bitmap.createScaledBitmap(
            raw,
            (raw.width * scale).toInt().coerceAtLeast(1),
            (raw.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (scaled != raw) raw.recycle()
        return scaled
    }

    override fun onCleared() {
        super.onCleared()
    }
}
