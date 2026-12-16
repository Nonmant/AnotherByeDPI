package com.asterlike.zapret2ui.proxy

import kotlinx.coroutines.*
import java.io.Closeable
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Loopback MTProto listener. Client and Telegram cipher streams are independent. */
class TgProxyCore(
    private val port: Int = 1443,
    private val secret: String,
    private val onLog: (String) -> Unit = {},
    private val onStats: (Stats) -> Unit = {},
    private val onFatal: (String) -> Unit = {},
    private val nonce: () -> ByteArray = { MtProtoSession.randomNonce() },
    private val upstreamFactory: (Int, Boolean) -> TgUpstream
) : Closeable {
    companion object {
        fun generateSecret() = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    }
    data class Stats(val accepted: Int = 0, val authenticated: Int = 0, val upstream: Int = 0,
        val active: Int = 0, val uploaded: Long = 0, val downloaded: Long = 0, val failures: Int = 0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean()
    private val closed = AtomicBoolean()
    private val clients = Semaphore(16)
    private val resources = ConcurrentHashMap.newKeySet<Closeable>()
    private val accepted = AtomicInteger(); private val authenticated = AtomicInteger()
    private val upstream = AtomicInteger(); private val active = AtomicInteger(); private val failures = AtomicInteger()
    private val uploaded = AtomicLong(); private val downloaded = AtomicLong()
    private var listener: ServerSocket? = null
    val isRunning get() = running.get() && listener?.isClosed == false
    val localPort get() = checkNotNull(listener).localPort
    fun stats() = Stats(accepted.get(), authenticated.get(), upstream.get(), active.get(), uploaded.get(), downloaded.get(), failures.get())
    private fun publish() = onStats(stats())

    fun start(): Int {
        require(MtProtoSession.validSecret(secret)) { "Invalid MTProto secret" }
        check(!closed.get() && running.compareAndSet(false, true)) { "Proxy already started or closed" }
        try {
            listener = track(ServerSocket().apply {
                reuseAddress = true; bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 16)
            })
            onLog("Listening on 127.0.0.1:$localPort (MTProto)")
            scope.launch {
                try {
                    while (isActive && running.get()) {
                        val client = listener!!.accept()
                        if (!clients.tryAcquire()) { client.close(); continue }
                        track(client)
                        val id = accepted.incrementAndGet(); active.incrementAndGet(); publish()
                        launch {
                            try { handle(client, id) }
                            catch (error: Exception) {
                                if (running.get() && !client.isClosed && error !is CancellationException) {
                                    failures.incrementAndGet(); onLog("#$id ${error.javaClass.simpleName}: ${error.message}")
                                }
                            }
                        }.invokeOnCompletion { release(client); active.decrementAndGet(); clients.release(); publish() }
                    }
                } catch (error: Exception) {
                    if (running.get()) { onFatal("Listener failed: ${error.message}"); close() }
                }
            }
            return localPort
        } catch (error: Exception) { close(); throw error }
    }

    private suspend fun handle(client: Socket, id: Int) = coroutineScope {
        client.soTimeout = 10_000; client.tcpNoDelay = true
        val input = DataInputStream(client.getInputStream())
        val header = ByteArray(64).also(input::readFully)
        val session = MtProtoSession(header, secret, nonce())
        authenticated.incrementAndGet(); publish()
        onLog("#$id authenticated MTProto DC${session.dc}${if (session.media) " media" else ""}")
        val remote = track(upstreamFactory(session.dc, session.media))
        try {
            client.soTimeout = 300_000
            remote.start(session, client.remoteSocketAddress as InetSocketAddress)
            val framer = if (remote.packetFrames) MtProtoPacketFramer(session.protocol) else null
            upstream.incrementAndGet(); publish(); onLog("#$id DC${session.dc} ${remote.description} upstream connected")
            val downstream = launch(Dispatchers.IO) {
                try {
                    while (isActive && running.get()) {
                        val bytes = remote.receive() ?: break
                        client.getOutputStream().write(session.toClient(bytes, remote.obfuscated))
                        downloaded.addAndGet(bytes.size.toLong()); publish()
                    }
                } catch (error: Exception) {
                    if (running.get() && !client.isClosed && error !is CancellationException) {
                        failures.incrementAndGet(); onLog("#$id upstream stream: ${error.javaClass.simpleName}: ${error.message}")
                    }
                } finally { release(client); release(remote) }
            }
            try {
                val buffer = ByteArray(16_384)
                while (isActive && running.get()) {
                    val n = input.read(buffer)
                    if (n == -1) break
                    val encoded = session.encodeOutgoing(buffer.copyOf(n))
                    val chunk = if (remote.obfuscated) encoded else encoded.copy(encrypted = encoded.plain)
                    val packets = framer?.append(chunk) ?: listOf(chunk.encrypted)
                    packets.forEach { remote.send(it); uploaded.addAndGet(it.size.toLong()) }
                    publish()
                }
            } finally { release(client); release(remote); downstream.cancel() }
        } finally { release(remote) }
    }
    private fun <T : Closeable> track(resource: T): T {
        resources.add(resource)
        if (!running.get()) { release(resource); throw SocketException("Proxy stopped") }
        return resource
    }
    private fun release(resource: Closeable) { resources.remove(resource); runCatching { resource.close() } }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        running.set(false); resources.forEach(::release); scope.cancel()
        onLog("Proxy stopped; sockets closed")
    }
}
