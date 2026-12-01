package com.example.data.local.database

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * مشغّلات SQLite الإلزامية لحماية سلامة دفتر المخزون والقيود المحاسبية (Phase 7.0-G):
 * - منع تعديل أو حذف رؤوس الحركات (`stock_movements`) وسطـور الدفتر (`stock_movement_lines`).
 * - التحقق الصارم قبل الإدخال في `stock_movement_lines` من وجود `stock_balances`،
 *   وتطابق `store_id`/`warehouse_id`/`product_id`، وتسلسل `ledger_seq = last_ledger_seq + 1`،
 *   وتطابق لقطة ما قبل الحركة (`qty_before`/`value_before`/`wac_before`)، ومنع المخزون السالب وقاعدة التصفير.
 * - التحقق الصارم قبل الإدخال والتحديث في `stock_balances` لمنع حقن أرصدة وهمية أو التلاعب المباشر دون سطر دفتر.
 * - ضمان وجود مستودع افتراضي واحد فقط لكل متجر (`warehouses.is_default = 1`).
 * - منع حذف أي منتج يملك سطور حركة في الدفتر، ومنع الكمية السالبة في دفعات الصلاحية.
 */
object InventorySchemaTriggers {

    fun applyAll(db: SupportSQLiteDatabase) {
        // 1. ضمان مستودع افتراضي واحد فقط لكل متجر
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_warehouses_single_default_insert`
            BEFORE INSERT ON `warehouses`
            WHEN NEW.`is_default` = 1 AND EXISTS (
                SELECT 1 FROM `warehouses`
                WHERE `store_id` = NEW.`store_id` AND `is_default` = 1
            )
            BEGIN
                SELECT RAISE(ABORT, 'WH_ERR_MULTIPLE_DEFAULT_WAREHOUSE');
            END
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_warehouses_single_default_update`
            BEFORE UPDATE ON `warehouses`
            WHEN NEW.`is_default` = 1 AND EXISTS (
                SELECT 1 FROM `warehouses`
                WHERE `store_id` = NEW.`store_id`
                  AND `is_default` = 1
                  AND `warehouse_id` != NEW.`warehouse_id`
            )
            BEGIN
                SELECT RAISE(ABORT, 'WH_ERR_MULTIPLE_DEFAULT_WAREHOUSE');
            END
            """.trimIndent()
        )

        // 2. منع تعديل أو حذف رؤوس حركات المخزون (Append-Only Header)
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_sm_no_update`
            BEFORE UPDATE ON `stock_movements`
            BEGIN
                SELECT RAISE(ABORT, 'SM_ERR_IMMUTABLE_UPDATE_FORBIDDEN');
            END
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_sm_no_delete`
            BEFORE DELETE ON `stock_movements`
            BEGIN
                SELECT RAISE(ABORT, 'SM_ERR_IMMUTABLE_DELETE_FORBIDDEN');
            END
            """.trimIndent()
        )

        // 3. منع تعديل أو حذف سطور دفتر المخزون (Immutable Ledger Lines)
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_sml_no_update`
            BEFORE UPDATE ON `stock_movement_lines`
            BEGIN
                SELECT RAISE(ABORT, 'SML_ERR_IMMUTABLE_UPDATE_FORBIDDEN');
            END
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_sml_no_delete`
            BEFORE DELETE ON `stock_movement_lines`
            BEGIN
                SELECT RAISE(ABORT, 'SML_ERR_IMMUTABLE_DELETE_FORBIDDEN');
            END
            """.trimIndent()
        )

        // 4. حماية الإدخال في stock_movement_lines (Phase 7.0-G BEFORE INSERT Guard)
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_sml_validate_insert`
            BEFORE INSERT ON `stock_movement_lines`
            BEGIN
                SELECT CASE WHEN NOT EXISTS (
                    SELECT 1 FROM `stock_movements` sm
                    WHERE sm.`movement_id` = NEW.`movement_id`
                      AND sm.`store_id` = NEW.`store_id`
                      AND sm.`warehouse_id` = NEW.`warehouse_id`
                ) THEN RAISE(ABORT, 'SML_ERR_MOVEMENT_SCOPE_MISMATCH') END;

                SELECT CASE WHEN NOT EXISTS (
                    SELECT 1 FROM `warehouses` w
                    WHERE w.`warehouse_id` = NEW.`warehouse_id`
                      AND w.`store_id` = NEW.`store_id`
                ) THEN RAISE(ABORT, 'SML_ERR_WAREHOUSE_STORE_MISMATCH') END;

                SELECT CASE WHEN NOT EXISTS (
                    SELECT 1 FROM `products` p
                    WHERE p.`product_id` = NEW.`product_id`
                      AND p.`store_id` = NEW.`store_id`
                ) THEN RAISE(ABORT, 'SML_ERR_PRODUCT_STORE_MISMATCH') END;

                SELECT CASE WHEN NOT EXISTS (
                    SELECT 1 FROM `units_of_measure` u
                    WHERE u.`unit_id` = NEW.`input_unit_id`
                      AND u.`store_id` = NEW.`store_id`
                ) THEN RAISE(ABORT, 'SML_ERR_UNIT_STORE_MISMATCH') END;

                SELECT CASE WHEN NOT EXISTS (
                    SELECT 1 FROM `stock_balances` sb
                    WHERE sb.`store_id` = NEW.`store_id`
                      AND sb.`warehouse_id` = NEW.`warehouse_id`
                      AND sb.`product_id` = NEW.`product_id`
                ) THEN RAISE(ABORT, 'SML_ERR_MISSING_STOCK_BALANCE') END;

                SELECT CASE WHEN NOT EXISTS (
                    SELECT 1 FROM `stock_balances` sb
                    WHERE sb.`store_id` = NEW.`store_id`
                      AND sb.`warehouse_id` = NEW.`warehouse_id`
                      AND sb.`product_id` = NEW.`product_id`
                      AND NEW.`ledger_seq` = sb.`last_ledger_seq` + 1
                      AND NEW.`qty_before` = sb.`qty_on_hand`
                      AND NEW.`value_before` = sb.`total_cost_value`
                      AND NEW.`wac_before` = sb.`avg_unit_cost`
                ) THEN RAISE(ABORT, 'SML_ERR_LEDGER_SEQ_OR_BEFORE_STATE_MISMATCH') END;

                SELECT CASE WHEN NEW.`direction` NOT IN ('IN', 'OUT')
                    THEN RAISE(ABORT, 'SML_ERR_INVALID_DIRECTION') END;

                SELECT CASE WHEN CAST(NEW.`input_qty` AS REAL) <= 0
                    OR CAST(NEW.`unit_factor_to_base` AS REAL) <= 0
                    THEN RAISE(ABORT, 'SML_ERR_NON_POSITIVE_INPUT_QTY_OR_FACTOR') END;

                SELECT CASE WHEN (NEW.`direction` = 'IN' AND CAST(NEW.`base_qty_delta` AS REAL) <= 0)
                    OR (NEW.`direction` = 'OUT' AND CAST(NEW.`base_qty_delta` AS REAL) >= 0)
                    THEN RAISE(ABORT, 'SML_ERR_DELTA_DIRECTION_MISMATCH') END;

                SELECT CASE WHEN CAST(NEW.`qty_after` AS REAL) < 0
                    OR CAST(NEW.`value_after` AS REAL) < 0
                    OR CAST(NEW.`wac_after` AS REAL) < 0
                    OR CAST(NEW.`unit_cost_base` AS REAL) < 0
                    OR CAST(NEW.`line_total_cost_base` AS REAL) < 0
                    THEN RAISE(ABORT, 'SML_ERR_NEGATIVE_STOCK_OR_COST_FORBIDDEN') END;

                SELECT CASE WHEN CAST(NEW.`qty_after` AS REAL) = 0
                    AND (CAST(NEW.`value_after` AS REAL) != 0 OR CAST(NEW.`wac_after` AS REAL) != 0)
                    THEN RAISE(ABORT, 'SML_ERR_ZERO_QTY_NONZERO_VALUE_FORBIDDEN') END;
            END
            """.trimIndent()
        )

        // 5. حماية جدول الأرصدة stock_balances ضد الحقن الوهمي أو التلاعب دون سطر دفتر أو المخزون السالب
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_sb_validate_insert`
            BEFORE INSERT ON `stock_balances`
            BEGIN
                SELECT CASE WHEN NOT EXISTS (
                    SELECT 1 FROM `warehouses` w
                    WHERE w.`warehouse_id` = NEW.`warehouse_id`
                      AND w.`store_id` = NEW.`store_id`
                ) THEN RAISE(ABORT, 'SB_ERR_WAREHOUSE_STORE_MISMATCH') END;

                SELECT CASE WHEN NOT EXISTS (
                    SELECT 1 FROM `products` p
                    WHERE p.`product_id` = NEW.`product_id`
                      AND p.`store_id` = NEW.`store_id`
                ) THEN RAISE(ABORT, 'SB_ERR_PRODUCT_STORE_MISMATCH') END;

                SELECT CASE WHEN NEW.`last_ledger_seq` != 0
                    OR CAST(NEW.`qty_on_hand` AS REAL) != 0
                    OR CAST(NEW.`total_cost_value` AS REAL) != 0
                    OR CAST(NEW.`avg_unit_cost` AS REAL) != 0
                    THEN RAISE(ABORT, 'SB_ERR_INITIAL_BALANCE_MUST_BE_ZERO') END;
            END
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_sb_validate_update`
            BEFORE UPDATE ON `stock_balances`
            BEGIN
                SELECT CASE WHEN CAST(NEW.`qty_on_hand` AS REAL) < 0
                    OR CAST(NEW.`total_cost_value` AS REAL) < 0
                    OR CAST(NEW.`avg_unit_cost` AS REAL) < 0
                    THEN RAISE(ABORT, 'SB_ERR_NEGATIVE_BALANCE_FORBIDDEN') END;

                SELECT CASE WHEN NEW.`last_ledger_seq` != OLD.`last_ledger_seq` + 1
                    THEN RAISE(ABORT, 'SB_ERR_DIRECT_UPDATE_WITHOUT_LEDGER_SEQ_INCREMENT') END;

                SELECT CASE WHEN NOT EXISTS (
                    SELECT 1 FROM `stock_movement_lines` sml
                    WHERE sml.`store_id` = NEW.`store_id`
                      AND sml.`warehouse_id` = NEW.`warehouse_id`
                      AND sml.`product_id` = NEW.`product_id`
                      AND sml.`ledger_seq` = NEW.`last_ledger_seq`
                      AND sml.`qty_after` = NEW.`qty_on_hand`
                      AND sml.`value_after` = NEW.`total_cost_value`
                      AND sml.`wac_after` = NEW.`avg_unit_cost`
                ) THEN RAISE(ABORT, 'SB_ERR_NO_MATCHING_LEDGER_LINE') END;
            END
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_sb_no_delete_with_history`
            BEFORE DELETE ON `stock_balances`
            WHEN OLD.`last_ledger_seq` > 0
            BEGIN
                SELECT RAISE(ABORT, 'SB_ERR_DELETE_WITH_LEDGER_HISTORY_FORBIDDEN');
            END
            """.trimIndent()
        )

        // 6. منع حذف أي صنف لديه سجل حركات في الدفتر (يُكتفى بالأرشفة)
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_products_no_delete_with_ledger`
            BEFORE DELETE ON `products`
            WHEN EXISTS (
                SELECT 1 FROM `stock_movement_lines` sml
                WHERE sml.`product_id` = OLD.`product_id`
            )
            BEGIN
                SELECT RAISE(ABORT, 'PRD_ERR_DELETE_WITH_LEDGER_FORBIDDEN');
            END
            """.trimIndent()
        )

        // 7. منع الرصيد السالب في دفعات الصلاحية
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_batches_no_negative_insert`
            BEFORE INSERT ON `product_batches`
            WHEN CAST(NEW.`qty_remaining` AS REAL) < 0
            BEGIN
                SELECT RAISE(ABORT, 'BATCH_ERR_NEGATIVE_QTY_FORBIDDEN');
            END
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_batches_no_negative_update`
            BEFORE UPDATE ON `product_batches`
            WHEN CAST(NEW.`qty_remaining` AS REAL) < 0
            BEGIN
                SELECT RAISE(ABORT, 'BATCH_ERR_NEGATIVE_QTY_FORBIDDEN');
            END
            """.trimIndent()
        )

        // 8. قفل تغيير العملة الأساسية على مستوى قاعدة البيانات بعد تسجيل أول حركة مخزون (Phase 7.1-C)
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_stores_lock_base_currency_update`
            BEFORE UPDATE OF `currency_code` ON `stores`
            WHEN NEW.`currency_code` != OLD.`currency_code`
              AND EXISTS (
                  SELECT 1 FROM `stock_movements` sm
                  WHERE sm.`store_id` = OLD.`store_id`
              )
            BEGIN
                SELECT RAISE(ABORT, 'STORE_ERR_BASE_CURRENCY_LOCKED');
            END
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_store_currencies_lock_base_insert`
            BEFORE INSERT ON `store_currencies`
            WHEN EXISTS (
                SELECT 1 FROM `stock_movements` sm
                WHERE sm.`store_id` = NEW.`store_id`
            ) AND (
                (NEW.`is_base_currency` = 1 AND NOT EXISTS (
                    SELECT 1 FROM `stores` s
                    WHERE s.`store_id` = NEW.`store_id`
                      AND s.`currency_code` = NEW.`currency_code`
                ))
                OR
                (NEW.`is_base_currency` = 0 AND EXISTS (
                    SELECT 1 FROM `stores` s
                    WHERE s.`store_id` = NEW.`store_id`
                      AND s.`currency_code` = NEW.`currency_code`
                ))
            )
            BEGIN
                SELECT RAISE(ABORT, 'CURRENCY_ERR_BASE_CURRENCY_LOCKED');
            END
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TRIGGER IF NOT EXISTS `trg_store_currencies_lock_base_update`
            BEFORE UPDATE OF `is_base_currency`, `currency_code` ON `store_currencies`
            WHEN (NEW.`is_base_currency` != OLD.`is_base_currency` OR NEW.`currency_code` != OLD.`currency_code`)
              AND EXISTS (
                  SELECT 1 FROM `stock_movements` sm
                  WHERE sm.`store_id` = OLD.`store_id`
              )
            BEGIN
                SELECT RAISE(ABORT, 'CURRENCY_ERR_BASE_CURRENCY_LOCKED');
            END
            """.trimIndent()
        )
    }

    val ALL_TRIGGER_NAMES: Set<String> = setOf(
        "trg_warehouses_single_default_insert",
        "trg_warehouses_single_default_update",
        "trg_sm_no_update",
        "trg_sm_no_delete",
        "trg_sml_no_update",
        "trg_sml_no_delete",
        "trg_sml_validate_insert",
        "trg_sb_validate_insert",
        "trg_sb_validate_update",
        "trg_sb_no_delete_with_history",
        "trg_products_no_delete_with_ledger",
        "trg_batches_no_negative_insert",
        "trg_batches_no_negative_update",
        "trg_stores_lock_base_currency_update",
        "trg_store_currencies_lock_base_insert",
        "trg_store_currencies_lock_base_update"
    )
}
