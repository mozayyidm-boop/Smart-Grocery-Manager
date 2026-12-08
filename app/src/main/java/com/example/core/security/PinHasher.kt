package com.example.core.security

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * أداة اشتقاق وتجزئة رموز الدخول (PIN) بآلية PBKDF2-HMAC-SHA256 المقاومة للتخمين (RFC 2898)
 * متوافقة بالكامل مع minSdk=24 (Android 7.0+) دون الاعتماد على خوارزميات API 26+ فقط،
 * مع دعم التوافق الخلفي للتحقق من بصمات Salted SHA-256 القديمة في النسخ الاحتياطية السابقة،
 * وحساب بصمة التحقق SHA-256 لملفات النسخ الاحتياطي.
 */
object PinHasher {
    private val secureRandom = SecureRandom()

    internal const val PBKDF2_SCHEME_PREFIX = "pbkdf2_sha256"
    internal const val DEFAULT_PBKDF2_ITERATIONS = 100_000
    internal const val MIN_PBKDF2_ITERATIONS = 10_000
    internal const val MAX_PBKDF2_ITERATIONS = 1_000_000
    private const val DERIVED_KEY_LENGTH_BYTES = 32
    private const val EXPECTED_HEX_LENGTH = DERIVED_KEY_LENGTH_BYTES * 2

    fun generateSaltHex(lengthBytes: Int = 16): String {
        val bytes = ByteArray(lengthBytes)
        secureRandom.nextBytes(bytes)
        return bytes.toHexString()
    }

    /**
     * يشتق بصمة PIN باستخدام PBKDF2-HMAC-SHA256 مع عدد دورات مقاوم للتخمين:
     * الصيغة: `pbkdf2_sha256$<iterations>$<hex64>`
     */
    fun hashPin(pin: String, saltHex: String): String =
        hashPinPbkdf2(pin = pin, saltHex = saltHex, iterations = DEFAULT_PBKDF2_ITERATIONS)

    internal fun hashPinPbkdf2(
        pin: String,
        saltHex: String,
        iterations: Int = DEFAULT_PBKDF2_ITERATIONS
    ): String {
        require(iterations in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
            "PBKDF2 iteration count must be within $MIN_PBKDF2_ITERATIONS..$MAX_PBKDF2_ITERATIONS"
        }
        val derived = derivePbkdf2HmacSha256(
            password = pin.toByteArray(Charsets.UTF_8),
            salt = saltHex.toByteArray(Charsets.UTF_8),
            iterations = iterations,
            keyLengthBytes = DERIVED_KEY_LENGTH_BYTES
        )
        return "$PBKDF2_SCHEME_PREFIX$$iterations$${derived.toHexString()}"
    }

    fun isStrongPbkdf2Hash(hash: String): Boolean {
        val parts = hash.split('$')
        if (parts.size != 3 || parts[0] != PBKDF2_SCHEME_PREFIX) return false
        val iterations = parts[1].toIntOrNull() ?: return false
        return iterations in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS && isValidHex64(parts[2])
    }

    /**
     * يُرجع `true` فقط إذا كانت البصمة المخزنة صالحة ولكنها بصمة SHA-256 قديمة
     * أو بصمة PBKDF2 بعدد دورات أقل من [DEFAULT_PBKDF2_ITERATIONS] وتحتاج ترقية بعد نجاح التحقق.
     */
    fun needsPbkdf2Upgrade(storedHash: String): Boolean {
        if (storedHash.isBlank()) return false
        if (storedHash.startsWith("$PBKDF2_SCHEME_PREFIX$")) {
            val parts = storedHash.split('$')
            if (parts.size != 3 || !isValidHex64(parts[2])) return false
            val iterations = parts[1].toIntOrNull() ?: return false
            return iterations in MIN_PBKDF2_ITERATIONS until DEFAULT_PBKDF2_ITERATIONS
        }
        return isValidHex64(storedHash)
    }

    fun verifyPin(rawPin: String, saltHex: String, expectedHashHex: String): Boolean {
        if (rawPin.isBlank() || saltHex.isBlank() || expectedHashHex.isBlank()) return false
        return if (expectedHashHex.startsWith("$PBKDF2_SCHEME_PREFIX$")) {
            val parts = expectedHashHex.split('$')
            if (parts.size != 3) return false
            val iterations = parts[1].toIntOrNull() ?: return false
            if (iterations !in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) return false
            val expectedHex = parts[2].lowercase()
            if (!isValidHex64(expectedHex)) return false
            val derived = derivePbkdf2HmacSha256(
                password = rawPin.toByteArray(Charsets.UTF_8),
                salt = saltHex.toByteArray(Charsets.UTF_8),
                iterations = iterations,
                keyLengthBytes = DERIVED_KEY_LENGTH_BYTES
            )
            val computed = derived.toHexString().toByteArray(Charsets.UTF_8)
            val expected = expectedHex.toByteArray(Charsets.UTF_8)
            MessageDigest.isEqual(computed, expected)
        } else {
            // توافق خلفي للنسخ الاحتياطية والسجلات القديمة فقط (Salted SHA-256 بصيغة 64 محرف Hex صالحة)
            val normalizedExpected = expectedHashHex.lowercase()
            if (!isValidHex64(normalizedExpected)) return false
            val computed = legacySha256PinHash(rawPin, saltHex).toByteArray(Charsets.UTF_8)
            val expected = normalizedExpected.toByteArray(Charsets.UTF_8)
            MessageDigest.isEqual(computed, expected)
        }
    }

    internal fun legacySha256PinHash(pin: String, saltHex: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val saltedInput = "$saltHex:$pin".toByteArray(Charsets.UTF_8)
        return digest.digest(saltedInput).toHexString()
    }

    private fun isValidHex64(value: String): Boolean {
        if (value.length != EXPECTED_HEX_LENGTH) return false
        for (i in value.indices) {
            val c = value[i]
            val isHex = (c in '0'..'9') || (c in 'a'..'f') || (c in 'A'..'F')
            if (!isHex) return false
        }
        return true
    }

    fun sha256Hex(content: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(content.toByteArray(Charsets.UTF_8)).toHexString()
    }

    /**
     * تنفيذ قياسي لـ PBKDF2-HMAC-SHA256 (RFC 2898) عبر `Mac.getInstance("HmacSHA256")`
     * المضمون توفره على جميع إصدارات Android منذ API 1 وحتى API 36 (بما فيها API 24-25).
     */
    private fun derivePbkdf2HmacSha256(
        password: ByteArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password, "HmacSHA256"))
        val hashLen = mac.macLength
        val blockCount = (keyLengthBytes + hashLen - 1) / hashLen
        val output = ByteArray(blockCount * hashLen)
        val saltWithBlockIndex = ByteArray(salt.size + 4)
        System.arraycopy(salt, 0, saltWithBlockIndex, 0, salt.size)

        for (block in 1..blockCount) {
            saltWithBlockIndex[salt.size] = (block ushr 24).toByte()
            saltWithBlockIndex[salt.size + 1] = (block ushr 16).toByte()
            saltWithBlockIndex[salt.size + 2] = (block ushr 8).toByte()
            saltWithBlockIndex[salt.size + 3] = block.toByte()

            var u = mac.doFinal(saltWithBlockIndex)
            val t = u.copyOf()
            for (i in 1 until iterations) {
                u = mac.doFinal(u)
                for (j in t.indices) {
                    t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                }
            }
            System.arraycopy(t, 0, output, (block - 1) * hashLen, hashLen)
        }
        return if (output.size == keyLengthBytes) output else output.copyOf(keyLengthBytes)
    }

    private fun ByteArray.toHexString(): String =
        joinToString(separator = "") { byte -> "%02x".format(byte) }
}
