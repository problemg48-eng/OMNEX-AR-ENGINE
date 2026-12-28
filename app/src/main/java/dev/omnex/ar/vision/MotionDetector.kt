/*
 * OMNEX AR — low-cost motion / player-presence detector.
 *
 * Runs on the camera's luminance plane at thumbnail resolution. Frame differencing against a
 * slowly adapting background produces a motion energy field; the centroid and coverage tell
 * the game which way a moving body is, which drives the off-screen contact arrow and the
 * "motion detected" cue. Pure Kotlin so the math is unit-tested on the JVM.
 */
package dev.omnex.ar.vision

class MotionDetector(
    val gridWidth: Int = 24,
    val gridHeight: Int = 18,
) {
    data class Motion(
        /** Horizontal centroid in [-1, 1], negative = left of camera. */
        val bearing: Float,
        /** Vertical centroid in [-1, 1], positive = up. */
        val elevation: Float,
        /** Fraction of grid cells that changed, 0..1. */
        val coverage: Float,
        /** Mean absolute luma delta on changed cells, in 8-bit luma units. */
        val energy: Float,
        val active: Boolean,
    )

    private val background = FloatArray(gridWidth * gridHeight) { 128f }
    private val delta = FloatArray(gridWidth * gridHeight)
    private var primed = false
    private var lastMotion = Motion(0f, 0f, 0f, 0f, false)

    val latest: Motion get() = lastMotion

    /**
     * Consumes a planar luminance buffer (width * height, row-major) and returns the motion
     * estimate. Downsampling uses box averaging so a single hot pixel cannot trigger a hit.
     */
    fun process(luma: ByteArray, width: Int, height: Int, threshold: Float = 14f): Motion {
        if (width <= 0 || height <= 0 || luma.size < width * height) return lastMotion

        java.util.Arrays.fill(delta, 0f)
        val cellW = width.toFloat() / gridWidth
        val cellH = height.toFloat() / gridHeight

        for (gy in 0 until gridHeight) {
            val y0 = (gy * cellH).toInt()
            val y1 = ((gy + 1) * cellH).toInt().coerceAtMost(height).coerceAtLeast(y0 + 1)
            for (gx in 0 until gridWidth) {
                val x0 = (gx * cellW).toInt()
                val x1 = ((gx + 1) * cellW).toInt().coerceAtMost(width).coerceAtLeast(x0 + 1)
                var sum = 0f
                var count = 0
                for (y in y0 until y1) {
                    val row = y * width
                    for (x in x0 until x1) {
                        sum += (luma[row + x].toInt() and 0xFF).toFloat()
                        count++
                    }
                }
                if (count == 0) continue
                val sample = sum / count
                val idx = gy * gridWidth + gx
                if (!primed) {
                    // First frame seeds the background directly; adapting from a 128 default
                    // would flag every cell as motion on frame two.
                    background[idx] = sample
                    delta[idx] = 0f
                } else {
                    delta[idx] = kotlin.math.abs(sample - background[idx])
                    // Slow background adaptation: 0.08 keeps a standing person from being absorbed.
                    background[idx] = background[idx] * 0.92f + sample * 0.08f
                }
            }
        }

        if (!primed) {
            primed = true
            lastMotion = Motion(0f, 0f, 0f, 0f, false)
            return lastMotion
        }

        var weightSum = 0f
        var cx = 0f
        var cy = 0f
        var changedCells = 0
        var energySum = 0f
        for (gy in 0 until gridHeight) {
            for (gx in 0 until gridWidth) {
                val idx = gy * gridWidth + gx
                val d = delta[idx]
                if (d < threshold) continue
                changedCells++
                energySum += d
                val weight = d - threshold
                weightSum += weight
                // Flip x to match camera-look convention: image x grows right, mirror is NOT applied.
                cx += weight * gx
                cy += weight * gy
            }
        }

        if (weightSum <= 0f) {
            lastMotion = Motion(0f, 0f, 0f, 0f, false)
            return lastMotion
        }

        val meanX = cx / weightSum
        val meanY = cy / weightSum
        val bearing = ((meanX / (gridWidth - 1)) * 2f - 1f).coerceIn(-1f, 1f)
        val elevation = (1f - (meanY / (gridHeight - 1)) * 2f).coerceIn(-1f, 1f)
        val coverage = changedCells.toFloat() / (gridWidth * gridHeight)
        val energy = energySum / changedCells
        val active = changedCells >= MIN_CHANGED_CELLS && coverage < 0.85f
        lastMotion = Motion(bearing, elevation, coverage, energy, active)
        return lastMotion
    }

    fun reset() {
        primed = false
        java.util.Arrays.fill(background, 128f)
        lastMotion = Motion(0f, 0f, 0f, 0f, false)
    }

    companion object {
        const val MIN_CHANGED_CELLS = 6
    }
}
