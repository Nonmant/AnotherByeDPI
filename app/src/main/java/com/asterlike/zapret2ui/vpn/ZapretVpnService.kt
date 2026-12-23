package com.asterlike.zapret2ui.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.ParcelFileDescriptor
import android.util.Log
import com.asterlike.zapret2ui.MainActivity
import com.asterlike.zapret2ui.R
import com.asterlike.zapret2ui.data.ProfileStore
import com.asterlike.zapret2ui.engine.VpnProfile
import com.asterlike.zapret2ui.vpn.VpnRuntime.State
import com.asterlike.zapret2ui.utils.Constants
import hev.htproxy.TProxyService
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.Inet6Address
import java.net.InetSocketAddress

/** TUN -> native TCP/IP stack -> loopback SOCKS5 -> protected direct sockets. */
class ZapretVpnService : VpnService() {
    companion object {
        const val PROFILE_ID = "profileId"
        const val ACTION_START = "com.asterlike.zapret2ui.START"
        const val ACTION_STOP = "com.asterlike.zapret2ui.STOP"
        const val TAG = "ZapretVpnService"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycle = Mutex()
    private var vpnFd: ParcelFileDescriptor? = null
    private var proxy: LocalSocksProxy? = null
    private var dpi: NativeDpiProxy? = null
    private var encryptedDns: DnsOverHttps? = null
    private var nativeStarted = false
    private var health: Job? = null
    private var cleaned = false
    private var profileName = "VPN"
    @Volatile private var latestStartId = 0
    @Volatile private var destroyed = false

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(Constants.CHANNEL_VPN, "VPN profiles", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_START -> {
                val id = intent.getStringExtra(PROFILE_ID)
                val store = ProfileStore(this)
                val profile = store.read().firstOrNull { it.id == id }
                if (profile == null) {
                    stop(startId)
                    return START_NOT_STICKY
                }
                profileName = profile.name
                VpnRuntime.profileId.value = profile.id
                VpnRuntime.error.value = null
                VpnRuntime.state.value = State.STARTING
                startForeground(Constants.NOTIF_ID_VPN, notification("Connecting $profileName…"))
                scope.launch {
                    lifecycle.withLock {
                        if (!destroyed && startId == latestStartId) {
                            try {
                                if (vpnFd != null) cleanup(switching = true)
                                startVpn(startId, profile, store.addressSources(profile.id))
                            }
                            catch (e: CancellationException) { throw e }
                            catch (e: Exception) { fail(e, startId) }
                            catch (e: LinkageError) { fail(e, startId) }
                        }
                    }
                }
            }
            ACTION_STOP -> stop(startId)
            else -> stop(startId)
        }
        return START_NOT_STICKY
    }

    private suspend fun startVpn(startId: Int, profile: VpnProfile, addressSources: Map<String, String>) {
        cleaned = false
        VpnRuntime.state.value = State.STARTING
        VpnRuntime.error.value = null
        val engine = NativeDpiProxy(File(applicationInfo.nativeLibraryDir, "libciadpi.so"),
            File(filesDir, "logs/byedpi.log"), ::record)
        dpi = engine
        val dpiAddress = InetSocketAddress("127.0.0.1", engine.start(File(filesDir, "youtube-quic"), profile) { name ->
            assets.open(name).use { it.readBytes() }
        })
        // This UID is excluded from the VPN, so verified DoH connects directly.
        val dns = DnsOverHttps(profile.dns, addressSources)
        encryptedDns = dns
        dns.lookup("example.com")
        record("Encrypted DNS ready (verified HTTPS)")
        // A VPN-local address keeps profile lookups on our verified DoH path.
        val virtualDns = if (addressSources.isEmpty()) null else "10.111.222.2"
        val forwarder = LocalSocksProxy(
            virtualDns = virtualDns,
            protectTcp = { protect(it) }, protectUdp = { protect(it) },
            onWarning = { message -> Log.w(TAG, message) },
            upstreamProxy = dpiAddress, upstreamUdpProxy = dpiAddress,
            dnsResolver = dns::resolve, hostResolver = dns::lookup
        )
        proxy = forwarder
        val port = forwarder.start()
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val network = connectivity.activeNetwork?.takeIf {
            connectivity.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true
        } ?: connectivity.allNetworks.firstOrNull {
            val capabilities = connectivity.getNetworkCapabilities(it)
            capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        val ipv6 = network?.let { connectivity.getLinkProperties(it) }?.routes?.any {
            it.isDefaultRoute && it.destination.address is Inet6Address
        } == true
        record("Underlying IPv6 default route: $ipv6")
        val config = File(cacheDir, "tunnel.yml")
        val logFile = File(filesDir, "logs/tunnel.log").apply { parentFile?.mkdirs(); writeText("") }
        config.writeText("""
            tunnel:
              mtu: ${Constants.VPN_MTU}
              ipv4: ${Constants.VPN_ADDR}
              ipv6: 'fd00:111:222::1'
            socks5:
              address: 127.0.0.1
              port: $port
              udp: udp
            misc:
              task-stack-size: 86016
              max-session-count: 64
              connect-timeout: 10000
              log-file: '${logFile.absolutePath}'
              log-level: warn
        """.trimIndent())
        val builder = Builder()
            .setSession("$profileName · local VPN")
            .setMtu(Constants.VPN_MTU)
            .addAddress(Constants.VPN_ADDR, 32).addRoute("0.0.0.0", 0)
            .setBlocking(false).setConfigureIntent(openApp())
        if (virtualDns != null) builder.addDnsServer(virtualDns)
        else builder.addDnsServer(Constants.VPN_DNS_PRIMARY).addDnsServer(Constants.VPN_DNS_SECONDARY)
        when (profile.scope) {
            "YouTube only" -> builder.addAllowedApplication("com.google.android.youtube")
            "SoundCloud only" -> builder.addAllowedApplication("com.soundcloud.android")
            else -> builder.addDisallowedApplication(packageName)
        }
        if (ipv6) builder.addAddress("fd00:111:222::1", 128).addRoute("::", 0)
        vpnFd = builder.establish() ?: error("Android отклонил создание VPN")
        check(TProxyService.TProxyStartService(config.absolutePath, vpnFd!!.fd)) { "Tunnel start rejected" }
        nativeStarted = true
        delay(250)
        check(TProxyService.TProxyIsRunning() && forwarder.isRunning) { "Tunnel exited during initialization" }
        VpnRuntime.state.value = State.RUNNING
        record("Routing ready: ${profile.id}; ${profile.scope}; TCP/UDP/DNS")
        getSystemService(NotificationManager::class.java).notify(
            Constants.NOTIF_ID_VPN, notification("Local VPN connected")
        )
        health = scope.launch {
            while (isActive) {
                delay(5000)
                lifecycle.withLock {
                    if (vpnFd == null) return@launch
                    if (!TProxyService.TProxyIsRunning() || !forwarder.isRunning || (dpi != null && dpi?.isRunning != true)) {
                        fail(IllegalStateException("Forwarding engine stopped"), startId); return@launch
                    }
                    publishStats()
                }
            }
        }
    }

    private fun publishStats() {
        val stats = proxy?.stats() ?: return
        val tunnel = TProxyService.TProxyGetStats()
        record("Traffic: sent=${stats.sent} received=${stats.received} tcp=${stats.tcp} udp=${stats.udp} failures=${stats.failures} encryptedDns=${encryptedDns?.queries?.get()}; tun=${tunnel.joinToString(",")}")
    }

    private fun fail(error: Throwable, startId: Int) {
        Log.e(TAG, "Routing failed", error)
        VpnRuntime.error.value = error.message ?: error.javaClass.simpleName
        cleanup(); stopSelf(startId)
    }

    private fun stop(startId: Int) {
        VpnRuntime.state.value = State.STOPPING
        scope.launch { lifecycle.withLock { cleanup(); stopSelf(startId) } }
    }

    private fun cleanup(switching: Boolean = false) {
        if (cleaned) return
        cleaned = true
        health?.cancel(); health = null
        if (nativeStarted) {
            publishStats()
            TProxyService.TProxyStopService()
            nativeStarted = false
        }
        proxy?.close(); proxy = null
        encryptedDns?.close(); encryptedDns = null
        dpi?.close(); dpi = null
        vpnFd?.close(); vpnFd = null
        if (switching) return
        VpnRuntime.state.value = State.STOPPED
        stopForeground(STOP_FOREGROUND_REMOVE)
        record("Routing stopped; tunnel and upstream sockets closed")
    }

    private fun record(message: String) { Log.i(TAG, message) }

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notification(message: String): Notification = Notification.Builder(this, Constants.CHANNEL_VPN)
        .setContentTitle("$profileName · local VPN").setContentText(message)
        .setSmallIcon(R.drawable.ic_launcher).setContentIntent(openApp()).setOngoing(true)
        .addAction(0, "Disconnect", PendingIntent.getService(
            this, 1, Intent(this, ZapretVpnService::class.java).apply { action = ACTION_STOP }, PendingIntent.FLAG_IMMUTABLE
        )).build()

    override fun onRevoke() { stop(latestStartId); super.onRevoke() }

    override fun onDestroy() {
        destroyed = true
        scope.launch { lifecycle.withLock { cleanup() }; scope.cancel() }
        super.onDestroy()
    }
}
