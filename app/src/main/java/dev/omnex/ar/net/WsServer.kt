/*
 * OMNEX AR — LAN authoritative host.
 * Accepts WebSocket peers on the local network (or hotspot), owns one GameWorld, and ticks it
 * at a fixed rate. All world mutation happens on the tick executor, so the simulation stays
 * single-threaded while the socket threads only enqueue work.
 */
package dev.omnex.ar.net

import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException

class WsServer(
    private val port: Int,
    private val onOpen: (ServerPeer) -> Unit,
    private val onText: (ServerPeer, String) -> Unit,
    private val onClose: (ServerPeer) -> Unit,
) {
    interface PeerSink {
        fun send(text: String)
    }

    class ServerPeer(
        val id: String,
        val remote: String,
        private val connection: WebSocketConnection,
    ) : PeerSink {
        @Volatile
        var closed: Boolean = false
            private set

        override fun send(text: String) {
            if (closed) return
            try {
                connection.sendText(text)
            } catch (_: IOException) {
                closed = true
            }
        }

        fun close() {
            if (closed) return
            closed = true
            connection.sendClose()
        }
    }

    @Volatile
    private var running = false
    private var serverSocket: ServerSocket? = null
    private val peers = java.util.concurrent.ConcurrentHashMap<String, ServerPeer>()

    val peerCount: Int get() = peers.size

    fun start(): Boolean {
        if (running) return true
        return try {
            serverSocket = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port))
            }
            running = true
            Thread({ acceptLoop() }, "lw-ws-accept").apply { isDaemon = true }.start()
            true
        } catch (e: IOException) {
            running = false
            false
        }
    }

    fun stop() {
        running = false
        peers.values.forEach { it.close() }
        peers.clear()
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        }
        serverSocket = null
    }

    fun broadcast(text: String) {
        for (peer in peers.values) peer.send(text)
    }

    fun sendTo(peerId: String, text: String) {
        peers[peerId]?.send(text)
    }

    private fun acceptLoop() {
        val ss = serverSocket ?: return
        var counter = 0
        while (running) {
            val socket = try {
                ss.accept()
            } catch (_: SocketException) {
                break
            } catch (_: IOException) {
                break
            }
            counter++
            Thread({ serve(socket, counter) }, "lw-ws-peer-$counter").apply { isDaemon = true }.start()
        }
    }

    private fun serve(socket: java.net.Socket, index: Int) {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = socket.getInputStream()
            val output = socket.getOutputStream()

            val request = readHandshakeRequest(input) ?: run {
                socket.close()
                return
            }
            val key = Ws.header(request, "Sec-WebSocket-Key")
            val upgrade = Ws.header(request, "Upgrade")
            if (key == null || upgrade == null || !upgrade.equals("websocket", ignoreCase = true)) {
                output.write("HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n".toByteArray())
                output.flush()
                socket.close()
                return
            }

            val response = buildString {
                append("HTTP/1.1 101 Switching Protocols\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Accept: ").append(Ws.acceptKey(key)).append("\r\n\r\n")
            }
            output.write(response.toByteArray(Charsets.US_ASCII))
            output.flush()
            socket.soTimeout = 0

            val connection = WebSocketConnection(input, output, maskOutgoing = false)
            val peer = ServerPeer("peer-$index", socket.inetAddress?.hostAddress ?: "?", connection)
            peers[peer.id] = peer
            onOpen(peer)

            while (running && !peer.closed) {
                val message = connection.readMessage()
                when (message.opcode) {
                    Ws.OP_TEXT, Ws.OP_BINARY -> onText(peer, message.text)
                    Ws.OP_PING -> connection.sendPong(message.payload)
                    Ws.OP_CLOSE -> break
                    else -> Unit
                }
            }
        } catch (_: IOException) {
            // connection died; fall through to cleanup
        } catch (_: IllegalStateException) {
        } finally {
            val peer = peers.remove("peer-$index")
            if (peer != null) {
                peer.close()
                onClose(peer)
            }
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun readHandshakeRequest(input: java.io.InputStream): String? {
        val buffer = java.io.ByteArrayOutputStream()
        var matched = 0
        val terminator = byteArrayOf(13, 10, 13, 10)
        while (buffer.size() < MAX_HANDSHAKE_BYTES) {
            val b = input.read()
            if (b < 0) return null
            buffer.write(b)
            matched = if (b.toByte() == terminator[matched]) matched + 1 else if (b.toByte() == terminator[0]) 1 else 0
            if (matched == 4) return buffer.toString("UTF-8")
        }
        return null
    }

    companion object {
        const val DEFAULT_PORT = 47901
        private const val HANDSHAKE_TIMEOUT_MS = 8000
        private const val MAX_HANDSHAKE_BYTES = 16 * 1024
    }
}
