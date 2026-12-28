/*
 * OMNEX AR — Camera2 controller.
 *
 * Feeds a SurfaceTexture for the GL preview and, when the device supports PRIV + YUV output
 * together, a private thumbnail ImageReader that drives the MotionDetector. Handles the
 * preview-only degradation path because a handful of API 24 devices reject the combined
 * stream configuration and a crash there would be a first-run failure on exactly the
 * cheapest hardware this app is meant to support.
 */
package dev.omnex.ar.camera

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import dev.omnex.ar.vision.CameraIntrinsics
import dev.omnex.ar.vision.MotionDetector
import java.util.concurrent.atomic.AtomicBoolean

class CameraController(
    private val context: Context,
    private val onEvent: (String) -> Unit,
    private val onLumaFrame: ((ByteArray, Int, Int, CameraIntrinsics) -> Unit)? = null,
) {
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var surfaceTexture: SurfaceTexture? = null

    var cameraId: String = ""
        private set
    var sensorOrientation: Int = 90
        private set
    var previewSize: Size = Size(1280, 720)
        private set
    var analysisEnabled: Boolean = false
        private set

    val motionDetector = MotionDetector()

    @Volatile var lastMotion: MotionDetector.Motion = MotionDetector.Motion(0f, 0f, 0f, 0f, false)
        private set

    @Volatile var isOpen: Boolean = false
        private set

    private val closing = AtomicBoolean(false)
    private var lumaScratch: ByteArray = ByteArray(0)
    private var analyzedFrames = 0
    private var analysisIntrinsics = CameraIntrinsics(1.0, 1.0, ANALYSIS_WIDTH / 2.0, ANALYSIS_HEIGHT / 2.0)

    /**
     * Opens the first back-facing camera and streams to [texture].
     * Must be called after the GL texture exists and the CAMERA permission is granted.
     */
    fun open(texture: SurfaceTexture, requestedWidth: Int, requestedHeight: Int): Boolean {
        if (isOpen) return true
        closing.set(false)
        return try {
            cameraId = pickCamera()
            if (cameraId.isEmpty()) {
                onEvent("no camera available")
                return false
            }
            val chars = manager.getCameraCharacteristics(cameraId)
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            previewSize = pickPreviewSize(chars, requestedWidth, requestedHeight)
            analysisIntrinsics = readAnalysisIntrinsics(chars)

            val ht = HandlerThread("lw-camera").also { it.start() }
            thread = ht
            handler = Handler(ht.looper)

            surfaceTexture = texture
            texture.setDefaultBufferSize(previewSize.width, previewSize.height)

            analysisEnabled = try {
                reader = ImageReader.newInstance(ANALYSIS_WIDTH, ANALYSIS_HEIGHT, ImageFormat.YUV_420_888, 2)
                reader?.setOnImageAvailableListener({ r -> consumeImage(r) }, handler)
                true
            } catch (_: Throwable) {
                false
            }

            manager.openCamera(cameraId, stateCallback, handler)
            true
        } catch (e: SecurityException) {
            onEvent("camera permission denied")
            false
        } catch (e: Exception) {
            onEvent("camera open failed: ${e.message}")
            false
        }
    }

    fun close() {
        closing.set(true)
        isOpen = false
        try {
            session?.close()
        } catch (_: Throwable) {
        }
        session = null
        try {
            device?.close()
        } catch (_: Throwable) {
        }
        device = null
        try {
            reader?.close()
        } catch (_: Throwable) {
        }
        reader = null
        thread?.quitSafely()
        thread = null
        handler = null
        surfaceTexture = null
        motionDetector.reset()
    }

    private val stateCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            if (closing.get()) {
                camera.close()
                return
            }
            device = camera
            createSession(camera, includeAnalysis = analysisEnabled)
        }

        override fun onDisconnected(camera: CameraDevice) {
            onEvent("camera disconnected")
            camera.close()
            if (device === camera) device = null
            isOpen = false
        }

        override fun onError(camera: CameraDevice, error: Int) {
            onEvent("camera error $error")
            camera.close()
            if (device === camera) device = null
            isOpen = false
        }
    }

    private fun createSession(camera: CameraDevice, includeAnalysis: Boolean) {
        val texture = surfaceTexture ?: return
        val previewSurface = Surface(texture)
        val surfaces = ArrayList<Surface>(2).apply {
            add(previewSurface)
            if (includeAnalysis) reader?.let { add(it.surface) }
        }
        try {
            @Suppress("DEPRECATION")
            camera.createCaptureSession(surfaces, sessionCallback, handler)
        } catch (e: Exception) {
            if (includeAnalysis) {
                // Degrade: preview only.
                analysisEnabled = false
                cleanupReader()
                createSession(camera, includeAnalysis = false)
            } else {
                onEvent("session create failed: ${e.message}")
            }
        }
    }

    private fun cleanupReader() {
        try {
            reader?.close()
        } catch (_: Throwable) {
        }
        reader = null
    }

    private val sessionCallback = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(captureSession: CameraCaptureSession) {
            val camera = device ?: return
            session = captureSession
            try {
                val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(surfaceTexture?.let { Surface(it) } ?: return)
                    if (analysisEnabled) reader?.let { addTarget(it.surface) }
                    // Continuous video AF keeps the arena in focus without a tap-to-focus pass.
                    set(
                        CaptureRequest.CONTROL_AF_MODE,
                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO,
                    )
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                }
                captureSession.setRepeatingRequest(request.build(), null, handler)
                isOpen = true
                onEvent("camera streaming ${previewSize.width}x${previewSize.height} (analysis=$analysisEnabled)")
            } catch (e: Exception) {
                onEvent("repeat request failed: ${e.message}")
            }
        }

        override fun onConfigureFailed(captureSession: CameraCaptureSession) {
            if (analysisEnabled) {
                analysisEnabled = false
                cleanupReader()
                device?.let { createSession(it, includeAnalysis = false) }
            } else {
                onEvent("camera session configuration failed")
            }
        }
    }

    private fun consumeImage(reader: ImageReader) {
        val image: Image = try {
            reader.acquireLatestImage()
        } catch (_: Throwable) {
            return
        } ?: return
        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val width = image.width
            val height = image.height
            val needed = width * height
            if (lumaScratch.size != needed) lumaScratch = ByteArray(needed)
            buffer.rewind()
            if (pixelStride == 1 && rowStride == width) {
                buffer.get(lumaScratch, 0, needed.coerceAtMost(buffer.remaining()))
            } else {
                val rowBytes = ByteArray(rowStride)
                var y = 0
                while (y < height && buffer.remaining() > 0) {
                    val toRead = rowStride.coerceAtMost(buffer.remaining())
                    buffer.get(rowBytes, 0, toRead)
                    for (x in 0 until width) {
                        val idx = x * pixelStride
                        if (idx < toRead) lumaScratch[y * width + x] = rowBytes[idx]
                    }
                    y++
                }
            }
            lastMotion = motionDetector.process(lumaScratch, width, height)
            analyzedFrames++
            if (analyzedFrames % MARKER_FRAME_INTERVAL == 0) {
                // submitLumaFrame copies immediately before this reusable scratch is overwritten.
                onLumaFrame?.invoke(lumaScratch, width, height, analysisIntrinsics)
            }
        } catch (_: Throwable) {
            // A single corrupt frame must never take the camera thread down.
        } finally {
            try {
                image.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun pickCamera(): String {
        val ids = manager.cameraIdList
        for (id in ids) {
            val chars = manager.getCameraCharacteristics(id)
            if (chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) return id
        }
        return ids.firstOrNull() ?: ""
    }

    private fun pickPreviewSize(chars: CameraCharacteristics, wantW: Int, wantH: Int): Size {
        val map: StreamConfigurationMap? = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(SurfaceTexture::class.java).orEmpty()
        if (sizes.isEmpty()) return Size(1280, 720)
        val targetAspect = wantW.toFloat() / wantH.coerceAtLeast(1)
        val targetArea = wantW.toLong() * wantH
        val candidates = sizes.filter { it.width <= 1920 && it.height <= 1080 }
        val pool = if (candidates.isNotEmpty()) candidates else sizes.toList()
        return pool.minByOrNull { size ->
            val aspectDiff = kotlin.math.abs(size.width.toFloat() / size.height - targetAspect)
            val areaDiff = kotlin.math.abs(size.width.toLong() * size.height - targetArea).toFloat() / targetArea
            aspectDiff * 2f + areaDiff
        } ?: pool[0]
    }

    private fun readAnalysisIntrinsics(chars: CameraCharacteristics): CameraIntrinsics {
        val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val intrinsics = if (android.os.Build.VERSION.SDK_INT >= 28) {
            chars.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
        } else {
            null
        }
        if (active != null && intrinsics != null && intrinsics.size >= 4 &&
            active.width() > 0 && active.height() > 0
        ) {
            val sx = ANALYSIS_WIDTH.toDouble() / active.width()
            val sy = ANALYSIS_HEIGHT.toDouble() / active.height()
            return CameraIntrinsics(
                fx = intrinsics[0] * sx,
                fy = intrinsics[1] * sy,
                cx = intrinsics[2] * sx,
                cy = intrinsics[3] * sy,
            )
        }

        // API 24–27: approximate from physical sensor size and focal length; report this
        // limitation in diagnostics rather than pretending the device supplied calibration.
        val focalMm = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull()?.toDouble()
        val sensorMm = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val fx = if (focalMm != null && sensorMm != null && sensorMm.width > 0f) {
            focalMm / sensorMm.width * ANALYSIS_WIDTH
        } else {
            ANALYSIS_WIDTH * 0.92
        }
        val fy = if (focalMm != null && sensorMm != null && sensorMm.height > 0f) {
            focalMm / sensorMm.height * ANALYSIS_HEIGHT
        } else {
            ANALYSIS_HEIGHT * 0.92
        }
        return CameraIntrinsics(fx, fy, ANALYSIS_WIDTH / 2.0, ANALYSIS_HEIGHT / 2.0)
    }

    companion object {
        private const val ANALYSIS_WIDTH = 320
        private const val ANALYSIS_HEIGHT = 240
        private const val MARKER_FRAME_INTERVAL = 2
    }
}
