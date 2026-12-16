package com.asterlike.zapret2ui.proxy

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/** Public Telegram bootstrap data is separate from the device's client secret. */
internal class MiddleProxyConfig(
    private val bootstrap: ByteArray,
    private val endpoints: Map<Int, List<InetSocketAddress>>,
    private val publicIp: InetAddress
) {
    companion object {
        fun fetch(client: OkHttpClient): MiddleProxyConfig {
            fun get(url: String): ByteArray = client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("ME bootstrap HTTP ${response.code}")
                val body = response.body ?: throw IOException("Empty ME bootstrap")
                body.byteStream().use { input ->
                    val data = ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (data.size() + count > 32768) throw IOException("ME bootstrap too large")
                        data.write(buffer, 0, count)
                    }
                    data.toByteArray()
                }
            }
            val bootstrap = try { get("https://core.telegram.org/getProxySecret") }
                catch (_: IOException) { MiddleProxySeed.bootstrap }
            if (bootstrap.size !in 128..512) throw IOException("Invalid ME bootstrap")
            val config = try { get("https://core.telegram.org/getProxyConfig").toString(Charsets.US_ASCII) }
                catch (_: IOException) { MiddleProxySeed.config }
            val endpoints = Regex("proxy_for\\s+(-?\\d+)\\s+([0-9.]+):(\\d+);").findAll(config).map {
                it.groupValues[1].toInt() to InetSocketAddress(it.groupValues[2], it.groupValues[3].toInt())
            }.groupBy({ it.first }, { it.second })
            if (endpoints.isEmpty()) throw IOException("Empty ME configuration")
            val ip = get("https://api.ipify.org").toString(Charsets.US_ASCII).trim()
            if (!ip.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))) throw IOException("ME needs a public IPv4 address")
            return MiddleProxyConfig(bootstrap, endpoints, InetAddress.getByName(ip))
        }
    }

    fun connect(dc: Int, media: Boolean, adTag: String): TgUpstream {
        require(adTag.isEmpty() || adTag.matches(Regex("[0-9a-fA-F]{32}"))) { "Invalid advertising tag" }
        val tag = adTag.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val candidates = endpoints[if (media) -dc else dc] ?: throw IOException("No ME for DC$dc")
        var failure: IOException? = null
        for (endpoint in candidates.shuffled().take(2)) {
            val socket = Socket()
            try {
                socket.connect(endpoint, 4000)
                return MiddleProxyUpstream(socket, bootstrap, InetSocketAddress(publicIp, socket.localPort), tag)
            } catch (error: IOException) { socket.close(); failure = error }
        }
        throw IOException("Telegram ME DC$dc is unreachable", failure)
    }
}

internal class MiddleProxyUpstream(
    private val socket: Socket,
    private val bootstrap: ByteArray,
    private val egress: InetSocketAddress,
    private val tag: ByteArray
) : TgUpstream {
    override val description = "Telegram middle proxy${if (tag.isNotEmpty()) " with advertising tag" else " (no advertising tag)"}"
    override val packetFrames = true
    override val obfuscated = false
    private lateinit var connection: MiddleProxy
    override fun start(session: MtProtoSession, client: InetSocketAddress) {
        connection = MiddleProxy(socket, bootstrap, egress, client, session.protocol, tag)
    }
    override fun send(bytes: ByteArray) = connection.send(bytes)
    override fun receive(): ByteArray? = connection.receive()
    override fun close() { socket.close() }
}
