package com.example

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.backup.BackupSerializer
import com.example.data.local.database.Converters
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.AuditLogEntity
import com.example.di.AppContainer
import com.example.domain.model.AppThemeMode
import com.example.domain.model.Currency
import com.example.domain.model.UserRole
import com.example.domain.usecase.CreateUserRequest
import com.example.domain.usecase.StoreInitializationRequest
import com.example.domain.usecase.UpdateStoreAndSettingsRequest
import com.example.ui.navigation.SmartGroceryAppRoot
import com.example.ui.theme.SmartGroceryTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.math.BigDecimal
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase1AuditVerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun diskBackedSqliteDatabase_persistsAllDataAcrossAppCloseAndReopen() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "audit_restart_persistence_test.db"
        context.deleteDatabase(dbName)

        // الجلسة الأولى: إنشاء المتجر وإضافة مستخدم وتحديث الإعدادات وحفظ نسخة محلية
        val db1 = Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        val container1 = AppContainer(context = context, databaseOverride = db1)

        val initRes = container1.initializeStoreUseCase(
            StoreInitializationRequest(
                storeName = "بقالة الوفاء التجارية",
                commercialRegistration = "CR-8899",
                taxNumber = "3001234567",
                phone = "771234567",
                address = "عدن - المنصورة",
                currency = Currency.YER_NEW,
                openingCapitalInput = "540000.75",
                defaultTaxRateInput = "5.00",
                ownerFullName = "أحمد باوزير",
                ownerUsername = "ahmad_owner",
                ownerPin = "2468"
            )
        )
        assertTrue(initRes is AppResult.Success)
        val createdStore = (initRes as AppResult.Success).data
        val storeId = createdStore.storeId
        val owner = container1.userRepository.getActiveUser(storeId)!!

        val createCashierRes = container1.manageUsersUseCase.createUser(
            storeId = storeId,
            actor = owner,
            request = CreateUserRequest(
                fullName = "ياسر الكاشير",
                username = "yasser",
                role = UserRole.CASHIER,
                pin = "1357"
            )
        )
        assertTrue(createCashierRes is AppResult.Success)

        val updateSettingsRes = container1.updateStoreAndSettingsUseCase(
            existingStore = createdStore,
            actor = owner,
            request = UpdateStoreAndSettingsRequest(
                storeName = "بقالة الوفاء التجارية",
                commercialRegistration = "CR-8899",
                taxNumber = "3001234567",
                phone = "771234567",
                address = "عدن - المنصورة",
                currency = Currency.YER_NEW,
                openingCapitalInput = "540000.75",
                defaultTaxRateInput = "5.00",
                themeMode = AppThemeMode.DARK,
                backupReminderDays = 3,
                requirePinOnUserSwitch = true,
                receiptFooterNote = "أهلاً بكم",
                lowStockAlertThreshold = 10
            )
        )
        assertTrue(updateSettingsRes is AppResult.Success)

        val snapshotRes = container1.backupRestoreUseCase.createLocalSnapshot(storeId, owner)
        assertTrue(snapshotRes is AppResult.Success)

        // إغلاق قاعدة البيانات بالكامل (محاكاة إغلاق التطبيق)
        db1.close()

        // الجلسة الثانية: إعادة فتح التطبيق وقراءة البيانات من نفس ملف SQLite
        val db2 = Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        val container2 = AppContainer(context = context, databaseOverride = db2)

        try {
            assertTrue(container2.storeRepository.hasConfiguredStore())
            val reloadedStore = container2.storeRepository.getActiveStore()
            assertNotNull(reloadedStore)
            assertEquals(storeId, reloadedStore!!.storeId)
            assertEquals("بقالة الوفاء التجارية", reloadedStore.name)
            assertEquals("540000.75", reloadedStore.openingCapital.toStorageString())

            val reloadedUsers = container2.userRepository.observeUsersByStore(storeId).first()
            assertEquals(2, reloadedUsers.size)

            val reloadedSettings = container2.settingsRepository.getSettings(storeId)
            assertNotNull(reloadedSettings)
            assertEquals(AppThemeMode.DARK, reloadedSettings!!.themeMode)
            assertEquals(3, reloadedSettings.backupReminderDays)
            assertEquals(10, reloadedSettings.lowStockAlertThreshold)

            val reloadedAuditCount = container2.auditLogRepository.observeLogCount(owner, storeId).first()
            assertTrue("Expected at least 4 audit events", reloadedAuditCount >= 4)

            val reloadedBackups = container2.backupRepository.observeBackupHistory(storeId).first()
            assertEquals(1, reloadedBackups.size)
        } finally {
            db2.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun composeApp_enforcesRtl_completesSetupAndNavigatesAllTabsWithRealData() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val container = AppContainer(context = context, databaseOverride = db)
        var capturedLayoutDirection: LayoutDirection? = null

        try {
            composeRule.setContent {
                SmartGroceryTheme {
                    capturedLayoutDirection = LocalLayoutDirection.current
                    SmartGroceryAppRoot(container = container)
                }
            }

            // 1. التحقق من فرض اتجاه RTL بالكامل
            assertEquals(LayoutDirection.Rtl, capturedLayoutDirection)

            // 2. انتظار انتقال شاشة البداية إلى شاشة الإعداد الأولي للمتجر
            composeRule.waitUntil(timeoutMillis = 8_000L) {
                ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("store_setup_screen").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("store_setup_screen").assertIsDisplayed()

            // 3. تعبئة بيانات الإعداد الأولي عبر الواجهة الحقيقية
            composeRule.onNodeWithTag("setup_store_name_input").performScrollTo().performTextInput("بقالة النجاح")
            composeRule.onNodeWithTag("setup_opening_capital_input").performScrollTo().performTextClearance()
            composeRule.onNodeWithTag("setup_opening_capital_input").performScrollTo().performTextInput("75000.50")
            composeRule.onNodeWithTag("setup_owner_name_input").performScrollTo().performTextInput("سالم الحضرمي")
            composeRule.onNodeWithTag("setup_owner_pin_input").performScrollTo().performTextInput("1234")
            composeRule.onNodeWithTag("setup_confirm_pin_input").performScrollTo().performTextInput("1234")
            composeRule.onNodeWithTag("setup_submit_button").performScrollTo().performClick()

            // 4. التحقق من الوصول إلى لوحة التحكم وعرض بيانات المتجر الحقيقية وبطاقات المؤشرات
            composeRule.waitUntil(timeoutMillis = 8_000L) {
                ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("dashboard_screen").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("dashboard_screen").assertIsDisplayed()
            composeRule.onAllNodesWithText("بقالة النجاح").onFirst().assertIsDisplayed()
            composeRule.onNodeWithTag("kpi_sales").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("kpi_opening_capital").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("kpi_inventory").performScrollTo().assertIsDisplayed()

            // 5. اختبار شريط التنقل السفلي للهاتف (الكاشير، المخزون، العملاء، المزيد)
            composeRule.onNodeWithTag("nav_pos").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("pos_screen").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("pos_screen").assertIsDisplayed()

            composeRule.onNodeWithTag("nav_inventory").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("inventory_screen").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("inventory_screen").assertIsDisplayed()

            composeRule.onNodeWithTag("nav_customers").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("customers_screen").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("customers_screen").assertIsDisplayed()

            // 6. اختبار قائمة "المزيد" والتنقل إلى شاشات المرحلة الأولى والشاشات المحاسبية
            fun openFromMore(moreItemTag: String, expectedScreenTag: String) {
                composeRule.onNodeWithTag("nav_more").performClick()
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                    composeRule.onAllNodesWithTag("more_menu_screen").fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithTag(moreItemTag).performScrollTo().performClick()
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                    composeRule.onAllNodesWithTag(expectedScreenTag).fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithTag(expectedScreenTag).assertIsDisplayed()
            }

            openFromMore("more_nav_sales", "sales_screen")
            openFromMore("more_nav_purchases", "purchases_screen")
            openFromMore("more_nav_cash_box", "cash_box_screen")
            openFromMore("more_nav_expenses", "expenses_screen")
            openFromMore("more_nav_reports", "reports_screen")

            openFromMore("more_nav_users", "users_screen")
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithText("سالم الحضرمي").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("سالم الحضرمي").performScrollTo().assertIsDisplayed()

            openFromMore("more_nav_audit", "audit_log_screen")

            openFromMore("more_nav_backup", "backup_screen")
            composeRule.onNodeWithTag("backup_create_local_button").performClick()
            ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)
            composeRule.waitForIdle()

            openFromMore("more_nav_settings", "settings_screen")

            // 7. اختبار الدرج الجانبي على الهاتف
            composeRule.onNodeWithTag("open_erp_drawer_button").performClick()
            ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("drawer_nav_reports").performScrollTo().assertIsDisplayed().performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("reports_screen").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("reports_screen").assertIsDisplayed()

            // 8. العودة للوحة التحكم واختبار زر الوصول السريع للكاشير
            composeRule.onNodeWithTag("nav_dashboard").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("dashboard_screen").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("dashboard_screen").assertIsDisplayed()
            composeRule.onNodeWithTag("quick_action_pos").performScrollTo().performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("pos_screen").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("pos_screen").assertIsDisplayed()
        } finally {
            db.close()
        }
    }

    @Test
    @Config(sdk = [36], qualifiers = "w840dp-h1000dp")
    fun tabletLayout_displaysPermanentSidebarAndHidesPhoneBottomBar() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val container = AppContainer(context = context, databaseOverride = db)

        try {
            val initRes = container.initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = "تموينات التابلت",
                    commercialRegistration = "",
                    taxNumber = "",
                    phone = "",
                    address = "",
                    currency = Currency.SAR,
                    openingCapitalInput = "25000.00",
                    defaultTaxRateInput = "15.00",
                    ownerFullName = "خالد",
                    ownerUsername = "khalid",
                    ownerPin = "1234"
                )
            )
            assertTrue(initRes is AppResult.Success)

            composeRule.setContent {
                SmartGroceryTheme {
                    SmartGroceryAppRoot(container = container)
                }
            }

            composeRule.waitUntil(timeoutMillis = 8_000L) {
                ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("dashboard_screen").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("dashboard_screen").assertIsDisplayed()

            // على التابلت (>= 720dp): القائمة الجانبية الدائمة ظاهرة، وشريط الهاتف السفلي وزر الدرج مخفيان
            composeRule.onNodeWithTag("drawer_nav_dashboard").assertIsDisplayed()
            assertTrue(composeRule.onAllNodesWithTag("nav_more").fetchSemanticsNodes().isEmpty())
            assertTrue(composeRule.onAllNodesWithTag("open_erp_drawer_button").fetchSemanticsNodes().isEmpty())

            // التنقل من القائمة الجانبية الدائمة للتابلت
            composeRule.onNodeWithTag("drawer_nav_purchases").performScrollTo().performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("purchases_screen").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("purchases_screen").assertIsDisplayed()
        } finally {
            db.close()
        }
    }

    @Test
    fun converters_preserveArbitraryBigDecimalScaleForFutureInventoryAndUnitCosts() {
        val converters = Converters()
        val fractionalQty = BigDecimal("0.375")
        val unitCost = BigDecimal("4.1667")

        assertEquals("0.375", converters.fromBigDecimal(fractionalQty))
        assertEquals(fractionalQty, converters.toBigDecimal("0.375"))
        assertEquals("4.1667", converters.fromBigDecimal(unitCost))
        assertEquals(unitCost, converters.toBigDecimal("4.1667"))
    }

    @Test
    fun auditLogDao_preventsOverwritingExistingAuditRecord() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val container = AppContainer(context = context, databaseOverride = db)

        try {
            val initRes = container.initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = "تموينات الصدق",
                    commercialRegistration = "",
                    taxNumber = "",
                    phone = "",
                    address = "",
                    currency = Currency.SAR,
                    openingCapitalInput = "1000.00",
                    defaultTaxRateInput = "15.00",
                    ownerFullName = "عمر",
                    ownerUsername = "omar",
                    ownerPin = "5678"
                )
            ) as AppResult.Success
            val storeId = initRes.data.storeId
            val owner = container.userRepository.getActiveUser(storeId)!!
            val existing = container.auditLogRepository.observeRecentLogs(owner, storeId, 1).first().first()

            var duplicateRejected = false
            try {
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        logId = existing.logId,
                        storeId = storeId,
                        actorUserId = existing.actorUserId,
                        actorName = "تعديل غير مسموح",
                        actorRole = "OWNER",
                        action = "STORE_UPDATED",
                        entityType = "STORE",
                        entityId = storeId,
                        summary = "محاولة استبدال سجل تدقيق",
                        financialAmount = null,
                        timestamp = System.currentTimeMillis()
                    )
                )
            } catch (_: SQLiteConstraintException) {
                duplicateRejected = true
            }
            assertTrue("Audit log duplicate ID must abort to preserve immutability", duplicateRejected)
        } finally {
            db.close()
        }
    }

    @Test
    fun backupSerializer_rejectsBackupWithoutActiveOwner() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val container = AppContainer(context = context, databaseOverride = db)

        try {
            val store = (container.initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = "متجر الخير",
                    commercialRegistration = "",
                    taxNumber = "",
                    phone = "",
                    address = "",
                    currency = Currency.SAR,
                    openingCapitalInput = "5000.00",
                    defaultTaxRateInput = "0.00",
                    ownerFullName = "ماجد",
                    ownerUsername = "majed",
                    ownerPin = "1111"
                )
            ) as AppResult.Success).data

            val storeEntity = db.storeDao().getStoreById(store.storeId)!!
            val cashierOnly = db.userDao().getUsersByStore(store.storeId).map { it.copy(role = "CASHIER") }
            val (jsonWithoutOwner, _) = BackupSerializer.serialize(
                store = storeEntity,
                settings = db.settingsDao().getSettings(store.storeId),
                users = cashierOnly,
                auditLogs = emptyList(),
                backupRecords = emptyList()
            )

            val res = BackupSerializer.deserializeAndVerify(jsonWithoutOwner)
            assertTrue(res is AppResult.Error)
            assertEquals(AppErrorCode.BACKUP_INTEGRITY_ERROR, (res as AppResult.Error).code)
        } finally {
            db.close()
        }
    }
}
