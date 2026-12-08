package com.example.data.local.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import com.example.core.money.Money
import com.example.core.security.PinHasher
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * استثناء داخلي لفشل التشفير أو سلامة مخزن التحقق الخارجي (Keystore مفقود/مُبطَل أو عبث بالملف أو حالة التزام غير مثبتة).
 * لا يتضمن أي بيانات حساسة أو قيم PIN في نص الخطأ.
 */
class VerifierCryptoException(message: String, cause: Throwable? = null) : SecurityException(message, cause)

/**
 * حالة صحة مخزن تفويض المالك الخارجي (Out-of-Band Verifier Health — Phase 7.1-C.8-R2).
 */
enum class OobVerifierHealth {
    HEALTHY,
    MISSING,
    COMPROMISED_NEEDS_REENROLLMENT
}

/**
 * مراحل آلة حالات Generation Key Ratchet الصريحة (Phase 7.1-C.8-R2).
 */
internal enum class RatchetPhase {
    PREPARED,
    COMMITTED,
    CLEANUP_PENDING
}

/**
 * نتيجة تحضير حقبة إعادة تأسيس جديدة (Path A — المرحلة 1 داخل معاملة Room قبل الاعتماد النهائي).
 */
internal data class PreparedReenrollmentEpoch(
    val keyEpoch: Long,
    val generation: Long,
    val keyAlias: String,
    val dataFile: File,
    val dataSha256: String,
    val previousKeyAliases: Set<String>
)

/**
 * واجهة عزل عمليات AndroidKeyStore متعددة المفاتيح (Phase 7.1-C.8-R2):
 * - يستخدم الإنتاج حصرياً [AndroidKeyStoreCryptoProvider] بدون أي fallback غير مشفّر.
 * - تحقن اختبارات Robolectric مزوّداً اختبارياً بـ AES-256-GCM فعلي يدعم تعدد المفاتيح وحذفها وحقن الأعطال.
 */
internal interface VerifierCryptoProvider {
    @Throws(VerifierCryptoException::class)
    fun createKeyAlias(keyAlias: String)

    @Throws(VerifierCryptoException::class)
    fun sealForKey(
        keyAlias: String,
        plaintext: ByteArray,
        associatedData: ByteArray,
        createIfMissing: Boolean = false
    ): ByteArray

    @Throws(VerifierCryptoException::class)
    fun unsealForKey(
        keyAlias: String,
        sealedBytes: ByteArray,
        associatedData: ByteArray
    ): ByteArray

    @Throws(VerifierCryptoException::class)
    fun listActiveKeyAliases(prefix: String): Set<String>

    fun containsKeyAlias(keyAlias: String): Boolean

    fun deleteKeyAlias(keyAlias: String): Boolean

    /**
     * يُرجع `true` فقط عند إثبات حفظ المفتاح داخل عتاد آمن (TEE / StrongBox)،
     * ولا يدّعي StrongBox أبداً على الأجهزة البرمجية.
     */
    fun isHardwareBacked(keyAlias: String? = null): Boolean

    @Throws(VerifierCryptoException::class)
    fun seal(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
        sealForKey(AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS, plaintext, associatedData, createIfMissing = true)

    @Throws(VerifierCryptoException::class)
    fun unseal(sealedBytes: ByteArray, associatedData: ByteArray): ByteArray =
        unsealForKey(AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS, sealedBytes, associatedData)
}

/**
 * المزوّد الإنتاجي الحصري: AES-256-GCM داخل AndroidKeyStore بمفاتيح جيلية متدرجة (Per-Generation Key Ratchet) + AAD ديناميكي.
 *
 * حدود الضمانات التقنية الموثّقة:
 * - على الأجهزة المزوّدة بـ TEE أو StrongBox، تُحفظ المفاتيح داخل العتاد الآمن ويُبلغ [isHardwareBacked] بصدق.
 * - لا يفترض النظام وجود عدّاد رتيب عتادي عام داخل AndroidKeyStore؛ بل يعتمد على تدوير وحذف المفتاح السابق
 *   بعد إثبات التزام الجيل الجديد (`s2_committed` + `dataSha256`)، ويفشل مغلقاً عند أي غموض.
 */
internal object AndroidKeyStoreCryptoProvider : VerifierCryptoProvider {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    internal const val LEGACY_V2_KEY_ALIAS = "smart_grocery_owner_recovery_aes_gcm_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val ENVELOPE_VERSION_V2: Byte = 2
    private const val ENVELOPE_VERSION_V3: Byte = 3

    override fun createKeyAlias(keyAlias: String) {
        try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(keyAlias)) {
                throw VerifierCryptoException("تصادم في اسم مفتاح الجيل داخل AndroidKeyStore.")
            }
            generateKeyLocked(keyAlias)
        } catch (e: VerifierCryptoException) {
            throw e
        } catch (e: Exception) {
            throw VerifierCryptoException("تعذر إنشاء مفتاح جيل جديد في AndroidKeyStore.", e)
        }
    }

    override fun sealForKey(
        keyAlias: String,
        plaintext: ByteArray,
        associatedData: ByteArray,
        createIfMissing: Boolean
    ): ByteArray {
        try {
            val key = if (createIfMissing) {
                getOrCreateSecretKey(keyAlias)
            } else {
                getExistingSecretKeyOrThrow(keyAlias)
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(associatedData)
            val iv = cipher.iv
            if (iv == null || iv.isEmpty()) {
                throw VerifierCryptoException("تعذر توليد متجه تهيئة (IV) صالح من AndroidKeyStore.")
            }
            val ciphertext = cipher.doFinal(plaintext)
            val envVer = if (keyAlias == LEGACY_V2_KEY_ALIAS) ENVELOPE_VERSION_V2 else ENVELOPE_VERSION_V3
            return ByteBuffer.allocate(1 + 4 + iv.size + ciphertext.size)
                .put(envVer)
                .putInt(iv.size)
                .put(iv)
                .put(ciphertext)
                .array()
        } catch (e: VerifierCryptoException) {
            throw e
        } catch (e: Exception) {
            throw VerifierCryptoException("فشل تشفير مخزن التحقق عبر AndroidKeyStore.", e)
        }
    }

    override fun unsealForKey(
        keyAlias: String,
        sealedBytes: ByteArray,
        associatedData: ByteArray
    ): ByteArray {
        try {
            if (sealedBytes.size < 1 + 4 + 12 + 16) {
                throw VerifierCryptoException("غلاف مخزن التحقق تالف أو ناقص الحجم.")
            }
            val buffer = ByteBuffer.wrap(sealedBytes)
            val version = buffer.get()
            val expectedVersion = if (keyAlias == LEGACY_V2_KEY_ALIAS) ENVELOPE_VERSION_V2 else ENVELOPE_VERSION_V3
            if (version != expectedVersion) {
                throw VerifierCryptoException("إصدار غلاف مخزن التحقق غير متطابق.")
            }
            val ivLen = buffer.int
            if (ivLen !in 12..32 || buffer.remaining() <= ivLen + 16) {
                throw VerifierCryptoException("طول IV غير صالح في غلاف مخزن التحقق.")
            }
            val iv = ByteArray(ivLen)
            buffer.get(iv)
            val ciphertext = ByteArray(buffer.remaining())
            buffer.get(ciphertext)

            val key = getExistingSecretKeyOrThrow(keyAlias)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(associatedData)
            return cipher.doFinal(ciphertext)
        } catch (e: VerifierCryptoException) {
            throw e
        } catch (e: Exception) {
            throw VerifierCryptoException("فشل فك التشفير أو التحقق من سلامة مخزن التحقق عبر AndroidKeyStore.", e)
        }
    }

    override fun listActiveKeyAliases(prefix: String): Set<String> {
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val result = LinkedHashSet<String>()
            val aliases = ks.aliases()
            while (aliases.hasMoreElements()) {
                val alias = aliases.nextElement()
                if (alias.startsWith(prefix)) {
                    result.add(alias)
                }
            }
            result
        } catch (e: Exception) {
            throw VerifierCryptoException("تعذر قراءة فهرس مفاتيح AndroidKeyStore.", e)
        }
    }

    override fun containsKeyAlias(keyAlias: String): Boolean {
        return runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            ks.containsAlias(keyAlias)
        }.getOrDefault(false)
    }

    override fun deleteKeyAlias(keyAlias: String): Boolean {
        return runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(keyAlias)) {
                ks.deleteEntry(keyAlias)
            }
            !ks.containsAlias(keyAlias)
        }.getOrDefault(false)
    }

    override fun isHardwareBacked(keyAlias: String?): Boolean {
        return runCatching {
            val targetAlias = keyAlias
                ?: listActiveKeyAliases(OwnerRecoveryVerifierStore.KEY_V3_PREFIX).maxOrNull()
                ?: LEGACY_V2_KEY_ALIAS
            val key = getExistingSecretKeyOrThrow(targetAlias)
            val factory = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE)
            val keyInfo = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                keyInfo.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                    keyInfo.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
            } else {
                @Suppress("DEPRECATION")
                keyInfo.isInsideSecureHardware
            }
        }.getOrDefault(false)
    }

    private fun getExistingSecretKeyOrThrow(keyAlias: String): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val entry = ks.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
            ?: throw VerifierCryptoException("مفتاح التحقق غير موجود في AndroidKeyStore (فقدان أو إبطال المفتاح).")
        return entry.secretKey
    }

    private fun getOrCreateSecretKey(keyAlias: String): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = (ks.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry)?.secretKey
        if (existing != null) return existing
        return generateKeyLocked(keyAlias)
    }

    private fun generateKeyLocked(keyAlias: String): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}

/**
 * بيانات مالك مسجّل في مخزن التحقق الخارجي (خارج قاعدة البيانات).
 * لا يخزّن PIN نصياً إطلاقاً؛ يخزّن فقط البصمة المشتقة (PBKDF2-HMAC-SHA256) والملح وحالة الإبطال.
 */
data class OwnerRecoveryCredential(
    val storeId: String,
    val ownerUserId: String,
    val ownerFullName: String,
    val ownerUsername: String,
    val pinHash: String,
    val pinSalt: String,
    val isRevoked: Boolean = false,
    val revokedAt: Long? = null,
    val updatedAt: Long
) {
    fun toUserAccount(): UserAccount = UserAccount(
        userId = ownerUserId,
        storeId = storeId,
        fullName = ownerFullName,
        username = ownerUsername,
        role = UserRole.OWNER,
        pinHash = pinHash,
        pinSalt = pinSalt,
        isActive = !isRevoked,
        isCurrentSession = !isRevoked,
        createdAt = updatedAt,
        lastLoginAt = updatedAt
    )
}

/**
 * نتيجة تفصيلية للتحقق من PIN المالك في استعادة الطوارئ (Fail-Closed).
 */
sealed class OwnerPinVerificationResult {
    data class Verified(val credential: OwnerRecoveryCredential) : OwnerPinVerificationResult()
    data class Denied(val reason: String) : OwnerPinVerificationResult()
    data class LockedOut(val remainingMs: Long, val failedAttempts: Int) : OwnerPinVerificationResult()
    data class VerifierStoreCompromised(val reason: String) : OwnerPinVerificationResult()
}

internal data class StorePinThrottleState(
    val failedAttempts: Int = 0,
    val lockedUntilEpochMs: Long = 0L
)

private data class KeyCoord(
    val epoch: Long,
    val generation: Long,
    val alias: String
) : Comparable<KeyCoord> {
    override fun compareTo(other: KeyCoord): Int {
        val cmp = epoch.compareTo(other.epoch)
        return if (cmp != 0) cmp else generation.compareTo(other.generation)
    }
}

private data class RatchetStateRecord(
    val phase: RatchetPhase,
    val keyEpoch: Long,
    val generation: Long,
    val prevGeneration: Long,
    val dataSha256: String?
)

private data class VerifierStorePayload(
    val keyEpoch: Long,
    val generation: Long,
    val prevGeneration: Long,
    val activeStoreId: String?,
    val owners: List<OwnerRecoveryCredential>,
    val throttleByStore: Map<String, StorePinThrottleState>
)

private sealed class StoreLoadResult {
    data object Empty : StoreLoadResult()
    data class Loaded(val payload: VerifierStorePayload) : StoreLoadResult()
    data class Compromised(val reason: String) : StoreLoadResult()
}

/**
 * مخزن تفويض المالك المحصّن خارج قاعدة البيانات (Phase 7.1-C.8-R2):
 * 1. آلة حالات Generation Key Ratchet صريحة (`PREPARED` -> `COMMITTED` -> `CLEANUP_PENDING`)
 *    بمفتاح AES-256-GCM مستقل لكل `(keyEpoch, generation)` في AndroidKeyStore وAAD ديناميكي.
 * 2. أعلى Keystore Alias وحده لا يُعتبر دليلاً كافياً على الالتزام؛ يُشترط وجود `s2_committed`
 *    المشفّر بنفس المفتاح ومطابقته لبصمة `dataSha256` لملف `.dat`، ويُمنع أي رجوع لجيل سابق عند الغموض.
 * 3. Roll-Forward حتمي عند الانقطاع بعد `COMMITTED` أو `CLEANUP_PENDING` لحذف المفتاح السابق وتنظيف البقايا.
 * 4. عزل صارم لكل متجر (`storeId`) وإبطال Fail-Closed وحماية دائمة ضد تخمين PIN (Throttling).
 * 5. دعم إعادة تأسيس مصادَق عليها على مرحلتين (Path A) دون حذف المفاتيح القديمة قبل نجاح معاملة Room
 *    وإثبات التزام الحقبة الجديدة.
 */
object OwnerRecoveryVerifierStore {

    internal const val KEY_V3_PREFIX = "smart_grocery_owner_recovery_v3_"
    internal const val FILE_V3_PREFIX = "smart_grocery_owner_recovery_oob.v3."
    private const val LEGACY_V2_FILE_PREFIX = "smart_grocery_owner_recovery_oob.gen."
    private const val LEGACY_PLAINTEXT_FILE = "smart_grocery_owner_recovery_oob.json"
    private const val LEGACY_PLAINTEXT_PREFS = "smart_grocery_owner_recovery_oob"

    private const val PAYLOAD_FORMAT_VERSION_V2 = 2
    private const val PAYLOAD_FORMAT_VERSION_V3 = 3
    private val LEGACY_V2_AAD = "smart_grocery_owner_recovery_oob_v2".toByteArray(Charsets.UTF_8)

    private const val SUFFIX_DATA = ".dat"
    private const val SUFFIX_S1_PREPARED = ".s1_prepared"
    private const val SUFFIX_S2_COMMITTED = ".s2_committed"
    private const val SUFFIX_S3_CLEANUP_PENDING = ".s3_cleanup_pending"

    internal const val MAX_FAILED_ATTEMPTS_BEFORE_LOCKOUT = 5
    private const val BASE_LOCKOUT_MS = 30_000L
    private const val MAX_LOCKOUT_MS = 15 * 60_000L

    private val KEY_ALIAS_REGEX = Regex("^smart_grocery_owner_recovery_v3_e(\\d+)_g(\\d+)$")
    private val V3_DATA_FILE_REGEX = Regex("^smart_grocery_owner_recovery_oob\\.v3\\.e(\\d+)\\.g(\\d+)\\.dat$")
    private val V3_ANY_COORD_REGEX = Regex("^smart_grocery_owner_recovery_oob\\.v3\\.e(\\d+)\\.g(\\d+)\\.(dat|s1_prepared|s2_committed|s3_cleanup_pending)$")

    private val lock = Any()

    @Volatile
    private var cryptoProvider: VerifierCryptoProvider = AndroidKeyStoreCryptoProvider

    @Volatile
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    @Volatile
    internal var apiLevelProvider: () -> Int = { Build.VERSION.SDK_INT }

    /**
     * نقطة حقن اختبارية فقط لمحاكاة الانقطاع بعد خطوات آلة حالات Ratchet:
     * `"R1_AFTER_KEY_CREATE"`, `"R2_AFTER_PREPARED"`, `"R3_AFTER_DATA_WRITE"`,
     * `"R4_AFTER_COMMITTED"`, `"R5_AFTER_CLEANUP_PENDING"`, `"R6_AFTER_OLD_KEY_DELETE"`, `"R7_AFTER_CLEANUP"`
     */
    @Volatile
    internal var writeStepHookForTests: ((step: String, targetName: String) -> Unit)? = null

    internal fun setCryptoProviderForTests(provider: VerifierCryptoProvider) {
        synchronized(lock) {
            cryptoProvider = provider
        }
    }

    internal fun resetCryptoProviderForTests() {
        synchronized(lock) {
            cryptoProvider = AndroidKeyStoreCryptoProvider
            clockMs = { System.currentTimeMillis() }
            apiLevelProvider = { Build.VERSION.SDK_INT }
            writeStepHookForTests = null
        }
    }

    fun isKeyHardwareBacked(): Boolean = cryptoProvider.isHardwareBacked()

    /**
     * يقيّم صحة مخزن التحقق الخارجي بصدق (`HEALTHY` / `MISSING` / `COMPROMISED_NEEDS_REENROLLMENT`).
     */
    fun assessHealth(context: Context): OobVerifierHealth {
        return synchronized(lock) {
            when (loadPayloadLocked(context.applicationContext)) {
                is StoreLoadResult.Loaded -> OobVerifierHealth.HEALTHY
                is StoreLoadResult.Empty -> OobVerifierHealth.MISSING
                is StoreLoadResult.Compromised -> OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT
            }
        }
    }

    /**
     * يزامن حساب مالك نشط إلى المخزن الخارجي المشفّر.
     * - يرفض صامتاً فقط الأدوار غير `OWNER`.
     * - إذا كان الحساب معطّلاً (`!account.isActive`) يسجّله كمُبطَل (Fail-Closed).
     * - يُرجع `Result.failure` عند فشل التشفير أو الكتابة الدائمة (لا يبتلع أخطاء الأمان صامتاً).
     */
    fun syncOwnerAccount(context: Context, account: UserAccount): Result<Unit> {
        if (account.role != UserRole.OWNER) return Result.success(Unit)
        if (!account.isActive) {
            return revokeOwner(context, account.storeId, account.userId)
        }
        if (account.storeId.isBlank() || account.userId.isBlank() || account.pinHash.isBlank() || account.pinSalt.isBlank()) {
            return Result.failure(IllegalArgumentException("بيانات مالك المتجر ناقصة ولا يمكن مزامنتها."))
        }
        return syncOwnerCredential(
            context = context,
            storeId = account.storeId,
            ownerUserId = account.userId,
            ownerFullName = account.fullName,
            ownerUsername = account.username,
            pinHash = account.pinHash,
            pinSalt = account.pinSalt,
            allowReactivateRevoked = false
        )
    }

    fun syncOwnerCredential(
        context: Context,
        storeId: String,
        ownerUserId: String,
        ownerFullName: String,
        ownerUsername: String,
        pinHash: String,
        pinSalt: String,
        allowReactivateRevoked: Boolean = false
    ): Result<Unit> {
        if (storeId.isBlank() || ownerUserId.isBlank() || pinHash.isBlank() || pinSalt.isBlank()) {
            return Result.failure(IllegalArgumentException("بيانات التحقق للمالك غير مكتملة."))
        }
        val appContext = context.applicationContext
        return synchronized(lock) {
            runCatching {
                val loaded = loadPayloadOrInitializeLocked(appContext)
                val existing = loaded.owners.firstOrNull { it.storeId == storeId && it.ownerUserId == ownerUserId }
                // حماية Fail-Closed: لا يُعاد تفعيل مالك مُبطَل إلا عبر مسار المصالحة الصريح
                if (existing != null && existing.isRevoked && !allowReactivateRevoked) {
                    throw IllegalStateException("حساب المالك مُبطَل في مخزن الاستعادة؛ يتطلب إعادة تفعيله مصالحة صريحة مع قاعدة البيانات.")
                }
                val updatedCredential = OwnerRecoveryCredential(
                    storeId = storeId,
                    ownerUserId = ownerUserId,
                    ownerFullName = ownerFullName,
                    ownerUsername = ownerUsername,
                    pinHash = pinHash,
                    pinSalt = pinSalt,
                    isRevoked = false,
                    revokedAt = null,
                    updatedAt = clockMs()
                )
                val nextOwners = loaded.owners
                    .filterNot { it.storeId == storeId && it.ownerUserId == ownerUserId }
                    .toMutableList()
                    .apply { add(0, updatedCredential) }

                persistNextRatchetGenerationLocked(
                    appContext = appContext,
                    current = loaded,
                    nextPayload = loaded.copy(
                        prevGeneration = loaded.generation,
                        generation = loaded.generation + 1L,
                        activeStoreId = storeId,
                        owners = nextOwners
                    )
                )
                purgeLegacyPlaintextArtifacts(appContext)
            }
        }
    }

    /**
     * يُبطل صلاحية المالك في المخزن الخارجي بصورة دائمة وآمنة (Fail-Closed Revocation).
     */
    fun revokeOwner(
        context: Context,
        storeId: String,
        ownerUserId: String
    ): Result<Unit> {
        if (storeId.isBlank() || ownerUserId.isBlank()) {
            return Result.failure(IllegalArgumentException("معرّف المتجر أو المالك مطلوب لتنفيذ الإبطال."))
        }
        val appContext = context.applicationContext
        return synchronized(lock) {
            runCatching {
                val loaded = loadPayloadOrInitializeLocked(appContext)
                val now = clockMs()
                val existing = loaded.owners.firstOrNull { it.storeId == storeId && it.ownerUserId == ownerUserId }
                val revokedRecord = if (existing != null) {
                    existing.copy(
                        pinHash = "",
                        pinSalt = "",
                        isRevoked = true,
                        revokedAt = now,
                        updatedAt = now
                    )
                } else {
                    OwnerRecoveryCredential(
                        storeId = storeId,
                        ownerUserId = ownerUserId,
                        ownerFullName = "",
                        ownerUsername = "",
                        pinHash = "",
                        pinSalt = "",
                        isRevoked = true,
                        revokedAt = now,
                        updatedAt = now
                    )
                }
                val nextOwners = loaded.owners
                    .filterNot { it.storeId == storeId && it.ownerUserId == ownerUserId }
                    .toMutableList()
                    .apply { add(revokedRecord) }

                persistNextRatchetGenerationLocked(
                    appContext = appContext,
                    current = loaded,
                    nextPayload = loaded.copy(
                        prevGeneration = loaded.generation,
                        generation = loaded.generation + 1L,
                        owners = nextOwners
                    )
                )
                purgeLegacyPlaintextArtifacts(appContext)
            }
        }
    }

    /**
     * إعادة تفعيل مالك بعد التحقق الصريح من اتساق Room بأنه `OWNER` ونشط (`isActive == true`).
     */
    fun reactivateVerifiedOwner(context: Context, verifiedActiveOwner: UserAccount): Result<Unit> {
        if (verifiedActiveOwner.role != UserRole.OWNER || !verifiedActiveOwner.isActive) {
            return Result.failure(IllegalArgumentException("لا يمكن إعادة تفعيل حساب غير نشط أو غير مالك في مخزن الاستعادة."))
        }
        return syncOwnerCredential(
            context = context,
            storeId = verifiedActiveOwner.storeId,
            ownerUserId = verifiedActiveOwner.userId,
            ownerFullName = verifiedActiveOwner.fullName,
            ownerUsername = verifiedActiveOwner.username,
            pinHash = verifiedActiveOwner.pinHash,
            pinSalt = verifiedActiveOwner.pinSalt,
            allowReactivateRevoked = true
        )
    }

    /**
     * مصالحة كاملة لمالكي متجر محدد مع قائمة المستخدمين المعتمدة في Room.
     */
    fun reconcileStoreOwners(
        context: Context,
        storeId: String,
        authoritativeUsers: List<UserAccount>
    ): Result<Unit> {
        if (storeId.isBlank()) return Result.failure(IllegalArgumentException("storeId مطلوب للمصالحة."))
        val appContext = context.applicationContext
        return synchronized(lock) {
            runCatching {
                val loaded = loadPayloadOrInitializeLocked(appContext)
                val now = clockMs()
                val activeOwnersInRoom = authoritativeUsers
                    .filter { it.storeId == storeId && it.role == UserRole.OWNER && it.isActive }
                    .associateBy { it.userId }

                val otherStores = loaded.owners.filter { it.storeId != storeId }
                val previousStoreOwners = loaded.owners.filter { it.storeId == storeId }

                val reconciledForStore = buildReconciledStoreOwners(
                    activeOwnersInRoom = activeOwnersInRoom,
                    previousStoreOwners = previousStoreOwners,
                    now = now
                )

                persistNextRatchetGenerationLocked(
                    appContext = appContext,
                    current = loaded,
                    nextPayload = loaded.copy(
                        prevGeneration = loaded.generation,
                        generation = loaded.generation + 1L,
                        activeStoreId = storeId,
                        owners = reconciledForStore + otherStores
                    )
                )
                purgeLegacyPlaintextArtifacts(appContext)
            }
        }
    }

    /**
     * المرحلة 1 من بروتوكول Path A (إعادة تأسيس Keystore المصادَق عليها — داخل معاملة Room):
     * - يولّد مفتاح حقبة جديدة `(E_new = maxEpoch + 1, gen = 1)` دون حذف أي مفتاح قديم.
     * - يكتب ويزامن ويتحقق من `s1_prepared` و`dat` فقط (بدون كتابة `s2_committed` بعد).
     * - عند أي فشل في التشفير أو الكتابة، ينظف فقط آثار الحقبة الجديدة الجزئية دون المساس بالمفاتيح القديمة.
     */
    internal fun prepareReenrollmentEpoch(
        context: Context,
        storeId: String,
        authoritativeUsers: List<UserAccount>
    ): Result<PreparedReenrollmentEpoch> {
        if (storeId.isBlank()) return Result.failure(IllegalArgumentException("storeId مطلوب لإعادة التأسيس."))
        val appContext = context.applicationContext
        val dir = appContext.filesDir
        return synchronized(lock) {
            var createdNewKeyAlias: String? = null
            var createdFiles = mutableListOf<File>()
            runCatching {
                if (!dir.exists() && !dir.mkdirs()) {
                    throw IOException("تعذر إنشاء مجلد مخزن التحقق الخارجي.")
                }

                val existingKeyAliases = runCatching {
                    cryptoProvider.listActiveKeyAliases(KEY_V3_PREFIX)
                }.getOrDefault(emptySet())
                val previousAliasesToRetire = LinkedHashSet<String>().apply {
                    addAll(existingKeyAliases)
                    if (cryptoProvider.containsKeyAlias(AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS)) {
                        add(AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS)
                    }
                }

                val maxKeyEpoch = existingKeyAliases.mapNotNull { parseKeyAlias(it)?.epoch }.maxOrNull() ?: 0L
                val maxDiskEpoch = listAllV3Files(appContext)
                    .mapNotNull { parseV3CoordFromFileName(it.name)?.first }
                    .maxOrNull() ?: 0L
                val nextEpoch = maxOf(maxKeyEpoch, maxDiskEpoch) + 1L
                val nextGen = 1L

                val now = clockMs()
                val activeOwners = authoritativeUsers
                    .filter { it.storeId == storeId && it.role == UserRole.OWNER && it.isActive }
                    .associateBy { it.userId }
                if (activeOwners.isEmpty()) {
                    throw IllegalStateException("لا يوجد حساب مالك نشط معتمد من قاعدة البيانات لإعادة التأسيس.")
                }
                val ownersPayload = buildReconciledStoreOwners(
                    activeOwnersInRoom = activeOwners,
                    previousStoreOwners = emptyList(),
                    now = now
                )
                val payload = VerifierStorePayload(
                    keyEpoch = nextEpoch,
                    generation = nextGen,
                    prevGeneration = 0L,
                    activeStoreId = storeId,
                    owners = ownersPayload,
                    throttleByStore = emptyMap()
                )

                val newKeyAlias = formatKeyAlias(nextEpoch, nextGen)
                // R1: إنشاء مفتاح الحقبة الجديدة فقط (دون حذف المفاتيح القديمة!)
                cryptoProvider.createKeyAlias(newKeyAlias)
                createdNewKeyAlias = newKeyAlias
                writeStepHookForTests?.invoke("R1_AFTER_KEY_CREATE", newKeyAlias)

                // R2: كتابة ومزامنة والتحقق من s1_prepared
                val preparedFile = stateFile(dir, nextEpoch, nextGen, RatchetPhase.PREPARED)
                writeAndVerifyStateFileLocked(
                    dir = dir,
                    targetFile = preparedFile,
                    keyAlias = newKeyAlias,
                    record = RatchetStateRecord(
                        phase = RatchetPhase.PREPARED,
                        keyEpoch = nextEpoch,
                        generation = nextGen,
                        prevGeneration = 0L,
                        dataSha256 = null
                    )
                )
                createdFiles.add(preparedFile)
                writeStepHookForTests?.invoke("R2_AFTER_PREPARED", preparedFile.name)

                // R3: تشفير وكتابة ومزامنة والتحقق الخلفي من ملف البيانات .dat
                val dataFile = dataFile(dir, nextEpoch, nextGen)
                val dataSha256 = writeAndVerifyDataFileLocked(
                    dir = dir,
                    targetFile = dataFile,
                    keyAlias = newKeyAlias,
                    payload = payload
                )
                createdFiles.add(dataFile)
                writeStepHookForTests?.invoke("R3_AFTER_DATA_WRITE", dataFile.name)

                PreparedReenrollmentEpoch(
                    keyEpoch = nextEpoch,
                    generation = nextGen,
                    keyAlias = newKeyAlias,
                    dataFile = dataFile,
                    dataSha256 = dataSha256,
                    previousKeyAliases = previousAliasesToRetire
                )
            }.onFailure {
                // تنظيف آثار الحقبة الجديدة الفاشلة فقط مع الحفاظ التام على المفاتيح والملفات القديمة
                createdFiles.forEach { file -> runCatching { file.delete() } }
                createdNewKeyAlias?.let { alias -> runCatching { cryptoProvider.deleteKeyAlias(alias) } }
            }
        }
    }

    /**
     * المرحلة 2 من بروتوكول Path A (تُستدعى حصراً بعد نجاح Room COMMIT لتوثيق AuditLog):
     * - تكتب ويزامن ويتحقق من `s2_committed` (نقطة الالتزام) ثم `s3_cleanup_pending`.
     * - بعد إثبات الالتزام فقط، تحذف المفاتيح القديمة `< E_new` وتنظف ملفات الحقبة السابقة.
     */
    internal fun commitPreparedReenrollmentEpoch(
        context: Context,
        prepared: PreparedReenrollmentEpoch
    ): Result<Unit> {
        val appContext = context.applicationContext
        val dir = appContext.filesDir
        return synchronized(lock) {
            runCatching {
                // التحقق المجدد من وجود وسلامة ملف البيانات المحضّر قبل كتابة s2_committed
                val actualDataBytes = prepared.dataFile.readBytes()
                val actualSha = sha256Hex(actualDataBytes)
                if (!actualSha.equals(prepared.dataSha256, ignoreCase = true)) {
                    throw VerifierCryptoException("عدم تطابق بصمة ملف البيانات المحضّر قبل اعتماد إعادة التأسيس.")
                }
                val verifiedPlain = cryptoProvider.unsealForKey(
                    keyAlias = prepared.keyAlias,
                    sealedBytes = actualDataBytes,
                    associatedData = dataAad(prepared.keyEpoch, prepared.generation, prepared.dataFile.name)
                )
                val decoded = decodePayloadV3(JSONObject(String(verifiedPlain, Charsets.UTF_8)))
                if (decoded.keyEpoch != prepared.keyEpoch || decoded.generation != prepared.generation) {
                    throw VerifierCryptoException("عدم تطابق إحداثيات الحقبة المحضّرة قبل الاعتماد.")
                }

                // R4: كتابة ومزامنة والتحقق من s2_committed (نقطة الالتزام)
                val committedFile = stateFile(dir, prepared.keyEpoch, prepared.generation, RatchetPhase.COMMITTED)
                writeAndVerifyStateFileLocked(
                    dir = dir,
                    targetFile = committedFile,
                    keyAlias = prepared.keyAlias,
                    record = RatchetStateRecord(
                        phase = RatchetPhase.COMMITTED,
                        keyEpoch = prepared.keyEpoch,
                        generation = prepared.generation,
                        prevGeneration = 0L,
                        dataSha256 = prepared.dataSha256
                    )
                )
                writeStepHookForTests?.invoke("R4_AFTER_COMMITTED", committedFile.name)

                // R5: كتابة s3_cleanup_pending
                val cleanupFile = stateFile(dir, prepared.keyEpoch, prepared.generation, RatchetPhase.CLEANUP_PENDING)
                writeAndVerifyStateFileLocked(
                    dir = dir,
                    targetFile = cleanupFile,
                    keyAlias = prepared.keyAlias,
                    record = RatchetStateRecord(
                        phase = RatchetPhase.CLEANUP_PENDING,
                        keyEpoch = prepared.keyEpoch,
                        generation = prepared.generation,
                        prevGeneration = 0L,
                        dataSha256 = prepared.dataSha256
                    )
                )
                writeStepHookForTests?.invoke("R5_AFTER_CLEANUP_PENDING", cleanupFile.name)

                // R6: الآن فقط — حذف المفاتيح القديمة السابقة للحقبة المعتمدة
                prepared.previousKeyAliases
                    .filter { it != prepared.keyAlias }
                    .forEach { oldAlias ->
                        val deleted = cryptoProvider.deleteKeyAlias(oldAlias)
                        if (!deleted || cryptoProvider.containsKeyAlias(oldAlias)) {
                            throw VerifierCryptoException("تعذر حذف المفتاح القديم بعد اعتماد الحقبة الجديدة.")
                        }
                    }
                writeStepHookForTests?.invoke("R6_AFTER_OLD_KEY_DELETE", prepared.keyAlias)

                // R7: حذف الملفات القديمة وملفات الحالة المرحلية
                cleanupStaleArtifactsAfterCommitLocked(
                    appContext = appContext,
                    committedEpoch = prepared.keyEpoch,
                    committedGen = prepared.generation
                )
                purgeLegacyPlaintextArtifacts(appContext)
                writeStepHookForTests?.invoke("R7_AFTER_CLEANUP", prepared.dataFile.name)
                Unit
            }
        }
    }

    /**
     * التحقق الصارم من PIN المالك داخل `storeId` المطلوب حصراً (بدون أي fallback لمتجر آخر)
     * مع فرض القفل المؤقت الدائم عند تكرار المحاولات الفاشلة والتعامل Fail-Closed مع تلف المخزن أو فقدان المفتاح.
     */
    fun verifyOwnerPinDetailed(
        context: Context,
        rawPin: String,
        storeId: String?,
        expectedOwnerUserId: String? = null
    ): OwnerPinVerificationResult {
        val appContext = context.applicationContext
        val targetStoreId = storeId?.trim().orEmpty()
        if (targetStoreId.isBlank()) {
            return OwnerPinVerificationResult.Denied("معرّف المتجر (storeId) مطلوب للتحقق من تفويض المالك.")
        }

        val cleanPin = Money.normalizeDigits(rawPin.trim())
        if (cleanPin.length !in 4..8 || !cleanPin.all { it.isDigit() }) {
            return OwnerPinVerificationResult.Denied("صيغة رمز الدخول (PIN) غير صالحة.")
        }

        return synchronized(lock) {
            val loaded = when (val res = loadPayloadLocked(appContext)) {
                is StoreLoadResult.Empty -> {
                    return@synchronized OwnerPinVerificationResult.Denied(
                        "لا يوجد سجل تفويض مالك مسجل لهذا المتجر."
                    )
                }
                is StoreLoadResult.Compromised -> {
                    return@synchronized OwnerPinVerificationResult.VerifierStoreCompromised(res.reason)
                }
                is StoreLoadResult.Loaded -> res.payload
            }

            val now = clockMs()
            val currentThrottle = loaded.throttleByStore[targetStoreId] ?: StorePinThrottleState()
            if (currentThrottle.lockedUntilEpochMs > now) {
                return@synchronized OwnerPinVerificationResult.LockedOut(
                    remainingMs = currentThrottle.lockedUntilEpochMs - now,
                    failedAttempts = currentThrottle.failedAttempts
                )
            }

            // عزل صارم للمتجر: البحث حصراً داخل targetStoreId بدون أي fallback لمتجر آخر
            val storeOwners = loaded.owners.filter { cred ->
                cred.storeId == targetStoreId &&
                    !cred.isRevoked &&
                    cred.pinHash.isNotBlank() &&
                    cred.pinSalt.isNotBlank() &&
                    (expectedOwnerUserId.isNullOrBlank() || cred.ownerUserId == expectedOwnerUserId)
            }

            if (storeOwners.isEmpty()) {
                return@synchronized OwnerPinVerificationResult.Denied(
                    "لا يوجد حساب مالك نشط ومفوّض لهذا المتجر."
                )
            }

            val matched = storeOwners.firstOrNull { cred ->
                PinHasher.verifyPin(cleanPin, cred.pinSalt, cred.pinHash)
            }

            if (matched != null) {
                val needsThrottleClear = currentThrottle.failedAttempts > 0 || currentThrottle.lockedUntilEpochMs > 0L
                val needsHashUpgrade = PinHasher.needsPbkdf2Upgrade(matched.pinHash)
                var finalCredential = matched
                if (needsThrottleClear || needsHashUpgrade) {
                    val updatedThrottle = if (needsThrottleClear) {
                        loaded.throttleByStore.toMutableMap().apply { remove(targetStoreId) }
                    } else {
                        loaded.throttleByStore
                    }
                    val updatedOwners = if (needsHashUpgrade) {
                        val newSalt = PinHasher.generateSaltHex()
                        val newHash = PinHasher.hashPin(cleanPin, newSalt)
                        val upgraded = matched.copy(pinHash = newHash, pinSalt = newSalt, updatedAt = now)
                        finalCredential = upgraded
                        loaded.owners.map { item ->
                            if (item.storeId == matched.storeId && item.ownerUserId == matched.ownerUserId) upgraded else item
                        }
                    } else {
                        loaded.owners
                    }
                    runCatching {
                        persistNextRatchetGenerationLocked(
                            appContext = appContext,
                            current = loaded,
                            nextPayload = loaded.copy(
                                prevGeneration = loaded.generation,
                                generation = loaded.generation + 1L,
                                owners = updatedOwners,
                                throttleByStore = updatedThrottle
                            )
                        )
                    }
                }
                OwnerPinVerificationResult.Verified(finalCredential)
            } else {
                val nextAttempts = currentThrottle.failedAttempts + 1
                val lockoutMs = computeLockoutDurationMs(nextAttempts)
                val lockedUntil = if (lockoutMs > 0L) now + lockoutMs else 0L
                val updatedThrottle = loaded.throttleByStore.toMutableMap().apply {
                    put(targetStoreId, StorePinThrottleState(nextAttempts, lockedUntil))
                }
                val persistRes = runCatching {
                    persistNextRatchetGenerationLocked(
                        appContext = appContext,
                        current = loaded,
                        nextPayload = loaded.copy(
                            prevGeneration = loaded.generation,
                            generation = loaded.generation + 1L,
                            throttleByStore = updatedThrottle
                        )
                    )
                }
                if (persistRes.isFailure) {
                    return@synchronized OwnerPinVerificationResult.VerifierStoreCompromised(
                        "تعذر حفظ عدّاد حماية محاولات الدخول بأمان."
                    )
                }
                if (lockoutMs > 0L) {
                    OwnerPinVerificationResult.LockedOut(
                        remainingMs = lockoutMs,
                        failedAttempts = nextAttempts
                    )
                } else {
                    OwnerPinVerificationResult.Denied("رمز الدخول (PIN) للمالك غير صحيح.")
                }
            }
        }
    }

    fun verifyOwnerPin(
        context: Context,
        rawPin: String,
        storeId: String? = null
    ): OwnerRecoveryCredential? {
        val result = verifyOwnerPinDetailed(context, rawPin, storeId)
        return (result as? OwnerPinVerificationResult.Verified)?.credential
    }

    fun hasRegisteredOwner(context: Context, storeId: String): Boolean {
        if (storeId.isBlank()) return false
        return synchronized(lock) {
            when (val res = loadPayloadLocked(context.applicationContext)) {
                is StoreLoadResult.Loaded -> res.payload.owners.any {
                    it.storeId == storeId && !it.isRevoked && it.pinHash.isNotBlank() && it.pinSalt.isNotBlank()
                }
                else -> false
            }
        }
    }

    /**
     * يُرجع معرّف المتجر النشط المحفوظ في المخزن الخارجي عند وجوده وسلامة التشفير فقط.
     */
    fun getRegisteredActiveStoreIdOrNull(context: Context): String? {
        return synchronized(lock) {
            when (val res = loadPayloadLocked(context.applicationContext)) {
                is StoreLoadResult.Loaded -> res.payload.activeStoreId?.takeIf { sid ->
                    res.payload.owners.any { it.storeId == sid && !it.isRevoked }
                }
                else -> null
            }
        }
    }

    internal fun isOwnerRevoked(context: Context, storeId: String, ownerUserId: String): Boolean {
        return synchronized(lock) {
            when (val res = loadPayloadLocked(context.applicationContext)) {
                is StoreLoadResult.Loaded -> res.payload.owners.any {
                    it.storeId == storeId && it.ownerUserId == ownerUserId && it.isRevoked
                }
                is StoreLoadResult.Compromised -> true
                StoreLoadResult.Empty -> false
            }
        }
    }

    internal fun isStoreCompromised(context: Context): Boolean {
        return synchronized(lock) {
            loadPayloadLocked(context.applicationContext) is StoreLoadResult.Compromised
        }
    }

    internal fun getCurrentKeyEpochAndGenerationForTests(context: Context): Pair<Long, Long>? {
        return synchronized(lock) {
            when (val res = loadPayloadLocked(context.applicationContext)) {
                is StoreLoadResult.Loaded -> res.payload.keyEpoch to res.payload.generation
                else -> null
            }
        }
    }

    internal fun clearForTests(context: Context) {
        synchronized(lock) {
            val dir = context.applicationContext.filesDir
            dir.listFiles()
                ?.filter {
                    it.name.startsWith(FILE_V3_PREFIX) ||
                        it.name.startsWith(LEGACY_V2_FILE_PREFIX) ||
                        it.name == LEGACY_PLAINTEXT_FILE ||
                        it.name.startsWith("$LEGACY_PLAINTEXT_FILE.")
                }
                ?.forEach { it.delete() }
            purgeLegacyPlaintextArtifacts(context.applicationContext)
            runCatching {
                cryptoProvider.listActiveKeyAliases(KEY_V3_PREFIX).forEach { alias ->
                    cryptoProvider.deleteKeyAlias(alias)
                }
                cryptoProvider.deleteKeyAlias(AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS)
            }
        }
    }

    /**
     * يُرجع قائمة ملفات البيانات المشفّرة (`.dat` في v3، ثم ملفات v2 إن وجدت) مرتبة تنازلياً حسب (epoch, gen).
     */
    internal fun listGenerationFiles(context: Context): List<File> {
        val dir = context.applicationContext.filesDir
        val v3Data = dir.listFiles()
            ?.filter { it.isFile && V3_DATA_FILE_REGEX.matches(it.name) }
            ?.sortedWith(
                compareByDescending<File> { parseV3CoordFromFileName(it.name)?.first ?: -1L }
                    .thenByDescending { parseV3CoordFromFileName(it.name)?.second ?: -1L }
            )
            .orEmpty()
        if (v3Data.isNotEmpty()) return v3Data
        return listLegacyV2Files(context)
    }

    private fun listLegacyV2Files(context: Context): List<File> {
        val dir = context.applicationContext.filesDir
        return dir.listFiles()
            ?.filter { it.isFile && it.name.startsWith(LEGACY_V2_FILE_PREFIX) && !it.name.endsWith(".tmp") }
            ?.sortedByDescending { parseLegacyV2Gen(it.name) ?: -1L }
            .orEmpty()
    }

    private fun listAllV3Files(context: Context): List<File> {
        val dir = context.applicationContext.filesDir
        return dir.listFiles()
            ?.filter { it.isFile && it.name.startsWith(FILE_V3_PREFIX) && !it.name.endsWith(".tmp") }
            .orEmpty()
    }

    private fun buildReconciledStoreOwners(
        activeOwnersInRoom: Map<String, UserAccount>,
        previousStoreOwners: List<OwnerRecoveryCredential>,
        now: Long
    ): List<OwnerRecoveryCredential> {
        val reconciled = mutableListOf<OwnerRecoveryCredential>()
        activeOwnersInRoom.values.forEach { owner ->
            if (owner.pinHash.isNotBlank() && owner.pinSalt.isNotBlank()) {
                reconciled.add(
                    OwnerRecoveryCredential(
                        storeId = owner.storeId,
                        ownerUserId = owner.userId,
                        ownerFullName = owner.fullName,
                        ownerUsername = owner.username,
                        pinHash = owner.pinHash,
                        pinSalt = owner.pinSalt,
                        isRevoked = false,
                        revokedAt = null,
                        updatedAt = now
                    )
                )
            }
        }
        previousStoreOwners.forEach { prev ->
            if (prev.ownerUserId !in activeOwnersInRoom) {
                reconciled.add(
                    prev.copy(
                        pinHash = "",
                        pinSalt = "",
                        isRevoked = true,
                        revokedAt = prev.revokedAt ?: now,
                        updatedAt = now
                    )
                )
            }
        }
        return reconciled
    }

    private fun computeLockoutDurationMs(failedAttempts: Int): Long {
        if (failedAttempts < MAX_FAILED_ATTEMPTS_BEFORE_LOCKOUT) return 0L
        val exponent = (failedAttempts - MAX_FAILED_ATTEMPTS_BEFORE_LOCKOUT).coerceAtMost(5)
        val raw = BASE_LOCKOUT_MS shl exponent
        return raw.coerceAtMost(MAX_LOCKOUT_MS)
    }

    private fun loadPayloadOrInitializeLocked(appContext: Context): VerifierStorePayload {
        return when (val res = loadPayloadLocked(appContext)) {
            is StoreLoadResult.Empty -> VerifierStorePayload(
                keyEpoch = 1L,
                generation = 0L,
                prevGeneration = 0L,
                activeStoreId = null,
                owners = emptyList(),
                throttleByStore = emptyMap()
            )
            is StoreLoadResult.Loaded -> res.payload
            is StoreLoadResult.Compromised -> throw VerifierCryptoException(res.reason)
        }
    }

    /**
     * حسم حالة آلة حالات Generation Key Ratchet عند القراءة:
     * - أعلى Keystore Alias لا يكفي وحده لإثبات الالتزام؛ يُشترط وجود `s2_committed` + `.dat`
     *   المشفّرَين بنفس المفتاح مع تطابق `dataSha256`.
     * - عند انقطاع R1/R2/R3 (قبل `s2_committed`): لا يُسمح إطلاقاً بالرجوع إلى الجيل السابق `N-1` -> `Compromised`.
     * - عند انقطاع R4/R5/R6 (بعد `s2_committed`): Roll-Forward حتمي لحذف المفاتيح القديمة وتنظيف البقايا.
     */
    private fun loadPayloadLocked(appContext: Context): StoreLoadResult {
        val dir = appContext.filesDir
        val v3KeyAliases = runCatching {
            cryptoProvider.listActiveKeyAliases(KEY_V3_PREFIX)
        }.getOrElse { err ->
            return StoreLoadResult.Compromised(
                err.message ?: "تعذر قراءة مفاتيح AndroidKeyStore لمخزن التحقق."
            )
        }
        val v3Files = listAllV3Files(appContext)
        val v2Files = listLegacyV2Files(appContext)
        val legacyPlainFile = File(dir, LEGACY_PLAINTEXT_FILE)

        // الحالة 1: لا توجد أي مفاتيح v3 في Keystore
        if (v3KeyAliases.isEmpty()) {
            if (v3Files.isNotEmpty()) {
                return StoreLoadResult.Compromised(
                    "مفاتيح التشفير (v3) مفقودة من AndroidKeyStore رغم وجود ملفات مخزن التحقق على القرص."
                )
            }
            if (v2Files.isNotEmpty()) {
                // ترقية مسيطر عليها باتجاه واحد من v2 (فقط عندما لا يوجد أي مفتاح v3 في Keystore)
                val newestV2 = v2Files.first()
                return runCatching {
                    val plain = cryptoProvider.unsealForKey(
                        keyAlias = AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS,
                        sealedBytes = newestV2.readBytes(),
                        associatedData = LEGACY_V2_AAD
                    )
                    StoreLoadResult.Loaded(decodeLegacyPayloadV2(JSONObject(String(plain, Charsets.UTF_8))))
                }.getOrElse { err ->
                    StoreLoadResult.Compromised(
                        err.message ?: "ملف مخزن التحقق (v2) تالف أو مفتاحه مفقود."
                    )
                }
            }
            if (legacyPlainFile.exists() && legacyPlainFile.length() > 0L) {
                return StoreLoadResult.Compromised(
                    "وُجد ملف تحقق قديم غير مشفّر؛ يُرفض الاعتماد عليه لأغراض الأمان."
                )
            }
            return StoreLoadResult.Empty
        }

        // الحالة 2: وجود مفتاح v3 واحد أو أكثر في Keystore -> حظر أي تراجع إلى v2 أو مسح إلى Empty
        val parsedKeys = v3KeyAliases.map { alias ->
            parseKeyAlias(alias) ?: return StoreLoadResult.Compromised(
                "اسم مفتاح غير صالح في AndroidKeyStore لمخزن التحقق."
            )
        }
        val maxKey = parsedKeys.maxOrNull()
            ?: return StoreLoadResult.Compromised("تعذر تحديد أعلى مفتاح جيل في AndroidKeyStore.")

        // كشف وجود أي ملف v3 بإحداثيات أعلى من أعلى مفتاح في Keystore
        val maxDiskCoord = v3Files.mapNotNull { file ->
            parseV3CoordFromFileName(file.name)?.let { (e, g) -> KeyCoord(e, g, "") }
        }.maxOrNull()
        if (maxDiskCoord != null && maxDiskCoord > maxKey) {
            return StoreLoadResult.Compromised(
                "ملف مخزن التحقق (e=${maxDiskCoord.epoch}, g=${maxDiskCoord.generation}) أحدث من مفاتيح AndroidKeyStore؛ مفتاحه مفقود أو مُبطَل."
            )
        }

        // أعلى Keystore Alias وحده لا يثبت الالتزام؛ يجب إثبات s2_committed + .dat مع تطابق dataSha256
        val targetDataFile = dataFile(dir, maxKey.epoch, maxKey.generation)
        val targetCommittedFile = stateFile(dir, maxKey.epoch, maxKey.generation, RatchetPhase.COMMITTED)
        if (!targetDataFile.exists() || !targetCommittedFile.exists()) {
            // انقطاع في R1/R2/R3 أو هجوم حذف لملفات الجيل الأحدث -> يمنع منعاً باتاً الرجوع للجيل السابق!
            return StoreLoadResult.Compromised(
                "تعذّر إثبات التزام الجيل الأحدث (e=${maxKey.epoch}, g=${maxKey.generation})؛ يُمنع الرجوع لأي جيل سابق."
            )
        }

        val verifiedPayload = runCatching {
            val committedRecord = readAndVerifyStateFileLocked(
                file = targetCommittedFile,
                keyAlias = maxKey.alias,
                expectedPhase = RatchetPhase.COMMITTED,
                expectedEpoch = maxKey.epoch,
                expectedGen = maxKey.generation
            )
            val expectedDataSha = committedRecord.dataSha256
                ?.takeIf { it.length == 64 }
                ?: throw VerifierCryptoException("بصمة dataSha256 مفقودة في سجل التزام الجيل.")

            val sealedDataBytes = targetDataFile.readBytes()
            val actualDataSha = sha256Hex(sealedDataBytes)
            if (!actualDataSha.equals(expectedDataSha, ignoreCase = true)) {
                throw VerifierCryptoException("عدم تطابق بصمة dataSha256 بين سجل الالتزام وملف البيانات.")
            }

            val plainData = cryptoProvider.unsealForKey(
                keyAlias = maxKey.alias,
                sealedBytes = sealedDataBytes,
                associatedData = dataAad(maxKey.epoch, maxKey.generation, targetDataFile.name)
            )
            val payload = decodePayloadV3(JSONObject(String(plainData, Charsets.UTF_8)))
            if (payload.keyEpoch != maxKey.epoch || payload.generation != maxKey.generation) {
                throw VerifierCryptoException("عدم تطابق إحداثيات (epoch, gen) داخل ملف البيانات.")
            }
            payload
        }.getOrElse { err ->
            return StoreLoadResult.Compromised(
                err.message ?: "فشل التحقق التشفيري من التزام وسلامة الجيل الأحدث لمخزن التحقق."
            )
        }

        // Roll-Forward حتمي بعد إثبات التزام maxKey (إغلاق حالات الانقطاع بعد R4 / R5 / R6):
        // حذف جميع المفاتيح الأقدم (بما فيها مفتاح v2 الإرثي) وتنظيف الملفات المرحلية والقديمة
        val staleKeys = parsedKeys.filter { it != maxKey }.map { it.alias }.toMutableList()
        if (cryptoProvider.containsKeyAlias(AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS)) {
            staleKeys.add(AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS)
        }
        for (oldAlias in staleKeys) {
            val deleted = cryptoProvider.deleteKeyAlias(oldAlias)
            if (!deleted || cryptoProvider.containsKeyAlias(oldAlias)) {
                return StoreLoadResult.Compromised("تعذر إتمام حذف مفتاح الجيل السابق أثناء Roll-Forward.")
            }
        }
        cleanupStaleArtifactsAfterCommitLocked(
            appContext = appContext,
            committedEpoch = maxKey.epoch,
            committedGen = maxKey.generation
        )
        return StoreLoadResult.Loaded(verifiedPayload)
    }

    /**
     * تنفيذ انتقال الجيل `(E, N-1) -> (E, N)` عبر آلة الحالات الصريحة R1..R7:
     * R1 (Key) -> R2 (PREPARED) -> R3 (DATA) -> R4 (COMMITTED) -> R5 (CLEANUP_PENDING) -> R6 (Delete old key) -> R7 (Cleanup).
     */
    private fun persistNextRatchetGenerationLocked(
        appContext: Context,
        current: VerifierStorePayload,
        nextPayload: VerifierStorePayload
    ) {
        val dir = appContext.filesDir
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("تعذر إنشاء مجلد مخزن التحقق الخارجي.")
        }

        val epoch = nextPayload.keyEpoch
        val gen = nextPayload.generation
        val newKeyAlias = formatKeyAlias(epoch, gen)
        val previousKeyAliases = runCatching {
            cryptoProvider.listActiveKeyAliases(KEY_V3_PREFIX)
        }.getOrDefault(emptySet()).toMutableSet().apply {
            if (cryptoProvider.containsKeyAlias(AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS)) {
                add(AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS)
            }
            remove(newKeyAlias)
        }

        // R1: إنشاء مفتاح الجيل الجديد في AndroidKeyStore
        cryptoProvider.createKeyAlias(newKeyAlias)
        writeStepHookForTests?.invoke("R1_AFTER_KEY_CREATE", newKeyAlias)

        // R2: كتابة ومزامنة والتحقق من s1_prepared
        val preparedFile = stateFile(dir, epoch, gen, RatchetPhase.PREPARED)
        writeAndVerifyStateFileLocked(
            dir = dir,
            targetFile = preparedFile,
            keyAlias = newKeyAlias,
            record = RatchetStateRecord(
                phase = RatchetPhase.PREPARED,
                keyEpoch = epoch,
                generation = gen,
                prevGeneration = current.generation,
                dataSha256 = null
            )
        )
        writeStepHookForTests?.invoke("R2_AFTER_PREPARED", preparedFile.name)

        // R3: تشفير وكتابة ومزامنة والتحقق الخلفي من ملف البيانات .dat
        val dataFile = dataFile(dir, epoch, gen)
        val dataSha256 = writeAndVerifyDataFileLocked(
            dir = dir,
            targetFile = dataFile,
            keyAlias = newKeyAlias,
            payload = nextPayload
        )
        writeStepHookForTests?.invoke("R3_AFTER_DATA_WRITE", dataFile.name)

        // R4: نقطة الالتزام — كتابة ومزامنة والتحقق من s2_committed مربوطاً بـ dataSha256
        val committedFile = stateFile(dir, epoch, gen, RatchetPhase.COMMITTED)
        writeAndVerifyStateFileLocked(
            dir = dir,
            targetFile = committedFile,
            keyAlias = newKeyAlias,
            record = RatchetStateRecord(
                phase = RatchetPhase.COMMITTED,
                keyEpoch = epoch,
                generation = gen,
                prevGeneration = current.generation,
                dataSha256 = dataSha256
            )
        )
        writeStepHookForTests?.invoke("R4_AFTER_COMMITTED", committedFile.name)

        // R5: كتابة s3_cleanup_pending
        val cleanupFile = stateFile(dir, epoch, gen, RatchetPhase.CLEANUP_PENDING)
        writeAndVerifyStateFileLocked(
            dir = dir,
            targetFile = cleanupFile,
            keyAlias = newKeyAlias,
            record = RatchetStateRecord(
                phase = RatchetPhase.CLEANUP_PENDING,
                keyEpoch = epoch,
                generation = gen,
                prevGeneration = current.generation,
                dataSha256 = dataSha256
            )
        )
        writeStepHookForTests?.invoke("R5_AFTER_CLEANUP_PENDING", cleanupFile.name)

        // R6: تدمير المفتاح السابق (نقطة اللاعودة لمنع التراجع)
        for (oldAlias in previousKeyAliases) {
            val deleted = cryptoProvider.deleteKeyAlias(oldAlias)
            if (!deleted || cryptoProvider.containsKeyAlias(oldAlias)) {
                throw VerifierCryptoException("تعذر حذف مفتاح الجيل السابق من AndroidKeyStore.")
            }
        }
        writeStepHookForTests?.invoke("R6_AFTER_OLD_KEY_DELETE", newKeyAlias)

        // R7: تنظيف ملفات الأجيال السابقة وملفات الحالة المرحلية (s1_prepared, s3_cleanup_pending)
        cleanupStaleArtifactsAfterCommitLocked(
            appContext = appContext,
            committedEpoch = epoch,
            committedGen = gen
        )
        writeStepHookForTests?.invoke("R7_AFTER_CLEANUP", dataFile.name)
    }

    private fun writeAndVerifyDataFileLocked(
        dir: File,
        targetFile: File,
        keyAlias: String,
        payload: VerifierStorePayload
    ): String {
        val plainBytes = encodePayloadV3(payload).toString().toByteArray(Charsets.UTF_8)
        val aad = dataAad(payload.keyEpoch, payload.generation, targetFile.name)
        val sealedBytes = cryptoProvider.sealForKey(
            keyAlias = keyAlias,
            plaintext = plainBytes,
            associatedData = aad,
            createIfMissing = false
        )
        val expectedSha = sha256Hex(sealedBytes)
        writeDurableNewFileLocked(dir, targetFile, sealedBytes)

        // التحقق الخلفي بعد الكتابة والترقية
        val readBytes = targetFile.readBytes()
        if (!sha256Hex(readBytes).equals(expectedSha, ignoreCase = true)) {
            throw VerifierCryptoException("عدم تطابق بصمة ملف البيانات بعد كتابته.")
        }
        val readPlain = cryptoProvider.unsealForKey(keyAlias, readBytes, aad)
        val verified = decodePayloadV3(JSONObject(String(readPlain, Charsets.UTF_8)))
        if (verified.keyEpoch != payload.keyEpoch || verified.generation != payload.generation) {
            throw IOException("عدم تطابق إحداثيات الجيل بعد كتابة مخزن التحقق.")
        }
        return expectedSha
    }

    private fun writeAndVerifyStateFileLocked(
        dir: File,
        targetFile: File,
        keyAlias: String,
        record: RatchetStateRecord
    ) {
        val json = JSONObject().apply {
            put("formatVersion", PAYLOAD_FORMAT_VERSION_V3)
            put("phase", record.phase.name)
            put("keyEpoch", record.keyEpoch)
            put("generation", record.generation)
            put("prevGeneration", record.prevGeneration)
            put("dataSha256", record.dataSha256 ?: JSONObject.NULL)
        }
        val aad = stateAad(record.phase, record.keyEpoch, record.generation, targetFile.name)
        val sealedBytes = cryptoProvider.sealForKey(
            keyAlias = keyAlias,
            plaintext = json.toString().toByteArray(Charsets.UTF_8),
            associatedData = aad,
            createIfMissing = false
        )
        writeDurableNewFileLocked(dir, targetFile, sealedBytes)
        readAndVerifyStateFileLocked(
            file = targetFile,
            keyAlias = keyAlias,
            expectedPhase = record.phase,
            expectedEpoch = record.keyEpoch,
            expectedGen = record.generation
        )
    }

    private fun readAndVerifyStateFileLocked(
        file: File,
        keyAlias: String,
        expectedPhase: RatchetPhase,
        expectedEpoch: Long,
        expectedGen: Long
    ): RatchetStateRecord {
        val sealedBytes = file.readBytes()
        val aad = stateAad(expectedPhase, expectedEpoch, expectedGen, file.name)
        val plain = cryptoProvider.unsealForKey(keyAlias, sealedBytes, aad)
        val obj = JSONObject(String(plain, Charsets.UTF_8))
        val version = obj.optInt("formatVersion", -1)
        if (version != PAYLOAD_FORMAT_VERSION_V3) {
            throw VerifierCryptoException("إصدار سجل حالة Ratchet غير صالح.")
        }
        val phase = RatchetPhase.valueOf(obj.getString("phase"))
        val epoch = obj.getLong("keyEpoch")
        val gen = obj.getLong("generation")
        val prevGen = obj.optLong("prevGeneration", 0L)
        val dataSha = if (obj.isNull("dataSha256")) null else obj.optString("dataSha256").takeIf { it.isNotBlank() }
        if (phase != expectedPhase || epoch != expectedEpoch || gen != expectedGen) {
            throw VerifierCryptoException("عدم تطابق محتوى سجل حالة Ratchet مع الملف.")
        }
        return RatchetStateRecord(phase, epoch, gen, prevGen, dataSha)
    }

    private fun writeDurableNewFileLocked(dir: File, destinationNewFile: File, content: ByteArray) {
        val tempFile = File(dir, "${destinationNewFile.name}.tmp")
        if (tempFile.exists() && !tempFile.delete()) {
            throw IOException("تعذر تهيئة الملف المؤقت لمخزن التحقق.")
        }
        FileOutputStream(tempFile).use { out ->
            out.write(content)
            out.flush()
            out.fd.sync()
        }
        promoteNewGenerationFile(tempFile, destinationNewFile)
        syncDirectoryIfSupported(dir)
    }

    private fun cleanupStaleArtifactsAfterCommitLocked(
        appContext: Context,
        committedEpoch: Long,
        committedGen: Long
    ) {
        val dir = appContext.filesDir
        val keepDataName = dataFile(dir, committedEpoch, committedGen).name
        val keepCommittedName = stateFile(dir, committedEpoch, committedGen, RatchetPhase.COMMITTED).name
        dir.listFiles()
            ?.filter { file ->
                file.isFile && (
                    (file.name.startsWith(FILE_V3_PREFIX) && file.name != keepDataName && file.name != keepCommittedName) ||
                        file.name.startsWith(LEGACY_V2_FILE_PREFIX)
                    )
            }
            ?.forEach { stale -> runCatching { stale.delete() } }
        syncDirectoryIfSupported(dir)
    }

    private fun promoteNewGenerationFile(sourceTmp: File, destinationNewGen: File) {
        if (!sourceTmp.exists() || sourceTmp.length() <= 0L) {
            throw IOException("الملف المؤقت لمخزن التحقق مفقود أو فارغ.")
        }
        if (apiLevelProvider() >= Build.VERSION_CODES.O) {
            try {
                Files.move(
                    sourceTmp.toPath(),
                    destinationNewGen.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
                return
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    sourceTmp.toPath(),
                    destinationNewGen.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
                return
            }
        }
        // على API 24-25: اسم الملف الجيلي جديد تماماً ولا يُحذف أي جيل سابق قبل التحقق والالتزام
        if (destinationNewGen.exists()) {
            throw IOException("تصادم في اسم ملف جيل مخزن التحقق على API < 26.")
        }
        if (!sourceTmp.renameTo(destinationNewGen)) {
            runCatching { sourceTmp.delete() }
            throw IOException("فشل ترقية ملف جيل مخزن التحقق على API < 26.")
        }
    }

    private fun syncDirectoryIfSupported(dir: File): Boolean {
        if (apiLevelProvider() < Build.VERSION_CODES.O) return false
        return runCatching {
            FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { ch ->
                ch.force(true)
            }
            true
        }.getOrDefault(false)
    }

    private fun purgeLegacyPlaintextArtifacts(appContext: Context) {
        runCatching {
            val legacyFile = File(appContext.filesDir, LEGACY_PLAINTEXT_FILE)
            if (legacyFile.exists()) legacyFile.delete()
            val legacyTmp = File(appContext.filesDir, "$LEGACY_PLAINTEXT_FILE.tmp")
            if (legacyTmp.exists()) legacyTmp.delete()
        }
        runCatching {
            appContext.getSharedPreferences(LEGACY_PLAINTEXT_PREFS, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        }
    }

    internal fun formatKeyAlias(epoch: Long, generation: Long): String =
        "${KEY_V3_PREFIX}e${epoch}_g${generation}"

    private fun parseKeyAlias(alias: String): KeyCoord? {
        val m = KEY_ALIAS_REGEX.matchEntire(alias) ?: return null
        val epoch = m.groupValues[1].toLongOrNull() ?: return null
        val gen = m.groupValues[2].toLongOrNull() ?: return null
        return KeyCoord(epoch, gen, alias)
    }

    private fun parseV3CoordFromFileName(name: String): Pair<Long, Long>? {
        val m = V3_ANY_COORD_REGEX.matchEntire(name) ?: return null
        val epoch = m.groupValues[1].toLongOrNull() ?: return null
        val gen = m.groupValues[2].toLongOrNull() ?: return null
        return epoch to gen
    }

    private fun parseLegacyV2Gen(name: String): Long? {
        if (!name.startsWith(LEGACY_V2_FILE_PREFIX) || name.endsWith(".tmp")) return null
        return name.removePrefix(LEGACY_V2_FILE_PREFIX).toLongOrNull()
    }

    private fun dataFile(dir: File, epoch: Long, generation: Long): File =
        File(dir, "${FILE_V3_PREFIX}e${epoch}.g${generation}$SUFFIX_DATA")

    private fun stateFile(dir: File, epoch: Long, generation: Long, phase: RatchetPhase): File {
        val suffix = when (phase) {
            RatchetPhase.PREPARED -> SUFFIX_S1_PREPARED
            RatchetPhase.COMMITTED -> SUFFIX_S2_COMMITTED
            RatchetPhase.CLEANUP_PENDING -> SUFFIX_S3_CLEANUP_PENDING
        }
        return File(dir, "${FILE_V3_PREFIX}e${epoch}.g${generation}$suffix")
    }

    private fun dataAad(epoch: Long, generation: Long, fileName: String): ByteArray =
        "v=3|type=DATA|epoch=$epoch|gen=$generation|file=$fileName".toByteArray(Charsets.UTF_8)

    private fun stateAad(phase: RatchetPhase, epoch: Long, generation: Long, fileName: String): ByteArray =
        "v=3|type=STATE|phase=${phase.name}|epoch=$epoch|gen=$generation|file=$fileName".toByteArray(Charsets.UTF_8)

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(bytes).joinToString("") { b -> "%02x".format(b) }
    }

    private fun encodePayloadV3(payload: VerifierStorePayload): JSONObject =
        JSONObject().apply {
            put("formatVersion", PAYLOAD_FORMAT_VERSION_V3)
            put("keyEpoch", payload.keyEpoch)
            put("generation", payload.generation)
            put("prevGeneration", payload.prevGeneration)
            put("activeStoreId", payload.activeStoreId ?: JSONObject.NULL)
            put(
                "owners",
                JSONArray().apply {
                    payload.owners.forEach { item ->
                        put(
                            JSONObject().apply {
                                put("storeId", item.storeId)
                                put("ownerUserId", item.ownerUserId)
                                put("ownerFullName", item.ownerFullName)
                                put("ownerUsername", item.ownerUsername)
                                put("pinHash", item.pinHash)
                                put("pinSalt", item.pinSalt)
                                put("isRevoked", item.isRevoked)
                                put("revokedAt", item.revokedAt ?: JSONObject.NULL)
                                put("updatedAt", item.updatedAt)
                            }
                        )
                    }
                }
            )
            put(
                "throttleByStore",
                JSONObject().apply {
                    payload.throttleByStore.forEach { (sid, state) ->
                        put(
                            sid,
                            JSONObject().apply {
                                put("failedAttempts", state.failedAttempts)
                                put("lockedUntilEpochMs", state.lockedUntilEpochMs)
                            }
                        )
                    }
                }
            )
        }

    private fun decodePayloadV3(root: JSONObject): VerifierStorePayload {
        val version = root.optInt("formatVersion", -1)
        if (version != PAYLOAD_FORMAT_VERSION_V3) {
            throw VerifierCryptoException("إصدار محتوى مخزن التحقق (v3) غير متطابق.")
        }
        val keyEpoch = root.getLong("keyEpoch")
        val generation = root.getLong("generation")
        val prevGeneration = root.optLong("prevGeneration", 0L)
        return decodeCommonFields(root, keyEpoch, generation, prevGeneration)
    }

    private fun decodeLegacyPayloadV2(root: JSONObject): VerifierStorePayload {
        val version = root.optInt("formatVersion", -1)
        if (version != PAYLOAD_FORMAT_VERSION_V2) {
            throw VerifierCryptoException("إصدار محتوى مخزن التحقق (v2) غير متطابق.")
        }
        val generation = root.getLong("generation")
        return decodeCommonFields(root, keyEpoch = 1L, generation = generation, prevGeneration = (generation - 1L).coerceAtLeast(0L))
    }

    private fun decodeCommonFields(
        root: JSONObject,
        keyEpoch: Long,
        generation: Long,
        prevGeneration: Long
    ): VerifierStorePayload {
        val activeStoreId = if (root.isNull("activeStoreId")) null else root.optString("activeStoreId").takeIf { it.isNotBlank() }
        val ownersArr = root.getJSONArray("owners")
        val owners = buildList {
            for (i in 0 until ownersArr.length()) {
                val obj = ownersArr.getJSONObject(i)
                val storeId = obj.getString("storeId")
                val ownerUserId = obj.getString("ownerUserId")
                val isRevoked = obj.optBoolean("isRevoked", false)
                val pinHash = obj.optString("pinHash", "")
                val pinSalt = obj.optString("pinSalt", "")
                if (storeId.isNotBlank() && ownerUserId.isNotBlank()) {
                    add(
                        OwnerRecoveryCredential(
                            storeId = storeId,
                            ownerUserId = ownerUserId,
                            ownerFullName = obj.optString("ownerFullName", "المالك"),
                            ownerUsername = obj.optString("ownerUsername", "owner"),
                            pinHash = pinHash,
                            pinSalt = pinSalt,
                            isRevoked = isRevoked,
                            revokedAt = if (obj.isNull("revokedAt")) null else obj.optLong("revokedAt"),
                            updatedAt = obj.optLong("updatedAt", 0L)
                        )
                    )
                }
            }
        }
        val throttleObj = root.optJSONObject("throttleByStore")
        val throttleMap = buildMap {
            if (throttleObj != null) {
                val keys = throttleObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val t = throttleObj.getJSONObject(key)
                    put(
                        key,
                        StorePinThrottleState(
                            failedAttempts = t.optInt("failedAttempts", 0),
                            lockedUntilEpochMs = t.optLong("lockedUntilEpochMs", 0L)
                        )
                    )
                }
            }
        }
        return VerifierStorePayload(
            keyEpoch = keyEpoch,
            generation = generation,
            prevGeneration = prevGeneration,
            activeStoreId = activeStoreId,
            owners = owners,
            throttleByStore = throttleMap
        )
    }
}
