package com.asterlike.zapret2ui.vpn

import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.Closeable
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** RFC 8484 with certificate verification and fixed bootstrap IPs to avoid circular DNS lookups. */
class DnsOverHttps(provider: String, private val addressSources: Map<String, String> = emptyMap()) : Closeable {
    private val providers = listOf("cloudflare-dns.com" to listOf("1.1.1.1", "1.0.0.1"), "dns.google" to listOf("8.8.8.8", "8.8.4.4"))
        .filter { provider == "Cloudflare + Google" ||
            it.first == if (provider == "Google") "dns.google" else "cloudflare-dns.com" }
    private val preferred = AtomicInteger(0)
    private val ids = AtomicInteger(0x5a50)
    val queries = AtomicLong()
    private val client = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS).readTimeout(2500, TimeUnit.MILLISECONDS)
        .callTimeout(3500, TimeUnit.MILLISECONDS)
        .proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = providers.firstOrNull { it.first == hostname }
                ?.second?.map { InetAddress.getByName(it) }
                ?: throw UnknownHostException("Unknown encrypted DNS provider")
        })
        .build()

    fun resolve(query: ByteArray): ByteArray {
        if (query.size !in 12..4096) throw IOException("Invalid DNS query size")
        if (addressSources.isNotEmpty()) {
            val source = addressSources[DnsWire.questionHost(query, addressesOnly = true)]
            if (source != null) {
                val alternate = request(DnsWire.query(source, ids.incrementAndGet() and 65535))
                val addresses = DnsWire.addresses(alternate).take(4)
                if (addresses.isNotEmpty()) DnsWire.addressOverride(query, addresses)?.let { return it }
            }
        }
        return request(query)
    }

    private fun request(query: ByteArray): ByteArray {
        var failure: IOException? = null
        val first = preferred.get()
        for (offset in providers.indices) {
            val index = (first + offset) % providers.size
            val request = Request.Builder().url("https://${providers[index].first}/dns-query")
                .header("Accept", "application/dns-message")
                .post(query.toRequestBody("application/dns-message".toMediaType())).build()
            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("Encrypted DNS HTTP ${response.code}")
                    if (!response.header("Content-Type").orEmpty().substringBefore(';').trim().equals("application/dns-message", true))
                        throw IOException("Unexpected encrypted DNS content type")
                    val body = response.body ?: throw IOException("Empty encrypted DNS response")
                    val bytes = body.byteStream().use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(4096)
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            if (output.size() + count > 65497) throw IOException("Encrypted DNS response is too large")
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    if (!DnsWire.validResponse(query, bytes)) throw IOException("Invalid encrypted DNS response")
                    if ((bytes[3].toInt() and 15) in setOf(2, 5)) throw IOException("Encrypted DNS upstream failure")
                    preferred.set(index)
                    queries.incrementAndGet()
                    return bytes
                }
            } catch (error: IOException) { failure = error }
        }
        throw failure ?: IOException("Encrypted DNS unavailable")
    }

    fun lookup(host: String): InetAddress {
        val response = resolve(DnsWire.query(host, ids.incrementAndGet() and 65535))
        return DnsWire.addresses(response).firstOrNull() ?: throw UnknownHostException(host)
    }

    override fun close() {
        client.dispatcher.cancelAll()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

}
