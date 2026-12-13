package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.feedback.FeedbackManager
import com.example.core.feedback.FeedbackMessage
import com.example.core.money.Money
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.local.database.SmartGroceryDatabase
import com.example.di.AppContainer
import com.example.domain.model.AuditAction
import com.example.domain.model.Currency
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.Product
import com.example.domain.model.ProductBarcode
import com.example.domain.model.ProductCategory
import com.example.domain.model.ProductUnitConversion
import com.example.domain.model.StockMovementLineInput
import com.example.domain.model.StockMovementType
import com.example.domain.model.Store
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.AddBarcodeRequest
import com.example.domain.repository.AddUnitConversionRequest
import com.example.domain.repository.CatalogRepository
import com.example.domain.repository.CatalogSessionScopeKey
import com.example.domain.repository.CreateCategoryRequest
import com.example.domain.repository.CreateProductRequest
import com.example.domain.repository.CreateUnitRequest
import com.example.domain.repository.ProductCatalogLockInfo
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UpdateProductRequest
import com.example.domain.repository.UserRepository
import com.example.domain.usecase.CreateUserRequest
import com.example.domain.usecase.ManageCatalogUseCase
import com.example.domain.usecase.StoreInitializationRequest
import com.example.ui.screens.catalog.CatalogCategoryFilter
import com.example.ui.screens.catalog.CatalogDialogState
import com.example.ui.screens.catalog.CatalogTab
import com.example.ui.screens.catalog.CatalogUiState
import com.example.ui.screens.catalog.CatalogViewModel
import com.example.ui.screens.catalog.ProductArchiveFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase72U7B1CatalogViewModelTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixedTodayEpochDay: Long = 20_550L

    @Before
    fun setUpMainDispatcher() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun tearDownMainDispatcher() {
        Dispatchers.resetMain()
    }

    private data class SeededCatalogEnv(
        val db: SmartGroceryDatabase,
        val container: AppContainer,
        val storeId: String,
        val defaultWarehouseId: String,
        val owner: UserAccount,
        val manager: UserAccount,
        val inventoryClerk: UserAccount,
        val cashier: UserAccount,
        val accountant: UserAccount,
        val viewer: UserAccount,
        val pcsUnit: UnitOfMeasure,
        val ctnUnit: UnitOfMeasure,
        val boxUnit: UnitOfMeasure,
        val rootCategory: ProductCategory,
        val seededProduct: Product,
        val seededBarcode: ProductBarcode
    )

    private suspend fun createSeededEnv(): SeededCatalogEnv {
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
                storeName = "بقالة الاختبار U7-B1",
                commercialRegistration = "CR-U7B1",
                taxNumber = "300777888",
                phone = "770000000",
                address = "صنعاء",
                currency = Currency.YER_NEW,
                openingCapitalInput = "500000.00",
                defaultTaxRateInput = "5.00",
                ownerFullName = "المالك الرئيسي",
                ownerUsername = "owner_u7b1",
                ownerPin = "1234"
            )
        ) as AppResult.Success

        val storeId = initRes.data.storeId
        val owner = container.userRepository.getActiveUser(storeId)!!
        val defaultWh = container.inventoryRepository.getWarehouses(storeId).first { it.isDefault }

        suspend fun addRoleUser(username: String, fullName: String, role: UserRole): UserAccount {
            return (container.manageUsersUseCase.createUser(
                storeId = storeId,
                actor = owner,
                request = CreateUserRequest(
                    fullName = fullName,
                    username = username,
                    role = role,
                    pin = "2468"
                )
            ) as AppResult.Success).data
        }

        val manager = addRoleUser("mgr_u7b1", "مدير المتجر", UserRole.MANAGER)
        val clerk = addRoleUser("clerk_u7b1", "أمين المخزن", UserRole.INVENTORY_CLERK)
        val cashier = addRoleUser("cash_u7b1", "كاشير", UserRole.CASHIER)
        val accountant = addRoleUser("acc_u7b1", "محاسب", UserRole.ACCOUNTANT)
        val viewer = addRoleUser("view_u7b1", "مشاهد", UserRole.VIEWER)

        val existingUnits = container.inventoryRepository.getUnits(storeId)
        val pcs = existingUnits.firstOrNull { it.code == "PCS" }
            ?: (container.manageCatalogUseCase.createUnit(
                actor = owner,
                request = CreateUnitRequest(storeId, "PCS", "حبة", false)
            ) as AppResult.Success).data
        val ctn = existingUnits.firstOrNull { it.code == "CTN" }
            ?: (container.manageCatalogUseCase.createUnit(
                actor = owner,
                request = CreateUnitRequest(storeId, "CTN", "كرتون", false)
            ) as AppResult.Success).data
        val box = existingUnits.firstOrNull { it.code == "BOX" }
            ?: (container.manageCatalogUseCase.createUnit(
                actor = owner,
                request = CreateUnitRequest(storeId, "BOX", "صندوق", false)
            ) as AppResult.Success).data

        val rootCat = (container.manageCatalogUseCase.createCategory(
            actor = owner,
            request = CreateCategoryRequest(storeId = storeId, name = "الألبان والمشروبات", sortOrder = 1)
        ) as AppResult.Success).data

        val product = (container.manageCatalogUseCase.createProduct(
            actor = owner,
            request = CreateProductRequest(
                storeId = storeId,
                categoryId = rootCat.categoryId,
                sku = "SEED-01",
                name = "عصير برتقال طبيعي",
                baseUnitId = pcs.unitId,
                defaultSalePrice = BigDecimal("250.00"),
                taxRatePercent = BigDecimal("5.00"),
                minStockLevel = BigDecimal("4"),
                trackExpiry = true,
                allowFractionalQty = false
            )
        ) as AppResult.Success).data

        val barcode = (container.manageCatalogUseCase.addBarcode(
            actor = owner,
            request = AddBarcodeRequest(
                storeId = storeId,
                productId = product.productId,
                unitId = pcs.unitId,
                barcode = "6291000000011",
                isPrimary = true
            )
        ) as AppResult.Success).data

        return SeededCatalogEnv(
            db = db,
            container = container,
            storeId = storeId,
            defaultWarehouseId = defaultWh.warehouseId,
            owner = owner,
            manager = manager,
            inventoryClerk = clerk,
            cashier = cashier,
            accountant = accountant,
            viewer = viewer,
            pcsUnit = pcs,
            ctnUnit = ctn,
            boxUnit = box,
            rootCategory = rootCat,
            seededProduct = product,
            seededBarcode = barcode
        )
    }

    private suspend fun awaitState(
        vm: CatalogViewModel,
        predicate: (CatalogUiState) -> Boolean
    ): CatalogUiState = withTimeout(5_000L) {
        vm.uiState.first(predicate)
    }

    // =========================================================================
    // T1: تصفح الأدوار الستة مع audit_logs Delta == 0 وتأكيد RBAC والعملة
    // =========================================================================
    @Test
    fun t1_allSixRolesBrowseCatalogWithZeroAuditDeltaAndStrictRbac() = runBlocking {
        val env = createSeededEnv()
        try {
            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = env.container.userRepository,
                manageCatalogUseCase = env.container.manageCatalogUseCase,
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                val rolesAndExpectations = listOf(
                    env.owner to true,
                    env.manager to true,
                    env.inventoryClerk to true,
                    env.cashier to false,
                    env.accountant to false,
                    env.viewer to false
                )

                for ((actor, expectedCanManage) in rolesAndExpectations) {
                    env.container.userRepository.switchActiveSession(
                        storeId = env.storeId,
                        targetUserId = actor.userId,
                        loginTimestamp = System.currentTimeMillis()
                    )

                    val loaded = awaitState(vm) {
                        !it.isLoading &&
                            it.activeUser?.userId == actor.userId &&
                            it.products.any { p -> p.productId == env.seededProduct.productId }
                    }

                    val auditCountBefore = env.db.auditLogDao().getAllLogsForStore(env.storeId).size

                    assertTrue("يجب السماح بالقراءة لدور ${actor.role}", loaded.canReadCatalog)
                    assertEquals("صلاحية الإدارة لدور ${actor.role}", expectedCanManage, loaded.canManageCatalog)
                    assertEquals(Currency.YER_NEW, loaded.storeCurrency)

                    // تصفح جميع التبويبات والمرشّحات والبحث وتفاصيل الصنف
                    vm.onSelectTab(CatalogTab.CATEGORIES)
                    awaitState(vm) { it.selectedTab == CatalogTab.CATEGORIES && it.hierarchicalCategories.isNotEmpty() }
                    vm.onSelectTab(CatalogTab.UNITS)
                    awaitState(vm) { it.selectedTab == CatalogTab.UNITS && it.units.size >= 3 }
                    vm.onSelectTab(CatalogTab.PRODUCTS)
                    vm.onSearchQueryChange("برتقال")
                    awaitState(vm) { it.searchQuery == "برتقال" && it.products.size == 1 }
                    vm.onSearchQueryChange("")
                    vm.onArchiveFilterChange(ProductArchiveFilter.ARCHIVED_ONLY)
                    awaitState(vm) { it.archiveFilter == ProductArchiveFilter.ARCHIVED_ONLY && it.products.isEmpty() }
                    vm.onArchiveFilterChange(ProductArchiveFilter.ALL)
                    vm.onCategoryFilterChange(env.rootCategory.categoryId)
                    awaitState(vm) { it.selectedCategoryFilterId == env.rootCategory.categoryId && it.products.size == 1 }
                    vm.onCategoryFilterChange(CatalogCategoryFilter.UNCATEGORIZED)
                    awaitState(vm) { it.products.isEmpty() }
                    vm.onCategoryFilterChange(null)
                    vm.onArchiveFilterChange(ProductArchiveFilter.ACTIVE_ONLY)

                    vm.onSelectProduct(env.seededProduct.productId)
                    val detailState = awaitState(vm) { state ->
                        val detail = state.selectedProductDetail
                        detail != null &&
                            detail.product.productId == env.seededProduct.productId &&
                            detail.barcodes.size == 1 &&
                            (!expectedCanManage || (!detail.isLoadingLockInfo && detail.lockInfo != null))
                    }
                    assertEquals(env.seededBarcode.barcodeId, detailState.selectedProductDetail?.primaryBarcode?.barcodeId)

                    if (!expectedCanManage) {
                        // محاولات فتح الحوارات من الواجهة للأدوار غير المخولة تُرفض صامتاً بلا كتابة تدقيق
                        vm.onOpenCreateProductDialog()
                        vm.onOpenCreateCategoryDialog()
                        vm.onOpenCreateUnitDialog()
                        assertNull(vm.uiState.value.activeDialog)
                        assertNull(detailState.selectedProductDetail?.lockInfo)
                    }

                    val auditCountAfter = env.db.auditLogDao().getAllLogsForStore(env.storeId).size
                    assertEquals(
                        "يجب أن يكون audit_logs Delta == 0 أثناء التصفح لدور ${actor.role}",
                        auditCountBefore,
                        auditCountAfter
                    )
                }
            } finally {
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // T2: دورة حياة الصنف (إنشاء -> تعديل -> أرشفة -> مرشّحات -> إلغاء أرشفة)
    // =========================================================================
    @Test
    fun t2_productLifecycleCreateEditArchiveFiltersAndUnarchive() = runBlocking {
        val env = createSeededEnv()
        try {
            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = env.container.userRepository,
                manageCatalogUseCase = env.container.manageCatalogUseCase,
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                awaitState(vm) { !it.isLoading && it.canManageCatalog && it.units.isNotEmpty() }

                // 1. إنشاء صنف جديد عبر حوار الإنشاء
                vm.onOpenCreateProductDialog()
                vm.onUpdateProductDraft {
                    it.copy(
                        sku = "RICE-05",
                        name = "أرز بسمتي 5 كجم",
                        categoryId = env.rootCategory.categoryId,
                        baseUnitId = env.pcsUnit.unitId,
                        defaultSalePriceInput = "3500.50",
                        taxRatePercentInput = "",
                        minStockLevelInput = "2",
                        trackExpiry = false,
                        allowFractionalQty = false
                    )
                }
                vm.submitProductForm()

                val afterCreate = awaitState(vm) { state ->
                    state.activeDialog == null &&
                        state.products.any { it.sku == "RICE-05" } &&
                        state.selectedProductDetail?.product?.sku == "RICE-05" &&
                        state.selectedProductDetail.lockInfo != null
                }
                val created = afterCreate.products.first { it.sku == "RICE-05" }
                assertNull(created.taxRatePercent)

                // 2. تعديل الصنف
                vm.onOpenEditProductDialog(created)
                vm.onUpdateProductDraft {
                    it.copy(
                        name = "أرز بسمتي فاخر 5 كجم",
                        defaultSalePriceInput = "3750.00"
                    )
                }
                vm.submitProductForm()
                val afterEdit = awaitState(vm) { state ->
                    state.activeDialog == null &&
                        state.products.any { it.productId == created.productId && it.name == "أرز بسمتي فاخر 5 كجم" }
                }
                val edited = afterEdit.products.first { it.productId == created.productId }
                assertEquals(0, BigDecimal("3750.00").compareTo(edited.defaultSalePrice))

                // 3. أرشفة الصنف وفحص مرشّحات ACTIVE_ONLY / ARCHIVED_ONLY / ALL
                vm.onOpenArchiveProductConfirm(edited)
                assertTrue(vm.uiState.value.activeDialog is CatalogDialogState.ConfirmArchiveProduct)
                vm.confirmArchiveProduct()

                val activeList = awaitState(vm) { state ->
                    state.activeDialog == null &&
                        state.archiveFilter == ProductArchiveFilter.ACTIVE_ONLY &&
                        state.products.none { it.productId == created.productId } &&
                        state.archivedProductCount == 1
                }
                assertEquals(1, activeList.archivedProductCount)

                vm.onArchiveFilterChange(ProductArchiveFilter.ARCHIVED_ONLY)
                val archivedOnly = awaitState(vm) { state ->
                    state.archiveFilter == ProductArchiveFilter.ARCHIVED_ONLY &&
                        state.products.size == 1 &&
                        state.products.first().productId == created.productId
                }
                assertTrue(archivedOnly.products.first().isArchived)

                vm.onArchiveFilterChange(ProductArchiveFilter.ALL)
                val allList = awaitState(vm) { state ->
                    state.archiveFilter == ProductArchiveFilter.ALL &&
                        state.products.any { it.productId == created.productId } &&
                        state.products.any { it.productId == env.seededProduct.productId }
                }
                assertEquals(2, allList.products.size)

                // 4. إلغاء الأرشفة
                val archivedItem = allList.products.first { it.productId == created.productId }
                vm.onOpenUnarchiveProductConfirm(archivedItem)
                assertTrue(vm.uiState.value.activeDialog is CatalogDialogState.ConfirmUnarchiveProduct)
                vm.confirmUnarchiveProduct()

                vm.onArchiveFilterChange(ProductArchiveFilter.ACTIVE_ONLY)
                val afterUnarchive = awaitState(vm) { state ->
                    state.activeDialog == null &&
                        state.archiveFilter == ProductArchiveFilter.ACTIVE_ONLY &&
                        state.products.any { it.productId == created.productId && !it.isArchived } &&
                        state.archivedProductCount == 0
                }
                assertEquals(2, afterUnarchive.activeProductCount)
            } finally {
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // T3: أقفال ProductCatalogLockInfo (صنف جديد / باركود / تحويل فرعي / تاريخ مخزني)
    // =========================================================================
    @Test
    fun t3_productCatalogLockInfoReflectsBarcodeConversionAndStockHistory() = runBlocking {
        val env = createSeededEnv()
        try {
            val freshProduct = (env.container.manageCatalogUseCase.createProduct(
                actor = env.owner,
                request = CreateProductRequest(
                    storeId = env.storeId,
                    sku = "LOCK-TEST-01",
                    name = "منتج اختبار الأقفال",
                    baseUnitId = env.pcsUnit.unitId,
                    defaultSalePrice = BigDecimal("100.00"),
                    trackExpiry = false
                )
            ) as AppResult.Success).data

            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = env.container.userRepository,
                manageCatalogUseCase = env.container.manageCatalogUseCase,
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                awaitState(vm) { !it.isLoading && it.products.any { p -> p.productId == freshProduct.productId } }

                // الحالة 1: صنف جديد بلا تاريخ أو تحويلات أو باركود
                vm.onSelectProduct(freshProduct.productId)
                val state1 = awaitState(vm) {
                    val d = it.selectedProductDetail
                    d != null && d.product.productId == freshProduct.productId && !d.isLoadingLockInfo && d.lockInfo != null
                }
                assertTrue(state1.selectedProductDetail!!.editLocks.canEditBaseUnit)
                assertTrue(state1.selectedProductDetail.editLocks.canEditTrackExpiry)
                assertNull(state1.selectedProductDetail.editLocks.baseUnitLockReason)

                // الحالة 2: إضافة باركود على الوحدة الأساسية -> يقفل baseUnit فقط مع سبب صريح
                vm.onOpenAddBarcodeDialog(freshProduct)
                vm.onUpdateBarcodeDraft { it.copy(barcodeInput = "6292000000011", unitId = env.pcsUnit.unitId) }
                vm.submitBarcodeForm()

                val state2 = awaitState(vm) {
                    val d = it.selectedProductDetail
                    d != null && d.barcodes.size == 1 && !d.isLoadingLockInfo && d.lockInfo?.canEditBaseUnit == false
                }
                assertFalse(state2.selectedProductDetail!!.editLocks.canEditBaseUnit)
                assertTrue(state2.selectedProductDetail.editLocks.canEditTrackExpiry)
                assertTrue(state2.selectedProductDetail.editLocks.baseUnitLockReason!!.contains("باركود"))

                // حذف الباركود ثم إضافة تحويل فرعي -> يقفل baseUnit بسبب التحويل الفرعي
                val addedBarcode = state2.selectedProductDetail.barcodes.first()
                vm.onOpenDeleteBarcodeConfirm(freshProduct, addedBarcode)
                vm.confirmDeleteBarcode()
                awaitState(vm) { it.selectedProductDetail?.barcodes?.isEmpty() == true && !it.selectedProductDetail.isLoadingLockInfo }

                vm.onOpenAddConversionDialog(freshProduct)
                vm.onUpdateConversionDraft {
                    it.copy(
                        unitId = env.ctnUnit.unitId,
                        factorToBaseInput = "12",
                        salePriceInput = "1100.00"
                    )
                }
                vm.submitConversionForm()

                val state3 = awaitState(vm) {
                    val d = it.selectedProductDetail
                    d != null && d.conversions.size == 2 && !d.isLoadingLockInfo && d.lockInfo?.canEditBaseUnit == false
                }
                assertFalse(state3.selectedProductDetail!!.editLocks.canEditBaseUnit)
                assertTrue(state3.selectedProductDetail.editLocks.canEditTrackExpiry)
                assertTrue(state3.selectedProductDetail.editLocks.baseUnitLockReason!!.contains("تحويلات"))

                // الحالة 4: بعد ترحيل حركة مخزون (PURCHASE_IN) -> يقفل baseUnit وtrackExpiry معاً
                val moveRes = env.container.inventoryRepository.postStockMovement(
                    actor = env.owner,
                    request = PostStockMovementRequest(
                        storeId = env.storeId,
                        warehouseId = env.defaultWarehouseId,
                        movementType = StockMovementType.PURCHASE_IN,
                        referenceType = "PUR",
                        referenceId = "PUR-LOCK-1",
                        idempotencyKey = "u7b1-lock-pur-1",
                        lines = listOf(
                            StockMovementLineInput(
                                productId = freshProduct.productId,
                                inputUnitId = env.pcsUnit.unitId,
                                inputQty = BigDecimal("5"),
                                inputUnitCostInSourceCurrency = BigDecimal("70.00")
                            )
                        )
                    )
                )
                assertTrue(moveRes is AppResult.Success)

                vm.onRefreshSelectedProductLocks()
                val state4 = awaitState(vm) {
                    val d = it.selectedProductDetail
                    d != null && !d.isLoadingLockInfo && d.lockInfo?.hasStockHistory == true
                }
                assertFalse(state4.selectedProductDetail!!.editLocks.canEditBaseUnit)
                assertFalse(state4.selectedProductDetail.editLocks.canEditTrackExpiry)
                assertTrue(state4.selectedProductDetail.editLocks.baseUnitLockReason!!.contains("تاريخ مخزني"))
                assertTrue(state4.selectedProductDetail.editLocks.trackExpiryLockReason!!.contains("FEFO"))
            } finally {
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // T4: قرار E5 للوحدات والتحويلات (حذف غير المستخدم + أقفال المستخدم/الافتراضي/الباركود)
    // =========================================================================
    @Test
    fun t4_decisionE5UnitsAndConversionDeleteAndFactorLocks() = runBlocking {
        val env = createSeededEnv()
        try {
            val product = (env.container.manageCatalogUseCase.createProduct(
                actor = env.owner,
                request = CreateProductRequest(
                    storeId = env.storeId,
                    sku = "E5-PROD-01",
                    name = "منتج اختبار E5",
                    baseUnitId = env.pcsUnit.unitId,
                    defaultSalePrice = BigDecimal("50.00"),
                    trackExpiry = false
                )
            ) as AppResult.Success).data

            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = env.container.userRepository,
                manageCatalogUseCase = env.container.manageCatalogUseCase,
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                awaitState(vm) { !it.isLoading && it.products.any { p -> p.productId == product.productId } }

                // 1. إنشاء وتعديل وحدة قياس (قرار E5: لا تعطيل، وتبقى isActive = true)
                vm.onOpenCreateUnitDialog()
                vm.onUpdateUnitDraft { it.copy(code = "BND", nameAr = "ربطة", allowFractionalQty = false) }
                vm.submitUnitForm()
                val afterUnitCreate = awaitState(vm) { s -> s.activeDialog == null && s.units.any { it.code == "BND" } }
                val pktUnit = afterUnitCreate.units.first { it.code == "BND" }
                assertTrue(pktUnit.isActive)

                vm.onOpenEditUnitDialog(pktUnit)
                vm.onUpdateUnitDraft { it.copy(nameAr = "ربطة صغيرة", allowFractionalQty = true) }
                vm.submitUnitForm()
                val afterUnitEdit = awaitState(vm) { s ->
                    s.activeDialog == null && s.units.any { it.unitId == pktUnit.unitId && it.nameAr == "ربطة صغيرة" }
                }
                assertTrue(afterUnitEdit.units.first { it.unitId == pktUnit.unitId }.isActive)

                // 2. اختيار الصنف وإضافة تحويل فرعي (BND) غير مستخدم -> قابل للتعديل والحذف
                vm.onSelectProduct(product.productId)
                awaitState(vm) { it.selectedProductDetail?.lockInfo != null && !it.selectedProductDetail.isLoadingLockInfo }

                vm.onOpenAddConversionDialog(product)
                vm.onUpdateConversionDraft {
                    it.copy(unitId = pktUnit.unitId, factorToBaseInput = "6", salePriceInput = "280.00")
                }
                vm.submitConversionForm()

                val withPkt = awaitState(vm) { s ->
                    val d = s.selectedProductDetail
                    d != null && d.conversionStates.any { it.conversion.unitId == pktUnit.unitId } && !d.isLoadingLockInfo
                }
                val pktState = withPkt.selectedProductDetail!!.conversionStates.first { it.conversion.unitId == pktUnit.unitId }
                assertTrue(pktState.canEditFactor)
                assertTrue(pktState.canDelete)

                // حذف التحويل غير المستخدم ينجح
                vm.onOpenDeleteConversionConfirm(product, pktState.conversion)
                assertTrue(vm.uiState.value.activeDialog is CatalogDialogState.ConfirmDeleteConversion)
                vm.confirmDeleteConversion()
                awaitState(vm) { s ->
                    val d = s.selectedProductDetail
                    d != null && d.conversions.none { it.unitId == pktUnit.unitId } && !d.isLoadingLockInfo
                }

                // 3. تحويل معيّن كافتراضي بيع (BOX) -> يُمنع حذفه مع سبب واضح
                vm.onOpenAddConversionDialog(product)
                vm.onUpdateConversionDraft {
                    it.copy(
                        unitId = env.boxUnit.unitId,
                        factorToBaseInput = "10",
                        salePriceInput = "480.00",
                        isDefaultSaleUnit = true
                    )
                }
                vm.submitConversionForm()
                val withBox = awaitState(vm) { s ->
                    val d = s.selectedProductDetail
                    d != null && d.conversionStates.any { it.conversion.unitId == env.boxUnit.unitId } && !d.isLoadingLockInfo
                }
                val boxState = withBox.selectedProductDetail!!.conversionStates.first { it.conversion.unitId == env.boxUnit.unitId }
                assertFalse(boxState.canDelete)
                assertTrue(boxState.deleteLockReason!!.contains("افتراضية"))

                // 4. تحويل فرعي (CTN) مرتبط بباركود -> يُمنع حذفه بسبب الباركود
                vm.onOpenAddConversionDialog(product)
                vm.onUpdateConversionDraft {
                    it.copy(unitId = env.ctnUnit.unitId, factorToBaseInput = "24", salePriceInput = "1150.00")
                }
                vm.submitConversionForm()
                awaitState(vm) { s ->
                    s.selectedProductDetail?.conversions?.any { it.unitId == env.ctnUnit.unitId } == true &&
                        !s.selectedProductDetail.isLoadingLockInfo
                }

                vm.onOpenAddBarcodeDialog(product)
                vm.onUpdateBarcodeDraft { it.copy(barcodeInput = "6293000000024", unitId = env.ctnUnit.unitId) }
                vm.submitBarcodeForm()
                val withCtnBarcode = awaitState(vm) { s ->
                    val d = s.selectedProductDetail
                    d != null && d.barcodes.any { it.unitId == env.ctnUnit.unitId } && !d.isLoadingLockInfo
                }
                val ctnBarcodeState = withCtnBarcode.selectedProductDetail!!.conversionStates.first { it.conversion.unitId == env.ctnUnit.unitId }
                assertFalse(ctnBarcodeState.canDelete)
                assertTrue(ctnBarcodeState.deleteLockReason!!.contains("باركود"))

                // 5. بعد ترحيل حركة مخزون بوحدة CTN -> يُقفل تعديل factorToBase وحذف التحويل
                val purRes = env.container.inventoryRepository.postStockMovement(
                    actor = env.owner,
                    request = PostStockMovementRequest(
                        storeId = env.storeId,
                        warehouseId = env.defaultWarehouseId,
                        movementType = StockMovementType.PURCHASE_IN,
                        referenceType = "PUR",
                        referenceId = "PUR-E5-CTN",
                        idempotencyKey = "u7b1-e5-ctn-1",
                        lines = listOf(
                            StockMovementLineInput(
                                productId = product.productId,
                                inputUnitId = env.ctnUnit.unitId,
                                inputQty = BigDecimal("2"),
                                inputUnitCostInSourceCurrency = BigDecimal("900.00")
                            )
                        )
                    )
                )
                assertTrue(purRes is AppResult.Success)
                vm.onRefreshSelectedProductLocks()

                val afterCtnMovement = awaitState(vm) { s ->
                    val d = s.selectedProductDetail
                    d != null && !d.isLoadingLockInfo && env.ctnUnit.unitId in d.lockInfo?.lockedConversionUnitIds.orEmpty()
                }
                val ctnLocked = afterCtnMovement.selectedProductDetail!!.conversionStates.first { it.conversion.unitId == env.ctnUnit.unitId }
                assertFalse(ctnLocked.canEditFactor)
                assertFalse(ctnLocked.canDelete)
                assertTrue(ctnLocked.factorLockReason!!.contains("حركات مخزون"))
                assertTrue(ctnLocked.deleteLockReason!!.contains("E5"))

                // محاولة فتح حوار الحذف لتحويل مقفل لا تفتح ConfirmDeleteConversion بل تعرض inlineError
                vm.onOpenDeleteConversionConfirm(product, ctnLocked.conversion)
                assertNull(vm.uiState.value.activeDialog)
                assertNotNull(vm.uiState.value.inlineError)
            } finally {
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // T5: التصنيفات الهرمية واستبعاد الذات والأحفاد (forbiddenParentIds)
    // =========================================================================
    @Test
    fun t5_hierarchicalCategoriesAndCyclePreventionForbiddenParents() = runBlocking {
        val env = createSeededEnv()
        try {
            val child = (env.container.manageCatalogUseCase.createCategory(
                actor = env.owner,
                request = CreateCategoryRequest(
                    storeId = env.storeId,
                    name = "عصائر طازجة",
                    parentCategoryId = env.rootCategory.categoryId,
                    sortOrder = 2
                )
            ) as AppResult.Success).data

            val grandchild = (env.container.manageCatalogUseCase.createCategory(
                actor = env.owner,
                request = CreateCategoryRequest(
                    storeId = env.storeId,
                    name = "عصائر حمضيات",
                    parentCategoryId = child.categoryId,
                    sortOrder = 3
                )
            ) as AppResult.Success).data

            val sibling = (env.container.manageCatalogUseCase.createCategory(
                actor = env.owner,
                request = CreateCategoryRequest(
                    storeId = env.storeId,
                    name = "المخبوزات",
                    parentCategoryId = null,
                    sortOrder = 4
                )
            ) as AppResult.Success).data

            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = env.container.userRepository,
                manageCatalogUseCase = env.container.manageCatalogUseCase,
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                val state = awaitState(vm) { !it.isLoading && it.hierarchicalCategories.size == 4 }
                val depthById = state.hierarchicalCategories.associate { it.category.categoryId to it.depth }
                assertEquals(0, depthById[env.rootCategory.categoryId])
                assertEquals(1, depthById[child.categoryId])
                assertEquals(2, depthById[grandchild.categoryId])
                assertEquals(0, depthById[sibling.categoryId])

                // عند تعديل الجذر: يجب استبعاد الذات + الابن + الحفيد وإبقاء الشقيق متاحاً
                vm.onOpenEditCategoryDialog(env.rootCategory)
                val dialogState = awaitState(vm) { it.activeDialog is CatalogDialogState.CategoryForm }
                val draft = (dialogState.activeDialog as CatalogDialogState.CategoryForm).draft
                assertEquals(
                    setOf(env.rootCategory.categoryId, child.categoryId, grandchild.categoryId),
                    draft.forbiddenParentIds
                )
                val allowedParents = dialogState.availableParentCategoriesFor(draft).map { it.categoryId }
                assertEquals(listOf(sibling.categoryId), allowedParents)

                // استكمال M3 (T5): محاولة فرض أب دائري (الحفيد كأب للجذر) عبر submitCategoryForm تُرفض دون كتابة
                val auditBeforeCycleAttempt = env.db.auditLogDao().getAllLogsForStore(env.storeId).size
                vm.onUpdateCategoryDraft { it.copy(parentCategoryId = grandchild.categoryId) }
                vm.submitCategoryForm()
                val afterCycleReject = awaitState(vm) { s ->
                    !s.isSubmitting &&
                        (s.activeDialog as? CatalogDialogState.CategoryForm)?.draft?.validationError != null
                }
                val rejectError = (afterCycleReject.activeDialog as CatalogDialogState.CategoryForm).draft.validationError
                assertNotNull(rejectError)
                assertTrue(rejectError!!.contains("كتصنيف أب"))

                // التحقق من عدم تنفيذ أي كتابة وبقاء بنية التصنيفات سليمة تماماً في القاعدة
                val persistedRoot = env.db.catalogDao().getCategoryById(env.storeId, env.rootCategory.categoryId)!!
                assertNull(persistedRoot.parentCategoryId)
                assertEquals(auditBeforeCycleAttempt, env.db.auditLogDao().getAllLogsForStore(env.storeId).size)
                assertEquals(4, env.db.catalogDao().getCategories(env.storeId).size)
            } finally {
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // T6: حذف الباركود الأساسي -> primaryBarcode == null بلا استثناء -> تعيين آخر كأساسي
    // =========================================================================
    @Test
    fun t6_deletePrimaryBarcodeLeavesZeroPrimarySafelyThenPromoteAnother() = runBlocking {
        val env = createSeededEnv()
        try {
            val secondBarcode = (env.container.manageCatalogUseCase.addBarcode(
                actor = env.owner,
                request = AddBarcodeRequest(
                    storeId = env.storeId,
                    productId = env.seededProduct.productId,
                    unitId = env.pcsUnit.unitId,
                    barcode = "6291000000022",
                    isPrimary = false
                )
            ) as AppResult.Success).data

            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = env.container.userRepository,
                manageCatalogUseCase = env.container.manageCatalogUseCase,
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                awaitState(vm) { !it.isLoading && it.products.isNotEmpty() }
                vm.onSelectProduct(env.seededProduct.productId)
                val beforeDelete = awaitState(vm) { it.selectedProductDetail?.barcodes?.size == 2 }
                assertEquals(env.seededBarcode.barcodeId, beforeDelete.selectedProductDetail?.primaryBarcode?.barcodeId)

                // حذف الباركود الأساسي
                vm.onOpenDeleteBarcodeConfirm(env.seededProduct, env.seededBarcode)
                vm.confirmDeleteBarcode()

                val afterDelete = awaitState(vm) { state ->
                    val d = state.selectedProductDetail
                    state.activeDialog == null && d != null && d.barcodes.size == 1
                }
                assertNull(afterDelete.selectedProductDetail!!.primaryBarcode)
                assertTrue(afterDelete.selectedProductDetail.hasNoPrimaryBarcodeNotice)

                // تعيين الباركود المتبقي كأساسي
                vm.onSetPrimaryBarcode(env.seededProduct.productId, secondBarcode.barcodeId)
                val afterPromote = awaitState(vm) { state ->
                    state.selectedProductDetail?.primaryBarcode?.barcodeId == secondBarcode.barcodeId
                }
                assertFalse(afterPromote.selectedProductDetail!!.hasNoPrimaryBarcodeNotice)
            } finally {
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // T7: تبديل الجلسة (مستخدم / تعطيل حساب / تبديل متجر) يُغلق الحوارات ويُصفّر المسودات ويلغي الاشتراكات
    // =========================================================================
    @Test
    fun t7_sessionSwitchesClearDialogsDraftsDetailsAndCancelObserveSubscriptions() = runBlocking {
        val env = createSeededEnv()
        try {
            val activeObserveSubscriptions = AtomicInteger(0)
            val trackingRepo = TrackingCatalogRepository(
                delegate = env.container.catalogRepository,
                activeObserveCounter = activeObserveSubscriptions
            )
            val storeFlow = MutableStateFlow(env.container.storeRepository.getActiveStore())
            val userFlow = MutableStateFlow<UserAccount?>(env.owner)

            val fakeStoreRepo = FakeReactiveStoreRepository(env.container.storeRepository, storeFlow)
            val fakeUserRepo = FakeReactiveUserRepository(env.container.userRepository, userFlow)

            val vm = CatalogViewModel(
                storeRepository = fakeStoreRepo,
                userRepository = fakeUserRepo,
                manageCatalogUseCase = ManageCatalogUseCase(trackingRepo),
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                awaitState(vm) { !it.isLoading && it.canManageCatalog && it.products.isNotEmpty() }
                assertTrue("يجب فتح اشتراكات observe* عندما canReadCatalog == true", activeObserveSubscriptions.get() > 0)

                // فتح تفاصيل الصنف + مسودة باركود
                vm.onSelectProduct(env.seededProduct.productId)
                awaitState(vm) { it.selectedProductDetail?.product?.productId == env.seededProduct.productId }
                vm.onOpenAddBarcodeDialog(env.seededProduct)
                vm.onUpdateBarcodeDraft { it.copy(barcodeInput = "DRAFT-BARCODE-999") }
                awaitState(vm) { it.activeDialog is CatalogDialogState.BarcodeForm }

                // 1. تبديل OWNER -> CASHIER: يغلق حوار الباركود ويصفر التفاصيل فوراً
                userFlow.value = env.cashier
                val asCashier = awaitState(vm) { !it.canManageCatalog && it.activeUser?.userId == env.cashier.userId }
                assertNull(asCashier.activeDialog)
                assertNull(asCashier.selectedProductDetail)
                assertNull(asCashier.inlineError)

                // 2. العودة لـ OWNER وفتح مسودة تحويل ثم تعطيل الحساب -> إلغاء جميع اشتراكات observe*
                userFlow.value = env.owner
                awaitState(vm) { it.canManageCatalog && it.activeUser?.userId == env.owner.userId }
                vm.onSelectProduct(env.seededProduct.productId)
                awaitState(vm) { it.selectedProductDetail != null }
                vm.onOpenAddConversionDialog(env.seededProduct)
                vm.onUpdateConversionDraft { it.copy(factorToBaseInput = "12", salePriceInput = "999") }
                awaitState(vm) { it.activeDialog is CatalogDialogState.ConversionForm }

                userFlow.value = env.owner.copy(isActive = false)
                val deactivated = awaitState(vm) { !it.canReadCatalog && it.products.isEmpty() }
                assertNull(deactivated.activeDialog)
                assertNull(deactivated.selectedProductDetail)
                assertNull(deactivated.storeCurrency)
                assertTrue(deactivated.categories.isEmpty())
                assertTrue(deactivated.units.isEmpty())
                assertEquals(
                    "يجب إلغاء جميع اشتراكات observe* فوراً عند فقدان canReadCatalog",
                    0,
                    activeObserveSubscriptions.get()
                )

                // 3. تبديل المتجر Store A -> Store B: تصفير البحث والمرشّحات والتفاصيل وتحديث العملة
                userFlow.value = env.owner
                awaitState(vm) { it.canManageCatalog && it.products.isNotEmpty() }
                vm.onSearchQueryChange("عصير")
                awaitState(vm) { it.searchQuery == "عصير" }

                val secondStore = Store(
                    storeId = "STORE-B-TEST",
                    name = "بقالة الفرع الثاني",
                    commercialRegistration = "CR-B",
                    taxNumber = "300999111",
                    phone = "771111111",
                    address = "عدن",
                    currency = Currency.USD,
                    openingCapital = Money.of(BigDecimal("10000.00")),
                    defaultTaxRatePercent = BigDecimal("10.00"),
                    fiscalYearStartMonth = 1,
                    isActive = true,
                    createdAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis()
                )
                val secondStoreOwner = env.owner.copy(userId = "USR-B-OWN", storeId = secondStore.storeId)
                storeFlow.value = secondStore
                userFlow.value = secondStoreOwner

                val inStoreB = awaitState(vm) { it.storeId == secondStore.storeId && it.storeCurrency == Currency.USD }
                assertEquals("", inStoreB.searchQuery)
                assertNull(inStoreB.selectedProductDetail)
                assertNull(inStoreB.activeDialog)
                assertTrue(inStoreB.products.isEmpty())
            } finally {
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // T8: بوابة التعافي isRecoveryUnverified == true تحجب البيانات وتلغي الاشتراكات
    // =========================================================================
    @Test
    fun t8_recoveryUnverifiedMasksDataClosesDialogsAndCancelsObserveFlows() = runBlocking {
        val env = createSeededEnv()
        try {
            val recoveryFlow = MutableStateFlow(false)
            val activeObserveSubscriptions = AtomicInteger(0)
            val trackingRepo = TrackingCatalogRepository(
                delegate = env.container.catalogRepository,
                activeObserveCounter = activeObserveSubscriptions,
                recoveryOverride = recoveryFlow
            )
            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = env.container.userRepository,
                manageCatalogUseCase = ManageCatalogUseCase(trackingRepo),
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                awaitState(vm) { !it.isLoading && it.products.isNotEmpty() && it.canManageCatalog }
                vm.onSelectProduct(env.seededProduct.productId)
                awaitState(vm) { it.selectedProductDetail != null }
                vm.onOpenCreateProductDialog()
                awaitState(vm) { it.activeDialog is CatalogDialogState.ProductForm }
                assertTrue(activeObserveSubscriptions.get() > 0)

                // تفعيل حالة التعافي غير المتحقق منه
                recoveryFlow.value = true
                val locked = awaitState(vm) { it.isRecoveryUnverified && it.products.isEmpty() }

                assertFalse(locked.canReadCatalog)
                assertFalse(locked.canManageCatalog)
                assertNull(locked.storeCurrency)
                assertNull(locked.activeDialog)
                assertNull(locked.selectedProductDetail)
                assertNull(locked.inlineError)
                assertTrue(locked.categories.isEmpty())
                assertTrue(locked.units.isEmpty())
                assertEquals(0, activeObserveSubscriptions.get())

                // محاولات التصفح والكتابة مرفوضة أثناء القفل
                vm.onSelectProduct(env.seededProduct.productId)
                vm.onOpenCreateCategoryDialog()
                assertNull(vm.uiState.value.activeDialog)
                assertNull(vm.uiState.value.selectedProductDetail)
            } finally {
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // T9: منع النقر المزدوج (submitLock) وتحرير القفل بعد النجاح والفشل والاستثناء
    // =========================================================================
    @Test
    fun t9_submitLockPreventsDoubleClickAndReleasesAfterSuccessErrorAndException() = runBlocking {
        val env = createSeededEnv()
        try {
            val gate = CompletableDeferred<Unit>()
            val entered = CompletableDeferred<Unit>()
            val createUnitCalls = AtomicInteger(0)
            var throwOnNextCreateUnit = false

            val gatedRepo = object : DelegatingCatalogRepository(env.container.catalogRepository) {
                override suspend fun createUnit(
                    actor: UserAccount,
                    request: CreateUnitRequest
                ): AppResult<UnitOfMeasure> {
                    val callNum = createUnitCalls.incrementAndGet()
                    if (callNum == 1) {
                        entered.complete(Unit)
                        gate.await()
                    }
                    if (throwOnNextCreateUnit) {
                        throwOnNextCreateUnit = false
                        throw IllegalStateException("خطأ مفاجئ محاكى لاختبار تحرير submitLock")
                    }
                    return super.createUnit(actor, request)
                }
            }

            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = env.container.userRepository,
                manageCatalogUseCase = ManageCatalogUseCase(gatedRepo),
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                awaitState(vm) { !it.isLoading && it.canManageCatalog }

                // 1. نقر مزدوج متزامن -> تنفيذ مرة واحدة فقط
                vm.onOpenCreateUnitDialog()
                vm.onUpdateUnitDraft { it.copy(code = "DZN", nameAr = "درزن") }
                vm.submitUnitForm()
                entered.await()
                assertTrue(vm.uiState.value.isSubmitting)

                // النقرة الثانية أثناء القفل يجب أن تُتجاهل كلياً
                vm.submitUnitForm()
                assertEquals(1, createUnitCalls.get())

                gate.complete(Unit)
                awaitState(vm) { !it.isSubmitting && it.activeDialog == null && it.units.any { u -> u.code == "DZN" } }
                assertEquals(1, createUnitCalls.get())

                // 2. فشل برمز مكرر (DUPLICATE_RECORD) -> يحرر القفل ويسمح بمحاولة تالية
                vm.onOpenCreateUnitDialog()
                vm.onUpdateUnitDraft { it.copy(code = "DZN", nameAr = "درزن مكرر") }
                vm.submitUnitForm()
                val afterDupError = awaitState(vm) { state ->
                    !state.isSubmitting &&
                        (state.activeDialog as? CatalogDialogState.UnitForm)?.draft?.validationError != null
                }
                assertNotNull((afterDupError.activeDialog as CatalogDialogState.UnitForm).draft.validationError)

                // 3. استثناء غير متوقع -> يحرر القفل عبر finally ويسمح بعملية ناجحة بعدها
                throwOnNextCreateUnit = true
                vm.onUpdateUnitDraft { it.copy(code = "BAG", nameAr = "كيس") }
                vm.submitUnitForm()
                val afterException = awaitState(vm) { !it.isSubmitting && it.inlineError != null }
                assertEquals(AppErrorCode.UNKNOWN, afterException.inlineError?.code)

                // محاولة تالية بعد الاستثناء تنجح وتثبت عدم تسرب submitLock
                vm.onUpdateUnitDraft { it.copy(code = "BAG", nameAr = "كيس") }
                vm.submitUnitForm()
                val afterRecoverySuccess = awaitState(vm) { !it.isSubmitting && it.activeDialog == null && it.units.any { u -> u.code == "BAG" } }
                assertTrue(afterRecoverySuccess.units.any { u -> u.code == "BAG" })
            } finally {
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // T9-B (M1): CancellationException + تبديل الجلسة أثناء عملية كتابة معلّقة + عدم تداخل الكتابتين
    // =========================================================================
    @Test
    fun t9b_m1_sessionSwitchCancelsInFlightMutationReleasesSubmitLockAndAllowsNextSession() = runBlocking {
        val env = createSeededEnv()
        try {
            val firstEntered = CompletableDeferred<Unit>()
            val holdFirstForever = CompletableDeferred<Unit>()
            val firstCancelled = CompletableDeferred<Unit>()
            val secondEntered = CompletableDeferred<Unit>()
            val releaseSecond = CompletableDeferred<Unit>()
            val createUnitCalls = AtomicInteger(0)

            val gatedRepo = object : DelegatingCatalogRepository(env.container.catalogRepository) {
                override suspend fun createUnit(
                    actor: UserAccount,
                    request: CreateUnitRequest
                ): AppResult<UnitOfMeasure> {
                    val num = createUnitCalls.incrementAndGet()
                    if (num == 1) {
                        firstEntered.complete(Unit)
                        try {
                            holdFirstForever.await()
                        } catch (ce: CancellationException) {
                            firstCancelled.complete(Unit)
                            throw ce
                        }
                    }
                    if (num == 2) {
                        secondEntered.complete(Unit)
                        releaseSecond.await()
                    }
                    return super.createUnit(actor, request)
                }
            }

            val userFlow = MutableStateFlow<UserAccount?>(env.owner)
            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = FakeReactiveUserRepository(env.container.userRepository, userFlow),
                manageCatalogUseCase = ManageCatalogUseCase(gatedRepo),
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                awaitState(vm) { !it.isLoading && it.canManageCatalog && it.activeUser?.userId == env.owner.userId }

                // 1. بدء عملية كتابة لـ OWNER وتعليقها
                vm.onOpenCreateUnitDialog()
                vm.onUpdateUnitDraft { it.copy(code = "CN1", nameAr = "وحدة ملغاة") }
                vm.submitUnitForm()
                firstEntered.await()
                assertTrue(vm.uiState.value.isSubmitting)

                // 2. تبديل الجلسة إلى MANAGER أثناء تعليق عملية OWNER
                userFlow.value = env.manager
                withTimeout(5_000L) { firstCancelled.await() }

                val asManager = awaitState(vm) {
                    !it.isLoading && !it.isSubmitting && it.activeUser?.userId == env.manager.userId && it.canManageCatalog
                }
                assertFalse(asManager.isSubmitting)
                assertNull(asManager.activeDialog)

                // 3. عملية MANAGER الجديدة تحصل على القفل وتصدّ النقر المزدوج وتنجح دون تداخل
                vm.onOpenCreateUnitDialog()
                vm.onUpdateUnitDraft { it.copy(code = "MG2", nameAr = "وحدة المدير") }
                vm.submitUnitForm()
                secondEntered.await()
                assertTrue(vm.uiState.value.isSubmitting)

                // النقر المزدوج على عملية MANAGER مرفوض (لا تحرير متأخر من عملية OWNER السابقة!)
                vm.submitUnitForm()
                assertEquals(2, createUnitCalls.get())

                releaseSecond.complete(Unit)
                val afterManagerSuccess = awaitState(vm) {
                    !it.isSubmitting && it.activeDialog == null && it.units.any { u -> u.code == "MG2" }
                }
                assertTrue(afterManagerSuccess.units.any { u -> u.code == "MG2" })
                assertFalse(afterManagerSuccess.units.any { u -> u.code == "CN1" })
                assertEquals(2, createUnitCalls.get())
            } finally {
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // T9-C (M1): إلغاء mutationJob قبل دخول جسم coroutine عبر موزع Main محتجز حتمياً
    // =========================================================================
    @Test
    fun t9c_m1_cancellationBeforeCoroutineBodyStartsStillReleasesSubmitLockDeterministically() = runBlocking {
        val env = createSeededEnv()
        var pauseDispatches = false
        val heldRunnables = mutableListOf<Runnable>()
        val interceptingMainDispatcher = object : CoroutineDispatcher() {
            override fun isDispatchNeeded(context: CoroutineContext): Boolean = pauseDispatches
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (pauseDispatches) {
                    heldRunnables.add(block)
                } else {
                    block.run()
                }
            }
        }
        Dispatchers.setMain(interceptingMainDispatcher)
        try {
            val createUnitCalls = AtomicInteger(0)
            val trackingRepo = object : DelegatingCatalogRepository(env.container.catalogRepository) {
                override suspend fun createUnit(
                    actor: UserAccount,
                    request: CreateUnitRequest
                ): AppResult<UnitOfMeasure> {
                    createUnitCalls.incrementAndGet()
                    return super.createUnit(actor, request)
                }
            }
            val storeFlow = MutableStateFlow(env.container.storeRepository.getActiveStore())
            val userFlow = MutableStateFlow<UserAccount?>(env.owner)

            val vm = CatalogViewModel(
                storeRepository = FakeReactiveStoreRepository(env.container.storeRepository, storeFlow),
                userRepository = FakeReactiveUserRepository(env.container.userRepository, userFlow),
                manageCatalogUseCase = ManageCatalogUseCase(trackingRepo),
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch(Dispatchers.Unconfined) { vm.uiState.collect {} }
            try {
                awaitState(vm) { !it.isLoading && it.canManageCatalog }

                // 1. فتح الحوار وتجهيز المسودة ثم احتجاز جميع المهام المجدولة لـ submitUnitForm قبل بدء جسم الكوروتين
                vm.onOpenCreateUnitDialog()
                vm.onUpdateUnitDraft { it.copy(code = "PRE", nameAr = "قبل البدء") }
                awaitState(vm) { it.activeDialog is CatalogDialogState.UnitForm }

                pauseDispatches = true
                vm.submitUnitForm()
                val queuedCountAfterFirstClick = heldRunnables.size
                assertTrue("يجب احتجاز مهمة mutationJob قبل بدء تنفيذ جسم الكوروتين", queuedCountAfterFirstClick > 0)
                assertEquals("يجب ألا يكون جسم الكوروتين قد بدأ بعد", 0, createUnitCalls.get())

                // إثبات حيازة submitLock فعلياً قبل بدء جسم الكوروتين: نقرة ثانية فورية لا تجدول أي مهمة إضافية
                vm.submitUnitForm()
                assertEquals(
                    "يجب أن يرفض submitLock النقرة الثانية قبل بدء جسم الكوروتين الأولى",
                    queuedCountAfterFirstClick,
                    heldRunnables.size
                )

                // 2. تبديل الجلسة وإلغاء mutationJob قبل تشغيل أي من heldRunnables (قبل دخول جسم الكوروتين نهائياً)
                pauseDispatches = false
                userFlow.value = env.manager
                assertEquals("الكوروتين الملغاة قبل البدء يجب ألا تستدعي createUnit", 0, createUnitCalls.get())

                // 3. تشغيل المهام المحتجزة بعد إلغاء mutationJob: يجب ألا يدخل جسم الكوروتين نهائياً
                val snapshotToDrain = heldRunnables.toList()
                heldRunnables.clear()
                snapshotToDrain.forEach { it.run() }
                assertEquals("ممنوع تنفيذ جسم الكوروتين بعد إلغائها قبل البدء", 0, createUnitCalls.get())

                val asManager = awaitState(vm) {
                    !it.isLoading && !it.isSubmitting && it.activeUser?.userId == env.manager.userId && it.canManageCatalog
                }
                assertFalse(
                    "يجب تحرير isSubmitting عبر invokeOnCompletion حتى بعد الإلغاء قبل دخول جسم الكوروتين",
                    asManager.isSubmitting
                )

                // 4. التحقق العملي أن submitLock تحرر بالكامل: عملية MANAGER التالية تنفّذ وتنجح
                vm.onOpenCreateUnitDialog()
                vm.onUpdateUnitDraft { it.copy(code = "PST", nameAr = "بعد التحرير") }
                vm.submitUnitForm()
                val afterManagerSuccess = awaitState(vm) {
                    !it.isSubmitting && it.activeDialog == null && it.units.any { u -> u.code == "PST" }
                }
                assertEquals(1, createUnitCalls.get())
                assertTrue(afterManagerSuccess.units.any { u -> u.code == "PST" })
                assertFalse(afterManagerSuccess.units.any { u -> u.code == "PRE" })
            } finally {
                collectorJob.cancel()
            }
        } finally {
            Dispatchers.setMain(Dispatchers.Unconfined)
            env.db.close()
        }
    }

    // =========================================================================
    // T12: حارس القراءة المتأخرة (Stale Read Guard) بعد تبديل الجلسة حتى لو تجاهلت القراءة الإلغاء
    // =========================================================================
    @Test
    fun t12_lateStaleReadResultFromPriorSessionIsDiscardedWithoutRepopulatingState() = runBlocking {
        val env = createSeededEnv()
        try {
            val lockEntered = CompletableDeferred<Unit>()
            val releaseStaleLockResult = CompletableDeferred<Unit>()
            val staleLockReturned = CompletableDeferred<Unit>()

            val staleReadRepo = object : DelegatingCatalogRepository(env.container.catalogRepository) {
                override suspend fun getProductLockInfo(
                    actor: UserAccount,
                    storeId: String,
                    productId: String
                ): AppResult<ProductCatalogLockInfo> {
                    // تنفيذ داخل NonCancellable لإثبات أن الطبقة (أ) و(ب) تمنعان التسرب حتى لو لم يوقف الإلغاء القراءة
                    return withContext(NonCancellable) {
                        lockEntered.complete(Unit)
                        releaseStaleLockResult.await()
                        val res = AppResult.Success(
                            ProductCatalogLockInfo(
                                productId = productId,
                                hasStockHistory = true,
                                canEditBaseUnit = false,
                                canEditTrackExpiry = false,
                                lockedConversionUnitIds = setOf(env.pcsUnit.unitId)
                            )
                        )
                        staleLockReturned.complete(Unit)
                        res
                    }
                }
            }

            val userFlow = MutableStateFlow<UserAccount?>(env.owner)
            val feedbackManager = FeedbackManager()
            val feedbackMessages = mutableListOf<FeedbackMessage>()
            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = FakeReactiveUserRepository(env.container.userRepository, userFlow),
                manageCatalogUseCase = ManageCatalogUseCase(staleReadRepo),
                feedbackManager = feedbackManager
            )
            val collectorJob = launch { vm.uiState.collect {} }
            val feedbackJob = launch { feedbackManager.messages.collect { feedbackMessages.add(it) } }
            try {
                awaitState(vm) { !it.isLoading && it.canManageCatalog && it.products.isNotEmpty() }

                // بدء قراءة lockInfo بطيئة بجلسة OWNER
                vm.onSelectProduct(env.seededProduct.productId)
                lockEntered.await()

                // تبديل الجلسة إلى CASHIER قبل عودة القراءة المتأخرة
                userFlow.value = env.cashier
                awaitState(vm) { it.activeUser?.userId == env.cashier.userId && it.selectedProductDetail == null }

                // السماح للنتيجة المتأخرة بالوصول بعد تبديل الجلسة
                releaseStaleLockResult.complete(Unit)
                staleLockReturned.await()

                // التأكد من عدم إعادة تعبئة تفاصيل الصنف أو lockInfo أو أي خطأ أو رسالة FeedbackManager من الجلسة السابقة
                val current = vm.uiState.value
                assertEquals(env.cashier.userId, current.activeUser?.userId)
                assertNull(current.selectedProductDetail)
                assertNull(current.activeDialog)
                assertNull(current.inlineError)
                assertTrue("يجب ألا تصدر أي رسالة FeedbackManager لنتيجة قراءة متأخرة", feedbackMessages.isEmpty())
            } finally {
                feedbackJob.cancel()
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // T12-B (M3): نتيجة lockInfo متأخرة بعد Recovery Unverified + نتيجة كتابة متأخرة (NonCancellable) بعد تبديل الجلسة
    // =========================================================================
    @Test
    fun t12b_m3_lateLockInfoAfterRecoveryAndLateMutationAfterSessionSwitchDoNotRepopulateOrEmitFeedback() = runBlocking {
        val env = createSeededEnv()
        try {
            val recoveryFlow = MutableStateFlow(false)
            val lockEntered = CompletableDeferred<Unit>()
            val releaseLock = CompletableDeferred<Unit>()
            val lockDone = CompletableDeferred<Unit>()

            val writeEntered = CompletableDeferred<Unit>()
            val releaseWrite = CompletableDeferred<Unit>()
            val writeDone = CompletableDeferred<Unit>()

            val staleRepo = object : DelegatingCatalogRepository(env.container.catalogRepository) {
                override val isRecoveryUnverified: StateFlow<Boolean>
                    get() = recoveryFlow

                override suspend fun getProductLockInfo(
                    actor: UserAccount,
                    storeId: String,
                    productId: String
                ): AppResult<ProductCatalogLockInfo> = withContext(NonCancellable) {
                    lockEntered.complete(Unit)
                    releaseLock.await()
                    val res = AppResult.Success(
                        ProductCatalogLockInfo(
                            productId = productId,
                            hasStockHistory = true,
                            canEditBaseUnit = false,
                            canEditTrackExpiry = false,
                            lockedConversionUnitIds = setOf(env.pcsUnit.unitId)
                        )
                    )
                    lockDone.complete(Unit)
                    res
                }

                override suspend fun createUnit(
                    actor: UserAccount,
                    request: CreateUnitRequest
                ): AppResult<UnitOfMeasure> = withContext(NonCancellable) {
                    writeEntered.complete(Unit)
                    releaseWrite.await()
                    val res = AppResult.Error("خطأ متأخر من الجلسة القديمة", AppErrorCode.DUPLICATE_RECORD)
                    writeDone.complete(Unit)
                    res
                }
            }

            val userFlow = MutableStateFlow<UserAccount?>(env.owner)
            val feedbackManager = FeedbackManager()
            val feedbackMessages = mutableListOf<FeedbackMessage>()
            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = FakeReactiveUserRepository(env.container.userRepository, userFlow),
                manageCatalogUseCase = ManageCatalogUseCase(staleRepo),
                feedbackManager = feedbackManager
            )
            val collectorJob = launch { vm.uiState.collect {} }
            val feedbackJob = launch { feedbackManager.messages.collect { feedbackMessages.add(it) } }
            try {
                awaitState(vm) { !it.isLoading && it.canManageCatalog && it.products.isNotEmpty() }

                // 1. نتيجة getProductLockInfo متأخرة بعد تفعيل Recovery Unverified
                vm.onSelectProduct(env.seededProduct.productId)
                lockEntered.await()
                recoveryFlow.value = true
                awaitState(vm) { it.isRecoveryUnverified && it.products.isEmpty() }

                releaseLock.complete(Unit)
                lockDone.await()
                val afterStaleRecoveryLock = vm.uiState.value
                assertTrue(afterStaleRecoveryLock.isRecoveryUnverified)
                assertTrue(afterStaleRecoveryLock.products.isEmpty())
                assertNull(afterStaleRecoveryLock.selectedProductDetail)
                assertNull(afterStaleRecoveryLock.inlineError)
                assertTrue(feedbackMessages.isEmpty())

                // 2. العودة للوضع الطبيعي ثم نتيجة كتابة متأخرة (NonCancellable) بعد تبديل OWNER -> CASHIER
                recoveryFlow.value = false
                awaitState(vm) { !it.isLoading && !it.isRecoveryUnverified && it.canManageCatalog }

                vm.onOpenCreateUnitDialog()
                vm.onUpdateUnitDraft { it.copy(code = "STL", nameAr = "وحدة متأخرة") }
                vm.submitUnitForm()
                writeEntered.await()

                userFlow.value = env.cashier
                awaitState(vm) { it.activeUser?.userId == env.cashier.userId && !it.canManageCatalog }

                releaseWrite.complete(Unit)
                writeDone.await()
                val afterStaleWrite = awaitState(vm) { !it.isSubmitting && it.activeUser?.userId == env.cashier.userId }
                assertEquals(env.cashier.userId, afterStaleWrite.activeUser?.userId)
                assertFalse(afterStaleWrite.canManageCatalog)
                assertNull(afterStaleWrite.activeDialog)
                assertNull(afterStaleWrite.inlineError)
                assertTrue("ممنوع إطلاق FeedbackManager لنتيجة كتابة قديمة بعد تبديل الجلسة", feedbackMessages.isEmpty())
            } finally {
                feedbackJob.cancel()
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // T13 (مفصولاً عن T1): رفض الكتابة المباشرة عبر ManageCatalogUseCase لـ CASHIER / ACCOUNTANT / VIEWER
    // =========================================================================
    @Test
    fun t13_directWriteBypassViaUseCaseDeniedAndAuditedForNonManagingRoles() = runBlocking {
        val env = createSeededEnv()
        try {
            // إضافة تحويل غير مستخدم لاختبار رفض الحذف المباشر كذلك
            val unusedConversion = (env.container.manageCatalogUseCase.addUnitConversion(
                actor = env.owner,
                request = AddUnitConversionRequest(
                    storeId = env.storeId,
                    productId = env.seededProduct.productId,
                    unitId = env.ctnUnit.unitId,
                    factorToBase = BigDecimal("12"),
                    salePrice = BigDecimal("2800.00")
                )
            ) as AppResult.Success).data

            val nonManagingActors = listOf(env.cashier, env.accountant, env.viewer)
            val productsBefore = env.db.catalogDao().getProductById(env.storeId, env.seededProduct.productId)!!
            val categoriesCountBefore = env.db.catalogDao().getCategories(env.storeId).size
            val unitsCountBefore = env.db.catalogDao().getUnits(env.storeId).size
            val conversionsCountBefore = env.db.catalogDao().getUnitConversions(env.storeId, env.seededProduct.productId).size
            val barcodesCountBefore = env.db.catalogDao().getBarcodesForProduct(env.storeId, env.seededProduct.productId).size

            for (actor in nonManagingActors) {
                val scope = CatalogSessionScopeKey.from(env.storeId, actor, isRecoveryUnverified = false)
                val deniedLogsBefore = env.db.auditLogDao()
                    .getAllLogsForStore(env.storeId)
                    .count { it.action == AuditAction.PERMISSION_DENIED.name && it.actorUserId == actor.userId }

                // 1. إنشاء (Create)
                val createRes = env.container.manageCatalogUseCase.createProduct(
                    actor = actor,
                    request = CreateProductRequest(
                        storeId = env.storeId,
                        sku = "UNAUTH-${actor.role.name}",
                        name = "صنف غير مصرح",
                        baseUnitId = env.pcsUnit.unitId,
                        defaultSalePrice = BigDecimal("10.00")
                    ),
                    expectedScopeKey = scope
                )
                assertTrue(createRes is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (createRes as AppResult.Error).code)

                // 2. تعديل (Update)
                val updateRes = env.container.manageCatalogUseCase.updateProduct(
                    actor = actor,
                    request = UpdateProductRequest(
                        storeId = env.storeId,
                        productId = env.seededProduct.productId,
                        categoryId = env.seededProduct.categoryId,
                        sku = env.seededProduct.sku,
                        name = "تعديل غير مصرح",
                        baseUnitId = env.seededProduct.baseUnitId,
                        defaultSalePrice = BigDecimal("999.00"),
                        taxRatePercent = env.seededProduct.taxRatePercent,
                        minStockLevel = env.seededProduct.minStockLevel,
                        trackExpiry = env.seededProduct.trackExpiry,
                        allowFractionalQty = env.seededProduct.allowFractionalQty
                    ),
                    expectedScopeKey = scope
                )
                assertTrue(updateRes is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (updateRes as AppResult.Error).code)

                // 3. أرشفة (Archive)
                val archiveRes = env.container.manageCatalogUseCase.archiveProduct(
                    actor = actor,
                    storeId = env.storeId,
                    productId = env.seededProduct.productId,
                    expectedScopeKey = scope
                )
                assertTrue(archiveRes is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (archiveRes as AppResult.Error).code)

                // 4. حذف تحويل / حذف باركود (Delete)
                val deleteConvRes = env.container.manageCatalogUseCase.deleteUnusedUnitConversion(
                    actor = actor,
                    storeId = env.storeId,
                    productId = env.seededProduct.productId,
                    conversionId = unusedConversion.conversionId,
                    expectedScopeKey = scope
                )
                assertTrue(deleteConvRes is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (deleteConvRes as AppResult.Error).code)

                val deleteBarcodeRes = env.container.manageCatalogUseCase.deleteBarcode(
                    actor = actor,
                    storeId = env.storeId,
                    productId = env.seededProduct.productId,
                    barcodeId = env.seededBarcode.barcodeId,
                    expectedScopeKey = scope
                )
                assertTrue(deleteBarcodeRes is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (deleteBarcodeRes as AppResult.Error).code)

                val deniedLogsAfter = env.db.auditLogDao()
                    .getAllLogsForStore(env.storeId)
                    .count { it.action == AuditAction.PERMISSION_DENIED.name && it.actorUserId == actor.userId }
                assertEquals(
                    "يجب تسجيل 5 محاولات PERMISSION_DENIED لدور ${actor.role}",
                    deniedLogsBefore + 5,
                    deniedLogsAfter
                )
            }

            // التحقق من سلامة جميع جداول الدليل دون أي تعديل
            val productsAfter = env.db.catalogDao().getProductById(env.storeId, env.seededProduct.productId)!!
            assertEquals(productsBefore.name, productsAfter.name)
            assertFalse(productsAfter.isArchived)
            assertEquals(categoriesCountBefore, env.db.catalogDao().getCategories(env.storeId).size)
            assertEquals(unitsCountBefore, env.db.catalogDao().getUnits(env.storeId).size)
            assertEquals(conversionsCountBefore, env.db.catalogDao().getUnitConversions(env.storeId, env.seededProduct.productId).size)
            assertEquals(barcodesCountBefore, env.db.catalogDao().getBarcodesForProduct(env.storeId, env.seededProduct.productId).size)
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // T14: إنشاء صنف بلا باركود (D3-A المبسّط) -> فشل باركود مكرر -> بقاء الصنف وحيداً -> نجاح باركود لاحق
    // =========================================================================
    @Test
    fun t14_createProductWithoutBarcodeThenDuplicateBarcodeFailsWithoutDuplicatingProduct() = runBlocking {
        val env = createSeededEnv()
        try {
            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = env.container.userRepository,
                manageCatalogUseCase = env.container.manageCatalogUseCase,
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                awaitState(vm) { !it.isLoading && it.canManageCatalog && it.units.isNotEmpty() }

                // 1. إنشاء صنف جديد دون باركود داخل نموذج الإنشاء
                vm.onOpenCreateProductDialog()
                vm.onUpdateProductDraft {
                    it.copy(
                        sku = "TEA-09",
                        name = "شاي أحمر فاخر",
                        baseUnitId = env.pcsUnit.unitId,
                        defaultSalePriceInput = "600.00"
                    )
                }
                vm.submitProductForm()

                val createdState = awaitState(vm) { state ->
                    state.activeDialog == null &&
                        state.selectedProductDetail?.product?.sku == "TEA-09" &&
                        state.selectedProductDetail.barcodes.isEmpty()
                }
                val newProduct = createdState.selectedProductDetail!!.product

                // 2. محاولة إضافة باركود مكرر لصنف آخر (env.seededBarcode.barcode) من التفاصيل
                vm.onOpenAddBarcodeDialog(newProduct)
                vm.onUpdateBarcodeDraft {
                    it.copy(
                        barcodeInput = env.seededBarcode.barcode,
                        unitId = env.pcsUnit.unitId,
                        isPrimary = true
                    )
                }
                vm.submitBarcodeForm()

                val afterDupBarcode = awaitState(vm) { state ->
                    !state.isSubmitting &&
                        state.inlineError?.code == AppErrorCode.DUPLICATE_RECORD
                }
                assertTrue(afterDupBarcode.activeDialog is CatalogDialogState.BarcodeForm)
                assertEquals(newProduct.productId, afterDupBarcode.selectedProductDetail?.product?.productId)

                // التحقق أن عدد صفوف الصنف في قاعدة البيانات يساوي 1 فقط (بلا تكرار للصنف)
                val matchingProducts = env.db.catalogDao()
                    .observeProducts(env.storeId, includeArchived = true)
                    .first()
                    .filter { it.sku == "TEA-09" }
                assertEquals(1, matchingProducts.size)

                // 3. إضافة باركود صالح آخر من نفس حوار/لوحة التفاصيل تنجح فوراً
                vm.onUpdateBarcodeDraft {
                    it.copy(
                        barcodeInput = "6299000000999",
                        unitId = env.pcsUnit.unitId,
                        isPrimary = true
                    )
                }
                vm.submitBarcodeForm()

                val afterValidBarcode = awaitState(vm) { state ->
                    !state.isSubmitting &&
                        state.activeDialog == null &&
                        state.selectedProductDetail?.barcodes?.any { it.barcode == "6299000000999" } == true
                }
                assertEquals(
                    "6299000000999",
                    afterValidBarcode.selectedProductDetail?.primaryBarcode?.barcode
                )
            } finally {
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // H1-Case1: الحجب الفوري عند تبديل Store A -> Store B قبل وصول أول انبعاث من Room
    // =========================================================================
    @Test
    fun h1_storeSwitchMasksOldStoreDataImmediatelyBeforeNewRoomEmissionsArrive() = runBlocking {
        val env = createSeededEnv()
        try {
            val secondStoreId = "STORE-B-H1-BLOCKED"
            val storeBGate = CompletableDeferred<Unit>()
            val storeBSubscribed = CompletableDeferred<Unit>()

            val gatedStoreRepo = object : DelegatingCatalogRepository(env.container.catalogRepository) {
                private fun <T> Flow<T>.gateStoreB(storeId: String): Flow<T> =
                    if (storeId == secondStoreId) {
                        flow {
                            storeBSubscribed.complete(Unit)
                            storeBGate.await()
                            emitAll(this@gateStoreB)
                        }
                    } else {
                        this
                    }

                override fun observeProducts(storeId: String, includeArchived: Boolean): Flow<List<Product>> =
                    super.observeProducts(storeId, includeArchived).gateStoreB(storeId)

                override fun observeCategories(storeId: String): Flow<List<ProductCategory>> =
                    super.observeCategories(storeId).gateStoreB(storeId)

                override fun observeUnits(storeId: String): Flow<List<UnitOfMeasure>> =
                    super.observeUnits(storeId).gateStoreB(storeId)
            }

            val storeFlow = MutableStateFlow(env.container.storeRepository.getActiveStore())
            val userFlow = MutableStateFlow<UserAccount?>(env.owner)

            val vm = CatalogViewModel(
                storeRepository = FakeReactiveStoreRepository(env.container.storeRepository, storeFlow),
                userRepository = FakeReactiveUserRepository(env.container.userRepository, userFlow),
                manageCatalogUseCase = ManageCatalogUseCase(gatedStoreRepo),
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                // 1. تحميل Store A بالكامل وفتح تفاصيل الصنف وحوار إنشاء
                awaitState(vm) { !it.isLoading && it.products.isNotEmpty() && it.storeCurrency == Currency.YER_NEW }
                vm.onSelectProduct(env.seededProduct.productId)
                awaitState(vm) { it.selectedProductDetail?.lockInfo != null }
                vm.onOpenCreateProductDialog()
                awaitState(vm) { it.activeDialog is CatalogDialogState.ProductForm }

                // 2. تبديل إلى Store B (قابل للقراءة) مع حجز تدفقات Room لـ Store B خلف storeBGate
                val secondStore = Store(
                    storeId = secondStoreId,
                    name = "متجر الفرع الثاني المحجوب",
                    commercialRegistration = "CR-B-H1",
                    taxNumber = "300888999",
                    phone = "772222222",
                    address = "عدن",
                    currency = Currency.USD,
                    openingCapital = Money.of(BigDecimal("20000.00")),
                    defaultTaxRatePercent = BigDecimal("5.00"),
                    fiscalYearStartMonth = 1,
                    isActive = true,
                    createdAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis()
                )
                val secondStoreOwner = env.owner.copy(userId = "USR-B-H1-OWN", storeId = secondStoreId)
                storeFlow.value = secondStore
                userFlow.value = secondStoreOwner

                // انتظار اشتراك Store B مع بقاء storeBGate مغلقاً (لم يصل أي انبعاث Room لـ Store B بعد!)
                withTimeout(5_000L) { storeBSubscribed.await() }
                assertFalse("يجب أن تبقى بوابة Room لـ Store B مغلقة أثناء الفحص", storeBGate.isCompleted)

                // 3. فحص uiState.value مباشرةً قبل وصول أول نتيجة Room لـ Store B
                val maskedBeforeRoom = vm.uiState.value
                assertEquals(secondStoreId, maskedBeforeRoom.scopeKey.storeId)
                assertEquals(secondStoreOwner.userId, maskedBeforeRoom.scopeKey.userId)
                assertTrue(maskedBeforeRoom.canReadCatalog)
                assertTrue(maskedBeforeRoom.canManageCatalog)
                assertTrue("يجب عرض حالة تحميل محايدة قبل وصول Room", maskedBeforeRoom.isLoading)
                assertTrue("ممنوع بقاء منتجات Store A قبل وصول Room", maskedBeforeRoom.products.isEmpty())
                assertTrue("ممنوع بقاء تصنيفات Store A قبل وصول Room", maskedBeforeRoom.categories.isEmpty())
                assertTrue("ممنوع بقاء وحدات Store A قبل وصول Room", maskedBeforeRoom.units.isEmpty())
                assertNull("يجب أن تبقى storeCurrency = null قبل تحميل بيانات المتجر الجديد", maskedBeforeRoom.storeCurrency)
                assertNull("ممنوع بقاء تفاصيل أو باركود أو تحويلات أو lockInfo من Store A", maskedBeforeRoom.selectedProductDetail)
                assertNull("ممنوع بقاء أي حوار مفتوح من Store A", maskedBeforeRoom.activeDialog)
                assertNull(maskedBeforeRoom.inlineError)

                // ممنوع فتح نموذج سعري أثناء كون storeCurrency == null
                vm.onOpenCreateProductDialog()
                assertNull(vm.uiState.value.activeDialog)

                // 4. إطلاق تدفق Room لـ Store B والتحقق من اكتمال التحميل بالعملة الجديدة
                storeBGate.complete(Unit)
                val loadedStoreB = awaitState(vm) { !it.isLoading && it.storeId == secondStoreId }
                assertEquals(Currency.USD, loadedStoreB.storeCurrency)
                assertTrue(loadedStoreB.products.isEmpty())
            } finally {
                if (!storeBGate.isCompleted) storeBGate.complete(Unit)
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // H1-Case2: الحجب الفوري عند تبديل OWNER -> CASHIER داخل نفس المتجر قبل وصول Room الجديد
    // =========================================================================
    @Test
    fun h1_ownerToCashierSwitchMasksStateAndDropsCanManageImmediatelyBeforeRoomEmits() = runBlocking {
        val env = createSeededEnv()
        try {
            val observeSubscriptionCount = AtomicInteger(0)
            val cashierRoomGate = CompletableDeferred<Unit>()
            val cashierSubscribed = CompletableDeferred<Unit>()

            val gatedSameStoreRepo = object : DelegatingCatalogRepository(env.container.catalogRepository) {
                override fun observeProducts(storeId: String, includeArchived: Boolean): Flow<List<Product>> {
                    val subNumber = observeSubscriptionCount.incrementAndGet()
                    return if (subNumber >= 2) {
                        flow {
                            cashierSubscribed.complete(Unit)
                            cashierRoomGate.await()
                            emitAll(super.observeProducts(storeId, includeArchived))
                        }
                    } else {
                        super.observeProducts(storeId, includeArchived)
                    }
                }
            }

            val userFlow = MutableStateFlow<UserAccount?>(env.owner)
            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = FakeReactiveUserRepository(env.container.userRepository, userFlow),
                manageCatalogUseCase = ManageCatalogUseCase(gatedSameStoreRepo),
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                // 1. تحميل بيانات OWNER بالكامل وفتح التفاصيل وحوار
                awaitState(vm) { !it.isLoading && it.canManageCatalog && it.products.isNotEmpty() }
                vm.onSelectProduct(env.seededProduct.productId)
                awaitState(vm) { it.selectedProductDetail?.lockInfo != null }
                vm.onOpenCreateProductDialog()
                awaitState(vm) { it.activeDialog is CatalogDialogState.ProductForm }

                // 2. تبديل OWNER -> CASHIER مع تأخير استعلام Room الخاص بجلسة CASHIER
                userFlow.value = env.cashier
                withTimeout(5_000L) { cashierSubscribed.await() }
                assertFalse("يجب أن يبقى تدفق Room لجلسة CASHIER محجوزاً أثناء الفحص", cashierRoomGate.isCompleted)

                // 3. فحص uiState.value مباشرةً قبل وصول Room للجلسة الجديدة
                val maskedForCashier = vm.uiState.value
                assertEquals(env.cashier.userId, maskedForCashier.scopeKey.userId)
                assertEquals(UserRole.CASHIER, maskedForCashier.scopeKey.role)
                assertFalse("يجب أن تصبح canManageCatalog = false فوراً قبل وصول Room", maskedForCashier.canManageCatalog)
                assertTrue(maskedForCashier.canReadCatalog)
                assertTrue(maskedForCashier.isLoading)
                assertTrue("ممنوع بقاء منتجات لقطة OWNER قبل وصول Room", maskedForCashier.products.isEmpty())
                assertNull("يجب أن تبقى storeCurrency = null خلال نافذة الحجب", maskedForCashier.storeCurrency)
                assertNull("ممنوع بقاء تفاصيل أو lockInfo الخاصة بـ OWNER", maskedForCashier.selectedProductDetail)
                assertNull("ممنوع بقاء حوار OWNER مفتوحاً", maskedForCashier.activeDialog)
                assertNull(maskedForCashier.inlineError)

                // 4. إطلاق تدفق Room لجلسة CASHIER والتحقق من التحميل بصلاحية قراءة فقط
                cashierRoomGate.complete(Unit)
                val loadedCashier = awaitState(vm) { !it.isLoading && it.products.isNotEmpty() }
                assertFalse(loadedCashier.canManageCatalog)
                assertEquals(Currency.YER_NEW, loadedCashier.storeCurrency)
                assertNull(loadedCashier.activeDialog)
            } finally {
                if (!cashierRoomGate.isCompleted) cashierRoomGate.complete(Unit)
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // M2: استثناء IllegalStateException في loadProductLockInfo (حالي + متأخر بعد تبديل الجلسة)
    // =========================================================================
    @Test
    fun m2_loadProductLockInfoHandlesCurrentExceptionAndDiscardsStaleSessionException() = runBlocking {
        val env = createSeededEnv()
        try {
            val staleLockEntered = CompletableDeferred<Unit>()
            val releaseStaleThrow = CompletableDeferred<Unit>()
            val staleThrowDone = CompletableDeferred<Unit>()
            var mode = "THROW_IMMEDIATE"

            val throwingLockRepo = object : DelegatingCatalogRepository(env.container.catalogRepository) {
                override suspend fun getProductLockInfo(
                    actor: UserAccount,
                    storeId: String,
                    productId: String
                ): AppResult<ProductCatalogLockInfo> {
                    return when (mode) {
                        "THROW_IMMEDIATE" -> throw IllegalStateException("خطأ محاكى في فحص الأقفال")
                        "THROW_STALE_NONCANCELLABLE" -> withContext(NonCancellable) {
                            staleLockEntered.complete(Unit)
                            releaseStaleThrow.await()
                            staleThrowDone.complete(Unit)
                            throw IllegalStateException("استثناء متأخر من الجلسة القديمة")
                        }
                        else -> super.getProductLockInfo(actor, storeId, productId)
                    }
                }
            }

            val userFlow = MutableStateFlow<UserAccount?>(env.owner)
            val feedbackManager = FeedbackManager()
            val feedbackMessages = mutableListOf<FeedbackMessage>()
            val vm = CatalogViewModel(
                storeRepository = env.container.storeRepository,
                userRepository = FakeReactiveUserRepository(env.container.userRepository, userFlow),
                manageCatalogUseCase = ManageCatalogUseCase(throwingLockRepo),
                feedbackManager = feedbackManager
            )
            val collectorJob = launch { vm.uiState.collect {} }
            val feedbackJob = launch { feedbackManager.messages.collect { feedbackMessages.add(it) } }
            try {
                awaitState(vm) { !it.isLoading && it.canManageCatalog && it.products.isNotEmpty() }

                // 1. استثناء مباشر في الجلسة الحالية -> يوقف التحميل ويعرض lockInfoError دون تعليق أو انهيار
                vm.onSelectProduct(env.seededProduct.productId)
                val afterImmediateError = awaitState(vm) { s ->
                    val d = s.selectedProductDetail
                    d != null && !d.isLoadingLockInfo && d.lockInfoError != null
                }
                assertNull(afterImmediateError.selectedProductDetail!!.lockInfo)
                assertFalse(afterImmediateError.selectedProductDetail.isLoadingLockInfo)
                assertTrue(afterImmediateError.selectedProductDetail.lockInfoError!!.contains("تعذر التحقق"))

                // 2. استثناء متأخر بعد تبديل الجلسة OWNER -> CASHIER يُهمل تماماً ولا يطلق FeedbackManager
                mode = "THROW_STALE_NONCANCELLABLE"
                vm.onRefreshSelectedProductLocks()
                staleLockEntered.await()

                userFlow.value = env.cashier
                awaitState(vm) { !it.isLoading && it.activeUser?.userId == env.cashier.userId }

                releaseStaleThrow.complete(Unit)
                staleThrowDone.await()

                val cashierState = vm.uiState.value
                assertEquals(env.cashier.userId, cashierState.activeUser?.userId)
                assertNull(cashierState.selectedProductDetail)
                assertNull(cashierState.inlineError)
                assertTrue("يجب عدم إطلاق FeedbackManager لاستثناء lockInfo متأخر", feedbackMessages.isEmpty())
            } finally {
                feedbackJob.cancel()
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // M3: حالة عدم تحميل المتجر (active store == null) — منع النماذج والكتابات وبقاء storeCurrency == null
    // =========================================================================
    @Test
    fun m3_nullActiveStoreBlocksPricingDialogsAndWritesWithNullCurrencyAndZeroSubscriptions() = runBlocking {
        val env = createSeededEnv()
        try {
            val activeObserveSubscriptions = AtomicInteger(0)
            val writeCalls = AtomicInteger(0)
            val trackingRepo = object : DelegatingCatalogRepository(env.container.catalogRepository) {
                private fun <T> Flow<T>.tracked(): Flow<T> = this
                    .onStart { activeObserveSubscriptions.incrementAndGet() }
                    .onCompletion { activeObserveSubscriptions.decrementAndGet() }

                override fun observeProducts(storeId: String, includeArchived: Boolean): Flow<List<Product>> =
                    super.observeProducts(storeId, includeArchived).tracked()

                override fun observeCategories(storeId: String): Flow<List<ProductCategory>> =
                    super.observeCategories(storeId).tracked()

                override fun observeUnits(storeId: String): Flow<List<UnitOfMeasure>> =
                    super.observeUnits(storeId).tracked()

                override suspend fun createProduct(actor: UserAccount, request: CreateProductRequest): AppResult<Product> {
                    writeCalls.incrementAndGet()
                    return super.createProduct(actor, request)
                }

                override suspend fun createUnit(actor: UserAccount, request: CreateUnitRequest): AppResult<UnitOfMeasure> {
                    writeCalls.incrementAndGet()
                    return super.createUnit(actor, request)
                }
            }

            val nullStoreFlow = MutableStateFlow<Store?>(null)
            val userFlow = MutableStateFlow<UserAccount?>(env.owner)
            val vm = CatalogViewModel(
                storeRepository = FakeReactiveStoreRepository(env.container.storeRepository, nullStoreFlow),
                userRepository = FakeReactiveUserRepository(env.container.userRepository, userFlow),
                manageCatalogUseCase = ManageCatalogUseCase(trackingRepo),
                feedbackManager = FeedbackManager()
            )
            val collectorJob = launch { vm.uiState.collect {} }
            try {
                val state = awaitState(vm) { !it.isLoading }
                assertFalse(state.canReadCatalog)
                assertFalse(state.canManageCatalog)
                assertNull(state.storeId)
                assertNull(state.storeCurrency)
                assertTrue(state.products.isEmpty())
                assertTrue(state.categories.isEmpty())
                assertTrue(state.units.isEmpty())
                assertNull(state.selectedProductDetail)
                assertNull(state.activeDialog)
                assertEquals(0, activeObserveSubscriptions.get())

                // محاولات فتح نماذج وإرسال عمليات كتابة قبل تحميل المتجر تُرفض بالكامل
                vm.onOpenCreateProductDialog()
                vm.onOpenCreateCategoryDialog()
                vm.onOpenCreateUnitDialog()
                vm.submitProductForm()
                vm.submitUnitForm()
                assertNull(vm.uiState.value.activeDialog)
                assertEquals(0, writeCalls.get())
            } finally {
                collectorJob.cancel()
            }
        } finally {
            env.db.close()
        }
    }

    // =========================================================================
    // مساعدات الاختبار الداخلية (تتبع الاشتراكات / حقن التدفقات التفاعلية)
    // =========================================================================

    private open class DelegatingCatalogRepository(
        private val delegate: CatalogRepository
    ) : CatalogRepository by delegate

    private class TrackingCatalogRepository(
        private val delegate: CatalogRepository,
        private val activeObserveCounter: AtomicInteger,
        private val recoveryOverride: StateFlow<Boolean>? = null
    ) : CatalogRepository by delegate {

        override val isRecoveryUnverified: StateFlow<Boolean>
            get() = recoveryOverride ?: delegate.isRecoveryUnverified

        private fun <T> Flow<T>.tracked(): Flow<T> = this
            .onStart { activeObserveCounter.incrementAndGet() }
            .onCompletion { activeObserveCounter.decrementAndGet() }

        override fun observeCategories(storeId: String): Flow<List<ProductCategory>> =
            delegate.observeCategories(storeId).tracked()

        override fun observeUnits(storeId: String): Flow<List<UnitOfMeasure>> =
            delegate.observeUnits(storeId).tracked()

        override fun observeProducts(storeId: String, includeArchived: Boolean): Flow<List<Product>> =
            delegate.observeProducts(storeId, includeArchived).tracked()

        override fun searchProducts(storeId: String, query: String, includeArchived: Boolean): Flow<List<Product>> =
            delegate.searchProducts(storeId, query, includeArchived).tracked()

        override fun observeUnitConversions(storeId: String, productId: String): Flow<List<ProductUnitConversion>> =
            delegate.observeUnitConversions(storeId, productId).tracked()

        override fun observeBarcodes(storeId: String, productId: String): Flow<List<ProductBarcode>> =
            delegate.observeBarcodes(storeId, productId).tracked()
    }

    private class FakeReactiveStoreRepository(
        private val delegate: StoreRepository,
        private val activeStoreFlow: StateFlow<Store?>
    ) : StoreRepository by delegate {
        override fun observeActiveStore(): Flow<Store?> = activeStoreFlow
    }

    private class FakeReactiveUserRepository(
        private val delegate: UserRepository,
        private val activeUserFlow: StateFlow<UserAccount?>
    ) : UserRepository by delegate {
        override fun observeActiveUser(storeId: String): Flow<UserAccount?> = activeUserFlow
    }
}
