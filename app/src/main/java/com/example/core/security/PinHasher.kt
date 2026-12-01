package com.example.core.security

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * أداة تشفير وتجزئة رموز الدخول (PIN) بملح عشوائي (Salted SHA-256)
 * وحساب بصمة التحقق لملفات النسخ الاحتياطي.
 */
object PinHasher {
    private val secureRandom = SecureRandom()

    fun generateSaltHex(lengthBytes: Int = 16): String {
        val bytes = ByteArray(lengthBytes)
        secureRandom.nextBytes(bytes)
        return bytes.toHexString()
    }

    fun hashPin(pin: String, saltHex: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val saltedInput = "$saltHex:$pin".toByteArray(Charsets.UTF_8)
        return digest.digest(saltedInput).toHexString()
    }

    fun verifyPin(rawPin: String, saltHex: String, expectedHashHex: String): Boolean {
        val computed = hashPin(rawPin, saltHex).toByteArray(Charsets.UTF_8)
        val expected = expectedHashHex.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(computed, expected)
    }

    fun sha256Hex(content: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(content.toByteArray(Charsets.UTF_8)).toHexString()
    }

    private fun ByteArray.toHexString(): String =
        joinToString(separator = "") { byte -> "%02x".format(byte) }
}
