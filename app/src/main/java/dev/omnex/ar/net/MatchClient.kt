/*
 * OMNEX AR — match client.
 * Wraps the socket with the bits a real-time game needs: throttled input, snapshot access for
 * the render thread, ping/RTT sampling and clean disconnect callbacks.
 */
package dev.omnex.ar.net

import dev.omnex.ar.engine.GameMode
import dev.omnex.ar.engine.Team
import dev.omnex.ar.engine.Vec3
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class MatchClient(
    private val host: String,
    private val port: Int,
    private val listener: Listener,
) {
    interface Listener {
        fun onConnected(id: String, name: String, mode: GameMode, durationSeconds: Int, team: Team)
        fun onLobby(players: List<LobbyPlayer>)
        fun onCountdown(startsInMillis: Long) {}
        fun onSnapshot(snapshot: Incoming.Snapshot)
        fun onHit(hit: Incoming.Hit)
        fun onEnded(result: RemoteResult)
        fun onDisconnected(reason: String)
        fun onProtocolError(message: String) {}
    }

    @Volatile var latestSnapshot: Incoming.Snapshot? = null
        private set
    @Volatile var localId: String = ""
        private set
    @Volatile var localTeam: Team = Team.NONE
        private set
    @Volatile var latencyMillis: Int = 0
        private set
    @Volatile var isRunning: Boolean = false
        private set

    private val client: WsClient = WsClient(
        host = host,
        port = port,
        onOpen = { },
        onText = { _, text -> handleText(text) },
        onClosed = { _, reason ->
            isRunning = false
            listener.onDisconnected(reason)
        },
    )

    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "lw-client-net").apply { isDaemon = true }
    }

    fun connect(playerName: String, team: Team, durationGuessSeconds: Int = 300): Boolean {
        val ok = client.connect()
        if (!ok) return false
        isRunning = true
        client.send(Protocol.hello(playerName, team))
        scheduler.scheduleAtFixedRate({ client.send(Protocol.ping(System.currentTimeMillis())) }, 1500, 2500, TimeUnit.MILLISECONDS)
        return true
    }

    fun sendInput(position: Vec3, aim: Vec3) {
        if (!isRunning) return
        client.send(Protocol.input(position, aim))
    }

    fun fire() {
        if (!isRunning) return
        client.send(Protocol.fire())
    }

    fun requestStart() {
        if (!isRunning) return
        client.send(Protocol.requestStart())
    }

    fun close() {
        isRunning = false
        scheduler.shutdownNow()
        try {
            client.send(Protocol.leave())
        } catch (_: Exception) {
        }
        client.close("client quit")
    }

    private fun handleText(text: String) {
        when (val message = Protocol.parse(text)) {
            is Incoming.Welcome -> {
                localId = message.id
                localTeam = message.team
                listener.onConnected(message.id, message.name, message.mode, message.durationSeconds, message.team)
            }
            is Incoming.Lobby -> listener.onLobby(message.players)
            is Incoming.Countdown -> listener.onCountdown(message.startsInMillis)
            is Incoming.Snapshot -> {
                latestSnapshot = message
                listener.onSnapshot(message)
            }
            is Incoming.Hit -> listener.onHit(message)
            is Incoming.Ended -> listener.onEnded(message.result)
            is Incoming.Pong -> {
                latencyMillis = (System.currentTimeMillis() - message.clientTime).toInt().coerceIn(0, 999)
            }
            is Incoming.Error -> listener.onProtocolError(message.message)
            is Incoming.Unknown -> listener.onProtocolError("unsupported message: ${message.type}")
        }
    }
}
