package dev.omnex.ar.tracking

import android.content.Context
import dev.omnex.ar.engine.Mat4
import dev.omnex.ar.engine.Pose
import dev.omnex.ar.vision.ArucoMarkerTracker
import dev.omnex.ar.vision.CameraIntrinsics
import dev.omnex.ar.vision.MarkerObservation
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Independent tracking tier: a metric ArUco marker anchors pose while visible; Android
 * rotation-vector/accelerometer sensors provide orientation and the game joystick supplies
 * virtual translation when the marker is absent. No Google AR service is used on this path.
 */
class MarkerSensorTrackingBackend(context: Context) : TrackingBackend, AutoCloseable {
    private val sensors = SensorTrackingBackend(context)
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "omnex-marker-pose").apply { isDaemon = true }
    }
    private val processing = AtomicBoolean(false)
    private val latestObservation = AtomicReference<MarkerObservation?>(null)
    @Volatile private var tracker: ArucoMarkerTracker? = null
    @Volatile private var closed = false

    override val kind = TrackingKind.MARKER_SENSOR
    override val supportsPositional: Boolean get() = hasFreshMarker()
    override val isReady: Boolean get() = sensors.isReady || hasFreshMarker()

    var playerPosition
        get() = sensors.playerPosition
        set(value) { sensors.playerPosition = value }

    val markerVisible: Boolean get() = hasFreshMarker()
    val markerId: Int? get() = freshObservation()?.id

    override fun start() {
        if (!closed) sensors.start()
    }

    override fun stop() {
        sensors.stop()
        latestObservation.set(null)
    }

    /** Camera callback: copies are submitted at a bounded cadence, never blocks capture. */
    fun submitLumaFrame(luma: ByteArray, width: Int, height: Int, intrinsics: CameraIntrinsics) {
        if (closed || !processing.compareAndSet(false, true)) return
        val frame = luma.copyOf()
        try {
            worker.execute {
                try {
                    val activeTracker = tracker ?: ArucoMarkerTracker().also { tracker = it }
                    latestObservation.set(activeTracker.detect(frame, width, height, intrinsics))
                } catch (_: Throwable) {
                    latestObservation.set(null)
                } finally {
                    processing.set(false)
                }
            }
        } catch (_: RuntimeException) {
            processing.set(false)
        }
    }

    override fun update(dtSeconds: Float) {
        sensors.update(dtSeconds)
    }

    override fun pose(): Pose = freshObservation()?.cameraPose ?: sensors.pose()

    override fun projectionMatrix(aspect: Float, out: FloatArray) {
        sensors.projectionMatrix(aspect, out)
    }

    override fun recenter() {
        sensors.recenter()
    }

    override fun statusLine(): String {
        val observation = freshObservation()
        return if (observation != null) {
            "OMNEX MARKER ${observation.id} · ${(observation.confidence * 100f).toInt()}% · ${observation.reprojectionErrorPx} px"
        } else {
            val availability = tracker?.isAvailable
            val vision = when (availability) {
                false -> "CV UNAVAILABLE"
                else -> "MARKER LOST"
            }
            "$vision · ${sensors.statusLine()}"
        }
    }

    private fun hasFreshMarker(): Boolean = freshObservation() != null

    private fun freshObservation(): MarkerObservation? {
        val observation = latestObservation.get() ?: return null
        val ageMs = (System.nanoTime() - observation.capturedAtNanos) / 1_000_000L
        return observation.takeIf { ageMs in 0..MARKER_STALE_AFTER_MS && it.confidence >= MIN_CONFIDENCE }
    }

    override fun close() {
        if (closed) return
        closed = true
        sensors.stop()
        worker.shutdownNow()
        try {
            tracker?.close()
        } catch (_: Throwable) {
        }
        tracker = null
        latestObservation.set(null)
    }

    companion object {
        const val MARKER_STALE_AFTER_MS = 450L
        const val MIN_CONFIDENCE = 0.28f
    }
}
