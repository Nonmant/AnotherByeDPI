package com.asterlike.zapret2ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.View
import com.asterlike.zapret2ui.data.ProfileStore
import com.asterlike.zapret2ui.engine.VpnProfile
import com.asterlike.zapret2ui.proxy.TgProxyRuntime
import com.asterlike.zapret2ui.vpn.VpnRuntime
import com.asterlike.zapret2ui.vpn.ZapretVpnService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine

class MainActivity : Activity() {
    internal val store by lazy { ProfileStore(this) }
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val editor by lazy { ButtonEditor(this) }
    internal var back: (() -> Unit)? = null
    private val home by lazy { HomeScreen(this) }
    private var observation: Job? = null
    private var pendingId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = home.paper
        window.navigationBarColor = home.paper
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
            View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        pendingId = savedInstanceState?.getString("pendingProfile")
        showHome()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pendingProfile", pendingId)
        super.onSaveInstanceState(outState)
    }

    internal fun showHome() {
        back = null
        home.show(store.read())
    }

    internal fun toggle(profile: VpnProfile) {
        if (VpnRuntime.state.value == VpnRuntime.State.RUNNING && profile.id == VpnRuntime.profileId.value) {
            disconnect()
        } else {
            val permission = VpnService.prepare(this)
            if (permission == null) startProfile(profile.id) else {
                pendingId = profile.id
                startActivityForResult(permission, 1)
            }
        }
    }

    internal fun saveProfiles(items: List<VpnProfile>) {
        val active = VpnRuntime.profileId.value
        val before = store.read().find { it.id == active }
        store.save(items)
        if (VpnRuntime.state.value == VpnRuntime.State.RUNNING) {
            val updated = items.find { it.id == active }
            if (updated == null || !updated.visible) disconnect()
            else if (updated != before) startProfile(updated.id)
        }
    }

    private fun startProfile(id: String) {
        startForegroundService(Intent(this, ZapretVpnService::class.java)
            .setAction(ZapretVpnService.ACTION_START).putExtra(ZapretVpnService.PROFILE_ID, id))
    }

    private fun disconnect() {
        startService(Intent(this, ZapretVpnService::class.java).setAction(ZapretVpnService.ACTION_STOP))
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1) {
            if (resultCode == RESULT_OK) pendingId?.let(::startProfile)
            pendingId = null
        } else if (resultCode == RESULT_OK) {
            data?.data?.let { editor.document(requestCode, it) }
        }
    }

    internal fun privacy() {
        AlertDialog.Builder(this).setTitle("Privacy policy")
            .setMessage(assets.open("PRIVACY.md").bufferedReader().use { it.readText() })
            .setPositiveButton(android.R.string.ok, null).show()
    }

    override fun onStart() {
        super.onStart()
        observation = scope.launch {
            launch {
                combine(VpnRuntime.state, VpnRuntime.error, VpnRuntime.profileId) { _, _, _ -> Unit }
                    .collect { if (back == null) home.updateVpn() }
            }
            launch {
                combine(TgProxyRuntime.state, TgProxyRuntime.error, TgProxyRuntime.stats) { _, _, _ -> Unit }
                    .collect { if (back == null) home.updateTelegram() }
            }
        }
    }

    @Deprecated("Handle navigation within the activity")
    override fun onBackPressed() {
        back?.invoke() ?: super.onBackPressed()
    }

    override fun onStop() { observation?.cancel(); super.onStop() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
