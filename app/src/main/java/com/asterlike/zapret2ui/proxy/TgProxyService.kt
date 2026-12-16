package com.asterlike.zapret2ui.proxy

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.util.Log
import android.app.Notification
import com.asterlike.zapret2ui.MainActivity
import com.asterlike.zapret2ui.BuildConfig
import com.asterlike.zapret2ui.R
import com.asterlike.zapret2ui.data.SettingsRepository
import com.asterlike.zapret2ui.utils.Constants
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Local proxy service; LISTENING means the socket actually bound, not remote connectivity. */
class TgProxyService : Service() {
    companion object {
        const val ACTION_START = "com.asterlike.zapret2ui.TG_START"
        const val ACTION_STOP = "com.asterlike.zapret2ui.TG_STOP"
        fun requestStart(context: Context, openTelegram: Boolean = false) {
            context.startForegroundService(Intent(context, TgProxyService::class.java).setAction(ACTION_START).putExtra("openTelegram", openTelegram))
        }
        fun requestStop(context: Context) {
            context.startService(Intent(context, TgProxyService::class.java).setAction(ACTION_STOP))
        }
        suspend fun openTelegram(context: Context) {
            check(TgProxyRuntime.state.value == TgProxyRuntime.State.LISTENING) { "Start the local proxy first" }
            val settings = SettingsRepository(context).proxy()
            val uri = Uri.Builder().scheme("tg").authority("proxy")
                .appendQueryParameter("server", "127.0.0.1")
                .appendQueryParameter("port", settings.port.toString())
                .appendQueryParameter("secret", "dd" + settings.secret).build()
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycle = Mutex()
    private val owner = Any()
    @Volatile private var core: TgProxyCore? = null
    private var factory: TgUpstreamFactory? = null
    @Volatile private var generation = 0
    @Volatile private var destroyed = false

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(Constants.CHANNEL_PROXY, "Telegram Proxy", NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null && intent.action != ACTION_STOP && core?.isRunning == true) {
            scope.launch { lifecycle.withLock { openTelegramIfRequested(intent) } }
            return START_NOT_STICKY
        }
        val ticket = ++generation
        if (intent?.action == ACTION_STOP || intent == null) {
            TgProxyRuntime.state.value = TgProxyRuntime.State.STOPPING
            scope.launch { lifecycle.withLock { if (ticket == generation) stopCore(); stopSelf(startId) } }
            return START_NOT_STICKY
        }
        TgProxyRuntime.ownerToken = owner
        TgProxyRuntime.state.value = TgProxyRuntime.State.STARTING
        startForeground(Constants.NOTIF_ID_PROXY, notification("Connecting Telegram proxy…"))
        scope.launch {
            lifecycle.withLock {
                if (destroyed || ticket != generation) return@withLock
                if (core?.isRunning == true) return@withLock
                try {
                    TgProxyRuntime.state.value = TgProxyRuntime.State.STARTING
                    TgProxyRuntime.error.value = null
                    TgProxyRuntime.stats.value = TgProxyCore.Stats()
                    val settings = SettingsRepository(this@TgProxyService).proxy()
                    if (destroyed || ticket != generation) return@withLock
                    val transport = TgUpstreamFactory(BuildConfig.TELEGRAM_MIDDLE_PROXY, BuildConfig.TELEGRAM_AD_TAG)
                    factory = transport
                    val proxy = TgProxyCore(settings.port, settings.secret,
                        onLog = ::record,
                        onStats = { if (ticket == generation && TgProxyRuntime.ownerToken === owner) TgProxyRuntime.stats.value = it },
                        onFatal = { if (ticket == generation && TgProxyRuntime.ownerToken === owner) { TgProxyRuntime.error.value = it; stopSelf(startId) } },
                        upstreamFactory = transport::connect)
                    core = proxy
                    proxy.start()
                    if (ticket != generation) { stopCore(); return@withLock }
                    TgProxyRuntime.state.value = TgProxyRuntime.State.LISTENING
                    record("Transport: official Telegram ${if (BuildConfig.TELEGRAM_MIDDLE_PROXY) "middle proxy" else "WebSocket"}")
                    getSystemService(NotificationManager::class.java).notify(Constants.NOTIF_ID_PROXY,
                        notification("127.0.0.1:${proxy.localPort} · MTProto"))
                    openTelegramIfRequested(intent)
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    TgProxyRuntime.error.value = error.message ?: "Proxy startup failed"
                    record("Startup failed: ${TgProxyRuntime.error.value}")
                    stopCore(); stopSelf(startId)
                }
            }
        }
        return START_NOT_STICKY
    }
    private suspend fun openTelegramIfRequested(intent: Intent) {
        if (intent.getBooleanExtra("openTelegram", false) && TgProxyRuntime.state.value == TgProxyRuntime.State.LISTENING) {
            try { openTelegram(this) }
            catch (_: android.content.ActivityNotFoundException) {
                TgProxyRuntime.error.value = "Install Telegram, then reconnect the proxy."
            }
        }
    }
    private fun stopCore() {
        val last = core?.stats()
        core?.close(); core = null
        factory?.close(); factory = null
        if (TgProxyRuntime.ownerToken === owner) {
            TgProxyRuntime.state.value = TgProxyRuntime.State.STOPPED
            last?.let { TgProxyRuntime.stats.value = it.copy(active = 0) }
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }
    private fun record(message: String) { Log.i("TgProxyCore", message) }
    private fun notification(text: String) = Notification.Builder(this, Constants.CHANNEL_PROXY)
        .setContentTitle("Telegram · local proxy").setContentText(text)
        .setSmallIcon(R.drawable.ic_launcher).setOngoing(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .addAction(0, "Disconnect", PendingIntent.getService(this, 1,
            Intent(this, TgProxyService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)).build()
    override fun onDestroy() {
        destroyed = true; generation++
        scope.launch { lifecycle.withLock { stopCore() }; scope.cancel() }
        super.onDestroy()
    }
}
