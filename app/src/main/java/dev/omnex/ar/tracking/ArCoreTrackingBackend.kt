/*
 * OMNEX AR — ARCore tracking backend (optional 6DoF).
 *
 * Only used when ARCore is installed and the device reports support. The backend is bound to
 * the GL camera texture the renderer creates, feeds ARCore's camera pose + projection into the
 * shared TrackingBackend contract and exports background texture coordinates for the camera
 * image quad.
 */
package dev.omnex.ar.tracking

import android.app.Activity
import android.content.Context
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.AnchorNotSupportedForHostingException
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.CloudAnchorsNotConfiguredException
import com.google.ar.core.exceptions.DeadlineExceededException
import com.google.ar.core.exceptions.FatalException
import com.google.ar.core.exceptions.GooglePlayServicesLocationLibraryNotLinkedException
import com.google.ar.core.exceptions.MissingGlContextException
import com.google.ar.core.exceptions.NotTrackingException
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.ar.core.exceptions.ResourceExhaustedException
import com.google.ar.core.exceptions.SessionNotPausedException
import com.google.ar.core.exceptions.SessionUnsupportedException
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import dev.omnex.ar.engine.Mat4
import dev.omnex.ar.engine.Pose
import dev.omnex.ar.engine.Quat
import dev.omnex.ar.engine.Vec3

object ArCoreSupport {
    /** Non-transient, supported check. Call from a background thread or after warm-up. */
    fun isSupported(context: Context): Boolean {
        return try {
            val availability = ArCoreApk.getInstance().checkAvailability(context)
            !availability.isTransient && availability.isSupported
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Triggers the Play Store install flow when ARCore is missing.
     * Returns true when installation was requested (caller retries on the next onResume).
     */
    fun requestInstall(activity: Activity, userRequestedInstall: Boolean): Boolean {
        return try {
            when (ArCoreApk.getInstance().requestInstall(activity, userRequestedInstall)) {
                ArCoreApk.InstallStatus.INSTALL_REQUESTED -> true
                ArCoreApk.InstallStatus.INSTALLED -> false
                else -> false
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun describe(context: Context): String {
        return try {
            val a = ArCoreApk.getInstance().checkAvailability(context)
            "arcore(type=${a.name}, supported=${a.isSupported}, transient=${a.isTransient})"
        } catch (t: Throwable) {
            "arcore(unavailable: ${t.javaClass.simpleName})"
        }
    }
}

class ArCoreTrackingBackend(
    private val context: Context,
    private val cameraTextureName: Int,
) : TrackingBackend {

    override val kind = TrackingKind.ARCORE
    override val supportsPositional = true

    private var session: Session? = null
    private var lastFrame: Frame? = null

    @Volatile private var tracking = false
    @Volatile private var currentPose: Pose = Pose.ORIGIN
    @Volatile private var failure: String? = null
    @Volatile private var statusDetail: String = "NOT STARTED"
    @Volatile private var displayRotation: Int = 0
    @Volatile private var viewportWidth: Int = 1
    @Volatile private var viewportHeight: Int = 1
    @Volatile private var started = false

    override val isReady: Boolean get() = tracking && started

    /** True after a fatal backend failure; GameActivity falls back to the sensor backend. */
    val failed: Boolean get() = failure != null

    fun setDisplay(rotation: Int, width: Int, height: Int) {
        displayRotation = rotation
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
    }

    override fun start() {
        if (started) return
        try {
            val s = Session(context)
            s.setCameraTextureName(cameraTextureName)
            val config = Config(s).apply {
                setUpdateMode(Config.UpdateMode.LATEST_CAMERA_IMAGE)
                setPlaneFindingMode(Config.PlaneFindingMode.DISABLED)
                setDepthMode(Config.DepthMode.DISABLED)
                setLightEstimationMode(Config.LightEstimationMode.DISABLED)
                setFocusMode(Config.FocusMode.AUTO)
                setCloudAnchorMode(Config.CloudAnchorMode.DISABLED)
            }
            s.configure(config)
            s.resume()
            session = s
            started = true
            failure = null
            statusDetail = "INITIALIZING"
        } catch (e: UnavailableArcoreNotInstalledException) {
            fail("ARCore not installed")
        } catch (e: UnavailableUserDeclinedInstallationException) {
            fail("ARCore install declined")
        } catch (e: UnavailableApkTooOldException) {
            fail("ARCore too old")
        } catch (e: UnavailableSdkTooOldException) {
            fail("ARCore SDK too old")
        } catch (e: UnavailableDeviceNotCompatibleException) {
            fail("device not ARCore compatible")
        } catch (e: CameraNotAvailableException) {
            fail("camera unavailable")
        } catch (e: SecurityException) {
            fail("camera permission missing")
        } catch (e: SessionUnsupportedException) {
            fail("ARCore session unsupported")
        } catch (e: FatalException) {
            fail("ARCore fatal: ${e.message}")
        } catch (t: Throwable) {
            fail("ARCore start failed: ${t.javaClass.simpleName}")
        }
    }

    private fun fail(reason: String) {
        failure = reason
        statusDetail = "FAILED: $reason"
        tracking = false
        started = false
        try {
            session?.close()
        } catch (_: Throwable) {
        }
        session = null
    }

    override fun stop() {
        started = false
        tracking = false
        lastFrame = null
        try {
            session?.pause()
        } catch (_: Throwable) {
        }
        try {
            session?.close()
        } catch (_: Throwable) {
        }
        session = null
    }

    override fun update(dtSeconds: Float) {
        val s = session ?: return
        try {
            s.setDisplayGeometry(displayRotation, viewportWidth, viewportHeight)
            val frame = s.update()
            lastFrame = frame
            val camera = frame.camera
            tracking = camera.trackingState == TrackingState.TRACKING
            statusDetail = when (camera.trackingState) {
                TrackingState.TRACKING -> "TRACKING"
                TrackingState.PAUSED -> "PAUSED: ${camera.trackingFailureReason}"
                else -> "STOPPED"
            }
            if (tracking) {
                val translation = FloatArray(3)
                camera.pose.getTranslation(translation, 0)
                val quaternion = FloatArray(4)
                camera.pose.getRotationQuaternion(quaternion, 0)
                // ARCore: [x, y, z, w]; game Quat: (w, x, y, z)
                currentPose = Pose(
                    rotation = Quat(quaternion[3], quaternion[0], quaternion[1], quaternion[2]).normalized(),
                    position = Vec3(translation[0], translation[1], translation[2]),
                )
            }
        } catch (e: CameraNotAvailableException) {
            fail("camera lost: ${e.message}")
        } catch (e: DeadlineExceededException) {
            statusDetail = "DEADLINE"
        } catch (e: NotTrackingException) {
            tracking = false
        } catch (e: MissingGlContextException) {
            fail("GL context lost")
        } catch (e: SessionNotPausedException) {
            statusDetail = "SESSION STATE"
        } catch (e: ResourceExhaustedException) {
            statusDetail = "RESOURCE EXHAUSTED"
        } catch (e: SecurityException) {
            fail("camera permission revoked")
        } catch (t: Throwable) {
            statusDetail = "ERROR: ${t.javaClass.simpleName}"
        }
    }

    override fun pose(): Pose = currentPose

    override fun projectionMatrix(aspect: Float, out: FloatArray) {
        val frame = lastFrame
        val camera = frame?.camera
        if (camera != null) {
            camera.getProjectionMatrix(out, 0, 0.05f, 120f)
        } else {
            Mat4.perspective(out, 62f, aspect, 0.05f, 120f)
        }
    }

    /**
     * Fills out[0..7] with normalized texture coordinates for the four screen corners of the
     * background quad: (0,1) top-left, (1,1) top-right, (0,0) bottom-left, (1,0) bottom-right.
     * Returns false when no frame is available yet.
     */
    fun backgroundTextureCoordinates(out: FloatArray): Boolean {
        val frame = lastFrame ?: return false
        return try {
            val input = floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)
            frame.transformCoordinates2d(
                Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
                input,
                Coordinates2d.TEXTURE_NORMALIZED,
                out,
            )
            true
        } catch (_: Throwable) {
            false
        }
    }

    override fun statusLine(): String {
        val detail = failure?.let { "ARCore: $it" } ?: "ARCORE: $statusDetail"
        return "$detail · depth=${if (tracking) "ON" else "OFF"}"
    }
}
