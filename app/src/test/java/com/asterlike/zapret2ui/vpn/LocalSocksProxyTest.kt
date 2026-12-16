package com.asterlike.zapret2ui.vpn

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.io.IOException

class LocalSocksProxyTest {

    private val loopback = InetAddress.getByName("127.0.0.1")

    private fun awaitCounters(condition: () -> Boolean) {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(2)
        assertTrue("Forwarding counters did not settle", condition())
    }

    private fun handshake(port: Int): Socket = Socket(loopback, port).apply {
        soTimeout = 3000
        getOutputStream().write(byteArrayOf(5, 1, 0))
        assertEquals(5, getInputStream().read())
        assertEquals(0, getInputStream().read())
    }

    private fun request(socket: Socket, command: Int, port: Int): ByteArray {
        socket.getOutputStream().write(byteArrayOf(5, command.toByte(), 0, 1, 127, 0, 0, 1, (port shr 8).toByte(), port.toByte()))
        return ByteArray(10).also { DataInputStream(socket.getInputStream()).readFully(it) }
    }

    @Test(timeout = 8000)
    fun tcpForwardsBothDirectionsAndPreservesHalfClose() {
        val protected = AtomicBoolean()
        val worker = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 1, loopback).use { server ->
                val echo = worker.submit {
                    server.accept().use { peer ->
                        peer.soTimeout = 3000
                        val request = peer.getInputStream().readBytes()
                        peer.getOutputStream().write(request)
                    }
                }
                LocalSocksProxy({ socket -> protected.set(socket.isBound && !socket.isConnected); true }, { true }).use { proxy ->
                    proxy.start()
                    handshake(proxy.port).use { client ->
                        assertEquals(0, request(client, 1, server.localPort)[1].toInt())
                        val payload = ByteArray(100_000) { (it % 251).toByte() }
                        client.getOutputStream().write(payload)
                        client.shutdownOutput()
                        assertArrayEquals(payload, client.getInputStream().readBytes())
                        assertTrue(protected.get())
                        assertEquals(payload.size.toLong(), proxy.stats().sent)
                        assertEquals(payload.size.toLong(), proxy.stats().received)
                        assertEquals(1, proxy.stats().tcp)
                    }
                }
                echo.get()
            }
        } finally { worker.shutdownNow() }
    }

    @Test(timeout = 8000)
    fun udpAssociateForwardsAndEncapsulatesReplies() {
        val protected = AtomicBoolean()
        val worker = Executors.newSingleThreadExecutor()
        try {
            DatagramSocket(InetSocketAddress(loopback, 0)).use { server ->
                server.soTimeout = 3000
                val echo = worker.submit {
                    val packet = DatagramPacket(ByteArray(4096), 4096)
                    server.receive(packet)
                    server.send(packet)
                }
                LocalSocksProxy({ true }, { protected.set(true); true }).use { proxy ->
                    proxy.start()
                    handshake(proxy.port).use { control ->
                        val reply = request(control, 3, 0)
                        assertEquals(0, reply[1].toInt())
                        val relayPort = ((reply[8].toInt() and 255) shl 8) or (reply[9].toInt() and 255)
                        DatagramSocket(InetSocketAddress(loopback, 0)).use { client ->
                            client.soTimeout = 3000
                            val payload = "DNS-or-QUIC-data".toByteArray()
                            val packet = byteArrayOf(0, 0, 0, 1, 127, 0, 0, 1, (server.localPort shr 8).toByte(), server.localPort.toByte()) + payload
                            client.send(DatagramPacket(packet, packet.size, loopback, relayPort))
                            val response = DatagramPacket(ByteArray(4096), 4096)
                            client.receive(response)
                            assertArrayEquals(packet, response.data.copyOf(response.length))
                            assertTrue(protected.get())
                        }
                    }
                }
                echo.get()
            }
        } finally { worker.shutdownNow() }
    }

    @Test(timeout = 5000)
    fun rejectsUnprotectedTcpSocket() {
        LocalSocksProxy({ false }, { true }).use { proxy ->
            proxy.start()
            handshake(proxy.port).use { client ->
                assertNotEquals(0, request(client, 1, 80)[1].toInt())
                assertEquals(-1, client.getInputStream().read())
            }
            assertEquals(0, proxy.stats().tcp)
        }
    }

    @Test(timeout = 5000)
    fun rejectsAuthenticationMethodsItDoesNotSupport() {
        LocalSocksProxy({ true }, { true }).use { proxy ->
            proxy.start()
            Socket(loopback, proxy.port).use { client ->
                client.soTimeout = 3000
                client.getOutputStream().write(byteArrayOf(5, 1, 2))
                assertEquals(5, client.getInputStream().read())
                assertEquals(255, client.getInputStream().read())
                assertEquals(-1, client.getInputStream().read())
            }
        }
    }

    @Test(timeout = 5000)
    fun stopClosesPendingClientsAndListener() {
        val proxy = LocalSocksProxy({ true }, { true })
        proxy.start()
        handshake(proxy.port).use { client ->
            proxy.close()
            assertFalse(proxy.isRunning)
            assertEquals(-1, client.getInputStream().read())
        }
        proxy.close()
    }

    @Test(timeout = 15000)
    fun shutdownCanRaceWithOtherShutdownsAndClientDisconnects() {
        val workers = Executors.newFixedThreadPool(4)
        try {
            repeat(40) {
                val proxy = LocalSocksProxy({ true }, { true })
                proxy.start()
                val clients = List(4) { handshake(proxy.port) }
                val start = CountDownLatch(1)
                val tasks = List(3) { workers.submit { start.await(); proxy.close() } } +
                    workers.submit { start.await(); clients.forEach { it.close() } }
                start.countDown()
                tasks.forEach { it.get() }
                assertFalse(proxy.isRunning)
                proxy.close()
            }
        } finally { workers.shutdownNow() }
    }

    @Test(timeout = 8000)
    fun tcpCanChainThroughTheNativeSocksEndpoint() {
        val worker = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 1, loopback).use { server ->
                val responder = worker.submit {
                    server.accept().use { connection ->
                        val request = ByteArray(4)
                        DataInputStream(connection.getInputStream()).readFully(request)
                        assertArrayEquals("ping".toByteArray(), request)
                        connection.getOutputStream().write("pong".toByteArray())
                    }
                }
                LocalSocksProxy({ true }, { true }).use { nativeEndpoint ->
                    nativeEndpoint.start()
                    LocalSocksProxy({ true }, { true }, upstreamProxy = InetSocketAddress(loopback, nativeEndpoint.port)).use { frontend ->
                        frontend.start()
                        handshake(frontend.port).use { client ->
                            assertEquals(0, request(client, 1, server.localPort)[1].toInt())
                            client.getOutputStream().write("ping".toByteArray())
                            val reply = ByteArray(4)
                            DataInputStream(client.getInputStream()).readFully(reply)
                            assertArrayEquals("pong".toByteArray(), reply)
                        }
                    }
                }
                responder.get()
            }
        } finally { worker.shutdownNow() }
    }

    @Test(timeout = 8000)
    fun udpCanChainThroughANativeSocksAssociation() {
        val worker = Executors.newSingleThreadExecutor()
        try {
            DatagramSocket(InetSocketAddress(loopback, 0)).use { server ->
                server.soTimeout = 3000
                val echo = worker.submit {
                    val packet = DatagramPacket(ByteArray(4096), 4096)
                    server.receive(packet); server.send(packet)
                }
                LocalSocksProxy({ true }, { true }).use { nativeEndpoint ->
                    nativeEndpoint.start()
                    LocalSocksProxy({ true }, { true }, upstreamUdpProxy = InetSocketAddress(loopback, nativeEndpoint.port)).use { frontend ->
                        frontend.start()
                        handshake(frontend.port).use { control ->
                            val response = request(control, 3, 0)
                            assertEquals(0, response[1].toInt())
                            val port = ((response[8].toInt() and 255) shl 8) or (response[9].toInt() and 255)
                            DatagramSocket(InetSocketAddress(loopback, 0)).use { client ->
                                client.soTimeout = 3000
                                val packet = byteArrayOf(0, 0, 0, 1, 127, 0, 0, 1,
                                    (server.localPort shr 8).toByte(), server.localPort.toByte(), 42, 43)
                                client.send(DatagramPacket(packet, packet.size, loopback, port))
                                val reply = DatagramPacket(ByteArray(4096), 4096)
                                client.receive(reply)
                                assertArrayEquals(packet, reply.data.copyOf(reply.length))
                                // UDP delivery can wake the client before the relay worker updates counters.
                                awaitCounters { nativeEndpoint.stats().udp == 1L && frontend.stats().sent == 2L && frontend.stats().received == 2L }
                                assertEquals(1, nativeEndpoint.stats().udp)
                                assertEquals(2, frontend.stats().sent)
                                assertEquals(2, frontend.stats().received)
                            }
                        }
                    }
                }
                echo.get()
            }
        } finally { worker.shutdownNow() }
    }

    @Test(timeout = 8000)
    fun encryptedDnsFailureDoesNotKillTheUdpAssociation() {
        val attempts = AtomicInteger()
        LocalSocksProxy({ true }, { true }, dnsResolver = { query ->
            if (attempts.incrementAndGet() == 1) throw IOException("Synthetic encrypted DNS failure")
            query.copyOf().apply { this[2] = 0x81.toByte(); this[3] = 0x80.toByte() }
        }).use { proxy ->
            proxy.start()
            handshake(proxy.port).use { control ->
                val relay = request(control, 3, 0)
                val relayPort = ((relay[8].toInt() and 255) shl 8) or (relay[9].toInt() and 255)
                DatagramSocket(InetSocketAddress(loopback, 0)).use { client ->
                    client.soTimeout = 3000
                    repeat(2) { attempt ->
                        val query = DnsWire.query("example.com", attempt + 1)
                        val bytes = byteArrayOf(0, 0, 0, 1, 1, 1, 1, 1, 0, 53) + query
                        client.send(DatagramPacket(bytes, bytes.size, loopback, relayPort))
                        val response = DatagramPacket(ByteArray(4096), 4096)
                        client.receive(response)
                        val answer = response.data.copyOfRange(10, response.length)
                        assertTrue(DnsWire.validResponse(query, answer))
                        assertEquals(if (attempt == 0) 2 else 0, answer[3].toInt() and 15)
                    }
                    assertEquals(2, attempts.get())
                }
            }
        }
    }
    /** Models byedpi's single-destination UDP association, rather than another flexible proxy. */
    private inner class PinnedUdpBackend : java.io.Closeable {
        private val server = ServerSocket(0, 8, loopback)
        private val sockets = java.util.concurrent.CopyOnWriteArrayList<java.io.Closeable>()
        private val workers = Executors.newCachedThreadPool()
        val associations = AtomicInteger()
        val port get() = server.localPort
        init {
            workers.execute {
                try {
                    while (!server.isClosed) {
                        val control = server.accept()
                        sockets.add(control)
                        workers.execute {
                            try {
                                val input = DataInputStream(control.getInputStream())
                                input.readFully(ByteArray(3))
                                control.getOutputStream().write(byteArrayOf(5, 0))
                                val request = ByteArray(10).also { input.readFully(it) }
                                check(request[1].toInt() == 3)
                                val relay = DatagramSocket(InetSocketAddress(loopback, 0))
                                sockets.add(relay)
                                control.getOutputStream().write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1,
                                    (relay.localPort shr 8).toByte(), relay.localPort.toByte()))
                                associations.incrementAndGet()
                                var pinnedHeader: ByteArray? = null
                                while (!relay.isClosed) {
                                    val packet = DatagramPacket(ByteArray(4096), 4096)
                                    relay.receive(packet)
                                    if (pinnedHeader == null) pinnedHeader = packet.data.copyOf(10)
                                    // Native sends all subsequent payloads to the first peer.
                                    val response = pinnedHeader + packet.data.copyOfRange(10, packet.length)
                                    relay.send(DatagramPacket(response, response.size, packet.socketAddress))
                                }
                            } catch (_: IOException) { /* Test teardown closes sockets. */ }
                        }
                    }
                } catch (_: IOException) { /* Test teardown closes the listener. */ }
            }
        }
        override fun close() {
            server.close()
            sockets.forEach { it.close() }
            workers.shutdownNow()
            assertTrue(workers.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS))
        }
    }

    @Test(timeout = 10000)
    fun nativeUdpDestinationsHaveIndependentPinnedAssociations() {
        PinnedUdpBackend().use { backend ->
            LocalSocksProxy({ true }, { true }, upstreamUdpProxy = InetSocketAddress(loopback, backend.port)).use { proxy ->
                proxy.start()
                handshake(proxy.port).use { control ->
                    val reply = request(control, 3, 0)
                    val relayPort = ((reply[8].toInt() and 255) shl 8) or (reply[9].toInt() and 255)
                    DatagramSocket(InetSocketAddress(loopback, 0)).use { client ->
                        client.soTimeout = 3000
                        listOf(41001, 41002, 41001, 41002).forEachIndexed { index, destination ->
                            val frame = byteArrayOf(0, 0, 0, 1, 127, 0, 0, 1,
                                (destination shr 8).toByte(), destination.toByte(), index.toByte())
                            client.send(DatagramPacket(frame, frame.size, loopback, relayPort))
                            val response = DatagramPacket(ByteArray(4096), 4096)
                            client.receive(response)
                            assertArrayEquals(frame, response.data.copyOf(response.length))
                        }
                        awaitCounters { proxy.stats().sent == 4L && proxy.stats().received == 4L }
                        assertEquals(2, backend.associations.get())
                        assertEquals(4, proxy.stats().sent)
                        assertEquals(4, proxy.stats().received)
                    }
                }
            }
        }
    }

    @Test(timeout = 5000)
    fun dnsOnlyAssociationDoesNotNeedANativeUdpEndpoint() {
        val nativeConnections = AtomicInteger()
        val unavailablePort = ServerSocket(0, 1, loopback).use { it.localPort }
        LocalSocksProxy({ nativeConnections.incrementAndGet(); true }, { true },
            upstreamUdpProxy = InetSocketAddress(loopback, unavailablePort),
            dnsResolver = { query -> query.copyOf().apply { this[2] = 0x81.toByte(); this[3] = 0x80.toByte() } }
        ).use { proxy ->
            proxy.start()
            handshake(proxy.port).use { control ->
                val reply = request(control, 3, 0)
                assertEquals(0, reply[1].toInt())
                val relayPort = ((reply[8].toInt() and 255) shl 8) or (reply[9].toInt() and 255)
                DatagramSocket(InetSocketAddress(loopback, 0)).use { client ->
                    client.soTimeout = 3000
                    val query = DnsWire.query("example.com", 42)
                    val frame = byteArrayOf(0, 0, 0, 1, 1, 1, 1, 1, 0, 53) + query
                    client.send(DatagramPacket(frame, frame.size, loopback, relayPort))
                    val response = DatagramPacket(ByteArray(4096), 4096)
                    client.receive(response)
                    assertTrue(DnsWire.validResponse(query, response.data.copyOfRange(10, response.length)))
                    assertEquals(0, nativeConnections.get())
                    assertEquals(0, proxy.stats().failures)
                }
            }
        }
    }

}
