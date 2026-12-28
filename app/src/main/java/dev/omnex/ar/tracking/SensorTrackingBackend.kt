/*
 * OMNEX AR — sensor-fusion orientation backend.
 *
 * Always-available tracking path for API 24+ devices without ARCore: blends the platform
 * rotation vector (magnetometer-corrected when the handset has a compass) into a smoothed
 * camera orientation. Position comes from the game's virtual joystick; orientation is real.
 */
package dev.omnex.ar.tracking

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.view.Surface
import dev.omnex.ar.engine.Mat4
import dev.omnex.ar.engine.Pose
import dev.omnex.ar.engine.Quat
import dev.omnex.ar.engine.Vec3

class SensorTrackingBackend(context: Context) : TrackingBackend, SensorEventListener {

    override val kind = TrackingKind.SENSOR_ORIENTATION
    override val supportsPositional = false

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationVector: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magnetometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private val hasRotationVector = rotationVector != null

    @Volatile private var running = false
    @Volatile private var hasPose = false
    @Volatile private var latest: Quat = Quat.IDENTITY
    @Volatile private var smoothed: Quat = Quat.IDENTITY
    @Volatile private var yawOffset: Quat = Quat.IDENTITY
    @Volatile private var gyroPresent: Boolean = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
    @Volatile private var lastRawMillis: Long = 0L

    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)
    private var gravity = FloatArray(3)
    private var geomagnetic = FloatArray(3)
    private var hasGravity = false
    private var hasMagnetic = false

    /** World position is supplied by the game (joystick); eye height is a standing adult. */
    @Volatile var playerPosition: Vec3 = Vec3.ZERO

    override val isReady: Boolean get() = hasPose

    override fun start() {
        if (running) return
        running = true
        val sensor = if (hasRotationVector) {
            rotationVector
        } else {
            sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        }
        if (sensor != null) {
            // SENSOR_DELAY_GAME (~50 Hz): enough for a 60 fps camera, cheap on battery.
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
            if (!hasRotationVector) {
                accelerometer?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
                magnetometer?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            }
        }
    }

    override fun stop() {
        running = false
        sensorManager.unregisterListener(this)
    }

    override fun recenter() {
        // Rotate the current heading to -Z: yaw compensation applied as a pre-multiplied yaw.
        val forward = smoothed.forward()
        val yaw = Math.toDegrees(kotlin.math.atan2(forward.x.toDouble(), -forward.z.toDouble())).toFloat()
        yawOffset = Quat.fromAxisAngle(Vec3.UP, yaw)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                publishFromRotationMatrix()
            }
            Sensor.TYPE_ACCELEROMETER -> {
                gravity = lowPass(gravity, event.values, 0.85f)
                hasGravity = true
                publishFallback()
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                geomagnetic = lowPass(geomagnetic, event.values, 0.85f)
                hasMagnetic = true
                publishFallback()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun publishFallback() {
        if (hasRotationVector || !hasGravity || !hasMagnetic) return
        if (!SensorManager.getRotationMatrix(rotationMatrix, null, gravity, geomagnetic)) return
        publishFromRotationMatrix()
    }

    private fun publishFromRotationMatrix() {
        // rotationMatrix maps device axes -> Android world (X east, Y north, Z up).
        val deviceToAndroidWorld = Quat.fromRotationMatrix(rotationMatrix)
        val world = AXIS_REMAP * deviceToAndroidWorld
        latest = world * displayCompensation()
        hasPose = true
        lastRawMillis = System.currentTimeMillis()
    }

    /** Rotates device frame so the rendering frame matches the current display rotation. */
    private fun displayCompensation(): Quat {
        val rotation = displayRotationProvider?.invoke() ?: Surface.ROTATION_0
        val degrees = when (rotation) {
            Surface.ROTATION_90 -> 90f
            Surface.ROTATION_180 -> 180f
            Surface.ROTATION_270 -> 270f
            else -> 0f
        }
        return if (degrees == 0f) Quat.IDENTITY else Quat.fromAxisAngle(Vec3(0f, 0f, 1f), degrees)
    }

    /** Set by the Activity so landscape/portrait swaps do not tilt the horizon. */
    var displayRotationProvider: (() -> Int)? = null

    override fun update(dtSeconds: Float) {
        if (!hasPose) return
        val target = latest
        // Exponential smoothing: ~12 Hz corner frequency, removes magnetometer jitter.
        val alpha = 1f - kotlin.math.exp(-dtSeconds * 14f)
        smoothed = Quat.slerp(smoothed, target, alpha.coerceIn(0.05f, 1f)).normalized()
    }

    override fun pose(): Pose {
        val rotation = (smoothed * yawOffset).normalized()
        return Pose(rotation, Vec3(playerPosition.x, EYE_HEIGHT, playerPosition.z))
    }

    override fun projectionMatrix(aspect: Float, out: FloatArray) {
        Mat4.perspective(out, FOV_Y_DEGREES, aspect, 0.1f, 120f)
    }

    override fun statusLine(): String {
        val source = when {
            hasRotationVector && magnetometer != null -> "ROTATION_VECTOR"
            hasRotationVector -> "GAME_ROTATION_VECTOR"
            hasGravity && hasMagnetic -> "ACCEL+MAG"
            else -> "NO SENSOR"
        }
        val stale = if (hasPose && System.currentTimeMillis() - lastRawMillis > 2000) " (STALE)" else ""
        val gyro = if (gyroPresent) "gyro" else "no-gyro"
        return "SENSOR: $source · $gyro$stale"
    }

    private fun lowPass(current: FloatArray, input: FloatArray, alpha: Float): FloatArray {
        if (current.size != input.size) return input.copyOf()
        return FloatArray(input.size) { i -> current[i] * alpha + input[i] * (1f - alpha) }
    }

    companion object {
        /**
         * Android world (X east, Y north, Z up) -> game world (X east, Y up, Z south).
         * Row-major matrix: (x, y, z) -> (x, z, -y).
         */
        private val AXIS_REMAP = Quat.fromRotationMatrix(
            floatArrayOf(
                1f, 0f, 0f,
                0f, 0f, 1f,
                0f, -1f, 0f,
            ),
        )
        const val EYE_HEIGHT = 1.62f
        const val FOV_Y_DEGREES = 62f

        fun describeDevice(context: Context): String {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            val rv = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            val grv = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
            val mag = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
            return buildString {
                append("rotationVector=").append(rv != null)
                append(", gameRotationVector=").append(grv != null)
                append(", accelerometer=").append(acc != null)
                append(", gyroscope=").append(gyro != null)
                append(", magnetometer=").append(mag != null)
                append(", api=").append(Build.VERSION.SDK_INT)
                Unit
            }
        }
    }
}
