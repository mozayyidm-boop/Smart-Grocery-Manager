package com.example

import com.example.data.local.security.AndroidKeyStoreCryptoProvider
import com.example.data.local.security.OwnerRecoveryVerifierStore
import com.example.data.local.security.VerifierCryptoException
import com.example.data.local.security.VerifierCryptoProvider
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * مزوّد تشفير اختباري لبيئة Robolectric فقط (`src/test` — لا يُبنى داخل APK إطلاقاً):
 * يحاكي AES-256-GCM + AAD متعدد المفاتيح (Per-Generation Key Ratchet) بصدق،
 * ويدعم محاكاة فقدان المفتاح أو إبطاله أو فشل الإنشاء أو فشل الحذف أو العبث بالملف.
 */
internal class TestAesGcmVerifierCryptoProvider(
    initialKey: SecretKey = generateAes256Key(),
    var failWithKeyLost: Boolean = false,
    var failWithKeyInvalidated: Boolean = false,
    var failOnSeal: Boolean = false,
    var failOnKeyCreate: Boolean = false,
    var failOnDeleteKey: Boolean = false,
    private val hardwareBacked: Boolean = false
) : VerifierCryptoProvider {

    private val keysByAlias = ConcurrentHashMap<String, SecretKey>().apply {
        put(AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS, initialKey)
    }
    private val random = SecureRandom()

    /**
     * يحاكي فقدان جميع مفاتيح فك التشفير السابقة (تدوير المفتاح دون الاحتفاظ بالقديم).
     */
    fun rotateAndLoseOldKey() {
        val currentAliases = keysByAlias.keys.toList()
        currentAliases.forEach { alias ->
            keysByAlias[alias] = generateAes256Key()
        }
    }

    /**
     * يحاكي مسح AndroidKeyStore بالكامل (فقدان المفاتيح مع بقاء ملفات القرص).
     */
    fun wipeAllKeys() {
        keysByAlias.clear()
    }

    override fun createKeyAlias(keyAlias: String) {
        if (failOnKeyCreate || failOnSeal) throw VerifierCryptoException("Simulated Keystore key creation failure")
        if (failWithKeyLost) throw VerifierCryptoException("Simulated AndroidKeyStore key missing")
        if (failWithKeyInvalidated) throw VerifierCryptoException("Simulated AndroidKeyStore KeyPermanentlyInvalidated")
        if (keysByAlias.containsKey(keyAlias)) {
            throw VerifierCryptoException("Duplicate test key alias: $keyAlias")
        }
        keysByAlias[keyAlias] = generateAes256Key()
    }

    override fun sealForKey(
        keyAlias: String,
        plaintext: ByteArray,
        associatedData: ByteArray,
        createIfMissing: Boolean
    ): ByteArray {
        if (failOnSeal) throw VerifierCryptoException("Simulated Keystore seal failure")
        if (failWithKeyLost) throw VerifierCryptoException("Simulated AndroidKeyStore key missing")
        if (failWithKeyInvalidated) throw VerifierCryptoException("Simulated AndroidKeyStore KeyPermanentlyInvalidated")
        val key = keysByAlias[keyAlias]
            ?: if (createIfMissing) generateAes256Key().also { keysByAlias[keyAlias] = it }
            else throw VerifierCryptoException("Test key alias missing for seal: $keyAlias")
        try {
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(associatedData)
            val ct = cipher.doFinal(plaintext)
            val envVer: Byte = if (keyAlias == AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS) 2 else 3
            return ByteBuffer.allocate(1 + 4 + iv.size + ct.size)
                .put(envVer)
                .putInt(iv.size)
                .put(iv)
                .put(ct)
                .array()
        } catch (e: Exception) {
            throw VerifierCryptoException("Test AES-GCM seal failed", e)
        }
    }

    override fun unsealForKey(
        keyAlias: String,
        sealedBytes: ByteArray,
        associatedData: ByteArray
    ): ByteArray {
        if (failWithKeyLost) throw VerifierCryptoException("Simulated AndroidKeyStore key missing")
        if (failWithKeyInvalidated) throw VerifierCryptoException("Simulated AndroidKeyStore KeyPermanentlyInvalidated")
        val key = keysByAlias[keyAlias]
            ?: throw VerifierCryptoException("Test key alias missing for unseal: $keyAlias")
        try {
            if (sealedBytes.size < 1 + 4 + 12 + 16) {
                throw VerifierCryptoException("Truncated test envelope")
            }
            val buf = ByteBuffer.wrap(sealedBytes)
            val ver = buf.get()
            val expectedVer: Byte = if (keyAlias == AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS) 2 else 3
            if (ver != expectedVer) throw VerifierCryptoException("Invalid test envelope version: $ver")
            val ivLen = buf.int
            if (ivLen !in 12..32 || buf.remaining() <= ivLen + 16) {
                throw VerifierCryptoException("Invalid test IV length")
            }
            val iv = ByteArray(ivLen)
            buf.get(iv)
            val ct = ByteArray(buf.remaining())
            buf.get(ct)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(associatedData)
            return cipher.doFinal(ct)
        } catch (e: VerifierCryptoException) {
            throw e
        } catch (e: Exception) {
            throw VerifierCryptoException("Test AES-GCM unseal/tag verification failed", e)
        }
    }

    override fun listActiveKeyAliases(prefix: String): Set<String> {
        if (failWithKeyLost) throw VerifierCryptoException("Simulated AndroidKeyStore key missing")
        if (failWithKeyInvalidated) throw VerifierCryptoException("Simulated AndroidKeyStore KeyPermanentlyInvalidated")
        return keysByAlias.keys.filter { it.startsWith(prefix) }.toSet()
    }

    override fun containsKeyAlias(keyAlias: String): Boolean = keysByAlias.containsKey(keyAlias)

    override fun deleteKeyAlias(keyAlias: String): Boolean {
        if (failOnDeleteKey) return false
        keysByAlias.remove(keyAlias)
        return !keysByAlias.containsKey(keyAlias)
    }

    override fun isHardwareBacked(keyAlias: String?): Boolean = hardwareBacked

    companion object {
        fun generateAes256Key(): SecretKey {
            val gen = KeyGenerator.getInstance("AES")
            gen.init(256)
            return gen.generateKey()
        }
    }
}

/**
 * تطبيق Robolectric الاختباري (يُفعَّل تلقائياً في اختبارات Robolectric بفضل اصطلاح التسمية `Test<AppName>`).
 * يعزل AndroidKeyStore غير المتوفر في JVM الاختبار عبر [TestAesGcmVerifierCryptoProvider]
 * دون إضافة أي fallback غير مشفّر في كود الإنتاج (`src/main`).
 */
class TestSmartGroceryApplication : SmartGroceryApplication() {
    override fun onCreate() {
        OwnerRecoveryVerifierStore.setCryptoProviderForTests(TestAesGcmVerifierCryptoProvider())
        super.onCreate()
    }
}
