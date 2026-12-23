package com.example.model

import java.util.Locale

data class LanguageOption(
    val code: String,
    val arabicName: String,
    val nativeName: String,
    val englishName: String
) {
    val locale: Locale
        get() = if (code == "auto") Locale.getDefault() else Locale.forLanguageTag(code)
}

object SupportedLanguages {
    val AutoDetect = LanguageOption(
        code = "auto",
        arabicName = "كشف تلقائي ذكي",
        nativeName = "Auto-Detect",
        englishName = "Auto-detect"
    )

    val Arabic = LanguageOption(
        code = "ar",
        arabicName = "العربية",
        nativeName = "العربية",
        englishName = "Arabic"
    )

    val AllTargets: List<LanguageOption> = listOf(
        Arabic,
        LanguageOption("en", "الإنجليزية", "English", "English"),
        LanguageOption("fr", "الفرنسية", "Français", "French"),
        LanguageOption("es", "الإسبانية", "Español", "Spanish"),
        LanguageOption("de", "الألمانية", "Deutsch", "German"),
        LanguageOption("tr", "التركية", "Türkçe", "Turkish"),
        LanguageOption("it", "الإيطالية", "Italiano", "Italian"),
        LanguageOption("pt", "البرتغالية", "Português", "Portuguese"),
        LanguageOption("ru", "الروسية", "Русский", "Russian"),
        LanguageOption("zh", "الصينية", "中文", "Chinese"),
        LanguageOption("ja", "اليابانية", "日本語", "Japanese"),
        LanguageOption("ko", "الكورية", "한국어", "Korean"),
        LanguageOption("hi", "الهندية", "हिन्दी", "Hindi"),
        LanguageOption("ur", "الأردية", "اردو", "Urdu"),
        LanguageOption("fa", "الفارسية", "فارسی", "Persian"),
        LanguageOption("id", "الإندونيسية", "Bahasa Indonesia", "Indonesian"),
        LanguageOption("ms", "الملايوية", "Bahasa Melayu", "Malay"),
        LanguageOption("nl", "الهولندية", "Nederlands", "Dutch"),
        LanguageOption("pl", "البولندية", "Polski", "Polish"),
        LanguageOption("sv", "السويدية", "Svenska", "Swedish"),
        LanguageOption("uk", "الأوكرانية", "Українська", "Ukrainian"),
        LanguageOption("el", "اليونانية", "Ελληνικά", "Greek"),
        LanguageOption("th", "التايلاندية", "ไทย", "Thai"),
        LanguageOption("vi", "الفيتنامية", "Tiếng Việt", "Vietnamese"),
        LanguageOption("bn", "البنغالية", "বাংলা", "Bengali"),
        LanguageOption("ta", "التاميلية", "தமிழ்", "Tamil"),
        LanguageOption("sw", "السواحلية", "Kiswahili", "Swahili"),
        LanguageOption("ku", "الكردية", "Kurdî", "Kurdish"),
        LanguageOption("ro", "الرومانية", "Română", "Romanian"),
        LanguageOption("cs", "التشيكية", "Čeština", "Czech"),
        LanguageOption("he", "العبرية", "עברית", "Hebrew"),
        LanguageOption("fil", "الفلبينية", "Filipino", "Filipino"),
        LanguageOption("da", "الدنماركية", "Dansk", "Danish"),
        LanguageOption("no", "النرويجية", "Norsk", "Norwegian"),
        LanguageOption("fi", "الفنلندية", "Suomi", "Finnish"),
        LanguageOption("hu", "المجرية", "Magyar", "Hungarian")
    )

    val AllSources: List<LanguageOption> = listOf(AutoDetect) + AllTargets

    fun findByCode(code: String): LanguageOption {
        return AllSources.firstOrNull { it.code.equals(code, ignoreCase = true) }
            ?: LanguageOption(
                code = code,
                arabicName = code,
                nativeName = code,
                englishName = code
            )
    }
}

enum class CaptureSourceMode(
    val arabicTitle: String,
    val arabicSubtitle: String
) {
    INTERNAL_AUDIO_AND_SCREEN(
        arabicTitle = "صوت التطبيقات + الشاشة",
        arabicSubtitle = "ممتاز للريلز والفيديوهات: يترجم الصوت والنص الظاهر معاً"
    ),
    INTERNAL_AUDIO_ONLY(
        arabicTitle = "صوت الهاتف الداخلي فقط",
        arabicSubtitle = "يلتقط صوت فيسبوك ويوتيوب وتيك توك مباشرة بدقة"
    ),
    SCREEN_TEXT_ONLY(
        arabicTitle = "النصوص الظاهرة على الشاشة",
        arabicSubtitle = "يترجم الترجمة المدمجة والتعليقات الظاهرة على الشاشة"
    ),
    MICROPHONE(
        arabicTitle = "الميكروفون المباشر",
        arabicSubtitle = "للمحادثات الحية أو الأصوات الخارجية القريبة"
    )
}

enum class SpeedMode(
    val arabicTitle: String,
    val arabicSubtitle: String
) {
    FAST(
        arabicTitle = "السرعة الفائقة (مباشر)",
        arabicSubtitle = "أقل تأخير ممكن لمتابعة الريلز والمقاطع السريعة"
    ),
    ACCURATE(
        arabicTitle = "الدقة العالية (متقدم)",
        arabicSubtitle = "فهم أعمق للسياق واللهجات مع ترجمة احترافية"
    )
}

enum class CaptionSourceType(val arabicLabel: String) {
    INTERNAL_AUDIO("صوت التطبيق"),
    MICROPHONE("الميكروفون"),
    SCREEN_TEXT("نص الشاشة")
}

data class CaptionEntry(
    val id: Long,
    val timestampMs: Long,
    val sourceType: CaptionSourceType,
    val detectedLanguage: String,
    val originalText: String,
    val translatedText: String
)

data class OverlayPreferences(
    val sourceLangCode: String = "auto",
    val targetLangCode: String = "ar",
    val captureMode: CaptureSourceMode = CaptureSourceMode.INTERNAL_AUDIO_AND_SCREEN,
    val speedMode: SpeedMode = SpeedMode.FAST,
    val subtitleFontSizeSp: Float = 18f,
    val overlayOpacity: Float = 0.88f,
    val showOriginalText: Boolean = true,
    val autoTranslateScreenText: Boolean = true,
    val isOverlayExpanded: Boolean = true
)

data class LiveSessionState(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val isProcessingAudio: Boolean = false,
    val isProcessingScreen: Boolean = false,
    val audioLevel: Float = 0f,
    val activeMode: CaptureSourceMode = CaptureSourceMode.INTERNAL_AUDIO_AND_SCREEN,
    val currentCaption: CaptionEntry? = null,
    val statusText: String = "جاهز للبدء",
    val errorMessage: String? = null,
    val history: List<CaptionEntry> = emptyList()
)
