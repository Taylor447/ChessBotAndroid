package com.nduct.chessbot

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockDnsTest {
    @Test
    fun matchesAdHostAndSubdomainsButKeepsLessonHosts() {
        assertTrue(parse("doubleclick.net").blocked)
        assertTrue(parse("GoogleAds.G.DoubleClick.NET", type = 28).blocked)
        assertTrue(parse("PAGEAD2.GOOGLESYNDICATION.COM", type = 65).blocked)
        assertFalse(parse("notdoubleclick.net").blocked)
        assertFalse(parse("doubleclick.net.duolingo.com").blocked)
        assertFalse(parse("www.duolingo.com").blocked)
        assertFalse(parse("static.duolingo.com").blocked)
        assertFalse(parse("accounts.google.com").blocked)
    }

    @Test
    fun blockedQueryReturnsAnIpv4NameErrorToItsOriginalClient() {
        val input = packet("googleads.g.doubleclick.net")
        val request = AdBlockDns.read(input, input.size)!!
        val reply = request.error(AdBlockDns.NAME_ERROR)
        val header = ByteBuffer.wrap(reply)
        assertEquals(reply.size, header.getShort(2).toInt() and 0xffff)
        assertArrayEquals(input.copyOfRange(16, 20), reply.copyOfRange(12, 16))
        assertArrayEquals(input.copyOfRange(12, 16), reply.copyOfRange(16, 20))
        assertEquals(53, header.getShort(20).toInt())
        assertEquals(41000, header.getShort(22).toInt() and 0xffff)
        assertEquals(0x1234, header.getShort(28).toInt())
        assertEquals(0x8183, header.getShort(30).toInt() and 0xffff)
        assertEquals(1, header.getShort(32).toInt())
        assertEquals(0, header.getShort(34).toInt())
        assertArrayEquals(input.copyOfRange(40, input.size), reply.copyOfRange(40, reply.size))
        val sum = (0 until 20 step 2).sumOf { header.getShort(it).toInt() and 0xffff }
        assertEquals(0xffff, (sum and 0xffff) + (sum ushr 16))
    }

    @Test
    fun upstreamAnswerUsesOriginalDnsId() {
        val request = parse("www.duolingo.com")
        val upstream = request.query.copyOf().apply {
            this[0] = 0x21
            this[2] = 0x81.toByte()
            this[3] = 0x80.toByte()
        }
        val reply = request.answer(upstream)
        val expected = upstream.copyOf().apply { this[0] = 0x12 }
        assertArrayEquals(expected, reply.copyOfRange(28, reply.size))

        val failed = request.answer(byteArrayOf(0))
        assertEquals(0x82, failed[31].toInt() and 0xff)
    }

    @Test
    fun ignoresForeignRoutesAndMalformedPackets() {
        val input = packet("doubleclick.net")
        assertNull(AdBlockDns.read(input, input.size - 1))
        assertNull(AdBlockDns.read(input.copyOf().apply { this[19] = 3 }, input.size))
        assertNull(AdBlockDns.read(input.copyOf().apply { this[23] = 54 }, input.size))
        assertNull(AdBlockDns.read(input.copyOf().apply { this[6] = 0x20 }, input.size))
        assertNull(AdBlockDns.read(input.copyOf().apply { this[40] = 0xc0.toByte() }, input.size))
    }

    private fun parse(host: String, type: Int = 1): AdBlockDns.Request {
        val input = packet(host, type)
        return AdBlockDns.read(input, input.size)!!
    }

    private fun packet(host: String, type: Int = 1): ByteArray {
        val message = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            for (label in host.split('.')) {
                val bytes = label.toByteArray()
                write(bytes.size)
                write(bytes)
            }
            write(byteArrayOf(0, 0, type.toByte(), 0, 1))
        }.toByteArray()

        val packet = ByteBuffer.allocate(28 + message.size)
        packet.put(0, 0x45)
        packet.putShort(2, packet.capacity().toShort())
        packet.put(9, 17)
        packet.position(12)
        packet.put(byteArrayOf(198.toByte(), 18, 0, 1, 198.toByte(), 18, 0, 2))
        packet.putShort(41000.toShort())
        packet.putShort(53)
        packet.putShort((8 + message.size).toShort())
        packet.putShort(0)
        packet.put(message)
        return packet.array()
    }
}

