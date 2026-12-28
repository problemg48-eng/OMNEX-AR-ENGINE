package dev.omnex.ar

import dev.omnex.ar.engine.Mat4
import dev.omnex.ar.engine.Pose
import dev.omnex.ar.engine.Quat
import dev.omnex.ar.engine.Raycast
import dev.omnex.ar.engine.Vec3
import dev.omnex.ar.engine.deltaDegrees
import dev.omnex.ar.engine.normalizeDegrees
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GameMathTest {

    @Test
    fun quaternionRoundTripsThroughRotationMatrix() {
        val q = Quat.fromAxisAngle(Vec3(0f, 1f, 0f), 37f) * Quat.fromAxisAngle(Vec3(1f, 0f, 0f), -12f)
        val m = FloatArray(9)
        q.toRotationMatrix(m)
        val back = Quat.fromRotationMatrix(m)
        // q and -q are the same rotation; compare rotation effect on a probe vector.
        val probe = Vec3(0.3f, -0.7f, 0.2f).normalized()
        val a = q.rotate(probe)
        val b = back.rotate(probe)
        assertEquals(a.x, b.x, 1e-4f)
        assertEquals(a.y, b.y, 1e-4f)
        assertEquals(a.z, b.z, 1e-4f)
    }

    @Test
    fun yaw90TurnsForwardTowardMinusX() {
        // Positive yaw about +Y rotates -Z toward -X (right-hand rule).
        val q = Quat.fromAxisAngle(Vec3(0f, 1f, 0f), 90f)
        val f = q.forward()
        assertEquals(-1f, f.x, 1e-4f)
        assertEquals(0f, f.z, 1e-4f)
    }

    @Test
    fun viewMatrixOfIdentityPoseIsIdentity() {
        val out = FloatArray(16)
        Mat4.view(out, Pose.ORIGIN)
        val identity = FloatArray(16)
        Mat4.identity(identity)
        for (i in 0 until 16) assertEquals("index $i", identity[i], out[i], 1e-5f)
    }

    @Test
    fun viewMatrixTranslatesCameraToOrigin() {
        // Camera at (5, 0, 0) looking -Z: world point (5, 0, -3) must land at (0, 0, -3) in view space.
        val out = FloatArray(16)
        Mat4.view(out, Pose(Quat.IDENTITY, Vec3(5f, 0f, 0f)))
        val p = FloatArray(4)
        Mat4.transform(p, out, Vec3(5f, 0f, -3f))
        assertEquals(0f, p[0], 1e-4f)
        assertEquals(0f, p[1], 1e-4f)
        assertEquals(-3f, p[2], 1e-4f)
        assertEquals(1f, p[3], 1e-4f)
    }

    @Test
    fun raySphereHitsAndMisses() {
        val origin = Vec3(0f, 0f, 0f)
        val hit = Raycast.sphere(origin, Vec3(0f, 0f, -1f), Vec3(0f, 0f, -5f), 1f)
        assertEquals(4f, hit, 1e-3f)
        val miss = Raycast.sphere(origin, Vec3(0f, 0f, -1f), Vec3(3f, 0f, -5f), 1f)
        assertEquals(-1f, miss, 1e-3f)
    }

    @Test
    fun playerCastPrefersHeadshotOverBody() {
        val origin = Vec3(0f, 1.62f, 0f)
        val dir = Vec3(0f, 0f, -1f)
        val hit = Raycast.player(origin, dir, Vec3(0f, 0f, -4f))
        assertNotNull(hit)
        assertTrue(hit!!.head)
        val body = Raycast.player(Vec3(0f, 1.05f, 0f), dir, Vec3(0f, 0f, -4f))
        assertNotNull(body)
        assertTrue(!body!!.head)
        assertNull(Raycast.player(Vec3(5f, 1f, 0f), dir, Vec3(0f, 0f, -4f)))
    }

    @Test
    fun angleWrappingHelpers() {
        assertEquals(170f, normalizeDegrees(-190f), 1e-3f)
        assertEquals(-170f, normalizeDegrees(190f), 1e-3f)
        assertEquals(10f, deltaDegrees(350f, 0f), 1e-3f)
        assertTrue(abs(Quat.slerp(Quat.IDENTITY, Quat.fromAxisAngle(Vec3.UP, 90f), 0.5f).forward().x - (-0.7071f)) < 0.01f)
    }
}
