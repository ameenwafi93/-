package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.model.SpeedMode
import com.example.model.SupportedLanguages
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "GeminiTranslator"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

data class StructuredTranslationResult(
    val hasContent: Boolean,
    val detectedLanguage: String,
    val originalText: String,
    val translatedText: String
)

object GeminiTranslator {

    private val translationJsonSchema = Schema.obj(
        properties = mapOf(
            "hasContent" to Schema.boolean(
                description = "True if clear speech or readable text was detected; false for silence, pure music, or noise."
            ),
            "detectedLanguage" to Schema.string(
                description = "Short name of the detected source language in Arabic (e.g. الإنجليزية, الفرنسية, العربية, الإسبانية)."
            ),
            "originalText" to Schema.string(
                description = "Accurate verbatim transcription of the spoken audio or visible screen text. Empty string if hasContent is false."
            ),
            "translatedText" to Schema.string(
                description = "Natural, accurate, concise translation into the requested target language. Empty string if hasContent is false."
            )
        )
    )

    private val systemPrompt = content {
        text(
            "You are an ultra-fast, high-accuracy real-time simultaneous interpreter and OCR translator. " +
                "You support Arabic and all world languages. Keep subtitle translations natural, concise, and faithful to tone and idioms."
        )
    }

    private fun structuredConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = translationJsonSchema
        maxOutputTokens = 4096
        temperature = 0.2f
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun plainTextConfig(level: ThinkingLevel) = generationConfig {
        maxOutputTokens = 4096
        temperature = 0.2f
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    // Accurate primary: gemini-4-hydrogen with ThinkingLevel.LOW (never MINIMAL on hydrogen)
    private val accurateJsonModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = structuredConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt
        )
    }

    // Fast model & automatic fallback: gemini-3.5-flash-lite with ThinkingLevel.MINIMAL
    private val fastJsonModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = structuredConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt
        )
    }

    private val accurateTextModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = plainTextConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt
        )
    }

    private val fastTextModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = plainTextConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; failing over", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model transient error; failing over", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    private fun selectJsonModels(speedMode: SpeedMode): Pair<GenerativeModel, GenerativeModel> {
        return when (speedMode) {
            SpeedMode.FAST -> fastJsonModel to accurateJsonModel
            SpeedMode.ACCURATE -> accurateJsonModel to fastJsonModel
        }
    }

    private fun languageInstruction(sourceCode: String, targetCode: String): String {
        val targetLang = SupportedLanguages.findByCode(targetCode)
        val sourceHint = if (sourceCode == "auto") {
            "Auto-detect the source language."
        } else {
            val src = SupportedLanguages.findByCode(sourceCode)
            "Source language is likely ${src.englishName} (${src.nativeName}), though detect accurately if another language is spoken."
        }
        return "$sourceHint Translate into ${targetLang.englishName} (${targetLang.nativeName})."
    }

    suspend fun translateAudioChunk(
        wavBytes: ByteArray,
        sourceLangCode: String,
        targetLangCode: String,
        speedMode: SpeedMode
    ): StructuredTranslationResult {
        val (primary, fallback) = selectJsonModels(speedMode)
        val promptContent = content {
            inlineData(wavBytes, "audio/wav")
            text(
                "${languageInstruction(sourceLangCode, targetLangCode)} " +
                    "Listen carefully to this short live audio clip from a video/reel or speaker. " +
                    "If there is intelligible human speech, transcribe it and translate it accurately. " +
                    "If it is only background music, silence, or noise without clear speech, set hasContent=false."
            )
        }

        val jsonString = runWithFallback(primary, fallback) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(promptContent).collect { chunk ->
                chunk.text?.let { buffer.append(it) }
            }
            buffer.toString()
        }
        return parseStructuredJson(jsonString)
    }

    suspend fun translateScreenBitmap(
        bitmap: Bitmap,
        sourceLangCode: String,
        targetLangCode: String,
        speedMode: SpeedMode
    ): StructuredTranslationResult {
        val (primary, fallback) = selectJsonModels(speedMode)
        val promptContent = content {
            image(bitmap)
            text(
                "${languageInstruction(sourceLangCode, targetLangCode)} " +
                    "Extract the main readable on-screen captions, subtitles, titles, or overlay text shown in this mobile screen frame " +
                    "(ignore small status bar clock/battery icons and ignore any floating Arabic translator widget). " +
                    "Translate the extracted text accurately and concisely. If there is no meaningful text to translate, set hasContent=false."
            )
        }

        val jsonString = runWithFallback(primary, fallback) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(promptContent).collect { chunk ->
                chunk.text?.let { buffer.append(it) }
            }
            buffer.toString()
        }
        return parseStructuredJson(jsonString)
    }

    suspend fun translateImage(
        bitmap: Bitmap,
        sourceLangCode: String,
        targetLangCode: String
    ): StructuredTranslationResult {
        val promptContent = content {
            image(bitmap)
            text(
                "${languageInstruction(sourceLangCode, targetLangCode)} " +
                    "Read all visible text in this image accurately in reading order and provide a clear, natural translation."
            )
        }

        val jsonString = runWithFallback(accurateJsonModel, fastJsonModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(promptContent).collect { chunk ->
                chunk.text?.let { buffer.append(it) }
            }
            buffer.toString()
        }
        return parseStructuredJson(jsonString)
    }

    fun streamTextTranslation(
        textToTranslate: String,
        sourceLangCode: String,
        targetLangCode: String,
        speedMode: SpeedMode
    ): Flow<String> = flow {
        val (primary, fallback) = when (speedMode) {
            SpeedMode.FAST -> fastTextModel to accurateTextModel
            SpeedMode.ACCURATE -> accurateTextModel to fastTextModel
        }
        val targetLang = SupportedLanguages.findByCode(targetLangCode)
        val sourceDesc = if (sourceLangCode == "auto") {
            "auto-detected language"
        } else {
            SupportedLanguages.findByCode(sourceLangCode).englishName
        }

        val prompt = """
            Translate the following text from $sourceDesc into ${targetLang.englishName} (${targetLang.nativeName}).
            Output ONLY the translated text cleanly without extra commentary, quotes, or notes.

            Text:
            $textToTranslate
        """.trimIndent()

        // Stream directly when primary succeeds; on transient failure fail over cleanly.
        try {
            withTimeout(PRIMARY_TIMEOUT_MS) {
                val acc = StringBuilder()
                primary.generateContentStream(prompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        acc.append(delta)
                        emit(acc.toString())
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Text stream primary timed out; failing over", e)
            withTimeout(FALLBACK_TIMEOUT_MS) {
                val acc = StringBuilder()
                fallback.generateContentStream(prompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        acc.append(delta)
                        emit(acc.toString())
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Text stream primary transient error; failing over", e)
            withTimeout(FALLBACK_TIMEOUT_MS) {
                val acc = StringBuilder()
                fallback.generateContentStream(prompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        acc.append(delta)
                        emit(acc.toString())
                    }
                }
            }
        }
    }

    private fun parseStructuredJson(raw: String): StructuredTranslationResult {
        if (raw.isBlank()) {
            return StructuredTranslationResult(false, "", "", "")
        }
        val json = JSONObject(raw)
        val hasContent = json.optBoolean("hasContent", false)
        val detected = json.optString("detectedLanguage", "").trim()
        val original = json.optString("originalText", "").trim()
        val translated = json.optString("translatedText", "").trim()
        return StructuredTranslationResult(
            hasContent = hasContent && translated.isNotBlank(),
            detectedLanguage = detected,
            originalText = original,
            translatedText = translated
        )
    }
}
