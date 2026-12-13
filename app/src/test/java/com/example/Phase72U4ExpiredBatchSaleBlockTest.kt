package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.repository.InventoryRepositoryImpl
import com.example.di.AppContainer
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.BatchConsistencyStatus
import com.example.domain.model.Currency
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.Product
import com.example.domain.model.StockMovementLineInput
import com.example.domain.model.StockMovementType
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.CreateProductRequest
import com.example.domain.usecase.CreateUserRequest
import com.example.domain.usecase.StoreInitializationRequest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase72U4ExpiredBatchSaleBlockTest {

    private fun createInMemoryV3Database(context: Context): SmartGroceryDatabase =
        Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()

    private fun createDiskV3Database(context: Context, dbName: String): SmartGroceryDatabase =
        Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()

    /**
     * تحويل يوم Epoch Day إلى طابع زمني منتصف النهار (12:00:00) في المنطقة الزمنية المحددة
     * لضمان مطابقة epochDayFromMillis(ts, tz) == epochDay في كافة المناطق الزمنية.
     */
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
        storeName: String = "بقالة السند U4",
        ownerUsername: String = "owner_u4",
        ownerPin: String = "1234"
    ): Pair<String, UserAccount> {
        val initRes = container.initializeStoreUseCase(
            StoreInitializationRequest(
                storeName = storeName,
                commercialRegistration = "CR-U4-$ownerUsername",
                taxNumber = "TX-U4-$ownerUsername",
                phone = "777200300",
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

    private suspend fun createProduct(
        container: AppContainer,
        owner: UserAccount,
        storeId: String,
        sku: String,
        name: String,
        trackExpiry: Boolean = true,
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
                defaultSalePrice = BigDecimal("200.00"),
                trackExpiry = trackExpiry,
                allowFractionalQty = allowFractionalQty
            )
        )
        assertTrue("Product creation failed: $res", res is AppResult.Success)
        return (res as AppResult.Success).data
    }

    private suspend fun postInboundBatch(
        container: AppContainer,
        owner: UserAccount,
        storeId: String,
        warehouseId: String,
        product: Product,
        qty: String,
        unitCost: String,
        batchNumber: String?,
        expiryEpochDay: Long?,
        idempotencyKey: String,
        movementTimestamp: Long
    ) {
        val res = container.inventoryRepository.postStockMovement(
            actor = owner,
            request = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = warehouseId,
                movementType = StockMovementType.PURCHASE_IN,
                referenceType = "PUR",
                referenceId = "REF-$idempotencyKey",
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
        assertTrue("Inbound failed: $res", res is AppResult.Success)
    }

    @Test
    fun saleOut_blocksExpiredByOneDayAndLongExpired_preservesBalancesAndBatchQuantities() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20500L // 2026-02-16
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val milk = createProduct(container, owner, storeId, "SKU-EXP-1", "حليب طازج", trackExpiry = true)

            postInboundBatch(container, owner, storeId, wh.warehouseId, milk, "10", "100.00", "LOT-YEST", today - 1, "IN-YEST", todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, milk, "5", "120.00", "LOT-OLD", today - 365, "IN-OLD", todayTs)

            val movementsBefore = db.stockLedgerDao().countMovementsForStore(storeId)
            val auditBefore = db.auditLogDao().getAllLogsForStore(storeId).size

            // 1. رفض دفعة منتهية بيوم واحد (today - 1) بـ VALIDATION_ERROR وليس PERMISSION_DENIED
            val resOneDay = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-EXP-1",
                    idempotencyKey = "SALE-EXP-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(
                            productId = milk.productId,
                            inputUnitId = milk.baseUnitId,
                            inputQty = BigDecimal("2"),
                            batchNumber = "LOT-YEST",
                            expiryDateEpochDay = today - 1
                        )
                    )
                )
            )
            assertTrue("Expected Error for 1-day expired batch", resOneDay is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (resOneDay as AppResult.Error).code)

            // 2. رفض دفعة منتهية منذ سنة (today - 365) بـ VALIDATION_ERROR
            val resLong = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-EXP-OLD",
                    idempotencyKey = "SALE-EXP-OLD",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(
                            productId = milk.productId,
                            inputUnitId = milk.baseUnitId,
                            inputQty = BigDecimal("1"),
                            batchNumber = "LOT-OLD",
                            expiryDateEpochDay = today - 365
                        )
                    )
                )
            )
            assertTrue("Expected Error for long-expired batch", resLong is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (resLong as AppResult.Error).code)

            // التحقق من بقاء الكمية والرصيد وعدد الحركات وسجل التدقيق دون أي تغيير
            assertEquals(movementsBefore, db.stockLedgerDao().countMovementsForStore(storeId))
            assertEquals(auditBefore, db.auditLogDao().getAllLogsForStore(storeId).size)
            val bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, milk.productId) as AppResult.Success).data!!
            assertEquals("15.0000", bal.qtyOnHand.toPlainString())
            assertEquals("1600.00", bal.totalCostValue.toPlainString())
            assertEquals(2L, bal.lastLedgerSeq)

            val batches = container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, milk.productId).first()
            assertEquals("10.0000", batches.first { it.batchNumber == "LOT-YEST" }.qtyRemaining.toPlainString())
            assertEquals("5.0000", batches.first { it.batchNumber == "LOT-OLD" }.qtyRemaining.toPlainString())
        } finally {
            db.close()
        }
    }

    @Test
    fun saleOut_allowsExpiringTodayAndTomorrow_updatesBatchesWacAndAudit() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20500L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val yogurt = createProduct(container, owner, storeId, "SKU-BOUND", "زبادي طازج", trackExpiry = true)

            postInboundBatch(container, owner, storeId, wh.warehouseId, yogurt, "6", "100.00", "LOT-TODAY", today, "IN-T0", todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, yogurt, "4", "100.00", "LOT-TOMORROW", today + 1, "IN-T1", todayTs)

            // قبول البيع يوم الانتهاء نفسه (expiry == today)
            val saleToday = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-T0",
                    idempotencyKey = "SALE-T0",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(yogurt.productId, yogurt.baseUnitId, BigDecimal("2"), batchNumber = "LOT-TODAY", expiryDateEpochDay = today)
                    )
                )
            )
            assertTrue("Sale on expiry day should succeed: $saleToday", saleToday is AppResult.Success)

            // قبول البيع لدفعة تنتهي غداً (expiry == today + 1)
            val saleTomorrow = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-T1",
                    idempotencyKey = "SALE-T1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(yogurt.productId, yogurt.baseUnitId, BigDecimal("3"), batchNumber = "LOT-TOMORROW", expiryDateEpochDay = today + 1)
                    )
                )
            )
            assertTrue("Sale on tomorrow-expiring batch should succeed: $saleTomorrow", saleTomorrow is AppResult.Success)

            val batches = container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, yogurt.productId).first()
            assertEquals("4.0000", batches.first { it.batchNumber == "LOT-TODAY" }.qtyRemaining.toPlainString())
            assertEquals("1.0000", batches.first { it.batchNumber == "LOT-TOMORROW" }.qtyRemaining.toPlainString())

            val bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, yogurt.productId) as AppResult.Success).data!!
            assertEquals("5.0000", bal.qtyOnHand.toPlainString())
            assertEquals("500.00", bal.totalCostValue.toPlainString())
            assertEquals("100.000000", bal.avgUnitCost.toPlainString())

            val postedAudits = db.auditLogDao().getAllLogsForStore(storeId)
                .filter { it.action == AuditAction.STOCK_MOVEMENT_POSTED.name }
            assertEquals(4, postedAudits.size)
        } finally {
            db.close()
        }
    }

    @Test
    fun expiryOut_allowsExpiredOnlyOnTracked_blocksValidBatch_preservesLegacyNonTrackedWithoutBatch() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20500L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val tracked = createProduct(container, owner, storeId, "SKU-TRK-EXP", "جبنة", trackExpiry = true)
            val nonTracked = createProduct(container, owner, storeId, "SKU-NTRK-EXP", "ملح طعام", trackExpiry = false)

            postInboundBatch(container, owner, storeId, wh.warehouseId, tracked, "10", "50.00", "LOT-EXP", today - 2, "IN-EXP", todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, tracked, "10", "50.00", "LOT-TODAY", today, "IN-TODAY", todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, tracked, "10", "50.00", "LOT-FUTURE", today + 20, "IN-FUT", todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, nonTracked, "8", "30.00", null, null, "IN-NT", todayTs)

            // 1. EXPIRY_OUT مسموح للدفعة المنتهية
            val okExpired = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.EXPIRY_OUT,
                    referenceType = "EXP",
                    referenceId = "EXP-1",
                    idempotencyKey = "IDEM-EXP-OK",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(tracked.productId, tracked.baseUnitId, BigDecimal("6"), batchNumber = "LOT-EXP", expiryDateEpochDay = today - 2)
                    )
                )
            )
            assertTrue("EXPIRY_OUT on expired batch must succeed: $okExpired", okExpired is AppResult.Success)

            // 2. EXPIRY_OUT ينجح لدفعة يوم الانتهاء (سارية اليوم) ولدفعة مستقبلية وفق الصلاحيات ورصيد الدفعة
            val okToday = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.EXPIRY_OUT,
                    referenceType = "EXP",
                    referenceId = "EXP-TODAY-OK",
                    idempotencyKey = "IDEM-EXP-TODAY-OK",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(tracked.productId, tracked.baseUnitId, BigDecimal("2"), batchNumber = "LOT-TODAY", expiryDateEpochDay = today)
                    )
                )
            )
            assertTrue("EXPIRY_OUT on expiring-today batch must succeed: $okToday", okToday is AppResult.Success)

            val okFuture = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.EXPIRY_OUT,
                    referenceType = "EXP",
                    referenceId = "EXP-FUT-OK",
                    idempotencyKey = "IDEM-EXP-FUT-OK",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(tracked.productId, tracked.baseUnitId, BigDecimal("2"), batchNumber = "LOT-FUTURE", expiryDateEpochDay = today + 20)
                    )
                )
            )
            assertTrue("EXPIRY_OUT on future batch must succeed: $okFuture", okFuture is AppResult.Success)

            // 2ب. EXPIRY_OUT يظل خاضعاً لرصيد الدفعة (يرفض الصرف بأكثر من المتبقي في الدفعة)
            val errOverdraw = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.EXPIRY_OUT,
                    referenceType = "EXP",
                    referenceId = "EXP-OVERDRAW",
                    idempotencyKey = "IDEM-EXP-OVERDRAW",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(tracked.productId, tracked.baseUnitId, BigDecimal("9"), batchNumber = "LOT-TODAY", expiryDateEpochDay = today)
                    )
                )
            )
            assertTrue("EXPIRY_OUT exceeding batch remaining must fail: $errOverdraw", errOverdraw is AppResult.Error)
            assertEquals(AppErrorCode.INSUFFICIENT_STOCK, (errOverdraw as AppResult.Error).code)

            // 3. الحفاظ على التوافق لـ EXPIRY_OUT على صنف غير متتبع بدون بيانات دفعة
            val legacyNonTracked = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.EXPIRY_OUT,
                    referenceType = "EXP",
                    referenceId = "EXP-LEGACY-NT",
                    idempotencyKey = "IDEM-EXP-NT",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(nonTracked.productId, nonTracked.baseUnitId, BigDecimal("2"))
                    )
                )
            )
            assertTrue("Legacy non-tracked EXPIRY_OUT must remain allowed: $legacyNonTracked", legacyNonTracked is AppResult.Success)

            val batches = container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, tracked.productId).first()
            assertEquals("4.0000", batches.first { it.batchNumber == "LOT-EXP" }.qtyRemaining.toPlainString())
            assertEquals("8.0000", batches.first { it.batchNumber == "LOT-TODAY" }.qtyRemaining.toPlainString())
            assertEquals("8.0000", batches.first { it.batchNumber == "LOT-FUTURE" }.qtyRemaining.toPlainString())
        } finally {
            db.close()
        }
    }

    @Test
    fun damageOut_allowsBothExpiredAndValidBatches_andHidesCostForInventoryClerk() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20500L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val clerk = (container.manageUsersUseCase.createUser(
                storeId, owner, CreateUserRequest("أمين مخزن", "clerk_u4", UserRole.INVENTORY_CLERK, "5555")
            ) as AppResult.Success).data
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val juice = createProduct(container, owner, storeId, "SKU-DMG", "عصير برتقال", trackExpiry = true)

            postInboundBatch(container, owner, storeId, wh.warehouseId, juice, "10", "80.00", "LOT-DMG-EXP", today - 3, "IN-DE", todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, juice, "10", "80.00", "LOT-DMG-VAL", today + 30, "IN-DV", todayTs)

            val dmgExpired = container.inventoryRepository.postStockMovement(
                actor = clerk,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.DAMAGE_OUT,
                    referenceType = "DMG",
                    referenceId = "DMG-1",
                    idempotencyKey = "IDEM-DMG-EXP",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(juice.productId, juice.baseUnitId, BigDecimal("4"), batchNumber = "LOT-DMG-EXP", expiryDateEpochDay = today - 3)
                    )
                )
            )
            assertTrue("DAMAGE_OUT on expired batch must succeed: $dmgExpired", dmgExpired is AppResult.Success)
            val dmgExpData = (dmgExpired as AppResult.Success).data
            assertFalse("INVENTORY_CLERK must not receive cost fields", dmgExpData.costsIncluded)
            assertNull(dmgExpData.movement.totalCostValue)
            assertNull(dmgExpData.lines.first().unitCostBase)

            val dmgValid = container.inventoryRepository.postStockMovement(
                actor = clerk,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.DAMAGE_OUT,
                    referenceType = "DMG",
                    referenceId = "DMG-2",
                    idempotencyKey = "IDEM-DMG-VAL",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(juice.productId, juice.baseUnitId, BigDecimal("3"), batchNumber = "LOT-DMG-VAL", expiryDateEpochDay = today + 30)
                    )
                )
            )
            assertTrue("DAMAGE_OUT on valid batch must succeed: $dmgValid", dmgValid is AppResult.Success)

            val batches = container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, juice.productId).first()
            assertEquals("6.0000", batches.first { it.batchNumber == "LOT-DMG-EXP" }.qtyRemaining.toPlainString())
            assertEquals("7.0000", batches.first { it.batchNumber == "LOT-DMG-VAL" }.qtyRemaining.toPlainString())
        } finally {
            db.close()
        }
    }

    @Test
    fun adjustmentOut_transferOutWithExpiryPreservation_andReturnOut_keepExistingBehavior() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20500L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val wh1 = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val wh2 = (container.inventoryRepository.createWarehouse(owner, storeId, "W2", "فرع 2", false) as AppResult.Success).data
            val item = createProduct(container, owner, storeId, "SKU-OPS", "تونة معلبة", trackExpiry = true)

            postInboundBatch(container, owner, storeId, wh1.warehouseId, item, "20", "100.00", "LOT-OLD-OPS", today - 5, "IN-OPS-1", todayTs)
            postInboundBatch(container, owner, storeId, wh1.warehouseId, item, "10", "100.00", "LOT-VAL-OPS", today + 60, "IN-OPS-2", todayTs)

            // 1. ADJUSTMENT_OUT لا يحظر في U4
            val adjOut = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh1.warehouseId,
                    movementType = StockMovementType.ADJUSTMENT_OUT,
                    referenceType = "ADJ",
                    referenceId = "ADJ-1",
                    idempotencyKey = "IDEM-ADJ-OUT",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2"), batchNumber = "LOT-OLD-OPS", expiryDateEpochDay = today - 5)
                    )
                )
            )
            assertTrue("ADJUSTMENT_OUT must remain allowed: $adjOut", adjOut is AppResult.Success)

            // 2. TRANSFER_OUT يحافظ على بيانات الدفعة وتاريخ الصلاحية في السطر وعند التحويل
            val trOut = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh1.warehouseId,
                    movementType = StockMovementType.TRANSFER_OUT,
                    referenceType = "TRF",
                    referenceId = "TRF-1",
                    idempotencyKey = "IDEM-TRF-OUT",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("5"), batchNumber = "LOT-OLD-OPS", expiryDateEpochDay = today - 5)
                    )
                )
            )
            assertTrue("TRANSFER_OUT must remain allowed: $trOut", trOut is AppResult.Success)
            val trOutLine = (trOut as AppResult.Success).data.lines.first()
            assertEquals("LOT-OLD-OPS", trOutLine.batchNumber)
            assertEquals(today - 5, trOutLine.expiryDateEpochDay)

            val trIn = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh2.warehouseId,
                    movementType = StockMovementType.TRANSFER_IN,
                    referenceType = "TRF",
                    referenceId = "TRF-1",
                    idempotencyKey = "IDEM-TRF-IN",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("5"), BigDecimal("100.00"), batchNumber = "LOT-OLD-OPS", expiryDateEpochDay = today - 5)
                    )
                )
            )
            assertTrue("TRANSFER_IN must succeed preserving expiry: $trIn", trIn is AppResult.Success)
            val wh2Batches = container.inventoryRepository.observeBatchesForProduct(storeId, wh2.warehouseId, item.productId).first()
            assertEquals(1, wh2Batches.size)
            assertEquals("LOT-OLD-OPS", wh2Batches.first().batchNumber)
            assertEquals(today - 5, wh2Batches.first().expiryDateEpochDay)
            assertEquals("5.0000", wh2Batches.first().qtyRemaining.toPlainString())

            // 3. RETURN_OUT (مرتجع للمورد) يبقى مسموحاً دون حظر تاريخي في U4
            val retOut = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh1.warehouseId,
                    movementType = StockMovementType.RETURN_OUT,
                    referenceType = "PRET",
                    referenceId = "PRET-1",
                    idempotencyKey = "IDEM-RET-OUT",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("3"), batchNumber = "LOT-OLD-OPS", expiryDateEpochDay = today - 5)
                    )
                )
            )
            assertTrue("RETURN_OUT must remain allowed: $retOut", retOut is AppResult.Success)

            val wh1OldBatch = container.inventoryRepository.observeBatchesForProduct(storeId, wh1.warehouseId, item.productId)
                .first()
                .first { it.batchNumber == "LOT-OLD-OPS" }
            assertEquals("10.0000", wh1OldBatch.qtyRemaining.toPlainString()) // 20 - 2 - 5 - 3 = 10
        } finally {
            db.close()
        }
    }

    @Test
    fun rbac_blocksCashierFromWriteOffTypes_blocksExpiredSaleAsValidationError_rejectsInactiveAndCrossStore() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20500L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeA, ownerA) = setupStore(container, storeName = "متجر أ", ownerUsername = "owner_a_u4", ownerPin = "1111")
            val (storeB, ownerB) = setupStore(container, storeName = "متجر ب", ownerUsername = "owner_b_u4", ownerPin = "2222")
            val whA = container.inventoryRepository.getDefaultWarehouse(storeA)!!
            val prodA = createProduct(container, ownerA, storeA, "SKU-RBAC-U4", "لبن رائب", trackExpiry = true)

            postInboundBatch(container, ownerA, storeA, whA.warehouseId, prodA, "10", "60.00", "LOT-EXP", today - 1, "IN-A1", todayTs)
            postInboundBatch(container, ownerA, storeA, whA.warehouseId, prodA, "10", "60.00", "LOT-VAL", today + 10, "IN-A2", todayTs)

            val cashier = (container.manageUsersUseCase.createUser(
                storeA, ownerA, CreateUserRequest("كاشير", "cashier_u4", UserRole.CASHIER, "3333")
            ) as AppResult.Success).data
            val viewer = (container.manageUsersUseCase.createUser(
                storeA, ownerA, CreateUserRequest("مشاهد", "viewer_u4", UserRole.VIEWER, "4444")
            ) as AppResult.Success).data
            val inactiveCashier = cashier.copy(isActive = false)

            // 1. الكاشير ممنوع من EXPIRY_OUT / DAMAGE_OUT / ADJUSTMENT_OUT / TRANSFER_OUT / RETURN_OUT بـ PERMISSION_DENIED
            for (forbidden in listOf(
                StockMovementType.EXPIRY_OUT,
                StockMovementType.DAMAGE_OUT,
                StockMovementType.ADJUSTMENT_OUT,
                StockMovementType.TRANSFER_OUT,
                StockMovementType.RETURN_OUT
            )) {
                val res = container.inventoryRepository.postStockMovement(
                    actor = cashier,
                    request = PostStockMovementRequest(
                        storeId = storeA,
                        warehouseId = whA.warehouseId,
                        movementType = forbidden,
                        referenceType = forbidden.name,
                        referenceId = "FORB-${forbidden.name}",
                        idempotencyKey = "IDEM-CASHIER-${forbidden.name}",
                        movementTimestamp = todayTs,
                        lines = listOf(
                            StockMovementLineInput(prodA.productId, prodA.baseUnitId, BigDecimal("1"), batchNumber = "LOT-EXP", expiryDateEpochDay = today - 1)
                        )
                    )
                )
                assertTrue("Cashier must be denied $forbidden", res is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (res as AppResult.Error).code)
            }

            // 2. الكاشير مسموح له بيع الدفعة السارية مع إخفاء التكاليف، ويُرفض بيعه للدفعة المنتهية بـ VALIDATION_ERROR وليس PERMISSION_DENIED
            val cashierSaleValid = container.inventoryRepository.postStockMovement(
                actor = cashier,
                request = PostStockMovementRequest(
                    storeId = storeA,
                    warehouseId = whA.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-CASH-VAL",
                    idempotencyKey = "IDEM-CASH-VAL",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(prodA.productId, prodA.baseUnitId, BigDecimal("2"), batchNumber = "LOT-VAL", expiryDateEpochDay = today + 10)
                    )
                )
            )
            assertTrue("Cashier valid sale should succeed: $cashierSaleValid", cashierSaleValid is AppResult.Success)
            assertFalse((cashierSaleValid as AppResult.Success).data.costsIncluded)
            assertNull(cashierSaleValid.data.movement.totalCostValue)

            val cashierSaleExpired = container.inventoryRepository.postStockMovement(
                actor = cashier,
                request = PostStockMovementRequest(
                    storeId = storeA,
                    warehouseId = whA.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-CASH-EXP",
                    idempotencyKey = "IDEM-CASH-EXP",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(prodA.productId, prodA.baseUnitId, BigDecimal("1"), batchNumber = "LOT-EXP", expiryDateEpochDay = today - 1)
                    )
                )
            )
            assertTrue(cashierSaleExpired is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (cashierSaleExpired as AppResult.Error).code)

            // 3. المستخدم غير النشط والمشاهد يُرفضان بـ PERMISSION_DENIED
            for (deniedActor in listOf(inactiveCashier, viewer)) {
                val res = container.inventoryRepository.postStockMovement(
                    actor = deniedActor,
                    request = PostStockMovementRequest(
                        storeId = storeA,
                        warehouseId = whA.warehouseId,
                        movementType = StockMovementType.SALE_OUT,
                        referenceType = "INV",
                        referenceId = "INV-DENIED-${deniedActor.userId}",
                        idempotencyKey = "IDEM-DENIED-${deniedActor.userId}",
                        movementTimestamp = todayTs,
                        lines = listOf(
                            StockMovementLineInput(prodA.productId, prodA.baseUnitId, BigDecimal("1"), batchNumber = "LOT-VAL", expiryDateEpochDay = today + 10)
                        )
                    )
                )
                assertTrue(res is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (res as AppResult.Error).code)
            }

            // 4. المستخدم من متجر آخر يُرفض بـ PERMISSION_DENIED دون تلويث متجر أ مع تسجيل SECURITY في متجر ب فقط
            val crossStoreRes = container.inventoryRepository.postStockMovement(
                actor = ownerB,
                request = PostStockMovementRequest(
                    storeId = storeA,
                    warehouseId = whA.warehouseId,
                    movementType = StockMovementType.EXPIRY_OUT,
                    referenceType = "EXP",
                    referenceId = "EXP-XSTORE",
                    idempotencyKey = "IDEM-XSTORE",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(prodA.productId, prodA.baseUnitId, BigDecimal("1"), batchNumber = "LOT-EXP", expiryDateEpochDay = today - 1)
                    )
                )
            )
            assertTrue(crossStoreRes is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (crossStoreRes as AppResult.Error).code)

            val storeALogs = db.auditLogDao().getAllLogsForStore(storeA)
            assertTrue("Store A must have no audit entries from ownerB", storeALogs.none { it.actorUserId == ownerB.userId })

            val storeBSecurityLogs = db.auditLogDao().getAllLogsForStore(storeB)
                .filter {
                    it.actorUserId == ownerB.userId &&
                        it.action == AuditAction.PERMISSION_DENIED.name &&
                        it.entityType == AuditEntityType.SECURITY.name &&
                        it.entityId == "CROSS_STORE_ACCESS_ATTEMPT"
                }
            assertEquals(1, storeBSecurityLogs.size)
            assertFalse(storeBSecurityLogs.first().summary.contains(storeA))
        } finally {
            db.close()
        }
    }

    @Test
    fun warehouseAndStoreIsolation_blocksCrossWarehouseBatchDispatch_andScopedDaoUpdateRejectsMismatchedScope() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20500L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeA, ownerA) = setupStore(container, storeName = "متجر عزل مستودعات", ownerUsername = "owner_wh_a", ownerPin = "1111")
            val (storeB, _) = setupStore(container, storeName = "متجر آخر", ownerUsername = "owner_wh_b", ownerPin = "2222")
            val wh1 = container.inventoryRepository.getDefaultWarehouse(storeA)!!
            val wh2 = (container.inventoryRepository.createWarehouse(ownerA, storeA, "W2", "فرع ثاني", false) as AppResult.Success).data
            val prod1 = createProduct(container, ownerA, storeA, "SKU-ISO-1", "قشطة", trackExpiry = true)
            val prod2 = createProduct(container, ownerA, storeA, "SKU-ISO-2", "زبدة", trackExpiry = true)

            // دفعة في wh1 فقط، ودفعة أخرى في wh2 فقط
            postInboundBatch(container, ownerA, storeA, wh1.warehouseId, prod1, "10", "100.00", "LOT-WH1", today + 15, "IN-WH1", todayTs)
            postInboundBatch(container, ownerA, storeA, wh2.warehouseId, prod1, "10", "100.00", "LOT-WH2", today + 15, "IN-WH2", todayTs)

            // محاولة بيع LOT-WH2 من داخل wh1 تُرفض ولا تمس wh2 إطلاقاً
            val crossWhRes = container.inventoryRepository.postStockMovement(
                actor = ownerA,
                request = PostStockMovementRequest(
                    storeId = storeA,
                    warehouseId = wh1.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-XWH",
                    idempotencyKey = "IDEM-XWH",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(prod1.productId, prod1.baseUnitId, BigDecimal("2"), batchNumber = "LOT-WH2", expiryDateEpochDay = today + 15)
                    )
                )
            )
            assertTrue("Cross-warehouse batch must be rejected", crossWhRes is AppResult.Error)
            assertEquals(AppErrorCode.INSUFFICIENT_STOCK, (crossWhRes as AppResult.Error).code)

            val wh1Batch = container.inventoryRepository.observeBatchesForProduct(storeA, wh1.warehouseId, prod1.productId).first().first()
            val wh2Batch = container.inventoryRepository.observeBatchesForProduct(storeA, wh2.warehouseId, prod1.productId).first().first()
            assertEquals("10.0000", wh1Batch.qtyRemaining.toPlainString())
            assertEquals("10.0000", wh2Batch.qtyRemaining.toPlainString())

            // التحقق المباشر من updateBatchQtyScoped: أي اختلاف في storeId أو warehouseId أو productId يعيد 0 صفوف
            val wrongStoreRows = db.stockLedgerDao().updateBatchQtyScoped(
                batchId = wh1Batch.batchId,
                storeId = storeB,
                warehouseId = wh1.warehouseId,
                productId = prod1.productId,
                newQty = BigDecimal("1.0000"),
                updatedAt = todayTs + 100
            )
            val wrongWarehouseRows = db.stockLedgerDao().updateBatchQtyScoped(
                batchId = wh1Batch.batchId,
                storeId = storeA,
                warehouseId = wh2.warehouseId,
                productId = prod1.productId,
                newQty = BigDecimal("1.0000"),
                updatedAt = todayTs + 100
            )
            val wrongProductRows = db.stockLedgerDao().updateBatchQtyScoped(
                batchId = wh1Batch.batchId,
                storeId = storeA,
                warehouseId = wh1.warehouseId,
                productId = prod2.productId,
                newQty = BigDecimal("1.0000"),
                updatedAt = todayTs + 100
            )
            assertEquals(0, wrongStoreRows)
            assertEquals(0, wrongWarehouseRows)
            assertEquals(0, wrongProductRows)

            val wh1BatchUnchanged = container.inventoryRepository.observeBatchesForProduct(storeA, wh1.warehouseId, prod1.productId).first().first()
            assertEquals("10.0000", wh1BatchUnchanged.qtyRemaining.toPlainString())
        } finally {
            db.close()
        }
    }

    @Test
    fun multiLineAtomicRollback_noPartialEffectWhenSecondLineUsesExpiredBatch() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20500L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val p1 = createProduct(container, owner, storeId, "SKU-ML-1", "حليب مبستر", trackExpiry = true)
            val p2 = createProduct(container, owner, storeId, "SKU-ML-2", "عصير تفاح", trackExpiry = true)

            postInboundBatch(container, owner, storeId, wh.warehouseId, p1, "10", "100.00", "LOT-P1-VAL", today + 20, "IN-ML-1", todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, p2, "10", "50.00", "LOT-P2-EXP", today - 1, "IN-ML-2", todayTs)

            val movementsBefore = db.stockLedgerDao().countMovementsForStore(storeId)
            val linesBefore = db.stockLedgerDao().countAllLedgerLines()

            // السطر الأول صالح والسطر الثاني منتهي => يجب فشل كامل وRollback ذري بدون أي خصم للسطر الأول
            val multiRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-ML-FAIL",
                    idempotencyKey = "IDEM-ML-FAIL",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(p1.productId, p1.baseUnitId, BigDecimal("4"), batchNumber = "LOT-P1-VAL", expiryDateEpochDay = today + 20),
                        StockMovementLineInput(p2.productId, p2.baseUnitId, BigDecimal("2"), batchNumber = "LOT-P2-EXP", expiryDateEpochDay = today - 1)
                    )
                )
            )
            assertTrue(multiRes is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (multiRes as AppResult.Error).code)

            assertEquals(movementsBefore, db.stockLedgerDao().countMovementsForStore(storeId))
            assertEquals(linesBefore, db.stockLedgerDao().countAllLedgerLines())

            val balP1 = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, p1.productId) as AppResult.Success).data!!
            val balP2 = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, p2.productId) as AppResult.Success).data!!
            assertEquals("10.0000", balP1.qtyOnHand.toPlainString())
            assertEquals("10.0000", balP2.qtyOnHand.toPlainString())
            assertEquals("10.0000", container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, p1.productId).first().first().qtyRemaining.toPlainString())
            assertEquals("10.0000", container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, p2.productId).first().first().qtyRemaining.toPlainString())
        } finally {
            db.close()
        }
    }

    @Test
    fun duplicateBatchAcrossMultipleLines_preventsCumulativeOverdraw_andAllowsExactDepletion() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20500L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val item = createProduct(container, owner, storeId, "SKU-DUP-B", "بسكويت شوكولاتة", trackExpiry = true)

            // دفعة أولى رصيدها 5 ودفعة ثانية رصيدها 10 (إجمالي الصنف 15، لكن رصيد LOT-1 هو 5 فقط)
            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "5", "100.00", "LOT-1", today + 10, "IN-DB-1", todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "10", "100.00", "LOT-2", today + 40, "IN-DB-2", todayTs)

            // 1. سطران على نفس الدفعة LOT-1 بمجموع 3 + 3 = 6 > 5 => رفض INSUFFICIENT_STOCK مع عدم حدوث أي خصم
            val overdrawRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-DUP-OVER",
                    idempotencyKey = "IDEM-DUP-OVER",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("3"), batchNumber = "LOT-1", expiryDateEpochDay = today + 10),
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("3"), batchNumber = "LOT-1", expiryDateEpochDay = today + 10)
                    )
                )
            )
            assertTrue("Cumulative overdraw on repeated batch must fail", overdrawRes is AppResult.Error)
            assertEquals(AppErrorCode.INSUFFICIENT_STOCK, (overdrawRes as AppResult.Error).code)

            val lot1Still = container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, item.productId).first()
                .first { it.batchNumber == "LOT-1" }
            assertEquals("5.0000", lot1Still.qtyRemaining.toPlainString())
            val balStill = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data!!
            assertEquals("15.0000", balStill.qtyOnHand.toPlainString())

            // 2. سطران على نفس الدفعة LOT-1 بمجموع 2 + 3 = 5 == 5 => نجاح واستنفاد تام إلى 0.0000
            val exactRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-DUP-EXACT",
                    idempotencyKey = "IDEM-DUP-EXACT",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2"), batchNumber = "LOT-1", expiryDateEpochDay = today + 10),
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("3"), batchNumber = "LOT-1", expiryDateEpochDay = today + 10)
                    )
                )
            )
            assertTrue("Exact cumulative depletion should succeed: $exactRes", exactRes is AppResult.Success)
            val lot1Zero = container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, item.productId).first()
                .first { it.batchNumber == "LOT-1" }
            assertEquals("0.0000", lot1Zero.qtyRemaining.toPlainString())
            val balAfter = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data!!
            assertEquals("10.0000", balAfter.qtyOnHand.toPlainString())
        } finally {
            db.close()
        }
    }

    @Test
    fun antiBackdatingAndSpoofing_blocksOldMovementTimestamp_blocksForgedExpiryDate_andChecksExplicitBatchOnNonTracked() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20500L // 2026-02-16
        val todayTs = epochDayToLocalNoonMillis(today)
        val backdatedTs = epochDayToLocalNoonMillis(today - 30) // قبل تاريخ انتهاء الدفعة
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val tracked = createProduct(container, owner, storeId, "SKU-ANTI-BD", "معجون طماطم", trackExpiry = true)
            val nonTracked = createProduct(container, owner, storeId, "SKU-NT-BCH", "سكر ناعم", trackExpiry = false)

            // دفعة منتهية قبل 5 أيام (today - 5)
            postInboundBatch(container, owner, storeId, wh.warehouseId, tracked, "10", "100.00", "LOT-BD", today - 5, "IN-BD", todayTs)
            // C2 (الحل B): رفض إدخال بيانات دفعة/صلاحية لصنف غير متتبع في الشراء مع عدم وجود أي أثر جانبي
            val nonTrackedIllegalInbound = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PUR",
                    referenceId = "REF-IN-NT-EXP",
                    idempotencyKey = "IN-NT-EXP",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(
                            productId = nonTracked.productId,
                            inputUnitId = nonTracked.baseUnitId,
                            inputQty = BigDecimal("10"),
                            inputUnitCostInSourceCurrency = BigDecimal("50.00"),
                            batchNumber = "LOT-NT-EXP",
                            expiryDateEpochDay = today - 2
                        )
                    )
                )
            )
            assertTrue("Batch/expiry data on non-tracked PURCHASE_IN must be rejected by C2", nonTrackedIllegalInbound is AppResult.Error)
            val ntInboundErr = nonTrackedIllegalInbound as AppResult.Error
            assertEquals(AppErrorCode.VALIDATION_ERROR, ntInboundErr.code)
            assertTrue("Expected C2 non-tracked guard message, got: ${ntInboundErr.message}", ntInboundErr.message.contains("لا يتتبع تواريخ الصلاحية"))
            assertNull(db.stockLedgerDao().getBalance(storeId, wh.warehouseId, nonTracked.productId))
            assertEquals(0, db.stockLedgerDao().countLedgerLinesForProduct(storeId, wh.warehouseId, nonTracked.productId))
            assertTrue(container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, nonTracked.productId).first().isEmpty())

            // تهيئة رصيد الصنف غير المتتبع بشكل نظامي بدون رقم دفعة أو تاريخ صلاحية
            postInboundBatch(container, owner, storeId, wh.warehouseId, nonTracked, "10", "50.00", null, null, "IN-NT-CLEAN", todayTs)

            // 1. محاولة تجاوز المنع بتمرير movementTimestamp قديم (today - 30 < today - 5)
            val backdatedSale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-BACKDATED",
                    idempotencyKey = "IDEM-BACKDATED",
                    movementTimestamp = backdatedTs,
                    lines = listOf(
                        StockMovementLineInput(tracked.productId, tracked.baseUnitId, BigDecimal("1"), batchNumber = "LOT-BD", expiryDateEpochDay = today - 5)
                    )
                )
            )
            assertTrue("Backdated movementTimestamp must NOT bypass expiry block", backdatedSale is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (backdatedSale as AppResult.Error).code)

            // 2. محاولة تزوير تاريخ صلاحية مستقبلي لنفس رقم الدفعة المنتهية (LOT-BD بتاريخ today + 50 غير موجود في DB)
            val forgedDateSale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-FORGED",
                    idempotencyKey = "IDEM-FORGED",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(tracked.productId, tracked.baseUnitId, BigDecimal("1"), batchNumber = "LOT-BD", expiryDateEpochDay = today + 50)
                    )
                )
            )
            assertTrue("Forged future expiry date must be rejected", forgedDateSale is AppResult.Error)
            assertEquals(AppErrorCode.INSUFFICIENT_STOCK, (forgedDateSale as AppResult.Error).code)

            // 3. C2 (الحل B): تمرير دفعة + تاريخ صلاحية لصنف غير متتبع في البيع يُرفض مبكراً بـ VALIDATION_ERROR بلا آثار جانبية
            val movementsBeforeNtChecks = db.stockLedgerDao().countMovementsForStore(storeId)
            val nonTrackedExplicitExpired = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-NT-EXP",
                    idempotencyKey = "IDEM-NT-EXP",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(nonTracked.productId, nonTracked.baseUnitId, BigDecimal("1"), batchNumber = "LOT-NT-EXP", expiryDateEpochDay = today - 2)
                    )
                )
            )
            assertTrue("Explicit batch/expiry on non-tracked product must be rejected by C2", nonTrackedExplicitExpired is AppResult.Error)
            val ntExpErr = nonTrackedExplicitExpired as AppResult.Error
            assertEquals(AppErrorCode.VALIDATION_ERROR, ntExpErr.code)
            assertTrue("Expected C2 non-tracked guard message, got: ${ntExpErr.message}", ntExpErr.message.contains("لا يتتبع تواريخ الصلاحية"))
            assertEquals(movementsBeforeNtChecks, db.stockLedgerDao().countMovementsForStore(storeId))
            assertEquals(1, db.stockLedgerDao().countLedgerLinesForProduct(storeId, wh.warehouseId, nonTracked.productId))

            // 4. الصنف المتتبع (trackExpiry=true) يستمر في اشتراط رقم الدفعة وتاريخ الصلاحية معاً
            val trackedMissingExpiry = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-TRK-PARTIAL-1",
                    idempotencyKey = "IDEM-TRK-PARTIAL-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(tracked.productId, tracked.baseUnitId, BigDecimal("1"), batchNumber = "LOT-BD", expiryDateEpochDay = null)
                    )
                )
            )
            assertTrue(trackedMissingExpiry is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (trackedMissingExpiry as AppResult.Error).code)

            val trackedMissingBatchNo = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-TRK-PARTIAL-2",
                    idempotencyKey = "IDEM-TRK-PARTIAL-2",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(tracked.productId, tracked.baseUnitId, BigDecimal("1"), batchNumber = null, expiryDateEpochDay = today + 10)
                    )
                )
            )
            assertTrue(trackedMissingBatchNo is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (trackedMissingBatchNo as AppResult.Error).code)

            // 5. C2 (الحل B): الصنف غير المتتبع (trackExpiry=false) يرفض أيضاً بيانات الدفعة الجزئية (رقم دفعة فقط أو تاريخ صلاحية فقط) بلا أي أثر جانبي
            val nonTrackedBatchOnly = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-PARTIAL-BATCH-ONLY",
                    idempotencyKey = "IDEM-PARTIAL-BATCH-ONLY",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(nonTracked.productId, nonTracked.baseUnitId, BigDecimal("1"), batchNumber = "NOTE-ONLY", expiryDateEpochDay = null)
                    )
                )
            )
            assertTrue("Non-tracked batchNumber-only must be rejected by C2: $nonTrackedBatchOnly", nonTrackedBatchOnly is AppResult.Error)
            val ntBatchOnlyErr = nonTrackedBatchOnly as AppResult.Error
            assertEquals(AppErrorCode.VALIDATION_ERROR, ntBatchOnlyErr.code)
            assertTrue("Expected C2 non-tracked guard message, got: ${ntBatchOnlyErr.message}", ntBatchOnlyErr.message.contains("لا يتتبع تواريخ الصلاحية"))

            val nonTrackedExpiryOnly = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-PARTIAL-EXP-ONLY",
                    idempotencyKey = "IDEM-PARTIAL-EXP-ONLY",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(nonTracked.productId, nonTracked.baseUnitId, BigDecimal("1"), batchNumber = null, expiryDateEpochDay = today + 10)
                    )
                )
            )
            assertTrue("Non-tracked expiry-only must be rejected by C2: $nonTrackedExpiryOnly", nonTrackedExpiryOnly is AppResult.Error)
            val ntExpiryOnlyErr = nonTrackedExpiryOnly as AppResult.Error
            assertEquals(AppErrorCode.VALIDATION_ERROR, ntExpiryOnlyErr.code)
            assertTrue("Expected C2 non-tracked guard message, got: ${ntExpiryOnlyErr.message}", ntExpiryOnlyErr.message.contains("لا يتتبع تواريخ الصلاحية"))

            // التحقق من انعدام الآثار الجانبية بعد جميع المحاولات المرفوضة
            assertEquals(movementsBeforeNtChecks, db.stockLedgerDao().countMovementsForStore(storeId))
            assertEquals(1, db.stockLedgerDao().countLedgerLinesForProduct(storeId, wh.warehouseId, nonTracked.productId))
            val ntBalBeforeValidSale = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, nonTracked.productId) as AppResult.Success).data!!
            assertEquals("10.0000", ntBalBeforeValidSale.qtyOnHand.toPlainString())
            assertEquals("500.00", ntBalBeforeValidSale.totalCostValue.toPlainString())
            assertEquals("50.000000", ntBalBeforeValidSale.avgUnitCost.toPlainString())
            assertTrue(container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, nonTracked.productId).first().isEmpty())

            // البيع النظامي للصنف غير المتتبع (بدون رقم دفعة ولا تاريخ صلاحية) ينجح ويحدث الرصيد دون المساس بـ product_batches
            val nonTrackedCleanSale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-NT-CLEAN-SALE",
                    idempotencyKey = "IDEM-NT-CLEAN-SALE",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(nonTracked.productId, nonTracked.baseUnitId, BigDecimal("2"), batchNumber = null, expiryDateEpochDay = null)
                    )
                )
            )
            assertTrue("Clean SALE_OUT on non-tracked product must succeed: $nonTrackedCleanSale", nonTrackedCleanSale is AppResult.Success)
            val cleanSaleLine = (nonTrackedCleanSale as AppResult.Success).data.lines.first()
            assertNull(cleanSaleLine.batchNumber)
            assertNull(cleanSaleLine.expiryDateEpochDay)

            val ntBatchesAfter = container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, nonTracked.productId).first()
            assertTrue("Non-tracked product must have zero rows in product_batches", ntBatchesAfter.isEmpty())
            val ntBalAfter = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, nonTracked.productId) as AppResult.Success).data!!
            assertEquals("8.0000", ntBalAfter.qtyOnHand.toPlainString())
        } finally {
            db.close()
        }
    }

    @Test
    fun idempotencyReplay_succeedsAfterBatchExpires_whileNewKeyIsBlocked_andRejectedRequestDoesNotConsumeKey() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        var currentDay = 20500L
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { currentDay }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val bread = createProduct(container, owner, storeId, "SKU-IDEM-U4", "خبز توست", trackExpiry = true)

            val day0Ts = epochDayToLocalNoonMillis(currentDay)
            // الدفعة تنتهي في اليوم 20502 (سارية في اليوم 20500)
            postInboundBatch(container, owner, storeId, wh.warehouseId, bread, "10", "40.00", "LOT-BREAD", 20502L, "IN-BREAD", day0Ts)

            val validSaleReq = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                movementType = StockMovementType.SALE_OUT,
                referenceType = "INV",
                referenceId = "INV-IDEM-1",
                idempotencyKey = "IDEM-SALE-VALID-1",
                movementTimestamp = day0Ts,
                lines = listOf(
                    StockMovementLineInput(bread.productId, bread.baseUnitId, BigDecimal("3"), batchNumber = "LOT-BREAD", expiryDateEpochDay = 20502L)
                )
            )
            val firstPost = container.inventoryRepository.postStockMovement(owner, validSaleReq)
            assertTrue("Initial valid sale must succeed: $firstPost", firstPost is AppResult.Success)
            val firstData = (firstPost as AppResult.Success).data
            assertFalse(firstData.wasIdempotentReplay)

            // يتقدم الزمن إلى ما بعد تاريخ انتهاء الدفعة (20510 > 20502)
            currentDay = 20510L
            val dayLaterTs = epochDayToLocalNoonMillis(currentDay)

            // 1. إعادة إرسال نفس الطلب الأصلي بنفس المفتاح والبصمة تنجح كـ Idempotent Replay دون حظر بأثر رجعي
            val replayRes = container.inventoryRepository.postStockMovement(owner, validSaleReq)
            assertTrue("Idempotent replay of already-posted valid sale must succeed after expiry: $replayRes", replayRes is AppResult.Success)
            val replayData = (replayRes as AppResult.Success).data
            assertTrue(replayData.wasIdempotentReplay)
            assertEquals(firstData.movement.movementId, replayData.movement.movementId)

            // 2. طلب بيع جديد بمفتاح جديد بعد الانتهاء يُرفض بـ VALIDATION_ERROR ولا يستهلك المفتاح
            val blockedNewKey = "IDEM-SALE-NEW-AFTER-EXP"
            val newExpiredSale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-IDEM-2",
                    idempotencyKey = blockedNewKey,
                    movementTimestamp = dayLaterTs,
                    lines = listOf(
                        StockMovementLineInput(bread.productId, bread.baseUnitId, BigDecimal("2"), batchNumber = "LOT-BREAD", expiryDateEpochDay = 20502L)
                    )
                )
            )
            assertTrue(newExpiredSale is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (newExpiredSale as AppResult.Error).code)
            assertNull(
                "Rejected request must NOT persist or consume idempotency key",
                db.stockLedgerDao().getMovementByIdempotencyKey(storeId, blockedNewKey)
            )

            // 3. التحقق من أن الرصيد لم يتغير بعد replay والرفض (10 - 3 = 7)
            val bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, bread.productId) as AppResult.Success).data!!
            assertEquals("7.0000", bal.qtyOnHand.toPlainString())
        } finally {
            db.close()
        }
    }

    @Test
    fun recoveryUnverifiedGate_blocksPostStockMovement_withoutMutatingBalancesOrBatches() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20500L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        val holder = DatabaseHolder(context = context, initialDatabase = db)
        val gatedRepo = InventoryRepositoryImpl(
            databaseHolder = holder,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val item = createProduct(container, owner, storeId, "SKU-REC-U4", "حليب مجفف", trackExpiry = true)
            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "10", "150.00", "LOT-REC", today + 30, "IN-REC", todayTs)

            holder.markRecoveryUnverified()

            val blockedSale = gatedRepo.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-REC-1",
                    idempotencyKey = "IDEM-REC-1",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2"), batchNumber = "LOT-REC", expiryDateEpochDay = today + 30)
                    )
                )
            )
            assertTrue("Expected CRITICAL_RECOVERY_UNVERIFIED error", blockedSale is AppResult.Error)
            assertEquals(AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED, (blockedSale as AppResult.Error).code)

            // التأكد من عدم تعديل الرصيد أو الدفعة
            val bal = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, item.productId)!!
            assertEquals("10.0000", bal.qtyOnHand.toPlainString())
            val batch = db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, item.productId).first()
            assertEquals("10.0000", batch.qtyRemaining.toPlainString())
        } finally {
            holder.closeForShutdown()
            if (db.isOpen) db.close()
        }
    }

    @Test
    fun wacReconciliationBatchConsistency_andV3BackupRestore_remainIntactAfterU4Operations() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "smart_grocery_u4_backup_${System.currentTimeMillis()}.db"
        context.deleteDatabase(dbName)
        val initialDb = createDiskV3Database(context, dbName)
        val today = 20500L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = initialDb,
            databaseReopenFactory = { ctx, name -> createDiskV3Database(ctx, name) },
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val item = createProduct(container, owner, storeId, "SKU-BK-U4", "جبنة شيدر", trackExpiry = true)

            // توريد دفعتين: 10 @ 100 (منتهية) + 10 @ 140 (سارية) => Q=20, V=2400.00, WAC=120.000000
            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "10", "100.00", "LOT-EXP-BK", today - 4, "IN-BK-1", todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "10", "140.00", "LOT-VAL-BK", today + 40, "IN-BK-2", todayTs)

            // محاولة بيع منتهية تُرفض (لا تؤثر على WAC)
            val rejectedSale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-BK-BAD",
                    idempotencyKey = "IDEM-BK-BAD",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2"), batchNumber = "LOT-EXP-BK", expiryDateEpochDay = today - 4))
                )
            )
            assertEquals(AppErrorCode.VALIDATION_ERROR, (rejectedSale as AppResult.Error).code)

            // بيع 4 من السارية (تكلفة = 4 * 120 = 480)
            assertTrue(
                container.inventoryRepository.postStockMovement(
                    actor = owner,
                    request = PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.SALE_OUT,
                        referenceType = "INV",
                        referenceId = "INV-BK-OK",
                        idempotencyKey = "IDEM-BK-SALE",
                        movementTimestamp = todayTs,
                        lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("4"), batchNumber = "LOT-VAL-BK", expiryDateEpochDay = today + 40))
                    )
                ) is AppResult.Success
            )

            // إخراج 6 من المنتهية عبر EXPIRY_OUT (تكلفة = 6 * 120 = 720)
            assertTrue(
                container.inventoryRepository.postStockMovement(
                    actor = owner,
                    request = PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.EXPIRY_OUT,
                        referenceType = "EXP",
                        referenceId = "EXP-BK-OK",
                        idempotencyKey = "IDEM-BK-EXP",
                        movementTimestamp = todayTs,
                        lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("6"), batchNumber = "LOT-EXP-BK", expiryDateEpochDay = today - 4))
                    )
                ) is AppResult.Success
            )

            // إتلاف 2 من المنتهية عبر DAMAGE_OUT (تكلفة = 2 * 120 = 240) => المتبقي Q=8, V=960.00, WAC=120.000000
            assertTrue(
                container.inventoryRepository.postStockMovement(
                    actor = owner,
                    request = PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.DAMAGE_OUT,
                        referenceType = "DMG",
                        referenceId = "DMG-BK-OK",
                        idempotencyKey = "IDEM-BK-DMG",
                        movementTimestamp = todayTs,
                        lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2"), batchNumber = "LOT-EXP-BK", expiryDateEpochDay = today - 4))
                    )
                ) is AppResult.Success
            )

            val bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data!!
            assertEquals("8.0000", bal.qtyOnHand.toPlainString())
            assertEquals("960.00", bal.totalCostValue.toPlainString())
            assertEquals("120.000000", bal.avgUnitCost.toPlainString())
            assertEquals(5L, bal.lastLedgerSeq)

            val recon = (container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data
            assertTrue("Ledger reconciliation must be consistent", recon.isConsistent)
            assertTrue(recon.discrepancyNotes.isEmpty())

            val consistency = (container.inventoryRepository.checkProductBatchConsistency(owner, storeId, wh.warehouseId, item.productId, today) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.MATCH, consistency.status)
            assertEquals("6.0000", consistency.nonExpiredBatchesQty.toPlainString())
            assertEquals("2.0000", consistency.expiredBatchesQty.toPlainString())

            // تصدير نسخة احتياطية V3 والتحقق من سلامة الحزمة ثم استعادتها
            val exportRes = container.backupRestoreUseCase.prepareExportPayload(storeId, owner)
            assertTrue("Backup export failed: $exportRes", exportRes is AppResult.Success)
            val json = (exportRes as AppResult.Success).data.jsonContent
            assertEquals(3, JSONObject(json).getInt("schemaVersion"))

            val restoreRes = container.backupRestoreUseCase.restoreFromJson(storeId, json, "u4_backup.json", owner)
            assertTrue("Backup restore failed: $restoreRes", restoreRes is AppResult.Success)

            val balAfterRestore = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data!!
            assertEquals("8.0000", balAfterRestore.qtyOnHand.toPlainString())
            assertEquals("960.00", balAfterRestore.totalCostValue.toPlainString())
            assertEquals("120.000000", balAfterRestore.avgUnitCost.toPlainString())
            val reconAfterRestore = (container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data
            assertTrue(reconAfterRestore.isConsistent)
        } finally {
            container.closeDatabase()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun localCalendarEpochDayMath_handlesMidnightPositiveAndNegativeOffsetsAndLeapYear() {
        // 1. مطابقة التواريخ المرجعية والسنوات الكبيسة
        assertEquals(0L, InventoryRepositoryImpl.civilDateToEpochDay(1970, 1, 1))
        assertEquals(-1L, InventoryRepositoryImpl.civilDateToEpochDay(1969, 12, 31))
        assertEquals(19782L, InventoryRepositoryImpl.civilDateToEpochDay(2024, 2, 29))
        assertEquals(19783L, InventoryRepositoryImpl.civilDateToEpochDay(2024, 3, 1))
        assertEquals(20500L, InventoryRepositoryImpl.civilDateToEpochDay(2026, 2, 16))
        assertEquals(20793L, InventoryRepositoryImpl.civilDateToEpochDay(2026, 12, 6))

        // 2. لحظة UTC = 2026-02-16 22:30:00Z
        //    - في UTC: اليوم 2026-02-16 (20500)
        //    - في Asia/Aden (UTC+3): الساعة 01:30 من يوم 2026-02-17 (20501)
        //    - في America/Los_Angeles (UTC-8): الساعة 14:30 من يوم 2026-02-16 (20500)
        val utcCalLate = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
            clear()
            set(2026, Calendar.FEBRUARY, 16, 22, 30, 0)
        }
        val lateMillis = utcCalLate.timeInMillis
        assertEquals(20500L, InventoryRepositoryImpl.epochDayFromMillis(lateMillis, TimeZone.getTimeZone("UTC")))
        assertEquals(20501L, InventoryRepositoryImpl.epochDayFromMillis(lateMillis, TimeZone.getTimeZone("Asia/Aden")))
        assertEquals(20500L, InventoryRepositoryImpl.epochDayFromMillis(lateMillis, TimeZone.getTimeZone("America/Los_Angeles")))

        // 3. لحظة UTC = 2026-02-17 02:30:00Z
        //    - في UTC: اليوم 2026-02-17 (20501)
        //    - في Asia/Aden (UTC+3): اليوم 2026-02-17 (20501)
        //    - في America/Los_Angeles (UTC-8): الساعة 18:30 من يوم 2026-02-16 (20500)
        val utcCalEarly = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
            clear()
            set(2026, Calendar.FEBRUARY, 17, 2, 30, 0)
        }
        val earlyMillis = utcCalEarly.timeInMillis
        assertEquals(20501L, InventoryRepositoryImpl.epochDayFromMillis(earlyMillis, TimeZone.getTimeZone("UTC")))
        assertEquals(20501L, InventoryRepositoryImpl.epochDayFromMillis(earlyMillis, TimeZone.getTimeZone("Asia/Aden")))
        assertEquals(20500L, InventoryRepositoryImpl.epochDayFromMillis(earlyMillis, TimeZone.getTimeZone("America/Los_Angeles")))
    }
}
