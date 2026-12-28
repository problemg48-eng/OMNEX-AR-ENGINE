package dev.omnex.ar

import dev.omnex.ar.net.Ws
import dev.omnex.ar.net.WebSocketConnection
import dev.omnex.ar.net.validateHandshakeResponse
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class WireCodecTest {

    @Test
    fun rfc6455AcceptKeyVector() {
        // RFC 6455 §1.3 worked example.
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", Ws.acceptKey("dGhlIHNhbXBsZSBub25jZQ=="))
    }

    @Test
    fun handshakeValidationRejectsBadAccept() {
        val key = "dGhlIHNhbXBsZSBub25jZQ=="
        val good = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nSec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n\r\n"
        assertTrue(validateHandshakeResponse(good, key))
        val bad = good.replace("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", "AAAAAAAAAAAAAAAAAAAAAAAAAAA=")
        assertFalse(validateHandshakeResponse(bad, key))
        assertFalse(validateHandshakeResponse("HTTP/1.1 400 Bad Request\r\n\r\n", key))
    }

    @Test
    fun headerLookupIsCaseInsensitive() {
        val block = "GET / HTTP/1.1\r\nHost: x\r\nsec-websocket-key: abc\r\n\r\n"
        assertEquals("abc", Ws.header(block, "Sec-WebSocket-Key"))
    }

    private fun writeMasked(opcode: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val conn = WebSocketConnection(ByteArrayInputStream(ByteArray(0)), out, maskOutgoing = true)
        conn.sendFrame(opcode, payload)
        return out.toByteArray()
    }

    private fun readSingle(bytes: ByteArray): Pair<Int, ByteArray> {
        val conn = WebSocketConnection(ByteArrayInputStream(bytes), ByteArrayOutputStream(), maskOutgoing = false)
        val msg = conn.readMessage()
        return msg.opcode to msg.payload
    }

    @Test
    fun maskedFramesRoundTripAtEveryLengthBucket() {
        for (size in intArrayOf(0, 5, 125, 126, 65535, 70000)) {
            val payload = ByteArray(size) { (it % 251).toByte() }
            val frame = writeMasked(Ws.OP_TEXT, payload)
            val (opcode, decoded) = readSingle(frame)
            assertEquals("opcode at size $size", Ws.OP_TEXT, opcode)
            assertArrayEquals("payload at size $size", payload, decoded)
        }
    }

    @Test
    fun fragmentedTextMessageIsReassembled() {
        // First fragment: FIN=0 opcode=text, unmasked payload "hel"
        // Second fragment: FIN=1 opcode=continuation, unmasked payload "lo"
        val first = byteArrayOf(0x01, 0x03) + "hel".toByteArray()
        val second = byteArrayOf(0x80.toByte(), 0x02) + "lo".toByteArray()
        val (opcode, payload) = readSingle(first + second)
        assertEquals(Ws.OP_TEXT, opcode)
        assertEquals("hello", String(payload))
    }

    @Test
    fun controlFramesAreReturnedWithOpcode() {
        val ping = writeMasked(Ws.OP_PING, "hi".toByteArray())
        val (opcode, payload) = readSingle(ping)
        assertEquals(Ws.OP_PING, opcode)
        assertArrayEquals("hi".toByteArray(), payload)
    }

    @Test
    fun base64MatchesKnownVector() {
        assertEquals("TWFu", Ws.base64("Man".toByteArray()))
        assertEquals("TWE=", Ws.base64("Ma".toByteArray()))
        assertEquals("TQ==", Ws.base64("M".toByteArray()))
    }
}
