package com.asterlike.zapret2ui.vpn

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class DnsWireTest {
    private fun response(query: ByteArray) = query.copyOf().apply {
        this[2] = 0x81.toByte(); this[3] = 0x80.toByte(); this[7] = 1
    } + byteArrayOf(0xc0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 1, 2, 3, 4)

    @Test fun compressedDnsAnswerPreservesTransactionAndAddress() {
        val query = DnsWire.query("www.youtube.com", 0x5a50)
        val reply = response(query)
        assertTrue(DnsWire.validResponse(query, reply))
        assertEquals(listOf("1.2.3.4"), DnsWire.addresses(reply).map { it.hostAddress })
    }

    @Test fun mismatchedOrTruncatedResponsesAreRejected() {
        val query = DnsWire.query("example.com", 12)
        val reply = response(query)
        assertFalse(DnsWire.validResponse(query, reply.copyOf(8)))
        assertFalse(DnsWire.validResponse(query, reply.copyOf().apply { this[1] = 13 }))
        assertFalse(DnsWire.validResponse(query, reply.copyOf().apply { this[2] = 1 }))
    }

    @Test fun alternateLookupOnlyAppliesToAddressQuestions() {
        val host = "www.instagram.com"
        val query = DnsWire.query(host, 99)
        assertEquals(host, DnsWire.questionHost(query, addressesOnly = true))
        query[query.size - 3] = 28 // AAAA
        assertEquals(host, DnsWire.questionHost(query, addressesOnly = true))
        query[query.size - 3] = 65 // HTTPS
        assertNull(DnsWire.questionHost(query, addressesOnly = true))
        assertEquals(host, DnsWire.questionHost(query))
    }

    @Test fun alternateAddressRetainsOriginalQuestionAndTransaction() {
        val original = DnsWire.query("www.instagram.com", 99)
        val alternate = response(DnsWire.query("i.instagram.com", 77))
        val answer = checkNotNull(DnsWire.addressOverride(original, DnsWire.addresses(alternate)))
        assertTrue(DnsWire.validResponse(original, answer))
        assertEquals("www.instagram.com", DnsWire.questionHost(answer))
        assertEquals(listOf("1.2.3.4"), DnsWire.addresses(answer).map { it.hostAddress })
    }

    @Test fun dnsFailureKeepsQuestionButRemovesAnswerCounts() {
        val query = DnsWire.query("example.com", 0x1234)
        val failure = checkNotNull(DnsWire.failure(query))
        assertTrue(DnsWire.validResponse(query, failure))
        assertEquals(2, failure[3].toInt() and 15)
        assertTrue(DnsWire.addresses(failure).isEmpty())
        assertArrayEquals(query.copyOfRange(12, query.size), failure.copyOfRange(12, failure.size))
    }

    @Test(expected = IOException::class)
    fun truncatedAnswerPayloadCannotBeReadAsAnAddress() {
        val reply = response(DnsWire.query("example.com", 1))
        DnsWire.addresses(reply.copyOf(reply.size - 1))
    }
}
