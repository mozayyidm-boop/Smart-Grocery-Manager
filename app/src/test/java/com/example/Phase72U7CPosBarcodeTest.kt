package com.example

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.feedback.FeedbackManager
import com.example.core.money.Money
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.local.database.RecoveryUnverifiedException
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.ProductBarcodeEntity
import com.example.di.AppContainer
import com.example.domain.model.AuditAction
import com.example.domain.model.Currency
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.PostedStockMovementResult
import com.example.domain.model.Product
import com.example.domain.model.ProductBarcode
import com.example.domain.model.ProductUnitConversion
import com.example.domain.model.StockMovementLineInput
import com.example.domain.model.StockMovementType
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.model.Warehouse
import com.example.domain.repository.AddBarcodeRequest
import com.example.domain.repository.AdditionalUnitConversionInput
import com.example.domain.repository.CreateProductRequest
import com.example.domain.repository.InventoryRepository
import com.example.domain.repository.UpdateUnitRequest
import com.example.domain.usecase.CreateUserRequest
import com.example.domain.usecase.StoreInitializationRequest
import com.example.ui.screens.pos.PosCatalogProductItem
import com.example.ui.screens.pos.PosFefoPreviewState
import com.example.ui.screens.pos.PosScreenContent
import com.example.ui.screens.pos.PosUiState
import com.example.ui.screens.pos.PosViewModel
import com.example.ui.theme.SmartGroceryTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

// =============================================================================
// الفئة 1: اختبارات ViewModel + Room الفعلية لربط الباركود في نقطة البيع (U7-C)
// =============================================================================
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase72U7CPosBarcodeViewModelTest {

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

    private data class U7cSeededEnv(
        val db: SmartGroceryDatabase,
        val container: AppContainer,
        val recoveryFlow: MutableStateFlow<Boolean>,
        val storeId: String,
        val owner: UserAccount,
        val defaultWarehouseId: String,
        val pcsUnitId: String,
        val cartonUnitId: String,
        val trackedProduct: Product,
        val untrackedProduct: Product,
        val basePrimaryBarcode: String,
        val baseSecondaryBarcode: String,
        val cartonBarcode: String,
        val untrackedBaseBarcode: String
    )

    private suspend fun createSeededEnv(): U7cSeededEnv {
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
                storeName = "بقالة اختبار U7-C",
                commercialRegistration = "CR-U7C",
                taxNumber = "300777666",
                phone = "0500000077",
                address = "جدة",
                currency = Currency.SAR,
                openingCapitalInput = "100000.00",
                defaultTaxRateInput = "5.00",
                ownerFullName = "مالك U7C",
                ownerUsername = "owner_u7c",
                ownerPin = "1234"
            )
        ) as AppResult.Success
        val storeId = initRes.data.storeId
        val owner = container.userRepository.getActiveUser(storeId)!!
        val defaultWh = container.inventoryRepository.getWarehouses(storeId).first { it.isDefault }

        val existingUnits = container.inventoryRepository.getUnits(storeId)
        val pcs = existingUnits.firstOrNull { it.code == "PCS" }
            ?: (container.inventoryRepository.createUnit(owner, storeId, "PCS", "حبة", false) as AppResult.Success).data
        val ctn = existingUnits.firstOrNull { it.code == "CTN" }
            ?: (container.inventoryRepository.createUnit(owner, storeId, "CTN", "كرتون", false) as AppResult.Success).data

        val trackedProduct = (container.inventoryRepository.createProduct(
            actor = owner,
            request = CreateProductRequest(
                storeId = storeId,
                sku = "MILK-U7C",
                name = "حليب طازج U7C",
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
                sku = "TISSUE-U7C",
                name = "مناديل U7C",
                baseUnitId = pcs.unitId,
                defaultSalePrice = BigDecimal("8.00"),
                taxRatePercent = null,
                minStockLevel = BigDecimal("1"),
                trackExpiry = false,
                allowFractionalQty = false
            )
        ) as AppResult.Success).data

        val basePrimaryBarcode = "6281000000011"
        val baseSecondaryBarcode = "6281000000012"
        val cartonBarcode = "6281000000066"
        val untrackedBaseBarcode = "6281000000099"

        assertTrue(
            container.manageCatalogUseCase.addBarcode(
                owner,
                AddBarcodeRequest(storeId, trackedProduct.productId, pcs.unitId, basePrimaryBarcode, isPrimary = true)
            ) is AppResult.Success
        )
        assertTrue(
            container.manageCatalogUseCase.addBarcode(
                owner,
                AddBarcodeRequest(storeId, trackedProduct.productId, pcs.unitId, baseSecondaryBarcode, isPrimary = false)
            ) is AppResult.Success
        )
        assertTrue(
            container.manageCatalogUseCase.addBarcode(
                owner,
                AddBarcodeRequest(storeId, trackedProduct.productId, ctn.unitId, cartonBarcode, isPrimary = false)
            ) is AppResult.Success
        )
        assertTrue(
            container.manageCatalogUseCase.addBarcode(
                owner,
                AddBarcodeRequest(storeId, untrackedProduct.productId, pcs.unitId, untrackedBaseBarcode, isPrimary = true)
            ) is AppResult.Success
        )

        // توريد مخزون صالح (3 + 5 = 8 حبات صالحة + 10 منتهية) للصنف المتتبع، و10 حبات لغير المتتبع
        val purchaseRes = container.inventoryRepository.postStockMovement(
            actor = owner,
            request = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = defaultWh.warehouseId,
                movementType = StockMovementType.PURCHASE_IN,
                referenceType = "PUR",
                referenceId = "PUR-U7C-1",
                idempotencyKey = "seed-u7c-pur-1",
                lines = listOf(
                    StockMovementLineInput(
                        productId = trackedProduct.productId,
                        inputUnitId = pcs.unitId,
                        inputQty = BigDecimal("10"),
                        inputUnitCostInSourceCurrency = BigDecimal("6.00"),
                        batchNumber = "B-EXPIRED",
                        expiryDateEpochDay = fixedTodayEpochDay - 3L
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

        return U7cSeededEnv(
            db = db,
            container = container,
            recoveryFlow = MutableStateFlow(false),
            storeId = storeId,
            owner = owner,
            defaultWarehouseId = defaultWh.warehouseId,
            pcsUnitId = pcs.unitId,
            cartonUnitId = ctn.unitId,
            trackedProduct = trackedProduct,
            untrackedProduct = untrackedProduct,
            basePrimaryBarcode = basePrimaryBarcode,
            baseSecondaryBarcode = baseSecondaryBarcode,
            cartonBarcode = cartonBarcode,
            untrackedBaseBarcode = untrackedBaseBarcode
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
    // U7C-VM-01: باركود الوحدة الأساسية (الأساسي والثانوي) وتراكم الكمية + D2-A + D3-A
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm01_baseUnitBarcode_addsAndAccumulatesQuantityAndEnforcesD3AInvalidLineGuard() = runBlocking {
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
            val collector = launch { posVm.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm.uiState.first { it.catalogRows.size == 2 && it.selectedWarehouseId != null } }

                // مسح الباركود الأساسي للوحدة الأساسية عبر الحقل -> يضيف 1 ويفرغ الحقل (D2-A)
                posVm.onBarcodeInputChange(env.basePrimaryBarcode)
                assertEquals(env.basePrimaryBarcode, posVm.uiState.value.barcodeInput)
                posVm.onSubmitBarcodeInput()

                val afterFirst = withTimeout(3_000L) {
                    posVm.uiState.first {
                        it.cartLines.size == 1 &&
                            it.fefoPreviewByProductId[env.trackedProduct.productId] is PosFefoPreviewState.Ready &&
                            it.barcodeInput.isEmpty()
                    }
                }
                assertEquals(env.pcsUnitId, afterFirst.cartLines.first().selectedUnit.unitId)
                assertEquals(0, afterFirst.cartLines.first().parsedQty!!.compareTo(BigDecimal("1")))
                assertNull(afterFirst.barcodeError)
                assertTrue(afterFirst.canSubmitSale)

                // مسح الباركود الثانوي لنفس الوحدة الأساسية -> يراكم الكمية على نفس السطر لتصبح 2
                posVm.onBarcodeInputChange(env.baseSecondaryBarcode)
                posVm.onSubmitBarcodeInput()

                val afterSecond = withTimeout(3_000L) {
                    posVm.uiState.first {
                        it.cartLines.size == 1 &&
                            it.cartLines.first().parsedQty?.compareTo(BigDecimal("2")) == 0 &&
                            it.fefoPreviewByProductId[env.trackedProduct.productId] is PosFefoPreviewState.Ready
                    }
                }
                assertEquals("2", afterSecond.cartLines.first().qtyInput)
                assertEquals("", afterSecond.barcodeInput)

                // D3-A: جعل كمية السطر غير صالحة (parsedQty == null) ثم إعادة مسح الباركود -> رفض صريح دون استبدال صامت
                val lineKey = afterSecond.cartLines.first().lineKey
                posVm.onUpdateLineQty(lineKey, "abc")
                withTimeout(3_000L) { posVm.uiState.first { it.cartLines.first().parsedQty == null } }

                posVm.onBarcodeInputChange(env.basePrimaryBarcode)
                posVm.onSubmitBarcodeInput()

                val rejectedD3A = withTimeout(3_000L) { posVm.uiState.first { it.barcodeError != null } }
                assertEquals("abc", rejectedD3A.cartLines.first().qtyInput)
                assertNull("D3-A must not overwrite invalid qty silently", rejectedD3A.cartLines.first().parsedQty)
                assertEquals(env.basePrimaryBarcode, rejectedD3A.barcodeInput)
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-02: باركود الوحدة الفرعية وسعر البيع الصحيح وتكامل FEFO Fail-Closed
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm02_subUnitBarcode_appliesSubUnitPriceAndFefoFailClosedAggregation() = runBlocking {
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
            val collector = launch { posVm.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm.uiState.first { it.catalogRows.size == 2 && it.selectedWarehouseId != null } }

                // مسح باركود الكرتون (6 حبات بسعر 55.00 + 15% ضريبة = 8.25 -> 63.25)
                posVm.onAddProductByBarcode(env.cartonBarcode)

                val withCarton = withTimeout(3_000L) {
                    posVm.uiState.first {
                        it.cartLines.size == 1 &&
                            it.fefoPreviewByProductId[env.trackedProduct.productId] is PosFefoPreviewState.Ready
                    }
                }
                val cartonLine = withCarton.cartLines.first()
                assertEquals(env.cartonUnitId, cartonLine.selectedUnit.unitId)
                assertEquals(0, cartonLine.selectedUnit.salePrice.compareTo(BigDecimal("55.00")))
                assertEquals(Money.of("55.00"), withCarton.estimatedSubtotal)
                assertEquals(Money.of("8.25"), withCarton.estimatedTaxTotal)
                assertEquals(Money.of("63.25"), withCarton.estimatedGrandTotal)
                assertTrue(withCarton.canSubmitSale)

                // مسح باركود الحبة لنفس الصنف -> سطر ثانٍ منفصل، ومجموع FEFO = 6 + 1 = 7 <= 8 (Ready)
                posVm.onAddProductByBarcode(env.basePrimaryBarcode)
                val withBothUnits = withTimeout(3_000L) {
                    posVm.uiState.first {
                        it.cartLines.size == 2 &&
                            (it.fefoPreviewByProductId[env.trackedProduct.productId] as? PosFefoPreviewState.Ready)
                                ?.requestedBaseQty?.compareTo(BigDecimal("7")) == 0
                    }
                }
                assertTrue(withBothUnits.canSubmitSale)

                // مسح كرتون إضافي (12 + 1 = 13 > 8 صالح) -> FEFO Fail-Closed يتحول إلى Insufficient ويحظر الترحيل
                posVm.onAddProductByBarcode(env.cartonBarcode)
                val insufficient = withTimeout(3_000L) {
                    posVm.uiState.first {
                        it.fefoPreviewByProductId[env.trackedProduct.productId] is PosFefoPreviewState.Insufficient
                    }
                }
                assertFalse("Exceeded valid FEFO stock must block submit", insufficient.canSubmitSale)
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-03: رفض الصنف المؤرشف وغير النشط دون تعديل السلة
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm03_archivedAndInactiveProducts_rejectedWithoutMutatingCart() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        try {
            // إنشاء صنف ثانٍ وأرشفته + صنف ثالث وتعطيله (isActive = false مع isArchived = false)
            val archivedProd = (env.container.inventoryRepository.createProduct(
                env.owner,
                CreateProductRequest(
                    storeId = env.storeId,
                    sku = "ARCH-01",
                    name = "صنف مؤرشف",
                    baseUnitId = env.pcsUnitId,
                    defaultSalePrice = BigDecimal("12.00")
                )
            ) as AppResult.Success).data
            assertTrue(
                env.container.manageCatalogUseCase.addBarcode(
                    env.owner,
                    AddBarcodeRequest(env.storeId, archivedProd.productId, env.pcsUnitId, "6289990001111", true)
                ) is AppResult.Success
            )
            assertTrue(
                env.container.manageCatalogUseCase.archiveProduct(env.owner, env.storeId, archivedProd.productId) is AppResult.Success
            )

            val inactiveProd = (env.container.inventoryRepository.createProduct(
                env.owner,
                CreateProductRequest(
                    storeId = env.storeId,
                    sku = "INACT-01",
                    name = "صنف غير نشط",
                    baseUnitId = env.pcsUnitId,
                    defaultSalePrice = BigDecimal("15.00")
                )
            ) as AppResult.Success).data
            assertTrue(
                env.container.manageCatalogUseCase.addBarcode(
                    env.owner,
                    AddBarcodeRequest(env.storeId, inactiveProd.productId, env.pcsUnitId, "6289990002222", true)
                ) is AppResult.Success
            )
            val rawInactiveEntity = env.db.productDao().getProductById(env.storeId, inactiveProd.productId)!!
            env.db.productDao().updateProduct(rawInactiveEntity.copy(isActive = false, isArchived = false))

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
                withTimeout(3_000L) { posVm.uiState.first { it.selectedWarehouseId != null } }

                posVm.onBarcodeInputChange("6289990001111")
                posVm.onSubmitBarcodeInput()
                val archivedState = withTimeout(3_000L) { posVm.uiState.first { it.barcodeError != null } }
                assertTrue(archivedState.cartLines.isEmpty())
                assertEquals("6289990001111", archivedState.barcodeInput)

                posVm.onBarcodeInputChange("6289990002222")
                posVm.onSubmitBarcodeInput()
                val inactiveState = withTimeout(3_000L) { posVm.uiState.first { it.barcodeError != null } }
                assertTrue(inactiveState.cartLines.isEmpty())
                assertEquals("6289990002222", inactiveState.barcodeInput)
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-04: رفض الوحدة أو التحويل غير النشط (بلا سقوط صامت للوحدة الأساسية)
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm04_inactiveUnitAndInactiveConversion_rejectedWithoutSilentFallbackToBaseUnit() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        try {
            // 1) وحدة فرعية ثانية سيتم تعطيلها عبر Catalog (unit.isActive = false)
            val packUnit = (env.container.inventoryRepository.createUnit(
                env.owner, env.storeId, "PCK", "شدة", false
            ) as AppResult.Success).data
            val prodWithPack = (env.container.inventoryRepository.createProduct(
                env.owner,
                CreateProductRequest(
                    storeId = env.storeId,
                    sku = "JUICE-U7C",
                    name = "عصير U7C",
                    baseUnitId = env.pcsUnitId,
                    defaultSalePrice = BigDecimal("5.00"),
                    additionalConversions = listOf(
                        AdditionalUnitConversionInput(
                            unitId = packUnit.unitId,
                            factorToBase = BigDecimal("4"),
                            salePrice = BigDecimal("18.00")
                        )
                    )
                )
            ) as AppResult.Success).data
            val packBarcode = "6285550004444"
            assertTrue(
                env.container.manageCatalogUseCase.addBarcode(
                    env.owner,
                    AddBarcodeRequest(env.storeId, prodWithPack.productId, packUnit.unitId, packBarcode, false)
                ) is AppResult.Success
            )
            // تعطيل وحدة الشدة مباشرةً في القاعدة لمحاكاة وحدة معطلة تاريخياً مرتبطة بباركود قائم
            env.db.openHelper.writableDatabase.execSQL(
                "UPDATE units_of_measure SET is_active = 0 WHERE unit_id = ?",
                arrayOf(packUnit.unitId)
            )

            // 2) تعطيل تحويل الكرتون للصنف المتتبع مباشرةً في القاعدة (conversion.isActive = false)
            val cartonConv = env.db.productDao().getUnitConversion(env.storeId, env.trackedProduct.productId, env.cartonUnitId)!!
            env.db.openHelper.writableDatabase.execSQL(
                "UPDATE product_unit_conversions SET is_active = 0 WHERE conversion_id = ?",
                arrayOf(cartonConv.conversionId)
            )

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
                withTimeout(3_000L) { posVm.uiState.first { it.selectedWarehouseId != null } }

                // مسح باركود الكرتون ذي التحويل المعطل -> رفض فوري وعدم السقوط الصامت للحبة
                posVm.onBarcodeInputChange(env.cartonBarcode)
                posVm.onSubmitBarcodeInput()
                val afterInactiveConv = withTimeout(3_000L) { posVm.uiState.first { it.barcodeError != null } }
                assertTrue("Inactive conversion must NOT silently fallback to base unit", afterInactiveConv.cartLines.isEmpty())
                assertEquals(env.cartonBarcode, afterInactiveConv.barcodeInput)

                // مسح باركود وحدة الشدة المعطلة -> رفض فوري وعدم السقوط الصامت للحبة
                posVm.onBarcodeInputChange(packBarcode)
                posVm.onSubmitBarcodeInput()
                val afterInactiveUnit = withTimeout(3_000L) { posVm.uiState.first { it.barcodeError != null } }
                assertTrue("Inactive UoM must NOT silently fallback to base unit", afterInactiveUnit.cartLines.isEmpty())
                assertEquals(packBarcode, afterInactiveUnit.barcodeInput)
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-05: رفض الباركود غير الموجود ومحارف التحكم + D6-B عدم الإضافة من onBarcodeInputChange
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm05_nonExistentBarcodeAndControlChars_rejectedAndRetainsInput() = runBlocking {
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
            val collector = launch { posVm.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm.uiState.first { it.selectedWarehouseId != null } }

                // D6-B: تمرير CR/LF إلى onBarcodeInputChange ينظفه فقط ولا ينفذ الإضافة تلقائياً
                posVm.onBarcodeInputChange("${env.basePrimaryBarcode}\r\n")
                delay(150L)
                assertEquals(env.basePrimaryBarcode, posVm.uiState.value.barcodeInput)
                assertTrue("D6-B must NOT auto-submit from onBarcodeInputChange", posVm.uiState.value.cartLines.isEmpty())

                // باركود غير موجود -> خطأ صريح + الاحتفاظ بالقيمة (D2-A)
                posVm.onBarcodeInputChange("9999999999999")
                posVm.onSubmitBarcodeInput()
                val notFound = withTimeout(3_000L) { posVm.uiState.first { it.barcodeError != null } }
                assertTrue(notFound.cartLines.isEmpty())
                assertEquals("9999999999999", notFound.barcodeInput)
                assertNull("Barcode error must stay isolated from lastError", notFound.lastError)

                // محارف تحكم غير صالحة -> رفض قبل DB
                posVm.onDismissBarcodeError()
                posVm.onAddProductByBarcode("628\u0007INVALID")
                val controlErr = withTimeout(3_000L) { posVm.uiState.first { it.barcodeError != null } }
                assertTrue(controlErr.cartLines.isEmpty())
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-06: عزل المتاجر (storeId) عند البحث بالباركود
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm06_storeIsolation_barcodeFromStoreBNotFoundInStoreA() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        try {
            // إنشاء متجر ثانٍ B وإدراج صنف وباركود فيه مباشرةً عبر Room للتحقق من عزل store_id
            val storeBRes = env.container.initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = "متجر ب المعزول",
                    commercialRegistration = "CR-B",
                    taxNumber = "300222111",
                    phone = "0500000022",
                    address = "الدمام",
                    currency = Currency.SAR,
                    openingCapitalInput = "50000.00",
                    defaultTaxRateInput = "15.00",
                    ownerFullName = "مالك ب",
                    ownerUsername = "owner_b",
                    ownerPin = "5678"
                )
            ) as AppResult.Success
            val storeBId = storeBRes.data.storeId
            val ownerB = env.container.userRepository.getActiveUser(storeBId)!!
            val pcsB = env.container.inventoryRepository.getUnits(storeBId).first { it.code == "PCS" }
            val prodB = (env.container.inventoryRepository.createProduct(
                ownerB,
                CreateProductRequest(
                    storeId = storeBId,
                    sku = "B-ONLY",
                    name = "صنف المتجر ب",
                    baseUnitId = pcsB.unitId,
                    defaultSalePrice = BigDecimal("25.00")
                )
            ) as AppResult.Success).data
            val storeBOnlyBarcode = "7770001112223"
            assertTrue(
                env.container.manageCatalogUseCase.addBarcode(
                    ownerB,
                    AddBarcodeRequest(storeBId, prodB.productId, pcsB.unitId, storeBOnlyBarcode, true)
                ) is AppResult.Success
            )

            // إبقاء المتجر الأول A هو المتجر النشط (أقدم createdAt أو الأول في observeActiveStore)
            val activeStore = env.container.storeRepository.observeActiveStore().first()!!
            val otherStoreBarcode = if (activeStore.storeId == env.storeId) storeBOnlyBarcode else env.basePrimaryBarcode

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
                withTimeout(3_000L) { posVm.uiState.first { it.storeId == activeStore.storeId && it.selectedWarehouseId != null } }

                posVm.onAddProductByBarcode(otherStoreBarcode)
                val errState = withTimeout(3_000L) { posVm.uiState.first { it.barcodeError != null } }
                assertTrue("Barcode from another store must NEVER leak into active store", errState.cartLines.isEmpty())
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-07: مصفوفة RBAC للأدوار الستة والمستخدم المعطّل
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm07_sixRoleRbacMatrixAndDeactivatedUser_enforcesExactScanPermissions() = runBlocking {
        val env = createSeededEnv()
        try {
            val manager = (env.container.manageUsersUseCase.createUser(
                env.storeId, env.owner, CreateUserRequest("مدير", "mgr_7c", UserRole.MANAGER, "1111")
            ) as AppResult.Success).data
            val clerk = (env.container.manageUsersUseCase.createUser(
                env.storeId, env.owner, CreateUserRequest("أمين مخزن", "clk_7c", UserRole.INVENTORY_CLERK, "2222")
            ) as AppResult.Success).data
            val cashier = (env.container.manageUsersUseCase.createUser(
                env.storeId, env.owner, CreateUserRequest("كاشير", "csh_7c", UserRole.CASHIER, "3333")
            ) as AppResult.Success).data
            val accountant = (env.container.manageUsersUseCase.createUser(
                env.storeId, env.owner, CreateUserRequest("محاسب", "acc_7c", UserRole.ACCOUNTANT, "4444")
            ) as AppResult.Success).data
            val viewer = (env.container.manageUsersUseCase.createUser(
                env.storeId, env.owner, CreateUserRequest("مشاهد", "viw_7c", UserRole.VIEWER, "5555")
            ) as AppResult.Success).data

            val matrix = listOf(
                env.owner to true,
                manager to true,
                clerk to true,
                cashier to true,
                accountant to false,
                viewer to false
            )

            for ((user, expectedAllowed) in matrix) {
                env.container.userRepository.switchActiveSession(env.storeId, user.userId, System.currentTimeMillis())
                val vmStore = ViewModelStore()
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
                    val ready = withTimeout(3_000L) {
                        posVm.uiState.first { it.activeUser?.userId == user.userId && it.selectedWarehouseId != null }
                    }
                    assertEquals("Role ${user.role} canScanBarcode", expectedAllowed, ready.canScanBarcode)
                    posVm.onAddProductByBarcode(env.untrackedBaseBarcode)
                    if (expectedAllowed) {
                        val added = withTimeout(3_000L) { posVm.uiState.first { it.cartLines.size == 1 } }
                        assertEquals(env.untrackedProduct.productId, added.cartLines.first().product.productId)
                    } else {
                        delay(150L)
                        assertTrue("Role ${user.role} must not mutate cart via barcode", posVm.uiState.value.cartLines.isEmpty())
                    }
                } finally {
                    collector.cancel()
                    vmStore.clear()
                }
            }

            // اختبار مستخدم معطّل (isActive = false)
            env.container.userRepository.switchActiveSession(env.storeId, cashier.userId, System.currentTimeMillis())
            env.container.userRepository.updateUserStatus(cashier.userId, false)
            val vmStore = ViewModelStore()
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
                val deactivated = withTimeout(3_000L) { posVm.uiState.first { it.activeUser?.isActive == false } }
                assertFalse(deactivated.canScanBarcode)
                posVm.onAddProductByBarcode(env.untrackedBaseBarcode)
                delay(150L)
                assertTrue(posVm.uiState.value.cartLines.isEmpty())
            } finally {
                collector.cancel()
                vmStore.clear()
            }
        } finally {
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-08: إثبات audit_logs Delta == 0 عند البحث الفاشل أو المرفوض أو غير المصرح به
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm08_failedAndDeniedBarcodeScans_produceZeroAuditLogDelta() = runBlocking {
        val env = createSeededEnv()
        try {
            val accountant = (env.container.manageUsersUseCase.createUser(
                env.storeId, env.owner, CreateUserRequest("محاسب تدقيق", "acc_aud", UserRole.ACCOUNTANT, "4444")
            ) as AppResult.Success).data
            val viewer = (env.container.manageUsersUseCase.createUser(
                env.storeId, env.owner, CreateUserRequest("مشاهد تدقيق", "viw_aud", UserRole.VIEWER, "5555")
            ) as AppResult.Success).data

            val totalBefore = env.db.auditLogDao().getAllLogsForStore(env.storeId).size
            val deniedBefore = env.db.auditLogDao().getAllLogsForStore(env.storeId)
                .count { it.action == AuditAction.PERMISSION_DENIED.name }

            // 1) مالك يمسح باركود غير موجود وباركود غير صالح
            run {
                val vmStore = ViewModelStore()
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
                    withTimeout(3_000L) { posVm.uiState.first { it.selectedWarehouseId != null } }
                    posVm.onAddProductByBarcode("UNKNOWN-BARCODE-000")
                    withTimeout(3_000L) { posVm.uiState.first { it.barcodeError != null } }
                    posVm.onAddProductByBarcode("BAD\u0000CTRL")
                } finally {
                    collector.cancel()
                    vmStore.clear()
                }
            }

            // 2) محاسب ومشاهد يحاولان مسح باركود صالح وغير صالح
            for (readOnlyUser in listOf(accountant, viewer)) {
                env.container.userRepository.switchActiveSession(env.storeId, readOnlyUser.userId, System.currentTimeMillis())
                val vmStore = ViewModelStore()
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
                    withTimeout(3_000L) { posVm.uiState.first { it.activeUser?.userId == readOnlyUser.userId } }
                    posVm.onAddProductByBarcode(env.basePrimaryBarcode)
                    posVm.onAddProductByBarcode("UNKNOWN-999")
                    delay(120L)
                    assertTrue(posVm.uiState.value.cartLines.isEmpty())
                } finally {
                    collector.cancel()
                    vmStore.clear()
                }
            }

            val logsAfter = env.db.auditLogDao().getAllLogsForStore(env.storeId)
            val totalAfter = logsAfter.size
            val deniedAfter = logsAfter.count { it.action == AuditAction.PERMISSION_DENIED.name }
            assertEquals("Total audit_logs Delta must be 0", 0, totalAfter - totalBefore)
            assertEquals("PERMISSION_DENIED audit_logs Delta must be 0", 0, deniedAfter - deniedBefore)
        } finally {
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-09: المسحات المتتابعة السريعة (طابور متسلسل + رفض الامتلاء الصريح)
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm09_rapidConsecutiveHidScans_processedSequentiallyInOrderAndBoundedQueueRejectsOverflow(): Unit = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        val processingOrder = Collections.synchronizedList(mutableListOf<String>())
        val firstScanEntered = CompletableDeferred<Unit>()
        val releaseFirstScan = CompletableDeferred<Unit>()
        val callCount = AtomicInteger(0)

        val gatedRepo = object : InventoryRepository by env.container.inventoryRepository {
            override suspend fun findProductByBarcode(storeId: String, barcode: String): Pair<Product, ProductBarcode>? {
                val n = callCount.incrementAndGet()
                processingOrder.add(barcode)
                if (n == 1) {
                    firstScanEntered.complete(Unit)
                    releaseFirstScan.await()
                }
                return env.container.inventoryRepository.findProductByBarcode(storeId, barcode)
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
                withTimeout(3_000L) { posVm.uiState.first { it.selectedWarehouseId != null } }

                // إرسال 5 مسحات سريعة متتابعة أثناء توقف المسحة الأولى
                val sequence = listOf(
                    env.basePrimaryBarcode,
                    env.untrackedBaseBarcode,
                    env.baseSecondaryBarcode,
                    env.cartonBarcode,
                    env.untrackedBaseBarcode
                )
                posVm.onAddProductByBarcode(sequence[0])
                withTimeout(3_000L) { firstScanEntered.await() }
                sequence.drop(1).forEach { posVm.onAddProductByBarcode(it) }

                // تحرير المسحة الأولى والتحقق من التنفيذ التسلسلي الكامل
                releaseFirstScan.complete(Unit)

                val settled = withTimeout(5_000L) {
                    posVm.uiState.first {
                        it.cartLines.size == 3 &&
                            !it.isScanningBarcode &&
                            it.cartLines.firstOrNull { l -> l.product.productId == env.trackedProduct.productId && l.selectedUnit.unitId == env.pcsUnitId }
                                ?.parsedQty?.compareTo(BigDecimal("2")) == 0 &&
                            it.cartLines.firstOrNull { l -> l.product.productId == env.trackedProduct.productId && l.selectedUnit.unitId == env.cartonUnitId }
                                ?.parsedQty?.compareTo(BigDecimal("1")) == 0 &&
                            it.cartLines.firstOrNull { l -> l.product.productId == env.untrackedProduct.productId }
                                ?.parsedQty?.compareTo(BigDecimal("2")) == 0
                    }
                }
                assertEquals("Sequential queue must preserve exact scan order", sequence, processingOrder.toList())
                assertFalse(settled.isScanningBarcode)
            } finally {
                collector.cancel()
            }

            // الجزء الثاني: اختبار امتلاء الطابور (سعة 32) برفض واضح دون إسقاط صامت
            val blockGate = CompletableDeferred<Unit>()
            val startedBlock = CompletableDeferred<Unit>()
            val blockedRepo = object : InventoryRepository by env.container.inventoryRepository {
                override suspend fun findProductByBarcode(storeId: String, barcode: String): Pair<Product, ProductBarcode>? {
                    startedBlock.complete(Unit)
                    blockGate.await()
                    return env.container.inventoryRepository.findProductByBarcode(storeId, barcode)
                }
            }
            val vmStore2 = ViewModelStore()
            val posVm2 = createVm(vmStore2, PosViewModel::class.java) {
                PosViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    inventoryRepository = blockedRepo,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay },
                    feedbackManager = FeedbackManager()
                )
            }
            val c2 = launch { posVm2.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm2.uiState.first { it.selectedWarehouseId != null } }
                posVm2.onAddProductByBarcode(env.untrackedBaseBarcode)
                withTimeout(3_000L) { startedBlock.await() }
                // ملء السعة (32) + إرسال طلبات إضافية لتفعيل خطأ الامتلاء
                repeat(PosViewModel.BARCODE_QUEUE_CAPACITY + 3) {
                    posVm2.onAddProductByBarcode(env.untrackedBaseBarcode)
                }
                val overflowState = withTimeout(3_000L) { posVm2.uiState.first { it.barcodeError != null } }
                assertTrue(
                    "Overflow must surface explicit queue-full error",
                    overflowState.barcodeError!!.contains("ممتلئ")
                )
                blockGate.complete(Unit)
            } finally {
                c2.cancel()
                vmStore2.clear()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-10: تبديل SessionScopeKey أثناء تعليق البحث -> إسقاط النتيجة المتأخرة وعودة isScanningBarcode == false
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm10_sessionScopeKeySwitchDuringInFlightLookup_dropsLateResultAndResetsScanningFlag() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        val lookupStarted = CompletableDeferred<Unit>()
        val releaseLookup = CompletableDeferred<Unit>()

        val gatedRepo = object : InventoryRepository by env.container.inventoryRepository {
            override suspend fun findProductByBarcode(storeId: String, barcode: String): Pair<Product, ProductBarcode>? {
                lookupStarted.complete(Unit)
                releaseLookup.await()
                return env.container.inventoryRepository.findProductByBarcode(storeId, barcode)
            }
        }

        try {
            val cashier = (env.container.manageUsersUseCase.createUser(
                env.storeId, env.owner, CreateUserRequest("كاشير التبديل", "csh_sw", UserRole.CASHIER, "2222")
            ) as AppResult.Success).data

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
                withTimeout(3_000L) { posVm.uiState.first { it.activeUser?.userId == env.owner.userId && it.selectedWarehouseId != null } }

                posVm.onBarcodeInputChange(env.untrackedBaseBarcode)
                posVm.onSubmitBarcodeInput()
                withTimeout(3_000L) { lookupStarted.await() }
                withTimeout(3_000L) { posVm.uiState.first { it.isScanningBarcode } }

                // تبديل المستخدم النشط قبل عودة النتيجة
                env.container.userRepository.switchActiveSession(env.storeId, cashier.userId, System.currentTimeMillis())
                val switched = withTimeout(3_000L) {
                    posVm.uiState.first { it.activeUser?.userId == cashier.userId }
                }
                assertFalse("isScanningBarcode must reset immediately on session switch", switched.isScanningBarcode)
                assertTrue(switched.barcodeInput.isEmpty())
                assertTrue(switched.cartLines.isEmpty())

                // تحرير البحث المتأخر والتأكد من إسقاطه بالكامل
                releaseLookup.complete(Unit)
                delay(200L)
                assertTrue("Late barcode result from previous user must be dropped", posVm.uiState.value.cartLines.isEmpty())
                assertFalse(posVm.uiState.value.isScanningBarcode)
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-11: تفعيل isRecoveryUnverified أثناء البحث + RecoveryUnverifiedException
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm11_recoveryUnverifiedDuringInFlightLookup_failsClosedAndResetsScanningFlag() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        val lookupStarted = CompletableDeferred<Unit>()
        val releaseLookup = CompletableDeferred<Unit>()

        val recoveryThrowingRepo = object : InventoryRepository by env.container.inventoryRepository {
            override suspend fun findProductByBarcode(storeId: String, barcode: String): Pair<Product, ProductBarcode>? {
                lookupStarted.complete(Unit)
                releaseLookup.await()
                throw RecoveryUnverifiedException("simulated recovery gate")
            }
        }

        try {
            val posVm = createVm(vmStore, PosViewModel::class.java) {
                PosViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    inventoryRepository = recoveryThrowingRepo,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay },
                    feedbackManager = FeedbackManager()
                )
            }
            val collector = launch { posVm.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm.uiState.first { it.selectedWarehouseId != null } }

                posVm.onBarcodeInputChange(env.untrackedBaseBarcode)
                posVm.onSubmitBarcodeInput()
                withTimeout(3_000L) { lookupStarted.await() }
                withTimeout(3_000L) { posVm.uiState.first { it.isScanningBarcode } }

                // تفعيل بوابة التعافي الحرج أثناء تعليق البحث
                env.recoveryFlow.value = true
                releaseLookup.complete(Unit)

                val blocked = withTimeout(3_000L) { posVm.uiState.first { it.isRecoveryUnverified } }
                assertFalse(blocked.canScanBarcode)
                assertFalse("isScanningBarcode must return false on recovery", blocked.isScanningBarcode)
                assertTrue(blocked.barcodeInput.isEmpty())
                assertNull(blocked.barcodeError)
                assertTrue(blocked.cartLines.isEmpty())

                // محاولة مسح إضافية أثناء Recovery تُرفض دون استثناء
                posVm.onAddProductByBarcode(env.basePrimaryBarcode)
                delay(120L)
                assertTrue(posVm.uiState.value.cartLines.isEmpty())
                assertFalse(posVm.uiState.value.isScanningBarcode)
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-12: حماية PendingSalePayload وVerbatim Retry عند فشل الباركود وإبطالها عند النجاح
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm12_pendingSalePayloadAndVerbatimRetry_preservedOnBarcodeErrorAndInvalidatedOnValidScan() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        var failNextPost = true

        val controlledRepo = object : InventoryRepository by env.container.inventoryRepository {
            override suspend fun postStockMovement(
                actor: UserAccount,
                request: PostStockMovementRequest
            ): AppResult<PostedStockMovementResult> {
                return if (failNextPost) {
                    failNextPost = false
                    AppResult.Error("خطأ عابر لإختبار Verbatim Retry", AppErrorCode.DATABASE_ERROR)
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
                    inventoryRepository = controlledRepo,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay },
                    feedbackManager = FeedbackManager(),
                    clockMillisProvider = { fixedTodayNoonMillis }
                )
            }
            val collector = launch { posVm.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm.uiState.first { it.selectedWarehouseId != null } }

                posVm.onAddProductByBarcode(env.untrackedBaseBarcode)
                withTimeout(3_000L) { posVm.uiState.first { it.canSubmitSale } }

                // ترحيل فاشل بـ DATABASE_ERROR يُبقي PendingSalePayload وcanRetryPendingSale == true
                posVm.submitSale()
                val retryable = withTimeout(3_000L) {
                    posVm.uiState.first { !it.isSubmitting && it.canRetryPendingSale }
                }
                val originalPayload = retryable.pendingSalePayload!!
                val originalLastError = retryable.lastError!!

                // مسح باركود غير موجود يجب ألا يمس PendingSalePayload أو lastError أو canRetryPendingSale
                posVm.onBarcodeInputChange("404-NOT-FOUND")
                posVm.onSubmitBarcodeInput()
                val afterFailedScan = withTimeout(3_000L) { posVm.uiState.first { it.barcodeError != null } }
                assertEquals(originalPayload, afterFailedScan.pendingSalePayload)
                assertEquals(originalPayload.cartFingerprint, afterFailedScan.pendingSalePayload?.cartFingerprint)
                assertEquals(originalLastError, afterFailedScan.lastError)
                assertTrue("canRetryPendingSale must remain true after failed barcode scan", afterFailedScan.canRetryPendingSale)
                assertEquals(1, afterFailedScan.cartLines.size)

                // مسح باركود صالح يغيّر السلة -> يجب أن يبطل PendingSalePayload القديم ويعيد حساب FEFO
                posVm.onBarcodeInputChange(env.basePrimaryBarcode)
                posVm.onSubmitBarcodeInput()
                val afterValidScan = withTimeout(3_000L) {
                    posVm.uiState.first {
                        it.cartLines.size == 2 &&
                            it.fefoPreviewByProductId[env.trackedProduct.productId] is PosFefoPreviewState.Ready
                    }
                }
                assertNull("Valid barcode scan changing cart must invalidate old PendingSalePayload", afterValidScan.pendingSalePayload)
                assertFalse(afterValidScan.canRetryPendingSale)
                assertNull(afterValidScan.barcodeError)
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-13: التعامل مع قائمة وحدات فارغة / كل الوحدات معطّلة دون انهيار
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm13_emptyUnitOptions_handledSafelyWithoutCrash() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()

        val emptyUnitsRepo = object : InventoryRepository by env.container.inventoryRepository {
            override suspend fun getUnits(storeId: String): List<UnitOfMeasure> = emptyList()
            override suspend fun getUnitConversions(storeId: String, productId: String): List<ProductUnitConversion> = emptyList()
        }

        try {
            val posVm = createVm(vmStore, PosViewModel::class.java) {
                PosViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    inventoryRepository = emptyUnitsRepo,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay },
                    feedbackManager = FeedbackManager()
                )
            }
            val collector = launch { posVm.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm.uiState.first { it.selectedWarehouseId != null } }

                posVm.onAddProductByBarcode(env.basePrimaryBarcode)
                val errState = withTimeout(3_000L) { posVm.uiState.first { it.barcodeError != null && !it.isScanningBarcode } }
                assertTrue("Empty unit list must not add invalid cart line or crash", errState.cartLines.isEmpty())
                assertFalse(errState.isScanningBarcode)
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-14: رفض الباركود الملتبس + إثبات قيد الفهرس الفريد (store_id, barcode)
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm14_ambiguousBarcodeAndUniqueStoreBarcodeConstraint_enforcedStrictly() = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        try {
            // 1) إثبات قيد الفهرس الفريد الفعلي في SQLite Schema v3 لمنع تكرار الباركود داخل نفس المتجر
            var uniqueConstraintFailed = false
            try {
                env.db.productDao().insertBarcode(
                    ProductBarcodeEntity(
                        barcodeId = "BRC-DUP-TEST",
                        storeId = env.storeId,
                        productId = env.untrackedProduct.productId,
                        unitId = env.pcsUnitId,
                        barcode = env.basePrimaryBarcode,
                        isPrimary = false,
                        createdAt = fixedTodayNoonMillis
                    )
                )
            } catch (_: Exception) {
                uniqueConstraintFailed = true
            }
            assertTrue("SQLite UNIQUE(store_id, barcode) must reject duplicate barcode in same store", uniqueConstraintFailed)

            // 2) إثبات رفض PosViewModel للبيانات الملتبسة (تضارب productId بين المنتج والباركود أو تحويلات متعارضة مكررة)
            val ambiguousRepo = object : InventoryRepository by env.container.inventoryRepository {
                override suspend fun findProductByBarcode(storeId: String, barcode: String): Pair<Product, ProductBarcode>? {
                    return if (barcode == "AMBIG-MISMATCH") {
                        env.trackedProduct to ProductBarcode(
                            barcodeId = "BRC-BAD",
                            storeId = env.storeId,
                            productId = env.untrackedProduct.productId, // تضارب مع trackedProduct.productId
                            unitId = env.pcsUnitId,
                            barcode = barcode,
                            isPrimary = false,
                            createdAt = fixedTodayNoonMillis
                        )
                    } else {
                        env.container.inventoryRepository.findProductByBarcode(storeId, barcode)
                    }
                }

                override suspend fun getUnitConversions(storeId: String, productId: String): List<ProductUnitConversion> {
                    if (productId == env.trackedProduct.productId) {
                        val c1 = ProductUnitConversion(
                            conversionId = "CONV-A",
                            storeId = storeId,
                            productId = productId,
                            unitId = env.cartonUnitId,
                            factorToBase = BigDecimal("6"),
                            salePrice = BigDecimal("55.00"),
                            isBaseUnit = false,
                            isActive = true,
                            createdAt = fixedTodayNoonMillis,
                            updatedAt = fixedTodayNoonMillis
                        )
                        val c2 = c1.copy(conversionId = "CONV-B", salePrice = BigDecimal("60.00"))
                        return listOf(c1, c2)
                    }
                    return env.container.inventoryRepository.getUnitConversions(storeId, productId)
                }
            }

            val posVm = createVm(vmStore, PosViewModel::class.java) {
                PosViewModel(
                    storeRepository = env.container.storeRepository,
                    userRepository = env.container.userRepository,
                    inventoryRepository = ambiguousRepo,
                    isRecoveryUnverifiedFlow = env.recoveryFlow,
                    currentEpochDayProvider = { fixedTodayEpochDay },
                    feedbackManager = FeedbackManager()
                )
            }
            val collector = launch { posVm.uiState.collect {} }
            try {
                withTimeout(3_000L) { posVm.uiState.first { it.selectedWarehouseId != null } }

                posVm.onAddProductByBarcode("AMBIG-MISMATCH")
                val mismatchState = withTimeout(3_000L) { posVm.uiState.first { it.barcodeError != null } }
                assertTrue(mismatchState.cartLines.isEmpty())

                posVm.onDismissBarcodeError()
                posVm.onAddProductByBarcode(env.cartonBarcode)
                val conflictConvState = withTimeout(3_000L) { posVm.uiState.first { it.barcodeError != null } }
                assertTrue("Conflicting duplicate conversions for barcode unit must be rejected", conflictConvState.cartLines.isEmpty())
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }

    // -------------------------------------------------------------------------
    // U7C-VM-15 (M1): إدخال باركود جديد B أثناء تعليق بحث A (بنجاح A وفشل A) + onAddProductByBarcode لا يمحو الحقل
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm15_m1BarcodeInputRevision_newInputBWhileAInFlight_preservesBOnASuccessAndSuppressesAError(): Unit = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        val barcodeA = env.basePrimaryBarcode
        val barcodeB = env.untrackedBaseBarcode
        val missingBarcodeA = "MISSING-A-M1-999"

        val aSuccessEntered = CompletableDeferred<Unit>()
        val aSuccessRelease = CompletableDeferred<Unit>()
        val aFailEntered = CompletableDeferred<Unit>()
        val aFailRelease = CompletableDeferred<Unit>()

        val gatedRepo = object : InventoryRepository by env.container.inventoryRepository {
            override suspend fun findProductByBarcode(storeId: String, barcode: String): Pair<Product, ProductBarcode>? {
                if (barcode == barcodeA && !aSuccessEntered.isCompleted) {
                    aSuccessEntered.complete(Unit)
                    aSuccessRelease.await()
                } else if (barcode == missingBarcodeA && !aFailEntered.isCompleted) {
                    aFailEntered.complete(Unit)
                    aFailRelease.await()
                }
                return env.container.inventoryRepository.findProductByBarcode(storeId, barcode)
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
                withTimeout(3_000L) { posVm.uiState.first { it.selectedWarehouseId != null } }

                // 1) نجاح A أثناء إدخال B في الحقل -> يُضاف A للسلة دون محو B، ثم إرسال B يضيفه ويفرّغ الحقل
                posVm.onBarcodeInputChange(barcodeA)
                posVm.onSubmitBarcodeInput()
                withTimeout(3_000L) { aSuccessEntered.await() }

                posVm.onBarcodeInputChange(barcodeB)
                val beforeReleaseSuccess = withTimeout(3_000L) { posVm.uiState.first { it.barcodeInput == barcodeB } }
                assertEquals(barcodeB, beforeReleaseSuccess.barcodeInput)

                aSuccessRelease.complete(Unit)
                val afterASuccess = withTimeout(3_000L) {
                    posVm.uiState.first { it.cartLines.size == 1 && !it.isScanningBarcode }
                }
                assertEquals(env.trackedProduct.productId, afterASuccess.cartLines.first().product.productId)
                assertEquals("M1: A success must NOT wipe newer input B", barcodeB, afterASuccess.barcodeInput)
                assertNull(afterASuccess.barcodeError)

                // إرسال B الموجود في الحقل -> يضيف B ويفرّغ الحقل
                posVm.onSubmitBarcodeInput()
                val afterBSuccess = withTimeout(3_000L) {
                    posVm.uiState.first { it.cartLines.size == 2 && !it.isScanningBarcode && it.barcodeInput.isEmpty() }
                }
                assertTrue(afterBSuccess.cartLines.any { it.product.productId == env.untrackedProduct.productId })
                assertEquals("", afterBSuccess.barcodeInput)
                assertNull(afterBSuccess.barcodeError)

                // 2) فشل A (غير موجود) أثناء إدخال باركود جديد -> لا يظهر خطأ A فوق الإدخال الجديد ويبقى الحقل سليماً
                posVm.onBarcodeInputChange(missingBarcodeA)
                posVm.onSubmitBarcodeInput()
                withTimeout(3_000L) { aFailEntered.await() }

                posVm.onBarcodeInputChange(env.cartonBarcode)
                withTimeout(3_000L) { posVm.uiState.first { it.barcodeInput == env.cartonBarcode } }

                aFailRelease.complete(Unit)
                withTimeout(3_000L) { posVm.uiState.first { !it.isScanningBarcode } }
                delay(120L)
                val afterAFail = posVm.uiState.value
                assertNull("M1: Stale error from failed A must NOT appear over newer input", afterAFail.barcodeError)
                assertEquals("M1: Newer input must remain intact after stale A failure", env.cartonBarcode, afterAFail.barcodeInput)

                // 3) استدعاء onAddProductByBarcode المباشر (clearInputOnSuccess = false) لا يمحو نص المستخدم الحالي في الحقل
                posVm.onAddProductByBarcode(env.untrackedBaseBarcode)
                val afterDirectAdd = withTimeout(3_000L) {
                    posVm.uiState.first {
                        it.cartLines.firstOrNull { l -> l.product.productId == env.untrackedProduct.productId }
                            ?.parsedQty?.compareTo(BigDecimal("2")) == 0 && !it.isScanningBarcode
                    }
                }
                assertEquals(
                    "Direct onAddProductByBarcode must not clear user's current field text",
                    env.cartonBarcode,
                    afterDirectAdd.barcodeInput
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
    // U7C-VM-16 (M1): تكرار النص نفسه (A ثم إعادة إدخال A أثناء تعليق المسحة الأولى) لا يمحو الإدخال الثاني
    // -------------------------------------------------------------------------
    @Test
    fun u7cVm16_m1BarcodeInputRevision_sameTextAReenteredWhileAInFlight_doesNotWipeSecondInput(): Unit = runBlocking {
        val env = createSeededEnv()
        val vmStore = ViewModelStore()
        val barcodeA = env.basePrimaryBarcode

        val firstAEntered = CompletableDeferred<Unit>()
        val firstARelease = CompletableDeferred<Unit>()
        val lookupCounter = AtomicInteger(0)

        val gatedRepo = object : InventoryRepository by env.container.inventoryRepository {
            override suspend fun findProductByBarcode(storeId: String, barcode: String): Pair<Product, ProductBarcode>? {
                if (barcode == barcodeA && lookupCounter.incrementAndGet() == 1) {
                    firstAEntered.complete(Unit)
                    firstARelease.await()
                }
                return env.container.inventoryRepository.findProductByBarcode(storeId, barcode)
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
                withTimeout(3_000L) { posVm.uiState.first { it.selectedWarehouseId != null } }

                // المسحة الأولى للباركود A وتوقيف استعلامها بالحاجز
                posVm.onBarcodeInputChange(barcodeA)
                posVm.onSubmitBarcodeInput()
                withTimeout(3_000L) { firstAEntered.await() }

                // تعديل وإعادة إدخال نفس النص A أثناء تعليق المسحة الأولى لرفع barcodeInputRevision
                posVm.onBarcodeInputChange("")
                posVm.onBarcodeInputChange(barcodeA)
                val reenteredState = withTimeout(3_000L) { posVm.uiState.first { it.barcodeInput == barcodeA } }
                assertEquals(barcodeA, reenteredState.barcodeInput)

                // تحرير المسحة الأولى -> تُضاف الكمية 1 دون محو الإدخال الثاني المطابق في النص
                firstARelease.complete(Unit)
                val afterFirstDone = withTimeout(3_000L) {
                    posVm.uiState.first { it.cartLines.size == 1 && !it.isScanningBarcode }
                }
                assertEquals(0, afterFirstDone.cartLines.first().parsedQty!!.compareTo(BigDecimal("1")))
                assertEquals(
                    "M1: First A completion must NOT wipe re-entered identical text A with higher revision",
                    barcodeA,
                    afterFirstDone.barcodeInput
                )

                // إرسال المسحة الثانية -> تتراكم الكمية إلى 2 ويُفرّغ الحقل عند تطابق الإصدار الجديد
                posVm.onSubmitBarcodeInput()
                val afterSecondDone = withTimeout(3_000L) {
                    posVm.uiState.first {
                        it.cartLines.size == 1 &&
                            it.cartLines.first().parsedQty?.compareTo(BigDecimal("2")) == 0 &&
                            !it.isScanningBarcode &&
                            it.barcodeInput.isEmpty()
                    }
                }
                assertEquals("", afterSecondDone.barcodeInput)
                assertNull(afterSecondDone.barcodeError)
            } finally {
                collector.cancel()
            }
        } finally {
            vmStore.clear()
            env.container.closeDatabase()
        }
    }
}

// =============================================================================
// الفئة 2: اختبارات Compose UI + Robolectric لشاشة نقطة البيع والباركود (U7-C)
// =============================================================================
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase72U7CPosBarcodeComposeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleUser(role: UserRole, isActive: Boolean = true) = UserAccount(
        userId = "u_${role.name}",
        storeId = "STR-U7C-UI",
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

    private fun sampleProduct(id: String = "P1") = Product(
        productId = id,
        storeId = "STR-U7C-UI",
        sku = "SKU-$id",
        name = "حليب طازج",
        baseUnitId = "U-PCS",
        defaultSalePrice = BigDecimal("10.00"),
        taxRatePercent = BigDecimal("15.00"),
        minStockLevel = BigDecimal("2"),
        trackExpiry = true,
        allowFractionalQty = false,
        createdAt = 1L,
        updatedAt = 1L
    )

    private fun sampleWarehouse() = Warehouse(
        warehouseId = "WH-1",
        storeId = "STR-U7C-UI",
        code = "MAIN",
        name = "المستودع الرئيسي",
        isDefault = true,
        isActive = true,
        createdAt = 1L,
        updatedAt = 1L
    )

    private fun baseUiState(
        role: UserRole = UserRole.CASHIER,
        barcodeInput: String = "",
        barcodeError: String? = null,
        isSubmitting: Boolean = false,
        isRecoveryUnverified: Boolean = false
    ) = PosUiState(
        storeId = "STR-U7C-UI",
        storeCurrency = Currency.SAR,
        activeUser = sampleUser(role),
        isRecoveryUnverified = isRecoveryUnverified,
        warehouses = listOf(sampleWarehouse()),
        selectedWarehouseId = "WH-1",
        catalogRows = listOf(PosCatalogProductItem(sampleProduct(), "حبة", BigDecimal("10"))),
        barcodeInput = barcodeInput,
        barcodeError = barcodeError,
        isSubmitting = isSubmitting,
        isLoading = false
    )

    private fun androidKeyEvent(action: Int, keyCode: Int, repeatCount: Int = 0): ComposeKeyEvent {
        val now = SystemClock.uptimeMillis()
        return ComposeKeyEvent(AndroidKeyEvent(now, now, action, keyCode, repeatCount))
    }

    // -------------------------------------------------------------------------
    // U7C-UI-01: الإدخال اليدوي وزر الإضافة (مع التحقق من الحد الأدنى 48.dp)
    // -------------------------------------------------------------------------
    @Test
    fun u7cUi01_manualInputAndSubmitButton_triggersCallbackAndHasMin48DpTouchTarget() {
        val inputState = mutableStateOf("")
        var submitCount = 0

        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = baseUiState(barcodeInput = inputState.value),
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
                    onOpenInventory = {},
                    onBarcodeInputChange = { inputState.value = it },
                    onSubmitBarcode = { submitCount++ }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_barcode_submit_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("pos_barcode_submit_button").assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag("pos_barcode_input").performTextInput("6281000000011")
        composeRule.waitForIdle()
        assertEquals("6281000000011", inputState.value)

        composeRule.onNodeWithTag("pos_barcode_submit_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(1, submitCount)
    }

    // -------------------------------------------------------------------------
    // U7C-UI-02: الإرسال عبر ImeAction.Done
    // -------------------------------------------------------------------------
    @Test
    fun u7cUi02_imeActionDone_submitsBarcodeOnce() {
        var submitCount = 0

        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = baseUiState(barcodeInput = "6281000000011"),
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
                    onOpenInventory = {},
                    onSubmitBarcode = { submitCount++ }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_barcode_input").performImeAction()
        composeRule.waitForIdle()
        assertEquals(1, submitCount)
    }

    // -------------------------------------------------------------------------
    // U7C-UI-03: الإرسال عبر KeyDown Enter
    // -------------------------------------------------------------------------
    @Test
    fun u7cUi03_keyDownEnter_submitsBarcodeOnce() {
        var submitCount = 0

        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = baseUiState(barcodeInput = "6281000000011"),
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
                    onOpenInventory = {},
                    onSubmitBarcode = { submitCount++ }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_barcode_input").performClick()
        composeRule.onNodeWithTag("pos_barcode_input").performKeyInput {
            pressKey(Key.Enter)
        }
        composeRule.waitForIdle()
        assertEquals(1, submitCount)
    }

    // -------------------------------------------------------------------------
    // U7C-UI-04: الإرسال عبر KeyDown NumPadEnter
    // -------------------------------------------------------------------------
    @Test
    fun u7cUi04_keyDownNumPadEnter_submitsBarcodeOnce() {
        var submitCount = 0

        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = baseUiState(barcodeInput = "6281000000066"),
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
                    onOpenInventory = {},
                    onSubmitBarcode = { submitCount++ }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_barcode_input").performClick()
        composeRule.onNodeWithTag("pos_barcode_input").performKeyInput {
            pressKey(Key.NumPadEnter)
        }
        composeRule.waitForIdle()
        assertEquals(1, submitCount)
    }

    // -------------------------------------------------------------------------
    // U7C-UI-05: منع التكرار عند repeatCount > 0 وعند KeyUp
    // -------------------------------------------------------------------------
    @Test
    fun u7cUi05_repeatCountGreaterThanZeroAndKeyUp_doNotTriggerDuplicateSubmission() {
        var submitCount = 0

        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = baseUiState(barcodeInput = "6281000000011"),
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
                    onOpenInventory = {},
                    onSubmitBarcode = { submitCount++ }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_barcode_input").performClick()
        composeRule.onNodeWithTag("pos_barcode_input").performKeyPress(
            androidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_ENTER, repeatCount = 0)
        )
        composeRule.onNodeWithTag("pos_barcode_input").performKeyPress(
            androidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_ENTER, repeatCount = 1)
        )
        composeRule.onNodeWithTag("pos_barcode_input").performKeyPress(
            androidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_NUMPAD_ENTER, repeatCount = 2)
        )
        composeRule.onNodeWithTag("pos_barcode_input").performKeyPress(
            androidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_ENTER, repeatCount = 0)
        )
        composeRule.onNodeWithTag("pos_barcode_input").performKeyPress(
            androidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_NUMPAD_ENTER, repeatCount = 0)
        )
        composeRule.waitForIdle()
        assertEquals("Only KeyDown with repeatCount==0 may submit", 1, submitCount)
    }

    // -------------------------------------------------------------------------
    // U7C-UI-06: منع الإضافة المزدوجة عند اجتماع KeyDown Enter وImeAction.Done لنفس المسحة
    // -------------------------------------------------------------------------
    @Test
    fun u7cUi06_keyDownEnterFollowedByImeActionDone_deduplicatesSingleScan() {
        var submitCount = 0

        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = baseUiState(barcodeInput = "6281000000011"),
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
                    onOpenInventory = {},
                    onSubmitBarcode = { submitCount++ }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_barcode_input").performClick()
        composeRule.onNodeWithTag("pos_barcode_input").performKeyPress(
            androidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_ENTER, repeatCount = 0)
        )
        // إطلاق ImeAction.Done فوراً بعد KeyDown Enter كما يحدث في بعض ماسحات HID -> يجب كبت المكرر
        composeRule.onNodeWithTag("pos_barcode_input").performImeAction()
        composeRule.waitForIdle()
        assertEquals("Combined KeyDown Enter + ImeAction.Done must submit exactly once", 1, submitCount)
    }

    // -------------------------------------------------------------------------
    // U7C-UI-07: إظهار خطأ الباركود والاحتفاظ بالقيمة (D2-A)
    // -------------------------------------------------------------------------
    @Test
    fun u7cUi07_barcodeError_displaysErrorTextAndRetainsEnteredValue() {
        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = baseUiState(
                        barcodeInput = "999000888",
                        barcodeError = "لم يتم العثور على صنف مطابق للباركود \"999000888\"."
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
        composeRule.onNodeWithTag("pos_barcode_input").assertTextContains("999000888")
        composeRule.onNodeWithTag("pos_barcode_error_text")
            .assertIsDisplayed()
            .assertTextContains("999000888", substring = true)
    }

    // -------------------------------------------------------------------------
    // U7C-UI-08: زر Clear يفرّغ القيمة ويمسح خطأ الباركود (D2-A)
    // -------------------------------------------------------------------------
    @Test
    fun u7cUi08_clearButton_clearsInputAndDismissesError() {
        val inputState = mutableStateOf("999000888")
        val errorState = mutableStateOf<String?>("باركود غير موجود")

        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = baseUiState(
                        barcodeInput = inputState.value,
                        barcodeError = errorState.value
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
                    onOpenInventory = {},
                    onBarcodeInputChange = { inputState.value = it },
                    onDismissBarcodeError = { errorState.value = null }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_barcode_clear_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("", inputState.value)
        assertNull(errorState.value)
        assertTrue(composeRule.onAllNodesWithTag("pos_barcode_error_text", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    // -------------------------------------------------------------------------
    // U7C-UI-09: RBAC وإخفاء حقل الباركود لأدوار القراءة فقط (D4-A)
    // -------------------------------------------------------------------------
    @Test
    fun u7cUi09_rbacReadOnlyRoles_hideBarcodeFieldAndKeepReadOnlyBanner() {
        val roleState = mutableStateOf(UserRole.ACCOUNTANT)

        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = baseUiState(role = roleState.value),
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

        for (role in listOf(UserRole.ACCOUNTANT, UserRole.VIEWER)) {
            composeRule.runOnIdle { roleState.value = role }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("pos_read_only_role_banner").performScrollTo().assertIsDisplayed()
            assertTrue(
                "Barcode input must be completely hidden for $role",
                composeRule.onAllNodesWithTag("pos_barcode_input", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            )
            assertTrue(
                "Barcode submit button must be completely hidden for $role",
                composeRule.onAllNodesWithTag("pos_barcode_submit_button", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            )
        }
    }

    // -------------------------------------------------------------------------
    // U7C-UI-10: Recovery وحجب حقل الباركود بالكامل
    // -------------------------------------------------------------------------
    @Test
    fun u7cUi10_recoveryUnverified_hidesBarcodeFieldAndShowsRecoveryBanner() {
        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = baseUiState(
                        role = UserRole.OWNER,
                        barcodeInput = "6281000000011",
                        isRecoveryUnverified = true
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
        composeRule.onNodeWithTag("pos_recovery_banner").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("pos_barcode_input", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("pos_barcode_submit_button", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    // -------------------------------------------------------------------------
    // U7C-UI-11: تعطيل حقل الباركود وزر الإضافة أثناء isSubmitting == true
    // -------------------------------------------------------------------------
    @Test
    fun u7cUi11_isSubmitting_disablesBarcodeInputAndSubmitButton() {
        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = baseUiState(
                        role = UserRole.OWNER,
                        barcodeInput = "6281000000011",
                        isSubmitting = true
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
        composeRule.onNodeWithTag("pos_barcode_input").assertIsNotEnabled()
        composeRule.onNodeWithTag("pos_barcode_submit_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("pos_barcode_clear_button").assertIsNotEnabled()
    }

    // -------------------------------------------------------------------------
    // U7C-UI-12: اتجاه RTL والحفاظ على testTags المرجعية لـ U6 + D6-B تنظيف CR/LF دون إرسال
    // -------------------------------------------------------------------------
    @Test
    fun u7cUi12_rtlDirectionAndAllU6ReferenceTestTags_preserved() {
        var capturedDirection: LayoutDirection? = null
        val inputState = mutableStateOf("")
        var submitCount = 0

        composeRule.setContent {
            SmartGroceryTheme {
                capturedDirection = LocalLayoutDirection.current
                PosScreenContent(
                    uiState = baseUiState(role = UserRole.OWNER, barcodeInput = inputState.value),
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
                    onOpenInventory = {},
                    onBarcodeInputChange = { inputState.value = it },
                    onSubmitBarcode = { submitCount++ }
                )
            }
        }

        composeRule.waitForIdle()
        assertEquals(LayoutDirection.Rtl, capturedDirection)
        composeRule.onNodeWithTag("pos_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("pos_barcode_input").assertIsDisplayed()
        composeRule.onNodeWithTag("pos_barcode_submit_button").assertIsDisplayed()
        composeRule.onNodeWithTag("pos_search_input").assertIsDisplayed()

        // D6-B: إدخال نص مع \n في onValueChange لا يستدعي onSubmitBarcode تلقائياً
        composeRule.onNodeWithTag("pos_barcode_input").performTextInput("628123\n")
        composeRule.waitForIdle()
        assertEquals("628123", inputState.value)
        assertEquals("D6-B must not auto-submit from CR/LF inside onValueChange", 0, submitCount)
    }

    // -------------------------------------------------------------------------
    // U7C-UI-13 (L4): مسحتان HID منفصلتان ومتتاليتان للباركود نفسه -> استدعاء onSubmitBarcode مرتين
    // -------------------------------------------------------------------------
    @Test
    fun u7cUi13_l4TwoConsecutiveSeparateHidScansOfSameBarcode_submitsTwice() {
        val sameBarcode = "6281000000011"
        val inputState = mutableStateOf("")
        val submittedValues = mutableListOf<String>()

        composeRule.setContent {
            SmartGroceryTheme {
                PosScreenContent(
                    uiState = baseUiState(role = UserRole.CASHIER, barcodeInput = inputState.value),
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
                    onOpenInventory = {},
                    onBarcodeInputChange = { inputState.value = it },
                    onSubmitBarcode = {
                        submittedValues.add(inputState.value)
                        // محاكاة تفريغ ViewModel للحقل عند قبول المسحة الأولى قبل وصول المسحة الثانية
                        inputState.value = ""
                    }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_barcode_input").performClick()

        // المسحة الأولى عبر HID: إدخال الباركود ثم KeyDown Enter (repeatCount=0) + KeyUp Enter
        composeRule.onNodeWithTag("pos_barcode_input").performTextInput(sameBarcode)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_barcode_input").performKeyPress(
            androidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_ENTER, repeatCount = 0)
        )
        composeRule.onNodeWithTag("pos_barcode_input").performKeyPress(
            androidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_ENTER, repeatCount = 0)
        )
        composeRule.waitForIdle()

        // المسحة الثانية المنفصلة مباشرةً للباركود نفسه عبر HID: إدخال نفس الباركود ثم KeyDown Enter + KeyUp Enter
        composeRule.onNodeWithTag("pos_barcode_input").performTextInput(sameBarcode)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_barcode_input").performKeyPress(
            androidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_ENTER, repeatCount = 0)
        )
        composeRule.onNodeWithTag("pos_barcode_input").performKeyPress(
            androidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_ENTER, repeatCount = 0)
        )
        composeRule.waitForIdle()

        assertEquals("Two separate HID scans of the same barcode must submit twice", 2, submittedValues.size)
        assertEquals(listOf(sameBarcode, sameBarcode), submittedValues)
    }
}
