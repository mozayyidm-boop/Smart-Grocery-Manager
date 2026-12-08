package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.InventorySchemaTriggers
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.database.StartupVerificationState
import com.example.data.local.entity.ProductBatchEntity
import com.example.data.mapper.toFefoCandidate
import com.example.data.repository.InventoryRepositoryImpl
import com.example.di.AppContainer
import com.example.domain.inventory.FefoAllocator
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase72U3FefoBatchQueryTest {

    private fun createInMemoryV3Database(context: Context): SmartGroceryDatabase =
        Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()

    /**
     * قاعدة بيانات اختبارية مؤقتة بدون مشغّلات فقط لإدخال صفوف فاسدة مُحاكاة (مثل كمية سالبة)
     * قبل إعادة تفعيل جميع المشغّلات عبر [InventorySchemaTriggers.applyAll] وتشغيل التشخيص القرائي.
     */
    private fun createInMemoryV3DatabaseWithoutTriggersForCorruptionTest(context: Context): SmartGroceryDatabase =
        Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    /**
     * قاعدة بيانات اختبارية مؤقتة بدون مشغّلات فقط لإدخال صفوف فاسدة مُحاكاة (مثل كمية سالبة)
     * قبل إعادة تفعيل جميع المشغّلات عبر [InventorySchemaTriggers.applyAll] وتشغيل التشخيص القرائي.
     */
    private fun createInMemoryV3DatabaseWithoutTriggersForCorruptionTest(context: Context): SmartGroceryDatabase =
        Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    private suspend fun setupStore(
        container: AppContainer,
        storeName: String = "بقالة السند U3",
        ownerUsername: String = "owner_u3",
        ownerPin: String = "1234"
    ): Pair<String, UserAccount> {
        val initRes = container.initializeStoreUseCase(
            StoreInitializationRequest(
                storeName = storeName,
                commercialRegistration = "CR-U3-$ownerUsername",
                taxNumber = "TX-U3-$ownerUsername",
                phone = "777100200",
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

    private suspend fun createTrackedProduct(
        container: AppContainer,
        owner: UserAccount,
        storeId: String,
        sku: String,
        name: String,
        trackExpiry: Boolean = true,
        allowFractionalQty: Boolean = true
    ): Product {
        val units = container.inventoryRepository.getUnits(storeId)
        val unit = if (allowFractionalQty) {
            units.first { it.code == "KG" }
        } else {
            units.first { it.code == "PCS" }
        }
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
        idempotencyKey: String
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
        assertTrue("Inbound movement failed: $res", res is AppResult.Success)
    }

    @Test
    fun fefoOrderingAndTieBreakers_daoAndRepositoryMatchFefoAllocatorOrder() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val product = createTrackedProduct(container, owner, storeId, "SKU-FEFO-ORD", "زبادي طازج")
            val today = 20500L

            // إدخال بترتيب عشوائي لاختبار الترتيب الحتمي: expiry ASC ثم batchNumber (حساس للحالة) ثم batchId
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "2", "100", "b-1", 20520L, "ORD-1")
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "2", "100", "B-2", 20520L, "ORD-2")
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "2", "100", "B-10", 20520L, "ORD-3")
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "3", "100", "LOT-EARLY", 20505L, "ORD-4")
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "4", "100", "LOT-LATE", 20600L, "ORD-5")
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "1", "100", "LOT-EXP-B", 20490L, "ORD-6")
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "1", "100", "LOT-EXP-A", 20490L, "ORD-7")

            // فحص DAO مباشرة
            val daoAll = db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, product.productId)
            assertEquals(
                listOf("LOT-EXP-A", "LOT-EXP-B", "LOT-EARLY", "B-10", "B-2", "b-1", "LOT-LATE"),
                daoAll.map { it.batchNumber }
            )
            val daoNonExpired = db.stockLedgerDao()
                .getNonExpiredBatchesForProductFefo(storeId, wh.warehouseId, product.productId, today)
            assertEquals(
                listOf("LOT-EARLY", "B-10", "B-2", "b-1", "LOT-LATE"),
                daoNonExpired.map { it.batchNumber }
            )
            val daoExpired = db.stockLedgerDao()
                .getExpiredBatchesForProductFefo(storeId, wh.warehouseId, product.productId, today)
            assertEquals(listOf("LOT-EXP-A", "LOT-EXP-B"), daoExpired.map { it.batchNumber })

            // فحص Repository
            val repoValid = (container.inventoryRepository.getValidBatchesForProductFefo(
                owner, storeId, wh.warehouseId, product.productId, today
            ) as AppResult.Success).data
            assertEquals(listOf("LOT-EARLY", "B-10", "B-2", "b-1", "LOT-LATE"), repoValid.map { it.batchNumber })

            // فحص التخصيص عبر planFefoAllocation ومطابقته لترتيب FefoAllocator
            val planRes = (container.inventoryRepository.planFefoAllocation(
                owner, storeId, wh.warehouseId, product.productId, BigDecimal("8.0000"), today
            ) as AppResult.Success).data
            assertTrue(planRes is FefoAllocator.Result.Allocated)
            val allocations = (planRes as FefoAllocator.Result.Allocated).allocations
            assertEquals(listOf("LOT-EARLY", "B-10", "B-2", "b-1"), allocations.map { it.batchNumber })
            assertEquals(
                listOf("3.0000", "2.0000", "2.0000", "1.0000"),
                allocations.map { it.qty.toPlainString() }
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun expiryBoundaryAtTodayEpochDay_includesTodayAsValidAndTreatsYesterdayAsExpired() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val product = createTrackedProduct(container, owner, storeId, "SKU-BOUND", "حليب معقم")
            val today = 20500L

            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "5", "100", "LOT-YESTERDAY", today - 1, "BND-1")
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "3", "100", "LOT-TODAY", today, "BND-2")
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "4", "100", "LOT-TOMORROW", today + 1, "BND-3")

            val validDay0 = (container.inventoryRepository.getValidBatchesForProductFefo(
                owner, storeId, wh.warehouseId, product.productId, today
            ) as AppResult.Success).data
            assertEquals(listOf("LOT-TODAY", "LOT-TOMORROW"), validDay0.map { it.batchNumber })

            val expiredDay0 = (container.inventoryRepository.getExpiredBatchesForProduct(
                owner, storeId, wh.warehouseId, product.productId, today
            ) as AppResult.Success).data
            assertEquals(listOf("LOT-YESTERDAY"), expiredDay0.map { it.batchNumber })

            val planDay0 = (container.inventoryRepository.planFefoAllocation(
                owner, storeId, wh.warehouseId, product.productId, BigDecimal("3"), today
            ) as AppResult.Success).data as FefoAllocator.Result.Allocated
            assertEquals(listOf("LOT-TODAY"), planDay0.allocations.map { it.batchNumber })

            // عند تقدم todayEpochDay يوماً واحداً تصبح LOT-TODAY منتهية تلقائياً دون أي اعتماد على ساعة النظام
            val validDay1 = (container.inventoryRepository.getValidBatchesForProductFefo(
                owner, storeId, wh.warehouseId, product.productId, today + 1
            ) as AppResult.Success).data
            assertEquals(listOf("LOT-TOMORROW"), validDay1.map { it.batchNumber })

            val expiredDay1 = (container.inventoryRepository.getExpiredBatchesForProduct(
                owner, storeId, wh.warehouseId, product.productId, today + 1
            ) as AppResult.Success).data
            assertEquals(listOf("LOT-YESTERDAY", "LOT-TODAY"), expiredDay1.map { it.batchNumber })
        } finally {
            db.close()
        }
    }

    @Test
    fun sqliteTextQuantityEdgeCases_zeroExcludedAndSmallestValidUnit0001Included() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val product = createTrackedProduct(container, owner, storeId, "SKU-TEXT-QTY", "بهارات موزونة")
            val today = 20500L
            val now = System.currentTimeMillis()

            // إدراج مباشر لقيم TEXT حرجة: "0.0000" (التي تكون > '0' نصياً في SQLite!) و"0.0001"
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-ZERO-VALID",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = product.productId,
                    batchNumber = "LOT-ZERO-VALID",
                    expiryDateEpochDay = today + 10,
                    qtyRemaining = BigDecimal("0.0000"),
                    createdAt = now,
                    updatedAt = now
                )
            )
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-ZERO-EXP",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = product.productId,
                    batchNumber = "LOT-ZERO-EXP",
                    expiryDateEpochDay = today - 10,
                    qtyRemaining = BigDecimal("0.0000"),
                    createdAt = now,
                    updatedAt = now
                )
            )
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-TINY-0001",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = product.productId,
                    batchNumber = "LOT-TINY-0001",
                    expiryDateEpochDay = today + 20,
                    qtyRemaining = BigDecimal("0.0001"),
                    createdAt = now,
                    updatedAt = now
                )
            )

            // getAll يعيد جميع الدفعات بما فيها الصفرية
            val allBatches = (container.inventoryRepository.getAllBatchesForProductFefo(
                owner, storeId, wh.warehouseId, product.productId
            ) as AppResult.Success).data
            assertEquals(3, allBatches.size)

            // getValid يستبعد 0.0000 ويحتفظ بـ 0.0001 بدقة BigDecimal
            val validBatches = (container.inventoryRepository.getValidBatchesForProductFefo(
                owner, storeId, wh.warehouseId, product.productId, today
            ) as AppResult.Success).data
            assertEquals(listOf("LOT-TINY-0001"), validBatches.map { it.batchNumber })
            assertEquals("0.0001", validBatches.single().qtyRemaining.toPlainString())

            // getExpired يستبعد الدفعة المنتهية الصفرية 0.0000
            val expiredBatches = (container.inventoryRepository.getExpiredBatchesForProduct(
                owner, storeId, wh.warehouseId, product.productId, today
            ) as AppResult.Success).data
            assertTrue(expiredBatches.isEmpty())

            // تخصيص 0.0001 ينجح بدقة
            val planRes = (container.inventoryRepository.planFefoAllocation(
                owner, storeId, wh.warehouseId, product.productId, BigDecimal("0.0001"), today
            ) as AppResult.Success).data
            assertTrue(planRes is FefoAllocator.Result.Allocated)
            val alloc = (planRes as FefoAllocator.Result.Allocated).allocations.single()
            assertEquals("BCH-TINY-0001", alloc.batchId)
            assertEquals("0.0001", alloc.qty.toPlainString())
        } finally {
            db.close()
        }
    }

    @Test
    fun planFefoAllocation_rejectsInvalidBatchPrecisionWithoutRounding() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val product = createTrackedProduct(container, owner, storeId, "SKU-PREC-1", "عسل بلدي")
            val today = 20500L
            val now = System.currentTimeMillis()

            val badBatch = ProductBatchEntity(
                batchId = "BCH-BAD-PREC",
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = product.productId,
                batchNumber = "LOT-BAD-PREC",
                expiryDateEpochDay = today + 30,
                qtyRemaining = BigDecimal("1.00005"),
                createdAt = now,
                updatedAt = now
            )
            // التحقق من أن المحول لا يقرّب القيمة أبداً
            assertEquals("1.00005", badBatch.toFefoCandidate().qtyRemaining.toPlainString())

            db.stockLedgerDao().insertBatch(badBatch)

            val res = container.inventoryRepository.planFefoAllocation(
                owner, storeId, wh.warehouseId, product.productId, BigDecimal("1.0000"), today
            )
            assertTrue("Expected AppResult.Success wrapping detailed FefoAllocator.Result", res is AppResult.Success)
            val fefoResult = (res as AppResult.Success).data
            assertEquals(
                FefoAllocator.Result.InvalidBatchQuantityPrecision(listOf("BCH-BAD-PREC")),
                fefoResult
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun planFefoAllocation_doesNotSkipExpiredOrSubPrecisionBatchesDuringFefoValidation() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val productA = createTrackedProduct(container, owner, storeId, "SKU-EXP-PREC", "عصير تفاح")
            val productB = createTrackedProduct(container, owner, storeId, "SKU-SUB-ZERO", "عصير برتقال")
            val today = 20500L
            val now = System.currentTimeMillis()

            // الحالة أ: دفعة صالحة كافية + دفعة منتهية بدقة فاسدة 0.00005
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-A-GOOD",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = productA.productId,
                    batchNumber = "LOT-GOOD",
                    expiryDateEpochDay = today + 50,
                    qtyRemaining = BigDecimal("10.0000"),
                    createdAt = now,
                    updatedAt = now
                )
            )
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-A-EXPIRED-BAD",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = productA.productId,
                    batchNumber = "LOT-EXP-BAD",
                    expiryDateEpochDay = today - 5,
                    qtyRemaining = BigDecimal("0.00005"),
                    createdAt = now,
                    updatedAt = now
                )
            )

            val resA = (container.inventoryRepository.planFefoAllocation(
                owner, storeId, wh.warehouseId, productA.productId, BigDecimal("5.0000"), today
            ) as AppResult.Success).data
            assertEquals(
                FefoAllocator.Result.InvalidBatchQuantityPrecision(listOf("BCH-A-EXPIRED-BAD")),
                resA
            )

            // الحالة ب: دفعة صالحة كافية + دفعة بدقة 0.00004 (التي لو قُرّبت لصارت صفراً)
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-B-GOOD",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = productB.productId,
                    batchNumber = "LOT-GOOD",
                    expiryDateEpochDay = today + 50,
                    qtyRemaining = BigDecimal("10.0000"),
                    createdAt = now,
                    updatedAt = now
                )
            )
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-B-SUBZERO-BAD",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = productB.productId,
                    batchNumber = "LOT-SUBZERO-BAD",
                    expiryDateEpochDay = today + 5,
                    qtyRemaining = BigDecimal("0.00004"),
                    createdAt = now,
                    updatedAt = now
                )
            )

            val resB = (container.inventoryRepository.planFefoAllocation(
                owner, storeId, wh.warehouseId, productB.productId, BigDecimal("5.0000"), today
            ) as AppResult.Success).data
            assertEquals(
                FefoAllocator.Result.InvalidBatchQuantityPrecision(listOf("BCH-B-SUBZERO-BAD")),
                resB
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun planFefoAllocation_singleAndMultiBatch_isStrictReadOnly() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val product = createTrackedProduct(container, owner, storeId, "SKU-ALLOC", "جبن مثلثات")
            val today = 20500L

            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "2.0000", "100", "LOT-1", today + 5, "AL-1")
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "4.0000", "100", "LOT-2", today + 15, "AL-2")
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "5.0000", "100", "LOT-3", today + 30, "AL-3")

            val linesCountBefore = db.stockLedgerDao().countAllLedgerLines()
            val balanceBefore = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, product.productId)!!

            // تخصيص من دفعة واحدة
            val single = (container.inventoryRepository.planFefoAllocation(
                owner, storeId, wh.warehouseId, product.productId, BigDecimal("1.5000"), today
            ) as AppResult.Success).data as FefoAllocator.Result.Allocated
            assertEquals(1, single.allocations.size)
            assertEquals("LOT-1", single.allocations[0].batchNumber)
            assertEquals("1.5000", single.allocations[0].qty.toPlainString())

            // تخصيص عبر عدة دفعات وفق FEFO
            val multi = (container.inventoryRepository.planFefoAllocation(
                owner, storeId, wh.warehouseId, product.productId, BigDecimal("8.5000"), today
            ) as AppResult.Success).data as FefoAllocator.Result.Allocated
            assertEquals(listOf("LOT-1", "LOT-2", "LOT-3"), multi.allocations.map { it.batchNumber })
            assertEquals(
                listOf("2.0000", "4.0000", "2.5000"),
                multi.allocations.map { it.qty.toPlainString() }
            )

            // تأكيد أن planFefoAllocation قرائية تماماً ولم تغير الدفعات أو الأرصدة أو الدفتر
            assertEquals(linesCountBefore, db.stockLedgerDao().countAllLedgerLines())
            val balanceAfter = db.stockLedgerDao().getBalance(storeId, wh.warehouseId, product.productId)!!
            assertEquals(balanceBefore.qtyOnHand, balanceAfter.qtyOnHand)
            val batchesAfter = db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, product.productId)
            assertEquals(
                listOf("2.0000", "4.0000", "5.0000"),
                batchesAfter.map { it.qtyRemaining.toPlainString() }
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun planFefoAllocation_insufficientValidStockWhenExpiredExists_andInvalidRequestedQty() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val product = createTrackedProduct(container, owner, storeId, "SKU-INSUFF", "قشطة معلبة")
            val today = 20500L

            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "10.0000", "100", "LOT-EXP", today - 2, "INS-1")
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "4.0000", "100", "LOT-OK", today + 20, "INS-2")

            val insuff = (container.inventoryRepository.planFefoAllocation(
                owner, storeId, wh.warehouseId, product.productId, BigDecimal("6.0000"), today
            ) as AppResult.Success).data
            assertEquals(
                FefoAllocator.Result.Insufficient(
                    available = BigDecimal("4.0000"),
                    requested = BigDecimal("6.0000")
                ),
                insuff
            )

            val zeroReq = (container.inventoryRepository.planFefoAllocation(
                owner, storeId, wh.warehouseId, product.productId, BigDecimal.ZERO, today
            ) as AppResult.Success).data
            assertEquals(FefoAllocator.Result.InvalidQty, zeroReq)

            val negReq = (container.inventoryRepository.planFefoAllocation(
                owner, storeId, wh.warehouseId, product.productId, BigDecimal("-2.0000"), today
            ) as AppResult.Success).data
            assertEquals(FefoAllocator.Result.InvalidQty, negReq)
        } finally {
            db.close()
        }
    }

    @Test
    fun storeAndWarehouseIsolation_blocksCrossWarehouseAndCrossStoreAccess() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeA, ownerA) = setupStore(container, storeName = "متجر أ", ownerUsername = "owner_a", ownerPin = "1111")
            val (storeB, ownerB) = setupStore(container, storeName = "متجر ب", ownerUsername = "owner_b", ownerPin = "2222")

            val whA1 = container.inventoryRepository.getDefaultWarehouse(storeA)!!
            val whA2 = (container.inventoryRepository.createWarehouse(
                ownerA, storeA, "SUB2", "مستودع فرعي", isDefault = false
            ) as AppResult.Success).data
            val whB1 = container.inventoryRepository.getDefaultWarehouse(storeB)!!

            val prodA = createTrackedProduct(container, ownerA, storeA, "SKU-ISO", "دقيق فاخر")
            val prodB = createTrackedProduct(container, ownerB, storeB, "SKU-ISO", "دقيق فاخر")
            val today = 20500L

            postInboundBatch(container, ownerA, storeA, whA1.warehouseId, prodA, "5", "100", "A-WH1-LOT", today + 10, "ISO-1")
            postInboundBatch(container, ownerA, storeA, whA2.warehouseId, prodA, "9", "100", "A-WH2-LOT", today + 5, "ISO-2")
            postInboundBatch(container, ownerB, storeB, whB1.warehouseId, prodB, "7", "100", "B-WH1-LOT", today + 3, "ISO-3")

            // عزل المستودعات داخل نفس المتجر
            val aWh1Valid = (container.inventoryRepository.getValidBatchesForProductFefo(
                ownerA, storeA, whA1.warehouseId, prodA.productId, today
            ) as AppResult.Success).data
            assertEquals(listOf("A-WH1-LOT"), aWh1Valid.map { it.batchNumber })

            val aWh2Valid = (container.inventoryRepository.getValidBatchesForProductFefo(
                ownerA, storeA, whA2.warehouseId, prodA.productId, today
            ) as AppResult.Success).data
            assertEquals(listOf("A-WH2-LOT"), aWh2Valid.map { it.batchNumber })

            val aWh1Plan = (container.inventoryRepository.planFefoAllocation(
                ownerA, storeA, whA1.warehouseId, prodA.productId, BigDecimal("6"), today
            ) as AppResult.Success).data
            assertEquals(
                FefoAllocator.Result.Insufficient(BigDecimal("5.0000"), BigDecimal("6.0000")),
                aWh1Plan
            )

            // محاولة مالك متجر أ الوصول لمتجر ب مباشرة -> PERMISSION_DENIED + AuditLog
            val crossStoreValid = container.inventoryRepository.getValidBatchesForProductFefo(
                ownerA, storeB, whB1.warehouseId, prodB.productId, today
            )
            assertTrue(crossStoreValid is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (crossStoreValid as AppResult.Error).code)

            val crossStorePlan = container.inventoryRepository.planFefoAllocation(
                ownerA, storeB, whB1.warehouseId, prodB.productId, BigDecimal("1"), today
            )
            assertTrue(crossStorePlan is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (crossStorePlan as AppResult.Error).code)

            val crossStoreConsistency = container.inventoryRepository.checkProductBatchConsistency(
                ownerA, storeB, whB1.warehouseId, prodB.productId, today
            )
            assertTrue(crossStoreConsistency is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (crossStoreConsistency as AppResult.Error).code)

            // عزل سجل التدقيق العابر للمتاجر:
            // 1. يُمنع منعاً باتاً كتابة أي سجل في متجر B المستهدف من قِبل ownerA
            val storeBLogs = db.auditLogDao().getAllLogsForStore(storeB)
            assertTrue(
                "Cross-store denial must NEVER write any audit log into target store B",
                storeBLogs.none { it.actorUserId == ownerA.userId }
            )

            // 2. يجب تسجيل محاولات الرفض في متجر A (متجر المستدعي) فقط وبوصف عام دون تسريب معرفات متجر B أو المنتج المستهدف
            val storeACrossStoreLogs = db.auditLogDao().getAllLogsForStore(storeA)
                .filter {
                    it.action == AuditAction.PERMISSION_DENIED.name &&
                        it.actorUserId == ownerA.userId &&
                        it.entityId == "CROSS_STORE_ACCESS_ATTEMPT"
                }
            assertTrue(
                "Expected at least 3 cross-store PERMISSION_DENIED logs in caller store A, found ${storeACrossStoreLogs.size}",
                storeACrossStoreLogs.size >= 3
            )
            storeACrossStoreLogs.forEach { log ->
                assertEquals(storeA, log.storeId)
                assertEquals(AuditEntityType.SECURITY.name, log.entityType)
                assertEquals("CROSS_STORE_ACCESS_ATTEMPT", log.entityId)
                assertTrue(log.summary.contains("CROSS_STORE_ACCESS_ATTEMPT"))
                assertFalse("Audit log in store A must not leak target storeId", log.summary.contains(storeB))
                assertFalse("Audit log in store A must not leak target productId", log.summary.contains(prodB.productId))
                assertFalse("Audit log in store A must not leak target warehouseId", log.summary.contains(whB1.warehouseId))
                assertFalse("Audit entityId in store A must not leak target storeId", log.entityId.contains(storeB))
                assertFalse("Audit entityId in store A must not leak target productId", log.entityId.contains(prodB.productId))
            }

            // محاولة تمرير warehouseId أو productId تابع لمتجر ب ضمن storeA -> NOT_FOUND دون تسريب
            val foreignWh = container.inventoryRepository.getValidBatchesForProductFefo(
                ownerA, storeA, whB1.warehouseId, prodA.productId, today
            )
            assertTrue(foreignWh is AppResult.Error)
            assertEquals(AppErrorCode.NOT_FOUND, (foreignWh as AppResult.Error).code)

            val foreignProd = container.inventoryRepository.planFefoAllocation(
                ownerA, storeA, whA1.warehouseId, prodB.productId, BigDecimal("1"), today
            )
            assertTrue(foreignProd is AppResult.Error)
            assertEquals(AppErrorCode.NOT_FOUND, (foreignProd as AppResult.Error).code)
        } finally {
            db.close()
        }
    }

    @Test
    fun rbacAuthorization_rejectsInactiveAndUnauthorizedRolesAndRecordsAuditLogs() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val product = createTrackedProduct(container, owner, storeId, "SKU-RBAC", "زيت زيتون")
            val today = 20500L
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "5", "200", "LOT-RBAC", today + 30, "RBAC-1")

            val viewer = (container.manageUsersUseCase.createUser(
                storeId, owner, CreateUserRequest("مشاهد", "viewer_u3", UserRole.VIEWER, "3333")
            ) as AppResult.Success).data
            val cashier = (container.manageUsersUseCase.createUser(
                storeId, owner, CreateUserRequest("كاشير", "cashier_u3", UserRole.CASHIER, "4444")
            ) as AppResult.Success).data
            val accountant = (container.manageUsersUseCase.createUser(
                storeId, owner, CreateUserRequest("محاسب", "acc_u3", UserRole.ACCOUNTANT, "5555")
            ) as AppResult.Success).data
            val clerk = (container.manageUsersUseCase.createUser(
                storeId, owner, CreateUserRequest("أمين مخزن", "clerk_u3", UserRole.INVENTORY_CLERK, "6666")
            ) as AppResult.Success).data
            val inactiveOwner = owner.copy(isActive = false)

            // 1. المستخدم غير النشط يُرفض في جميع الدوال الخمس
            listOf(
                container.inventoryRepository.getAllBatchesForProductFefo(inactiveOwner, storeId, wh.warehouseId, product.productId),
                container.inventoryRepository.getValidBatchesForProductFefo(inactiveOwner, storeId, wh.warehouseId, product.productId, today),
                container.inventoryRepository.getExpiredBatchesForProduct(inactiveOwner, storeId, wh.warehouseId, product.productId, today),
                container.inventoryRepository.planFefoAllocation(inactiveOwner, storeId, wh.warehouseId, product.productId, BigDecimal.ONE, today),
                container.inventoryRepository.checkProductBatchConsistency(inactiveOwner, storeId, wh.warehouseId, product.productId, today)
            ).forEach { result ->
                assertTrue(result is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (result as AppResult.Error).code)
            }

            // 2. المشاهد (VIEWER) يُرفض في جميع الدوال الخمس
            listOf(
                container.inventoryRepository.getAllBatchesForProductFefo(viewer, storeId, wh.warehouseId, product.productId),
                container.inventoryRepository.getValidBatchesForProductFefo(viewer, storeId, wh.warehouseId, product.productId, today),
                container.inventoryRepository.getExpiredBatchesForProduct(viewer, storeId, wh.warehouseId, product.productId, today),
                container.inventoryRepository.planFefoAllocation(viewer, storeId, wh.warehouseId, product.productId, BigDecimal.ONE, today),
                container.inventoryRepository.checkProductBatchConsistency(viewer, storeId, wh.warehouseId, product.productId, today)
            ).forEach { result ->
                assertTrue(result is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (result as AppResult.Error).code)
            }

            // 3. الكاشير مخول للدفعات السارية وتخطيط FEFO فقط، وممنوع من الفحص التشخيصي والدفعات المنتهية/الكاملة
            assertTrue(
                container.inventoryRepository.getValidBatchesForProductFefo(
                    cashier, storeId, wh.warehouseId, product.productId, today
                ) is AppResult.Success
            )
            assertTrue(
                container.inventoryRepository.planFefoAllocation(
                    cashier, storeId, wh.warehouseId, product.productId, BigDecimal.ONE, today
                ) is AppResult.Success
            )
            assertEquals(
                AppErrorCode.PERMISSION_DENIED,
                (container.inventoryRepository.getAllBatchesForProductFefo(
                    cashier, storeId, wh.warehouseId, product.productId
                ) as AppResult.Error).code
            )
            assertEquals(
                AppErrorCode.PERMISSION_DENIED,
                (container.inventoryRepository.getExpiredBatchesForProduct(
                    cashier, storeId, wh.warehouseId, product.productId, today
                ) as AppResult.Error).code
            )
            assertEquals(
                AppErrorCode.PERMISSION_DENIED,
                (container.inventoryRepository.checkProductBatchConsistency(
                    cashier, storeId, wh.warehouseId, product.productId, today
                ) as AppResult.Error).code
            )

            // 4. المحاسب مخول للاستعراض وفحص الاتساق، وممنوع من تخطيط الصرف التشغيلي
            assertTrue(
                container.inventoryRepository.getAllBatchesForProductFefo(
                    accountant, storeId, wh.warehouseId, product.productId
                ) is AppResult.Success
            )
            assertTrue(
                container.inventoryRepository.checkProductBatchConsistency(
                    accountant, storeId, wh.warehouseId, product.productId, today
                ) is AppResult.Success
            )
            assertEquals(
                AppErrorCode.PERMISSION_DENIED,
                (container.inventoryRepository.planFefoAllocation(
                    accountant, storeId, wh.warehouseId, product.productId, BigDecimal.ONE, today
                ) as AppResult.Error).code
            )

            // 5. أمين المخزن مخول لجميع عمليات الدفعات الخمس
            assertTrue(container.inventoryRepository.getAllBatchesForProductFefo(clerk, storeId, wh.warehouseId, product.productId) is AppResult.Success)
            assertTrue(container.inventoryRepository.getValidBatchesForProductFefo(clerk, storeId, wh.warehouseId, product.productId, today) is AppResult.Success)
            assertTrue(container.inventoryRepository.getExpiredBatchesForProduct(clerk, storeId, wh.warehouseId, product.productId, today) is AppResult.Success)
            assertTrue(container.inventoryRepository.planFefoAllocation(clerk, storeId, wh.warehouseId, product.productId, BigDecimal.ONE, today) is AppResult.Success)
            assertTrue(container.inventoryRepository.checkProductBatchConsistency(clerk, storeId, wh.warehouseId, product.productId, today) is AppResult.Success)

            // التحقق من تسجيل PERMISSION_DENIED في سجل التدقيق
            val deniedLogs = db.auditLogDao().getAllLogsForStore(storeId)
                .filter { it.action == AuditAction.PERMISSION_DENIED.name }
            assertTrue("Expected PERMISSION_DENIED logs for viewer", deniedLogs.any { it.actorUserId == viewer.userId })
            assertTrue("Expected PERMISSION_DENIED logs for cashier", deniedLogs.any { it.actorUserId == cashier.userId })
            assertTrue("Expected PERMISSION_DENIED logs for inactive owner", deniedLogs.any { it.actorUserId == inactiveOwner.userId })
        } finally {
            db.close()
        }
    }

    @Test
    fun recoveryUnverifiedGate_blocksAllFiveU3OperationsWithCriticalRecoveryUnverified() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        val holder = DatabaseHolder(context = context, initialDatabase = db)
        val gatedRepo = InventoryRepositoryImpl(holder)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val product = createTrackedProduct(container, owner, storeId, "SKU-REC", "لبن رائب")
            val today = 20500L
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "5", "100", "LOT-REC", today + 10, "REC-1")

            // تفعيل حالة RECOVERY_UNVERIFIED على DatabaseHolder
            holder.markRecoveryUnverified()
            assertEquals(StartupVerificationState.RECOVERY_UNVERIFIED, holder.startupState.value)

            val results = listOf(
                gatedRepo.getAllBatchesForProductFefo(owner, storeId, wh.warehouseId, product.productId),
                gatedRepo.getValidBatchesForProductFefo(owner, storeId, wh.warehouseId, product.productId, today),
                gatedRepo.getExpiredBatchesForProduct(owner, storeId, wh.warehouseId, product.productId, today),
                gatedRepo.planFefoAllocation(owner, storeId, wh.warehouseId, product.productId, BigDecimal.ONE, today),
                gatedRepo.checkProductBatchConsistency(owner, storeId, wh.warehouseId, product.productId, today)
            )
            results.forEach { result ->
                assertTrue("Expected error under RECOVERY_UNVERIFIED, got $result", result is AppResult.Error)
                assertEquals(
                    AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED,
                    (result as AppResult.Error).code
                )
            }
        } finally {
            holder.closeForShutdown()
            if (db.isOpen) db.close()
        }
    }

    @Test
    fun batchConsistencyCheck_matchesWhenValidPlusExpiredEqualsStockBalance_andEmptyTrackedProduct() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val emptyProduct = createTrackedProduct(container, owner, storeId, "SKU-EMPTY", "تونة معلبة")
            val stockedProduct = createTrackedProduct(container, owner, storeId, "SKU-MATCH", "حليب طازج")
            val today = 20500L

            // صنف متتبّع جديد بلا رصيد وبلا دفعات -> MATCH
            val emptyReport = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, emptyProduct.productId, today
            ) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.MATCH, emptyReport.status)
            assertFalse(emptyReport.isBalanceRowPresent)
            assertEquals(0, BigDecimal.ZERO.compareTo(emptyReport.stockBalanceQtyOnHand))
            assertEquals(0, BigDecimal.ZERO.compareTo(emptyReport.totalBatchesQty))
            assertTrue(emptyReport.discrepancyNotes.isEmpty())

            // صنف متتبّع برصيد 10.0000 موزع بين 4.0000 منتهٍ و6.0000 صالح -> MATCH مع فصل الصالح عن المنتهي
            postInboundBatch(container, owner, storeId, wh.warehouseId, stockedProduct, "4.0000", "100", "LOT-EXP", today - 3, "MAT-1")
            postInboundBatch(container, owner, storeId, wh.warehouseId, stockedProduct, "6.0000", "100", "LOT-VAL", today + 15, "MAT-2")

            val report = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, stockedProduct.productId, today
            ) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.MATCH, report.status)
            assertTrue(report.trackExpiry)
            assertTrue(report.isBalanceRowPresent)
            assertEquals(0, BigDecimal("10.0000").compareTo(report.stockBalanceQtyOnHand))
            assertEquals(0, BigDecimal("10.0000").compareTo(report.totalBatchesQty))
            assertEquals(0, BigDecimal("6.0000").compareTo(report.nonExpiredBatchesQty))
            assertEquals(0, BigDecimal("4.0000").compareTo(report.expiredBatchesQty))
            assertEquals(0, BigDecimal.ZERO.compareTo(report.difference))
            assertEquals(2, report.batchCount)
            assertEquals(1, report.nonExpiredBatchCount)
            assertEquals(1, report.expiredBatchCount)
            assertTrue(report.invalidPrecisionBatchIds.isEmpty())
            assertTrue(report.discrepancyNotes.isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun batchConsistencyCheck_detectsMismatchAndMissingDataWithoutMutatingDatabase() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val mismatchProd = createTrackedProduct(container, owner, storeId, "SKU-MISM", "زبدة طبيعية")
            val missingBatchesProd = createTrackedProduct(container, owner, storeId, "SKU-NOBCH", "جبن شيدر")
            val missingBalanceProd = createTrackedProduct(container, owner, storeId, "SKU-NOBAL", "كريمة طبخ")
            val today = 20500L
            val now = System.currentTimeMillis()

            // 1. MISMATCH: رصيد stock_balances = 10.0000 بينما مجموع الدفعات = 7.0000
            postInboundBatch(container, owner, storeId, wh.warehouseId, mismatchProd, "10.0000", "100", "LOT-DRIFT", today + 20, "MIS-1")
            val driftBatch = db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, mismatchProd.productId).single()
            db.stockLedgerDao().updateBatchQty(driftBatch.batchId, BigDecimal("7.0000"), now + 1)

            val movementsBefore = db.stockLedgerDao().countAllMovements()
            val mismatchReport = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, mismatchProd.productId, today
            ) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.MISMATCH, mismatchReport.status)
            assertEquals(0, BigDecimal("10.0000").compareTo(mismatchReport.stockBalanceQtyOnHand))
            assertEquals(0, BigDecimal("7.0000").compareTo(mismatchReport.totalBatchesQty))
            assertEquals(0, BigDecimal("3.0000").compareTo(mismatchReport.difference))
            assertTrue(mismatchReport.discrepancyNotes.isNotEmpty())
            // تأكيد عدم إصلاح الفرق أو ترحيل أي حركة
            assertEquals(movementsBefore, db.stockLedgerDao().countAllMovements())
            assertEquals(
                "7.0000",
                db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, mismatchProd.productId)
                    .single().qtyRemaining.toPlainString()
            )

            // 2. MISSING_DATA (غياب الدفعات مقابل رصيد دفتري موجب)
            postInboundBatch(container, owner, storeId, wh.warehouseId, missingBatchesProd, "5.0000", "100", "LOT-DEL", today + 20, "MIS-2")
            db.openHelper.writableDatabase.execSQL(
                "DELETE FROM product_batches WHERE product_id = ?",
                arrayOf(missingBatchesProd.productId)
            )
            val missingBatchesReport = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, missingBatchesProd.productId, today
            ) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.MISSING_DATA, missingBatchesReport.status)
            assertEquals(0, BigDecimal("5.0000").compareTo(missingBatchesReport.stockBalanceQtyOnHand))
            assertEquals(0, BigDecimal.ZERO.compareTo(missingBatchesReport.totalBatchesQty))
            assertEquals(0, BigDecimal("5.0000").compareTo(missingBatchesReport.difference))

            // 3. MISSING_DATA (وجود دفعة موجبة دون صف stock_balances)
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-ORPHAN-BAL",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = missingBalanceProd.productId,
                    batchNumber = "LOT-ORPHAN",
                    expiryDateEpochDay = today + 15,
                    qtyRemaining = BigDecimal("5.0000"),
                    createdAt = now,
                    updatedAt = now
                )
            )
            val missingBalReport = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, missingBalanceProd.productId, today
            ) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.MISSING_DATA, missingBalReport.status)
            assertFalse(missingBalReport.isBalanceRowPresent)
            assertEquals(0, BigDecimal("-5.0000").compareTo(missingBalReport.difference))
        } finally {
            db.close()
        }
    }

    @Test
    fun batchConsistencyCheck_detectsInvalidPrecisionWithoutHidingValue() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val product = createTrackedProduct(container, owner, storeId, "SKU-BAD-DIAG", "زعفران")
            val today = 20500L
            val now = System.currentTimeMillis()

            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-5DEC",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = product.productId,
                    batchNumber = "LOT-5DEC",
                    expiryDateEpochDay = today + 10,
                    qtyRemaining = BigDecimal("2.12345"),
                    createdAt = now,
                    updatedAt = now
                )
            )

            val report = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, product.productId, today
            ) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.INVALID_PRECISION, report.status)
            assertEquals(listOf("BCH-5DEC"), report.invalidPrecisionBatchIds)
            assertEquals("2.12345", report.totalBatchesQty.toPlainString())
            assertEquals("2.12345", report.nonExpiredBatchesQty.toPlainString())
            assertTrue(report.discrepancyNotes.isNotEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun nonTrackedProduct_reportsNotTrackedWithoutError_andRejectsFefoPlanning() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val nonTracked = createTrackedProduct(
                container = container,
                owner = owner,
                storeId = storeId,
                sku = "SKU-NOTRACK",
                name = "صابون غسيل",
                trackExpiry = false,
                allowFractionalQty = false
            )
            val today = 20500L

            postInboundBatch(container, owner, storeId, wh.warehouseId, nonTracked, "15", "50", null, null, "NT-1")

            val report = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, nonTracked.productId, today
            ) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.NOT_TRACKED, report.status)
            assertFalse(report.trackExpiry)
            assertTrue(report.isBalanceRowPresent)
            assertEquals(0, BigDecimal("15.0000").compareTo(report.stockBalanceQtyOnHand))
            assertEquals(0, BigDecimal.ZERO.compareTo(report.totalBatchesQty))
            assertEquals(0, report.batchCount)
            assertTrue("Missing batches on non-tracked product must NOT be an error", report.discrepancyNotes.isEmpty())

            val planErr = container.inventoryRepository.planFefoAllocation(
                owner, storeId, wh.warehouseId, nonTracked.productId, BigDecimal.ONE, today
            )
            assertTrue(planErr is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (planErr as AppResult.Error).code)
        } finally {
            db.close()
        }
    }

    @Test
    fun backwardCompatibility_preservesObserveBatchesWacAndVerifyLedgerReconciliation() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val product = createTrackedProduct(container, owner, storeId, "SKU-COMPAT", "شوكولاتة داكنة")
            val today = 20500L

            // ترحيل حركتين وارد (10 @ 100 + 5 @ 130 => Q=15, V=1650.00, WAC=110.000000) ثم صرف 3 من LOT-A
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "10", "100.00", "LOT-A", today + 10, "CMP-1")
            postInboundBatch(container, owner, storeId, wh.warehouseId, product, "5", "130.00", "LOT-B", today + 40, "CMP-2")

            val outRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-CMP-1",
                    idempotencyKey = "CMP-3",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = product.productId,
                            inputUnitId = product.baseUnitId,
                            inputQty = BigDecimal("3"),
                            batchNumber = "LOT-A",
                            expiryDateEpochDay = today + 10
                        )
                    )
                )
            )
            assertTrue("Outbound failed: $outRes", outRes is AppResult.Success)

            // تشغيل الدالة القديمة observeBatchesForProduct
            val legacyObserved = container.inventoryRepository
                .observeBatchesForProduct(storeId, wh.warehouseId, product.productId)
                .first()
            assertEquals(listOf("LOT-A", "LOT-B"), legacyObserved.map { it.batchNumber })

            // تشغيل جميع دوال U3 القرائية
            assertTrue(container.inventoryRepository.getAllBatchesForProductFefo(owner, storeId, wh.warehouseId, product.productId) is AppResult.Success)
            assertTrue(container.inventoryRepository.getValidBatchesForProductFefo(owner, storeId, wh.warehouseId, product.productId, today) is AppResult.Success)
            assertTrue(container.inventoryRepository.getExpiredBatchesForProduct(owner, storeId, wh.warehouseId, product.productId, today) is AppResult.Success)
            assertTrue(container.inventoryRepository.planFefoAllocation(owner, storeId, wh.warehouseId, product.productId, BigDecimal("9"), today) is AppResult.Success)
            val consistency = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, product.productId, today
            ) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.MATCH, consistency.status)

            // التحقق من بقاء WAC وverifyLedgerReconciliation دون أي أثر جانبي
            val balance = (container.inventoryRepository.getStockBalance(
                owner, storeId, wh.warehouseId, product.productId
            ) as AppResult.Success).data
            assertNotNull(balance)
            assertEquals("12.0000", balance!!.qtyOnHand.toPlainString())
            assertEquals("1320.00", balance.totalCostValue.toPlainString())
            assertEquals("110.000000", balance.avgUnitCost.toPlainString())
            assertEquals(3L, balance.lastLedgerSeq)

            val recon = (container.inventoryRepository.verifyLedgerReconciliation(
                owner, storeId, wh.warehouseId, product.productId
            ) as AppResult.Success).data
            assertTrue("Ledger reconciliation must remain consistent", recon.isConsistent)
            assertTrue(recon.discrepancyNotes.isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun nonTrackedProductWithPositiveBatches_reportsUnexpectedBatchDataWithoutMutating() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val nonTracked = createTrackedProduct(
                container = container,
                owner = owner,
                storeId = storeId,
                sku = "SKU-NT-POS",
                name = "مسحوق تنظيف",
                trackExpiry = false,
                allowFractionalQty = true
            )
            val today = 20500L
            val now = System.currentTimeMillis()

            postInboundBatch(container, owner, storeId, wh.warehouseId, nonTracked, "10.0000", "40", null, null, "NT-POS-1")

            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-NT-POS-1",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = nonTracked.productId,
                    batchNumber = "LOT-NT-1",
                    expiryDateEpochDay = today + 15,
                    qtyRemaining = BigDecimal("3.5000"),
                    createdAt = now,
                    updatedAt = now
                )
            )
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-NT-POS-2",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = nonTracked.productId,
                    batchNumber = "LOT-NT-2",
                    expiryDateEpochDay = today - 2,
                    qtyRemaining = BigDecimal("1.5000"),
                    createdAt = now,
                    updatedAt = now
                )
            )

            val movementsBefore = db.stockLedgerDao().countAllMovements()
            val report = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, nonTracked.productId, today
            ) as AppResult.Success).data

            assertEquals(BatchConsistencyStatus.UNEXPECTED_BATCH_DATA, report.status)
            assertFalse(report.trackExpiry)
            assertTrue(report.isBalanceRowPresent)
            assertEquals(2, report.batchCount)
            assertEquals(1, report.nonExpiredBatchCount)
            assertEquals(1, report.expiredBatchCount)
            assertEquals("10.0000", report.stockBalanceQtyOnHand.toPlainString())
            assertEquals("5.0000", report.totalBatchesQty.toPlainString())
            assertEquals("3.5000", report.nonExpiredBatchesQty.toPlainString())
            assertEquals("1.5000", report.expiredBatchesQty.toPlainString())
            assertEquals("5.0000", report.difference.toPlainString())
            assertTrue(report.invalidPrecisionBatchIds.isEmpty())
            assertTrue(report.negativeBatchIds.isEmpty())
            assertTrue("Expected diagnostic note for unexpected batches", report.discrepancyNotes.isNotEmpty())
            assertTrue(report.discrepancyNotes.any { it.contains("2") && it.contains("5.0000") })
            assertTrue(report.discrepancyNotes.any { it.contains("BCH-NT-POS-1") && it.contains("BCH-NT-POS-2") })

            // تأكيد عدم تعديل أو حذف الدفعات أو ترحيل أي حركة
            assertEquals(movementsBefore, db.stockLedgerDao().countAllMovements())
            val batchesAfter = db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, nonTracked.productId)
            assertEquals(2, batchesAfter.size)
        } finally {
            db.close()
        }
    }

    @Test
    fun nonTrackedProductWithZeroBatches_reportsUnexpectedBatchDataAndSurfacesZeroBatchesInNotes() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val nonTracked = createTrackedProduct(
                container = container,
                owner = owner,
                storeId = storeId,
                sku = "SKU-NT-ZERO",
                name = "مناديل ورقية",
                trackExpiry = false,
                allowFractionalQty = false
            )
            val today = 20500L
            val now = System.currentTimeMillis()

            postInboundBatch(container, owner, storeId, wh.warehouseId, nonTracked, "8", "15", null, null, "NT-ZERO-1")
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-NT-ZERO-1",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = nonTracked.productId,
                    batchNumber = "LOT-NT-ZERO",
                    expiryDateEpochDay = today + 30,
                    qtyRemaining = BigDecimal("0.0000"),
                    createdAt = now,
                    updatedAt = now
                )
            )

            val movementsBefore = db.stockLedgerDao().countAllMovements()
            val report = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, nonTracked.productId, today
            ) as AppResult.Success).data

            assertEquals(BatchConsistencyStatus.UNEXPECTED_BATCH_DATA, report.status)
            assertFalse(report.trackExpiry)
            assertEquals(1, report.batchCount)
            assertEquals(0, BigDecimal.ZERO.compareTo(report.totalBatchesQty))
            assertTrue(report.invalidPrecisionBatchIds.isEmpty())
            assertTrue(report.negativeBatchIds.isEmpty())
            assertTrue(
                "Zero-quantity unexpected batch must be explicitly surfaced in discrepancyNotes",
                report.discrepancyNotes.any { it.contains("صفرية") && it.contains("BCH-NT-ZERO-1") }
            )

            // تأكيد عدم حذف الدفعة الصفرية أو ترحيل أي حركة
            assertEquals(movementsBefore, db.stockLedgerDao().countAllMovements())
            assertEquals(
                1,
                db.stockLedgerDao().getBatchesForProductFefo(storeId, wh.warehouseId, nonTracked.productId).size
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun batchConsistencyCheck_detectsNegativeQuantityWithValidPrecisionAsNegativeQuantity() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3DatabaseWithoutTriggersForCorruptionTest(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val batchNegProd = createTrackedProduct(container, owner, storeId, "SKU-NEG-BCH", "تمر فاخر")
            val balanceNegProd = createTrackedProduct(container, owner, storeId, "SKU-NEG-BAL", "زيت نباتي")
            val today = 20500L
            val now = System.currentTimeMillis()

            // محاكاة دفعة بكمية سالبة ذات دقة صحيحة (-2.0000)
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-NEG-VALID-PREC",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = batchNegProd.productId,
                    batchNumber = "LOT-NEG-OKPREC",
                    expiryDateEpochDay = today + 20,
                    qtyRemaining = BigDecimal("-2.0000"),
                    createdAt = now,
                    updatedAt = now
                )
            )

            // محاكاة رصيد دفتري سالب ذي دقة صحيحة (-3.0000)
            postInboundBatch(container, owner, storeId, wh.warehouseId, balanceNegProd, "5.0000", "80", "LOT-POS", today + 25, "NEG-BAL-1")
            db.openHelper.writableDatabase.execSQL(
                "UPDATE stock_balances SET qty_on_hand = ? WHERE store_id = ? AND warehouse_id = ? AND product_id = ?",
                arrayOf("-3.0000", storeId, wh.warehouseId, balanceNegProd.productId)
            )

            // إعادة تفعيل جميع مشغّلات الحماية قبل تشغيل التشخيص القرائي
            InventorySchemaTriggers.applyAll(db.openHelper.writableDatabase)

            val batchNegReport = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, batchNegProd.productId, today
            ) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.NEGATIVE_QUANTITY, batchNegReport.status)
            assertTrue("Valid 4-decimal negative qty must NOT be classified as invalid precision", batchNegReport.invalidPrecisionBatchIds.isEmpty())
            assertEquals(listOf("BCH-NEG-VALID-PREC"), batchNegReport.negativeBatchIds)
            assertEquals("-2.0000", batchNegReport.totalBatchesQty.toPlainString())
            assertEquals("-2.0000", batchNegReport.nonExpiredBatchesQty.toPlainString())
            assertEquals("2.0000", batchNegReport.difference.toPlainString())
            assertTrue(batchNegReport.discrepancyNotes.any { it.contains("BCH-NEG-VALID-PREC") })

            val balanceNegReport = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, balanceNegProd.productId, today
            ) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.NEGATIVE_QUANTITY, balanceNegReport.status)
            assertTrue(balanceNegReport.invalidPrecisionBatchIds.isEmpty())
            assertTrue(balanceNegReport.negativeBatchIds.isEmpty())
            assertEquals("-3.0000", balanceNegReport.stockBalanceQtyOnHand.toPlainString())
            assertTrue(balanceNegReport.discrepancyNotes.any { it.contains("-3.0000") })
        } finally {
            db.close()
        }
    }

    @Test
    fun batchConsistencyCheck_combinesInvalidPrecisionAndNegativeQuantityWithPrecisionPriority() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3DatabaseWithoutTriggersForCorruptionTest(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val splitProd = createTrackedProduct(container, owner, storeId, "SKU-COMB-1", "قهوة عربية")
            val singleBothProd = createTrackedProduct(container, owner, storeId, "SKU-COMB-2", "هيل مطحون")
            val today = 20500L
            val now = System.currentTimeMillis()

            // الحالة 1: دفعة سالبة بدقة صحيحة (-2.0000) + دفعة موجبة بدقة 5 خانات (1.12345)
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-COMB-NEG",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = splitProd.productId,
                    batchNumber = "LOT-COMB-NEG",
                    expiryDateEpochDay = today + 10,
                    qtyRemaining = BigDecimal("-2.0000"),
                    createdAt = now,
                    updatedAt = now
                )
            )
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-COMB-5DEC",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = splitProd.productId,
                    batchNumber = "LOT-COMB-5DEC",
                    expiryDateEpochDay = today + 20,
                    qtyRemaining = BigDecimal("1.12345"),
                    createdAt = now,
                    updatedAt = now
                )
            )

            // الحالة 2: دفعة واحدة سالبة وتتجاوز 4 خانات عشرية معاً (-2.12345)
            db.stockLedgerDao().insertBatch(
                ProductBatchEntity(
                    batchId = "BCH-BOTH-BAD",
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    productId = singleBothProd.productId,
                    batchNumber = "LOT-BOTH-BAD",
                    expiryDateEpochDay = today + 15,
                    qtyRemaining = BigDecimal("-2.12345"),
                    createdAt = now,
                    updatedAt = now
                )
            )

            InventorySchemaTriggers.applyAll(db.openHelper.writableDatabase)

            val splitReport = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, splitProd.productId, today
            ) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.INVALID_PRECISION, splitReport.status)
            assertEquals(listOf("BCH-COMB-5DEC"), splitReport.invalidPrecisionBatchIds)
            assertEquals(listOf("BCH-COMB-NEG"), splitReport.negativeBatchIds)
            assertEquals("-0.87655", splitReport.totalBatchesQty.toPlainString())
            assertTrue(splitReport.discrepancyNotes.any { it.contains("BCH-COMB-5DEC") })
            assertTrue(splitReport.discrepancyNotes.any { it.contains("BCH-COMB-NEG") })

            val singleBothReport = (container.inventoryRepository.checkProductBatchConsistency(
                owner, storeId, wh.warehouseId, singleBothProd.productId, today
            ) as AppResult.Success).data
            assertEquals(BatchConsistencyStatus.INVALID_PRECISION, singleBothReport.status)
            assertEquals(listOf("BCH-BOTH-BAD"), singleBothReport.invalidPrecisionBatchIds)
            assertEquals(listOf("BCH-BOTH-BAD"), singleBothReport.negativeBatchIds)
            assertEquals("-2.12345", singleBothReport.totalBatchesQty.toPlainString())
            assertTrue(singleBothReport.discrepancyNotes.any { it.contains("تتجاوز 4 خانات") && it.contains("BCH-BOTH-BAD") })
            assertTrue(singleBothReport.discrepancyNotes.any { it.contains("سالبة") && it.contains("BCH-BOTH-BAD") })
        } finally {
            db.close()
        }
    }

    @Test
    fun crossStoreAuditIsolation_blocksLegacyInventoryMutationsAndStillDeniesWhenAuditInsertFails() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        val holder = DatabaseHolder(context = context, initialDatabase = db)
        val gatedRepo = InventoryRepositoryImpl(holder)
        try {
            val (storeA, ownerA) = setupStore(container, storeName = "متجر عزل أ", ownerUsername = "iso_a", ownerPin = "1111")
            val (storeB, ownerB) = setupStore(container, storeName = "متجر عزل ب", ownerUsername = "iso_b", ownerPin = "2222")
            val whB = container.inventoryRepository.getDefaultWarehouse(storeB)!!
            val prodB = createTrackedProduct(container, ownerB, storeB, "SKU-LEG-B", "مكرونة")
            val pcsB = container.inventoryRepository.getUnits(storeB).first { it.code == "PCS" }
            val today = 20500L

            // 1. جميع المسارات القديمة في InventoryRepositoryImpl ترفض الوصول العابر للمتاجر
            val legacyDenials = listOf(
                container.inventoryRepository.createWarehouse(ownerA, storeB, "XWH", "مستودع دخيل", false),
                container.inventoryRepository.createCategory(ownerA, storeB, "تصنيف دخيل"),
                container.inventoryRepository.createUnit(ownerA, storeB, "XUN", "وحدة دخيلة", false),
                container.inventoryRepository.createProduct(
                    ownerA,
                    CreateProductRequest(
                        storeId = storeB,
                        sku = "SKU-INTRUDER",
                        name = "صنف دخيل",
                        baseUnitId = pcsB.unitId,
                        defaultSalePrice = BigDecimal("10.00")
                    )
                ),
                container.inventoryRepository.archiveProduct(ownerA, storeB, prodB.productId)
            )
            legacyDenials.forEach { res ->
                assertTrue("Expected cross-store denial, got $res", res is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (res as AppResult.Error).code)
            }

            // التأكد من عدم تأثر بيانات متجر B وعدم تلويث سجل التدقيق الخاص به
            val prodBAfter = container.inventoryRepository.getProductById(storeB, prodB.productId)
            assertNotNull(prodBAfter)
            assertFalse("Target store B product must remain unarchived", prodBAfter!!.isArchived)
            val storeBLogs = db.auditLogDao().getAllLogsForStore(storeB)
            assertTrue("Target store B must have zero audit entries from ownerA", storeBLogs.none { it.actorUserId == ownerA.userId })

            // التأكد من توثيق المحاولات في متجر A فقط دون تسريب معرف متجر B أو المنتج المستهدف
            val storeADenials = db.auditLogDao().getAllLogsForStore(storeA)
                .filter {
                    it.action == AuditAction.PERMISSION_DENIED.name &&
                        it.actorUserId == ownerA.userId &&
                        it.entityId == "CROSS_STORE_ACCESS_ATTEMPT"
                }
            assertTrue("Expected at least 5 sanitized cross-store logs in store A", storeADenials.size >= 5)
            storeADenials.forEach { log ->
                assertFalse(log.summary.contains(storeB))
                assertFalse(log.summary.contains(prodB.productId))
            }

            // 2. إذا فشل إدراج سجل التدقيق (مثلاً actor.storeId غير موجود -> فشل ForeignKey)، تظل النتيجة PERMISSION_DENIED دون تسريب بيانات
            val ghostActor = ownerA.copy(storeId = "STR-NON-EXISTENT-FOR-FK-FAILURE")
            val ghostRes = container.inventoryRepository.getValidBatchesForProductFefo(
                ghostActor, storeB, whB.warehouseId, prodB.productId, today
            )
            assertTrue(ghostRes is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (ghostRes as AppResult.Error).code)
            assertTrue(
                "Failed cross-store audit write must not pollute store B",
                db.auditLogDao().getAllLogsForStore(storeB).none { it.actorUserId == ghostActor.userId }
            )

            // 3. حتى عند فشل قاعدة البيانات بسبب RECOVERY_UNVERIFIED، محاولة غير مصرح بها تظل PERMISSION_DENIED ولا تسمح بالوصول
            holder.markRecoveryUnverified()
            val deniedUnderRecovery = gatedRepo.getValidBatchesForProductFefo(
                ownerA, storeB, whB.warehouseId, prodB.productId, today
            )
            assertTrue(deniedUnderRecovery is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (deniedUnderRecovery as AppResult.Error).code)
        } finally {
            holder.closeForShutdown()
            if (db.isOpen) db.close()
        }
    }
}
