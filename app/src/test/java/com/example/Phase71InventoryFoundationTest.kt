package com.example

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.local.database.DatabaseMigrations
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.AuditLogEntity
import com.example.di.AppContainer
import com.example.domain.inventory.WacCalculator
import com.example.domain.model.AppThemeMode
import com.example.domain.model.Currency
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.StockMovementLineInput
import com.example.domain.model.StockMovementType
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.AdditionalUnitConversionInput
import com.example.domain.repository.BarcodeInput
import com.example.domain.repository.CreateProductRequest
import com.example.domain.usecase.CreateUserRequest
import com.example.domain.usecase.StoreInitializationRequest
import com.example.domain.usecase.UpdateStoreAndSettingsRequest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase71InventoryFoundationTest {

    private fun createInMemoryV3Database(context: Context): SmartGroceryDatabase =
        Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()

    private suspend fun setupDefaultStore(
        container: AppContainer,
        currency: Currency = Currency.YER_NEW,
        secondaryCurrencies: Set<Currency> = emptySet(),
        exchangeRateInputs: Map<Currency, String> = emptyMap()
    ): Pair<String, UserAccount> {
        val initRes = container.initializeStoreUseCase(
            StoreInitializationRequest(
                storeName = "بقالة السند المركزية",
                commercialRegistration = "CR-701",
                taxNumber = "TX-701",
                phone = "777100200",
                address = "صنعاء",
                currency = currency,
                enabledSecondaryCurrencies = secondaryCurrencies,
                exchangeRateInputs = exchangeRateInputs,
                openingCapitalInput = "500000.00",
                defaultTaxRateInput = "0.00",
                ownerFullName = "أحمد المالك",
                ownerUsername = "owner_p71",
                ownerPin = "1234"
            )
        )
        assertTrue("Store init failed: $initRes", initRes is AppResult.Success)
        val storeId = (initRes as AppResult.Success).data.storeId
        val owner = container.userRepository.getActiveUser(storeId)!!
        return storeId to owner
    }

    @Test
    fun migration2To3_populatedV2Database_preservesAllSevenV2Tables_seedsWarehouseAndUoms_andActivatesTriggers() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_v2_to_v3_populated_test.db"
        context.deleteDatabase(dbName)

        // 1. بناء قاعدة بيانات SQLite V2 حقيقية وممتلئة بجميع الجداول السبعة لـ V2
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        val rawV2 = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawV2.version = 2
            rawV2.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `stores` (
                    `store_id` TEXT NOT NULL, `name` TEXT NOT NULL, `logo_path` TEXT NOT NULL,
                    `commercial_registration` TEXT NOT NULL, `tax_number` TEXT NOT NULL,
                    `phone` TEXT NOT NULL, `secondary_phone` TEXT NOT NULL, `email` TEXT NOT NULL,
                    `address` TEXT NOT NULL, `currency_code` TEXT NOT NULL, `opening_capital` TEXT NOT NULL,
                    `default_tax_rate_percent` TEXT NOT NULL, `fiscal_year_start_month` INTEGER NOT NULL,
                    `is_active` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`store_id`)
                )
                """.trimIndent()
            )
            rawV2.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `store_currencies` (
                    `store_id` TEXT NOT NULL, `currency_code` TEXT NOT NULL,
                    `is_base_currency` INTEGER NOT NULL, `is_enabled` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`store_id`, `currency_code`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_store_currencies_store_id` ON `store_currencies` (`store_id`)")

            rawV2.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `exchange_rate_history` (
                    `rate_id` TEXT NOT NULL, `store_id` TEXT NOT NULL,
                    `from_currency_code` TEXT NOT NULL, `to_base_currency_code` TEXT NOT NULL,
                    `rate_to_base` TEXT NOT NULL, `effective_from` INTEGER NOT NULL,
                    `effective_to` INTEGER, `created_by_user_id` TEXT NOT NULL,
                    `created_by_name` TEXT NOT NULL, `notes` TEXT NOT NULL, `created_at` INTEGER NOT NULL,
                    PRIMARY KEY(`rate_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_exchange_rate_history_store_id_from_currency_code_effective_from` ON `exchange_rate_history` (`store_id`, `from_currency_code`, `effective_from`)")
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_exchange_rate_history_store_id_effective_to` ON `exchange_rate_history` (`store_id`, `effective_to`)")

            rawV2.execSQL(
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
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_user_accounts_store_id` ON `user_accounts` (`store_id`)")
            rawV2.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_user_accounts_store_id_username` ON `user_accounts` (`store_id`, `username`)")

            rawV2.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `app_settings` (
                    `store_id` TEXT NOT NULL, `theme_mode` TEXT NOT NULL, `backup_reminder_days` INTEGER NOT NULL,
                    `require_pin_on_user_switch` INTEGER NOT NULL, `receipt_footer_note` TEXT NOT NULL,
                    `low_stock_alert_threshold` INTEGER NOT NULL, `invoice_prefix` TEXT NOT NULL,
                    `invoice_next_number` INTEGER NOT NULL, `invoice_header_note` TEXT NOT NULL,
                    `show_logo_on_invoice` INTEGER NOT NULL, `auto_print_invoice` INTEGER NOT NULL,
                    `allow_credit_sales` INTEGER NOT NULL, `allow_negative_stock` INTEGER NOT NULL,
                    `track_expiry_dates` INTEGER NOT NULL, `expiry_alert_days_before` INTEGER NOT NULL,
                    `allow_discounts` INTEGER NOT NULL, `max_cashier_discount_percent` TEXT NOT NULL,
                    `require_manager_approval_above_discount` INTEGER NOT NULL, `allow_cashier_price_override` INTEGER NOT NULL,
                    `allow_cashier_returns` INTEGER NOT NULL, `allow_cashier_view_cost` INTEGER NOT NULL,
                    `enable_low_stock_alerts` INTEGER NOT NULL, `enable_expiry_alerts` INTEGER NOT NULL,
                    `enable_debt_due_alerts` INTEGER NOT NULL, `debt_due_alert_days` INTEGER NOT NULL,
                    `auto_local_backup_enabled` INTEGER NOT NULL, `max_local_backups_to_keep` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`store_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )

            rawV2.execSQL(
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
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_audit_logs_store_id_timestamp` ON `audit_logs` (`store_id`, `timestamp`)")
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_audit_logs_store_id_entity_type` ON `audit_logs` (`store_id`, `entity_type`)")

            rawV2.execSQL(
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
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_backup_records_store_id_created_at` ON `backup_records` (`store_id`, `created_at`)")

            // إدراج بيانات فعلية في الجداول السبعة لـ V2
            rawV2.execSQL(
                """
                INSERT INTO `stores` VALUES (
                    'STR-V2-REAL', 'تموينات البركة V2', '/logos/baraka.png', 'CR-2026', 'TX-2026',
                    '777222333', '733111222', 'baraka@store.ye', 'تعز - شارع جمال',
                    'YER_NEW', '750000.50', '5.00', 1, 1, 1710000000000, 1710000005000
                )
                """.trimIndent()
            )
            rawV2.execSQL("INSERT INTO `store_currencies` VALUES ('STR-V2-REAL', 'YER_NEW', 1, 1, 1710000005000)")
            rawV2.execSQL("INSERT INTO `store_currencies` VALUES ('STR-V2-REAL', 'SAR', 0, 1, 1710000005000)")
            rawV2.execSQL(
                """
                INSERT INTO `exchange_rate_history` VALUES (
                    'FX-V2-1', 'STR-V2-REAL', 'SAR', 'YER_NEW', '425.000000',
                    1710000001000, NULL, 'USR-V2-OWN', 'خالد المالك', 'سعر الافتتاح V2', 1710000001000
                )
                """.trimIndent()
            )
            rawV2.execSQL(
                """
                INSERT INTO `user_accounts` VALUES (
                    'USR-V2-OWN', 'STR-V2-REAL', 'خالد المالك', 'khalid_v2', 'OWNER',
                    'hash_own', 'salt_own', 1, 1, 1710000000100, 1710000004000
                )
                """.trimIndent()
            )
            rawV2.execSQL(
                """
                INSERT INTO `user_accounts` VALUES (
                    'USR-V2-CSH', 'STR-V2-REAL', 'ناصر الكاشير', 'nasser_v2', 'CASHIER',
                    'hash_csh', 'salt_csh', 1, 0, 1710000000200, NULL
                )
                """.trimIndent()
            )
            rawV2.execSQL(
                """
                INSERT INTO `app_settings` VALUES (
                    'STR-V2-REAL', 'LIGHT', 7, 1, 'شكراً لتسوقكم', 12, 'BRK-', 42, 'أهلاً بكم',
                    1, 0, 1, 0, 1, 30, 1, '5.00', 1, 0, 0, 0, 1, 1, 1, 7, 1, 10, 1710000005000
                )
                """.trimIndent()
            )
            rawV2.execSQL(
                """
                INSERT INTO `audit_logs` VALUES (
                    'AUD-V2-1', 'STR-V2-REAL', 'USR-V2-OWN', 'خالد المالك', 'OWNER',
                    'STORE_CREATED', 'STORE', 'STR-V2-REAL', 'تأسيس المتجر في V2',
                    '750000.50', 1710000000500
                )
                """.trimIndent()
            )
            rawV2.execSQL(
                """
                INSERT INTO `backup_records` VALUES (
                    'BKP-V2-1', 'STR-V2-REAL', 'v2_backup.json', 'LOCAL_SNAPSHOT',
                    2, 8, 8192, 'sha256_v2_valid', 'USR-V2-OWN', 'خالد المالك', 1710000004500
                )
                """.trimIndent()
            )
        } finally {
            rawV2.close()
        }

        // 2. فتح القاعدة بـ Room V3 لتنفيذ MIGRATION_2_3 + التحقق من مطابقة Schema V3 الكاملة
        val migratedDb = Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()
        val container = AppContainer(context = context, databaseOverride = migratedDb)

        try {
            // التحقق من بقاء جميع بيانات V2 السبعة دون فقدان
            val store = container.storeRepository.getActiveStore()
            assertNotNull(store)
            assertEquals("STR-V2-REAL", store!!.storeId)
            assertEquals("تموينات البركة V2", store.name)
            assertEquals("750000.50", store.openingCapital.toStorageString())
            assertEquals(Currency.YER_NEW, store.currency)

            val currencies = container.currencyRepository.getStoreCurrencies("STR-V2-REAL")
            assertEquals(2, currencies.size)
            val rates = container.currencyRepository.getActiveExchangeRates("STR-V2-REAL")
            assertEquals(1, rates.size)
            assertEquals(BigDecimal("425.000000"), rates.first().rateToBase)

            val users = container.userRepository.observeUsersByStore("STR-V2-REAL").first()
            assertEquals(2, users.size)
            val settings = container.settingsRepository.getSettings("STR-V2-REAL")
            assertEquals("BRK-", settings!!.invoicePrefix)
            assertEquals(42L, settings.invoiceNextNumber)

            val logs = migratedDb.auditLogDao().getAllLogsForStore("STR-V2-REAL")
            assertEquals(1, logs.size)
            val backups = migratedDb.backupRecordDao().getAllBackupsForStore("STR-V2-REAL")
            assertEquals(1, backups.size)

            // التحقق من تهيئة المستودع الافتراضي ووحدات القياس القياسية تلقائياً في MIGRATION_2_3
            val defaultWh = container.inventoryRepository.getDefaultWarehouse("STR-V2-REAL")
            assertNotNull(defaultWh)
            assertEquals("WH-MAIN-STR-V2-REAL", defaultWh!!.warehouseId)
            assertEquals("MAIN", defaultWh.code)
            assertTrue(defaultWh.isDefault)

            val units = container.inventoryRepository.getUnits("STR-V2-REAL")
            assertEquals(5, units.size)
            assertTrue(units.any { it.code == "PCS" && !it.allowFractionalQty })
            assertTrue(units.any { it.code == "KG" && it.allowFractionalQty })

            // التحقق من وجود جميع المشغلات الحامية في sqlite_master
            val triggers = mutableSetOf<String>()
            migratedDb.openHelper.readableDatabase.query(
                "SELECT name FROM sqlite_master WHERE type = 'trigger'"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    triggers.add(cursor.getString(0))
                }
            }
            assertTrue("Missing trg_sml_validate_insert", "trg_sml_validate_insert" in triggers)
            assertTrue("Missing trg_sml_no_update", "trg_sml_no_update" in triggers)
            assertTrue("Missing trg_sml_no_delete", "trg_sml_no_delete" in triggers)
            assertTrue("Missing trg_sm_no_update", "trg_sm_no_update" in triggers)
            assertTrue("Missing trg_sm_no_delete", "trg_sm_no_delete" in triggers)
            assertTrue("Missing trg_sb_validate_insert", "trg_sb_validate_insert" in triggers)
            assertTrue("Missing trg_sb_validate_update", "trg_sb_validate_update" in triggers)
            assertTrue("Missing trg_products_no_delete_with_ledger", "trg_products_no_delete_with_ledger" in triggers)

            // تجربة إضافة صنف وحركة مخزون على القاعدة المرحّلة ثم الإغلاق وإعادة الفتح للتحقق من الديمومة
            val owner = container.userRepository.getActiveUser("STR-V2-REAL")!!
            val pcsUnit = units.first { it.code == "PCS" }
            val prdRes = container.inventoryRepository.createProduct(
                actor = owner,
                request = CreateProductRequest(
                    storeId = "STR-V2-REAL",
                    sku = "SKU-SUGAR-1",
                    name = "سكر السعيد 1 كجم",
                    baseUnitId = pcsUnit.unitId,
                    defaultSalePrice = BigDecimal("1200.00"),
                    minStockLevel = BigDecimal("5")
                )
            )
            assertTrue(prdRes is AppResult.Success)
            val product = (prdRes as AppResult.Success).data

            val moveRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = "STR-V2-REAL",
                    warehouseId = defaultWh.warehouseId,
                    movementType = StockMovementType.OPENING_BALANCE,
                    referenceType = "OPENING",
                    referenceId = "OPN-001",
                    idempotencyKey = "IDEM-MIG-OPN-001",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = product.productId,
                            inputUnitId = pcsUnit.unitId,
                            inputQty = BigDecimal("10"),
                            inputUnitCostInSourceCurrency = BigDecimal("950.00")
                        )
                    )
                )
            )
            assertTrue("Move failed: $moveRes", moveRes is AppResult.Success)
            migratedDb.close()

            // إعادة فتح القاعدة من القرص والتحقق من حفظ الرصيد والدفتر
            val reopenedDb = Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
                .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
                .addCallback(SmartGroceryDatabase.integrityCallback())
                .allowMainThreadQueries()
                .build()
            try {
                val reopenedContainer = AppContainer(context = context, databaseOverride = reopenedDb)
                val balance = (reopenedContainer.inventoryRepository.getStockBalance(
                    owner,
                    "STR-V2-REAL",
                    defaultWh.warehouseId,
                    product.productId
                ) as AppResult.Success).data
                assertNotNull(balance)
                assertEquals(BigDecimal("10.0000"), balance!!.qtyOnHand)
                assertEquals(BigDecimal("9500.00"), balance.totalCostValue)
                assertEquals(BigDecimal("950.000000"), balance.avgUnitCost)
                assertEquals(1L, balance.lastLedgerSeq)
            } finally {
                reopenedDb.close()
            }
        } finally {
            if (migratedDb.isOpen) migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun wacCalculationAndDeterministicRebuild_handlesFractionalRoundingAndZeroOutWithoutOrphanPennies() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupDefaultStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val units = container.inventoryRepository.getUnits(storeId)
            val pcs = units.first { it.code == "PCS" }
            val ctn = units.first { it.code == "CTN" }

            // 1. سيناريو Phase 7.0-D القياسي: Q=3.0000, V=10.00, WAC=3.333333 ثم بيع وحدة تلو الأخرى حتى التصفير
            val p1 = (container.inventoryRepository.createProduct(
                actor = owner,
                request = CreateProductRequest(
                    storeId = storeId,
                    sku = "SKU-WAC-3X10",
                    name = "صنف اختبار التقريب",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("5.00")
                )
            ) as AppResult.Success).data

            // IN 3 @ total 10.00
            val in1 = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-1",
                    idempotencyKey = "WAC-IN-1",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = p1.productId,
                            inputUnitId = pcs.unitId,
                            inputQty = BigDecimal("3"),
                            explicitLineTotalCostInSourceCurrency = BigDecimal("10.00")
                        )
                    )
                )
            )
            assertTrue(in1 is AppResult.Success)
            var bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, p1.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("3.0000"), bal.qtyOnHand)
            assertEquals(BigDecimal("10.00"), bal.totalCostValue)
            assertEquals(BigDecimal("3.333333"), bal.avgUnitCost)

            // OUT 1 -> cost 3.33, Q=2.0000, V=6.67, WAC=3.335000
            val out1 = (container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-1",
                    idempotencyKey = "WAC-OUT-1",
                    lines = listOf(StockMovementLineInput(p1.productId, pcs.unitId, BigDecimal("1")))
                )
            ) as AppResult.Success).data
            assertTrue(out1.costsIncluded)
            assertEquals(BigDecimal("3.33"), out1.lines.single().lineTotalCostBase)
            bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, p1.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("2.0000"), bal.qtyOnHand)
            assertEquals(BigDecimal("6.67"), bal.totalCostValue)
            assertEquals(BigDecimal("3.335000"), bal.avgUnitCost)

            // OUT 1 -> cost 3.34, Q=1.0000, V=3.33, WAC=3.330000
            val out2 = (container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-2",
                    idempotencyKey = "WAC-OUT-2",
                    lines = listOf(StockMovementLineInput(p1.productId, pcs.unitId, BigDecimal("1")))
                )
            ) as AppResult.Success).data
            assertEquals(BigDecimal("3.34"), out2.lines.single().lineTotalCostBase)

            // OUT 1 (Zero-Out) -> cost 3.33, Q=0.0000, V=0.00, WAC=0.000000
            val out3 = (container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-3",
                    idempotencyKey = "WAC-OUT-3",
                    lines = listOf(StockMovementLineInput(p1.productId, pcs.unitId, BigDecimal("1")))
                )
            ) as AppResult.Success).data
            assertEquals(BigDecimal("3.33"), out3.lines.single().lineTotalCostBase)

            val totalCogs = out1.lines.single().lineTotalCostBase!! +
                out2.lines.single().lineTotalCostBase!! +
                out3.lines.single().lineTotalCostBase!!
            assertEquals(BigDecimal("10.00"), totalCogs)

            bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, p1.productId) as AppResult.Success).data!!
            assertEquals(WacCalculator.ZERO_QTY, bal.qtyOnHand)
            assertEquals(WacCalculator.ZERO_VALUE, bal.totalCostValue)
            assertEquals(WacCalculator.ZERO_WAC, bal.avgUnitCost)
            assertEquals(4L, bal.lastLedgerSeq)

            val recon1 = (container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, p1.productId) as AppResult.Success).data
            assertTrue("Reconciliation issues: ${recon1.discrepancyNotes}", recon1.isConsistent)
            assertEquals(4, recon1.lineCount)

            // 2. سيناريو الوحدات المتعددة (كرتون = 24 حبة) + التحقق من إعادة البناء الحتمي
            val p2 = (container.inventoryRepository.createProduct(
                actor = owner,
                request = CreateProductRequest(
                    storeId = storeId,
                    sku = "SKU-WATER-CTN",
                    name = "ماء شملان",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("35.00"),
                    additionalConversions = listOf(
                        AdditionalUnitConversionInput(
                            unitId = ctn.unitId,
                            factorToBase = BigDecimal("24"),
                            salePrice = BigDecimal("800.00"),
                            isDefaultPurchaseUnit = true
                        )
                    )
                )
            ) as AppResult.Success).data

            // شراء 2 كرتون (48 حبة) بتكلفة 480 للكرتون = 960.00 (WAC = 20.000000)
            assertTrue(
                container.inventoryRepository.postStockMovement(
                    actor = owner,
                    request = PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.PURCHASE_IN,
                        referenceType = "PO",
                        referenceId = "PO-W1",
                        idempotencyKey = "WATER-IN-1",
                        lines = listOf(
                            StockMovementLineInput(p2.productId, ctn.unitId, BigDecimal("2"), BigDecimal("480.00"))
                        )
                    )
                ) is AppResult.Success
            )
            // شراء 12 حبة بسعر 26.00 = 312.00 -> الإجمالي 60 حبة بقيمة 1272.00 -> WAC = 21.200000
            assertTrue(
                container.inventoryRepository.postStockMovement(
                    actor = owner,
                    request = PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.PURCHASE_IN,
                        referenceType = "PO",
                        referenceId = "PO-W2",
                        idempotencyKey = "WATER-IN-2",
                        lines = listOf(
                            StockMovementLineInput(p2.productId, pcs.unitId, BigDecimal("12"), BigDecimal("26.00"))
                        )
                    )
                ) is AppResult.Success
            )
            // بيع 1 كرتون (24 حبة) -> COGS = 24 * 21.20 = 508.80 -> المتبقي 36 حبة بقيمة 763.20
            val saleCtn = (container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-W1",
                    idempotencyKey = "WATER-OUT-1",
                    lines = listOf(StockMovementLineInput(p2.productId, ctn.unitId, BigDecimal("1")))
                )
            ) as AppResult.Success).data

            assertEquals(BigDecimal("508.80"), saleCtn.lines.single().lineTotalCostBase)
            val bal2 = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, p2.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("36.0000"), bal2.qtyOnHand)
            assertEquals(BigDecimal("763.20"), bal2.totalCostValue)
            assertEquals(BigDecimal("21.200000"), bal2.avgUnitCost)

            val recon2 = (container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, p2.productId) as AppResult.Success).data
            assertTrue(recon2.isConsistent)
        } finally {
            db.close()
        }
    }

    @Test
    fun negativeStockProhibition_blocksAllRolesIncludingOwner_andRollsBackMultiLineMovementAtomically() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupDefaultStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val pcs = container.inventoryRepository.getUnits(storeId).first { it.code == "PCS" }

            val pA = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(storeId, sku = "SKU-A", name = "صنف أ", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("100.00"))
            ) as AppResult.Success).data
            val pB = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(storeId, sku = "SKU-B", name = "صنف ب", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("200.00"))
            ) as AppResult.Success).data

            // إدخال رصيد 5 لصنف أ و 2 لصنف ب
            assertTrue(
                container.inventoryRepository.postStockMovement(
                    owner,
                    PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.OPENING_BALANCE,
                        referenceType = "OPN",
                        referenceId = "OPN-AB",
                        idempotencyKey = "IDEM-OPN-AB",
                        lines = listOf(
                            StockMovementLineInput(pA.productId, pcs.unitId, BigDecimal("5"), BigDecimal("50.00")),
                            StockMovementLineInput(pB.productId, pcs.unitId, BigDecimal("2"), BigDecimal("100.00"))
                        )
                    )
                ) is AppResult.Success
            )

            // محاولة صرف سطرين: السطر الأول صالح (3 من أ) والثاني يؤدي لمخزون سالب (5 من ب) بصلاحية المالك OWNER
            val failRes = container.inventoryRepository.postStockMovement(
                owner,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-NEG",
                    idempotencyKey = "IDEM-NEG-ROLLBACK",
                    lines = listOf(
                        StockMovementLineInput(pA.productId, pcs.unitId, BigDecimal("3")),
                        StockMovementLineInput(pB.productId, pcs.unitId, BigDecimal("5"))
                    )
                )
            )
            assertTrue(failRes is AppResult.Error)
            assertEquals(AppErrorCode.INSUFFICIENT_STOCK, (failRes as AppResult.Error).code)

            // التأكد من التراجع الذري الكامل (Rollback) وعدم وجود أي أثر جزئي أو فجوة تسلسل
            val balA = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, pA.productId) as AppResult.Success).data!!
            val balB = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, pB.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("5.0000"), balA.qtyOnHand)
            assertEquals(1L, balA.lastLedgerSeq)
            assertEquals(BigDecimal("2.0000"), balB.qtyOnHand)
            assertEquals(1L, balB.lastLedgerSeq)
            assertNull(db.stockLedgerDao().getMovementByIdempotencyKey(storeId, "IDEM-NEG-ROLLBACK"))
            assertEquals(1, db.stockLedgerDao().countMovementsForStore(storeId))
        } finally {
            db.close()
        }
    }

    @Test
    fun idempotencyKey_replaysIdenticalRequestWithoutDuplicatingStock_andRejectsConflictingPayload() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupDefaultStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val pcs = container.inventoryRepository.getUnits(storeId).first { it.code == "PCS" }

            val p = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(storeId, sku = "SKU-IDEM", name = "زيت طعام", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("1500.00"))
            ) as AppResult.Success).data

            val req = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = wh.warehouseId,
                movementType = StockMovementType.PURCHASE_IN,
                referenceType = "PO",
                referenceId = "PO-55",
                idempotencyKey = "IDEM-PO-55",
                lines = listOf(StockMovementLineInput(p.productId, pcs.unitId, BigDecimal("10"), BigDecimal("1100.00")))
            )

            val first = (container.inventoryRepository.postStockMovement(owner, req) as AppResult.Success).data
            assertFalse(first.wasIdempotentReplay)

            // إعادة إرسال مطابقة تماماً -> إعادة نفس النتيجة دون مضاعفة الكمية
            val replay = (container.inventoryRepository.postStockMovement(owner, req) as AppResult.Success).data
            assertTrue(replay.wasIdempotentReplay)
            assertEquals(first.movement.movementId, replay.movement.movementId)
            val bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, p.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("10.0000"), bal.qtyOnHand)
            assertEquals(1L, bal.lastLedgerSeq)

            // نفس المفتاح مع حمولة مختلفة -> رفض صريح DUPLICATE_RECORD
            val conflictReq = req.copy(
                lines = listOf(StockMovementLineInput(p.productId, pcs.unitId, BigDecimal("20"), BigDecimal("1100.00")))
            )
            val conflict = container.inventoryRepository.postStockMovement(owner, conflictReq)
            assertTrue(conflict is AppResult.Error)
            assertEquals(AppErrorCode.DUPLICATE_RECORD, (conflict as AppResult.Error).code)
            assertEquals(BigDecimal("10.0000"), (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, p.productId) as AppResult.Success).data!!.qtyOnHand)
        } finally {
            db.close()
        }
    }

    @Test
    fun sqliteTriggers_blockLedgerTampering_directBalanceMutation_invalidSeq_andProductDelete() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupDefaultStore(container)
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val pcs = container.inventoryRepository.getUnits(storeId).first { it.code == "PCS" }

            val p = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(storeId, sku = "SKU-TRG", name = "حليب مجفف", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("3500.00"))
            ) as AppResult.Success).data

            val posted = (container.inventoryRepository.postStockMovement(
                owner,
                PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.OPENING_BALANCE,
                    referenceType = "OPN",
                    referenceId = "OPN-TRG",
                    idempotencyKey = "IDEM-TRG-1",
                    lines = listOf(StockMovementLineInput(p.productId, pcs.unitId, BigDecimal("4"), BigDecimal("2500.00")))
                )
            ) as AppResult.Success).data

            val sqlDb = db.openHelper.writableDatabase
            val movementId = posted.movement.movementId
            val lineId = posted.lines.single().lineId

            fun assertTriggerAborts(sql: String, expectedErrorToken: String) {
                try {
                    sqlDb.execSQL(sql)
                    fail("Expected SQLite trigger abort containing '$expectedErrorToken' for SQL: $sql")
                } catch (e: SQLiteException) {
                    assertTrue(
                        "Expected '$expectedErrorToken' in '${e.message}'",
                        e.message.orEmpty().contains(expectedErrorToken)
                    )
                }
            }

            // 1. منع تعديل أو حذف سطور الدفتر
            assertTriggerAborts(
                "UPDATE stock_movement_lines SET qty_after = '999.0000' WHERE line_id = '$lineId'",
                "SML_ERR_IMMUTABLE_UPDATE_FORBIDDEN"
            )
            assertTriggerAborts(
                "DELETE FROM stock_movement_lines WHERE line_id = '$lineId'",
                "SML_ERR_IMMUTABLE_DELETE_FORBIDDEN"
            )

            // 2. منع تعديل أو حذف رأس الحركة
            assertTriggerAborts(
                "UPDATE stock_movements SET notes = 'tampered' WHERE movement_id = '$movementId'",
                "SM_ERR_IMMUTABLE_UPDATE_FORBIDDEN"
            )
            assertTriggerAborts(
                "DELETE FROM stock_movements WHERE movement_id = '$movementId'",
                "SM_ERR_IMMUTABLE_DELETE_FORBIDDEN"
            )

            // 3. منع التلاعب المباشر بـ stock_balances دون سطر دفتر
            assertTriggerAborts(
                "UPDATE stock_balances SET qty_on_hand = '99.0000' WHERE product_id = '${p.productId}'",
                "SB_ERR_DIRECT_UPDATE_WITHOUT_LEDGER_SEQ_INCREMENT"
            )

            // 4. منع إدخال رصيد أولي غير صفري مباشرة في stock_balances
            val p2 = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(storeId, sku = "SKU-TRG2", name = "شاي أحمر", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("500.00"))
            ) as AppResult.Success).data
            assertTriggerAborts(
                """
                INSERT INTO stock_balances VALUES (
                    '$storeId', '${wh.warehouseId}', '${p2.productId}', '50.0000', '5000.00', '100.000000', 0, NULL, 1710000000000
                )
                """.trimIndent(),
                "SB_ERR_INITIAL_BALANCE_MUST_BE_ZERO"
            )

            // 5. منع إدخال سطر دفتر بتسلسل خاطئ (ledger_seq = 5 بدلاً من 2)
            assertTriggerAborts(
                """
                INSERT INTO stock_movement_lines VALUES (
                    'SML-BAD-SEQ', '$movementId', '$storeId', '${wh.warehouseId}', '${p.productId}', 5,
                    'IN', '${pcs.unitId}', '1.0000', '1.0000', '1.0000', '2500.000000', '2500.00',
                    '4.0000', '5.0000', '10000.00', '12500.00', '2500.000000', '2500.000000',
                    NULL, NULL, 1710000000000
                )
                """.trimIndent(),
                "SML_ERR_LEDGER_SEQ_OR_BEFORE_STATE_MISMATCH"
            )

            // 6. منع إدخال سطر دفتر بكمية بعدية سالبة
            assertTriggerAborts(
                """
                INSERT INTO stock_movement_lines VALUES (
                    'SML-BAD-NEG', '$movementId', '$storeId', '${wh.warehouseId}', '${p.productId}', 2,
                    'OUT', '${pcs.unitId}', '5.0000', '1.0000', '-5.0000', '2500.000000', '12500.00',
                    '4.0000', '-1.0000', '10000.00', '0.00', '2500.000000', '0.000000',
                    NULL, NULL, 1710000000000
                )
                """.trimIndent(),
                "SML_ERR_NEGATIVE_STOCK_OR_COST_FORBIDDEN"
            )

            // 7. منع حذف صنف لديه سجل حركات في الدفتر
            assertTriggerAborts(
                "DELETE FROM products WHERE product_id = '${p.productId}'",
                "PRD_ERR_DELETE_WITH_LEDGER_FORBIDDEN"
            )

            // 8. منع إنشاء مستودع افتراضي ثانٍ لنفس المتجر
            assertTriggerAborts(
                """
                INSERT INTO warehouses VALUES (
                    'WH-DUP-DEF', '$storeId', 'MAIN2', 'مستودع افتراضي ثانٍ', 1, 1, 1710000000000, 1710000000000
                )
                """.trimIndent(),
                "WH_ERR_MULTIPLE_DEFAULT_WAREHOUSE"
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun baseCurrencyLock_andAuditLogInsertAllAbort_andCashierCostProhibition() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupDefaultStore(container, currency = Currency.YER_NEW)
            val store0 = container.storeRepository.getActiveStore()!!

            // 1. قبل أول حركة مخزون: يُسمح بتغيير العملة الأساسية ذرياً
            val changeBeforeRes = container.updateStoreAndSettingsUseCase(
                existingStore = store0,
                actor = owner,
                request = UpdateStoreAndSettingsRequest(
                    storeName = store0.name,
                    commercialRegistration = store0.commercialRegistration,
                    taxNumber = store0.taxNumber,
                    phone = store0.phone,
                    address = store0.address,
                    currency = Currency.SAR,
                    openingCapitalInput = "500000.00",
                    defaultTaxRateInput = "0.00",
                    themeMode = AppThemeMode.LIGHT,
                    receiptFooterNote = "شكراً",
                    lowStockAlertThreshold = 5,
                    requirePinOnUserSwitch = true,
                    backupReminderDays = 7
                )
            )
            assertTrue("Expected currency change before first movement to succeed: $changeBeforeRes", changeBeforeRes is AppResult.Success)
            val storeAfterSar = container.storeRepository.getActiveStore()!!
            assertEquals(Currency.SAR, storeAfterSar.currency)

            // 2. تسجيل أول حركة مخزون
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val pcs = container.inventoryRepository.getUnits(storeId).first { it.code == "PCS" }
            val prd = (container.inventoryRepository.createProduct(
                owner,
                CreateProductRequest(storeId, sku = "SKU-LOCK", name = "أرز بسمتي", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("45.00"))
            ) as AppResult.Success).data

            assertTrue(
                container.inventoryRepository.postStockMovement(
                    owner,
                    PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.OPENING_BALANCE,
                        referenceType = "OPN",
                        referenceId = "OPN-LOCK",
                        idempotencyKey = "IDEM-LOCK-1",
                        lines = listOf(StockMovementLineInput(prd.productId, pcs.unitId, BigDecimal("10"), BigDecimal("30.00")))
                    )
                ) is AppResult.Success
            )

            // 3. بعد أول حركة مخزون: يُمنع تغيير العملة الأساسية منعاً قاطعاً (CURRENCY_LOCKED)
            val changeAfterRes = container.updateStoreAndSettingsUseCase(
                existingStore = storeAfterSar,
                actor = owner,
                request = UpdateStoreAndSettingsRequest(
                    storeName = "اسم لن يُحفظ بسبب التراجع الذري",
                    commercialRegistration = storeAfterSar.commercialRegistration,
                    taxNumber = storeAfterSar.taxNumber,
                    phone = storeAfterSar.phone,
                    address = storeAfterSar.address,
                    currency = Currency.USD,
                    openingCapitalInput = "500000.00",
                    defaultTaxRateInput = "0.00",
                    themeMode = AppThemeMode.DARK,
                    receiptFooterNote = "لن يُحفظ",
                    lowStockAlertThreshold = 99,
                    requirePinOnUserSwitch = true,
                    backupReminderDays = 7
                )
            )
            assertTrue(changeAfterRes is AppResult.Error)
            assertEquals(AppErrorCode.CURRENCY_LOCKED, (changeAfterRes as AppResult.Error).code)
            // التأكد من ذرية التراجع: لا اسم المتجر ولا العملة ولا الإعدادات تغيرت
            val storeUnchanged = container.storeRepository.getActiveStore()!!
            assertEquals(Currency.SAR, storeUnchanged.currency)
            assertEquals(storeAfterSar.name, storeUnchanged.name)
            assertEquals(5, container.settingsRepository.getSettings(storeId)!!.lowStockAlertThreshold)

            // 4. التحقق من إصلاح AuditLogDao.insertAll (OnConflictStrategy.ABORT)
            val existingLog = db.auditLogDao().getAllLogsForStore(storeId).first()
            try {
                db.auditLogDao().insertAll(
                    listOf(
                        AuditLogEntity(
                            logId = existingLog.logId,
                            storeId = storeId,
                            actorUserId = owner.userId,
                            actorName = owner.fullName,
                            actorRole = owner.role.name,
                            action = existingLog.action,
                            entityType = existingLog.entityType,
                            entityId = existingLog.entityId,
                            summary = "محاولة استبدال غير شرعية",
                            financialAmount = null,
                            timestamp = existingLog.timestamp
                        )
                    )
                )
                fail("Expected SQLiteConstraintException when batch-inserting duplicate audit log_id")
            } catch (_: SQLiteConstraintException) {
                // متوقع ومؤكد
            }

            // 5. التحقق من منع الكاشير منعاً تاماً من رؤية تكاليف الشراء والربح وهامش الربح
            val cashierRes = container.manageUsersUseCase.createUser(
                storeId = storeId,
                actor = owner,
                request = CreateUserRequest(
                    fullName = "سعيد الكاشير",
                    username = "saeed_cashier",
                    role = UserRole.CASHIER,
                    pin = "4321"
                )
            )
            assertTrue(cashierRes is AppResult.Success)
            val cashier = (cashierRes as AppResult.Success).data

            val cashierView = (container.inventoryRepository.getProductValuationForActor(
                actor = cashier,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = prd.productId
            ) as AppResult.Success).data
            assertEquals(BigDecimal("10.0000"), cashierView.qtyOnHand)
            assertEquals(BigDecimal("45.00"), cashierView.product.defaultSalePrice)
            assertNull(cashierView.avgUnitCost)
            assertNull(cashierView.totalCostValue)
            assertNull(cashierView.estimatedUnitProfit)
            assertNull(cashierView.estimatedMarginPercent)

            val ownerView = (container.inventoryRepository.getProductValuationForActor(
                actor = owner,
                storeId = storeId,
                warehouseId = wh.warehouseId,
                productId = prd.productId
            ) as AppResult.Success).data
            assertEquals(BigDecimal("30.000000"), ownerView.avgUnitCost)
            assertEquals(BigDecimal("300.00"), ownerView.totalCostValue)
            assertEquals(BigDecimal("15.00"), ownerView.estimatedUnitProfit)
            assertEquals(BigDecimal("33.33"), ownerView.estimatedMarginPercent)
        } finally {
            db.close()
        }
    }

    @Test
    fun multiCurrencyInbound_barcodes_andExpiryBatches_workDeterministicallyWithConstraints() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupDefaultStore(
                container = container,
                currency = Currency.YER_NEW,
                secondaryCurrencies = setOf(Currency.SAR),
                exchangeRateInputs = mapOf(Currency.SAR to "425.00")
            )
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val pcs = container.inventoryRepository.getUnits(storeId).first { it.code == "PCS" }

            // إنشاء صنف يتتبع الصلاحية وله باركود
            val prodRes = container.inventoryRepository.createProduct(
                actor = owner,
                request = CreateProductRequest(
                    storeId = storeId,
                    sku = "SKU-MILK-EXP",
                    name = "حليب طازج 1 لتر",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("1800.00"),
                    trackExpiry = true,
                    barcodes = listOf(BarcodeInput(unitId = pcs.unitId, barcode = "6291001234567", isPrimary = true))
                )
            )
            assertTrue(prodRes is AppResult.Success)
            val prod = (prodRes as AppResult.Success).data

            // البحث بالباركود
            val found = container.inventoryRepository.findProductByBarcode(storeId, "6291001234567")
            assertNotNull(found)
            assertEquals(prod.productId, found!!.first.productId)

            // رفض باركود مكرر داخل نفس المتجر
            val dupBarcodeRes = container.inventoryRepository.createProduct(
                actor = owner,
                request = CreateProductRequest(
                    storeId = storeId,
                    sku = "SKU-MILK-DUP",
                    name = "منتج آخر",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("1000.00"),
                    barcodes = listOf(BarcodeInput(unitId = pcs.unitId, barcode = "6291001234567", isPrimary = true))
                )
            )
            assertTrue(dupBarcodeRes is AppResult.Error)
            assertEquals(AppErrorCode.DUPLICATE_RECORD, (dupBarcodeRes as AppResult.Error).code)

            // توريد بعملة فرعية (SAR @ 425) مع دفعة صلاحية: 10 حبات × 3.00 SAR = 30.00 SAR = 12750.00 YER_NEW
            val expiryDay = 20800L
            val purchaseSar = (container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-SAR-1",
                    idempotencyKey = "IDEM-SAR-1",
                    sourceCurrency = Currency.SAR,
                    lines = listOf(
                        StockMovementLineInput(
                            productId = prod.productId,
                            inputUnitId = pcs.unitId,
                            inputQty = BigDecimal("10"),
                            inputUnitCostInSourceCurrency = BigDecimal("3.00"),
                            batchNumber = "LOT-A1",
                            expiryDateEpochDay = expiryDay
                        )
                    )
                )
            ) as AppResult.Success).data

            assertEquals("YER_NEW", purchaseSar.movement.currencyCode)
            assertEquals("SAR", purchaseSar.movement.sourceCurrencyCode)
            assertNotNull(purchaseSar.movement.exchangeRateId)
            assertEquals(BigDecimal("425.000000"), purchaseSar.movement.exchangeRateToBase)
            assertEquals(BigDecimal("12750.00"), purchaseSar.movement.totalCostValue)

            val bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, prod.productId) as AppResult.Success).data!!
            assertEquals(BigDecimal("10.0000"), bal.qtyOnHand)
            assertEquals(BigDecimal("12750.00"), bal.totalCostValue)
            assertEquals(BigDecimal("1275.000000"), bal.avgUnitCost)

            val batches = container.inventoryRepository.observeBatchesForProduct(storeId, wh.warehouseId, prod.productId).first()
            assertEquals(1, batches.size)
            assertEquals("LOT-A1", batches.first().batchNumber)
            assertEquals(BigDecimal("10.0000"), batches.first().qtyRemaining)
        } finally {
            db.close()
        }
    }
}
