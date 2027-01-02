package app.vitranslator.phone

import app.vitranslator.phone.read.Dialogue
import app.vitranslator.phone.read.RecognizedTextBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DialogueTest {
    private fun block(text: String, left: Int, top: Int, right: Int, bottom: Int) =
        RecognizedTextBlock(text, left, top, right, bottom)

    @Test
    fun theHudIsNotDialogue() {
        val blocks = listOf(
            // a corner label and a counter: outside the subtitle band, or too short to be a line
            block("Objective: reach the tower", 100, 100, 600, 140),
            block("+250 XP", 1700, 60, 1850, 90),
            block("R2", 30, 40, 60, 66),
            block("Ammo 24 rounds", 10, 900, 300, 940),
            // the spoken line
            block("You have to leave before dawn.", 560, 880, 1360, 940),
        )
        val picked = Dialogue.subtitles(blocks, 1920, 1080)
        assertEquals(listOf("You have to leave before dawn."), picked.map { it.text })
    }

    @Test
    fun theTwoLinesOfOneSubtitleAreOneLine() {
        val blocks = listOf(
            block("You have to leave", 640, 880, 1280, 940),
            block("before dawn.", 700, 950, 1220, 1010),
        )
        val picked = Dialogue.subtitles(blocks, 1920, 1080)
        assertEquals(1, picked.size)
        assertEquals("You have to leave before dawn.", picked[0].text)
        // the pill covers both lines
        assertTrue(picked[0].top == 880 && picked[0].bottom == 1010)
    }

    @Test
    fun twoSubtitlesApartStayTwo() {
        val blocks = listOf(
            block("You have to leave before dawn.", 560, 800, 1360, 860),
            block("The train leaves at six.", 600, 980, 1320, 1040),
        )
        val picked = Dialogue.subtitles(blocks, 1920, 1080)
        assertEquals(listOf("You have to leave before dawn.", "The train leaves at six."), picked.map { it.text })
    }

    @Test
    fun withoutAPictureThereIsNothingToPlace() {
        val blocks = listOf(block("You have to leave before dawn.", 560, 880, 1360, 940))
        assertTrue(Dialogue.subtitles(blocks, 0, 0).isEmpty())
        assertTrue(Dialogue.subtitles(emptyList(), 1920, 1080).isEmpty())
    }
}
