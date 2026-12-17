package com.asterlike.zapret2ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.asterlike.zapret2ui.proxy.TgProxyRuntime
import com.asterlike.zapret2ui.proxy.TgProxyService
import com.asterlike.zapret2ui.vpn.VpnRuntime
import com.asterlike.zapret2ui.vpn.ZapretVpnService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observation: Job? = null
    private lateinit var youtube: Button
    private lateinit var telegram: Button
    private lateinit var telegramConnect: Button
    private lateinit var youtubeStatus: TextView
    private lateinit var telegramStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = (24 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        fun text(value: String, size: Float) = TextView(this).apply {
            text = value
            textSize = size
            setPadding(0, padding / 2, 0, padding / 2)
            layout.addView(this)
        }
        text(getString(R.string.app_name), 28f)
        text("Connect YouTube starts a local VPN for all other apps. DNS queries go to Cloudflare or Google. The Telegram proxy runs separately.", 16f)
        text("Privacy policy", 16f).apply {
            setTextColor(linkTextColors)
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Privacy policy")
                    .setMessage(assets.open("PRIVACY.md").bufferedReader().use { it.readText() })
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
        youtube = Button(this).apply {
            setOnClickListener {
                if (VpnRuntime.state.value == VpnRuntime.State.RUNNING) {
                    startService(Intent(this@MainActivity, ZapretVpnService::class.java).setAction(ZapretVpnService.ACTION_STOP))
                } else {
                    val permission = VpnService.prepare(this@MainActivity)
                    if (permission == null) startYoutube() else startActivityForResult(permission, 1)
                }
            }
            layout.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        youtubeStatus = text("", 14f)
        telegram = Button(this).apply {
            setOnClickListener {
                if (TgProxyRuntime.state.value == TgProxyRuntime.State.STOPPED) TgProxyService.requestStart(this@MainActivity)
                else TgProxyService.requestStop(this@MainActivity)
            }
            layout.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        telegramConnect = Button(this).apply {
            text = getString(R.string.connect_proxy_to_telegram)
            setOnClickListener { TgProxyService.requestStart(this@MainActivity, openTelegram = true) }
            layout.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        telegramStatus = text("", 14f)
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(layout) })
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    private fun startYoutube() {
        startForegroundService(Intent(this, ZapretVpnService::class.java).setAction(ZapretVpnService.ACTION_START))
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) startYoutube()
    }

    override fun onStart() {
        super.onStart()
        observation = scope.launch {
            launch {
                combine(VpnRuntime.state, VpnRuntime.error) { state, error -> state to error }.collect { (state, error) ->
                    youtube.text = if (state == VpnRuntime.State.RUNNING) "Disconnect YouTube" else "Connect YouTube"
                    youtube.isEnabled = state == VpnRuntime.State.STOPPED || state == VpnRuntime.State.RUNNING
                    youtubeStatus.text = error ?: when (state) {
                        VpnRuntime.State.STOPPED -> "Disconnected"
                        VpnRuntime.State.STARTING -> "Connecting…"
                        VpnRuntime.State.RUNNING -> "Connected · local VPN"
                        VpnRuntime.State.STOPPING -> "Disconnecting…"
                    }
                }
            }
            launch {
                combine(TgProxyRuntime.state, TgProxyRuntime.error, TgProxyRuntime.stats) { state, error, stats -> Triple(state, error, stats) }.collect { (state, error, stats) ->
                    telegram.text = if (state == TgProxyRuntime.State.LISTENING) "Disable Telegram proxy" else "Enable Telegram proxy"
                    telegram.isEnabled = state == TgProxyRuntime.State.STOPPED || state == TgProxyRuntime.State.LISTENING
                    telegramConnect.isEnabled = telegram.isEnabled
                    telegramStatus.text = error ?: when (state) {
                        TgProxyRuntime.State.STOPPED -> "Disconnected"
                        TgProxyRuntime.State.STARTING -> "Connecting…"
                        TgProxyRuntime.State.LISTENING -> if (stats.downloaded > 0) "Telegram connected · ${stats.downloaded / 1024} KB received" else "Local proxy ready"
                        TgProxyRuntime.State.STOPPING -> "Disconnecting…"
                    }
                }
            }
        }
    }

    override fun onStop() { observation?.cancel(); super.onStop() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
