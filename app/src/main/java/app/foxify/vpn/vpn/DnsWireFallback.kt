package app.foxify.vpn.vpn

import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Pure-Kotlin DNS wire-format fallback used when Android's `DnsResolver.rawQuery`
 * encounters a `DnsException` or broken carrier resolver (`SERVFAIL`/`REFUSED`),
 * synthesizing a standards-compliant DNS response from `InetAddress.getAllByName`.
 */
object DnsWireFallback {

    const val TYPE_A = 1
    const val TYPE_AAAA = 28

    data class ParsedQuery(
        val transactionId: Int,
        val flags: Int,
        val qname: String,
        val qtype: Int,
        val qclass: Int,
        val questionEndOffset: Int
    )

    fun extractRcode(packet: ByteArray): Int {
        if (packet.size < 4) return -1
        return packet[3].toInt() and 0x0F
    }

    fun extractAnswerCount(packet: ByteArray): Int {
        if (packet.size < 8) return 0
        return ((packet[6].toInt() and 0xFF) shl 8) or (packet[7].toInt() and 0xFF)
    }

    fun isValidPublicAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return false
        }
        val bytes = addr.address
        if (bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            // 0.0.0.0/8, 10.0.0.0/8, 100.64.0.0/10 (CGNAT / ISP block), 127.0.0.0/8,
            // 169.254.0.0/16, 172.16.0.0/12, 192.168.0.0/16, 224.0.0.0/4+
            if (b0 == 0 || b0 == 10 || b0 == 127 || b0 >= 224) return false
            if (b0 == 100 && (b1 and 0xC0) == 64) return false
            if (b0 == 169 && b1 == 254) return false
            if (b0 == 172 && b1 in 16..31) return false
            if (b0 == 192 && b1 == 168) return false
        } else if (bytes.size == 16) {
            val b0 = bytes[0].toInt() and 0xFF
            // fc00::/7 (ULA)
            if ((b0 and 0xFE) == 0xFC) return false
        }
        return true
    }

    fun parseQuery(packet: ByteArray): ParsedQuery? {
        if (packet.size < 12) return null
        val txId = ((packet[0].toInt() and 0xFF) shl 8) or (packet[1].toInt() and 0xFF)
        val flags = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
        val qdCount = ((packet[4].toInt() and 0xFF) shl 8) or (packet[5].toInt() and 0xFF)
        if (qdCount < 1) return null

        var pos = 12
        val labels = ArrayList<String>(4)
        while (pos < packet.size) {
            val len = packet[pos].toInt() and 0xFF
            pos++
            if (len == 0) {
                break
            }
            // Do not follow compression pointers inside a query QNAME
            if ((len and 0xC0) != 0 || pos + len > packet.size) {
                return null
            }
            labels.add(String(packet, pos, len, Charsets.UTF_8))
            pos += len
        }
        if (pos + 4 > packet.size) return null

        val qtype = ((packet[pos].toInt() and 0xFF) shl 8) or (packet[pos + 1].toInt() and 0xFF)
        val qclass = ((packet[pos + 2].toInt() and 0xFF) shl 8) or (packet[pos + 3].toInt() and 0xFF)
        val qname = labels.joinToString(".")
        if (qname.isEmpty()) return null

        return ParsedQuery(
            transactionId = txId,
            flags = flags,
            qname = qname,
            qtype = qtype,
            qclass = qclass,
            questionEndOffset = pos + 4
        )
    }

    fun buildResponse(
        queryPacket: ByteArray,
        resolver: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() }
    ): ByteArray? {
        val q = parseQuery(queryPacket) ?: return null
        return buildResponseFromAddresses(queryPacket, resolver(q.qname))
    }

    fun buildResponseFromAddresses(
        queryPacket: ByteArray,
        addresses: List<InetAddress>
    ): ByteArray? {
        val q = parseQuery(queryPacket) ?: return null

        val records: List<ByteArray> = when (q.qtype) {
            TYPE_A -> addresses
                .filterIsInstance<Inet4Address>()
                .map { it.address }
                .filter { it.size == 4 }
            TYPE_AAAA -> addresses
                .filterIsInstance<Inet6Address>()
                .map { it.address }
                .filter { it.size == 16 }
            else -> emptyList()
        }

        val out = ByteArrayOutputStream(q.questionEndOffset + records.size * 28)
        // Header: ID, QR=1 | preserve RD (0x0100) | RA=1 (0x0080), RCODE=0
        val rdBit = q.flags and 0x0100
        val respFlags = 0x8000 or rdBit or 0x0080
        writeU16(out, q.transactionId)
        writeU16(out, respFlags)
        writeU16(out, 1) // QDCOUNT
        writeU16(out, records.size) // ANCOUNT
        writeU16(out, 0) // NSCOUNT
        writeU16(out, 0) // ARCOUNT

        // Copy exact Question section
        out.write(queryPacket, 12, q.questionEndOffset - 12)

        // Append Answer RRs using pointer to QNAME at offset 12 (0xC00C)
        for (rdata in records) {
            writeU16(out, 0xC00C)
            writeU16(out, q.qtype)
            writeU16(out, q.qclass)
            writeU32(out, 60L) // TTL = 60s
            writeU16(out, rdata.size)
            out.write(rdata)
        }
        return out.toByteArray()
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }
}
