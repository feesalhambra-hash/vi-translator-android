package app.vitranslator.phone

import app.vitranslator.phone.read.Story
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The story the player picks up later, and the line they send back when it reads wrong. */
class StoryTest {
    private fun line(at: Long, en: String, ar: String) = Story.Line(at, en, ar)

    @Test
    fun anEmptyStoryHasNoRecap() {
        assertEquals("", Story.recap(emptyList(), 1_000L))
    }

    @Test
    fun theRecapCountsTheLinesAndTheMinutesAndEndsWithTheLastOnes() {
        val lines = (1..20).map { line(it * 1_000L, "en $it", "ar $it") }
        val now = 20_000L + 5 * 60_000L
        val parts = Story.recap(lines, now, count = 3).lines()
        assertEquals("20 lines · 5min", parts.first())
        assertEquals(listOf("ar 18", "ar 19", "ar 20"), parts.drop(1))
    }

    @Test
    fun aRecapUnderAMinuteDoesNotPretend() {
        val lines = listOf(line(1_000L, "en", "ar"))
        assertEquals(listOf("1 lines", "ar"), Story.recap(lines, 30_000L).lines())
    }

    @Test
    fun aReportCarriesTheGameTheEnglishAndTheArabic() {
        val text = Story.report("gta6", line(0L, "I was wondering when you'd show up.", "كنت أتساءل متى ستظهر."))
        assertTrue(text.contains("gta6"))
        assertTrue(text.contains("EN: I was wondering when you'd show up."))
        assertTrue(text.contains("AR: كنت أتساءل متى ستظهر."))
    }
}
