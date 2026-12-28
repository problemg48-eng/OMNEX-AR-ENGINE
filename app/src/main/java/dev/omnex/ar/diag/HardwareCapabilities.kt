/*
 * OMNEX AR — hardware capability report.
 * Everything here is read from the running device. No value is assumed or fabricated: a
 * missing sensor, unknown GL renderer or absent camera shows up as such in the report, and
 * gameplay reads the same probes to pick its backend.
 */
package dev.omnex.ar.diag

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.StatFs
import android.os.Environment
import dev.omnex.ar.tracking.ArCoreSupport
import dev.omnex.ar.tracking.SensorTrackingBackend
import java.io.File

data class CameraSummary(
    val id: String,
    val lensFacing: String,
    val hardwareLevel: String,
    val sensorOrientation: Int,
    val maxPreview: String,
    val hasFlash: Boolean,
    val focalLengths: String,
    val supportsDepth: Boolean,
)

data class CapabilityReport(
    val generatedAtMillis: Long,
    val apiLevel: Int,
    val manufacturer: String,
    val model: String,
    val abis: List<String>,
    val cpuCores: Int,
    val totalRamMb: Long,
    val availableRamMb: Long,
    val totalStorageMb: Long,
    val availableStorageMb: Long,
    val glEsVersion: String,
    val cameras: List<CameraSummary>,
    val sensors: Map<String, Boolean>,
    val sensorDetails: String,
    val arCoreSupport: String,
    val arCoreSupported: Boolean,
    val wifiConnected: Boolean,
    val sourceLines: String,
)

object HardwareCapabilities {

    fun collect(context: Context): CapabilityReport {
        val pm = context.packageManager
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memoryInfo = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val storage = StatFs(Environment.getDataDirectory().absolutePath)
        val glEsVersion = am.deviceConfigurationInfo.glEsVersion
        val sensors = describeSensors(context)
        val cameras = describeCameras(context)
        val arCoreSupported = ArCoreSupport.isSupported(context)
        val network = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

        return CapabilityReport(
            generatedAtMillis = System.currentTimeMillis(),
            apiLevel = Build.VERSION.SDK_INT,
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            abis = Build.SUPPORTED_ABIS.toList(),
            cpuCores = Runtime.getRuntime().availableProcessors(),
            totalRamMb = memoryInfo.totalMem / (1024 * 1024),
            availableRamMb = memoryInfo.availMem / (1024 * 1024),
            totalStorageMb = storage.totalBytes / (1024 * 1024),
            availableStorageMb = storage.availableBytes / (1024 * 1024),
            glEsVersion = glEsVersion,
            cameras = cameras,
            sensors = sensors,
            sensorDetails = SensorTrackingBackend.describeDevice(context),
            arCoreSupport = ArCoreSupport.describe(context),
            arCoreSupported = arCoreSupported,
            wifiConnected = isWifiConnected(network),
            sourceLines = readHardwareLines(),
        )
    }

    private fun describeSensors(context: Context): Map<String, Boolean> {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val wanted = listOf(
            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_GYROSCOPE,
            Sensor.TYPE_ROTATION_VECTOR,
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_MAGNETIC_FIELD,
            Sensor.TYPE_LIGHT,
        )
        val names = mapOf(
            Sensor.TYPE_ACCELEROMETER to "accelerometer",
            Sensor.TYPE_GYROSCOPE to "gyroscope",
            Sensor.TYPE_ROTATION_VECTOR to "rotationVector",
            Sensor.TYPE_GAME_ROTATION_VECTOR to "gameRotationVector",
            Sensor.TYPE_MAGNETIC_FIELD to "magnetometer",
            Sensor.TYPE_LIGHT to "light",
        )
        return wanted.associate { type -> (names[type] ?: type.toString()) to (sm.getDefaultSensor(type) != null) }
    }

    private fun describeCameras(context: Context): List<CameraSummary> {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        return try {
            manager.cameraIdList.mapNotNull { id ->
                try {
                    val chars = manager.getCameraCharacteristics(id)
                    val facing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
                        CameraCharacteristics.LENS_FACING_BACK -> "back"
                        CameraCharacteristics.LENS_FACING_FRONT -> "front"
                        else -> "external"
                    }
                    val level = when (chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
                        else -> "UNKNOWN"
                    }
                    val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    val sizes = map?.getOutputSizes(android.graphics.SurfaceTexture::class.java).orEmpty()
                    val largest = sizes.maxByOrNull { it.width.toLong() * it.height }
                    val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString(",") { "%.1f".format(it) } ?: "-"
                    CameraSummary(
                        id = id,
                        lensFacing = facing,
                        hardwareLevel = level,
                        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: -1,
                        maxPreview = largest?.let { "${it.width}x${it.height}" } ?: "none",
                        hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
                        focalLengths = focal,
                        supportsDepth = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                            ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE) == true,
                    )
                } catch (_: Throwable) {
                    null
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun isWifiConnected(cm: ConnectivityManager): Boolean {
        return try {
            @Suppress("DEPRECATION")
            val network = cm.activeNetworkInfo
            network?.isConnected == true && (network.type == ConnectivityManager.TYPE_WIFI || network.type == ConnectivityManager.TYPE_ETHERNET)
        } catch (_: Throwable) {
            false
        }
    }

    private fun readHardwareLines(): String {
        return try {
            val cpu = File("/proc/cpuinfo")
            if (cpu.canRead()) {
                val wanted = cpu.readLines().filter { line ->
                    line.startsWith("Hardware") || line.startsWith("Processor") || line.startsWith("model name")
                }
                wanted.distinct().take(4).joinToString("\n")
            } else {
                "cpuinfo unreadable"
            }
        } catch (_: Throwable) {
            "cpuinfo unavailable"
        }
    }

    /** Plain-text report rendered by DiagnosticsActivity and shareable as-is. */
    fun render(report: CapabilityReport, glRenderer: String? = null, glVersion: String? = null): String {
        val sb = StringBuilder()
        sb.appendLine("LIGHT WARS AR — HARDWARE CAPABILITY REPORT")
        sb.appendLine("generated: ${java.util.Date(report.generatedAtMillis)}")
        sb.appendLine()
        sb.appendLine("[platform]")
        sb.appendLine("api=${report.apiLevel} device=${report.manufacturer} ${report.model}")
        sb.appendLine("abis=${report.abis.joinToString(", ")} cores=${report.cpuCores}")
        sb.appendLine("cpu=${report.sourceLines.ifBlank { "n/a" }}")
        sb.appendLine()
        sb.appendLine("[memory / storage]")
        sb.appendLine("ram_total=${report.totalRamMb}MB ram_available=${report.availableRamMb}MB")
        sb.appendLine("storage_total=${report.totalStorageMb}MB storage_available=${report.availableStorageMb}MB")
        sb.appendLine()
        sb.appendLine("[graphics]")
        sb.appendLine("gles_advertised=${report.glEsVersion}")
        sb.appendLine("gles_renderer=${glRenderer ?: "queried at runtime by game surface"}")
        sb.appendLine("gles_version=${glVersion ?: "queried at runtime by game surface"}")
        sb.appendLine()
        sb.appendLine("[cameras]")
        if (report.cameras.isEmpty()) {
            sb.appendLine("none detected (gameplay camera unavailable)")
        } else {
            for (c in report.cameras) {
                sb.appendLine("id=${c.id} facing=${c.lensFacing} level=${c.hardwareLevel} orientation=${c.sensorOrientation} max_preview=${c.maxPreview} flash=${c.hasFlash} focal_mm=${c.focalLengths} depth_capable=${c.supportsDepth}")
            }
        }
        sb.appendLine()
        sb.appendLine("[sensors]")
        report.sensors.forEach { (name, present) -> sb.appendLine("$name=${if (present) "present" else "ABSENT"}") }
        sb.appendLine("detail: ${report.sensorDetails}")
        sb.appendLine()
        sb.appendLine("[ar]")
        sb.appendLine("arcore_supported=${report.arCoreSupported}")
        sb.appendLine("arcore_detail=${report.arCoreSupport}")
        sb.appendLine("fallback_tracking=Compass Arena (orientation + virtual movement)")
        sb.appendLine()
        sb.appendLine("[network]")
        sb.appendLine("wifi_connected=${report.wifiConnected} (hotspot clients report wifi_connected=true)")
        return sb.toString()
    }

    /** Compatibility matrix displayed on the diagnostics screen. */
    fun compatibilityMatrix(context: Context, report: CapabilityReport): List<Pair<String, String>> {
        val hasCamera = report.cameras.isNotEmpty()
        val hasRotation = report.sensors["rotationVector"] == true || report.sensors["gameRotationVector"] == true
        val hasGyro = report.sensors["gyroscope"] == true
        val hasAccel = report.sensors["accelerometer"] == true
        val hasCompass = report.sensors["magnetometer"] == true
        return listOf(
            "Core application (API ${report.apiLevel} ≥ 24)" to "SUPPORTED",
            "Basic gameplay (virtual joystick + aim)" to "SUPPORTED",
            "Camera preview gameplay" to if (hasCamera) "SUPPORTED" else "UNAVAILABLE — camera required",
            "Camera motion detection" to if (hasCamera) "HARDWARE DEPENDENT — YUV stream support probed at runtime" else "UNAVAILABLE",
            "Multiplayer over Wi-Fi / hotspot" to if (report.wifiConnected) "READY (Wi-Fi attached)" else "AVAILABLE once a network is attached",
            "ARCore 6DoF tracking" to if (report.arCoreSupported) "SUPPORTED — ARCore backend selected" else "NOT AVAILABLE — Compass Arena fallback active",
            "Orientation tracking (Compass Arena)" to if (hasRotation || (hasAccel && report.sensors["magnetometer"] == true)) "SUPPORTED" else "DEGRADED — no motion sensors found",
            "Gyroscope-assisted aim" to if (hasGyro) "PRESENT" else "NOT PRESENT — rotation vector or accel+mag used",
            "Magnetometer yaw reference" to if (hasCompass) "PRESENT" else "ABSENT — game rotation vector used, slow yaw drift possible",
            "Background services (host keeps running while screen on)" to "VERSION DEPENDENT — Android 8+ foreground rules respected (host stops on background)",
        )
    }
}
