package com.example.data

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import com.example.model.CaptionEntry
import com.example.model.CaptionSourceType
import com.example.model.CaptureSourceMode
import com.example.model.LiveSessionState
import com.example.model.SupportedLanguages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

object TranslationSessionManager {
    private const val TAG = "SessionManager"
    private const val MAX_HISTORY_ITEMS = 60

    private val idGenerator = AtomicLong(1L)

    private val _state = MutableStateFlow(LiveSessionState())
    val state: StateFlow<LiveSessionState> = _state.asStateFlow()

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady = false

    fun setRunning(running: Boolean, mode: CaptureSourceMode, status: String) {
        _state.update {
            it.copy(
                isRunning = running,
                isPaused = false,
                activeMode = mode,
                statusText = status,
                errorMessage = if (running) null else it.errorMessage,
                audioLevel = if (running) it.audioLevel else 0f
            )
        }
    }

    fun setPaused(paused: Boolean) {
        _state.update {
            it.copy(
                isPaused = paused,
                statusText = if (paused) "متوقف مؤقتاً" else "الترجمة المباشرة نشطة"
            )
        }
    }

    fun setAudioProcessing(processing: Boolean) {
        _state.update { it.copy(isProcessingAudio = processing) }
    }

    fun setScreenProcessing(processing: Boolean) {
        _state.update { it.copy(isProcessingScreen = processing) }
    }

    fun updateAudioLevel(level: Float) {
        _state.update { it.copy(audioLevel = level.coerceIn(0f, 1f)) }
    }

    fun updateStatus(status: String) {
        _state.update { it.copy(statusText = status) }
    }

    fun reportError(message: String) {
        _state.update {
            it.copy(
                errorMessage = message,
                statusText = "تنبيه: تعذرت الترجمة"
            )
        }
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    fun publishCaption(
        sourceType: CaptionSourceType,
        detectedLanguage: String,
        originalText: String,
        translatedText: String
    ) {
        if (translatedText.isBlank()) return
        val normalizedTranslated = translatedText.trim()
        val entry = CaptionEntry(
            id = idGenerator.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            sourceType = sourceType,
            detectedLanguage = detectedLanguage.ifBlank { "تلقائي" },
            originalText = originalText.trim(),
            translatedText = normalizedTranslated
        )
        _state.update { current ->
            // Avoid duplicating identical consecutive screen-text captures
            val latest = current.currentCaption
            if (latest != null &&
                latest.sourceType == sourceType &&
                latest.translatedText == normalizedTranslated
            ) {
                current.copy(errorMessage = null)
            } else {
                val updatedHistory = (listOf(entry) + current.history).take(MAX_HISTORY_ITEMS)
                current.copy(
                    currentCaption = entry,
                    history = updatedHistory,
                    errorMessage = null,
                    statusText = "مترجم فوري • ${entry.detectedLanguage}"
                )
            }
        }
    }

    fun clearHistory() {
        _state.update { it.copy(history = emptyList(), currentCaption = null) }
    }

    fun speakText(context: Context, text: String, languageCode: String) {
        if (text.isBlank()) return
        val appContext = context.applicationContext
        val targetLocale = if (languageCode == "auto") {
            Locale.forLanguageTag("ar")
        } else {
            SupportedLanguages.findByCode(languageCode).locale
        }

        if (tts == null) {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    tts?.language = targetLocale
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "tarjim_${System.currentTimeMillis()}")
                } else {
                    Log.w(TAG, "TextToSpeech init failed with status $status")
                }
            }
        } else if (ttsReady) {
            tts?.language = targetLocale
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "tarjim_${System.currentTimeMillis()}")
        }
    }

    fun shutdownTts() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        ttsReady = false
    }
}
