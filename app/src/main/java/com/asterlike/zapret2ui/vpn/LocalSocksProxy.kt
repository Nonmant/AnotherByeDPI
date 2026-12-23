package com.asterlike.zapret2ui.vpn

import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Loopback-only SOCKS5 TCP/UDP forwarding. Every upstream socket must escape the VPN. */
class LocalSocksProxy(
    private val protectTcp: (Socket) -> Boolean,
    private val protectUdp: (DatagramSocket) -> Boolean,
    private val onWarning: (String) -> Unit = {},
    private val upstreamProxy: InetSocketAddress? = null,
    private val upstreamUdpProxy: InetSocketAddress? = null,
    private val dnsResolver: ((ByteArray) -> ByteArray)? = null,
    private val virtualDns: String? = null,
    private val hostResolver: (String) -> InetAddress = InetAddress::getByName
) : Closeable {
    data class Stats(val sent: Long, val received: Long, val tcp: Long, val udp: Long, val failures: Long)

    private val loopback = InetAddress.getByName("127.0.0.1")
    private val running = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val resources = ConcurrentHashMap.newKeySet<Closeable>()
    private val sessions = Semaphore(64)
    private val nativeUdpSlots = Semaphore(64)
    private val workers = Executors.newCachedThreadPool { task ->
        Thread(task, "zapret-socks").apply { isDaemon = true }
    }
    private val sent = AtomicLong()
    private val received = AtomicLong()
    private val tcp = AtomicLong()
    private val udp = AtomicLong()
    private val failures = AtomicLong()
    private lateinit var listener: ServerSocket

    val port: Int get() = listener.localPort
    val isRunning: Boolean get() = running.get() && !listener.isClosed
    fun stats() = Stats(sent.get(), received.get(), tcp.get(), udp.get(), failures.get())

    fun start(): Int {
        check(!closed.get() && running.compareAndSet(false, true)) { "Proxy already started or closed" }
        try {
            listener = track(ServerSocket(0, 32, loopback))
            workers.execute {
                try {
                    while (running.get()) {
                        val client = listener.accept()
                        if (!sessions.tryAcquire()) { client.close(); continue }
                        try {
                            track(client)
                            workers.execute {
                                try { serve(client) }
                                catch (_: EOFException) { /* Client closed a handshake or UDP association. */ }
                                catch (e: Exception) { if (!client.isClosed) warn(e) }
                                finally { release(client); sessions.release() }
                            }
                        } catch (e: Exception) {
                            release(client)
                            sessions.release()
                            if (running.get()) throw e
                        }
                    }
                } catch (e: Exception) {
                    warn(e)
                    close()
                }
            }
            return port
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    private fun serve(client: Socket) {
        client.soTimeout = 300_000
        client.tcpNoDelay = true
        val input = DataInputStream(client.getInputStream())
        val output = client.getOutputStream()
        require(input.readUnsignedByte() == 5) { "Unsupported SOCKS version" }
        val methods = ByteArray(input.readUnsignedByte()).also { input.readFully(it) }
        if (methods.none { it.toInt() == 0 }) {
            output.write(byteArrayOf(5, -1)); return
        }
        output.write(byteArrayOf(5, 0))
        require(input.readUnsignedByte() == 5) { "Invalid request version" }
        val command = input.readUnsignedByte()
        require(input.readUnsignedByte() == 0) { "Invalid reserved byte" }
        readEndpoint(input) // CONNECT destination, or the client's UDP bind hint.
            .let { target ->
                when (command) {
                    1 -> connect(client, input, output, target)
                    3 -> associate(input, output)
                    else -> reply(output, 7)
                }
            }
    }

    private fun connect(client: Socket, input: InputStream, output: OutputStream, target: InetSocketAddress) {
        if (virtualDns != null && target.address.hostAddress == virtualDns) {
            reply(output, 5)
            return
        }
        val upstream = track(upstreamProxy?.let { Socket(Proxy(Proxy.Type.SOCKS, it)) } ?: Socket())
        try {
            try {
                // Android 8 creates the underlying fd lazily. Bind without connecting
                // so protect() receives a real fd before any upstream traffic is sent.
                upstream.bind(InetSocketAddress(0))
                check(protectTcp(upstream)) { "TCP socket protection failed" }
                upstream.tcpNoDelay = true
                upstream.soTimeout = 300_000
                upstream.connect(target, 10_000)
            } catch (e: Exception) {
                reply(output, 5)
                throw e
            }
            reply(output, 0, upstream.localSocketAddress as InetSocketAddress)
            tcp.incrementAndGet()
            val downstream = workers.submit {
                try {
                    copy(upstream.getInputStream(), output, received)
                    runCatching { client.shutdownOutput() }
                } catch (e: Exception) {
                    if (!upstream.isClosed && !client.isClosed) warn(e)
                    release(client) // Wake the opposite direction on failure.
                }
            }
            try {
                copy(input, upstream.getOutputStream(), sent)
                runCatching { upstream.shutdownOutput() }
                downstream.get(300, TimeUnit.SECONDS)
            } finally {
                release(upstream)
                downstream.cancel(true)
            }
        } finally { release(upstream) }
    }

    private inner class NativeUdpHop(
        val control: Socket,
        val socket: DatagramSocket,
        val address: InetSocketAddress
    ) : Closeable {
        private val closed = AtomicBoolean(false)
        val lastActivity = AtomicLong(System.nanoTime())
        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            release(socket)
            release(control)
            nativeUdpSlots.release()
        }
    }

    private fun createUdpHop(): NativeUdpHop? {
        if (!nativeUdpSlots.tryAcquire()) return null
        var control: Socket? = null
        var socket: DatagramSocket? = null
        var transferred = false
        try {
            val (connection, address) = openUdpHop(checkNotNull(upstreamUdpProxy))
            control = connection
            socket = track(DatagramSocket())
            check(protectUdp(socket)) { "UDP socket protection failed" }
            socket.connect(address)
            socket.soTimeout = 1000
            val hop = NativeUdpHop(connection, socket, address)
            transferred = true // track() closes the hop itself if shutdown raced us.
            return track(hop)
        } finally {
            if (!transferred) {
                socket?.let { release(it) }
                control?.let { release(it) }
                nativeUdpSlots.release()
            }
        }
    }

    private fun associate(input: InputStream, output: OutputStream) {
        val relay = track(DatagramSocket(InetSocketAddress(loopback, 0)))
        val hops = ConcurrentHashMap<InetSocketAddress, NativeUdpHop>()
        val active = AtomicBoolean(true)
        var direct: DatagramSocket? = null
        try {
            val peers = ConcurrentHashMap.newKeySet<InetSocketAddress>()
            val clientAddress = java.util.concurrent.atomic.AtomicReference<InetSocketAddress?>()
            fun deliver(peer: InetSocketAddress, payload: ByteArray) {
                val destination = clientAddress.get() ?: return
                if (peer !in peers) return
                val data = udpHeader(peer) + payload
                if (data.size > 65_507) return
                relay.send(DatagramPacket(data, data.size, destination))
                received.addAndGet(payload.size.toLong())
            }
            fun nativeHop(destination: InetSocketAddress): NativeUdpHop? {
                hops[destination]?.let { return it }
                val hop = createUdpHop() ?: return null
                hops[destination] = hop
                if (!active.get()) {
                    hops.remove(destination, hop)
                    release(hop)
                    return null
                }
                try {
                    workers.execute {
                        val bytes = ByteArray(65_507)
                        try {
                            while (running.get() && active.get() && !hop.socket.isClosed) {
                                val response = DatagramPacket(bytes, bytes.size)
                                try { hop.socket.receive(response) }
                                catch (_: SocketTimeoutException) {
                                    if (System.nanoTime() - hop.lastActivity.get() > TimeUnit.SECONDS.toNanos(60)) break
                                    continue
                                }
                                val data = DataInputStream(bytes.inputStream(response.offset, response.length))
                                if (response.length < 4 || data.readUnsignedShort() != 0 || data.readUnsignedByte() != 0) continue
                                val peer = readEndpoint(data)
                                if (peer != destination) continue
                                hop.lastActivity.set(System.nanoTime())
                                deliver(peer, data.readBytes())
                            }
                        } catch (e: Exception) { if (!hop.socket.isClosed && active.get()) warn(e) }
                        finally { hops.remove(destination, hop); release(hop) }
                    }
                } catch (e: Exception) {
                    hops.remove(destination, hop)
                    release(hop)
                    throw e
                }
                return hop
            }
            // The native engine binds each UDP association to its FIRST destination.
            // Allocate one hop per destination, lazily after local DNS handling.
            if (upstreamUdpProxy == null) {
                val upstream = track(DatagramSocket())
                direct = upstream
                check(protectUdp(upstream)) { "UDP socket protection failed" }
                workers.execute {
                    val bytes = ByteArray(65_507)
                    try {
                        while (running.get() && !upstream.isClosed) {
                            val response = DatagramPacket(bytes, bytes.size)
                            upstream.receive(response)
                            deliver(response.socketAddress as InetSocketAddress,
                                bytes.copyOfRange(response.offset, response.offset + response.length))
                        }
                    } catch (e: Exception) { if (!upstream.isClosed) warn(e) }
                }
            }
            reply(output, 0, relay.localSocketAddress as InetSocketAddress)
            workers.execute {
                val bytes = ByteArray(65_507)
                try {
                    while (running.get() && active.get() && !relay.isClosed) {
                        val packet = DatagramPacket(bytes, bytes.size)
                        relay.receive(packet)
                        val source = packet.socketAddress as InetSocketAddress
                        if (source.address != loopback || (clientAddress.get() != null && source != clientAddress.get())) continue
                        val data = DataInputStream(bytes.inputStream(packet.offset, packet.length))
                        if (packet.length < 4 || data.readUnsignedShort() != 0 || data.readUnsignedByte() != 0) continue
                        val destination = readEndpoint(data)
                        clientAddress.compareAndSet(null, source)
                        val payload = data.readBytes()
                        val localDns = virtualDns != null && destination.address.hostAddress == virtualDns
                        if (localDns && destination.port != 53) continue
                        if (dnsResolver != null && destination.port == 53 &&
                            (localDns || destination.address.hostAddress.orEmpty() in setOf("1.1.1.1", "8.8.8.8"))) {
                            val answer = try { dnsResolver.invoke(payload) }
                            catch (error: Exception) { warn(error); DnsWire.failure(payload) }
                            if (answer != null) {
                                val response = udpHeader(destination) + answer
                                relay.send(DatagramPacket(response, response.size, source))
                                sent.addAndGet(payload.size.toLong())
                                received.addAndGet(answer.size.toLong())
                                udp.incrementAndGet()
                            }
                            continue
                        }
                        if (peers.size >= 128 && destination !in peers) continue
                        peers.add(destination)
                        // A failed peer must not terminate every destination's sender.
                        try {
                            if (upstreamUdpProxy != null) {
                                val outgoing = udpHeader(destination) + payload
                                if (outgoing.size > 65_507) continue
                                val hop = nativeHop(destination) ?: continue
                                try {
                                    hop.lastActivity.set(System.nanoTime())
                                    hop.socket.send(DatagramPacket(outgoing, outgoing.size, hop.address))
                                } catch (e: Exception) {
                                    hops.remove(destination, hop)
                                    release(hop)
                                    throw e
                                }
                            } else {
                                direct!!.send(DatagramPacket(payload, payload.size, destination))
                            }
                            sent.addAndGet(payload.size.toLong())
                            udp.incrementAndGet()
                        } catch (e: Exception) { if (active.get() && !relay.isClosed) warn(e) }
                    }
                } catch (e: Exception) { if (!relay.isClosed) warn(e) }
            }
            while (input.read() != -1) { /* Association lifetime is the control connection. */ }
        } finally {
            active.set(false)
            release(relay)
            direct?.let { release(it) }
            hops.values.forEach { release(it) }
            hops.clear()
        }
    }

    private fun openUdpHop(address: InetSocketAddress): Pair<Socket, InetSocketAddress> {
        val control = track(Socket())
        try {
            control.bind(InetSocketAddress(0))
            check(protectTcp(control)) { "UDP control socket protection failed" }
            control.connect(address, 3000)
            control.soTimeout = 3000
            val input = DataInputStream(control.getInputStream())
            val output = control.getOutputStream()
            output.write(byteArrayOf(5, 1, 0)); output.flush()
            require(input.readUnsignedByte() == 5 && input.readUnsignedByte() == 0) { "Native SOCKS authentication failed" }
            output.write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0)); output.flush()
            require(input.readUnsignedByte() == 5 && input.readUnsignedByte() == 0 && input.readUnsignedByte() == 0) {
                "Native SOCKS UDP association failed"
            }
            val relay = readEndpoint(input)
            require(relay.port > 0) { "Invalid native UDP relay port" }
            val host = if (relay.address.isAnyLocalAddress) address.address else relay.address
            require(host.isLoopbackAddress) { "Native UDP relay must be local" }
            return control to InetSocketAddress(host, relay.port)
        } catch (error: Exception) { release(control); throw error }
    }

    private fun copy(input: InputStream, output: OutputStream, counter: AtomicLong) {
        val buffer = ByteArray(16_384)
        while (running.get()) {
            val length = input.read(buffer)
            if (length == -1) return
            output.write(buffer, 0, length)
            counter.addAndGet(length.toLong())
        }
    }

    private fun readEndpoint(input: DataInputStream): InetSocketAddress {
        val address = when (input.readUnsignedByte()) {
            1 -> InetAddress.getByAddress(ByteArray(4).also { input.readFully(it) })
            4 -> InetAddress.getByAddress(ByteArray(16).also { input.readFully(it) })
            3 -> {
                val length = input.readUnsignedByte()
                require(length > 0) { "Empty SOCKS hostname" }
                hostResolver(ByteArray(length).also { input.readFully(it) }.toString(Charsets.US_ASCII))
            }
            else -> throw SocketException("Unsupported SOCKS address type")
        }
        return InetSocketAddress(address, input.readUnsignedShort())
    }

    private fun addressBytes(endpoint: InetSocketAddress): ByteArray {
        val address = endpoint.address.address
        return byteArrayOf(if (address.size == 4) 1 else 4) + address +
            byteArrayOf((endpoint.port shr 8).toByte(), endpoint.port.toByte())
    }

    private fun reply(output: OutputStream, result: Int, endpoint: InetSocketAddress = InetSocketAddress(loopback, 0)) {
        output.write(byteArrayOf(5, result.toByte(), 0) + addressBytes(endpoint))
        output.flush()
    }

    private fun udpHeader(endpoint: InetSocketAddress) = byteArrayOf(0, 0, 0) + addressBytes(endpoint)

    private fun <T : Closeable> track(resource: T): T {
        resources.add(resource)
        if (!running.get()) { release(resource); throw SocketException("Proxy stopped") }
        return resource
    }

    private fun release(resource: Closeable) {
        resources.remove(resource)
        runCatching { resource.close() }
    }

    private fun warn(error: Exception) {
        if (running.get()) {
            failures.incrementAndGet()
            onWarning("${error.javaClass.simpleName}: ${error.message}")
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        running.set(false)
        // Iterate the concurrent set directly. Kotlin toList() optimizes size==1
        // with iterator.next(), which races with another thread removing that item.
        resources.forEach { release(it) }
        workers.shutdownNow()
    }
}
