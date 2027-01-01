package app.vitranslator.phone

import app.vitranslator.phone.read.FrameDifference
import app.vitranslator.phone.read.FrameSamples
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FastFrameDifferenceTest {
    @Test
    fun dropsStaticAndSmallNoiseButKeepsMeaningfulChanges() {
        val gate = FrameDifference()
        val first = FrameSamples(1920, 1080, ByteArray(FrameDifference.SAMPLE_COUNT) { 80 })
        assertFalse(gate.isUnchanged(first))
        gate.remember(first)

        val smallNoise = first.copy(luma = first.luma.copyOf().apply {
            this[0] = 90
            this[1] = 90
        })
        assertTrue(gate.isUnchanged(smallNoise))

        val changed = first.copy(luma = first.luma.copyOf().apply {
            this[0] = 140.toByte()
            this[1] = 140.toByte()
            this[2] = 140.toByte()
            this[3] = 140.toByte()
        })
        assertFalse(gate.isUnchanged(changed))
    }

    @Test
    fun resolutionChangeAndResetRequireAFrame() {
        val gate = FrameDifference()
        val first = FrameSamples(1920, 1080, ByteArray(FrameDifference.SAMPLE_COUNT))
        gate.remember(first)
        assertFalse(gate.isUnchanged(first.copy(width = 1280)))

        gate.reset()
        assertFalse(gate.isUnchanged(first))
    }
}
