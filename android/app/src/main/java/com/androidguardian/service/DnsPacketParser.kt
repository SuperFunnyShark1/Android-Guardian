package com.androidguardian.service

data class ParsedDnsPacket(
    val ipHeaderLen: Int,
    val srcIp: ByteArray,
    val dstIp: ByteArray,
    val srcPort: Int,
    val dstPort: Int,
    val dnsOffset: Int,
    val dnsPayload: ByteArray,
    val qname: String
)

/**
 * Pure JVM-testable IPv4/UDP/DNS parser and NXDOMAIN sinkhole builder for GuardianDnsVpnService.
 */
object DnsPacketParser {
    private const val IPPROTO_UDP = 17
    private const val DNS_PORT = 53

    fun parseIpv4UdpDns(packet: ByteArray, length: Int): ParsedDnsPacket? {
        if (length < 28) return null
        val version = (packet[0].toInt() ushr 4) and 0xF
        if (version != 4) return null
        val ihl = (packet[0].toInt() and 0xF) * 4
        if (ihl < 20 || length < ihl + 8) return null
        val proto = packet[9].toInt() and 0xFF
        if (proto != IPPROTO_UDP) return null

        val srcPort = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF)
        val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
        if (dstPort != DNS_PORT) return null

        val dnsOffset = ihl + 8
        val dnsLen = length - dnsOffset
        if (dnsLen < 12) return null

        val dnsPayload = packet.copyOfRange(dnsOffset, length)
        val qname = extractQName(dnsPayload) ?: return null

        return ParsedDnsPacket(
            ipHeaderLen = ihl,
            srcIp = packet.copyOfRange(12, 16),
            dstIp = packet.copyOfRange(16, 20),
            srcPort = srcPort,
            dstPort = dstPort,
            dnsOffset = dnsOffset,
            dnsPayload = dnsPayload,
            qname = qname
        )
    }

    fun extractQName(dnsPayload: ByteArray): String? {
        if (dnsPayload.size < 13) return null
        var idx = 12
        val labels = ArrayList<String>()
        while (idx < dnsPayload.size) {
            val len = dnsPayload[idx].toInt() and 0xFF
            if (len == 0) break
            if ((len and 0xC0) != 0) return null // compressed QNAME not valid in standard query header
            idx++
            if (idx + len > dnsPayload.size) return null
            val label = String(dnsPayload, idx, len, Charsets.US_ASCII)
            labels.add(label)
            idx += len
        }
        if (labels.isEmpty()) return null
        return labels.joinToString(".").lowercase()
    }

    fun buildNxdomainDnsPayload(queryDns: ByteArray): ByteArray {
        val resp = queryDns.copyOf()
        if (resp.size >= 4) {
            // QR=1 (0x80), keep OPCODE & RD
            resp[2] = ((resp[2].toInt() and 0x79) or 0x80).toByte()
            // RA=1 (0x80), RCODE=3 (NXDOMAIN)
            resp[3] = (0x80 or 0x03).toByte()
        }
        if (resp.size >= 12) {
            // Zero ANCOUNT, NSCOUNT, ARCOUNT
            for (i in 6 until 12) {
                resp[i] = 0
            }
        }
        return resp
    }

    fun buildIpv4UdpResponse(request: ParsedDnsPacket, dnsResponsePayload: ByteArray): ByteArray {
        val ipHeaderLen = 20
        val udpLen = 8 + dnsResponsePayload.size
        val totalLen = ipHeaderLen + udpLen
        val out = ByteArray(totalLen)

        // IPv4 Header
        out[0] = 0x45.toByte() // v4, IHL=5 (20 bytes)
        out[1] = 0
        out[2] = ((totalLen ushr 8) and 0xFF).toByte()
        out[3] = (totalLen and 0xFF).toByte()
        out[4] = 0
        out[5] = 1
        out[6] = 0x40.toByte() // Don't Fragment
        out[7] = 0
        out[8] = 64.toByte() // TTL
        out[9] = IPPROTO_UDP.toByte()
        // Checksum bytes [10..11] computed below
        System.arraycopy(request.dstIp, 0, out, 12, 4) // Src = original Dst
        System.arraycopy(request.srcIp, 0, out, 16, 4) // Dst = original Src

        val checksum = computeIpv4Checksum(out, 0, ipHeaderLen)
        out[10] = ((checksum ushr 8) and 0xFF).toByte()
        out[11] = (checksum and 0xFF).toByte()

        // UDP Header
        out[20] = ((request.dstPort ushr 8) and 0xFF).toByte()
        out[21] = (request.dstPort and 0xFF).toByte()
        out[22] = ((request.srcPort ushr 8) and 0xFF).toByte()
        out[23] = (request.srcPort and 0xFF).toByte()
        out[24] = ((udpLen ushr 8) and 0xFF).toByte()
        out[25] = (udpLen and 0xFF).toByte()
        out[26] = 0 // UDP checksum optional in IPv4
        out[27] = 0

        System.arraycopy(dnsResponsePayload, 0, out, 28, dnsResponsePayload.size)
        return out
    }

    private fun computeIpv4Checksum(buf: ByteArray, offset: Int, len: Int): Int {
        var sum = 0L
        var i = offset
        while (i < offset + len) {
            if (i == offset + 10) {
                i += 2
                continue
            }
            val hi = buf[i].toInt() and 0xFF
            val lo = if (i + 1 < offset + len) buf[i + 1].toInt() and 0xFF else 0
            sum += ((hi shl 8) or lo).toLong()
            i += 2
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFF).toInt()
    }
}
