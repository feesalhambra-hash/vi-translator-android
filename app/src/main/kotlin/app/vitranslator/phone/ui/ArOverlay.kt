package app.vitranslator.phone.ui

import android.util.Log
import android.util.LruCache
import app.vitranslator.phone.read.Dialogue
import app.vitranslator.phone.read.RecognizedTextBlock
import app.vitranslator.phone.run.LiveCameraTranslator
import app.vitranslator.phone.run.MlTranslate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * The AR translation pills: every text block the OCR finds in a picture, translated on its own and
 * drawn in a dark rounded pill over the block's own bounds. The live camera and every other source
 * (PS Remote Play, Xbox, the capture card) show their translations this way, so a stream looks just
 * as the camera does.
 *
 * A block is translated once and kept, so a line read again costs nothing: on the device when it can
 * (offline, as the core's "local" service), else online with the user's DeepL key or Google.
 * [dialogueOnly] picks the game's spoken lines out of the picture and leaves its HUD and menus alone
 * (see [Dialogue]). [shown] gets the pills and the picture's aspect ratio, on the main thread,
 * whenever they change.
 */
class ArOverlay(
    private val post: (() -> Unit) -> Unit,
    private val language: () -> String,
    private val deeplKey: () -> String,
    private val dialogueOnly: () -> Boolean,
    private val shown: (List<PreviewView.TranslationLabel>, Float) -> Unit,
) {
    private val cache = LruCache<String, String>(CACHE_SIZE)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val worker = Executors.newFixedThreadPool(THREADS) { task ->
        Thread(task, "ar-overlay-translate").apply { isDaemon = true }
    }

    // (the newest picture read: touched on the main thread only)
    private var blocks: List<RecognizedTextBlock> = emptyList()
    private var width = 0
    private var height = 0

    /** The text blocks of the newest picture read (main thread). */
    fun read(blocks: List<RecognizedTextBlock>, width: Int, height: Int) {
        val picked = if (dialogueOnly()) Dialogue.subtitles(blocks, width, height) else blocks
        this.blocks = picked
        this.width = width
        this.height = height
        for (block in picked) request(block.text.trim())
        publish()
    }

    /** Nothing to show any more: the picture stopped, or another source took over. */
    fun clear() {
        blocks = emptyList()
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
        if (text.isEmpty()) return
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
        val labels = blocks.mapNotNull { block ->
            val translated = cache.get(key(block.text.trim()))?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            PreviewView.TranslationLabel(
                translated,
                (block.left.toFloat() / w).coerceIn(0f, 1f),
                (block.top.toFloat() / h).coerceIn(0f, 1f),
                (block.right.toFloat() / w).coerceIn(0f, 1f),
                (block.bottom.toFloat() / h).coerceIn(0f, 1f),
            )
        }
        shown(labels, w.toFloat() / h)
    }

    private companion object {
        const val TAG = "ArOverlay"
        const val CACHE_SIZE = 256
        const val THREADS = 3
    }
}
