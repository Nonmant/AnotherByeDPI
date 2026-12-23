package com.asterlike.zapret2ui.engine

data class TrafficRule(
    val name: String,
    val protocol: String = "TLS",
    val strategy: String = "Fake",
    val domains: String = "",
    val position: String = "-1",
    val ttl: String = "5",
    val sni: String = "",
    val split: String = "-5+se",
    val port: String = "443",
    val count: String = "4",
    val pad: String = "32"
) {
    fun arguments(): List<String> = buildList {
        require(name.isNotBlank()) { "Enter a rule name" }
        require(protocol in protocols && strategy in strategies) { "Unknown protocol or strategy" }
        require(strategy == "Direct" || (protocol == "UDP") == (strategy == "Bundled QUIC")) {
            "Use UDP with Bundled QUIC and a web protocol for TCP strategies"
        }
        addAll(listOf("--proto", protocol.lowercase().replace(" + ", ",")))
        if (domains.isNotBlank()) {
            require(protocol != "UDP") { "Domain matching requires a web protocol" }
            addAll(listOf("--hosts", ":" + domains.trim().lowercase().replace(Regex("\\s+"), " ")))
        }
        when (strategy) {
            "Bundled QUIC" -> addAll(listOf("--pf", port, "--udp-fake", count, "--ttl", ttl,
                "--fake-data", "google2.bin", "--udp-fake-tail", "google3.bin", "--udp-pad", pad))
            "Fake" -> {
                addAll(listOf("--fake", position, "--ttl", ttl))
                if (sni.isNotBlank()) addAll(listOf("--fake-sni", sni))
            }
            "OOB + TLS split" -> addAll(listOf("--oob", position, "--tlsrec", split, "--ttl", ttl))
            "Split" -> addAll(listOf("--split", position))
        }
    }.also { validateArguments(it) }

    companion object {
        val protocols = listOf("TLS", "TLS + HTTP", "HTTP", "UDP")
        val strategies = listOf("Fake", "OOB + TLS split", "Split", "Bundled QUIC", "Direct")
    }
}

data class VpnProfile(
    val id: String,
    val name: String,
    val rules: List<TrafficRule>,
    val visible: Boolean = true,
    val dns: String = "Cloudflare + Google",
    val scope: String = "All other apps",
    val raw: String = ""
) {
    fun visualArguments() = rules.flatMapIndexed { index, rule ->
        (if (index == 0) emptyList() else listOf("--auto", "none")) + rule.arguments()
    }

    fun commandText() = raw.ifBlank {
        visualArguments().joinToString(" ") { if (' ' in it) "\"$it\"" else it }
            .replace(" --auto none ", "\n--auto none\n")
    }

    fun arguments(): List<String> {
        require(name.isNotBlank() && name.length <= 60) { "Enter a button name (up to 60 characters)" }
        require(dns in providers && scope in scopes) { "Unknown DNS or VPN setting" }
        val args = if (raw.isBlank()) visualArguments() else {
            val tokens = Regex("\"[^\"]*\"|[^\\s\"]+").findAll(raw).map { it.value }.toList()
            require(tokens.sumOf { it.count { c -> c == '"' } } == raw.count { it == '"' }) { "Unclosed quote" }
            tokens.map { it.removeSurrounding("\"") }
        }
        validateArguments(args)
        return args
    }

    companion object {
        val providers = listOf("Cloudflare + Google", "Cloudflare", "Google")
        val scopes = listOf("All other apps", "YouTube only", "SoundCloud only")
    }
}

// Only profile options can reach the native process. The app owns the listener,
// log files and fixture paths, including when a profile came from a JSON file.
private val domain = Regex("[a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)*")
private val offset = Regex("-?[0-9]{1,5}(?:\\+[shn][emrs]?)?")
private fun validateArguments(args: List<String>) {
    require(args.isNotEmpty()) { "Add a traffic rule or enter arguments" }
    require(args.size <= 1024 && args.sumOf { it.length } <= 32768) { "Profile too large" }
    var i = 0
    while (i < args.size) {
        val flag = args[i++]
        if (flag == "--md5sig" || flag == "--fake-ip-eol") continue
        require(i < args.size) { "Missing value for $flag" }
        val value = args[i++]
        val number = value.toIntOrNull() ?: -1
        val valid = when (flag) {
            "--proto" -> value in listOf("tls", "http", "tls,http", "udp")
            "--auto" -> value == "none" && i > 2 && i < args.size
            "--hosts" -> value.startsWith(':') && value.drop(1).split(' ').all { domain.matches(it) && it.length <= 253 }
            "--fake-sni" -> value.length <= 253 && domain.matches(value)
            "--pf" -> number in 1..65535
            "--udp-pad" -> number in 0..128
            "--udp-fake" -> number in 0..32
            "--ttl", "--tlsminor" -> number in 1..255
            "--oob", "--tlsrec", "--split", "--fake", "--disorder", "--disoob" -> offset.matches(value)
            "--fake-data", "--udp-fake-tail" -> value == "google2.bin" || value == "google3.bin"
            else -> error("Unsupported profile option $flag")
        }
        require(valid) { "Invalid value for $flag" }
    }
}
