package com.asterlike.zapret2ui.proxy

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MtProtoPacketFramerTest {
    @Test fun paddedPacketsSurviveSplitHeadersAndCoalescedSocketReads() {
        val first = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN).putInt(5).put(byteArrayOf(1, 2, 3, 4, 5)).array()
        val second = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(8).put(ByteArray(8) { 7 }).array()
        val plain = first + second
        val cipher = ByteArray(plain.size) { (it + 80).toByte() }
        val parser = MtProtoPacketFramer(0xdddddddd.toInt())
        assertTrue(parser.append(MtProtoSession.Outgoing(plain.copyOfRange(0, 3), cipher.copyOfRange(0, 3))).isEmpty())
        val packets = parser.append(MtProtoSession.Outgoing(plain.copyOfRange(3, plain.size), cipher.copyOfRange(3, cipher.size)))
        assertEquals(2, packets.size)
        assertArrayEquals(cipher.copyOfRange(0, first.size), packets[0])
        assertArrayEquals(cipher.copyOfRange(first.size, cipher.size), packets[1])
    }

    @Test fun abridgedExtendedLengthsKeepCiphertextAligned() {
        val first = byteArrayOf(1, 9, 8, 7, 6)
        val second = byteArrayOf(127, 4, 0, 0) + ByteArray(16) { 42 }
        val bytes = first + second
        val parser = MtProtoPacketFramer(0xefefefef.toInt())
        val packets = parser.append(MtProtoSession.Outgoing(bytes, bytes))
        assertEquals(2, packets.size); assertArrayEquals(first, packets[0]); assertArrayEquals(second, packets[1])
    }

    @Test(expected = IOException::class)
    fun oversizedPacketLengthIsRejectedBeforeBufferGrowth() {
        val header = byteArrayOf(-1, -1, -1, 127)
        MtProtoPacketFramer(0xdddddddd.toInt()).append(MtProtoSession.Outgoing(header, header))
    }
}
