package com.asterlike.zapret2ui.proxy

import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.net.Socket
import java.util.Properties
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import javax.net.ssl.SSLHandshakeException

class MtProtoWebSocketTest {
    private val fixture = Properties().apply { MtProtoWebSocketTest::class.java.getResourceAsStream("/mtproto.properties")!!.use(::load) }
    private fun bytes(name: String) = fixture.getProperty(name).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test(timeout = 12000)
    fun smallFrameBurstsAndEmptyKeepalivesDoNotCloseTheTransport() {
        val client = OkHttpClient()
        val finished = CountDownLatch(1)
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(ByteArray(0).toByteString())
                        repeat(12) { index -> webSocket.send(ByteArray(8) { index.toByte() }.toByteString()) }
                        webSocket.close(1000, "done")
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { finished.countDown() }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { finished.countDown() }
                }))
                server.start()
                WsTgUpstream.connect(server.url("/apiws").toString(), client).use { transport ->
                    assertTrue(finished.await(3, TimeUnit.SECONDS))
                    repeat(12) { index -> assertArrayEquals(ByteArray(8) { index.toByte() }, transport.receive()) }
                    assertNull(transport.receive())
                }
            }
        } finally {
            client.dispatcher.cancelAll(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        }
    }

    @Test(timeout = 15000)
    fun verifiedTlsWebSocketPreservesInitAndPacketBoundariesBothWays() {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build()
        val messages = ArrayBlockingQueue<ByteArray>(4)
        val count = AtomicInteger()
        try {
            MockWebServer().use { server ->
                server.useHttps(serverTls.sslSocketFactory(), false)
                server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        messages.offer(bytes.toByteArray())
                        if (count.incrementAndGet() == 2) webSocket.send(this@MtProtoWebSocketTest.bytes("upstreamReply").toByteString())
                    }
                }).setHeader("Sec-WebSocket-Protocol", "binary"))
                server.start()
                TgProxyCore(0, fixture.getProperty("secret"), nonce = { bytes("relayNonce") }, upstreamFactory = { _, _ ->
                    WsTgUpstream.connect(server.url("/apiws").toString(), client)
                }).use { proxy ->
                    proxy.start()
                    Socket("127.0.0.1", proxy.localPort).use { telegram ->
                        telegram.soTimeout = 5000
                        telegram.getOutputStream().write(bytes("clientInit"))
                        val packet = bytes("clientRequest")
                        telegram.getOutputStream().write(packet, 0, 2)
                        Thread.sleep(30)
                        telegram.getOutputStream().write(packet, 2, packet.size - 2)
                        val reply = ByteArray(bytes("clientReply").size)
                        DataInputStream(telegram.getInputStream()).readFully(reply)
                        assertArrayEquals(bytes("clientReply"), reply)
                    }
                    assertArrayEquals(bytes("relayInit"), messages.poll(2, TimeUnit.SECONDS))
                    assertArrayEquals(bytes("upstreamRequest"), messages.poll(2, TimeUnit.SECONDS))
                    val request = server.takeRequest(2, TimeUnit.SECONDS)!!
                    assertEquals("/apiws", request.path)
                    assertEquals("binary", request.getHeader("Sec-WebSocket-Protocol"))
                }
            }
        } finally {
            client.dispatcher.cancelAll(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        }
    }

    @Test(timeout = 12000)
    fun untrustedWebSocketCertificatesAreRejected() {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val client = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS).build()
        try {
            MockWebServer().use { server ->
                server.useHttps(serverTls.sslSocketFactory(), false)
                server.start()
                try {
                    WsTgUpstream.connect(server.url("/apiws").toString(), client).close()
                    fail("An untrusted certificate must fail")
                } catch (error: IOException) {
                    assertTrue(generateSequence<Throwable>(error) { it.cause }.any { it is SSLHandshakeException })
                }
            }
        } finally {
            client.dispatcher.cancelAll(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        }
    }
}
