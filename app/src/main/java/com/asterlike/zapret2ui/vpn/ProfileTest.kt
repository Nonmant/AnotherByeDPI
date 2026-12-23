package com.asterlike.zapret2ui.vpn

import android.content.Context
import com.asterlike.zapret2ui.engine.VpnProfile
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.nio.file.Files
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Check a draft on its own loopback port without changing the active tunnel. */
internal suspend fun testProfile(context: Context, profile: VpnProfile): String {
    val directory = Files.createTempDirectory(context.cacheDir.toPath(), "profile-test").toFile()
    try {
        val binary = File(context.applicationInfo.nativeLibraryDir, "libciadpi.so")
        NativeDpiProxy(binary, File(directory, "test.log")) {}.use { engine ->
            val port = engine.start(directory, profile) { context.assets.open(it).use { input -> input.readBytes() } }
            val host = "example.com"
            val address = DnsOverHttps(profile.dns).use { it.lookup(host) }
            Socket(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))).use { socket ->
                socket.soTimeout = 7000
                socket.connect(InetSocketAddress(address, 443), 7000)
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                (factory.createSocket(socket, host, 443, true) as SSLSocket).use { tls ->
                    tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                    tls.startHandshake()
                }
            }
            return "Encrypted DNS succeeded. TLS to $host succeeded through the draft proxy. This checks basic connectivity only. Test streaming in the target app."
        }
    } finally {
        directory.deleteRecursively()
    }
}
