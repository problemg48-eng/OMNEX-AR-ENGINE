/*
 * OMNEX AR — tracking abstraction.
 * Two backends implement this: ARCore (6DoF, hardware dependent) and the sensor-fusion
 * orientation backend (always available, works down to API 24). Gameplay code only ever sees
 * this interface, so a device without ARCore still gets a complete game.
 */
package dev.omnex.ar.tracking

import dev.omnex.ar.engine.Pose

enum class TrackingKind(val label: String) {
    MARKER_SENSOR("OMNEX marker + sensor tracking"),
    SENSOR_ORIENTATION("Compass Arena (orientation tracking)"),
    ARCORE("ARCore 6DoF"),
}

interface TrackingBackend {
    val kind: TrackingKind

    /** True once the backend has produced at least one valid pose and is still tracking. */
    val isReady: Boolean

    /** Whether the backend reports metric position, not just orientation. */
    val supportsPositional: Boolean

    /** Human-readable status for the HUD diagnostics strip. */
    fun statusLine(): String

    fun start()
    fun stop()

    /** Called once per frame on the GL thread. dt is seconds since the previous frame. */
    fun update(dtSeconds: Float)

    /** Camera pose in game world. Valid when isReady. */
    fun pose(): Pose

    /** Projection matrix for the current viewport (column-major). */
    fun projectionMatrix(aspect: Float, out: FloatArray)

    /** Re-zeros yaw so the player's current facing becomes world forward. */
    fun recenter() {}
}
