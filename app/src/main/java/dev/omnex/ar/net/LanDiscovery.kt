/*
 * OMNEX AR — LAN discovery.
 * UDP broadcast beacon + listener so a phone on the same Wi-Fi (or the host's hotspot) can find
 * a match without typing an IP. Beacons are tiny, signed with a magic prefix, and carry no
 * secrets — the WebSocket handshake is the real gate.
 */
package dev.omnex.ar.net

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException

data class DiscoveredLobby(
    val name: String,
    val host: String,
    val port: Int,
    val players: Int,
    val maxPlayers: Int,
    val mode: String,
    val lastSeenMillis: Long,
)

class LanBeacon(
    private val lobbyName: String,
    private val port: Int = WsServer.DEFAULT_PORT,
    private val mode: String = "FREE_PLAY",
    private val maxPlayers: Int = 8,
) {
    @Volatile private var running = false
    private var thread: Thread? = null
    private var socket: DatagramSocket? = null

    @Volatile var players: Int = 1
    @Volatile var isOpen: Boolean = true

    fun start(): Boolean {
        if (running) return true
        return try {
            socket = DatagramSocket().apply {
                broadcast = true
                reuseAddress = true
            }
            running = true
            thread = Thread({
                val payloadTemplate = { "$MAGIC|$lobbyName|$port|$players|$maxPlayers|$mode|${if (isOpen) 1 else 0}" }
                val address = InetAddress.getByName("255.255.255.255")
                while (running) {
                    try {
                        val bytes = payloadTemplate().toByteArray(Charsets.UTF_8)
                        socket?.send(DatagramPacket(bytes, bytes.size, address, DISCOVERY_PORT))
                    } catch (_: IOException) {
                    }
                    try {
                        Thread.sleep(1200)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }, "lw-beacon").apply { isDaemon = true }
            thread?.start()
            true
        } catch (e: SocketException) {
            running = false
            false
        }
    }

    fun stop() {
        running = false
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        thread?.interrupt()
        thread = null
    }

    companion object {
        const val DISCOVERY_PORT = 47902
        const val MAGIC = "LIGHTWARS1"
    }
}

class LanBrowser {
    @Volatile private var running = false
    private var thread: Thread? = null
    private var socket: DatagramSocket? = null
    private val found = LinkedHashMap<String, DiscoveredLobby>()

    fun start(onChange: (List<DiscoveredLobby>) -> Unit): Boolean {
        if (running) return true
        return try {
            socket = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(LanBeacon.DISCOVERY_PORT))
                soTimeout = 700
            }
            running = true
            thread = Thread({
                val buffer = ByteArray(512)
                while (running) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket?.receive(packet)
                        val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val parsed = parseBeacon(text, packet.address?.hostAddress ?: continue)
                        if (parsed != null) {
                            found[parsed.host] = parsed
                            onChange(found.values.sortedByDescending { it.lastSeenMillis })
                        }
                    } catch (_: SocketTimeoutException) {
                        // prune stale lobbies so the list does not fossilise
                        val now = System.currentTimeMillis()
                        val removed = found.entries.removeAll { now - it.value.lastSeenMillis > 6000 }
                        if (removed) onChange(found.values.toList())
                    } catch (_: IOException) {
                        if (!running) break
                    }
                }
            }, "lw-browser").apply { isDaemon = true }
            thread?.start()
            true
        } catch (e: SocketException) {
            running = false
            false
        }
    }

    fun stop() {
        running = false
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        thread?.interrupt()
        thread = null
        found.clear()
    }

    fun current(): List<DiscoveredLobby> = found.values.toList()

    private fun parseBeacon(text: String, host: String): DiscoveredLobby? {
        val parts = text.split('|')
        if (parts.size < 7 || parts[0] != LanBeacon.MAGIC) return null
        return try {
            DiscoveredLobby(
                name = parts[1].ifBlank { "LIGHT WARS" },
                host = host,
                port = parts[2].toIntOrNull() ?: WsServer.DEFAULT_PORT,
                players = parts[3].toIntOrNull() ?: 0,
                maxPlayers = parts[4].toIntOrNull() ?: 8,
                mode = parts[5],
                lastSeenMillis = System.currentTimeMillis(),
            )
        } catch (_: Exception) {
            null
        }
    }
}
