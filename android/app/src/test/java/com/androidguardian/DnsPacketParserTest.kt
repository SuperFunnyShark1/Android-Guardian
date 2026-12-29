package com.androidguardian

import com.androidguardian.service.DnsPacketParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class DnsPacketParserTest {

    @Test
    fun parsesIpv4UdpDnsQueryAndBuildsValidNxdomainResponse() {
        // Minimal DNS query for yewtu.be (QTYPE=A, QCLASS=IN)
        val dnsQuery = byteArrayOf(
            0x12, 0x34, // ID
            0x01, 0x00, // Flags: standard query, RD=1
            0x00, 0x01, // QDCOUNT=1
            0x00, 0x00, // ANCOUNT=0
            0x00, 0x00, // NSCOUNT=0
            0x00, 0x00, // ARCOUNT=0
            5, 'y'.code.toByte(), 'e'.code.toByte(), 'w'.code.toByte(), 't'.code.toByte(), 'u'.code.toByte(),
            2, 'b'.code.toByte(), 'e'.code.toByte(),
            0x00,       // root
            0x00, 0x01, // QTYPE A
            0x00, 0x01  // QCLASS IN
        )
        val totalLen = 20 + 8 + dnsQuery.size
        val pkt = ByteArray(totalLen)
        pkt[0] = 0x45.toByte()
        pkt[2] = ((totalLen ushr 8) and 0xFF).toByte()
        pkt[3] = (totalLen and 0xFF).toByte()
        pkt[8] = 64
        pkt[9] = 17 // UDP
        // src 10.0.0.1 -> dst 10.0.0.2
        pkt[12] = 10; pkt[13] = 0; pkt[14] = 0; pkt[15] = 1
        pkt[16] = 10; pkt[17] = 0; pkt[18] = 0; pkt[19] = 2
        // src port 55555, dst port 53
        pkt[20] = (55555 ushr 8).toByte(); pkt[21] = (55555 and 0xFF).toByte()
        pkt[22] = 0; pkt[23] = 53
        val udpLen = 8 + dnsQuery.size
        pkt[24] = (udpLen ushr 8).toByte(); pkt[25] = (udpLen and 0xFF).toByte()
        System.arraycopy(dnsQuery, 0, pkt, 28, dnsQuery.size)

        val parsed = DnsPacketParser.parseIpv4UdpDns(pkt, pkt.size)
        assertNotNull(parsed)
        assertEquals("yewtu.be", parsed!!.qname)
        assertEquals(53, parsed.dstPort)

        val nx = DnsPacketParser.buildNxdomainDnsPayload(parsed.dnsPayload)
        assertEquals(0x81.toByte(), nx[2])
        assertEquals(0x83.toByte(), nx[3]) // RA=1, RCODE=3 (NXDOMAIN)

        val respPkt = DnsPacketParser.buildIpv4UdpResponse(parsed, nx)
        assertEquals(pkt.size, respPkt.size)
        // Swapped src/dst IP & ports
        assertEquals(10.toByte(), respPkt[12]); assertEquals(2.toByte(), respPkt[15])
        assertEquals(10.toByte(), respPkt[16]); assertEquals(1.toByte(), respPkt[19])
        assertEquals(0.toByte(), respPkt[20]); assertEquals(53.toByte(), respPkt[21])
    }
}
