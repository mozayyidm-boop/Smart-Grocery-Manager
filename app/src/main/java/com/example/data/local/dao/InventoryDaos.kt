package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.local.entity.ProductBarcodeEntity
import com.example.data.local.entity.ProductBatchEntity
import com.example.data.local.entity.ProductCategoryEntity
import com.example.data.local.entity.ProductEntity
import com.example.data.local.entity.ProductUnitConversionEntity
import com.example.data.local.entity.StockBalanceEntity
import com.example.data.local.entity.StockMovementEntity
import com.example.data.local.entity.StockMovementLineEntity
import com.example.data.local.entity.UnitOfMeasureEntity
import com.example.data.local.entity.WarehouseEntity
import kotlinx.coroutines.flow.Flow
import java.math.BigDecimal

@Dao
interface WarehouseDao {
    @Query("SELECT * FROM warehouses WHERE store_id = :storeId ORDER BY is_default DESC, name ASC")
    fun observeWarehouses(storeId: String): Flow<List<WarehouseEntity>>

    @Query("SELECT * FROM warehouses WHERE store_id = :storeId ORDER BY is_default DESC, name ASC")
    suspend fun getWarehouses(storeId: String): List<WarehouseEntity>

    @Query("SELECT * FROM warehouses WHERE store_id = :storeId AND is_default = 1 LIMIT 1")
    suspend fun getDefaultWarehouse(storeId: String): WarehouseEntity?

    @Query("SELECT * FROM warehouses WHERE warehouse_id = :warehouseId AND store_id = :storeId LIMIT 1")
    suspend fun getWarehouseById(storeId: String, warehouseId: String): WarehouseEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertWarehouse(warehouse: WarehouseEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertWarehouseIfMissing(warehouse: WarehouseEntity)
}

@Dao
interface ProductCategoryDao {
    @Query("SELECT * FROM product_categories WHERE store_id = :storeId ORDER BY sort_order ASC, name ASC")
    fun observeCategories(storeId: String): Flow<List<ProductCategoryEntity>>

    @Query("SELECT * FROM product_categories WHERE store_id = :storeId ORDER BY sort_order ASC, name ASC")
    suspend fun getCategories(storeId: String): List<ProductCategoryEntity>

    @Query("SELECT * FROM product_categories WHERE category_id = :categoryId AND store_id = :storeId LIMIT 1")
    suspend fun getCategoryById(storeId: String, categoryId: String): ProductCategoryEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCategory(category: ProductCategoryEntity)

    @Update
    suspend fun updateCategory(category: ProductCategoryEntity)
}

@Dao
interface UnitOfMeasureDao {
    @Query("SELECT * FROM units_of_measure WHERE store_id = :storeId ORDER BY code ASC")
    fun observeUnits(storeId: String): Flow<List<UnitOfMeasureEntity>>

    @Query("SELECT * FROM units_of_measure WHERE store_id = :storeId ORDER BY code ASC")
    suspend fun getUnits(storeId: String): List<UnitOfMeasureEntity>

    @Query("SELECT * FROM units_of_measure WHERE unit_id = :unitId AND store_id = :storeId LIMIT 1")
    suspend fun getUnitById(storeId: String, unitId: String): UnitOfMeasureEntity?

    @Query("SELECT * FROM units_of_measure WHERE store_id = :storeId AND code = :code LIMIT 1")
    suspend fun getUnitByCode(storeId: String, code: String): UnitOfMeasureEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertUnit(unit: UnitOfMeasureEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertUnitsIfMissing(units: List<UnitOfMeasureEntity>)
}

@Dao
interface ProductDao {
    @Query(
        """
        SELECT * FROM products
        WHERE store_id = :storeId
          AND (:includeArchived = 1 OR is_archived = 0)
        ORDER BY name ASC
        """
    )
    fun observeProducts(storeId: String, includeArchived: Boolean = false): Flow<List<ProductEntity>>

    @Query(
        """
        SELECT * FROM products
        WHERE store_id = :storeId
          AND is_archived = 0
          AND (:searchQuery = '' OR name LIKE '%' || :searchQuery || '%' OR sku LIKE '%' || :searchQuery || '%')
        ORDER BY name ASC
        """
    )
    fun searchActiveProducts(storeId: String, searchQuery: String): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products WHERE product_id = :productId AND store_id = :storeId LIMIT 1")
    suspend fun getProductById(storeId: String, productId: String): ProductEntity?

    @Query("SELECT * FROM products WHERE store_id = :storeId AND sku = :sku LIMIT 1")
    suspend fun getProductBySku(storeId: String, sku: String): ProductEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertProduct(product: ProductEntity)

    @Update
    suspend fun updateProduct(product: ProductEntity)

    @Query("UPDATE products SET is_archived = 1, is_active = 0, updated_at = :updatedAt WHERE store_id = :storeId AND product_id = :productId")
    suspend fun archiveProduct(storeId: String, productId: String, updatedAt: Long): Int

    @Query("SELECT * FROM product_unit_conversions WHERE store_id = :storeId AND product_id = :productId ORDER BY is_base_unit DESC, factor_to_base ASC")
    fun observeUnitConversions(storeId: String, productId: String): Flow<List<ProductUnitConversionEntity>>

    @Query("SELECT * FROM product_unit_conversions WHERE store_id = :storeId AND product_id = :productId ORDER BY is_base_unit DESC, factor_to_base ASC")
    suspend fun getUnitConversions(storeId: String, productId: String): List<ProductUnitConversionEntity>

    @Query("SELECT * FROM product_unit_conversions WHERE store_id = :storeId AND product_id = :productId AND unit_id = :unitId LIMIT 1")
    suspend fun getUnitConversion(storeId: String, productId: String, unitId: String): ProductUnitConversionEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertUnitConversion(conversion: ProductUnitConversionEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertUnitConversions(conversions: List<ProductUnitConversionEntity>)

    @Query("SELECT * FROM product_barcodes WHERE store_id = :storeId AND product_id = :productId ORDER BY is_primary DESC, barcode ASC")
    fun observeBarcodes(storeId: String, productId: String): Flow<List<ProductBarcodeEntity>>

    @Query("SELECT * FROM product_barcodes WHERE store_id = :storeId AND barcode = :barcode LIMIT 1")
    suspend fun findByBarcode(storeId: String, barcode: String): ProductBarcodeEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBarcode(barcode: ProductBarcodeEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBarcodes(barcodes: List<ProductBarcodeEntity>)

    @Query("SELECT * FROM products WHERE store_id = :storeId ORDER BY created_at ASC, product_id ASC")
    suspend fun getAllProductsForStore(storeId: String): List<ProductEntity>

    @Query("SELECT * FROM product_unit_conversions WHERE store_id = :storeId ORDER BY created_at ASC, conversion_id ASC")
    suspend fun getAllConversionsForStore(storeId: String): List<ProductUnitConversionEntity>

    @Query("SELECT * FROM product_barcodes WHERE store_id = :storeId ORDER BY created_at ASC, barcode_id ASC")
    suspend fun getAllBarcodesForStore(storeId: String): List<ProductBarcodeEntity>
}

@Dao
interface StockLedgerDao {
    @Query("SELECT COUNT(*) FROM stock_movements WHERE store_id = :storeId")
    suspend fun countMovementsForStore(storeId: String): Int

    @Query("SELECT COUNT(*) FROM stock_movements")
    suspend fun countAllMovements(): Int

    @Query("SELECT COUNT(*) FROM stock_movement_lines")
    suspend fun countAllLedgerLines(): Int

    @Query("SELECT COUNT(*) FROM stock_movement_lines WHERE store_id = :storeId AND product_id = :productId")
    suspend fun countLedgerLinesForProduct(storeId: String, productId: String): Int

    @Query(
        """
        SELECT COUNT(*) FROM stock_movement_lines
        WHERE store_id = :storeId
          AND warehouse_id = :warehouseId
          AND product_id = :productId
        """
    )
    suspend fun countLedgerLinesForProduct(
        storeId: String,
        warehouseId: String,
        productId: String
    ): Int

    @Query("SELECT * FROM stock_movements WHERE store_id = :storeId AND idempotency_key = :idempotencyKey LIMIT 1")
    suspend fun getMovementByIdempotencyKey(storeId: String, idempotencyKey: String): StockMovementEntity?

    @Query("SELECT * FROM stock_movements WHERE store_id = :storeId AND movement_id = :movementId LIMIT 1")
    suspend fun getMovementById(storeId: String, movementId: String): StockMovementEntity?

    @Query("SELECT * FROM stock_movements WHERE store_id = :storeId ORDER BY movement_timestamp DESC, created_at DESC LIMIT :limit")
    fun observeRecentMovements(storeId: String, limit: Int = 50): Flow<List<StockMovementEntity>>

    @Query("SELECT * FROM stock_movement_lines WHERE movement_id = :movementId ORDER BY ledger_seq ASC")
    suspend fun getLinesByMovementId(movementId: String): List<StockMovementLineEntity>

    @Query("SELECT * FROM stock_movement_lines WHERE movement_id = :movementId ORDER BY rowid ASC")
    suspend fun getLinesByMovementIdInInsertionOrder(movementId: String): List<StockMovementLineEntity>

    @Query(
        """
        SELECT unit_cost_base FROM stock_movement_lines
        WHERE store_id = :storeId
          AND warehouse_id = :warehouseId
          AND product_id = :productId
          AND CAST(unit_cost_base AS REAL) > 0
        ORDER BY ledger_seq DESC
        LIMIT 1
        """
    )
    suspend fun getLastPositiveUnitCostForProduct(
        storeId: String,
        warehouseId: String,
        productId: String
    ): BigDecimal?

    @Query(
        """
        SELECT * FROM stock_movement_lines
        WHERE store_id = :storeId
          AND warehouse_id = :warehouseId
          AND product_id = :productId
        ORDER BY ledger_seq ASC
        """
    )
    suspend fun getLedgerLinesOrdered(
        storeId: String,
        warehouseId: String,
        productId: String
    ): List<StockMovementLineEntity>

    @Query(
        """
        SELECT * FROM stock_movement_lines
        WHERE store_id = :storeId
          AND warehouse_id = :warehouseId
          AND product_id = :productId
        ORDER BY ledger_seq DESC
        LIMIT :limit
        """
    )
    fun observeLedgerLines(
        storeId: String,
        warehouseId: String,
        productId: String,
        limit: Int = 100
    ): Flow<List<StockMovementLineEntity>>

    @Query(
        """
        SELECT * FROM stock_balances
        WHERE store_id = :storeId
          AND warehouse_id = :warehouseId
          AND product_id = :productId
        LIMIT 1
        """
    )
    suspend fun getBalance(
        storeId: String,
        warehouseId: String,
        productId: String
    ): StockBalanceEntity?

    @Query(
        """
        SELECT * FROM stock_balances
        WHERE store_id = :storeId
          AND warehouse_id = :warehouseId
        ORDER BY product_id ASC
        """
    )
    fun observeBalancesForWarehouse(storeId: String, warehouseId: String): Flow<List<StockBalanceEntity>>

    @Query(
        """
        SELECT * FROM stock_balances
        WHERE store_id = :storeId
          AND product_id = :productId
        ORDER BY warehouse_id ASC
        """
    )
    fun observeBalancesForProduct(storeId: String, productId: String): Flow<List<StockBalanceEntity>>

    /**
     * إنشاء صف الرصيد الأولي الصفري فقط (محمي بالمشغّل trg_sb_validate_insert).
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertZeroBalanceIfMissing(balance: StockBalanceEntity)

    /**
     * إدراج رأس الحركة بصرامة ABORT لمنع أي استبدال أو تكرار.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMovement(movement: StockMovementEntity)

    /**
     * إدراج سطر دفتر المخزون بصرامة ABORT (محمي بـ trg_sml_validate_insert).
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMovementLine(line: StockMovementLineEntity)

    /**
     * تحديث حذر ومقيد بتسلسل الدفتر (Optimistic/Serializable Guard):
     * يجب أن يعيد 1 صف محدّث وإلا تُلغى المعاملة بالكامل (Rollback).
     */
    @Query(
        """
        UPDATE stock_balances
        SET qty_on_hand = :qtyAfter,
            total_cost_value = :valueAfter,
            avg_unit_cost = :wacAfter,
            last_ledger_seq = :newLedgerSeq,
            last_movement_at = :movementTimestamp,
            updated_at = :updatedAt
        WHERE store_id = :storeId
          AND warehouse_id = :warehouseId
          AND product_id = :productId
          AND last_ledger_seq = :expectedOldSeq
        """
    )
    suspend fun updateBalanceChecked(
        storeId: String,
        warehouseId: String,
        productId: String,
        expectedOldSeq: Long,
        newLedgerSeq: Long,
        qtyAfter: BigDecimal,
        valueAfter: BigDecimal,
        wacAfter: BigDecimal,
        movementTimestamp: Long,
        updatedAt: Long
    ): Int

    // دفعات الصلاحية (product_batches)
    @Query(
        """
        SELECT * FROM product_batches
        WHERE store_id = :storeId
          AND warehouse_id = :warehouseId
          AND product_id = :productId
          AND batch_number = :batchNumber
          AND expiry_date_epoch_day = :expiryDateEpochDay
        LIMIT 1
        """
    )
    suspend fun getBatch(
        storeId: String,
        warehouseId: String,
        productId: String,
        batchNumber: String,
        expiryDateEpochDay: Long
    ): ProductBatchEntity?

    @Query(
        """
        SELECT * FROM product_batches
        WHERE store_id = :storeId
          AND warehouse_id = :warehouseId
          AND product_id = :productId
        ORDER BY expiry_date_epoch_day ASC
        """
    )
    fun observeBatchesForProduct(
        storeId: String,
        warehouseId: String,
        productId: String
    ): Flow<List<ProductBatchEntity>>

    @Query(
        """
        SELECT * FROM product_batches
        WHERE store_id = :storeId
          AND warehouse_id = :warehouseId
          AND product_id = :productId
        ORDER BY expiry_date_epoch_day ASC, batch_number ASC, batch_id ASC
        """
    )
    suspend fun getBatchesForProductFefo(
        storeId: String,
        warehouseId: String,
        productId: String
    ): List<ProductBatchEntity>

    @Query(
        """
        SELECT * FROM product_batches
        WHERE store_id = :storeId
          AND warehouse_id = :warehouseId
          AND product_id = :productId
          AND expiry_date_epoch_day >= :todayEpochDay
        ORDER BY expiry_date_epoch_day ASC, batch_number ASC, batch_id ASC
        """
    )
    suspend fun getNonExpiredBatchesForProductFefo(
        storeId: String,
        warehouseId: String,
        productId: String,
        todayEpochDay: Long
    ): List<ProductBatchEntity>

    @Query(
        """
        SELECT * FROM product_batches
        WHERE store_id = :storeId
          AND warehouse_id = :warehouseId
          AND product_id = :productId
          AND expiry_date_epoch_day < :todayEpochDay
        ORDER BY expiry_date_epoch_day ASC, batch_number ASC, batch_id ASC
        """
    )
    suspend fun getExpiredBatchesForProductFefo(
        storeId: String,
        warehouseId: String,
        productId: String,
        todayEpochDay: Long
    ): List<ProductBatchEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBatch(batch: ProductBatchEntity)

    @Query(
        """
        UPDATE product_batches
        SET qty_remaining = :newQty,
            updated_at = :updatedAt
        WHERE batch_id = :batchId
        """
    )
    suspend fun updateBatchQty(batchId: String, newQty: BigDecimal, updatedAt: Long): Int

    @Query(
        """
        UPDATE product_batches
        SET qty_remaining = :newQty,
            updated_at = :updatedAt
        WHERE batch_id = :batchId
          AND store_id = :storeId
          AND warehouse_id = :warehouseId
          AND product_id = :productId
        """
    )
    suspend fun updateBatchQtyScoped(
        batchId: String,
        storeId: String,
        warehouseId: String,
        productId: String,
        newQty: BigDecimal,
        updatedAt: Long
    ): Int

    // استعلامات شاملة للنسخ الاحتياطي الكامل V3 (17 جدولاً)
    @Query("SELECT * FROM stock_balances WHERE store_id = :storeId ORDER BY warehouse_id ASC, product_id ASC")
    suspend fun getAllBalancesForStore(storeId: String): List<StockBalanceEntity>

    @Query("SELECT * FROM stock_movements WHERE store_id = :storeId ORDER BY created_at ASC, movement_timestamp ASC, movement_id ASC")
    suspend fun getAllMovementsForStore(storeId: String): List<StockMovementEntity>

    @Query(
        """
        SELECT * FROM stock_movement_lines
        WHERE store_id = :storeId
        ORDER BY warehouse_id ASC, product_id ASC, ledger_seq ASC
        """
    )
    suspend fun getAllMovementLinesForStore(storeId: String): List<StockMovementLineEntity>

    @Query("SELECT * FROM product_batches WHERE store_id = :storeId ORDER BY created_at ASC, batch_id ASC")
    suspend fun getAllBatchesForStore(storeId: String): List<ProductBatchEntity>
}
