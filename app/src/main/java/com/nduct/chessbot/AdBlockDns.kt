package com.nduct.chessbot

import java.net.InetAddress
import java.util.Locale

internal object AdBlockDns {
    const val LOCAL_ADDRESS = "198.18.0.1"
    const val SERVER_ADDRESS = "198.18.0.2"
    const val MTU = 4096
    const val SERVER_FAILURE = 2
    const val NAME_ERROR = 3

    private const val IP_HEADER = 20
    private const val UDP_HEADER = 8
    private const val DNS_HEADER = 12
    private const val DNS_PORT = 53
    private val serverAddress = InetAddress.getByName(SERVER_ADDRESS).address

    // Use domains dedicated to ads so the Duolingo lesson and account hosts still resolve.
    private val adDomains = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "applovin.com", "applvn.com", "unityads.unity3d.com", "unityads.unity.com",
        "vungle.com", "an.facebook.com"
    )

    class Request(
        private val clientAddress: ByteArray,
        private val clientPort: Int,
        val query: ByteArray,
        private val questionEnd: Int,
        val blocked: Boolean
    ) {
        fun error(code: Int): ByteArray {
            val answer = query.copyOf(questionEnd)
            // Preserve RD and CD. Answer with recursion available and no resource records.
            answer[2] = (0x80 or (query.u8(2) and 1)).toByte()
            answer[3] = (0x80 or (query.u8(3) and 0x10) or code).toByte()
            answer.fill(0, fromIndex = 6, toIndex = DNS_HEADER)
            return packetFor(answer)
        }

        fun answer(message: ByteArray): ByteArray {
            if (message.size !in DNS_HEADER..(MTU - IP_HEADER - UDP_HEADER) || message.u8(2) and 0x80 == 0) {
                return error(SERVER_FAILURE)
            }
            return packetFor(message)
        }

        private fun packetFor(message: ByteArray): ByteArray {
            val dnsOffset = IP_HEADER + UDP_HEADER
            val packet = ByteArray(dnsOffset + message.size)
            packet[0] = 0x45
            packet.put16(2, packet.size)
            packet.put16(6, 0x4000)
            packet[8] = 64
            packet[9] = 17
            serverAddress.copyInto(packet, 12)
            clientAddress.copyInto(packet, 16)
            packet.put16(10, ipv4Checksum(packet))
            packet.put16(IP_HEADER, DNS_PORT)
            packet.put16(IP_HEADER + 2, clientPort)
            packet.put16(IP_HEADER + 4, UDP_HEADER + message.size)
            // An absent UDP checksum is valid on IPv4.
            message.copyInto(packet, dnsOffset)
            packet.put16(dnsOffset, query.u16(0))
            return packet
        }
    }

    fun read(packet: ByteArray, length: Int): Request? {
        if (length !in (IP_HEADER + UDP_HEADER + DNS_HEADER)..packet.size) return null
        if (packet.u8(0) ushr 4 != 4 || packet.u8(9) != 17 || packet.u16(6) and 0x3fff != 0) return null
        if (!serverAddress.indices.all { packet[16 + it] == serverAddress[it] }) return null
        val headerLength = (packet.u8(0) and 15) * 4
        val totalLength = packet.u16(2)
        if (headerLength < IP_HEADER || totalLength !in (headerLength + UDP_HEADER + DNS_HEADER)..length) return null

        val clientPort = packet.u16(headerLength)
        if (clientPort == 0 || packet.u16(headerLength + 2) != DNS_PORT ||
            packet.u16(headerLength + 4) != totalLength - headerLength
        ) return null

        val query = packet.copyOfRange(headerLength + UDP_HEADER, totalLength)
        if (query.u8(2) and 0xf8 != 0 || query.u16(4) != 1) return null

        val labels = mutableListOf<String>()
        var cursor = DNS_HEADER
        while (cursor < query.size) {
            val labelLength = query.u8(cursor++)
            if (labelLength == 0) break
            // The first question consists of uncompressed labels.
            if (labelLength > 63 || cursor + labelLength >= query.size) return null
            labels.add(query.decodeToString(cursor, cursor + labelLength))
            cursor += labelLength
        }
        if (cursor > DNS_HEADER + 255 || cursor + 4 > query.size) return null

        val host = labels.joinToString(".").lowercase(Locale.ROOT)
        val blocked = query.u16(cursor + 2) == 1 && adDomains.any { host == it || host.endsWith("." + it) }
        return Request(packet.copyOfRange(12, 16), clientPort, query, cursor + 4, blocked)
    }

    private fun ipv4Checksum(packet: ByteArray): Int {
        var sum = 0
        for (index in 0 until IP_HEADER step 2) sum += packet.u16(index)
        while (sum ushr 16 != 0) sum = (sum and 0xffff) + (sum ushr 16)
        return sum.inv() and 0xffff
    }

    private fun ByteArray.u8(offset: Int) = this[offset].toInt() and 0xff

    private fun ByteArray.u16(offset: Int) = (u8(offset) shl 8) or u8(offset + 1)

    private fun ByteArray.put16(offset: Int, value: Int) {
        this[offset] = (value ushr 8).toByte()
        this[offset + 1] = value.toByte()
    }
}

