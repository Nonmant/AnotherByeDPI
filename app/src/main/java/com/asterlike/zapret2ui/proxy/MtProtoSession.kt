package com.asterlike.zapret2ui.proxy

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/** Obfuscated MTProto bridge, adapted from MIT Flowseal/tg-ws-proxy (see licenses). */
class MtProtoSession(header: ByteArray, secretHex: String, relayNonce: ByteArray = randomNonce()) {
    companion object {
        private val random = SecureRandom()
        private val reserved = setOf("HEAD", "POST", "GET ", "OPTI")
        fun randomNonce(): ByteArray {
            while (true) {
                val bytes = ByteArray(64).also(random::nextBytes)
                if ((bytes[0].toInt() and 255) == 239) continue
                if (bytes.copyOfRange(0, 4).toString(Charsets.ISO_8859_1) in reserved) continue
                if (bytes.copyOfRange(0, 4).all { (it.toInt() and 255) == 221 } ||
                    bytes.copyOfRange(0, 4).all { (it.toInt() and 255) == 238 }) continue
                if (bytes[0] == 0x16.toByte() && bytes[1] == 3.toByte() && bytes[2] == 1.toByte() && bytes[3] == 2.toByte()) continue
                if (bytes.copyOfRange(4, 8).all { it == 0.toByte() }) continue
                return bytes
            }
        }
        private fun cipher(key: ByteArray, iv: ByteArray) = Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }
        private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        fun validSecret(secret: String) = secret.matches(Regex("[0-9a-fA-F]{32}"))
    }
    val dc: Int
    val media: Boolean
    val protocol: Int
    val upstreamInit: ByteArray
    private val clientDecrypt: Cipher
    private val clientEncrypt: Cipher
    private val upstreamEncrypt: Cipher
    private val upstreamDecrypt: Cipher
    init {
        require(header.size == 64 && relayNonce.size == 64) { "MTProto init must contain 64 bytes" }
        require(validSecret(secretHex)) { "Invalid MTProto secret" }
        val secret = secretHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val prekeyIv = header.copyOfRange(8, 56)
        clientDecrypt = cipher(sha256(prekeyIv.copyOfRange(0, 32) + secret), prekeyIv.copyOfRange(32, 48))
        val fields = ByteBuffer.wrap(clientDecrypt.update(header)).order(ByteOrder.LITTLE_ENDIAN)
        protocol = fields.getInt(56)
        require(protocol in setOf(0xdddddddd.toInt(), 0xeeeeeeee.toInt(), 0xefefefef.toInt())) { "Invalid MTProto handshake" }
        val signedDc = fields.getShort(60).toInt()
        dc = abs(signedDc); media = signedDc < 0
        require(dc in 1..5 || dc == 203) { "Unsupported Telegram DC" }
        val reverse = prekeyIv.reversedArray()
        clientEncrypt = cipher(sha256(reverse.copyOfRange(0, 32) + secret), reverse.copyOfRange(32, 48))
        val relayKeyIv = relayNonce.copyOfRange(8, 56)
        val relayPlain = relayNonce.copyOf()
        ByteBuffer.wrap(relayPlain).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(56, protocol); putShort(60, signedDc.toShort())
        }
        val encrypted = cipher(relayKeyIv.copyOfRange(0, 32), relayKeyIv.copyOfRange(32, 48)).update(relayPlain)
        upstreamInit = relayNonce.copyOf().apply { encrypted.copyInto(this, 56, 56, 64) }
        upstreamEncrypt = cipher(relayKeyIv.copyOfRange(0, 32), relayKeyIv.copyOfRange(32, 48)).apply { update(ByteArray(64)) }
        val relayReverse = relayKeyIv.reversedArray()
        upstreamDecrypt = cipher(relayReverse.copyOfRange(0, 32), relayReverse.copyOfRange(32, 48))
    }
    data class Outgoing(val plain: ByteArray, val encrypted: ByteArray)
    fun encodeOutgoing(bytes: ByteArray): Outgoing {
        if (bytes.isEmpty()) return Outgoing(ByteArray(0), ByteArray(0))
        val plain = clientDecrypt.update(bytes)
        return Outgoing(plain, upstreamEncrypt.update(plain))
    }
    fun toUpstream(bytes: ByteArray): ByteArray = encodeOutgoing(bytes).encrypted
    fun toClient(bytes: ByteArray, obfuscated: Boolean = true): ByteArray =
        if (bytes.isEmpty()) ByteArray(0) else clientEncrypt.update(if (obfuscated) upstreamDecrypt.update(bytes) else bytes)
}
