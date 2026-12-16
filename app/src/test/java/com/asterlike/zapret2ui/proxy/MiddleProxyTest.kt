package com.asterlike.zapret2ui.proxy

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Properties
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MiddleProxyTest {
    private fun fixture(path: String) = Properties().apply { MiddleProxyTest::class.java.getResourceAsStream(path)!!.use(::load) }
    private val wire = fixture("/mtproto.properties")
    private val plain = fixture("/middle-plain.properties")
    private fun bytes(properties: Properties, name: String) = properties.getProperty(name).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test(timeout = 8000)
    fun nativeBridgeForwardsPlainPacketsAndPreservesTheClientCipherStream() {
        val requests = ArrayBlockingQueue<ByteArray>(1)
        val reply = ArrayBlockingQueue<ByteArray>(1)
        val closed = CountDownLatch(1)
        val started = CountDownLatch(1)
        val native = object : TgUpstream {
            override val description = "native reference"
            override val packetFrames = true
            override val obfuscated = false
            override fun start(session: MtProtoSession, client: InetSocketAddress) {
                assertEquals(0xdddddddd.toInt(), session.protocol)
                assertTrue(client.address.isLoopbackAddress)
                started.countDown()
            }
            override fun send(bytes: ByteArray) { requests.put(bytes) }
            override fun receive(): ByteArray? = reply.poll(4, TimeUnit.SECONDS)
            override fun close() { closed.countDown() }
        }
        TgProxyCore(0, wire.getProperty("secret"), nonce = { bytes(wire, "relayNonce") }, upstreamFactory = { _, _ -> native }).use { proxy ->
            proxy.start()
            Socket("127.0.0.1", proxy.localPort).use { client ->
                client.soTimeout = 4000
                client.getOutputStream().write(bytes(wire, "clientInit"))
                val request = bytes(wire, "clientRequest")
                client.getOutputStream().write(request, 0, 3)
                assertTrue(started.await(2, TimeUnit.SECONDS))
                assertNull(requests.poll(50, TimeUnit.MILLISECONDS))
                client.getOutputStream().write(request, 3, request.size - 3)
                assertArrayEquals(bytes(plain, "request"), requests.poll(2, TimeUnit.SECONDS))
                reply.put(bytes(plain, "reply"))
                val received = ByteArray(bytes(wire, "clientReply").size)
                DataInputStream(client.getInputStream()).readFully(received)
                assertArrayEquals(bytes(wire, "clientReply"), received)
            }
        }
        assertTrue(closed.await(2, TimeUnit.SECONDS))
    }

    @Test fun rpcFramesRejectOversizeSequenceAndChecksumErrors() {
        fun read(data: ByteArray, seq: Int) = MiddleProxy.readFrame(DataInputStream(ByteArrayInputStream(data)), seq)
        val good = MiddleProxy.frame(-2, byteArrayOf(1, 2, 3, 4))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), read(good, -2))
        for ((data, sequence) in listOf(good to -1, good.copyOf().apply { this[8] = 9 } to -2,
            byteArrayOf(-1, -1, -1, 127) to -2)) {
            try { read(data, sequence); fail("Invalid ME frame accepted") } catch (_: IOException) {}
        }
    }
}
