package com.example.data.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.util.Log
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.InventorySchemaTriggers
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.BackupRecordEntity
import com.example.data.local.entity.StockBalanceEntity
import com.example.data.local.entity.UnitOfMeasureEntity
import com.example.data.local.entity.WarehouseEntity
import com.example.data.local.security.OobVerifierHealth
import com.example.data.local.security.OwnerRecoveryVerifierStore
import com.example.data.mapper.toDomain
import com.example.domain.inventory.WacCalculator
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.UserAccount
import java.io.File
import java.util.UUID
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * محرك الاستعادة المرحلية الذرية (Staged Atomic Restore Engine — Phase 7.1-C.4 / C.8 Hardened):
 *
 * مبادئ السلامة الإلزامية:
 * 1. لا يعطّل أي SQLite Trigger إطلاقاً، ولا ينفّذ DELETE أو DROP لتجاوز مشغّلات منع حذف الدفتر.
 * 2. يبني قاعدة بيانات مؤقتة مستقلة (Staging DB) بجميع الجداول الـ 17 والمفاتيح الأجنبية والفهارس والـ 16 Trigger.
 * 3. يملأ الجداول بترتيب FK صارم ويعيد تشغيل سطور `stock_movement_lines` بتسلسل `ledger_seq ASC`
 *    عبر المشغّلات الفعلية (`trg_sb_validate_insert` -> `trg_sml_validate_insert` -> `trg_sb_validate_update`).
 * 4. يفحص `PRAGMA foreign_key_check` و `PRAGMA integrity_check` ووجود جميع الـ 16 Trigger في `sqlite_master`.
 * 5. يكتب ويزامن سجل استعادة دائم (`<dbName>.recovery_journal`) عبر [RecoveryJournalManager] قبل أول عملية
 *    تغيّر أو تنقل ملفات القاعدة وعند كل انتقال حالة:
 *    `PREPARED` -> `ORIGINAL_SECURED` -> `STAGE_INSTALLED` -> `STAGE_OPENED` -> `STAGE_VERIFIED` -> `RESTORE_COMMITTED`
 *    (أو `CRITICAL_RECOVERY_UNVERIFIED` عند تعذّر التراجع).
 */
internal object StagedAtomicRestoreEngine {

    private const val TAG = "StagedAtomicRestore"

    internal enum class SwapState {
        BEFORE_ORIGINAL_MOVE,
        ORIGINAL_SECURED,
        STAGE_INSTALLED,
        STAGE_OPENED,
        STAGE_VERIFIED,
        RESTORE_COMMITTED
    }

    internal data class WalCheckpointResult(
        val busy: Int,
        val logFrames: Int,
        val checkpointedFrames: Int
    ) {
        /**
         * ناتج PRAGMA wal_checkpoint(TRUNCATE) هو (busy, log, checkpointed):
         * - busy == 0: لم يمنع أي قارئ أو كاتب متزامن إتمام الدمج والقص.
         * - log == -1 && checkpointed == -1: قاعدة البيانات ليست بوضع WAL (مثلاً DELETE/TRUNCATE).
         * - log >= 0: يجب أن تكون جميع إطارات WAL قد دُمجت بالكامل (checkpointed == log).
         */
        val isSafeForFileSwap: Boolean
            get() = busy == 0 && (
                (logFrames == -1 && checkpointedFrames == -1) ||
                    (logFrames >= 0 && checkpointedFrames == logFrames)
                )
    }

    internal interface RestoreFileOps {
        fun checkpointWalTruncate(db: SupportSQLiteDatabase): WalCheckpointResult
        fun closeDatabase(db: SmartGroceryDatabase)
        fun copyFileToTemp(source: File, tempDestination: File)
        fun atomicPromote(source: File, destination: File)
        fun verifyStandaloneSqliteFile(dbFile: File, requireAllTriggers: Boolean = true)
        fun verifyOpenedDatabase(db: SupportSQLiteDatabase)
        fun deleteSqliteFamily(dbFile: File): Boolean
        fun deleteWalAndShm(dbFile: File): Boolean
        fun deleteSingleFile(file: File): Boolean
    }

    internal object DefaultRestoreFileOps : RestoreFileOps {
        override fun checkpointWalTruncate(db: SupportSQLiteDatabase): WalCheckpointResult {
            return db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
                if (!cursor.moveToFirst() || cursor.columnCount < 3) {
                    throw IOException("لم يُرجع PRAGMA wal_checkpoint(TRUNCATE) الأعمدة الثلاثة المطلوبة (busy, log, checkpointed).")
                }
                WalCheckpointResult(
                    busy = cursor.getInt(0),
                    logFrames = cursor.getInt(1),
                    checkpointedFrames = cursor.getInt(2)
                )
            }
        }

        override fun closeDatabase(db: SmartGroceryDatabase) {
            db.close()
        }

        override fun copyFileToTemp(source: File, tempDestination: File) {
            if (!source.exists() || !source.isFile || source.length() <= 0L) {
                throw IOException("ملف المصدر غير موجود أو فارغ ولا يمكن نسخه: ${source.name}")
            }
            val expectedLength = source.length()
            tempDestination.parentFile?.mkdirs()
            if (tempDestination.exists() && !tempDestination.delete()) {
                throw IOException("تعذر تهيئة الملف المؤقت قبل النسخ: ${tempDestination.name}")
            }

            var copiedBytes = 0L
            FileInputStream(source).use { input ->
                FileOutputStream(tempDestination).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        copiedBytes += read
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
            if (copiedBytes != expectedLength || tempDestination.length() != expectedLength) {
                throw IOException(
                    "نسخ ناقص للملف ${source.name}: المتوقع $expectedLength بايت والمنسوخ $copiedBytes بايت."
                )
            }
        }

        override fun atomicPromote(source: File, destination: File) {
            if (!source.exists() || !source.isFile || source.length() <= 0L) {
                throw IOException("ملف المصدر غير صالح للترقية الذرية: ${source.name}")
            }
            destination.parentFile?.mkdirs()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    Files.move(
                        source.toPath(),
                        destination.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                    )
                    return
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(
                        source.toPath(),
                        destination.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                    return
                }
            }
            if (!source.renameTo(destination)) {
                throw IOException("فشل الاستبدال الذري من ${source.name} إلى ${destination.name}.")
            }
        }

        override fun verifyStandaloneSqliteFile(dbFile: File, requireAllTriggers: Boolean) {
            val check = RecoveryJournalManager.verifyStandaloneSqliteDatabaseFile(
                dbFile = dbFile,
                requireAllTriggers = requireAllTriggers
            )
            if (!check.isValid) {
                throw StageRestoreValidationException(
                    check.failureReason ?: "فشل التحقق من سلامة ملف SQLite (${dbFile.name})."
                )
            }
        }

        override fun verifyOpenedDatabase(db: SupportSQLiteDatabase) {
            verifySqliteIntegrityAndTriggers(db)
        }

        override fun deleteWalAndShm(dbFile: File): Boolean {
            var allDeleted = true
            listOf(
                File("${dbFile.path}-wal"),
                File("${dbFile.path}-shm"),
                File("${dbFile.path}-journal")
            ).forEach { sidecar ->
                if (sidecar.exists() && !sidecar.delete()) {
                    allDeleted = false
                }
            }
            return allDeleted
        }

        override fun deleteSqliteFamily(dbFile: File): Boolean {
            var allDeleted = true
            if (dbFile.exists() && !dbFile.delete()) {
                allDeleted = false
            }
            if (!deleteWalAndShm(dbFile)) {
                allDeleted = false
            }
            return allDeleted
        }

        override fun deleteSingleFile(file: File): Boolean {
            return !file.exists() || file.delete()
        }
    }

    private class StageRestoreValidationException(message: String) : IllegalStateException(message)
    private class WalCheckpointBlockedException(message: String) : IllegalStateException(message)

    suspend fun execute(
        context: Context,
        databaseHolder: DatabaseHolder,
        snapshot: BackupSnapshotData,
        restoreRecord: BackupRecordEntity
    ): AppResult<Unit> = executeWithOps(
        context = context,
        databaseHolder = databaseHolder,
        snapshot = snapshot,
        restoreRecord = restoreRecord,
        fileOps = DefaultRestoreFileOps
    )

    internal suspend fun executeWithOps(
        context: Context,
        databaseHolder: DatabaseHolder,
        snapshot: BackupSnapshotData,
        restoreRecord: BackupRecordEntity,
        fileOps: RestoreFileOps = DefaultRestoreFileOps
    ): AppResult<Unit> {
        val appContext = context.applicationContext
        val stageDbName = "smart_grocery_stage_${System.currentTimeMillis()}_${System.nanoTime()}.db"
        val stageDbFile = appContext.getDatabasePath(stageDbName)

        // 1. بناء وتعبئة والتحقق من قاعدة البيانات المرحلية (Staging DB) بكامل الـ 17 جدولاً والـ 16 Trigger
        val stageResult = buildAndVerifyStagingDatabase(
            appContext = appContext,
            stageDbName = stageDbName,
            stageDbFile = stageDbFile,
            snapshot = snapshot,
            restoreRecord = restoreRecord,
            fileOps = fileOps
        )
        if (stageResult is AppResult.Error) {
            runCatching { fileOps.deleteSqliteFamily(stageDbFile) }
            return stageResult
        }

        // 2. الاستبدال الذري على قاعدة البيانات الحية تحت القفل الحصري
        val swapRes = databaseHolder.withSwapLock {
            if (databaseHolder.isFileBacked) {
                swapFileBackedDatabaseAtomically(
                    appContext = appContext,
                    databaseHolder = databaseHolder,
                    stageDbFile = stageDbFile,
                    storeId = snapshot.store.storeId,
                    fileOps = fileOps
                )
            } else {
                // قواعد بيانات الاختبار في الذاكرة (In-Memory): التحقق المرحلي الكامل نُفذ أعلاه بالفعل
                runCatching { fileOps.deleteSqliteFamily(stageDbFile) }
                applyToInMemoryDatabaseSafely(
                    databaseHolder = databaseHolder,
                    snapshot = snapshot,
                    restoreRecord = restoreRecord
                )
            }
        }

        if (swapRes is AppResult.Success) {
            reconcileOobAndSurfaceFailure(
                appContext = appContext,
                databaseHolder = databaseHolder,
                storeId = snapshot.store.storeId,
                users = snapshot.users.map { it.toDomain() },
                sourceTag = "backup_restore"
            )
        }
        return swapRes
    }

    /**
     * مسار استعادة الطوارئ المباشر من ملف `rollbackFile` السليم المحفوظ على القرص بعد تفويض المالك (Phase 7.1-C.8).
     */
    internal suspend fun restoreFromRollbackArtifact(
        context: Context,
        databaseHolder: DatabaseHolder,
        expectedStoreId: String? = null,
        expectedOwnerUserId: String? = null,
        fileOps: RestoreFileOps = DefaultRestoreFileOps
    ): AppResult<File> {
        val appContext = context.applicationContext
        val liveDbName = databaseHolder.databaseName
            ?: return AppResult.Error(
                message = "اسم قاعدة البيانات الحية غير متوفر لاستعادة ملف التراجع.",
                code = AppErrorCode.DATABASE_ERROR
            )
        val liveDbFile = appContext.getDatabasePath(liveDbName)
        val parentDir = liveDbFile.parentFile ?: appContext.filesDir

        return databaseHolder.withSwapLock {
            val journalEntry = RecoveryJournalManager.readJournalOrNull(liveDbFile)
            val journalRollback = journalEntry?.rollbackFileName?.let { File(parentDir, it) }
                ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
            val allRollbacks = RecoveryJournalManager.findRollbackFilesFor(liveDbFile, includeZeroByte = true)
            val candidateRollback = journalRollback
                ?: allRollbacks.firstOrNull { it.length() > 0L }
                ?: allRollbacks.firstOrNull()
                ?: return@withSwapLock AppResult.Error(
                    message = "لم يتم العثور على ملف تراجع (rollbackFile) محفوظ لاستعادته.",
                    code = AppErrorCode.NOT_FOUND
                )

            val matchesJournalRollback = journalEntry?.rollbackFileName == candidateRollback.name
            val preCheck = RecoveryJournalManager.verifyStandaloneSqliteDatabaseFile(
                dbFile = candidateRollback,
                expectedSizeBytes = if (matchesJournalRollback) journalEntry?.rollbackFileSizeBytes else null,
                expectedSha256 = if (matchesJournalRollback) journalEntry?.rollbackFileSha256 else null,
                requireAllTriggers = true
            )
            if (!preCheck.isValid) {
                databaseHolder.markRecoveryUnverified()
                return@withSwapLock AppResult.Error(
                    message = "رفض استعادة ملف التراجع لعدم اجتياز التحقق من السلامة أو بصمة SHA-256: ${preCheck.failureReason.orEmpty()}",
                    code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
                )
            }

            if (!expectedStoreId.isNullOrBlank() || !expectedOwnerUserId.isNullOrBlank()) {
                val identity = RecoveryJournalManager.readSqliteIdentitySnapshotOrNull(candidateRollback)
                    ?: return@withSwapLock AppResult.Error(
                        message = "تعذر قراءة هوية المتجر والمالك من ملف التراجع قبل الاستعادة.",
                        code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
                    )
                if (!expectedStoreId.isNullOrBlank() && expectedStoreId !in identity.activeStoreIds) {
                    return@withSwapLock AppResult.Error(
                        message = "رفض استعادة ملف التراجع: المتجر داخل ملف التراجع لا يطابق المتجر المفوّض.",
                        code = AppErrorCode.PERMISSION_DENIED
                    )
                }
                if (!expectedStoreId.isNullOrBlank() && !expectedOwnerUserId.isNullOrBlank()) {
                    val owners = identity.activeOwnerUserIdsByStore[expectedStoreId].orEmpty()
                    if (expectedOwnerUserId !in owners) {
                        return@withSwapLock AppResult.Error(
                            message = "رفض استعادة ملف التراجع: حساب المالك المفوّض غير نشط أو غير مطابق داخل ملف التراجع.",
                            code = AppErrorCode.PERMISSION_DENIED
                        )
                    }
                }
            }

            val resolvedStoreId = expectedStoreId?.takeIf { it.isNotBlank() } ?: journalEntry?.storeId
            val uniqueSuffix = "${System.currentTimeMillis()}_${System.nanoTime()}"
            val restoreTempFile = File(parentDir, "${liveDbFile.name}.restore_tmp_$uniqueSuffix.tmp")
            var candidateOpenedDb: SmartGroceryDatabase? = null

            try {
                // 1. التحقق المستقل من سلامة ملف التراجع ووجود الـ 16 Trigger قبل لمس أي ملف
                fileOps.verifyStandaloneSqliteFile(candidateRollback, requireAllTriggers = true)

                // 2. كتابة سجل الاستعادة الدائم قبل أي تعديل على المسار الحي
                RecoveryJournalManager.writeAndVerifyJournal(
                    liveDbFile = liveDbFile,
                    state = RecoveryJournalState.PREPARED,
                    rollbackFile = candidateRollback,
                    computeSha256 = true,
                    notes = "بدء استعادة الطوارئ المباشرة من ملف التراجع المحفوظ",
                    storeId = resolvedStoreId
                )

                // 3. إغلاق أي مقبض قديم مفتوح بأمان
                databaseHolder.peekDatabaseOrNull()?.let { existingDb ->
                    if (existingDb.isOpen) {
                        runCatching { fileOps.closeDatabase(existingDb) }
                    }
                }

                // 4. نسخ ملف التراجع إلى ملف مؤقت والتحقق منه مع الحفاظ على الملف الأصلي كشبكة أمان
                fileOps.copyFileToTemp(candidateRollback, restoreTempFile)
                fileOps.verifyStandaloneSqliteFile(restoreTempFile, requireAllTriggers = true)

                if (!fileOps.deleteWalAndShm(liveDbFile)) {
                    throw IOException("تعذر تنظيف ملفات WAL/SHM قبل ترقية ملف التراجع.")
                }

                // 5. الترقية الذرية إلى المسار الحي وتحديث السجل الدائم
                fileOps.atomicPromote(restoreTempFile, liveDbFile)
                RecoveryJournalManager.writeAndVerifyJournal(
                    liveDbFile = liveDbFile,
                    state = RecoveryJournalState.STAGE_INSTALLED,
                    rollbackFile = candidateRollback,
                    storeId = resolvedStoreId
                )

                // 6. فتح القاعدة المسترجَعة والتحقق الشامل منها
                val reopened = databaseHolder.openExistingFileBackedDatabaseUncommitted(liveDbName)
                candidateOpenedDb = reopened
                RecoveryJournalManager.writeAndVerifyJournal(
                    liveDbFile = liveDbFile,
                    state = RecoveryJournalState.STAGE_OPENED,
                    rollbackFile = candidateRollback,
                    storeId = resolvedStoreId
                )

                fileOps.verifyOpenedDatabase(reopened.openHelper.writableDatabase)
                RecoveryJournalManager.writeAndVerifyJournal(
                    liveDbFile = liveDbFile,
                    state = RecoveryJournalState.STAGE_VERIFIED,
                    rollbackFile = candidateRollback,
                    storeId = resolvedStoreId
                )

                // B5: دمج WAL إلزامي والتحقق من busy==0 && checkpointed==log قبل كتابة RESTORE_COMMITTED
                val postVerifyCheckpoint = fileOps.checkpointWalTruncate(reopened.openHelper.writableDatabase)
                if (!postVerifyCheckpoint.isSafeForFileSwap) {
                    throw WalCheckpointBlockedException(
                        "فشل دمج سجل WAL (TRUNCATE) بعد STAGE_VERIFIED وقبل RESTORE_COMMITTED في استعادة ملف التراجع " +
                            "(busy=${postVerifyCheckpoint.busy}, log=${postVerifyCheckpoint.logFrames}, checkpointed=${postVerifyCheckpoint.checkpointedFrames})."
                    )
                }

                // 7. الاعتماد النهائي ومسح سجل الاستعادة الدائم
                RecoveryJournalManager.writeAndVerifyJournal(
                    liveDbFile = liveDbFile,
                    state = RecoveryJournalState.RESTORE_COMMITTED,
                    rollbackFile = candidateRollback,
                    storeId = resolvedStoreId
                )
                databaseHolder.commitOpenedDatabase(reopened)
                candidateOpenedDb = null

                // B6: مصالحة سجل المالكين مع إبراز أي فشل في oobVerifierHealth و AuditLog دون إلغاء الاعتماد
                val activeStore = runCatching { reopened.storeDao().getActiveStore() }.getOrNull()
                if (activeStore != null) {
                    val users = runCatching {
                        reopened.userDao().getUsersByStore(activeStore.storeId).map { it.toDomain() }
                    }.getOrDefault(emptyList())
                    reconcileOobAndSurfaceFailure(
                        appContext = appContext,
                        databaseHolder = databaseHolder,
                        storeId = activeStore.storeId,
                        users = users,
                        sourceTag = "rollback_restore"
                    )
                }

                // 8. تنظيف ملفات التراجع فقط بعد الاعتماد المؤكد
                runCatching { fileOps.deleteSqliteFamily(candidateRollback) }
                runCatching { fileOps.deleteSqliteFamily(restoreTempFile) }

                AppResult.Success(candidateRollback)
            } catch (e: Exception) {
                candidateOpenedDb?.let { runCatching { fileOps.closeDatabase(it) } }
                runCatching { fileOps.deleteSqliteFamily(restoreTempFile) }
                runCatching {
                    RecoveryJournalManager.writeAndVerifyJournal(
                        liveDbFile = liveDbFile,
                        state = RecoveryJournalState.CRITICAL_RECOVERY_UNVERIFIED,
                        rollbackFile = candidateRollback,
                        computeSha256 = true,
                        notes = "فشل استعادة الطوارئ من ملف التراجع: ${e.message.orEmpty()}",
                        storeId = resolvedStoreId
                    )
                }
                databaseHolder.markRecoveryUnverified()
                AppResult.Error(
                    message = "تعذّر إتمام استعادة الطوارئ من ملف التراجع؛ بقي ملف التراجع (${candidateRollback.name}) محفوظاً دون حذف: ${e.message.orEmpty()}",
                    code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED,
                    cause = e
                )
            }
        }
    }

    private suspend fun buildAndVerifyStagingDatabase(
        appContext: Context,
        stageDbName: String,
        stageDbFile: File,
        snapshot: BackupSnapshotData,
        restoreRecord: BackupRecordEntity,
        fileOps: RestoreFileOps
    ): AppResult<Unit> {
        var stageDb: SmartGroceryDatabase? = null
        return try {
            stageDb = Room.databaseBuilder(
                appContext,
                SmartGroceryDatabase::class.java,
                stageDbName
            )
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .addCallback(SmartGroceryDatabase.integrityCallback())
                .build()

            populateDatabaseWithTriggersActive(stageDb, snapshot, restoreRecord)

            // التحقق المباشر على SQLite داخل قاعدة البيانات المرحلية
            val sqliteDb = stageDb.openHelper.writableDatabase
            verifySqliteIntegrityAndTriggers(sqliteDb)

            // دمج كامل والتحقق من نتيجة WAL لقاعدة البيانات المرحلية قبل إغلاقها
            val stageCheckpoint = DefaultRestoreFileOps.checkpointWalTruncate(sqliteDb)
            if (!stageCheckpoint.isSafeForFileSwap) {
                throw StageRestoreValidationException(
                    "فشل دمج WAL لقاعدة البيانات المرحلية قبل التبديل (busy=${stageCheckpoint.busy}, log=${stageCheckpoint.logFrames}, checkpointed=${stageCheckpoint.checkpointedFrames})."
                )
            }
            stageDb.close()
            stageDb = null

            // التحقق المستقل من الملف المغلق قبل بدء المساس بقاعدة البيانات الحية
            DefaultRestoreFileOps.verifyStandaloneSqliteFile(stageDbFile, requireAllTriggers = true)
            // إزالة أي ملفات WAL/SHM فارغة متبقية لملف staging فقط بعد دمجها وإغلاقها والتحقق من الملف الرئيسي
            runCatching { DefaultRestoreFileOps.deleteWalAndShm(stageDbFile) }
            AppResult.Success(Unit)
        } catch (e: Exception) {
            runCatching { stageDb?.close() }
            runCatching { fileOps.deleteSqliteFamily(stageDbFile) }
            AppResult.Error(
                message = "فشل التحقق المرحلي للنسخة الاحتياطية وبقيت قاعدة البيانات الأصلية سليمة دون تعديل: ${e.message.orEmpty()}",
                code = AppErrorCode.BACKUP_INTEGRITY_ERROR,
                cause = e
            )
        }
    }

    private suspend fun swapFileBackedDatabaseAtomically(
        appContext: Context,
        databaseHolder: DatabaseHolder,
        stageDbFile: File,
        storeId: String,
        fileOps: RestoreFileOps
    ): AppResult<Unit> {
        val liveDbName = databaseHolder.databaseName
            ?: return AppResult.Error(
                message = "اسم قاعدة البيانات الحية غير متوفر للاستبدال الذري.",
                code = AppErrorCode.DATABASE_ERROR
            )
        val liveDbFile = appContext.getDatabasePath(liveDbName)
        val isEmergencyMode = databaseHolder.isRecoveryUnverified.value || !databaseHolder.hasUsableDatabaseHandle()

        if (isEmergencyMode) {
            return executeEmergencyStageInstall(
                liveDbName = liveDbName,
                liveDbFile = liveDbFile,
                databaseHolder = databaseHolder,
                stageDbFile = stageDbFile,
                storeId = storeId,
                fileOps = fileOps
            )
        }

        if (!liveDbFile.exists() || !liveDbFile.isFile || liveDbFile.length() <= 0L) {
            runCatching { fileOps.deleteSqliteFamily(stageDbFile) }
            return AppResult.Error(
                message = "ملف قاعدة البيانات الحية غير موجود أو فارغ ولا يمكن تنفيذ الاستبدال الذري عليه.",
                code = AppErrorCode.DATABASE_ERROR
            )
        }

        val parentDir = liveDbFile.parentFile ?: appContext.filesDir
        val uniqueSuffix = "${System.currentTimeMillis()}_${System.nanoTime()}"
        val rollbackTempFile = File(parentDir, "${liveDbFile.name}.rollback_$uniqueSuffix.tmp")
        val rollbackFile = File(parentDir, "${liveDbFile.name}.rollback_$uniqueSuffix")
        val stageInstallTempFile = File(parentDir, "${liveDbFile.name}.stage_install_$uniqueSuffix.tmp")
        val rollbackRestoreTempFile = File(parentDir, "${liveDbFile.name}.restore_tmp_$uniqueSuffix.tmp")

        var state = SwapState.BEFORE_ORIGINAL_MOVE
        var liveDbClosed = false
        var candidateStageDb: SmartGroceryDatabase? = null

        val swapFailure: Exception? = try {
            // === المرحلة 0: كتابة سجل الاستعادة الدائم (PREPARED) والتحقق منه قبل أي عملية تغيّر أو تنقل ملفات القاعدة ===
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.PREPARED,
                rollbackFile = rollbackFile,
                stageDbFile = stageDbFile,
                computeSha256 = true,
                notes = "بدء الاستبدال الذري المرحلي",
                storeId = storeId
            )

            // === المرحلة 1: BEFORE_ORIGINAL_MOVE ===
            // 1.1 فحص ودمج WAL بالكامل وإغلاق المقبض فقط إذا كان مفتوحاً فعلياً أو وُجد ملف WAL غير فارغ
            val liveDb = databaseHolder.db
            val liveWalFile = File("${liveDbFile.path}-wal")
            val shouldCheckpointAndClose = liveDb.isOpen || (liveWalFile.exists() && liveWalFile.length() > 0L)
            if (shouldCheckpointAndClose) {
                val checkpoint = fileOps.checkpointWalTruncate(liveDb.openHelper.writableDatabase)
                if (!checkpoint.isSafeForFileSwap) {
                    throw WalCheckpointBlockedException(
                        "تعذر إتمام دمج سجل WAL بأمان قبل استبدال قاعدة البيانات " +
                            "(busy=${checkpoint.busy}, log=${checkpoint.logFrames}, checkpointed=${checkpoint.checkpointedFrames}). " +
                            "بقيت قاعدة البيانات الأصلية وملفات WAL سليمة دون أي تعديل أو حذف."
                    )
                }

                // 1.2 إغلاق مقبض قاعدة البيانات الحية بأمان
                fileOps.closeDatabase(liveDb)
                liveDbClosed = true
            }

            // 1.3 التحقق المستقل من ملف staging قبل البدء بإنشاء نسخة التراجع
            fileOps.verifyStandaloneSqliteFile(stageDbFile, requireAllTriggers = true)

            // 1.4 نسخ قاعدة البيانات الأصلية إلى ملف مؤقت -> التحقق من سلامتها -> ترقيتها إلى rollbackFile -> التحقق منها
            // لا يُمس liveDbFile ولا تُحذف ملفات WAL/SHM قبل التحقق الكامل من نسخة التراجع
            fileOps.copyFileToTemp(liveDbFile, rollbackTempFile)
            fileOps.verifyStandaloneSqliteFile(rollbackTempFile, requireAllTriggers = true)
            fileOps.atomicPromote(rollbackTempFile, rollbackFile)
            fileOps.verifyStandaloneSqliteFile(rollbackFile, requireAllTriggers = true)
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.ORIGINAL_SECURED,
                rollbackFile = rollbackFile,
                stageDbFile = stageDbFile,
                computeSha256 = true,
                notes = "تم تأمين نسخة التراجع والتحقق من سلامتها"
            )
            state = SwapState.ORIGINAL_SECURED

            // === المرحلة 2: ORIGINAL_SECURED -> STAGE_INSTALLED ===
            // نسخ staging إلى ملف مؤقت داخل نفس المجلد والتحقق منه قبل استبدال الملف الحي
            fileOps.copyFileToTemp(stageDbFile, stageInstallTempFile)
            fileOps.verifyStandaloneSqliteFile(stageInstallTempFile, requireAllTriggers = true)

            // حذف ملفات WAL/SHM القديمة للقاعدة الحية فقط بعد دمج WAL المؤكد وإغلاق القاعدة والتحقق من rollbackFile
            if (!fileOps.deleteWalAndShm(liveDbFile)) {
                throw IOException("تعذر تنظيف ملفات WAL/SHM القديمة لقاعدة البيانات الحية بعد دمج WAL.")
            }

            // الترقية الذرية لملف staging المُتحقَّق منه إلى المسار الحي
            fileOps.atomicPromote(stageInstallTempFile, liveDbFile)
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.STAGE_INSTALLED,
                rollbackFile = rollbackFile,
                stageDbFile = stageDbFile,
                computeSha256 = false,
                notes = "تم تنصيب قاعدة البيانات المرحلية في المسار الحي"
            )
            state = SwapState.STAGE_INSTALLED

            // === المرحلة 3: STAGE_INSTALLED -> STAGE_OPENED -> STAGE_VERIFIED -> RESTORE_COMMITTED ===
            val reopenedStageDb = databaseHolder.openExistingFileBackedDatabaseUncommitted(liveDbName)
            candidateStageDb = reopenedStageDb
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.STAGE_OPENED,
                rollbackFile = rollbackFile,
                stageDbFile = stageDbFile,
                computeSha256 = false
            )
            state = SwapState.STAGE_OPENED

            fileOps.verifyOpenedDatabase(reopenedStageDb.openHelper.writableDatabase)
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.STAGE_VERIFIED,
                rollbackFile = rollbackFile,
                stageDbFile = stageDbFile,
                computeSha256 = false
            )
            state = SwapState.STAGE_VERIFIED

            // B5: دمج WAL إلزامي والتحقق من busy==0 && checkpointed==log قبل كتابة RESTORE_COMMITTED
            val postVerifyCheckpoint = fileOps.checkpointWalTruncate(reopenedStageDb.openHelper.writableDatabase)
            if (!postVerifyCheckpoint.isSafeForFileSwap) {
                throw WalCheckpointBlockedException(
                    "فشل دمج سجل WAL (TRUNCATE) بعد STAGE_VERIFIED وقبل RESTORE_COMMITTED " +
                        "(busy=${postVerifyCheckpoint.busy}, log=${postVerifyCheckpoint.logFrames}, checkpointed=${postVerifyCheckpoint.checkpointedFrames})."
                )
            }

            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.RESTORE_COMMITTED,
                rollbackFile = rollbackFile,
                stageDbFile = stageDbFile,
                computeSha256 = false
            )
            databaseHolder.commitOpenedDatabase(reopenedStageDb)
            candidateStageDb = null
            state = SwapState.RESTORE_COMMITTED
            null
        } catch (e: Exception) {
            e
        }

        // === المرحلة 4: بعد RESTORE_COMMITTED يُفصل التنظيف تماماً عن أي مسار تراجع ===
        if (state == SwapState.RESTORE_COMMITTED && swapFailure == null) {
            val cleanupWarnings = mutableListOf<String>()
            runCatching {
                if (rollbackFile.exists() && !fileOps.deleteSqliteFamily(rollbackFile)) {
                    cleanupWarnings.add("تعذر حذف ملف التراجع المؤقت (${rollbackFile.name})")
                }
            }.onFailure { err ->
                cleanupWarnings.add("خطأ أثناء حذف ملف التراجع (${rollbackFile.name}): ${err.message.orEmpty()}")
            }
            runCatching {
                if (stageDbFile.exists() && !fileOps.deleteSqliteFamily(stageDbFile)) {
                    cleanupWarnings.add("تعذر حذف ملف staging (${stageDbFile.name})")
                }
            }.onFailure { err ->
                cleanupWarnings.add("خطأ أثناء حذف ملف staging (${stageDbFile.name}): ${err.message.orEmpty()}")
            }
            runCatching { fileOps.deleteSqliteFamily(rollbackTempFile) }
            runCatching { fileOps.deleteSqliteFamily(stageInstallTempFile) }
            if (cleanupWarnings.isNotEmpty()) {
                runCatching {
                    Log.w(
                        TAG,
                        "تم اعتماد قاعدة البيانات المستعادة والتحقق منها بنجاح، لكن تعذر تنظيف بعض الملفات المؤقتة: ${cleanupWarnings.joinToString(" | ")}"
                    )
                }
            }
            return AppResult.Success(Unit)
        }

        // === معالجة الفشل قبل الاعتماد (مع الحفاظ التام على سلامة قاعدة البيانات الأصلية) ===
        val primaryError = swapFailure
            ?: IllegalStateException("توقفت عملية الاستبدال الذري عند الحالة غير المكتملة: $state")

        // إغلاق أي مقبض مرحلي فاشل قبل البدء بالتعافي
        candidateStageDb?.let { failedDb ->
            runCatching { fileOps.closeDatabase(failedDb) }
            candidateStageDb = null
        }

        // الحالة 1: الفشل وقع قبل تأمين نسخة التراجع (BEFORE_ORIGINAL_MOVE)
        // يُمنع تماماً حذف liveDbFile أو ملفات -wal/-shm/-journal الخاصة به!
        if (state == SwapState.BEFORE_ORIGINAL_MOVE) {
            runCatching { fileOps.deleteSqliteFamily(rollbackTempFile) }
            runCatching { if (rollbackFile.exists()) fileOps.deleteSqliteFamily(rollbackFile) }
            runCatching { fileOps.deleteSqliteFamily(stageInstallTempFile) }
            runCatching { if (stageDbFile.exists()) fileOps.deleteSqliteFamily(stageDbFile) }

            return try {
                if (!liveDbClosed && databaseHolder.hasUsableDatabaseHandle()) {
                    // القاعدة الأصلية لم تُغلق ولم تُمس — نتحقق من سلامتها مباشرة دون حذف أي ملف sidecar
                    fileOps.verifyOpenedDatabase(databaseHolder.db.openHelper.writableDatabase)
                    RecoveryJournalManager.clearJournalAfterVerifiedCommit(liveDbFile)
                } else {
                    // القاعدة الأصلية أُغلقت لكن ملفها الأصلي سليم ولم يُنقل أو يُحذف — نعيد فتحه والتحقق منه
                    val reopenedOriginal = databaseHolder.openExistingFileBackedDatabaseUncommitted(liveDbName)
                    try {
                        fileOps.verifyOpenedDatabase(reopenedOriginal.openHelper.writableDatabase)
                        databaseHolder.commitOpenedDatabase(reopenedOriginal)
                    } catch (verifyErr: Exception) {
                        runCatching { fileOps.closeDatabase(reopenedOriginal) }
                        throw verifyErr
                    }
                }
                val errorCode = if (primaryError is WalCheckpointBlockedException) {
                    AppErrorCode.DATABASE_ERROR
                } else {
                    AppErrorCode.BACKUP_INTEGRITY_ERROR
                }
                AppResult.Error(
                    message = "توقفت الاستعادة بأمان قبل تعديل قاعدة البيانات الحية؛ بقيت قاعدة البيانات الأصلية سليمة ومُتحقَّقاً منها بالكامل: ${primaryError.message.orEmpty()}",
                    code = errorCode,
                    cause = primaryError
                )
            } catch (recoveryError: Exception) {
                primaryError.addSuppressed(recoveryError)
                runCatching {
                    RecoveryJournalManager.writeAndVerifyJournal(
                        liveDbFile = liveDbFile,
                        state = RecoveryJournalState.CRITICAL_RECOVERY_UNVERIFIED,
                        notes = "فشل التحقق من إعادة فتح القاعدة الأصلية بعد توقف BEFORE_ORIGINAL_MOVE: ${recoveryError.message.orEmpty()}"
                    )
                }
                databaseHolder.markRecoveryUnverified()
                AppResult.Error(
                    message = "خطأ حرج: فشلت الاستعادة قبل النقل وتعذّر التحقق من إعادة فتح قاعدة البيانات الأصلية. " +
                        "لم يُحذف ملف قاعدة البيانات الأصلية (${liveDbFile.name}). " +
                        "السبب الأولي: ${primaryError.message.orEmpty()} | سبب فشل التحقق: ${recoveryError.message.orEmpty()}",
                    code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED,
                    cause = primaryError
                )
            }
        }

        // الحالة 2: الفشل وقع بعد ORIGINAL_SECURED (أثناء STAGE_INSTALLED / STAGE_OPENED / STAGE_VERIFIED أو تجهيز staging)
        // يجب التراجع الآمن من rollbackFile دون إتلافه أو حذفه إلا بعد نجاح إعادة الفتح والتحقق الكامل!
        runCatching { fileOps.deleteSqliteFamily(stageInstallTempFile) }
        runCatching { fileOps.deleteSqliteFamily(rollbackTempFile) }

        return try {
            // 1. التأكد من سلامة نسخة التراجع قبل استخدامها
            fileOps.verifyStandaloneSqliteFile(rollbackFile, requireAllTriggers = true)

            // 2. نسخ نسخة التراجع إلى ملف مؤقت والتحقق منه (مع الإبقاء على rollbackFile سليماً كشبكة أمان)
            fileOps.copyFileToTemp(rollbackFile, rollbackRestoreTempFile)
            fileOps.verifyStandaloneSqliteFile(rollbackRestoreTempFile, requireAllTriggers = true)

            // 3. تنظيف أي sidecars فاسدة للقاعدة الحية ثم ترقية النسخة المسترجَعة ذرياً إلى المسار الحي
            if (!fileOps.deleteWalAndShm(liveDbFile)) {
                throw IOException("تعذر تنظيف ملفات WAL/SHM الفاسدة أثناء التراجع إلى القاعدة الأصلية.")
            }
            fileOps.atomicPromote(rollbackRestoreTempFile, liveDbFile)

            // 4. إعادة فتح القاعدة المسترجَعة والتحقق الشامل منها (PRAGMA + 16 Triggers + قابلية القراءة)
            val recoveredOriginal = databaseHolder.openExistingFileBackedDatabaseUncommitted(liveDbName)
            try {
                fileOps.verifyOpenedDatabase(recoveredOriginal.openHelper.writableDatabase)
                databaseHolder.commitOpenedDatabase(recoveredOriginal)
            } catch (verifyErr: Exception) {
                runCatching { fileOps.closeDatabase(recoveredOriginal) }
                throw verifyErr
            }

            // 5. فقط بعد نجاح التعافي والتحقق الكامل ننظّف ملفات التراجع و staging المؤقتة
            runCatching { if (rollbackFile.exists()) fileOps.deleteSqliteFamily(rollbackFile) }
            runCatching { if (stageDbFile.exists()) fileOps.deleteSqliteFamily(stageDbFile) }
            runCatching { fileOps.deleteSqliteFamily(rollbackRestoreTempFile) }

            AppResult.Error(
                message = "فشل الاستبدال الذري لقاعدة البيانات؛ تم التراجع الآمن واستعادة قاعدة البيانات الأصلية والتحقق من سلامتها بالكامل: ${primaryError.message.orEmpty()}",
                code = AppErrorCode.BACKUP_INTEGRITY_ERROR,
                cause = primaryError
            )
        } catch (rollbackError: Exception) {
            // فشل التراجع نفسه أو فشل التحقق بعد التراجع:
            // يُمنع تماماً حذف rollbackFile، ويُمنع قبول قاعدة بيانات فارغة، ويُكتب CRITICAL_RECOVERY_UNVERIFIED في السجل الدائم!
            runCatching { fileOps.deleteSqliteFamily(rollbackRestoreTempFile) }
            primaryError.addSuppressed(rollbackError)
            runCatching {
                RecoveryJournalManager.writeAndVerifyJournal(
                    liveDbFile = liveDbFile,
                    state = RecoveryJournalState.CRITICAL_RECOVERY_UNVERIFIED,
                    rollbackFile = rollbackFile,
                    computeSha256 = true,
                    notes = "فشل التراجع إلى القاعدة الأصلية: ${rollbackError.message.orEmpty()}"
                )
            }
            databaseHolder.markRecoveryUnverified()
            AppResult.Error(
                message = "خطأ حرج: فشل الاستبدال الذري وتعذّر إتمام أو التحقق من تعافي قاعدة البيانات الأصلية (التعافي غير مُتحقَّق منه). " +
                    "تم الاحتفاظ بملف التراجع (${rollbackFile.name}) دون حذف للتدخل الآمن. " +
                    "السبب الأولي: ${primaryError.message.orEmpty()} | سبب فشل التراجع: ${rollbackError.message.orEmpty()}",
                code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED,
                cause = primaryError
            )
        }
    }

    /**
     * مسار التنصيب الذري في وضع استعادة الطوارئ ([DatabaseHolder.isRecoveryUnverified] == true أو مقبض مغلق):
     * - يتجاوز `checkpointWalTruncate` على المقبض المغلق/المعطّل.
     * - يحافظ على أي ملف `*.rollback_*` سليم موجود على القرص دون مساس حتى إتمام فتح القاعدة الجديدة والتحقق منها واعتمادها.
     * - يحدّث الـ Recovery Journal في كل مرحلة ويمسحه فقط بعد `RESTORE_COMMITTED` و `commitOpenedDatabase`.
     */
    private fun executeEmergencyStageInstall(
        liveDbName: String,
        liveDbFile: File,
        databaseHolder: DatabaseHolder,
        stageDbFile: File,
        storeId: String,
        fileOps: RestoreFileOps
    ): AppResult<Unit> {
        val parentDir = liveDbFile.parentFile ?: File(".")
        val uniqueSuffix = "${System.currentTimeMillis()}_${System.nanoTime()}"
        val stageInstallTempFile = File(parentDir, "${liveDbFile.name}.stage_install_$uniqueSuffix.tmp")
        val existingRollbacks = RecoveryJournalManager.findRollbackFilesFor(liveDbFile, includeZeroByte = true)
        val preservedRollback = existingRollbacks.firstOrNull { it.length() > 0L } ?: existingRollbacks.firstOrNull()
        var candidateStageDb: SmartGroceryDatabase? = null

        return try {
            fileOps.verifyStandaloneSqliteFile(stageDbFile, requireAllTriggers = true)

            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.PREPARED,
                rollbackFile = preservedRollback,
                stageDbFile = stageDbFile,
                computeSha256 = true,
                notes = "بدء تنصيب استعادة الطوارئ الموثقة",
                storeId = storeId
            )

            // إغلاق أي مقبض قديم إن كان لا يزال مفتوحاً
            databaseHolder.peekDatabaseOrNull()?.let { oldDb ->
                if (oldDb.isOpen) {
                    runCatching { fileOps.closeDatabase(oldDb) }
                }
            }

            fileOps.copyFileToTemp(stageDbFile, stageInstallTempFile)
            fileOps.verifyStandaloneSqliteFile(stageInstallTempFile, requireAllTriggers = true)

            if (!fileOps.deleteWalAndShm(liveDbFile)) {
                throw IOException("تعذر تنظيف ملفات WAL/SHM أثناء استعادة الطوارئ.")
            }

            fileOps.atomicPromote(stageInstallTempFile, liveDbFile)
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.STAGE_INSTALLED,
                rollbackFile = preservedRollback,
                stageDbFile = stageDbFile
            )

            val reopenedStageDb = databaseHolder.openExistingFileBackedDatabaseUncommitted(liveDbName)
            candidateStageDb = reopenedStageDb
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.STAGE_OPENED,
                rollbackFile = preservedRollback,
                stageDbFile = stageDbFile
            )

            fileOps.verifyOpenedDatabase(reopenedStageDb.openHelper.writableDatabase)
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.STAGE_VERIFIED,
                rollbackFile = preservedRollback,
                stageDbFile = stageDbFile
            )

            // B5: دمج WAL إلزامي والتحقق من busy==0 && checkpointed==log قبل كتابة RESTORE_COMMITTED
            val postVerifyCheckpoint = fileOps.checkpointWalTruncate(reopenedStageDb.openHelper.writableDatabase)
            if (!postVerifyCheckpoint.isSafeForFileSwap) {
                throw WalCheckpointBlockedException(
                    "فشل دمج سجل WAL (TRUNCATE) بعد STAGE_VERIFIED وقبل RESTORE_COMMITTED في تنصيب الطوارئ " +
                        "(busy=${postVerifyCheckpoint.busy}, log=${postVerifyCheckpoint.logFrames}, checkpointed=${postVerifyCheckpoint.checkpointedFrames})."
                )
            }

            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.RESTORE_COMMITTED,
                rollbackFile = preservedRollback,
                stageDbFile = stageDbFile
            )
            databaseHolder.commitOpenedDatabase(reopenedStageDb)
            candidateStageDb = null

            // تنظيف الملفات المرحلية وملفات التراجع القديمة فقط بعد الاعتماد المؤكد
            runCatching { if (stageDbFile.exists()) fileOps.deleteSqliteFamily(stageDbFile) }
            runCatching { fileOps.deleteSqliteFamily(stageInstallTempFile) }
            existingRollbacks.forEach { oldRollback ->
                runCatching { fileOps.deleteSqliteFamily(oldRollback) }
            }

            AppResult.Success(Unit)
        } catch (e: Exception) {
            candidateStageDb?.let { runCatching { fileOps.closeDatabase(it) } }
            runCatching { fileOps.deleteSqliteFamily(stageInstallTempFile) }
            runCatching { if (stageDbFile.exists()) fileOps.deleteSqliteFamily(stageDbFile) }
            runCatching {
                RecoveryJournalManager.writeAndVerifyJournal(
                    liveDbFile = liveDbFile,
                    state = RecoveryJournalState.CRITICAL_RECOVERY_UNVERIFIED,
                    rollbackFile = preservedRollback,
                    computeSha256 = true,
                    notes = "فشل استعادة الطوارئ: ${e.message.orEmpty()}"
                )
            }
            databaseHolder.markRecoveryUnverified()
            AppResult.Error(
                message = "فشل تنصيب استعادة الطوارئ؛ بقي ملف التراجع المحفوظ دون حذف: ${e.message.orEmpty()}",
                code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED,
                cause = e
            )
        }
    }

    private suspend fun applyToInMemoryDatabaseSafely(
        databaseHolder: DatabaseHolder,
        snapshot: BackupSnapshotData,
        restoreRecord: BackupRecordEntity
    ): AppResult<Unit> {
        val db = databaseHolder.db
        val existingMovements = db.stockLedgerDao().countAllMovements()
        val existingLines = db.stockLedgerDao().countAllLedgerLines()
        if (existingMovements > 0 || existingLines > 0) {
            return AppResult.Error(
                message = "لا يمكن تنفيذ استعادة فوق قاعدة بيانات في الذاكرة تحتوي بالفعل على دفتر مخزون غير قابل للحذف؛ الاستعادة الذرية الكاملة تتطلب قاعدة بيانات ملفية.",
                code = AppErrorCode.BACKUP_INTEGRITY_ERROR
            )
        }
        return runCatching {
            db.withTransaction {
                db.storeDao().clearAll()
                populateEntitiesInsideOpenTransaction(db, snapshot, restoreRecord)
                verifySqliteIntegrityAndTriggers(db.openHelper.writableDatabase)
            }
            AppResult.Success(Unit)
        }.getOrElse { e ->
            AppResult.Error(
                message = "فشل استعادة النسخة الاحتياطية: ${e.message.orEmpty()}",
                code = AppErrorCode.BACKUP_INTEGRITY_ERROR,
                cause = e
            )
        }
    }

    private suspend fun populateDatabaseWithTriggersActive(
        db: SmartGroceryDatabase,
        snapshot: BackupSnapshotData,
        restoreRecord: BackupRecordEntity
    ) {
        db.withTransaction {
            populateEntitiesInsideOpenTransaction(db, snapshot, restoreRecord)
        }
    }

    /**
     * يدرج جميع الجداول الـ 17 بترتيب FK صارم مع احترام جميع الـ 16 SQLite Trigger دون تعطيلها.
     */
    private suspend fun populateEntitiesInsideOpenTransaction(
        db: SmartGroceryDatabase,
        snapshot: BackupSnapshotData,
        restoreRecord: BackupRecordEntity
    ) {
        val storeId = snapshot.store.storeId

        // 1. المتجر
        db.storeDao().upsertStore(snapshot.store)

        // 2. العملات وأسعار الصرف التاريخية
        if (snapshot.storeCurrencies.isNotEmpty()) {
            db.currencyDao().upsertStoreCurrencies(snapshot.storeCurrencies)
        }
        if (snapshot.exchangeRates.isNotEmpty()) {
            db.currencyDao().insertAllExchangeRates(snapshot.exchangeRates)
        }

        // 3. إعدادات النظام (توحيد السياسات المحاسبية المقفولة: منع المخزون السالب ومنع عرض التكلفة للكاشير)
        snapshot.settings?.let { rawSettings ->
            val policyEnforcedSettings = rawSettings.copy(
                allowNegativeStock = false,
                allowCashierViewCost = false
            )
            db.settingsDao().upsertSettings(policyEnforcedSettings)
        }

        // 4. المستخدمون (ضمان وجود جلسة نشطة واحدة على الأقل)
        val usersWithSession = if (snapshot.users.any { it.isCurrentSession && it.isActive }) {
            snapshot.users
        } else {
            val activeOwnerIdx = snapshot.users.indexOfFirst { it.role == "OWNER" && it.isActive }.takeIf { it >= 0 } ?: 0
            snapshot.users.mapIndexed { idx, user -> user.copy(isCurrentSession = idx == activeOwnerIdx) }
        }
        db.userDao().upsertAll(usersWithSession)

        // 5. سجل التدقيق وسجل النسخ الاحتياطي
        if (snapshot.auditLogs.isNotEmpty()) {
            db.auditLogDao().insertAll(snapshot.auditLogs)
        }
        if (snapshot.backupRecords.isNotEmpty()) {
            db.backupRecordDao().insertAll(snapshot.backupRecords)
        }
        db.backupRecordDao().insertBackupRecord(restoreRecord)

        // 6. المستودعات (تهيئة المستودع الافتراضي تلقائياً للنسخ الأقدم من V3)
        if (snapshot.warehouses.isEmpty()) {
            db.warehouseDao().insertWarehouseIfMissing(
                WarehouseEntity(
                    warehouseId = "WH-MAIN-$storeId",
                    storeId = storeId,
                    code = "MAIN",
                    name = "المستودع الرئيسي",
                    isDefault = true,
                    isActive = true,
                    createdAt = snapshot.store.createdAt,
                    updatedAt = snapshot.store.updatedAt
                )
            )
        } else {
            snapshot.warehouses.forEach { db.warehouseDao().insertWarehouse(it) }
        }

        // 7. تصنيفات المنتجات بترتيب طبولوجي (الأب قبل الأبناء)
        val sortedCategories = BackupSerializer.topologicallySortCategories(snapshot.productCategories)
            ?: throw StageRestoreValidationException("مرجع أب غير صالح أو حلقة دائرية في تصنيفات المنتجات.")
        sortedCategories.forEach { db.productCategoryDao().insertCategory(it) }

        // 8. وحدات القياس (تهيئة الوحدات القياسية الخمس تلقائياً للنسخ الأقدم من V3)
        if (snapshot.unitsOfMeasure.isEmpty()) {
            db.unitOfMeasureDao().insertUnitsIfMissing(
                defaultUnitsForStore(storeId, snapshot.store.createdAt, snapshot.store.updatedAt)
            )
        } else {
            snapshot.unitsOfMeasure.forEach { db.unitOfMeasureDao().insertUnit(it) }
        }

        // 9. الأصناف وتحويلات الوحدات والباركودات
        snapshot.products.forEach { db.productDao().insertProduct(it) }
        if (snapshot.productUnitConversions.isNotEmpty()) {
            db.productDao().insertUnitConversions(snapshot.productUnitConversions)
        }
        if (snapshot.productBarcodes.isNotEmpty()) {
            db.productDao().insertBarcodes(snapshot.productBarcodes)
        }

        // 10. رؤوس حركات المخزون (Append-Only)
        val orderedMovements = snapshot.stockMovements.sortedWith(
            compareBy({ it.createdAt }, { it.movementTimestamp }, { it.movementId })
        )
        orderedMovements.forEach { db.stockLedgerDao().insertMovement(it) }

        // 11. تهيئة صفوف stock_balances الصفرية (خاضعة لـ trg_sb_validate_insert)
        val ledgerDao = db.stockLedgerDao()
        val allBalanceKeys = LinkedHashSet<Pair<String, String>>()
        snapshot.stockBalances.forEach { allBalanceKeys.add(it.warehouseId to it.productId) }
        snapshot.stockMovementLines.forEach { allBalanceKeys.add(it.warehouseId to it.productId) }

        val balanceByKey = snapshot.stockBalances.associateBy { it.warehouseId to it.productId }
        val movementById = snapshot.stockMovements.associateBy { it.movementId }

        for ((warehouseId, productId) in allBalanceKeys) {
            val origBal = balanceByKey[warehouseId to productId]
            ledgerDao.insertZeroBalanceIfMissing(
                StockBalanceEntity(
                    storeId = storeId,
                    warehouseId = warehouseId,
                    productId = productId,
                    qtyOnHand = WacCalculator.ZERO_QTY,
                    totalCostValue = WacCalculator.ZERO_VALUE,
                    avgUnitCost = WacCalculator.ZERO_WAC,
                    lastLedgerSeq = 0L,
                    lastMovementAt = null,
                    updatedAt = origBal?.updatedAt ?: snapshot.store.updatedAt
                )
            )
        }

        // 12. إعادة تشغيل سطور الدفتر بتسلسل ledger_seq ASC لكل (warehouseId, productId)
        // عبر المشغّلات الحقيقية trg_sml_validate_insert ثم trg_sb_validate_update
        val linesByKey = snapshot.stockMovementLines.groupBy { it.warehouseId to it.productId }
        for ((key, rawLines) in linesByKey) {
            val orderedLines = rawLines.sortedBy { it.ledgerSeq }
            var expectedOldSeq = 0L
            for (line in orderedLines) {
                if (line.ledgerSeq != expectedOldSeq + 1L) {
                    throw StageRestoreValidationException(
                        "خلل تسلسل ledger_seq أثناء الاستعادة للمنتج ${key.second}: المتوقع ${expectedOldSeq + 1L} والموجود ${line.ledgerSeq}"
                    )
                }
                ledgerDao.insertMovementLine(line)

                val movementTs = movementById[line.movementId]?.movementTimestamp ?: line.createdAt
                val origUpdatedAt = balanceByKey[key]?.updatedAt ?: line.createdAt
                val updatedRows = ledgerDao.updateBalanceChecked(
                    storeId = line.storeId,
                    warehouseId = line.warehouseId,
                    productId = line.productId,
                    expectedOldSeq = expectedOldSeq,
                    newLedgerSeq = line.ledgerSeq,
                    qtyAfter = line.qtyAfter,
                    valueAfter = line.valueAfter,
                    wacAfter = line.wacAfter,
                    movementTimestamp = movementTs,
                    updatedAt = origUpdatedAt
                )
                if (updatedRows != 1) {
                    throw StageRestoreValidationException("فشل تحديث stock_balances بالتسلسل الحتمي أثناء الاستعادة.")
                }
                expectedOldSeq = line.ledgerSeq
            }
        }

        // التحقق من تطابق الأرصدة النهائية داخل قاعدة البيانات المرحلية مع لقطة النسخة الاحتياطية
        for (expectedBal in snapshot.stockBalances) {
            val actualBal = ledgerDao.getBalance(expectedBal.storeId, expectedBal.warehouseId, expectedBal.productId)
                ?: throw StageRestoreValidationException("رصيد الصنف ${expectedBal.productId} مفقود بعد إعادة تشغيل الدفتر.")
            if (actualBal.lastLedgerSeq != expectedBal.lastLedgerSeq ||
                actualBal.qtyOnHand.compareTo(expectedBal.qtyOnHand) != 0 ||
                actualBal.totalCostValue.compareTo(expectedBal.totalCostValue) != 0 ||
                actualBal.avgUnitCost.compareTo(expectedBal.avgUnitCost) != 0
            ) {
                throw StageRestoreValidationException(
                    "عدم تطابق رصيد الصنف ${expectedBal.productId} بعد الاستعادة المرحلية."
                )
            }
        }

        // 13. دفعات الصلاحية (خاضعة لـ trg_batches_no_negative_insert)
        snapshot.productBatches.forEach { db.stockLedgerDao().insertBatch(it) }
    }

    internal fun verifyOpenedDatabaseIntegrity(db: SupportSQLiteDatabase) {
        verifySqliteIntegrityAndTriggers(db)
    }

    private suspend fun reconcileOobAndSurfaceFailure(
        appContext: Context,
        databaseHolder: DatabaseHolder,
        storeId: String,
        users: List<UserAccount>,
        sourceTag: String
    ) {
        val reconcileRes = OwnerRecoveryVerifierStore.reconcileStoreOwners(
            context = appContext,
            storeId = storeId,
            authoritativeUsers = users
        )
        if (reconcileRes.isSuccess) {
            databaseHolder.updateOobVerifierHealth(OobVerifierHealth.HEALTHY)
        } else {
            val errMsg = reconcileRes.exceptionOrNull()?.message.orEmpty()
            databaseHolder.updateOobVerifierHealth(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT)
            runCatching {
                val activeOwner = users.firstOrNull { it.role.name == "OWNER" && it.isActive }
                databaseHolder.peekDatabaseOrNull()?.auditLogDao()?.insertLog(
                    AuditLogEntity(
                        logId = UUID.randomUUID().toString(),
                        storeId = storeId,
                        actorUserId = activeOwner?.userId ?: "SYSTEM",
                        actorName = activeOwner?.fullName ?: "النظام",
                        actorRole = activeOwner?.role?.name ?: "OWNER",
                        action = AuditAction.SETTINGS_UPDATED.name,
                        entityType = AuditEntityType.SECURITY.name,
                        entityId = storeId,
                        summary = "تحذير أمني ($sourceTag): تم اعتماد قاعدة البيانات المستعادة، لكن فشلت مصالحة مخزن تفويض المالك الخارجي؛ يُرجى تنفيذ إعادة تأسيس مفتاح الاستعادة (Path A): $errMsg",
                        financialAmount = null,
                        timestamp = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    private fun verifySqliteIntegrityAndTriggers(db: SupportSQLiteDatabase) {
        // فحص PRAGMA foreign_key_check
        db.query("PRAGMA foreign_key_check").use { cursor ->
            if (cursor.moveToFirst()) {
                val table = cursor.getString(0)
                val rowId = cursor.getLong(1)
                val parent = cursor.getString(2)
                throw StageRestoreValidationException(
                    "انتهاك مفتاح أجنبي (FK violation) في الجدول $table صف $rowId مرجع $parent."
                )
            }
        }

        // فحص PRAGMA integrity_check
        db.query("PRAGMA integrity_check").use { cursor ->
            if (!cursor.moveToFirst() || cursor.count != 1 || !cursor.getString(0).equals("ok", ignoreCase = true)) {
                val msg = if (cursor.count > 0 && cursor.moveToFirst()) cursor.getString(0) else "unknown"
                throw StageRestoreValidationException("فشل فحص سلامة SQLite (integrity_check=$msg).")
            }
        }

        // التحقق الفعلي من قابلية القراءة من الجداول الأساسية
        db.query("SELECT count(*) FROM stores").use { cursor ->
            if (!cursor.moveToFirst()) {
                throw StageRestoreValidationException("تعذرت قراءة جدول stores بعد إعادة الفتح.")
            }
        }

        // التحقق من وجود جميع الـ 16 Trigger المحاسبية والأمنية
        val presentTriggers = HashSet<String>()
        db.query("SELECT name FROM sqlite_master WHERE type = 'trigger'").use { cursor ->
            while (cursor.moveToNext()) {
                presentTriggers.add(cursor.getString(0))
            }
        }
        val missingTriggers = InventorySchemaTriggers.ALL_TRIGGER_NAMES - presentTriggers
        if (missingTriggers.isNotEmpty()) {
            throw StageRestoreValidationException("مشغّلات حماية ناقصة بعد الاستعادة: ${missingTriggers.joinToString()}")
        }
    }

    private fun defaultUnitsForStore(storeId: String, createdAt: Long, updatedAt: Long): List<UnitOfMeasureEntity> = listOf(
        UnitOfMeasureEntity("UOM-PCS-$storeId", storeId, "PCS", "حبة", false, true, createdAt, updatedAt),
        UnitOfMeasureEntity("UOM-PACK-$storeId", storeId, "PACK", "باكت", false, true, createdAt, updatedAt),
        UnitOfMeasureEntity("UOM-CTN-$storeId", storeId, "CTN", "كرتون", false, true, createdAt, updatedAt),
        UnitOfMeasureEntity("UOM-KG-$storeId", storeId, "KG", "كيلو", true, true, createdAt, updatedAt),
        UnitOfMeasureEntity("UOM-LTR-$storeId", storeId, "LTR", "لتر", true, true, createdAt, updatedAt)
    )
}
