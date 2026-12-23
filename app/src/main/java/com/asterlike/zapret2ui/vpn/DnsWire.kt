package com.asterlike.zapret2ui.vpn

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress

/** Minimal DNS framing; encrypted transport preserves the original query and transaction ID. */
object DnsWire {
    private fun number(data: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 2 > data.size) throw IOException("Truncated DNS packet")
        return ((data[offset].toInt() and 255) shl 8) or (data[offset + 1].toInt() and 255)
    }

    private fun endName(data: ByteArray, offset: Int): Int {
        var position = offset
        repeat(128) {
            if (position >= data.size) throw IOException("Truncated DNS name")
            val length = data[position++].toInt() and 255
            if (length == 0) return position
            if ((length and 192) == 192) {
                if (position >= data.size) throw IOException("Truncated DNS pointer")
                if (((length and 63) shl 8) + (data[position].toInt() and 255) >= data.size) throw IOException("Invalid DNS pointer")
                return position + 1
            }
            if (length > 63 || position + length > data.size) throw IOException("Invalid DNS name")
            position += length
        }
        throw IOException("DNS name is too long")
    }

    fun validResponse(query: ByteArray, response: ByteArray): Boolean = runCatching {
        require(query.size in 12..4096 && response.size in 12..65497)
        require(number(query, 0) == number(response, 0))
        require((number(query, 2) and 32768) == 0 && (number(response, 2) and 32768) != 0)
        require(number(query, 4) == 1 && number(response, 4) == 1)
        val q = endName(query, 12)
        val r = endName(response, 12)
        require(number(query, q) == number(response, r) && number(query, q + 2) == number(response, r + 2))
        true
    }.getOrDefault(false)

    fun failure(query: ByteArray): ByteArray? = runCatching {
        require(query.size >= 12 && number(query, 4) == 1)
        val end = endName(query, 12) + 4
        require(end <= query.size)
        query.copyOf(end).apply {
            this[2] = (128 or (query[2].toInt() and 1)).toByte()
            this[3] = (128 or 2).toByte() // Recursion available, SERVFAIL.
            for (index in 6..11) this[index] = 0
        }
    }.getOrNull()

    fun questionHost(query: ByteArray, addressesOnly: Boolean = false): String? = runCatching {
        require(query.size >= 12 && number(query, 4) == 1)
        val labels = mutableListOf<String>()
        var offset = 12
        while (true) {
            require(offset < query.size && labels.size < 128)
            val length = query[offset++].toInt() and 255
            if (length == 0) break
            require(length in 1..63 && offset + length <= query.size)
            labels.add(query.copyOfRange(offset, offset + length).toString(Charsets.US_ASCII))
            offset += length
        }
        require(offset + 4 <= query.size && number(query, offset + 2) == 1)
        if (addressesOnly) {
            val type = number(query, offset)
            if (type != 1 && type != 28) return@runCatching null
        }
        labels.joinToString(".").lowercase(java.util.Locale.ROOT)
    }.getOrNull()

    fun nameError(query: ByteArray): ByteArray? = failure(query)?.apply { this[3] = (128 or 3).toByte() }

    /** Profile-owned IPv4 peers, with a short TTL. Other record types use normal DoH. */
    fun addressOverride(query: ByteArray, addresses: List<InetAddress>): ByteArray? = failure(query)?.let { response ->
        val type = number(response, response.size - 4)
        if (type != 1 && type != 28) return@let null
        response[3] = 128.toByte()
        if (type == 28) return@let response // This override explicitly selects IPv4 peers.
        require(addresses.size in 1..4 && addresses.all { it.address.size == 4 })
        response[7] = addresses.size.toByte()
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.write(response)
            addresses.forEach { address ->
                out.writeShort(0xc00c); out.writeShort(1); out.writeShort(1)
                out.writeInt(30); out.writeShort(4); out.write(address.address)
            }
        }
        bytes.toByteArray()
    }

    /** Zero IPv4 with a one-second TTL; other record types receive NOERROR/NODATA. */
    fun zeroAddress(query: ByteArray): ByteArray? = failure(query)?.let { response ->
        response[3] = 128.toByte()
        if (number(response, response.size - 4) != 1) return@let response
        response[7] = 1
        response + byteArrayOf(0xc0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0, 1, 0, 4, 0, 0, 0, 0)
    }

    fun query(host: String, id: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeShort(id); out.writeShort(256); out.writeShort(1)
            out.writeShort(0); out.writeShort(0); out.writeShort(0)
            for (label in host.trimEnd('.').split('.')) {
                require(label.length in 1..63 && label.all { it.code in 1..127 })
                out.writeByte(label.length); out.write(label.toByteArray(Charsets.US_ASCII))
            }
            out.writeByte(0); out.writeShort(1); out.writeShort(1)
        }
        return bytes.toByteArray()
    }

    fun addresses(response: ByteArray): List<InetAddress> {
        var position = endName(response, 12) + 4
        val addresses = mutableListOf<InetAddress>()
        repeat(number(response, 6).coerceAtMost(256)) {
            position = endName(response, position)
            val type = number(response, position)
            val family = number(response, position + 2)
            val length = number(response, position + 8)
            position += 10
            if (position + length > response.size) throw IOException("Truncated DNS answer")
            if (type == 1 && family == 1 && length == 4) addresses.add(InetAddress.getByAddress(response.copyOfRange(position, position + 4)))
            position += length
        }
        return addresses.distinct()
    }
}
