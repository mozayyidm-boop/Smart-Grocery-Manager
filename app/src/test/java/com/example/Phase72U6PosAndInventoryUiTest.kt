package com.example

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.feedback.FeedbackManager
import com.example.core.money.Money
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.util.ArabicFormatters
import com.example.data.local.database.SmartGroceryDatabase
import com.example.di.AppContainer
import com.example.domain.inventory.FefoAllocator
import com.example.domain.model.AuditAction
import com.example.domain.model.Currency
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.PostedStockMovementResult
import com.example.domain.model.Product
import com.example.domain.model.StockMovementLineInput
import com.example.domain.model.StockMovementType
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.model.Warehouse
import com.example.domain.repository.AdditionalUnitConversionInput
import com.example.domain.repository.CreateProductRequest
import com.example.domain.repository.InventoryRepository
import com.example.domain.usecase.CreateUserRequest
import com.example.domain.usecase.StoreInitializationRequest
import com.example.ui.screens.inventory.InventoryProductBatchDetailState
import com.example.ui.screens.inventory.InventoryScreenContent
import com.example.ui.screens.inventory.InventorySessionScopeKey
import com.example.ui.screens.inventory.InventoryStockRow
import com.example.ui.screens.inventory.InventoryUiState
import com.example.ui.screens.inventory.InventoryViewModel
import com.example.ui.screens.pos.PosCartLine
import com.example.ui.screens.pos.PosCatalogProductItem
import com.example.ui.screens.pos.PosDispatchedLineItem
import com.example.ui.screens.pos.PosFefoPreviewState
import com.example.ui.screens.pos.PosSaleDispatchSummary
import com.example.ui.screens.pos.PosScreenContent
import com.example.ui.screens.pos.PosSessionScopeKey
import com.example.ui.screens.pos.PosUiState
import com.example.ui.screens.pos.PosUnitOption
import com.example.ui.screens.pos.PosViewModel
import com.example.ui.screens.pos.computeCartFingerprint
import com.example.ui.theme.SmartGroceryTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicInteger

// =============================================================================
// الفئة 1: اختبارات ViewModel + Room الفعلية (بدون createComposeRule لعزل المنطق)
// =============================================================================
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase72U6PosAndInventoryViewModelTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixedTodayEpochDay: Long = 20_500L
    private val fixedTodayNoonMillis: Long = fixedTodayEpochDay * 86_400_000L + 43_200_000L

    @Before
    fun setUpMainDispatcher() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun tearDownMainDispatcher() {
        Dispatchers.resetMain()
    }

    private data class U6TestEnv(
        val db: SmartGroceryDatabase,
        val container: AppContainer,
        val recoveryFlow: MutableStateFlow<Boolean>,
        val storeId: String,
        val owner: UserAccount,
        val defaultWarehouseId: String,
        val secondaryWarehouseId: String,
        val pcsUnitId: String,
        val cartonUnitId: String,
        val trackedProduct: Product,
        val untrackedProduct: Product
    )

    private suspend fun createSeededEnv(): U6TestEnv {
        val db = Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()
        val container = AppContainer(
            context = context,
            databaseOverride = db,
            currentEpochDayProvider = { fixedTodayEpochDay }
        )
        val initRes = container.initializeStoreUseCase(
            StoreInitializationRequest(
                storeName = "بقالة الاختبار U6",
                commercialRegistration = "CR-U6",
                taxNumber = "300999888",
                phone = "0500000000",
                address = "الرياض",
                currency = Currency.SAR,
                openingCapitalInput = "100000.00",
                defaultTaxRateInput = "5.00",
                ownerFullName = "المالك الرئيسي",
                ownerUsername = "owner_u6",
                ownerPin = "1234"
            )
        ) as AppResult.Success
        val storeId = initRes.data.storeId
        val owner = container.userRepository.getActiveUser(storeId)!!

        val defaultWh = container.inventoryRepository.getWarehouses(storeId)
            .first { it.isDefault }

        val secondaryWh = (container.inventoryRepository.createWarehouse(
            actor = owner,
            storeId = storeId,
            code = "WH-BR2",
            name = "مستودع الفرع الثاني",
            isDefault = false
        ) as AppResult.Success).data

        val existingUnits = container.inventoryRepository.getUnits(storeId)
        val pcs = existingUnits.firstOrNull { it.code == "PCS" }
            ?: (container.inventoryRepository.createUnit(
                actor = owner,
                storeId = storeId,
                code = "PCS",
                nameAr = "حبة",
                allowFractionalQty = false
            ) as AppResult.Success).data

        val ctn = existingUnits.firstOrNull { it.code == "CTN" }
            ?: (container.inventoryRepository.createUnit(
                actor = owner,
                storeId = storeId,
                code = "CTN",
                nameAr = "كرتون",
                allowFractionalQty = false
            ) as AppResult.Success).data

        val trackedProduct = (container.inventoryRepository.createProduct(
            actor = owner,
            request = CreateProductRequest(
                storeId = storeId,
                sku = "MILK-01",
                name = "حليب طازج 1 لتر",
                baseUnitId = pcs.unitId,
                defaultSalePrice = BigDecimal("10.00"),
                taxRatePercent = BigDecimal("15.00"),
                minStockLevel = BigDecimal("2"),
                trackExpiry = true,
                allowFractionalQty = false,
                additionalConversions = listOf(
                    AdditionalUnitConversionInput(
                        unitId = ctn.unitId,
                        factorToBase = BigDecimal("6"),
                        salePrice = BigDecimal("55.00")
                    )
                )
            )
        ) as AppResult.Success).data

        val untrackedProduct = (container.inventoryRepository.createProduct(
            actor = owner,
            request = CreateProductRequest(
                storeId = storeId,
                sku = "NAPKIN-01",
                name = "مناديل ورقية",
                baseUnitId = pcs.unitId,
                defaultSalePrice = BigDecimal("8.00"),
                taxRatePercent = null, // يرث Store.defaultTaxRatePercent = 5.00%
                minStockLevel = BigDecimal("3"),
                trackExpiry = false,
                allowFractionalQty = false
            )
        ) as AppResult.Success).data

        // توريد 3 دفعات للصنف المتتبع: منتهية + قريبة الانتهاء + بعيدة الانتهاء
        val purchaseRes = container.inventoryRepository.postStockMovement(
            actor = owner,
            request = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = defaultWh.warehouseId,
                movementType = StockMovementType.PURCHASE_IN,
                referenceType = "PUR",
                referenceId = "PUR-INIT-1",
                idempotencyKey = "seed-pur-1",
                lines = listOf(
                    StockMovementLineInput(
                        productId = trackedProduct.productId,
                        inputUnitId = pcs.unitId,
                        inputQty = BigDecimal("10"),
                        inputUnitCostInSourceCurrency = BigDecimal("6.00"),
                        batchNumber = "B-EXPIRED",
                        expiryDateEpochDay = fixedTodayEpochDay - 2L
                    ),
                    StockMovementLineInput(
                        productId = trackedProduct.productId,
                        inputUnitId = pcs.unitId,
                        inputQty = BigDecimal("3"),
                        inputUnitCostInSourceCurrency = BigDecimal("6.00"),
                        batchNumber = "B-EARLY",
                        expiryDateEpochDay = fixedTodayEpochDay + 5L
                    ),
                    StockMovementLineInput(
                        productId = trackedProduct.productId,
                        inputUnitId = pcs.unitId,
                        inputQty = BigDecimal("5"),
                        inputUnitCostInSourceCurrency = BigDecimal("6.00"),
                        batchNumber = "B-LATE",
                        expiryDateEpochDay = fixedTodayEpochDay + 30L
                    ),
                    StockMovementLineInput(
                        productId = untrackedProduct.productId,
                        inputUnitId = pcs.unitId,
                        inputQty = BigDecimal("10"),
                        inputUnitCostInSourceCurrency = BigDecimal("4.00")
                    )
                )
            )
        )
        assertTrue("Seed purchase must succeed: $purchaseRes", purchaseRes is AppResult.Success)

        return U6TestEnv(
            db = db,
            container = container,
            recoveryFlow = MutableStateFlow(false),
            storeId = storeId,
            owner = owner,
            defaultWarehouseId = defaultWh.warehouseId,
            secondaryWarehouseId = secondaryWh.warehouseId,
            pcsUnitId = pcs.unitId,
            cartonUnitId = ctn.unitId,
            trackedProduct = trackedProduct,
            untrackedProduct = untrackedProduct
        )
    }

    private fun <T : ViewModel> createVm(store: ViewModelStore, modelClass: Class<T>, creator: () -> T): T =
        ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = creator() as VM
            }
        )[modelClass]

    // -------------------------------------------------------------------------
    // U6-VM-01: FEFO Preview Fail-Closed (6 حالات حظر + السماح فقط عند Ready / NotTracked + تجميع السطور المكررة)
    // -------------------------------------------------------------------------
    @Test
    fun u6Vm01_fefoPreviewFailClosed_blocksSubmitForAllNonReadyStatesAndAggregatesDuplicateLines() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        try {
            val baseUnit = PosUnitOption(env.pcsUnitId, "حبة", BigDecimal.ONE, BigDecimal("10.00"), true, false)
            val trackedLine = PosCartLine("L1", env.trackedProduct, listOf(baseUnit), baseUnit, "2", BigDecimal("2"), null)
            val untrackedLine = PosCartLine("L2", env.untrackedProduct, listOf(baseUnit), baseUnit, "1", BigDecimal("1"), null)

            fun stateWithPreview(
                lines: List<PosCartLine>,
                previews: Map<String, PosFefoPreviewState>
            ) = PosUiState(
                storeId = env.storeId,
                activeUser = env.owner,
                isRecoveryUnverified = false,
                selectedWarehouseId = env.defaultWarehouseId,
                cartLines = lines,
                fefoPreviewByProductId = previews,
                isLoading = false
            )

            // 1. غائبة (null)
            assertFalse(stateWithPreview(listOf(trackedLine), emptyMap()).canSubmitSale)
            // 2. Loading
            assertFalse(stateWithPreview(listOf(trackedLine), mapOf(env.trackedProduct.productId to PosFefoPreviewState.Loading)).canSubmitSale)
            // 3. Error
            assertFalse(stateWithPreview(listOf(trackedLine), mapOf(env.trackedProduct.productId to PosFefoPreviewState.Error(AppErrorCode.DATABASE_ERROR, "err"))).canSubmitSale)
            // 4. Insufficient
            assertFalse(stateWithPreview(listOf(trackedLine), mapOf(env.trackedProduct.productId to PosFefoPreviewState.Insufficient(BigDecimal("20"), BigDecimal("8"), "نقص"))).canSubmitSale)
            // 5. IntegrityWarning
            assertFalse(stateWithPreview(listOf(trackedLine), mapOf(env.trackedProduct.productId to PosFefoPreviewState.IntegrityWarning("فساد"))).canSubmitSale)
            // 6. ValidationIssue
            assertFalse(stateWithPreview(listOf(trackedLine), mapOf(env.trackedProduct.productId to PosFefoPreviewState.ValidationIssue("خطأ"))).canSubmitSale)
            // غير متتبع بدون NotTracked صريح => ممنوع
            assertFalse(stateWithPreview(listOf(untrackedLine), emptyMap()).canSubmitSale)

            // السماح فقط عند Ready للمتتبع + NotTracked لغير المتتبع
            val readyPreview = PosFefoPreviewState.Ready(
                requestedBaseQty = BigDecimal("2.0000"),
                allocations = listOf(FefoAllocator.Allocation("b1", "B-EARLY", fixedTodayEpochDay + 5L, BigDecimal("2.0000"))),
                isEstimativeOnly = true
            )
            assertTrue(readyPreview.isEstimativeOnly)
            assertTrue(
                stateWithPreview(
                    listOf(trackedLine, untrackedLine),
                    mapOf(
                        env.trackedProduct.productId to readyPreview,
                        env.untrackedProduct.productId to PosFefoPreviewState.NotTracked
                    )
                ).canSubmitSale
            )

            // التحقق الفعلي من تجميع السطور المكررة لنفس الصنف بالوحدة الأساسية عند معاينة FEFO (3 + 5 = 8 صالح، وسطر ثالث + 1 = 9 => Insufficient)
            val posVm = createVm(vmStore, PosViewModel::class.java) {
                PosViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    inventoryRepository = env.container.inventoryRepository,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay },
                    feedbackManager = FeedbackManager()
                )
            }
            val collector = launch { posVm.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm.uiState.first { it.catalogRows.size == 2 && it.selectedWarehouseId != null } }
                posVm.onAddSeparateCartLine(env.trackedProduct.productId, env.cartonUnitId, "1") // 6 حبات
                posVm.onAddSeparateCartLine(env.trackedProduct.productId, env.pcsUnitId, "3") // + 3 حبات = 9 > 8 صالح (رغم وجود 10 منتهية)

                val insufficientState = withTimeout(3_000L) {
                    posVm.uiState.first {
                        it.cartLines.size == 2 &&
                            it.fefoPreviewByProductId[env.trackedProduct.productId] is PosFefoPreviewState.Insufficient
                    }
                }
                assertFalse("Aggregated duplicate lines exceeding valid batches must block submit", insufficientState.canSubmitSale)
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U6-VM-02: تدفق بيع كامل وتقسيم FEFO تلقائي واعتماد PostedStockMovementResult.lines حصراً
    // -------------------------------------------------------------------------
    @Test
    fun u6Vm02_endToEndSaleFlow_splitsAcrossFefoBatchesAndBuildsSummaryFromPostedResultLines() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        try {
            val posVm = createVm(vmStore, PosViewModel::class.java) {
                PosViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    inventoryRepository = env.container.inventoryRepository,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay },
                    feedbackManager = FeedbackManager(),
                    clockMillisProvider = { fixedTodayNoonMillis }
                )
            }
            val collector = launch { posVm.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm.uiState.first { it.catalogRows.size == 2 && it.selectedWarehouseId != null } }

                posVm.onAddProductToCart(env.trackedProduct.productId)
                val trackedLineKey = withTimeout(3_000L) { posVm.uiState.first { it.cartLines.size == 1 } }.cartLines.first().lineKey
                posVm.onUpdateLineQty(trackedLineKey, "5") // يستهلك 3 من B-EARLY ثم 2 من B-LATE
                posVm.onAddProductToCart(env.untrackedProduct.productId)
                val untrackedLineKey = withTimeout(3_000L) { posVm.uiState.first { it.cartLines.size == 2 } }
                    .cartLines.first { it.product.productId == env.untrackedProduct.productId }.lineKey
                posVm.onUpdateLineQty(untrackedLineKey, "2")

                val readyState = withTimeout(3_000L) { posVm.uiState.first { it.canSubmitSale } }
                val trackedPreview = readyState.fefoPreviewByProductId[env.trackedProduct.productId] as PosFefoPreviewState.Ready
                assertEquals(2, trackedPreview.allocations.size)
                assertEquals("B-EARLY", trackedPreview.allocations[0].batchNumber)
                assertEquals("B-LATE", trackedPreview.allocations[1].batchNumber)

                posVm.submitSale()

                val postedState = withTimeout(3_000L) { posVm.uiState.first { it.lastPostedSale != null && !it.isSubmitting } }
                val summary = postedState.lastPostedSale!!
                assertTrue(summary.isOperationalInventorySummaryOnly)
                assertFalse(summary.wasIdempotentReplay)
                assertEquals(3, summary.dispatchedLines.size)

                val trackedDispatched = summary.dispatchedLines.filter { it.productId == env.trackedProduct.productId }
                assertEquals(2, trackedDispatched.size)
                assertEquals("B-EARLY", trackedDispatched[0].batchNumber)
                assertEquals(0, trackedDispatched[0].baseQty.compareTo(BigDecimal("3")))
                assertEquals("B-LATE", trackedDispatched[1].batchNumber)
                assertEquals(0, trackedDispatched[1].baseQty.compareTo(BigDecimal("2")))

                // التحقق من بقاء الدفعة المنتهية دون مساس
                val expiredRes = env.container.inventoryRepository.getExpiredBatchesForProduct(
                    env.owner, env.storeId, env.defaultWarehouseId, env.trackedProduct.productId, fixedTodayEpochDay
                ) as AppResult.Success
                assertEquals(1, expiredRes.data.size)
                assertEquals(0, expiredRes.data.first().qtyRemaining.compareTo(BigDecimal("10")))

                // المالك يرى COGS في الملخص
                assertNotNull(summary.totalCogsBase)
                assertTrue(postedState.cartLines.isEmpty())
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U6-VM-03: تسعير الوحدة الفرعية والضريبة التقديرية وحالة التراجع إلى baseUnitId
    // -------------------------------------------------------------------------
    @Test
    fun u6Vm03_secondaryUnitConversionPricingTaxAndBaseUnitFallback_verifiedAccurately() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        try {
            val posVm = createVm(vmStore, PosViewModel::class.java) {
                PosViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    inventoryRepository = env.container.inventoryRepository,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay },
                    feedbackManager = FeedbackManager(),
                    clockMillisProvider = { fixedTodayNoonMillis }
                )
            }
            val collector = launch { posVm.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm.uiState.first { it.catalogRows.size == 2 && it.selectedWarehouseId != null } }

                // إضافة كرتون واحد (factorToBase = 6, salePrice = 55.00, product tax = 15%) -> سينقسم 3 من B-EARLY و3 من B-LATE (تراجع إلى baseUnitId لأن 3/6 ليس عدداً صحيحاً للكرتون)
                posVm.onAddSeparateCartLine(env.trackedProduct.productId, env.cartonUnitId, "1")
                // إضافة صنف غير متتبع (salePrice = 8.00, taxRatePercent = null -> يرث ضريبة المتجر 5%)
                posVm.onAddSeparateCartLine(env.untrackedProduct.productId, env.pcsUnitId, "2")

                val readyState = withTimeout(3_000L) { posVm.uiState.first { it.canSubmitSale && it.cartLines.size == 2 } }
                // Subtotal = 55.00 + (2 * 8.00) = 71.00
                // Tax = 15% of 55.00 (8.25) + 5% of 16.00 (0.80) = 9.05
                // Grand = 80.05
                assertEquals(Money.of("71.00"), readyState.estimatedSubtotal)
                assertEquals(Money.of("9.05"), readyState.estimatedTaxTotal)
                assertEquals(Money.of("80.05"), readyState.estimatedGrandTotal)

                posVm.submitSale()
                val posted = withTimeout(3_000L) { posVm.uiState.first { it.lastPostedSale != null } }.lastPostedSale!!
                val trackedDispatched = posted.dispatchedLines.filter { it.productId == env.trackedProduct.productId }
                assertEquals(2, trackedDispatched.size)
                // بسبب تقسيم الكرتون (6 حبات) إلى دفعتين 3 + 3، المستودع U5 يعود للوحدة الأساسية baseUnitId
                assertTrue(
                    "Split carton across non-divisible FEFO batches must record baseUnitId fallback",
                    trackedDispatched.all { it.inputUnitId == env.pcsUnitId && it.usedBaseUnitFallback }
                )
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U6-VM-04: تجميد PendingSalePayload وحظر جميع الطفرات أثناء isSubmitting == true
    // -------------------------------------------------------------------------
    @Test
    fun u6Vm04_pendingSalePayloadFrozenDuringSubmitting_rejectsAllCartMutations() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        val startedGate = CompletableDeferred<Unit>()
        val releaseGate = CompletableDeferred<Unit>()
        var capturedRequest: PostStockMovementRequest? = null

        val gatedRepo = object : InventoryRepository by env.container.inventoryRepository {
            override suspend fun postStockMovement(
                actor: UserAccount,
                request: PostStockMovementRequest
            ): AppResult<PostedStockMovementResult> {
                capturedRequest = request
                startedGate.complete(Unit)
                releaseGate.await()
                return env.container.inventoryRepository.postStockMovement(actor, request)
            }
        }

        try {
            val posVm = createVm(vmStore, PosViewModel::class.java) {
                PosViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    inventoryRepository = gatedRepo,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay },
                    feedbackManager = FeedbackManager()
                )
            }
            val collector = launch { posVm.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm.uiState.first { it.catalogRows.size == 2 && it.selectedWarehouseId != null } }
                posVm.onAddProductToCart(env.untrackedProduct.productId)
                posVm.onNotesChange("ملاحظة أصلية مجمدة")
                val readyState = withTimeout(3_000L) { posVm.uiState.first { it.canSubmitSale } }
                val lineKey = readyState.cartLines.first().lineKey

                posVm.submitSale()
                withTimeout(3_000L) { startedGate.await() }

                val submittingState = withTimeout(3_000L) { posVm.uiState.first { it.isSubmitting } }
                val frozenPayload = submittingState.pendingSalePayload
                assertNotNull(frozenPayload)
                assertFalse(submittingState.canSubmitSale)

                // محاولة تعديل كل شيء أثناء isSubmitting == true — يجب رفضها كلياً
                posVm.onUpdateLineQty(lineKey, "9")
                posVm.onRemoveLine(lineKey)
                posVm.onClearCart()
                posVm.onNotesChange("ملاحظة معدلة غير مسموحة")
                posVm.onSelectWarehouse(env.secondaryWarehouseId)
                posVm.onAddProductToCart(env.trackedProduct.productId)

                val stillFrozen = posVm.uiState.value
                assertEquals(1, stillFrozen.cartLines.size)
                assertEquals("1", stillFrozen.cartLines.first().qtyInput)
                assertEquals("ملاحظة أصلية مجمدة", stillFrozen.saleNotes)
                assertEquals(env.defaultWarehouseId, stillFrozen.selectedWarehouseId)
                assertEquals(frozenPayload, stillFrozen.pendingSalePayload)

                releaseGate.complete(Unit)
                val finished = withTimeout(3_000L) { posVm.uiState.first { !it.isSubmitting && it.lastPostedSale != null } }
                assertEquals("ملاحظة أصلية مجمدة", capturedRequest!!.notes)
                assertNull(finished.pendingSalePayload)
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U6-VM-05: إعادة المحاولة الحرفية (Verbatim Retry) وإعادة التشغيل Idempotent Replay
    // -------------------------------------------------------------------------
    @Test
    fun u6Vm05_verbatimRetryAndIdempotentReplay_reusesExactTripleWithoutDoubleDeduction() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        val attempts = AtomicInteger(0)
        val recordedRequests = mutableListOf<PostStockMovementRequest>()
        val tokenCounter = AtomicInteger(0)
        val clockTick = AtomicInteger(1_000)

        val flakyRepo = object : InventoryRepository by env.container.inventoryRepository {
            override suspend fun postStockMovement(
                actor: UserAccount,
                request: PostStockMovementRequest
            ): AppResult<PostedStockMovementResult> {
                recordedRequests.add(request)
                val callNo = attempts.incrementAndGet()
                return if (callNo == 1) {
                    AppResult.Error("خطأ عابر في قاعدة البيانات", AppErrorCode.DATABASE_ERROR)
                } else {
                    env.container.inventoryRepository.postStockMovement(actor, request)
                }
            }
        }

        try {
            val posVm = createVm(vmStore, PosViewModel::class.java) {
                PosViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    inventoryRepository = flakyRepo,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay },
                    feedbackManager = FeedbackManager(),
                    clockMillisProvider = { 1_700_000_000_000L + clockTick.incrementAndGet() },
                    uuidProvider = { "tok-${tokenCounter.incrementAndGet()}" }
                )
            }
            val collector = launch { posVm.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm.uiState.first { it.catalogRows.size == 2 && it.selectedWarehouseId != null } }
                posVm.onAddProductToCart(env.untrackedProduct.productId)
                posVm.onNotesChange("ملاحظة إعادة محاولة")
                withTimeout(3_000L) { posVm.uiState.first { it.canSubmitSale } }

                posVm.submitSale()
                val failedState = withTimeout(3_000L) { posVm.uiState.first { !it.isSubmitting && it.lastError != null } }
                assertTrue(failedState.canRetryPendingSale)
                assertNotNull(failedState.pendingSalePayload)

                posVm.retryPendingSale()
                val retriedState = withTimeout(3_000L) { posVm.uiState.first { !it.isSubmitting && it.lastPostedSale != null } }
                assertEquals(2, recordedRequests.size)
                // التطابق الحرفي التام للثلاثية والحمولة بين المحاولة الأولى وإعادة المحاولة
                assertEquals(recordedRequests[0].idempotencyKey, recordedRequests[1].idempotencyKey)
                assertEquals(recordedRequests[0].referenceId, recordedRequests[1].referenceId)
                assertEquals(recordedRequests[0].movementTimestamp, recordedRequests[1].movementTimestamp)
                assertEquals(recordedRequests[0].lines, recordedRequests[1].lines)
                assertEquals(recordedRequests[0].notes, recordedRequests[1].notes)
                assertNull(retriedState.pendingSalePayload)

                // التحقق من Idempotent Replay عبر إعادة إرسال نفس الطلب مباشرة إلى المستودع (لا خصم مزدوج)
                val replayRes = env.container.inventoryRepository.postStockMovement(env.owner, recordedRequests[1]) as AppResult.Success
                assertTrue(replayRes.data.wasIdempotentReplay)
                val balAfter = (env.container.inventoryRepository.getStockBalance(
                    env.owner, env.storeId, env.defaultWarehouseId, env.untrackedProduct.productId
                ) as AppResult.Success).data!!
                assertEquals("Balance must be decremented once (10 - 1 = 9)", 0, balAfter.qtyOnHand.compareTo(BigDecimal("9")))
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U6-VM-06: اكتمال cartFingerprint + تصفير الثلاثية عند أي تعديل أو عند DUPLICATE_RECORD
    // -------------------------------------------------------------------------
    @Test
    fun u6Vm06_cartFingerprintCoversAllFields_andDuplicateRecordClearsPendingPayload() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        var forceErrorCode: AppErrorCode? = AppErrorCode.DATABASE_ERROR

        val controlledRepo = object : InventoryRepository by env.container.inventoryRepository {
            override suspend fun postStockMovement(
                actor: UserAccount,
                request: PostStockMovementRequest
            ): AppResult<PostedStockMovementResult> {
                val err = forceErrorCode
                return if (err != null) {
                    AppResult.Error("خطأ محكوم: ${err.name}", err)
                } else {
                    env.container.inventoryRepository.postStockMovement(actor, request)
                }
            }
        }

        try {
            val u1 = PosUnitOption(env.pcsUnitId, "حبة", BigDecimal.ONE, BigDecimal("10.00"), true, false)
            val u2 = PosUnitOption(env.cartonUnitId, "كرتون", BigDecimal("6"), BigDecimal("55.00"), false, false)
            val l1 = PosCartLine("A", env.trackedProduct, listOf(u1, u2), u1, "2", BigDecimal("2"), null)
            val l2 = PosCartLine("B", env.untrackedProduct, listOf(u1), u1, "1", BigDecimal("1"), null)

            val fpBase = computeCartFingerprint(env.storeId, env.defaultWarehouseId, null, "n1", listOf(l1, l2))
            assertNotEquals(fpBase, computeCartFingerprint("OTHER-STORE", env.defaultWarehouseId, null, "n1", listOf(l1, l2)))
            assertNotEquals(fpBase, computeCartFingerprint(env.storeId, env.secondaryWarehouseId, null, "n1", listOf(l1, l2)))
            assertNotEquals(fpBase, computeCartFingerprint(env.storeId, env.defaultWarehouseId, Currency.USD, "n1", listOf(l1, l2)))
            assertNotEquals(fpBase, computeCartFingerprint(env.storeId, env.defaultWarehouseId, null, "n2", listOf(l1, l2)))
            assertNotEquals(fpBase, computeCartFingerprint(env.storeId, env.defaultWarehouseId, null, "n1", listOf(l1.copy(selectedUnit = u2), l2)))
            assertNotEquals(fpBase, computeCartFingerprint(env.storeId, env.defaultWarehouseId, null, "n1", listOf(l1.copy(parsedQty = BigDecimal("3")), l2)))
            assertNotEquals(fpBase, computeCartFingerprint(env.storeId, env.defaultWarehouseId, null, "n1", listOf(l2, l1)))

            val posVm = createVm(vmStore, PosViewModel::class.java) {
                PosViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    inventoryRepository = controlledRepo,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay },
                    feedbackManager = FeedbackManager()
                )
            }
            val collector = launch { posVm.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm.uiState.first { it.catalogRows.size == 2 && it.selectedWarehouseId != null } }
                posVm.onAddProductToCart(env.untrackedProduct.productId)
                withTimeout(3_000L) { posVm.uiState.first { it.canSubmitSale } }

                // 1) خطأ DATABASE_ERROR يبقي pendingSalePayload، ثم تعديل notes يصفّره فوراً
                posVm.submitSale()
                val afterDbErr = withTimeout(3_000L) { posVm.uiState.first { !it.isSubmitting && it.lastError != null } }
                assertNotNull(afterDbErr.pendingSalePayload)

                posVm.onNotesChange("ملاحظة جديدة تغير البصمة")
                val afterNoteChange = withTimeout(3_000L) { posVm.uiState.first { it.saleNotes == "ملاحظة جديدة تغير البصمة" } }
                assertNull("Changing notes must invalidate frozen pendingSalePayload", afterNoteChange.pendingSalePayload)

                // 2) خطأ DUPLICATE_RECORD يجب أن يصفّر pendingSalePayload فوراً لمنع حلقة التعارض
                forceErrorCode = AppErrorCode.DUPLICATE_RECORD
                posVm.submitSale()
                val afterDup = withTimeout(3_000L) { posVm.uiState.first { !it.isSubmitting && it.lastError?.code == AppErrorCode.DUPLICATE_RECORD } }
                assertNull("DUPLICATE_RECORD must immediately clear pendingSalePayload", afterDup.pendingSalePayload)
                assertFalse(afterDup.canRetryPendingSale)
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U6-VM-07: حماية التكلفة والتصفير الفوري أثناء isRecoveryUnverified == true
    // -------------------------------------------------------------------------
    @Test
    fun u6Vm07_recoveryUnverifiedGuard_blocksCostsAndWipesSensitiveStateInPosAndInventory() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        try {
            val posVm = createVm(vmStore, PosViewModel::class.java) {
                PosViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    inventoryRepository = env.container.inventoryRepository,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay },
                    feedbackManager = FeedbackManager()
                )
            }
            val invVm = createVm(vmStore, InventoryViewModel::class.java) {
                InventoryViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    settingsRepository = env.container.settingsRepository,
                    inventoryRepository = env.container.inventoryRepository,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay }
                )
            }

            val c1 = launch { posVm.uiState.collect {} }
            val c2 = launch { invVm.uiState.collect {} }
            try {
                // تجهيز بيانات حساسة نشطة للمالك في الشاشتين
                withTimeout(3_000L) { posVm.uiState.first { it.catalogRows.size == 2 && it.canViewCosts } }
                posVm.onAddProductToCart(env.untrackedProduct.productId)
                withTimeout(3_000L) { posVm.uiState.first { it.canSubmitSale } }
                posVm.submitSale()
                val posWithSummary = withTimeout(3_000L) { posVm.uiState.first { it.lastPostedSale != null } }
                assertNotNull(posWithSummary.lastPostedSale!!.totalCogsBase)
                posVm.onAddProductToCart(env.untrackedProduct.productId)
                withTimeout(3_000L) { posVm.uiState.first { it.cartLines.size == 1 } }

                withTimeout(3_000L) { invVm.uiState.first { it.rows.size == 2 && it.totalInventoryCostValue != null } }
                invVm.onSelectProduct(env.trackedProduct.productId)
                withTimeout(3_000L) { invVm.uiState.first { it.selectedProductDetail?.isLoading == false } }

                // تفعيل حاجز الاستعادة الحرج
                env.recoveryFlow.value = true

                val posBlocked = withTimeout(3_000L) { posVm.uiState.first { it.isRecoveryUnverified } }
                assertFalse(posBlocked.canViewCosts)
                assertFalse(posBlocked.canSubmitSale)
                assertNull("lastPostedSale must be wiped immediately on recovery guard", posBlocked.lastPostedSale)
                assertTrue("cartLines must be wiped immediately on recovery guard", posBlocked.cartLines.isEmpty())
                assertNull(posBlocked.pendingSalePayload)

                val invBlocked = withTimeout(3_000L) { invVm.uiState.first { it.isRecoveryUnverified } }
                assertFalse(invBlocked.canViewProductCost)
                assertNull("totalInventoryCostValue must be wiped immediately on recovery guard", invBlocked.totalInventoryCostValue)
                assertNull("selectedProductDetail must be wiped immediately on recovery guard", invBlocked.selectedProductDetail)
                assertTrue("rows must be wiped immediately on recovery guard", invBlocked.rows.isEmpty())
            } finally {
                c1.cancel()
                c2.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U6-VM-08: حارس SessionScopeKey الشامل (تبديل المستخدم / خفض الدور / تعطيل isActive)
    // -------------------------------------------------------------------------
    @Test
    fun u6Vm08_sessionScopeKeySwitch_wipesSensitiveStateOnRoleChangeAndDeactivation() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        try {
            val cashier = (env.container.manageUsersUseCase.createUser(
                storeId = env.storeId,
                actor = env.owner,
                request = CreateUserRequest("كاشير الجلسة", "cashier_s", UserRole.CASHIER, "2222")
            ) as AppResult.Success).data

            // التحقق من تغير مفتاح SessionScopeKey عند تغير أي سمة من السمات الست
            val baseKey = PosSessionScopeKey.from(env.storeId, env.owner, false)
            assertNotEquals(baseKey, PosSessionScopeKey.from("OTHER", env.owner, false))
            assertNotEquals(baseKey, PosSessionScopeKey.from(env.storeId, cashier, false))
            assertNotEquals(baseKey, PosSessionScopeKey.from(env.storeId, env.owner.copy(role = UserRole.ACCOUNTANT), false))
            assertNotEquals(baseKey, PosSessionScopeKey.from(env.storeId, env.owner.copy(isActive = false), false))
            assertNotEquals(baseKey, PosSessionScopeKey.from(env.storeId, env.owner, true))
            assertTrue(PosSessionScopeKey.from(env.storeId, env.owner.copy(isActive = false), false).effectivePermissions.isEmpty())

            val posVm = createVm(vmStore, PosViewModel::class.java) {
                PosViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    inventoryRepository = env.container.inventoryRepository,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay },
                    feedbackManager = FeedbackManager()
                )
            }
            val invVm = createVm(vmStore, InventoryViewModel::class.java) {
                InventoryViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    settingsRepository = env.container.settingsRepository,
                    inventoryRepository = env.container.inventoryRepository,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay }
                )
            }

            val c1 = launch { posVm.uiState.collect {} }
            val c2 = launch { invVm.uiState.collect {} }
            try {
                // المالك يرحّل عملية ويفتح تفاصيل الصنف
                withTimeout(3_000L) { posVm.uiState.first { it.catalogRows.size == 2 && it.canViewCosts } }
                posVm.onAddProductToCart(env.untrackedProduct.productId)
                withTimeout(3_000L) { posVm.uiState.first { it.canSubmitSale } }
                posVm.submitSale()
                withTimeout(3_000L) { posVm.uiState.first { it.lastPostedSale != null } }
                posVm.onAddProductToCart(env.untrackedProduct.productId)
                withTimeout(3_000L) { posVm.uiState.first { it.cartLines.size == 1 } }

                withTimeout(3_000L) { invVm.uiState.first { it.rows.size == 2 && it.canViewProductCost } }
                invVm.onSelectProduct(env.trackedProduct.productId)
                withTimeout(3_000L) { invVm.uiState.first { it.selectedProductDetail?.isLoading == false } }

                // تبديل الجلسة من OWNER إلى CASHIER -> مسح فوري لكل حالة حساسة
                env.container.userRepository.switchActiveSession(env.storeId, cashier.userId, System.currentTimeMillis())

                val posAfterSwitch = withTimeout(3_000L) { posVm.uiState.first { it.activeUser?.userId == cashier.userId } }
                assertFalse(posAfterSwitch.canViewCosts)
                assertNull("Owner's lastPostedSale must not leak to Cashier", posAfterSwitch.lastPostedSale)
                assertTrue("Owner's cartLines must be wiped on session switch", posAfterSwitch.cartLines.isEmpty())

                val invAfterSwitch = withTimeout(3_000L) { invVm.uiState.first { it.activeUser?.userId == cashier.userId } }
                assertFalse(invAfterSwitch.canViewProductCost)
                assertNull("totalInventoryCostValue must be null for Cashier", invAfterSwitch.totalInventoryCostValue)
                assertNull("Owner's selectedProductDetail must be wiped on session switch", invAfterSwitch.selectedProductDetail)

                // تعطيل المستخدم النشط (isActive: true -> false) -> حظر شامل ومسح
                env.container.userRepository.updateUserStatus(cashier.userId, false)
                val posAfterDeactivate = withTimeout(3_000L) { posVm.uiState.first { it.activeUser?.isActive == false } }
                assertFalse(posAfterDeactivate.canRecordSales)
                assertFalse(posAfterDeactivate.canViewCosts)
                val invAfterDeactivate = withTimeout(3_000L) { invVm.uiState.first { it.activeUser?.isActive == false } }
                assertFalse(invAfterDeactivate.canReadValidBatches)
                assertFalse(invAfterDeactivate.canAuditBatches)
                assertFalse(invAfterDeactivate.canViewProductCost)
            } finally {
                c1.cancel()
                c2.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U6-VM-09: مصفوفة RBAC للأدوار الستة + قياس الفرق audit_logs Delta == 0 لـ PERMISSION_DENIED
    // -------------------------------------------------------------------------
    @Test
    fun u6Vm09_sixRoleRbacMatrix_enforcesExactCapabilitiesAndProducesZeroPermissionDeniedDelta() = runBlocking {
        val env = createSeededEnv()
        try {
            val manager = (env.container.manageUsersUseCase.createUser(
                env.storeId, env.owner, CreateUserRequest("مدير", "mgr_u6", UserRole.MANAGER, "1111")
            ) as AppResult.Success).data
            val clerk = (env.container.manageUsersUseCase.createUser(
                env.storeId, env.owner, CreateUserRequest("أمين مخزن", "clerk_u6", UserRole.INVENTORY_CLERK, "2222")
            ) as AppResult.Success).data
            val cashier = (env.container.manageUsersUseCase.createUser(
                env.storeId, env.owner, CreateUserRequest("كاشير", "cash_u6", UserRole.CASHIER, "3333")
            ) as AppResult.Success).data
            val accountant = (env.container.manageUsersUseCase.createUser(
                env.storeId, env.owner, CreateUserRequest("محاسب", "acc_u6", UserRole.ACCOUNTANT, "4444")
            ) as AppResult.Success).data
            val viewer = (env.container.manageUsersUseCase.createUser(
                env.storeId, env.owner, CreateUserRequest("مشاهد", "view_u6", UserRole.VIEWER, "5555")
            ) as AppResult.Success).data

            data class RoleExpectation(
                val user: UserAccount,
                val canViewCost: Boolean,
                val canReadValidBatches: Boolean,
                val canAuditBatches: Boolean,
                val canRecordSales: Boolean
            )

            val matrix = listOf(
                RoleExpectation(env.owner, canViewCost = true, canReadValidBatches = true, canAuditBatches = true, canRecordSales = true),
                RoleExpectation(manager, canViewCost = true, canReadValidBatches = true, canAuditBatches = true, canRecordSales = true),
                RoleExpectation(clerk, canViewCost = false, canReadValidBatches = true, canAuditBatches = true, canRecordSales = true),
                RoleExpectation(cashier, canViewCost = false, canReadValidBatches = true, canAuditBatches = false, canRecordSales = true),
                RoleExpectation(accountant, canViewCost = true, canReadValidBatches = true, canAuditBatches = true, canRecordSales = false),
                RoleExpectation(viewer, canViewCost = false, canReadValidBatches = false, canAuditBatches = false, canRecordSales = false)
            )

            for (spec in matrix) {
                val beforeDenied = env.db.auditLogDao().getAllLogsForStore(env.storeId)
                    .count { it.action == AuditAction.PERMISSION_DENIED.name }

                env.container.userRepository.switchActiveSession(env.storeId, spec.user.userId, System.currentTimeMillis())

                val vmStore = ViewModelStore()
                val invVm = createVm(vmStore, InventoryViewModel::class.java) {
                    InventoryViewModel(
                        storeRepository = env.container.storeRepository,
                        userRepository = env.container.userRepository,
                        settingsRepository = env.container.settingsRepository,
                        inventoryRepository = env.container.inventoryRepository,
                        isRecoveryUnverifiedFlow = env.recoveryFlow,
                        currentEpochDayProvider = { fixedTodayEpochDay }
                    )
                }
                val posVm = createVm(vmStore, PosViewModel::class.java) {
                    PosViewModel(
                        storeRepository = env.container.storeRepository,
                        userRepository = env.container.userRepository,
                        inventoryRepository = env.container.inventoryRepository,
                        isRecoveryUnverifiedFlow = env.recoveryFlow,
                        currentEpochDayProvider = { fixedTodayEpochDay },
                        feedbackManager = FeedbackManager()
                    )
                }
                val c1 = launch { invVm.uiState.collect {} }
                val c2 = launch { posVm.uiState.collect {} }
                try {
                    val invState = withTimeout(3_000L) {
                        invVm.uiState.first { it.activeUser?.userId == spec.user.userId && it.rows.size == 2 }
                    }
                    assertEquals("Role ${spec.user.role} canViewProductCost", spec.canViewCost, invState.canViewProductCost)
                    assertEquals("Role ${spec.user.role} canReadValidBatches", spec.canReadValidBatches, invState.canReadValidBatches)
                    assertEquals("Role ${spec.user.role} canAuditBatches", spec.canAuditBatches, invState.canAuditBatches)

                    if (spec.canViewCost) {
                        assertNotNull("Role ${spec.user.role} must see totalInventoryCostValue", invState.totalInventoryCostValue)
                        assertTrue(invState.rows.all { it.weightedAverageCost != null && it.totalStockValue != null })
                    } else {
                        assertNull("Role ${spec.user.role} must NOT see totalInventoryCostValue", invState.totalInventoryCostValue)
                        assertTrue(invState.rows.all { it.weightedAverageCost == null && it.totalStockValue == null })
                    }

                    // فتح تفاصيل الدفعات في InventoryViewModel
                    invVm.onSelectProduct(env.trackedProduct.productId)
                    val detailState = withTimeout(3_000L) {
                        invVm.uiState.first { it.selectedProductDetail?.isLoading == false }
                    }.selectedProductDetail!!

                    if (spec.canReadValidBatches) {
                        assertEquals("Role ${spec.user.role} valid batches", 2, detailState.validBatches.size)
                    } else {
                        assertTrue("Role ${spec.user.role} must not load valid batches", detailState.validBatches.isEmpty())
                    }
                    if (spec.canAuditBatches) {
                        assertEquals("Role ${spec.user.role} expired batches", 1, detailState.expiredBatches.size)
                        assertNotNull("Role ${spec.user.role} consistency report", detailState.consistencyReport)
                    } else {
                        assertTrue("Role ${spec.user.role} must not load expired batches", detailState.expiredBatches.isEmpty())
                        assertNull("Role ${spec.user.role} must not load consistency report", detailState.consistencyReport)
                    }

                    // التحقق من PosViewModel للدور الحالي (بما فيه ACCOUNTANT وVIEWER)
                    val posState = withTimeout(3_000L) {
                        posVm.uiState.first { it.activeUser?.userId == spec.user.userId && it.catalogRows.size == 2 }
                    }
                    assertEquals("Role ${spec.user.role} canRecordSales", spec.canRecordSales, posState.canRecordSales)
                    assertEquals("Role ${spec.user.role} canPlanFefoDispatch", spec.canRecordSales, posState.canPlanFefoDispatch)
                    assertEquals("Role ${spec.user.role} canViewCosts", spec.canViewCost, posState.canViewCosts)

                    // محاولة إضافة صنف لـ ACCOUNTANT أو VIEWER تُرفض محلياً دون أي استدعاء U3/U5
                    if (!spec.canRecordSales) {
                        posVm.onAddProductToCart(env.trackedProduct.productId)
                        assertTrue(posVm.uiState.value.cartLines.isEmpty())
                    }

                    val afterDenied = env.db.auditLogDao().getAllLogsForStore(env.storeId)
                        .count { it.action == AuditAction.PERMISSION_DENIED.name }
                    assertEquals(
                        "Role ${spec.user.role} browsing/opening screens must produce 0 PERMISSION_DENIED audit delta",
                        0,
                        afterDenied - beforeDenied
                    )
                } finally {
                    c1.cancel()
                    c2.cancel()
                    vmStore.clear()
                }
            }
        } finally {
            env.container.closeDatabase()
        }
    }
}

// =============================================================================
// الفئة 2: اختبارات Compose UI + Robolectric باستخدام createComposeRule()
// =============================================================================
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase72U6PosAndInventoryComposeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleUser(role: UserRole, isActive: Boolean = true) = UserAccount(
        userId = "u_${role.name}",
        storeId = "STR-UI",
        fullName = "مستخدم ${role.arabicTitle}",
        username = role.name.lowercase(),
        role = role,
        pinHash = "h",
        pinSalt = "s",
        isActive = isActive,
        isCurrentSession = true,
        createdAt = 1L,
        lastLoginAt = 1L
    )

    private fun sampleProduct(id: String = "P1", trackExpiry: Boolean = true) = Product(
        productId = id,
        storeId = "STR-UI",
        sku = "SKU-$id",
        name = if (trackExpiry) "حليب طازج" else "مناديل ورقية",
        baseUnitId = "U-PCS",
        defaultSalePrice = BigDecimal("10.00"),
        taxRatePercent = BigDecimal("15.00"),
        minStockLevel = BigDecimal("2"),
        trackExpiry = trackExpiry,
        allowFractionalQty = false,
        createdAt = 1L,
        updatedAt = 1L
    )

    private fun sampleWarehouse() = Warehouse(
        warehouseId = "WH-1",
        storeId = "STR-UI",
        code = "MAIN",
        name = "المستودع الرئيسي",
        isDefault = true,
        isActive = true,
        createdAt = 1L,
        updatedAt = 1L
    )

    // -------------------------------------------------------------------------
    // U6-UI-01: عرض شارة المعاينة التقديرية وتعطيل زر الصرف (Fail-Closed)
    // -------------------------------------------------------------------------
    @Test
    fun u6Ui01_posScreen_displaysEstimativeDisclaimerAndEnforcesFailClosedSubmitButton() {
        val product = sampleProduct(trackExpiry = true)
        val unit = PosUnitOption("U-PCS", "حبة", BigDecimal.ONE, BigDecimal("10.00"), true, false)
        val line = PosCartLine("L1", product, listOf(unit), unit, "2", BigDecimal("2"), null)
        val previewState = mutableStateOf<PosFefoPreviewState>(PosFefoPreviewState.Loading)

        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = PosUiState(
                        storeId = "STR-UI",
                        storeCurrency = Currency.SAR,
                        activeUser = sampleUser(UserRole.OWNER),
                        warehouses = listOf(sampleWarehouse()),
                        selectedWarehouseId = "WH-1",
                        catalogRows = listOf(PosCatalogProductItem(product, "حبة", BigDecimal("10"))),
                        cartLines = listOf(line),
                        fefoPreviewByProductId = mapOf(product.productId to previewState.value),
                        isLoading = false
                    ),
                    onSearchQueryChange = {},
                    onSelectWarehouse = {},
                    onAddProductToCart = {},
                    onUpdateLineQty = { _, _ -> },
                    onUpdateLineUnit = { _, _ -> },
                    onRemoveLine = {},
                    onClearCart = {},
                    onNotesChange = {},
                    onSubmitSale = {},
                    onRetryPendingSale = {},
                    onDismissError = {},
                    onDismissLastPostedSale = {},
                    onOpenSettings = {},
                    onOpenInventory = {}
                )
            }
        }

        // Loading -> معطّل
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_fefo_estimative_disclaimer").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pos_submit_sale_button").performScrollTo().assertIsNotEnabled()

        // Insufficient -> معطّل
        composeRule.runOnIdle {
            previewState.value = PosFefoPreviewState.Insufficient(BigDecimal("20"), BigDecimal("8"), "نقص مخزون صالح")
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_submit_sale_button").performScrollTo().assertIsNotEnabled()

        // IntegrityWarning -> معطّل
        composeRule.runOnIdle {
            previewState.value = PosFefoPreviewState.IntegrityWarning("تحذير اتساق")
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_submit_sale_button").performScrollTo().assertIsNotEnabled()

        // Ready -> مفعّل
        composeRule.runOnIdle {
            previewState.value = PosFefoPreviewState.Ready(
                requestedBaseQty = BigDecimal("2.0000"),
                allocations = listOf(FefoAllocator.Allocation("b1", "B-1", 20_510L, BigDecimal("2.0000")))
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_submit_sale_button").performScrollTo().assertIsEnabled()
    }

    // -------------------------------------------------------------------------
    // U6-UI-02: تعطيل التعديل أثناء الإرسال + عرض ملخص الصرف غير الضريبي
    // -------------------------------------------------------------------------
    @Test
    fun u6Ui02_posScreen_disablesInputsWhileSubmittingAndShowsNonTaxDispatchSummary() {
        val product = sampleProduct(trackExpiry = true)
        val unit = PosUnitOption("U-PCS", "حبة", BigDecimal.ONE, BigDecimal("10.00"), true, false)
        val line = PosCartLine("L1", product, listOf(unit), unit, "2", BigDecimal("2"), null)
        val owner = sampleUser(UserRole.OWNER)
        val summary = PosSaleDispatchSummary(
            scopeKey = PosSessionScopeKey.from("STR-UI", owner, false),
            movementId = "MV-1",
            referenceId = "POS-ABCD1234",
            warehouseId = "WH-1",
            warehouseName = "المستودع الرئيسي",
            postedAtEpochMillis = 1_700_000_000_000L,
            wasIdempotentReplay = false,
            currency = Currency.SAR,
            estimatedSubtotal = Money.of("20.00"),
            estimatedTaxTotal = Money.of("3.00"),
            estimatedGrandTotal = Money.of("23.00"),
            isOperationalInventorySummaryOnly = true,
            totalCogsBase = BigDecimal("12.00"),
            dispatchedLines = listOf(
                PosDispatchedLineItem(
                    lineId = "DL-1",
                    productId = product.productId,
                    productName = product.name,
                    inputQty = BigDecimal("2"),
                    inputUnitId = "U-PCS",
                    inputUnitName = "حبة",
                    baseQty = BigDecimal("2"),
                    baseUnitId = "U-PCS",
                    baseUnitName = "حبة",
                    usedBaseUnitFallback = false,
                    batchNumber = "B-EARLY",
                    expiryDateEpochDay = 20_505L,
                    lineTotalCostBase = BigDecimal("12.00")
                )
            )
        )

        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = PosUiState(
                        storeId = "STR-UI",
                        storeCurrency = Currency.SAR,
                        activeUser = owner,
                        warehouses = listOf(sampleWarehouse()),
                        selectedWarehouseId = "WH-1",
                        catalogRows = listOf(PosCatalogProductItem(product, "حبة", BigDecimal("10"))),
                        cartLines = listOf(line),
                        fefoPreviewByProductId = mapOf(
                            product.productId to PosFefoPreviewState.Ready(
                                BigDecimal("2.0000"),
                                listOf(FefoAllocator.Allocation("b1", "B-EARLY", 20_505L, BigDecimal("2.0000")))
                            )
                        ),
                        isSubmitting = true,
                        lastPostedSale = summary,
                        isLoading = false
                    ),
                    onSearchQueryChange = {},
                    onSelectWarehouse = {},
                    onAddProductToCart = {},
                    onUpdateLineQty = { _, _ -> },
                    onUpdateLineUnit = { _, _ -> },
                    onRemoveLine = {},
                    onClearCart = {},
                    onNotesChange = {},
                    onSubmitSale = {},
                    onRetryPendingSale = {},
                    onDismissError = {},
                    onDismissLastPostedSale = {},
                    onOpenSettings = {},
                    onOpenInventory = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_dispatch_summary_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pos_non_tax_invoice_notice").performScrollTo().assertIsDisplayed()
        composeRule.onNode(
            hasAnyAncestor(hasTestTag("pos_non_tax_invoice_notice")) and
                hasText(
                    "ملخص صرف مبيعات مخزني (SALE_OUT) — للعرض التشغيلي فقط وليس فاتورة ضريبية أو قيداً مالياً معتمداً",
                    substring = true
                )
        ).assertIsDisplayed()
        composeRule.onNodeWithTag("pos_dispatched_line_DL-1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pos_summary_total_cogs").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pos_qty_input_L1").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("pos_notes_input").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("pos_submit_sale_button").performScrollTo().assertIsNotEnabled()
    }

    // -------------------------------------------------------------------------
    // U6-UI-03: حجب التكلفة بصرياً للكاشير وأمين المخزن والمشاهد وأثناء Recovery، وإظهارها للمحاسب
    // -------------------------------------------------------------------------
    @Test
    fun u6Ui03_costVisibilityGuard_hidesCostsForCashierAndRecovery_showsForAccountantWithReadOnlyPos() {
        val product = sampleProduct(trackExpiry = true)
        val cashier = sampleUser(UserRole.CASHIER)
        val accountant = sampleUser(UserRole.ACCOUNTANT)

        val cashierInventoryState = InventoryUiState(
            storeId = "STR-UI",
            storeCurrency = Currency.SAR,
            activeUser = cashier,
            warehouses = listOf(sampleWarehouse()),
            selectedWarehouseId = "WH-1",
            rows = listOf(
                InventoryStockRow(
                    product = product,
                    baseUnitName = "حبة",
                    qtyOnHand = BigDecimal("8"),
                    weightedAverageCost = null,
                    totalStockValue = null,
                    isLowStock = false
                )
            ),
            totalProductCount = 1,
            totalInventoryCostValue = null,
            isLoading = false
        )

        val accountantInventoryState = InventoryUiState(
            storeId = "STR-UI",
            storeCurrency = Currency.SAR,
            activeUser = accountant,
            warehouses = listOf(sampleWarehouse()),
            selectedWarehouseId = "WH-1",
            rows = listOf(
                InventoryStockRow(
                    product = product,
                    baseUnitName = "حبة",
                    qtyOnHand = BigDecimal("8"),
                    weightedAverageCost = BigDecimal("6.000000"),
                    totalStockValue = BigDecimal("48.00"),
                    isLowStock = false
                )
            ),
            totalProductCount = 1,
            totalInventoryCostValue = BigDecimal("48.00"),
            selectedProductDetail = InventoryProductBatchDetailState(
                scopeKey = InventorySessionScopeKey.from("STR-UI", accountant, false),
                product = product,
                warehouseId = "WH-1",
                warehouseName = "المستودع الرئيسي",
                baseUnitName = "حبة",
                todayEpochDay = 20_500L,
                canReadValidBatches = true,
                canAuditBatches = true
            ),
            isLoading = false
        )

        val accountantPosState = PosUiState(
            storeId = "STR-UI",
            storeCurrency = Currency.SAR,
            activeUser = accountant,
            warehouses = listOf(sampleWarehouse()),
            selectedWarehouseId = "WH-1",
            catalogRows = listOf(PosCatalogProductItem(product, "حبة", BigDecimal("8"))),
            isLoading = false
        )

        val mode = mutableIntStateOf(0)
        composeRule.setContent {
            SmartGroceryTheme {
                when (mode.intValue) {
                    0 -> InventoryScreenContent(
                        uiState = cashierInventoryState,
                        onSearchQueryChange = {},
                        onFilterChange = {},
                        onSelectWarehouse = {},
                        onSelectProduct = {},
                        onDismissProductDetail = {},
                        onOpenSettings = {}
                    )

                    1 -> InventoryScreenContent(
                        uiState = accountantInventoryState,
                        onSearchQueryChange = {},
                        onFilterChange = {},
                        onSelectWarehouse = {},
                        onSelectProduct = {},
                        onDismissProductDetail = {},
                        onOpenSettings = {}
                    )

                    2 -> PosScreenContent(
                        uiState = accountantPosState,
                        onSearchQueryChange = {},
                        onSelectWarehouse = {},
                        onAddProductToCart = {},
                        onUpdateLineQty = { _, _ -> },
                        onUpdateLineUnit = { _, _ -> },
                        onRemoveLine = {},
                        onClearCart = {},
                        onNotesChange = {},
                        onSubmitSale = {},
                        onRetryPendingSale = {},
                        onDismissError = {},
                        onDismissLastPostedSale = {},
                        onOpenSettings = {},
                        onOpenInventory = {}
                    )

                    else -> InventoryScreenContent(
                        uiState = accountantInventoryState.copy(
                            isRecoveryUnverified = true,
                            totalInventoryCostValue = null,
                            selectedProductDetail = null,
                            rows = emptyList()
                        ),
                        onSearchQueryChange = {},
                        onFilterChange = {},
                        onSelectWarehouse = {},
                        onSelectProduct = {},
                        onDismissProductDetail = {},
                        onOpenSettings = {}
                    )
                }
            }
        }

        // 0: الكاشير — صفر عقد تكلفة في شجرة الواجهة (المدمجة وغير المدمجة)
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithTag("inventory_total_cost_value", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("inventory_wac_P1", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("inventory_cost_value_P1", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        // 1: المحاسب في InventoryScreen — تظهر التكلفة وWAC وتفاصيل الدفعات
        composeRule.runOnIdle { mode.intValue = 1 }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_total_cost_value").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_product_row_P1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_wac_P1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_cost_value_P1", useUnmergedTree = true).assertIsDisplayed()

        // 2: المحاسب في PosScreen — شريط القراءة فقط ظاهر وزر الإضافة معطل
        composeRule.runOnIdle { mode.intValue = 2 }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_read_only_role_banner").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pos_add_product_P1").performScrollTo().assertIsNotEnabled()

        // 3: وضع Recovery الحرج — إخفاء فوري للتكلفة وعرض شريط التعافي
        composeRule.runOnIdle { mode.intValue = 3 }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_recovery_banner").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("inventory_total_cost_value", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    // -------------------------------------------------------------------------
    // U6-UI-04: الحفاظ على testTags المرجعية واتجاه RTL ودقة تنسيق التواريخ بدون java.time
    // -------------------------------------------------------------------------
    @Test
    fun u6Ui04_referenceTestTagsRtlDirectionAndMinSdk24EpochDayFormatting_preserved() {
        // التحقق من دقة formatEpochDay (متوافقة مع minSdk = 24 دون java.time)
        assertEquals("1970/01/01", ArabicFormatters.formatEpochDay(0L))
        assertEquals("2024/02/29", ArabicFormatters.formatEpochDay(19_782L)) // سنة كبيسة
        assertEquals("2026/02/16", ArabicFormatters.formatEpochDay(20_500L))
        assertEquals("10", ArabicFormatters.formatQty(BigDecimal("10.0000")))
        assertEquals("0.375", ArabicFormatters.formatQty(BigDecimal("0.3750")))

        var capturedDirection: LayoutDirection? = null
        composeRule.setContent {
            SmartGroceryTheme {
                capturedDirection = LocalLayoutDirection.current
                PosScreenContent(
                    uiState = PosUiState(
                        storeId = "STR-UI",
                        storeCurrency = Currency.SAR,
                        activeUser = sampleUser(UserRole.OWNER),
                        isLoading = false
                    ),
                    onSearchQueryChange = {},
                    onSelectWarehouse = {},
                    onAddProductToCart = {},
                    onUpdateLineQty = { _, _ -> },
                    onUpdateLineUnit = { _, _ -> },
                    onRemoveLine = {},
                    onClearCart = {},
                    onNotesChange = {},
                    onSubmitSale = {},
                    onRetryPendingSale = {},
                    onDismissError = {},
                    onDismissLastPostedSale = {},
                    onOpenSettings = {},
                    onOpenInventory = {}
                )
            }
        }

        composeRule.waitForIdle()
        assertEquals(LayoutDirection.Rtl, capturedDirection)
        composeRule.onNodeWithTag("pos_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("pos_search_input").assertIsDisplayed()
    }
}
