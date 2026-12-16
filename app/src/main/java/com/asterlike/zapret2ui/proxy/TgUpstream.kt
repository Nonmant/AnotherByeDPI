package com.asterlike.zapret2ui.proxy

import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

interface TgUpstream : Closeable {
    val description: String
    val packetFrames: Boolean
    val obfuscated: Boolean get() = true
    fun start(session: MtProtoSession, client: InetSocketAddress) { send(session.upstreamInit) }
    fun send(bytes: ByteArray)
    fun receive(): ByteArray?
}

class WsTgUpstream private constructor(override val description: String) : TgUpstream {
    companion object {
        fun connect(url: String, client: OkHttpClient, description: String = "WebSocket"): WsTgUpstream {
            val upstream = WsTgUpstream(description)
            val ready = CompletableFuture<Unit>()
            upstream.socket = client.newWebSocket(Request.Builder().url(url)
                .header("Sec-WebSocket-Protocol", "binary").build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { ready.complete(Unit) }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (bytes.size == 0) return
                    val queued = upstream.queuedBytes.addAndGet(bytes.size.toLong())
                    if (bytes.size > 2 * 1024 * 1024 || queued > 4 * 1024 * 1024 || !upstream.queue.offer(bytes.toByteArray())) {
                        upstream.queuedBytes.addAndGet(-bytes.size.toLong())
                        upstream.failure = IOException("WebSocket receive backlog limit")
                        upstream.close()
                    }
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    upstream.failure = IOException("Expected binary WebSocket data"); upstream.close()
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, null); upstream.closed.set(true)
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val error = IOException("WebSocket failed${response?.code?.let { " HTTP $it" } ?: ""}", t)
                    upstream.failure = error; upstream.closed.set(true); ready.completeExceptionally(error)
                }
            })
            try { ready.get(7, TimeUnit.SECONDS) }
            catch (error: Exception) {
                upstream.close()
                val cause = generateSequence<Throwable>(error) { it.cause }.take(8).last()
                throw IOException("WebSocket handshake failed: $description; ${cause.javaClass.simpleName}: ${cause.message?.take(180)}", error)
            }
            return upstream
        }
    }
    override val packetFrames = true
    private val queue = ArrayBlockingQueue<ByteArray>(256)
    private val queuedBytes = AtomicLong()
    private val closed = AtomicBoolean()
    @Volatile private var failure: IOException? = null
    private var socket: WebSocket? = null
    override fun send(bytes: ByteArray) {
        if (closed.get() || socket?.queueSize()?.let { it > 4 * 1024 * 1024 } == true || socket?.send(bytes.toByteString()) != true)
            throw IOException("WebSocket is closed or its send queue is full")
    }
    override fun receive(): ByteArray? {
        while (true) {
            queue.poll(200, TimeUnit.MILLISECONDS)?.let { queuedBytes.addAndGet(-it.size.toLong()); return it }
            if (closed.get()) { failure?.let { throw it }; return null }
        }
    }
    override fun close() { closed.set(true); socket?.cancel() }
}

/** Official Telegram WebSocket or encrypted middle-proxy transport. */
class TgUpstreamFactory(private val middleProxy: Boolean = false, private val adTag: String = "") : Closeable {
    private val addresses = mapOf(1 to "149.154.175.50", 2 to "149.154.167.220", 3 to "149.154.175.100",
        4 to "149.154.167.220", 5 to "149.154.171.5", 203 to "91.105.192.100")
    private val client = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS).writeTimeout(5, TimeUnit.SECONDS).callTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private val meConfig by lazy { MiddleProxyConfig.fetch(client) }

    fun connect(dc: Int, media: Boolean): TgUpstream {
        if (middleProxy) return meConfig.connect(dc, media, adTag)
        val webDc = if (dc == 203) 2 else dc
        val domain = "kws$webDc.web.telegram.org"
        val routeClient = client.newBuilder().dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                require(hostname == domain) { "Unexpected Telegram host" }
                return listOf(InetAddress.getByName(addresses.getValue(dc)))
            }
        }).build()
        return WsTgUpstream.connect("https://$domain/apiws", routeClient,
            "DC$dc${if (media) " media" else ""} via $domain")
    }
    override fun close() {
        client.dispatcher.cancelAll(); client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }
}
