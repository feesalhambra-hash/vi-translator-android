package app.vitranslator.phone.ui

import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import app.vitranslator.phone.read.Dialogue
import app.vitranslator.phone.read.RecognizedTextBlock
import app.vitranslator.phone.run.LiveCameraTranslator
import app.vitranslator.phone.run.MlTranslate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The AR translation pills: every text block the OCR finds in a picture, translated on its own and
 * drawn in a dark rounded pill over the block's own bounds. The live camera and every other source
 * (PS Remote Play, Xbox, the capture card) show their translations this way, so a stream looks just
 * as the camera does.
 *
 * A block is translated once and kept, so a line read again costs nothing: on the device when it can
 * (offline, as the core's "local" service), else online with the user's DeepL key or Google.
 * A text keeps its pill where it was and only moves when it really moved: the OCR box of a still
 * line jitters a pixel or two between reads, and a pill that follows that jitter looks like it is
 * crawling. A text missed for a moment keeps its pill too, so a subtitle does not blink.
 *
 * [dialogueOnly] picks the game's spoken lines out of the picture and leaves its HUD and menus alone
 * (see [Dialogue]). [shown] gets the pills and the picture's aspect ratio, on the main thread,
 * whenever they change, and [onTranslated] gets each new line once it is translated, for the story
 * the player can pick up later.
 */
class ArOverlay(
    private val post: (() -> Unit) -> Unit,
    private val language: () -> String,
    private val deeplKey: () -> String,
    private val dialogueOnly: () -> Boolean,
    /** the player's live-translations switch: off, the picture is read for nothing and the pills go */
    private val live: () -> Boolean,
    private val shown: (List<PreviewView.TranslationLabel>, Float) -> Unit,
    private val onTranslated: (en: String, ar: String) -> Unit = { _, _ -> },
) {
    private val cache = LruCache<String, String>(CACHE_SIZE)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val worker = Executors.newFixedThreadPool(THREADS) { task ->
        Thread(task, "ar-overlay-translate").apply { isDaemon = true }
    }

    /** A pill as it was last read, and when it was last seen. */
    private class Placed(val label: PreviewView.TranslationLabel, var seenAt: Long)

    /** (where every pill is: touched on the main thread only) */
    private val placed = HashMap<String, Placed>()

    // (the newest picture read: touched on the main thread only)
    private var blocks: List<RecognizedTextBlock> = emptyList()
    private var spoken: Set<String> = emptySet()
    private var width = 0
    private var height = 0

    /** The text blocks of the newest picture read (main thread). */
    fun read(blocks: List<RecognizedTextBlock>, width: Int, height: Int) {
        if (!live()) {
            if (this.blocks.isNotEmpty()) clear()
            return
        }
        // (the spoken lines are known either way: the auto fill draws them as a bar and the rest clear)
        val spoken = Dialogue.subtitles(blocks, width, height)
        val picked = if (dialogueOnly()) spoken else blocks
        this.spoken = spoken.mapTo(HashSet()) { it.text.trim() }
        this.blocks = picked
        this.width = width
        this.height = height
        for (block in picked) request(block.text.trim())
        publish()
    }

    /** Nothing to show any more: the picture stopped, or another source took over. */
    fun clear() {
        blocks = emptyList()
        spoken = emptySet()
        placed.clear()
        width = 0
        height = 0
        inFlight.clear()
        shown(emptyList(), 0f)
    }

    fun close() {
        worker.shutdownNow()
    }

    private fun key(text: String) = "${language()}\u0000$text"

    private fun request(text: String) {
        if (text.isEmpty() || !live()) return
        val key = key(text)
        if (cache.get(key) != null || !inFlight.add(key)) return
        val target = language()
        val deepl = deeplKey()
        try {
            worker.execute {
                try {
                    val translated = translate(text, target, deepl)
                    post {
                        inFlight.remove(key)
                        cache.put(key, translated)
                        onTranslated(text, translated)
                        publish()
                    }
                } catch (e: Exception) {
                    inFlight.remove(key)
                    Log.w(TAG, "AR pill translation failed", e)
                }
            }
        } catch (e: RejectedExecutionException) {
            inFlight.remove(key)
        }
    }

    private fun translate(text: String, target: String, deepl: String): String {
        if (deepl.isBlank()) {
            val onDevice = MlTranslate.device.translate(text, target)
            if (onDevice.error == null && onDevice.text.isNotBlank()) return onDevice.text
        }
        return LiveCameraTranslator.translate(text, target, deepl)
    }

    /** The pills of the blocks translated so far (main thread). */
    private fun publish() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) {
            shown(emptyList(), 0f)
            return
        }
        val now = SystemClock.elapsedRealtime()
        for (block in blocks) {
            val text = block.text.trim()
            val translated = cache.get(key(text))?.takeIf(String::isNotBlank) ?: continue
            val fresh = PreviewView.TranslationLabel(
                translated,
                snap(block.left.toFloat() / w),
                snap(block.top.toFloat() / h),
                snap(block.right.toFloat() / w),
                snap(block.bottom.toFloat() / h),
                text in spoken,
            )
            val kept = placed[text]
            val same = kept != null && kept.label.subtitle == fresh.subtitle && kept.label.samePlaceAs(fresh)
            if (same) kept?.seenAt = now else placed[text] = Placed(fresh, now)
        }
        placed.values.removeAll { now - it.seenAt > GRACE_MS }
        shown(placed.values.map { it.label }, w.toFloat() / h)
    }

    /** [fraction] on a 1/256 grid: what is left of the pixel noise between two reads. */
    private fun snap(fraction: Float): Float = (fraction.coerceIn(0f, 1f) * SNAP).roundToInt() / SNAP

    /** [other] is not a move: the pill stays exactly where it is drawn now. */
    private fun PreviewView.TranslationLabel.samePlaceAs(other: PreviewView.TranslationLabel): Boolean =
        abs(left - other.left) < STILL && abs(top - other.top) < STILL &&
            abs(right - other.right) < STILL && abs(bottom - other.bottom) < STILL

    private companion object {
        const val TAG = "ArOverlay"
        const val SNAP = 256f
        /** of the picture: below this a text is where it was (a wobbling box is not a move) */
        const val STILL = 0.006f
        /** a text missed for one read keeps its pill, so a subtitle does not blink */
        const val GRACE_MS = 1000L
        const val CACHE_SIZE = 256
        const val THREADS = 3
    }
}
