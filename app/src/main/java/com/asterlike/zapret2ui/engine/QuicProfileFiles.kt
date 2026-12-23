package com.asterlike.zapret2ui.engine

import java.io.File
import java.security.MessageDigest

/** Resolve the bundled fixture names only after checking the profile arguments. */
object QuicProfileFiles {
    fun command(port: Int, directory: File, profile: VpnProfile, readAsset: (String) -> ByteArray): List<String> {
        check(directory.isDirectory || directory.mkdirs()) { "Unable to prepare YouTube profile files" }
        fun fixture(name: String, expected: String): String {
            val bytes = readAsset("youtube-quic/$name")
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
            check(bytes.size in 1200..1300 && digest == expected) { "Invalid bundled QUIC fixture" }
            return File(directory, name).apply { writeBytes(bytes) }.absolutePath
        }
        val google2 = fixture("google2.bin", "0a396c1cc4114927e543a708cb674cffcf8d88147df5f4871fd7d83d4a3fc1cd")
        val google3 = fixture("google3.bin", "790ebc8b60f2cf0c84ba6ed3c8ab2573353e4771fb44cb43185b7ef9ba372ce8")
        val tokens = profile.arguments()
        val args = tokens.mapIndexed { index, token ->
            if (tokens.getOrNull(index - 1) !in listOf("--fake-data", "--udp-fake-tail")) token else {
                if (token == "google2.bin") google2 else google3
            }
        }
        return listOf("--ip", "127.0.0.1", "--port", port.toString(), "--max-conn", "128",
            "--wait-send", "--debug", "1", "--timeout", "5") + args
    }
}
