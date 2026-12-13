package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.local.entity.ProductBarcodeEntity
import com.example.data.local.entity.ProductCategoryEntity
import com.example.data.local.entity.ProductEntity
import com.example.data.local.entity.ProductUnitConversionEntity
import com.example.data.local.entity.StockBalanceEntity
import com.example.data.local.entity.UnitOfMeasureEntity
import kotlinx.coroutines.flow.Flow
import java.math.BigDecimal

/**
 * DAO مستقل لإدارة دليل الأصناف والتصنيفات ووحدات القياس وتحويلات العبوات والباركود (Phase 7.2-U7-A).
 *
 * مبادئ السلامة المعتمدة:
 * - لا يُعدّل Schema v3 أو Entities أو Migrations أو المشغّلات.
 * - لا يستخدم CAST(qty_on_hand AS REAL) مطلقاً؛ فحص الأرصدة يقرأ صفوف [StockBalanceEntity] الدقيقة بـ BigDecimal.
 * - جميع عمليات التعديل والحذف مقيدة صراحةً بـ `store_id` لمنع أي تسرب بين المتاجر.
 * - لا يوفر حذفاً فعلياً للأصناف (الأرشفة وإلغاء الأرشفة فقط)، ولا تعطيل الوحدات أو التحويلات المستخدمة (قرار E5).
 */
@Dao
interface CatalogDao {

    // ======================== التصنيفات (product_categories) ========================

    @Query("SELECT * FROM product_categories WHERE store_id = :storeId ORDER BY sort_order ASC, name ASC")
    fun observeCategories(storeId: String): Flow<List<ProductCategoryEntity>>

    @Query("SELECT * FROM product_categories WHERE store_id = :storeId ORDER BY sort_order ASC, name ASC")
    suspend fun getCategories(storeId: String): List<ProductCategoryEntity>

    @Query("SELECT * FROM product_categories WHERE store_id = :storeId AND category_id = :categoryId LIMIT 1")
    suspend fun getCategoryById(storeId: String, categoryId: String): ProductCategoryEntity?

    @Query("SELECT * FROM product_categories WHERE store_id = :storeId AND name = :name LIMIT 1")
    suspend fun getCategoryByName(storeId: String, name: String): ProductCategoryEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCategory(category: ProductCategoryEntity)

    @Query(
        """
        UPDATE product_categories
        SET name = :name,
            description = :description,
            parent_category_id = :parentCategoryId,
            sort_order = :sortOrder,
            is_active = :isActive,
            updated_at = :updatedAt
        WHERE store_id = :storeId
          AND category_id = :categoryId
        """
    )
    suspend fun updateCategoryScoped(
        storeId: String,
        categoryId: String,
        name: String,
        description: String,
        parentCategoryId: String?,
        sortOrder: Int,
        isActive: Boolean,
        updatedAt: Long
    ): Int

    // ======================== وحدات القياس (units_of_measure) ========================

    @Query("SELECT * FROM units_of_measure WHERE store_id = :storeId ORDER BY code ASC")
    fun observeUnits(storeId: String): Flow<List<UnitOfMeasureEntity>>

    @Query("SELECT * FROM units_of_measure WHERE store_id = :storeId ORDER BY code ASC")
    suspend fun getUnits(storeId: String): List<UnitOfMeasureEntity>

    @Query("SELECT * FROM units_of_measure WHERE store_id = :storeId AND unit_id = :unitId LIMIT 1")
    suspend fun getUnitById(storeId: String, unitId: String): UnitOfMeasureEntity?

    @Query("SELECT * FROM units_of_measure WHERE store_id = :storeId AND code = :code LIMIT 1")
    suspend fun getUnitByCode(storeId: String, code: String): UnitOfMeasureEntity?

    @Query("SELECT * FROM units_of_measure WHERE store_id = :storeId AND name_ar = :nameAr LIMIT 1")
    suspend fun getUnitByNameAr(storeId: String, nameAr: String): UnitOfMeasureEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertUnit(unit: UnitOfMeasureEntity)

    /**
     * تحديث بيانات وحدة القياس دون تعديل `is_active` (قرار E5: يُمنع تعطيل الوحدات في U7).
     */
    @Query(
        """
        UPDATE units_of_measure
        SET code = :code,
            name_ar = :nameAr,
            allow_fractional_qty = :allowFractionalQty,
            updated_at = :updatedAt
        WHERE store_id = :storeId
          AND unit_id = :unitId
        """
    )
    suspend fun updateUnitScoped(
        storeId: String,
        unitId: String,
        code: String,
        nameAr: String,
        allowFractionalQty: Boolean,
        updatedAt: Long
    ): Int

    // ======================== الأصناف (products) ========================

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
          AND (:includeArchived = 1 OR is_archived = 0)
          AND (
              :searchQuery = ''
              OR name LIKE '%' || :searchQuery || '%'
              OR sku LIKE '%' || :searchQuery || '%'
          )
        ORDER BY name ASC
        """
    )
    fun searchProducts(
        storeId: String,
        searchQuery: String,
        includeArchived: Boolean = false
    ): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products WHERE store_id = :storeId AND product_id = :productId LIMIT 1")
    suspend fun getProductById(storeId: String, productId: String): ProductEntity?

    @Query("SELECT * FROM products WHERE store_id = :storeId AND sku = :sku LIMIT 1")
    suspend fun getProductBySku(storeId: String, sku: String): ProductEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertProduct(product: ProductEntity)

    @Query(
        """
        UPDATE products
        SET category_id = :categoryId,
            sku = :sku,
            name = :name,
            description = :description,
            base_unit_id = :baseUnitId,
            default_sale_price = :defaultSalePrice,
            tax_rate_percent = :taxRatePercent,
            min_stock_level = :minStockLevel,
            track_expiry = :trackExpiry,
            allow_fractional_qty = :allowFractionalQty,
            updated_at = :updatedAt
        WHERE store_id = :storeId
          AND product_id = :productId
        """
    )
    suspend fun updateProductScoped(
        storeId: String,
        productId: String,
        categoryId: String?,
        sku: String,
        name: String,
        description: String,
        baseUnitId: String,
        defaultSalePrice: BigDecimal,
        taxRatePercent: BigDecimal?,
        minStockLevel: BigDecimal,
        trackExpiry: Boolean,
        allowFractionalQty: Boolean,
        updatedAt: Long
    ): Int

    @Query(
        """
        UPDATE products
        SET default_sale_price = :defaultSalePrice,
            updated_at = :updatedAt
        WHERE store_id = :storeId
          AND product_id = :productId
        """
    )
    suspend fun updateProductDefaultSalePriceScoped(
        storeId: String,
        productId: String,
        defaultSalePrice: BigDecimal,
        updatedAt: Long
    ): Int

    @Query(
        """
        UPDATE products
        SET is_archived = 1,
            is_active = 0,
            updated_at = :updatedAt
        WHERE store_id = :storeId
          AND product_id = :productId
        """
    )
    suspend fun archiveProductScoped(storeId: String, productId: String, updatedAt: Long): Int

    @Query(
        """
        UPDATE products
        SET is_archived = 0,
            is_active = 1,
            updated_at = :updatedAt
        WHERE store_id = :storeId
          AND product_id = :productId
        """
    )
    suspend fun unarchiveProductScoped(storeId: String, productId: String, updatedAt: Long): Int

    // ======================== تحويلات الوحدات (product_unit_conversions) ========================

    @Query(
        """
        SELECT * FROM product_unit_conversions
        WHERE store_id = :storeId
          AND product_id = :productId
        ORDER BY is_base_unit DESC, factor_to_base ASC
        """
    )
    fun observeUnitConversions(storeId: String, productId: String): Flow<List<ProductUnitConversionEntity>>

    @Query(
        """
        SELECT * FROM product_unit_conversions
        WHERE store_id = :storeId
          AND product_id = :productId
        ORDER BY is_base_unit DESC, factor_to_base ASC
        """
    )
    suspend fun getUnitConversions(storeId: String, productId: String): List<ProductUnitConversionEntity>

    @Query(
        """
        SELECT * FROM product_unit_conversions
        WHERE store_id = :storeId
          AND product_id = :productId
          AND conversion_id = :conversionId
        LIMIT 1
        """
    )
    suspend fun getUnitConversionById(
        storeId: String,
        productId: String,
        conversionId: String
    ): ProductUnitConversionEntity?

    @Query(
        """
        SELECT * FROM product_unit_conversions
        WHERE store_id = :storeId
          AND product_id = :productId
          AND unit_id = :unitId
        LIMIT 1
        """
    )
    suspend fun getUnitConversionByUnit(
        storeId: String,
        productId: String,
        unitId: String
    ): ProductUnitConversionEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertUnitConversion(conversion: ProductUnitConversionEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertUnitConversions(conversions: List<ProductUnitConversionEntity>)

    /**
     * تحديث تحويل وحدة القياس دون تعديل `is_active` (قرار E5: يُمنع تعطيل التحويلات في U7).
     */
    @Query(
        """
        UPDATE product_unit_conversions
        SET unit_id = :unitId,
            factor_to_base = :factorToBase,
            sale_price = :salePrice,
            is_default_purchase_unit = :isDefaultPurchaseUnit,
            is_default_sale_unit = :isDefaultSaleUnit,
            updated_at = :updatedAt
        WHERE store_id = :storeId
          AND product_id = :productId
          AND conversion_id = :conversionId
        """
    )
    suspend fun updateUnitConversionScoped(
        storeId: String,
        productId: String,
        conversionId: String,
        unitId: String,
        factorToBase: BigDecimal,
        salePrice: BigDecimal,
        isDefaultPurchaseUnit: Boolean,
        isDefaultSaleUnit: Boolean,
        updatedAt: Long
    ): Int

    @Query(
        """
        UPDATE product_unit_conversions
        SET is_default_purchase_unit = 0,
            updated_at = :updatedAt
        WHERE store_id = :storeId
          AND product_id = :productId
        """
    )
    suspend fun clearDefaultPurchaseUnitScoped(storeId: String, productId: String, updatedAt: Long): Int

    @Query(
        """
        UPDATE product_unit_conversions
        SET is_default_sale_unit = 0,
            updated_at = :updatedAt
        WHERE store_id = :storeId
          AND product_id = :productId
        """
    )
    suspend fun clearDefaultSaleUnitScoped(storeId: String, productId: String, updatedAt: Long): Int

    @Query(
        """
        UPDATE product_unit_conversions
        SET is_default_purchase_unit = 1,
            updated_at = :updatedAt
        WHERE store_id = :storeId
          AND product_id = :productId
          AND is_base_unit = 1
        """
    )
    suspend fun setBaseAsDefaultPurchaseUnitScoped(storeId: String, productId: String, updatedAt: Long): Int

    @Query(
        """
        UPDATE product_unit_conversions
        SET is_default_sale_unit = 1,
            updated_at = :updatedAt
        WHERE store_id = :storeId
          AND product_id = :productId
          AND is_base_unit = 1
        """
    )
    suspend fun setBaseAsDefaultSaleUnitScoped(storeId: String, productId: String, updatedAt: Long): Int

    @Query(
        """
        DELETE FROM product_unit_conversions
        WHERE store_id = :storeId
          AND product_id = :productId
          AND conversion_id = :conversionId
        """
    )
    suspend fun deleteUnitConversionScoped(
        storeId: String,
        productId: String,
        conversionId: String
    ): Int

    // ======================== الباركود (product_barcodes) ========================

    @Query(
        """
        SELECT * FROM product_barcodes
        WHERE store_id = :storeId
          AND product_id = :productId
        ORDER BY is_primary DESC, barcode ASC
        """
    )
    fun observeBarcodes(storeId: String, productId: String): Flow<List<ProductBarcodeEntity>>

    @Query(
        """
        SELECT * FROM product_barcodes
        WHERE store_id = :storeId
          AND product_id = :productId
        ORDER BY is_primary DESC, barcode ASC
        """
    )
    suspend fun getBarcodesForProduct(storeId: String, productId: String): List<ProductBarcodeEntity>

    @Query(
        """
        SELECT * FROM product_barcodes
        WHERE store_id = :storeId
          AND product_id = :productId
          AND barcode_id = :barcodeId
        LIMIT 1
        """
    )
    suspend fun getBarcodeById(
        storeId: String,
        productId: String,
        barcodeId: String
    ): ProductBarcodeEntity?

    @Query("SELECT * FROM product_barcodes WHERE store_id = :storeId AND barcode = :barcode LIMIT 1")
    suspend fun findByBarcode(storeId: String, barcode: String): ProductBarcodeEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBarcode(barcode: ProductBarcodeEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBarcodes(barcodes: List<ProductBarcodeEntity>)

    @Query(
        """
        UPDATE product_barcodes
        SET is_primary = 0
        WHERE store_id = :storeId
          AND product_id = :productId
        """
    )
    suspend fun clearPrimaryBarcodeForProductScoped(storeId: String, productId: String): Int

    @Query(
        """
        UPDATE product_barcodes
        SET is_primary = :isPrimary
        WHERE store_id = :storeId
          AND product_id = :productId
          AND barcode_id = :barcodeId
        """
    )
    suspend fun setBarcodePrimaryScoped(
        storeId: String,
        productId: String,
        barcodeId: String,
        isPrimary: Boolean
    ): Int

    @Query(
        """
        DELETE FROM product_barcodes
        WHERE store_id = :storeId
          AND product_id = :productId
          AND barcode_id = :barcodeId
        """
    )
    suspend fun deleteBarcodeScoped(storeId: String, productId: String, barcodeId: String): Int

    // ======================== فحوصات التاريخ والمراجع (بدون CAST(... AS REAL)) ========================

    @Query(
        """
        SELECT COUNT(*) FROM stock_movement_lines
        WHERE store_id = :storeId
          AND product_id = :productId
        """
    )
    suspend fun countMovementLinesForProduct(storeId: String, productId: String): Int

    @Query("SELECT COUNT(*) FROM stock_movement_lines WHERE product_id = :productId")
    suspend fun countAnyMovementLinesForProduct(productId: String): Int

    @Query(
        """
        SELECT COUNT(*) FROM product_batches
        WHERE store_id = :storeId
          AND product_id = :productId
        """
    )
    suspend fun countBatchesForProduct(storeId: String, productId: String): Int

    @Query("SELECT COUNT(*) FROM product_batches WHERE product_id = :productId")
    suspend fun countAnyBatchesForProduct(productId: String): Int

    /**
     * قراءة صفوف أرصدة المخزون للفحص الدقيق عبر BigDecimal داخل معاملة الكتابة
     * (بدون CAST(qty_on_hand AS REAL) ودون كشف أي قيمة مالية لطبقة العرض).
     */
    @Query("SELECT * FROM stock_balances WHERE store_id = :storeId AND product_id = :productId")
    suspend fun getBalancesForProduct(storeId: String, productId: String): List<StockBalanceEntity>

    @Query("SELECT * FROM stock_balances WHERE product_id = :productId")
    suspend fun getAnyBalancesForProduct(productId: String): List<StockBalanceEntity>

    @Query(
        """
        SELECT COUNT(*) FROM stock_movement_lines
        WHERE store_id = :storeId
          AND product_id = :productId
          AND input_unit_id = :unitId
        """
    )
    suspend fun countMovementLinesForProductUnit(
        storeId: String,
        productId: String,
        unitId: String
    ): Int

    @Query(
        """
        SELECT COUNT(*) FROM stock_movement_lines
        WHERE product_id = :productId
          AND input_unit_id = :unitId
        """
    )
    suspend fun countAnyMovementLinesForProductUnit(productId: String, unitId: String): Int

    @Query(
        """
        SELECT DISTINCT input_unit_id FROM stock_movement_lines
        WHERE store_id = :storeId
          AND product_id = :productId
        """
    )
    suspend fun getUsedUnitIdsInMovementLines(storeId: String, productId: String): List<String>

    @Query(
        """
        SELECT COUNT(*) FROM product_barcodes
        WHERE store_id = :storeId
          AND product_id = :productId
          AND unit_id = :unitId
        """
    )
    suspend fun countBarcodesForProductUnit(
        storeId: String,
        productId: String,
        unitId: String
    ): Int

    @Query(
        """
        SELECT COUNT(*) FROM product_barcodes
        WHERE product_id = :productId
          AND unit_id = :unitId
        """
    )
    suspend fun countAnyBarcodesForProductUnit(productId: String, unitId: String): Int

    @Query(
        """
        SELECT COUNT(*) FROM products
        WHERE store_id = :storeId
          AND product_id = :productId
          AND base_unit_id = :unitId
        """
    )
    suspend fun countProductBaseUnitReference(
        storeId: String,
        productId: String,
        unitId: String
    ): Int
}
