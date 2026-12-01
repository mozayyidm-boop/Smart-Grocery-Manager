package com.example

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.storage.StoreLogoStorage
import com.example.data.local.database.DatabaseMigrations
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.ExchangeRateHistoryEntity
import com.example.di.AppContainer
import com.example.domain.model.AppThemeMode
import com.example.domain.model.Currency
import com.example.domain.usecase.StoreInitializationRequest
import com.example.domain.usecase.UpdateStoreAndSettingsRequest
import com.example.ui.navigation.SmartGroceryAppRoot
import com.example.ui.theme.SmartGroceryTheme
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class StoreSetupAndSettingsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun currencies_supportAllFourRequiredCodes_andRejectMissingOrNonPositiveExchangeRates() = runTest {
        assertEquals(
            setOf("YER_NEW", "YER_OLD", "SAR", "USD"),
            Currency.entries.map { it.code }.toSet()
        )

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()
        val container = AppContainer(context = context, databaseOverride = db)

        try {
            // تفعيل SAR وUSD بدون إدخال سعر صرف يجب أن يُرفض (لا توجد أسعار صرف مفترضة)
            val missingRateRes = container.initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = "بقالة الاختبار",
                    commercialRegistration = "",
                    taxNumber = "",
                    phone = "770000111",
                    address = "عدن",
                    currency = Currency.YER_NEW,
                    enabledSecondaryCurrencies = setOf(Currency.SAR, Currency.USD),
                    exchangeRateInputs = emptyMap(),
                    openingCapitalInput = "10000.00",
                    defaultTaxRateInput = "0.00",
                    ownerFullName = "ماجد",
                    ownerUsername = "majed",
                    ownerPin = "1234"
                )
            )
            assertTrue(missingRateRes is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (missingRateRes as AppResult.Error).code)

            // إدخال سعر صرف صفر أو سالب يجب أن يُرفض
            val zeroRateRes = container.initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = "بقالة الاختبار",
                    commercialRegistration = "",
                    taxNumber = "",
                    phone = "770000111",
                    address = "عدن",
                    currency = Currency.YER_NEW,
                    enabledSecondaryCurrencies = setOf(Currency.SAR),
                    exchangeRateInputs = mapOf(Currency.SAR to "0"),
                    openingCapitalInput = "10000.00",
                    defaultTaxRateInput = "0.00",
                    ownerFullName = "ماجد",
                    ownerUsername = "majed",
                    ownerPin = "1234"
                )
            )
            assertTrue(zeroRateRes is AppResult.Error)
            assertEquals(AppErrorCode.VALIDATION_ERROR, (zeroRateRes as AppResult.Error).code)
        } finally {
            db.close()
        }
    }

    @Test
    fun exchangeRateUpdates_preserveHistoricalVersions_withoutAffectingPastOperations() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()
        val container = AppContainer(context = context, databaseOverride = db)

        try {
            val initRes = container.initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = "تموينات الخليج",
                    commercialRegistration = "CR-101",
                    taxNumber = "TX-202",
                    phone = "771112223",
                    address = "تعز",
                    currency = Currency.YER_NEW,
                    enabledSecondaryCurrencies = setOf(Currency.YER_OLD, Currency.SAR, Currency.USD),
                    exchangeRateInputs = mapOf(
                        Currency.YER_OLD to "3.05",
                        Currency.SAR to "435.50",
                        Currency.USD to "1640.25"
                    ),
                    openingCapitalInput = "500000.00",
                    defaultTaxRateInput = "5.00",
                    ownerFullName = "سمير",
                    ownerUsername = "sameer",
                    ownerPin = "2580"
                )
            )
            assertTrue(initRes is AppResult.Success)
            val store = (initRes as AppResult.Success).data
            val owner = container.userRepository.getActiveUser(store.storeId)!!

            val initialRates = container.currencyRepository.getActiveExchangeRates(store.storeId)
            assertEquals(3, initialRates.size)
            val sarV1 = initialRates.first { it.fromCurrency == Currency.SAR }
            val usdV1 = initialRates.first { it.fromCurrency == Currency.USD }
            val yerOldV1 = initialRates.first { it.fromCurrency == Currency.YER_OLD }
            assertEquals(0, BigDecimal("435.50").compareTo(sarV1.rateToBase))
            assertNull(sarV1.effectiveTo)

            val historicalTimestamp = sarV1.effectiveFrom

            // تحديث سعر SAR وUSD لاحقاً مع بقاء YER_OLD كما هو
            val updateRes = container.updateStoreAndSettingsUseCase(
                existingStore = store,
                actor = owner,
                request = UpdateStoreAndSettingsRequest(
                    storeName = store.name,
                    commercialRegistration = store.commercialRegistration,
                    taxNumber = store.taxNumber,
                    phone = store.phone,
                    address = store.address,
                    currency = Currency.YER_NEW,
                    enabledSecondaryCurrencies = setOf(Currency.YER_OLD, Currency.SAR, Currency.USD),
                    exchangeRateInputs = mapOf(
                        Currency.YER_OLD to "3.05",
                        Currency.SAR to "450.75",
                        Currency.USD to "1700.00"
                    ),
                    exchangeRateNotes = "تعديل السوق المسائي",
                    openingCapitalInput = "500000.00",
                    defaultTaxRateInput = "5.00",
                    themeMode = AppThemeMode.LIGHT,
                    receiptFooterNote = "شكراً",
                    lowStockAlertThreshold = 5,
                    requirePinOnUserSwitch = true,
                    backupReminderDays = 7
                )
            )
            assertTrue(updateRes is AppResult.Success)

            // 1. السجل التاريخي القديم لم يُعدّل ولم يُحذف بل أُغلق زمنياً فقط
            val sarV1Reloaded = container.currencyRepository.getRateById(sarV1.rateId)
            assertNotNull(sarV1Reloaded)
            assertEquals(0, BigDecimal("435.50").compareTo(sarV1Reloaded!!.rateToBase))
            assertNotNull(sarV1Reloaded.effectiveTo)
            assertFalse(sarV1Reloaded.isActive)

            // 2. الاستعلام عند اللحظة التاريخية السابقة يعيد السعر القديم 435.50 بدقة
            val rateAtPast = container.currencyRepository.getHistoricalRateAt(
                storeId = store.storeId,
                fromCurrency = Currency.SAR,
                toBaseCurrency = Currency.YER_NEW,
                atTimestamp = historicalTimestamp
            )
            assertNotNull(rateAtPast)
            assertEquals(sarV1.rateId, rateAtPast!!.rateId)
            assertEquals(0, BigDecimal("435.50").compareTo(rateAtPast.rateToBase))

            // 3. الأسعار النشطة حالياً تعكس التحديث الجديد 450.75 و1700.00 مع بقاء YER_OLD بنفس النسخة
            val activeNow = container.currencyRepository.getActiveExchangeRates(store.storeId)
            assertEquals(3, activeNow.size)
            val sarV2 = activeNow.first { it.fromCurrency == Currency.SAR }
            val usdV2 = activeNow.first { it.fromCurrency == Currency.USD }
            val yerOldStillV1 = activeNow.first { it.fromCurrency == Currency.YER_OLD }
            assertEquals(0, BigDecimal("450.75").compareTo(sarV2.rateToBase))
            assertEquals(0, BigDecimal("1700.00").compareTo(usdV2.rateToBase))
            assertEquals(yerOldV1.rateId, yerOldStillV1.rateId)

            val rateAtNewTime = container.currencyRepository.getHistoricalRateAt(
                storeId = store.storeId,
                fromCurrency = Currency.SAR,
                toBaseCurrency = Currency.YER_NEW,
                atTimestamp = sarV2.effectiveFrom
            )
            assertEquals(sarV2.rateId, rateAtNewTime!!.rateId)
            assertEquals(0, BigDecimal("450.75").compareTo(rateAtNewTime.rateToBase))

            // 4. إجمالي السجل التاريخي = 3 أولية + 2 محدثة = 5 نسخ تاريخية كاملة
            val fullHistory = container.currencyRepository.observeExchangeRateHistory(store.storeId, 50).first()
            assertEquals(5, fullHistory.size)
            assertTrue(fullHistory.any { it.rateId == usdV1.rateId && !it.isActive })

            // 5. منع استبدال سجل سعر صرف موجود (Immutability)
            var overwriteRejected = false
            try {
                db.currencyDao().insertExchangeRate(
                    ExchangeRateHistoryEntity(
                        rateId = sarV1.rateId,
                        storeId = store.storeId,
                        fromCurrencyCode = "SAR",
                        toBaseCurrencyCode = "YER_NEW",
                        rateToBase = BigDecimal("999.000000"),
                        effectiveFrom = sarV1.effectiveFrom,
                        effectiveTo = null,
                        createdByUserId = owner.userId,
                        createdByName = owner.fullName,
                        notes = "محاولة تزوير",
                        createdAt = sarV1.createdAt
                    )
                )
            } catch (_: SQLiteConstraintException) {
                overwriteRejected = true
            }
            assertTrue("Overwriting historical exchange rate must be rejected", overwriteRejected)
        } finally {
            db.close()
        }
    }

    @Test
    fun allTwelveStoreAndSystemSettings_persistAcrossAppCloseAndReopen() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "full_store_config_restart_test.db"
        context.deleteDatabase(dbName)

        val db1 = Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        val container1 = AppContainer(context = context, databaseOverride = db1)

        val initRes = container1.initializeStoreUseCase(
            StoreInitializationRequest(
                storeName = "سوبرماركت السند الحديث",
                logoPath = "/data/user/0/com.example/files/logos/store_logo_1.png",
                commercialRegistration = "CR-778899",
                taxNumber = "TX-300400",
                phone = "777888999",
                secondaryPhone = "733444555",
                email = "info@sanad-grocery.ye",
                address = "صنعاء - شارع الزبيري",
                currency = Currency.YER_OLD,
                enabledSecondaryCurrencies = setOf(Currency.YER_NEW, Currency.SAR, Currency.USD),
                exchangeRateInputs = mapOf(
                    Currency.YER_NEW to "0.33",
                    Currency.SAR to "141.50",
                    Currency.USD to "532.00"
                ),
                openingCapitalInput = "1250000.50",
                defaultTaxRateInput = "5.00",
                ownerFullName = "عبدالله السندي",
                ownerUsername = "sanad_owner",
                ownerPin = "1357",
                invoicePrefix = "SND-",
                invoiceNextNumber = 1001L,
                invoiceHeaderNote = "فاتورة مبيعات معتمدة",
                receiptFooterNote = "شكراً لزيارتكم سوبرماركت السند",
                showLogoOnInvoice = true,
                autoPrintInvoice = true,
                allowCreditSales = true,
                lowStockAlertThreshold = 12,
                allowNegativeStock = false,
                trackExpiryDates = true,
                expiryAlertDaysBefore = 45,
                allowDiscounts = true,
                maxCashierDiscountPercentInput = "7.50",
                requireManagerApprovalAboveDiscount = true,
                requirePinOnUserSwitch = true,
                allowCashierPriceOverride = false,
                allowCashierReturns = true,
                allowCashierViewCost = false,
                enableLowStockAlerts = true,
                enableExpiryAlerts = true,
                enableDebtDueAlerts = true,
                debtDueAlertDays = 10,
                backupReminderDays = 3,
                autoLocalBackupEnabled = true,
                maxLocalBackupsToKeep = 15
            )
        )
        assertTrue(initRes is AppResult.Success)
        val storeId = (initRes as AppResult.Success).data.storeId

        // إغلاق قاعدة البيانات بالكامل لمحاكاة إغلاق التطبيق
        db1.close()

        // إعادة فتح قاعدة البيانات من نفس الملف على القرص
        val db2 = Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        val container2 = AppContainer(context = context, databaseOverride = db2)

        try {
            val store = container2.storeRepository.getActiveStore()
            assertNotNull(store)
            assertEquals(storeId, store!!.storeId)
            assertEquals("سوبرماركت السند الحديث", store.name)
            assertEquals("/data/user/0/com.example/files/logos/store_logo_1.png", store.logoPath)
            assertEquals("777888999", store.phone)
            assertEquals("733444555", store.secondaryPhone)
            assertEquals("info@sanad-grocery.ye", store.email)
            assertEquals("صنعاء - شارع الزبيري", store.address)
            assertEquals(Currency.YER_OLD, store.currency)
            assertEquals("1250000.50", store.openingCapital.toStorageString())

            val currencies = container2.currencyRepository.getStoreCurrencies(storeId)
            assertEquals(4, currencies.size)
            assertTrue(currencies.first { it.currency == Currency.YER_OLD }.isBaseCurrency)
            assertEquals(4, currencies.count { it.isEnabled })

            val activeRates = container2.currencyRepository.getActiveExchangeRates(storeId)
            assertEquals(3, activeRates.size)
            assertEquals(0, BigDecimal("141.50").compareTo(activeRates.first { it.fromCurrency == Currency.SAR }.rateToBase))
            assertEquals(0, BigDecimal("532.00").compareTo(activeRates.first { it.fromCurrency == Currency.USD }.rateToBase))
            assertEquals(0, BigDecimal("0.33").compareTo(activeRates.first { it.fromCurrency == Currency.YER_NEW }.rateToBase))

            val settings = container2.settingsRepository.getSettings(storeId)
            assertNotNull(settings)
            assertEquals("SND-", settings!!.invoicePrefix)
            assertEquals(1001L, settings.invoiceNextNumber)
            assertEquals("فاتورة مبيعات معتمدة", settings.invoiceHeaderNote)
            assertEquals("شكراً لزيارتكم سوبرماركت السند", settings.receiptFooterNote)
            assertTrue(settings.showLogoOnInvoice)
            assertTrue(settings.autoPrintInvoice)
            assertTrue(settings.allowCreditSales)
            assertEquals(12, settings.lowStockAlertThreshold)
            assertFalse(settings.allowNegativeStock)
            assertTrue(settings.trackExpiryDates)
            assertEquals(45, settings.expiryAlertDaysBefore)
            assertTrue(settings.allowDiscounts)
            assertEquals("7.50", settings.maxCashierDiscountPercent.toPlainString())
            assertTrue(settings.requireManagerApprovalAboveDiscount)
            assertTrue(settings.requirePinOnUserSwitch)
            assertFalse(settings.allowCashierPriceOverride)
            assertTrue(settings.allowCashierReturns)
            assertFalse(settings.allowCashierViewCost)
            assertTrue(settings.enableLowStockAlerts)
            assertTrue(settings.enableExpiryAlerts)
            assertTrue(settings.enableDebtDueAlerts)
            assertEquals(10, settings.debtDueAlertDays)
            assertEquals(3, settings.backupReminderDays)
            assertTrue(settings.autoLocalBackupEnabled)
            assertEquals(15, settings.maxLocalBackupsToKeep)
        } finally {
            db2.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migration1To2_upgradesExistingV1DatabaseWithoutDataLoss() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_1_to_2_test.db"
        context.deleteDatabase(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // إنشاء قاعدة بيانات حقيقية بمخطط الإصدار 1 (v1) مع بيانات متجر قائم
        val rawV1 = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawV1.version = 1
            rawV1.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `stores` (
                    `store_id` TEXT NOT NULL, `name` TEXT NOT NULL, `commercial_registration` TEXT NOT NULL,
                    `tax_number` TEXT NOT NULL, `phone` TEXT NOT NULL, `address` TEXT NOT NULL,
                    `currency_code` TEXT NOT NULL, `opening_capital` TEXT NOT NULL,
                    `default_tax_rate_percent` TEXT NOT NULL, `fiscal_year_start_month` INTEGER NOT NULL,
                    `is_active` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`store_id`)
                )
                """.trimIndent()
            )
            rawV1.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `user_accounts` (
                    `user_id` TEXT NOT NULL, `store_id` TEXT NOT NULL, `full_name` TEXT NOT NULL,
                    `username` TEXT NOT NULL, `role` TEXT NOT NULL, `pin_hash` TEXT NOT NULL,
                    `pin_salt` TEXT NOT NULL, `is_active` INTEGER NOT NULL, `is_current_session` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL, `last_login_at` INTEGER,
                    PRIMARY KEY(`user_id`),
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
                    `low_stock_alert_threshold` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`store_id`),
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
                    `financial_amount` TEXT, `timestamp` INTEGER NOT NULL,
                    PRIMARY KEY(`log_id`),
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
                    `size_bytes` INTEGER NOT NULL, `checksum_sha256` TEXT NOT NULL,
                    `created_by_user_id` TEXT NOT NULL, `created_by_name` TEXT NOT NULL, `created_at` INTEGER NOT NULL,
                    PRIMARY KEY(`backup_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV1.execSQL("CREATE INDEX IF NOT EXISTS `index_backup_records_store_id_created_at` ON `backup_records` (`store_id`, `created_at`)")

            rawV1.execSQL(
                """
                INSERT INTO `stores` VALUES (
                    'STR-V1-001', 'بقالة الترحيل', 'CR-1', 'TX-1', '770001122', 'المكلا',
                    'YER', '80000.25', '0.00', 1, 1, 1700000000000, 1700000000000
                )
                """.trimIndent()
            )
            rawV1.execSQL(
                """
                INSERT INTO `app_settings` VALUES (
                    'STR-V1-001', 'DARK', 5, 1, 'تذييل قديم', 8, 1700000000000
                )
                """.trimIndent()
            )
        } finally {
            rawV1.close()
        }

        // فتح قاعدة البيانات عبر Room الإصدار 2 لتنفيذ MIGRATION_1_2 فعلياً
        val migratedDb = Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        val container = AppContainer(context = context, databaseOverride = migratedDb)

        try {
            val store = container.storeRepository.getActiveStore()
            assertNotNull(store)
            assertEquals("بقالة الترحيل", store!!.name)
            assertEquals(Currency.YER_NEW, store.currency)
            assertEquals("80000.25", store.openingCapital.toStorageString())

            val currencies = container.currencyRepository.getStoreCurrencies("STR-V1-001")
            assertEquals(1, currencies.size)
            assertEquals(Currency.YER_NEW, currencies.first().currency)
            assertTrue(currencies.first().isBaseCurrency)

            val settings = container.settingsRepository.getSettings("STR-V1-001")
            assertNotNull(settings)
            assertEquals(AppThemeMode.DARK, settings!!.themeMode)
            assertEquals(5, settings.backupReminderDays)
            assertEquals(8, settings.lowStockAlertThreshold)
            assertEquals("تذييل قديم", settings.receiptFooterNote)
            assertEquals("INV-", settings.invoicePrefix)
            assertEquals("5.00", settings.maxCashierDiscountPercent.toPlainString())
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun composeUi_completesFullSetupWithSecondaryCurrencyAndReloadsInSettings() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "ui_setup_reload_test.db"
        context.deleteDatabase(dbName)

        val db1 = Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        val container1 = AppContainer(context = context, databaseOverride = db1)

        try {
            composeRule.setContent {
                SmartGroceryTheme {
                    SmartGroceryAppRoot(container = container1)
                }
            }

            composeRule.waitUntil(timeoutMillis = 8_000L) {
                ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("store_setup_screen").fetchSemanticsNodes().isNotEmpty()
            }

            composeRule.onNodeWithTag("setup_store_name_input").performScrollTo().performTextInput("بقالة الإعداد الكامل")
            composeRule.onNodeWithTag("setup_phone_input").performScrollTo().performTextInput("771234000")
            composeRule.onNodeWithTag("setup_email_input").performScrollTo().performTextInput("shop@grocery.ye")

            // تفعيل عملة SAR الإضافية وإدخال سعر صرفها الصريح
            composeRule.onNodeWithTag("setup_secondary_currency_SAR").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("setup_exchange_rate_SAR").performScrollTo().performTextInput("440.25")

            // تخصيص إعدادات النظام الأولية أثناء التأسيس
            composeRule.onNodeWithTag("setup_toggle_policies_button").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("setup_invoice_prefix_input").performScrollTo().performTextClearance()
            composeRule.onNodeWithTag("setup_invoice_prefix_input").performScrollTo().performTextInput("SGM-")

            composeRule.onNodeWithTag("setup_owner_name_input").performScrollTo().performTextInput("وليد")
            composeRule.onNodeWithTag("setup_owner_pin_input").performScrollTo().performTextInput("4321")
            composeRule.onNodeWithTag("setup_confirm_pin_input").performScrollTo().performTextInput("4321")
            composeRule.onNodeWithTag("setup_submit_button").performScrollTo().performClick()

            composeRule.waitUntil(timeoutMillis = 8_000L) {
                ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("dashboard_screen").fetchSemanticsNodes().isNotEmpty()
            }

            // فتح شاشة الإعدادات والتحقق من عرض البيانات وسجل أسعار الصرف التاريخي
            composeRule.onNodeWithTag("nav_more").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("more_menu_screen").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("more_nav_settings").performScrollTo().performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("settings_screen").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
                composeRule.onAllNodesWithTag("exchange_rate_history_list").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("exchange_rate_history_list").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("1 SAR = 440.25 YER_NEW").performScrollTo().assertIsDisplayed()
        } finally {
            db1.close()
        }

        // محاكاة إعادة فتح التطبيق على نفس الملف على القرص والتحقق من الحفظ الفعلي
        val db2 = Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        val container2 = AppContainer(context = context, databaseOverride = db2)
        try {
            kotlinx.coroutines.runBlocking {
                val reopenedStore = container2.storeRepository.getActiveStore()
                assertNotNull(reopenedStore)
                assertEquals("بقالة الإعداد الكامل", reopenedStore!!.name)
                assertEquals("shop@grocery.ye", reopenedStore.email)

                val reopenedSettings = container2.settingsRepository.getSettings(reopenedStore.storeId)
                assertEquals("SGM-", reopenedSettings!!.invoicePrefix)

                val reopenedRates = container2.currencyRepository.getActiveExchangeRates(reopenedStore.storeId)
                assertEquals(1, reopenedRates.size)
                assertEquals(Currency.SAR, reopenedRates.first().fromCurrency)
                assertEquals(0, BigDecimal("440.25").compareTo(reopenedRates.first().rateToBase))
            }
        } finally {
            db2.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migration1To2_preservesAllFiveV1TablesIncludingUsersAuditLogsAndBackups() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_1_to_2_full_5_tables_test.db"
        context.deleteDatabase(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        val rawV1 = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawV1.version = 1
            rawV1.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `stores` (
                    `store_id` TEXT NOT NULL, `name` TEXT NOT NULL, `commercial_registration` TEXT NOT NULL,
                    `tax_number` TEXT NOT NULL, `phone` TEXT NOT NULL, `address` TEXT NOT NULL,
                    `currency_code` TEXT NOT NULL, `opening_capital` TEXT NOT NULL,
                    `default_tax_rate_percent` TEXT NOT NULL, `fiscal_year_start_month` INTEGER NOT NULL,
                    `is_active` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`store_id`)
                )
                """.trimIndent()
            )
            rawV1.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `user_accounts` (
                    `user_id` TEXT NOT NULL, `store_id` TEXT NOT NULL, `full_name` TEXT NOT NULL,
                    `username` TEXT NOT NULL, `role` TEXT NOT NULL, `pin_hash` TEXT NOT NULL,
                    `pin_salt` TEXT NOT NULL, `is_active` INTEGER NOT NULL, `is_current_session` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL, `last_login_at` INTEGER,
                    PRIMARY KEY(`user_id`),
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
                    `low_stock_alert_threshold` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`store_id`),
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
                    `financial_amount` TEXT, `timestamp` INTEGER NOT NULL,
                    PRIMARY KEY(`log_id`),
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
                    `size_bytes` INTEGER NOT NULL, `checksum_sha256` TEXT NOT NULL,
                    `created_by_user_id` TEXT NOT NULL, `created_by_name` TEXT NOT NULL, `created_at` INTEGER NOT NULL,
                    PRIMARY KEY(`backup_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV1.execSQL("CREATE INDEX IF NOT EXISTS `index_backup_records_store_id_created_at` ON `backup_records` (`store_id`, `created_at`)")

            // إدراج بيانات فعلية في جميع الجداول الخمسة لقاعدة V1
            rawV1.execSQL(
                """
                INSERT INTO `stores` VALUES (
                    'STR-V1-FULL', 'بقالة الوفاء V1', 'CR-99', 'TX-88', '775551122', 'إب',
                    'YER', '250000.75', '5.00', 1, 1, 1700000000000, 1700000000500
                )
                """.trimIndent()
            )
            rawV1.execSQL(
                """
                INSERT INTO `user_accounts` VALUES (
                    'USR-OWN-1', 'STR-V1-FULL', 'علي المالك', 'ali_owner', 'OWNER',
                    'hash_owner', 'salt_owner', 1, 1, 1700000000100, 1700000000200
                )
                """.trimIndent()
            )
            rawV1.execSQL(
                """
                INSERT INTO `user_accounts` VALUES (
                    'USR-CSH-2', 'STR-V1-FULL', 'سالم الكاشير', 'salem_cashier', 'CASHIER',
                    'hash_cashier', 'salt_cashier', 1, 0, 1700000000150, NULL
                )
                """.trimIndent()
            )
            rawV1.execSQL(
                """
                INSERT INTO `app_settings` VALUES (
                    'STR-V1-FULL', 'DARK', 4, 1, 'تذييل V1 الأصلي', 11, 1700000000300
                )
                """.trimIndent()
            )
            rawV1.execSQL(
                """
                INSERT INTO `audit_logs` VALUES (
                    'AUD-V1-1', 'STR-V1-FULL', 'USR-OWN-1', 'علي المالك', 'OWNER',
                    'STORE_INITIALIZED', 'STORE', 'STR-V1-FULL', 'تأسيس المتجر في V1',
                    '250000.75', 1700000000350
                )
                """.trimIndent()
            )
            rawV1.execSQL(
                """
                INSERT INTO `audit_logs` VALUES (
                    'AUD-V1-2', 'STR-V1-FULL', 'USR-OWN-1', 'علي المالك', 'OWNER',
                    'USER_CREATED', 'USER', 'USR-CSH-2', 'إضافة كاشير V1',
                    NULL, 1700000000400
                )
                """.trimIndent()
            )
            rawV1.execSQL(
                """
                INSERT INTO `backup_records` VALUES (
                    'BKP-V1-1', 'STR-V1-FULL', 'v1_snapshot.json', 'LOCAL_SNAPSHOT',
                    1, 6, 4096, 'abcdef0123456789', 'USR-OWN-1', 'علي المالك', 1700000000450
                )
                """.trimIndent()
            )
        } finally {
            rawV1.close()
        }

        val migratedDb = Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        val container = AppContainer(context = context, databaseOverride = migratedDb)

        try {
            val store = container.storeRepository.getActiveStore()
            assertNotNull(store)
            assertEquals("STR-V1-FULL", store!!.storeId)
            assertEquals("بقالة الوفاء V1", store.name)
            assertEquals(Currency.YER_NEW, store.currency)
            assertEquals("250000.75", store.openingCapital.toStorageString())
            assertEquals("", store.logoPath)
            assertEquals("", store.secondaryPhone)
            assertEquals("", store.email)

            val users = container.userRepository.observeUsersByStore("STR-V1-FULL").first()
            assertEquals(2, users.size)
            assertEquals("USR-OWN-1", users.first { it.isCurrentSession }.userId)
            assertEquals("salem_cashier", users.first { it.userId == "USR-CSH-2" }.username)

            val settings = container.settingsRepository.getSettings("STR-V1-FULL")
            assertNotNull(settings)
            assertEquals(AppThemeMode.DARK, settings!!.themeMode)
            assertEquals(4, settings.backupReminderDays)
            assertEquals(11, settings.lowStockAlertThreshold)
            assertEquals("تذييل V1 الأصلي", settings.receiptFooterNote)
            assertEquals("INV-", settings.invoicePrefix)
            assertEquals(1L, settings.invoiceNextNumber)

            val logs = migratedDb.auditLogDao().getAllLogsForStore("STR-V1-FULL")
            assertEquals(2, logs.size)
            assertEquals("250000.75", logs.first { it.logId == "AUD-V1-1" }.financialAmount!!.toPlainString())
            assertNull(logs.first { it.logId == "AUD-V1-2" }.financialAmount)

            val backups = migratedDb.backupRecordDao().getAllBackupsForStore("STR-V1-FULL")
            assertEquals(1, backups.size)
            assertEquals("v1_snapshot.json", backups.first().fileName)
            assertEquals("abcdef0123456789", backups.first().checksumSha256)

            val currencies = container.currencyRepository.getStoreCurrencies("STR-V1-FULL")
            assertEquals(1, currencies.size)
            assertEquals(Currency.YER_NEW, currencies.first().currency)
            assertTrue(currencies.first().isBaseCurrency)
            assertTrue(migratedDb.currencyDao().getAllExchangeRateHistoryForStore("STR-V1-FULL").isEmpty())
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun storeLogo_copiedToInternalStorage_survivesTempSourceDeletionAndRoomRestart() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "store_logo_persistence_test.db"
        context.deleteDatabase(dbName)

        // إنشاء ملف صورة مؤقت يحاكي مصدراً خارجياً من منتقي الصور (Photo Picker)
        val tempSourceFile = File(context.cacheDir, "temp_picked_logo_${System.currentTimeMillis()}.png")
        val sourceBitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(20, 90, 50))
        }
        FileOutputStream(tempSourceFile).use { out ->
            assertTrue(sourceBitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
        sourceBitmap.recycle()

        var copiedLogoFile: File? = null
        try {
            val copyResult = StoreLogoStorage.copyPickedLogoToInternalStorage(
                context = context,
                sourceUri = Uri.fromFile(tempSourceFile)
            )
            assertTrue(copyResult.isSuccess)
            val persistedPath = copyResult.getOrThrow()
            copiedLogoFile = File(persistedPath)

            // التحقق من النسخ داخل مساحة التطبيق الخاصة وعدم الاعتماد على Uri مؤقت
            assertFalse(persistedPath.startsWith("content://"))
            assertTrue(persistedPath.startsWith(File(context.filesDir, "logos").absolutePath))
            assertTrue(copiedLogoFile.exists() && copiedLogoFile.length() > 0L)

            // حذف الملف المؤقت الأصلي لإثبات الاستقلالية التامة عن المصدر المؤقت
            assertTrue(tempSourceFile.delete())
            assertFalse(tempSourceFile.exists())

            val db1 = Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
                .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
                .allowMainThreadQueries()
                .build()
            val container1 = AppContainer(context = context, databaseOverride = db1)
            val initRes = container1.initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = "بقالة الشعار الدائم",
                    logoPath = persistedPath,
                    commercialRegistration = "",
                    taxNumber = "",
                    phone = "770011223",
                    address = "عدن",
                    currency = Currency.YER_NEW,
                    openingCapitalInput = "10000.00",
                    defaultTaxRateInput = "0.00",
                    ownerFullName = "عمر",
                    ownerUsername = "omar_logo",
                    ownerPin = "1234"
                )
            )
            assertTrue(initRes is AppResult.Success)
            db1.close()

            // إعادة فتح Room من القرص والتحقق من قراءة الشعار وفك ترميزه بنجاح
            val db2 = Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
                .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
                .allowMainThreadQueries()
                .build()
            val container2 = AppContainer(context = context, databaseOverride = db2)
            try {
                val reopenedStore = container2.storeRepository.getActiveStore()
                assertNotNull(reopenedStore)
                assertEquals(persistedPath, reopenedStore!!.logoPath)

                val decodedBitmap = StoreLogoStorage.decodeLogoBitmapOrNull(reopenedStore.logoPath)
                assertNotNull(decodedBitmap)
                assertEquals(128, decodedBitmap!!.width)
                assertEquals(128, decodedBitmap.height)
                decodedBitmap.recycle()
            } finally {
                db2.close()
            }
        } finally {
            tempSourceFile.delete()
            copiedLogoFile?.delete()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun backupAndRestore_preservesAllV2StoreSettingsCurrenciesAndHistoricalExchangeRates_andDaoRejectsBatchOverwrite() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()
        val container = AppContainer(context = context, databaseOverride = db)

        try {
            val initRes = container.initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = "بقالة النسخ الاحتياطي V2",
                    logoPath = "/data/user/0/com.example/files/logos/backup_logo.png",
                    commercialRegistration = "CR-555",
                    taxNumber = "TX-666",
                    phone = "770998877",
                    secondaryPhone = "733112233",
                    email = "backup@grocery.ye",
                    address = "صنعاء",
                    currency = Currency.YER_NEW,
                    enabledSecondaryCurrencies = setOf(Currency.SAR, Currency.USD),
                    exchangeRateInputs = mapOf(
                        Currency.SAR to "430.00",
                        Currency.USD to "1620.00"
                    ),
                    openingCapitalInput = "900000.00",
                    defaultTaxRateInput = "5.00",
                    ownerFullName = "هشام",
                    ownerUsername = "hesham",
                    ownerPin = "2468",
                    invoicePrefix = "ERP-",
                    invoiceNextNumber = 505L,
                    invoiceHeaderNote = "رأس فاتورة مخصص",
                    receiptFooterNote = "تذييل مخصص",
                    showLogoOnInvoice = true,
                    autoPrintInvoice = true,
                    allowCreditSales = false,
                    lowStockAlertThreshold = 15,
                    allowNegativeStock = false,
                    trackExpiryDates = true,
                    expiryAlertDaysBefore = 60,
                    allowDiscounts = true,
                    maxCashierDiscountPercentInput = "8.25",
                    requireManagerApprovalAboveDiscount = true,
                    requirePinOnUserSwitch = true,
                    allowCashierPriceOverride = true,
                    allowCashierReturns = true,
                    allowCashierViewCost = false,
                    enableLowStockAlerts = true,
                    enableExpiryAlerts = false,
                    enableDebtDueAlerts = true,
                    debtDueAlertDays = 14,
                    backupReminderDays = 2,
                    autoLocalBackupEnabled = true,
                    maxLocalBackupsToKeep = 20
                )
            )
            assertTrue(initRes is AppResult.Success)
            val store = (initRes as AppResult.Success).data
            val owner = container.userRepository.getActiveUser(store.storeId)!!

            // تحديث سعر SAR لإنتاج نسخة تاريخية مغلقة + نسخة نشطة جديدة
            val rateUpdateRes = container.updateStoreAndSettingsUseCase(
                existingStore = store,
                actor = owner,
                request = UpdateStoreAndSettingsRequest(
                    storeName = store.name,
                    logoPath = store.logoPath,
                    commercialRegistration = store.commercialRegistration,
                    taxNumber = store.taxNumber,
                    phone = store.phone,
                    secondaryPhone = store.secondaryPhone,
                    email = store.email,
                    address = store.address,
                    currency = Currency.YER_NEW,
                    enabledSecondaryCurrencies = setOf(Currency.SAR, Currency.USD),
                    exchangeRateInputs = mapOf(
                        Currency.SAR to "445.50",
                        Currency.USD to "1620.00"
                    ),
                    exchangeRateNotes = "تحديث قبل النسخ الاحتياطي",
                    openingCapitalInput = "900000.00",
                    defaultTaxRateInput = "5.00",
                    themeMode = AppThemeMode.DARK,
                    invoicePrefix = "ERP-",
                    invoiceNextNumber = 505L,
                    invoiceHeaderNote = "رأس فاتورة مخصص",
                    receiptFooterNote = "تذييل مخصص",
                    showLogoOnInvoice = true,
                    autoPrintInvoice = true,
                    allowCreditSales = false,
                    lowStockAlertThreshold = 15,
                    allowNegativeStock = false,
                    trackExpiryDates = true,
                    expiryAlertDaysBefore = 60,
                    allowDiscounts = true,
                    maxCashierDiscountPercentInput = "8.25",
                    requireManagerApprovalAboveDiscount = true,
                    requirePinOnUserSwitch = true,
                    allowCashierPriceOverride = true,
                    allowCashierReturns = true,
                    allowCashierViewCost = false,
                    enableLowStockAlerts = true,
                    enableExpiryAlerts = false,
                    enableDebtDueAlerts = true,
                    debtDueAlertDays = 14,
                    backupReminderDays = 2,
                    autoLocalBackupEnabled = true,
                    maxLocalBackupsToKeep = 20
                )
            )
            assertTrue(rateUpdateRes is AppResult.Success)

            val historyBeforeBackup = db.currencyDao().getAllExchangeRateHistoryForStore(store.storeId)
            assertEquals(3, historyBeforeBackup.size)
            val closedSarBefore = historyBeforeBackup.first { it.fromCurrencyCode == "SAR" && it.effectiveTo != null }
            val activeSarBefore = historyBeforeBackup.first { it.fromCurrencyCode == "SAR" && it.effectiveTo == null }

            // التحقق من إغلاق ثغرة insertAllExchangeRates (يجب رفض الاستبدال بـ SQLiteConstraintException)
            var batchOverwriteRejected = false
            try {
                db.currencyDao().insertAllExchangeRates(
                    listOf(closedSarBefore.copy(rateToBase = BigDecimal("1.000000")))
                )
            } catch (_: SQLiteConstraintException) {
                batchOverwriteRejected = true
            }
            assertTrue("Batch insert must reject overwriting existing exchange rate record", batchOverwriteRejected)

            // تصدير النسخة الاحتياطية JSON
            val payloadRes = container.backupRepository.buildBackupPayload(store.storeId, owner)
            assertTrue(payloadRes is AppResult.Success)
            val payload = (payloadRes as AppResult.Success).data

            // تعديل البيانات والإعدادات وأسعار الصرف بعد أخذ النسخة لإثبات فعالية الاستعادة
            val mutatedRes = container.updateStoreAndSettingsUseCase(
                existingStore = container.storeRepository.getActiveStore()!!,
                actor = owner,
                request = UpdateStoreAndSettingsRequest(
                    storeName = "اسم مؤقت بعد النسخة",
                    logoPath = "",
                    commercialRegistration = "CR-000",
                    taxNumber = "TX-000",
                    phone = "700000000",
                    secondaryPhone = "",
                    email = "temp@temp.ye",
                    address = "عنوان مؤقت",
                    currency = Currency.YER_NEW,
                    enabledSecondaryCurrencies = setOf(Currency.SAR),
                    exchangeRateInputs = mapOf(Currency.SAR to "500.00"),
                    openingCapitalInput = "100.00",
                    defaultTaxRateInput = "0.00",
                    themeMode = AppThemeMode.LIGHT,
                    invoicePrefix = "TMP-",
                    invoiceNextNumber = 999L,
                    receiptFooterNote = "مؤقت",
                    lowStockAlertThreshold = 1,
                    maxCashierDiscountPercentInput = "1.00",
                    requirePinOnUserSwitch = false,
                    backupReminderDays = 30
                )
            )
            assertTrue(mutatedRes is AppResult.Success)
            assertEquals("TMP-", container.settingsRepository.getSettings(store.storeId)!!.invoicePrefix)

            // استعادة النسخة الاحتياطية والتحقق من استرجاع كافة إعدادات V2 وسجل الصرف التاريخي بالكامل
            val restoreRes = container.backupRepository.restoreFromJson(
                jsonContent = payload.jsonContent,
                sourceFileName = payload.suggestedFileName,
                actor = owner
            )
            assertTrue(restoreRes is AppResult.Success)

            val restoredStore = container.storeRepository.getActiveStore()!!
            assertEquals("بقالة النسخ الاحتياطي V2", restoredStore.name)
            assertEquals("/data/user/0/com.example/files/logos/backup_logo.png", restoredStore.logoPath)
            assertEquals("733112233", restoredStore.secondaryPhone)
            assertEquals("backup@grocery.ye", restoredStore.email)
            assertEquals("900000.00", restoredStore.openingCapital.toStorageString())

            val restoredSettings = container.settingsRepository.getSettings(store.storeId)!!
            assertEquals(AppThemeMode.DARK, restoredSettings.themeMode)
            assertEquals("ERP-", restoredSettings.invoicePrefix)
            assertEquals(505L, restoredSettings.invoiceNextNumber)
            assertEquals("رأس فاتورة مخصص", restoredSettings.invoiceHeaderNote)
            assertEquals("تذييل مخصص", restoredSettings.receiptFooterNote)
            assertTrue(restoredSettings.autoPrintInvoice)
            assertFalse(restoredSettings.allowCreditSales)
            assertEquals(15, restoredSettings.lowStockAlertThreshold)
            assertFalse(restoredSettings.allowNegativeStock)
            assertEquals(60, restoredSettings.expiryAlertDaysBefore)
            assertEquals("8.25", restoredSettings.maxCashierDiscountPercent.toPlainString())
            assertTrue(restoredSettings.allowCashierPriceOverride)
            assertTrue(restoredSettings.allowCashierReturns)
            assertFalse(restoredSettings.enableExpiryAlerts)
            assertEquals(14, restoredSettings.debtDueAlertDays)
            assertEquals(2, restoredSettings.backupReminderDays)
            assertEquals(20, restoredSettings.maxLocalBackupsToKeep)

            val restoredCurrencies = container.currencyRepository.getStoreCurrencies(store.storeId)
            assertEquals(4, restoredCurrencies.size)
            assertEquals(
                setOf(Currency.YER_NEW, Currency.SAR, Currency.USD),
                restoredCurrencies.filter { it.isEnabled }.map { it.currency }.toSet()
            )

            val restoredHistory = db.currencyDao().getAllExchangeRateHistoryForStore(store.storeId)
            assertEquals(3, restoredHistory.size)
            val restoredClosedSar = restoredHistory.first { it.rateId == closedSarBefore.rateId }
            val restoredActiveSar = restoredHistory.first { it.rateId == activeSarBefore.rateId }
            assertEquals(0, BigDecimal("430.00").compareTo(restoredClosedSar.rateToBase))
            assertEquals(closedSarBefore.effectiveFrom, restoredClosedSar.effectiveFrom)
            assertEquals(closedSarBefore.effectiveTo, restoredClosedSar.effectiveTo)
            assertEquals(0, BigDecimal("445.50").compareTo(restoredActiveSar.rateToBase))
            assertNull(restoredActiveSar.effectiveTo)
            assertFalse(restoredHistory.any { it.rateToBase.compareTo(BigDecimal("500.00")) == 0 })
        } finally {
            db.close()
        }
    }
}
