package app.vitranslator.phone.ui

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.util.Locale

/**
 * The interface's words, as the desktop app's: each phrase is looked up by its English text in the
 * shared core's dictionaries (uiPhrases: the desktop's, then the phone apps' and this app's own, all
 * kept in vi-translator-client-core); a phrase missing from them stays English. {name} placeholders
 * are filled from [vars]. A build without the core's library speaks English.
 */
object T {
    data class UiLang(val code: String, val name: String, val rtl: Boolean)

    var langs: List<UiLang> = listOf(UiLang("en", "English", false))
        private set

    /** the interface language in use */
    var code = "en"
        private set

    val rtl get() = langs.firstOrNull { it.code == code }?.rtl ?: false

    private var dict: Map<String, String> = emptyMap()

    fun load(@Suppress("UNUSED_PARAMETER") ctx: Context, wanted: String) {
        if (langs.size == 1) langs = readLangs()
        code = langs.firstOrNull { it.code == wanted }?.code ?: "en"
        dict = if (code == "en") emptyMap() else read(code)
    }

    /** The interface language for a phone whose own language is [locale] (the desktop's choice for a new install). */
    fun fromLocale(locale: Locale): String {
        val tag = locale.toLanguageTag()
        val exact = langs.firstOrNull { it.code.equals(tag, true) }
        if (exact != null) return exact.code
        return when (locale.language) {
            "zh" -> if (tag.contains("Hant") || locale.country in listOf("TW", "HK", "MO")) "zh-Hant" else "zh-Hans"
            "es" -> if (locale.country == "ES") "es-ES" else "es-MX"
            "pt" -> "pt-BR"
            "in" -> "id"
            "tl" -> "fil"
            else -> langs.firstOrNull { it.code == locale.language }?.code ?: "en"
        }
    }

    /**
     * The words this app added and the core's dictionaries may not carry yet, in Arabic: the core wins
     * wherever it has the phrase.
     */
    private val own = mapOf(
        "Pill border" to "حد الصندوق",
        "Off: a clean borderless dark pill. Pick a colour to show it." to "مغلق: صندوق داكن بلا حدود. اختر لوناً لإظهاره.",
        "Neon Blue" to "أزرق نيون",
        "Green" to "أخضر",
        "White" to "أبيض",
        "Yellow" to "أصفر",
        "{name} pill border" to "حد الصندوق {name}",
        "Pill fill: dark, clear, or Auto (spoken lines dark, menus clear)." to "تعبئة الصندوق: داكن، بلا صندوق، أو تلقائي (الحوار داكن والقوائم بلا صندوق).",
        "Dark" to "داكن",
        "Clear" to "بلا صندوق",
        "Auto" to "تلقائي",
        "Pill opacity" to "شفافية الصندوق",
        "Story" to "القصة",
        "Where you stopped: the lines of this game, kept on the phone." to "من حيث توقفت: أسطر هذه اللعبة محفوظة في الجوال.",
        "Nothing read yet: start translating and the lines gather here." to "لم يُقرأ شيء بعد: ابدأ الترجمة وستُجمع الأسطر هنا.",
        "Story recap" to "ملخص القصة",
        "Report a translation" to "الإبلاغ عن ترجمة",
        "Which line reads wrong?" to "أي سطر ترجمته خاطئة؟",
        "Share" to "مشاركة",
        "Send with" to "إرسال بواسطة",
        "Clear story" to "مسح القصة",
        "Demo mode" to "وضع العرض التجريبي",
        "Ready-made lines over a game picture: show every button and pill without a console." to "أسطر جاهزة فوق صورة لعبة: اعرض كل زر وكل شكل صندوق بدون بلايستيشن.",
        "Another scene" to "مشهد آخر",
    )

    operator fun invoke(en: String, vararg vars: Pair<String, Any?>): String {
        var s = dict[en] ?: own.takeIf { code == "ar" }?.get(en) ?: en
        for ((k, v) in vars) s = s.replace("{$k}", v.toString())
        return s
    }

    // (Throwable: UnsatisfiedLinkError in a build without the core's library)
    private fun readLangs(): List<UiLang> = try {
        app.vitranslator.core.uiLanguages().map { UiLang(it.code, it.name, it.rtl) }.ifEmpty { langs }
    } catch (e: Throwable) {
        Log.w("T", "no interface languages from the core: $e")
        listOf(UiLang("en", "English", false))
    }

    private fun read(code: String): Map<String, String> = try {
        val o = JSONObject(app.vitranslator.core.uiPhrases(code, "android"))
        o.keys().asSequence().associateWith { o.getString(it) }
    } catch (e: Throwable) {
        emptyMap()
    }
}
