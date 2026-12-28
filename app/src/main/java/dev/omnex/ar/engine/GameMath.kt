/*
 * OMNEX AR — engine math.
 * Pure Kotlin, zero Android imports, so every routine here is exercised by JVM unit tests.
 *
 * Conventions
 *  - World: right-handed, +X right, +Y up, -Z forward. Units are metres.
 *  - Quat: Hamilton product, stored (w, x, y, z), rotation maps camera/device space -> world.
 *  - Mat4: column-major float[16], matching OpenGL ES expectations.
 */
package dev.omnex.ar.engine

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)

    fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3): Vec3 = Vec3(
        y * o.z - z * o.y,
        z * o.x - x * o.z,
        x * o.y - y * o.x,
    )

    fun lengthSquared(): Float = dot(this)
    fun length(): Float = sqrt(lengthSquared())

    fun normalized(): Vec3 {
        val l = length()
        return if (l < 1e-6f) Vec3(0f, 0f, -1f) else Vec3(x / l, y / l, z / l)
    }

    fun lerp(o: Vec3, t: Float): Vec3 =
        Vec3(x + (o.x - x) * t, y + (o.y - y) * t, z + (o.z - z) * t)

    /** Horizontal distance, the only distance a floor-bound laser tag player cares about. */
    fun distanceXZ(o: Vec3): Float {
        val dx = x - o.x
        val dz = z - o.z
        return sqrt(dx * dx + dz * dz)
    }

    /** Compass bearing in degrees, 0 = -Z (forward), increasing clockwise (towards +X). */
    fun bearingDegrees(): Float = Math.toDegrees(kotlin.math.atan2(x.toDouble(), -z.toDouble())).toFloat()

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        val UP = Vec3(0f, 1f, 0f)
        val FORWARD = Vec3(0f, 0f, -1f)
        fun of(x: Double, y: Double, z: Double) = Vec3(x.toFloat(), y.toFloat(), z.toFloat())
    }
}

/** Unit quaternion, (w, x, y, z). */
data class Quat(val w: Float, val x: Float, val y: Float, val z: Float) {
    fun normalized(): Quat {
        val n = sqrt(w * w + x * x + y * y + z * z)
        return if (n < 1e-6f) IDENTITY else Quat(w / n, x / n, y / n, z / n)
    }

    operator fun times(o: Quat): Quat = Quat(
        w * o.w - x * o.x - y * o.y - z * o.z,
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
    )

    fun conjugate() = Quat(w, -x, -y, -z)

    /** Camera/device forward axis (-Z) expressed in world space. */
    fun forward(): Vec3 = rotate(Vec3.FORWARD)

    fun up(): Vec3 = rotate(Vec3.UP)

    fun rotate(v: Vec3): Vec3 {
        // v' = q * (v,0) * q^-1, expanded without allocating quaternions.
        val nx = y * v.z - z * v.y + w * v.x
        val ny = z * v.x - x * v.z + w * v.y
        val nz = x * v.y - y * v.x + w * v.z
        val nw = -x * v.x - y * v.y - z * v.z
        return Vec3(
            nx * w + nw * -x + ny * -z - nz * -y,
            ny * w + nw * -y + nz * -x - nx * -z,
            nz * w + nw * -z + nx * -y - ny * -x,
        )
    }

    /** Row-major 3x3 rotation matrix into out[0..8]. */
    fun toRotationMatrix(out: FloatArray) {
        val ww = w * w
        val xx = x * x
        val yy = y * y
        val zz = z * z
        out[0] = 1f - 2f * (yy + zz)
        out[1] = 2f * (x * y - w * z)
        out[2] = 2f * (x * z + w * y)
        out[3] = 2f * (x * y + w * z)
        out[4] = 1f - 2f * (xx + zz)
        out[5] = 2f * (y * z - w * x)
        out[6] = 2f * (x * z - w * y)
        out[7] = 2f * (y * z + w * x)
        out[8] = 1f - 2f * (xx + yy)
    }

    companion object {
        val IDENTITY = Quat(1f, 0f, 0f, 0f)

        fun fromAxisAngle(axis: Vec3, degrees: Float): Quat {
            val a = axis.normalized()
            val half = Math.toRadians(degrees.toDouble() / 2.0)
            val s = sin(half).toFloat()
            return Quat(cos(half).toFloat(), a.x * s, a.y * s, a.z * s)
        }

        /** Builds a quaternion from a row-major 3x3 rotation matrix (out[0..8]). */
        fun fromRotationMatrix(m: FloatArray, offset: Int = 0): Quat {
            val m00 = m[offset]
            val m01 = m[offset + 1]
            val m02 = m[offset + 2]
            val m10 = m[offset + 3]
            val m11 = m[offset + 4]
            val m12 = m[offset + 5]
            val m20 = m[offset + 6]
            val m21 = m[offset + 7]
            val m22 = m[offset + 8]
            val trace = m00 + m11 + m22
            val q = if (trace > 0f) {
                val s = sqrt(trace + 1f) * 2f
                Quat(0.25f * s, (m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s)
            } else if (m00 > m11 && m00 > m22) {
                val s = sqrt(1f + m00 - m11 - m22) * 2f
                Quat((m21 - m12) / s, 0.25f * s, (m01 + m10) / s, (m02 + m20) / s)
            } else if (m11 > m22) {
                val s = sqrt(1f + m11 - m00 - m22) * 2f
                Quat((m02 - m20) / s, (m01 + m10) / s, 0.25f * s, (m12 + m21) / s)
            } else {
                val s = sqrt(1f + m22 - m00 - m11) * 2f
                Quat((m10 - m01) / s, (m02 + m20) / s, (m12 + m21) / s, 0.25f * s)
            }
            return q.normalized()
        }

        fun slerp(a: Quat, b: Quat, t: Float): Quat {
            var cosTheta = a.w * b.w + a.x * b.x + a.y * b.y + a.z * b.z
            var target = b
            if (cosTheta < 0f) {
                cosTheta = -cosTheta
                target = Quat(-b.w, -b.x, -b.y, -b.z)
            }
            if (cosTheta > 0.9995f) {
                return Quat(
                    a.w + (target.w - a.w) * t,
                    a.x + (target.x - a.x) * t,
                    a.y + (target.y - a.y) * t,
                    a.z + (target.z - a.z) * t,
                ).normalized()
            }
            val theta = kotlin.math.acos(cosTheta)
            val sinTheta = sin(theta)
            val wa = sin((1f - t) * theta) / sinTheta
            val wb = sin(t * theta) / sinTheta
            return Quat(
                a.w * wa + target.w * wb,
                a.x * wa + target.x * wb,
                a.y * wa + target.y * wb,
                a.z * wa + target.z * wb,
            ).normalized()
        }
    }
}

/** A camera pose: orientation maps device axes to world axes; position is in world metres. */
data class Pose(val rotation: Quat, val position: Vec3) {
    fun transformedForward(): Vec3 = rotation.forward()

    companion object {
        val ORIGIN = Pose(Quat.IDENTITY, Vec3.ZERO)
    }
}

object Mat4 {
    const val SIZE = 16

    fun identity(out: FloatArray) {
        for (i in 0 until SIZE) out[i] = 0f
        out[0] = 1f
        out[5] = 1f
        out[10] = 1f
        out[15] = 1f
    }

    fun copy(out: FloatArray, src: FloatArray) {
        System.arraycopy(src, 0, out, 0, SIZE)
    }

    /** out = a * b (column-major). out must not alias a or b. */
    fun multiply(out: FloatArray, a: FloatArray, b: FloatArray) {
        for (c in 0 until 4) {
            val b0 = b[c * 4]
            val b1 = b[c * 4 + 1]
            val b2 = b[c * 4 + 2]
            val b3 = b[c * 4 + 3]
            out[c * 4] = a[0] * b0 + a[4] * b1 + a[8] * b2 + a[12] * b3
            out[c * 4 + 1] = a[1] * b0 + a[5] * b1 + a[9] * b2 + a[13] * b3
            out[c * 4 + 2] = a[2] * b0 + a[6] * b1 + a[10] * b2 + a[14] * b3
            out[c * 4 + 3] = a[3] * b0 + a[7] * b1 + a[11] * b2 + a[15] * b3
        }
    }

    fun perspective(out: FloatArray, fovYDegrees: Float, aspect: Float, near: Float, far: Float) {
        val f = 1f / kotlin.math.tan(Math.toRadians(fovYDegrees.toDouble() / 2.0)).toFloat()
        for (i in 0 until SIZE) out[i] = 0f
        out[0] = f / (if (aspect <= 0f) 1f else aspect)
        out[5] = f
        out[10] = (far + near) / (near - far)
        out[11] = -1f
        out[14] = 2f * far * near / (near - far)
    }

    /** View matrix from a camera pose (inverse of the camera-to-world rigid transform). */
    fun view(out: FloatArray, pose: Pose) {
        val r = FloatArray(9)
        pose.rotation.normalized().toRotationMatrix(r)
        for (i in 0 until SIZE) out[i] = 0f
        // view3x3 = R^T
        out[0] = r[0]; out[1] = r[3]; out[2] = r[6]
        out[4] = r[1]; out[5] = r[4]; out[6] = r[7]
        out[8] = r[2]; out[9] = r[5]; out[10] = r[8]
        val p = pose.position
        out[12] = -(out[0] * p.x + out[4] * p.y + out[8] * p.z)
        out[13] = -(out[1] * p.x + out[5] * p.y + out[9] * p.z)
        out[14] = -(out[2] * p.x + out[6] * p.y + out[10] * p.z)
        out[15] = 1f
    }

    /** Model matrix: translation * yaw rotation * uniform scale. */
    fun model(out: FloatArray, position: Vec3, yawDegrees: Float, scale: Float) {
        val yaw = Math.toRadians(yawDegrees.toDouble())
        val c = cos(yaw).toFloat() * scale
        val s = sin(yaw).toFloat() * scale
        for (i in 0 until SIZE) out[i] = 0f
        out[0] = c
        out[2] = -s
        out[5] = scale
        out[8] = s
        out[10] = c
        out[12] = position.x
        out[13] = position.y
        out[14] = position.z
        out[15] = 1f
    }

    fun transform(out4: FloatArray, m: FloatArray, v: Vec3) {
        out4[0] = m[0] * v.x + m[4] * v.y + m[8] * v.z + m[12]
        out4[1] = m[1] * v.x + m[5] * v.y + m[9] * v.z + m[13]
        out4[2] = m[2] * v.x + m[6] * v.y + m[10] * v.z + m[14]
        out4[3] = m[3] * v.x + m[7] * v.y + m[11] * v.z + m[15]
    }
}

/** Ray/sphere intersection used by hit detection and the aim assist probe. */
object Raycast {

    /**
     * Returns the distance along [dir] (normalised inside) to the first hit on the sphere,
     * or -1 when the ray misses.
     */
    fun sphere(origin: Vec3, dir: Vec3, center: Vec3, radius: Float): Float {
        val d = dir.normalized()
        val oc = origin - center
        val b = oc.dot(d)
        val c = oc.lengthSquared() - radius * radius
        val disc = b * b - c
        if (disc < 0f) return -1f
        val sq = sqrt(disc)
        val t0 = -b - sq
        if (t0 >= 0f) return t0
        val t1 = -b + sq
        return if (t1 >= 0f) t1 else -1f
    }

    /**
     * Capsule-cast approximation of a standing player: torso sphere at chest height and a
     * head sphere. Returns null on a miss, otherwise distance + head flag.
     */
    fun player(origin: Vec3, dir: Vec3, feet: Vec3, chestRadius: Float = 0.42f, headRadius: Float = 0.18f): Hit? {
        val chest = Vec3(feet.x, feet.y + 1.05f, feet.z)
        val head = Vec3(feet.x, feet.y + 1.62f, feet.z)
        val headT = sphere(origin, dir, head, headRadius)
        val chestT = sphere(origin, dir, chest, chestRadius)
        return when {
            headT >= 0f && (chestT < 0f || headT <= chestT) -> Hit(headT, head = true)
            chestT >= 0f -> Hit(chestT, head = false)
            else -> null
        }
    }

    data class Hit(val distance: Float, val head: Boolean)
}

/** Small deterministic PRNG so bot behaviour and tests are reproducible per match seed. */
class Rng(seed: Long) {
    private var state = if (seed == 0L) 0x9E3779B97F4A7C15UL else seed.toULong()

    fun nextULong(): ULong {
        state = state xor (state shl 13)
        state = state xor (state shr 7)
        state = state xor (state shl 17)
        return state
    }

    fun nextFloat(): Float = (nextULong() shr 40).toFloat() / (1 shl 24).toFloat()

    fun range(min: Float, max: Float): Float = min + (max - min) * nextFloat()

    fun nextInt(bound: Int): Int = if (bound <= 0) 0 else (nextULong() % bound.toULong()).toInt()

    fun unitVectorOnCircle(): Vec3 {
        val a = range(0f, (2 * Math.PI).toFloat())
        return Vec3(cos(a), 0f, sin(a))
    }
}

/** Wraps an angle into (-180, 180]. */
fun normalizeDegrees(deg: Float): Float {
    var d = deg % 360f
    if (d > 180f) d -= 360f
    if (d <= -180f) d += 360f
    return d
}

/** Shortest signed angular delta from a to b, in degrees. */
fun deltaDegrees(a: Float, b: Float): Float = normalizeDegrees(b - a)

/** Rounds to the nearest `step`; keeps camera jitter out of audio/vibration triggers. */
fun quantize(value: Float, step: Float): Float = if (step <= 0f) value else kotlin.math.round(value / step) * step

internal fun approxEquals(a: Vec3, b: Vec3, eps: Float = 1e-3f): Boolean =
    abs(a.x - b.x) < eps && abs(a.y - b.y) < eps && abs(a.z - b.z) < eps
