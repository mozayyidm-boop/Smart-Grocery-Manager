package com.example.domain.repository

import com.example.core.result.AppResult
import com.example.domain.inventory.FefoAllocator
import com.example.domain.model.LedgerReconciliationReport
import com.example.domain.model.OperationalStockBalance
import com.example.domain.model.OperationalStockMovement
import com.example.domain.model.OperationalStockMovementLine
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.PostedStockMovementResult
import com.example.domain.model.Product
import com.example.domain.model.ProductBarcode
import com.example.domain.model.ProductBatch
import com.example.domain.model.ProductBatchConsistencyReport
import com.example.domain.model.ProductCategory
import com.example.domain.model.ProductUnitConversion
import com.example.domain.model.RoleFilteredProductValuation
import com.example.domain.model.StockBalance
import com.example.domain.model.StockMovement
import com.example.domain.model.StockMovementLine
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.UserAccount
import com.example.domain.model.Warehouse
import kotlinx.coroutines.flow.Flow
import java.math.BigDecimal

data class CreateProductRequest(
    val storeId: String,
    val categoryId: String? = null,
    val sku: String,
    val name: String,
    val description: String = "",
    val baseUnitId: String,
    val defaultSalePrice: BigDecimal,
    val taxRatePercent: BigDecimal? = null,
    val minStockLevel: BigDecimal = BigDecimal.ZERO,
    val trackExpiry: Boolean = false,
    val allowFractionalQty: Boolean = false,
    val additionalConversions: List<AdditionalUnitConversionInput> = emptyList(),
    val barcodes: List<BarcodeInput> = emptyList()
)

data class AdditionalUnitConversionInput(
    val unitId: String,
    val factorToBase: BigDecimal,
    val salePrice: BigDecimal,
    val isDefaultPurchaseUnit: Boolean = false,
    val isDefaultSaleUnit: Boolean = false
)

data class BarcodeInput(
    val unitId: String,
    val barcode: String,
    val isPrimary: Boolean = false
)

interface InventoryRepository {
    // المستودعات
    fun observeWarehouses(storeId: String): Flow<List<Warehouse>>
    suspend fun getWarehouses(storeId: String): List<Warehouse>
    suspend fun getDefaultWarehouse(storeId: String): Warehouse?
    suspend fun createWarehouse(
        actor: UserAccount,
        storeId: String,
        code: String,
        name: String,
        isDefault: Boolean = false
    ): AppResult<Warehouse>

    // التصنيفات
    fun observeCategories(storeId: String): Flow<List<ProductCategory>>
    suspend fun createCategory(
        actor: UserAccount,
        storeId: String,
        name: String,
        description: String = "",
        parentCategoryId: String? = null,
        sortOrder: Int = 0
    ): AppResult<ProductCategory>

    // وحدات القياس
    fun observeUnits(storeId: String): Flow<List<UnitOfMeasure>>
    suspend fun getUnits(storeId: String): List<UnitOfMeasure>
    suspend fun createUnit(
        actor: UserAccount,
        storeId: String,
        code: String,
        nameAr: String,
        allowFractionalQty: Boolean
    ): AppResult<UnitOfMeasure>

    // الأصناف والوحدات والباركود
    fun observeProducts(storeId: String, includeArchived: Boolean = false): Flow<List<Product>>
    suspend fun getProductById(storeId: String, productId: String): Product?
    suspend fun findProductByBarcode(storeId: String, barcode: String): Pair<Product, ProductBarcode>?
    suspend fun getUnitConversions(storeId: String, productId: String): List<ProductUnitConversion>
    suspend fun createProduct(actor: UserAccount, request: CreateProductRequest): AppResult<Product>
    suspend fun archiveProduct(actor: UserAccount, storeId: String, productId: String): AppResult<Unit>

    // دفتر المخزون والأرصدة وحساب WAC
    suspend fun hasAnyStockMovements(storeId: String): Boolean
    suspend fun postStockMovement(
        actor: UserAccount,
        request: PostStockMovementRequest
    ): AppResult<PostedStockMovementResult>

    // استعلامات مالية محمية حصراً بصلاحية Permission.VIEW_PRODUCT_COST
    suspend fun getStockBalance(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<StockBalance?>

    fun observeBalancesForWarehouse(
        actor: UserAccount,
        storeId: String,
        warehouseId: String
    ): Flow<List<StockBalance>>

    suspend fun getLedgerLines(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<List<StockMovementLine>>

    fun observeRecentMovements(
        actor: UserAccount,
        storeId: String,
        limit: Int = 50
    ): Flow<List<StockMovement>>

    // استعلامات تشغيلية آمنة (خالية تماماً من التكلفة وWAC والقيمة الدفترية والربح)
    suspend fun getOperationalStockBalance(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<OperationalStockBalance?>

    fun observeOperationalBalancesForWarehouse(
        actor: UserAccount,
        storeId: String,
        warehouseId: String
    ): Flow<List<OperationalStockBalance>>

    suspend fun getOperationalLedgerLines(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<List<OperationalStockMovementLine>>

    fun observeOperationalRecentMovements(
        actor: UserAccount,
        storeId: String,
        limit: Int = 50
    ): Flow<List<OperationalStockMovement>>

    fun observeBatchesForProduct(storeId: String, warehouseId: String, productId: String): Flow<List<ProductBatch>>

    /**
     * استعلامات دفعات الصلاحية القرائية وفق ترتيب FEFO الحتمي وجسر التخصيص (Phase 7.2-U3).
     * جميعها محمية بـ [DatabaseHolder] وصلاحيات المستخدم وعزل المتجر والمستودع والصنف.
     */
    suspend fun getAllBatchesForProductFefo(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<List<ProductBatch>>

    suspend fun getValidBatchesForProductFefo(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String,
        todayEpochDay: Long
    ): AppResult<List<ProductBatch>>

    suspend fun getExpiredBatchesForProduct(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String,
        todayEpochDay: Long
    ): AppResult<List<ProductBatch>>

    /**
     * يبني خطة تخصيص قرائية عبر [FefoAllocator] بعد جلب جميع دفعات النطاق (بما فيها المنتهية والصفرية)
     * دون أي تقريب أو ترحيل مخزني، ويُعيد نتيجة [FefoAllocator.Result] التفصيلية داخل [AppResult].
     */
    suspend fun planFefoAllocation(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String,
        requestedQty: BigDecimal,
        todayEpochDay: Long
    ): AppResult<FefoAllocator.Result>

    /**
     * فحص تشخيصي قرائي فقط لاتساق مجموع كميات الدفعات مع stock_balances.qty_on_hand دون أي تعديل.
     */
    suspend fun checkProductBatchConsistency(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String,
        todayEpochDay: Long
    ): AppResult<ProductBatchConsistencyReport>

    /**
     * استعلام محمي بالصلاحيات: يمنع الكاشير وأمين المخزن والمشاهد منعاً تاماً من رؤية تكلفة الشراء أو WAC أو الربح أو الهامش.
     */
    suspend fun getProductValuationForActor(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<RoleFilteredProductValuation>

    /**
     * التحقق الحتمي وإعادة بناء رصيد الصنف ومقارنته بدفتر المخزون (محمي بصلاحية VIEW_PRODUCT_COST).
     */
    suspend fun verifyLedgerReconciliation(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<LedgerReconciliationReport>
}
