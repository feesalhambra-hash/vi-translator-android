package app.vitranslator.phone.run

import android.content.Context
import app.vitranslator.core.DeviceTranslation
import app.vitranslator.core.DeviceTranslator
import app.vitranslator.phone.Prefs
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The free local translator: Google's on-device translation (ML Kit), English to the player's
 * language, offline once that language's model (about 30 MB) is on the phone. The core's "local"
 * translation service calls it ([device]) for the lines the reviewed memory doesn't know. The model
 * downloads automatically on first use, or from the Translator screen ([startDownload]); an optional
 * DeepL API key is tried first, then Google's free HTTP translation keeps first-use lines available.
 */
object MlTranslate {
    enum class State { UNSUPPORTED, MISSING, DOWNLOADING, READY, FAILED }

    @Volatile
    private var prefs: Prefs? = null
    private var translator: Translator? = null
    private var lang: String? = null
    private val ready = ConcurrentHashMap.newKeySet<String>()
    private val downloading = ConcurrentHashMap.newKeySet<String>()
    private val failed = ConcurrentHashMap<String, String>()
    private val downloads = ConcurrentHashMap<String, CompletableFuture<Unit>>()
    private val translationCache = object : LinkedHashMap<String, String>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 1024
    }
    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "mlkit-translate-download").apply { isDaemon = true } }

    fun configure(context: Context) {
        prefs = Prefs(context.applicationContext)
    }

    /** ML Kit's code for one of the app's languages, or null when it has no model for it. */
    fun mlCode(code: String): String? {
        val base = when (code) {
            "zh-Hans" -> "zh"
            "zh-Hant" -> return null // (ML Kit's Chinese is Simplified only)
            "fil" -> "tl"
            "es-ES", "es-MX" -> "es"
            "pt-BR" -> "pt"
            else -> code
        }
        return TranslateLanguage.fromLanguageTag(base)
    }

    /** Where [code]'s model is (asks ML Kit once, then remembers). */
    fun state(code: String): State {
        val c = mlCode(code) ?: return State.UNSUPPORTED
        if (c in ready) return State.READY
        if (c in downloading) return State.DOWNLOADING
        if (failed.containsKey(c)) return State.FAILED
        return if (downloaded(c)) State.READY else State.MISSING
    }

    /** why [code]'s download failed, if it did */
    fun failure(code: String): String? = mlCode(code)?.let { failed[it] }

    private fun downloaded(c: String): Boolean {
        val yes = try {
            Tasks.await(RemoteModelManager.getInstance().isModelDownloaded(TranslateRemoteModel.Builder(c).build()), 10, TimeUnit.SECONDS)
        } catch (e: Exception) {
            false
        }
        if (yes) ready += c
        return yes
    }

    private fun translatorFor(c: String): Translator = synchronized(this) {
        translator?.let { if (lang == c) return it }
        translator?.close()
        val t = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.ENGLISH).setTargetLanguage(c).build())
        translator = t
        lang = c
        t
    }

    /** Downloads [code]'s model in the background, if it isn't there or on its way (any network); [done] after, on that thread. */
    fun startDownload(code: String, done: (() -> Unit)? = null) {
        val c = mlCode(code) ?: return
        if (c in ready) {
            done?.invoke()
            return
        }
        val completion = CompletableFuture<Unit>()
        val existing = downloads.putIfAbsent(c, completion)
        val download = existing ?: completion
        done?.let { callback -> download.whenComplete { _, _ -> callback() } }
        if (existing != null) return
        downloading += c
        failed.remove(c)
        try {
            pool.execute {
                try {
                    Tasks.await(translatorFor(c).downloadModelIfNeeded(DownloadConditions.Builder().build()), 15, TimeUnit.MINUTES)
                    ready += c
                    download.complete(Unit)
                } catch (e: Exception) {
                    val cause = e.cause ?: e
                    failed[c] = cause.message ?: cause.javaClass.simpleName
                    download.completeExceptionally(cause)
                } finally {
                    downloading.remove(c)
                    downloads.remove(c, download)
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            downloading.remove(c)
            failed[c] = e.message ?: e.javaClass.simpleName
            downloads.remove(c, download)
            download.completeExceptionally(e)
        }
    }

    /** Blocking (debug builds' benchmark): [code]'s model downloaded now. */
    fun download(code: String, timeoutSec: Long = 600) {
        val c = mlCode(code) ?: throw IllegalArgumentException("no on-device model for $code")
        Tasks.await(translatorFor(c).downloadModelIfNeeded(DownloadConditions.Builder().build()), timeoutSec, TimeUnit.SECONDS)
        ready += c
    }

    /** [text] in [code]'s language (its model must be downloaded). Blocking. */
    fun translate(code: String, text: String): String {
        val c = mlCode(code) ?: throw IllegalArgumentException("no on-device model for $code")
        return Tasks.await(translatorFor(c).translate(text), 30, TimeUnit.SECONDS)
    }

    private fun cachedTranslation(c: String, text: String): String? =
        synchronized(translationCache) { translationCache["$c\u0000$text"] }

    private fun rememberTranslation(c: String, text: String, translated: String): String {
        synchronized(translationCache) { translationCache["$c\u0000$text"] = translated }
        return translated
    }

    private fun onlineCode(code: String): String = when (code) {
        "zh-Hans" -> "zh-CN"
        "zh-Hant" -> "zh-TW"
        "es-ES", "es-MX" -> "es"
        "pt-BR" -> "pt"
        "fil" -> "tl"
        else -> code.substringBefore('-')
    }

    /** Google's public web translation endpoint keeps first-use translation available while ML Kit downloads. */
    private fun translateOnline(code: String, text: String): String {
        val query = URLEncoder.encode(text, StandardCharsets.UTF_8.name())
        val target = URLEncoder.encode(onlineCode(code), StandardCharsets.UTF_8.name())
        val connection = URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=$target&dt=t&q=$query")
            .openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = ONLINE_TIMEOUT_MS
            connection.readTimeout = ONLINE_TIMEOUT_MS
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("Google Translate returned HTTP $status")
            val response = connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val segments = JSONArray(response).optJSONArray(0)
                ?: throw IOException("Google Translate returned an invalid response")
            val translated = buildString {
                for (i in 0 until segments.length()) {
                    segments.optJSONArray(i)?.optString(0)?.let(::append)
                }
            }.trim()
            if (translated.isEmpty()) throw IOException("Google Translate returned no translated text")
            return translated
        } finally {
            connection.disconnect()
        }
    }

    /** DeepL's free and paid REST hosts are selected by the key suffix. */
    private fun translateDeepL(key: String, text: String): String {
        val connection = URL(deepLEndpoint(key)).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = ONLINE_TIMEOUT_MS
            connection.readTimeout = ONLINE_TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "DeepL-Auth-Key $key")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.outputStream.use { it.write(deepLRequest(text).toByteArray(StandardCharsets.UTF_8)) }
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("DeepL returned HTTP $status")
            val response = connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val translated = deepLTranslation(response)
            if (translated.isEmpty()) throw IOException("DeepL returned no translated text")
            return translated
        } finally {
            connection.disconnect()
        }
    }

    internal fun deepLEndpoint(key: String): String =
        "https://${if (key.endsWith(":fx")) "api-free.deepl.com" else "api.deepl.com"}/v2/translate"

    internal fun deepLRequest(text: String): String = JSONObject()
        .put("text", JSONArray().put(text))
        .put("source_lang", "EN")
        .put("target_lang", "AR")
        .toString()

    internal fun deepLTranslation(response: String): String =
        JSONObject(response).optJSONArray("translations")?.optJSONObject(0)?.optString("text").orEmpty().trim()

    private fun deepLCacheCode(code: String, key: String): String {
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "$code\u0000deepl:$hash"
    }

    private fun translateForDevice(code: String, text: String): String {
        val c = mlCode(code)
        val cacheCode = c ?: onlineCode(code)
        val deepLKey = prefs?.deepLApiKey.orEmpty()
        if (deepLKey.isNotEmpty()) {
            val deepLCode = deepLCacheCode(cacheCode, deepLKey)
            cachedTranslation(deepLCode, text)?.let { return it }
            try {
                return rememberTranslation(deepLCode, text, translateDeepL(deepLKey, text))
            } catch (e: Exception) {
                android.util.Log.w("MlTranslate", "DeepL translation failed; trying Google and ML Kit", e)
            }
        }
        cachedTranslation(cacheCode, text)?.let { return it }

        var localFailure: Exception? = null
        if (c != null && c in ready) {
            try {
                return rememberTranslation(cacheCode, text, translate(code, text))
            } catch (e: Exception) {
                localFailure = e
                ready.remove(c)
                android.util.Log.w("MlTranslate", "on-device translation failed for $code; trying online", e)
            }
        }
        // Never hold the live OCR callback waiting for a model download. If a previously installed
        // model is not known to this process yet, the download task resolves it in the background.
        if (c != null) startDownload(code)
        try {
            return rememberTranslation(cacheCode, text, translateOnline(code, text))
        } catch (onlineFailure: Exception) {
            if (c != null && downloaded(c)) {
                try {
                    return rememberTranslation(cacheCode, text, translate(code, text))
                } catch (localRetry: Exception) {
                    onlineFailure.addSuppressed(localRetry)
                }
            }
            localFailure?.let(onlineFailure::addSuppressed)
            throw onlineFailure
        }
    }

    /**
     * The core's "local" service on this phone: a line (or a sentence of it) translated on the device,
     * or why not. A language not downloaded yet starts downloading on first use, while the current
     * line uses the online fallback instead of waiting for the model.
     */
    val device = object : DeviceTranslator {
        override fun translate(text: String, lang: String): DeviceTranslation {
            return try {
                DeviceTranslation(translateForDevice(lang, text), null)
            } catch (e: Exception) {
                val cause = e.cause ?: e
                android.util.Log.e("MlTranslate", "translation failed for $lang", cause)
                DeviceTranslation("", cause.message ?: cause.javaClass.simpleName)
            }
        }
    }

    private const val ONLINE_TIMEOUT_MS = 8_000
}
