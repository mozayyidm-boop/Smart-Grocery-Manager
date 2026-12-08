package com.example

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.core.feedback.FeedbackManager
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.backup.BackupSerializer
import com.example.data.backup.RecoveryJournalManager
import com.example.data.backup.RecoveryJournalState
import com.example.data.backup.StagedAtomicRestoreEngine
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.DatabaseMigrations
import com.example.data.local.database.DbOperationContextElement
import com.example.data.local.database.InventorySchemaTriggers
import com.example.data.local.database.RecoveryUnverifiedException
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.BackupRecordEntity
import com.example.data.mapper.toDomain
import com.example.data.repository.AuditLogRepositoryImpl
import com.example.data.repository.BackupRepositoryImpl
import com.example.data.repository.InventoryRepositoryImpl
import com.example.data.repository.StoreRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.inventory.WacCalculator
import com.example.domain.model.BackupOperationType
import com.example.domain.model.BackupPayload
import com.example.domain.model.Currency
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.StockMovementLineInput
import com.example.domain.model.StockMovementType
import com.example.domain.model.UserAccount
import com.example.domain.repository.CreateProductRequest
import com.example.domain.usecase.BackupRestoreUseCase
import com.example.domain.usecase.InitializeStoreUseCase
import com.example.domain.usecase.StoreInitializationRequest
import com.example.ui.screens.backup.BackupViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.ContinuationInterceptor

/**
 * اختبارات التزامن الحتمية وسجل الاستعادة الدائم واستعادة الطوارئ المحمية بـ RBAC
 * على قواعد بيانات Room/SQLite ملفية حقيقية (WAL File-Backed) — Phase 7.1-C.7 & C.8.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RestoreConcurrencySafetyTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun openFileBackedWalDb(dbName: String): SmartGroceryDatabase =
        Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()

    private fun cleanupDbFamily(dbName: String) {
        val dbFile = context.getDatabasePath(dbName)
        val parent = dbFile.parentFile ?: return
        parent.listFiles { f ->
            f.name == dbFile.name ||
                f.name.startsWith("${dbFile.name}.") ||
                f.name.startsWith("${dbFile.name}-")
        }?.forEach { runCatching { it.delete() } }
        context.deleteDatabase(dbName)
    }

    private data class ConcurrencyEnv(
        val dbName: String,
        val holder: DatabaseHolder,
        val storeRepo: StoreRepositoryImpl,
        val userRepo: UserRepositoryImpl,
        val auditRepo: AuditLogRepositoryImpl,
        val backupRepo: BackupRepositoryImpl,
        val inventoryRepo: InventoryRepositoryImpl,
        val backupRestoreUseCase: BackupRestoreUseCase,
        val storeId: String,
        val owner: UserAccount,
        val warehouseId: String,
        val pcsUnitId: String,
        val productId: String
    )

    private suspend fun setupFileBackedEnv(
        tag: String,
        storeName: String = "بقالة التزامن - $tag",
        openingQty: String = "500",
        openingUnitCost: String = "1000.00",
        ownerPin: String = "1234",
        reopenFactory: ((Context, String) -> SmartGroceryDatabase)? = null
    ): ConcurrencyEnv {
        val dbName = "test_c8_${tag}_${System.currentTimeMillis()}_${System.nanoTime()}.db"
        cleanupDbFamily(dbName)
        val initialDb = openFileBackedWalDb(dbName)
        val holder = DatabaseHolder(
            context = context,
            initialDatabase = initialDb,
            reopenFactory = reopenFactory ?: { _, name -> openFileBackedWalDb(name) },
            configuredDatabaseName = dbName
        )
        val storeRepo = StoreRepositoryImpl(holder)
        val userRepo = UserRepositoryImpl(holder)
        val auditRepo = AuditLogRepositoryImpl(holder)
        val backupRepo = BackupRepositoryImpl(context, holder)
        val inventoryRepo = InventoryRepositoryImpl(holder)
        val backupRestoreUseCase = BackupRestoreUseCase(backupRepo, auditRepo)

        val initRes = InitializeStoreUseCase(storeRepo)(
            StoreInitializationRequest(
                storeName = storeName,
                commercialRegistration = "CR-C8-$tag",
                taxNumber = "TX-C8-$tag",
                phone = "777555111",
                address = "صنعاء",
                currency = Currency.YER_NEW,
                openingCapitalInput = "500000.00",
                defaultTaxRateInput = "0.00",
                ownerFullName = "مالك التزامن",
                ownerUsername = "owner_c8_$tag",
                ownerPin = ownerPin
            )
        )
        assertTrue("Store init must succeed: $initRes", initRes is AppResult.Success)
        val storeId = (initRes as AppResult.Success).data.storeId
        val owner = userRepo.getActiveUser(storeId)!!
        val wh = inventoryRepo.getDefaultWarehouse(storeId)!!
        val pcs = inventoryRepo.getUnits(storeId).first { it.code == "PCS" }

        val product = (inventoryRepo.createProduct(
            actor = owner,
            request = CreateProductRequest(
                storeId = storeId,
                sku = "SKU-C8-$tag",
                name = "زيت طعام 1 لتر",
                baseUnitId = pcs.unitId,
                defaultSalePrice = BigDecimal("1500.00")
            )
        ) as AppResult.Success).data

        val openRes = inventoryRepo.postStockMovement(
            actor = owner,
            request = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                movementType = StockMovementType.OPENING_BALANCE,
                referenceType = "OPN",
                referenceId = "OPN-C8-$tag",
                idempotencyKey = "IDEM-OPN-C8-$tag",
                lines = listOf(
                    StockMovementLineInput(
                        productId = product.productId,
                        inputUnitId = pcs.unitId,
                        inputQty = BigDecimal(openingQty),
                        inputUnitCostInSourceCurrency = BigDecimal(openingUnitCost)
                    )
                )
            )
        )
        assertTrue("Opening balance must succeed: $openRes", openRes is AppResult.Success)

        return ConcurrencyEnv(
            dbName = dbName,
            holder = holder,
            storeRepo = storeRepo,
            userRepo = userRepo,
            auditRepo = auditRepo,
            backupRepo = backupRepo,
            inventoryRepo = inventoryRepo,
            backupRestoreUseCase = backupRestoreUseCase,
            storeId = storeId,
            owner = owner,
            warehouseId = wh.warehouseId,
            pcsUnitId = pcs.unitId,
            productId = product.productId
        )
    }

    private fun assertNoClosedDbError(error: AppResult.Error, label: String) {
        val fullTrace = buildString {
            append(error.message)
            var t: Throwable? = error.cause
            while (t != null) {
                append(" | ").append(t::class.java.name).append(": ").append(t.message.orEmpty())
                t = t.cause
            }
        }
        assertFalse(
            "$label must NEVER fail due to closed database or connection pool: $fullTrace",
            fullTrace.contains("SQLiteDatabaseAlreadyClosed", ignoreCase = true) ||
                fullTrace.contains("connection pool has been closed", ignoreCase = true) ||
                fullTrace.contains("attempt to re-open an already-closed", ignoreCase = true)
        )
    }

    private fun verifyLiveSqliteIntegrityAndTriggers(holder: DatabaseHolder) {
        val db = holder.db.openHelper.writableDatabase
        db.query("PRAGMA integrity_check").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("ok", c.getString(0).lowercase())
        }
        db.query("PRAGMA foreign_key_check").use { c ->
            assertEquals("Expected zero foreign key violations", 0, c.count)
        }
        val triggers = mutableSetOf<String>()
        db.query("SELECT name FROM sqlite_master WHERE type = 'trigger'").use { c ->
            while (c.moveToNext()) {
                triggers.add(c.getString(0))
            }
        }
        val missing = InventorySchemaTriggers.ALL_TRIGGER_NAMES - triggers
        assertTrue("All 16 SQLite integrity triggers must remain intact, missing=$missing", missing.isEmpty())
    }

    // =========================================================================
    // Test 1 (Scenario 1 & 2): تزامن postStockMovement (بيع/شراء) مع restoreFromJson بحاجز حتمي
    // =========================================================================
    @Test
    fun concurrentPostStockMovementAndRestore_noClosedDbErrorNoToctouAndIntegrityPreserved() = runBlocking {
        val env = setupFileBackedEnv(tag = "swap_race", openingQty = "500", openingUnitCost = "1000.00")
        try {
            val baselinePayload = (env.backupRestoreUseCase.prepareExportPayload(env.storeId, env.owner) as AppResult.Success).data

            val preMove = env.inventoryRepo.postStockMovement(
                actor = env.owner,
                request = PostStockMovementRequest(
                    storeId = env.storeId,
                    warehouseId = env.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-PRE-1",
                    idempotencyKey = "IDEM-PRE-1",
                    lines = listOf(StockMovementLineInput(env.productId, env.pcsUnitId, BigDecimal("10")))
                )
            )
            assertTrue(preMove is AppResult.Success)

            // حاجز حتمي يثبت أن عملية بيع داخل withDbOperation متداخلة فعلياً مع دخول الاستعادة
            val firstWaveStarted = CompletableDeferred<Unit>()
            val moveSuccessCount = AtomicInteger(0)
            val moveResults = Collections.synchronizedList(mutableListOf<AppResult<*>>())
            val restoreResults = Collections.synchronizedList(mutableListOf<AppResult<*>>())

            val stockWorker = async(Dispatchers.IO) {
                for (i in 1..18) {
                    val isSale = i % 2 == 1
                    val req = PostStockMovementRequest(
                        storeId = env.storeId,
                        warehouseId = env.warehouseId,
                        movementType = if (isSale) StockMovementType.SALE_OUT else StockMovementType.PURCHASE_IN,
                        referenceType = if (isSale) "INV" else "PO",
                        referenceId = "CONC-$i",
                        idempotencyKey = "IDEM-CONC-MOVE-$i",
                        lines = listOf(
                            StockMovementLineInput(
                                productId = env.productId,
                                inputUnitId = env.pcsUnitId,
                                inputQty = BigDecimal("2"),
                                inputUnitCostInSourceCurrency = if (isSale) null else BigDecimal("1050.00")
                            )
                        )
                    )
                    if (i == 2) firstWaveStarted.complete(Unit)
                    val res = env.inventoryRepo.postStockMovement(env.owner, req)
                    moveResults.add(res)
                    if (res is AppResult.Success) {
                        moveSuccessCount.incrementAndGet()
                    }
                    delay(2)
                }
            }

            val restoreWorker = async(Dispatchers.IO) {
                firstWaveStarted.await()
                repeat(2) { round ->
                    if (round > 0) delay(10L)
                    val res = env.backupRestoreUseCase.restoreFromJson(
                        storeId = env.storeId,
                        jsonContent = baselinePayload.jsonContent,
                        sourceFileName = "conc_restore_round_$round.json",
                        actor = env.owner
                    )
                    restoreResults.add(res)
                }
            }

            awaitAll(stockWorker, restoreWorker)

            assertEquals(2, restoreResults.size)
            for ((idx, res) in restoreResults.withIndex()) {
                if (res is AppResult.Error) {
                    assertNoClosedDbError(res, "restore[$idx]")
                    fail("Concurrent restore round $idx failed unexpectedly: ${res.code} - ${res.message} (${res.cause})")
                }
            }

            assertEquals(18, moveResults.size)
            assertTrue("Expected concurrent stock movements to succeed", moveSuccessCount.get() > 0)
            for ((idx, res) in moveResults.withIndex()) {
                if (res is AppResult.Error) {
                    assertNoClosedDbError(res, "postStockMovement[$idx]")
                    assertFalse(
                        "postStockMovement[$idx] must not fail with DATABASE_ERROR/LEDGER_INTEGRITY_ERROR: ${res.message}",
                        res.code == AppErrorCode.DATABASE_ERROR || res.code == AppErrorCode.LEDGER_INTEGRITY_ERROR
                    )
                }
            }

            assertFalse(env.holder.isSwapping.value)
            assertFalse(env.holder.isRecoveryUnverified.value)
            assertNull(RecoveryJournalManager.readJournalOrNull(context.getDatabasePath(env.dbName)))
            verifyLiveSqliteIntegrityAndTriggers(env.holder)

            val recon = (env.inventoryRepo.verifyLedgerReconciliation(
                env.owner,
                env.storeId,
                env.warehouseId,
                env.productId
            ) as AppResult.Success).data
            assertTrue("Ledger reconciliation must be 100% consistent: ${recon.discrepancyNotes}", recon.isConsistent)

            val postRestoreSale = env.inventoryRepo.postStockMovement(
                actor = env.owner,
                request = PostStockMovementRequest(
                    storeId = env.storeId,
                    warehouseId = env.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-POST-CONC",
                    idempotencyKey = "IDEM-POST-CONC-1",
                    lines = listOf(StockMovementLineInput(env.productId, env.pcsUnitId, BigDecimal("5")))
                )
            )
            assertTrue("Post-restore sale must succeed: $postRestoreSale", postRestoreSale is AppResult.Success)
        } finally {
            env.holder.closeForShutdown()
            cleanupDbFamily(env.dbName)
        }
    }

    // =========================================================================
    // Test 2 (Scenario 9): تزامن postStockMovement مع buildBackupPayload (Zero Torn Reads + إثبات التقاط حالات وسيطة)
    // =========================================================================
    @Test
    fun concurrentPostStockMovementAndBuildBackupPayload_zeroTornReadsAndRestorableSnapshot() = runBlocking {
        val env = setupFileBackedEnv(tag = "torn_read", openingQty = "1000", openingUnitCost = "200.00")
        val verifyDbName = "test_c8_torn_verify_${System.currentTimeMillis()}_${System.nanoTime()}.db"
        try {
            val writerReachedMidpoint = CompletableDeferred<Unit>()
            val readerCapturedMidpoint = CompletableDeferred<Unit>()
            val writerDone = AtomicBoolean(false)
            val capturedPayloads = Collections.synchronizedList(mutableListOf<BackupPayload>())

            val writer = async(Dispatchers.IO) {
                try {
                    for (i in 1..24) {
                        val isInbound = i % 2 == 1
                        val res = env.inventoryRepo.postStockMovement(
                            actor = env.owner,
                            request = PostStockMovementRequest(
                                storeId = env.storeId,
                                warehouseId = env.warehouseId,
                                movementType = if (isInbound) StockMovementType.PURCHASE_IN else StockMovementType.SALE_OUT,
                                referenceType = if (isInbound) "PO" else "INV",
                                referenceId = "TORN-$i",
                                idempotencyKey = "IDEM-TORN-$i",
                                lines = listOf(
                                    StockMovementLineInput(
                                        productId = env.productId,
                                        inputUnitId = env.pcsUnitId,
                                        inputQty = BigDecimal(if (isInbound) "5" else "3"),
                                        inputUnitCostInSourceCurrency = if (isInbound) BigDecimal("${210 + i}.00") else null
                                    )
                                )
                            )
                        )
                        assertTrue("Writer movement $i must succeed: $res", res is AppResult.Success)
                        if (i == 6) {
                            writerReachedMidpoint.complete(Unit)
                            readerCapturedMidpoint.await()
                        }
                    }
                } finally {
                    writerDone.set(true)
                }
            }

            val reader = async(Dispatchers.IO) {
                writerReachedMidpoint.await()
                repeat(12) { idx ->
                    val payloadRes = env.backupRepo.buildBackupPayload(env.storeId, env.owner)
                    assertTrue("Backup snapshot $idx must succeed: $payloadRes", payloadRes is AppResult.Success)
                    capturedPayloads.add((payloadRes as AppResult.Success).data)
                    if (idx == 0) {
                        readerCapturedMidpoint.complete(Unit)
                    }
                    if (!writerDone.get()) delay(1)
                }
            }

            awaitAll(writer, reader)

            assertEquals(12, capturedPayloads.size)
            val observedLedgerSeqs = mutableSetOf<Long>()
            for ((idx, payload) in capturedPayloads.withIndex()) {
                val parsedRes = BackupSerializer.deserializeAndVerify(payload.jsonContent)
                assertTrue("Snapshot $idx must pass SHA-256 verification: $parsedRes", parsedRes is AppResult.Success)
                val snap = (parsedRes as AppResult.Success).data

                val movementMap = snap.stockMovements.associateBy { it.movementId }
                for (line in snap.stockMovementLines) {
                    assertTrue(
                        "Snapshot $idx has orphan line ${line.lineId} referencing missing movement ${line.movementId}",
                        movementMap.containsKey(line.movementId)
                    )
                }
                val linesByMovement = snap.stockMovementLines.groupBy { it.movementId }
                for (mv in snap.stockMovements) {
                    val mvLines = linesByMovement[mv.movementId].orEmpty()
                    assertTrue("Snapshot $idx movement ${mv.movementId} missing lines", mvLines.isNotEmpty())
                    val summedCost = mvLines.fold(WacCalculator.ZERO_VALUE) { acc, l ->
                        WacCalculator.normalizeValue(acc.add(l.lineTotalCostBase))
                    }
                    assertEquals(
                        "Snapshot $idx movement ${mv.movementId} totalCostValue mismatch",
                        0,
                        mv.totalCostValue.compareTo(summedCost)
                    )
                }
                val bal = snap.stockBalances.single {
                    it.warehouseId == env.warehouseId && it.productId == env.productId
                }
                observedLedgerSeqs.add(bal.lastLedgerSeq)
                val prodLines = snap.stockMovementLines
                    .filter { it.warehouseId == env.warehouseId && it.productId == env.productId }
                    .sortedBy { it.ledgerSeq }
                    .map { it.toDomain() }
                val (rebuilt, issues) = WacCalculator.rebuildDeterministically(prodLines)
                assertTrue("Snapshot $idx ledger rebuild issues: $issues", issues.isEmpty())
                assertEquals("Snapshot $idx lastLedgerSeq mismatch", prodLines.last().ledgerSeq, bal.lastLedgerSeq)
                assertEquals("Snapshot $idx qtyOnHand mismatch", 0, bal.qtyOnHand.compareTo(rebuilt.qty))
                assertEquals("Snapshot $idx totalCostValue mismatch", 0, bal.totalCostValue.compareTo(rebuilt.totalValue))
                assertEquals("Snapshot $idx avgUnitCost mismatch", 0, bal.avgUnitCost.compareTo(rebuilt.wac))
            }

            // إثبات حتمي أن اللقطات التُقطت فعلياً أثناء تقدم الكتابات المتزامنة (حالات وسيطة متعددة)
            assertTrue(
                "Reader must observe mid-flight intermediate ledger states (observed=$observedLedgerSeqs)",
                observedLedgerSeqs.any { it in 2L..24L } && observedLedgerSeqs.size >= 2
            )

            val chosenPayload = capturedPayloads.first()
            val verifyDb = openFileBackedWalDb(verifyDbName)
            verifyDb.openHelper.writableDatabase
            val verifyHolder = DatabaseHolder(
                context = context,
                initialDatabase = verifyDb,
                reopenFactory = { _, name -> openFileBackedWalDb(name) },
                configuredDatabaseName = verifyDbName
            )
            try {
                val verifyBackupRepo = BackupRepositoryImpl(context, verifyHolder)
                val verifyAuditRepo = AuditLogRepositoryImpl(verifyHolder)
                val verifyInventoryRepo = InventoryRepositoryImpl(verifyHolder)
                val verifyUseCase = BackupRestoreUseCase(verifyBackupRepo, verifyAuditRepo)

                val restoreRes = verifyUseCase.restoreFromJson(
                    storeId = env.storeId,
                    jsonContent = chosenPayload.jsonContent,
                    sourceFileName = "midflight_snapshot.json",
                    actor = env.owner
                )
                assertTrue("Restoring mid-flight snapshot must succeed: $restoreRes", restoreRes is AppResult.Success)
                verifyLiveSqliteIntegrityAndTriggers(verifyHolder)

                val recon = (verifyInventoryRepo.verifyLedgerReconciliation(
                    env.owner,
                    env.storeId,
                    env.warehouseId,
                    env.productId
                ) as AppResult.Success).data
                assertTrue("Restored mid-flight snapshot must reconcile 100%: ${recon.discrepancyNotes}", recon.isConsistent)
            } finally {
                verifyHolder.closeForShutdown()
                cleanupDbFamily(verifyDbName)
            }
        } finally {
            env.holder.closeForShutdown()
            cleanupDbFamily(env.dbName)
        }
    }

    // =========================================================================
    // Test 3 (Scenario 7 & 8): تفعيل isRecoveryUnverified == true يحجب القراءة والكتابة فوراً
    // =========================================================================
    @Test
    fun recoveryUnverifiedState_immediatelyBlocksOperationsWithCriticalErrorAndUpdatesViewModel() = runBlocking {
        val failAllReopens = AtomicBoolean(false)
        val env = setupFileBackedEnv(
            tag = "unverified_guard",
            reopenFactory = { _, name ->
                if (failAllReopens.get()) {
                    throw IllegalStateException("Simulated catastrophic reopen failure for both stage and rollback")
                }
                openFileBackedWalDb(name)
            }
        )
        Dispatchers.setMain(Dispatchers.Unconfined)
        val vmStore = ViewModelStore()
        try {
            val payload = (env.backupRepo.buildBackupPayload(env.storeId, env.owner) as AppResult.Success).data
            val parsed = (BackupSerializer.deserializeAndVerify(payload.jsonContent) as AppResult.Success).data
            val restoreRecord = BackupRecordEntity(
                backupId = "RST-C8-FAIL",
                storeId = env.storeId,
                fileName = "trigger_unverified.json",
                operationType = BackupOperationType.RESTORED_FILE.name,
                schemaVersion = DatabaseMigrations.CURRENT_VERSION,
                recordCount = parsed.totalRecordCount,
                sizeBytes = payload.jsonContent.length.toLong(),
                checksumSha256 = parsed.checksumSha256,
                createdByUserId = env.owner.userId,
                createdByName = env.owner.fullName,
                createdAt = System.currentTimeMillis()
            )

            failAllReopens.set(true)
            val failedRestore = StagedAtomicRestoreEngine.executeWithOps(
                context = context,
                databaseHolder = env.holder,
                snapshot = parsed,
                restoreRecord = restoreRecord,
                fileOps = StagedAtomicRestoreEngine.DefaultRestoreFileOps
            )
            assertTrue(failedRestore is AppResult.Error)
            assertEquals(AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED, (failedRestore as AppResult.Error).code)
            assertTrue(env.holder.isRecoveryUnverified.value)
            assertTrue(env.backupRepo.observeRecoveryUnverified().value)

            // التحقق من كتابة سجل الاستعادة الدائم بحالة CRITICAL_RECOVERY_UNVERIFIED على القرص
            val persistedJournal = RecoveryJournalManager.readJournalOrNull(context.getDatabasePath(env.dbName))
            assertNotNull("Durable recovery journal must be present on disk", persistedJournal)
            assertEquals(RecoveryJournalState.CRITICAL_RECOVERY_UNVERIFIED, persistedJournal!!.state)

            val blockedSale = env.inventoryRepo.postStockMovement(
                actor = env.owner,
                request = PostStockMovementRequest(
                    storeId = env.storeId,
                    warehouseId = env.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-BLOCKED",
                    idempotencyKey = "IDEM-BLOCKED-1",
                    lines = listOf(StockMovementLineInput(env.productId, env.pcsUnitId, BigDecimal("1")))
                )
            )
            assertTrue("postStockMovement must return AppResult.Error", blockedSale is AppResult.Error)
            assertEquals(AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED, (blockedSale as AppResult.Error).code)

            val blockedBalance = env.inventoryRepo.getStockBalance(env.owner, env.storeId, env.warehouseId, env.productId)
            assertTrue(blockedBalance is AppResult.Error)
            assertEquals(AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED, (blockedBalance as AppResult.Error).code)

            val blockedExport = env.backupRepo.buildBackupPayload(env.storeId, env.owner)
            assertTrue(blockedExport is AppResult.Error)
            assertEquals(AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED, (blockedExport as AppResult.Error).code)

            try {
                env.storeRepo.getActiveStore()
                fail("Expected RecoveryUnverifiedException on direct read while recovery is unverified")
            } catch (expected: RecoveryUnverifiedException) {
                assertTrue(expected.message.orEmpty().contains("CRITICAL_RECOVERY_UNVERIFIED"))
            }

            val backupVm = ViewModelProvider(
                vmStore,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        BackupViewModel(
                            storeRepository = env.storeRepo,
                            userRepository = env.userRepo,
                            backupRepository = env.backupRepo,
                            backupRestoreUseCase = env.backupRestoreUseCase,
                            feedbackManager = FeedbackManager()
                        ) as T
                }
            )[BackupViewModel::class.java]

            val (recoveryState, rollbackState) = withTimeout(3_000L) {
                val recovery = backupVm.uiState.first { it.isRecoveryUnverified }
                val rollback = backupVm.uiState.first { it.isRecoveryUnverified && it.hasPreservedRollback }
                recovery to rollback
            }
            assertTrue("BackupViewModel must expose isRecoveryUnverified=true", recoveryState.isRecoveryUnverified)
            assertTrue("BackupViewModel must detect preserved rollback artifact", rollbackState.hasPreservedRollback)
        } finally {
            vmStore.clear()
            Dispatchers.resetMain()
            env.holder.closeForShutdown()
            cleanupDbFamily(env.dbName)
        }
    }

    // =========================================================================
    // Test 4 (Scenario 3): حاجز إلغاء Flow الحتمي قبل checkpoint/closeDatabase واستئناف التدفقات
    // =========================================================================
    @Test
    fun observeFlow_suspendsDuringSwapAndAutoResumesWithRestoredDataWithoutCrash() = runBlocking {
        val originalStoreName = "متجر اللقطة الموثقة"
        val mutatedStoreName = "متجر التعديل اللاحق"
        val env = setupFileBackedEnv(
            tag = "flow_resume",
            storeName = originalStoreName,
            openingQty = "50",
            openingUnitCost = "500.00"
        )
        Dispatchers.setMain(Dispatchers.Default)
        try {
            val snapshotPayload = (env.backupRestoreUseCase.prepareExportPayload(env.storeId, env.owner) as AppResult.Success).data
            val parsedSnapshot = (BackupSerializer.deserializeAndVerify(snapshotPayload.jsonContent) as AppResult.Success).data

            val currentStore = env.storeRepo.getActiveStore()!!
            val updRes = env.storeRepo.updateStore(currentStore.copy(name = mutatedStoreName))
            assertTrue("Store rename must succeed: $updRes", updRes is AppResult.Success)
            val saleRes = env.inventoryRepo.postStockMovement(
                actor = env.owner,
                request = PostStockMovementRequest(
                    storeId = env.storeId,
                    warehouseId = env.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-FLOW-1",
                    idempotencyKey = "IDEM-FLOW-SALE-1",
                    lines = listOf(StockMovementLineInput(env.productId, env.pcsUnitId, BigDecimal("20")))
                )
            )
            assertTrue("Pre-restore sale must succeed: $saleRes", saleRes is AppResult.Success)

            val latestStoreName = MutableStateFlow<String?>(null)
            val latestQty = MutableStateFlow<BigDecimal?>(null)
            val flowError = AtomicReference<Throwable?>(null)

            // Collector 1 على Dispatchers.Main (يحاكي UI / ViewModel)
            val storeFlowJob = launch(Dispatchers.Main) {
                try {
                    env.storeRepo.observeActiveStore().collect { store ->
                        latestStoreName.value = store?.name
                    }
                } catch (t: Throwable) {
                    if (t !is kotlinx.coroutines.CancellationException) {
                        flowError.compareAndSet(null, t)
                    }
                }
            }
            // Collector 2 على Dispatchers.IO
            val balanceFlowJob = launch(Dispatchers.IO) {
                try {
                    env.inventoryRepo.observeBalancesForWarehouse(env.owner, env.storeId, env.warehouseId)
                        .collect { balances ->
                            latestQty.value = balances.firstOrNull { it.productId == env.productId }?.qtyOnHand
                        }
                } catch (t: Throwable) {
                    if (t !is kotlinx.coroutines.CancellationException) {
                        flowError.compareAndSet(null, t)
                    }
                }
            }

            try {
                withTimeout(5_000L) {
                    latestStoreName.first { it == mutatedStoreName }
                    latestQty.first { it != null && it.compareTo(BigDecimal("30.0000")) == 0 }
                }
                assertEquals("Both observe collectors must be registered", 2, env.holder.activeObserveCollectorCount)

                // التحقق الحتمي من أن activeObserveCollectorCount == 0 لحظة استدعاء checkpointWalTruncate و closeDatabase
                val collectorsAtCheckpoint = AtomicInteger(-1)
                val collectorsAtClose = AtomicInteger(-1)
                val verifyingOps = object : StagedAtomicRestoreEngine.RestoreFileOps by StagedAtomicRestoreEngine.DefaultRestoreFileOps {
                    override fun checkpointWalTruncate(db: androidx.sqlite.db.SupportSQLiteDatabase): StagedAtomicRestoreEngine.WalCheckpointResult {
                        collectorsAtCheckpoint.set(env.holder.activeObserveCollectorCount)
                        return StagedAtomicRestoreEngine.DefaultRestoreFileOps.checkpointWalTruncate(db)
                    }

                    override fun closeDatabase(db: SmartGroceryDatabase) {
                        collectorsAtClose.set(env.holder.activeObserveCollectorCount)
                        StagedAtomicRestoreEngine.DefaultRestoreFileOps.closeDatabase(db)
                    }
                }

                val restoreRecord = BackupRecordEntity(
                    backupId = "RST-FLOW-BARRIER",
                    storeId = env.storeId,
                    fileName = "flow_resume_snapshot.json",
                    operationType = BackupOperationType.RESTORED_FILE.name,
                    schemaVersion = parsedSnapshot.schemaVersion,
                    recordCount = parsedSnapshot.totalRecordCount,
                    sizeBytes = snapshotPayload.jsonContent.length.toLong(),
                    checksumSha256 = parsedSnapshot.checksumSha256,
                    createdByUserId = env.owner.userId,
                    createdByName = env.owner.fullName,
                    createdAt = System.currentTimeMillis()
                )

                val restoreRes = StagedAtomicRestoreEngine.executeWithOps(
                    context = context,
                    databaseHolder = env.holder,
                    snapshot = parsedSnapshot,
                    restoreRecord = restoreRecord,
                    fileOps = verifyingOps
                )
                assertTrue("Restore with active observe flows must succeed: $restoreRes", restoreRes is AppResult.Success)
                assertEquals("All observe collectors MUST drain to 0 before checkpointWalTruncate", 0, collectorsAtCheckpoint.get())
                assertEquals("All observe collectors MUST drain to 0 before closeDatabase", 0, collectorsAtClose.get())

                withTimeout(5_000L) {
                    latestStoreName.first { it == originalStoreName }
                    latestQty.first { it != null && it.compareTo(BigDecimal("50.0000")) == 0 }
                }

                assertEquals("Observe flows must NOT throw any exception during swap", null, flowError.get())
                assertTrue("Store flow collector must stay active", storeFlowJob.isActive)
                assertTrue("Balance flow collector must stay active", balanceFlowJob.isActive)
                assertFalse(env.holder.isSwapping.value)
                assertFalse(env.holder.isRecoveryUnverified.value)
            } finally {
                storeFlowJob.cancelAndJoin()
                balanceFlowJob.cancelAndJoin()
            }
        } finally {
            Dispatchers.resetMain()
            env.holder.closeForShutdown()
            cleanupDbFamily(env.dbName)
        }
    }

    // =========================================================================
    // Test 5 (السيناريو الحاسم C.8): انقطاع مفاجئ أثناء نقل الأصل + إعادة إنشاء DatabaseHolder
    // + منع القاعدة الفارغة وحجب المبيعات + رفض PIN الخاطئ (RBAC) + نجاح استعادة الطوارئ بـ PIN المالك
    // =========================================================================
    @Test
    fun decisiveCrashDuringOriginalMove_recreatedHolderBlocksWritesEnforcesOwnerPinRbacAndRecoversCleanly() = runBlocking {
        val ownerPin = "4826"
        val env = setupFileBackedEnv(
            tag = "crash_recovery_rbac",
            storeName = "متجر الصمود المحاسبي",
            openingQty = "200",
            openingUnitCost = "400.00",
            ownerPin = ownerPin
        )
        var restartedHolder: DatabaseHolder? = null
        try {
            // 1. تسجيل حركة بيع مؤكدة قبل النسخ الاحتياطي (الرصيد يصبح 180)
            val preSale = env.inventoryRepo.postStockMovement(
                actor = env.owner,
                request = PostStockMovementRequest(
                    storeId = env.storeId,
                    warehouseId = env.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-CRASH-PRE",
                    idempotencyKey = "IDEM-CRASH-PRE",
                    lines = listOf(StockMovementLineInput(env.productId, env.pcsUnitId, BigDecimal("20")))
                )
            )
            assertTrue("Pre-backup sale must succeed", preSale is AppResult.Success)

            val verifiedBackupPayload = (env.backupRestoreUseCase.prepareExportPayload(env.storeId, env.owner) as AppResult.Success).data
            val liveDbFile = context.getDatabasePath(env.dbName)

            // 2. محاكاة انقطاع قسري للعملية (Process Kill / Crash Simulation on Disk) بعد تأمين rollbackFile
            // وحذف/فقدان liveDbFile قبل تنصيب stageDbFile، مع بقاء <dbName>.recovery_journal في حالة ORIGINAL_SECURED.
            val crashRollbackFile = File(liveDbFile.parentFile!!, "${liveDbFile.name}.rollback_crash_sim")
            StagedAtomicRestoreEngine.DefaultRestoreFileOps.checkpointWalTruncate(env.holder.db.openHelper.writableDatabase)
            env.holder.closeForShutdown()
            StagedAtomicRestoreEngine.DefaultRestoreFileOps.copyFileToTemp(liveDbFile, crashRollbackFile)
            StagedAtomicRestoreEngine.DefaultRestoreFileOps.verifyStandaloneSqliteFile(crashRollbackFile, requireAllTriggers = true)

            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.ORIGINAL_SECURED,
                rollbackFile = crashRollbackFile,
                computeSha256 = true,
                notes = "محاكاة توقف العملية المفاجئ بعد تأمين نسخة التراجع وقبل اكتمال تنصيب القاعدة المرحلية"
            )
            // حذف ملف القاعدة الحية لمحاكاة الانقطاع في منتصف عملية النقل/الاستبدال
            StagedAtomicRestoreEngine.DefaultRestoreFileOps.deleteSqliteFamily(liveDbFile)
            assertFalse("Simulated interrupted move: liveDbFile is missing on disk", liveDbFile.exists())

            // 3. محاكاة إعادة تشغيل التطبيق عبر إنشاء DatabaseHolder جديد على نفس اسم القاعدة الملفية (بدون initialDatabase)
            restartedHolder = DatabaseHolder(
                context = context,
                initialDatabase = null,
                reopenFactory = { _, name -> openFileBackedWalDb(name) },
                configuredDatabaseName = env.dbName
            )
            val restartedStoreRepo = StoreRepositoryImpl(restartedHolder)
            val restartedAuditRepo = AuditLogRepositoryImpl(restartedHolder)
            val restartedBackupRepo = BackupRepositoryImpl(context, restartedHolder)
            val restartedInventoryRepo = InventoryRepositoryImpl(restartedHolder)
            val restartedBackupUseCase = BackupRestoreUseCase(restartedBackupRepo, restartedAuditRepo)

            // إثبات 3.أ: اكتشاف سجل الاستعادة غير المكتمل عند الإقلاع وتفعيل CRITICAL_RECOVERY_UNVERIFIED فوراً
            assertTrue("Restarted holder MUST enter isRecoveryUnverified=true", restartedHolder.isRecoveryUnverified.value)
            assertTrue(restartedHolder.startupRecoveryAssessment.isRecoveryUnverified)
            assertEquals(RecoveryJournalState.ORIGINAL_SECURED, restartedHolder.startupRecoveryAssessment.journalEntry?.state)

            // إثبات 3.ب: عدم إنشاء قاعدة بيانات فارغة جديدة وعدم حذف ملف التراجع الأصلي
            assertFalse("Restarted holder MUST NOT create an empty liveDbFile on startup", liveDbFile.exists())
            assertFalse("Restarted holder MUST NOT open Room on missing/broken DB", restartedHolder.hasOpenDatabase())
            assertTrue("Preserved rollbackFile MUST remain intact on disk", crashRollbackFile.exists() && crashRollbackFile.length() > 0L)

            // إثبات 3.ج: حظر عمليات البيع والشراء والقراءة المالية برمز CRITICAL_RECOVERY_UNVERIFIED
            val blockedSaleAfterRestart = restartedInventoryRepo.postStockMovement(
                actor = env.owner,
                request = PostStockMovementRequest(
                    storeId = env.storeId,
                    warehouseId = env.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-AFTER-CRASH-BLOCKED",
                    idempotencyKey = "IDEM-AFTER-CRASH-SALE",
                    lines = listOf(StockMovementLineInput(env.productId, env.pcsUnitId, BigDecimal("5")))
                )
            )
            assertTrue(blockedSaleAfterRestart is AppResult.Error)
            assertEquals(AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED, (blockedSaleAfterRestart as AppResult.Error).code)

            val blockedPurchaseAfterRestart = restartedInventoryRepo.postStockMovement(
                actor = env.owner,
                request = PostStockMovementRequest(
                    storeId = env.storeId,
                    warehouseId = env.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-AFTER-CRASH-BLOCKED",
                    idempotencyKey = "IDEM-AFTER-CRASH-PO",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = env.productId,
                            inputUnitId = env.pcsUnitId,
                            inputQty = BigDecimal("10"),
                            inputUnitCostInSourceCurrency = BigDecimal("410.00")
                        )
                    )
                )
            )
            assertTrue(blockedPurchaseAfterRestart is AppResult.Error)
            assertEquals(AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED, (blockedPurchaseAfterRestart as AppResult.Error).code)

            // إثبات 3.د: رفض استعادة الطوارئ عند إدخال PIN خاطئ (حماية RBAC خارج القاعدة)
            val wrongPinRestore = restartedBackupUseCase.emergencyRestoreFromJson(
                jsonContent = verifiedBackupPayload.jsonContent,
                sourceFileName = "emergency_wrong_pin.json",
                ownerPin = "0000",
                storeId = env.storeId
            )
            assertTrue("Emergency restore with wrong PIN MUST fail", wrongPinRestore is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (wrongPinRestore as AppResult.Error).code)
            assertTrue("System must remain locked after wrong PIN attempt", restartedHolder.isRecoveryUnverified.value)

            val wrongPinRollback = restartedBackupUseCase.emergencyRestoreFromRollback(
                ownerPin = "9999",
                storeId = env.storeId
            )
            assertTrue("Emergency rollback restore with wrong PIN MUST fail", wrongPinRollback is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (wrongPinRollback as AppResult.Error).code)
            assertTrue(restartedHolder.isRecoveryUnverified.value)

            // إثبات 3.هـ: نجاح استعادة الطوارئ بـ PIN المالك الصحيح، ومسح الـ Recovery Journal، وعودة البيع والشراء
            val authorizedEmergencyRestore = restartedBackupUseCase.emergencyRestoreFromJson(
                jsonContent = verifiedBackupPayload.jsonContent,
                sourceFileName = "emergency_authorized.json",
                ownerPin = ownerPin,
                storeId = env.storeId
            )
            assertTrue("Authorized emergency restore MUST succeed: $authorizedEmergencyRestore", authorizedEmergencyRestore is AppResult.Success)
            assertFalse("Recovery lock must be cleared after verified emergency restore", restartedHolder.isRecoveryUnverified.value)
            assertTrue("Database must be open and verified", restartedHolder.hasOpenDatabase())
            assertTrue("Live DB file must exist on disk", liveDbFile.exists() && liveDbFile.length() > 0L)
            assertNull("Recovery journal must be deleted after RESTORE_COMMITTED", RecoveryJournalManager.readJournalOrNull(liveDbFile))

            val restoredStore = restartedStoreRepo.getActiveStore()
            assertNotNull(restoredStore)
            assertEquals("متجر الصمود المحاسبي", restoredStore!!.name)
            verifyLiveSqliteIntegrityAndTriggers(restartedHolder)

            // عملية بيع وشراء بعد التعافي الطارئ
            val postRecoverySale = restartedInventoryRepo.postStockMovement(
                actor = env.owner,
                request = PostStockMovementRequest(
                    storeId = env.storeId,
                    warehouseId = env.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-POST-RECOVERY",
                    idempotencyKey = "IDEM-POST-RECOVERY-SALE",
                    lines = listOf(StockMovementLineInput(env.productId, env.pcsUnitId, BigDecimal("30")))
                )
            )
            assertTrue("Sale after emergency recovery must succeed: $postRecoverySale", postRecoverySale is AppResult.Success)

            val postRecoveryPurchase = restartedInventoryRepo.postStockMovement(
                actor = env.owner,
                request = PostStockMovementRequest(
                    storeId = env.storeId,
                    warehouseId = env.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-POST-RECOVERY",
                    idempotencyKey = "IDEM-POST-RECOVERY-PO",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = env.productId,
                            inputUnitId = env.pcsUnitId,
                            inputQty = BigDecimal("50"),
                            inputUnitCostInSourceCurrency = BigDecimal("420.00")
                        )
                    )
                )
            )
            assertTrue("Purchase after emergency recovery must succeed: $postRecoveryPurchase", postRecoveryPurchase is AppResult.Success)

            val recon = (restartedInventoryRepo.verifyLedgerReconciliation(
                env.owner,
                env.storeId,
                env.warehouseId,
                env.productId
            ) as AppResult.Success).data
            assertTrue("Ledger reconciliation after crash recovery must be 100% consistent", recon.isConsistent)
            // 200 (افتتاحي) - 20 (قبل النسخ) - 30 (بيع بعد التعافي) + 50 (شراء بعد التعافي) = 200
            assertEquals(0, recon.storedQty.compareTo(BigDecimal("200.0000")))
            assertEquals(0, recon.rebuiltQty.compareTo(BigDecimal("200.0000")))
        } finally {
            restartedHolder?.closeForShutdown()
            env.holder.closeForShutdown()
            cleanupDbFamily(env.dbName)
        }
    }

    // =========================================================================
    // Test 6 (Scenario 2 Deterministic): تزامن حتمي لعملية شراء (PURCHASE_IN) مع الاستعادة الذرية
    // =========================================================================
    @Test
    fun deterministicConcurrentPurchaseVsRestore_waitsForActivePurchaseBeforeClosingDb() = runBlocking {
        val env = setupFileBackedEnv(tag = "det_purchase_swap", openingQty = "100", openingUnitCost = "300.00")
        try {
            val backupPayload = (env.backupRestoreUseCase.prepareExportPayload(env.storeId, env.owner) as AppResult.Success).data
            val parsedSnapshot = (BackupSerializer.deserializeAndVerify(backupPayload.jsonContent) as AppResult.Success).data

            val purchaseInsideGate = CompletableDeferred<Unit>()
            val allowPurchaseToFinish = CompletableDeferred<Unit>()
            val swapClosedDbTimestamp = AtomicInteger(0)
            val purchaseFinishedTimestamp = AtomicInteger(0)
            val stepClock = AtomicInteger(0)

            val holdingPurchaseJob = async(Dispatchers.IO) {
                env.holder.withDbOperation {
                    purchaseInsideGate.complete(Unit)
                    allowPurchaseToFinish.await()
                    val res = env.inventoryRepo.postStockMovement(
                        actor = env.owner,
                        request = PostStockMovementRequest(
                            storeId = env.storeId,
                            warehouseId = env.warehouseId,
                            movementType = StockMovementType.PURCHASE_IN,
                            referenceType = "PO",
                            referenceId = "PO-IN-FLIGHT",
                            idempotencyKey = "IDEM-PO-IN-FLIGHT",
                            lines = listOf(
                                StockMovementLineInput(
                                    productId = env.productId,
                                    inputUnitId = env.pcsUnitId,
                                    inputQty = BigDecimal("25"),
                                    inputUnitCostInSourceCurrency = BigDecimal("350.00")
                                )
                            )
                        )
                    )
                    purchaseFinishedTimestamp.set(stepClock.incrementAndGet())
                    res
                }
            }

            purchaseInsideGate.await()

            val restoreRecord = BackupRecordEntity(
                backupId = "RST-DET-PURCHASE",
                storeId = env.storeId,
                fileName = "det_purchase_restore.json",
                operationType = BackupOperationType.RESTORED_FILE.name,
                schemaVersion = parsedSnapshot.schemaVersion,
                recordCount = parsedSnapshot.totalRecordCount,
                sizeBytes = backupPayload.jsonContent.length.toLong(),
                checksumSha256 = parsedSnapshot.checksumSha256,
                createdByUserId = env.owner.userId,
                createdByName = env.owner.fullName,
                createdAt = System.currentTimeMillis()
            )

            val trackingOps = object : StagedAtomicRestoreEngine.RestoreFileOps by StagedAtomicRestoreEngine.DefaultRestoreFileOps {
                override fun closeDatabase(db: SmartGroceryDatabase) {
                    assertEquals("Active operations MUST be 0 when closeDatabase is called", 0, env.holder.activeOperationCount)
                    swapClosedDbTimestamp.set(stepClock.incrementAndGet())
                    StagedAtomicRestoreEngine.DefaultRestoreFileOps.closeDatabase(db)
                }
            }

            val restoreJob = async(Dispatchers.IO) {
                StagedAtomicRestoreEngine.executeWithOps(
                    context = context,
                    databaseHolder = env.holder,
                    snapshot = parsedSnapshot,
                    restoreRecord = restoreRecord,
                    fileOps = trackingOps
                )
            }

            // الانتظار حتى تصطف عملية الاستعادة فعلياً في طابور FIFO خلف عملية الشراء الجارية
            withTimeout(5_000L) {
                while (env.holder.queuedWaiterCount == 0) {
                    delay(5)
                }
            }
            assertEquals("Restore writer must be queued behind active purchase", 1, env.holder.queuedWaiterCount)
            assertEquals("closeDatabase must NOT run while purchase is inside gate", 0, swapClosedDbTimestamp.get())

            allowPurchaseToFinish.complete(Unit)

            val purchaseRes = holdingPurchaseJob.await()
            val restoreRes = restoreJob.await()

            assertTrue("In-flight purchase must complete cleanly before swap: $purchaseRes", purchaseRes is AppResult.Success)
            assertTrue("Queued restore must succeed after purchase drains: $restoreRes", restoreRes is AppResult.Success)
            assertTrue(
                "Purchase finish (${purchaseFinishedTimestamp.get()}) must strictly precede closeDatabase (${swapClosedDbTimestamp.get()})",
                purchaseFinishedTimestamp.get() in 1 until swapClosedDbTimestamp.get()
            )
            verifyLiveSqliteIntegrityAndTriggers(env.holder)
        } finally {
            env.holder.closeForShutdown()
            cleanupDbFamily(env.dbName)
        }
    }

    // =========================================================================
    // Test 7 (Scenario 4): محاولتا استعادة متزامنتان (Two Concurrent Restore Attempts)
    // =========================================================================
    @Test
    fun twoConcurrentRestoreAttempts_serializeCleanlyViaFifoGateWithoutFileCollision() = runBlocking {
        val env = setupFileBackedEnv(tag = "dual_restore", storeName = "المتجر الأول", openingQty = "100", openingUnitCost = "200.00")
        try {
            val payloadA = (env.backupRestoreUseCase.prepareExportPayload(env.storeId, env.owner) as AppResult.Success).data

            // تعديل الاسم والرصيد لأخذ نسخة احتياطية ثانية مختلفة
            val store = env.storeRepo.getActiveStore()!!
            env.storeRepo.updateStore(store.copy(name = "المتجر الثاني"))
            env.inventoryRepo.postStockMovement(
                actor = env.owner,
                request = PostStockMovementRequest(
                    storeId = env.storeId,
                    warehouseId = env.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-DUAL-B",
                    idempotencyKey = "IDEM-PO-DUAL-B",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = env.productId,
                            inputUnitId = env.pcsUnitId,
                            inputQty = BigDecimal("75"),
                            inputUnitCostInSourceCurrency = BigDecimal("200.00")
                        )
                    )
                )
            )
            val payloadB = (env.backupRestoreUseCase.prepareExportPayload(env.storeId, env.owner) as AppResult.Success).data

            val startBarrier = CompletableDeferred<Unit>()
            val restoreJobA = async(Dispatchers.IO) {
                startBarrier.await()
                env.backupRestoreUseCase.restoreFromJson(env.storeId, payloadA.jsonContent, "parallel_A.json", env.owner)
            }
            val restoreJobB = async(Dispatchers.IO) {
                startBarrier.await()
                env.backupRestoreUseCase.restoreFromJson(env.storeId, payloadB.jsonContent, "parallel_B.json", env.owner)
            }

            startBarrier.complete(Unit)
            val results = awaitAll(restoreJobA, restoreJobB)

            assertTrue("First concurrent restore must succeed: ${results[0]}", results[0] is AppResult.Success)
            assertTrue("Second concurrent restore must succeed: ${results[1]}", results[1] is AppResult.Success)
            assertFalse(env.holder.isSwapping.value)
            assertFalse(env.holder.isRecoveryUnverified.value)
            assertEquals(0, env.holder.activeOperationCount)
            assertEquals(0, env.holder.queuedWaiterCount)

            val liveDbFile = context.getDatabasePath(env.dbName)
            assertNull("Recovery journal must be cleaned after both restores complete", RecoveryJournalManager.readJournalOrNull(liveDbFile))
            assertTrue("No orphan rollback files must remain", RecoveryJournalManager.findRollbackFilesFor(liveDbFile).isEmpty())
            verifyLiveSqliteIntegrityAndTriggers(env.holder)

            val recon = (env.inventoryRepo.verifyLedgerReconciliation(
                env.owner,
                env.storeId,
                env.warehouseId,
                env.productId
            ) as AppResult.Success).data
            assertTrue("Final database state after two concurrent restores must be 100% consistent", recon.isConsistent)
        } finally {
            env.holder.closeForShutdown()
            cleanupDbFamily(env.dbName)
        }
    }

    // =========================================================================
    // Test 8 (Scenario 5): إلغاء عملية الاستعادة أثناء الانتظار في طابور البوابة
    // =========================================================================
    @Test
    fun restoreCancellationWhileWaiting_cleansQueueAndDoesNotDeadlockSubsequentOperations() = runBlocking {
        val env = setupFileBackedEnv(tag = "cancel_waiting_swap", openingQty = "120", openingUnitCost = "500.00")
        try {
            val backupPayload = (env.backupRestoreUseCase.prepareExportPayload(env.storeId, env.owner) as AppResult.Success).data
            val readerEntered = CompletableDeferred<Unit>()
            val releaseReader = CompletableDeferred<Unit>()

            val holdingReader = launch(Dispatchers.IO) {
                env.holder.withDbOperation {
                    readerEntered.complete(Unit)
                    releaseReader.await()
                }
            }
            readerEntered.await()

            val waitingSwapJob = launch(Dispatchers.IO) {
                env.holder.withSwapLock {
                    fail("Cancelled waiting swap must NEVER enter swap block")
                }
            }

            withTimeout(5_000L) {
                while (env.holder.queuedWaiterCount == 0) {
                    delay(5)
                }
            }
            assertEquals("Waiting swap must be in FIFO queue", 1, env.holder.queuedWaiterCount)

            // إلغاء عملية الاستعادة أثناء انتظارها في الطابور
            waitingSwapJob.cancelAndJoin()
            assertEquals("Cancelled swap must be removed from FIFO queue immediately", 0, env.holder.queuedWaiterCount)

            releaseReader.complete(Unit)
            holdingReader.join()

            assertEquals(0, env.holder.activeOperationCount)
            assertFalse(env.holder.isSwapping.value)
            assertFalse(env.holder.isRecoveryUnverified.value)

            // التأكد من عدم حدوث Deadlock عبر تنفيذ عملية بيع وعملية استعادة كاملة بعدها
            val saleAfterCancel = env.inventoryRepo.postStockMovement(
                actor = env.owner,
                request = PostStockMovementRequest(
                    storeId = env.storeId,
                    warehouseId = env.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-AFTER-CANCEL",
                    idempotencyKey = "IDEM-AFTER-CANCEL",
                    lines = listOf(StockMovementLineInput(env.productId, env.pcsUnitId, BigDecimal("10")))
                )
            )
            assertTrue("Sale after cancelled swap must succeed: $saleAfterCancel", saleAfterCancel is AppResult.Success)

            val restoreAfterCancel = env.backupRestoreUseCase.restoreFromJson(
                storeId = env.storeId,
                jsonContent = backupPayload.jsonContent,
                sourceFileName = "after_cancel_restore.json",
                actor = env.owner
            )
            assertTrue("Restore after cancelled swap must succeed: $restoreAfterCancel", restoreAfterCancel is AppResult.Success)
            verifyLiveSqliteIntegrityAndTriggers(env.holder)
        } finally {
            env.holder.closeForShutdown()
            cleanupDbFamily(env.dbName)
        }
    }

    // =========================================================================
    // Test 9 (Scenario 6): فشل التحقق المرحلي (Failed Stage Verification) أثناء عمليات بيع وشراء متزامنة
    // =========================================================================
    @Test
    fun failedStageVerificationDuringConcurrentOperations_preservesLiveDbAndConcurrentSales() = runBlocking {
        val env = setupFileBackedEnv(tag = "failed_stage_conc", openingQty = "300", openingUnitCost = "250.00")
        try {
            val validPayload = (env.backupRestoreUseCase.prepareExportPayload(env.storeId, env.owner) as AppResult.Success).data
            val parsedSnapshot = (BackupSerializer.deserializeAndVerify(validPayload.jsonContent) as AppResult.Success).data
            val restoreRecord = BackupRecordEntity(
                backupId = "RST-STAGE-FAIL-CONC",
                storeId = env.storeId,
                fileName = "corrupt_stage.json",
                operationType = BackupOperationType.RESTORED_FILE.name,
                schemaVersion = parsedSnapshot.schemaVersion,
                recordCount = parsedSnapshot.totalRecordCount,
                sizeBytes = validPayload.jsonContent.length.toLong(),
                checksumSha256 = parsedSnapshot.checksumSha256,
                createdByUserId = env.owner.userId,
                createdByName = env.owner.fullName,
                createdAt = System.currentTimeMillis()
            )

            // حقن فشل أثناء تنصيب/التحقق من ملف staging بعد ORIGINAL_SECURED لإثبات التراجع الآمن تحت ضغط عمليات متزامنة
            val failingStageOps = object : StagedAtomicRestoreEngine.RestoreFileOps by StagedAtomicRestoreEngine.DefaultRestoreFileOps {
                override fun copyFileToTemp(source: File, tempDestination: File) {
                    if (tempDestination.name.contains(".stage_install_")) {
                        throw IOException("Simulated stage verification/copy failure under concurrency")
                    }
                    StagedAtomicRestoreEngine.DefaultRestoreFileOps.copyFileToTemp(source, tempDestination)
                }
            }

            val firstSaleDone = CompletableDeferred<Unit>()
            val salesWorker = async(Dispatchers.IO) {
                for (i in 1..10) {
                    val res = env.inventoryRepo.postStockMovement(
                        actor = env.owner,
                        request = PostStockMovementRequest(
                            storeId = env.storeId,
                            warehouseId = env.warehouseId,
                            movementType = if (i % 2 == 1) StockMovementType.SALE_OUT else StockMovementType.PURCHASE_IN,
                            referenceType = "TX",
                            referenceId = "TX-STAGE-FAIL-$i",
                            idempotencyKey = "IDEM-STAGE-FAIL-$i",
                            lines = listOf(
                                StockMovementLineInput(
                                    productId = env.productId,
                                    inputUnitId = env.pcsUnitId,
                                    inputQty = BigDecimal("5"),
                                    inputUnitCostInSourceCurrency = if (i % 2 == 1) null else BigDecimal("260.00")
                                )
                            )
                        )
                    )
                    assertTrue("Concurrent movement $i must succeed even when restore rolls back: $res", res is AppResult.Success)
                    if (i == 2) firstSaleDone.complete(Unit)
                }
            }

            val failingRestoreWorker = async(Dispatchers.IO) {
                firstSaleDone.await()
                StagedAtomicRestoreEngine.executeWithOps(
                    context = context,
                    databaseHolder = env.holder,
                    snapshot = parsedSnapshot,
                    restoreRecord = restoreRecord,
                    fileOps = failingStageOps
                )
            }

            salesWorker.await()
            val restoreRes = failingRestoreWorker.await()

            assertTrue("Failed stage installation must return AppResult.Error", restoreRes is AppResult.Error)
            assertEquals(AppErrorCode.BACKUP_INTEGRITY_ERROR, (restoreRes as AppResult.Error).code)
            assertFalse("Rollback succeeded, so isRecoveryUnverified must be false", env.holder.isRecoveryUnverified.value)
            assertNull(RecoveryJournalManager.readJournalOrNull(context.getDatabasePath(env.dbName)))
            verifyLiveSqliteIntegrityAndTriggers(env.holder)

            val recon = (env.inventoryRepo.verifyLedgerReconciliation(
                env.owner,
                env.storeId,
                env.warehouseId,
                env.productId
            ) as AppResult.Success).data
            assertTrue("All 10 concurrent movements must be preserved intact in original DB", recon.isConsistent)
            assertEquals(11, recon.lineCount) // 1 افتتاحي + 10 حركات متزامنة
        } finally {
            env.holder.closeForShutdown()
            cleanupDbFamily(env.dbName)
        }
    }

    // =========================================================================
    // Test 10 (Scenario 10): اختبار الضغط الشامل (Combined Stress Test: قراء + Flows + كتاب + استعادات)
    // =========================================================================
    @Test
    fun combinedStressTest_concurrentReadersFlowsSalesPurchasesAndRestores() = runBlocking {
        val env = setupFileBackedEnv(tag = "combined_stress", openingQty = "800", openingUnitCost = "150.00")
        try {
            val basePayload = (env.backupRestoreUseCase.prepareExportPayload(env.storeId, env.owner) as AppResult.Success).data
            val flowException = AtomicReference<Throwable?>(null)
            val observedBalances = AtomicInteger(0)

            val flowJob1 = launch(Dispatchers.IO) {
                try {
                    env.storeRepo.observeActiveStore().collect { }
                } catch (t: Throwable) {
                    if (t !is kotlinx.coroutines.CancellationException) flowException.compareAndSet(null, t)
                }
            }
            val flowJob2 = launch(Dispatchers.IO) {
                try {
                    env.inventoryRepo.observeBalancesForWarehouse(env.owner, env.storeId, env.warehouseId).collect {
                        observedBalances.incrementAndGet()
                    }
                } catch (t: Throwable) {
                    if (t !is kotlinx.coroutines.CancellationException) flowException.compareAndSet(null, t)
                }
            }

            try {
                withTimeout(5_000L) {
                    while (observedBalances.get() == 0) delay(5)
                }

                val startGun = CompletableDeferred<Unit>()

                val writerSales = async(Dispatchers.IO) {
                    startGun.await()
                    repeat(10) { idx ->
                        val res = env.inventoryRepo.postStockMovement(
                            actor = env.owner,
                            request = PostStockMovementRequest(
                                storeId = env.storeId,
                                warehouseId = env.warehouseId,
                                movementType = StockMovementType.SALE_OUT,
                                referenceType = "STRESS-S",
                                referenceId = "S-$idx",
                                idempotencyKey = "IDEM-STRESS-S-$idx",
                                lines = listOf(StockMovementLineInput(env.productId, env.pcsUnitId, BigDecimal("2")))
                            )
                        )
                        if (res is AppResult.Error) assertNoClosedDbError(res, "stressSale[$idx]")
                    }
                }

                val writerPurchases = async(Dispatchers.IO) {
                    startGun.await()
                    repeat(10) { idx ->
                        val res = env.inventoryRepo.postStockMovement(
                            actor = env.owner,
                            request = PostStockMovementRequest(
                                storeId = env.storeId,
                                warehouseId = env.warehouseId,
                                movementType = StockMovementType.PURCHASE_IN,
                                referenceType = "STRESS-P",
                                referenceId = "P-$idx",
                                idempotencyKey = "IDEM-STRESS-P-$idx",
                                lines = listOf(
                                    StockMovementLineInput(
                                        productId = env.productId,
                                        inputUnitId = env.pcsUnitId,
                                        inputQty = BigDecimal("3"),
                                        inputUnitCostInSourceCurrency = BigDecimal("160.00")
                                    )
                                )
                            )
                        )
                        if (res is AppResult.Error) assertNoClosedDbError(res, "stressPurchase[$idx]")
                    }
                }

                val readerSnapshots = async(Dispatchers.IO) {
                    startGun.await()
                    repeat(6) { idx ->
                        val bkp = env.backupRepo.buildBackupPayload(env.storeId, env.owner)
                        assertTrue("Stress snapshot $idx must succeed: $bkp", bkp is AppResult.Success)
                        val parsed = BackupSerializer.deserializeAndVerify((bkp as AppResult.Success).data.jsonContent)
                        assertTrue("Stress snapshot $idx must be consistent: $parsed", parsed is AppResult.Success)
                    }
                }

                val restorer = async(Dispatchers.IO) {
                    startGun.await()
                    repeat(2) { r ->
                        val res = env.backupRestoreUseCase.restoreFromJson(
                            storeId = env.storeId,
                            jsonContent = basePayload.jsonContent,
                            sourceFileName = "stress_restore_$r.json",
                            actor = env.owner
                        )
                        assertTrue("Stress restore $r must succeed: $res", res is AppResult.Success)
                    }
                }

                startGun.complete(Unit)
                awaitAll(writerSales, writerPurchases, readerSnapshots, restorer)

                assertNull("No flow collector must crash during combined stress test", flowException.get())
                assertFalse(env.holder.isSwapping.value)
                assertFalse(env.holder.isRecoveryUnverified.value)
                assertNull(RecoveryJournalManager.readJournalOrNull(context.getDatabasePath(env.dbName)))
                verifyLiveSqliteIntegrityAndTriggers(env.holder)

                val recon = (env.inventoryRepo.verifyLedgerReconciliation(
                    env.owner,
                    env.storeId,
                    env.warehouseId,
                    env.productId
                ) as AppResult.Success).data
                assertTrue("Final ledger state after combined stress must be 100% consistent", recon.isConsistent)
            } finally {
                flowJob1.cancel()
                flowJob2.cancel()
            }
        } finally {
            env.holder.closeForShutdown()
            cleanupDbFamily(env.dbName)
        }
    }

    // =========================================================================
    // Test 11: التحقق الحتمي من طابور FIFO + Ref-Counted Lease + رفض السياق الموروث بعد انتهاء الأب + منع Self-Deadlock
    // =========================================================================
    @Test
    fun fifoFairness_refCountedLeaseAndSelfDeadlockUpgradeProtection_verifiedDeterministically() = runBlocking {
        val env = setupFileBackedEnv(tag = "fifo_lease_guard", openingQty = "100", openingUnitCost = "100.00")
        val externalScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            // 1. منع الترقية الذاتية (Self-Deadlock Upgrade Rejection): استدعاء withSwapLock من داخل withDbOperation
            try {
                env.holder.withDbOperation {
                    env.holder.withSwapLock {
                        fail("withSwapLock inside withDbOperation must throw IllegalStateException immediately")
                    }
                }
                fail("Expected IllegalStateException on self-upgrade from withDbOperation to withSwapLock")
            } catch (expected: IllegalStateException) {
                assertTrue(expected.message.orEmpty().contains("Self-Deadlock"))
            }

            // 2. Ref-Counted Lease + رفض السياق الموروث بعد خروج الأب
            val childEnteredActiveLease = CompletableDeferred<Unit>()
            val allowChildToFinishActiveLease = CompletableDeferred<Unit>()
            val leakedContextRef = AtomicReference<kotlin.coroutines.CoroutineContext?>(null)
            val childActiveJobRef = AtomicReference<kotlinx.coroutines.Job?>(null)

            env.holder.withDbOperation {
                val inheritedCtx = currentCoroutineContext()
                    .minusKey(Job)
                    .minusKey(ContinuationInterceptor)
                assertNotNull(
                    "currentCoroutineContext() inside withDbOperation must contain DbOperationContextElement",
                    inheritedCtx[DbOperationContextElement]
                )
                leakedContextRef.set(inheritedCtx)
                // إطلاق كوروتين على نطاق خارجي غير مهيكل يبدأ withDbOperation متداخلة قبل خروج الأب
                val childJob = externalScope.launch(inheritedCtx) {
                    env.holder.withDbOperation {
                        childEnteredActiveLease.complete(Unit)
                        allowChildToFinishActiveLease.await()
                    }
                }
                childActiveJobRef.set(childJob)
                childEnteredActiveLease.await()
                // إثبات فعلي أن الابن شارك عقد الأب عبر activeLeaseRefCount ولم يحجز خانة قارئ ثانية
                assertEquals(
                    "Active child sharing inherited lease must keep activeOperationCount == 1 before parent exits",
                    1,
                    env.holder.activeOperationCount
                )
                // الآن الكوروتين الأب سيخرج من withDbOperation بينما الابن لا يزال داخل withDbOperation النشطة!
            }

            // الأب خرج بالفعل، لكن الابن لا يزال يعمل -> يجب أن يبقى activeOperationCount == 1 لحماية الابن من إغلاق القاعدة!
            assertEquals(
                "Ref-counted lease must keep activeOperationCount == 1 while child operation is still running",
                1,
                env.holder.activeOperationCount
            )

            // وفي نفس اللحظة، لأن الأب خرج وأبطل رمز الصلاحية (isLivenessTokenValid = false)،
            // فإن أي محاولة جديدة لاستخدام السياق الموروث المسرب يجب أن تُرفض فوراً بـ IllegalStateException!
            val leakedCtx = leakedContextRef.get()!!
            val lateChildAttempt = externalScope.async(leakedCtx) {
                try {
                    env.holder.withDbOperation {
                        "SHOULD_NOT_SUCCEED"
                    }
                } catch (e: IllegalStateException) {
                    "REJECTED_AS_EXPECTED: ${e.message}"
                }
            }
            val lateResult = lateChildAttempt.await()
            assertTrue("Late inherited context operation MUST be rejected: $lateResult", lateResult.startsWith("REJECTED_AS_EXPECTED"))

            // تحرير العملية الفرعية النشطة والتأكد من نزول العداد إلى 0
            allowChildToFinishActiveLease.complete(Unit)
            childActiveJobRef.get()!!.join()
            assertEquals("activeOperationCount must drop to 0 once child finishes", 0, env.holder.activeOperationCount)

            // 3. التحقق الحتمي من عدالة طابور FIFO (صفر Reader Starvation وصفر Writer Starvation)
            // الترتيب الزمني للوصول: Op1 (يمسك البوابة) -> Swap1 -> ReaderA + ReaderB -> Swap2 -> ReaderC
            val executionOrder = Collections.synchronizedList(mutableListOf<String>())
            val op1Inside = CompletableDeferred<Unit>()
            val releaseOp1 = CompletableDeferred<Unit>()

            val op1Job = launch(Dispatchers.IO) {
                env.holder.withDbOperation {
                    executionOrder.add("Op1")
                    op1Inside.complete(Unit)
                    releaseOp1.await()
                }
            }
            op1Inside.await()

            val swap1Job = launch(Dispatchers.IO) {
                env.holder.withSwapLock {
                    executionOrder.add("Swap1")
                }
            }
            withTimeout(5_000L) { while (env.holder.queuedWaiterCount < 1) delay(2) }

            val readerAJob = launch(Dispatchers.IO) {
                env.holder.withDbOperation {
                    executionOrder.add("ReaderA")
                }
            }
            withTimeout(5_000L) { while (env.holder.queuedWaiterCount < 2) delay(2) }

            val readerBJob = launch(Dispatchers.IO) {
                env.holder.withDbOperation {
                    executionOrder.add("ReaderB")
                }
            }
            withTimeout(5_000L) { while (env.holder.queuedWaiterCount < 3) delay(2) }

            val swap2Job = launch(Dispatchers.IO) {
                env.holder.withSwapLock {
                    executionOrder.add("Swap2")
                }
            }
            withTimeout(5_000L) { while (env.holder.queuedWaiterCount < 4) delay(2) }

            val readerCJob = launch(Dispatchers.IO) {
                env.holder.withDbOperation {
                    executionOrder.add("ReaderC")
                }
            }
            withTimeout(5_000L) { while (env.holder.queuedWaiterCount < 5) delay(2) }

            releaseOp1.complete(Unit)
            op1Job.join()
            swap1Job.join()
            readerAJob.join()
            readerBJob.join()
            swap2Job.join()
            readerCJob.join()

            assertEquals(6, executionOrder.size)
            assertEquals("Op1", executionOrder[0])
            assertEquals("Swap1 must run immediately after Op1", "Swap1", executionOrder[1])
            assertTrue(
                "ReaderA and ReaderB must run after Swap1 and before Swap2 (no reader starvation!): $executionOrder",
                setOf(executionOrder[2], executionOrder[3]) == setOf("ReaderA", "ReaderB")
            )
            assertEquals("Swap2 must run after ReaderA & ReaderB and before ReaderC", "Swap2", executionOrder[4])
            assertEquals("ReaderC must run after Swap2", "ReaderC", executionOrder[5])
        } finally {
            env.holder.closeForShutdown()
            cleanupDbFamily(env.dbName)
        }
    }
}
