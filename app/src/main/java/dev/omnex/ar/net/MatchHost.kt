/*
 * OMNEX AR — match host.
 * Owns the authoritative GameWorld, the WebSocket server and the LAN beacon. Everything that
 * mutates the world is funnelled onto one executor, so the game loop never races a socket.
 */
package dev.omnex.ar.net

import dev.omnex.ar.engine.GameMode
import dev.omnex.ar.engine.GameWorld
import dev.omnex.ar.engine.MatchConfig
import dev.omnex.ar.engine.MatchPhase
import dev.omnex.ar.engine.Team
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MatchHost(
    val config: MatchConfig,
    val lobbyName: String,
    private val port: Int = WsServer.DEFAULT_PORT,
    private val events: Events = Events(),
) {
    open class Events {
        open fun onWorldChanged(world: GameWorld) {}
        open fun onPeerCountChanged(count: Int) {}
        open fun onLog(message: String) {}
    }

    val world = GameWorld(config)

    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "lw-host").apply { isDaemon = true }
    }
    private val sequence = AtomicInteger(0)
    private val peerToPlayer = ConcurrentHashMap<String, String>()

    @Volatile private var running = false
    @Volatile private var resultBroadcast = false

    private val server = WsServer(
        port = port,
        onOpen = { peer -> events.onLog("peer connected: ${peer.remote}") },
        onText = { peer, text -> scheduler.execute { handle(peer, text) } },
        onClose = { peer -> scheduler.execute { handleDisconnect(peer) } },
    )

    private val beacon = LanBeacon(lobbyName, port, config.mode.name, config.maxPlayers)

    private var startedAt = 0L

    fun start(): Boolean {
        if (running) return true
        if (!server.start()) {
            events.onLog("port $port unavailable")
            return false
        }
        world.populateBots(config.botCount)
        beacon.players = 1
        beacon.start()
        running = true
        scheduler.scheduleAtFixedRate({ tickSafely() }, 0, TICK_MS, TimeUnit.MILLISECONDS)
        events.onLog("hosting '${lobbyName}' on port $port (${config.mode.label})")
        return true
    }

    fun stop() {
        running = false
        beacon.stop()
        server.stop()
        scheduler.shutdownNow()
        peerToPlayer.clear()
    }

    /** Host-initiated start. Bots and connected humans all get the same 3-second countdown. */
    fun beginMatch(delayMillis: Long = 3000L) {
        scheduler.execute {
            if (world.phase == MatchPhase.RUNNING) return@execute
            server.broadcast(Protocol.countdown(delayMillis))
            scheduler.schedule({
                if (world.phase != MatchPhase.RUNNING) {
                    world.start(System.currentTimeMillis())
                    resultBroadcast = false
                    events.onWorldChanged(world)
                }
            }, delayMillis, TimeUnit.MILLISECONDS)
        }
    }

    private fun tickSafely() {
        try {
            val now = System.currentTimeMillis()
            world.tick(now)
            if (world.phase == MatchPhase.RUNNING) {
                server.broadcast(Protocol.snapshot(world, now))
            } else if (world.phase == MatchPhase.LOBBY) {
                if (now - startedAt > 500) {
                    startedAt = now
                    server.broadcast(Protocol.lobby(world.players.values))
                }
            } else if (world.phase == MatchPhase.ENDED && !resultBroadcast) {
                resultBroadcast = true
                server.broadcast(Protocol.ended(world.result()))
                events.onWorldChanged(world)
            }
            beacon.players = world.players.count { it.value.connected || it.value.isBot }
            events.onWorldChanged(world)
        } catch (t: Throwable) {
            events.onLog("tick error: ${t.message}")
        }
    }

    private fun handle(peer: WsServer.ServerPeer, text: String) {
        when (textType(text)) {
            "hello" -> onHello(peer, text)
            "input" -> onInput(peer, text)
            "fire" -> onFire(peer)
            "ping" -> onPing(peer, text)
            "begin" -> if (world.phase != MatchPhase.RUNNING) beginMatch()
            "leave" -> handleDisconnect(peer)
            else -> Unit
        }
    }

    private fun textType(text: String): String =
        try {
            org.json.JSONObject(text).optString("t")
        } catch (_: Exception) {
            ""
        }

    private fun onHello(peer: WsServer.ServerPeer, text: String) {
        if (peerToPlayer.containsKey(peer.id)) return
        if (!world.canJoin()) {
            peer.send(Protocol.error("Lobby full"))
            peer.close()
            return
        }
        val json = org.json.JSONObject(text)
        val name = json.optString("n").take(14).ifBlank { "OPERATOR" }
        val requestedTeam = Team.fromWire(json.optString("team"))
        val team = if (!config.teamBased) Team.NONE else balanceTeam(requestedTeam)
        val id = "p${sequence.incrementAndGet()}"
        val player = world.addPlayer(name = name, team = team, id = id)
        player.connected = true
        peerToPlayer[peer.id] = id
        peer.send(Protocol.welcome(id, name, config.mode, config.durationSeconds, team, config.seed))
        server.broadcast(Protocol.lobby(world.players.values))
        events.onPeerCountChanged(server.peerCount)
        events.onWorldChanged(world)
    }

    private fun balanceTeam(requested: Team): Team {
        val cyan = world.players.values.count { it.team == Team.CYAN }
        val magenta = world.players.values.count { it.team == Team.MAGENTA }
        return when {
            requested == Team.CYAN && cyan <= magenta -> Team.CYAN
            requested == Team.MAGENTA && magenta <= cyan -> Team.MAGENTA
            cyan <= magenta -> Team.CYAN
            else -> Team.MAGENTA
        }
    }

    private fun onInput(peer: WsServer.ServerPeer, text: String) {
        val playerId = peerToPlayer[peer.id] ?: return
        val json = try {
            org.json.JSONObject(text)
        } catch (_: Exception) {
            return
        }
        val p = json.optJSONArray("p")
        val a = json.optJSONArray("a")
        val position = if (p != null && p.length() >= 3) {
            dev.omnex.ar.engine.Vec3(p.optDouble(0).toFloat(), 0f, p.optDouble(2).toFloat())
        } else null
        val aim = if (a != null && a.length() >= 3) {
            dev.omnex.ar.engine.Vec3(a.optDouble(0).toFloat(), a.optDouble(1).toFloat(), a.optDouble(2).toFloat())
        } else null
        world.updateInput(playerId, position, aim)
    }

    private fun onFire(peer: WsServer.ServerPeer) {
        val playerId = peerToPlayer[peer.id] ?: return
        val now = System.currentTimeMillis()
        val outcome = world.fire(playerId, now)
        if (!outcome.fired || outcome.victimId == null) return
        val victim = world.players[outcome.victimId] ?: return
        val event = Protocol.hit(playerId, victim.id, outcome.damage, outcome.headshot, victim.health)
        server.broadcast(event)
    }

    private fun onPing(peer: WsServer.ServerPeer, text: String) {
        val ts = try {
            org.json.JSONObject(text).optLong("ts")
        } catch (_: Exception) {
            0L
        }
        peer.send(Protocol.pong(ts, System.currentTimeMillis()))
    }

    private fun handleDisconnect(peer: WsServer.ServerPeer) {
        val playerId = peerToPlayer.remove(peer.id) ?: return
        world.removePlayer(playerId)
        server.broadcast(Protocol.lobby(world.players.values))
        events.onPeerCountChanged(server.peerCount)
        events.onWorldChanged(world)
        events.onLog("peer left: $playerId")
    }

    fun localAddressHint(): String = "port $port"

    companion object {
        private const val TICK_MS = 50L
    }
}
