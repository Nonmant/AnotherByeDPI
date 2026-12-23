package com.asterlike.zapret2ui.data

import android.content.Context
import com.asterlike.zapret2ui.engine.TrafficRule
import com.asterlike.zapret2ui.engine.VpnProfile
import org.json.JSONArray
import org.json.JSONObject

class ProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences("vpn_profiles", Context.MODE_PRIVATE)

    private val assets = context.assets
    private val icons = mutableMapOf<String, String>()
    // Only packaged profiles can supply a replacement DNS lookup name.
    private val addressSources = mutableMapOf<String, Map<String, String>>()
    fun addressSources(id: String) = addressSources[id].orEmpty()

    val defaults = assets.list("profiles").orEmpty().sorted().map { folder ->
        val path = "profiles/$folder"
        val json = assets.open("$path/profile.json").bufferedReader().use { JSONObject(it.readText()) }
        val profile = decode(json, folder)
        require(profile.id.isNotBlank()) { "Missing profile ID in $folder" }
        profile.arguments()
        json.optJSONObject("addressSources")?.let { names ->
            addressSources[profile.id] = names.keys().asSequence().associateWith { names.getString(it) }
        }
        val files = assets.list(path).orEmpty()
        listOf("icon.webp", "icon.png").firstOrNull { it in files }?.let {
            icons[profile.id] = "$path/$it"
        }
        profile
    }.also { profiles ->
        require(profiles.distinctBy { it.id }.size == profiles.size) { "Duplicate profile ID" }
    }

    fun iconPath(id: String) = icons[id]

    fun read(): List<VpnProfile> {
        val array = JSONArray(prefs.getString("buttons", null) ?: return defaults)
        val saved = List(array.length()) { index ->
            val item = array.getJSONObject(index)
            if (item.has("name")) decode(item) else defaults.firstOrNull { it.id == item.getString("id") }
        }.filterNotNull()
        return saved + defaults.filter { p -> saved.none { it.id == p.id } }
    }

    fun save(items: List<VpnProfile>) {
        prefs.edit().putString("buttons", JSONArray(items.map { if (it in defaults) JSONObject().put("id", it.id) else encode(it) }).toString()).apply()
    }

    fun encode(p: VpnProfile): JSONObject = JSONObject()
        .put("id", p.id).put("name", p.name).put("visible", p.visible)
        .put("dns", p.dns).put("scope", p.scope).put("raw", p.raw)
        .put("rules", JSONArray(p.rules.map { r ->
            JSONObject().put("name", r.name).put("protocol", r.protocol).put("strategy", r.strategy)
                .put("domains", r.domains).put("position", r.position).put("ttl", r.ttl)
                .put("sni", r.sni).put("split", r.split).put("port", r.port)
                .put("count", r.count).put("pad", r.pad)
        }))

    fun decode(obj: JSONObject, fallbackId: String = ""): VpnProfile {
        val rules = obj.optJSONArray("rules") ?: JSONArray()
        return VpnProfile(obj.optString("id", fallbackId), obj.getString("name"), List(rules.length()) { index ->
            val r = rules.getJSONObject(index)
            TrafficRule(r.getString("name"), r.getString("protocol"), r.getString("strategy"),
                r.optString("domains"), r.optString("position", "-1"), r.optString("ttl", "5"),
                r.optString("sni"), r.optString("split", "-5+se"), r.optString("port", "443"),
                r.optString("count", "4"), r.optString("pad", "32"))
        }, obj.optBoolean("visible", true), obj.optString("dns", VpnProfile.providers.first()),
            obj.optString("scope", VpnProfile.scopes.first()), obj.optString("raw"))
    }
}
