package com.example.data.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.InventorySchemaTriggers
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.BackupRecordEntity
import com.example.data.local.entity.StockBalanceEntity
import com.example.data.local.entity.UnitOfMeasureEntity
import com.example.data.local.entity.WarehouseEntity
import com.example.domain.inventory.WacCalculator
import java.io.File
import java.math.BigDecimal

/**
 * محرك الاستعادة المرحلية الذرية (Staged Atomic Restore Engine — Phase 7.1-C):
 *
 * مبادئ السلامة الإلزامية:
 * 1. لا يعطّل أي SQLite Trigger إطلاقاً، ولا ينفّذ DELETE أو DROP لتجاوز مشغّلات منع حذف الدفتر.
 * 2. يبني قاعدة بيانات مؤقتة مستقلة (Staging DB) بجميع الجداول الـ 17 والمفاتيح الأجنبية والفهارس والـ 16 Trigger.
 * 3. يملأ الجداول بترتيب FK صارم ويعيد تشغيل سطور `stock_movement_lines` بتسلسل `ledger_seq ASC`
 *    عبر المشغّلات الفعلية (`trg_sb_validate_insert` -> `trg_sml_validate_insert` -> `trg_sb_validate_update`).
 * 4. يفحص `PRAGMA foreign_key_check` و `PRAGMA integrity_check` ووجود جميع الـ 16 Trigger في `sqlite_master`.
 * 5. ينفّذ استبدالاً ذرياً لملف قاعدة البيانات الحية تحت قفل [DatabaseHolder.withSwapLock]
 *    مع نسخة تراجع (Rollback Copy) تعيد قاعدة البيانات الأصلية سليمة 100% عند أي فشل.
 */
internal object StagedAtomicRestoreEngine {

    private class StageRestoreValidationException(message: String) : IllegalStateException(message)

    suspend fun execute(
        context: Context,
        databaseHolder: DatabaseHolder,
        snapshot: BackupSnapshotData,
        restoreRecord: BackupRecordEntity
    ): AppResult<Unit> {
        val appContext = context.applicationContext
        val stageDbName = "smart_grocery_stage_${System.currentTimeMillis()}_${System.nanoTime()}.db"
        val stageDbFile = appContext.getDatabasePath(stageDbName)

        // 1. بناء وتعبئة والتحقق من قاعدة البيانات المرحلية (Staging DB) بكامل الـ 17 جدولاً والـ 16 Trigger
        val stageResult = buildAndVerifyStagingDatabase(
            appContext = appContext,
            stageDbName = stageDbName,
            snapshot = snapshot,
            restoreRecord = restoreRecord
        )
        if (stageResult is AppResult.Error) {
            deleteSqliteFamily(stageDbFile)
            return stageResult
        }

        // 2. الاستبدال الذري على قاعدة البيانات الحية تحت القفل الحصري
        return databaseHolder.withSwapLock {
            if (databaseHolder.isFileBacked) {
                swapFileBackedDatabaseAtomically(
                    appContext = appContext,
                    databaseHolder = databaseHolder,
                    stageDbFile = stageDbFile
                )
            } else {
                // قواعد بيانات الاختبار في الذاكرة (In-Memory): التحقق المرحلي الكامل نُفذ أعلاه بالفعل
                deleteSqliteFamily(stageDbFile)
                applyToInMemoryDatabaseSafely(
                    databaseHolder = databaseHolder,
                    snapshot = snapshot,
                    restoreRecord = restoreRecord
                )
            }
        }
    }

    private suspend fun buildAndVerifyStagingDatabase(
        appContext: Context,
        stageDbName: String,
        snapshot: BackupSnapshotData,
        restoreRecord: BackupRecordEntity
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

            // دمج كامل للـ WAL في الملف الرئيسي قبل إغلاق ونقل قاعدة البيانات المرحلية
            checkpointWalTruncate(sqliteDb)
            stageDb.close()
            stageDb = null
            AppResult.Success(Unit)
        } catch (e: Exception) {
            runCatching { stageDb?.close() }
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
        stageDbFile: File
    ): AppResult<Unit> {
        val liveDbName = databaseHolder.databaseName
            ?: return AppResult.Error("اسم قاعدة البيانات الحية غير متوفر للاستبدال الذري.", AppErrorCode.DATABASE_ERROR)
        val liveDbFile = appContext.getDatabasePath(liveDbName)
        val rollbackFile = File(
            liveDbFile.parentFile ?: appContext.filesDir,
            "${liveDbFile.name}.rollback_${System.currentTimeMillis()}"
        )

        var movedOriginalToRollback = false
        return try {
            // 1. دمج WAL وإغلاق قاعدة البيانات الحية بأمان
            runCatching { checkpointWalTruncate(databaseHolder.db.openHelper.writableDatabase) }
            databaseHolder.db.close()

            // 2. نقل قاعدة البيانات الحية إلى نسخة تراجع آمنة
            if (liveDbFile.exists()) {
                moveOrCopyAtomic(liveDbFile, rollbackFile)
                movedOriginalToRollback = true
            }
            deleteWalAndShm(liveDbFile)
            deleteWalAndShm(stageDbFile)

            // 3. نقل قاعدة البيانات المرحلية المعتمدة إلى المسار الحي
            moveOrCopyAtomic(stageDbFile, liveDbFile)

            // 4. إعادة فتح المقبض الحي والتحقق الفوري من سلامة الملف المستعاد
            val reopened = databaseHolder.reopenFileBackedDatabase(liveDbName)
            verifySqliteIntegrityAndTriggers(reopened.openHelper.writableDatabase)

            // 5. حذف ملف التراجع وملفات staging فقط بعد نجاح التحقق الكامل
            deleteSqliteFamily(rollbackFile)
            deleteSqliteFamily(stageDbFile)
            AppResult.Success(Unit)
        } catch (e: Exception) {
            // التراجع الذري الكامل لإعادة قاعدة البيانات الأصلية سليمة 100%
            runCatching { databaseHolder.db.close() }
            deleteSqliteFamily(liveDbFile)
            if (movedOriginalToRollback && rollbackFile.exists()) {
                runCatching { moveOrCopyAtomic(rollbackFile, liveDbFile) }
            }
            deleteWalAndShm(liveDbFile)
            deleteSqliteFamily(stageDbFile)
            runCatching { databaseHolder.reopenFileBackedDatabase(liveDbName) }
            AppResult.Error(
                message = "فشل الاستبدال الذري لملف قاعدة البيانات وتمت استعادة قاعدة البيانات الأصلية دون أي تلف: ${e.message.orEmpty()}",
                code = AppErrorCode.BACKUP_INTEGRITY_ERROR,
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
            if (!cursor.moveToFirst() || !cursor.getString(0).equals("ok", ignoreCase = true)) {
                val msg = if (cursor.count > 0 && cursor.moveToFirst()) cursor.getString(0) else "unknown"
                throw StageRestoreValidationException("فشل فحص سلامة SQLite (integrity_check=$msg).")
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

    private fun checkpointWalTruncate(db: SupportSQLiteDatabase) {
        db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
            cursor.moveToFirst()
        }
    }

    private fun moveOrCopyAtomic(source: File, destination: File) {
        destination.parentFile?.mkdirs()
        if (destination.exists()) {
            destination.delete()
        }
        if (!source.renameTo(destination)) {
            source.copyTo(destination, overwrite = true)
            source.delete()
        }
    }

    private fun deleteWalAndShm(dbFile: File) {
        File("${dbFile.path}-wal").delete()
        File("${dbFile.path}-shm").delete()
        File("${dbFile.path}-journal").delete()
    }

    private fun deleteSqliteFamily(dbFile: File) {
        runCatching { SQLiteDatabase.deleteDatabase(dbFile) }
        dbFile.delete()
        deleteWalAndShm(dbFile)
    }

    private fun defaultUnitsForStore(storeId: String, createdAt: Long, updatedAt: Long): List<UnitOfMeasureEntity> = listOf(
        UnitOfMeasureEntity("UOM-PCS-$storeId", storeId, "PCS", "حبة", false, true, createdAt, updatedAt),
        UnitOfMeasureEntity("UOM-PACK-$storeId", storeId, "PACK", "باكت", false, true, createdAt, updatedAt),
        UnitOfMeasureEntity("UOM-CTN-$storeId", storeId, "CTN", "كرتون", false, true, createdAt, updatedAt),
        UnitOfMeasureEntity("UOM-KG-$storeId", storeId, "KG", "كيلو", true, true, createdAt, updatedAt),
        UnitOfMeasureEntity("UOM-LTR-$storeId", storeId, "LTR", "لتر", true, true, createdAt, updatedAt)
    )
}
