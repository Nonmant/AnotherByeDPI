package com.asterlike.zapret2ui.proxy

import java.io.IOException

/** A WebSocket binary message must contain one complete MTProto transport packet. */
class MtProtoPacketFramer(private val protocol: Int) {
    private var plain = ByteArray(0)
    private var encrypted = ByteArray(0)
    fun append(chunk: MtProtoSession.Outgoing): List<ByteArray> {
        require(chunk.plain.size == chunk.encrypted.size)
        if (plain.size + chunk.plain.size > 4 * 1024 * 1024 + 4) throw IOException("MTProto packet exceeds limit")
        plain += chunk.plain; encrypted += chunk.encrypted
        val packets = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < plain.size) {
            val available = plain.size - offset
            val header: Int
            val length: Long
            if (protocol == 0xefefefef.toInt()) {
                val first = plain[offset].toInt() and 127
                if (first == 127) {
                    if (available < 4) break
                    header = 4
                    length = ((plain[offset + 1].toInt() and 255) or ((plain[offset + 2].toInt() and 255) shl 8) or
                        ((plain[offset + 3].toInt() and 255) shl 16)).toLong() * 4
                } else { header = 1; length = first.toLong() * 4 }
            } else {
                if (available < 4) break
                header = 4
                length = ((plain[offset].toLong() and 255) or ((plain[offset + 1].toLong() and 255) shl 8) or
                    ((plain[offset + 2].toLong() and 255) shl 16) or ((plain[offset + 3].toLong() and 127) shl 24))
            }
            if (length <= 0 || length > 4 * 1024 * 1024) throw IOException("Invalid MTProto transport length")
            val size = header + length.toInt()
            if (available < size) break
            packets.add(encrypted.copyOfRange(offset, offset + size)); offset += size
        }
        if (offset > 0) { plain = plain.copyOfRange(offset, plain.size); encrypted = encrypted.copyOfRange(offset, encrypted.size) }
        return packets
    }
}
