package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.local.database.DatabaseMigrations
import com.example.data.local.database.InventorySchemaTriggers
import com.example.data.local.database.SmartGroceryDatabase
import com.example.di.AppContainer
import com.example.domain.model.AppThemeMode
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.Currency
import com.example.domain.model.Permission
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.StockMovementLineInput
import com.example.domain.model.StockMovementType
import com.example.domain.model.StoreCurrencyConfig
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.AdditionalUnitConversionInput
import com.example.domain.repository.BarcodeInput
import com.example.domain.repository.CreateProductRequest
import com.example.domain.usecase.CreateUserRequest
import com.example.domain.usecase.StoreInitializationRequest
import com.example.domain.usecase.UpdateStoreAndSettingsRequest
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.example.ui.screens.audit.AuditLogViewModel
import com.example.ui.screens.dashboard.DashboardViewModel
import com.example.ui.screens.settings.SettingsViewModel
import com.example.ui.screens.setup.StoreSetupViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

/**
 * حزمة اختبارات إغلاق Phase 7.1-C — التحقق الأمني والـ RBAC والنسخ الاحتياطي الذري لـ 17 جدولاً
 * وإغلاق فجوات التدقيق المحاسبي الـ 15.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase71CSecurityAndBackupTest {

    private fun createInMemoryV3Database(context: Context): SmartGroceryDatabase {
        return Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()
    }

    private fun createDiskV3Database(context: Context, dbName: String): SmartGroceryDatabase {
        return Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()
    }

    private suspend fun setupDefaultStore(
        container: AppContainer,
        currency: Currency = Currency.YER_NEW,
        secondaryCurrencies: Set<Currency> = emptySet(),
        exchangeRateInputs: Map<Currency, String> = emptyMap()
    ): Pair<String, UserAccount> {
        val initRes = container.initializeStoreUseCase(
            StoreInitializationRequest(
                storeName = "بقالة الأمان والشفافية",
                commercialRegistration = "CR-71C",
                taxNumber = "TX-71C",
                phone = "777112233",
                address = "صنعاء",
                currency = currency,
                enabledSecondaryCurrencies = secondaryCurrencies,
                exchangeRateInputs = exchangeRateInputs,
                openingCapitalInput = "500000.00",
                defaultTaxRateInput = "0.00",
                ownerFullName = "أحمد المالك",
                ownerUsername = "owner_71c",
                ownerPin = "1234"
            )
        )
        assertTrue("Store init failed: $initRes", initRes is AppResult.Success)
        val storeId = (initRes as AppResult.Success).data.storeId
        val owner = container.userRepository.getActiveUser(storeId)!!
        return storeId to owner
    }

    private suspend fun createUserWithRole(
        container: AppContainer,
        storeId: String,
        owner: UserAccount,
        username: String,
        fullName: String,
        role: UserRole,
        pin: String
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
        assertTrue("Failed to create $role: $res", res is AppResult.Success)
        return (res as AppResult.Success).data
    }

    @Test
    fun rbacSecurityMatrix_blocksAllFinancialCostAndAuditLeaksAcrossAllFiveRoles() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            // 0. إثبات عدم وجود مقبض database عام داخل AppContainer
            val publicDbProps = AppContainer::class.java.methods
                .filter { it.name == "getDatabase" }
            assertTrue("AppContainer must not expose public database getter", publicDbProps.isEmpty())

            val (storeId, owner) = setupDefaultStore(container)
            val manager = createUserWithRole(container, storeId, owner, "mgr1", "خالد المدير", UserRole.MANAGER, "2222")
            val cashier = createUserWithRole(container, storeId, owner, "cash1", "سعيد الكاشير", UserRole.CASHIER, "3333")
            val clerk = createUserWithRole(container, storeId, owner, "clerk1", "علي المخزني", UserRole.INVENTORY_CLERK, "4444")
            val viewer = createUserWithRole(container, storeId, owner, "view1", "مراقب فقط", UserRole.VIEWER, "5555")

            // التأكد من مصفوفة الصلاحيات لدور VIEWER
            assertTrue(viewer.hasPermission(Permission.VIEW_DASHBOARD))
            assertFalse(viewer.hasPermission(Permission.VIEW_PRODUCT_COST))
            assertFalse(viewer.hasPermission(Permission.VIEW_AUDIT_LOG))
            assertFalse(viewer.hasPermission(Permission.MANAGE_INVENTORY))
            assertFalse(viewer.hasPermission(Permission.RECORD_SALES))

            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val pcs = container.inventoryRepository.getUnits(storeId).first { it.code == "PCS" }

            // المالك ينشئ صنفاً ويسجل رصيداً افتتاحياً
            val product = (container.inventoryRepository.createProduct(
                actor = owner,
                request = CreateProductRequest(
                    storeId = storeId,
                    sku = "SKU-RBAC-1",
                    name = "سكر السعيد 5 كجم",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("4500.00")
                )
            ) as AppResult.Success).data

            val opening = (container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.OPENING_BALANCE,
                    referenceType = "OPN",
                    referenceId = "OPN-RBAC-1",
                    idempotencyKey = "IDEM-RBAC-OPN-1",
                    lines = listOf(StockMovementLineInput(product.productId, pcs.unitId, BigDecimal("20"), BigDecimal("3000.00")))
                )
            ) as AppResult.Success).data
            assertTrue(opening.costsIncluded)
            assertEquals(BigDecimal("60000.00"), opening.movement.totalCostValue)
            assertEquals(BigDecimal("3000.000000"), opening.lines.single().wacAfter)

            // 1. OWNER و MANAGER مسموح لهما بالاستعلامات المالية وسجل التدقيق
            for (privileged in listOf(owner, manager)) {
                val balRes = container.inventoryRepository.getStockBalance(privileged, storeId, wh.warehouseId, product.productId)
                assertTrue("${privileged.role} must read stock balance", balRes is AppResult.Success)
                assertEquals(BigDecimal("3000.000000"), (balRes as AppResult.Success).data!!.avgUnitCost)

                val balancesFlow = container.inventoryRepository.observeBalancesForWarehouse(privileged, storeId, wh.warehouseId).first()
                assertEquals(1, balancesFlow.size)

                val linesRes = container.inventoryRepository.getLedgerLines(privileged, storeId, wh.warehouseId, product.productId)
                assertTrue(linesRes is AppResult.Success)
                assertEquals(1, (linesRes as AppResult.Success).data.size)

                val recentMoves = container.inventoryRepository.observeRecentMovements(privileged, storeId).first()
                assertEquals(1, recentMoves.size)

                val reconRes = container.inventoryRepository.verifyLedgerReconciliation(privileged, storeId, wh.warehouseId, product.productId)
                assertTrue(reconRes is AppResult.Success)
                assertTrue((reconRes as AppResult.Success).data.isConsistent)

                val valuation = (container.inventoryRepository.getProductValuationForActor(privileged, storeId, wh.warehouseId, product.productId) as AppResult.Success).data
                assertEquals(BigDecimal("3000.000000"), valuation.avgUnitCost)
                assertEquals(BigDecimal("60000.00"), valuation.totalCostValue)
                assertEquals(BigDecimal("1500.00"), valuation.estimatedUnitProfit)

                assertTrue(container.auditLogRepository.observeLogCount(privileged, storeId).first() > 0)
                assertTrue(container.auditLogRepository.observeRecentLogs(privileged, storeId, 5).first().isNotEmpty())
                assertTrue(container.auditLogRepository.observeLogs(privileged, storeId, null, "").first().isNotEmpty())
            }

            // 2. CASHIER و INVENTORY_CLERK و VIEWER ممنوعون قطعياً من كافة قراءات التكلفة وWAC والتدقيق والنسخ الاحتياطي
            for (restricted in listOf(cashier, clerk, viewer)) {
                val balRes = container.inventoryRepository.getStockBalance(restricted, storeId, wh.warehouseId, product.productId)
                assertTrue("${restricted.role} must be denied getStockBalance", balRes is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (balRes as AppResult.Error).code)

                val balancesFlow = container.inventoryRepository.observeBalancesForWarehouse(restricted, storeId, wh.warehouseId).first()
                assertTrue("${restricted.role} must receive empty financial balances flow", balancesFlow.isEmpty())

                val linesRes = container.inventoryRepository.getLedgerLines(restricted, storeId, wh.warehouseId, product.productId)
                assertTrue("${restricted.role} must be denied getLedgerLines", linesRes is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (linesRes as AppResult.Error).code)

                val recentMoves = container.inventoryRepository.observeRecentMovements(restricted, storeId).first()
                assertTrue("${restricted.role} must receive empty financial movements flow", recentMoves.isEmpty())

                val reconRes = container.inventoryRepository.verifyLedgerReconciliation(restricted, storeId, wh.warehouseId, product.productId)
                assertTrue("${restricted.role} must be denied verifyLedgerReconciliation", reconRes is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (reconRes as AppResult.Error).code)

                val valuation = (container.inventoryRepository.getProductValuationForActor(restricted, storeId, wh.warehouseId, product.productId) as AppResult.Success).data
                assertEquals(BigDecimal("20.0000"), valuation.qtyOnHand)
                assertNull("${restricted.role} must NOT see avgUnitCost", valuation.avgUnitCost)
                assertNull("${restricted.role} must NOT see totalCostValue", valuation.totalCostValue)
                assertNull("${restricted.role} must NOT see estimatedUnitProfit", valuation.estimatedUnitProfit)
                assertNull("${restricted.role} must NOT see estimatedMarginPercent", valuation.estimatedMarginPercent)

                // الاستعلامات التشغيلية الآمنة (كميات فقط بدون أي حقول تكلفة أو ربح) تعمل بنجاح
                val opBal = (container.inventoryRepository.getOperationalStockBalance(restricted, storeId, wh.warehouseId, product.productId) as AppResult.Success).data!!
                assertEquals(BigDecimal("20.0000"), opBal.qtyOnHand)
                assertEquals(1L, opBal.lastLedgerSeq)
                assertEquals(1, container.inventoryRepository.observeOperationalBalancesForWarehouse(restricted, storeId, wh.warehouseId).first().size)
                assertEquals(1, (container.inventoryRepository.getOperationalLedgerLines(restricted, storeId, wh.warehouseId, product.productId) as AppResult.Success).data.size)
                assertEquals(1, container.inventoryRepository.observeOperationalRecentMovements(restricted, storeId).first().size)

                // حجب سجل التدقيق والنسخ الاحتياطي بالكامل
                assertEquals(0, container.auditLogRepository.observeLogCount(restricted, storeId).first())
                assertTrue(container.auditLogRepository.observeRecentLogs(restricted, storeId, 5).first().isEmpty())
                assertTrue(container.auditLogRepository.observeLogs(restricted, storeId, null, "").first().isEmpty())

                val backupRes = container.backupRepository.buildBackupPayload(storeId, restricted)
                assertTrue("${restricted.role} must be denied buildBackupPayload", backupRes is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (backupRes as AppResult.Error).code)
            }

            // 3. ترحيل SALE_OUT من CASHIER ينجح لكن يُخفي كافة حقول التكلفة والـ WAC في الرد الأول وعند إعادة الإرسال (Idempotent Replay)
            val cashierSaleReq = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                movementType = StockMovementType.SALE_OUT,
                referenceType = "INV",
                referenceId = "INV-CASH-1",
                idempotencyKey = "IDEM-CASH-SALE-1",
                lines = listOf(StockMovementLineInput(product.productId, pcs.unitId, BigDecimal("2")))
            )
            val cashierSaleFresh = (container.inventoryRepository.postStockMovement(cashier, cashierSaleReq) as AppResult.Success).data
            assertFalse(cashierSaleFresh.wasIdempotentReplay)
            assertFalse("Cashier sale result must redact costs", cashierSaleFresh.costsIncluded)
            assertNull(cashierSaleFresh.movement.totalCostValue)
            assertNull(cashierSaleFresh.lines.single().unitCostBase)
            assertNull(cashierSaleFresh.lines.single().lineTotalCostBase)
            assertNull(cashierSaleFresh.lines.single().valueBefore)
            assertNull(cashierSaleFresh.lines.single().valueAfter)
            assertNull(cashierSaleFresh.lines.single().wacBefore)
            assertNull(cashierSaleFresh.lines.single().wacAfter)

            val cashierSaleReplay = (container.inventoryRepository.postStockMovement(cashier, cashierSaleReq) as AppResult.Success).data
            assertTrue(cashierSaleReplay.wasIdempotentReplay)
            assertFalse("Cashier idempotent replay must ALSO redact costs", cashierSaleReplay.costsIncluded)
            assertNull(cashierSaleReplay.movement.totalCostValue)
            assertNull(cashierSaleReplay.lines.single().unitCostBase)
            assertNull(cashierSaleReplay.lines.single().lineTotalCostBase)
            assertNull(cashierSaleReplay.lines.single().wacAfter)

            // الكاشير ممنوع من PURCHASE_IN و ADJUSTMENT_OUT و DAMAGE_OUT
            for (forbiddenType in listOf(StockMovementType.PURCHASE_IN, StockMovementType.ADJUSTMENT_OUT, StockMovementType.DAMAGE_OUT)) {
                val res = container.inventoryRepository.postStockMovement(
                    cashier,
                    PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = forbiddenType,
                        referenceType = "TEST",
                        referenceId = "REF-${forbiddenType.name}",
                        idempotencyKey = "IDEM-CASH-FORB-${forbiddenType.name}",
                        lines = listOf(StockMovementLineInput(product.productId, pcs.unitId, BigDecimal("1"), BigDecimal("3000.00")))
                    )
                )
                assertTrue("Cashier must be denied $forbiddenType", res is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (res as AppResult.Error).code)
            }

            // INVENTORY_CLERK يستطيع ترحيل PURCHASE_IN لكن رد التكلفة يُحجب عنه لعدم امتلاك VIEW_PRODUCT_COST
            val clerkPurchase = (container.inventoryRepository.postStockMovement(
                clerk,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-CLERK-1",
                    idempotencyKey = "IDEM-CLERK-PO-1",
                    lines = listOf(StockMovementLineInput(product.productId, pcs.unitId, BigDecimal("5"), BigDecimal("3200.00")))
                )
            ) as AppResult.Success).data
            assertFalse(clerkPurchase.costsIncluded)
            assertNull(clerkPurchase.movement.totalCostValue)
            assertNull(clerkPurchase.lines.single().wacAfter)

            // VIEWER ممنوع من جميع عمليات الكتابة (حركات، أصناف، مستودعات، تصنيفات، وحدات)
            val viewerSale = container.inventoryRepository.postStockMovement(
                viewer,
                cashierSaleReq.copy(idempotencyKey = "IDEM-VIEWER-SALE")
            )
            assertEquals(AppErrorCode.PERMISSION_DENIED, (viewerSale as AppResult.Error).code)
            assertEquals(
                AppErrorCode.PERMISSION_DENIED,
                (container.inventoryRepository.createWarehouse(viewer, storeId, "W2", "مستودع 2") as AppResult.Error).code
            )
            assertEquals(
                AppErrorCode.PERMISSION_DENIED,
                (container.inventoryRepository.createCategory(viewer, storeId, "تصنيف") as AppResult.Error).code
            )
            assertEquals(
                AppErrorCode.PERMISSION_DENIED,
                (container.inventoryRepository.createUnit(viewer, storeId, "T1", "وحدة", false) as AppResult.Error).code
            )
            assertEquals(
                AppErrorCode.PERMISSION_DENIED,
                (container.inventoryRepository.createProduct(
                    viewer,
                    CreateProductRequest(storeId, sku = "SKU-V", name = "صنف", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("10.00"))
                ) as AppResult.Error).code
            )

            // 4. التحقق من DashboardViewModel و AuditLogViewModel عند التبديل إلى CASHIER ثم VIEWER ثم OWNER
            Dispatchers.setMain(Dispatchers.Unconfined)
            val vmStore = ViewModelStore()
            val dashVm = ViewModelProvider(
                vmStore,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        DashboardViewModel(
                            storeRepository = container.storeRepository,
                            userRepository = container.userRepository,
                            settingsRepository = container.settingsRepository,
                            auditLogRepository = container.auditLogRepository,
                            backupRepository = container.backupRepository,
                            manageUsersUseCase = container.manageUsersUseCase,
                            feedbackManager = container.feedbackManager
                        ) as T
                }
            )[DashboardViewModel::class.java]
            val auditVm = ViewModelProvider(
                vmStore,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        AuditLogViewModel(
                            storeRepository = container.storeRepository,
                            userRepository = container.userRepository,
                            auditLogRepository = container.auditLogRepository
                        ) as T
                }
            )[AuditLogViewModel::class.java]

            val dashJob = backgroundScope.launch { dashVm.uiState.collect {} }
            val auditJob = backgroundScope.launch { auditVm.uiState.collect {} }
            try {
                advanceUntilIdle()

                // أثناء جلسة OWNER -> الصلاحيات والسجلات مرئية
                val ownerDash = dashVm.uiState.first { !it.isLoading && it.activeUser?.userId == owner.userId }
                assertTrue(ownerDash.canViewFinancialSummary)
                assertTrue(ownerDash.canViewAuditLog)
                assertTrue(ownerDash.totalAuditCount > 0)
                assertTrue(ownerDash.recentAuditLogs.isNotEmpty())
                val ownerAudit = auditVm.uiState.first { !it.isLoading && it.activeUser?.userId == owner.userId }
                assertTrue(ownerAudit.canViewAuditLog)
                assertTrue(ownerAudit.logs.isNotEmpty())

                // التبديل إلى CASHIER -> صفر سجلات تدقيق و zero financial summary
                assertTrue(container.manageUsersUseCase.switchActiveUser(storeId, owner, cashier.userId, "3333") is AppResult.Success)
                val cashierDash = dashVm.uiState.first { !it.isLoading && it.activeUser?.userId == cashier.userId }
                assertFalse(cashierDash.canViewFinancialSummary)
                assertFalse(cashierDash.canViewAuditLog)
                assertFalse(cashierDash.canManageBackup)
                assertEquals(0, cashierDash.totalAuditCount)
                assertTrue(cashierDash.recentAuditLogs.isEmpty())
                val cashierAudit = auditVm.uiState.first { !it.isLoading && it.activeUser?.userId == cashier.userId }
                assertFalse(cashierAudit.canViewAuditLog)
                assertTrue(cashierAudit.logs.isEmpty())

                // التبديل إلى VIEWER -> نفس العزل الكامل
                assertTrue(container.manageUsersUseCase.switchActiveUser(storeId, cashier, viewer.userId, "5555") is AppResult.Success)
                val viewerDash = dashVm.uiState.first { !it.isLoading && it.activeUser?.userId == viewer.userId }
                assertFalse(viewerDash.canViewFinancialSummary)
                assertFalse(viewerDash.canViewAuditLog)
                assertEquals(0, viewerDash.totalAuditCount)
                assertTrue(viewerDash.recentAuditLogs.isEmpty())
                val viewerAudit = auditVm.uiState.first { !it.isLoading && it.activeUser?.userId == viewer.userId }
                assertFalse(viewerAudit.canViewAuditLog)
                assertTrue(viewerAudit.logs.isEmpty())

                // التحقق من توثيق محاولات PERMISSION_DENIED في سجل التدقيق (على مستوى المخزون/الأصناف والمستوى الأمني للنسخ الاحتياطي)
                val deniedBackupUseCase = container.backupRestoreUseCase.prepareExportPayload(storeId, viewer)
                assertTrue("VIEWER must be denied backup export via use case", deniedBackupUseCase is AppResult.Error)
                assertEquals(AppErrorCode.PERMISSION_DENIED, (deniedBackupUseCase as AppResult.Error).code)

                val allDeniedLogs = container.auditLogRepository.observeLogs(owner, storeId, null, "").first()
                    .filter { it.action == AuditAction.PERMISSION_DENIED }
                assertTrue("Expected PERMISSION_DENIED audit records across inventory/product/warehouse", allDeniedLogs.isNotEmpty())

                val securityDeniedLogs = container.auditLogRepository.observeLogs(owner, storeId, AuditEntityType.SECURITY, "").first()
                    .filter { it.action == AuditAction.PERMISSION_DENIED }
                assertTrue("Expected SECURITY PERMISSION_DENIED audit records", securityDeniedLogs.isNotEmpty())
            } finally {
                dashJob.cancel()
                auditJob.cancel()
                vmStore.clear()
                Dispatchers.resetMain()
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun policyLockedSettings_rejectAllowNegativeStockAndAllowCashierViewCostAcrossAllLayers() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            // 1. InitializeStoreUseCase يرفض allowNegativeStock=true و allowCashierViewCost=true
            val initNeg = container.initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = "متجر اختبار السياسة",
                    commercialRegistration = "",
                    taxNumber = "",
                    phone = "",
                    address = "",
                    currency = Currency.YER_NEW,
                    openingCapitalInput = "1000",
                    defaultTaxRateInput = "0",
                    ownerFullName = "مالك",
                    ownerUsername = "owner_pol",
                    ownerPin = "1234",
                    allowNegativeStock = true
                )
            )
            assertTrue(initNeg is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (initNeg as AppResult.Error).code)

            val initCost = container.initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = "متجر اختبار السياسة",
                    commercialRegistration = "",
                    taxNumber = "",
                    phone = "",
                    address = "",
                    currency = Currency.YER_NEW,
                    openingCapitalInput = "1000",
                    defaultTaxRateInput = "0",
                    ownerFullName = "مالك",
                    ownerUsername = "owner_pol",
                    ownerPin = "1234",
                    allowCashierViewCost = true
                )
            )
            assertTrue(initCost is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (initCost as AppResult.Error).code)

            // تأسيس سليم
            val (storeId, owner) = setupDefaultStore(container)
            val store = container.storeRepository.getActiveStore()!!

            // 2. UpdateStoreAndSettingsUseCase يرفض تفعيل أي منهما
            val updNeg = container.updateStoreAndSettingsUseCase(
                existingStore = store,
                actor = owner,
                request = UpdateStoreAndSettingsRequest(
                    storeName = store.name,
                    commercialRegistration = store.commercialRegistration,
                    taxNumber = store.taxNumber,
                    phone = store.phone,
                    address = store.address,
                    currency = store.currency,
                    openingCapitalInput = "500000.00",
                    defaultTaxRateInput = "0.00",
                    themeMode = AppThemeMode.LIGHT,
                    receiptFooterNote = "شكراً",
                    lowStockAlertThreshold = 5,
                    allowNegativeStock = true,
                    requirePinOnUserSwitch = true,
                    backupReminderDays = 7
                )
            )
            assertTrue(updNeg is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (updNeg as AppResult.Error).code)

            val updCost = container.updateStoreAndSettingsUseCase(
                existingStore = store,
                actor = owner,
                request = UpdateStoreAndSettingsRequest(
                    storeName = store.name,
                    commercialRegistration = store.commercialRegistration,
                    taxNumber = store.taxNumber,
                    phone = store.phone,
                    address = store.address,
                    currency = store.currency,
                    openingCapitalInput = "500000.00",
                    defaultTaxRateInput = "0.00",
                    themeMode = AppThemeMode.LIGHT,
                    receiptFooterNote = "شكراً",
                    lowStockAlertThreshold = 5,
                    allowCashierViewCost = true,
                    requirePinOnUserSwitch = true,
                    backupReminderDays = 7
                )
            )
            assertTrue(updCost is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (updCost as AppResult.Error).code)

            // 3. SettingsRepository.saveSettings يجبر القيمتين على false حتى عند التمرير المباشر
            val currentSettings = container.settingsRepository.getSettings(storeId)!!
            val saveRes = container.settingsRepository.saveSettings(
                currentSettings.copy(allowNegativeStock = true, allowCashierViewCost = true)
            )
            assertTrue(saveRes is AppResult.Success)
            val persisted = container.settingsRepository.getSettings(storeId)!!
            assertFalse(persisted.allowNegativeStock)
            assertFalse(persisted.allowCashierViewCost)

            // 4. StoreSetupViewModel و SettingsViewModel يمنعان تغييرهما إلى true
            val setupVm = StoreSetupViewModel(container.initializeStoreUseCase, container.feedbackManager)
            setupVm.onAllowNegativeStockChange(true)
            setupVm.onAllowCashierViewCostChange(true)
            assertFalse(setupVm.uiState.value.allowNegativeStock)
            assertFalse(setupVm.uiState.value.allowCashierViewCost)

            val settingsVm = SettingsViewModel(
                storeRepository = container.storeRepository,
                userRepository = container.userRepository,
                currencyRepository = container.currencyRepository,
                settingsRepository = container.settingsRepository,
                updateStoreAndSettingsUseCase = container.updateStoreAndSettingsUseCase,
                feedbackManager = container.feedbackManager
            )
            settingsVm.onAllowNegativeStockChange(true)
            settingsVm.onAllowCashierViewCostChange(true)
            assertFalse(settingsVm.uiState.value.allowNegativeStock)
            assertFalse(settingsVm.uiState.value.allowCashierViewCost)
        } finally {
            db.close()
        }
    }

    @Test
    fun fullV3BackupAndStagedAtomicRestore_succeedsOnLiveDbWithMovements_andPreservesAll17TablesAndTriggers() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "smart_grocery_phase71c_backup_${System.currentTimeMillis()}.db"
        context.deleteDatabase(dbName)
        val initialDb = createDiskV3Database(context, dbName)
        val container = AppContainer(
            context = context,
            databaseOverride = initialDb,
            databaseReopenFactory = { ctx, name -> createDiskV3Database(ctx, name) }
        )

        try {
            // 1. تعبئة كافة الجداول الـ 17 ببيانات حقيقية مترابطة
            val (storeId, owner) = setupDefaultStore(
                container = container,
                currency = Currency.YER_NEW,
                secondaryCurrencies = setOf(Currency.SAR),
                exchangeRateInputs = mapOf(Currency.SAR to "430.00")
            )
            val store0 = container.storeRepository.getActiveStore()!!

            // تحديث سعر صرف SAR لإنشاء سجل تاريخي مغلق + سجل نشط
            assertTrue(
                container.updateStoreAndSettingsUseCase(
                    existingStore = store0,
                    actor = owner,
                    request = UpdateStoreAndSettingsRequest(
                        storeName = store0.name,
                        commercialRegistration = store0.commercialRegistration,
                        taxNumber = store0.taxNumber,
                        phone = store0.phone,
                        address = store0.address,
                        currency = Currency.YER_NEW,
                        enabledSecondaryCurrencies = setOf(Currency.SAR),
                        exchangeRateInputs = mapOf(Currency.SAR to "440.00"),
                        exchangeRateNotes = "تحديث قبل أول حركة",
                        openingCapitalInput = "500000.00",
                        defaultTaxRateInput = "0.00",
                        themeMode = AppThemeMode.DARK,
                        receiptFooterNote = "أهلاً بكم",
                        lowStockAlertThreshold = 8,
                        requirePinOnUserSwitch = true,
                        backupReminderDays = 5
                    )
                ) is AppResult.Success
            )

            // إضافة مستخدمين آخرين + لقطة احتياطية سابقة في backup_records
            createUserWithRole(container, storeId, owner, "mgr_bk", "مدير النسخ", UserRole.MANAGER, "2020")
            createUserWithRole(container, storeId, owner, "cash_bk", "كاشير النسخ", UserRole.CASHIER, "3030")
            assertTrue(container.backupRestoreUseCase.createLocalSnapshot(storeId, owner) is AppResult.Success)

            // مستودع افتراضي + مستودع ثانٍ + تصنيف أب وابن + وحدة مخصصة
            val mainWh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val branchWh = (container.inventoryRepository.createWarehouse(owner, storeId, "BR1", "مستودع الفرع") as AppResult.Success).data
            val parentCat = (container.inventoryRepository.createCategory(owner, storeId, "مواد غذائية") as AppResult.Success).data
            val childCat = (container.inventoryRepository.createCategory(owner, storeId, "ألبان وأجبان", parentCategoryId = parentCat.categoryId) as AppResult.Success).data
            val customUnit = (container.inventoryRepository.createUnit(owner, storeId, "JAR", "عبوة", false) as AppResult.Success).data
            val units = container.inventoryRepository.getUnits(storeId)
            val pcs = units.first { it.code == "PCS" }
            val ctn = units.first { it.code == "CTN" }

            // أصناف (عادي مع تحويل وباركود + صنف بصلاحية + صنف مؤرشف)
            val prod1 = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(
                    storeId = storeId,
                    categoryId = parentCat.categoryId,
                    sku = "SKU-BK-1",
                    name = "ماء معدني",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("150.00"),
                    additionalConversions = listOf(AdditionalUnitConversionInput(ctn.unitId, BigDecimal("24"), BigDecimal("3400.00"), isDefaultPurchaseUnit = true)),
                    barcodes = listOf(BarcodeInput(pcs.unitId, "6290001112223", isPrimary = true))
                )
            ) as AppResult.Success).data

            val prodExp = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(
                    storeId = storeId,
                    categoryId = childCat.categoryId,
                    sku = "SKU-BK-EXP",
                    name = "زبادي طازج",
                    baseUnitId = customUnit.unitId,
                    defaultSalePrice = BigDecimal("400.00"),
                    trackExpiry = true,
                    barcodes = listOf(BarcodeInput(customUnit.unitId, "6290001119991", isPrimary = true))
                )
            ) as AppResult.Success).data

            val prodArchived = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(storeId, categoryId = parentCat.categoryId, sku = "SKU-BK-ARC", name = "صنف مؤرشف", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("100.00"))
            ) as AppResult.Success).data
            assertTrue(container.inventoryRepository.archiveProduct(owner, storeId, prodArchived.productId) is AppResult.Success)

            // ترحيل حركات مخزون (شراء بـ SAR + بيع + توريد دفعة صلاحية)
            assertTrue(
                container.inventoryRepository.postStockMovement(
                    owner,
                    PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = mainWh.warehouseId,
                        movementType = StockMovementType.PURCHASE_IN,
                        referenceType = "PO",
                        referenceId = "PO-BK-1",
                        idempotencyKey = "IDEM-BK-1",
                        sourceCurrency = Currency.SAR,
                        lines = listOf(StockMovementLineInput(prod1.productId, ctn.unitId, BigDecimal("2"), BigDecimal("6.00")))
                    )
                ) is AppResult.Success
            ) // 48 حبة، التكلفة 12 * 440 = 5280.00، WAC = 110.000000

            assertTrue(
                container.inventoryRepository.postStockMovement(
                    owner,
                    PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = mainWh.warehouseId,
                        movementType = StockMovementType.SALE_OUT,
                        referenceType = "INV",
                        referenceId = "INV-BK-1",
                        idempotencyKey = "IDEM-BK-2",
                        lines = listOf(StockMovementLineInput(prod1.productId, pcs.unitId, BigDecimal("8")))
                    )
                ) is AppResult.Success
            ) // المتبقي 40 حبة، القيمة 4400.00، WAC = 110.000000، ledger_seq = 2

            assertTrue(
                container.inventoryRepository.postStockMovement(
                    owner,
                    PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = branchWh.warehouseId,
                        movementType = StockMovementType.PURCHASE_IN,
                        referenceType = "PO",
                        referenceId = "PO-BK-EXP",
                        idempotencyKey = "IDEM-BK-3",
                        lines = listOf(
                            StockMovementLineInput(
                                productId = prodExp.productId,
                                inputUnitId = customUnit.unitId,
                                inputQty = BigDecimal("12"),
                                inputUnitCostInSourceCurrency = BigDecimal("250.00"),
                                batchNumber = "LOT-BK-01",
                                expiryDateEpochDay = 21000L
                            )
                        )
                    )
                ) is AppResult.Success
            )

            // 2. تصدير نسخة احتياطية كاملة V3 (جميع الجداول الـ 17)
            val exportRes = container.backupRestoreUseCase.prepareExportPayload(storeId, owner)
            assertTrue("Backup export failed: $exportRes", exportRes is AppResult.Success)
            val backupPayload = (exportRes as AppResult.Success).data
            val rootJson = JSONObject(backupPayload.jsonContent)
            assertEquals(3, rootJson.getInt("schemaVersion"))
            val dataObj = JSONObject(rootJson.getString("dataPayload"))
            val expectedKeys = listOf(
                "store", "storeCurrencies", "exchangeRates", "settings", "users", "auditLogs", "backupRecords",
                "warehouses", "productCategories", "unitsOfMeasure", "products", "productUnitConversions",
                "productBarcodes", "stockBalances", "stockMovements", "stockMovementLines", "productBatches"
            )
            for (k in expectedKeys) {
                assertTrue("Backup JSON missing table key: $k", dataObj.has(k))
            }

            // 3. ترحيل حركة مخزون إضافية في القاعدة الحية بعد أخذ النسخة (القاعدة الحية تحتوي الآن على حركات غير قابلة للحذف!)
            assertTrue(
                container.inventoryRepository.postStockMovement(
                    owner,
                    PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = mainWh.warehouseId,
                        movementType = StockMovementType.SALE_OUT,
                        referenceType = "INV",
                        referenceId = "INV-EXTRA-AFTER-BACKUP",
                        idempotencyKey = "IDEM-EXTRA-AFTER-BACKUP",
                        lines = listOf(StockMovementLineInput(prod1.productId, pcs.unitId, BigDecimal("15")))
                    )
                ) is AppResult.Success
            )
            val balBeforeRestore = (container.inventoryRepository.getStockBalance(owner, storeId, mainWh.warehouseId, prod1.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("25.0000"), balBeforeRestore.qtyOnHand)
            assertEquals(3L, balBeforeRestore.lastLedgerSeq)

            // 4. اختبار رفض نسخة تالفة / متلاعب بها (تلاعب بالـ SHA-256 + تلاعب برصيد WAC) دون المساس بالقاعدة الحية
            val tamperedShaJson = backupPayload.jsonContent.replace("ماء معدني", "ماء مزور")
            val badShaRestore = container.backupRestoreUseCase.restoreFromJson(storeId, tamperedShaJson, "tampered.json", owner)
            assertTrue(badShaRestore is AppResult.Error)
            assertEquals(AppErrorCode.BACKUP_INTEGRITY_ERROR, (badShaRestore as AppResult.Error).code)

            // التأكد من بقاء القاعدة الحية سليمة 100% بعد فشل الاستعادة
            val balAfterFailedRestore = (container.inventoryRepository.getStockBalance(owner, storeId, mainWh.warehouseId, prod1.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("25.0000"), balAfterFailedRestore.qtyOnHand)
            assertEquals(3L, balAfterFailedRestore.lastLedgerSeq)

            // 5. استعادة النسخة السليمة V3 على قاعدة حية تحتوي بالفعل على حركات مخزون (Staged Atomic Swap بدون تعطيل أي Trigger!)
            val restoreRes = container.backupRestoreUseCase.restoreFromJson(
                storeId = storeId,
                jsonContent = backupPayload.jsonContent,
                sourceFileName = backupPayload.suggestedFileName,
                actor = owner
            )
            assertTrue("Staged atomic restore failed: $restoreRes", restoreRes is AppResult.Success)

            // 6. التحقق الشامل من استرجاع كافة الجداول الـ 17 والأرصدة والدفتر والدفعات والتوافق المحاسبي
            val restoredBal1 = (container.inventoryRepository.getStockBalance(owner, storeId, mainWh.warehouseId, prod1.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("40.0000"), restoredBal1.qtyOnHand)
            assertEquals(BigDecimal("4400.00"), restoredBal1.totalCostValue)
            assertEquals(BigDecimal("110.000000"), restoredBal1.avgUnitCost)
            assertEquals(2L, restoredBal1.lastLedgerSeq)

            val restoredBalExp = (container.inventoryRepository.getStockBalance(owner, storeId, branchWh.warehouseId, prodExp.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("12.0000"), restoredBalExp.qtyOnHand)
            assertEquals(BigDecimal("3000.00"), restoredBalExp.totalCostValue)
            assertEquals(1L, restoredBalExp.lastLedgerSeq)

            assertEquals(2, container.inventoryRepository.getWarehouses(storeId).size)
            assertEquals(2, container.inventoryRepository.observeCategories(storeId).first().size)
            assertTrue(container.inventoryRepository.getUnits(storeId).any { it.code == "JAR" })
            assertEquals(3, container.inventoryRepository.observeProducts(storeId, includeArchived = true).first().size)
            assertEquals(2, container.inventoryRepository.getUnitConversions(storeId, prod1.productId).size)
            assertNotNull(container.inventoryRepository.findProductByBarcode(storeId, "6290001112223"))
            assertEquals(1, container.inventoryRepository.observeBatchesForProduct(storeId, branchWh.warehouseId, prodExp.productId).first().size)
            assertEquals(3, container.userRepository.observeUsersByStore(storeId).first().size)
            assertEquals(2, container.currencyRepository.observeExchangeRateHistory(storeId, 20).first().size)

            // التحقق من إعادة البناء الحتمي للدفتر بعد الاستعادة
            val reconAfterRestore = (container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, mainWh.warehouseId, prod1.productId) as AppResult.Success).data
            assertTrue("Reconciliation after restore failed: ${reconAfterRestore.discrepancyNotes}", reconAfterRestore.isConsistent)

            // 7. التحقق من PRAGMA integrity_check و foreign_key_check ووجود جميع الـ 16 Triggers على ملف القاعدة الفعلي
            val rawCheckDb = SQLiteDatabase.openDatabase(
                context.getDatabasePath(dbName).absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY
            )
            try {
                rawCheckDb.rawQuery("PRAGMA integrity_check", null).use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals("ok", c.getString(0).lowercase())
                }
                rawCheckDb.rawQuery("PRAGMA foreign_key_check", null).use { c ->
                    assertFalse("Foreign key violations after restore", c.moveToFirst())
                }
                val triggers = mutableSetOf<String>()
                rawCheckDb.rawQuery("SELECT name FROM sqlite_master WHERE type = 'trigger'", null).use { c ->
                    while (c.moveToNext()) triggers.add(c.getString(0))
                }
                for (expectedTrigger in InventorySchemaTriggers.ALL_TRIGGER_NAMES) {
                    assertTrue("Missing trigger after restore: $expectedTrigger", expectedTrigger in triggers)
                }
            } finally {
                rawCheckDb.close()
            }

            // 8. التحقق من عدم بقاء أي ملفات staging أو rollback مؤقتة
            val dbDir = context.getDatabasePath(dbName).parentFile!!
            val leakedTempFiles = dbDir.listFiles()?.filter {
                it.name.startsWith("smart_grocery_stage_") ||
                    it.name.startsWith("smart_grocery_restore_stage_") ||
                    it.name.contains(".rollback_")
            }.orEmpty()
            assertTrue("Leaked temp restore files: $leakedTempFiles", leakedTempFiles.isEmpty())

            // 9. إثبات إمكانية ترحيل حركة جديدة بعد الاستعادة بتسلسل سليم (ledger_seq = 3)
            val postAfterRestore = container.inventoryRepository.postStockMovement(
                owner,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = mainWh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-POST-RESTORE",
                    idempotencyKey = "IDEM-POST-RESTORE",
                    lines = listOf(StockMovementLineInput(prod1.productId, pcs.unitId, BigDecimal("5")))
                )
            )
            assertTrue("Posting after restore failed: $postAfterRestore", postAfterRestore is AppResult.Success)
            val finalBal = (container.inventoryRepository.getStockBalance(owner, storeId, mainWh.warehouseId, prod1.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("35.0000"), finalBal.qtyOnHand)
            assertEquals(3L, finalBal.lastLedgerSeq)
        } finally {
            container.closeDatabase()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun baseCurrencyLock_enforcedAcrossAllFourCodeAndDatabasePaths() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupDefaultStore(container, currency = Currency.YER_NEW)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val pcs = container.inventoryRepository.getUnits(storeId).first { it.code == "PCS" }
            val prod = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(storeId, sku = "SKU-CURR-LOCK", name = "زيت", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("1000.00"))
            ) as AppResult.Success).data

            // ترحيل أول حركة مخزون لتفعيل القفل الدائم للعملة الأساسية
            assertTrue(
                container.inventoryRepository.postStockMovement(
                    owner,
                    PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.OPENING_BALANCE,
                        referenceType = "OPN",
                        referenceId = "OPN-CURR",
                        idempotencyKey = "IDEM-CURR-1",
                        lines = listOf(StockMovementLineInput(prod.productId, pcs.unitId, BigDecimal("5"), BigDecimal("800.00")))
                    )
                ) is AppResult.Success
            )

            val storeNow = container.storeRepository.getActiveStore()!!

            // المسار 1: StoreRepository.updateStore
            val path1 = container.storeRepository.updateStore(storeNow.copy(currency = Currency.SAR))
            assertTrue(path1 is AppResult.Error)
            assertEquals(AppErrorCode.CURRENCY_LOCKED, (path1 as AppResult.Error).code)

            // المسار 2: CurrencyRepository.saveCurrenciesAndAppendRates
            val now = System.currentTimeMillis()
            val path2 = container.currencyRepository.saveCurrenciesAndAppendRates(
                storeId = storeId,
                baseCurrency = Currency.SAR,
                enabledSecondaryCurrencies = setOf(Currency.YER_NEW),
                ratesToBase = emptyMap(),
                actor = owner,
                notes = "محاولة تجاوز",
                effectiveTimestamp = now
            )
            assertTrue(path2 is AppResult.Error)
            assertEquals(AppErrorCode.CURRENCY_LOCKED, (path2 as AppResult.Error).code)

            // المسار 3: StoreRepository.updateStoreCurrenciesAndSettingsAtomically (حتى بتمرير existingStore مزور!)
            val path3 = container.storeRepository.updateStoreCurrenciesAndSettingsAtomically(
                existingStore = storeNow.copy(currency = Currency.SAR),
                updatedStore = storeNow.copy(currency = Currency.SAR),
                updatedSettings = container.settingsRepository.getSettings(storeId)!!,
                enabledSecondaryCurrencies = emptySet(),
                ratesToBase = emptyMap(),
                actor = owner,
                exchangeRateNotes = "",
                effectiveTimestamp = now,
                settingsAuditLog = container.auditLogRepository.observeRecentLogs(owner, storeId, 1).first().first().copy(logId = "AUD-FAKE-CURR")
            )
            assertTrue(path3 is AppResult.Error)
            assertEquals(AppErrorCode.CURRENCY_LOCKED, (path3 as AppResult.Error).code)

            // المسار 4: SQLite Triggers مباشرة على stores و store_currencies
            val sqlDb = db.openHelper.writableDatabase
            fun assertTriggerFails(sql: String, token: String) {
                try {
                    sqlDb.execSQL(sql)
                    fail("Expected trigger abort containing $token")
                } catch (e: SQLiteException) {
                    assertTrue("Expected $token in ${e.message}", e.message.orEmpty().contains(token))
                }
            }
            assertTriggerFails(
                "UPDATE stores SET currency_code = 'USD' WHERE store_id = '$storeId'",
                "STORE_ERR_BASE_CURRENCY_LOCKED"
            )
            assertTriggerFails(
                "UPDATE store_currencies SET is_base_currency = 0 WHERE store_id = '$storeId' AND currency_code = 'YER_NEW'",
                "CURRENCY_ERR_BASE_CURRENCY_LOCKED"
            )
            assertTriggerFails(
                "UPDATE store_currencies SET is_base_currency = 1 WHERE store_id = '$storeId' AND currency_code = 'SAR'",
                "CURRENCY_ERR_BASE_CURRENCY_LOCKED"
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun all16SqliteTriggers_andOptimisticConcurrencyCheck_enforcedDirectlyAtDatabaseLayer() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupDefaultStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val wh2 = (container.inventoryRepository.createWarehouse(owner, storeId, "W2", "مستودع ثانٍ") as AppResult.Success).data
            val pcs = container.inventoryRepository.getUnits(storeId).first { it.code == "PCS" }
            val prod = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(storeId, sku = "SKU-ALLTRG", name = "مكرونة", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("500.00"), trackExpiry = true)
            ) as AppResult.Success).data

            val posted = (container.inventoryRepository.postStockMovement(
                owner,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-T1",
                    idempotencyKey = "IDEM-ALLTRG-1",
                    lines = listOf(
                        StockMovementLineInput(prod.productId, pcs.unitId, BigDecimal("5"), BigDecimal("300.00"), batchNumber = "B1", expiryDateEpochDay = 21000L)
                    )
                )
            ) as AppResult.Success).data

            val sqlDb = db.openHelper.writableDatabase
            // 1. وجود جميع الـ 16 Trigger في sqlite_master
            val actualTriggers = mutableSetOf<String>()
            sqlDb.query("SELECT name FROM sqlite_master WHERE type = 'trigger'").use { c ->
                while (c.moveToNext()) actualTriggers.add(c.getString(0))
            }
            assertEquals(16, InventorySchemaTriggers.ALL_TRIGGER_NAMES.size)
            for (trg in InventorySchemaTriggers.ALL_TRIGGER_NAMES) {
                assertTrue("Trigger missing: $trg", trg in actualTriggers)
            }

            fun assertTriggerAborts(sql: String, token: String) {
                try {
                    sqlDb.execSQL(sql)
                    fail("Expected trigger $token for $sql")
                } catch (e: SQLiteException) {
                    assertTrue("Expected '$token' in '${e.message}'", e.message.orEmpty().contains(token))
                }
            }

            // 2. trg_warehouses_single_default_update
            assertTriggerAborts(
                "UPDATE warehouses SET is_default = 1 WHERE warehouse_id = '${wh2.warehouseId}'",
                "WH_ERR_MULTIPLE_DEFAULT_WAREHOUSE"
            )

            // 3. trg_sb_no_delete_with_history
            assertTriggerAborts(
                "DELETE FROM stock_balances WHERE store_id = '$storeId' AND warehouse_id = '${wh.warehouseId}' AND product_id = '${prod.productId}'",
                "SB_ERR_DELETE_WITH_LEDGER_HISTORY_FORBIDDEN"
            )

            // 4. trg_batches_no_negative_insert & update
            assertTriggerAborts(
                "INSERT INTO product_batches VALUES ('BCH-NEG', '$storeId', '${wh.warehouseId}', '${prod.productId}', 'NEG1', 21000, '-1.0000', 1710000000000, 1710000000000)",
                "BATCH_ERR_NEGATIVE_QTY_FORBIDDEN"
            )
            assertTriggerAborts(
                "UPDATE product_batches SET qty_remaining = '-0.5000' WHERE store_id = '$storeId' AND product_id = '${prod.productId}'",
                "BATCH_ERR_NEGATIVE_QTY_FORBIDDEN"
            )

            // 5. trg_sml_validate_insert: zero qty with non-zero value
            assertTriggerAborts(
                """
                INSERT INTO stock_movement_lines VALUES (
                    'SML-ZERO-NONVAL', '${posted.movement.movementId}', '$storeId', '${wh.warehouseId}', '${prod.productId}', 2,
                    'OUT', '${pcs.unitId}', '5.0000', '1.0000', '-5.0000', '300.000000', '1499.00',
                    '5.0000', '0.0000', '1500.00', '1.00', '300.000000', '0.000000',
                    NULL, NULL, 1710000000000
                )
                """.trimIndent(),
                "SML_ERR_ZERO_QTY_NONZERO_VALUE_FORBIDDEN"
            )

            // 6. trg_sml_validate_insert: movement header scope mismatch (warehouse mismatch)
            assertTriggerAborts(
                """
                INSERT INTO stock_movement_lines VALUES (
                    'SML-BAD-SCOPE', '${posted.movement.movementId}', '$storeId', '${wh2.warehouseId}', '${prod.productId}', 1,
                    'IN', '${pcs.unitId}', '1.0000', '1.0000', '1.0000', '300.000000', '300.00',
                    '0.0000', '1.0000', '0.00', '300.00', '0.000000', '300.000000',
                    NULL, NULL, 1710000000000
                )
                """.trimIndent(),
                "SML_ERR_MOVEMENT_SCOPE_MISMATCH"
            )

            // 7. التحقق من Optimistic Concurrency Check في updateBalanceChecked مع expectedOldSeq قديم/خاطئ
            val nowTs = System.currentTimeMillis()
            val staleUpdatedRows = db.stockLedgerDao().updateBalanceChecked(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = prod.productId,
                expectedOldSeq = 99L, // تسلسل خاطئ يحاكي تزامن متضارب
                newLedgerSeq = 2L,
                qtyAfter = BigDecimal("6.0000"),
                valueAfter = BigDecimal("1800.00"),
                wacAfter = BigDecimal("300.000000"),
                movementTimestamp = nowTs,
                updatedAt = nowTs
            )
            assertEquals("Stale optimistic update must update 0 rows", 0, staleUpdatedRows)
            val intactBal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, prod.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("5.0000"), intactBal.qtyOnHand)
            assertEquals(1L, intactBal.lastLedgerSeq)
        } finally {
            db.close()
        }
    }

    @Test
    fun outboundBatchDeduction_expiryValidation_andClosedHistoricalExchangeRateLookup() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupDefaultStore(
                container = container,
                currency = Currency.YER_NEW,
                secondaryCurrencies = setOf(Currency.SAR),
                exchangeRateInputs = mapOf(Currency.SAR to "400.00")
            )
            val store0 = container.storeRepository.getActiveStore()!!
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val pcs = container.inventoryRepository.getUnits(storeId).first { it.code == "PCS" }

            // تسجيل أول سعر صرف مغلق عبر تحديث السعر لاحقاً بعد لحظة زمنية واضحة
            val initialRate = db.currencyDao().getAllExchangeRateHistoryForStore(storeId).single()
            val tClose = initialRate.effectiveFrom + 10_000L
            val rateUpdateRes = container.currencyRepository.saveCurrenciesAndAppendRates(
                storeId = storeId,
                baseCurrency = store0.currency,
                enabledSecondaryCurrencies = setOf(Currency.SAR),
                ratesToBase = mapOf(Currency.SAR to BigDecimal("450.000000")),
                actor = owner,
                notes = "سعر جديد بعد إغلاق السعر القديم",
                effectiveTimestamp = tClose
            )
            assertTrue(rateUpdateRes is AppResult.Success)

            val expProd = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(storeId, sku = "SKU-EXP-FX", name = "جبن معلب", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("2000.00"), trackExpiry = true)
            ) as AppResult.Success).data

            // 1. رفض توريد صنف trackExpiry=true بدون batchNumber أو expiryDate
            val missingBatch = container.inventoryRepository.postStockMovement(
                owner,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-NO-BATCH",
                    idempotencyKey = "IDEM-NO-BATCH",
                    lines = listOf(StockMovementLineInput(expProd.productId, pcs.unitId, BigDecimal("5"), BigDecimal("1000.00")))
                )
            )
            assertTrue(missingBatch is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (missingBatch as AppResult.Error).code)

            // 2. رفض حركة بتاريخ أقدم من أول سعر صرف مسجل
            val tooOldFx = container.inventoryRepository.postStockMovement(
                owner,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-OLD-FX",
                    idempotencyKey = "IDEM-OLD-FX",
                    sourceCurrency = Currency.SAR,
                    movementTimestamp = initialRate.effectiveFrom - 5_000L,
                    lines = listOf(
                        StockMovementLineInput(expProd.productId, pcs.unitId, BigDecimal("2"), BigDecimal("3.00"), batchNumber = "B-OLD", expiryDateEpochDay = 21000L)
                    )
                )
            )
            assertTrue(tooOldFx is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (tooOldFx as AppResult.Error).code)

            // 3. حركة بتاريخ يقع داخل فترة السعر المغلق (400.00) تستخدم السعر التاريخي المغلق وليس السعر النشط (450.00)
            val backdatedTime = initialRate.effectiveFrom + 5_000L
            val histPurchase = (container.inventoryRepository.postStockMovement(
                owner,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-HIST-400",
                    idempotencyKey = "IDEM-HIST-400",
                    sourceCurrency = Currency.SAR,
                    movementTimestamp = backdatedTime,
                    lines = listOf(
                        StockMovementLineInput(expProd.productId, pcs.unitId, BigDecimal("10"), BigDecimal("2.00"), batchNumber = "LOT-1", expiryDateEpochDay = 21000L)
                    )
                )
            ) as AppResult.Success).data
            assertEquals(BigDecimal("400.000000"), histPurchase.movement.exchangeRateToBase)
            assertEquals(BigDecimal("8000.00"), histPurchase.movement.totalCostValue) // 10 * 2 SAR * 400

            // 4. حركة بتاريخ حديث تستخدم السعر النشط (450.00)
            val currentPurchase = (container.inventoryRepository.postStockMovement(
                owner,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-CURR-450",
                    idempotencyKey = "IDEM-CURR-450",
                    sourceCurrency = Currency.SAR,
                    movementTimestamp = tClose + 5_000L,
                    lines = listOf(
                        StockMovementLineInput(expProd.productId, pcs.unitId, BigDecimal("10"), BigDecimal("2.00"), batchNumber = "LOT-2", expiryDateEpochDay = 21100L)
                    )
                )
            ) as AppResult.Success).data
            assertEquals(BigDecimal("450.000000"), currentPurchase.movement.exchangeRateToBase)
            assertEquals(BigDecimal("9000.00"), currentPurchase.movement.totalCostValue) // 10 * 2 SAR * 450

            // 5. خصم دفعة عند الصرف SALE_OUT يقلل qtyRemaining بدقة
            val saleBatch = container.inventoryRepository.postStockMovement(
                owner,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-BATCH-1",
                    idempotencyKey = "IDEM-BATCH-OUT-1",
                    lines = listOf(
                        StockMovementLineInput(expProd.productId, pcs.unitId, BigDecimal("4"), batchNumber = "LOT-1", expiryDateEpochDay = 21000L)
                    )
                )
            )
            assertTrue(saleBatch is AppResult.Success)
            val lot1After = container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, expProd.productId).first()
                .first { it.batchNumber == "LOT-1" }
            assertEquals(BigDecimal("6.0000"), lot1After.qtyRemaining)

            // 6. محاولة سحب كمية أكبر من رصيد الدفعة المحددة (LOT-1 بها 6 فقط) تُرفض مع Rollback كامل
            val overBatch = container.inventoryRepository.postStockMovement(
                owner,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-BATCH-OVER",
                    idempotencyKey = "IDEM-BATCH-OVER",
                    lines = listOf(
                        StockMovementLineInput(expProd.productId, pcs.unitId, BigDecimal("8"), batchNumber = "LOT-1", expiryDateEpochDay = 21000L)
                    )
                )
            )
            assertTrue(overBatch is AppResult.Error)
            assertEquals(AppErrorCode.INSUFFICIENT_STOCK, (overBatch as AppResult.Error).code)
            val lot1Still = container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, expProd.productId).first()
                .first { it.batchNumber == "LOT-1" }
            assertEquals(BigDecimal("6.0000"), lot1Still.qtyRemaining)
        } finally {
            db.close()
        }
    }

    @Test
    fun duplicateProductInSingleMovement_fractionalUnitRules_allRemainingMovementTypes_andCanonicalIdempotencyHash() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupDefaultStore(container)
            val wh1 = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val wh2 = (container.inventoryRepository.createWarehouse(owner, storeId, "W2", "فرع 2") as AppResult.Success).data
            val units = container.inventoryRepository.getUnits(storeId)
            val pcs = units.first { it.code == "PCS" }
            val kg = units.first { it.code == "KG" }

            val intProd = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(storeId, sku = "SKU-INT", name = "بسكويت", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("200.00"), allowFractionalQty = false)
            ) as AppResult.Success).data
            val fracProd = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(storeId, sku = "SKU-KG", name = "بن يمني", baseUnitId = kg.unitId, defaultSalePrice = BigDecimal("8000.00"), allowFractionalQty = true)
            ) as AppResult.Success).data

            // 1. رفض الكسور على صنف PCS وقبولها على صنف KG
            val badFrac = container.inventoryRepository.postStockMovement(
                owner,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh1.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-FRAC-BAD",
                    idempotencyKey = "IDEM-FRAC-BAD",
                    lines = listOf(StockMovementLineInput(intProd.productId, pcs.unitId, BigDecimal("1.5"), BigDecimal("100.00")))
                )
            )
            assertEquals(AppErrorCode.VALIDATION_ERROR, (badFrac as AppResult.Error).code)

            val okFrac = container.inventoryRepository.postStockMovement(
                owner,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh1.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-FRAC-OK",
                    idempotencyKey = "IDEM-FRAC-OK",
                    lines = listOf(StockMovementLineInput(fracProd.productId, kg.unitId, BigDecimal("2.5"), BigDecimal("6000.00")))
                )
            )
            assertTrue(okFrac is AppResult.Success)
            assertEquals(BigDecimal("2.5000"), (container.inventoryRepository.getStockBalance(owner, storeId, wh1.warehouseId, fracProd.productId) as AppResult.Success).data!!.qtyOnHand)

            // 2. تكرار نفس الصنف في سطرين داخل نفس الحركة (ledger_seq = 1 ثم 2 وتراكم WAC ذرياً)
            val dupLinesRes = (container.inventoryRepository.postStockMovement(
                owner,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh1.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-DUP-LINE",
                    idempotencyKey = "IDEM-DUP-LINE",
                    lines = listOf(
                        StockMovementLineInput(intProd.productId, pcs.unitId, BigDecimal("10"), BigDecimal("100.00")),
                        StockMovementLineInput(intProd.productId, pcs.unitId, BigDecimal("10"), BigDecimal("140.00"))
                    )
                )
            ) as AppResult.Success).data
            assertEquals(2, dupLinesRes.lines.size)
            assertEquals(1L, dupLinesRes.lines[0].ledgerSeq)
            assertEquals(2L, dupLinesRes.lines[1].ledgerSeq)
            val balDup = (container.inventoryRepository.getStockBalance(owner, storeId, wh1.warehouseId, intProd.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("20.0000"), balDup.qtyOnHand)
            assertEquals(BigDecimal("2400.00"), balDup.totalCostValue)
            assertEquals(BigDecimal("120.000000"), balDup.avgUnitCost)

            // 3. تغطية كافة أنواع الحركات المتبقية: RETURN_IN, RETURN_OUT, ADJUSTMENT_IN, ADJUSTMENT_OUT, DAMAGE_OUT, EXPIRY_OUT, TRANSFER_OUT, TRANSFER_IN
            val movementSteps = listOf(
                Triple(StockMovementType.RETURN_IN, wh1.warehouseId, StockMovementLineInput(intProd.productId, pcs.unitId, BigDecimal("2"), BigDecimal("120.00"))),
                Triple(StockMovementType.RETURN_OUT, wh1.warehouseId, StockMovementLineInput(intProd.productId, pcs.unitId, BigDecimal("1"))),
                Triple(StockMovementType.ADJUSTMENT_IN, wh1.warehouseId, StockMovementLineInput(intProd.productId, pcs.unitId, BigDecimal("3"), BigDecimal("120.00"))),
                Triple(StockMovementType.ADJUSTMENT_OUT, wh1.warehouseId, StockMovementLineInput(intProd.productId, pcs.unitId, BigDecimal("2"))),
                Triple(StockMovementType.DAMAGE_OUT, wh1.warehouseId, StockMovementLineInput(intProd.productId, pcs.unitId, BigDecimal("1"))),
                Triple(StockMovementType.EXPIRY_OUT, wh1.warehouseId, StockMovementLineInput(intProd.productId, pcs.unitId, BigDecimal("1"))),
                Triple(StockMovementType.TRANSFER_OUT, wh1.warehouseId, StockMovementLineInput(intProd.productId, pcs.unitId, BigDecimal("5"))),
                Triple(StockMovementType.TRANSFER_IN, wh2.warehouseId, StockMovementLineInput(intProd.productId, pcs.unitId, BigDecimal("5"), BigDecimal("120.00")))
            )
            movementSteps.forEachIndexed { idx, (type, warehouseId, line) ->
                val res = container.inventoryRepository.postStockMovement(
                    owner,
                    PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = warehouseId,
                        movementType = type,
                        referenceType = type.name,
                        referenceId = "REF-$idx",
                        idempotencyKey = "IDEM-TYPE-$idx",
                        lines = listOf(line)
                    )
                )
                assertTrue("Movement $type failed: $res", res is AppResult.Success)
            }

            // الكمية النهائية في wh1: 20 + 2 - 1 + 3 - 2 - 1 - 1 - 5 = 15
            val balWh1 = (container.inventoryRepository.getStockBalance(owner, storeId, wh1.warehouseId, intProd.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("15.0000"), balWh1.qtyOnHand)
            assertEquals(9L, balWh1.lastLedgerSeq)
            assertTrue((container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh1.warehouseId, intProd.productId) as AppResult.Success).data.isConsistent)

            val balWh2 = (container.inventoryRepository.getStockBalance(owner, storeId, wh2.warehouseId, intProd.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("5.0000"), balWh2.qtyOnHand)
            assertEquals(1L, balWh2.lastLedgerSeq)
            assertTrue((container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh2.warehouseId, intProd.productId) as AppResult.Success).data.isConsistent)

            // 4. التحقق من تضمين movementTimestamp و notes.trim() داخل computeCanonicalRequestHash
            val fixedTs = 1720000000000L
            val baseIdemReq = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = wh1.warehouseId,
                movementType = StockMovementType.SALE_OUT,
                referenceType = "INV",
                referenceId = "INV-HASH-1",
                idempotencyKey = "IDEM-HASH-META",
                movementTimestamp = fixedTs,
                notes = "ملاحظة أصلية",
                lines = listOf(StockMovementLineInput(intProd.productId, pcs.unitId, BigDecimal("1")))
            )
            assertTrue(container.inventoryRepository.postStockMovement(owner, baseIdemReq) is AppResult.Success)

            // نفس الطلب مع مسافات إضافية فقط حول notes -> يُعامل كإعادة إرسال مطابقة
            val trimmedReplay = container.inventoryRepository.postStockMovement(owner, baseIdemReq.copy(notes = "  ملاحظة أصلية  "))
            assertTrue(trimmedReplay is AppResult.Success)
            assertTrue((trimmedReplay as AppResult.Success).data.wasIdempotentReplay)

            // نفس المفتاح مع movementTimestamp مختلف -> يُرفض بـ DUPLICATE_RECORD
            val diffTs = container.inventoryRepository.postStockMovement(owner, baseIdemReq.copy(movementTimestamp = fixedTs + 1000L))
            assertEquals(AppErrorCode.DUPLICATE_RECORD, (diffTs as AppResult.Error).code)

            // نفس المفتاح مع notes مختلفة -> يُرفض بـ DUPLICATE_RECORD
            val diffNotes = container.inventoryRepository.postStockMovement(owner, baseIdemReq.copy(notes = "ملاحظة معدّلة"))
            assertEquals(AppErrorCode.DUPLICATE_RECORD, (diffNotes as AppResult.Error).code)
        } finally {
            db.close()
        }
    }

    @Test
    fun realDiskMigrationV1ToV2ToV3_supportsFullV3OperationsAndStagedBackupRestore() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "smart_grocery_v1_to_v3_real_${System.currentTimeMillis()}.db"
        context.deleteDatabase(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // 1. إنشاء قاعدة بيانات V1 حقيقية على القرص (6 جداول فقط بدون أعمدة V2 وبدون جداول V3)
        val rawV1 = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawV1.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `stores` (
                    `store_id` TEXT NOT NULL, `name` TEXT NOT NULL, `commercial_registration` TEXT NOT NULL,
                    `tax_number` TEXT NOT NULL, `phone` TEXT NOT NULL, `address` TEXT NOT NULL,
                    `currency_code` TEXT NOT NULL, `opening_capital` TEXT NOT NULL, `default_tax_rate_percent` TEXT NOT NULL,
                    `fiscal_year_start_month` INTEGER NOT NULL, `is_active` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`store_id`)
                )
                """.trimIndent()
            )
            rawV1.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `user_accounts` (
                    `user_id` TEXT NOT NULL, `store_id` TEXT NOT NULL, `full_name` TEXT NOT NULL,
                    `username` TEXT NOT NULL, `role` TEXT NOT NULL, `pin_hash` TEXT NOT NULL, `pin_salt` TEXT NOT NULL,
                    `is_active` INTEGER NOT NULL, `is_current_session` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL, `last_login_at` INTEGER, PRIMARY KEY(`user_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV1.execSQL("CREATE INDEX IF NOT EXISTS `index_user_accounts_store_id` ON `user_accounts` (`store_id`)")
            rawV1.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_user_accounts_store_id_username` ON `user_accounts` (`store_id`, `username`)")
            rawV1.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `app_settings` (
                    `store_id` TEXT NOT NULL, `theme_mode` TEXT NOT NULL, `backup_reminder_days` INTEGER NOT NULL,
                    `require_pin_on_user_switch` INTEGER NOT NULL, `receipt_footer_note` TEXT NOT NULL,
                    `low_stock_alert_threshold` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`store_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV1.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `audit_logs` (
                    `log_id` TEXT NOT NULL, `store_id` TEXT NOT NULL, `actor_user_id` TEXT NOT NULL,
                    `actor_name` TEXT NOT NULL, `actor_role` TEXT NOT NULL, `action` TEXT NOT NULL,
                    `entity_type` TEXT NOT NULL, `entity_id` TEXT NOT NULL, `summary` TEXT NOT NULL,
                    `financial_amount` TEXT, `timestamp` INTEGER NOT NULL, PRIMARY KEY(`log_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV1.execSQL("CREATE INDEX IF NOT EXISTS `index_audit_logs_store_id_timestamp` ON `audit_logs` (`store_id`, `timestamp`)")
            rawV1.execSQL("CREATE INDEX IF NOT EXISTS `index_audit_logs_store_id_entity_type` ON `audit_logs` (`store_id`, `entity_type`)")
            rawV1.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `backup_records` (
                    `backup_id` TEXT NOT NULL, `store_id` TEXT NOT NULL, `file_name` TEXT NOT NULL,
                    `operation_type` TEXT NOT NULL, `schema_version` INTEGER NOT NULL, `record_count` INTEGER NOT NULL,
                    `size_bytes` INTEGER NOT NULL, `checksum_sha256` TEXT NOT NULL, `created_by_user_id` TEXT NOT NULL,
                    `created_by_name` TEXT NOT NULL, `created_at` INTEGER NOT NULL, PRIMARY KEY(`backup_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV1.execSQL("CREATE INDEX IF NOT EXISTS `index_backup_records_store_id_created_at` ON `backup_records` (`store_id`, `created_at`)")

            val t0 = 1710000000000L
            rawV1.execSQL("INSERT INTO stores VALUES ('STR-V1', 'بقالة الإصدار الأول', 'CR1', 'TX1', '777', 'تعز', 'YER', '100000.00', '0.00', 1, 1, $t0, $t0)")
            rawV1.execSQL("INSERT INTO user_accounts VALUES ('USR-V1', 'STR-V1', 'مالك الإصدار الأول', 'owner_v1', 'OWNER', 'hash', 'salt', 1, 1, $t0, $t0)")
            rawV1.execSQL("INSERT INTO app_settings VALUES ('STR-V1', 'LIGHT', 7, 1, 'شكراً', 5, $t0)")
            rawV1.execSQL("INSERT INTO audit_logs VALUES ('AUD-V1', 'STR-V1', 'USR-V1', 'مالك الإصدار الأول', 'OWNER', 'STORE_CREATED', 'STORE', 'STR-V1', 'تأسيس V1', '100000.00', $t0)")
            rawV1.version = 1
        } finally {
            rawV1.close()
        }

        // 2. فتح القاعدة عبر Room (ترحيل حقيقي V1 -> V2 -> V3)
        val migratedDb = createDiskV3Database(context, dbName)
        val container = AppContainer(
            context = context,
            databaseOverride = migratedDb,
            databaseReopenFactory = { ctx, name -> createDiskV3Database(ctx, name) }
        )

        try {
            val store = container.storeRepository.getActiveStore()!!
            assertEquals("STR-V1", store.storeId)
            assertEquals(Currency.YER_NEW, store.currency) // تحويل YER -> YER_NEW في V1->V2
            val owner = container.userRepository.getActiveUser("STR-V1")!!
            val wh = container.inventoryRepository.getDefaultWarehouse("STR-V1")!!
            val pcs = container.inventoryRepository.getUnits("STR-V1").first { it.code == "PCS" }

            // 3. ترحيل حركة مخزون على القاعدة المرقّاة
            val prod = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest("STR-V1", sku = "SKU-M13", name = "دقيق", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("2500.00"))
            ) as AppResult.Success).data
            assertTrue(
                container.inventoryRepository.postStockMovement(
                    owner,
                    PostStockMovementRequest(
                        storeId = "STR-V1",
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.OPENING_BALANCE,
                        referenceType = "OPN",
                        referenceId = "OPN-M13",
                        idempotencyKey = "IDEM-M13-1",
                        lines = listOf(StockMovementLineInput(prod.productId, pcs.unitId, BigDecimal("10"), BigDecimal("2000.00")))
                    )
                ) is AppResult.Success
            )

            // 4. أخذ نسخة V3، تنفيذ بيع لاحق، ثم استعادة النسخة الذرية على القاعدة المرقّاة
            val backupPayload = (container.backupRestoreUseCase.prepareExportPayload("STR-V1", owner) as AppResult.Success).data
            assertTrue(
                container.inventoryRepository.postStockMovement(
                    owner,
                    PostStockMovementRequest(
                        storeId = "STR-V1",
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.SALE_OUT,
                        referenceType = "INV",
                        referenceId = "INV-M13",
                        idempotencyKey = "IDEM-M13-2",
                        lines = listOf(StockMovementLineInput(prod.productId, pcs.unitId, BigDecimal("4")))
                    )
                ) is AppResult.Success
            )
            assertEquals(BigDecimal("6.0000"), (container.inventoryRepository.getStockBalance(owner, "STR-V1", wh.warehouseId, prod.productId) as AppResult.Success).data!!.qtyOnHand)

            val restoreRes = container.backupRestoreUseCase.restoreFromJson("STR-V1", backupPayload.jsonContent, backupPayload.suggestedFileName, owner)
            assertTrue("V1->V2->V3 migrated DB restore failed: $restoreRes", restoreRes is AppResult.Success)
            val restoredBal = (container.inventoryRepository.getStockBalance(owner, "STR-V1", wh.warehouseId, prod.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("10.0000"), restoredBal.qtyOnHand)
            assertEquals(1L, restoredBal.lastLedgerSeq)
            assertTrue((container.inventoryRepository.verifyLedgerReconciliation(owner, "STR-V1", wh.warehouseId, prod.productId) as AppResult.Success).data.isConsistent)
        } finally {
            container.closeDatabase()
            context.deleteDatabase(dbName)
        }
    }
}
