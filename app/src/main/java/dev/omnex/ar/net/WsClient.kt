/*
 * OMNEX AR — client socket wrapper.
 * Blocking reader thread + serialized writes, tuned for phone Wi-Fi: explicit TCP_NODELAY,
 * a handshake timeout, and a clean callback contract so the UI layer never touches sockets.
 */
package dev.omnex.ar.net

import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

class WsClient(
    private val host: String,
    private val port: Int,
    private val onOpen: (WsClient) -> Unit,
    private val onText: (WsClient, String) -> Unit,
    private val onClosed: (WsClient, String) -> Unit,
) {
    @Volatile
    private var socket: Socket? = null
    private var connection: WebSocketConnection? = null
    @Volatile
    private var closed = false
    private var reader: Thread? = null

    val isConnected: Boolean get() = socket?.isConnected == true && !closed

    fun connect(): Boolean {
        return try {
            val s = Socket()
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            s.soTimeout = HANDSHAKE_TIMEOUT_MS

            val key = Ws.randomKey()
            val request = buildString {
                append("GET / HTTP/1.1\r\n")
                append("Host: ").append(host).append(':').append(port).append("\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Key: ").append(key).append("\r\n")
                append("Sec-WebSocket-Version: 13\r\n\r\n")
            }
            s.getOutputStream().write(request.toByteArray(Charsets.US_ASCII))
            s.getOutputStream().flush()

            val response = readResponse(s.getInputStream())
            if (response == null || !validateHandshakeResponse(response, key)) {
                s.close()
                onClosed(this, "handshake rejected")
                return false
            }

            s.soTimeout = 0
            socket = s
            connection = WebSocketConnection(s.getInputStream(), s.getOutputStream(), maskOutgoing = true)
            closed = false
            onOpen(this)
            reader = Thread({ readLoop() }, "lw-ws-client").apply { isDaemon = true; start() }
            true
        } catch (e: IOException) {
            closed = true
            onClosed(this, e.message ?: "connect failed")
            false
        }
    }

    fun send(text: String) {
        val c = connection ?: return
        try {
            c.sendText(text)
        } catch (e: IOException) {
            close("send failed: ${e.message}")
        }
    }

    fun close(reason: String = "closed") {
        if (closed) return
        closed = true
        try {
            connection?.sendClose()
        } catch (_: IOException) {
        }
        try {
            socket?.close()
        } catch (_: IOException) {
        }
        onClosed(this, reason)
    }

    private fun readLoop() {
        val c = connection ?: return
        try {
            while (!closed) {
                val message = c.readMessage()
                when (message.opcode) {
                    Ws.OP_TEXT, Ws.OP_BINARY -> onText(this, message.text)
                    Ws.OP_PING -> c.sendPong(message.payload)
                    Ws.OP_CLOSE -> break
                    else -> Unit
                }
            }
        } catch (_: IOException) {
        } finally {
            if (!closed) {
                closed = true
                try {
                    socket?.close()
                } catch (_: IOException) {
                }
                onClosed(this, "peer closed")
            }
        }
    }

    private fun readResponse(input: InputStream): String? {
        val buffer = java.io.ByteArrayOutputStream()
        var matched = 0
        val terminator = byteArrayOf(13, 10, 13, 10)
        while (buffer.size() < 16 * 1024) {
            val b = input.read()
            if (b < 0) return null
            buffer.write(b)
            matched = if (b.toByte() == terminator[matched]) matched + 1 else if (b.toByte() == terminator[0]) 1 else 0
            if (matched == 4) return buffer.toString("UTF-8")
        }
        return null
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 6000
        private const val HANDSHAKE_TIMEOUT_MS = 6000
    }
}
