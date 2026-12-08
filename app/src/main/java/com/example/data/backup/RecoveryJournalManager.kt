package com.example.data.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import com.example.core.security.PinHasher
import com.example.data.local.database.DatabaseMigrations
import com.example.data.local.database.InventorySchemaTriggers
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/**
 * مراحل سجل الاستعادة الدائم (Durable Recovery Journal — Phase 7.1-C.8 / C.8-R1):
 * يُكتب ويُزامن على القرص بأجيال متتابعة (`<dbName>.recovery_journal.gen.<N>`)
 * مع رقم جيل متزايد وبصمة سلامة (`entryChecksumSha256`)، دون حذف آخر نسخة صالحة أبداً
 * قبل كتابة النسخة الجديدة والتحقق منها بالكامل.
 */
enum class RecoveryJournalState {
    PREPARED,
    ORIGINAL_SECURED,
    STAGE_INSTALLED,
    STAGE_OPENED,
    STAGE_VERIFIED,
    RESTORE_COMMITTED,
    CRITICAL_RECOVERY_UNVERIFIED
}

data class RecoveryJournalEntry(
    val state: RecoveryJournalState,
    val liveDbFileName: String,
    val storeId: String? = null,
    val generation: Long = 1L,
    val rollbackFileName: String? = null,
    val rollbackFileSizeBytes: Long? = null,
    val rollbackFileSha256: String? = null,
    val stageDbFileName: String? = null,
    val stageDbFileSizeBytes: Long? = null,
    val stageDbFileSha256: String? = null,
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
    val directorySyncSupported: Boolean = false,
    val entryChecksumSha256: String? = null,
    val notes: String? = null
)

data class SqliteFileVerificationResult(
    val isValid: Boolean,
    val failureReason: String? = null
)

internal data class SqliteIdentitySnapshot(
    val activeStoreIds: Set<String>,
    val activeOwnerUserIdsByStore: Map<String, Set<String>>
)

data class StartupRecoveryAssessment(
    val isRecoveryUnverified: Boolean,
    val journalEntry: RecoveryJournalEntry? = null,
    val orphanRollbackFiles: List<File> = emptyList(),
    val rollbackIntegrityValid: Boolean = false,
    val rollbackIntegrityError: String? = null,
    val verifiedRollbackFile: File? = null,
    val reason: String? = null
)

internal data class StartupPresenceSnapshot(
    val hasJournalFiles: Boolean,
    val journalEntry: RecoveryJournalEntry?,
    val orphanRollbackFiles: List<File>,
    val hasLiveDbOrSidecars: Boolean,
    val clearlyUnverified: Boolean,
    val prelimReason: String?
)

object RecoveryJournalManager {

    private const val LEGACY_JOURNAL_SUFFIX = ".recovery_journal"
    private const val GEN_JOURNAL_INFIX = ".recovery_journal.gen."
    private const val JOURNAL_FORMAT_VERSION = 2
    private const val SQLITE_HEADER_MIN_BYTES = 100L
    private val SQLITE_MAGIC_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    /**
     * يُحقن في الاختبارات فقط لاختبار مسار API 24–25 الحقيقي ومراحل الانقطاع بدقة.
     */
    @Volatile
    internal var apiLevelProvider: () -> Int = { Build.VERSION.SDK_INT }

    /**
     * نقطة حقن اختبارية لمحاكاة انقطاع التنفيذ بعد خطوات كتابة اليومية (null في الإنتاج).
     * القيم المتاحة للخطوات: "AFTER_TEMP_WRITE", "AFTER_TEMP_SYNC", "AFTER_PROMOTE", "AFTER_VERIFY"
     */
    @Volatile
    internal var writeStepHookForTests: ((step: String, targetFile: File) -> Unit)? = null

    internal fun resetTestHooks() {
        apiLevelProvider = { Build.VERSION.SDK_INT }
        writeStepHookForTests = null
    }

    fun journalFileFor(context: Context, dbName: String): File {
        val liveDbFile = context.applicationContext.getDatabasePath(dbName)
        return journalFileFor(liveDbFile)
    }

    fun journalFileFor(liveDbFile: File): File {
        val parent = liveDbFile.parentFile ?: File(".")
        return listGenerationJournalFiles(liveDbFile).firstOrNull()
            ?: File(parent, "${liveDbFile.name}$LEGACY_JOURNAL_SUFFIX")
    }

    fun listGenerationJournalFiles(liveDbFile: File): List<File> {
        val parent = liveDbFile.parentFile ?: return emptyList()
        val prefix = "${liveDbFile.name}$GEN_JOURNAL_INFIX"
        return parent.listFiles()
            ?.filter { it.isFile && it.name.startsWith(prefix) && !it.name.endsWith(".tmp") }
            ?.sortedByDescending { parseGenerationNumber(it.name, prefix) ?: -1L }
            .orEmpty()
    }

    fun findRollbackFilesFor(liveDbFile: File, includeZeroByte: Boolean = true): List<File> {
        val parent = liveDbFile.parentFile ?: return emptyList()
        return parent.listFiles()
            ?.filter {
                it.isFile &&
                    it.name.startsWith("${liveDbFile.name}.rollback_") &&
                    !it.name.endsWith(".tmp") &&
                    !it.name.endsWith("-wal") &&
                    !it.name.endsWith("-shm") &&
                    !it.name.endsWith("-journal") &&
                    (includeZeroByte || it.length() > 0L)
            }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }

    /**
     * فحص خفيف جداً ومتزامن يُستخدم في `DatabaseHolder.init` دون فتح SQLite أو حساب SHA-256 أو نسخ ملفات:
     * يكشف وجود يومية استعادة أو بقايا تراجع يتيمة (بما في ذلك ملفات 0 بايت) أو ملفات القاعدة الحية.
     */
    internal fun inspectStartupPresenceLight(liveDbFile: File): StartupPresenceSnapshot {
        val parentDir = liveDbFile.parentFile
        val orphanRollbacks = findRollbackFilesFor(liveDbFile, includeZeroByte = true)
        val genFiles = listGenerationJournalFiles(liveDbFile)
        val legacyJournalFile = File(parentDir ?: File("."), "${liveDbFile.name}$LEGACY_JOURNAL_SUFFIX")
        val hasJournalFiles = genFiles.isNotEmpty() || legacyJournalFile.exists()

        val walFile = File("${liveDbFile.path}-wal")
        val shmFile = File("${liveDbFile.path}-shm")
        val sqliteJournal = File("${liveDbFile.path}-journal")
        val hasLiveDbOrSidecars = liveDbFile.exists() || walFile.exists() || shmFile.exists() || sqliteJournal.exists()

        if (hasJournalFiles) {
            val parsed = readJournalOrNull(liveDbFile)
            if (parsed == null) {
                return StartupPresenceSnapshot(
                    hasJournalFiles = true,
                    journalEntry = null,
                    orphanRollbackFiles = orphanRollbacks,
                    hasLiveDbOrSidecars = hasLiveDbOrSidecars,
                    clearlyUnverified = true,
                    prelimReason = "تم اكتشاف ملف سجل استعادة تالف أو غير مقروء عند الإقلاع."
                )
            }
            val newestGenNumber = genFiles.firstOrNull()?.let {
                parseGenerationNumber(it.name, "${liveDbFile.name}$GEN_JOURNAL_INFIX")
            }
            val newerCorruptedGen = newestGenNumber != null && newestGenNumber > parsed.generation
            if (parsed.state != RecoveryJournalState.RESTORE_COMMITTED || newerCorruptedGen) {
                return StartupPresenceSnapshot(
                    hasJournalFiles = true,
                    journalEntry = parsed,
                    orphanRollbackFiles = orphanRollbacks,
                    hasLiveDbOrSidecars = hasLiveDbOrSidecars,
                    clearlyUnverified = true,
                    prelimReason = if (newerCorruptedGen) {
                        "تم اكتشاف جيل سجل استعادة أحدث غير مكتمل أو تالف (gen=$newestGenNumber) عند الإقلاع."
                    } else {
                        "تم اكتشاف عملية استعادة غير مكتملة في سجل الاستعادة الدائم عند المرحلة (${parsed.state})."
                    }
                )
            }
            return StartupPresenceSnapshot(
                hasJournalFiles = true,
                journalEntry = parsed,
                orphanRollbackFiles = orphanRollbacks,
                hasLiveDbOrSidecars = hasLiveDbOrSidecars,
                clearlyUnverified = !liveDbFile.exists() || liveDbFile.length() < SQLITE_HEADER_MIN_BYTES,
                prelimReason = if (!liveDbFile.exists() || liveDbFile.length() < SQLITE_HEADER_MIN_BYTES) {
                    "سجل الاستعادة يشير إلى RESTORE_COMMITTED لكن ملف القاعدة الحية مفقود أو فارغ."
                } else {
                    null
                }
            )
        }

        val rollbackWithMissingLive = orphanRollbacks.isNotEmpty() &&
            (!liveDbFile.exists() || liveDbFile.length() < SQLITE_HEADER_MIN_BYTES)
        return StartupPresenceSnapshot(
            hasJournalFiles = false,
            journalEntry = null,
            orphanRollbackFiles = orphanRollbacks,
            hasLiveDbOrSidecars = hasLiveDbOrSidecars,
            clearlyUnverified = rollbackWithMissingLive,
            prelimReason = if (rollbackWithMissingLive) {
                "تم اكتشاف ملف تراجع يتيم بينما القاعدة الحية مفقودة أو غير صالحة."
            } else {
                null
            }
        )
    }

    /**
     * يكتب أو يحدّث سجل الاستعادة الدائم بنظام الأجيال المستقلة المتوافق مع API 24–36:
     * 1. يحدد رقم الجيل التالي (`nextGen = latestValidGen + 1`).
     * 2. يحسب `entryChecksumSha256` ويكتب السجل إلى ملف مؤقت `<dbName>.recovery_journal.gen.<nextGen>.tmp` في نفس المجلد.
     * 3. ينفّذ `flush()` و `fd.sync()` على الملف المؤقت قبل اعتباره صالحاً.
     * 4. يرقّي الملف المؤقت إلى `<dbName>.recovery_journal.gen.<nextGen>` **دون حذف أي جيل سابق صالح أبداً**
     *    (لا `destination.delete()` على API 24–25، ولا fallback إلى `writeText` غير المتزامن).
     * 5. يزامن مجلد قواعد البيانات حيث تدعمه البيئة (`API 26+` عبر `FileChannel.open(dir, READ).force(true)`؛
     *    وعلى Android 7.0/7.1 API 24–25 لا يدعم JDK/Android POSIX dir-fsync بدون JNI، فيُسجّل
     *    `directorySyncSupported = false` بصدق مع الاعتماد على عدم حذف الجيل السابق لضمان الاسترداد).
     * 6. يعيد قراءة الجيل الجديد ويتحقق من `entryChecksumSha256` و`generation` و`state` و`liveDbFileName`.
     * 7. يحتفظ دائماً بالجيل الحالي والسابق (`nextGen` و`nextGen - 1`) ويحذف الأقدم فقط بعد نجاح التحقق.
     */
    @Throws(IOException::class)
    fun writeAndVerifyJournal(
        liveDbFile: File,
        state: RecoveryJournalState,
        rollbackFile: File? = null,
        stageDbFile: File? = null,
        computeSha256: Boolean = false,
        notes: String? = null,
        storeId: String? = null
    ): RecoveryJournalEntry {
        val parentDir = liveDbFile.parentFile
            ?: throw IOException("تعذر تحديد مجلد قاعدة البيانات لكتابة سجل الاستعادة الدائم: ${liveDbFile.path}")
        if (!parentDir.exists() && !parentDir.mkdirs()) {
            throw IOException("تعذر إنشاء مجلد قاعدة البيانات لكتابة سجل الاستعادة: ${parentDir.path}")
        }

        val previousValid = readJournalOrNull(liveDbFile)
        val existingMaxGen = maxOf(
            previousValid?.generation ?: 0L,
            listGenerationJournalFiles(liveDbFile)
                .mapNotNull { parseGenerationNumber(it.name, "${liveDbFile.name}$GEN_JOURNAL_INFIX") }
                .maxOrNull() ?: 0L
        )
        val nextGeneration = existingMaxGen + 1L

        val effectiveStoreId = storeId?.takeIf { it.isNotBlank() } ?: previousValid?.storeId
        val rollbackExists = rollbackFile != null && rollbackFile.exists() && rollbackFile.isFile && rollbackFile.length() > 0L
        val stageExists = stageDbFile != null && stageDbFile.exists() && stageDbFile.isFile && stageDbFile.length() > 0L

        // الاحتفاظ ببصمة وحجم rollback من الجيل السابق إذا لم يتغير اسم الملف ولم يُطلب إعادة الحساب
        val sameRollbackAsPrev = rollbackFile != null && previousValid?.rollbackFileName == rollbackFile.name
        val rollbackSize = when {
            rollbackExists -> rollbackFile!!.length()
            sameRollbackAsPrev -> previousValid?.rollbackFileSizeBytes
            else -> null
        }
        val rollbackHash = when {
            rollbackExists && computeSha256 -> computeFileSha256OrNull(rollbackFile!!)
            sameRollbackAsPrev && !previousValid?.rollbackFileSha256.isNullOrBlank() -> previousValid?.rollbackFileSha256
            rollbackExists -> computeFileSha256OrNull(rollbackFile!!)
            else -> null
        }

        val sameStageAsPrev = stageDbFile != null && previousValid?.stageDbFileName == stageDbFile.name
        val stageSize = when {
            stageExists -> stageDbFile!!.length()
            sameStageAsPrev -> previousValid?.stageDbFileSizeBytes
            else -> null
        }
        val stageHash = when {
            stageExists && computeSha256 -> computeFileSha256OrNull(stageDbFile!!)
            sameStageAsPrev && !previousValid?.stageDbFileSha256.isNullOrBlank() -> previousValid?.stageDbFileSha256
            else -> null
        }

        val dirSyncSupported = testOrSyncDirectory(parentDir)
        val now = System.currentTimeMillis()

        val unsignedEntry = RecoveryJournalEntry(
            state = state,
            liveDbFileName = liveDbFile.name,
            storeId = effectiveStoreId,
            generation = nextGeneration,
            rollbackFileName = rollbackFile?.name,
            rollbackFileSizeBytes = rollbackSize,
            rollbackFileSha256 = rollbackHash,
            stageDbFileName = stageDbFile?.name,
            stageDbFileSizeBytes = stageSize,
            stageDbFileSha256 = stageHash,
            updatedAtEpochMs = now,
            directorySyncSupported = dirSyncSupported,
            entryChecksumSha256 = null,
            notes = notes
        )
        val entryChecksum = computeEntryChecksum(unsignedEntry)
        val entry = unsignedEntry.copy(entryChecksumSha256 = entryChecksum)

        val genFile = File(parentDir, "${liveDbFile.name}$GEN_JOURNAL_INFIX$nextGeneration")
        val tempFile = File(parentDir, "${genFile.name}.tmp")
        if (tempFile.exists() && !tempFile.delete()) {
            throw IOException("تعذر تهيئة الملف المؤقت لجيل سجل الاستعادة: ${tempFile.name}")
        }

        val bytes = encodeEntry(entry).toString(2).toByteArray(Charsets.UTF_8)

        // 1 & 2: كتابة إلى الملف المؤقت في نفس المجلد + flush + fd.sync()
        FileOutputStream(tempFile).use { output ->
            output.write(bytes)
            output.flush()
            writeStepHookForTests?.invoke("AFTER_TEMP_WRITE", tempFile)
            output.fd.sync()
            writeStepHookForTests?.invoke("AFTER_TEMP_SYNC", tempFile)
        }

        // 3: ترقية إلى ملف جيل جديد مستقل بدون حذف أي جيل صالح سابق
        promoteNewGenerationJournal(tempFile, genFile)
        writeStepHookForTests?.invoke("AFTER_PROMOTE", genFile)

        // 4: مزامنة المجلد حيث تدعمها البيئة (API 26+)
        testOrSyncDirectory(parentDir)

        // 5: إعادة قراءة ملف الجيل الجديد والتحقق الصارم من البصمة والجيل والمرحلة
        val verified = readSingleJournalFileOrNull(genFile)
            ?: throw IOException("فشل التحقق من قراءة جيل سجل الاستعادة الجديد: ${genFile.name}")
        if (verified.generation != nextGeneration ||
            verified.state != state ||
            verified.liveDbFileName != liveDbFile.name ||
            verified.entryChecksumSha256 != entryChecksum
        ) {
            throw IOException(
                "عدم تطابق في سجل الاستعادة الدائم بعد كتابته: المتوقع (gen=$nextGeneration, $state, ${liveDbFile.name})."
            )
        }
        writeStepHookForTests?.invoke("AFTER_VERIFY", genFile)

        // 6: الاحتفاظ بآخر جيلين صالحين (الحالي والسابق) وتنظيف الأجيال الأقدم والملف الإرثي القديم فقط بعد التحقق
        listGenerationJournalFiles(liveDbFile)
            .drop(2)
            .forEach { oldGen -> runCatching { oldGen.delete() } }

        val legacyFile = File(parentDir, "${liveDbFile.name}$LEGACY_JOURNAL_SUFFIX")
        if (legacyFile.exists()) {
            runCatching { legacyFile.delete() }
        }
        return verified
    }

    /**
     * يقرأ أحدث جيل صالح من سجلات الاستعادة الدائمة، مع التحقق من `entryChecksumSha256`.
     * إذا وُجد ملف مؤقت `.tmp` أو جيل غير مكتمل، يُتجاهل تلقائياً ويُسترجع أحدث جيل صالح.
     */
    fun readJournalOrNull(liveDbFile: File): RecoveryJournalEntry? {
        val genFiles = listGenerationJournalFiles(liveDbFile)
        for (file in genFiles) {
            val parsed = readSingleJournalFileOrNull(file)
            if (parsed != null) return parsed
        }
        val legacyFile = File(liveDbFile.parentFile ?: File("."), "${liveDbFile.name}$LEGACY_JOURNAL_SUFFIX")
        if (legacyFile.exists() && legacyFile.isFile && legacyFile.length() > 0L) {
            return readSingleJournalFileOrNull(legacyFile)
        }
        return null
    }

    fun clearJournalAfterVerifiedCommit(liveDbFile: File): Boolean {
        val parent = liveDbFile.parentFile ?: return true
        val genPrefix = "${liveDbFile.name}$GEN_JOURNAL_INFIX"
        val legacyName = "${liveDbFile.name}$LEGACY_JOURNAL_SUFFIX"
        var ok = true
        parent.listFiles()
            ?.filter { file ->
                file.isFile && (
                    file.name.startsWith(genPrefix) ||
                        file.name == legacyName ||
                        file.name == "$legacyName.tmp"
                    )
            }
            ?.forEach { target ->
                if (!target.delete()) ok = false
            }
        testOrSyncDirectory(parent)
        return ok
    }

    /**
     * التحقق الشامل من ملف SQLite مستقل عبر نسخة عمل معزولة (Isolated Scratch Copy) دون تعديل الملف الأصلي
     * أو ملفات `-wal`/`-shm` الأصلية إطلاقاً (Phase 7.1-C.8-R2):
     * 1) وجود الملف وحجمه >= 100 بايت وترويسة SQLite السحرية (`SQLite format 3\0`).
     * 2) تطابق الحجم وSHA-256 المسجلين إن وُجدا.
     * 3) نسخ الملف الأصلي (وملف `-wal` عند `includeLiveWal = true`) إلى ملف مؤقت معزول، وفتحه `OPEN_READWRITE`
     *    لتنفيذ replay و`PRAGMA wal_checkpoint(TRUNCATE)` وفحص `PRAGMA foreign_key_check` و`PRAGMA integrity_check`.
     * 4) التحقق من `PRAGMA user_version` (دعم الترقية القانونية V1/V2 -> V3 عند `allowLegacySchemaVersion = true`)
     *    ووجود الجداول الأساسية والـ 16 Trigger المطلوبة.
     */
    fun verifyStandaloneSqliteDatabaseFile(
        dbFile: File,
        expectedSizeBytes: Long? = null,
        expectedSha256: String? = null,
        requireAllTriggers: Boolean = true,
        includeLiveWal: Boolean = false,
        allowLegacySchemaVersion: Boolean = false
    ): SqliteFileVerificationResult {
        if (!dbFile.exists() || !dbFile.isFile) {
            return SqliteFileVerificationResult(false, "ملف قاعدة البيانات غير موجود: ${dbFile.name}")
        }
        val actualSize = dbFile.length()
        if (actualSize < SQLITE_HEADER_MIN_BYTES) {
            return SqliteFileVerificationResult(false, "ملف قاعدة البيانات فارغ أو أصغر من الحد الأدنى لترويسة SQLite ($actualSize بايت).")
        }
        if (expectedSizeBytes != null && expectedSizeBytes > 0L && actualSize != expectedSizeBytes) {
            return SqliteFileVerificationResult(
                false,
                "عدم تطابق حجم الملف (${dbFile.name}): المتوقع $expectedSizeBytes بايت والفعلي $actualSize بايت."
            )
        }
        if (!hasValidSqliteHeader(dbFile)) {
            return SqliteFileVerificationResult(false, "ترويسة ملف SQLite غير صالحة (${dbFile.name}).")
        }
        if (!expectedSha256.isNullOrBlank()) {
            val actualHash = computeFileSha256OrNull(dbFile)
            if (actualHash == null || !actualHash.equals(expectedSha256, ignoreCase = true)) {
                return SqliteFileVerificationResult(
                    false,
                    "عدم تطابق بصمة SHA-256 لملف الاستعادة (${dbFile.name}) مع البصمة المسجّلة في سجل التعافي."
                )
            }
        }

        val scratchDir = dbFile.parentFile ?: File(".")
        val scratchDbFile = File(scratchDir, ".verify_scratch_${System.currentTimeMillis()}_${System.nanoTime()}.db")
        val scratchWalFile = File("${scratchDbFile.path}-wal")
        val scratchShmFile = File("${scratchDbFile.path}-shm")
        val scratchJournalFile = File("${scratchDbFile.path}-journal")

        var sqliteDb: SQLiteDatabase? = null
        return try {
            copyBytesReadOnly(dbFile, scratchDbFile)
            var copiedWal = false
            if (includeLiveWal) {
                val sourceWal = File("${dbFile.path}-wal")
                if (sourceWal.exists() && sourceWal.isFile && sourceWal.length() > 0L) {
                    copyBytesReadOnly(sourceWal, scratchWalFile)
                    copiedWal = true
                }
            }

            sqliteDb = SQLiteDatabase.openDatabase(
                scratchDbFile.path,
                null,
                SQLiteDatabase.OPEN_READWRITE
            )

            if (copiedWal) {
                sqliteDb.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
                    if (!cursor.moveToFirst() || cursor.columnCount < 3) {
                        return SqliteFileVerificationResult(
                            false,
                            "فشل دمج سجل WAL في نسخة التحقق المعزولة للملف ${dbFile.name}."
                        )
                    }
                    val busy = cursor.getInt(0)
                    val logFrames = cursor.getInt(1)
                    val checkpointedFrames = cursor.getInt(2)
                    val walOk = busy == 0 && (
                        (logFrames == -1 && checkpointedFrames == -1) ||
                            (logFrames >= 0 && checkpointedFrames == logFrames)
                        )
                    if (!walOk) {
                        return SqliteFileVerificationResult(
                            false,
                            "فشل دمج إطارات WAL في نسخة التحقق المعزولة (${dbFile.name}): busy=$busy, log=$logFrames, checkpointed=$checkpointedFrames."
                        )
                    }
                }
            }

            sqliteDb.rawQuery("PRAGMA foreign_key_check", null).use { cursor ->
                if (cursor.moveToFirst()) {
                    val table = cursor.getString(0)
                    val rowId = cursor.getLong(1)
                    val parent = cursor.getString(2)
                    return SqliteFileVerificationResult(
                        false,
                        "انتهاك مفتاح أجنبي (FK violation) في ${dbFile.name}: الجدول $table صف $rowId مرجع $parent."
                    )
                }
            }

            sqliteDb.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                if (!cursor.moveToFirst() || cursor.count != 1 || !cursor.getString(0).equals("ok", ignoreCase = true)) {
                    val msg = if (cursor.count > 0 && cursor.moveToFirst()) cursor.getString(0) else "empty"
                    return SqliteFileVerificationResult(
                        false,
                        "فشل فحص سلامة SQLite (integrity_check=$msg) للملف ${dbFile.name}."
                    )
                }
            }

            val userVersion = sqliteDb.rawQuery("PRAGMA user_version", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }
            if (userVersion <= 0 || userVersion > DatabaseMigrations.CURRENT_VERSION) {
                return SqliteFileVerificationResult(
                    false,
                    "إصدار مخطط SQLite (user_version=$userVersion) غير صالح للملف ${dbFile.name}."
                )
            }
            if (!allowLegacySchemaVersion && userVersion != DatabaseMigrations.CURRENT_VERSION) {
                return SqliteFileVerificationResult(
                    false,
                    "إصدار مخطط SQLite (user_version=$userVersion) لا يطابق الإصدار الحالي (${DatabaseMigrations.CURRENT_VERSION}) للملف ${dbFile.name}."
                )
            }

            val presentTables = HashSet<String>()
            sqliteDb.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { cursor ->
                while (cursor.moveToNext()) {
                    presentTables.add(cursor.getString(0))
                }
            }
            val isCurrentSchema = userVersion == DatabaseMigrations.CURRENT_VERSION
            val hasCoreTables = "stores" in presentTables && "user_accounts" in presentTables &&
                (!isCurrentSchema || "stock_movements" in presentTables)
            if (!hasCoreTables) {
                return SqliteFileVerificationResult(
                    false,
                    "ملف قاعدة البيانات ${dbFile.name} لا يحتوي على الجداول الأساسية للنظام."
                )
            }
            sqliteDb.rawQuery("SELECT count(*) FROM stores", null).use { cursor ->
                if (!cursor.moveToFirst()) {
                    return SqliteFileVerificationResult(false, "تعذرت قراءة جدول stores في ${dbFile.name}.")
                }
            }

            if (requireAllTriggers && isCurrentSchema) {
                val presentTriggers = HashSet<String>()
                sqliteDb.rawQuery("SELECT name FROM sqlite_master WHERE type = 'trigger'", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        presentTriggers.add(cursor.getString(0))
                    }
                }
                val missingTriggers = InventorySchemaTriggers.ALL_TRIGGER_NAMES - presentTriggers
                if (missingTriggers.isNotEmpty()) {
                    return SqliteFileVerificationResult(
                        false,
                        "مشغّلات حماية ناقصة في ${dbFile.name}: ${missingTriggers.joinToString()}"
                    )
                }
            }

            SqliteFileVerificationResult(true)
        } catch (e: Exception) {
            SqliteFileVerificationResult(
                false,
                "ملف قاعدة البيانات ${dbFile.name} تالف أو غير قابل للفتح: ${e.message.orEmpty()}"
            )
        } finally {
            runCatching { sqliteDb?.close() }
            runCatching { scratchDbFile.delete() }
            runCatching { scratchWalFile.delete() }
            runCatching { scratchShmFile.delete() }
            runCatching { scratchJournalFile.delete() }
        }
    }

    /**
     * قراءة هويات المتجر والمالكين النشطين من ملف SQLite مغلق عبر نسخة معزولة دون تعديل الملف الأصلي.
     */
    internal fun readSqliteIdentitySnapshotOrNull(dbFile: File): SqliteIdentitySnapshot? {
        if (!hasValidSqliteHeader(dbFile)) return null
        val scratchDir = dbFile.parentFile ?: File(".")
        val scratchDbFile = File(scratchDir, ".id_scratch_${System.currentTimeMillis()}_${System.nanoTime()}.db")
        val scratchWalFile = File("${scratchDbFile.path}-wal")
        val scratchShmFile = File("${scratchDbFile.path}-shm")
        val scratchJournalFile = File("${scratchDbFile.path}-journal")

        var sqliteDb: SQLiteDatabase? = null
        return try {
            copyBytesReadOnly(dbFile, scratchDbFile)
            val sourceWal = File("${dbFile.path}-wal")
            if (sourceWal.exists() && sourceWal.isFile && sourceWal.length() > 0L) {
                copyBytesReadOnly(sourceWal, scratchWalFile)
            }
            sqliteDb = SQLiteDatabase.openDatabase(scratchDbFile.path, null, SQLiteDatabase.OPEN_READWRITE)
            val storeIds = LinkedHashSet<String>()
            sqliteDb.rawQuery("SELECT store_id FROM stores WHERE is_active = 1", null).use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    if (!id.isNullOrBlank()) storeIds.add(id)
                }
            }
            val ownersByStore = HashMap<String, MutableSet<String>>()
            sqliteDb.rawQuery(
                "SELECT store_id, user_id FROM user_accounts WHERE role = 'OWNER' AND is_active = 1",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val sid = c.getString(0)
                    val uid = c.getString(1)
                    if (!sid.isNullOrBlank() && !uid.isNullOrBlank()) {
                        ownersByStore.getOrPut(sid) { LinkedHashSet() }.add(uid)
                    }
                }
            }
            SqliteIdentitySnapshot(storeIds, ownersByStore)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { sqliteDb?.close() }
            runCatching { scratchDbFile.delete() }
            runCatching { scratchWalFile.delete() }
            runCatching { scratchShmFile.delete() }
            runCatching { scratchJournalFile.delete() }
        }
    }

    private fun copyBytesReadOnly(source: File, destination: File) {
        destination.parentFile?.mkdirs()
        if (destination.exists()) {
            destination.delete()
        }
        FileInputStream(source).use { input ->
            FileOutputStream(destination).use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
        }
    }

    fun hasValidSqliteHeader(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < SQLITE_HEADER_MIN_BYTES) return false
        return runCatching {
            val header = ByteArray(SQLITE_MAGIC_HEADER.size)
            FileInputStream(file).use { input ->
                var totalRead = 0
                while (totalRead < header.size) {
                    val r = input.read(header, totalRead, header.size - totalRead)
                    if (r < 0) return@use false
                    totalRead += r
                }
                true
            } && header.contentEquals(SQLITE_MAGIC_HEADER)
        }.getOrDefault(false)
    }

    /**
     * فحص الإقلاع (Startup Check) قبل فتح Room أو استدعاء `SmartGroceryDatabase.create`:
     * - يختار أحدث جيل سجل استعادة صالح.
     * - عند `RESTORE_COMMITTED`: يتحقق فعلياً من سلامة `liveDbFile` (الترويسة + integrity_check + foreign_key_check + 16 Trigger)
     *   قبل تنظيف آثار التعافي؛ أي فشل يبقي النظام في `isRecoveryUnverified = true` دون حذف اليومية أو ملف التراجع.
     * - عند أي حالة غير مكتملة: يفحص سلامة ملف التراجع (وجوده، حجمه، ترويسة SQLite، SHA-256، integrity_check، FK، الـ 16 Trigger)
     *   ويبقي `isRecoveryUnverified = true` دون حذف أي أثر.
     */
    fun inspectStartupRecoveryState(
        context: Context,
        dbName: String?,
        verifyLiveDbWithoutJournal: Boolean = true
    ): StartupRecoveryAssessment {
        if (dbName.isNullOrBlank()) {
            return StartupRecoveryAssessment(isRecoveryUnverified = false)
        }
        val liveDbFile = context.applicationContext.getDatabasePath(dbName)
        return inspectStartupRecoveryState(liveDbFile, verifyLiveDbWithoutJournal = verifyLiveDbWithoutJournal)
    }

    fun inspectStartupRecoveryState(
        liveDbFile: File,
        verifyLiveDbWithoutJournal: Boolean = true
    ): StartupRecoveryAssessment {
        val parentDir = liveDbFile.parentFile
        val orphanRollbacks = findRollbackFilesFor(liveDbFile, includeZeroByte = true)
        val genFiles = listGenerationJournalFiles(liveDbFile)
        val legacyJournalFile = File(parentDir ?: File("."), "${liveDbFile.name}$LEGACY_JOURNAL_SUFFIX")
        val hasAnyJournalFile = genFiles.isNotEmpty() || legacyJournalFile.exists()

        if (hasAnyJournalFile) {
            val parsed = readJournalOrNull(liveDbFile)
            if (parsed == null) {
                val rbEval = evaluateBestRollbackCandidate(parentDir, null, orphanRollbacks)
                return StartupRecoveryAssessment(
                    isRecoveryUnverified = true,
                    journalEntry = null,
                    orphanRollbackFiles = orphanRollbacks,
                    rollbackIntegrityValid = rbEval.first,
                    rollbackIntegrityError = rbEval.second,
                    verifiedRollbackFile = rbEval.third,
                    reason = "تم اكتشاف ملف سجل استعادة تالف أو غير مقروء عند الإقلاع."
                )
            }

            // إذا كان هناك ملف جيل أحدث من parsed ولكنه تالف (غير .tmp)، وparsed كان RESTORE_COMMITTED،
            // نعامل الحالة بحذر (Fail-Closed) كتعافٍ غير متحقق منه.
            val newestGenFile = genFiles.firstOrNull()
            val newestGenNumber = newestGenFile?.let {
                parseGenerationNumber(it.name, "${liveDbFile.name}$GEN_JOURNAL_INFIX")
            }
            val newerCorruptedGenExists = newestGenNumber != null && newestGenNumber > parsed.generation

            if (parsed.state != RecoveryJournalState.RESTORE_COMMITTED || newerCorruptedGenExists) {
                val rbEval = evaluateBestRollbackCandidate(parentDir, parsed, orphanRollbacks)
                return StartupRecoveryAssessment(
                    isRecoveryUnverified = true,
                    journalEntry = parsed,
                    orphanRollbackFiles = orphanRollbacks,
                    rollbackIntegrityValid = rbEval.first,
                    rollbackIntegrityError = rbEval.second,
                    verifiedRollbackFile = rbEval.third,
                    reason = if (newerCorruptedGenExists) {
                        "تم اكتشاف جيل سجل استعادة أحدث غير مكتمل أو تالف (gen=$newestGenNumber) عند الإقلاع."
                    } else {
                        "تم اكتشاف عملية استعادة غير مكتملة في سجل الاستعادة الدائم عند المرحلة (${parsed.state})."
                    }
                )
            }

            // حالة RESTORE_COMMITTED: يجب التحقق الفعلي الكامل من القاعدة الحية (بما يشمل WAL إن وجد) قبل تنظيف السجل!
            val liveCheck = verifyStandaloneSqliteDatabaseFile(
                dbFile = liveDbFile,
                requireAllTriggers = true,
                includeLiveWal = true,
                allowLegacySchemaVersion = false
            )
            if (liveCheck.isValid) {
                clearJournalAfterVerifiedCommit(liveDbFile)
            } else {
                val rbEval = evaluateBestRollbackCandidate(parentDir, parsed, orphanRollbacks)
                return StartupRecoveryAssessment(
                    isRecoveryUnverified = true,
                    journalEntry = parsed,
                    orphanRollbackFiles = orphanRollbacks,
                    rollbackIntegrityValid = rbEval.first,
                    rollbackIntegrityError = rbEval.second,
                    verifiedRollbackFile = rbEval.third,
                    reason = "سجل الاستعادة يشير إلى RESTORE_COMMITTED لكن فشل التحقق الفعلي من سلامة القاعدة الحية: ${liveCheck.failureReason.orEmpty()}"
                )
            }
        }

        // وجود ملف تراجع يتيم (بما في ذلك ملف 0 بايت) دون يومية: نتحقق من سلامة القاعدة الحية بالكامل
        if (orphanRollbacks.isNotEmpty()) {
            val liveCheck = verifyStandaloneSqliteDatabaseFile(
                dbFile = liveDbFile,
                requireAllTriggers = true,
                includeLiveWal = true,
                allowLegacySchemaVersion = true
            )
            if (!liveCheck.isValid) {
                val rbEval = evaluateBestRollbackCandidate(parentDir, null, orphanRollbacks)
                return StartupRecoveryAssessment(
                    isRecoveryUnverified = true,
                    journalEntry = null,
                    orphanRollbackFiles = orphanRollbacks,
                    rollbackIntegrityValid = rbEval.first,
                    rollbackIntegrityError = rbEval.second,
                    verifiedRollbackFile = rbEval.third,
                    reason = "تم اكتشاف ملف تراجع يتيم (${orphanRollbacks.first().name}) بينما القاعدة الحية مفقودة أو غير سليمة: ${liveCheck.failureReason.orEmpty()}"
                )
            }
        }

        // B4: عدم وجود يومية أو ملف تراجع ليس دليلاً على سلامة قاعدة البيانات الحية!
        // نتحقق من وجود ملفات sidecar يتيمة أو تلف صامت في liveDbFile قبل السماح لـ Room بالفتح.
        if (verifyLiveDbWithoutJournal) {
            val walFile = File("${liveDbFile.path}-wal")
            val shmFile = File("${liveDbFile.path}-shm")
            val sqliteJournalFile = File("${liveDbFile.path}-journal")
            val hasOrphanSidecars = !liveDbFile.exists() &&
                (walFile.exists() || shmFile.exists() || sqliteJournalFile.exists())
            if (hasOrphanSidecars) {
                return StartupRecoveryAssessment(
                    isRecoveryUnverified = true,
                    journalEntry = null,
                    orphanRollbackFiles = orphanRollbacks,
                    reason = "تم اكتشاف ملفات WAL/SHM/Journal يتيمة بدون ملف قاعدة البيانات الحية (${liveDbFile.name})."
                )
            }

            if (liveDbFile.exists()) {
                val liveCheck = verifyStandaloneSqliteDatabaseFile(
                    dbFile = liveDbFile,
                    requireAllTriggers = true,
                    includeLiveWal = true,
                    allowLegacySchemaVersion = true
                )
                if (!liveCheck.isValid) {
                    return StartupRecoveryAssessment(
                        isRecoveryUnverified = true,
                        journalEntry = null,
                        orphanRollbackFiles = orphanRollbacks,
                        reason = "تم اكتشاف تلف صامت في ملف قاعدة البيانات الحية عند الإقلاع: ${liveCheck.failureReason.orEmpty()}"
                    )
                }
            }
        }

        return StartupRecoveryAssessment(
            isRecoveryUnverified = false,
            journalEntry = null,
            orphanRollbackFiles = orphanRollbacks,
            reason = null
        )
    }

    private fun evaluateBestRollbackCandidate(
        parentDir: File?,
        journalEntry: RecoveryJournalEntry?,
        orphanRollbacks: List<File>
    ): Triple<Boolean, String?, File?> {
        val journalRollbackName = journalEntry?.rollbackFileName
        val journalRollbackFile = if (parentDir != null && !journalRollbackName.isNullOrBlank()) {
            File(parentDir, journalRollbackName)
        } else {
            null
        }
        val candidate = journalRollbackFile?.takeIf { it.exists() }
            ?: orphanRollbacks.firstOrNull { it.length() > 0L }
            ?: orphanRollbacks.firstOrNull()
            ?: return Triple(false, "ملف التراجع غير موجود على القرص.", null)

        val matchesJournalName = journalEntry?.rollbackFileName == candidate.name
        val check = verifyStandaloneSqliteDatabaseFile(
            dbFile = candidate,
            expectedSizeBytes = if (matchesJournalName) journalEntry?.rollbackFileSizeBytes else null,
            expectedSha256 = if (matchesJournalName) journalEntry?.rollbackFileSha256 else null,
            requireAllTriggers = true,
            includeLiveWal = false,
            allowLegacySchemaVersion = false
        )
        return if (check.isValid) {
            Triple(true, null, candidate)
        } else {
            Triple(false, check.failureReason, null)
        }
    }

    private fun promoteNewGenerationJournal(sourceTmp: File, destinationNewGen: File) {
        if (!sourceTmp.exists() || !sourceTmp.isFile || sourceTmp.length() <= 0L) {
            throw IOException("ملف سجل الاستعادة المؤقت مفقود أو فارغ: ${sourceTmp.name}")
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
        // على Android 7.0 / 7.1 (API 24-25):
        // وجهة الجيل الجديد اسم مستقل لم يكن موجوداً مسبقاً، لذلك لا يُحذف الجيل الصالح السابق إطلاقاً!
        // ولا يوجد أي fallback إلى writeText غير المتزامن.
        if (destinationNewGen.exists()) {
            throw IOException("تصادم في رقم جيل سجل الاستعادة على API < 26: ${destinationNewGen.name}")
        }
        if (!sourceTmp.renameTo(destinationNewGen)) {
            runCatching { sourceTmp.delete() }
            throw IOException("فشل ترقية ملف جيل سجل الاستعادة على API < 26 إلى: ${destinationNewGen.name}")
        }
    }

    private fun testOrSyncDirectory(dir: File): Boolean {
        if (apiLevelProvider() < Build.VERSION_CODES.O) {
            // Android 7.0/7.1 (API 24-25) لا يدعم FileChannel.open على مجلد لتنفيذ POSIX dir-fsync في طبقة Java
            return false
        }
        return try {
            FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { channel ->
                channel.force(true)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun computeFileSha256OrNull(file: File): String? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            digest.digest().joinToString("") { b -> "%02x".format(b) }
        }.getOrNull()
    }

    private fun readSingleJournalFileOrNull(file: File): RecoveryJournalEntry? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            val obj = JSONObject(raw)
            val decoded = decodeEntry(obj)
            val formatVersion = obj.optInt("formatVersion", 1)
            if (formatVersion >= JOURNAL_FORMAT_VERSION) {
                val storedChecksum = decoded.entryChecksumSha256
                if (storedChecksum.isNullOrBlank()) return null
                val expected = computeEntryChecksum(decoded.copy(entryChecksumSha256 = null))
                if (!storedChecksum.equals(expected, ignoreCase = true)) {
                    return null
                }
            }
            decoded
        }.getOrNull()
    }

    private fun parseGenerationNumber(fileName: String, prefix: String): Long? {
        if (!fileName.startsWith(prefix) || fileName.endsWith(".tmp")) return null
        return fileName.removePrefix(prefix).toLongOrNull()
    }

    private fun computeEntryChecksum(entry: RecoveryJournalEntry): String {
        val canonical = buildString {
            append("v=").append(JOURNAL_FORMAT_VERSION).append('|')
            append("gen=").append(entry.generation).append('|')
            append("state=").append(entry.state.name).append('|')
            append("live=").append(entry.liveDbFileName).append('|')
            append("store=").append(entry.storeId.orEmpty()).append('|')
            append("rbName=").append(entry.rollbackFileName.orEmpty()).append('|')
            append("rbSize=").append(entry.rollbackFileSizeBytes ?: -1L).append('|')
            append("rbSha=").append(entry.rollbackFileSha256.orEmpty()).append('|')
            append("stName=").append(entry.stageDbFileName.orEmpty()).append('|')
            append("stSize=").append(entry.stageDbFileSizeBytes ?: -1L).append('|')
            append("stSha=").append(entry.stageDbFileSha256.orEmpty()).append('|')
            append("ts=").append(entry.updatedAtEpochMs).append('|')
            append("dirSync=").append(entry.directorySyncSupported).append('|')
            append("notes=").append(entry.notes.orEmpty())
        }
        return PinHasher.sha256Hex(canonical)
    }

    private fun encodeEntry(entry: RecoveryJournalEntry): JSONObject =
        JSONObject().apply {
            put("formatVersion", JOURNAL_FORMAT_VERSION)
            put("generation", entry.generation)
            put("state", entry.state.name)
            put("liveDbFileName", entry.liveDbFileName)
            put("storeId", entry.storeId ?: JSONObject.NULL)
            put("rollbackFileName", entry.rollbackFileName ?: JSONObject.NULL)
            put("rollbackFileSizeBytes", entry.rollbackFileSizeBytes ?: JSONObject.NULL)
            put("rollbackFileSha256", entry.rollbackFileSha256 ?: JSONObject.NULL)
            put("stageDbFileName", entry.stageDbFileName ?: JSONObject.NULL)
            put("stageDbFileSizeBytes", entry.stageDbFileSizeBytes ?: JSONObject.NULL)
            put("stageDbFileSha256", entry.stageDbFileSha256 ?: JSONObject.NULL)
            put("updatedAtEpochMs", entry.updatedAtEpochMs)
            put("directorySyncSupported", entry.directorySyncSupported)
            put("entryChecksumSha256", entry.entryChecksumSha256 ?: JSONObject.NULL)
            put("notes", entry.notes ?: JSONObject.NULL)
        }

    private fun decodeEntry(obj: JSONObject): RecoveryJournalEntry {
        val stateName = obj.getString("state")
        val state = RecoveryJournalState.valueOf(stateName)
        val liveDbFileName = obj.getString("liveDbFileName")
        return RecoveryJournalEntry(
            state = state,
            liveDbFileName = liveDbFileName,
            storeId = if (obj.isNull("storeId")) null else obj.optString("storeId").takeIf { it.isNotBlank() },
            generation = obj.optLong("generation", 1L),
            rollbackFileName = if (obj.isNull("rollbackFileName")) null else obj.optString("rollbackFileName").takeIf { it.isNotBlank() },
            rollbackFileSizeBytes = if (obj.isNull("rollbackFileSizeBytes")) null else obj.optLong("rollbackFileSizeBytes"),
            rollbackFileSha256 = if (obj.isNull("rollbackFileSha256")) null else obj.optString("rollbackFileSha256").takeIf { it.isNotBlank() },
            stageDbFileName = if (obj.isNull("stageDbFileName")) null else obj.optString("stageDbFileName").takeIf { it.isNotBlank() },
            stageDbFileSizeBytes = if (obj.isNull("stageDbFileSizeBytes")) null else obj.optLong("stageDbFileSizeBytes"),
            stageDbFileSha256 = if (obj.isNull("stageDbFileSha256")) null else obj.optString("stageDbFileSha256").takeIf { it.isNotBlank() },
            updatedAtEpochMs = obj.optLong("updatedAtEpochMs", 0L),
            directorySyncSupported = obj.optBoolean("directorySyncSupported", false),
            entryChecksumSha256 = if (obj.isNull("entryChecksumSha256")) null else obj.optString("entryChecksumSha256").takeIf { it.isNotBlank() },
            notes = if (obj.isNull("notes")) null else obj.optString("notes").takeIf { it.isNotBlank() }
        )
    }
}
