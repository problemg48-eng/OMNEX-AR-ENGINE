package dev.omnex.ar

import dev.omnex.ar.vision.MotionDetector
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionDetectorTest {

    private fun frame(width: Int, height: Int, fill: Byte, patch: (x: Int, y: Int) -> Boolean = { _, _ -> false }): ByteArray {
        val data = ByteArray(width * height) { fill }
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (patch(x, y)) data[y * width + x] = 240.toByte()
            }
        }
        return data
    }

    @Test
    fun firstFramePrimesAndReportsNoMotion() {
        val detector = MotionDetector()
        val result = detector.process(frame(64, 48, 100.toByte()), 64, 48)
        assertFalse(result.active)
        assertTrue(result.coverage == 0f)
    }

    @Test
    fun staticSceneStaysQuiet() {
        val detector = MotionDetector()
        val still = frame(64, 48, 100.toByte())
        detector.process(still, 64, 48)
        repeat(5) {
            val result = detector.process(still, 64, 48)
            assertFalse("static scene must not trigger motion", result.active)
        }
    }

    @Test
    fun brightBlobOnLeftReportsNegativeBearing() {
        val detector = MotionDetector()
        detector.process(frame(64, 48, 90.toByte()), 64, 48)
        // Bright patch in the left third, vertically centred.
        val moving = frame(64, 48, 90.toByte()) { x, y -> x in 4..16 && y in 18..30 }
        val result = detector.process(moving, 64, 48)
        assertTrue("expected motion, coverage=${result.coverage}", result.active)
        assertTrue("expected left bearing, got ${result.bearing}", result.bearing < -0.2f)
    }

    @Test
    fun brightBlobOnRightReportsPositiveBearing() {
        val detector = MotionDetector()
        detector.process(frame(64, 48, 90.toByte()), 64, 48)
        val moving = frame(64, 48, 90.toByte()) { x, y -> x in 46..58 && y in 18..30 }
        val result = detector.process(moving, 64, 48)
        assertTrue(result.active)
        assertTrue("expected right bearing, got ${result.bearing}", result.bearing > 0.2f)
    }

    @Test
    fun blankInputIsSafe() {
        val detector = MotionDetector()
        val result = detector.process(ByteArray(0), 0, 0)
        assertFalse(result.active)
    }
}
