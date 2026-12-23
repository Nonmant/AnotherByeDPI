package com.asterlike.zapret2ui

import android.graphics.Color
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import kotlin.math.ceil
import android.widget.*
import com.asterlike.zapret2ui.engine.VpnProfile
import com.asterlike.zapret2ui.proxy.TgProxyRuntime
import com.asterlike.zapret2ui.proxy.TgProxyService
import com.asterlike.zapret2ui.vpn.VpnRuntime

internal class HomeScreen(activity: MainActivity) : ProfileViews(activity) {
    private val buttons = mutableMapOf<String, PowerRow>()
    private lateinit var proxy: PowerRow
    private lateinit var connect: TextView

    fun show(profiles: List<VpnProfile>) {
        val stack = content()
        stack.addView(FrameLayout(activity).apply {
            val height = dp(96)
            val title = SpannableString("AnotherByeDPI")
            title.setSpan(BackgroundColorSpan(yellow), 10, title.length, 0)
            addView(text(title, 20, ink, true).apply {
                letterSpacing = -0.035f
                setSingleLine()
                setAutoSizeTextTypeUniformWithConfiguration(14, 21, 1, TypedValue.COMPLEX_UNIT_DIP)
            }, FrameLayout.LayoutParams(full, dp(48)).apply { marginEnd = dp(148) })
            addView(text("VPN profiles", 14, blue, true), FrameLayout.LayoutParams(wrap, dp(46), Gravity.BOTTOM))
            addView(ImageView(activity).apply {
                setImageResource(R.drawable.ic_launcher)
                scaleType = ImageView.ScaleType.FIT_END
            }, FrameLayout.LayoutParams(dp(96), height, Gravity.END or Gravity.BOTTOM).apply {
                marginEnd = dp(49)
                bottomMargin = -dp(6)
            })
            addView(control(R.drawable.ic_info, "How to use AnotherByeDPI", ::help),
                FrameLayout.LayoutParams(dp(46), dp(46), Gravity.END))
            addView(control(R.drawable.ic_gear, "Manage buttons", activity.editor::manage),
                FrameLayout.LayoutParams(dp(46), dp(46), Gravity.END or Gravity.BOTTOM))
        }, full, dp(96))
        buttons.clear()
        val card = stack.card()
        profiles.filter { it.visible }.forEach { profile ->
            if (buttons.isNotEmpty()) card.divider()
            val button = PowerRow(profile.name, profileIcon(profile.id))
            button.row.press { activity.toggle(profile) }
            button.row.setOnLongClickListener {
                activity.editor.edit(profile, fromHome = true)
                true
            }
            buttons[profile.id] = button
            card.addView(button.row, full, wrap)
        }
        if (buttons.isEmpty()) stack.note("Use the gear to show or add VPN profiles.")
        stack.label("Telegram")
        proxy = PowerRow("Telegram proxy", icon(R.drawable.ic_tg, blue, 21, if (narrow) 35 else 42).apply {
            background = shape(sky, 12)
        }, small = true)
        proxy.row.press {
            if (TgProxyRuntime.state.value == TgProxyRuntime.State.STOPPED) TgProxyService.requestStart(activity)
            else TgProxyService.requestStop(activity)
        }
        connect = text("Connect", 13, blue, true).apply {
            contentDescription = activity.getString(R.string.connect_proxy_to_telegram)
            gravity = Gravity.CENTER
            background = android.graphics.drawable.InsetDrawable(shape(Color.TRANSPARENT, 20, 0xff99c4e3.toInt()), 0, dp(6), 0, dp(6))
            setPadding(dp(11), dp(10), dp(11), dp(10))
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(dp(11), textSize.toInt().coerceAtLeast(dp(12)),
                1, TypedValue.COMPLEX_UNIT_PX)
            press { TgProxyService.requestStart(activity, openTelegram = true) }
        }
        // Preserve the label's padding even at large font scales. The text can shrink
        // inside its share of the row while the power control keeps its own fixed slot.
        val natural = ceil(connect.paint.measureText(connect.text.toString())).toInt() + dp(24)
        val limit = dp((activity.resources.configuration.screenWidthDp * 0.23f).toInt().coerceIn(76, 104))
        proxy.row.addView(connect, 2, LinearLayout.LayoutParams(natural.coerceIn(dp(76), limit), dp(48)))
        stack.card().addView(proxy.row, full, wrap)
        updateVpn()
        updateTelegram()
    }

    private inner class PowerRow(title: String, badge: ImageView, small: Boolean = false) {
        val row = this@HomeScreen.row()
        private val caption = text("", if (small || narrow) 12 else 13, sub)
        private val power = icon(R.drawable.ic_power, sub, 20, 34)

        init {
            row.setPadding(dp(14), dp(9), dp(8), dp(9))
            row.minimumHeight = dp(72)
            row.addView(badge)
            row.fill(column().apply {
                setPadding(dp(if (narrow) 8 else 12), 0, dp(4), 0)
                addView(text(title, if (small) 14 else 16, ink, true).apply {
                    if (small) {
                        maxLines = 1
                        setAutoSizeTextTypeUniformWithConfiguration(dp(12), textSize.toInt().coerceAtLeast(dp(13)),
                            1, TypedValue.COMPLEX_UNIT_PX)
                    }
                })
                gap(3)
                addView(caption)
            })
            row.addView(power, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginStart = dp(6) })
        }

        fun update(status: String, on: Boolean, enabled: Boolean) {
            row.isEnabled = enabled
            row.setBackgroundColor(if (on) sky else Color.WHITE)
            caption.text = status
            caption.setTypeface(android.graphics.Typeface.DEFAULT, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            caption.setTextColor(if (on) blue else sub)
            power.setColorFilter(if (on) ink else sub)
            power.background = if (on) shape(yellow) else null
        }
    }

    fun updateVpn() {
        val state = VpnRuntime.state.value
        val enabled = state == VpnRuntime.State.STOPPED || state == VpnRuntime.State.RUNNING
        buttons.forEach { (id, button) ->
            val selected = id == VpnRuntime.profileId.value
            val label = when {
                selected && state == VpnRuntime.State.STARTING -> "Connecting…"
                selected && state == VpnRuntime.State.STOPPING -> "Disconnecting…"
                selected && state == VpnRuntime.State.RUNNING -> "Connected · Tap to disconnect"
                selected && VpnRuntime.error.value != null -> VpnRuntime.error.value.orEmpty()
                state == VpnRuntime.State.RUNNING -> "Tap to switch"
                else -> "Tap to connect"
            }
            button.update(label, selected && state == VpnRuntime.State.RUNNING, enabled)
        }
    }

    fun updateTelegram() {
        val state = TgProxyRuntime.state.value
        val running = state == TgProxyRuntime.State.LISTENING
        val enabled = state == TgProxyRuntime.State.STOPPED || running
        val status = TgProxyRuntime.error.value ?: when (state) {
            TgProxyRuntime.State.STOPPED -> "Tap to start"
            TgProxyRuntime.State.STARTING -> "Starting…"
            TgProxyRuntime.State.STOPPING -> "Stopping…"
            TgProxyRuntime.State.LISTENING -> if (TgProxyRuntime.stats.value.downloaded > 0)
                "Connected" else "Proxy ready"
        }
        proxy.update(status, running, enabled)
        connect.isEnabled = enabled
    }

    private fun help() = sheet("How to use AnotherByeDPI") { dialog ->
        fun section(name: String, body: String) {
            addView(text(name, 15, ink, true))
            gap(4)
            addView(text(body, 14, sub))
            gap(16)
        }
        section("VPN profiles", "Tap to connect, switch or disconnect. One local VPN runs at a time. By default it covers all other apps and uses Cloudflare or Google for encrypted DNS.")
        section("Manage buttons", "Hold a profile to edit it. Use the gear to add, reorder or restore buttons.")
        section("Telegram", "Power starts or stops the local proxy independently of the VPN. Connect starts it if needed and opens Telegram for confirmation.")
        addView(button("Privacy policy") { dialog.dismiss(); activity.privacy() }, full, wrap)
        addView(button("Got it", true) { dialog.dismiss() }, full, wrap)
    }
}
