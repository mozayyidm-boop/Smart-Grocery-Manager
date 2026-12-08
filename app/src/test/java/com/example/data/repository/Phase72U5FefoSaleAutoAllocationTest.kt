package com.example.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.security.PinHasher
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.StockMovementEntity
import com.example.di.AppContainer
import com.example.domain.inventory.WacCalculator
import com.example.domain.model.BatchConsistencyStatus
import com.example.domain.model.Currency
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.Product
import com.example.domain.model.StockMovementLineInput
import com.example.domain.model.StockMovementType
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.AdditionalUnitConversionInput
import com.example.domain.repository.CreateProductRequest
import com.example.domain.usecase.CreateUserRequest
import com.example.domain.usecase.StoreInitializationRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
class Phase72U5FefoSaleAutoAllocationTest {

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
        storeName: String = "بقالة السند U5",
        ownerUsername: String = "owner_u5",
        ownerPin: String = "1234"
    ): Pair<String, UserAccount> {
        val initRes = container.initializeStoreUseCase(
            StoreInitializationRequest(
                storeName = storeName,
                commercialRegistration = "CR-U5-$ownerUsername",
                taxNumber = "TX-U5-$ownerUsername",
                phone = "777500600",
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
        allowFractionalQty: Boolean = false,
        baseUnitCode: String = if (allowFractionalQty) "KG" else "PCS",
        additionalConversions: List<AdditionalUnitConversionInput> = emptyList()
    ): Product {
        val units = container.inventoryRepository.getUnits(storeId)
        val baseUnit = units.first { it.code == baseUnitCode }
        val res = container.inventoryRepository.createProduct(
            actor = owner,
            request = CreateProductRequest(
                storeId = storeId,
                sku = sku,
                name = name,
                baseUnitId = baseUnit.unitId,
                defaultSalePrice = BigDecimal("200.00"),
                trackExpiry = trackExpiry,
                allowFractionalQty = allowFractionalQty,
                additionalConversions = additionalConversions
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
        unitCost: String? = "100.00",
        explicitLineTotalCost: String? = null,
        unitId: String = product.baseUnitId,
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
                        inputUnitId = unitId,
                        inputQty = BigDecimal(qty),
                        inputUnitCostInSourceCurrency = unitCost?.let { BigDecimal(it) },
                        explicitLineTotalCostInSourceCurrency = explicitLineTotalCost?.let { BigDecimal(it) },
                        batchNumber = batchNumber,
                        expiryDateEpochDay = expiryEpochDay
                    )
                )
            )
        )
        assertTrue("Inbound failed ($idempotencyKey): $res", res is AppResult.Success)
    }

    @Test
    fun autoFefoSale_singleBatch_picksEarliestValidSkippingExpiredAndZeroQty() = runTest {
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
            val milk = createProduct(container, owner, storeId, "SKU-U5-SINGLE", "حليب معقم", trackExpiry = true)

            // دفعة منتهية + دفعة صفرية + دفعتان ساريتان بترتيب إدخال غير مرتب
            postInboundBatch(container, owner, storeId, wh.warehouseId, milk, "10", "50.00", batchNumber = "LOT-EXP", expiryEpochDay = today - 2, idempotencyKey = "IN-EXP", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, milk, "5", "50.00", batchNumber = "LOT-ZERO", expiryEpochDay = today + 1, idempotencyKey = "IN-ZERO", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, milk, "8", "50.00", batchNumber = "LOT-LATER", expiryEpochDay = today + 30, idempotencyKey = "IN-LATER", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, milk, "6", "50.00", batchNumber = "LOT-EARLY", expiryEpochDay = today + 5, idempotencyKey = "IN-EARLY", movementTimestamp = todayTs)

            // تفريغ LOT-ZERO لتصبح كميتها 0.0000
            val drainZero = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.ADJUSTMENT_OUT,
                    referenceType = "ADJ",
                    referenceId = "ADJ-ZERO",
                    idempotencyKey = "IDEM-ADJ-ZERO",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(milk.productId, milk.baseUnitId, BigDecimal("5"), batchNumber = "LOT-ZERO", expiryDateEpochDay = today + 1))
                )
            )
            assertTrue("Drain zero batch failed: $drainZero", drainZero is AppResult.Success)

            // بيع تلقائي FEFO (batchNumber = null, expiryDateEpochDay = null) لكمية 4 -> يجب اختيار LOT-EARLY
            val sale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-SINGLE-1",
                    idempotencyKey = "IDEM-SINGLE-1",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(milk.productId, milk.baseUnitId, BigDecimal("4"), batchNumber = null, expiryDateEpochDay = null))
                )
            )
            assertTrue("Auto-FEFO single-batch sale must succeed: $sale", sale is AppResult.Success)
            val data = (sale as AppResult.Success).data
            assertFalse(data.wasIdempotentReplay)
            assertEquals(1, data.lines.size)
            assertEquals("LOT-EARLY", data.lines.first().batchNumber)
            assertEquals(today + 5, data.lines.first().expiryDateEpochDay)
            assertEquals("-4.0000", data.lines.first().baseQtyDelta.toPlainString())
            assertEquals("200.00", data.movement.totalCostValue?.toPlainString())

            val batches = container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, milk.productId).first()
            assertEquals("10.0000", batches.first { it.batchNumber == "LOT-EXP" }.qtyRemaining.toPlainString())
            assertEquals("0.0000", batches.first { it.batchNumber == "LOT-ZERO" }.qtyRemaining.toPlainString())
            assertEquals("2.0000", batches.first { it.batchNumber == "LOT-EARLY" }.qtyRemaining.toPlainString())
            assertEquals("8.0000", batches.first { it.batchNumber == "LOT-LATER" }.qtyRemaining.toPlainString())

            val recon = (container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, milk.productId) as AppResult.Success).data
            assertTrue(recon.isConsistent)
            val consistency = (container.inventoryRepository.checkProductBatchConsistency(owner, storeId, wh.warehouseId, milk.productId, today) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.MATCH, consistency.status)
        } finally {
            db.close()
        }
    }

    @Test
    fun autoFefoSale_multiBatchSplitting_deterministicTieBreakingAndReconciliation() = runTest {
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
            val cheese = createProduct(container, owner, storeId, "SKU-U5-SPLIT", "جبنة بيضاء", trackExpiry = true)

            // دفعتان بنفس تاريخ الصلاحية لاختبار كسر التعادل الحتمي بـ batchNumber ثم دفعة لاحقة
            postInboundBatch(container, owner, storeId, wh.warehouseId, cheese, "4", "100.00", batchNumber = "LOT-B", expiryEpochDay = today + 10, idempotencyKey = "IN-B", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, cheese, "3", "100.00", batchNumber = "LOT-A", expiryEpochDay = today + 10, idempotencyKey = "IN-A", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, cheese, "10", "100.00", batchNumber = "LOT-C", expiryEpochDay = today + 20, idempotencyKey = "IN-C", movementTimestamp = todayTs)

            // بيع 9 -> يجب أن يتوزع حتمياً: 3 من LOT-A، ثم 4 من LOT-B، ثم 2 من LOT-C
            val sale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-SPLIT-3",
                    idempotencyKey = "IDEM-SPLIT-3",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(cheese.productId, cheese.baseUnitId, BigDecimal("9")))
                )
            )
            assertTrue("Multi-batch FEFO split failed: $sale", sale is AppResult.Success)
            val data = (sale as AppResult.Success).data
            assertEquals(3, data.lines.size)

            assertEquals("LOT-A", data.lines[0].batchNumber)
            assertEquals(today + 10, data.lines[0].expiryDateEpochDay)
            assertEquals("-3.0000", data.lines[0].baseQtyDelta.toPlainString())
            assertEquals(4L, data.lines[0].ledgerSeq)

            assertEquals("LOT-B", data.lines[1].batchNumber)
            assertEquals(today + 10, data.lines[1].expiryDateEpochDay)
            assertEquals("-4.0000", data.lines[1].baseQtyDelta.toPlainString())
            assertEquals(5L, data.lines[1].ledgerSeq)

            assertEquals("LOT-C", data.lines[2].batchNumber)
            assertEquals(today + 20, data.lines[2].expiryDateEpochDay)
            assertEquals("-2.0000", data.lines[2].baseQtyDelta.toPlainString())
            assertEquals(6L, data.lines[2].ledgerSeq)

            // جميع الأسطر تحت نفس رأس الحركة
            val dbLines = db.stockLedgerDao().getLinesByMovementId(data.movement.movementId)
            assertEquals(3, dbLines.size)
            assertEquals(listOf(4L, 5L, 6L), dbLines.map { it.ledgerSeq })

            val batches = container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, cheese.productId).first()
            assertEquals("0.0000", batches.first { it.batchNumber == "LOT-A" }.qtyRemaining.toPlainString())
            assertEquals("0.0000", batches.first { it.batchNumber == "LOT-B" }.qtyRemaining.toPlainString())
            assertEquals("8.0000", batches.first { it.batchNumber == "LOT-C" }.qtyRemaining.toPlainString())

            val bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, cheese.productId) as AppResult.Success).data!!
            assertEquals("8.0000", bal.qtyOnHand.toPlainString())
            assertEquals("800.00", bal.totalCostValue.toPlainString())
            assertEquals(6L, bal.lastLedgerSeq)

            val recon = (container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, cheese.productId) as AppResult.Success).data
            assertTrue(recon.isConsistent)
            val consistency = (container.inventoryRepository.checkProductBatchConsistency(owner, storeId, wh.warehouseId, cheese.productId, today) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.MATCH, consistency.status)
        } finally {
            db.close()
        }
    }

    @Test
    fun autoFefoSale_expiryBoundariesAndAntiBackdating_allowsTodayBlocksYesterday() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val today = 20500L
        val todayTs = epochDayToLocalNoonMillis(today)
        val backdatedTs = epochDayToLocalNoonMillis(today - 10)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val yogurt = createProduct(container, owner, storeId, "SKU-U5-BOUND", "زبادي", trackExpiry = true)

            postInboundBatch(container, owner, storeId, wh.warehouseId, yogurt, "10", "50.00", batchNumber = "LOT-YEST", expiryEpochDay = today - 1, idempotencyKey = "IN-Y", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, yogurt, "4", "50.00", batchNumber = "LOT-TODAY", expiryEpochDay = today, idempotencyKey = "IN-T", movementTimestamp = todayTs)

            // محاولة تمرير movementTimestamp قديم (today - 10) لبيع 5 -> يجب ألا تفتح دفعة today - 1 المنتهية
            val backdatedAttempt = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-BACKDATE",
                    idempotencyKey = "IDEM-BACKDATE",
                    movementTimestamp = backdatedTs,
                    lines = listOf(StockMovementLineInput(yogurt.productId, yogurt.baseUnitId, BigDecimal("5")))
                )
            )
            assertTrue("Backdated auto-FEFO must NOT use expired batch", backdatedAttempt is AppResult.Error)
            assertEquals(AppErrorCode.INSUFFICIENT_STOCK, (backdatedAttempt as AppResult.Error).code)

            // بيع 4 بالتاريخ الحالي -> يصرف كامل LOT-TODAY (expiry == today مسموح)
            val saleToday = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-TODAY-OK",
                    idempotencyKey = "IDEM-TODAY-OK",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(yogurt.productId, yogurt.baseUnitId, BigDecimal("4")))
                )
            )
            assertTrue("Expiring-today batch must be allocated by auto-FEFO: $saleToday", saleToday is AppResult.Success)
            assertEquals("LOT-TODAY", (saleToday as AppResult.Success).data.lines.single().batchNumber)
        } finally {
            db.close()
        }
    }

    @Test
    fun autoFefoSale_unitSplitting_keepsInputUnitWhenExactAndFallsBackConsistentlyToBaseUnit() = runTest {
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
            val cartonUnit = (container.inventoryRepository.createUnit(owner, storeId, "BOX12", "صندوق 12", allowFractionalQty = false) as AppResult.Success).data
            val soda = createProduct(
                container = container,
                owner = owner,
                storeId = storeId,
                sku = "SKU-U5-UNIT",
                name = "عصير عبوات",
                trackExpiry = true,
                allowFractionalQty = false,
                baseUnitCode = "PCS",
                additionalConversions = listOf(
                    AdditionalUnitConversionInput(
                        unitId = cartonUnit.unitId,
                        factorToBase = BigDecimal("12"),
                        salePrice = BigDecimal("2200.00")
                    )
                )
            )

            // الحالة 1: 3 كراتين (36 حبة) تنقسم 24 + 12 -> تبقى جميع الأسطر بوحدة الكرتون (2 + 1)
            postInboundBatch(container, owner, storeId, wh.warehouseId, soda, "24", "100.00", batchNumber = "LOT-1", expiryEpochDay = today + 10, idempotencyKey = "IN-U1", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, soda, "24", "100.00", batchNumber = "LOT-2", expiryEpochDay = today + 20, idempotencyKey = "IN-U2", movementTimestamp = todayTs)

            val exactCartonSale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-CTN-EXACT",
                    idempotencyKey = "IDEM-CTN-EXACT",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(soda.productId, cartonUnit.unitId, BigDecimal("3")))
                )
            )
            assertTrue("Exact carton split must succeed: $exactCartonSale", exactCartonSale is AppResult.Success)
            val exactLines = (exactCartonSale as AppResult.Success).data.lines
            assertEquals(2, exactLines.size)
            assertEquals(cartonUnit.unitId, exactLines[0].inputUnitId)
            assertEquals("2.0000", exactLines[0].inputQty.toPlainString())
            assertEquals("12.0000", exactLines[0].unitFactorToBase.toPlainString())
            assertEquals("-24.0000", exactLines[0].baseQtyDelta.toPlainString())

            assertEquals(cartonUnit.unitId, exactLines[1].inputUnitId)
            assertEquals("1.0000", exactLines[1].inputQty.toPlainString())
            assertEquals("12.0000", exactLines[1].unitFactorToBase.toPlainString())
            assertEquals("-12.0000", exactLines[1].baseQtyDelta.toPlainString())

            // الحالة 2: كرتون واحد (12 حبة) ينقسم 5 + 7 (غير قابل للقسمة المنتهية على 12) -> تحوّل متسق للوحدة الأساسية
            val soda2 = createProduct(
                container = container,
                owner = owner,
                storeId = storeId,
                sku = "SKU-U5-UNIT2",
                name = "بسكويت عبوات",
                trackExpiry = true,
                allowFractionalQty = false,
                baseUnitCode = "PCS",
                additionalConversions = listOf(
                    AdditionalUnitConversionInput(cartonUnit.unitId, BigDecimal("12"), BigDecimal("2200.00"))
                )
            )
            postInboundBatch(container, owner, storeId, wh.warehouseId, soda2, "5", "100.00", batchNumber = "LOT-5", expiryEpochDay = today + 10, idempotencyKey = "IN-U2-1", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, soda2, "10", "100.00", batchNumber = "LOT-10", expiryEpochDay = today + 20, idempotencyKey = "IN-U2-2", movementTimestamp = todayTs)

            val fallback57Sale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-CTN-57",
                    idempotencyKey = "IDEM-CTN-57",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(soda2.productId, cartonUnit.unitId, BigDecimal("1")))
                )
            )
            assertTrue("5+7 split must fall back cleanly to base unit: $fallback57Sale", fallback57Sale is AppResult.Success)
            val lines57 = (fallback57Sale as AppResult.Success).data.lines
            assertEquals(2, lines57.size)
            assertEquals(soda2.baseUnitId, lines57[0].inputUnitId)
            assertEquals("5.0000", lines57[0].inputQty.toPlainString())
            assertEquals("1.0000", lines57[0].unitFactorToBase.toPlainString())
            assertEquals("-5.0000", lines57[0].baseQtyDelta.toPlainString())

            assertEquals(soda2.baseUnitId, lines57[1].inputUnitId)
            assertEquals("7.0000", lines57[1].inputQty.toPlainString())
            assertEquals("1.0000", lines57[1].unitFactorToBase.toPlainString())
            assertEquals("-7.0000", lines57[1].baseQtyDelta.toPlainString())

            // الحالة 3: كرتون واحد ينقسم 6 + 6 (= 0.5 + 0.5 كرتون) مع allowFractionalQty=false -> تحوّل متسق للوحدة الأساسية
            val soda3 = createProduct(
                container = container,
                owner = owner,
                storeId = storeId,
                sku = "SKU-U5-UNIT3",
                name = "شوكولاتة عبوات",
                trackExpiry = true,
                allowFractionalQty = false,
                baseUnitCode = "PCS",
                additionalConversions = listOf(
                    AdditionalUnitConversionInput(cartonUnit.unitId, BigDecimal("12"), BigDecimal("2200.00"))
                )
            )
            postInboundBatch(container, owner, storeId, wh.warehouseId, soda3, "6", "100.00", batchNumber = "LOT-6A", expiryEpochDay = today + 10, idempotencyKey = "IN-U3-1", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, soda3, "6", "100.00", batchNumber = "LOT-6B", expiryEpochDay = today + 20, idempotencyKey = "IN-U3-2", movementTimestamp = todayTs)

            val fallback66Sale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-CTN-66",
                    idempotencyKey = "IDEM-CTN-66",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(soda3.productId, cartonUnit.unitId, BigDecimal("1")))
                )
            )
            assertTrue("6+6 split with non-fractional carton must fall back to base unit: $fallback66Sale", fallback66Sale is AppResult.Success)
            val lines66 = (fallback66Sale as AppResult.Success).data.lines
            assertEquals(2, lines66.size)
            assertTrue(lines66.all { it.inputUnitId == soda3.baseUnitId && it.unitFactorToBase.toPlainString() == "1.0000" })
            assertEquals("6.0000", lines66[0].inputQty.toPlainString())
            assertEquals("6.0000", lines66[1].inputQty.toPlainString())
        } finally {
            db.close()
        }
    }

    @Test
    fun autoFefoSale_fractionalAllowedUnitKeepsInputUnit_andDisallowedFractionalBaseSplitRejectsAtomically() = runTest {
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

            // 1. وحدة تسمح بالكسور (كيس 10 كجم، allowFractionalQty=true) تنقسم 2.5 + 7.5 كجم -> تبقى بوحدة الكيس (0.2500 + 0.7500)
            val sackUnit = (container.inventoryRepository.createUnit(owner, storeId, "SCK", "كيس 10كجم", allowFractionalQty = true) as AppResult.Success).data
            val rice = createProduct(
                container = container,
                owner = owner,
                storeId = storeId,
                sku = "SKU-U5-FRAC-OK",
                name = "أرز بسمتي",
                trackExpiry = true,
                allowFractionalQty = true,
                baseUnitCode = "KG",
                additionalConversions = listOf(
                    AdditionalUnitConversionInput(sackUnit.unitId, BigDecimal("10"), BigDecimal("5000.00"))
                )
            )
            postInboundBatch(container, owner, storeId, wh.warehouseId, rice, "2.5", "400.00", batchNumber = "LOT-R1", expiryEpochDay = today + 10, idempotencyKey = "IN-R1", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, rice, "10.0", "400.00", batchNumber = "LOT-R2", expiryEpochDay = today + 20, idempotencyKey = "IN-R2", movementTimestamp = todayTs)

            val sackSale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-RICE-1",
                    idempotencyKey = "IDEM-RICE-1",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(rice.productId, sackUnit.unitId, BigDecimal("1")))
                )
            )
            assertTrue("Fractional-allowed unit split must keep input unit: $sackSale", sackSale is AppResult.Success)
            val riceLines = (sackSale as AppResult.Success).data.lines
            assertEquals(2, riceLines.size)
            assertEquals(sackUnit.unitId, riceLines[0].inputUnitId)
            assertEquals("0.2500", riceLines[0].inputQty.toPlainString())
            assertEquals("-2.5000", riceLines[0].baseQtyDelta.toPlainString())
            assertEquals(sackUnit.unitId, riceLines[1].inputUnitId)
            assertEquals("0.7500", riceLines[1].inputQty.toPlainString())
            assertEquals("-7.5000", riceLines[1].baseQtyDelta.toPlainString())

            // 2. حالة إغلاق التحول للوحدة الأساسية: كمية إدخال صحيحة (1 كرتون = 12 حبة)، لكن تقسيم FEFO يتطلب كسراً في الوحدة الأساسية (1.5 + 10.5)
            // بينما product.allowFractionalQty=false و baseUnit.allowFractionalQty=false -> رفض ذري بـ VALIDATION_ERROR دون أي كتابة
            val cartonUnit = (container.inventoryRepository.createUnit(owner, storeId, "CTN2", "كرتون12", allowFractionalQty = false) as AppResult.Success).data
            // تهيئة دفعتين تاريخيتين بكميات كسرية في القاعدة تتطابقان مع stock_balances (1.5 + 10.5 = 12.0)
            // نستخدم وحدة كسرية لإدخالهما بشكل شرعي ثم نبيع بوحدة الكرتون الصحيحة
            val tempFracUnit = (container.inventoryRepository.createUnit(owner, storeId, "FRC", "وحدة كسرية", allowFractionalQty = true) as AppResult.Success).data
            val strictItemWithFracIn = createProduct(
                container = container,
                owner = owner,
                storeId = storeId,
                sku = "SKU-U5-STRICT-2",
                name = "علب سردين",
                trackExpiry = true,
                allowFractionalQty = false,
                baseUnitCode = "PCS",
                additionalConversions = listOf(
                    AdditionalUnitConversionInput(cartonUnit.unitId, BigDecimal("12"), BigDecimal("2400.00")),
                    AdditionalUnitConversionInput(tempFracUnit.unitId, BigDecimal("1"), BigDecimal("200.00"))
                )
            )
            postInboundBatch(container, owner, storeId, wh.warehouseId, strictItemWithFracIn, "1.5", "100.00", unitId = tempFracUnit.unitId, batchNumber = "LOT-F1", expiryEpochDay = today + 10, idempotencyKey = "IN-F1", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, strictItemWithFracIn, "10.5", "100.00", unitId = tempFracUnit.unitId, batchNumber = "LOT-F2", expiryEpochDay = today + 20, idempotencyKey = "IN-F2", movementTimestamp = todayTs)

            val movementsBefore = db.stockLedgerDao().countMovementsForStore(storeId)
            val rejectedFracBase = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-STRICT-FAIL",
                    idempotencyKey = "IDEM-STRICT-FAIL",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(strictItemWithFracIn.productId, cartonUnit.unitId, BigDecimal("1")))
                )
            )
            assertTrue("Expected VALIDATION_ERROR when base fallback needs disallowed fraction", rejectedFracBase is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (rejectedFracBase as AppResult.Error).code)
            assertEquals(movementsBefore, db.stockLedgerDao().countMovementsForStore(storeId))
            val strictBatches = container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, strictItemWithFracIn.productId).first()
            assertEquals("1.5000", strictBatches.first { it.batchNumber == "LOT-F1" }.qtyRemaining.toPlainString())
            assertEquals("10.5000", strictBatches.first { it.batchNumber == "LOT-F2" }.qtyRemaining.toPlainString())
        } finally {
            db.close()
        }
    }

    @Test
    fun autoFefoSale_silentBaseConversionRounding_rejectedWithValidationError() = runTest {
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
            val packUnit = (container.inventoryRepository.createUnit(owner, storeId, "PK15", "عبوة 1.5كجم", allowFractionalQty = true) as AppResult.Success).data
            val spice = createProduct(
                container = container,
                owner = owner,
                storeId = storeId,
                sku = "SKU-U5-CONV-ROUND",
                name = "بهارات",
                trackExpiry = true,
                allowFractionalQty = true,
                baseUnitCode = "KG",
                additionalConversions = listOf(
                    AdditionalUnitConversionInput(packUnit.unitId, BigDecimal("1.5000"), BigDecimal("300.00"))
                )
            )
            postInboundBatch(container, owner, storeId, wh.warehouseId, spice, "10.0000", "100.00", batchNumber = "LOT-SP1", expiryEpochDay = today + 30, idempotencyKey = "IN-SP1", movementTimestamp = todayTs)

            // 1.0001 * 1.5000 = 1.50015 -> يتجاوز 4 منازل عشرية عند التحويل للأساس (يُرفض دون تقريب صامت)
            val res = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-ROUND-BAD",
                    idempotencyKey = "IDEM-ROUND-BAD",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(spice.productId, packUnit.unitId, BigDecimal("1.0001")))
                )
            )
            assertTrue("Silent base conversion rounding must be rejected", res is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (res as AppResult.Error).code)
            val bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, spice.productId) as AppResult.Success).data!!
            assertEquals("10.0000", bal.qtyOnHand.toPlainString())
        } finally {
            db.close()
        }
    }

    @Test
    fun autoFefoSale_balanceBatchParity_distinguishesInsufficientStockFromLedgerIntegrityError() = runTest {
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
            val pNormal = createProduct(container, owner, storeId, "SKU-PAR-1", "حليب عادي", trackExpiry = true)
            val pEmpty = createProduct(container, owner, storeId, "SKU-PAR-EMPTY", "حليب فارغ", trackExpiry = true)

            // 1. تطابق سليم: balance=10 == valid(4) + expired(6) -> بيع 5 يعطي INSUFFICIENT_STOCK وليس LEDGER_INTEGRITY_ERROR
            postInboundBatch(container, owner, storeId, wh.warehouseId, pNormal, "4", "100.00", batchNumber = "LOT-VAL", expiryEpochDay = today + 10, idempotencyKey = "IN-P1", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, pNormal, "6", "100.00", batchNumber = "LOT-EXP", expiryEpochDay = today - 2, idempotencyKey = "IN-P2", movementTimestamp = todayTs)

            val insufficientRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-INSUFF",
                    idempotencyKey = "IDEM-INSUFF",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(pNormal.productId, pNormal.baseUnitId, BigDecimal("5")))
                )
            )
            assertTrue(insufficientRes is AppResult.Error)
            assertEquals(AppErrorCode.INSUFFICIENT_STOCK, (insufficientRes as AppResult.Error).code)

            // 2. رصيد صفري ودفعات صفرية -> بيع 1 يعطي INSUFFICIENT_STOCK
            val zeroRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-ZERO",
                    idempotencyKey = "IDEM-ZERO",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(pEmpty.productId, pEmpty.baseUnitId, BigDecimal("1")))
                )
            )
            assertTrue(zeroRes is AppResult.Error)
            assertEquals(AppErrorCode.INSUFFICIENT_STOCK, (zeroRes as AppResult.Error).code)

            // 3. عدم تطابق حقيقي: تعديل كمية دفعة في القاعدة بحيث يصبح المجموع 8 مقابل balance=10 -> LEDGER_INTEGRITY_ERROR
            val valBatch = db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, pNormal.productId)
                .first { it.batchNumber == "LOT-VAL" }
            db.stockLedgerDao().updateBatchQtyScoped(
                batchId = valBatch.batchId,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = pNormal.productId,
                newQty = BigDecimal("2.0000"),
                updatedAt = todayTs + 50
            )
            val mismatchRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-MISMATCH",
                    idempotencyKey = "IDEM-MISMATCH",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(pNormal.productId, pNormal.baseUnitId, BigDecimal("1")))
                )
            )
            assertTrue(mismatchRes is AppResult.Error)
            assertEquals(AppErrorCode.LEDGER_INTEGRITY_ERROR, (mismatchRes as AppResult.Error).code)
        } finally {
            db.close()
        }
    }

    @Test
    fun autoFefoSale_corruptPrecisionOrMissingBatches_rejectedWithLedgerIntegrityError() = runTest {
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

            // 1. صنف له stock_balance = 5 بدون أي صفوف في product_batches (تم تحويله إلى trackExpiry لاحقاً أو فقدت دفعاته)
            val pMissing = createProduct(container, owner, storeId, "SKU-MISS-BCH", "صنف بلا دفعات", trackExpiry = false)
            postInboundBatch(container, owner, storeId, wh.warehouseId, pMissing, "5", "100.00", batchNumber = null, expiryEpochDay = null, idempotencyKey = "IN-MISS", movementTimestamp = todayTs)
            val missingEntity = db.productDao().getProductById(storeId, pMissing.productId)!!
            db.productDao().updateProduct(missingEntity.copy(trackExpiry = true))

            val missingRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-MISS",
                    idempotencyKey = "IDEM-MISS",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(pMissing.productId, pMissing.baseUnitId, BigDecimal("1")))
                )
            )
            assertTrue(missingRes is AppResult.Error)
            assertEquals(AppErrorCode.LEDGER_INTEGRITY_ERROR, (missingRes as AppResult.Error).code)

            // 2. دفعة بدقة تالفة تتجاوز 4 منازل عشرية (1.12345) -> LEDGER_INTEGRITY_ERROR
            val pCorrupt = createProduct(container, owner, storeId, "SKU-CORRUPT-PREC", "صنف تالف الدقة", trackExpiry = true, allowFractionalQty = true)
            postInboundBatch(container, owner, storeId, wh.warehouseId, pCorrupt, "2.0000", "100.00", batchNumber = "LOT-CORR", expiryEpochDay = today + 20, idempotencyKey = "IN-CORR", movementTimestamp = todayTs)
            val corrBatch = db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, pCorrupt.productId).single()
            db.stockLedgerDao().updateBatchQtyScoped(
                batchId = corrBatch.batchId,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = pCorrupt.productId,
                newQty = BigDecimal("1.12345"),
                updatedAt = todayTs + 50
            )
            val corruptRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-CORR",
                    idempotencyKey = "IDEM-CORR",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(pCorrupt.productId, pCorrupt.baseUnitId, BigDecimal("1.0000")))
                )
            )
            assertTrue(corruptRes is AppResult.Error)
            assertEquals(AppErrorCode.LEDGER_INTEGRITY_ERROR, (corruptRes as AppResult.Error).code)
        } finally {
            db.close()
        }
    }

    @Test
    fun autoFefoSale_wacSplitRoundingAndFullClearance_reconcilesDeterministically() = runTest {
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
            val item = createProduct(container, owner, storeId, "SKU-U5-WAC01", "مثال تقريب WAC", trackExpiry = true)

            // Q = 6.0000 (دفعة 1 = 1 وحدة، دفعة 2 = 5 وحدات)، القيمة الإجمالية V = 10.00 => WAC = 1.666667
            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "1", unitCost = null, explicitLineTotalCost = "1.67", batchNumber = "LOT-W1", expiryEpochDay = today + 10, idempotencyKey = "IN-W1", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "5", unitCost = null, explicitLineTotalCost = "8.33", batchNumber = "LOT-W2", expiryEpochDay = today + 20, idempotencyKey = "IN-W2", movementTimestamp = todayTs)

            val beforeSale = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data!!
            assertEquals("6.0000", beforeSale.qtyOnHand.toPlainString())
            assertEquals("10.00", beforeSale.totalCostValue.toPlainString())
            assertEquals("1.666667", beforeSale.avgUnitCost.toPlainString())

            // بيع 2.0000 يتقسم إلى 1.0000 + 1.0000 -> تكلفة السطر الأول 1.67 والثاني 1.67 (المجموع 3.34، المتبقي 6.66)
            val splitSale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-WAC-SPLIT",
                    idempotencyKey = "IDEM-WAC-SPLIT",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2")))
                )
            )
            assertTrue("Split WAC sale failed: $splitSale", splitSale is AppResult.Success)
            val splitData = (splitSale as AppResult.Success).data
            assertEquals(2, splitData.lines.size)
            assertEquals("1.67", splitData.lines[0].lineTotalCostBase?.toPlainString())
            assertEquals("1.67", splitData.lines[1].lineTotalCostBase?.toPlainString())
            assertEquals("3.34", splitData.movement.totalCostValue?.toPlainString())

            val afterSplit = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data!!
            assertEquals("4.0000", afterSplit.qtyOnHand.toPlainString())
            assertEquals("6.66", afterSplit.totalCostValue.toPlainString())
            assertEquals("1.665000", afterSplit.avgUnitCost.toPlainString())

            // تصفير المتبقي (4.0000) -> يمتص المتبقي الدفتري 6.66 بالكامل ويعود V=0.00 و WAC=0.000000
            val clearSale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-WAC-CLEAR",
                    idempotencyKey = "IDEM-WAC-CLEAR",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("4")))
                )
            )
            assertTrue("Clearance sale failed: $clearSale", clearSale is AppResult.Success)
            val clearData = (clearSale as AppResult.Success).data
            assertEquals("6.66", clearData.lines.single().lineTotalCostBase?.toPlainString())
            assertEquals("6.66", clearData.movement.totalCostValue?.toPlainString())

            val afterClear = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data!!
            assertEquals("0.0000", afterClear.qtyOnHand.toPlainString())
            assertEquals("0.00", afterClear.totalCostValue.toPlainString())
            assertEquals("0.000000", afterClear.avgUnitCost.toPlainString())

            val recon = (container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data
            assertTrue("WAC ledger reconciliation must remain consistent after split and clearance", recon.isConsistent)
            assertTrue(recon.discrepancyNotes.isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun idempotency_preGuardRejectsOver4DecimalsAndNonPositiveBeforeKeyLookup_preventsSilentRoundingCollision() = runTest {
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
            val sugar = createProduct(container, owner, storeId, "SKU-U5-IDEM-PREC", "سكر ناعم", trackExpiry = true, allowFractionalQty = true)
            postInboundBatch(container, owner, storeId, wh.warehouseId, sugar, "10.0000", "50.00", batchNumber = "LOT-S1", expiryEpochDay = today + 30, idempotencyKey = "IN-S1", movementTimestamp = todayTs)

            // 1. طلب بدقة تتجاوز 4 منازل (1.00001) يُرفض قبل فحص Idempotency ولا يستهلك المفتاح
            val badPrecisionKey = "IDEM-PREC-BAD"
            val bad1 = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-PREC-1",
                    idempotencyKey = badPrecisionKey,
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(sugar.productId, sugar.baseUnitId, BigDecimal("1.00001")))
                )
            )
            assertTrue(bad1 is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (bad1 as AppResult.Error).code)
            assertNull(db.stockLedgerDao().getMovementByIdempotencyKey(storeId, badPrecisionKey))

            // 2. كمية <= 0 تُرفض قبل Idempotency
            for (badQty in listOf(BigDecimal.ZERO, BigDecimal("-1"))) {
                val res = container.inventoryRepository.postStockMovement(
                    actor = owner,
                    request = PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.SALE_OUT,
                        referenceType = "INV",
                        referenceId = "INV-ZERO-BAD",
                        idempotencyKey = badPrecisionKey,
                        movementTimestamp = todayTs,
                        lines = listOf(StockMovementLineInput(sugar.productId, sugar.baseUnitId, badQty))
                    )
                )
                assertTrue(res is AppResult.Error)
                assertEquals(AppErrorCode.VALIDATION_ERROR, (res as AppResult.Error).code)
            }

            // 3. ترحيل طلب صالح بدقة 1.0000 بمفتاح K
            val validKey = "IDEM-PREC-OK"
            val validReq = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                movementType = StockMovementType.SALE_OUT,
                referenceType = "INV",
                referenceId = "INV-PREC-OK",
                idempotencyKey = validKey,
                movementTimestamp = todayTs,
                lines = listOf(StockMovementLineInput(sugar.productId, sugar.baseUnitId, BigDecimal("1.0000")))
            )
            val posted = container.inventoryRepository.postStockMovement(owner, validReq)
            assertTrue("Valid sale must succeed: $posted", posted is AppResult.Success)
            val postedId = (posted as AppResult.Success).data.movement.movementId

            // 4. إرسال 1.00002 بنفس المفتاح K -> يُرفض فوراً بـ VALIDATION_ERROR ولا يُعامل أبداً كـ Replay للطلب 1.0000
            val collisionAttempt = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = validReq.copy(
                    lines = listOf(StockMovementLineInput(sugar.productId, sugar.baseUnitId, BigDecimal("1.00002")))
                )
            )
            assertTrue("Over-precision retry with same key must fail", collisionAttempt is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (collisionAttempt as AppResult.Error).code)

            // 5. إعادة إرسال صالحة مكافئة (1.0) بنفس المفتاح K -> wasIdempotentReplay == true دون خصم مزدوج
            val validReplay = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = validReq.copy(
                    lines = listOf(StockMovementLineInput(sugar.productId, sugar.baseUnitId, BigDecimal("1.0")))
                )
            )
            assertTrue("Equivalent valid scale replay must succeed: $validReplay", validReplay is AppResult.Success)
            val replayData = (validReplay as AppResult.Success).data
            assertTrue(replayData.wasIdempotentReplay)
            assertEquals(postedId, replayData.movement.movementId)

            // 6. إرسال كمية صالحة مختلفة (2.0000) بنفس المفتاح K -> DUPLICATE_RECORD
            val conflictAttempt = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = validReq.copy(
                    lines = listOf(StockMovementLineInput(sugar.productId, sugar.baseUnitId, BigDecimal("2.0000")))
                )
            )
            assertTrue(conflictAttempt is AppResult.Error)
            assertEquals(AppErrorCode.DUPLICATE_RECORD, (conflictAttempt as AppResult.Error).code)

            // التحقق من خصم 1.0000 فقط
            val bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, sugar.productId) as AppResult.Success).data!!
            assertEquals("9.0000", bal.qtyOnHand.toPlainString())
        } finally {
            db.close()
        }
    }

    @Test
    fun idempotency_optionBNullCollision_separatesNullLiteralAndNullPrefixWithZeroNulLeak() = runTest {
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
            val item = createProduct(container, owner, storeId, "SKU-U5-NULL-OPTB", "ألبان اختبار NULL", trackExpiry = true)

            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "10", "50.00", batchNumber = "LOT-1", expiryEpochDay = today + 10, idempotencyKey = "IN-LOT1", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "10", "50.00", batchNumber = "null", expiryEpochDay = today + 20, idempotencyKey = "IN-LOWER-NULL", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "10", "50.00", batchNumber = "NULL", expiryEpochDay = today + 30, idempotencyKey = "IN-LITERAL-NULL", movementTimestamp = todayTs)

            // 1. Auto-FEFO SALE_OUT بـ batchNumber = null و expiry = null وبمفتاح K1
            val key1 = "IDEM-OPTB-K1"
            val autoReq = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                movementType = StockMovementType.SALE_OUT,
                referenceType = "INV",
                referenceId = "INV-OPTB-1",
                idempotencyKey = key1,
                movementTimestamp = todayTs,
                lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2"), batchNumber = null, expiryDateEpochDay = null))
            )
            val autoPosted = container.inventoryRepository.postStockMovement(owner, autoReq)
            assertTrue("Auto-FEFO null batch must succeed: $autoPosted", autoPosted is AppResult.Success)
            val autoMovementId = (autoPosted as AppResult.Success).data.movement.movementId

            // 2. إعادة الإرسال بـ batchNumber = "NULL" بنفس المفتاح K1 -> DUPLICATE_RECORD (لا تصادم)
            val literalNullConflict = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = autoReq.copy(
                    lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2"), batchNumber = "NULL", expiryDateEpochDay = null))
                )
            )
            assertTrue("batchNumber='NULL' must conflict with batchNumber=null", literalNullConflict is AppResult.Error)
            assertEquals(AppErrorCode.DUPLICATE_RECORD, (literalNullConflict as AppResult.Error).code)

            // 3. إعادة الإرسال بـ batchNumber = " NULL " بنفس المفتاح K1 -> DUPLICATE_RECORD
            val paddedNullConflict = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = autoReq.copy(
                    lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2"), batchNumber = " NULL ", expiryDateEpochDay = null))
                )
            )
            assertTrue("batchNumber=' NULL ' must conflict with batchNumber=null", paddedNullConflict is AppResult.Error)
            assertEquals(AppErrorCode.DUPLICATE_RECORD, (paddedNullConflict as AppResult.Error).code)

            // 4. Replay مطابق لـ batchNumber = null -> wasIdempotentReplay == true
            val replayNull = container.inventoryRepository.postStockMovement(owner, autoReq)
            assertTrue(replayNull is AppResult.Success)
            assertTrue((replayNull as AppResult.Success).data.wasIdempotentReplay)
            assertEquals(autoMovementId, replayNull.data.movement.movementId)

            // 5. التوافق العكسي مع دفعات طبيعية ("LOT-1" و "null") -> Replay ينجح 100%
            val lot1Req = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                movementType = StockMovementType.SALE_OUT,
                referenceType = "INV",
                referenceId = "INV-LOT1",
                idempotencyKey = "IDEM-OPTB-LOT1",
                movementTimestamp = todayTs,
                lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("1"), batchNumber = "LOT-1", expiryDateEpochDay = today + 10))
            )
            val lot1First = container.inventoryRepository.postStockMovement(owner, lot1Req)
            assertTrue(lot1First is AppResult.Success)
            val lot1Replay = container.inventoryRepository.postStockMovement(owner, lot1Req)
            assertTrue(lot1Replay is AppResult.Success && lot1Replay.data.wasIdempotentReplay)

            val lowerNullReq = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                movementType = StockMovementType.SALE_OUT,
                referenceType = "INV",
                referenceId = "INV-LOWER-NULL",
                idempotencyKey = "IDEM-OPTB-LOWERNULL",
                movementTimestamp = todayTs,
                lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("1"), batchNumber = "null", expiryDateEpochDay = today + 20))
            )
            val lowerFirst = container.inventoryRepository.postStockMovement(owner, lowerNullReq)
            assertTrue(lowerFirst is AppResult.Success)
            val lowerReplay = container.inventoryRepository.postStockMovement(owner, lowerNullReq)
            assertTrue(lowerReplay is AppResult.Success && lowerReplay.data.wasIdempotentReplay)

            // 6. تشغيل دفعة باسم حرفي "NULL" (SALE_OUT + EXPIRY_OUT) + تعارض "\u0000NULL" ضد "NULL"
            val literalNullSaleKey = "IDEM-OPTB-LITERAL-SALE"
            val literalNullSaleReq = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                movementType = StockMovementType.SALE_OUT,
                referenceType = "INV",
                referenceId = "INV-LIT-NULL",
                idempotencyKey = literalNullSaleKey,
                movementTimestamp = todayTs,
                lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2"), batchNumber = "NULL", expiryDateEpochDay = today + 30))
            )
            val literalSaleOk = container.inventoryRepository.postStockMovement(owner, literalNullSaleReq)
            assertTrue("Operational SALE_OUT on batch 'NULL' must succeed: $literalSaleOk", literalSaleOk is AppResult.Success)
            val literalSaleMovementId = (literalSaleOk as AppResult.Success).data.movement.movementId

            val literalExpOk = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.EXPIRY_OUT,
                    referenceType = "EXP",
                    referenceId = "EXP-LIT-NULL",
                    idempotencyKey = "IDEM-OPTB-LITERAL-EXP",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("1"), batchNumber = "NULL", expiryDateEpochDay = today + 30))
                )
            )
            assertTrue("Operational EXPIRY_OUT on batch 'NULL' must succeed: $literalExpOk", literalExpOk is AppResult.Success)

            // تعارض "\u0000NULL" ضد "NULL" بنفس المفتاح -> DUPLICATE_RECORD (تشفير حقني بدون تصادم)
            val nulPrefixConflict = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = literalNullSaleReq.copy(
                    lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2"), batchNumber = "\u0000NULL", expiryDateEpochDay = today + 30))
                )
            )
            assertTrue("batchNumber='\\u0000NULL' must conflict with 'NULL'", nulPrefixConflict is AppResult.Error)
            assertEquals(AppErrorCode.DUPLICATE_RECORD, (nulPrefixConflict as AppResult.Error).code)

            // 7. محاكاة سجل تاريخي ما قبل U5 بـ batchNumber = "NULL" محفوظ ببصمته القديمة (بدون هروب \u0000):
            // إعادة إرساله بعد U5 بـ batchNumber = "NULL" ونفس المفتاح التاريخي يجب أن تعيد DUPLICATE_RECORD بشكل آمن
            val histKey = "IDEM-HIST-PRE-U5-NULL"
            val legacyCanonicalPayload = buildString {
                append(storeId).append('|')
                    .append(wh.warehouseId).append('|')
                    .append(StockMovementType.SALE_OUT.name).append('|')
                    .append("INV").append('|')
                    .append("INV-HIST-NULL").append('|')
                    .append("BASE").append('|')
                    .append(todayTs).append('|')
                    .append("").append('|')
                    .append(item.productId).append(':')
                    .append(item.baseUnitId).append(':')
                    .append("1.0000").append(':')
                    .append("NULL").append(':')
                    .append("NULL").append(':')
                    .append("NULL").append(':') // البصمة التاريخية قبل البديل B
                    .append((today + 30).toString()).append(';')
            }
            val legacyHash = PinHasher.sha256Hex(legacyCanonicalPayload)
            db.stockLedgerDao().insertMovement(
                StockMovementEntity(
                    movementId = "STK-HIST-LEGACY-NULL",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT.name,
                    referenceType = "INV",
                    referenceId = "INV-HIST-NULL",
                    idempotencyKey = histKey,
                    requestHash = legacyHash,
                    currencyCode = Currency.YER_NEW.code,
                    sourceCurrencyCode = Currency.YER_NEW.code,
                    exchangeRateId = null,
                    exchangeRateToBase = WacCalculator.ONE_RATE,
                    totalCostValue = BigDecimal("50.00"),
                    notes = "",
                    createdByUserId = owner.userId,
                    createdByName = owner.fullName,
                    movementTimestamp = todayTs,
                    createdAt = todayTs
                )
            )
            val histReplayAttempt = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-HIST-NULL",
                    idempotencyKey = histKey,
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("1"), batchNumber = "NULL", expiryDateEpochDay = today + 30))
                )
            )
            assertTrue("Historical pre-U5 literal 'NULL' replay must fail safely with DUPLICATE_RECORD", histReplayAttempt is AppResult.Error)
            assertEquals(AppErrorCode.DUPLICATE_RECORD, (histReplayAttempt as AppResult.Error).code)

            // 8. إثبات عدم تسرب \u0000 نهائياً إلى product_batches أو stock_movement_lines أو request_hash
            val storedNullBatch = db.stockLedgerDao().getBatch(storeId, wh.warehouseId, item.productId, "NULL", today + 30)
            assertNotNull("Batch named 'NULL' must exist untouched in product_batches", storedNullBatch)
            assertEquals("NULL", storedNullBatch!!.batchNumber)
            assertFalse(storedNullBatch.batchNumber.contains('\u0000'))
            assertEquals("7.0000", storedNullBatch.qtyRemaining.toPlainString()) // 10 - 2 (SALE) - 1 (EXP)

            val storedSaleLines = db.stockLedgerDao().getLinesByMovementId(literalSaleMovementId)
            assertEquals(1, storedSaleLines.size)
            assertEquals("NULL", storedSaleLines.single().batchNumber)
            assertFalse(storedSaleLines.single().batchNumber!!.contains('\u0000'))

            val storedMovement = db.stockLedgerDao().getMovementById(storeId, literalSaleMovementId)!!
            assertTrue(
                "requestHash must be 64 lowercase hex chars",
                Regex("^[0-9a-f]{64}$").matches(storedMovement.requestHash)
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun autoFefoSale_repeatedLinesAndMixedExplicitWithAutoFefo_syncsWorkingBatchesInBothOrders() = runTest {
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
            val item = createProduct(container, owner, storeId, "SKU-U5-MIX", "لبن معلب", trackExpiry = true)

            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "5", "100.00", batchNumber = "LOT-1", expiryEpochDay = today + 10, idempotencyKey = "IN-M1", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "5", "100.00", batchNumber = "LOT-2", expiryEpochDay = today + 20, idempotencyKey = "IN-M2", movementTimestamp = todayTs)

            // 1. سطران تلقائيان لنفس الصنف يستهلكان معاً أكثر من المتاح (6 + 5 = 11 > 10) -> Rollback ذري كامل
            val overflowRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-MIX-OVER",
                    idempotencyKey = "IDEM-MIX-OVER",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("6")),
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("5"))
                    )
                )
            )
            assertTrue(overflowRes is AppResult.Error)
            assertEquals(AppErrorCode.INSUFFICIENT_STOCK, (overflowRes as AppResult.Error).code)
            assertEquals("10.0000", (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data!!.qtyOnHand.toPlainString())

            // 2. سطر صريح على LOT-1 (كمية 3) يليه سطر Auto-FEFO (كمية 4) في نفس الحركة -> يخصم 2 المتبقية من LOT-1 ثم 2 من LOT-2
            val explicitThenAuto = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-EXP-THEN-AUTO",
                    idempotencyKey = "IDEM-EXP-THEN-AUTO",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("3"), batchNumber = "LOT-1", expiryDateEpochDay = today + 10),
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("4"))
                    )
                )
            )
            assertTrue("Explicit then auto-FEFO must succeed: $explicitThenAuto", explicitThenAuto is AppResult.Success)
            val lines1 = (explicitThenAuto as AppResult.Success).data.lines
            assertEquals(3, lines1.size)
            assertEquals("LOT-1", lines1[0].batchNumber)
            assertEquals("-3.0000", lines1[0].baseQtyDelta.toPlainString())
            assertEquals("LOT-1", lines1[1].batchNumber)
            assertEquals("-2.0000", lines1[1].baseQtyDelta.toPlainString())
            assertEquals("LOT-2", lines1[2].batchNumber)
            assertEquals("-2.0000", lines1[2].baseQtyDelta.toPlainString())

            // 3. الآن المتبقي: LOT-1=0, LOT-2=3. نختبر Auto-FEFO (كمية 2) يليه سطر صريح على LOT-2 (كمية 2) -> مجموع 4 > 3 يجب أن يُرفض!
            val autoThenExplicitOverflow = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-AUTO-THEN-EXP-OVER",
                    idempotencyKey = "IDEM-AUTO-THEN-EXP-OVER",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2")),
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2"), batchNumber = "LOT-2", expiryDateEpochDay = today + 20)
                    )
                )
            )
            assertTrue("Auto-FEFO then explicit exceeding remaining must fail", autoThenExplicitOverflow is AppResult.Error)
            assertEquals(AppErrorCode.INSUFFICIENT_STOCK, (autoThenExplicitOverflow as AppResult.Error).code)

            // 4. Auto-FEFO (كمية 2) يليه سطر صريح على LOT-2 (كمية 1) -> ينجح ويصفّر المخزون تماماً
            val autoThenExplicitOk = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-AUTO-THEN-EXP-OK",
                    idempotencyKey = "IDEM-AUTO-THEN-EXP-OK",
                    movementTimestamp = todayTs,
                    lines = listOf(
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2")),
                        StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("1"), batchNumber = "LOT-2", expiryDateEpochDay = today + 20)
                    )
                )
            )
            assertTrue("Auto-FEFO then explicit within remaining must succeed: $autoThenExplicitOk", autoThenExplicitOk is AppResult.Success)
            assertEquals("0.0000", (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data!!.qtyOnHand.toPlainString())
            val recon = (container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data
            assertTrue(recon.isConsistent)
            val consistency = (container.inventoryRepository.checkProductBatchConsistency(owner, storeId, wh.warehouseId, item.productId, today) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.MATCH, consistency.status)
        } finally {
            db.close()
        }
    }

    @Test
    fun autoFefoSale_warehouseAndStoreIsolation_rbacAndCostHidingForCashier() = runTest {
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
            val (storeA, ownerA) = setupStore(container, storeName = "متجر عزل U5 أ", ownerUsername = "owner_u5_a", ownerPin = "1111")
            val (storeB, ownerB) = setupStore(container, storeName = "متجر عزل U5 ب", ownerUsername = "owner_u5_b", ownerPin = "2222")
            val wh1 = container.inventoryRepository.getDefaultWarehouse(storeA)!!
            val wh2 = (container.inventoryRepository.createWarehouse(ownerA, storeA, "W2", "فرع 2", false) as AppResult.Success).data
            val item = createProduct(container, ownerA, storeA, "SKU-U5-ISO", "زيت نباتي", trackExpiry = true)

            // مستودع 1 به 3 وحدات فقط، مستودع 2 به 20 وحدة أقدم صلاحية
            postInboundBatch(container, ownerA, storeA, wh1.warehouseId, item, "3", "100.00", batchNumber = "LOT-W1", expiryEpochDay = today + 20, idempotencyKey = "IN-W1", movementTimestamp = todayTs)
            postInboundBatch(container, ownerA, storeA, wh2.warehouseId, item, "20", "100.00", batchNumber = "LOT-W2-EARLIER", expiryEpochDay = today + 5, idempotencyKey = "IN-W2", movementTimestamp = todayTs)

            val cashier = (container.manageUsersUseCase.createUser(
                storeA, ownerA, CreateUserRequest("كاشير U5", "cashier_u5", UserRole.CASHIER, "3333")
            ) as AppResult.Success).data
            val viewer = (container.manageUsersUseCase.createUser(
                storeA, ownerA, CreateUserRequest("مشاهد U5", "viewer_u5", UserRole.VIEWER, "4444")
            ) as AppResult.Success).data

            // 1. بيع تلقائي في wh1 لكمية 4 يُرفض بـ INSUFFICIENT_STOCK ولا يسحب من wh2 إطلاقاً
            val crossWhAttempt = container.inventoryRepository.postStockMovement(
                actor = cashier,
                request = PostStockMovementRequest(
                    storeId = storeA,
                    warehouseId = wh1.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-ISO-FAIL",
                    idempotencyKey = "IDEM-ISO-FAIL",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("4")))
                )
            )
            assertTrue(crossWhAttempt is AppResult.Error)
            assertEquals(AppErrorCode.INSUFFICIENT_STOCK, (crossWhAttempt as AppResult.Error).code)

            // 2. الكاشير ينجح في Auto-FEFO SALE_OUT في wh1 بكمية 2 مع إخفاء كامل للتكلفة (costsIncluded == false)
            val cashierSale = container.inventoryRepository.postStockMovement(
                actor = cashier,
                request = PostStockMovementRequest(
                    storeId = storeA,
                    warehouseId = wh1.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-CASH-U5",
                    idempotencyKey = "IDEM-CASH-U5",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2")))
                )
            )
            assertTrue("Cashier auto-FEFO sale must succeed: $cashierSale", cashierSale is AppResult.Success)
            val cashierData = (cashierSale as AppResult.Success).data
            assertFalse(cashierData.costsIncluded)
            assertNull(cashierData.movement.totalCostValue)
            assertEquals("LOT-W1", cashierData.lines.single().batchNumber)
            assertNull(cashierData.lines.single().unitCostBase)
            assertNull(cashierData.lines.single().lineTotalCostBase)
            assertNull(cashierData.lines.single().wacAfter)

            // التأكد أن wh2 لم يُمس نهائياً
            val wh2Batch = container.inventoryRepository.observeBatchesForProduct(storeA, wh2.warehouseId, item.productId).first().single()
            assertEquals("20.0000", wh2Batch.qtyRemaining.toPlainString())

            // 3. المشاهد ومالك متجر ب يُرفضان بـ PERMISSION_DENIED
            for (deniedActor in listOf(viewer, ownerB)) {
                val res = container.inventoryRepository.postStockMovement(
                    actor = deniedActor,
                    request = PostStockMovementRequest(
                        storeId = storeA,
                        warehouseId = wh1.warehouseId,
                        movementType = StockMovementType.SALE_OUT,
                        referenceType = "INV",
                        referenceId = "INV-DENIED-${deniedActor.userId}",
                        idempotencyKey = "IDEM-DENIED-${deniedActor.userId}",
                        movementTimestamp = todayTs,
                        lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("1")))
                    )
                )
                assertTrue(res is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (res as AppResult.Error).code)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun u4AndNonSaleOutPreservation_explicitExpiredBlocked_partialBatchBlocked_nonTrackedAndWriteOffsUnchanged() = runTest {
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
            val tracked = createProduct(container, owner, storeId, "SKU-U5-TRK", "لبن متتبع", trackExpiry = true)
            val nonTracked = createProduct(container, owner, storeId, "SKU-U5-NTRK", "ملح غير متتبع", trackExpiry = false)

            postInboundBatch(container, owner, storeId, wh.warehouseId, tracked, "10", "50.00", batchNumber = "LOT-EXP", expiryEpochDay = today - 3, idempotencyKey = "IN-T-EXP", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, tracked, "10", "50.00", batchNumber = "LOT-VAL", expiryEpochDay = today + 20, idempotencyKey = "IN-T-VAL", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, nonTracked, "10", "20.00", batchNumber = null, expiryEpochDay = null, idempotencyKey = "IN-NT", movementTimestamp = todayTs)

            // 1. بيانات دفعة جزئية في SALE_OUT لصنف trackExpiry=true (batchNumber بدون expiry أو العكس) -> VALIDATION_ERROR
            val partial1 = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-PART-1",
                    idempotencyKey = "IDEM-PART-1",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(tracked.productId, tracked.baseUnitId, BigDecimal("1"), batchNumber = "LOT-VAL", expiryDateEpochDay = null))
                )
            )
            assertEquals(AppErrorCode.VALIDATION_ERROR, (partial1 as AppResult.Error).code)

            val partial2 = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-PART-2",
                    idempotencyKey = "IDEM-PART-2",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(tracked.productId, tracked.baseUnitId, BigDecimal("1"), batchNumber = null, expiryDateEpochDay = today + 20))
                )
            )
            assertEquals(AppErrorCode.VALIDATION_ERROR, (partial2 as AppResult.Error).code)

            // 2. SALE_OUT صريح على دفعة منتهية لا يزال محظوراً بـ VALIDATION_ERROR
            val explicitExpired = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-EXP-EXPLICIT",
                    idempotencyKey = "IDEM-EXP-EXPLICIT",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(tracked.productId, tracked.baseUnitId, BigDecimal("1"), batchNumber = "LOT-EXP", expiryDateEpochDay = today - 3))
                )
            )
            assertEquals(AppErrorCode.VALIDATION_ERROR, (explicitExpired as AppResult.Error).code)

            // 3. EXPIRY_OUT / DAMAGE_OUT / ADJUSTMENT_OUT بدون دفعة على tracked تظل تتطلب الدفعة بـ VALIDATION_ERROR ولا تستخدم Auto-FEFO
            for (opType in listOf(StockMovementType.EXPIRY_OUT, StockMovementType.DAMAGE_OUT, StockMovementType.ADJUSTMENT_OUT)) {
                val res = container.inventoryRepository.postStockMovement(
                    actor = owner,
                    request = PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = opType,
                        referenceType = opType.name,
                        referenceId = "REF-${opType.name}",
                        idempotencyKey = "IDEM-NO-BATCH-${opType.name}",
                        movementTimestamp = todayTs,
                        lines = listOf(StockMovementLineInput(tracked.productId, tracked.baseUnitId, BigDecimal("1")))
                    )
                )
                assertTrue("$opType must still require explicit batch on tracked product", res is AppResult.Error)
                assertEquals(AppErrorCode.VALIDATION_ERROR, (res as AppResult.Error).code)
            }

            // 4. EXPIRY_OUT صريح على الدفعة المنتهية يظل يعمل بشكل طبيعي
            val expOutOk = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.EXPIRY_OUT,
                    referenceType = "EXP",
                    referenceId = "EXP-OK",
                    idempotencyKey = "IDEM-EXP-OK",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(tracked.productId, tracked.baseUnitId, BigDecimal("4"), batchNumber = "LOT-EXP", expiryDateEpochDay = today - 3))
                )
            )
            assertTrue(expOutOk is AppResult.Success)

            // 5. trackExpiry = false في SALE_OUT يعمل بدون أي دفعات
            val ntSale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-NT",
                    idempotencyKey = "IDEM-NT",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(nonTracked.productId, nonTracked.baseUnitId, BigDecimal("3")))
                )
            )
            assertTrue(ntSale is AppResult.Success)
            assertNull((ntSale as AppResult.Success).data.lines.single().batchNumber)
        } finally {
            db.close()
        }
    }

    @Test
    fun autoFefoSale_concurrentDispatch_preventsNegativeStockAndOverdraft() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "smart_grocery_u5_conc_${System.currentTimeMillis()}.db"
        context.deleteDatabase(dbName)
        val db = createDiskV3Database(context, dbName)
        val today = 20500L
        val todayTs = epochDayToLocalNoonMillis(today)
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            databaseReopenFactory = { ctx, name -> createDiskV3Database(ctx, name) },
            currentEpochDayProvider = { today }
        )
        try {
            val (storeId, owner) = setupStore(container, ownerUsername = "owner_u5_conc")
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val item = createProduct(container, owner, storeId, "SKU-U5-CONC", "منتج تزامن", trackExpiry = true)

            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "4", "100.00", batchNumber = "LOT-C1", expiryEpochDay = today + 10, idempotencyKey = "IN-C1", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "3", "100.00", batchNumber = "LOT-C2", expiryEpochDay = today + 20, idempotencyKey = "IN-C2", movementTimestamp = todayTs)

            // عمليتان متزامنتان تحاول كل منهما بيع 5 وحدات من أصل 7 متاحة -> يجب أن تنجح واحدة فقط وتفشل الأخرى دون أي رصيد سالب
            val d1 = async(Dispatchers.IO) {
                container.inventoryRepository.postStockMovement(
                    actor = owner,
                    request = PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.SALE_OUT,
                        referenceType = "INV",
                        referenceId = "INV-CONC-1",
                        idempotencyKey = "IDEM-CONC-1",
                        movementTimestamp = todayTs,
                        lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("5")))
                    )
                )
            }
            val d2 = async(Dispatchers.IO) {
                container.inventoryRepository.postStockMovement(
                    actor = owner,
                    request = PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.SALE_OUT,
                        referenceType = "INV",
                        referenceId = "INV-CONC-2",
                        idempotencyKey = "IDEM-CONC-2",
                        movementTimestamp = todayTs,
                        lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("5")))
                    )
                )
            }

            val results = awaitAll(d1, d2)
            val successes = results.filterIsInstance<AppResult.Success<*>>()
            val errors = results.filterIsInstance<AppResult.Error>()
            assertEquals("Exactly one concurrent sale of 5 out of 7 must succeed: $results", 1, successes.size)
            assertEquals("Exactly one concurrent sale must fail: $results", 1, errors.size)
            assertTrue(
                "Failure must be INSUFFICIENT_STOCK or LEDGER_INTEGRITY_ERROR, got ${errors.single().code}",
                errors.single().code in setOf(AppErrorCode.INSUFFICIENT_STOCK, AppErrorCode.LEDGER_INTEGRITY_ERROR)
            )

            val bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data!!
            assertEquals("2.0000", bal.qtyOnHand.toPlainString())
            val recon = (container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data
            assertTrue(recon.isConsistent)
            val consistency = (container.inventoryRepository.checkProductBatchConsistency(owner, storeId, wh.warehouseId, item.productId, today) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.MATCH, consistency.status)
        } finally {
            container.closeDatabase()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun autoFefoSale_v3BackupAndRestoreRoundTrip_preservesSplitLinesBatchesAndReconciliation() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "smart_grocery_u5_backup_${System.currentTimeMillis()}.db"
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
            val (storeId, owner) = setupStore(container, ownerUsername = "owner_u5_bk")
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val item = createProduct(container, owner, storeId, "SKU-U5-BK", "حليب مكثف", trackExpiry = true)

            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "4", "100.00", batchNumber = "LOT-BK1", expiryEpochDay = today + 10, idempotencyKey = "IN-BK1", movementTimestamp = todayTs)
            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "6", "150.00", batchNumber = "LOT-BK2", expiryEpochDay = today + 30, idempotencyKey = "IN-BK2", movementTimestamp = todayTs)

            // بيع 7 تلقائياً (4 من LOT-BK1 + 3 من LOT-BK2) عند WAC = 130.000000 -> تكلفة 520 + 390 = 910، المتبقي Q=3, V=390
            val splitSale = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-BK-SPLIT",
                    idempotencyKey = "IDEM-BK-SPLIT",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("7")))
                )
            )
            assertTrue(splitSale is AppResult.Success)
            val splitMovementId = (splitSale as AppResult.Success).data.movement.movementId

            val exportRes = container.backupRestoreUseCase.prepareExportPayload(storeId, owner)
            assertTrue("Backup export failed: $exportRes", exportRes is AppResult.Success)
            val json = (exportRes as AppResult.Success).data.jsonContent
            assertEquals(3, JSONObject(json).getInt("schemaVersion"))

            val restoreRes = container.backupRestoreUseCase.restoreFromJson(storeId, json, "u5_backup.json", owner)
            assertTrue("Backup restore failed: $restoreRes", restoreRes is AppResult.Success)

            val balAfter = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data!!
            assertEquals("3.0000", balAfter.qtyOnHand.toPlainString())
            assertEquals("390.00", balAfter.totalCostValue.toPlainString())
            assertEquals("130.000000", balAfter.avgUnitCost.toPlainString())

            val ledgerLinesAfter = (container.inventoryRepository.getLedgerLines(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data
            val restoredSplitLines = ledgerLinesAfter.filter { it.movementId == splitMovementId }
            assertEquals(2, restoredSplitLines.size)
            assertEquals("LOT-BK1", restoredSplitLines[0].batchNumber)
            assertEquals("LOT-BK2", restoredSplitLines[1].batchNumber)

            val reconAfter = (container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, item.productId) as AppResult.Success).data
            assertTrue(reconAfter.isConsistent)
            val consistencyAfter = (container.inventoryRepository.checkProductBatchConsistency(owner, storeId, wh.warehouseId, item.productId, today) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.MATCH, consistencyAfter.status)
        } finally {
            container.closeDatabase()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun recoveryUnverifiedGate_blocksAutoFefoSaleOut_withoutMutatingDb() = runTest {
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
            val item = createProduct(container, owner, storeId, "SKU-U5-GATE", "صنف بوابة الاستعادة", trackExpiry = true)
            postInboundBatch(container, owner, storeId, wh.warehouseId, item, "10", "100.00", batchNumber = "LOT-G1", expiryEpochDay = today + 20, idempotencyKey = "IN-G1", movementTimestamp = todayTs)

            holder.markRecoveryUnverified()

            val blocked = gatedRepo.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-GATE-U5",
                    idempotencyKey = "IDEM-GATE-U5",
                    movementTimestamp = todayTs,
                    lines = listOf(StockMovementLineInput(item.productId, item.baseUnitId, BigDecimal("2")))
                )
            )
            assertTrue(blocked is AppResult.Error)
            assertEquals(AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED, (blocked as AppResult.Error).code)
            assertEquals("10.0000", db.stockLedgerDao().getBalance(storeId, wh.warehouseId, item.productId)!!.qtyOnHand.toPlainString())
        } finally {
            holder.closeForShutdown()
            if (db.isOpen) db.close()
        }
    }
}
