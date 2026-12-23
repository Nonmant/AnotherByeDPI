package com.asterlike.zapret2ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*
import com.asterlike.zapret2ui.engine.TrafficRule
import com.asterlike.zapret2ui.engine.VpnProfile
import com.asterlike.zapret2ui.vpn.VpnRuntime
import com.asterlike.zapret2ui.vpn.testProfile
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONObject

internal class ButtonEditor(activity: MainActivity) : ProfileViews(activity) {
    private val store get() = activity.store
    private lateinit var draft: VpnProfile
    private var fromHome = false
    private var export: VpnProfile? = null
    private var importName = ""

    private fun checked(action: () -> Unit) {
        try { action() } catch (e: Exception) { message(e.message ?: "Invalid configuration") }
    }

    private fun LinearLayout.input(title: String, value: String, lines: Int = 1): EditText {
        label(title)
        return EditText(activity).apply {
            setText(value)
            setTextColor(ink)
            textSize = 15f
            setSingleLine(lines == 1)
            minLines = lines
            gravity = Gravity.TOP
            background = shape(Color.WHITE, 12)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            this@input.addView(this, full, wrap)
        }
    }

    private fun LinearLayout.option(title: String, value: Boolean) = CheckBox(activity).apply {
        text = title
        setTextColor(ink)
        isChecked = value
        minHeight = dp(48)
        this@option.addView(this, full, wrap)
    }

    private fun choose(title: String, options: List<String>, current: String, set: (String) -> Unit) {
        AlertDialog.Builder(activity).setTitle(title)
            .setSingleChoiceItems(options.toTypedArray(), options.indexOf(current)) { dialog, index ->
                dialog.dismiss()
                set(options[index])
            }.show()
    }

    private fun LinearLayout.entry(res: Int, title: String, value: String, action: () -> Unit) {
        if (childCount > 0) divider()
        addView(row().apply {
            setPadding(dp(14), dp(6), dp(10), dp(6))
            addView(icon(res, blue))
            fill(labels(title, value))
            addView(icon(R.drawable.ic_right, sub))
            press(action)
        }, full, wrap)
    }

    // A tap calls performClick below. TalkBack can also open the move menu directly.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun LinearLayout.sortable(index: Int, badge: ImageView, title: String, value: String,
                                      edit: () -> Unit, menu: () -> Unit, move: (Int) -> Unit) {
        val list = this
        if (childCount > 0) divider()
        val item = row()
        val grip = control(R.drawable.ic_grip, "Move $title", menu)
        var start = 0f
        grip.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    start = event.rawY
                    view.parent.requestDisallowInterceptTouchEvent(true)
                    item.translationZ = dp(5).toFloat()
                }
                MotionEvent.ACTION_MOVE -> item.translationY = event.rawY - start
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                    val y = item.y + item.height / 2
                    item.translationY = 0f
                    item.translationZ = 0f
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        val target = (0 until list.childCount step 2).minBy {
                            val child = list.getChildAt(it)
                            kotlin.math.abs(child.top + child.height / 2 - y)
                        } / 2
                        if (target != index) move(target) else view.performClick()
                    }
                }
            }
            true
        }
        item.addView(grip)
        item.addView(badge)
        item.fill(labels(title, value, true))
        item.addView(control(R.drawable.ic_dots, "Options for $title", menu))
        item.minimumHeight = dp(72)
        item.setBackgroundColor(Color.WHITE)
        item.press(edit)
        addView(item, full, wrap)
    }

    private fun confirm(title: String, action: () -> Unit) {
        AlertDialog.Builder(activity).setTitle(title).setNegativeButton("Cancel", null)
            .setPositiveButton("Confirm") { _, _ -> action() }.show()
    }

    private fun menu(title: String, index: Int, size: Int, move: (Int) -> Unit,
                     options: Map<String, () -> Unit>) = sheet(title) { dialog ->
        fun action(label: String, block: () -> Unit) {
            addView(button(label) { dialog.dismiss(); block() }.apply {
                gravity = Gravity.CENTER_VERTICAL
            }, full, wrap)
        }
        options.forEach { (name, block) -> action(name, block) }
        if (index > 0) action("Move up") { move(index - 1) }
        if (index < size - 1) action("Move down") { move(index + 1) }
    }

    fun manage() {
        val items = store.read().toMutableList()
        fun applyChanges() { activity.saveProfiles(items); manage() }
        val stack = page("Manage buttons", activity::showHome)
        stack.addView(text("Drag to reorder. Tap a button to edit it, or open its menu for more options.", 14, sub))
        stack.label("VPN buttons")
        val card = stack.card()
        items.forEachIndexed { index, p ->
            val base = store.defaults.firstOrNull { it.id == p.id }
            val status = when {
                !p.visible -> " · Hidden"
                VpnRuntime.profileId.value == p.id && VpnRuntime.state.value == VpnRuntime.State.RUNNING -> " · Connected"
                base == null -> ""
                p == base -> " · Default"
                else -> " · Modified"
            }
            fun move(to: Int) { items.add(to, items.removeAt(index)); applyChanges() }
            val options = linkedMapOf<String, () -> Unit>(
                "Edit" to { edit(p) },
                "Duplicate" to { create(p, p.name + " copy") },
                "Export profile" to {
                    export = p
                    activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                        .putExtra(Intent.EXTRA_TITLE, p.name + ".json"), EXPORT)
                }
            )
            options[if (p.visible) "Hide from main screen" else "Show on main screen"] = {
                items[index] = p.copy(visible = !p.visible)
                applyChanges()
            }
            if (base != null) options["Restore default"] = {
                confirm("Restore ${base.name}?") { items[index] = base; applyChanges() }
            } else options["Delete"] = {
                confirm("Delete ${p.name}?") { items.removeAt(index); applyChanges() }
            }
            card.sortable(index, profileIcon(p.id), p.name, (if (base == null) "Custom" else "Built-in") + status,
                { edit(p) }, { menu(p.name, index, items.size, ::move, options) }, ::move)
        }
        stack.gap(20)
        stack.addView(button("Add button", true, R.drawable.ic_plus) { add() }, full, wrap)
        stack.addView(button("Restore original buttons", symbol = R.drawable.ic_restore) { restore() }, full, wrap)
        stack.note("Only one VPN button can be active. Telegram has its own controls on the main screen.")
    }

    private fun restore() = sheet("Restore original buttons?") { dialog ->
        addView(text("Reset the built-in profiles to their original settings.", 14, sub))
        val order = option("Restore original order", true)
        val show = option("Show hidden built-in buttons", true)
        val remove = option("Delete custom buttons", false)
        addView(button("Restore", true) {
            val defaults = store.defaults.associateBy { it.id }
            val restored = store.read().mapNotNull { p ->
                val base = defaults[p.id]
                if (base != null) base.copy(visible = show.isChecked || p.visible)
                else p.takeUnless { remove.isChecked }
            }
            val ids = defaults.keys.toList()
            activity.saveProfiles(if (order.isChecked) restored.sortedBy {
                ids.indexOf(it.id).takeIf { i -> i >= 0 } ?: ids.size
            } else restored)
            dialog.dismiss()
            manage()
        }, full, wrap)
        addView(button("Cancel") { dialog.dismiss() }, full, wrap)
    }

    private fun add() {
        val stack = page("Add button", ::manage)
        val name = stack.input("Button name", "")
        val profiles = store.read()
        stack.label("Start from")
        val group = RadioGroup(activity)
        (listOf("Empty configuration") + profiles.map { it.name } + "Import profile from JSON")
            .forEach { label ->
                group.addView(RadioButton(activity).apply {
                    id = View.generateViewId()
                    text = label
                    setTextColor(ink)
                    minHeight = dp(48)
                })
            }
        group.check(group.getChildAt(0).id)
        stack.card().addView(group)
        stack.gap(20)
        stack.addView(button("Continue", true) {
            val value = name.text.toString().trim()
            val index = group.indexOfChild(group.findViewById(group.checkedRadioButtonId)) - 1
            if (index == profiles.size) {
                importName = value
                activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json"), IMPORT)
            } else create(profiles.getOrNull(index), value)
        }, full, wrap)
    }

    private fun create(source: VpnProfile?, name: String) {
        edit((source ?: VpnProfile("", "", emptyList())).copy(
            id = UUID.randomUUID().toString(), name = name, visible = true))
    }

    fun document(code: Int, uri: Uri) = checked {
        val resolver = activity.contentResolver
        when (code) {
            EXPORT -> {
                val json = store.encode(checkNotNull(export)).toString(2)
                checkNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(json) }
                message("Profile exported")
            }
            IMPORT -> {
                val buffer = CharArray(65537)
                var total = 0
                checkNotNull(resolver.openInputStream(uri)).bufferedReader().use { reader ->
                    while (total < buffer.size) {
                        val n = reader.read(buffer, total, buffer.size - total)
                        if (n < 0) break
                        total += n
                    }
                }
                require(total < buffer.size) { "Profile file too large" }
                val p = store.decode(JSONObject(String(buffer, 0, total)))
                p.arguments()
                create(p, importName.ifBlank { p.name })
            }
        }
    }

    private companion object {
        const val IMPORT = 30
        const val EXPORT = 31
    }

    fun edit(profile: VpnProfile, fromHome: Boolean = false) {
        this.fromHome = fromHome
        draft = profile
        editPage()
    }

    private fun editPage() {
        lateinit var name: EditText
        lateinit var visible: CheckBox
        fun read() { draft = draft.copy(name = name.text.toString().trim(), visible = visible.isChecked) }
        fun done() { if (fromHome) activity.showHome() else manage() }
        val stack = page("Edit button", ::done) {
            checked {
                read()
                draft.arguments()
                val items = store.read().toMutableList()
                require(items.none { it.id != draft.id && it.name.equals(draft.name, true) }) { "Choose a unique name" }
                val index = items.indexOfFirst { it.id == draft.id }
                if (index < 0) items.add(draft) else items[index] = draft
                activity.saveProfiles(items)
                done()
            }
        }
        name = stack.input("Button name", draft.name)
        visible = stack.option("Show on main screen", draft.visible)
        stack.label("Configuration")
        val card = stack.card()
        val raw = draft.raw.isNotBlank()
        card.entry(R.drawable.ic_rules, "Traffic rules", if (raw) "Raw mode enabled" else "${draft.rules.size} rules") {
            read()
            if (raw) advanced() else rules()
        }
        card.entry(R.drawable.ic_globe, "DNS", draft.dns) {
            read()
            choose("Encrypted DNS", VpnProfile.providers, draft.dns) { draft = draft.copy(dns = it); editPage() }
        }
        card.entry(R.drawable.ic_shield, "VPN settings", draft.scope) {
            read()
            choose("Route traffic from", VpnProfile.scopes, draft.scope) { draft = draft.copy(scope = it); editPage() }
        }
        card.entry(R.drawable.ic_terminal, "Advanced", if (raw) "Command line" else "Visual editor") {
            read()
            advanced()
        }
        stack.gap(12)
        val test = button(activity.getString(R.string.test_connection), symbol = R.drawable.ic_power) {}
        test.press {
            read()
            val profile = draft
            test.isEnabled = false
            test.setText(R.string.testing_connection)
            activity.scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { testProfile(activity, profile) }.getOrElse { "Failed — ${it.message}" }
                }
                test.setText(R.string.test_connection)
                test.isEnabled = true
                if (test.isAttachedToWindow) AlertDialog.Builder(activity).setTitle("Connection test")
                    .setMessage(result).setPositiveButton("OK", null).show()
            }
        }
        stack.addView(test, full, wrap)
        store.defaults.firstOrNull { it.id == draft.id }?.let { base ->
            stack.addView(button("Restore default", symbol = R.drawable.ic_restore) {
                confirm("Reset this draft to ${base.name}?") { draft = base; editPage() }
            }, full, wrap)
        }
        stack.note("Save to apply changes. Back discards the draft.")
    }

    private fun rules() {
        val stack = page("Traffic rules", ::editPage)
        stack.addView(text("The first matching rule wins. Drag specific rules above general ones.", 14, sub))
        stack.gap(14)
        val list = draft.rules.toMutableList()
        fun refresh() { draft = draft.copy(rules = list); rules() }
        val card = stack.card()
        list.forEachIndexed { index, rule ->
            fun move(to: Int) { list.add(to, list.removeAt(index)); refresh() }
            val options = mapOf<String, () -> Unit>(
                "Edit" to { rulePage(index, rule) },
                "Duplicate" to { rulePage(list.size, rule.copy(name = rule.name + " copy")) },
                "Delete" to { confirm("Delete ${rule.name}?") { list.removeAt(index); refresh() } }
            )
            card.sortable(index, icon(R.drawable.ic_rules, blue), rule.name,
                "${rule.protocol} · ${rule.strategy}" + if (rule.strategy == "Fake") " · TTL ${rule.ttl}" else "",
                { rulePage(index, rule) }, { menu(rule.name, index, list.size, ::move, options) }, ::move)
        }
        stack.gap(16)
        stack.addView(button("Add rule", true, R.drawable.ic_plus) { rulePage(list.size, TrafficRule("")) }, full, wrap)
    }

    private fun rulePage(index: Int, r: TrafficRule) {
        val adding = index == draft.rules.size
        lateinit var read: () -> TrafficRule
        val stack = page(if (adding) "Add rule" else "Edit rule", ::rules) {
            checked {
                val result = read()
                result.arguments()
                val items = draft.rules.toMutableList()
                if (adding) items.add(result) else items[index] = result
                draft = draft.copy(rules = items)
                rules()
            }
        }
        val name = stack.input("Rule name", r.name)
        stack.gap(12)
        stack.card().entry(R.drawable.ic_globe, "Protocol", r.protocol) {
            choose("Protocol", TrafficRule.protocols, r.protocol) { rulePage(index, read().copy(protocol = it)) }
        }
        val domains = stack.input("Domains · one per line", r.domains, 3)
        domains.hint = "All domains"
        stack.gap(12)
        stack.card().entry(R.drawable.ic_sliders, "Strategy", r.strategy) {
            choose("Strategy", TrafficRule.strategies, r.strategy) { rulePage(index, read().copy(strategy = it)) }
        }
        val udp = r.strategy == "Bundled QUIC"
        val fake = r.strategy == "Fake"
        val oob = r.strategy == "OOB + TLS split"
        fun field(show: Boolean, title: String, value: String): () -> String {
            val view = if (show) stack.input(title, value) else null
            return { view?.text?.toString()?.trim() ?: value }
        }
        val port = field(udp, "Port", r.port)
        val count = field(udp, "Packet count", r.count)
        val pad = field(udp, "Padding", r.pad)
        val position = field(!udp && r.strategy != "Direct", "Position", r.position)
        val ttl = field(udp || fake || oob, "TTL", r.ttl)
        val sni = field(fake, "Fake SNI", r.sni)
        val split = field(oob, "TLS record split", r.split)
        read = {
            r.copy(name = name.text.toString().trim(), domains = domains.text.toString().trim(),
                port = port(), count = count(), pad = pad(), position = position(), ttl = ttl(),
                sni = sni(), split = split())
        }
        stack.note(if (fake) "TTL limits how far the decoy packet travels. The best value can vary by network."
            else "A blank domain list matches every host for the selected protocol.")
    }

    private fun advanced() {
        lateinit var raw: CheckBox
        lateinit var args: EditText
        val stack = page("Advanced", ::editPage) {
            checked {
                val value = args.text.toString().trim()
                require(!raw.isChecked || value.isNotEmpty()) { "Enter arguments" }
                val result = draft.copy(raw = if (raw.isChecked) value else "")
                if (raw.isChecked) result.arguments()
                draft = result
                editPage()
            }
        }
        raw = stack.option("Use command line", draft.raw.isNotBlank())
        args = stack.input("ByeDPI arguments", draft.commandText(), 8)
        args.typeface = android.graphics.Typeface.MONOSPACE
        args.textSize = 13f
        args.isEnabled = raw.isChecked
        raw.setOnCheckedChangeListener { _, on ->
            args.isEnabled = on
            if (!on) args.setText(draft.copy(raw = "").commandText())
        }
        stack.addView(button("Copy arguments") {
            activity.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("ByeDPI", args.text.toString()))
        }, full, wrap)
        stack.note("Command line overrides visual rules. Only supported profile options are accepted. Turning it off restores the last visual rules and discards raw changes.")
    }
}
