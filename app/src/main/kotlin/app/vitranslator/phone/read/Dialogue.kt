package app.vitranslator.phone.read

import kotlin.math.max
import kotlin.math.min

/**
 * The picture's dialogue: a game's spoken lines, not its HUD. With "dialogue only" on, the AR pills
 * come from these blocks alone: text in the lower middle of the picture, long enough to be a spoken
 * line rather than a label, with the lines of one subtitle joined into a single sentence so it is
 * translated as one.
 */
object Dialogue {
    /** where games put subtitles: the lower middle (fractions of the picture; the corners are HUD) */
    const val TOP = 0.55f
    const val LEFT = 0.10f
    const val RIGHT = 0.90f

    /** anything shorter is a HUD word or a counter ("+250 XP", "R2"), not a spoken line */
    const val MIN_WORDS = 2
    const val MIN_CHARS = 8

    /** two lines of one subtitle sit at most this far apart (of their own height) */
    const val MERGE_GAP = 0.9f

    /** ... and overlap this much sideways (of the narrower one's width) */
    const val MERGE_OVERLAP = 0.5f

    /** more lines than this in one run is a text column (a menu, a letter), not a subtitle */
    const val MAX_LINES = 3

    /**
     * The blocks of [blocks] that are dialogue, one block per subtitle: [width] and [height] are the
     * picture's, and the blocks' bounds are in its pixels.
     */
    fun subtitles(blocks: List<RecognizedTextBlock>, width: Int, height: Int): List<RecognizedTextBlock> {
        if (width <= 0 || height <= 0) return emptyList()
        val lines = blocks.filter { it.isSpokenLine(width, height) }.sortedWith(compareBy({ it.top }, { it.left }))
        val out = ArrayList<RecognizedTextBlock>(lines.size)
        for (line in lines) {
            val last = out.lastOrNull()
            if (last != null && last.continues(line)) out[out.lastIndex] = last.joined(line) else out += line
        }
        return out
    }

    private fun RecognizedTextBlock.isSpokenLine(width: Int, height: Int): Boolean {
        if (right <= left || bottom <= top) return false
        val text = text.trim()
        if (text.length < MIN_CHARS) return false
        if (text.split(Regex("\\s+")).count { it.isNotBlank() } < MIN_WORDS) return false
        val x = (left + right) / 2f / width
        val y = (top + bottom) / 2f / height
        return y >= TOP && x >= LEFT && x <= RIGHT
    }

    /** [line] is the next line of the same subtitle as this one. */
    private fun RecognizedTextBlock.continues(line: RecognizedTextBlock): Boolean {
        val lineHeight = min(bottom - top, line.bottom - line.top)
        val lineWidth = min(right - left, line.right - line.left)
        if (lineHeight <= 0 || lineWidth <= 0) return false
        val sideways = min(right, line.right) - max(left, line.left)
        if (sideways < MERGE_OVERLAP * lineWidth) return false
        if (line.top - bottom > MERGE_GAP * lineHeight) return false
        val joined = max(bottom, line.bottom) - min(top, line.top)
        return joined <= MAX_LINES * lineHeight
    }

    private fun RecognizedTextBlock.joined(line: RecognizedTextBlock): RecognizedTextBlock = RecognizedTextBlock(
        text = text.trim() + " " + line.text.trim(),
        left = min(left, line.left),
        top = min(top, line.top),
        right = max(right, line.right),
        bottom = max(bottom, line.bottom),
    )
}
