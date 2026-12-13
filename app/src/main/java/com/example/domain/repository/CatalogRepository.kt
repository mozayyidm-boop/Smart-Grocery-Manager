package com.example.domain.repository

import com.example.core.result.AppResult
import com.example.domain.model.Permission
import com.example.domain.model.Product
import com.example.domain.model.ProductBarcode
import com.example.domain.model.ProductCategory
import com.example.domain.model.ProductUnitConversion
import com.example.domain.model.RolePermissionMatrix
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.math.BigDecimal

/**
 * مفتاح نطاق جلسة إدارة الدليل الشامل (6 حقول) لضمان عزل الجلسات وتبديل المستخدم والمتجر والدور والتفعيل وبوابة التعافي.
 */
data class CatalogSessionScopeKey(
    val storeId: String?,
    val userId: String?,
    val role: UserRole?,
    val isActive: Boolean,
    val effectivePermissions: Set<Permission>,
    val isRecoveryUnverified: Boolean
) {
    val canManageCatalog: Boolean
        get() = !isRecoveryUnverified &&
            !storeId.isNullOrBlank() &&
            !userId.isNullOrBlank() &&
            isActive &&
            Permission.MANAGE_INVENTORY in effectivePermissions

    val canReadCatalog: Boolean
        get() = !isRecoveryUnverified &&
            !storeId.isNullOrBlank() &&
            !userId.isNullOrBlank() &&
            isActive

    companion object {
        fun from(
            storeId: String?,
            user: UserAccount?,
            isRecoveryUnverified: Boolean
        ): CatalogSessionScopeKey {
            val sameStore = !storeId.isNullOrBlank() && user != null && user.storeId == storeId
            val active = sameStore && user.isActive
            val effective = if (active && !isRecoveryUnverified) {
                RolePermissionMatrix.permissionsFor(user.role)
            } else {
                emptySet()
            }
            return CatalogSessionScopeKey(
                storeId = storeId,
                userId = user?.userId,
                role = user?.role,
                isActive = active,
                effectivePermissions = effective,
                isRecoveryUnverified = isRecoveryUnverified
            )
        }
    }
}

data class CreateCategoryRequest(
    val storeId: String,
    val name: String,
    val description: String = "",
    val parentCategoryId: String? = null,
    val sortOrder: Int = 0
)

data class UpdateCategoryRequest(
    val storeId: String,
    val categoryId: String,
    val name: String,
    val description: String = "",
    val parentCategoryId: String? = null,
    val sortOrder: Int = 0,
    val isActive: Boolean = true
)

data class CreateUnitRequest(
    val storeId: String,
    val code: String,
    val nameAr: String,
    val allowFractionalQty: Boolean
)

data class UpdateUnitRequest(
    val storeId: String,
    val unitId: String,
    val code: String,
    val nameAr: String,
    val allowFractionalQty: Boolean,
    val isActive: Boolean = true
)

data class UpdateProductRequest(
    val storeId: String,
    val productId: String,
    val categoryId: String? = null,
    val sku: String,
    val name: String,
    val description: String = "",
    val baseUnitId: String,
    val defaultSalePrice: BigDecimal,
    val taxRatePercent: BigDecimal? = null,
    val minStockLevel: BigDecimal = BigDecimal.ZERO,
    val trackExpiry: Boolean = false,
    val allowFractionalQty: Boolean = false
)

data class AddUnitConversionRequest(
    val storeId: String,
    val productId: String,
    val unitId: String,
    val factorToBase: BigDecimal,
    val salePrice: BigDecimal,
    val isDefaultPurchaseUnit: Boolean = false,
    val isDefaultSaleUnit: Boolean = false
)

data class UpdateUnitConversionRequest(
    val storeId: String,
    val productId: String,
    val conversionId: String,
    val factorToBase: BigDecimal,
    val salePrice: BigDecimal,
    val isDefaultPurchaseUnit: Boolean,
    val isDefaultSaleUnit: Boolean,
    val isActive: Boolean = true
)

data class AddBarcodeRequest(
    val storeId: String,
    val productId: String,
    val unitId: String,
    val barcode: String,
    val isPrimary: Boolean = false
)

/**
 * حالة أقفال التعديل المحاسبي للصنف (خالية تماماً من أي تكلفة أو WAC أو كميات مالية).
 */
data class ProductCatalogLockInfo(
    val productId: String,
    val hasStockHistory: Boolean,
    val canEditBaseUnit: Boolean,
    val canEditTrackExpiry: Boolean,
    val lockedConversionUnitIds: Set<String>
)

/**
 * مستودع مستقل لإدارة دليل الأصناف والتصنيفات ووحدات القياس وتحويلاتها والباركود (Phase 7.2-U7-A).
 *
 * - معزول بالكامل عن [InventoryRepository] لإبقاء محرك المخزون وWAC وFEFO ضمن قائمة Zero-Touch.
 * - لا يكشف أي حقول تكلفة أو WAC أو هامش ربح لأي دور.
 */
interface CatalogRepository {
    val isRecoveryUnverified: StateFlow<Boolean>

    // التصنيفات
    fun observeCategories(storeId: String): Flow<List<ProductCategory>>
    suspend fun getCategories(actor: UserAccount, storeId: String): AppResult<List<ProductCategory>>
    suspend fun createCategory(actor: UserAccount, request: CreateCategoryRequest): AppResult<ProductCategory>
    suspend fun updateCategory(actor: UserAccount, request: UpdateCategoryRequest): AppResult<ProductCategory>

    // وحدات القياس
    fun observeUnits(storeId: String): Flow<List<UnitOfMeasure>>
    suspend fun getUnits(actor: UserAccount, storeId: String): AppResult<List<UnitOfMeasure>>
    suspend fun createUnit(actor: UserAccount, request: CreateUnitRequest): AppResult<UnitOfMeasure>
    suspend fun updateUnit(actor: UserAccount, request: UpdateUnitRequest): AppResult<UnitOfMeasure>

    // الأصناف (إضافة، تعديل، أرشفة وإلغاء أرشفة فقط — ممنوع الحذف الفعلي)
    fun observeProducts(storeId: String, includeArchived: Boolean = false): Flow<List<Product>>
    fun searchProducts(storeId: String, query: String, includeArchived: Boolean = false): Flow<List<Product>>
    suspend fun getProductById(actor: UserAccount, storeId: String, productId: String): AppResult<Product?>
    suspend fun getProductLockInfo(actor: UserAccount, storeId: String, productId: String): AppResult<ProductCatalogLockInfo>
    suspend fun createProduct(actor: UserAccount, request: CreateProductRequest): AppResult<Product>
    suspend fun updateProduct(actor: UserAccount, request: UpdateProductRequest): AppResult<Product>
    suspend fun archiveProduct(actor: UserAccount, storeId: String, productId: String): AppResult<Unit>
    suspend fun unarchiveProduct(actor: UserAccount, storeId: String, productId: String): AppResult<Unit>

    // تحويلات الوحدات (مع حماية E5: منع التعطيل، وحذف غير المستخدم فقط بعد فحص جميع المراجع)
    fun observeUnitConversions(storeId: String, productId: String): Flow<List<ProductUnitConversion>>
    suspend fun getUnitConversions(actor: UserAccount, storeId: String, productId: String): AppResult<List<ProductUnitConversion>>
    suspend fun addUnitConversion(actor: UserAccount, request: AddUnitConversionRequest): AppResult<ProductUnitConversion>
    suspend fun updateUnitConversion(actor: UserAccount, request: UpdateUnitConversionRequest): AppResult<ProductUnitConversion>
    suspend fun deleteUnusedUnitConversion(
        actor: UserAccount,
        storeId: String,
        productId: String,
        conversionId: String
    ): AppResult<Unit>

    // الباركود
    fun observeBarcodes(storeId: String, productId: String): Flow<List<ProductBarcode>>
    suspend fun getBarcodes(actor: UserAccount, storeId: String, productId: String): AppResult<List<ProductBarcode>>
    suspend fun findProductByBarcode(
        actor: UserAccount,
        storeId: String,
        barcode: String
    ): AppResult<Pair<Product, ProductBarcode>?>
    suspend fun addBarcode(actor: UserAccount, request: AddBarcodeRequest): AppResult<ProductBarcode>
    suspend fun setPrimaryBarcode(
        actor: UserAccount,
        storeId: String,
        productId: String,
        barcodeId: String
    ): AppResult<Unit>
    suspend fun deleteBarcode(
        actor: UserAccount,
        storeId: String,
        productId: String,
        barcodeId: String
    ): AppResult<Unit>
}
