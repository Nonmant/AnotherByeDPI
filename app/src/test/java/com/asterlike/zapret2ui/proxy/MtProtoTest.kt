package com.asterlike.zapret2ui.proxy

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MtProtoTest {
    private val fixture = Properties().apply { MtProtoTest::class.java.getResourceAsStream("/mtproto.properties")!!.use(::load) }
    private fun bytes(name: String) = fixture.getProperty(name).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val secret get() = fixture.getProperty("secret")
    private val loopback = InetAddress.getByName("127.0.0.1")

    @Test fun cipherStreamsMatchThePinnedIndependentUpstreamFixture() {
        val session = MtProtoSession(bytes("clientInit"), secret, bytes("relayNonce"))
        assertEquals(4, session.dc); assertTrue(session.media)
        assertEquals(0xdddddddd.toInt(), session.protocol)
        assertArrayEquals(bytes("relayInit"), session.upstreamInit)
        assertArrayEquals(ByteArray(0), session.toUpstream(ByteArray(0)))
        assertArrayEquals(ByteArray(0), session.toClient(ByteArray(0)))
        val request = bytes("clientRequest")
        assertArrayEquals(bytes("upstreamRequest"), session.toUpstream(request.copyOfRange(0, 7)) + session.toUpstream(request.copyOfRange(7, request.size)))
        val reply = bytes("upstreamReply")
        assertArrayEquals(bytes("clientReply"), session.toClient(reply.copyOfRange(0, 1)) + session.toClient(reply.copyOfRange(1, reply.size)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun wrongSecretCannotAuthenticateAClient() { MtProtoSession(bytes("clientInit"), "00".repeat(16)) }

    @Test(expected = IllegalArgumentException::class)
    fun shortHeaderIsRejected() { MtProtoSession(bytes("clientInit").copyOf(16), secret) }

    @Test(timeout = 10000)
    fun realSocketBridgeHandlesFragmentedInitAndReciphersBothDirections() {
        val worker = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 1, loopback).use { server ->
                val responder = worker.submit {
                    server.accept().use { peer ->
                        peer.soTimeout = 3000
                        val input = DataInputStream(peer.getInputStream())
                        assertArrayEquals(bytes("relayInit"), ByteArray(64).also(input::readFully))
                        assertArrayEquals(bytes("upstreamRequest"), ByteArray(bytes("upstreamRequest").size).also(input::readFully))
                        peer.getOutputStream().write(bytes("upstreamReply"))
                    }
                }
                TgProxyCore(0, secret, upstreamFactory = { dc, media ->
                    assertEquals(4, dc); assertTrue(media); TestTcpUpstream(InetSocketAddress(loopback, server.localPort))
                }, nonce = { bytes("relayNonce") }).use { proxy ->
                    proxy.start()
                    Socket(loopback, proxy.localPort).use { client ->
                        client.soTimeout = 3000
                        val init = bytes("clientInit")
                        client.getOutputStream().write(init, 0, 8)
                        Thread.sleep(40)
                        client.getOutputStream().write(init, 8, 56)
                        client.getOutputStream().write(bytes("clientRequest"))
                        val reply = ByteArray(bytes("clientReply").size)
                        DataInputStream(client.getInputStream()).readFully(reply)
                        assertArrayEquals(bytes("clientReply"), reply)
                        assertEquals(1, proxy.stats().authenticated)
                        assertEquals(1, proxy.stats().upstream)
                    }
                }
                responder.get(3, TimeUnit.SECONDS)
            }
        } finally { worker.shutdownNow() }
    }

    @Test(timeout = 5000)
    fun stopClosesClientsWaitingForTheRestOfTheirHandshake() {
        val accepted = CountDownLatch(1)
        val proxy = TgProxyCore(0, secret, upstreamFactory = { _, _ -> error("No upstream expected") }, onStats = { if (it.accepted > 0) accepted.countDown() })
        proxy.start()
        Socket(loopback, proxy.localPort).use { client ->
            client.soTimeout = 1000
            client.getOutputStream().write(bytes("clientInit"), 0, 8)
            assertTrue(accepted.await(2, TimeUnit.SECONDS))
            proxy.close()
            assertFalse(proxy.isRunning)
            assertTrue(runCatching { client.getInputStream().read() == -1 }.getOrElse { it is SocketException })
        }
        proxy.close()
    }

    @Test(timeout = 3000)
    fun bindFailureCannotClaimTheProxyIsRunning() {
        ServerSocket(0, 1, loopback).use { existing ->
            TgProxyCore(existing.localPort, secret, upstreamFactory = { _, _ -> error("No upstream expected") }).use { proxy ->
                try { proxy.start(); fail("Port is occupied") } catch (_: IOException) {}
                assertFalse(proxy.isRunning)
            }
        }
    }
}

private class TestTcpUpstream(address: InetSocketAddress) : TgUpstream {
    private val socket = Socket().apply { connect(address, 3000); soTimeout = 3000 }
    override val description = "test TCP"
    override val packetFrames = false
    override fun send(bytes: ByteArray) { socket.getOutputStream().write(bytes) }
    override fun receive(): ByteArray? {
        val bytes = ByteArray(16384)
        val count = socket.getInputStream().read(bytes)
        return if (count < 0) null else bytes.copyOf(count)
    }
    override fun close() = socket.close()
}
