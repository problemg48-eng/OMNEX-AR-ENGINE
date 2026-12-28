/*
 * OMNEX marker pose: Camera2 luma -> OpenCV ArUco -> calibrated square pose.
 * API 24 baseline; all processing is local and the detector owns/release its native Mats.
 */
package dev.omnex.ar.vision

import dev.omnex.ar.engine.Pose
import dev.omnex.ar.engine.Quat
import dev.omnex.ar.engine.Vec3
import org.opencv.android.OpenCVLoader
import org.opencv.calib3d.Calib3d
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfPoint2f
import org.opencv.core.MatOfPoint3f
import org.opencv.core.Point
import org.opencv.core.Point3
import org.opencv.objdetect.ArucoDetector
import org.opencv.objdetect.DetectorParameters
import org.opencv.objdetect.Objdetect
import kotlin.math.sqrt

data class CameraIntrinsics(
    val fx: Double,
    val fy: Double,
    val cx: Double,
    val cy: Double,
)

data class MarkerObservation(
    val id: Int,
    /** Camera pose in the detected marker's right/up/out world frame. */
    val cameraPose: Pose,
    val confidence: Float,
    val reprojectionErrorPx: Float,
    val perimeterPx: Float,
    val capturedAtNanos: Long,
)

/**
 * Single-marker, metric pose tracking. A printed 4x4-50 ArUco tag is the world anchor;
 * translation is metric when [markerSideMeters] is measured accurately. This is marker-
 * relative tracking, not persistent SLAM or marker-free world tracking.
 */
class ArucoMarkerTracker(
    private val markerSideMeters: Float = 0.16f,
    private val minimumPerimeterPx: Float = 38f,
    private val maximumReprojectionErrorPx: Float = 5.5f,
) : AutoCloseable {
    private val initialized = runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
    private val detector = if (initialized) {
        runCatching {
            val parameters = DetectorParameters().apply {
                set_cornerRefinementMethod(Objdetect.CORNER_REFINE_SUBPIX)
                set_adaptiveThreshWinSizeMin(3)
                set_adaptiveThreshWinSizeMax(23)
                set_adaptiveThreshWinSizeStep(10)
                set_minMarkerPerimeterRate(0.045)
                set_maxMarkerPerimeterRate(4.0)
            }
            ArucoDetector(Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50), parameters)
        }.getOrNull()
    } else {
        null
    }
    private val gray = Mat()
    private val cameraMatrix = Mat(3, 3, CvType.CV_64FC1)
    private val distortion = MatOfDouble()
    private val objectPoints = MatOfPoint3f(
        Point3(-markerSideMeters / 2.0, markerSideMeters / 2.0, 0.0),
        Point3(markerSideMeters / 2.0, markerSideMeters / 2.0, 0.0),
        Point3(markerSideMeters / 2.0, -markerSideMeters / 2.0, 0.0),
        Point3(-markerSideMeters / 2.0, -markerSideMeters / 2.0, 0.0),
    )

    val isAvailable: Boolean get() = detector != null

    @Synchronized
    fun detect(
        luma: ByteArray,
        width: Int,
        height: Int,
        intrinsics: CameraIntrinsics,
        capturedAtNanos: Long = System.nanoTime(),
    ): MarkerObservation? {
        val activeDetector = detector ?: return null
        if (width < 32 || height < 32 || luma.size < width * height) return null
        if (intrinsics.fx <= 0.0 || intrinsics.fy <= 0.0) return null

        gray.create(height, width, CvType.CV_8UC1)
        gray.put(0, 0, luma, 0, width * height)
        cameraMatrix.put(
            0,
            0,
            *doubleArrayOf(
                intrinsics.fx, 0.0, intrinsics.cx,
                0.0, intrinsics.fy, intrinsics.cy,
                0.0, 0.0, 1.0,
            ),
        )

        val corners = ArrayList<Mat>()
        val ids = Mat()
        val rejected = ArrayList<Mat>()
        try {
            activeDetector.detectMarkers(gray, corners, ids, rejected)
            if (corners.isEmpty() || ids.empty()) return null

            var best: MarkerObservation? = null
            for (index in corners.indices) {
                val pixelCorners = FloatArray(8)
                if (corners[index].get(0, 0, pixelCorners) != pixelCorners.size) continue
                val perimeter = perimeter(pixelCorners)
                if (perimeter < minimumPerimeterPx) continue

                val imagePoints = MatOfPoint2f(
                    Point(pixelCorners[0].toDouble(), pixelCorners[1].toDouble()),
                    Point(pixelCorners[2].toDouble(), pixelCorners[3].toDouble()),
                    Point(pixelCorners[4].toDouble(), pixelCorners[5].toDouble()),
                    Point(pixelCorners[6].toDouble(), pixelCorners[7].toDouble()),
                )
                val rotationVector = Mat()
                val translationVector = Mat()
                val rotation = Mat()
                val reprojected = MatOfPoint2f()
                try {
                    val solved = Calib3d.solvePnP(
                        objectPoints,
                        imagePoints,
                        cameraMatrix,
                        distortion,
                        rotationVector,
                        translationVector,
                        false,
                        Calib3d.SOLVEPNP_IPPE_SQUARE,
                    )
                    if (!solved) continue

                    Calib3d.projectPoints(
                        objectPoints,
                        rotationVector,
                        translationVector,
                        cameraMatrix,
                        distortion,
                        reprojected,
                    )
                    val error = rmsReprojection(imagePoints.toArray(), reprojected.toArray())
                    if (!error.isFinite() || error > maximumReprojectionErrorPx) continue

                    Calib3d.Rodrigues(rotationVector, rotation)
                    val r = DoubleArray(9)
                    val t = DoubleArray(3)
                    if (rotation.get(0, 0, r) != 9 || translationVector.get(0, 0, t) != 3) continue

                    // R maps marker coordinates into OpenCV camera coordinates. Invert it,
                    // then map camera (right,down,forward) to engine (right,up,back).
                    val engineCameraToMarker = floatArrayOf(
                        r[0].toFloat(), -r[3].toFloat(), -r[6].toFloat(),
                        r[1].toFloat(), -r[4].toFloat(), -r[7].toFloat(),
                        r[2].toFloat(), -r[5].toFloat(), -r[8].toFloat(),
                    )
                    val cameraPosition = Vec3(
                        -(r[0] * t[0] + r[3] * t[1] + r[6] * t[2]).toFloat(),
                        -(r[1] * t[0] + r[4] * t[1] + r[7] * t[2]).toFloat(),
                        -(r[2] * t[0] + r[5] * t[1] + r[8] * t[2]).toFloat(),
                    )
                    val confidence = (1f - error / maximumReprojectionErrorPx).coerceIn(0f, 1f)
                    val idValue = IntArray(1)
                    if (ids.get(index, 0, idValue) != 1) continue
                    val observation = MarkerObservation(
                        id = idValue[0],
                        cameraPose = Pose(Quat.fromRotationMatrix(engineCameraToMarker), cameraPosition),
                        confidence = confidence,
                        reprojectionErrorPx = error,
                        perimeterPx = perimeter,
                        capturedAtNanos = capturedAtNanos,
                    )
                    if (best == null || observation.confidence > best.confidence) best = observation
                } finally {
                    imagePoints.release()
                    rotationVector.release()
                    translationVector.release()
                    rotation.release()
                    reprojected.release()
                }
            }
            return best
        } finally {
            corners.forEach { it.release() }
            rejected.forEach { it.release() }
            ids.release()
        }
    }

    private fun perimeter(points: FloatArray): Float {
        var total = 0f
        for (i in 0..3) {
            val a = i * 2
            val b = ((i + 1) % 4) * 2
            val dx = points[a] - points[b]
            val dy = points[a + 1] - points[b + 1]
            total += kotlin.math.sqrt(dx * dx + dy * dy)
        }
        return total
    }

    private fun rmsReprojection(actual: Array<Point>, estimated: Array<Point>): Float {
        if (actual.size != 4 || estimated.size != 4) return Float.POSITIVE_INFINITY
        var sum = 0.0
        for (i in actual.indices) {
            val dx = actual[i].x - estimated[i].x
            val dy = actual[i].y - estimated[i].y
            sum += dx * dx + dy * dy
        }
        return sqrt(sum / actual.size).toFloat()
    }

    @Synchronized
    override fun close() {
        gray.release()
        cameraMatrix.release()
        distortion.release()
        objectPoints.release()
    }
}
