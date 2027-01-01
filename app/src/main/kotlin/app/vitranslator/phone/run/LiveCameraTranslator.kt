package app.vitranslator.phone.run

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Network translation for camera OCR blocks; calls are made only from the camera worker pool. */
object LiveCameraTranslator {
    fun translate(text: String, targetLanguage: String, deeplKey: String): String {
        val deeplFailure = if (deeplKey.isNotBlank()) {
            try {
                return translateWithDeepL(text, targetLanguage, deeplKey)
            } catch (e: Exception) {
                e
            }
        } else null

        return try {
            translateWithGoogle(text, targetLanguage)
        } catch (e: Exception) {
            deeplFailure?.let(e::addSuppressed)
            throw e
        }
    }

    private fun translateWithDeepL(text: String, targetLanguage: String, key: String): String {
        val host = if (key.endsWith(":fx")) "api-free.deepl.com" else "api.deepl.com"
        val connection = URL("https://$host/v2/translate").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = REQUEST_TIMEOUT_MS
            connection.readTimeout = REQUEST_TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "DeepL-Auth-Key $key")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.outputStream.bufferedWriter(StandardCharsets.UTF_8).use {
                it.write(JSONObject()
                    .put("text", JSONArray().put(text))
                    .put("source_lang", "EN")
                    .put("target_lang", targetLanguage.uppercase())
                    .toString())
            }
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("DeepL returned HTTP $status")
            val response = connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            return JSONObject(response).optJSONArray("translations")
                ?.optJSONObject(0)?.optString("text")
                ?.takeIf(String::isNotBlank)
                ?: throw IOException("DeepL returned no translated text")
        } finally {
            connection.disconnect()
        }
    }

    private fun translateWithGoogle(text: String, targetLanguage: String): String {
        val target = when (targetLanguage) {
            "zh-Hans" -> "zh-CN"
            "zh-Hant" -> "zh-TW"
            "es-ES", "es-MX" -> "es"
            "pt-BR" -> "pt"
            "fil" -> "tl"
            else -> targetLanguage.substringBefore('-')
        }
        val query = URLEncoder.encode(text, StandardCharsets.UTF_8.name())
        val encodedTarget = URLEncoder.encode(target, StandardCharsets.UTF_8.name())
        val connection = URL(
            "https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=$encodedTarget&dt=t&q=$query",
        ).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = REQUEST_TIMEOUT_MS
            connection.readTimeout = REQUEST_TIMEOUT_MS
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("Google Translate returned HTTP $status")
            val response = connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val segments = JSONArray(response).optJSONArray(0)
                ?: throw IOException("Google Translate returned an invalid response")
            return buildString {
                for (i in 0 until segments.length()) {
                    segments.optJSONArray(i)?.optString(0)?.let(::append)
                }
            }.trim().ifEmpty { throw IOException("Google Translate returned no translated text") }
        } finally {
            connection.disconnect()
        }
    }

    private const val REQUEST_TIMEOUT_MS = 5_000
}
