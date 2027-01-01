package app.vitranslator.phone

import app.vitranslator.phone.core.StubCore
import app.vitranslator.phone.core.TvLink
import app.vitranslator.phone.core.Word
import app.vitranslator.phone.ui.Ps5Link
import app.vitranslator.phone.ui.Ps5Link.Companion.AddressKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    @Test
    fun wordsBecomeTheAreasText() {
        val words = listOf(
            Word("car", 50, 40, 80, 60, 1),
            Word("Get", 0, 0, 30, 20, 0),
            Word("in", 40, 0, 60, 20, 0),
            Word("the", 0, 40, 40, 60, 1),
        )
        assertEquals("Get in the car", StubCore.textOf(words))
        assertEquals("", StubCore.textOf(emptyList()))
    }

    @Test
    fun theStandInTranslatesKnownPhrases() {
        assertEquals("اركب السيارة", StubCore.translate("Get in the car.", "ar"))
        assertEquals("[es] Get in the car", StubCore.translate("Get in the car", "es"))
    }

    @Test
    fun tvAddresses() {
        assertEquals("192.168.1.30:8792", TvLink.normalize(" 192.168.1.30 "))
        assertEquals("192.168.1.30:9000", TvLink.normalize("192.168.1.30:9000"))
        assertNull(TvLink.normalize("192.168.1.300"))
        assertNull(TvLink.normalize("tv.local"))
        assertNull(TvLink.normalize("192.168.1.30:70000"))
    }

    @Test
    fun areaRectanglesStayInTheFrame() {
        assertEquals(
            listOf(0, 0, 1920, 1080),
            StubCore.boundsOf(StubCore.Area("s", 0.1f, 0.8f, 0.9f, 1.2f), 1920, 1080).toList(),
        )
        assertEquals(
            listOf(0, 0, 100, 100),
            StubCore.boundsOf(StubCore.Area("t", 1f, 1f, 1f, 1f), 100, 100).toList(),
        )
    }

    @Test
    fun invalidOrEmptyCropsFallBackToTheWholeFrame() {
        val frame = ByteArray(16 * 16 * 4) { (it and 255).toByte() }
        assertEquals(frame.size, StubCore.crop(frame, 16, 8, 8, 7, 12).size)
        assertEquals(frame.size, StubCore.crop(frame, 16, -1, 0, 8, 8).size)
        assertEquals(8 * 8 * 4, StubCore.crop(frame, 16, 8, 8, 16, 16).size)
    }

    @Test
    fun updateVersions() {
        assertTrue(Updater.newer("1.2.10", "1.2.9"))
        assertTrue(!Updater.newer("1.2.9", "1.2.9"))
        assertNull(Updater.parse("1.2"))
    }

    @Test
    fun aPinOrTvCodeTypedAsThePs5sAddress() {
        assertEquals(AddressKind.OK, Ps5Link.addressKind(" 192.168.1.20 "))
        assertEquals(AddressKind.PIN, Ps5Link.addressKind("1234 5678"))
        assertEquals(AddressKind.PIN, Ps5Link.addressKind("12345678"))
        assertEquals(AddressKind.TV_CODE, Ps5Link.addressKind("123456"))
        assertEquals(AddressKind.BAD, Ps5Link.addressKind("192.168.1.300"))
        assertEquals(AddressKind.BAD, Ps5Link.addressKind("ps5.local"))
    }

    @Test
    fun thePillBorderIsOffUntilTheUserTurnsItOn() {
        // (off: nothing drawn around the pill, a clean borderless dark bubble)
        assertEquals(0, PillBorder.of(false, PillBorder.NEON_BLUE))
        assertEquals(PillBorder.NEON_BLUE, PillBorder.of(true, PillBorder.NEON_BLUE))
        assertEquals(0xD9000000.toInt(), PillBorder.BACKGROUND)
    }

    @Test
    fun thePillBorderColoursTheUserCanPick() {
        assertEquals(
            listOf(0xFF00E5FF.toInt(), 0xFF76FF03.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFD600.toInt()),
            PillBorder.COLORS,
        )
        assertTrue(PillBorder.DEFAULT in PillBorder.COLORS)
    }
}
