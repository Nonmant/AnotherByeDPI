package com.asterlike.zapret2ui.engine

import java.io.File
import java.security.MessageDigest

/** The single, previously verified YouTube recipe. UDP 443 only; TCP uses OOB/TLS split. */
object QuicProfileFiles {
    fun command(port: Int, directory: File, readAsset: (String) -> ByteArray): List<String> {
        check(directory.isDirectory || directory.mkdirs()) { "Unable to prepare YouTube profile files" }
        fun fixture(name: String, expected: String): String {
            val bytes = readAsset("youtube-quic/$name")
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
            check(bytes.size in 1200..1300 && digest == expected) { "Invalid bundled QUIC fixture" }
            return File(directory, name).apply { writeBytes(bytes) }.absolutePath
        }
        val google2 = fixture("google2.bin", "0a396c1cc4114927e543a708cb674cffcf8d88147df5f4871fd7d83d4a3fc1cd")
        val google3 = fixture("google3.bin", "790ebc8b60f2cf0c84ba6ed3c8ab2573353e4771fb44cb43185b7ef9ba372ce8")
        return listOf("--ip", "127.0.0.1", "--port", port.toString(), "--max-conn", "128",
            "--wait-send", "--debug", "1", "--timeout", "5",
            "--proto", "udp", "--pf", "443", "--udp-fake", "4", "--ttl", "64",
            "--fake-data", google2, "--udp-fake-tail", google3, "--udp-pad", "32",
            "--auto", "none", "--proto", "tls,http", "--oob", "1", "--tlsrec", "-5+se", "--ttl", "64")
    }
}
