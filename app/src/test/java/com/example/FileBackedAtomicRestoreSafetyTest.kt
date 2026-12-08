package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.backup.BackupSerializer
import com.example.data.backup.BackupSnapshotData
import com.example.data.backup.StagedAtomicRestoreEngine
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.InventorySchemaTriggers
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.BackupRecordEntity
import com.example.data.repository.BackupRepositoryImpl
import com.example.data.repository.StoreRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.Currency
import com.example.domain.usecase.InitializeStoreUseCase
import com.example.domain.usecase.StoreInitializationRequest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * اختبارات السلامة وحقن الأعطال لمحرك الاستعادة الذرية الملفية (Phase 7.1-C.4).
 *
 * جميع الاختبارات تعمل على قواعد بيانات Room/SQLite ملفية معزولة ومؤقتة (isolated temp DBs)
 * مع تفعيل كامل للـ 16 SQLite Trigger ووضع WAL، ولا تمس أي قاعدة بيانات حية.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FileBackedAtomicRestoreSafetyTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private data class IsolatedScenario(
        val dbName: String,
        val dbFile: File,
        val holder: DatabaseHolder,
        val originalStoreId: String,
        val originalStoreName: String,
        val originalOpeningCapital: String,
        val targetSnapshot: BackupSnapshotData,
        val targetStoreName: String,
        val targetOpeningCapital: String,
        val restoreRecord: BackupRecordEntity
    )

    private fun openFileBackedRoom(dbName: String): SmartGroceryDatabase =
        Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()

    private suspend fun createScenario(
        tag: String,
        reopenFactory: ((Context, String) -> SmartGroceryDatabase)? = null
    ): IsolatedScenario {
        val uniqueId = "${tag}_${System.currentTimeMillis()}_${System.nanoTime()}"
        val liveDbName = "test_c4_live_$uniqueId.db"
        val sourceDbName = "test_c4_source_$uniqueId.db"
        val liveDbFile = context.getDatabasePath(liveDbName)

        val originalStoreName = "متجر الأصل الحي - $tag"
        val originalCapital = "150000.25"
        val targetStoreName = "متجر النسخة المستعادة - $tag"
        val targetCapital = "480000.75"

        // 1. بناء وتعبئة قاعدة البيانات الحية الأصلية مع دفتر مخزون فعلي و16 Trigger
        val initialLiveDb = openFileBackedRoom(liveDbName)
        val holder = DatabaseHolder(
            context = context,
            initialDatabase = initialLiveDb,
            reopenFactory = reopenFactory ?: { _, name -> openFileBackedRoom(name) }
        )
        val storeRepo = StoreRepositoryImpl(holder)
        val initUseCase = InitializeStoreUseCase(storeRepo)
        val origInit = initUseCase(
            StoreInitializationRequest(
                storeName = originalStoreName,
                commercialRegistration = "CR-ORIG-$tag",
                taxNumber = "TAX-ORIG-$tag",
                phone = "777100200",
                address = "صنعاء - الأصل",
                currency = Currency.YER_NEW,
                openingCapitalInput = originalCapital,
                defaultTaxRateInput = "5.00",
                ownerFullName = "أحمد الأصلي",
                ownerUsername = "orig_owner",
                ownerPin = "1234"
            )
        )
        assertTrue("Original store init must succeed", origInit is AppResult.Success)
        val origStore = (origInit as AppResult.Success).data

        // 2. بناء لقطة النسخة الاحتياطية الهدف من قاعدة معزولة أخرى عبر BackupRepositoryImpl الحقيقي
        val sourceDb = openFileBackedRoom(sourceDbName)
        val sourceHolder = DatabaseHolder(
            context = context,
            initialDatabase = sourceDb,
            reopenFactory = { _, name -> openFileBackedRoom(name) }
        )
        val targetSnapshot = try {
            val targetInit = InitializeStoreUseCase(StoreRepositoryImpl(sourceHolder))(
                StoreInitializationRequest(
                    storeName = targetStoreName,
                    commercialRegistration = "CR-NEW-$tag",
                    taxNumber = "TAX-NEW-$tag",
                    phone = "777900800",
                    address = "عدن - النسخة المستعادة",
                    currency = Currency.SAR,
                    openingCapitalInput = targetCapital,
                    defaultTaxRateInput = "15.00",
                    ownerFullName = "سالم المستعاد",
                    ownerUsername = "new_owner",
                    ownerPin = "5678"
                )
            )
            assertTrue("Target store init must succeed", targetInit is AppResult.Success)
            val targetStore = (targetInit as AppResult.Success).data
            val targetOwner = UserRepositoryImpl(sourceHolder).getActiveUser(targetStore.storeId)!!

            val backupRes = BackupRepositoryImpl(context, sourceHolder).buildBackupPayload(targetStore.storeId, targetOwner)
            assertTrue("Target backup export must succeed: $backupRes", backupRes is AppResult.Success)
            val json = (backupRes as AppResult.Success).data.jsonContent
            val parsed = BackupSerializer.deserializeAndVerify(json)
            assertTrue("Target backup parse must succeed: $parsed", parsed is AppResult.Success)
            (parsed as AppResult.Success).data
        } finally {
            runCatching { sourceHolder.db.close() }
            cleanupDbPrefix(sourceDbName)
        }

        val restoreRecord = BackupRecordEntity(
            backupId = "RST-${UUID.randomUUID()}",
            storeId = targetSnapshot.store.storeId,
            fileName = "restore_$tag.json",
            operationType = "RESTORED_FILE",
            schemaVersion = targetSnapshot.schemaVersion,
            recordCount = targetSnapshot.totalRecordCount,
            sizeBytes = 2048L,
            checksumSha256 = targetSnapshot.checksumSha256,
            createdByUserId = targetSnapshot.users.first().userId,
            createdByName = targetSnapshot.users.first().fullName,
            createdAt = System.currentTimeMillis()
        )

        return IsolatedScenario(
            dbName = liveDbName,
            dbFile = liveDbFile,
            holder = holder,
            originalStoreId = origStore.storeId,
            originalStoreName = originalStoreName,
            originalOpeningCapital = originalCapital,
            targetSnapshot = targetSnapshot,
            targetStoreName = targetStoreName,
            targetOpeningCapital = targetCapital,
            restoreRecord = restoreRecord
        )
    }

    private fun cleanupDbPrefix(dbName: String) {
        val dbFile = context.getDatabasePath(dbName)
        val parent = dbFile.parentFile ?: return
        parent.listFiles()?.forEach { candidate ->
            if (candidate.name == dbName || candidate.name.startsWith("$dbName-") || candidate.name.startsWith("$dbName.")) {
                candidate.delete()
            }
        }
    }

    private fun findRollbackArtifacts(liveDbFile: File): List<File> {
        val parent = liveDbFile.parentFile ?: return emptyList()
        return parent.listFiles()
            ?.filter { it.name.startsWith("${liveDbFile.name}.rollback_") && !it.name.endsWith(".tmp") }
            .orEmpty()
    }

    private fun assertFullSqliteIntegrityAnd16Triggers(db: SupportSQLiteDatabase) {
        db.query("PRAGMA integrity_check").use { cursor ->
            assertTrue("integrity_check must return a row", cursor.moveToFirst())
            assertEquals("integrity_check must return exactly 1 row", 1, cursor.count)
            assertEquals("ok", cursor.getString(0).lowercase())
        }

        db.query("PRAGMA foreign_key_check").use { cursor ->
            assertFalse("foreign_key_check must return 0 violations", cursor.moveToFirst())
        }

        val triggers = HashSet<String>()
        db.query("SELECT name FROM sqlite_master WHERE type = 'trigger'").use { cursor ->
            while (cursor.moveToNext()) {
                triggers.add(cursor.getString(0))
            }
        }
        assertEquals("All 16 integrity triggers must be present", 16, InventorySchemaTriggers.ALL_TRIGGER_NAMES.size)
        val missing = InventorySchemaTriggers.ALL_TRIGGER_NAMES - triggers
        assertTrue("Missing integrity triggers: $missing", missing.isEmpty())
    }

    private suspend fun assertOriginalDataIntact(scenario: IsolatedScenario) {
        val store = scenario.holder.db.storeDao().getActiveStore()
        assertNotNull("Original store must exist and not be an empty DB", store)
        assertEquals(scenario.originalStoreName, store!!.name)
        assertEquals(scenario.originalOpeningCapital, store.openingCapital.toPlainString())
        assertEquals(Currency.YER_NEW.code, store.currencyCode)
        assertFullSqliteIntegrityAnd16Triggers(scenario.holder.db.openHelper.writableDatabase)
    }

    private suspend fun assertTargetDataCommitted(scenario: IsolatedScenario) {
        val store = scenario.holder.db.storeDao().getActiveStore()
        assertNotNull("Restored store must exist", store)
        assertEquals(scenario.targetStoreName, store!!.name)
        assertEquals(scenario.targetOpeningCapital, store.openingCapital.toPlainString())
        assertEquals(Currency.SAR.code, store.currencyCode)
        assertFullSqliteIntegrityAnd16Triggers(scenario.holder.db.openHelper.writableDatabase)
    }

    // =========================================================================
    // Positive Baseline: Full File-Backed Staged Atomic Restore
    // =========================================================================

    @Test
    fun happyPath_fileBackedStagedAtomicRestore_commitsNewDataAndPreserves16TriggersAndIntegrity() = runTest {
        val scenario = createScenario("happy_path")
        try {
            val result = StagedAtomicRestoreEngine.execute(
                context = context,
                databaseHolder = scenario.holder,
                snapshot = scenario.targetSnapshot,
                restoreRecord = scenario.restoreRecord
            )
            assertTrue("Happy-path file-backed restore must succeed: $result", result is AppResult.Success)
            assertFalse(scenario.holder.isRecoveryUnverified.value)
            assertTargetDataCommitted(scenario)
            assertTrue("Rollback artifacts must be cleaned after verified commit", findRollbackArtifacts(scenario.dbFile).isEmpty())
        } finally {
            runCatching { scenario.holder.db.close() }
            cleanupDbPrefix(scenario.dbName)
        }
    }

    // =========================================================================
    // Test A: Failure before original DB is secured
    // =========================================================================

    @Test
    fun testA_failureBeforeOriginalDbIsSecured_preservesLiveDbAndAllOriginalRecords() = runTest {
        val scenario = createScenario("test_a")
        try {
            val failingOps = object : StagedAtomicRestoreEngine.RestoreFileOps by StagedAtomicRestoreEngine.DefaultRestoreFileOps {
                override fun closeDatabase(db: SmartGroceryDatabase) {
                    throw IOException("Simulated failure before securing original DB")
                }
            }

            val result = StagedAtomicRestoreEngine.executeWithOps(
                context = context,
                databaseHolder = scenario.holder,
                snapshot = scenario.targetSnapshot,
                restoreRecord = scenario.restoreRecord,
                fileOps = failingOps
            )

            assertTrue("Must return AppResult.Error", result is AppResult.Error)
            val err = result as AppResult.Error
            assertEquals(AppErrorCode.BACKUP_INTEGRITY_ERROR, err.code)
            assertFalse(scenario.holder.isRecoveryUnverified.value)
            assertTrue("Live DB file must NOT be deleted", scenario.dbFile.exists() && scenario.dbFile.length() > 0L)
            assertOriginalDataIntact(scenario)
        } finally {
            runCatching { scenario.holder.db.close() }
            cleanupDbPrefix(scenario.dbName)
        }
    }

    // =========================================================================
    // Test B: Failure during original DB copy/move (partial bytes written)
    // =========================================================================

    @Test
    fun testB_failureDuringOriginalDbCopy_partialRollbackIgnoredAndOriginalRecovered() = runTest {
        val scenario = createScenario("test_b")
        try {
            val failingOps = object : StagedAtomicRestoreEngine.RestoreFileOps by StagedAtomicRestoreEngine.DefaultRestoreFileOps {
                override fun copyFileToTemp(source: File, tempDestination: File) {
                    if (tempDestination.name.contains(".rollback_")) {
                        tempDestination.parentFile?.mkdirs()
                        FileOutputStream(tempDestination).use { out ->
                            out.write(ByteArray(128) { 0x5A })
                            out.flush()
                        }
                        throw IOException("Simulated IOException after partial bytes written to rollback temp")
                    }
                    StagedAtomicRestoreEngine.DefaultRestoreFileOps.copyFileToTemp(source, tempDestination)
                }
            }

            val result = StagedAtomicRestoreEngine.executeWithOps(
                context = context,
                databaseHolder = scenario.holder,
                snapshot = scenario.targetSnapshot,
                restoreRecord = scenario.restoreRecord,
                fileOps = failingOps
            )

            assertTrue("Must return AppResult.Error", result is AppResult.Error)
            val err = result as AppResult.Error
            assertEquals(AppErrorCode.BACKUP_INTEGRITY_ERROR, err.code)
            assertFalse(scenario.holder.isRecoveryUnverified.value)
            assertTrue("Original live DB file must remain intact on disk", scenario.dbFile.exists() && scenario.dbFile.length() > 0L)
            assertTrue("Partial rollback artifact must not be left promoted", findRollbackArtifacts(scenario.dbFile).isEmpty())
            assertOriginalDataIntact(scenario)
        } finally {
            runCatching { scenario.holder.db.close() }
            cleanupDbPrefix(scenario.dbName)
        }
    }

    // =========================================================================
    // Test C: Failure during staged DB installation (partial staged copy)
    // =========================================================================

    @Test
    fun testC_failureDuringStagedDbInstallation_partialStageRejectedAndOriginalRecovered() = runTest {
        val scenario = createScenario("test_c")
        try {
            val failingOps = object : StagedAtomicRestoreEngine.RestoreFileOps by StagedAtomicRestoreEngine.DefaultRestoreFileOps {
                override fun copyFileToTemp(source: File, tempDestination: File) {
                    if (tempDestination.name.contains(".stage_install_")) {
                        tempDestination.parentFile?.mkdirs()
                        FileOutputStream(tempDestination).use { out ->
                            out.write(ByteArray(256) { 0x33 })
                            out.flush()
                        }
                        throw IOException("Simulated IOException during partial staged DB installation")
                    }
                    StagedAtomicRestoreEngine.DefaultRestoreFileOps.copyFileToTemp(source, tempDestination)
                }
            }

            val result = StagedAtomicRestoreEngine.executeWithOps(
                context = context,
                databaseHolder = scenario.holder,
                snapshot = scenario.targetSnapshot,
                restoreRecord = scenario.restoreRecord,
                fileOps = failingOps
            )

            assertTrue("Must return AppResult.Error", result is AppResult.Error)
            val err = result as AppResult.Error
            assertEquals(AppErrorCode.BACKUP_INTEGRITY_ERROR, err.code)
            assertFalse(scenario.holder.isRecoveryUnverified.value)
            assertOriginalDataIntact(scenario)
        } finally {
            runCatching { scenario.holder.db.close() }
            cleanupDbPrefix(scenario.dbName)
        }
    }

    // =========================================================================
    // Test D: Reopen failure (first reopen after stage install fails)
    // =========================================================================

    @Test
    fun testD_reopenFailureAfterStageInstall_rollsBackSafelyAndVerifiesOriginalDb() = runTest {
        val reopenCalls = AtomicInteger(0)
        val scenario = createScenario(
            tag = "test_d",
            reopenFactory = { _, name ->
                val attempt = reopenCalls.incrementAndGet()
                if (attempt == 1) {
                    throw IllegalStateException("Simulated Room reopen failure on staged DB (attempt 1)")
                }
                openFileBackedRoom(name)
            }
        )
        try {
            val result = StagedAtomicRestoreEngine.execute(
                context = context,
                databaseHolder = scenario.holder,
                snapshot = scenario.targetSnapshot,
                restoreRecord = scenario.restoreRecord
            )

            assertTrue("Must return AppResult.Error", result is AppResult.Error)
            val err = result as AppResult.Error
            assertEquals(AppErrorCode.BACKUP_INTEGRITY_ERROR, err.code)
            assertEquals("Expected 1 failed stage reopen + 1 verified rollback reopen", 2, reopenCalls.get())
            assertFalse(scenario.holder.isRecoveryUnverified.value)
            assertOriginalDataIntact(scenario)
        } finally {
            runCatching { scenario.holder.db.close() }
            cleanupDbPrefix(scenario.dbName)
        }
    }

    // =========================================================================
    // Test E: Post-swap validation failure (integrity/trigger check fails after opening staged DB)
    // =========================================================================

    @Test
    fun testE_postSwapValidationFailure_rejectsUnverifiedStageAndRecoversOriginalDb() = runTest {
        val scenario = createScenario("test_e")
        try {
            val verifyOpenedCalls = AtomicInteger(0)
            val failingOps = object : StagedAtomicRestoreEngine.RestoreFileOps by StagedAtomicRestoreEngine.DefaultRestoreFileOps {
                override fun verifyOpenedDatabase(db: SupportSQLiteDatabase) {
                    val call = verifyOpenedCalls.incrementAndGet()
                    if (call == 1) {
                        throw IllegalStateException("Simulated post-swap integrity/trigger validation failure")
                    }
                    StagedAtomicRestoreEngine.DefaultRestoreFileOps.verifyOpenedDatabase(db)
                }
            }

            val result = StagedAtomicRestoreEngine.executeWithOps(
                context = context,
                databaseHolder = scenario.holder,
                snapshot = scenario.targetSnapshot,
                restoreRecord = scenario.restoreRecord,
                fileOps = failingOps
            )

            assertTrue("Must return AppResult.Error", result is AppResult.Error)
            val err = result as AppResult.Error
            assertEquals(AppErrorCode.BACKUP_INTEGRITY_ERROR, err.code)
            assertEquals("Expected 1 failed stage verification + 1 passed rollback verification", 2, verifyOpenedCalls.get())
            assertFalse(scenario.holder.isRecoveryUnverified.value)
            assertOriginalDataIntact(scenario)
        } finally {
            runCatching { scenario.holder.db.close() }
            cleanupDbPrefix(scenario.dbName)
        }
    }

    // =========================================================================
    // Test F: Cleanup failure after successful validation & commit
    // =========================================================================

    @Test
    fun testF_cleanupFailureAfterVerifiedCommit_preservesCommittedLiveDbWithoutRollback() = runTest {
        val scenario = createScenario("test_f")
        try {
            val failedDeletes = AtomicInteger(0)
            val failingCleanupOps = object : StagedAtomicRestoreEngine.RestoreFileOps by StagedAtomicRestoreEngine.DefaultRestoreFileOps {
                override fun deleteSqliteFamily(dbFile: File): Boolean {
                    failedDeletes.incrementAndGet()
                    throw IOException("Simulated permission error during post-commit cleanup of ${dbFile.name}")
                }
            }

            val result = StagedAtomicRestoreEngine.executeWithOps(
                context = context,
                databaseHolder = scenario.holder,
                snapshot = scenario.targetSnapshot,
                restoreRecord = scenario.restoreRecord,
                fileOps = failingCleanupOps
            )

            assertTrue("Verified commit MUST succeed even when post-commit temp cleanup fails: $result", result is AppResult.Success)
            assertTrue("Cleanup failure must have been exercised", failedDeletes.get() >= 2)
            assertFalse(scenario.holder.isRecoveryUnverified.value)
            assertTrue("Verified live DB file must remain intact", scenario.dbFile.exists() && scenario.dbFile.length() > 0L)
            assertTargetDataCommitted(scenario)
        } finally {
            runCatching { scenario.holder.db.close() }
            cleanupDbPrefix(scenario.dbName)
        }
    }

    // =========================================================================
    // Test G: Rollback failure (reopen fails AND rollback copy/reopen fails)
    // =========================================================================

    @Test
    fun testG_rollbackFailure_preservesRollbackArtifactRefusesEmptyDbAndReturnsCriticalError() = runTest {
        val reopenCalls = AtomicInteger(0)
        val scenario = createScenario(
            tag = "test_g_reopen",
            reopenFactory = { _, _ ->
                val attempt = reopenCalls.incrementAndGet()
                throw IllegalStateException("Simulated persistent Room reopen failure (attempt $attempt)")
            }
        )
        try {
            val result = StagedAtomicRestoreEngine.execute(
                context = context,
                databaseHolder = scenario.holder,
                snapshot = scenario.targetSnapshot,
                restoreRecord = scenario.restoreRecord
            )

            assertTrue("Must return AppResult.Error", result is AppResult.Error)
            val err = result as AppResult.Error
            assertEquals(
                "Rollback failure MUST return CRITICAL_RECOVERY_UNVERIFIED",
                AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED,
                err.code
            )
            assertTrue("DatabaseHolder must flag unverified recovery", scenario.holder.isRecoveryUnverified.value)
            assertTrue("Message must warn that recovery is unverified", err.message.contains("التعافي غير مُتحقَّق منه"))
            assertNotNull("Primary cause must be attached", err.cause)
            assertTrue(
                "Rollback exception must NOT be swallowed (must be attached as suppressed)",
                err.cause!!.suppressedExceptions.isNotEmpty()
            )
            assertEquals("Both stage reopen and rollback reopen must have been attempted", 2, reopenCalls.get())

            // ملف التراجع يجب أن يبقى محفوظاً وسليماً 100% للتدخل اليدوي أو الاستعادة اللاحقة
            val rollbackArtifacts = findRollbackArtifacts(scenario.dbFile)
            assertEquals("Exactly one intact rollback file must be preserved", 1, rollbackArtifacts.size)
            val preservedRollback = rollbackArtifacts.first()
            assertTrue(preservedRollback.exists() && preservedRollback.length() > 0L)
            StagedAtomicRestoreEngine.DefaultRestoreFileOps.verifyStandaloneSqliteFile(
                preservedRollback,
                requireAllTriggers = true
            )

            // التأكد الفعلي من أن ملف التراجع المحفوظ يحتوي بيانات المتجر الأصلية كاملة وليس فارغاً
            SQLiteDatabase.openDatabase(preservedRollback.path, null, SQLiteDatabase.OPEN_READONLY).use { roDb ->
                roDb.rawQuery("SELECT name, opening_capital FROM stores", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(scenario.originalStoreName, cursor.getString(0))
                    assertEquals(scenario.originalOpeningCapital, cursor.getString(1))
                }
            }
        } finally {
            runCatching { scenario.holder.db.close() }
            cleanupDbPrefix(scenario.dbName)
        }
    }

    @Test
    fun testG2_rollbackCopyFailure_preservesRollbackArtifactAndReturnsCriticalError() = runTest {
        val reopenCalls = AtomicInteger(0)
        val scenario = createScenario(
            tag = "test_g_copy",
            reopenFactory = { _, name ->
                if (reopenCalls.incrementAndGet() == 1) {
                    throw IllegalStateException("Simulated stage reopen failure")
                }
                openFileBackedRoom(name)
            }
        )
        try {
            val failingRollbackCopyOps = object : StagedAtomicRestoreEngine.RestoreFileOps by StagedAtomicRestoreEngine.DefaultRestoreFileOps {
                override fun copyFileToTemp(source: File, tempDestination: File) {
                    if (tempDestination.name.contains(".restore_tmp_")) {
                        throw IOException("Simulated I/O error during rollback file restoration copy")
                    }
                    StagedAtomicRestoreEngine.DefaultRestoreFileOps.copyFileToTemp(source, tempDestination)
                }
            }

            val result = StagedAtomicRestoreEngine.executeWithOps(
                context = context,
                databaseHolder = scenario.holder,
                snapshot = scenario.targetSnapshot,
                restoreRecord = scenario.restoreRecord,
                fileOps = failingRollbackCopyOps
            )

            assertTrue("Must return AppResult.Error", result is AppResult.Error)
            val err = result as AppResult.Error
            assertEquals(AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED, err.code)
            assertTrue(scenario.holder.isRecoveryUnverified.value)
            assertTrue(err.cause?.suppressedExceptions?.isNotEmpty() == true)

            val rollbackArtifacts = findRollbackArtifacts(scenario.dbFile)
            assertEquals("Rollback file must be preserved untouched on rollback copy failure", 1, rollbackArtifacts.size)
            StagedAtomicRestoreEngine.DefaultRestoreFileOps.verifyStandaloneSqliteFile(
                rollbackArtifacts.first(),
                requireAllTriggers = true
            )
        } finally {
            runCatching { scenario.holder.db.close() }
            cleanupDbPrefix(scenario.dbName)
        }
    }

    // =========================================================================
    // Test H: WAL checkpoint failure / busy reader on real file-backed WAL DB
    // =========================================================================

    @Test
    fun testH_walCheckpointBusyReader_abortsSwapPreservesWalSidecarsAndZeroDataLoss() = runTest {
        val scenario = createScenario("test_h_wal")
        var busyReaderDb: SQLiteDatabase? = null
        try {
            // 1. تأكيد أن القاعدة الحية تعمل بوضع WAL
            scenario.holder.db.openHelper.writableDatabase.query("PRAGMA journal_mode").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("wal", cursor.getString(0).lowercase())
            }

            // 2. فتح اتصال قارئ متزامن حقيقي يمسك معاملة قراءة نشطة على لقطة WAL الحالية
            busyReaderDb = SQLiteDatabase.openDatabase(
                scenario.dbFile.path,
                null,
                SQLiteDatabase.OPEN_READONLY
            )
            busyReaderDb.beginTransactionNonExclusive()
            busyReaderDb.rawQuery("SELECT store_id, name FROM stores", null).use { cursor ->
                assertTrue("Busy reader must observe committed store", cursor.moveToFirst())
            }

            // 3. كتابة سجل التزام جديد (committed record) في WAL أثناء انشغال القارئ المتزامن
            val walOnlyAuditId = "AUD-WAL-CRITICAL-${UUID.randomUUID()}"
            val walOnlySummary = "التزام WAL حرج يجب ألا يُفقد أبداً عند انشغال القارئ"
            val origOwner = UserRepositoryImpl(scenario.holder).getActiveUser(scenario.originalStoreId)!!
            scenario.holder.db.auditLogDao().insertLog(
                AuditLogEntity(
                    logId = walOnlyAuditId,
                    storeId = scenario.originalStoreId,
                    actorUserId = origOwner.userId,
                    actorName = origOwner.fullName,
                    actorRole = origOwner.role.name,
                    action = "WAL_SAFETY_MARKER",
                    entityType = "STORE",
                    entityId = scenario.originalStoreId,
                    summary = walOnlySummary,
                    financialAmount = null,
                    timestamp = System.currentTimeMillis()
                )
            )

            val walFile = File("${scenario.dbFile.path}-wal")
            val shmFile = File("${scenario.dbFile.path}-shm")
            assertTrue("WAL sidecar file must exist with committed frames", walFile.exists() && walFile.length() > 0L)

            // 4. محاولة الاستبدال الذري باستخدام DefaultRestoreFileOps الحقيقي (بدون أي تزوير!)
            // يجب أن يرجع PRAGMA wal_checkpoint(TRUNCATE) القيمة busy=1 ويُلغي التبديل فوراً
            val result = StagedAtomicRestoreEngine.execute(
                context = context,
                databaseHolder = scenario.holder,
                snapshot = scenario.targetSnapshot,
                restoreRecord = scenario.restoreRecord
            )

            assertTrue("Swap must abort safely when WAL checkpoint is blocked: $result", result is AppResult.Error)
            val err = result as AppResult.Error
            assertEquals(AppErrorCode.DATABASE_ERROR, err.code)
            assertTrue("Error message must explicitly mention WAL checkpoint block", err.message.contains("WAL"))
            assertFalse(scenario.holder.isRecoveryUnverified.value)

            // 5. ملفات WAL و SHM لم تُحذف إطلاقاً!
            assertTrue("WAL file must NOT be deleted on aborted checkpoint", walFile.exists() && walFile.length() > 0L)
            assertTrue("SHM file must NOT be deleted on aborted checkpoint", shmFile.exists())

            // 6. تحرير القارئ المتزامن والتحقق من عدم فقدان أي سجل مُلتزَم (بما فيه سجل WAL الأخير)
            busyReaderDb.endTransaction()
            busyReaderDb.close()
            busyReaderDb = null

            assertOriginalDataIntact(scenario)
            val allAudits = scenario.holder.db.auditLogDao().getAllLogsForStore(scenario.originalStoreId)
            assertTrue(
                "Committed WAL-only audit record MUST still exist with zero data loss",
                allAudits.any { it.logId == walOnlyAuditId && it.summary == walOnlySummary }
            )

            // 7. التحقق من قاعدة تقييم WalCheckpointResult الحتمية
            assertTrue(StagedAtomicRestoreEngine.WalCheckpointResult(busy = 0, logFrames = 4, checkpointedFrames = 4).isSafeForFileSwap)
            assertTrue(StagedAtomicRestoreEngine.WalCheckpointResult(busy = 0, logFrames = -1, checkpointedFrames = -1).isSafeForFileSwap)
            assertFalse(StagedAtomicRestoreEngine.WalCheckpointResult(busy = 1, logFrames = 4, checkpointedFrames = 4).isSafeForFileSwap)
            assertFalse(StagedAtomicRestoreEngine.WalCheckpointResult(busy = 0, logFrames = 4, checkpointedFrames = 2).isSafeForFileSwap)
        } finally {
            runCatching {
                busyReaderDb?.let { reader ->
                    if (reader.inTransaction()) reader.endTransaction()
                    reader.close()
                }
            }
            runCatching { scenario.holder.db.close() }
            cleanupDbPrefix(scenario.dbName)
        }
    }
}
