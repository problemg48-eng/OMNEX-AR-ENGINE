/*
 * OMNEX AR — gameplay screen.
 *
 * Composes: GLSurfaceView (camera preview + hologram scene), the tracking backend (ARCore when
 * present, sensor-fusion otherwise), the Camera2 controller for the fallback path, the HUD
 * overlay, and one MatchClient socket (loopback when this device hosts). All net callbacks
 * arrive on background threads and are marshalled to the main thread before touching views.
 */
package dev.omnex.ar.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.omnex.ar.camera.CameraController
import dev.omnex.ar.data.SettingsStore
import dev.omnex.ar.engine.GameMode
import dev.omnex.ar.engine.MatchConfig
import dev.omnex.ar.engine.MatchPhase
import dev.omnex.ar.engine.Team
import dev.omnex.ar.engine.Vec3
import dev.omnex.ar.net.HostSession
import dev.omnex.ar.net.Incoming
import dev.omnex.ar.net.LobbyPlayer
import dev.omnex.ar.net.MatchClient
import dev.omnex.ar.net.MatchHost
import dev.omnex.ar.net.RemoteResult
import dev.omnex.ar.net.WsServer
import dev.omnex.ar.render.RenderBeam
import dev.omnex.ar.render.RenderPlayer
import dev.omnex.ar.render.RenderState
import dev.omnex.ar.render.SceneRenderer
import dev.omnex.ar.tracking.ArCoreSupport
import dev.omnex.ar.tracking.ArCoreTrackingBackend
import dev.omnex.ar.tracking.MarkerSensorTrackingBackend
import dev.omnex.ar.tracking.SensorTrackingBackend
import dev.omnex.ar.tracking.TrackingBackend
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil

class GameActivity : AppCompatActivity(), MatchClient.Listener {

    private lateinit var glView: GLSurfaceView
    private lateinit var hud: HudView
    private lateinit var renderer: SceneRenderer
    private val renderState = RenderState()

    private lateinit var settings: dev.omnex.ar.data.PlayerSettings
    private var client: MatchClient? = null
    private var host: MatchHost? = null
    private var ownsHost = false
    private var backend: TrackingBackend? = null
    private var cameraController: CameraController? = null
    private var cameraTextureId = 0
    private var visionStarted = false

    private var mode: GameMode = GameMode.PRACTICE
    private var durationSeconds = 180
    private var localTeam: Team = Team.NONE
    private var localId: String = ""
    private var localName: String = "OPERATOR"
    private var localPos: Vec3 = Vec3.ZERO
    private var localAlive = true
    private var localHealth = 100
    private var localRespawnAt = 0L
    private var lastFireSentAt = 0L
    private var snapshotReceivedAt = 0L
    private var lastSnapshot: Incoming.Snapshot? = null
    private var matchEnded = false
    private var hostBeginScheduled = false

    private var joystickPointer = -1
    private var firePointer = -1
    private var joystickX = 0f
    private var joystickY = 0f
    private var fireHeld = false
    private var joystickCenterX = 0f
    private var joystickCenterY = 0f
    private var joystickRadius = 1f

    private val main = Handler(Looper.getMainLooper())
    private var tone: ToneGenerator? = null
    private var vibrator: Vibrator? = null
    private var countdownUntil = 0L

    private val ticker = object : Runnable {
        override fun run() {
            gameTick()
            main.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = runBlocking { SettingsStore(applicationContext).current() }
        mode = GameMode.fromWire(intent.getStringExtra(EXTRA_MODE))
        durationSeconds = intent.getIntExtra(EXTRA_DURATION, 300)
        localName = intent.getStringExtra(EXTRA_PLAYER_NAME) ?: settings.playerName
        localTeam = Team.fromWire(intent.getStringExtra(EXTRA_TEAM))
        val hostMode = intent.getBooleanExtra(EXTRA_HOST_MODE, false)
        val hostAddress = intent.getStringExtra(EXTRA_HOST_ADDRESS) ?: "127.0.0.1"
        val port = intent.getIntExtra(EXTRA_PORT, WsServer.DEFAULT_PORT)
        val hostBegins = intent.getBooleanExtra(EXTRA_HOST_BEGINS, false)

        window.addFlags(LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        // ---- views ----
        val root = FrameLayout(this)
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            preserveEGLContextOnPause = true
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        }
        renderer = SceneRenderer(
            state = renderState,
            onCameraTextureReady = { textureId ->
                main.post { cameraTextureId = textureId; startVisionIfPossible() }
            },
            onStatus = { },
        )
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        root.addView(glView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        hud = HudView(this)
        hud.team = localTeam
        root.addView(hud, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        setContentView(root)

        tone = try {
            ToneGenerator(AudioManager.STREAM_MUSIC, 55)
        } catch (_: Throwable) {
            null
        }
        vibrator = getSystemService(VIBRATOR_SERVICE) as? Vibrator

        // ---- host ----
        if (hostMode) {
            val existing = HostSession.host
            if (existing != null && existing.config.mode == mode) {
                host = existing
            } else {
                val config = MatchConfig(
                    mode = mode,
                    durationSeconds = durationSeconds,
                    teamSize = 4,
                    botCount = intent.getIntExtra(EXTRA_BOTS, 0),
                    seed = intent.getLongExtra(EXTRA_SEED, System.currentTimeMillis()),
                )
                host = HostSession.start(config, "$localName'S ARENA")
                ownsHost = host != null
            }
            if (host == null) {
                hud.banner = "HOST FAILED — port ${WsServer.DEFAULT_PORT} busy"
            }
        }

        // ---- client (always connects, including to our own loopback host) ----
        val matchClient = MatchClient(
            host = if (hostMode) "127.0.0.1" else hostAddress,
            port = port,
            listener = this,
        )
        client = matchClient
        if (!matchClient.connect(localName, localTeam)) {
            hud.banner = "CONNECTING TO $hostAddress:$port…"
        }
        hud.banner = if (hostMode) "SYNCING ARENA…" else "CONNECTING TO $hostAddress:$port…"

        requestCameraIfNeeded()

        main.postDelayed(ticker, TICK_MS)

        if (hostMode && host != null && (hostBegins || mode == GameMode.PRACTICE || mode == GameMode.FREE_PLAY)) {
            // Give the loopback client a moment to say hello, then start the match.
            main.postDelayed({
                if (!hostBeginScheduled && host != null && host!!.world.phase == MatchPhase.LOBBY) {
                    hostBeginScheduled = true
                    host!!.beginMatch(3500L)
                }
            }, 1200L)
        }
    }

    // ------------------------------------------------------------------ permissions / vision

    private fun requestCameraIfNeeded() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startVisionIfPossible()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                startVisionIfPossible()
            } else {
                // No camera permission: gameplay still runs without the camera backdrop (sensor-only HUD).
                hud.banner = "CAMERA DENIED — running sensor-only arena"
                startSensorOnly()
            }
        }
    }

    private fun startVisionIfPossible() {
        if (visionStarted || cameraTextureId == 0) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        visionStarted = true
        val rotation = currentRotation()
        if (!settings.forceSensorTracking && ArCoreSupport.isSupported(this)) {
            val ar = ArCoreTrackingBackend(applicationContext, cameraTextureId)
            ar.setDisplay(rotation, glView.width, glView.height)
            ar.start()
            if (!ar.failed) {
                backend = ar
                renderState.backend = ar
                renderer.displayRotationHint = rotation
                hud.statusLine = ar.statusLine()
                return
            }
            // ARCore failed at start (service missing, camera busy): fall through to sensors.
        }
        startSensorBackend()
    }

    private fun startSensorBackend() {
        val marker = MarkerSensorTrackingBackend(applicationContext)
        marker.start()
        backend = marker
        renderState.backend = marker

        val surfaceTexture = renderer.cameraSurface()
        if (surfaceTexture != null) {
            val controller = CameraController(
                context = applicationContext,
                onEvent = { message -> main.post { hud.statusLine = "CAMERA: $message" } },
                onLumaFrame = { luma, width, height, intrinsics ->
                    marker.submitLumaFrame(luma, width, height, intrinsics)
                },
            )
            cameraController = controller
            controller.open(surfaceTexture, glView.width.coerceAtLeast(1280), glView.height.coerceAtLeast(720))
        }
    }

    private fun startSensorOnly() {
        visionStarted = true
        val sensor = SensorTrackingBackend(applicationContext)
        sensor.displayRotationProvider = { currentRotation() }
        sensor.start()
        backend = sensor
        renderState.backend = sensor
    }

    private fun currentRotation(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultRotationCompat()
        }
    }

    @Suppress("DEPRECATION")
    private fun WindowManager.defaultRotationCompat(): Int = defaultDisplay.rotation

    // ------------------------------------------------------------------ game loop

    private fun gameTick() {
        val now = System.currentTimeMillis()
        val client = client ?: return
        val activeBackend = backend

        // Mid-session ARCore failure -> hot-swap to sensors instead of freezing.
        val ar = activeBackend as? ArCoreTrackingBackend
        if (ar != null && ar.failed) {
            ar.stop()
            backend = null
            renderState.backend = null
            visionStarted = false
            startVisionIfPossible()
        }

        val currentBackend = backend
        val snapshot = lastSnapshot
        val localPlayerInSnapshot = snapshot?.players?.firstOrNull { it.id == localId }

        // --- position + aim ---
        val aim: Vec3
        if (currentBackend is ArCoreTrackingBackend && currentBackend.isReady) {
            val pose = currentBackend.pose()
            localPos = Vec3(pose.position.x, 0f, pose.position.z)
            aim = pose.rotation.forward()
            hud.joystickVisible = false
        } else if (currentBackend is MarkerSensorTrackingBackend && currentBackend.markerVisible) {
            val pose = currentBackend.pose()
            localPos = Vec3(pose.position.x, 0f, pose.position.z)
            aim = pose.rotation.forward()
            hud.joystickVisible = true
        } else if (currentBackend != null) {
            val pose = currentBackend.pose()
            aim = pose.rotation.forward()
            // Joystick moves relative to the camera's horizontal facing.
            val flatForward = Vec3(aim.x, 0f, aim.z).normalized()
            val flatRight = Vec3(-flatForward.z, 0f, flatForward.x)
            val speed = MOVE_SPEED_MPS * (if (localAlive) 1f else 0f) * settings.sensitivity.coerceIn(0.6f, 1.6f)
            val step = (flatForward * joystickY + flatRight * joystickX) * (speed / TICK_HZ)
            localPos = clampArena(localPos + step)
            (currentBackend as? SensorTrackingBackend)?.playerPosition = localPos
            hud.joystickVisible = true
        } else {
            aim = Vec3.FORWARD
        }

        // --- sync to server ---
        client.sendInput(localPos, aim)
        if (fireHeld && now - lastFireSentAt >= FIRE_COOLDOWN_MS) {
            lastFireSentAt = now
            client.fire()
            if (settings.soundEnabled) tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 35)
        }

        // --- host auto-start for practice rooms ---
        if (ownsHost && host != null && host!!.world.phase == MatchPhase.LOBBY && !hostBeginScheduled) {
            hostBeginScheduled = true
            host!!.beginMatch(3500L)
        }

        // --- render state ---
        val renderPlayers = ArrayList<RenderPlayer>(8)
        if (snapshot != null) {
            for (p in snapshot.players) {
                val isLocal = p.id == localId
                renderPlayers.add(
                    RenderPlayer(
                        id = p.id,
                        team = p.team,
                        position = if (isLocal) localPos else p.position,
                        aim = if (isLocal) aim else p.aim,
                        health = if (isLocal) localHealth else p.health,
                        alive = if (isLocal) localAlive else p.alive,
                        isLocal = isLocal,
                    ),
                )
            }
            // Local player may not be in the snapshot yet (join in progress).
            if (localPlayerInSnapshot == null && localId.isNotEmpty()) {
                renderPlayers.add(RenderPlayer(localId, localTeam, localPos, aim, localHealth, localAlive, true))
            }
            val sinceSnapshot = (now - snapshotReceivedAt).coerceAtLeast(0L)
            renderState.beams = snapshot.beams.mapNotNull { b ->
                val age = b.ageMillis + sinceSnapshot
                if (age > BEAM_TTL_MS) null else RenderBeam(b.from, b.to, b.team, age, BEAM_TTL_MS)
            }
        }
        renderState.players = renderPlayers
        renderState.arenaRadius = ARENA_RADIUS

        // --- HUD ---
        hud.health = localHealth
        hud.alive = localAlive
        hud.team = localTeam
        hud.remainingSeconds = snapshot?.remainingSeconds ?: durationSeconds
        hud.cyanScore = snapshot?.players?.filter { it.team == Team.CYAN }?.sumOf { it.kills } ?: 0
        hud.magentaScore = snapshot?.players?.filter { it.team == Team.MAGENTA }?.sumOf { it.kills } ?: 0
        hud.soloScore = snapshot?.players?.filter { it.team == Team.NONE }?.sumOf { it.kills } ?: 0
        hud.localKills = localPlayerInSnapshot?.kills ?: 0
        hud.localDeaths = localPlayerInSnapshot?.deaths ?: 0
        hud.fps = renderer.currentFps()
        hud.latencyMs = client.latencyMillis
        hud.statusLine = currentBackend?.statusLine() ?: "TRACKING: INITIALIZING"
        hud.fireCooldown = ((now - lastFireSentAt).toFloat() / FIRE_COOLDOWN_MS).coerceIn(0f, 1f)
        hud.firePressed = fireHeld
        hud.joystickX = joystickX
        hud.joystickY = joystickY

        val motion = cameraController?.lastMotion
        hud.motionActive = motion?.active == true
        hud.motionBearing = motion?.bearing ?: 0f

        if (!localAlive && localRespawnAt > now) {
            hud.respawnSeconds = ceil((localRespawnAt - now) / 1000.0).toInt()
        } else {
            hud.respawnSeconds = 0
        }

        val countdown = if (countdownUntil > now) ceil((countdownUntil - now) / 1000.0).toInt() else -1
        hud.countdown = countdown
        if (countdown < 0 && hud.banner?.startsWith("ARENA") == true) hud.banner = null

        hud.requestRedraw()
    }

    private fun clampArena(position: Vec3): Vec3 {
        val d = kotlin.math.hypot(position.x.toDouble(), position.z.toDouble()).toFloat()
        if (d <= ARENA_RADIUS) return Vec3(position.x, 0f, position.z)
        val k = ARENA_RADIUS / d
        return Vec3(position.x * k, 0f, position.z * k)
    }

    // ------------------------------------------------------------------ touch

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = glView.width.toFloat().coerceAtLeast(1f)
        val h = glView.height.toFloat().coerceAtLeast(1f)
        val density = resources.displayMetrics.density
        joystickRadius = 54f * density
        val joyCx = 96f * density
        val joyCy = h - 150f * density
        val fireCx = w - 86f * density
        val fireCy = h - 128f * density
        val fireRadius = 62f * density

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val x = event.getX(index)
                val y = event.getY(index)
                val pointerId = event.getPointerId(index)
                val distFire = kotlin.math.hypot((x - fireCx).toDouble(), (y - fireCy).toDouble())
                val distJoy = kotlin.math.hypot((x - joyCx).toDouble(), (y - joyCy).toDouble())
                if (distFire <= fireRadius && firePointer == -1) {
                    firePointer = pointerId
                    fireHeld = true
                } else if (hud.joystickVisible && distJoy <= joystickRadius * 1.8f && joystickPointer == -1) {
                    joystickPointer = pointerId
                    joystickCenterX = joyCx
                    joystickCenterY = joyCy
                    updateJoystick(x, y)
                } else if (y > h * 0.5f && firePointer == -1 && distFire < fireRadius * 1.6f) {
                    // Generous fire target on small screens.
                    firePointer = pointerId
                    fireHeld = true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    if (id == joystickPointer) updateJoystick(event.getX(i), event.getY(i))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                val index = event.actionIndex
                val pointerId = event.getPointerId(index)
                if (pointerId == firePointer) {
                    firePointer = -1
                    fireHeld = false
                }
                if (pointerId == joystickPointer) {
                    joystickPointer = -1
                    joystickX = 0f
                    joystickY = 0f
                }
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    firePointer = -1
                    joystickPointer = -1
                    fireHeld = false
                    joystickX = 0f
                    joystickY = 0f
                }
            }
        }
        return true
    }

    private fun updateJoystick(x: Float, y: Float) {
        val dx = (x - joystickCenterX) / (joystickRadius * 0.85f)
        val dy = (y - joystickCenterY) / (joystickRadius * 0.85f)
        joystickX = dx.coerceIn(-1f, 1f)
        joystickY = (-dy).coerceIn(-1f, 1f)
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onResume() {
        super.onResume()
        glView.onResume()
        if (visionStarted && backend == null) {
            visionStarted = false
            startVisionIfPossible()
        }
        main.postDelayed(ticker, TICK_MS)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(ticker)
        glView.onPause()
        cameraController?.close()
        cameraController = null
        backend?.stop()
        (backend as? MarkerSensorTrackingBackend)?.close()
        backend = null
        renderState.backend = null
        visionStarted = false
        fireHeld = false
        joystickPointer = -1
        firePointer = -1
        joystickX = 0f
        joystickY = 0f
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacks(ticker)
        cameraController?.close()
        cameraController = null
        backend?.stop()
        backend = null
        client?.close()
        client = null
        if (ownsHost) HostSession.stop()
        try {
            tone?.release()
        } catch (_: Throwable) {
        }
        tone = null
    }

    // ------------------------------------------------------------------ MatchClient.Listener (background threads)

    override fun onConnected(id: String, name: String, mode: GameMode, durationSeconds: Int, team: Team) {
        main.post {
            localId = id
            localTeam = team
            hud.team = team
            hud.banner = if (mode == GameMode.PRACTICE || mode == GameMode.FREE_PLAY) "ARENA LINKED" else "LOBBY LINKED — AWAITING START"
        }
    }

    override fun onLobby(players: List<LobbyPlayer>) {
        // Lobby list is surfaced on LobbyActivity; nothing to draw in-game.
    }

    override fun onCountdown(startsInMillis: Long) {
        main.post {
            countdownUntil = System.currentTimeMillis() + startsInMillis
            hud.banner = "ENGAGING"
        }
    }

    override fun onSnapshot(snapshot: Incoming.Snapshot) {
        snapshotReceivedAt = System.currentTimeMillis()
        lastSnapshot = snapshot
        val me = snapshot.players.firstOrNull { it.id == localId }
        if (me != null) {
            val wasAlive = localAlive
            localHealth = me.health
            localAlive = me.alive
            if (wasAlive && !me.alive) {
                localRespawnAt = System.currentTimeMillis() + 3000L
            }
        }
    }

    override fun onHit(hit: Incoming.Hit) {
        main.post {
            when {
                hit.victimId == localId -> {
                    hud.damageFlashUntil = System.currentTimeMillis() + 320L
                    hud.health = hit.victimHealth
                    vibrate(70)
                    if (settings.soundEnabled) tone?.startTone(ToneGenerator.TONE_SUP_ERROR, 120)
                    if (hit.victimHealth <= 0) {
                        hud.killFeedText = "YOU WERE NEUTRALIZED"
                        hud.killFeedUntil = System.currentTimeMillis() + 2500L
                    }
                }
                hit.shooterId == localId -> {
                    hud.hitMarkerUntil = System.currentTimeMillis() + 260L
                    vibrate(25)
                    if (settings.soundEnabled) tone?.startTone(ToneGenerator.TONE_PROP_ACK, 50)
                    if (hit.victimHealth <= 0) {
                        hud.killFeedText = if (hit.headshot) "HEADSHOT — TARGET NEUTRALIZED" else "TARGET NEUTRALIZED"
                        hud.killFeedUntil = System.currentTimeMillis() + 2500L
                    }
                }
            }
            hud.requestRedraw()
        }
    }

    override fun onEnded(result: RemoteResult) {
        main.post {
            if (matchEnded) return@post
            matchEnded = true
            val ranking = JSONArray()
            for (p in result.ranking) {
                ranking.put(
                    JSONObject()
                        .put("id", p.id)
                        .put("n", p.name)
                        .put("team", p.team.name)
                        .put("k", p.kills)
                        .put("d", p.deaths),
                )
            }
            val intent = Intent(this, ResultsActivity::class.java).apply {
                putExtra(ResultsActivity.EXTRA_MODE, mode.name)
                putExtra(ResultsActivity.EXTRA_CYAN, result.cyan)
                putExtra(ResultsActivity.EXTRA_MAGENTA, result.magenta)
                putExtra(ResultsActivity.EXTRA_SOLO, result.solo)
                putExtra(ResultsActivity.EXTRA_LOCAL_ID, localId)
                putExtra(ResultsActivity.EXTRA_TRACKING, backend?.kind?.label ?: "none")
                putExtra(ResultsActivity.EXTRA_DURATION, durationSeconds)
                putExtra(ResultsActivity.EXTRA_RANKING, ranking.toString())
            }
            startActivity(intent)
            finish()
        }
    }

    override fun onDisconnected(reason: String) {
        if (matchEnded) return
        main.post {
            if (!matchEnded) hud.banner = "DISCONNECTED — $reason"
        }
    }

    override fun onProtocolError(message: String) {
        main.post { hud.banner = "HOST: $message" }
    }

    private fun vibrate(millis: Long) {
        if (!settings.hapticsEnabled) return
        val v = vibrator ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(millis.coerceAtLeast(1L), VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(millis)
            }
        } catch (_: Throwable) {
        }
    }

    companion object {
        const val EXTRA_HOST_MODE = "hostMode"
        const val EXTRA_HOST_ADDRESS = "hostAddress"
        const val EXTRA_PORT = "port"
        const val EXTRA_PLAYER_NAME = "playerName"
        const val EXTRA_TEAM = "team"
        const val EXTRA_MODE = "mode"
        const val EXTRA_DURATION = "duration"
        const val EXTRA_BOTS = "bots"
        const val EXTRA_SEED = "seed"
        const val EXTRA_HOST_BEGINS = "hostBegins"

        private const val REQ_CAMERA = 9001
        private const val TICK_MS = 50L
        private const val TICK_HZ = 20f
        private const val MOVE_SPEED_MPS = 2.6f
        private const val FIRE_COOLDOWN_MS = 260L
        private const val BEAM_TTL_MS = 140L
        private const val ARENA_RADIUS = 12f
    }
}
