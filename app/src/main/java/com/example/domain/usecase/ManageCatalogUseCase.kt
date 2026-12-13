package com.example.domain.usecase

import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.domain.model.Product
import com.example.domain.model.ProductBarcode
import com.example.domain.model.ProductCategory
import com.example.domain.model.ProductUnitConversion
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.UserAccount
import com.example.domain.repository.AddBarcodeRequest
import com.example.domain.repository.AddUnitConversionRequest
import com.example.domain.repository.CatalogRepository
import com.example.domain.repository.CatalogSessionScopeKey
import com.example.domain.repository.CreateCategoryRequest
import com.example.domain.repository.CreateProductRequest
import com.example.domain.repository.CreateUnitRequest
import com.example.domain.repository.ProductCatalogLockInfo
import com.example.domain.repository.UpdateCategoryRequest
import com.example.domain.repository.UpdateProductRequest
import com.example.domain.repository.UpdateUnitConversionRequest
import com.example.domain.repository.UpdateUnitRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * حالة استخدام موحّدة لإدارة دليل الأصناف والتصنيفات ووحدات القياس وتحويلاتها والباركود (Phase 7.2-U7-A).
 *
 * - تفرض حارس [CatalogSessionScopeKey] (عزل المتجر والمستخدم والدور والتفعيل والصلاحيات الفعّالة وبوابة التعافي)
 *   بمبدأ Fail-Closed قبل تنفيذ أي قراءة أو كتابة.
 * - لا تكشف أي حقول تكلفة أو WAC أو هوامش ربح.
 */
class ManageCatalogUseCase(
    private val catalogRepository: CatalogRepository
) {
    val isRecoveryUnverified: StateFlow<Boolean>
        get() = catalogRepository.isRecoveryUnverified

    fun buildSessionScopeKey(
        storeId: String?,
        actor: UserAccount?
    ): CatalogSessionScopeKey = CatalogSessionScopeKey.from(
        storeId = storeId,
        user = actor,
        isRecoveryUnverified = catalogRepository.isRecoveryUnverified.value
    )

    // ======================== مراقبات Flow ========================

    fun observeCategories(storeId: String): Flow<List<ProductCategory>> =
        catalogRepository.observeCategories(storeId)

    fun observeUnits(storeId: String): Flow<List<UnitOfMeasure>> =
        catalogRepository.observeUnits(storeId)

    fun observeProducts(storeId: String, includeArchived: Boolean = false): Flow<List<Product>> =
        catalogRepository.observeProducts(storeId, includeArchived)

    fun searchProducts(
        storeId: String,
        query: String,
        includeArchived: Boolean = false
    ): Flow<List<Product>> = catalogRepository.searchProducts(storeId, query, includeArchived)

    fun observeUnitConversions(storeId: String, productId: String): Flow<List<ProductUnitConversion>> =
        catalogRepository.observeUnitConversions(storeId, productId)

    fun observeBarcodes(storeId: String, productId: String): Flow<List<ProductBarcode>> =
        catalogRepository.observeBarcodes(storeId, productId)

    // ======================== استعلامات القراءة ========================

    suspend fun getCategories(
        actor: UserAccount,
        storeId: String,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<List<ProductCategory>> {
        validateScopeKey(storeId, actor, expectedScopeKey, requireWrite = false)?.let { return it }
        return catalogRepository.getCategories(actor, storeId)
    }

    suspend fun getUnits(
        actor: UserAccount,
        storeId: String,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<List<UnitOfMeasure>> {
        validateScopeKey(storeId, actor, expectedScopeKey, requireWrite = false)?.let { return it }
        return catalogRepository.getUnits(actor, storeId)
    }

    suspend fun getProductById(
        actor: UserAccount,
        storeId: String,
        productId: String,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<Product?> {
        validateScopeKey(storeId, actor, expectedScopeKey, requireWrite = false)?.let { return it }
        return catalogRepository.getProductById(actor, storeId, productId)
    }

    suspend fun getProductLockInfo(
        actor: UserAccount,
        storeId: String,
        productId: String,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<ProductCatalogLockInfo> {
        validateScopeKey(storeId, actor, expectedScopeKey, requireWrite = false)?.let { return it }
        return catalogRepository.getProductLockInfo(actor, storeId, productId)
    }

    suspend fun getUnitConversions(
        actor: UserAccount,
        storeId: String,
        productId: String,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<List<ProductUnitConversion>> {
        validateScopeKey(storeId, actor, expectedScopeKey, requireWrite = false)?.let { return it }
        return catalogRepository.getUnitConversions(actor, storeId, productId)
    }

    suspend fun getBarcodes(
        actor: UserAccount,
        storeId: String,
        productId: String,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<List<ProductBarcode>> {
        validateScopeKey(storeId, actor, expectedScopeKey, requireWrite = false)?.let { return it }
        return catalogRepository.getBarcodes(actor, storeId, productId)
    }

    suspend fun findProductByBarcode(
        actor: UserAccount,
        storeId: String,
        barcode: String,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<Pair<Product, ProductBarcode>?> {
        validateScopeKey(storeId, actor, expectedScopeKey, requireWrite = false)?.let { return it }
        return catalogRepository.findProductByBarcode(actor, storeId, barcode)
    }

    // ======================== عمليات الكتابة ========================

    suspend fun createCategory(
        actor: UserAccount,
        request: CreateCategoryRequest,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<ProductCategory> {
        validateScopeKey(request.storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.createCategory(actor, request)
    }

    suspend fun updateCategory(
        actor: UserAccount,
        request: UpdateCategoryRequest,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<ProductCategory> {
        validateScopeKey(request.storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.updateCategory(actor, request)
    }

    suspend fun createUnit(
        actor: UserAccount,
        request: CreateUnitRequest,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<UnitOfMeasure> {
        validateScopeKey(request.storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.createUnit(actor, request)
    }

    suspend fun updateUnit(
        actor: UserAccount,
        request: UpdateUnitRequest,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<UnitOfMeasure> {
        validateScopeKey(request.storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.updateUnit(actor, request)
    }

    suspend fun createProduct(
        actor: UserAccount,
        request: CreateProductRequest,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<Product> {
        validateScopeKey(request.storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.createProduct(actor, request)
    }

    suspend fun updateProduct(
        actor: UserAccount,
        request: UpdateProductRequest,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<Product> {
        validateScopeKey(request.storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.updateProduct(actor, request)
    }

    suspend fun archiveProduct(
        actor: UserAccount,
        storeId: String,
        productId: String,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<Unit> {
        validateScopeKey(storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.archiveProduct(actor, storeId, productId)
    }

    suspend fun unarchiveProduct(
        actor: UserAccount,
        storeId: String,
        productId: String,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<Unit> {
        validateScopeKey(storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.unarchiveProduct(actor, storeId, productId)
    }

    suspend fun addUnitConversion(
        actor: UserAccount,
        request: AddUnitConversionRequest,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<ProductUnitConversion> {
        validateScopeKey(request.storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.addUnitConversion(actor, request)
    }

    suspend fun updateUnitConversion(
        actor: UserAccount,
        request: UpdateUnitConversionRequest,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<ProductUnitConversion> {
        validateScopeKey(request.storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.updateUnitConversion(actor, request)
    }

    suspend fun deleteUnusedUnitConversion(
        actor: UserAccount,
        storeId: String,
        productId: String,
        conversionId: String,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<Unit> {
        validateScopeKey(storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.deleteUnusedUnitConversion(actor, storeId, productId, conversionId)
    }

    suspend fun addBarcode(
        actor: UserAccount,
        request: AddBarcodeRequest,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<ProductBarcode> {
        validateScopeKey(request.storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.addBarcode(actor, request)
    }

    suspend fun setPrimaryBarcode(
        actor: UserAccount,
        storeId: String,
        productId: String,
        barcodeId: String,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<Unit> {
        validateScopeKey(storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.setPrimaryBarcode(actor, storeId, productId, barcodeId)
    }

    suspend fun deleteBarcode(
        actor: UserAccount,
        storeId: String,
        productId: String,
        barcodeId: String,
        expectedScopeKey: CatalogSessionScopeKey? = null
    ): AppResult<Unit> {
        validateScopeKey(storeId, actor, expectedScopeKey, requireWrite = true)?.let { return it }
        return catalogRepository.deleteBarcode(actor, storeId, productId, barcodeId)
    }

    // ======================== حارس SessionScopeKey ========================

    private fun validateScopeKey(
        storeId: String,
        actor: UserAccount,
        expectedScopeKey: CatalogSessionScopeKey?,
        requireWrite: Boolean
    ): AppResult.Error? {
        val recoveryUnverified = catalogRepository.isRecoveryUnverified.value
        if (recoveryUnverified) {
            return AppResult.Error(
                message = "قاعدة البيانات في حالة تعافٍ غير مُتحقَّق منه (CRITICAL_RECOVERY_UNVERIFIED). تم إيقاف عمليات الدليل حمايةً للبيانات.",
                code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
            )
        }
        if (expectedScopeKey != null) {
            if (expectedScopeKey.isRecoveryUnverified) {
                return AppResult.Error(
                    message = "نطاق الجلسة الملتقط مرتبط بحالة تعافٍ غير مُتحقَّق منه؛ تم رفض العملية (Fail-Closed).",
                    code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
                )
            }
            val liveScope = CatalogSessionScopeKey.from(
                storeId = storeId,
                user = actor,
                isRecoveryUnverified = false
            )
            if (expectedScopeKey != liveScope) {
                return AppResult.Error(
                    message = "تغيّر نطاق الجلسة النشطة (المتجر أو المستخدم أو الدور أو حالة التفعيل أو الصلاحيات)؛ تم إلغاء العملية حمايةً للبيانات.",
                    code = AppErrorCode.PERMISSION_DENIED
                )
            }
            if (requireWrite && !liveScope.canManageCatalog) {
                // نمرّر للمستودع فقط لتسجيل PERMISSION_DENIED في سجل التدقيق عندما يكون النطاق متطابقاً ولكن الدور غير مخوّل
                return null
            }
            if (!requireWrite && !liveScope.canReadCatalog) {
                return null
            }
        }
        return null
    }
}
