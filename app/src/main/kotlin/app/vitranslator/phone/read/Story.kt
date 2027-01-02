package app.vitranslator.phone.read

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * The session's translated lines, kept on the phone so the player can pick the story up where it
 * stopped, and send a line back when a translation reads wrong.
 */
object Story {
    private const val MAX = 400
    private const val PREFS = "story"
    private const val KEY = "lines"

    /** a line as it was read (English) and shown (Arabic) */
    data class Line(val at: Long, val en: String, val ar: String)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun lines(ctx: Context): List<Line> = try {
        val a = JSONArray(prefs(ctx).getString(KEY, "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Line(o.optLong("at"), o.optString("en"), o.optString("ar"))
        }
    } catch (e: Exception) {
        emptyList()
    }

    /** Keep the line, unless it is the one just kept (the same line is read again and again). */
    @Synchronized
    fun add(ctx: Context, en: String, ar: String) {
        if (ar.isBlank()) return
        val kept = lines(ctx)
        if (kept.lastOrNull()?.ar == ar) return
        val all = (kept + Line(System.currentTimeMillis(), en, ar)).takeLast(MAX)
        val a = JSONArray()
        for (l in all) a.put(JSONObject().put("at", l.at).put("en", l.en).put("ar", l.ar))
        prefs(ctx).edit().putString(KEY, a.toString()).apply()
    }

    fun clear(ctx: Context) {
        prefs(ctx).edit().remove(KEY).apply()
    }

    /** The session so far: how long it ran, and the last [count] lines, as the player read them. */
    fun recap(lines: List<Line>, now: Long, count: Int = 12): String {
        if (lines.isEmpty()) return ""
        val minutes = ((now - lines.first().at) / 60000L).coerceAtLeast(0L)
        val head = if (minutes >= 1) "${lines.size} lines · ${minutes}min" else "${lines.size} lines"
        return (listOf(head) + lines.takeLast(count).map { it.ar }).joinToString("\n")
    }

    /** A wrong translation, ready to send: the game, the English line and the Arabic it got. */
    fun report(game: String, line: Line): String = String.format(
        Locale.ROOT,
        "VI Translator · %s\nEN: %s\nAR: %s\n%s",
        game.ifBlank { "-" },
        line.en.ifBlank { "-" },
        line.ar,
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(java.util.Date(line.at)),
    )
}
