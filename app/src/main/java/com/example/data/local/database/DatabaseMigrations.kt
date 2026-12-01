package com.example.data.local.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * سجل الترحيلات الآمنة لقاعدة البيانات دون فقدان بيانات.
 * لا يُستخدم fallbackToDestructiveMigration أبداً لحماية سجلات المتجر المحاسبية.
 */
object DatabaseMigrations {
    const val CURRENT_VERSION = 3

    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // 1. توسعة جدول المتجر (الشعار وبيانات التواصل الإضافية)
            db.execSQL("ALTER TABLE `stores` ADD COLUMN `logo_path` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `stores` ADD COLUMN `secondary_phone` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `stores` ADD COLUMN `email` TEXT NOT NULL DEFAULT ''")

            // ترحيل رمز العملة القديم YER إن وجد إلى YER_NEW بصورة صريحة
            db.execSQL("UPDATE `stores` SET `currency_code` = 'YER_NEW' WHERE `currency_code` = 'YER'")

            // 2. توسعة جدول إعدادات النظام (الفواتير، المخزون، الخصومات، الصلاحيات، التنبيهات، النسخ الاحتياطي)
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `invoice_prefix` TEXT NOT NULL DEFAULT 'INV-'")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `invoice_next_number` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `invoice_header_note` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `show_logo_on_invoice` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `auto_print_invoice` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `allow_credit_sales` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `allow_negative_stock` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `track_expiry_dates` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `expiry_alert_days_before` INTEGER NOT NULL DEFAULT 30")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `allow_discounts` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `max_cashier_discount_percent` TEXT NOT NULL DEFAULT '5.00'")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `require_manager_approval_above_discount` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `allow_cashier_price_override` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `allow_cashier_returns` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `allow_cashier_view_cost` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `enable_low_stock_alerts` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `enable_expiry_alerts` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `enable_debt_due_alerts` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `debt_due_alert_days` INTEGER NOT NULL DEFAULT 7")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `auto_local_backup_enabled` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `max_local_backups_to_keep` INTEGER NOT NULL DEFAULT 10")

            // 3. جدول عملات المتجر المفعّلة (الأساسية والإضافية)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `store_currencies` (
                    `store_id` TEXT NOT NULL,
                    `currency_code` TEXT NOT NULL,
                    `is_base_currency` INTEGER NOT NULL,
                    `is_enabled` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`store_id`, `currency_code`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_store_currencies_store_id` ON `store_currencies` (`store_id`)"
            )

            // تهيئة سجل العملة الأساسية لكل متجر قائم دون فرض عملات إضافية أو أسعار صرف ثابتة
            db.execSQL(
                """
                INSERT OR IGNORE INTO `store_currencies` (`store_id`, `currency_code`, `is_base_currency`, `is_enabled`, `updated_at`)
                SELECT `store_id`, `currency_code`, 1, 1, `updated_at` FROM `stores`
                """.trimIndent()
            )

            // 4. جدول سجل أسعار الصرف التاريخي غير القابل للتعديل (Append-Only Versioned Rates)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `exchange_rate_history` (
                    `rate_id` TEXT NOT NULL,
                    `store_id` TEXT NOT NULL,
                    `from_currency_code` TEXT NOT NULL,
                    `to_base_currency_code` TEXT NOT NULL,
                    `rate_to_base` TEXT NOT NULL,
                    `effective_from` INTEGER NOT NULL,
                    `effective_to` INTEGER,
                    `created_by_user_id` TEXT NOT NULL,
                    `created_by_name` TEXT NOT NULL,
                    `notes` TEXT NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    PRIMARY KEY(`rate_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_exchange_rate_history_store_id_from_currency_code_effective_from` ON `exchange_rate_history` (`store_id`, `from_currency_code`, `effective_from`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_exchange_rate_history_store_id_effective_to` ON `exchange_rate_history` (`store_id`, `effective_to`)"
            )
        }
    }

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // 1. جدول المستودعات (warehouses)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `warehouses` (
                    `warehouse_id` TEXT NOT NULL,
                    `store_id` TEXT NOT NULL,
                    `code` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `is_default` INTEGER NOT NULL,
                    `is_active` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`warehouse_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_warehouses_store_id` ON `warehouses` (`store_id`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_warehouses_store_id_code` ON `warehouses` (`store_id`, `code`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_warehouses_store_id_name` ON `warehouses` (`store_id`, `name`)")

            // 2. جدول تصنيفات المنتجات (product_categories)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `product_categories` (
                    `category_id` TEXT NOT NULL,
                    `store_id` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `description` TEXT NOT NULL,
                    `parent_category_id` TEXT,
                    `sort_order` INTEGER NOT NULL,
                    `is_active` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`category_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`parent_category_id`) REFERENCES `product_categories`(`category_id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_categories_store_id` ON `product_categories` (`store_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_categories_parent_category_id` ON `product_categories` (`parent_category_id`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_product_categories_store_id_name` ON `product_categories` (`store_id`, `name`)")

            // 3. جدول وحدات القياس (units_of_measure)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `units_of_measure` (
                    `unit_id` TEXT NOT NULL,
                    `store_id` TEXT NOT NULL,
                    `code` TEXT NOT NULL,
                    `name_ar` TEXT NOT NULL,
                    `allow_fractional_qty` INTEGER NOT NULL,
                    `is_active` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`unit_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_units_of_measure_store_id` ON `units_of_measure` (`store_id`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_units_of_measure_store_id_code` ON `units_of_measure` (`store_id`, `code`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_units_of_measure_store_id_name_ar` ON `units_of_measure` (`store_id`, `name_ar`)")

            // 4. جدول الأصناف الرئيسي (products)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `products` (
                    `product_id` TEXT NOT NULL,
                    `store_id` TEXT NOT NULL,
                    `category_id` TEXT,
                    `sku` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `description` TEXT NOT NULL,
                    `base_unit_id` TEXT NOT NULL,
                    `default_sale_price` TEXT NOT NULL,
                    `tax_rate_percent` TEXT,
                    `min_stock_level` TEXT NOT NULL,
                    `track_expiry` INTEGER NOT NULL,
                    `allow_fractional_qty` INTEGER NOT NULL,
                    `is_active` INTEGER NOT NULL,
                    `is_archived` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`product_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`category_id`) REFERENCES `product_categories`(`category_id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`base_unit_id`) REFERENCES `units_of_measure`(`unit_id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_store_id` ON `products` (`store_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_category_id` ON `products` (`category_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_base_unit_id` ON `products` (`base_unit_id`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_products_store_id_sku` ON `products` (`store_id`, `sku`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_store_id_name` ON `products` (`store_id`, `name`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_store_id_is_active_is_archived` ON `products` (`store_id`, `is_active`, `is_archived`)")

            // 5. جدول تحويلات الوحدات للصنف (product_unit_conversions)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `product_unit_conversions` (
                    `conversion_id` TEXT NOT NULL,
                    `store_id` TEXT NOT NULL,
                    `product_id` TEXT NOT NULL,
                    `unit_id` TEXT NOT NULL,
                    `factor_to_base` TEXT NOT NULL,
                    `is_base_unit` INTEGER NOT NULL,
                    `sale_price` TEXT NOT NULL,
                    `is_default_purchase_unit` INTEGER NOT NULL,
                    `is_default_sale_unit` INTEGER NOT NULL,
                    `is_active` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`conversion_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`product_id`) REFERENCES `products`(`product_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`unit_id`) REFERENCES `units_of_measure`(`unit_id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_unit_conversions_store_id` ON `product_unit_conversions` (`store_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_unit_conversions_product_id` ON `product_unit_conversions` (`product_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_unit_conversions_unit_id` ON `product_unit_conversions` (`unit_id`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_product_unit_conversions_store_id_product_id_unit_id` ON `product_unit_conversions` (`store_id`, `product_id`, `unit_id`)")

            // 6. جدول الباركودات (product_barcodes)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `product_barcodes` (
                    `barcode_id` TEXT NOT NULL,
                    `store_id` TEXT NOT NULL,
                    `product_id` TEXT NOT NULL,
                    `unit_id` TEXT NOT NULL,
                    `barcode` TEXT NOT NULL,
                    `is_primary` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    PRIMARY KEY(`barcode_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`product_id`) REFERENCES `products`(`product_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`unit_id`) REFERENCES `units_of_measure`(`unit_id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_barcodes_store_id` ON `product_barcodes` (`store_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_barcodes_product_id` ON `product_barcodes` (`product_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_barcodes_unit_id` ON `product_barcodes` (`unit_id`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_product_barcodes_store_id_barcode` ON `product_barcodes` (`store_id`, `barcode`)")

            // 7. جدول أرصدة المخزون وتقييم WAC (stock_balances)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `stock_balances` (
                    `store_id` TEXT NOT NULL,
                    `warehouse_id` TEXT NOT NULL,
                    `product_id` TEXT NOT NULL,
                    `qty_on_hand` TEXT NOT NULL,
                    `total_cost_value` TEXT NOT NULL,
                    `avg_unit_cost` TEXT NOT NULL,
                    `last_ledger_seq` INTEGER NOT NULL,
                    `last_movement_at` INTEGER,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`store_id`, `warehouse_id`, `product_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`warehouse_id`) REFERENCES `warehouses`(`warehouse_id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`product_id`) REFERENCES `products`(`product_id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_balances_store_id` ON `stock_balances` (`store_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_balances_warehouse_id` ON `stock_balances` (`warehouse_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_balances_product_id` ON `stock_balances` (`product_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_balances_store_id_product_id` ON `stock_balances` (`store_id`, `product_id`)")

            // 8. جدول رؤوس حركات المخزون (stock_movements)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `stock_movements` (
                    `movement_id` TEXT NOT NULL,
                    `store_id` TEXT NOT NULL,
                    `warehouse_id` TEXT NOT NULL,
                    `movement_type` TEXT NOT NULL,
                    `reference_type` TEXT NOT NULL,
                    `reference_id` TEXT NOT NULL,
                    `idempotency_key` TEXT NOT NULL,
                    `request_hash` TEXT NOT NULL,
                    `currency_code` TEXT NOT NULL,
                    `source_currency_code` TEXT NOT NULL,
                    `exchange_rate_id` TEXT,
                    `exchange_rate_to_base` TEXT NOT NULL,
                    `total_cost_value` TEXT NOT NULL,
                    `notes` TEXT NOT NULL,
                    `created_by_user_id` TEXT NOT NULL,
                    `created_by_name` TEXT NOT NULL,
                    `movement_timestamp` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    PRIMARY KEY(`movement_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`warehouse_id`) REFERENCES `warehouses`(`warehouse_id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_movements_store_id` ON `stock_movements` (`store_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_movements_warehouse_id` ON `stock_movements` (`warehouse_id`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_stock_movements_store_id_idempotency_key` ON `stock_movements` (`store_id`, `idempotency_key`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_movements_store_id_movement_timestamp` ON `stock_movements` (`store_id`, `movement_timestamp`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_movements_store_id_reference_type_reference_id` ON `stock_movements` (`store_id`, `reference_type`, `reference_id`)")

            // 9. جدول دفتر المخزون التفصيلي غير القابل للتعديل (stock_movement_lines)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `stock_movement_lines` (
                    `line_id` TEXT NOT NULL,
                    `movement_id` TEXT NOT NULL,
                    `store_id` TEXT NOT NULL,
                    `warehouse_id` TEXT NOT NULL,
                    `product_id` TEXT NOT NULL,
                    `ledger_seq` INTEGER NOT NULL,
                    `direction` TEXT NOT NULL,
                    `input_unit_id` TEXT NOT NULL,
                    `input_qty` TEXT NOT NULL,
                    `unit_factor_to_base` TEXT NOT NULL,
                    `base_qty_delta` TEXT NOT NULL,
                    `unit_cost_base` TEXT NOT NULL,
                    `line_total_cost_base` TEXT NOT NULL,
                    `qty_before` TEXT NOT NULL,
                    `qty_after` TEXT NOT NULL,
                    `value_before` TEXT NOT NULL,
                    `value_after` TEXT NOT NULL,
                    `wac_before` TEXT NOT NULL,
                    `wac_after` TEXT NOT NULL,
                    `batch_number` TEXT,
                    `expiry_date_epoch_day` INTEGER,
                    `created_at` INTEGER NOT NULL,
                    PRIMARY KEY(`line_id`),
                    FOREIGN KEY(`movement_id`) REFERENCES `stock_movements`(`movement_id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`warehouse_id`) REFERENCES `warehouses`(`warehouse_id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`product_id`) REFERENCES `products`(`product_id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`input_unit_id`) REFERENCES `units_of_measure`(`unit_id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_movement_lines_movement_id` ON `stock_movement_lines` (`movement_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_movement_lines_store_id` ON `stock_movement_lines` (`store_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_movement_lines_warehouse_id` ON `stock_movement_lines` (`warehouse_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_movement_lines_product_id` ON `stock_movement_lines` (`product_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_movement_lines_input_unit_id` ON `stock_movement_lines` (`input_unit_id`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_stock_movement_lines_store_id_warehouse_id_product_id_ledger_seq` ON `stock_movement_lines` (`store_id`, `warehouse_id`, `product_id`, `ledger_seq`)")

            // 10. جدول دفعات الصلاحية (product_batches)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `product_batches` (
                    `batch_id` TEXT NOT NULL,
                    `store_id` TEXT NOT NULL,
                    `warehouse_id` TEXT NOT NULL,
                    `product_id` TEXT NOT NULL,
                    `batch_number` TEXT NOT NULL,
                    `expiry_date_epoch_day` INTEGER NOT NULL,
                    `qty_remaining` TEXT NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`batch_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`warehouse_id`) REFERENCES `warehouses`(`warehouse_id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(`product_id`) REFERENCES `products`(`product_id`) ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_batches_store_id` ON `product_batches` (`store_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_batches_warehouse_id` ON `product_batches` (`warehouse_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_batches_product_id` ON `product_batches` (`product_id`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_product_batches_store_id_warehouse_id_product_id_batch_number_expiry_date_epoch_day` ON `product_batches` (`store_id`, `warehouse_id`, `product_id`, `batch_number`, `expiry_date_epoch_day`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_product_batches_store_id_expiry_date_epoch_day` ON `product_batches` (`store_id`, `expiry_date_epoch_day`)")

            // 11. تهيئة المستودع الرئيسي الافتراضي لكل متجر قائم في V2 دون فقدان أي بيانات سابقة
            db.execSQL(
                """
                INSERT OR IGNORE INTO `warehouses` (`warehouse_id`, `store_id`, `code`, `name`, `is_default`, `is_active`, `created_at`, `updated_at`)
                SELECT 'WH-MAIN-' || `store_id`, `store_id`, 'MAIN', 'المستودع الرئيسي', 1, 1, `created_at`, `updated_at`
                FROM `stores`
                """.trimIndent()
            )

            // 12. تهيئة وحدات القياس الأساسية القياسية لكل متجر قائم في V2
            db.execSQL(
                """
                INSERT OR IGNORE INTO `units_of_measure` (`unit_id`, `store_id`, `code`, `name_ar`, `allow_fractional_qty`, `is_active`, `created_at`, `updated_at`)
                SELECT 'UOM-PCS-' || `store_id`, `store_id`, 'PCS', 'حبة', 0, 1, `created_at`, `updated_at` FROM `stores`
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT OR IGNORE INTO `units_of_measure` (`unit_id`, `store_id`, `code`, `name_ar`, `allow_fractional_qty`, `is_active`, `created_at`, `updated_at`)
                SELECT 'UOM-PACK-' || `store_id`, `store_id`, 'PACK', 'باكت', 0, 1, `created_at`, `updated_at` FROM `stores`
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT OR IGNORE INTO `units_of_measure` (`unit_id`, `store_id`, `code`, `name_ar`, `allow_fractional_qty`, `is_active`, `created_at`, `updated_at`)
                SELECT 'UOM-CTN-' || `store_id`, `store_id`, 'CTN', 'كرتون', 0, 1, `created_at`, `updated_at` FROM `stores`
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT OR IGNORE INTO `units_of_measure` (`unit_id`, `store_id`, `code`, `name_ar`, `allow_fractional_qty`, `is_active`, `created_at`, `updated_at`)
                SELECT 'UOM-KG-' || `store_id`, `store_id`, 'KG', 'كيلو', 1, 1, `created_at`, `updated_at` FROM `stores`
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT OR IGNORE INTO `units_of_measure` (`unit_id`, `store_id`, `code`, `name_ar`, `allow_fractional_qty`, `is_active`, `created_at`, `updated_at`)
                SELECT 'UOM-LTR-' || `store_id`, `store_id`, 'LTR', 'لتر', 1, 1, `created_at`, `updated_at` FROM `stores`
                """.trimIndent()
            )

            // 13. تثبيت جميع مشغّلات حماية دفتر المخزون ومنع المخزون السالب (Phase 7.0-G)
            InventorySchemaTriggers.applyAll(db)
        }
    }

    val ALL_MIGRATIONS: Array<Migration> = arrayOf(
        MIGRATION_1_2,
        MIGRATION_2_3
    )
}
