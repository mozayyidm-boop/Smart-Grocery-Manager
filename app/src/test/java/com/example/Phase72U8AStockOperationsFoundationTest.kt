package com.example

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.DatabaseMigrations
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.ProductBatchEntity
import com.example.data.repository.StockOperationsRepositoryImpl
import com.example.di.AppContainer
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.BatchConsistencyStatus
import com.example.domain.model.Currency
import com.example.domain.model.InventoryOperationReason
import com.example.domain.model.OpeningBalanceLineInput
import com.example.domain.model.PostOpeningBalanceRequest
import com.example.domain.model.PostStockAdjustmentRequest
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.Product
import com.example.domain.model.StockAdjustmentLineInput
import com.example.domain.model.StockAdjustmentType
import com.example.domain.model.StockMovementLineInput
import com.example.domain.model.StockMovementType
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.CreateProductRequest
import com.example.domain.usecase.CreateUserRequest
import com.example.domain.usecase.StoreInitializationRequest
import com.example.ui.screens.inventory.InventoryViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.math.BigDecimal
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase72U8AStockOperationsFoundationTest {

    private fun createInMemoryV3Database(context: Context): SmartGroceryDatabase =
        Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()

    private fun createFileBackedWalDatabase(context: Context, dbName: String): SmartGroceryDatabase =
        Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()

    private fun cleanupDbFamily(context: Context, dbName: String) {
        val dbFile = context.getDatabasePath(dbName)
        listOf(
            dbFile,
            File("${dbFile.absolutePath}-wal"),
            File("${dbFile.absolutePath}-shm"),
            File("${dbFile.absolutePath}-journal")
        ).forEach { file ->
            if (file.exists()) {
                file.delete()
            }
        }
    }

    private fun epochDayToLocalNoonMillis(
        epochDay: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val z = epochDay + 719468L
        val era = if (z >= 0L) z / 146097L else (z - 146096L) / 146097L
        val doe = z - era * 146097L
        val yoe = (doe - doe / 1460L + doe / 36524L - doe / 146096L) / 365L
        val y = yoe + era * 400L
        val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
        val mp = (5L * doy + 2L) / 153L
        val day = (doy - (153L * mp + 2L) / 5L + 1L).toInt()
        val month = (mp + if (mp < 10L) 3L else -9L).toInt()
        val year = (y + if (month <= 2) 1L else 0L).toInt()
        return Calendar.getInstance(timeZone, Locale.US).apply {
            clear()
            set(year, month - 1, day, 12, 0, 0)
        }.timeInMillis
    }

    private suspend fun setupStore(
        container: AppContainer,
        storeName: String = "بقالة السند U8A",
        ownerUsername: String = "owner_u8a",
        ownerPin: String = "1234"
    ): Pair<String, UserAccount> {
        val initRes = container.initializeStoreUseCase(
            StoreInitializationRequest(
                storeName = storeName,
                commercialRegistration = "CR-U8A-$ownerUsername",
                taxNumber = "TX-U8A-$ownerUsername",
                phone = "777400500",
                address = "صنعاء",
                currency = Currency.YER_NEW,
                enabledSecondaryCurrencies = emptySet(),
                exchangeRateInputs = emptyMap(),
                openingCapitalInput = "500000.00",
                defaultTaxRateInput = "0.00",
                ownerFullName = "أحمد المالك",
                ownerUsername = ownerUsername,
                ownerPin = ownerPin
            )
        )
        assertTrue("Store init failed: $initRes", initRes is AppResult.Success)
        val storeId = (initRes as AppResult.Success).data.storeId
        val owner = container.userRepository.getActiveUser(storeId)!!
        return storeId to owner
    }

    private suspend fun createUser(
        container: AppContainer,
        storeId: String,
        owner: UserAccount,
        username: String,
        fullName: String,
        role: UserRole,
        pin: String = "4321"
    ): UserAccount {
        val res = container.manageUsersUseCase.createUser(
            storeId = storeId,
            actor = owner,
            request = CreateUserRequest(
                fullName = fullName,
                username = username,
                role = role,
                pin = pin
            )
        )
        assertTrue("Create user $role failed: $res", res is AppResult.Success)
        return (res as AppResult.Success).data
    }

    private suspend fun createProduct(
        container: AppContainer,
        owner: UserAccount,
        storeId: String,
        sku: String,
        name: String,
        trackExpiry: Boolean = false,
        allowFractionalQty: Boolean = false
    ): Product {
        val units = container.inventoryRepository.getUnits(storeId)
        val unit = if (allowFractionalQty) units.first { it.code == "KG" } else units.first { it.code == "PCS" }
        val res = container.inventoryRepository.createProduct(
            actor = owner,
            request = CreateProductRequest(
                storeId = storeId,
                sku = sku,
                name = name,
                baseUnitId = unit.unitId,
                defaultSalePrice = BigDecimal("250.00"),
                trackExpiry = trackExpiry,
                allowFractionalQty = allowFractionalQty
            )
        )
        assertTrue("Create product failed: $res", res is AppResult.Success)
        return (res as AppResult.Success).data
    }

    private suspend fun seedPurchaseIn(
        container: AppContainer,
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        product: Product,
        qty: String,
        unitCost: String,
        idempotencyKey: String,
        movementTimestamp: Long,
        batchNumber: String? = null,
        expiryEpochDay: Long? = null
    ) {
        val res = container.inventoryRepository.postStockMovement(
            actor = actor,
            request = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = warehouseId,
                movementType = StockMovementType.PURCHASE_IN,
                referenceType = "PUR",
                referenceId = "PUR-$idempotencyKey",
                idempotencyKey = idempotencyKey,
                movementTimestamp = movementTimestamp,
                lines = listOf(
                    StockMovementLineInput(
                        productId = product.productId,
                        inputUnitId = product.baseUnitId,
                        inputQty = BigDecimal(qty),
                        inputUnitCostInSourceCurrency = BigDecimal(unitCost),
                        batchNumber = batchNumber,
                        expiryDateEpochDay = expiryEpochDay
                    )
                )
            )
        )
        assertTrue("Seed purchase failed: $res", res is AppResult.Success)
    }

    @Test
    fun openingBalance_singleAndMultiBatchSameProduct_enforcesB1EligibilityAndAtomicRollback() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20600L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val clerk = createUser(container, storeId, owner, "clerk_ob", "سعيد أمين المخزن", UserRole.INVENTORY_CLERK)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val plainProduct = createProduct(container, owner, storeId, "SKU-OB-PLAIN", "أرز بسمتي", trackExpiry = false)
            val batchProduct = createProduct(container, owner, storeId, "SKU-OB-BATCH", "حليب معلب", trackExpiry = true)
            val priorMovedProduct = createProduct(container, owner, storeId, "SKU-OB-PRIOR", "زيت طبخ", trackExpiry = false)
            val rollbackFreshProduct = createProduct(container, owner, storeId, "SKU-OB-ROLLBACK", "شاي أحمر", trackExpiry = false)

            // 1. فحص الأهلية قبل أي حركة
            val eligBefore = container.stockOperationsRepository.checkOpeningBalanceEligibility(
                actor = owner,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = batchProduct.productId
            )
            assertTrue("Eligibility check failed: $eligBefore", eligBefore is AppResult.Success)
            val eligData = (eligBefore as AppResult.Success).data
            assertTrue(eligData.isEligible)
            assertFalse(eligData.hasExistingBalanceHistory)
            assertEquals(0, eligData.existingLedgerLineCount)
            assertEquals(0, eligData.existingBatchCount)

            // منع فحص الأهلية لأمين المخزن (يتطلب VIEW_PRODUCT_COST)
            val clerkElig = container.stockOperationsRepository.checkOpeningBalanceEligibility(
                actor = clerk,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = batchProduct.productId
            )
            assertTrue(clerkElig is AppResult.Error && clerkElig.code == AppErrorCode.PERMISSION_DENIED)

            // 2. رفض التكلفة الصفرية والسالبة (B1 أ)
            val zeroCostRes = container.stockOperationsRepository.postOpeningBalance(
                actor = owner,
                request = PostOpeningBalanceRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    referenceId = "OB-ZERO-1",
                    idempotencyKey = "IDEM-OB-ZERO-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        OpeningBalanceLineInput(
                            productId = plainProduct.productId,
                            inputUnitId = plainProduct.baseUnitId,
                            inputQty = BigDecimal("10"),
                            inputUnitCostInSourceCurrency = BigDecimal.ZERO
                        )
                    )
                )
            )
            assertTrue("Zero opening cost must fail", zeroCostRes is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (zeroCostRes as AppResult.Error).code)

            val negativeCostRes = container.stockOperationsRepository.postOpeningBalance(
                actor = owner,
                request = PostOpeningBalanceRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    referenceId = "OB-NEG-1",
                    idempotencyKey = "IDEM-OB-NEG-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        OpeningBalanceLineInput(
                            productId = plainProduct.productId,
                            inputUnitId = plainProduct.baseUnitId,
                            inputQty = BigDecimal("10"),
                            inputUnitCostInSourceCurrency = BigDecimal("-5.00")
                        )
                    )
                )
            )
            assertTrue("Negative opening cost must fail", negativeCostRes is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (negativeCostRes as AppResult.Error).code)

            // 3. نجاح رصيد افتتاحي لصنف واحد غير متتبع للصلاحية
            val singleRes = container.stockOperationsRepository.postOpeningBalance(
                actor = owner,
                request = PostOpeningBalanceRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    referenceId = "OB-SINGLE-1",
                    idempotencyKey = "IDEM-OB-SINGLE-1",
                    reason = InventoryOperationReason.OPENING_INVENTORY,
                    userNotes = "جرد أول المدة للمستودع الرئيسي",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        OpeningBalanceLineInput(
                            productId = plainProduct.productId,
                            inputUnitId = plainProduct.baseUnitId,
                            inputQty = BigDecimal("15"),
                            inputUnitCostInSourceCurrency = BigDecimal("40.00")
                        )
                    )
                )
            )
            assertTrue("Single opening balance failed: $singleRes", singleRes is AppResult.Success)
            val singleData = (singleRes as AppResult.Success).data
            assertEquals(StockMovementType.OPENING_BALANCE, singleData.movement.movementType)
            assertEquals("OPENING_BALANCE", singleData.movement.referenceType)
            assertEquals(InventoryOperationReason.OPENING_INVENTORY, singleData.reason)
            assertEquals("جرد أول المدة للمستودع الرئيسي", singleData.userNotes)
            assertFalse(singleData.wasIdempotentReplay)
            assertTrue(singleData.costsIncluded)
            assertEquals("600.00", singleData.movement.totalCostValue?.toPlainString())
            assertEquals(1, singleData.lines.size)
            assertEquals(1L, singleData.lines[0].ledgerSeq)

            val reconPlain = container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, plainProduct.productId)
            assertTrue(reconPlain is AppResult.Success && reconPlain.data.isConsistent)

            // 4. نجاح مستند رصيد افتتاحي متعدد الدفعات لنفس الصنف في مستند واحد (ledger_seq = 1, 2)
            val multiBatchRes = container.stockOperationsRepository.postOpeningBalance(
                actor = owner,
                request = PostOpeningBalanceRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    referenceId = "OB-MULTI-BATCH-1",
                    idempotencyKey = "IDEM-OB-MULTI-BATCH-1",
                    reason = InventoryOperationReason.OPENING_INVENTORY,
                    userNotes = "دفعتا حليب أول المدة",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        OpeningBalanceLineInput(
                            productId = batchProduct.productId,
                            inputUnitId = batchProduct.baseUnitId,
                            inputQty = BigDecimal("10"),
                            inputUnitCostInSourceCurrency = BigDecimal("100.00"),
                            batchNumber = "LOT-OB-A",
                            expiryDateEpochDay = today + 30
                        ),
                        OpeningBalanceLineInput(
                            productId = batchProduct.productId,
                            inputUnitId = batchProduct.baseUnitId,
                            inputQty = BigDecimal("20"),
                            inputUnitCostInSourceCurrency = BigDecimal("130.00"),
                            batchNumber = "LOT-OB-B",
                            expiryDateEpochDay = today + 60
                        )
                    )
                )
            )
            assertTrue("Multi-batch opening balance failed: $multiBatchRes", multiBatchRes is AppResult.Success)
            val multiBatchData = (multiBatchRes as AppResult.Success).data
            assertEquals(2, multiBatchData.lines.size)
            assertEquals(1L, multiBatchData.lines[0].ledgerSeq)
            assertEquals(2L, multiBatchData.lines[1].ledgerSeq)
            assertEquals("100.000000", multiBatchData.lines[0].wacAfter?.toPlainString())
            assertEquals("120.000000", multiBatchData.lines[1].wacAfter?.toPlainString())
            assertEquals("30.0000", multiBatchData.lines[1].qtyAfter.toPlainString())
            assertEquals("3600.00", multiBatchData.movement.totalCostValue?.toPlainString())

            val reconBatch = container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, batchProduct.productId)
            assertTrue(reconBatch is AppResult.Success && reconBatch.data.isConsistent)

            val batches = db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, batchProduct.productId)
            assertEquals(2, batches.size)
            assertEquals("LOT-OB-A", batches[0].batchNumber)
            assertEquals("LOT-OB-B", batches[1].batchNumber)

            // الأهلية تصبح false بعد الترحيل
            val eligAfter = container.stockOperationsRepository.checkOpeningBalanceEligibility(
                actor = owner,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = batchProduct.productId
            )
            assertTrue(eligAfter is AppResult.Success)
            val eligAfterData = (eligAfter as AppResult.Success).data
            assertFalse(eligAfterData.isEligible)
            assertTrue(eligAfterData.hasExistingBalanceHistory)
            assertEquals(2, eligAfterData.existingLedgerLineCount)
            assertEquals(2, eligAfterData.existingBatchCount)

            // 5. رفض رصيد افتتاحي ثانٍ لنفس (store, warehouse, product)
            val secondObRes = container.stockOperationsRepository.postOpeningBalance(
                actor = owner,
                request = PostOpeningBalanceRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    referenceId = "OB-SECOND-1",
                    idempotencyKey = "IDEM-OB-SECOND-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        OpeningBalanceLineInput(
                            productId = plainProduct.productId,
                            inputUnitId = plainProduct.baseUnitId,
                            inputQty = BigDecimal("5"),
                            inputUnitCostInSourceCurrency = BigDecimal("40.00")
                        )
                    )
                )
            )
            assertTrue("Second opening balance must fail", secondObRes is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (secondObRes as AppResult.Error).code)

            // 6. رفض رصيد افتتاحي بعد حركة سابقة (PURCHASE_IN)
            seedPurchaseIn(container, owner, storeId, wh.warehouseId, priorMovedProduct, "5", "80.00", "PUR-PRIOR-1", todayTs)
            val afterMoveObRes = container.stockOperationsRepository.postOpeningBalance(
                actor = owner,
                request = PostOpeningBalanceRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    referenceId = "OB-AFTER-MOVE-1",
                    idempotencyKey = "IDEM-OB-AFTER-MOVE-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        OpeningBalanceLineInput(
                            productId = priorMovedProduct.productId,
                            inputUnitId = priorMovedProduct.baseUnitId,
                            inputQty = BigDecimal("5"),
                            inputUnitCostInSourceCurrency = BigDecimal("80.00")
                        )
                    )
                )
            )
            assertTrue("Opening balance after prior movement must fail", afterMoveObRes is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (afterMoveObRes as AppResult.Error).code)

            // 7. Rollback ذري كامل لمستند متعدد السطور عند فشل السطر الثاني (دفعة منتهية)
            val movementsCountBefore = db.stockLedgerDao().getAllMovementsForStore(storeId).size
            val rollbackRes = container.stockOperationsRepository.postOpeningBalance(
                actor = owner,
                request = PostOpeningBalanceRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    referenceId = "OB-ATOMIC-RB-1",
                    idempotencyKey = "IDEM-OB-ATOMIC-RB-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        OpeningBalanceLineInput(
                            productId = rollbackFreshProduct.productId,
                            inputUnitId = rollbackFreshProduct.baseUnitId,
                            inputQty = BigDecimal("12"),
                            inputUnitCostInSourceCurrency = BigDecimal("25.00")
                        ),
                        OpeningBalanceLineInput(
                            productId = batchProduct.productId,
                            inputUnitId = batchProduct.baseUnitId,
                            inputQty = BigDecimal("4"),
                            inputUnitCostInSourceCurrency = BigDecimal("100.00"),
                            batchNumber = "LOT-RB-FAIL",
                            expiryDateEpochDay = today + 10
                        )
                    )
                )
            )
            assertTrue("Atomic rollback document must fail", rollbackRes is AppResult.Error)
            assertEquals(movementsCountBefore, db.stockLedgerDao().getAllMovementsForStore(storeId).size)
            assertNull(db.stockLedgerDao().getBalance(storeId, wh.warehouseId, rollbackFreshProduct.productId))
            assertEquals(0, db.stockLedgerDao().countLedgerLinesForProduct(storeId, wh.warehouseId, rollbackFreshProduct.productId))
        } finally {
            if (db.isOpen) db.close()
        }
    }

    @Test
    fun openingBalance_concurrentRaceOnFileBackedWalDb_allowsOnlyOneWinnerAndPreservesLedgerIntegrity() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "u8a_opening_race_${UUID.randomUUID()}.db"
        cleanupDbFamily(context, dbName)
        val db = createFileBackedWalDatabase(context, dbName)
        val today = 20601L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container, storeName = "بقالة السباق WAL", ownerUsername = "owner_race")
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val product = createProduct(container, owner, storeId, "SKU-RACE-1", "سكر أبيض", trackExpiry = false)

            val startGate = CompletableDeferred<Unit>()
            val task1 = async(Dispatchers.IO) {
                startGate.await()
                container.stockOperationsRepository.postOpeningBalance(
                    actor = owner,
                    request = PostOpeningBalanceRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        referenceId = "OB-RACE-A",
                        idempotencyKey = "IDEM-RACE-A",
                        movementTimestamp = todayTs,
                        lines = listOf(
                            OpeningBalanceLineInput(
                                productId = product.productId,
                                inputUnitId = product.baseUnitId,
                                inputQty = BigDecimal("25"),
                                inputUnitCostInSourceCurrency = BigDecimal("30.00")
                            )
                        )
                    )
                )
            }
            val task2 = async(Dispatchers.IO) {
                startGate.await()
                container.stockOperationsRepository.postOpeningBalance(
                    actor = owner,
                    request = PostOpeningBalanceRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        referenceId = "OB-RACE-B",
                        idempotencyKey = "IDEM-RACE-B",
                        movementTimestamp = todayTs,
                        lines = listOf(
                            OpeningBalanceLineInput(
                                productId = product.productId,
                                inputUnitId = product.baseUnitId,
                                inputQty = BigDecimal("40"),
                                inputUnitCostInSourceCurrency = BigDecimal("35.00")
                            )
                        )
                    )
                )
            }

            startGate.complete(Unit)
            val results = awaitAll(task1, task2)
            val successes = results.filterIsInstance<AppResult.Success<*>>()
            val errors = results.filterIsInstance<AppResult.Error>()

            assertEquals("Exactly one concurrent opening balance must succeed: $results", 1, successes.size)
            assertEquals("Exactly one concurrent opening balance must fail: $results", 1, errors.size)

            val allMovements = db.stockLedgerDao().getAllMovementsForStore(storeId)
                .filter { it.movementType == StockMovementType.OPENING_BALANCE.name }
            assertEquals(1, allMovements.size)

            val allLines = db.stockLedgerDao().getLedgerLinesOrdered(storeId, wh.warehouseId, product.productId)
            assertEquals(1, allLines.size)
            assertEquals(1L, allLines[0].ledgerSeq)

            val recon = container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, product.productId)
            assertTrue("Ledger reconciliation failed after race: $recon", recon is AppResult.Success && recon.data.isConsistent)
        } finally {
            if (db.isOpen) db.close()
            cleanupDbFamily(context, dbName)
        }
    }

    @Test
    fun adjustmentIn_enforcesAutoWac_explicitCostForZeroQtyAndZeroWac_microscopicQtyB4_andLastPositiveCost() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20602L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val manager = createUser(container, storeId, owner, "mgr_adjin", "خالد المدير", UserRole.MANAGER)
            val clerk = createUser(container, storeId, owner, "clk_adjin", "عمر أمين المخزن", UserRole.INVENTORY_CLERK)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!

            val autoWacProduct = createProduct(container, owner, storeId, "SKU-AI-AUTO", "دقيق فاخر", trackExpiry = false)
            val zeroQtyProduct = createProduct(container, owner, storeId, "SKU-AI-ZEROQ", "معكرونة", trackExpiry = false)
            val zeroWacProduct = createProduct(container, owner, storeId, "SKU-AI-ZEROWAC", "عينات مجانية", trackExpiry = false)
            val microProduct = createProduct(container, owner, storeId, "SKU-AI-MICRO", "توابل بالكيلو", trackExpiry = false, allowFractionalQty = true)

            // === الحالة 1: qty > 0 && WAC > 0 (AUTO_WAC إلزامي) ===
            seedPurchaseIn(container, owner, storeId, wh.warehouseId, autoWacProduct, "10", "50.00", "PUR-AI-1", todayTs)

            // رفض تمرير تكلفة يدوية في وضع AUTO_WAC
            val manualInAutoRes = container.stockOperationsRepository.postStockAdjustment(
                actor = owner,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                    reason = InventoryOperationReason.STOCKTAKE_SURPLUS,
                    referenceId = "ADJ-AUTO-MAN-1",
                    idempotencyKey = "IDEM-ADJ-AUTO-MAN-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = autoWacProduct.productId,
                            inputUnitId = autoWacProduct.baseUnitId,
                            inputQty = BigDecimal("2"),
                            explicitUnitCostInSourceCurrency = BigDecimal("55.00"),
                            explicitCostConfirmed = true
                        )
                    )
                )
            )
            assertTrue("Manual cost in AUTO_WAC must fail", manualInAutoRes is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (manualInAutoRes as AppResult.Error).code)

            // نجاح AUTO_WAC لأمين المخزن مع تنقيح التكلفة
            val clerkAutoRes = container.stockOperationsRepository.postStockAdjustment(
                actor = clerk,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                    reason = InventoryOperationReason.STOCKTAKE_SURPLUS,
                    referenceId = "ADJ-AUTO-CLK-1",
                    idempotencyKey = "IDEM-ADJ-AUTO-CLK-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = autoWacProduct.productId,
                            inputUnitId = autoWacProduct.baseUnitId,
                            inputQty = BigDecimal("4")
                        )
                    )
                )
            )
            assertTrue("Clerk AUTO_WAC adjustment failed: $clerkAutoRes", clerkAutoRes is AppResult.Success)
            val clerkAutoData = (clerkAutoRes as AppResult.Success).data
            assertFalse(clerkAutoData.costsIncluded)
            assertNull(clerkAutoData.movement.totalCostValue)
            assertNull(clerkAutoData.lines[0].unitCostBase)
            assertNull(clerkAutoData.lines[0].wacAfter)
            assertEquals("14.0000", clerkAutoData.lines[0].qtyAfter.toPlainString())

            val balAfterAuto = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, autoWacProduct.productId)!!
            assertEquals("14.0000", balAfterAuto.qtyOnHand.toPlainString())
            assertEquals("700.00", balAfterAuto.totalCostValue.toPlainString())
            assertEquals("50.000000", balAfterAuto.avgUnitCost.toPlainString())

            // === الحالة 2: qty == 0 (B3 ب) ===
            val clerkZeroQtyRes = container.stockOperationsRepository.postStockAdjustment(
                actor = clerk,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                    reason = InventoryOperationReason.FOUND_UNRECORDED_STOCK,
                    referenceId = "ADJ-ZQ-CLK-1",
                    idempotencyKey = "IDEM-ADJ-ZQ-CLK-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = zeroQtyProduct.productId,
                            inputUnitId = zeroQtyProduct.baseUnitId,
                            inputQty = BigDecimal("5")
                        )
                    )
                )
            )
            assertTrue("Clerk must be denied on qty==0 ADJUSTMENT_IN", clerkZeroQtyRes is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (clerkZeroQtyRes as AppResult.Error).code)
            assertFalse(clerkZeroQtyRes.message.contains("WAC", ignoreCase = true))

            // المالك بدون تأكيد صريح يُرفض
            val ownerUnconfirmedRes = container.stockOperationsRepository.postStockAdjustment(
                actor = owner,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                    reason = InventoryOperationReason.FOUND_UNRECORDED_STOCK,
                    referenceId = "ADJ-ZQ-OWN-UNCONF",
                    idempotencyKey = "IDEM-ADJ-ZQ-OWN-UNCONF",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = zeroQtyProduct.productId,
                            inputUnitId = zeroQtyProduct.baseUnitId,
                            inputQty = BigDecimal("5"),
                            explicitUnitCostInSourceCurrency = BigDecimal("20.00"),
                            explicitCostConfirmed = false
                        )
                    )
                )
            )
            assertTrue(ownerUnconfirmedRes is AppResult.Error && ownerUnconfirmedRes.code == AppErrorCode.VALIDATION_ERROR)

            // المالك بتكلفة موجبة وتأكيد صريح ينجح
            val ownerZeroQtyRes = container.stockOperationsRepository.postStockAdjustment(
                actor = owner,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                    reason = InventoryOperationReason.FOUND_UNRECORDED_STOCK,
                    referenceId = "ADJ-ZQ-OWN-OK",
                    idempotencyKey = "IDEM-ADJ-ZQ-OWN-OK",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = zeroQtyProduct.productId,
                            inputUnitId = zeroQtyProduct.baseUnitId,
                            inputQty = BigDecimal("5"),
                            explicitUnitCostInSourceCurrency = BigDecimal("20.00"),
                            explicitCostConfirmed = true
                        )
                    )
                )
            )
            assertTrue("Owner explicit cost on qty==0 failed: $ownerZeroQtyRes", ownerZeroQtyRes is AppResult.Success)
            val ownerZeroQtyData = (ownerZeroQtyRes as AppResult.Success).data
            assertEquals("100.00", ownerZeroQtyData.movement.totalCostValue?.toPlainString())
            assertEquals("20.000000", ownerZeroQtyData.lines[0].wacAfter?.toPlainString())

            // === الحالة 3: qty > 0 && WAC == 0 (بذرة شراء مجاني unitCost = 0.00) ===
            seedPurchaseIn(container, owner, storeId, wh.warehouseId, zeroWacProduct, "5", "0.00", "PUR-FREE-1", todayTs)
            val freeBal = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, zeroWacProduct.productId)!!
            assertEquals("5.0000", freeBal.qtyOnHand.toPlainString())
            assertEquals("0.000000", freeBal.avgUnitCost.toPlainString())

            // أمين المخزن يُمنع برسالة محايدة لا تسرّب WAC
            val clerkZeroWacRes = container.stockOperationsRepository.postStockAdjustment(
                actor = clerk,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                    reason = InventoryOperationReason.STOCKTAKE_SURPLUS,
                    referenceId = "ADJ-ZW-CLK-1",
                    idempotencyKey = "IDEM-ADJ-ZW-CLK-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = zeroWacProduct.productId,
                            inputUnitId = zeroWacProduct.baseUnitId,
                            inputQty = BigDecimal("5")
                        )
                    )
                )
            )
            assertTrue("Clerk must be denied on qty>0 && WAC==0", clerkZeroWacRes is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (clerkZeroWacRes as AppResult.Error).code)
            assertFalse(clerkZeroWacRes.message.contains("WAC", ignoreCase = true))
            assertFalse(clerkZeroWacRes.message.contains("0.00"))

            // المالك ينجح بتكلفة موجبة مؤكدة صراحةً: (5*0 + 5*60) / 10 = 30.000000
            val ownerZeroWacRes = container.stockOperationsRepository.postStockAdjustment(
                actor = owner,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                    reason = InventoryOperationReason.STOCKTAKE_SURPLUS,
                    referenceId = "ADJ-ZW-OWN-OK",
                    idempotencyKey = "IDEM-ADJ-ZW-OWN-OK",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = zeroWacProduct.productId,
                            inputUnitId = zeroWacProduct.baseUnitId,
                            inputQty = BigDecimal("5"),
                            explicitUnitCostInSourceCurrency = BigDecimal("60.00"),
                            explicitCostConfirmed = true
                        )
                    )
                )
            )
            assertTrue("Owner explicit cost on qty>0 && WAC==0 failed: $ownerZeroWacRes", ownerZeroWacRes is AppResult.Success)
            val ownerZeroWacData = (ownerZeroWacRes as AppResult.Success).data
            assertEquals("10.0000", ownerZeroWacData.lines[0].qtyAfter.toPlainString())
            assertEquals("300.00", ownerZeroWacData.lines[0].valueAfter?.toPlainString())
            assertEquals("30.000000", ownerZeroWacData.lines[0].wacAfter?.toPlainString())

            val reconZeroWac = container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, zeroWacProduct.productId)
            assertTrue(reconZeroWac is AppResult.Success && reconZeroWac.data.isConsistent)

            // === الحالة 4: رفض الكمية المجهرية في AUTO_WAC (B4 ب) ===
            seedPurchaseIn(container, owner, storeId, wh.warehouseId, microProduct, "10.0000", "1.00", "PUR-MICRO-1", todayTs)
            val microRes = container.stockOperationsRepository.postStockAdjustment(
                actor = clerk,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                    reason = InventoryOperationReason.STOCKTAKE_SURPLUS,
                    referenceId = "ADJ-MICRO-1",
                    idempotencyKey = "IDEM-ADJ-MICRO-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = microProduct.productId,
                            inputUnitId = microProduct.baseUnitId,
                            inputQty = BigDecimal("0.0010")
                        )
                    )
                )
            )
            assertTrue("Microscopic AUTO_WAC qty must be rejected", microRes is AppResult.Error)
            val microErr = microRes as AppResult.Error
            assertEquals(AppErrorCode.VALIDATION_ERROR, microErr.code)
            assertFalse("Error must not leak WAC", microErr.message.contains("WAC", ignoreCase = true))
            assertFalse("Error must not leak numeric WAC", microErr.message.contains("1.00"))
            val microBal = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, microProduct.productId)!!
            assertEquals("10.0000", microBal.qtyOnHand.toPlainString())

            // === الحالة 5: getLastPositiveUnitCostForProduct (OWNER/MANAGER مسموح، INVENTORY_CLERK محظور) ===
            val ownerLastCost = container.stockOperationsRepository.getLastPositiveUnitCostForProduct(
                actor = owner,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = zeroWacProduct.productId
            )
            assertTrue(ownerLastCost is AppResult.Success)
            assertEquals("60.000000", (ownerLastCost as AppResult.Success).data?.toPlainString())

            val managerLastCost = container.stockOperationsRepository.getLastPositiveUnitCostForProduct(
                actor = manager,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = autoWacProduct.productId
            )
            assertTrue(managerLastCost is AppResult.Success)
            assertEquals("50.000000", (managerLastCost as AppResult.Success).data?.toPlainString())

            val clerkLastCost = container.stockOperationsRepository.getLastPositiveUnitCostForProduct(
                actor = clerk,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = autoWacProduct.productId
            )
            assertTrue("Clerk must be denied getLastPositiveUnitCostForProduct", clerkLastCost is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (clerkLastCost as AppResult.Error).code)
        } finally {
            if (db.isOpen) db.close()
        }
    }

    @Test
    fun adjustmentOut_damageOut_expiryOut_supportClerkWithRedaction_rejectManualCost_andAllowExpiredBatchExpiryOut() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20603L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val clerk = createUser(container, storeId, owner, "clk_out", "وليد أمين المخزن", UserRole.INVENTORY_CLERK)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val plainProduct = createProduct(container, owner, storeId, "SKU-OUT-PLAIN", "بسكويت", trackExpiry = false)
            val expiryProduct = createProduct(container, owner, storeId, "SKU-OUT-EXP", "زبادي طازج", trackExpiry = true)

            seedPurchaseIn(container, owner, storeId, wh.warehouseId, plainProduct, "20", "15.00", "PUR-OUT-1", todayTs)
            // بذرة دفعة منتهية عبر PURCHASE_IN للتحقق من إتلافها عبر EXPIRY_OUT
            seedPurchaseIn(
                container, owner, storeId, wh.warehouseId, expiryProduct,
                qty = "10", unitCost = "25.00", idempotencyKey = "PUR-EXP-SEED-1",
                movementTimestamp = epochDayToLocalNoonMillis(today - 30),
                batchNumber = "LOT-EXPIRED-1", expiryEpochDay = today - 5
            )

            // 1. ADJUSTMENT_OUT بواسطة INVENTORY_CLERK مع تنقيح كامل للتكلفة
            val adjOutRes = container.stockOperationsRepository.postStockAdjustment(
                actor = clerk,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_OUT,
                    reason = InventoryOperationReason.STOCKTAKE_SHORTAGE,
                    referenceId = "ADJ-OUT-1",
                    idempotencyKey = "IDEM-ADJ-OUT-1",
                    userNotes = "عجز جرد شهري",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(plainProduct.productId, plainProduct.baseUnitId, BigDecimal("3"))
                    )
                )
            )
            assertTrue("ADJUSTMENT_OUT failed: $adjOutRes", adjOutRes is AppResult.Success)
            val adjOutData = (adjOutRes as AppResult.Success).data
            assertFalse(adjOutData.costsIncluded)
            assertNull(adjOutData.movement.totalCostValue)
            assertNull(adjOutData.lines[0].unitCostBase)
            assertNull(adjOutData.lines[0].lineTotalCostBase)
            assertNull(adjOutData.lines[0].valueBefore)
            assertNull(adjOutData.lines[0].valueAfter)
            assertNull(adjOutData.lines[0].wacBefore)
            assertNull(adjOutData.lines[0].wacAfter)
            assertEquals("17.0000", adjOutData.lines[0].qtyAfter.toPlainString())

            // 2. DAMAGE_OUT بواسطة INVENTORY_CLERK
            val damageOutRes = container.stockOperationsRepository.postStockAdjustment(
                actor = clerk,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.DAMAGE_OUT,
                    reason = InventoryOperationReason.BROKEN_PACKAGING,
                    referenceId = "DMG-OUT-1",
                    idempotencyKey = "IDEM-DMG-OUT-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(plainProduct.productId, plainProduct.baseUnitId, BigDecimal("2"))
                    )
                )
            )
            assertTrue("DAMAGE_OUT failed: $damageOutRes", damageOutRes is AppResult.Success)
            val dmgData = (damageOutRes as AppResult.Success).data
            assertFalse(dmgData.costsIncluded)
            assertNull(dmgData.movement.totalCostValue)
            assertEquals("15.0000", dmgData.lines[0].qtyAfter.toPlainString())

            // 3. رفض تمرير تكلفة يدوية في الصادر (للمالك VALIDATION_ERROR، ولأمين المخزن PERMISSION_DENIED)
            val ownerManualOut = container.stockOperationsRepository.postStockAdjustment(
                actor = owner,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_OUT,
                    reason = InventoryOperationReason.STOCKTAKE_SHORTAGE,
                    referenceId = "ADJ-OUT-MAN-OWN",
                    idempotencyKey = "IDEM-ADJ-OUT-MAN-OWN",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = plainProduct.productId,
                            inputUnitId = plainProduct.baseUnitId,
                            inputQty = BigDecimal("1"),
                            explicitUnitCostInSourceCurrency = BigDecimal("15.00"),
                            explicitCostConfirmed = true
                        )
                    )
                )
            )
            assertTrue(ownerManualOut is AppResult.Error && ownerManualOut.code == AppErrorCode.VALIDATION_ERROR)

            val clerkManualOut = container.stockOperationsRepository.postStockAdjustment(
                actor = clerk,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_OUT,
                    reason = InventoryOperationReason.STOCKTAKE_SHORTAGE,
                    referenceId = "ADJ-OUT-MAN-CLK",
                    idempotencyKey = "IDEM-ADJ-OUT-MAN-CLK",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = plainProduct.productId,
                            inputUnitId = plainProduct.baseUnitId,
                            inputQty = BigDecimal("1"),
                            explicitUnitCostInSourceCurrency = BigDecimal("15.00"),
                            explicitCostConfirmed = true
                        )
                    )
                )
            )
            assertTrue(clerkManualOut is AppResult.Error && clerkManualOut.code == AppErrorCode.PERMISSION_DENIED)

            // 4. EXPIRY_OUT مسموح على الدفعة المنتهية الصلاحية بواسطة INVENTORY_CLERK
            val expiryOutRes = container.stockOperationsRepository.postStockAdjustment(
                actor = clerk,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.EXPIRY_OUT,
                    reason = InventoryOperationReason.EXPIRED_GOODS,
                    referenceId = "EXP-OUT-1",
                    idempotencyKey = "IDEM-EXP-OUT-1",
                    userNotes = "إتلاف دفعة منتهية الصلاحية",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = expiryProduct.productId,
                            inputUnitId = expiryProduct.baseUnitId,
                            inputQty = BigDecimal("10"),
                            batchNumber = "LOT-EXPIRED-1",
                            expiryDateEpochDay = today - 5
                        )
                    )
                )
            )
            assertTrue("EXPIRY_OUT on expired batch must succeed: $expiryOutRes", expiryOutRes is AppResult.Success)
            val expOutData = (expiryOutRes as AppResult.Success).data
            assertFalse(expOutData.costsIncluded)
            assertNull(expOutData.movement.totalCostValue)
            assertEquals("0.0000", expOutData.lines[0].qtyAfter.toPlainString())

            val reconPlain = container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, plainProduct.productId)
            assertTrue(reconPlain is AppResult.Success && reconPlain.data.isConsistent)
            val reconExp = container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, expiryProduct.productId)
            assertTrue(reconExp is AppResult.Success && reconExp.data.isConsistent)
        } finally {
            if (db.isOpen) db.close()
        }
    }

    @Test
    fun expiryBoundariesB2_acceptsToday_rejectsExpired_andBlocksBackdatingBypass() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20604L
        val todayTs = epochDayToLocalNoonMillis(today)
        val backdatedTs = epochDayToLocalNoonMillis(today - 15)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val obTodayProd = createProduct(container, owner, storeId, "SKU-B2-OB-T", "عصير طازج", trackExpiry = true)
            val obExpiredProd = createProduct(container, owner, storeId, "SKU-B2-OB-E", "لبن رائب", trackExpiry = true)
            val adjProd = createProduct(container, owner, storeId, "SKU-B2-ADJ", "جبنة شرائح", trackExpiry = true)

            // 1. OPENING_BALANCE: دفعة تنتهي اليوم == today مقبولة
            val obTodayRes = container.stockOperationsRepository.postOpeningBalance(
                actor = owner,
                request = PostOpeningBalanceRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    referenceId = "OB-TODAY-OK",
                    idempotencyKey = "IDEM-OB-TODAY-OK",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        OpeningBalanceLineInput(
                            productId = obTodayProd.productId,
                            inputUnitId = obTodayProd.baseUnitId,
                            inputQty = BigDecimal("5"),
                            inputUnitCostInSourceCurrency = BigDecimal("10.00"),
                            batchNumber = "LOT-TODAY",
                            expiryDateEpochDay = today
                        )
                    )
                )
            )
            assertTrue("Batch expiring today must be accepted in OPENING_BALANCE: $obTodayRes", obTodayRes is AppResult.Success)

            // 2. OPENING_BALANCE: دفعة منتهية بالأمس (today - 1) مرفوضة
            val obExpiredRes = container.stockOperationsRepository.postOpeningBalance(
                actor = owner,
                request = PostOpeningBalanceRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    referenceId = "OB-EXP-FAIL",
                    idempotencyKey = "IDEM-OB-EXP-FAIL",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        OpeningBalanceLineInput(
                            productId = obExpiredProd.productId,
                            inputUnitId = obExpiredProd.baseUnitId,
                            inputQty = BigDecimal("5"),
                            inputUnitCostInSourceCurrency = BigDecimal("10.00"),
                            batchNumber = "LOT-YESTERDAY",
                            expiryDateEpochDay = today - 1
                        )
                    )
                )
            )
            assertTrue(obExpiredRes is AppResult.Error && obExpiredRes.code == AppErrorCode.VALIDATION_ERROR)

            // 3. OPENING_BALANCE: منع الالتفاف عبر Backdating (movementTimestamp = today - 15)
            val obBackdateRes = container.stockOperationsRepository.postOpeningBalance(
                actor = owner,
                request = PostOpeningBalanceRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    referenceId = "OB-BACKDATE-FAIL",
                    idempotencyKey = "IDEM-OB-BACKDATE-FAIL",
                    movementTimestamp = backdatedTs,
                    lines = listOf(
                        OpeningBalanceLineInput(
                            productId = obExpiredProd.productId,
                            inputUnitId = obExpiredProd.baseUnitId,
                            inputQty = BigDecimal("5"),
                            inputUnitCostInSourceCurrency = BigDecimal("10.00"),
                            batchNumber = "LOT-BACKDATED",
                            expiryDateEpochDay = today - 1
                        )
                    )
                )
            )
            assertTrue("Backdated OPENING_BALANCE must still block expired batch", obBackdateRes is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (obBackdateRes as AppResult.Error).code)

            // 4. ADJUSTMENT_IN: دفعة تنتهي اليوم مقبولة، ومنتهية بالأمس مرفوضة حتى مع Backdating
            val adjTodayRes = container.stockOperationsRepository.postStockAdjustment(
                actor = owner,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                    reason = InventoryOperationReason.FOUND_UNRECORDED_STOCK,
                    referenceId = "ADJ-TODAY-OK",
                    idempotencyKey = "IDEM-ADJ-TODAY-OK",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = adjProd.productId,
                            inputUnitId = adjProd.baseUnitId,
                            inputQty = BigDecimal("3"),
                            explicitUnitCostInSourceCurrency = BigDecimal("20.00"),
                            explicitCostConfirmed = true,
                            batchNumber = "LOT-ADJ-TODAY",
                            expiryDateEpochDay = today
                        )
                    )
                )
            )
            assertTrue("Batch expiring today must be accepted in ADJUSTMENT_IN: $adjTodayRes", adjTodayRes is AppResult.Success)

            val adjExpiredBackdatedRes = container.stockOperationsRepository.postStockAdjustment(
                actor = owner,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                    reason = InventoryOperationReason.STOCKTAKE_SURPLUS,
                    referenceId = "ADJ-BACKDATE-FAIL",
                    idempotencyKey = "IDEM-ADJ-BACKDATE-FAIL",
                    movementTimestamp = backdatedTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = adjProd.productId,
                            inputUnitId = adjProd.baseUnitId,
                            inputQty = BigDecimal("2"),
                            batchNumber = "LOT-ADJ-EXP",
                            expiryDateEpochDay = today - 1
                        )
                    )
                )
            )
            assertTrue("Backdated ADJUSTMENT_IN must still block expired batch", adjExpiredBackdatedRes is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (adjExpiredBackdatedRes as AppResult.Error).code)
        } finally {
            if (db.isOpen) db.close()
        }
    }

    @Test
    fun batchDataGuardC2_rejectsBatchAndExpiryOnNonTrackedProductInBothRepositories() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20605L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val nonTracked = createProduct(container, owner, storeId, "SKU-C2-NT", "ملح طعام", trackExpiry = false)

            // 1. StockOperationsRepository.postOpeningBalance مع batchNumber غير فارغ أو فارغ "" أو expiryDateEpochDay
            val obBatchRes = container.stockOperationsRepository.postOpeningBalance(
                actor = owner,
                request = PostOpeningBalanceRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    referenceId = "OB-C2-1",
                    idempotencyKey = "IDEM-OB-C2-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        OpeningBalanceLineInput(
                            productId = nonTracked.productId,
                            inputUnitId = nonTracked.baseUnitId,
                            inputQty = BigDecimal("5"),
                            inputUnitCostInSourceCurrency = BigDecimal("10.00"),
                            batchNumber = "LOT-ILLEGAL"
                        )
                    )
                )
            )
            assertTrue(obBatchRes is AppResult.Error && obBatchRes.code == AppErrorCode.VALIDATION_ERROR)

            val obEmptyBatchRes = container.stockOperationsRepository.postOpeningBalance(
                actor = owner,
                request = PostOpeningBalanceRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    referenceId = "OB-C2-EMPTY",
                    idempotencyKey = "IDEM-OB-C2-EMPTY",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        OpeningBalanceLineInput(
                            productId = nonTracked.productId,
                            inputUnitId = nonTracked.baseUnitId,
                            inputQty = BigDecimal("5"),
                            inputUnitCostInSourceCurrency = BigDecimal("10.00"),
                            batchNumber = ""
                        )
                    )
                )
            )
            assertTrue(obEmptyBatchRes is AppResult.Error && obEmptyBatchRes.code == AppErrorCode.VALIDATION_ERROR)

            val obExpiryOnlyRes = container.stockOperationsRepository.postOpeningBalance(
                actor = owner,
                request = PostOpeningBalanceRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    referenceId = "OB-C2-EXP",
                    idempotencyKey = "IDEM-OB-C2-EXP",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        OpeningBalanceLineInput(
                            productId = nonTracked.productId,
                            inputUnitId = nonTracked.baseUnitId,
                            inputQty = BigDecimal("5"),
                            inputUnitCostInSourceCurrency = BigDecimal("10.00"),
                            expiryDateEpochDay = today + 90
                        )
                    )
                )
            )
            assertTrue(obExpiryOnlyRes is AppResult.Error && obExpiryOnlyRes.code == AppErrorCode.VALIDATION_ERROR)

            // 2. StockOperationsRepository.postStockAdjustment
            val adjBatchRes = container.stockOperationsRepository.postStockAdjustment(
                actor = owner,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                    reason = InventoryOperationReason.FOUND_UNRECORDED_STOCK,
                    referenceId = "ADJ-C2-1",
                    idempotencyKey = "IDEM-ADJ-C2-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockAdjustmentLineInput(
                            productId = nonTracked.productId,
                            inputUnitId = nonTracked.baseUnitId,
                            inputQty = BigDecimal("5"),
                            explicitUnitCostInSourceCurrency = BigDecimal("10.00"),
                            explicitCostConfirmed = true,
                            batchNumber = "LOT-ILLEGAL-ADJ",
                            expiryDateEpochDay = today + 30
                        )
                    )
                )
            )
            assertTrue(adjBatchRes is AppResult.Error && adjBatchRes.code == AppErrorCode.VALIDATION_ERROR)

            // 3. InventoryRepositoryImpl.postStockMovement (حماية مركزية في المحرك المشترك)
            val legacyBatchRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PUR",
                    referenceId = "PUR-C2-1",
                    idempotencyKey = "IDEM-PUR-C2-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(
                            productId = nonTracked.productId,
                            inputUnitId = nonTracked.baseUnitId,
                            inputQty = BigDecimal("5"),
                            inputUnitCostInSourceCurrency = BigDecimal("10.00"),
                            batchNumber = "LOT-ILLEGAL-LEGACY",
                            expiryDateEpochDay = today + 30
                        )
                    )
                )
            )
            assertTrue("Legacy InventoryRepositoryImpl must enforce C2", legacyBatchRes is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (legacyBatchRes as AppResult.Error).code)

            assertNull(db.stockLedgerDao().getBalance(storeId, wh.warehouseId, nonTracked.productId))
            assertTrue(db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, nonTracked.productId).isEmpty())
        } finally {
            if (db.isOpen) db.close()
        }
    }

    @Test
    fun idempotencyC3_canonicalHashV2_verbatimRetry_persistedActorReverification_andRoleBasedRedaction() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20606L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val clerk = createUser(container, storeId, owner, "clk_c3", "أمين المخزن C3", UserRole.INVENTORY_CLERK)
            val manager = createUser(container, storeId, owner, "mgr_c3", "مدير C3", UserRole.MANAGER)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!

            val prodA = createProduct(container, owner, storeId, "SKU-C3-A", "حليب مجفف", trackExpiry = true)
            val prodB = createProduct(container, owner, storeId, "SKU-C3-B", "شوفان", trackExpiry = false)

            // === 1. اختبارات Canonical Hash V2 (NULL vs EMPTY، تطبيع BigDecimal، UTF-8، ترتيب السطور) ===
            val baseAdjReq = PostStockAdjustmentRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                adjustmentType = StockAdjustmentType.ADJUSTMENT_OUT,
                reason = InventoryOperationReason.STOCKTAKE_SHORTAGE,
                referenceId = "HASH-REF-1",
                idempotencyKey = "HASH-KEY-1",
                userNotes = "ملاحظة عربية متعددة البايتات",
                movementTimestamp = todayTs,
                lines = listOf(
                    StockAdjustmentLineInput(prodB.productId, prodB.baseUnitId, BigDecimal("10"), batchNumber = null)
                )
            )
            val sameNormalizedScaleReq = baseAdjReq.copy(
                lines = listOf(
                    StockAdjustmentLineInput(prodB.productId, prodB.baseUnitId, BigDecimal("10.0000"), batchNumber = null)
                )
            )
            val emptyBatchReq = baseAdjReq.copy(
                lines = listOf(
                    StockAdjustmentLineInput(prodB.productId, prodB.baseUnitId, BigDecimal("10"), batchNumber = "")
                )
            )
            assertEquals(
                StockOperationsRepositoryImpl.computeStockAdjustmentHashV2(baseAdjReq),
                StockOperationsRepositoryImpl.computeStockAdjustmentHashV2(sameNormalizedScaleReq)
            )
            assertNotEquals(
                "NULL and EMPTY batchNumber MUST hash differently",
                StockOperationsRepositoryImpl.computeStockAdjustmentHashV2(baseAdjReq),
                StockOperationsRepositoryImpl.computeStockAdjustmentHashV2(emptyBatchReq)
            )

            // حساسية ترتيب السطور في Canonical Hash V2
            val obLine1 = OpeningBalanceLineInput(prodA.productId, prodA.baseUnitId, BigDecimal("5"), BigDecimal("100.0"), "LOT-1", today + 20)
            val obLine2 = OpeningBalanceLineInput(prodB.productId, prodB.baseUnitId, BigDecimal("8"), BigDecimal("25.50"))
            val obLine3 = OpeningBalanceLineInput(prodA.productId, prodA.baseUnitId, BigDecimal("7"), BigDecimal("110.000000"), "LOT-2", today + 40)
            val obReqOrder1 = PostOpeningBalanceRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                referenceId = "OB-C3-MULTI",
                idempotencyKey = "IDEM-OB-C3-MULTI",
                reason = InventoryOperationReason.OPENING_INVENTORY,
                userNotes = "ترحيل افتتاحي بترتيب محدد",
                movementTimestamp = todayTs,
                lines = listOf(obLine1, obLine2, obLine3)
            )
            val obReqOrderSwapped = obReqOrder1.copy(lines = listOf(obLine2, obLine1, obLine3))
            assertNotEquals(
                "Line order must affect Canonical Hash V2",
                StockOperationsRepositoryImpl.computeOpeningBalanceHashV2(obReqOrder1),
                StockOperationsRepositoryImpl.computeOpeningBalanceHashV2(obReqOrderSwapped)
            )

            // === 2. Verbatim Retry متعدد الأصناف والدفعات (حفظ الترتيب الحي rowid ASC) ===
            val obFirst = container.stockOperationsRepository.postOpeningBalance(owner, obReqOrder1)
            assertTrue("Initial multi-line OB failed: $obFirst", obFirst is AppResult.Success)
            val obFirstData = (obFirst as AppResult.Success).data
            assertFalse(obFirstData.wasIdempotentReplay)
            assertEquals(3, obFirstData.lines.size)

            val movementsCountAfterFirst = db.stockLedgerDao().getAllMovementsForStore(storeId).size
            // إعادة الإرسال بنسخة مطبّعة عشرياً (5.0000 و 100.00)
            val obRetryReq = obReqOrder1.copy(
                lines = listOf(
                    obLine1.copy(inputQty = BigDecimal("5.0000"), inputUnitCostInSourceCurrency = BigDecimal("100.00")),
                    obLine2.copy(inputQty = BigDecimal("8.00"), inputUnitCostInSourceCurrency = BigDecimal("25.5")),
                    obLine3.copy(inputQty = BigDecimal("7.0"), inputUnitCostInSourceCurrency = BigDecimal("110"))
                )
            )
            val obReplay = container.stockOperationsRepository.postOpeningBalance(owner, obRetryReq)
            assertTrue("Verbatim replay failed: $obReplay", obReplay is AppResult.Success)
            val obReplayData = (obReplay as AppResult.Success).data
            assertTrue(obReplayData.wasIdempotentReplay)
            assertTrue(obReplayData.costsIncluded)
            assertEquals(obFirstData.movement.movementId, obReplayData.movement.movementId)
            assertEquals(obFirstData.lines.map { it.lineId }, obReplayData.lines.map { it.lineId })
            assertEquals(listOf(prodA.productId, prodB.productId, prodA.productId), obReplayData.lines.map { it.productId })
            assertEquals(InventoryOperationReason.OPENING_INVENTORY, obReplayData.reason)
            assertEquals("ترحيل افتتاحي بترتيب محدد", obReplayData.userNotes)
            assertEquals(movementsCountAfterFirst, db.stockLedgerDao().getAllMovementsForStore(storeId).size)

            // تعارض الحمولة على نفس المفتاح -> DUPLICATE_RECORD
            val obConflict = container.stockOperationsRepository.postOpeningBalance(
                owner,
                obReqOrder1.copy(userNotes = "ملاحظة مختلفة")
            )
            assertTrue(obConflict is AppResult.Error && obConflict.code == AppErrorCode.DUPLICATE_RECORD)

            // === 3. الحالة أ: محاولة INVENTORY_CLERK إعادة إرسال OPENING_BALANCE أنشأها OWNER ===
            val clerkReplayOb = container.stockOperationsRepository.postOpeningBalance(clerk, obReqOrder1)
            assertTrue("Clerk must be denied replaying OPENING_BALANCE", clerkReplayOb is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (clerkReplayOb as AppResult.Error).code)

            // === 4. الحالة ب: إعادة إرسال حركة مسموحة تشغيلياً (ADJUSTMENT_OUT و AUTO_WAC ADJUSTMENT_IN) ===
            // أنشأها OWNER ويعيد إرسالها INVENTORY_CLERK -> بيانات تشغيلية كاملة وتنقيح كل التكاليف وWAC (null)
            val adjOutReq = PostStockAdjustmentRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                adjustmentType = StockAdjustmentType.ADJUSTMENT_OUT,
                reason = InventoryOperationReason.STOCKTAKE_SHORTAGE,
                referenceId = "ADJ-C3-OUT-1",
                idempotencyKey = "IDEM-ADJ-C3-OUT-1",
                userNotes = "عجز قابل لإعادة الإرسال",
                movementTimestamp = todayTs,
                lines = listOf(StockAdjustmentLineInput(prodB.productId, prodB.baseUnitId, BigDecimal("2")))
            )
            val ownerOut = container.stockOperationsRepository.postStockAdjustment(owner, adjOutReq)
            assertTrue(ownerOut is AppResult.Success)
            val ownerOutData = (ownerOut as AppResult.Success).data
            assertTrue(ownerOutData.costsIncluded)
            assertNotNull(ownerOutData.movement.totalCostValue)
            assertNotNull(ownerOutData.lines[0].unitCostBase)
            assertNotNull(ownerOutData.lines[0].wacAfter)

            val clerkReplayOut = container.stockOperationsRepository.postStockAdjustment(clerk, adjOutReq)
            assertTrue("Clerk replay of ADJUSTMENT_OUT failed: $clerkReplayOut", clerkReplayOut is AppResult.Success)
            val clerkReplayOutData = (clerkReplayOut as AppResult.Success).data
            assertTrue(clerkReplayOutData.wasIdempotentReplay)
            assertFalse(clerkReplayOutData.costsIncluded)
            assertEquals(ownerOutData.movement.movementId, clerkReplayOutData.movement.movementId)
            assertEquals(ownerOutData.lines[0].qtyAfter, clerkReplayOutData.lines[0].qtyAfter)
            assertNull("Clerk replay MUST redact movement totalCostValue", clerkReplayOutData.movement.totalCostValue)
            assertNull("Clerk replay MUST redact unitCostBase", clerkReplayOutData.lines[0].unitCostBase)
            assertNull("Clerk replay MUST redact lineTotalCostBase", clerkReplayOutData.lines[0].lineTotalCostBase)
            assertNull("Clerk replay MUST redact valueBefore", clerkReplayOutData.lines[0].valueBefore)
            assertNull("Clerk replay MUST redact valueAfter", clerkReplayOutData.lines[0].valueAfter)
            assertNull("Clerk replay MUST redact wacBefore", clerkReplayOutData.lines[0].wacBefore)
            assertNull("Clerk replay MUST redact wacAfter", clerkReplayOutData.lines[0].wacAfter)

            // نفس التحقق على AUTO_WAC ADJUSTMENT_IN أنشأها OWNER ويعيد إرسالها INVENTORY_CLERK
            val autoInReq = PostStockAdjustmentRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                reason = InventoryOperationReason.STOCKTAKE_SURPLUS,
                referenceId = "ADJ-C3-IN-1",
                idempotencyKey = "IDEM-ADJ-C3-IN-1",
                userNotes = "فائض جرد AUTO_WAC",
                movementTimestamp = todayTs,
                lines = listOf(StockAdjustmentLineInput(prodB.productId, prodB.baseUnitId, BigDecimal("1")))
            )
            val ownerAutoIn = container.stockOperationsRepository.postStockAdjustment(owner, autoInReq)
            assertTrue(ownerAutoIn is AppResult.Success && ownerAutoIn.data.costsIncluded)

            val clerkReplayAutoIn = container.stockOperationsRepository.postStockAdjustment(clerk, autoInReq)
            assertTrue(clerkReplayAutoIn is AppResult.Success)
            val clerkReplayAutoInData = (clerkReplayAutoIn as AppResult.Success).data
            assertTrue(clerkReplayAutoInData.wasIdempotentReplay)
            assertFalse(clerkReplayAutoInData.costsIncluded)
            assertNull(clerkReplayAutoInData.movement.totalCostValue)
            assertNull(clerkReplayAutoInData.lines[0].unitCostBase)
            assertNull(clerkReplayAutoInData.lines[0].wacAfter)

            // === 5. إعادة التحقق من المستخدم المخزّن في DB عند التعطيل أو تخفيض الدور ===
            val mgrEntity = db.userDao().getUserById(manager.userId)!!
            // تخفيض دور manager في DB إلى INVENTORY_CLERK مع تمرير كائن manager القديم
            db.userDao().upsertAll(listOf(mgrEntity.copy(role = UserRole.INVENTORY_CLERK.name)))
            val demotedReplay = container.stockOperationsRepository.postOpeningBalance(manager, obReqOrder1)
            assertTrue("Demoted user with stale UserAccount must be denied", demotedReplay is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (demotedReplay as AppResult.Error).code)

            // تعطيل المستخدم في DB
            db.userDao().updateUserStatus(clerk.userId, false)
            val deactivatedReplay = container.stockOperationsRepository.postStockAdjustment(clerk, adjOutReq)
            assertTrue("Deactivated user must be denied before replay", deactivatedReplay is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (deactivatedReplay as AppResult.Error).code)
        } finally {
            if (db.isOpen) db.close()
        }
    }

    @Test
    fun auditPrivacyC4_andLegacyPrivilegeClosureB5_protectNotesSummaryAndInventoryRepository() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20607L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val clerk = createUser(container, storeId, owner, "clk_b5", "ماجد أمين المخزن", UserRole.INVENTORY_CLERK)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val prod = createProduct(container, owner, storeId, "SKU-B5-1", "قهوة عربية", trackExpiry = false)

            // 1. B5 (أ): إغلاق تجاوز الصلاحية في InventoryRepositoryImpl.postStockMovement
            val legacyClerkOb = container.inventoryRepository.postStockMovement(
                actor = clerk,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.OPENING_BALANCE,
                    referenceType = "OPENING_BALANCE",
                    referenceId = "LEG-OB-1",
                    idempotencyKey = "IDEM-LEG-OB-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(prod.productId, prod.baseUnitId, BigDecimal("5"), BigDecimal("137.45"))
                    )
                )
            )
            assertTrue("Legacy postStockMovement must block CLERK on OPENING_BALANCE", legacyClerkOb is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (legacyClerkOb as AppResult.Error).code)

            val legacyClerkAdjInCost = container.inventoryRepository.postStockMovement(
                actor = clerk,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.ADJUSTMENT_IN,
                    referenceType = "STOCK_ADJUSTMENT",
                    referenceId = "LEG-ADJ-1",
                    idempotencyKey = "IDEM-LEG-ADJ-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(prod.productId, prod.baseUnitId, BigDecimal("5"), BigDecimal("137.45"))
                    )
                )
            )
            assertTrue("Legacy postStockMovement must block CLERK on cost-bearing ADJUSTMENT_IN", legacyClerkAdjInCost is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (legacyClerkAdjInCost as AppResult.Error).code)

            // الحفاظ الكامل على توافق PURCHASE_IN لأمين المخزن
            val legacyClerkPurchase = container.inventoryRepository.postStockMovement(
                actor = clerk,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PUR",
                    referenceId = "LEG-PUR-OK",
                    idempotencyKey = "IDEM-LEG-PUR-OK",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(prod.productId, prod.baseUnitId, BigDecimal("4"), BigDecimal("137.45"))
                    )
                )
            )
            assertTrue("Legacy PURCHASE_IN by INVENTORY_CLERK must stay compatible: $legacyClerkPurchase", legacyClerkPurchase is AppResult.Success)

            // 2. C4: reference_type، بادئة [REASON:<CODE>]، حفظ ملاحظة المستخدم المحتوية على أرقام دون تشويه، وعدم تسريب التكلفة أو WAC
            val userNumericNotes = "جرد رف 4 - عدد 250 عبوة"
            val adjRes = container.stockOperationsRepository.postStockAdjustment(
                actor = owner,
                request = PostStockAdjustmentRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                    reason = InventoryOperationReason.STOCKTAKE_SURPLUS,
                    referenceId = "ADJ-C4-PRIVACY",
                    idempotencyKey = "IDEM-ADJ-C4-PRIVACY",
                    userNotes = userNumericNotes,
                    movementTimestamp = todayTs,
                    lines = listOf(StockAdjustmentLineInput(prod.productId, prod.baseUnitId, BigDecimal("2")))
                )
            )
            assertTrue("Adjustment C4 failed: $adjRes", adjRes is AppResult.Success)
            val adjData = (adjRes as AppResult.Success).data
            assertEquals("STOCK_ADJUSTMENT", adjData.movement.referenceType)
            assertEquals("[REASON:STOCKTAKE_SURPLUS] $userNumericNotes", adjData.movement.notes)

            val (extractedReason, extractedNotes) = InventoryOperationReason.extractStructuredNotes(adjData.movement.notes)
            assertEquals(InventoryOperationReason.STOCKTAKE_SURPLUS, extractedReason)
            assertEquals(userNumericNotes, extractedNotes)

            // التحقق من خلو notes و audit_logs.summary من أي تكلفة (137.45 أو 274.90) أو WAC
            assertFalse(adjData.movement.notes.contains("137.45"))
            assertFalse(adjData.movement.notes.contains("274.90"))
            assertFalse(adjData.movement.notes.contains("WAC", ignoreCase = true))

            val auditLogs = db.auditLogDao().getAllLogsForStore(storeId)
            val movementAudit = auditLogs.firstOrNull { it.entityId == adjData.movement.movementId }
            assertNotNull("Audit log for adjustment movement must exist", movementAudit)
            assertFalse("Audit summary must not leak unit cost", movementAudit!!.summary.contains("137.45"))
            assertFalse("Audit summary must not leak line total cost", movementAudit.summary.contains("274.90"))
            assertFalse("Audit summary must not leak WAC", movementAudit.summary.contains("WAC", ignoreCase = true))
        } finally {
            if (db.isOpen) db.close()
        }
    }

    @Test
    fun recoveryGateAndCrossStoreSecurityAuditC6_failClosedWithoutAudit_andRecordDeniedOutsideTx() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20608L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        val holder = DatabaseHolder(context = context, initialDatabase = db)
        val gatedStockOps = StockOperationsRepositoryImpl(
            databaseHolder = holder,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeA, ownerA) = setupStore(container, storeName = "متجر أ", ownerUsername = "owner_store_a")
            val clerkA = createUser(container, storeA, ownerA, "clerk_a", "أمين مخزن أ", UserRole.INVENTORY_CLERK)
            val whA = container.inventoryRepository.getDefaultWarehouse(storeA)!!
            val prodA = createProduct(container, ownerA, storeA, "SKU-C6-A", "تمور", trackExpiry = false)

            val (storeB, ownerB) = setupStore(container, storeName = "متجر ب", ownerUsername = "owner_store_b")

            // === 1. محاولة مرفوضة داخل نفس المتجر (تسجل PERMISSION_DENIED خارج المعاملة المُجهضة) ===
            val storeAAuditCountBefore = db.auditLogDao().getAllLogsForStore(storeA).size
            val deniedSameStore = gatedStockOps.postOpeningBalance(
                actor = clerkA,
                request = PostOpeningBalanceRequest(
                    storeId = storeA,
                    warehouseId = whA.warehouseId,
                    referenceId = "OB-DENIED-SAME",
                    idempotencyKey = "IDEM-OB-DENIED-SAME",
                    movementTimestamp = todayTs,
                    lines = listOf(OpeningBalanceLineInput(prodA.productId, prodA.baseUnitId, BigDecimal("5"), BigDecimal("10.00")))
                )
            )
            assertTrue(deniedSameStore is AppResult.Error && deniedSameStore.code == AppErrorCode.PERMISSION_DENIED)
            val storeALogsAfterSame = db.auditLogDao().getAllLogsForStore(storeA)
            assertEquals(storeAAuditCountBefore + 1, storeALogsAfterSame.size)
            val sameStoreAudit = storeALogsAfterSame.last()
            assertEquals(AuditAction.PERMISSION_DENIED.name, sameStoreAudit.action)
            assertNull(sameStoreAudit.financialAmount)

            // === 2. محاولة عبور بين المتاجر (ownerB يستهدف storeA) ===
            // التسجيل الأمني يجب أن يُكتب حصراً في storeB بـ CROSS_STORE_ACCESS_ATTEMPT و AuditEntityType.SECURITY و financialAmount = null
            // مع عدم لمس سجلات storeA نهائياً
            val storeALogsCountBeforeCross = db.auditLogDao().getAllLogsForStore(storeA).size
            val storeBLogsCountBeforeCross = db.auditLogDao().getAllLogsForStore(storeB).size

            val crossOb = gatedStockOps.postOpeningBalance(
                actor = ownerB,
                request = PostOpeningBalanceRequest(
                    storeId = storeA,
                    warehouseId = whA.warehouseId,
                    referenceId = "OB-CROSS-1",
                    idempotencyKey = "IDEM-OB-CROSS-1",
                    movementTimestamp = todayTs,
                    lines = listOf(OpeningBalanceLineInput(prodA.productId, prodA.baseUnitId, BigDecimal("3"), BigDecimal("10.00")))
                )
            )
            val crossAdj = gatedStockOps.postStockAdjustment(
                actor = ownerB,
                request = PostStockAdjustmentRequest(
                    storeId = storeA,
                    warehouseId = whA.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_OUT,
                    reason = InventoryOperationReason.STOCKTAKE_SHORTAGE,
                    referenceId = "ADJ-CROSS-1",
                    idempotencyKey = "IDEM-ADJ-CROSS-1",
                    movementTimestamp = todayTs,
                    lines = listOf(StockAdjustmentLineInput(prodA.productId, prodA.baseUnitId, BigDecimal("1")))
                )
            )
            val crossElig = gatedStockOps.checkOpeningBalanceEligibility(ownerB, storeA, whA.warehouseId, prodA.productId)
            val crossLastCost = gatedStockOps.getLastPositiveUnitCostForProduct(ownerB, storeA, whA.warehouseId, prodA.productId)

            assertTrue(crossOb is AppResult.Error && crossOb.code == AppErrorCode.PERMISSION_DENIED)
            assertTrue(crossAdj is AppResult.Error && crossAdj.code == AppErrorCode.PERMISSION_DENIED)
            assertTrue(crossElig is AppResult.Error && crossElig.code == AppErrorCode.PERMISSION_DENIED)
            assertTrue(crossLastCost is AppResult.Error && crossLastCost.code == AppErrorCode.PERMISSION_DENIED)

            // متجر أ الضحية لم يُكتب فيه أي سجل تدقيق
            assertEquals(storeALogsCountBeforeCross, db.auditLogDao().getAllLogsForStore(storeA).size)

            // متجر ب سجل 4 قيود أمنية CROSS_STORE_ACCESS_ATTEMPT
            val storeBLogsAfterCross = db.auditLogDao().getAllLogsForStore(storeB)
            assertEquals(storeBLogsCountBeforeCross + 4, storeBLogsAfterCross.size)
            val newCrossLogs = storeBLogsAfterCross.takeLast(4)
            for (log in newCrossLogs) {
                assertEquals(storeB, log.storeId)
                assertEquals(AuditAction.PERMISSION_DENIED.name, log.action)
                assertEquals(AuditEntityType.SECURITY.name, log.entityType)
                assertEquals("CROSS_STORE_ACCESS_ATTEMPT", log.entityId)
                assertNull(log.financialAmount)
            }

            // === 3. بوابة التعافي CRITICAL_RECOVERY_UNVERIFIED (رفض فوري دون أي audit_logs) ===
            val auditCountBeforeRecoveryA = db.auditLogDao().getAllLogsForStore(storeA).size
            val auditCountBeforeRecoveryB = db.auditLogDao().getAllLogsForStore(storeB).size
            holder.markRecoveryUnverified()

            val recOb = gatedStockOps.postOpeningBalance(
                actor = ownerA,
                request = PostOpeningBalanceRequest(
                    storeId = storeA,
                    warehouseId = whA.warehouseId,
                    referenceId = "OB-REC-1",
                    idempotencyKey = "IDEM-OB-REC-1",
                    movementTimestamp = todayTs,
                    lines = listOf(OpeningBalanceLineInput(prodA.productId, prodA.baseUnitId, BigDecimal("2"), BigDecimal("10.00")))
                )
            )
            val recAdj = gatedStockOps.postStockAdjustment(
                actor = ownerA,
                request = PostStockAdjustmentRequest(
                    storeId = storeA,
                    warehouseId = whA.warehouseId,
                    adjustmentType = StockAdjustmentType.ADJUSTMENT_OUT,
                    reason = InventoryOperationReason.STOCKTAKE_SHORTAGE,
                    referenceId = "ADJ-REC-1",
                    idempotencyKey = "IDEM-ADJ-REC-1",
                    movementTimestamp = todayTs,
                    lines = listOf(StockAdjustmentLineInput(prodA.productId, prodA.baseUnitId, BigDecimal("1")))
                )
            )
            val recElig = gatedStockOps.checkOpeningBalanceEligibility(ownerA, storeA, whA.warehouseId, prodA.productId)
            val recLastCost = gatedStockOps.getLastPositiveUnitCostForProduct(ownerA, storeA, whA.warehouseId, prodA.productId)

            assertTrue(recOb is AppResult.Error && recOb.code == AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED)
            assertTrue(recAdj is AppResult.Error && recAdj.code == AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED)
            assertTrue(recElig is AppResult.Error && recElig.code == AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED)
            assertTrue(recLastCost is AppResult.Error && recLastCost.code == AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED)

            // صفر سجلات تدقيق إضافية أثناء CRITICAL_RECOVERY_UNVERIFIED
            assertEquals(auditCountBeforeRecoveryA, db.auditLogDao().getAllLogsForStore(storeA).size)
            assertEquals(auditCountBeforeRecoveryB, db.auditLogDao().getAllLogsForStore(storeB).size)
        } finally {
            holder.closeForShutdown()
            if (db.isOpen) db.close()
        }
    }

    private fun assertRejectedSpecificallyByC2(contextLabel: String, result: AppResult<*>) {
        assertTrue("$contextLabel must fail with C2 VALIDATION_ERROR, got: $result", result is AppResult.Error)
        val err = result as AppResult.Error
        assertEquals("$contextLabel must return VALIDATION_ERROR", AppErrorCode.VALIDATION_ERROR, err.code)
        assertTrue(
            "$contextLabel must carry C2 non-tracked guard message (1), got: ${err.message}",
            err.message.contains("لا يتتبع تواريخ الصلاحية")
        )
        assertTrue(
            "$contextLabel must carry C2 non-tracked guard message (2), got: ${err.message}",
            err.message.contains("لا يجوز تمرير بيانات دفعة أو تاريخ صلاحية")
        )
    }

    private fun assertProductBatchesStrictlyEqual(
        contextLabel: String,
        expected: List<ProductBatchEntity>,
        actual: List<ProductBatchEntity>
    ) {
        val expSorted = expected.sortedBy { it.batchId }
        val actSorted = actual.sortedBy { it.batchId }
        assertEquals("$contextLabel: product_batches row count changed", expSorted.size, actSorted.size)
        for (i in expSorted.indices) {
            val e = expSorted[i]
            val a = actSorted[i]
            assertEquals("$contextLabel[$i].batchId", e.batchId, a.batchId)
            assertEquals("$contextLabel[$i].storeId", e.storeId, a.storeId)
            assertEquals("$contextLabel[$i].warehouseId", e.warehouseId, a.warehouseId)
            assertEquals("$contextLabel[$i].productId", e.productId, a.productId)
            assertEquals("$contextLabel[$i].batchNumber", e.batchNumber, a.batchNumber)
            assertEquals("$contextLabel[$i].expiryDateEpochDay", e.expiryDateEpochDay, a.expiryDateEpochDay)
            assertEquals("$contextLabel[$i].qtyRemaining", e.qtyRemaining.toPlainString(), a.qtyRemaining.toPlainString())
            assertEquals("$contextLabel[$i].createdAt", e.createdAt, a.createdAt)
            assertEquals("$contextLabel[$i].updatedAt", e.updatedAt, a.updatedAt)
        }
    }

    private suspend fun assertC2RejectionHasZeroSideEffects(
        contextLabel: String,
        db: SmartGroceryDatabase,
        storeId: String,
        warehouseId: String,
        productId: String,
        block: suspend () -> AppResult<*>
    ) {
        val movementsBefore = db.stockLedgerDao().countMovementsForStore(storeId)
        val linesBefore = db.stockLedgerDao().countLedgerLinesForProduct(storeId, warehouseId, productId)
        val balanceBefore = db.stockLedgerDao().getBalance(storeId, warehouseId, productId)
        val batchesBefore = db.stockLedgerDao().getAllBatchesForStore(storeId)

        val res = block()
        assertRejectedSpecificallyByC2(contextLabel, res)

        assertEquals("$contextLabel must not insert stock_movements", movementsBefore, db.stockLedgerDao().countMovementsForStore(storeId))
        assertEquals("$contextLabel must not insert stock_movement_lines", linesBefore, db.stockLedgerDao().countLedgerLinesForProduct(storeId, warehouseId, productId))
        val balanceAfter = db.stockLedgerDao().getBalance(storeId, warehouseId, productId)
        if (balanceBefore == null) {
            assertNull("$contextLabel must not create stock_balances row", balanceAfter)
        } else {
            assertNotNull("$contextLabel must keep stock_balances row", balanceAfter)
            assertEquals("$contextLabel.qtyOnHand", balanceBefore.qtyOnHand.toPlainString(), balanceAfter!!.qtyOnHand.toPlainString())
            assertEquals("$contextLabel.totalCostValue", balanceBefore.totalCostValue.toPlainString(), balanceAfter.totalCostValue.toPlainString())
            assertEquals("$contextLabel.avgUnitCost", balanceBefore.avgUnitCost.toPlainString(), balanceAfter.avgUnitCost.toPlainString())
            assertEquals("$contextLabel.lastLedgerSeq", balanceBefore.lastLedgerSeq, balanceAfter.lastLedgerSeq)
        }
        val batchesAfter = db.stockLedgerDao().getAllBatchesForStore(storeId)
        assertProductBatchesStrictlyEqual(contextLabel, batchesBefore, batchesAfter)
    }

    @Test
    fun c2SolutionB_nonTrackedRejectsBatchAndExpiryAcrossAllPaths_preservesNormalWacAndHistoricalAnomalousBatches() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20610L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        val vmStore = ViewModelStore()
        try {
            val (storeId, owner) = setupStore(container, storeName = "بقالة قبول C2", ownerUsername = "owner_c2b")
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!

            val cleanObProd = createProduct(container, owner, storeId, "SKU-C2B-OB", "شعير نظيف", trackExpiry = false)
            val cleanProd = createProduct(container, owner, storeId, "SKU-C2B-CLEAN", "عدس أحمر", trackExpiry = false)
            val anomalousObProd = createProduct(container, owner, storeId, "SKU-C2B-ANOM-OB", "كمون تاريخي افتتاحي", trackExpiry = false)
            val anomalousProd = createProduct(container, owner, storeId, "SKU-C2B-ANOM", "فلفل أسود تاريخي", trackExpiry = false)

            val invalidBatchVariants: List<Triple<String, String?, Long?>> = listOf(
                Triple("batchOnly", "LOT-NT-ONLY", null),
                Triple("emptyBatchOnly", "", null),
                Triple("expiryOnly", null, today + 45),
                Triple("bothBatchAndExpiry", "LOT-NT-BOTH", today + 45)
            )

            // =========================================================================
            // القسم 1: صنف غير متتبع نظيف تماماً (صفر صفوف في product_batches)
            // =========================================================================

            // 1.1 OPENING_BALANCE عبر المستودع الجديد (طلب سليم تماماً عدا بيانات الدفعة/الصلاحية)
            for ((variant, batchNo, expiryDay) in invalidBatchVariants) {
                assertC2RejectionHasZeroSideEffects(
                    contextLabel = "clean/OPENING_BALANCE/$variant",
                    db = db,
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = cleanObProd.productId
                ) {
                    container.stockOperationsRepository.postOpeningBalance(
                        actor = owner,
                        request = PostOpeningBalanceRequest(
                            storeId = storeId,
                            warehouseId = wh.warehouseId,
                            referenceId = "OB-C2B-$variant",
                            idempotencyKey = "IDEM-OB-C2B-$variant",
                            reason = InventoryOperationReason.OPENING_INVENTORY,
                            movementTimestamp = todayTs,
                            lines = listOf(
                                OpeningBalanceLineInput(
                                    productId = cleanObProd.productId,
                                    inputUnitId = cleanObProd.baseUnitId,
                                    inputQty = BigDecimal("10"),
                                    inputUnitCostInSourceCurrency = BigDecimal("40.00"),
                                    batchNumber = batchNo,
                                    expiryDateEpochDay = expiryDay
                                )
                            )
                        )
                    )
                }
            }

            // 1.2 PURCHASE_IN عبر المستودع القديم قبل التهيئة
            for ((variant, batchNo, expiryDay) in invalidBatchVariants) {
                assertC2RejectionHasZeroSideEffects(
                    contextLabel = "clean/PURCHASE_IN/$variant",
                    db = db,
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = cleanProd.productId
                ) {
                    container.inventoryRepository.postStockMovement(
                        actor = owner,
                        request = PostStockMovementRequest(
                            storeId = storeId,
                            warehouseId = wh.warehouseId,
                            movementType = StockMovementType.PURCHASE_IN,
                            referenceType = "PUR",
                            referenceId = "PUR-C2B-$variant",
                            idempotencyKey = "IDEM-PUR-C2B-$variant",
                            movementTimestamp = todayTs,
                            lines = listOf(
                                StockMovementLineInput(
                                    productId = cleanProd.productId,
                                    inputUnitId = cleanProd.baseUnitId,
                                    inputQty = BigDecimal("10"),
                                    inputUnitCostInSourceCurrency = BigDecimal("40.00"),
                                    batchNumber = batchNo,
                                    expiryDateEpochDay = expiryDay
                                )
                            )
                        )
                    )
                }
            }

            // تهيئة رصيد سليم للصنف النظيف (10 @ 40.00 => qty=10, value=400.00, WAC=40.000000) لتصبح جميع الحركات اللاحقة سليمة تماماً عدا C2
            seedPurchaseIn(container, owner, storeId, wh.warehouseId, cleanProd, "10", "40.00", "PUR-C2B-SEED-1", todayTs)

            // 1.3 SALE_OUT (المستودع القديم) و ADJUSTMENT_IN / ADJUSTMENT_OUT / DAMAGE_OUT / EXPIRY_OUT (المستودع الجديد)
            for ((variant, batchNo, expiryDay) in invalidBatchVariants) {
                assertC2RejectionHasZeroSideEffects(
                    contextLabel = "clean/SALE_OUT/$variant",
                    db = db,
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = cleanProd.productId
                ) {
                    container.inventoryRepository.postStockMovement(
                        actor = owner,
                        request = PostStockMovementRequest(
                            storeId = storeId,
                            warehouseId = wh.warehouseId,
                            movementType = StockMovementType.SALE_OUT,
                            referenceType = "INV",
                            referenceId = "SALE-C2B-$variant",
                            idempotencyKey = "IDEM-SALE-C2B-$variant",
                            movementTimestamp = todayTs,
                            lines = listOf(
                                StockMovementLineInput(
                                    productId = cleanProd.productId,
                                    inputUnitId = cleanProd.baseUnitId,
                                    inputQty = BigDecimal("2"),
                                    batchNumber = batchNo,
                                    expiryDateEpochDay = expiryDay
                                )
                            )
                        )
                    )
                }

                val adjustmentCases = listOf(
                    StockAdjustmentType.ADJUSTMENT_IN to InventoryOperationReason.STOCKTAKE_SURPLUS,
                    StockAdjustmentType.ADJUSTMENT_OUT to InventoryOperationReason.STOCKTAKE_SHORTAGE,
                    StockAdjustmentType.DAMAGE_OUT to InventoryOperationReason.DAMAGED_GOODS,
                    StockAdjustmentType.EXPIRY_OUT to InventoryOperationReason.EXPIRED_GOODS
                )
                for ((adjType, reason) in adjustmentCases) {
                    assertC2RejectionHasZeroSideEffects(
                        contextLabel = "clean/${adjType.name}/$variant",
                        db = db,
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        productId = cleanProd.productId
                    ) {
                        container.stockOperationsRepository.postStockAdjustment(
                            actor = owner,
                            request = PostStockAdjustmentRequest(
                                storeId = storeId,
                                warehouseId = wh.warehouseId,
                                adjustmentType = adjType,
                                reason = reason,
                                referenceId = "ADJ-C2B-${adjType.name}-$variant",
                                idempotencyKey = "IDEM-ADJ-C2B-${adjType.name}-$variant",
                                movementTimestamp = todayTs,
                                lines = listOf(
                                    StockAdjustmentLineInput(
                                        productId = cleanProd.productId,
                                        inputUnitId = cleanProd.baseUnitId,
                                        inputQty = BigDecimal("2"),
                                        batchNumber = batchNo,
                                        expiryDateEpochDay = expiryDay
                                    )
                                )
                            )
                        )
                    }
                }
            }

            // 1.4 نجاح PURCHASE_IN و SALE_OUT العاديين بدون دفعة/صلاحية وتحديث الرصيد وWAC بدقة بلا FEFO وبلا مساس بـ product_batches
            val cleanSecondPurchase = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PUR",
                    referenceId = "PUR-C2B-OK-2",
                    idempotencyKey = "IDEM-PUR-C2B-OK-2",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(
                            productId = cleanProd.productId,
                            inputUnitId = cleanProd.baseUnitId,
                            inputQty = BigDecimal("10"),
                            inputUnitCostInSourceCurrency = BigDecimal("70.00"),
                            batchNumber = null,
                            expiryDateEpochDay = null
                        )
                    )
                )
            )
            assertTrue("Normal PURCHASE_IN on clean non-tracked must succeed: $cleanSecondPurchase", cleanSecondPurchase is AppResult.Success)
            val cleanSaleRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "SALE-C2B-OK-1",
                    idempotencyKey = "IDEM-SALE-C2B-OK-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(
                            productId = cleanProd.productId,
                            inputUnitId = cleanProd.baseUnitId,
                            inputQty = BigDecimal("4"),
                            batchNumber = null,
                            expiryDateEpochDay = null
                        )
                    )
                )
            )
            assertTrue("Normal SALE_OUT on clean non-tracked must succeed: $cleanSaleRes", cleanSaleRes is AppResult.Success)
            val cleanSaleData = (cleanSaleRes as AppResult.Success).data
            assertEquals("No FEFO splitting should occur for non-tracked SALE_OUT", 1, cleanSaleData.lines.size)
            assertNull(cleanSaleData.lines[0].batchNumber)
            assertNull(cleanSaleData.lines[0].expiryDateEpochDay)
            assertEquals("220.00", cleanSaleData.movement.totalCostValue?.toPlainString())

            // (10*40 + 10*70) = 1100 / 20 = 55.000000؛ بعد بيع 4 => 16.0000 بقيمة 880.00 و WAC 55.000000
            val cleanBal = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, cleanProd.productId)!!
            assertEquals("16.0000", cleanBal.qtyOnHand.toPlainString())
            assertEquals("880.00", cleanBal.totalCostValue.toPlainString())
            assertEquals("55.000000", cleanBal.avgUnitCost.toPlainString())
            val cleanRecon = container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, cleanProd.productId)
            assertTrue("Ledger reconciliation for clean non-tracked must be consistent: $cleanRecon", cleanRecon is AppResult.Success && cleanRecon.data.isConsistent)
            val cleanFefoPlan = container.inventoryRepository.planFefoAllocation(owner, storeId, wh.warehouseId, cleanProd.productId, BigDecimal("1"), today)
            assertTrue("FEFO must not operate on non-tracked product", cleanFefoPlan is AppResult.Error && cleanFefoPlan.code == AppErrorCode.VALIDATION_ERROR)
            assertTrue(db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, cleanProd.productId).isEmpty())

            // =========================================================================
            // القسم 2: تكرار السيناريو مع دفعات تاريخية شاذة محقونة مباشرة في product_batches في قاعدة الاختبار فقط
            // =========================================================================
            seedPurchaseIn(container, owner, storeId, wh.warehouseId, anomalousProd, "10", "50.00", "PUR-ANOM-SEED-1", todayTs)

            val histExpiredBatch = ProductBatchEntity(
                batchId = "ANOM-HIST-EXP-1",
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = anomalousProd.productId,
                batchNumber = "HIST-EXP-1",
                expiryDateEpochDay = today - 5,
                qtyRemaining = BigDecimal("3.5000"),
                createdAt = todayTs - 86_400_000L,
                updatedAt = todayTs - 86_400_000L
            )
            val histFutureBatch = ProductBatchEntity(
                batchId = "ANOM-HIST-FUT-2",
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = anomalousProd.productId,
                batchNumber = "HIST-FUT-2",
                expiryDateEpochDay = today + 20,
                qtyRemaining = BigDecimal("2.0000"),
                createdAt = todayTs - 43_200_000L,
                updatedAt = todayTs - 43_200_000L
            )
            val histObBatch = ProductBatchEntity(
                batchId = "ANOM-HIST-OB-3",
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = anomalousObProd.productId,
                batchNumber = "HIST-OB-3",
                expiryDateEpochDay = today + 15,
                qtyRemaining = BigDecimal("4.0000"),
                createdAt = todayTs - 10_000L,
                updatedAt = todayTs - 10_000L
            )
            db.stockLedgerDao().insertBatch(histExpiredBatch)
            db.stockLedgerDao().insertBatch(histFutureBatch)
            db.stockLedgerDao().insertBatch(histObBatch)

            val anomalousSnapshotBefore = db.stockLedgerDao().getAllBatchesForStore(storeId)
            assertEquals(3, anomalousSnapshotBefore.size)

            val anomalousInvalidVariants: List<Triple<String, String?, Long?>> = listOf(
                Triple("exactExpiredRow", "HIST-EXP-1", today - 5),
                Triple("exactFutureRow", "HIST-FUT-2", today + 20),
                Triple("batchOnlyExisting", "HIST-EXP-1", null),
                Triple("expiryOnlyExisting", null, today + 20)
            )

            // 2.1 وجود دفعة تاريخية شاذة يمنع أيضاً OPENING_BALANCE (عبر أهلية B1 قبل الترحيل أو C2) بـ VALIDATION_ERROR دون أي أثر على product_batches
            val anomObElig = container.stockOperationsRepository.checkOpeningBalanceEligibility(
                actor = owner,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = anomalousObProd.productId
            )
            assertTrue("Eligibility check must succeed: $anomObElig", anomObElig is AppResult.Success)
            assertFalse("Product with historical anomalous batch must not be eligible for OPENING_BALANCE", (anomObElig as AppResult.Success).data.isEligible)
            assertEquals(1, anomObElig.data.existingBatchCount)

            for ((variant, batchNo, expiryDay) in listOf(
                Triple("exactObRow", "HIST-OB-3", today + 15),
                Triple("batchOnly", "HIST-OB-3", null),
                Triple("expiryOnly", null, today + 15)
            )) {
                val movementsBefore = db.stockLedgerDao().countMovementsForStore(storeId)
                val obAnomRes = container.stockOperationsRepository.postOpeningBalance(
                    actor = owner,
                    request = PostOpeningBalanceRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        referenceId = "OB-ANOM-$variant",
                        idempotencyKey = "IDEM-OB-ANOM-$variant",
                        reason = InventoryOperationReason.OPENING_INVENTORY,
                        movementTimestamp = todayTs,
                        lines = listOf(
                            OpeningBalanceLineInput(
                                productId = anomalousObProd.productId,
                                inputUnitId = anomalousObProd.baseUnitId,
                                inputQty = BigDecimal("6"),
                                inputUnitCostInSourceCurrency = BigDecimal("30.00"),
                                batchNumber = batchNo,
                                expiryDateEpochDay = expiryDay
                            )
                        )
                    )
                )
                assertTrue("anomalous/OPENING_BALANCE/$variant must fail: $obAnomRes", obAnomRes is AppResult.Error)
                assertEquals(AppErrorCode.VALIDATION_ERROR, (obAnomRes as AppResult.Error).code)
                assertEquals(movementsBefore, db.stockLedgerDao().countMovementsForStore(storeId))
                assertNull(db.stockLedgerDao().getBalance(storeId, wh.warehouseId, anomalousObProd.productId))
                assertProductBatchesStrictlyEqual("anomalous/OPENING_BALANCE/$variant", anomalousSnapshotBefore, db.stockLedgerDao().getAllBatchesForStore(storeId))
            }

            // 2.2 رفض PURCHASE_IN / SALE_OUT / ADJUSTMENT_IN / ADJUSTMENT_OUT / DAMAGE_OUT / EXPIRY_OUT مع وجود دفعات شاذة
            for ((variant, batchNo, expiryDay) in anomalousInvalidVariants) {
                assertC2RejectionHasZeroSideEffects(
                    contextLabel = "anomalous/PURCHASE_IN/$variant",
                    db = db,
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = anomalousProd.productId
                ) {
                    container.inventoryRepository.postStockMovement(
                        actor = owner,
                        request = PostStockMovementRequest(
                            storeId = storeId,
                            warehouseId = wh.warehouseId,
                            movementType = StockMovementType.PURCHASE_IN,
                            referenceType = "PUR",
                            referenceId = "PUR-ANOM-$variant",
                            idempotencyKey = "IDEM-PUR-ANOM-$variant",
                            movementTimestamp = todayTs,
                            lines = listOf(
                                StockMovementLineInput(
                                    productId = anomalousProd.productId,
                                    inputUnitId = anomalousProd.baseUnitId,
                                    inputQty = BigDecimal("5"),
                                    inputUnitCostInSourceCurrency = BigDecimal("80.00"),
                                    batchNumber = batchNo,
                                    expiryDateEpochDay = expiryDay
                                )
                            )
                        )
                    )
                }

                assertC2RejectionHasZeroSideEffects(
                    contextLabel = "anomalous/SALE_OUT/$variant",
                    db = db,
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = anomalousProd.productId
                ) {
                    container.inventoryRepository.postStockMovement(
                        actor = owner,
                        request = PostStockMovementRequest(
                            storeId = storeId,
                            warehouseId = wh.warehouseId,
                            movementType = StockMovementType.SALE_OUT,
                            referenceType = "INV",
                            referenceId = "SALE-ANOM-$variant",
                            idempotencyKey = "IDEM-SALE-ANOM-$variant",
                            movementTimestamp = todayTs,
                            lines = listOf(
                                StockMovementLineInput(
                                    productId = anomalousProd.productId,
                                    inputUnitId = anomalousProd.baseUnitId,
                                    inputQty = BigDecimal("1"),
                                    batchNumber = batchNo,
                                    expiryDateEpochDay = expiryDay
                                )
                            )
                        )
                    )
                }

                for ((adjType, reason) in listOf(
                    StockAdjustmentType.ADJUSTMENT_IN to InventoryOperationReason.STOCKTAKE_SURPLUS,
                    StockAdjustmentType.ADJUSTMENT_OUT to InventoryOperationReason.STOCKTAKE_SHORTAGE,
                    StockAdjustmentType.DAMAGE_OUT to InventoryOperationReason.DAMAGED_GOODS,
                    StockAdjustmentType.EXPIRY_OUT to InventoryOperationReason.EXPIRED_GOODS
                )) {
                    assertC2RejectionHasZeroSideEffects(
                        contextLabel = "anomalous/${adjType.name}/$variant",
                        db = db,
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        productId = anomalousProd.productId
                    ) {
                        container.stockOperationsRepository.postStockAdjustment(
                            actor = owner,
                            request = PostStockAdjustmentRequest(
                                storeId = storeId,
                                warehouseId = wh.warehouseId,
                                adjustmentType = adjType,
                                reason = reason,
                                referenceId = "ADJ-ANOM-${adjType.name}-$variant",
                                idempotencyKey = "IDEM-ADJ-ANOM-${adjType.name}-$variant",
                                movementTimestamp = todayTs,
                                lines = listOf(
                                    StockAdjustmentLineInput(
                                        productId = anomalousProd.productId,
                                        inputUnitId = anomalousProd.baseUnitId,
                                        inputQty = BigDecimal("1"),
                                        batchNumber = batchNo,
                                        expiryDateEpochDay = expiryDay
                                    )
                                )
                            )
                        )
                    }
                }
            }

            // 2.3 نجاح PURCHASE_IN و SALE_OUT العاديين على الصنف غير المتتبع رغم وجود الدفعات الشاذة،
            // مع تحديث الرصيد وWAC بدقة، دون FEFO، ودون أي تعديل على أي صف أو حقل في product_batches!
            val anomNormalPurchase = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PUR",
                    referenceId = "PUR-ANOM-OK-2",
                    idempotencyKey = "IDEM-PUR-ANOM-OK-2",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(
                            productId = anomalousProd.productId,
                            inputUnitId = anomalousProd.baseUnitId,
                            inputQty = BigDecimal("5"),
                            inputUnitCostInSourceCurrency = BigDecimal("80.00"),
                            batchNumber = null,
                            expiryDateEpochDay = null
                        )
                    )
                )
            )
            assertTrue("Normal PURCHASE_IN with historical anomalous batches must succeed: $anomNormalPurchase", anomNormalPurchase is AppResult.Success)

            // بيع كمية 8 أكبر من مجموع الدفعتين الشاذتين (3.5 + 2.0 = 5.5) لإثبات عدم القراءة أو الخصم من product_batches أو تشغيل FEFO
            val anomNormalSale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "SALE-ANOM-OK-1",
                    idempotencyKey = "IDEM-SALE-ANOM-OK-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(
                            productId = anomalousProd.productId,
                            inputUnitId = anomalousProd.baseUnitId,
                            inputQty = BigDecimal("8"),
                            batchNumber = null,
                            expiryDateEpochDay = null
                        )
                    )
                )
            )
            assertTrue("Normal SALE_OUT with historical anomalous batches must succeed: $anomNormalSale", anomNormalSale is AppResult.Success)
            val anomSaleData = (anomNormalSale as AppResult.Success).data
            assertEquals("No FEFO splitting for anomalous non-tracked SALE_OUT", 1, anomSaleData.lines.size)
            assertNull(anomSaleData.lines[0].batchNumber)
            assertNull(anomSaleData.lines[0].expiryDateEpochDay)
            assertEquals("480.00", anomSaleData.movement.totalCostValue?.toPlainString())

            // (10*50 + 5*80) = 900 / 15 = 60.000000؛ بعد بيع 8 => 7.0000 بقيمة 420.00 و WAC 60.000000
            val anomBal = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, anomalousProd.productId)!!
            assertEquals("7.0000", anomBal.qtyOnHand.toPlainString())
            assertEquals("420.00", anomBal.totalCostValue.toPlainString())
            assertEquals("60.000000", anomBal.avgUnitCost.toPlainString())
            val anomRecon = container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, anomalousProd.productId)
            assertTrue("Ledger reconciliation for anomalous non-tracked must be consistent: $anomRecon", anomRecon is AppResult.Success && anomRecon.data.isConsistent)
            val anomFefoPlan = container.inventoryRepository.planFefoAllocation(owner, storeId, wh.warehouseId, anomalousProd.productId, BigDecimal("1"), today)
            assertTrue("FEFO must stay blocked for non-tracked even with historical batches", anomFefoPlan is AppResult.Error && anomFefoPlan.code == AppErrorCode.VALIDATION_ERROR)

            // إثبات صارم: جميع صفوف وحقول product_batches التاريخية الشاذة بقيت مطابقة 100% بعد كل العمليات
            val anomalousSnapshotAfter = db.stockLedgerDao().getAllBatchesForStore(storeId)
            assertProductBatchesStrictlyEqual("afterAllAnomalousOperations", anomalousSnapshotBefore, anomalousSnapshotAfter)

            // 2.4 إثبات بقاء التشخيص UNEXPECTED_BATCH_DATA وتحذير واجهة المخزون نشطين دون تعديل التشخيص أو UI
            val diagRes = container.inventoryRepository.checkProductBatchConsistency(
                actor = owner,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = anomalousProd.productId,
                todayEpochDay = today
            )
            assertTrue("Consistency diagnostic must succeed: $diagRes", diagRes is AppResult.Success)
            val diagReport = (diagRes as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.UNEXPECTED_BATCH_DATA, diagReport.status)
            assertEquals(2, diagReport.batchCount)
            assertTrue("Diagnostic report must include non-empty discrepancyNotes", diagReport.discrepancyNotes.isNotEmpty())

            @OptIn(ExperimentalCoroutinesApi::class)
            Dispatchers.setMain(Dispatchers.Unconfined)
            val collectJob = try {
                val invVm = ViewModelProvider(
                    vmStore,
                    object : ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : ViewModel> create(modelClass: Class<T>): T =
                            InventoryViewModel(
                                storeRepository = container.storeRepository,
                                userRepository = container.userRepository,
                                settingsRepository = container.settingsRepository,
                                inventoryRepository = container.inventoryRepository,
                                isRecoveryUnverifiedFlow = MutableStateFlow(false),
                                currentEpochDayProvider = { today }
                            ) as T
                    }
                )[InventoryViewModel::class.java]

                val job = launch { invVm.uiState.collect {} }
                try {
                    withTimeout(3_000L) {
                        invVm.uiState.first { state ->
                            state.rows.any { it.product.productId == anomalousProd.productId } && state.canAuditBatches
                        }
                    }
                    invVm.onSelectProduct(anomalousProd.productId)
                    val detailState = withTimeout(3_000L) {
                        invVm.uiState.first { state ->
                            val detail = state.selectedProductDetail
                            detail != null &&
                                detail.product.productId == anomalousProd.productId &&
                                !detail.isLoading
                        }
                    }
                    val selectedReport = detailState.selectedProductDetail!!.consistencyReport
                    assertNotNull("InventoryViewModel must expose consistencyReport for anomalous non-tracked product", selectedReport)
                    assertEquals(
                        "InventoryViewModel must keep UNEXPECTED_BATCH_DATA warning active",
                        BatchConsistencyStatus.UNEXPECTED_BATCH_DATA,
                        selectedReport!!.status
                    )
                } finally {
                    job.cancel()
                }
            } finally {
                vmStore.clear()
                @OptIn(ExperimentalCoroutinesApi::class)
                Dispatchers.resetMain()
            }
            collectJob
        } finally {
            vmStore.clear()
            if (db.isOpen) db.close()
        }
    }

    private fun assertRejectedSpecificallyByB2(
        contextLabel: String,
        result: AppResult<*>,
        expectedBatchNumber: String,
        expectedProductName: String
    ) {
        assertTrue("$contextLabel must fail with B2 VALIDATION_ERROR, got: $result", result is AppResult.Error)
        val err = result as AppResult.Error
        assertEquals("$contextLabel must return VALIDATION_ERROR", AppErrorCode.VALIDATION_ERROR, err.code)
        assertTrue(
            "$contextLabel must carry B2 expired-batch message, got: ${err.message}",
            err.message.contains("لأنها منتهية الصلاحية")
        )
        assertTrue(
            "$contextLabel must reference exact batchNumber ($expectedBatchNumber), got: ${err.message}",
            err.message.contains(expectedBatchNumber)
        )
        assertTrue(
            "$contextLabel must reference exact productName ($expectedProductName), got: ${err.message}",
            err.message.contains(expectedProductName)
        )
    }

    private suspend fun assertB2RejectionHasZeroSideEffects(
        contextLabel: String,
        db: SmartGroceryDatabase,
        storeId: String,
        warehouseId: String,
        productId: String,
        expectedBatchNumber: String,
        expectedProductName: String,
        block: suspend () -> AppResult<*>
    ) {
        val movementsBefore = db.stockLedgerDao().countMovementsForStore(storeId)
        val linesBefore = db.stockLedgerDao().countLedgerLinesForProduct(storeId, warehouseId, productId)
        val balanceBefore = db.stockLedgerDao().getBalance(storeId, warehouseId, productId)
        val batchesBefore = db.stockLedgerDao().getAllBatchesForStore(storeId)

        val res = block()
        assertRejectedSpecificallyByB2(contextLabel, res, expectedBatchNumber, expectedProductName)

        assertEquals("$contextLabel must not insert stock_movements", movementsBefore, db.stockLedgerDao().countMovementsForStore(storeId))
        assertEquals("$contextLabel must not insert stock_movement_lines", linesBefore, db.stockLedgerDao().countLedgerLinesForProduct(storeId, warehouseId, productId))
        val balanceAfter = db.stockLedgerDao().getBalance(storeId, warehouseId, productId)
        if (balanceBefore == null) {
            assertNull("$contextLabel must not create stock_balances row", balanceAfter)
        } else {
            assertNotNull("$contextLabel must keep stock_balances row", balanceAfter)
            assertEquals("$contextLabel.qtyOnHand", balanceBefore.qtyOnHand.toPlainString(), balanceAfter!!.qtyOnHand.toPlainString())
            assertEquals("$contextLabel.totalCostValue", balanceBefore.totalCostValue.toPlainString(), balanceAfter.totalCostValue.toPlainString())
            assertEquals("$contextLabel.avgUnitCost", balanceBefore.avgUnitCost.toPlainString(), balanceAfter.avgUnitCost.toPlainString())
            assertEquals("$contextLabel.lastLedgerSeq", balanceBefore.lastLedgerSeq, balanceAfter.lastLedgerSeq)
        }
        val batchesAfter = db.stockLedgerDao().getAllBatchesForStore(storeId)
        assertProductBatchesStrictlyEqual(contextLabel, batchesBefore, batchesAfter)
    }

    @Test
    fun b2EvidenceCase1_legacyOpeningBalance_rejectsExpiredWithZeroSideEffects_andAcceptsIdenticalTodayControl() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20620L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container, storeName = "بقالة دليل B2-1", ownerUsername = "owner_b2_1")
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val tracked = createProduct(container, owner, storeId, "SKU-B2-C1", "حليب كامل الدسم", trackExpiry = true)

            val movementsBefore = db.stockLedgerDao().countMovementsForStore(storeId)
            assertEquals(0, db.stockLedgerDao().countLedgerLinesForProduct(storeId, wh.warehouseId, tracked.productId))
            assertNull(db.stockLedgerDao().getBalance(storeId, wh.warehouseId, tracked.productId))
            assertTrue(db.stockLedgerDao().getAllBatchesForStore(storeId).isEmpty())

            val expiredLine = StockMovementLineInput(
                productId = tracked.productId,
                inputUnitId = tracked.baseUnitId,
                inputQty = BigDecimal("10"),
                inputUnitCostInSourceCurrency = BigDecimal("25.00"),
                batchNumber = "LOT-B2-LEG-OB",
                expiryDateEpochDay = today - 1
            )
            val expiredReq = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                movementType = StockMovementType.OPENING_BALANCE,
                referenceType = "OPENING_BALANCE",
                referenceId = "B2-LEG-OB-1",
                idempotencyKey = "IDEM-B2-LEG-OB-1",
                movementTimestamp = todayTs,
                lines = listOf(expiredLine)
            )

            // 1. الطلب المنتهي يُرفض تحديداً بسبب B2 دون أي آثار جانبية (ولا يستهلك مفتاح عدم التكرار)
            assertB2RejectionHasZeroSideEffects(
                contextLabel = "B2-Case1/Legacy-OPENING_BALANCE",
                db = db,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = tracked.productId,
                expectedBatchNumber = "LOT-B2-LEG-OB",
                expectedProductName = tracked.name
            ) {
                container.inventoryRepository.postStockMovement(actor = owner, request = expiredReq)
            }

            // 2. الطلب الصالح المقارن: مطابق حرفياً في كل حقل باستثناء expiryDateEpochDay (today بدلاً من today - 1)
            val validControlReq = expiredReq.copy(
                lines = listOf(expiredLine.copy(expiryDateEpochDay = today))
            )
            val controlRes = container.inventoryRepository.postStockMovement(actor = owner, request = validControlReq)
            assertTrue("Identical control request with today expiry must succeed: $controlRes", controlRes is AppResult.Success)
            val controlData = (controlRes as AppResult.Success).data
            assertEquals(StockMovementType.OPENING_BALANCE, controlData.movement.movementType)
            assertEquals(movementsBefore + 1, db.stockLedgerDao().countMovementsForStore(storeId))
            assertEquals(1, db.stockLedgerDao().countLedgerLinesForProduct(storeId, wh.warehouseId, tracked.productId))

            val balAfter = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, tracked.productId)!!
            assertEquals("10.0000", balAfter.qtyOnHand.toPlainString())
            assertEquals("250.00", balAfter.totalCostValue.toPlainString())
            assertEquals("25.000000", balAfter.avgUnitCost.toPlainString())
            assertEquals(1L, balAfter.lastLedgerSeq)

            val batchesAfter = db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, tracked.productId)
            assertEquals(1, batchesAfter.size)
            assertEquals("LOT-B2-LEG-OB", batchesAfter[0].batchNumber)
            assertEquals(today, batchesAfter[0].expiryDateEpochDay)
            assertEquals("10.0000", batchesAfter[0].qtyRemaining.toPlainString())

            val recon = container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, tracked.productId)
            assertTrue("Ledger reconciliation must be consistent: $recon", recon is AppResult.Success && recon.data.isConsistent)
        } finally {
            if (db.isOpen) db.close()
        }
    }

    @Test
    fun b2EvidenceCase2_newOpeningBalance_rejectsExpiredWithZeroSideEffects_andAcceptsIdenticalTodayControl() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20621L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container, storeName = "بقالة دليل B2-2", ownerUsername = "owner_b2_2")
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val tracked = createProduct(container, owner, storeId, "SKU-B2-C2", "زبادي طبيعي", trackExpiry = true)

            val movementsBefore = db.stockLedgerDao().countMovementsForStore(storeId)
            assertEquals(0, db.stockLedgerDao().countLedgerLinesForProduct(storeId, wh.warehouseId, tracked.productId))
            assertNull(db.stockLedgerDao().getBalance(storeId, wh.warehouseId, tracked.productId))
            assertTrue(db.stockLedgerDao().getAllBatchesForStore(storeId).isEmpty())

            val expiredLine = OpeningBalanceLineInput(
                productId = tracked.productId,
                inputUnitId = tracked.baseUnitId,
                inputQty = BigDecimal("12"),
                inputUnitCostInSourceCurrency = BigDecimal("30.00"),
                batchNumber = "LOT-B2-NEW-OB",
                expiryDateEpochDay = today - 1
            )
            val expiredReq = PostOpeningBalanceRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                referenceId = "B2-NEW-OB-1",
                idempotencyKey = "IDEM-B2-NEW-OB-1",
                reason = InventoryOperationReason.OPENING_INVENTORY,
                userNotes = "اختبار B2 للمستودع الجديد",
                movementTimestamp = todayTs,
                lines = listOf(expiredLine)
            )

            // 1. الطلب المنتهي يُرفض تحديداً بسبب B2 دون أي آثار جانبية
            assertB2RejectionHasZeroSideEffects(
                contextLabel = "B2-Case2/New-OPENING_BALANCE",
                db = db,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = tracked.productId,
                expectedBatchNumber = "LOT-B2-NEW-OB",
                expectedProductName = tracked.name
            ) {
                container.stockOperationsRepository.postOpeningBalance(actor = owner, request = expiredReq)
            }

            // 2. الطلب الصالح المقارن: مطابق حرفياً في كل حقل باستثناء expiryDateEpochDay (today بدلاً من today - 1)
            val validControlReq = expiredReq.copy(
                lines = listOf(expiredLine.copy(expiryDateEpochDay = today))
            )
            val controlRes = container.stockOperationsRepository.postOpeningBalance(actor = owner, request = validControlReq)
            assertTrue("Identical control request with today expiry must succeed: $controlRes", controlRes is AppResult.Success)
            val controlData = (controlRes as AppResult.Success).data
            assertEquals(StockMovementType.OPENING_BALANCE, controlData.movement.movementType)
            assertEquals(movementsBefore + 1, db.stockLedgerDao().countMovementsForStore(storeId))
            assertEquals(1, db.stockLedgerDao().countLedgerLinesForProduct(storeId, wh.warehouseId, tracked.productId))

            val balAfter = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, tracked.productId)!!
            assertEquals("12.0000", balAfter.qtyOnHand.toPlainString())
            assertEquals("360.00", balAfter.totalCostValue.toPlainString())
            assertEquals("30.000000", balAfter.avgUnitCost.toPlainString())
            assertEquals(1L, balAfter.lastLedgerSeq)

            val batchesAfter = db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, tracked.productId)
            assertEquals(1, batchesAfter.size)
            assertEquals("LOT-B2-NEW-OB", batchesAfter[0].batchNumber)
            assertEquals(today, batchesAfter[0].expiryDateEpochDay)
            assertEquals("12.0000", batchesAfter[0].qtyRemaining.toPlainString())

            val recon = container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, tracked.productId)
            assertTrue("Ledger reconciliation must be consistent: $recon", recon is AppResult.Success && recon.data.isConsistent)
        } finally {
            if (db.isOpen) db.close()
        }
    }

    @Test
    fun b2EvidenceCase3_legacyAdjustmentIn_rejectsExpiredWithZeroSideEffects_andAcceptsIdenticalTodayControl() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20622L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container, storeName = "بقالة دليل B2-3", ownerUsername = "owner_b2_3")
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val tracked = createProduct(container, owner, storeId, "SKU-B2-C3", "قشطة طازجة", trackExpiry = true)

            // تهيئة رصيد أساسي مسبق (10 @ 40.00 => qty=10.0000, value=400.00, WAC=40.000000, ledgerSeq=1)
            seedPurchaseIn(
                container = container,
                actor = owner,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                product = tracked,
                qty = "10",
                unitCost = "40.00",
                idempotencyKey = "PUR-B2-C3-SEED",
                movementTimestamp = todayTs,
                batchNumber = "LOT-SEED-C3",
                expiryEpochDay = today + 30
            )
            val movementsBefore = db.stockLedgerDao().countMovementsForStore(storeId)
            val balBefore = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, tracked.productId)!!
            assertEquals("10.0000", balBefore.qtyOnHand.toPlainString())
            assertEquals("400.00", balBefore.totalCostValue.toPlainString())
            assertEquals("40.000000", balBefore.avgUnitCost.toPlainString())
            assertEquals(1L, balBefore.lastLedgerSeq)

            val expiredLine = StockMovementLineInput(
                productId = tracked.productId,
                inputUnitId = tracked.baseUnitId,
                inputQty = BigDecimal("5"),
                inputUnitCostInSourceCurrency = BigDecimal("70.00"),
                batchNumber = "LOT-B2-LEG-ADJ",
                expiryDateEpochDay = today - 1
            )
            val expiredReq = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                movementType = StockMovementType.ADJUSTMENT_IN,
                referenceType = "STOCK_ADJUSTMENT",
                referenceId = "B2-LEG-ADJ-1",
                idempotencyKey = "IDEM-B2-LEG-ADJ-1",
                movementTimestamp = todayTs,
                lines = listOf(expiredLine)
            )

            // 1. الطلب المنتهي يُرفض تحديداً بسبب B2 دون أي آثار جانبية
            assertB2RejectionHasZeroSideEffects(
                contextLabel = "B2-Case3/Legacy-ADJUSTMENT_IN",
                db = db,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = tracked.productId,
                expectedBatchNumber = "LOT-B2-LEG-ADJ",
                expectedProductName = tracked.name
            ) {
                container.inventoryRepository.postStockMovement(actor = owner, request = expiredReq)
            }

            // 2. الطلب الصالح المقارن: مطابق حرفياً في كل حقل باستثناء expiryDateEpochDay (today بدلاً من today - 1)
            val validControlReq = expiredReq.copy(
                lines = listOf(expiredLine.copy(expiryDateEpochDay = today))
            )
            val controlRes = container.inventoryRepository.postStockMovement(actor = owner, request = validControlReq)
            assertTrue("Identical control request with today expiry must succeed: $controlRes", controlRes is AppResult.Success)
            val controlData = (controlRes as AppResult.Success).data
            assertEquals(StockMovementType.ADJUSTMENT_IN, controlData.movement.movementType)
            assertEquals(movementsBefore + 1, db.stockLedgerDao().countMovementsForStore(storeId))
            assertEquals(2, db.stockLedgerDao().countLedgerLinesForProduct(storeId, wh.warehouseId, tracked.productId))

            // (10*40 + 5*70) = 750.00 / 15 = 50.000000
            val balAfter = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, tracked.productId)!!
            assertEquals("15.0000", balAfter.qtyOnHand.toPlainString())
            assertEquals("750.00", balAfter.totalCostValue.toPlainString())
            assertEquals("50.000000", balAfter.avgUnitCost.toPlainString())
            assertEquals(2L, balAfter.lastLedgerSeq)

            val batchesAfter = db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, tracked.productId)
            assertEquals(2, batchesAfter.size)
            assertEquals("LOT-B2-LEG-ADJ", batchesAfter[0].batchNumber)
            assertEquals(today, batchesAfter[0].expiryDateEpochDay)
            assertEquals("5.0000", batchesAfter[0].qtyRemaining.toPlainString())
            assertEquals("LOT-SEED-C3", batchesAfter[1].batchNumber)
            assertEquals("10.0000", batchesAfter[1].qtyRemaining.toPlainString())

            val recon = container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, tracked.productId)
            assertTrue("Ledger reconciliation must be consistent: $recon", recon is AppResult.Success && recon.data.isConsistent)
        } finally {
            if (db.isOpen) db.close()
        }
    }

    @Test
    fun b2EvidenceCase4_newAdjustmentIn_rejectsExpiredWithZeroSideEffects_andAcceptsIdenticalTodayControl() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20623L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container, storeName = "بقالة دليل B2-4", ownerUsername = "owner_b2_4")
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val autoWacTracked = createProduct(container, owner, storeId, "SKU-B2-C4A", "جبنة بيضاء", trackExpiry = true)
            val zeroQtyTracked = createProduct(container, owner, storeId, "SKU-B2-C4B", "زبدة طبيعية", trackExpiry = true)

            // === 4A: مسار AUTO_WAC (qty > 0 && WAC > 0) ===
            seedPurchaseIn(
                container = container,
                actor = owner,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                product = autoWacTracked,
                qty = "10",
                unitCost = "45.00",
                idempotencyKey = "PUR-B2-C4A-SEED",
                movementTimestamp = todayTs,
                batchNumber = "LOT-SEED-C4A",
                expiryEpochDay = today + 30
            )
            val movementsBeforeA = db.stockLedgerDao().countMovementsForStore(storeId)
            val balBeforeA = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, autoWacTracked.productId)!!
            assertEquals("10.0000", balBeforeA.qtyOnHand.toPlainString())
            assertEquals("450.00", balBeforeA.totalCostValue.toPlainString())
            assertEquals("45.000000", balBeforeA.avgUnitCost.toPlainString())
            assertEquals(1L, balBeforeA.lastLedgerSeq)

            val expiredLineA = StockAdjustmentLineInput(
                productId = autoWacTracked.productId,
                inputUnitId = autoWacTracked.baseUnitId,
                inputQty = BigDecimal("4"),
                batchNumber = "LOT-B2-NEW-ADJ-AUTO",
                expiryDateEpochDay = today - 1
            )
            val expiredReqA = PostStockAdjustmentRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                reason = InventoryOperationReason.STOCKTAKE_SURPLUS,
                referenceId = "B2-NEW-ADJ-AUTO-1",
                idempotencyKey = "IDEM-B2-NEW-ADJ-AUTO-1",
                userNotes = "اختبار B2 مسار AUTO_WAC",
                movementTimestamp = todayTs,
                lines = listOf(expiredLineA)
            )

            assertB2RejectionHasZeroSideEffects(
                contextLabel = "B2-Case4A/New-ADJUSTMENT_IN-AutoWac",
                db = db,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = autoWacTracked.productId,
                expectedBatchNumber = "LOT-B2-NEW-ADJ-AUTO",
                expectedProductName = autoWacTracked.name
            ) {
                container.stockOperationsRepository.postStockAdjustment(actor = owner, request = expiredReqA)
            }

            // الطلب الصالح المقارن (الاختلاف الوحيد هو expiryDateEpochDay = today)
            val validControlReqA = expiredReqA.copy(
                lines = listOf(expiredLineA.copy(expiryDateEpochDay = today))
            )
            val controlResA = container.stockOperationsRepository.postStockAdjustment(actor = owner, request = validControlReqA)
            assertTrue("Identical AUTO_WAC control request with today expiry must succeed: $controlResA", controlResA is AppResult.Success)
            assertEquals(movementsBeforeA + 1, db.stockLedgerDao().countMovementsForStore(storeId))
            assertEquals(2, db.stockLedgerDao().countLedgerLinesForProduct(storeId, wh.warehouseId, autoWacTracked.productId))

            val balAfterA = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, autoWacTracked.productId)!!
            assertEquals("14.0000", balAfterA.qtyOnHand.toPlainString())
            assertEquals("630.00", balAfterA.totalCostValue.toPlainString())
            assertEquals("45.000000", balAfterA.avgUnitCost.toPlainString())
            assertEquals(2L, balAfterA.lastLedgerSeq)

            val batchesAfterA = db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, autoWacTracked.productId)
            assertEquals(2, batchesAfterA.size)
            assertEquals("LOT-B2-NEW-ADJ-AUTO", batchesAfterA[0].batchNumber)
            assertEquals(today, batchesAfterA[0].expiryDateEpochDay)
            assertEquals("4.0000", batchesAfterA[0].qtyRemaining.toPlainString())

            val reconA = container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, autoWacTracked.productId)
            assertTrue("Ledger reconciliation (4A) must be consistent: $reconA", reconA is AppResult.Success && reconA.data.isConsistent)

            // === 4B: مسار التكلفة الصريحة المؤكدة (qty == 0) ===
            val movementsBeforeB = db.stockLedgerDao().countMovementsForStore(storeId)
            val expiredLineB = StockAdjustmentLineInput(
                productId = zeroQtyTracked.productId,
                inputUnitId = zeroQtyTracked.baseUnitId,
                inputQty = BigDecimal("3"),
                explicitUnitCostInSourceCurrency = BigDecimal("60.00"),
                explicitCostConfirmed = true,
                batchNumber = "LOT-B2-NEW-ADJ-EXP",
                expiryDateEpochDay = today - 1
            )
            val expiredReqB = PostStockAdjustmentRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                adjustmentType = StockAdjustmentType.ADJUSTMENT_IN,
                reason = InventoryOperationReason.FOUND_UNRECORDED_STOCK,
                referenceId = "B2-NEW-ADJ-EXP-1",
                idempotencyKey = "IDEM-B2-NEW-ADJ-EXP-1",
                userNotes = "اختبار B2 مسار التكلفة الصريحة",
                movementTimestamp = todayTs,
                lines = listOf(expiredLineB)
            )

            assertB2RejectionHasZeroSideEffects(
                contextLabel = "B2-Case4B/New-ADJUSTMENT_IN-ExplicitCost",
                db = db,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = zeroQtyTracked.productId,
                expectedBatchNumber = "LOT-B2-NEW-ADJ-EXP",
                expectedProductName = zeroQtyTracked.name
            ) {
                container.stockOperationsRepository.postStockAdjustment(actor = owner, request = expiredReqB)
            }

            val validControlReqB = expiredReqB.copy(
                lines = listOf(expiredLineB.copy(expiryDateEpochDay = today))
            )
            val controlResB = container.stockOperationsRepository.postStockAdjustment(actor = owner, request = validControlReqB)
            assertTrue("Identical EXPLICIT_COST control request with today expiry must succeed: $controlResB", controlResB is AppResult.Success)
            assertEquals(movementsBeforeB + 1, db.stockLedgerDao().countMovementsForStore(storeId))
            assertEquals(1, db.stockLedgerDao().countLedgerLinesForProduct(storeId, wh.warehouseId, zeroQtyTracked.productId))

            val balAfterB = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, zeroQtyTracked.productId)!!
            assertEquals("3.0000", balAfterB.qtyOnHand.toPlainString())
            assertEquals("180.00", balAfterB.totalCostValue.toPlainString())
            assertEquals("60.000000", balAfterB.avgUnitCost.toPlainString())
            assertEquals(1L, balAfterB.lastLedgerSeq)

            val batchesAfterB = db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, zeroQtyTracked.productId)
            assertEquals(1, batchesAfterB.size)
            assertEquals("LOT-B2-NEW-ADJ-EXP", batchesAfterB[0].batchNumber)
            assertEquals(today, batchesAfterB[0].expiryDateEpochDay)
            assertEquals("3.0000", batchesAfterB[0].qtyRemaining.toPlainString())

            val reconB = container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, zeroQtyTracked.productId)
            assertTrue("Ledger reconciliation (4B) must be consistent: $reconB", reconB is AppResult.Success && reconB.data.isConsistent)
        } finally {
            if (db.isOpen) db.close()
        }
    }
}
