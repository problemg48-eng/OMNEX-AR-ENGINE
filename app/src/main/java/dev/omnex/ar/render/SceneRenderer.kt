/*
 * OMNEX AR — OpenGL ES 2.0 scene renderer.
 *
 * ES 2.0 only: every API 24 handset advertises it, and nothing this game draws needs ES 3.
 * Frames are drawn in three passes: camera preview quad, additive beams, hologram entities.
 * All mutable state arrives through RenderState, written by the game thread and read here.
 */
package dev.omnex.ar.render

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import dev.omnex.ar.engine.Mat4
import dev.omnex.ar.engine.Quat
import dev.omnex.ar.engine.Team
import dev.omnex.ar.engine.Vec3
import dev.omnex.ar.tracking.ArCoreTrackingBackend
import dev.omnex.ar.tracking.TrackingBackend
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin

data class RenderPlayer(
    val id: String,
    val team: Team,
    val position: Vec3,
    val aim: Vec3,
    val health: Int,
    val alive: Boolean,
    val isLocal: Boolean,
)

data class RenderBeam(
    val from: Vec3,
    val to: Vec3,
    val team: Team,
    val ageMillis: Long,
    val ttlMillis: Long,
)

/** Shared frame state. Written by GameActivity, read by the GL thread. */
class RenderState {
    @Volatile var backend: TrackingBackend? = null
    @Volatile var players: List<RenderPlayer> = emptyList()
    @Volatile var beams: List<RenderBeam> = emptyList()
    @Volatile var arenaRadius: Float = 12f
    @Volatile var showArenaGrid: Boolean = true
    @Volatile var frameCounter: Long = 0L
}

class SceneRenderer(
    private val state: RenderState,
    private val onCameraTextureReady: (Int) -> Unit,
    private val onStatus: (String) -> Unit = {},
) : GLSurfaceView.Renderer {

    private var backgroundProgram = 0
    private var entityProgram = 0
    private var cameraTextureId = 0
    private var cameraSurfaceTexture: SurfaceTexture? = null

    private val viewMatrix = FloatArray(16)
    private val projMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val texMatrix = FloatArray(16)

    private var viewportWidth = 1
    private var viewportHeight = 1
    private var lastFrameNanos = 0L
    private var smoothed = HashMap<String, Vec3>()
    private var fpsAccum = 0
    private var fpsLastNanos = 0L
    private var reportedFps = 0

    private lateinit var quadBuffer: FloatBuffer
    private lateinit var quadUvBuffer: FloatBuffer
    private lateinit var cubeBuffer: FloatBuffer
    private val bgUvScratch = FloatArray(8)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.02f, 0.02f, 0.04f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDisable(GLES20.GL_CULL_FACE)

        backgroundProgram = buildBackgroundProgram()
        entityProgram = buildEntityProgram()

        // Full-screen quad (two triangles), NDC.
        quadBuffer = floatBuffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        // Corners: bottom-left, bottom-right, top-left, top-right.
        quadUvBuffer = floatBuffer(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
        cubeBuffer = floatBuffer(CUBE_VERTICES)

        cameraTextureId = createCameraTexture()
        cameraSurfaceTexture = SurfaceTexture(cameraTextureId).apply {
            setDefaultBufferSize(1280, 720)
        }
        onCameraTextureReady(cameraTextureId)
        fpsLastNanos = System.nanoTime()
        smoothed.clear()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, viewportWidth, viewportHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        val nowNanos = System.nanoTime()
        val dt = if (lastFrameNanos == 0L) 0.016f else ((nowNanos - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.1f)
        lastFrameNanos = nowNanos

        val backend = state.backend
        backend?.update(dt)
        if (backend is ArCoreTrackingBackend) {
            backend.setDisplay(displayRotationHint, viewportWidth, viewportHeight)
        }

        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        drawCameraBackground(backend)

        backend?.let { drawWorld(it, dt, nowNanos) }

        state.frameCounter++
        summarizeFps(nowNanos)
    }

    /** Set by GameActivity before the frame that follows a configuration change. */
    @Volatile var displayRotationHint: Int = 0

    private fun drawCameraBackground(backend: TrackingBackend?) {
        if (cameraTextureId == 0) return
        val surfaceTexture = cameraSurfaceTexture
        val arCore = backend as? ArCoreTrackingBackend

        // Camera preview must not be depth-tested or coloured by the HUD pass.
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(backgroundProgram)

        val posLoc = GLES20.glGetAttribLocation(backgroundProgram, "aPos")
        val uvLoc = GLES20.glGetAttribLocation(backgroundProgram, "aUv")
        val texLoc = GLES20.glGetUniformLocation(backgroundProgram, "uTex")
        val matLoc = GLES20.glGetUniformLocation(backgroundProgram, "uTexMatrix")

        quadBuffer.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, quadBuffer)

        val uvBuffer: FloatBuffer = if (arCore != null) {
            val ok = arCore.backgroundTextureCoordinates(bgUvScratch)
            if (ok) {
                // Order expected by quadUvBuffer: BL, BR, TL, TR; ARCore returns TL, TR, BL, BR.
                floatBuffer(floatArrayOf(bgUvScratch[4], bgUvScratch[5], bgUvScratch[6], bgUvScratch[7], bgUvScratch[0], bgUvScratch[1], bgUvScratch[2], bgUvScratch[3]))
            } else {
                quadUvBuffer
            }
        } else {
            surfaceTexture?.let { st ->
                st.updateTexImage()
                st.getTransformMatrix(texMatrix)
            }
            quadUvBuffer
        }

        quadBuffer.position(0)
        uvBuffer.position(0)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 0, uvBuffer)

        if (arCore != null && uvBuffer !== quadUvBuffer) {
            Matrix.setIdentityM(texMatrix, 0)
        } else if (arCore != null) {
            Matrix.setIdentityM(texMatrix, 0)
        }
        GLES20.glUniformMatrix4fv(matLoc, 1, false, texMatrix, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
        GLES20.glUniform1i(texLoc, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(uvLoc)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }

    private fun drawWorld(backend: TrackingBackend, dt: Float, nowNanos: Long) {
        val aspect = viewportWidth.toFloat() / viewportHeight.toFloat()
        backend.projectionMatrix(aspect, projMatrix)
        Mat4.view(viewMatrix, backend.pose())
        Mat4.multiply(vpMatrix, projMatrix, viewMatrix)

        GLES20.glUseProgram(entityProgram)
        val posLoc = GLES20.glGetAttribLocation(entityProgram, "aPos")
        val yLoc = GLES20.glGetAttribLocation(entityProgram, "aY")
        val mvpLoc = GLES20.glGetUniformLocation(entityProgram, "uMvp")
        val colorLoc = GLES20.glGetUniformLocation(entityProgram, "uColor")
        val alphaLoc = GLES20.glGetUniformLocation(entityProgram, "uAlpha")
        val timeLoc = GLES20.glGetUniformLocation(entityProgram, "uTime")
        val additiveLoc = GLES20.glGetUniformLocation(entityProgram, "uAdditive")

        val timeSec = (nowNanos / 1_000_000_000.0).toFloat()
        GLES20.glUniform1f(timeLoc, timeSec)
        GLES20.glUniform1f(additiveLoc, 0f)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glEnableVertexAttribArray(yLoc)

        // ---- arena floor rings ----
        if (state.showArenaGrid) {
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE)
            GLES20.glLineWidth(1f)
            val radius = state.arenaRadius
            for (ring in 1..4) {
                drawRing(posLoc, yLoc, mvpLoc, colorLoc, alphaLoc, radius * ring / 4f, 48, 0.15f, 0.55f, 0.75f, 0.28f)
            }
            drawRing(posLoc, yLoc, mvpLoc, colorLoc, alphaLoc, radius, 72, 1.0f, 0.25f, 0.65f, 0.6f)
        }

        // ---- beams (additive) ----
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE)
        GLES20.glDepthMask(false)
        GLES20.glUniform1f(additiveLoc, 1f)
        for (beam in state.beams) {
            val life = 1f - (beam.ageMillis.toFloat() / beam.ttlMillis.coerceAtLeast(1L))
            if (life <= 0f) continue
            val (r, g, b) = teamGlow(beam.team)
            drawBeam(posLoc, yLoc, mvpLoc, colorLoc, alphaLoc, beam.from, beam.to, r, g, b, life.coerceIn(0.2f, 1f))
        }
        GLES20.glUniform1f(additiveLoc, 0f)
        GLES20.glDepthMask(true)

        // ---- players (holo humanoids) ----
        val liveIds = HashSet<String>()
        for (p in state.players) {
            liveIds.add(p.id)
            // Smooth remote positions: snapshots arrive at 20 Hz, the screen refreshes at 60.
            val previous = smoothed[p.id]
            val pos = if (previous == null || p.isLocal) {
                p.position
            } else {
                val t = (dt * SMOOTH_RATE).coerceIn(0f, 1f)
                previous.lerp(p.position, t)
            }
            smoothed[p.id] = pos
            if (!p.alive) continue

            val (r, g, b) = teamGlow(p.team)
            val yaw = Math.toDegrees(kotlin.math.atan2(p.aim.x.toDouble(), -p.aim.z.toDouble())).toFloat()
            // Player root at feet; torso/head/legs are plates.
            drawBox(posLoc, yLoc, mvpLoc, colorLoc, alphaLoc, Vec3(pos.x, pos.y + 0.95f, pos.z), yaw, 0.46f, 0.72f, 0.26f, r, g, b, 0.55f)
            drawBox(posLoc, yLoc, mvpLoc, colorLoc, alphaLoc, Vec3(pos.x, pos.y + 1.58f, pos.z), yaw, 0.26f, 0.26f, 0.26f, r, g, b, 0.85f)
            drawBox(posLoc, yLoc, mvpLoc, colorLoc, alphaLoc, Vec3(pos.x, pos.y + 0.36f, pos.z), yaw, 0.36f, 0.6f, 0.22f, r, g, b, 0.35f)
            // Aim vector stub: shows the target's facing.
            val aimEnd = Vec3(pos.x, pos.y + 1.4f, pos.z) + p.aim * 0.9f
            drawBeam(posLoc, yLoc, mvpLoc, colorLoc, alphaLoc, Vec3(pos.x, pos.y + 1.4f, pos.z), aimEnd, r * 0.8f, g * 0.8f, b * 0.8f, 0.5f)
            // Health bar above the head: a small billboard quad, colour steps down with HP.
            val hpFraction = (p.health.coerceIn(0, 100)) / 100f
            if (!p.isLocal) {
                val hpR = if (hpFraction < 0.35f) 1f else 0.35f
                val hpG = if (hpFraction < 0.35f) 0.2f else 1f
                drawBox(posLoc, yLoc, mvpLoc, colorLoc, alphaLoc, Vec3(pos.x - 0.25f + 0.25f * hpFraction, pos.y + 1.95f, pos.z), 0f, 0.5f * hpFraction + 0.001f, 0.045f, 0.01f, hpR, hpG, 0.6f, 0.9f)
            }
        }
        // Drop smoothing entries for players who left.
        if (smoothed.size > liveIds.size) smoothed.keys.retainAll(liveIds)

        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(yLoc)
    }

    private fun drawBox(
        posLoc: Int, yLoc: Int, mvpLoc: Int, colorLoc: Int, alphaLoc: Int,
        center: Vec3, yawDegrees: Float, width: Float, height: Float, depth: Float,
        r: Float, g: Float, b: Float, alpha: Float,
    ) {
        // Model matrix: translate * yaw * non-uniform scale.
        val yaw = Math.toRadians(yawDegrees.toDouble())
        val c = cos(yaw).toFloat()
        val s = sin(yaw).toFloat()
        for (i in 0 until 16) modelMatrix[i] = 0f
        modelMatrix[0] = c * width
        modelMatrix[2] = -s * width
        modelMatrix[5] = height
        modelMatrix[8] = s * depth
        modelMatrix[10] = c * depth
        modelMatrix[12] = center.x
        modelMatrix[13] = center.y
        modelMatrix[14] = center.z
        modelMatrix[15] = 1f

        Mat4.multiply(mvpMatrix, vpMatrix, modelMatrix)
        GLES20.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
        GLES20.glUniform4f(colorLoc, r, g, b, 1f)
        GLES20.glUniform1f(alphaLoc, alpha)
        cubeBuffer.position(0)
        GLES20.glVertexAttribPointer(posLoc, 3, GLES20.GL_FLOAT, false, FLOATS_PER_VERTEX * 4, cubeBuffer)
        cubeBuffer.position(3)
        GLES20.glVertexAttribPointer(yLoc, 1, GLES20.GL_FLOAT, false, FLOATS_PER_VERTEX * 4, cubeBuffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, CUBE_VERTICES.size / FLOATS_PER_VERTEX)
    }

    private fun drawBeam(
        posLoc: Int, yLoc: Int, mvpLoc: Int, colorLoc: Int, alphaLoc: Int,
        from: Vec3, to: Vec3, r: Float, g: Float, b: Float, alpha: Float,
    ) {
        val delta = to - from
        val length = delta.length()
        if (length < 1e-4f) return
        val axis = delta * (1f / length)
        val reference = if (kotlin.math.abs(axis.y) > 0.95f) Vec3(1f, 0f, 0f) else Vec3.UP
        val side = axis.cross(reference).normalized()
        val up = side.cross(axis).normalized()
        val thickness = BEAM_THICKNESS

        for (i in 0 until 16) modelMatrix[i] = 0f
        // Unit cube spans [-0.5, 0.5]^3; expand to a 1x1x1 beam slab along +Z from origin.
        modelMatrix[0] = side.x * thickness; modelMatrix[1] = side.y * thickness; modelMatrix[2] = side.z * thickness
        modelMatrix[4] = up.x * thickness; modelMatrix[5] = up.y * thickness; modelMatrix[6] = up.z * thickness
        modelMatrix[8] = axis.x * length; modelMatrix[9] = axis.y * length; modelMatrix[10] = axis.z * length
        modelMatrix[12] = from.x + axis.x * length * 0.5f
        modelMatrix[13] = from.y + axis.y * length * 0.5f
        modelMatrix[14] = from.z + axis.z * length * 0.5f
        modelMatrix[15] = 1f

        Mat4.multiply(mvpMatrix, vpMatrix, modelMatrix)
        GLES20.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
        GLES20.glUniform4f(colorLoc, r, g, b, 1f)
        GLES20.glUniform1f(alphaLoc, alpha)
        cubeBuffer.position(0)
        GLES20.glVertexAttribPointer(posLoc, 3, GLES20.GL_FLOAT, false, FLOATS_PER_VERTEX * 4, cubeBuffer)
        cubeBuffer.position(3)
        GLES20.glVertexAttribPointer(yLoc, 1, GLES20.GL_FLOAT, false, FLOATS_PER_VERTEX * 4, cubeBuffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, CUBE_VERTICES.size / FLOATS_PER_VERTEX)
    }

    private fun drawRing(
        posLoc: Int, yLoc: Int, mvpLoc: Int, colorLoc: Int, alphaLoc: Int,
        radius: Float, segments: Int, r: Float, g: Float, b: Float, alpha: Float,
    ) {
        // Ring is assembled from flat boxes on the floor: line width is unreliable across GLES drivers.
        val segmentLength = 2f * Math.PI.toFloat() * radius / segments * 1.06f
        for (i in 0 until segments) {
            val angle = (i.toFloat() / segments) * 2f * Math.PI.toFloat()
            val cx = cos(angle) * radius
            val cz = sin(angle) * radius
            val yaw = Math.toDegrees(angle.toDouble()).toFloat()
            drawBox(
                posLoc, yLoc, mvpLoc, colorLoc, alphaLoc,
                Vec3(cx, 0.01f, cz), -yaw, 0.035f, 0.012f, segmentLength,
                r, g, b, alpha,
            )
        }
    }

    private fun summarizeFps(nowNanos: Long) {
        fpsAccum++
        val elapsed = nowNanos - fpsLastNanos
        if (elapsed >= 1_000_000_000L) {
            reportedFps = fpsAccum
            fpsAccum = 0
            fpsLastNanos = nowNanos
            onStatus("fps=$reportedFps")
        }
    }

    fun currentFps(): Int = reportedFps

    private fun teamGlow(team: Team): Triple<Float, Float, Float> = when (team) {
        Team.CYAN -> Triple(0.1f, 0.85f, 1f)
        Team.MAGENTA -> Triple(1f, 0.2f, 0.75f)
        Team.NONE -> Triple(1f, 0.72f, 0.1f)
    }

    private fun buildBackgroundProgram(): Int {
        val vertex = """
            attribute vec4 aPos;
            attribute vec2 aUv;
            uniform mat4 uTexMatrix;
            varying vec2 vUv;
            void main() {
                gl_Position = vec4(aPos.x, aPos.y, 0.0, 1.0);
                vUv = (uTexMatrix * vec4(aUv, 0.0, 1.0)).xy;
            }
        """.trimIndent()
        val fragment = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vUv;
            uniform samplerExternalOES uTex;
            void main() {
                gl_FragColor = texture2D(uTex, vUv);
            }
        """.trimIndent()
        return linkProgram(vertex, fragment)
    }

    private fun buildEntityProgram(): Int {
        val vertex = """
            attribute vec4 aPos;
            attribute float aY;
            uniform mat4 uMvp;
            varying float vY;
            void main() {
                vY = aY;
                gl_Position = uMvp * aPos;
            }
        """.trimIndent()
        val fragment = """
            precision mediump float;
            varying float vY;
            uniform vec4 uColor;
            uniform float uAlpha;
            uniform float uTime;
            uniform float uAdditive;
            void main() {
                float scan = 0.68 + 0.32 * sin(vY * 46.0 + uTime * 7.0);
                float flicker = 0.94 + 0.06 * sin(uTime * 31.0);
                float alpha = uAlpha * scan * flicker * mix(1.0, 0.2, uAdditive);
                gl_FragColor = vec4(uColor.rgb * mix(1.0, 1.6, uAdditive), alpha);
            }
        """.trimIndent()
        return linkProgram(vertex, fragment)
    }

    private fun linkProgram(vertexSource: String, fragmentSource: String): Int {
        val vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertexShader)
        GLES20.glAttachShader(program, fragmentShader)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw RuntimeException("GL link failed: $log")
        }
        GLES20.glDeleteShader(vertexShader)
        GLES20.glDeleteShader(fragmentShader)
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw RuntimeException("GL compile failed: $log")
        }
        return shader
    }

    private fun createCameraTexture(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return id
    }

    private fun floatBuffer(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(values)
            position(0)
        }

    fun cameraSurface(): SurfaceTexture? = cameraSurfaceTexture

    companion object {
        private const val FLOATS_PER_VERTEX = 4
        private const val SMOOTH_RATE = 10f
        private const val BEAM_THICKNESS = 0.045f

        /** Unit cube [-0.5,0.5]^3, 36 vertices, each (x, y, z, y) — aY duplicated for the scanline shader. */
        private val CUBE_VERTICES: FloatArray = run {
            fun face(
                a: FloatArray, b: FloatArray, c: FloatArray, d: FloatArray,
            ): FloatArray = floatArrayOf(
                a[0], a[1], a[2], a[1], b[0], b[1], b[2], b[1], c[0], c[1], c[2], c[1],
                a[0], a[1], a[2], a[1], c[0], c[1], c[2], c[1], d[0], d[1], d[2], d[1],
            )
            val x0 = -0.5f; val x1 = 0.5f; val y0 = -0.5f; val y1 = 0.5f; val z0 = -0.5f; val z1 = 0.5f
            val front = face(floatArrayOf(x0, y0, z1), floatArrayOf(x1, y0, z1), floatArrayOf(x1, y1, z1), floatArrayOf(x0, y1, z1))
            val back = face(floatArrayOf(x1, y0, z0), floatArrayOf(x0, y0, z0), floatArrayOf(x0, y1, z0), floatArrayOf(x1, y1, z0))
            val left = face(floatArrayOf(x0, y0, z0), floatArrayOf(x0, y0, z1), floatArrayOf(x0, y1, z1), floatArrayOf(x0, y1, z0))
            val right = face(floatArrayOf(x1, y0, z1), floatArrayOf(x1, y0, z0), floatArrayOf(x1, y1, z0), floatArrayOf(x1, y1, z1))
            val top = face(floatArrayOf(x0, y1, z1), floatArrayOf(x1, y1, z1), floatArrayOf(x1, y1, z0), floatArrayOf(x0, y1, z0))
            val bottom = face(floatArrayOf(x0, y0, z0), floatArrayOf(x1, y0, z0), floatArrayOf(x1, y0, z1), floatArrayOf(x0, y0, z1))
            front + back + left + right + top + bottom
        }
    }
}
