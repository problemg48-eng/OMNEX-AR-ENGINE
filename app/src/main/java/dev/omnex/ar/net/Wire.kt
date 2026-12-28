/*
 * OMNEX AR — RFC 6455 wire layer.
 *
 * Hand-rolled on purpose: the app needs an authoritative host that any phone can run from a
 * Wi-Fi hotspot, and pulling a full server framework into a game APK is dead weight. Only the
 * subset a game needs is implemented — text/binary frames, fragmentation, ping/pong, close.
 * No Android imports, so the codec runs under plain JVM tests.
 */
package dev.omnex.ar.net

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

object Ws {

    const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

    const val OP_CONTINUATION = 0x0
    const val OP_TEXT = 0x1
    const val OP_BINARY = 0x2
    const val OP_CLOSE = 0x8
    const val OP_PING = 0x9
    const val OP_PONG = 0xA

    /** Sec-WebSocket-Accept = base64(sha1(key + GUID)). */
    fun acceptKey(clientKey: String): String {
        val sha1 = MessageDigest.getInstance("SHA-1")
        return base64(sha1.digest((clientKey.trim() + GUID).toByteArray(Charsets.US_ASCII)))
    }

    fun base64(data: ByteArray): String {
        val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(table[(triple shr 18) and 0x3F])
            sb.append(table[(triple shr 12) and 0x3F])
            sb.append(if (i + 1 < data.size) table[(triple shr 6) and 0x3F] else '=')
            sb.append(if (i + 2 < data.size) table[triple and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    fun randomKey(random: java.util.Random = java.util.Random()): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return base64(bytes)
    }

    /** Extracts a header value from a raw HTTP request block (case-insensitive). */
    fun header(requestBlock: String, name: String): String? {
        for (line in requestBlock.split("\r\n")) {
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            if (line.substring(0, idx).trim().equals(name, ignoreCase = true)) {
                return line.substring(idx + 1).trim()
            }
        }
        return null
    }
}

data class WsMessage(val opcode: Int, val payload: ByteArray) {
    val text: String get() = String(payload, Charsets.UTF_8)
}

/**
 * Framed, blocking WebSocket connection over an already-upgraded socket stream.
 * Thread-safe for concurrent senders; exactly one reader thread is expected.
 */
class WebSocketConnection(
    private val input: InputStream,
    private val output: OutputStream,
    private val maskOutgoing: Boolean,
) {
    private val writeLock = Any()

    /** Reads one complete application message. Control frames are returned as-is. */
    fun readMessage(): WsMessage {
        var opcode = -1
        var assembled: java.io.ByteArrayOutputStream? = null

        while (true) {
            val b0 = input.read()
            if (b0 < 0) throw EOFException("peer closed")
            val fin = (b0 and 0x80) != 0
            val frameOpcode = b0 and 0x0F

            val b1 = input.read()
            if (b1 < 0) throw EOFException("peer closed mid-frame")
            val masked = (b1 and 0x80) != 0
            var length = (b1 and 0x7F).toLong()

            if (length == 126L) {
                length = ((readByte() shl 8) or readByte()).toLong()
            } else if (length == 127L) {
                var acc = 0L
                repeat(8) { acc = (acc shl 8) or readByte().toLong() }
                length = acc
            }
            if (length < 0 || length > MAX_PAYLOAD) throw IOException("frame too large: $length")

            val mask = if (masked) ByteArray(4) { readByte().toByte() } else null
            val payload = ByteArray(length.toInt())
            var read = 0
            while (read < payload.size) {
                val n = input.read(payload, read, payload.size - read)
                if (n < 0) throw EOFException("truncated payload")
                read += n
            }
            if (mask != null) {
                for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            }

            if (frameOpcode >= 0x8) return WsMessage(frameOpcode, payload)

            if (frameOpcode != Ws.OP_CONTINUATION) {
                opcode = frameOpcode
                assembled = java.io.ByteArrayOutputStream()
            } else if (assembled == null) {
                throw IOException("continuation without initial frame")
            }
            assembled!!.write(payload)
            if (fin) return WsMessage(if (opcode < 0) Ws.OP_TEXT else opcode, assembled.toByteArray())
        }
    }

    fun sendText(text: String) = sendFrame(Ws.OP_TEXT, text.toByteArray(Charsets.UTF_8))

    fun sendBinary(data: ByteArray) = sendFrame(Ws.OP_BINARY, data)

    fun sendPing(payload: ByteArray = ByteArray(0)) = sendFrame(Ws.OP_PING, payload)

    fun sendPong(payload: ByteArray) = sendFrame(Ws.OP_PONG, payload)

    fun sendClose(code: Int = 1000) {
        val payload = byteArrayOf(((code shr 8) and 0xFF).toByte(), (code and 0xFF).toByte())
        try {
            sendFrame(Ws.OP_CLOSE, payload)
        } catch (_: IOException) {
            // peer already gone
        }
    }

    fun sendFrame(opcode: Int, payload: ByteArray) {
        synchronized(writeLock) {
            val header = java.io.ByteArrayOutputStream(14)
            header.write(0x80 or (opcode and 0x0F))
            val maskBit = if (maskOutgoing) 0x80 else 0x00
            when {
                payload.size <= 125 -> header.write(maskBit or payload.size)
                payload.size <= 0xFFFF -> {
                    header.write(maskBit or 126)
                    header.write((payload.size shr 8) and 0xFF)
                    header.write(payload.size and 0xFF)
                }
                else -> {
                    header.write(maskBit or 127)
                    var len = payload.size.toLong()
                    val tmp = ByteArray(8)
                    for (i in 7 downTo 0) {
                        tmp[i] = (len and 0xFF).toByte()
                        len = len shr 8
                    }
                    header.write(tmp)
                }
            }
            if (maskOutgoing) {
                val mask = ByteArray(4) { (Math.random() * 256).toInt().toByte() }
                header.write(mask)
                val maskedPayload = ByteArray(payload.size) { i ->
                    (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
                output.write(header.toByteArray())
                output.write(maskedPayload)
            } else {
                output.write(header.toByteArray())
                output.write(payload)
            }
            output.flush()
        }
    }

    private fun readByte(): Int {
        val v = input.read()
        if (v < 0) throw EOFException("truncated frame")
        return v
    }

    companion object {
        private const val MAX_PAYLOAD = 1L * 1024 * 1024
    }
}

/** Parses the server's 101 response and validates Sec-WebSocket-Accept. */
fun validateHandshakeResponse(block: String, expectedKey: String): Boolean {
    val statusLine = block.lineSequence().firstOrNull() ?: return false
    if (!statusLine.contains("101")) return false
    val accept = Ws.header(block, "Sec-WebSocket-Accept") ?: return false
    return accept == Ws.acceptKey(expectedKey)
}
