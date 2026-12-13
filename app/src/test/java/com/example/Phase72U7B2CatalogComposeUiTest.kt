package com.example

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.feedback.FeedbackManager
import com.example.core.result.AppResult
import com.example.data.local.database.SmartGroceryDatabase
import com.example.di.AppContainer
import com.example.domain.model.Currency
import com.example.domain.model.Product
import com.example.domain.model.ProductBarcode
import com.example.domain.model.ProductCategory
import com.example.domain.model.ProductUnitConversion
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.AddBarcodeRequest
import com.example.domain.repository.AddUnitConversionRequest
import com.example.domain.repository.CatalogSessionScopeKey
import com.example.domain.repository.CreateCategoryRequest
import com.example.domain.repository.CreateProductRequest
import com.example.domain.repository.ProductCatalogLockInfo
import com.example.domain.usecase.CreateUserRequest
import com.example.domain.usecase.StoreInitializationRequest
import com.example.ui.navigation.AppRoute
import com.example.ui.navigation.ErpSection
import com.example.ui.screens.catalog.BarcodeFormDraft
import com.example.ui.screens.catalog.CatalogDialogState
import com.example.ui.screens.catalog.CatalogHierarchyHelper
import com.example.ui.screens.catalog.CatalogLockHelper
import com.example.ui.screens.catalog.CatalogProductDetailState
import com.example.ui.screens.catalog.CatalogScreen
import com.example.ui.screens.catalog.CatalogScreenContent
import com.example.ui.screens.catalog.CatalogTab
import com.example.ui.screens.catalog.CatalogUiState
import com.example.ui.screens.catalog.CatalogViewModel
import com.example.ui.screens.catalog.ConversionFormDraft
import com.example.ui.screens.catalog.ProductEditLockSummary
import com.example.ui.screens.catalog.ProductFormDraft
import com.example.ui.screens.inventory.InventoryScreenContent
import com.example.ui.screens.inventory.InventoryUiState
import com.example.ui.theme.SmartGroceryTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicInteger

/**
 * اختبارات القبول الرسمية لواجهات Compose وإدارة الدليل وربط التنقل — Phase 7.2-U7-B2 (T6 / T10 / T11 + Navigation + HID).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase72U7B2CatalogComposeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun sampleUser(role: UserRole, isActive: Boolean = true, storeId: String = "STR-B2") = UserAccount(
        userId = "u_${role.name}_${if (isActive) "act" else "off"}",
        storeId = storeId,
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

    private fun sampleUnit(id: String, code: String, nameAr: String) = UnitOfMeasure(
        unitId = id,
        storeId = "STR-B2",
        code = code,
        nameAr = nameAr,
        allowFractionalQty = false,
        isActive = true,
        createdAt = 1L,
        updatedAt = 1L
    )

    private fun sampleCategory(id: String, name: String, parentId: String? = null) = ProductCategory(
        categoryId = id,
        storeId = "STR-B2",
        name = name,
        description = "",
        parentCategoryId = parentId,
        sortOrder = 0,
        isActive = true,
        createdAt = 1L,
        updatedAt = 1L
    )

    private fun sampleProduct(
        id: String = "P-1",
        sku: String = "SKU-1",
        name: String = "حليب طازج 1 لتر",
        categoryId: String? = "CAT-1",
        baseUnitId: String = "U-PCS",
        price: String = "12.50",
        trackExpiry: Boolean = true,
        isArchived: Boolean = false
    ) = Product(
        productId = id,
        storeId = "STR-B2",
        categoryId = categoryId,
        sku = sku,
        name = name,
        description = "وصف اختباري",
        baseUnitId = baseUnitId,
        defaultSalePrice = BigDecimal(price),
        taxRatePercent = BigDecimal("15.00"),
        minStockLevel = BigDecimal("2"),
        trackExpiry = trackExpiry,
        allowFractionalQty = false,
        isActive = !isArchived,
        isArchived = isArchived,
        createdAt = 1L,
        updatedAt = 1L
    )

    private fun sampleConversion(
        id: String,
        productId: String,
        unitId: String,
        factor: String,
        isBase: Boolean,
        salePrice: String
    ) = ProductUnitConversion(
        conversionId = id,
        storeId = "STR-B2",
        productId = productId,
        unitId = unitId,
        factorToBase = BigDecimal(factor),
        isBaseUnit = isBase,
        salePrice = BigDecimal(salePrice),
        isDefaultPurchaseUnit = isBase,
        isDefaultSaleUnit = isBase,
        isActive = true,
        createdAt = 1L,
        updatedAt = 1L
    )

    private fun sampleBarcode(
        id: String,
        productId: String,
        unitId: String,
        code: String,
        isPrimary: Boolean
    ) = ProductBarcode(
        barcodeId = id,
        storeId = "STR-B2",
        productId = productId,
        unitId = unitId,
        barcode = code,
        isPrimary = isPrimary,
        createdAt = 1L
    )

    private fun buildRichCatalogState(
        role: UserRole,
        currency: Currency? = Currency.USD,
        tab: CatalogTab = CatalogTab.PRODUCTS,
        barcodes: List<ProductBarcode> = listOf(
            sampleBarcode("BC-1", "P-1", "U-PCS", "6281001001001", isPrimary = true)
        ),
        isRecoveryUnverified: Boolean = false,
        activeDialog: CatalogDialogState? = null,
        includeDetail: Boolean = true
    ): CatalogUiState {
        val user = sampleUser(role)
        val scope = CatalogSessionScopeKey.from("STR-B2", user, isRecoveryUnverified)
        val pcs = sampleUnit("U-PCS", "PCS", "حبة")
        val ctn = sampleUnit("U-CTN", "CTN", "كرتون")
        val box = sampleUnit("U-BOX", "BOX", "عبوة")
        val rootCat = sampleCategory("CAT-1", "ألبان ومشروبات")
        val childCat = sampleCategory("CAT-2", "حليب", parentId = "CAT-1")
        val product = sampleProduct()
        val baseConv = sampleConversion("CONV-1", "P-1", "U-PCS", "1", true, "12.50")
        val ctnConv = sampleConversion("CONV-2", "P-1", "U-CTN", "6", false, "70.00")
        val conversions = listOf(baseConv, ctnConv)
        val units = listOf(pcs, ctn, box)
        val categories = listOf(rootCat, childCat)
        val lockInfo = if (scope.canManageCatalog) {
            ProductCatalogLockInfo(
                productId = "P-1",
                hasStockHistory = false,
                canEditBaseUnit = false,
                canEditTrackExpiry = true,
                lockedConversionUnitIds = emptySet()
            )
        } else {
            null
        }
        val detail = if (includeDetail) {
            CatalogProductDetailState(
                scopeKey = scope,
                product = product,
                baseUnitName = pcs.nameAr,
                categoryName = rootCat.name,
                conversions = conversions,
                conversionStates = conversions.map { conv ->
                    CatalogLockHelper.resolveConversionActionState(
                        conversion = conv,
                        unit = units.firstOrNull { it.unitId == conv.unitId },
                        barcodes = barcodes,
                        lockInfo = lockInfo,
                        canManageCatalog = scope.canManageCatalog
                    )
                },
                activeConversionsForBarcode = conversions,
                barcodes = barcodes,
                lockInfo = lockInfo,
                isLoadingLockInfo = false,
                editLocks = CatalogLockHelper.resolveProductEditLocks(product, conversions, barcodes, lockInfo)
            )
        } else {
            null
        }

        return CatalogUiState(
            scopeKey = scope,
            storeId = "STR-B2",
            storeName = "بقالة الأمل",
            storeCurrency = currency,
            storeDefaultTaxRatePercent = BigDecimal("15"),
            activeUser = user,
            isRecoveryUnverified = isRecoveryUnverified,
            selectedTab = tab,
            products = listOf(product),
            totalProductCount = 1,
            activeProductCount = 1,
            archivedProductCount = 0,
            categories = categories,
            hierarchicalCategories = CatalogHierarchyHelper.buildHierarchicalCategories(categories, listOf(product)),
            units = units,
            activeUnitsForSelection = units,
            selectedProductDetail = detail,
            activeDialog = activeDialog,
            isLoading = false
        )
    }

    private fun collectAllSemanticsText(node: SemanticsNode, out: MutableList<String>) {
        node.config.getOrElseNullable(SemanticsProperties.Text) { null }?.forEach { out.add(it.text) }
        node.config.getOrElseNullable(SemanticsProperties.EditableText) { null }?.let { out.add(it.text) }
        node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.forEach { out.add(it) }
        node.children.forEach { child -> collectAllSemanticsText(child, out) }
    }

    private fun assertTagAbsent(tag: String) {
        assertTrue(
            "Expected tag '$tag' to be absent from semantics tree",
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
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

    // =========================================================================
    // T6 (أ): زر الدخول inventory_open_catalog_button للأدوار الستة وحجبه عند Recovery
    // =========================================================================
    @Test
    fun t6a_inventoryOpenCatalogButton_visibleForAllSixActiveRoles_hiddenOnRecoveryAndInvokesCallback() {
        val currentState = mutableStateOf(
            InventoryUiState(
                storeId = "STR-B2",
                activeUser = sampleUser(UserRole.OWNER),
                isRecoveryUnverified = false,
                isLoading = false
            )
        )
        val openClicks = AtomicInteger(0)

        composeRule.setContent {
            SmartGroceryTheme {
                InventoryScreenContent(
                    uiState = currentState.value,
                    onSearchQueryChange = {},
                    onFilterChange = {},
                    onSelectWarehouse = {},
                    onSelectProduct = {},
                    onDismissProductDetail = {},
                    onOpenSettings = {},
                    onOpenCatalog = { openClicks.incrementAndGet() }
                )
            }
        }

        // الأدوار الستة النشطة عند !isRecoveryUnverified -> الزر ظاهر ويستدعي onOpenCatalog
        UserRole.entries.forEachIndexed { idx, role ->
            composeRule.runOnIdle {
                currentState.value = InventoryUiState(
                    storeId = "STR-B2",
                    activeUser = sampleUser(role, isActive = true),
                    isRecoveryUnverified = false,
                    isLoading = false
                )
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("inventory_open_catalog_button")
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()
            assertEquals("Click count must increment for role $role", idx + 1, openClicks.get())
        }

        // عند isRecoveryUnverified == true -> إخفاء/حجب تام للزر
        composeRule.runOnIdle {
            currentState.value = InventoryUiState(
                storeId = "STR-B2",
                activeUser = sampleUser(UserRole.OWNER, isActive = true),
                isRecoveryUnverified = true,
                isLoading = false
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_recovery_banner").assertIsDisplayed()
        assertTagAbsent("inventory_open_catalog_button")

        // عند مستخدم غير نشط -> إخفاء الزر أيضاً
        composeRule.runOnIdle {
            currentState.value = InventoryUiState(
                storeId = "STR-B2",
                activeUser = sampleUser(UserRole.OWNER, isActive = false),
                isRecoveryUnverified = false,
                isLoading = false
            )
        }
        composeRule.waitForIdle()
        assertTagAbsent("inventory_open_catalog_button")
    }

    // =========================================================================
    // T6 (ب): RBAC في CatalogScreen (أزرار الإدارة للثلاثة الإداريين وإخفاؤها تماماً لأدوار القراءة)
    // =========================================================================
    @Test
    fun t6b_catalogScreenRbac_showsManagementButtonsForAdminRoles_andHidesAllForReadOnlyRoles() {
        val stateHolder = mutableStateOf(buildRichCatalogState(UserRole.OWNER, tab = CatalogTab.PRODUCTS))

        composeRule.setContent {
            SmartGroceryTheme {
                CatalogScreenContent(uiState = stateHolder.value)
            }
        }

        val adminRoles = listOf(UserRole.OWNER, UserRole.MANAGER, UserRole.INVENTORY_CLERK)
        for (role in adminRoles) {
            composeRule.runOnIdle { stateHolder.value = buildRichCatalogState(role, tab = CatalogTab.PRODUCTS) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("catalog_add_product_button").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("catalog_edit_product_button").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("catalog_archive_product_button").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("catalog_add_conversion_button").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("catalog_add_barcode_button").performScrollTo().assertIsDisplayed()
            assertTagAbsent("catalog_read_only_badge")

            composeRule.runOnIdle { stateHolder.value = buildRichCatalogState(role, tab = CatalogTab.CATEGORIES) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("catalog_add_category_button").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("catalog_edit_category_CAT-1").performScrollTo().assertIsDisplayed()

            composeRule.runOnIdle { stateHolder.value = buildRichCatalogState(role, tab = CatalogTab.UNITS) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("catalog_add_unit_button").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("catalog_edit_unit_U-PCS").performScrollTo().assertIsDisplayed()
        }

        val readOnlyRoles = listOf(UserRole.CASHIER, UserRole.ACCOUNTANT, UserRole.VIEWER)
        for (role in readOnlyRoles) {
            composeRule.runOnIdle { stateHolder.value = buildRichCatalogState(role, tab = CatalogTab.PRODUCTS) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("catalog_read_only_badge").assertIsDisplayed()
            composeRule.onNodeWithTag("catalog_read_only_notice").performScrollTo().assertIsDisplayed()
            assertTagAbsent("catalog_add_product_button")
            assertTagAbsent("catalog_edit_product_button")
            assertTagAbsent("catalog_archive_product_button")
            assertTagAbsent("catalog_unarchive_product_button")
            assertTagAbsent("catalog_add_conversion_button")
            assertTagAbsent("catalog_edit_conversion_CONV-1")
            assertTagAbsent("catalog_delete_conversion_CONV-2")
            assertTagAbsent("catalog_add_barcode_button")
            assertTagAbsent("catalog_delete_barcode_BC-1")

            composeRule.runOnIdle { stateHolder.value = buildRichCatalogState(role, tab = CatalogTab.CATEGORIES) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("catalog_category_row_CAT-1").performScrollTo().assertIsDisplayed()
            assertTagAbsent("catalog_add_category_button")
            assertTagAbsent("catalog_edit_category_CAT-1")
            assertTagAbsent("catalog_add_subcategory_CAT-1")

            composeRule.runOnIdle { stateHolder.value = buildRichCatalogState(role, tab = CatalogTab.UNITS) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("catalog_unit_row_U-PCS").performScrollTo().assertIsDisplayed()
            assertTagAbsent("catalog_add_unit_button")
            assertTagAbsent("catalog_edit_unit_U-PCS")
        }
    }

    // =========================================================================
    // T6 (ج): قياس معزول لـ audit_logs Delta == 0 عبر التصفح الفعلي لكل دور قراءة على حدة
    // =========================================================================
    private fun verifyReadOnlyRoleUiBrowsingZeroAuditDelta(targetRole: UserRole) {
        val db = Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()
        val container = AppContainer(context = context, databaseOverride = db)
        val vmStore = ViewModelStore()

        try {
            // 1. تجهيز قاعدة البيانات والجلسة وبيانات الاختبار أولاً (خارج فترة القياس)
            val (storeId, productId, categoryId, unitId) = runBlocking {
                val initRes = container.initializeStoreUseCase(
                    StoreInitializationRequest(
                        storeName = "بقالة تدقيق القراءة ${targetRole.name}",
                        commercialRegistration = "CR-RO",
                        taxNumber = "300111222",
                        phone = "0500000001",
                        address = "جدة",
                        currency = Currency.USD,
                        openingCapitalInput = "50000.00",
                        defaultTaxRateInput = "15.00",
                        ownerFullName = "المالك",
                        ownerUsername = "owner_ro",
                        ownerPin = "1234"
                    )
                ) as AppResult.Success
                val sid = initRes.data.storeId
                val owner = container.userRepository.getActiveUser(sid)!!
                val ownerScope = CatalogSessionScopeKey.from(sid, owner, false)

                val cat = (container.manageCatalogUseCase.createCategory(
                    actor = owner,
                    request = CreateCategoryRequest(storeId = sid, name = "مشروبات باردة"),
                    expectedScopeKey = ownerScope
                ) as AppResult.Success).data

                val units = (container.manageCatalogUseCase.getUnits(owner, sid, ownerScope) as AppResult.Success).data
                val pcs = units.first { it.code == "PCS" }
                val ctn = units.first { it.code == "CTN" }

                val prod = (container.manageCatalogUseCase.createProduct(
                    actor = owner,
                    request = CreateProductRequest(
                        storeId = sid,
                        categoryId = cat.categoryId,
                        sku = "JUICE-01",
                        name = "عصير برتقال طبيعي",
                        baseUnitId = pcs.unitId,
                        defaultSalePrice = BigDecimal("7.50"),
                        minStockLevel = BigDecimal("2"),
                        trackExpiry = true
                    ),
                    expectedScopeKey = ownerScope
                ) as AppResult.Success).data

                container.manageCatalogUseCase.addUnitConversion(
                    actor = owner,
                    request = AddUnitConversionRequest(
                        storeId = sid,
                        productId = prod.productId,
                        unitId = ctn.unitId,
                        factorToBase = BigDecimal("12"),
                        salePrice = BigDecimal("84.00")
                    ),
                    expectedScopeKey = ownerScope
                ) as AppResult.Success

                container.manageCatalogUseCase.addBarcode(
                    actor = owner,
                    request = AddBarcodeRequest(
                        storeId = sid,
                        productId = prod.productId,
                        unitId = pcs.unitId,
                        barcode = "628555000111",
                        isPrimary = true
                    ),
                    expectedScopeKey = ownerScope
                ) as AppResult.Success

                val reader = (container.manageUsersUseCase.createUser(
                    storeId = sid,
                    actor = owner,
                    request = CreateUserRequest(
                        fullName = "مستخدم ${targetRole.arabicTitle}",
                        username = "u_${targetRole.name.lowercase()}",
                        role = targetRole,
                        pin = "4321"
                    )
                ) as AppResult.Success).data

                // تبديل الجلسة للدور المطلوب قبل بدء القياس
                container.userRepository.switchActiveSession(sid, reader.userId, System.currentTimeMillis())

                Quad(sid, prod.productId, cat.categoryId, pcs.unitId)
            }

            val catalogVm = createVm(vmStore, CatalogViewModel::class.java) {
                CatalogViewModel(
                    storeRepository = container.storeRepository,
                    userRepository = container.userRepository,
                    manageCatalogUseCase = container.manageCatalogUseCase,
                    feedbackManager = FeedbackManager()
                )
            }

            composeRule.setContent {
                SmartGroceryTheme {
                    CatalogScreen(viewModel = catalogVm, onNavigateBack = {})
                }
            }

            // انتظار اكتمال التحميل الأولي للشاشة قبل تسجيل beforeCount
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("catalog_product_card_$productId", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()

            // 2. تسجيل عدد سجلات audit_logs قبل فترة التصفح
            val beforeCount = runBlocking { db.auditLogDao().getAllLogsForStore(storeId).size }

            // 3. تنفيذ التصفح الفعلي عبر الواجهة: البحث، التنقل بين التبويبات، وفتح لوحة تفاصيل الصنف
            composeRule.onNodeWithTag("catalog_search_input").performScrollTo().performTextInput("عصير")
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("catalog_product_card_$productId").performScrollTo().assertIsDisplayed()

            composeRule.onNodeWithTag("catalog_search_input").performScrollTo().performTextClearance()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("catalog_tab_categories").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("catalog_category_row_$categoryId").performScrollTo().assertIsDisplayed()
            assertTagAbsent("catalog_add_category_button")

            composeRule.onNodeWithTag("catalog_tab_units").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("catalog_unit_row_$unitId").performScrollTo().assertIsDisplayed()
            assertTagAbsent("catalog_add_unit_button")

            composeRule.onNodeWithTag("catalog_tab_products").performScrollTo().performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("catalog_product_card_$productId").performScrollTo().performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("catalog_product_detail_panel", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("catalog_product_detail_panel").performScrollTo().assertIsDisplayed()
            assertTagAbsent("catalog_edit_product_button")
            assertTagAbsent("catalog_add_conversion_button")
            assertTagAbsent("catalog_add_barcode_button")

            composeRule.onNodeWithTag("catalog_close_detail_button").performScrollTo().performClick()
            composeRule.waitForIdle()

            // 4. تسجيل عدد سجلات audit_logs بعد التصفح
            val afterCount = runBlocking { db.auditLogDao().getAllLogsForStore(storeId).size }

            // 5. إثبات Delta == 0 حرفياً
            assertEquals(
                "Role $targetRole UI browsing (search + tabs + product detail) must write 0 audit_logs",
                0,
                afterCount - beforeCount
            )
        } finally {
            vmStore.clear()
            container.closeDatabase()
        }
    }

    @Test
    fun t6c_cashierUiBrowsing_isolatedMeasurement_producesZeroAuditLogsDelta() {
        verifyReadOnlyRoleUiBrowsingZeroAuditDelta(UserRole.CASHIER)
    }

    @Test
    fun t6d_accountantUiBrowsing_isolatedMeasurement_producesZeroAuditLogsDelta() {
        verifyReadOnlyRoleUiBrowsingZeroAuditDelta(UserRole.ACCOUNTANT)
    }

    @Test
    fun t6e_viewerUiBrowsing_isolatedMeasurement_producesZeroAuditLogsDelta() {
        verifyReadOnlyRoleUiBrowsingZeroAuditDelta(UserRole.VIEWER)
    }

    // =========================================================================
    // T10 (أ): أقفال تعديل الصنف والتحويل وفق lockInfo مع إتاحة الحقول غير المقفلة
    // =========================================================================
    @Test
    fun t10a_editDialogs_disableLockedFieldsAndEnableUnlockedFieldsWithArabicReasons() {
        val owner = sampleUser(UserRole.OWNER)
        val scope = CatalogSessionScopeKey.from("STR-B2", owner, false)
        val lockedProductDialog = CatalogDialogState.ProductForm(
            scopeKey = scope,
            draft = ProductFormDraft(
                editingProductId = "P-1",
                sku = "SKU-1",
                name = "حليب طازج",
                baseUnitId = "U-PCS",
                defaultSalePriceInput = "12.50",
                minStockLevelInput = "2",
                trackExpiry = true,
                canEditBaseUnit = false,
                baseUnitLockReason = "مقفل لوجود تاريخ مخزني أو دفعات أو أرصدة مسجّلة للصنف.",
                canEditTrackExpiry = false,
                trackExpiryLockReason = "مقفل لوجود تاريخ مخزني أو دفعات أو أرصدة مسجّلة للصنف حفاظاً على سلامة FEFO."
            )
        )
        val lockedConversionDialog = CatalogDialogState.ConversionForm(
            scopeKey = scope,
            draft = ConversionFormDraft(
                productId = "P-1",
                editingConversionId = "CONV-2",
                unitId = "U-CTN",
                factorToBaseInput = "6",
                salePriceInput = "70.00",
                canEditFactor = false,
                factorLockReason = "مقفل لوجود حركات مخزون تاريخية بهذه الوحدة — يُمنع تعديل المعامل."
            )
        )

        val stateHolder = mutableStateOf(
            buildRichCatalogState(UserRole.OWNER, activeDialog = lockedProductDialog)
        )

        composeRule.setContent {
            SmartGroceryTheme {
                CatalogScreenContent(uiState = stateHolder.value)
            }
        }

        // حوار تعديل الصنف: الحقول المقفلة معطّلة + الأسباب ظاهرة، وغير المقفلة مفعّلة
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("catalog_product_form_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("product_form_base_unit_selector").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("product_form_base_unit_lock_reason").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("product_form_track_expiry_switch").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("product_form_track_expiry_lock_reason").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("product_form_name_input").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("product_form_sale_price_input").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("product_form_fractional_switch").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("product_form_submit_button").assertIsEnabled()

        // حوار تعديل التحويل: معامل التحويل مقفل مع سبب عربي، وسعر البيع مفعّل
        composeRule.runOnIdle {
            stateHolder.value = buildRichCatalogState(UserRole.OWNER, activeDialog = lockedConversionDialog)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("catalog_conversion_form_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("conversion_form_factor_input").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("conversion_form_factor_lock_reason").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("conversion_form_sale_price_input").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("conversion_form_submit_button").assertIsEnabled()
    }

    // =========================================================================
    // T10 (ب): بساطة حوار إنشاء الصنف (D3-A)، غياب الباركود الأساسي، وstoreCurrency == null دون SAR
    // =========================================================================
    @Test
    fun t10b_d3aSimplifiedCreateDialog_zeroPrimaryBarcodes_andNullCurrencyWithoutSarFallback() {
        val owner = sampleUser(UserRole.OWNER)
        val scope = CatalogSessionScopeKey.from("STR-B2", owner, false)
        val nonPrimaryOnlyBarcodes = listOf(
            sampleBarcode("BC-SEC", "P-1", "U-PCS", "628999000001", isPrimary = false)
        )
        val createProductDialog = CatalogDialogState.ProductForm(
            scopeKey = scope,
            draft = ProductFormDraft(
                editingProductId = null,
                baseUnitId = "U-PCS",
                minStockLevelInput = "0",
                canEditBaseUnit = true,
                canEditTrackExpiry = true
            )
        )

        // 1) حالة storeCurrency == null + 0 باركود أساسي (دون حوار أولاً للتحقق من الشاشة والتفاصيل)
        val stateHolder = mutableStateOf(
            buildRichCatalogState(
                role = UserRole.OWNER,
                currency = null,
                barcodes = nonPrimaryOnlyBarcodes,
                activeDialog = null
            )
        )

        composeRule.setContent {
            SmartGroceryTheme {
                CatalogScreenContent(uiState = stateHolder.value)
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("catalog_missing_currency_banner").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("catalog_add_product_button").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("catalog_edit_product_button").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("catalog_no_primary_barcode_notice").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("catalog_detail_primary_barcode").performScrollTo().assertIsDisplayed()

        // التحقق من عدم تسرب SAR أو ر.س في كامل الشجرة عند storeCurrency == null
        val allTextsNullCurrency = mutableListOf<String>()
        collectAllSemanticsText(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode(), allTextsNullCurrency)
        val combinedNullCurrency = allTextsNullCurrency.joinToString(" | ")
        assertFalse("Must not fall back to SAR when storeCurrency is null: $combinedNullCurrency", combinedNullCurrency.contains("SAR", ignoreCase = true))
        assertFalse("Must not fall back to ر.س when storeCurrency is null: $combinedNullCurrency", combinedNullCurrency.contains("ر.س"))

        // 2) حوار إنشاء الصنف المبسط (D3-A) مع storeCurrency == null -> زر الحفظ معطّل وبلا حقول باركود/تحويلات مدمجة
        composeRule.runOnIdle {
            stateHolder.value = buildRichCatalogState(
                role = UserRole.OWNER,
                currency = null,
                barcodes = nonPrimaryOnlyBarcodes,
                activeDialog = createProductDialog
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("catalog_product_form_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("product_form_d3a_hint").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("product_form_missing_currency_notice").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("product_form_submit_button").assertIsNotEnabled()
        assertTagAbsent("barcode_form_input")
        assertTagAbsent("conversion_form_factor_input")
    }

    // =========================================================================
    // T11 (أ): عزل التكلفة الكامل في CatalogScreen والتفاصيل والحوارات (حتى لدور OWNER)
    // =========================================================================
    @Test
    fun t11a_costIsolation_zeroCostWacCogsProfitOrMarginStringsInScreenDetailAndDialogs() {
        val owner = sampleUser(UserRole.OWNER)
        val scope = CatalogSessionScopeKey.from("STR-B2", owner, false)
        val forbiddenTokens = listOf(
            "cost", "wac", "cogs", "profit", "margin",
            "التكلفة", "متوسط التكلفة", "تكلفة", "هامش", "الربح"
        )

        val scenarios = listOf(
            buildRichCatalogState(UserRole.OWNER, tab = CatalogTab.PRODUCTS, activeDialog = null),
            buildRichCatalogState(UserRole.OWNER, tab = CatalogTab.CATEGORIES, activeDialog = null),
            buildRichCatalogState(UserRole.OWNER, tab = CatalogTab.UNITS, activeDialog = null),
            buildRichCatalogState(
                UserRole.OWNER,
                tab = CatalogTab.PRODUCTS,
                activeDialog = CatalogDialogState.ProductForm(scope, ProductFormDraft(baseUnitId = "U-PCS"))
            ),
            buildRichCatalogState(
                UserRole.OWNER,
                tab = CatalogTab.PRODUCTS,
                activeDialog = CatalogDialogState.ConversionForm(scope, ConversionFormDraft(productId = "P-1", unitId = "U-BOX"))
            )
        )

        val stateHolder = mutableStateOf(scenarios.first())
        composeRule.setContent {
            SmartGroceryTheme {
                CatalogScreenContent(uiState = stateHolder.value)
            }
        }

        scenarios.forEachIndexed { idx, scenario ->
            composeRule.runOnIdle { stateHolder.value = scenario }
            composeRule.waitForIdle()
            val roots = composeRule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue("Expected at least one semantics root for scenario #$idx", roots.isNotEmpty())
            if (scenario.activeDialog != null) {
                assertTrue(
                    "Expected dialog root in addition to screen root for scenario #$idx",
                    roots.size >= 2
                )
            }
            val texts = mutableListOf<String>()
            roots.forEach { root -> collectAllSemanticsText(root, texts) }
            val joined = texts.joinToString("\n")
            assertTrue("Expected non-empty rendered text for scenario #$idx", joined.isNotBlank())
            forbiddenTokens.forEach { token ->
                assertFalse(
                    "Scenario #$idx leaked forbidden token '$token' in Catalog UI:\n$joined",
                    joined.contains(token, ignoreCase = true)
                )
            }
        }
    }

    // =========================================================================
    // T11 (ب): حجب كامل لبيانات الدليل والتفاصيل والحوارات عند isRecoveryUnverified == true
    // =========================================================================
    @Test
    fun t11b_recoveryUnverified_hidesAllCatalogDataDetailAndDialogs() {
        val owner = sampleUser(UserRole.OWNER)
        val recoveryScope = CatalogSessionScopeKey.from("STR-B2", owner, isRecoveryUnverified = true)
        val recoveryStateWithStaleData = buildRichCatalogState(
            role = UserRole.OWNER,
            isRecoveryUnverified = true,
            activeDialog = CatalogDialogState.ProductForm(recoveryScope, ProductFormDraft(baseUnitId = "U-PCS")),
            includeDetail = true
        )

        composeRule.setContent {
            SmartGroceryTheme {
                CatalogScreenContent(uiState = recoveryStateWithStaleData)
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("catalog_recovery_banner").assertIsDisplayed()
        assertTagAbsent("catalog_tab_products")
        assertTagAbsent("catalog_tab_categories")
        assertTagAbsent("catalog_tab_units")
        assertTagAbsent("catalog_product_card_P-1")
        assertTagAbsent("catalog_product_detail_panel")
        assertTagAbsent("catalog_product_form_dialog")
        assertTagAbsent("catalog_add_product_button")
    }

    // =========================================================================
    // التنقل عبر AppRoute.CATALOG والرجوع + RTL + مدخل الباركود اليدوي وHID Enter
    // =========================================================================
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun navAndHid_appRouteCatalogNavigationBackRtl_andBarcodeDialogManualAndHidEnterSubmit() {
        // التحقق من أن CATALOG مسار فرعي مستقل لا يعدّل ErpSection
        assertEquals("catalog", AppRoute.CATALOG)
        assertFalse(ErpSection.isMainAppRoute(AppRoute.CATALOG))
        assertTrue(ErpSection.entries.none { it.route == AppRoute.CATALOG })

        val owner = sampleUser(UserRole.OWNER)
        val scope = CatalogSessionScopeKey.from("STR-B2", owner, false)
        val barcodeDraft = mutableStateOf(
            BarcodeFormDraft(productId = "P-1", barcodeInput = "", unitId = "U-PCS", isPrimary = true)
        )
        val showBarcodeDialog = mutableStateOf(false)
        val submittedBarcodes = mutableListOf<String>()
        var capturedDirection: LayoutDirection? = null

        composeRule.setContent {
            SmartGroceryTheme {
                capturedDirection = LocalLayoutDirection.current
                val navController = rememberNavController()
                NavHost(
                    navController = navController,
                    startDestination = AppRoute.INVENTORY
                ) {
                    composable(AppRoute.INVENTORY) {
                        InventoryScreenContent(
                            uiState = InventoryUiState(
                                storeId = "STR-B2",
                                activeUser = owner,
                                isRecoveryUnverified = false,
                                isLoading = false
                            ),
                            onSearchQueryChange = {},
                            onFilterChange = {},
                            onSelectWarehouse = {},
                            onSelectProduct = {},
                            onDismissProductDetail = {},
                            onOpenSettings = {},
                            onOpenCatalog = {
                                navController.navigate(AppRoute.CATALOG) {
                                    launchSingleTop = true
                                }
                            }
                        )
                    }
                    composable(AppRoute.CATALOG) {
                        val activeDialog = if (showBarcodeDialog.value) {
                            CatalogDialogState.BarcodeForm(scopeKey = scope, draft = barcodeDraft.value)
                        } else {
                            null
                        }
                        CatalogScreenContent(
                            uiState = buildRichCatalogState(
                                role = UserRole.OWNER,
                                activeDialog = activeDialog
                            ),
                            onNavigateBack = { navController.popBackStack() },
                            onOpenAddBarcodeDialog = { showBarcodeDialog.value = true },
                            onUpdateBarcodeDraft = { transform -> barcodeDraft.value = transform(barcodeDraft.value) },
                            onSubmitBarcodeForm = {
                                submittedBarcodes.add(barcodeDraft.value.barcodeInput)
                                barcodeDraft.value = barcodeDraft.value.copy(barcodeInput = "")
                            },
                            onDismissDialog = { showBarcodeDialog.value = false }
                        )
                    }
                }
            }
        }

        // 1) RTL والتنقل من Inventory -> Catalog
        composeRule.waitForIdle()
        assertEquals(LayoutDirection.Rtl, capturedDirection)
        composeRule.onNodeWithTag("inventory_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_open_catalog_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("catalog_screen").assertIsDisplayed()

        // 2) فتح حوار الباركود وإرسال باركود يدوياً بزر الحفظ
        composeRule.onNodeWithTag("catalog_add_barcode_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("catalog_barcode_form_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("barcode_form_input").performTextInput("628000111222")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("barcode_form_submit_button").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("628000111222"), submittedBarcodes)

        // 3) إرسال باركود عبر ماسح HID بمفتاح Enter (Key.Enter)
        composeRule.onNodeWithTag("barcode_form_input").performTextInput("628000333444")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("barcode_form_input").performKeyInput {
            pressKey(Key.Enter)
        }
        composeRule.waitForIdle()
        assertEquals(listOf("628000111222", "628000333444"), submittedBarcodes)

        // 4) إرسال باركود عبر ImeAction.Done
        composeRule.onNodeWithTag("barcode_form_input").performTextInput("628000555666")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("barcode_form_input").performImeAction()
        composeRule.waitForIdle()
        assertEquals(listOf("628000111222", "628000333444", "628000555666"), submittedBarcodes)

        // 5) إغلاق الحوار والرجوع عبر زر الرجوع إلى InventoryScreen
        composeRule.onNodeWithTag("barcode_form_cancel_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("catalog_navigate_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_screen").assertIsDisplayed()
    }

    private data class Quad<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D
    )
}
