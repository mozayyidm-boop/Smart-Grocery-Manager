package com.example.data.repository

import android.database.sqlite.SQLiteConstraintException
import androidx.annotation.VisibleForTesting
import androidx.room.withTransaction
import com.example.BuildConfig
import com.example.core.money.Money
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.util.ArabicFormatters
import com.example.data.local.dao.CatalogDao
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.ProductBarcodeEntity
import com.example.data.local.entity.ProductCategoryEntity
import com.example.data.local.entity.ProductEntity
import com.example.data.local.entity.ProductUnitConversionEntity
import com.example.data.local.entity.UnitOfMeasureEntity
import com.example.data.mapper.toDomain
import com.example.domain.inventory.WacCalculator
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.Permission
import com.example.domain.model.Product
import com.example.domain.model.ProductBarcode
import com.example.domain.model.ProductCategory
import com.example.domain.model.ProductUnitConversion
import com.example.domain.model.RolePermissionMatrix
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.AddBarcodeRequest
import com.example.domain.repository.AddUnitConversionRequest
import com.example.domain.repository.CatalogRepository
import com.example.domain.repository.CreateCategoryRequest
import com.example.domain.repository.CreateProductRequest
import com.example.domain.repository.CreateUnitRequest
import com.example.domain.repository.ProductCatalogLockInfo
import com.example.domain.repository.UpdateCategoryRequest
import com.example.domain.repository.UpdateProductRequest
import com.example.domain.repository.UpdateUnitConversionRequest
import com.example.domain.repository.UpdateUnitRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import java.math.BigDecimal

private class CatalogTxAbortException(val error: AppResult.Error) : RuntimeException(error.message)

private class CatalogTxPermissionDeniedException(
    val entityType: AuditEntityType,
    val entityId: String,
    val summary: String
) : RuntimeException(summary)

/**
 * تنفيذ مستقل لإدارة دليل الأصناف والتصنيفات ووحدات القياس وتحويلاتها والباركود (Phase 7.2-U7-A).
 *
 * الضمانات المعمارية والأمنية والمحاسبية:
 * - عزل كامل عن [InventoryRepositoryImpl] للحفاظ عليه ضمن قائمة Zero-Touch.
 * - جميع عمليات الكتابة + فحوصات الحماية + إدراج `audit_logs` تتم داخل معاملة Room واحدة ذرية (`db.withTransaction`).
 * - جميع الاستعلامات والكتابات محمية بـ [DatabaseHolder] وبوابة التعافي (`CRITICAL_RECOVERY_UNVERIFIED`) وRBAC وعزل `storeId`.
 * - فحص التاريخ المخزني يعتمد على `stock_movement_lines` و`product_batches` وقراءة `stock_balances` الدقيقة عبر `BigDecimal`
 *   دون استخدام `CAST(qty_on_hand AS REAL)` مطلقاً، ودون كشف أي تكلفة أو WAC لأي مستدعٍ.
 * - قرار E5: يُمنع تعطيل الوحدات والتحويلات؛ يُسمح بحذف التحويل غير المستخدم فقط بعد فحص جميع المراجع.
 */
class CatalogRepositoryImpl @VisibleForTesting internal constructor(
    private val databaseHolder: DatabaseHolder,
    private val beforeAuditInsertHook: (() -> Unit)?
) : CatalogRepository {

    constructor(databaseHolder: DatabaseHolder) : this(
        databaseHolder = databaseHolder,
        beforeAuditInsertHook = null
    )

    override val isRecoveryUnverified: StateFlow<Boolean>
        get() = databaseHolder.isRecoveryUnverified

    // ======================== التصنيفات (Categories) ========================

    override fun observeCategories(storeId: String): Flow<List<ProductCategory>> =
        databaseHolder.observe { db ->
            db.catalogDao().observeCategories(storeId).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getCategories(
        actor: UserAccount,
        storeId: String
    ): AppResult<List<ProductCategory>> {
        checkReadAccess(actor, storeId, AuditEntityType.PRODUCT, storeId)?.let { return it }
        return executeRead(actor, storeId) { db ->
            verifyPersistedActorReadAccess(db, actor, storeId)
            db.catalogDao().getCategories(storeId).map { it.toDomain() }
        }
    }

    override suspend fun createCategory(
        actor: UserAccount,
        request: CreateCategoryRequest
    ): AppResult<ProductCategory> {
        checkWriteAccess(
            actor = actor,
            storeId = request.storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = request.storeId,
            deniedSummary = "محاولة غير مصرح بها لإضافة تصنيف منتجات"
        )?.let { return it }

        val cleanName = request.name.trim()
        if (cleanName.length < 2) {
            return AppResult.Error("اسم التصنيف مطلوب (حرفان على الأقل).", AppErrorCode.VALIDATION_ERROR)
        }
        val cleanDescription = request.description.trim()
        val cleanParentId = request.parentCategoryId?.trim()?.takeIf { it.isNotEmpty() }
        val now = System.currentTimeMillis()
        val entity = ProductCategoryEntity(
            categoryId = ArabicFormatters.generateRecordId("CAT"),
            storeId = request.storeId,
            name = cleanName,
            description = cleanDescription,
            parentCategoryId = cleanParentId,
            sortOrder = request.sortOrder,
            isActive = true,
            createdAt = now,
            updatedAt = now
        )

        return executeWriteTransaction(
            actor = actor,
            storeId = request.storeId,
            defaultDuplicateMessage = "تعذر إنشاء التصنيف. تحقق من عدم تكرار الاسم داخل المتجر."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = request.storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = request.storeId,
                deniedSummary = "محاولة غير مصرح بها لإضافة تصنيف منتجات"
            )
            val catalogDao = db.catalogDao()
            if (catalogDao.getCategoryByName(request.storeId, cleanName) != null) {
                throw CatalogTxAbortException(
                    AppResult.Error("يوجد تصنيف آخر بنفس الاسم \"$cleanName\" داخل هذا المتجر.", AppErrorCode.DUPLICATE_RECORD)
                )
            }
            if (cleanParentId != null) {
                val parent = catalogDao.getCategoryById(request.storeId, cleanParentId)
                    ?: throw CatalogTxAbortException(
                        AppResult.Error("التصنيف الأب غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                    )
                if (!parent.isActive) {
                    throw CatalogTxAbortException(
                        AppResult.Error("لا يمكن ربط تصنيف جديد بتصنيف أب غير نشط.", AppErrorCode.VALIDATION_ERROR)
                    )
                }
            }
            val projectedTree = catalogDao.getCategories(request.storeId) + entity
            if (!isCategoryTreeAcyclicAndValid(projectedTree)) {
                throw CatalogTxAbortException(
                    AppResult.Error("هيكل شجرة التصنيفات غير صالح أو يحتوي على دورة مرجعية.", AppErrorCode.VALIDATION_ERROR)
                )
            }

            catalogDao.insertCategory(entity)
            insertAuditLogInTx(
                db = db,
                storeId = request.storeId,
                actor = actor,
                action = AuditAction.CATEGORY_CREATED,
                entityType = AuditEntityType.PRODUCT,
                entityId = entity.categoryId,
                summary = "إنشاء تصنيف منتجات \"$cleanName\"",
                financialAmount = null,
                timestamp = now
            )
            entity.toDomain()
        }
    }

    override suspend fun updateCategory(
        actor: UserAccount,
        request: UpdateCategoryRequest
    ): AppResult<ProductCategory> {
        checkWriteAccess(
            actor = actor,
            storeId = request.storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = request.categoryId,
            deniedSummary = "محاولة غير مصرح بها لتعديل تصنيف منتجات"
        )?.let { return it }

        val cleanName = request.name.trim()
        if (cleanName.length < 2) {
            return AppResult.Error("اسم التصنيف مطلوب (حرفان على الأقل).", AppErrorCode.VALIDATION_ERROR)
        }
        val cleanDescription = request.description.trim()
        val cleanParentId = request.parentCategoryId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanParentId == request.categoryId) {
            return AppResult.Error("لا يمكن تعيين التصنيف كأب لنفسه.", AppErrorCode.VALIDATION_ERROR)
        }
        val now = System.currentTimeMillis()

        return executeWriteTransaction(
            actor = actor,
            storeId = request.storeId,
            defaultDuplicateMessage = "تعذر تعديل التصنيف. تحقق من عدم تكرار الاسم داخل المتجر."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = request.storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = request.categoryId,
                deniedSummary = "محاولة غير مصرح بها لتعديل تصنيف منتجات"
            )
            val catalogDao = db.catalogDao()
            val existing = catalogDao.getCategoryById(request.storeId, request.categoryId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("التصنيف المطلوب غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )

            val duplicate = catalogDao.getCategoryByName(request.storeId, cleanName)
            if (duplicate != null && duplicate.categoryId != existing.categoryId) {
                throw CatalogTxAbortException(
                    AppResult.Error("يوجد تصنيف آخر بنفس الاسم \"$cleanName\" داخل هذا المتجر.", AppErrorCode.DUPLICATE_RECORD)
                )
            }

            if (cleanParentId != null) {
                val parent = catalogDao.getCategoryById(request.storeId, cleanParentId)
                    ?: throw CatalogTxAbortException(
                        AppResult.Error("التصنيف الأب غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                    )
                if (cleanParentId != existing.parentCategoryId && !parent.isActive) {
                    throw CatalogTxAbortException(
                        AppResult.Error("لا يمكن نقل التصنيف تحت تصنيف أب غير نشط.", AppErrorCode.VALIDATION_ERROR)
                    )
                }
            }

            val updatedEntity = existing.copy(
                name = cleanName,
                description = cleanDescription,
                parentCategoryId = cleanParentId,
                sortOrder = request.sortOrder,
                isActive = request.isActive,
                updatedAt = now
            )

            // التحقق الحتمي من خلو الشجرة من أي دورة (مباشرة أو متعددة المستويات) وتوافقها مع النسخ الاحتياطي V3
            val allCategories = catalogDao.getCategories(request.storeId)
            val projectedTree = allCategories.map {
                if (it.categoryId == existing.categoryId) updatedEntity else it
            }
            if (!isCategoryTreeAcyclicAndValid(projectedTree)) {
                throw CatalogTxAbortException(
                    AppResult.Error("لا يمكن ربط التصنيف بهذا الأب لأن ذلك يُنشئ دورة مرجعية في شجرة التصنيفات.", AppErrorCode.VALIDATION_ERROR)
                )
            }

            val updatedRows = catalogDao.updateCategoryScoped(
                storeId = request.storeId,
                categoryId = existing.categoryId,
                name = updatedEntity.name,
                description = updatedEntity.description,
                parentCategoryId = updatedEntity.parentCategoryId,
                sortOrder = updatedEntity.sortOrder,
                isActive = updatedEntity.isActive,
                updatedAt = now
            )
            if (updatedRows != 1) {
                throw CatalogTxAbortException(
                    AppResult.Error("تعذر تحديث التصنيف المطلوب.", AppErrorCode.DATABASE_ERROR)
                )
            }

            insertAuditLogInTx(
                db = db,
                storeId = request.storeId,
                actor = actor,
                action = AuditAction.CATEGORY_UPDATED,
                entityType = AuditEntityType.PRODUCT,
                entityId = existing.categoryId,
                summary = "تعديل تصنيف المنتجات \"${existing.name}\" إلى \"$cleanName\"",
                financialAmount = null,
                timestamp = now
            )
            updatedEntity.toDomain()
        }
    }

    // ======================== وحدات القياس (Units of Measure) ========================

    override fun observeUnits(storeId: String): Flow<List<UnitOfMeasure>> =
        databaseHolder.observe { db ->
            db.catalogDao().observeUnits(storeId).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getUnits(
        actor: UserAccount,
        storeId: String
    ): AppResult<List<UnitOfMeasure>> {
        checkReadAccess(actor, storeId, AuditEntityType.PRODUCT, storeId)?.let { return it }
        return executeRead(actor, storeId) { db ->
            verifyPersistedActorReadAccess(db, actor, storeId)
            db.catalogDao().getUnits(storeId).map { it.toDomain() }
        }
    }

    override suspend fun createUnit(
        actor: UserAccount,
        request: CreateUnitRequest
    ): AppResult<UnitOfMeasure> {
        checkWriteAccess(
            actor = actor,
            storeId = request.storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = request.storeId,
            deniedSummary = "محاولة غير مصرح بها لإضافة وحدة قياس"
        )?.let { return it }

        val cleanCode = request.code.trim().uppercase()
        val cleanName = request.nameAr.trim()
        if (cleanCode.length < 2 || cleanName.isEmpty()) {
            return AppResult.Error("رمز وحدة القياس (حرفان على الأقل) واسمها العربي مطلوبان.", AppErrorCode.VALIDATION_ERROR)
        }
        val now = System.currentTimeMillis()
        val entity = UnitOfMeasureEntity(
            unitId = ArabicFormatters.generateRecordId("UOM"),
            storeId = request.storeId,
            code = cleanCode,
            nameAr = cleanName,
            allowFractionalQty = request.allowFractionalQty,
            isActive = true,
            createdAt = now,
            updatedAt = now
        )

        return executeWriteTransaction(
            actor = actor,
            storeId = request.storeId,
            defaultDuplicateMessage = "تعذر إضافة وحدة القياس. تحقق من عدم تكرار الرمز أو الاسم داخل المتجر."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = request.storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = request.storeId,
                deniedSummary = "محاولة غير مصرح بها لإضافة وحدة قياس"
            )
            val catalogDao = db.catalogDao()
            if (catalogDao.getUnitByCode(request.storeId, cleanCode) != null) {
                throw CatalogTxAbortException(
                    AppResult.Error("رمز وحدة القياس \"$cleanCode\" مسجّل مسبقاً في هذا المتجر.", AppErrorCode.DUPLICATE_RECORD)
                )
            }
            if (catalogDao.getUnitByNameAr(request.storeId, cleanName) != null) {
                throw CatalogTxAbortException(
                    AppResult.Error("اسم وحدة القياس \"$cleanName\" مسجّل مسبقاً في هذا المتجر.", AppErrorCode.DUPLICATE_RECORD)
                )
            }

            catalogDao.insertUnit(entity)
            insertAuditLogInTx(
                db = db,
                storeId = request.storeId,
                actor = actor,
                action = AuditAction.UOM_CREATED,
                entityType = AuditEntityType.PRODUCT,
                entityId = entity.unitId,
                summary = "إضافة وحدة قياس \"$cleanName\" ($cleanCode)",
                financialAmount = null,
                timestamp = now
            )
            entity.toDomain()
        }
    }

    override suspend fun updateUnit(
        actor: UserAccount,
        request: UpdateUnitRequest
    ): AppResult<UnitOfMeasure> {
        checkWriteAccess(
            actor = actor,
            storeId = request.storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = request.unitId,
            deniedSummary = "محاولة غير مصرح بها لتعديل وحدة قياس"
        )?.let { return it }

        // قرار E5 المعتمد: يُمنع تعطيل وحدات القياس في U7 للحفاظ على سلامة الترحيل دون تعديل InventoryRepositoryImpl
        if (!request.isActive) {
            return AppResult.Error(
                message = "يُمنع تعطيل وحدات القياس في هذه المرحلة حفاظاً على سلامة ترحيل المخزون (قرار E5).",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }

        val cleanCode = request.code.trim().uppercase()
        val cleanName = request.nameAr.trim()
        if (cleanCode.length < 2 || cleanName.isEmpty()) {
            return AppResult.Error("رمز وحدة القياس (حرفان على الأقل) واسمها العربي مطلوبان.", AppErrorCode.VALIDATION_ERROR)
        }
        val now = System.currentTimeMillis()

        return executeWriteTransaction(
            actor = actor,
            storeId = request.storeId,
            defaultDuplicateMessage = "تعذر تعديل وحدة القياس. تحقق من عدم تكرار الرمز أو الاسم داخل المتجر."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = request.storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = request.unitId,
                deniedSummary = "محاولة غير مصرح بها لتعديل وحدة قياس"
            )
            val catalogDao = db.catalogDao()
            val existing = catalogDao.getUnitById(request.storeId, request.unitId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("وحدة القياس المطلوبة غير موجودة في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )

            val dupCode = catalogDao.getUnitByCode(request.storeId, cleanCode)
            if (dupCode != null && dupCode.unitId != existing.unitId) {
                throw CatalogTxAbortException(
                    AppResult.Error("رمز وحدة القياس \"$cleanCode\" مستخدم لوحدة أخرى في هذا المتجر.", AppErrorCode.DUPLICATE_RECORD)
                )
            }
            val dupName = catalogDao.getUnitByNameAr(request.storeId, cleanName)
            if (dupName != null && dupName.unitId != existing.unitId) {
                throw CatalogTxAbortException(
                    AppResult.Error("اسم وحدة القياس \"$cleanName\" مستخدم لوحدة أخرى في هذا المتجر.", AppErrorCode.DUPLICATE_RECORD)
                )
            }

            val updatedRows = catalogDao.updateUnitScoped(
                storeId = request.storeId,
                unitId = existing.unitId,
                code = cleanCode,
                nameAr = cleanName,
                allowFractionalQty = request.allowFractionalQty,
                updatedAt = now
            )
            if (updatedRows != 1) {
                throw CatalogTxAbortException(
                    AppResult.Error("تعذر تحديث وحدة القياس المطلوبة.", AppErrorCode.DATABASE_ERROR)
                )
            }

            insertAuditLogInTx(
                db = db,
                storeId = request.storeId,
                actor = actor,
                action = AuditAction.UOM_UPDATED,
                entityType = AuditEntityType.PRODUCT,
                entityId = existing.unitId,
                summary = "تعديل وحدة القياس \"${existing.nameAr}\" (${existing.code}) إلى \"$cleanName\" ($cleanCode)",
                financialAmount = null,
                timestamp = now
            )
            existing.copy(
                code = cleanCode,
                nameAr = cleanName,
                allowFractionalQty = request.allowFractionalQty,
                updatedAt = now
            ).toDomain()
        }
    }

    // ======================== الأصناف (Products) ========================

    override fun observeProducts(storeId: String, includeArchived: Boolean): Flow<List<Product>> =
        databaseHolder.observe { db ->
            db.catalogDao().observeProducts(storeId, includeArchived).map { list -> list.map { it.toDomain() } }
        }

    override fun searchProducts(
        storeId: String,
        query: String,
        includeArchived: Boolean
    ): Flow<List<Product>> =
        databaseHolder.observe { db ->
            db.catalogDao().searchProducts(storeId, query.trim(), includeArchived)
                .map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getProductById(
        actor: UserAccount,
        storeId: String,
        productId: String
    ): AppResult<Product?> {
        checkReadAccess(actor, storeId, AuditEntityType.PRODUCT, productId)?.let { return it }
        return executeRead(actor, storeId) { db ->
            verifyPersistedActorReadAccess(db, actor, storeId)
            db.catalogDao().getProductById(storeId, productId)?.toDomain()
        }
    }

    override suspend fun getProductLockInfo(
        actor: UserAccount,
        storeId: String,
        productId: String
    ): AppResult<ProductCatalogLockInfo> {
        checkReadAccess(actor, storeId, AuditEntityType.PRODUCT, productId)?.let { return it }
        return executeRead(actor, storeId) { db ->
            verifyPersistedActorReadAccess(db, actor, storeId)
            val catalogDao = db.catalogDao()
            val product = catalogDao.getProductById(storeId, productId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("الصنف المطلوب غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )
            val hasHistory = hasProductStockHistory(catalogDao, storeId, product.productId)
            val usedUnitIds = catalogDao.getUsedUnitIdsInMovementLines(storeId, product.productId).toSet()
            val conversions = catalogDao.getUnitConversions(storeId, product.productId)
            val barcodes = catalogDao.getBarcodesForProduct(storeId, product.productId)
            val hasSecondaryConversions = conversions.any { !it.isBaseUnit }
            val hasBarcodeOnBaseUnit = barcodes.any { it.unitId == product.baseUnitId }
            ProductCatalogLockInfo(
                productId = product.productId,
                hasStockHistory = hasHistory,
                canEditBaseUnit = !hasHistory && !hasSecondaryConversions && !hasBarcodeOnBaseUnit,
                canEditTrackExpiry = !hasHistory,
                lockedConversionUnitIds = usedUnitIds + product.baseUnitId
            )
        }
    }

    override suspend fun createProduct(
        actor: UserAccount,
        request: CreateProductRequest
    ): AppResult<Product> {
        checkWriteAccess(
            actor = actor,
            storeId = request.storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = request.storeId,
            deniedSummary = "محاولة غير مصرح بها لإضافة صنف جديد"
        )?.let { return it }

        val cleanSku = request.sku.trim().uppercase()
        val cleanName = request.name.trim()
        if (cleanSku.isEmpty() || cleanName.length < 2) {
            return AppResult.Error("رمز الصنف (SKU) واسمه (حرفان على الأقل) مطلوبان.", AppErrorCode.VALIDATION_ERROR)
        }
        if (request.defaultSalePrice < BigDecimal.ZERO) {
            return AppResult.Error("سعر البيع الافتراضي لا يمكن أن يكون سالباً.", AppErrorCode.VALIDATION_ERROR)
        }
        if (request.minStockLevel < BigDecimal.ZERO) {
            return AppResult.Error("حد التنبيه للمخزون لا يمكن أن يكون سالباً.", AppErrorCode.VALIDATION_ERROR)
        }
        if (hasMoreThanFourDecimalPlaces(request.minStockLevel)) {
            return AppResult.Error("حد التنبيه للمخزون لا يمكن أن يتجاوز 4 خانات عشرية.", AppErrorCode.VALIDATION_ERROR)
        }
        if (request.taxRatePercent != null && (request.taxRatePercent < BigDecimal.ZERO || request.taxRatePercent > BigDecimal("100"))) {
            return AppResult.Error("نسبة الضريبة يجب أن تكون بين 0 و 100.", AppErrorCode.VALIDATION_ERROR)
        }

        val now = System.currentTimeMillis()
        val productId = ArabicFormatters.generateRecordId("PRD")
        val normalizedSalePrice = request.defaultSalePrice.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)
        val normalizedMinStock = WacCalculator.normalizeQty(request.minStockLevel)
        val normalizedTax = request.taxRatePercent?.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)
        val cleanCategoryId = request.categoryId?.trim()?.takeIf { it.isNotEmpty() }

        return executeWriteTransaction(
            actor = actor,
            storeId = request.storeId,
            defaultDuplicateMessage = "تعذر حفظ الصنف. تحقق من عدم تكرار رمز SKU أو الباركود داخل المتجر."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = request.storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = request.storeId,
                deniedSummary = "محاولة غير مصرح بها لإضافة صنف جديد"
            )
            val catalogDao = db.catalogDao()

            if (catalogDao.getProductBySku(request.storeId, cleanSku) != null) {
                throw CatalogTxAbortException(
                    AppResult.Error("رمز الصنف (SKU: $cleanSku) مستخدم مسبقاً في هذا المتجر.", AppErrorCode.DUPLICATE_RECORD)
                )
            }
            val baseUnit = catalogDao.getUnitById(request.storeId, request.baseUnitId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("وحدة القياس الأساسية غير موجودة في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )
            if (!baseUnit.isActive) {
                throw CatalogTxAbortException(
                    AppResult.Error("وحدة القياس الأساسية غير نشطة.", AppErrorCode.VALIDATION_ERROR)
                )
            }
            if (cleanCategoryId != null) {
                val category = catalogDao.getCategoryById(request.storeId, cleanCategoryId)
                    ?: throw CatalogTxAbortException(
                        AppResult.Error("التصنيف المحدد غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                    )
                if (!category.isActive) {
                    throw CatalogTxAbortException(
                        AppResult.Error("لا يمكن ربط الصنف بتصنيف غير نشط.", AppErrorCode.VALIDATION_ERROR)
                    )
                }
            }

            val productEntity = ProductEntity(
                productId = productId,
                storeId = request.storeId,
                categoryId = cleanCategoryId,
                sku = cleanSku,
                name = cleanName,
                description = request.description.trim(),
                baseUnitId = request.baseUnitId,
                defaultSalePrice = normalizedSalePrice,
                taxRatePercent = normalizedTax,
                minStockLevel = normalizedMinStock,
                trackExpiry = request.trackExpiry,
                allowFractionalQty = request.allowFractionalQty,
                isActive = true,
                isArchived = false,
                createdAt = now,
                updatedAt = now
            )
            catalogDao.insertProduct(productEntity)

            val seenConversionUnits = LinkedHashSet<String>()
            seenConversionUnits.add(request.baseUnitId)

            var hasCustomDefaultPurchase = false
            var hasCustomDefaultSale = false
            val secondaryConversions = mutableListOf<ProductUnitConversionEntity>()

            for (conv in request.additionalConversions) {
                if (conv.unitId == request.baseUnitId) continue
                if (!seenConversionUnits.add(conv.unitId)) {
                    throw CatalogTxAbortException(
                        AppResult.Error("تكرار نفس وحدة القياس ضمن تحويلات الصنف غير مسموح.", AppErrorCode.DUPLICATE_RECORD)
                    )
                }
                if (conv.factorToBase <= BigDecimal.ZERO) {
                    throw CatalogTxAbortException(
                        AppResult.Error("معامل التحويل يجب أن يكون أكبر من صفر.", AppErrorCode.VALIDATION_ERROR)
                    )
                }
                if (hasMoreThanFourDecimalPlaces(conv.factorToBase)) {
                    throw CatalogTxAbortException(
                        AppResult.Error("معامل التحويل لا يمكن أن يتجاوز 4 خانات عشرية.", AppErrorCode.VALIDATION_ERROR)
                    )
                }
                if (conv.salePrice < BigDecimal.ZERO) {
                    throw CatalogTxAbortException(
                        AppResult.Error("سعر بيع الوحدة لا يمكن أن يكون سالباً.", AppErrorCode.VALIDATION_ERROR)
                    )
                }
                val convUnit = catalogDao.getUnitById(request.storeId, conv.unitId)
                    ?: throw CatalogTxAbortException(
                        AppResult.Error("وحدة العبوة غير موجودة في هذا المتجر.", AppErrorCode.NOT_FOUND)
                    )
                if (!convUnit.isActive) {
                    throw CatalogTxAbortException(
                        AppResult.Error("وحدة العبوة المحددة غير نشطة.", AppErrorCode.VALIDATION_ERROR)
                    )
                }
                val isDefPurchase = conv.isDefaultPurchaseUnit && !hasCustomDefaultPurchase
                if (isDefPurchase) hasCustomDefaultPurchase = true
                val isDefSale = conv.isDefaultSaleUnit && !hasCustomDefaultSale
                if (isDefSale) hasCustomDefaultSale = true

                secondaryConversions.add(
                    ProductUnitConversionEntity(
                        conversionId = ArabicFormatters.generateRecordId("PUC"),
                        storeId = request.storeId,
                        productId = productId,
                        unitId = conv.unitId,
                        factorToBase = WacCalculator.normalizeQty(conv.factorToBase),
                        isBaseUnit = false,
                        salePrice = conv.salePrice.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE),
                        isDefaultPurchaseUnit = isDefPurchase,
                        isDefaultSaleUnit = isDefSale,
                        isActive = true,
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }

            val baseConversion = ProductUnitConversionEntity(
                conversionId = ArabicFormatters.generateRecordId("PUC"),
                storeId = request.storeId,
                productId = productId,
                unitId = request.baseUnitId,
                factorToBase = WacCalculator.normalizeQty(BigDecimal.ONE),
                isBaseUnit = true,
                salePrice = normalizedSalePrice,
                isDefaultPurchaseUnit = !hasCustomDefaultPurchase,
                isDefaultSaleUnit = !hasCustomDefaultSale,
                isActive = true,
                createdAt = now,
                updatedAt = now
            )
            val allConversions = listOf(baseConversion) + secondaryConversions
            catalogDao.insertUnitConversions(allConversions)

            val seenBarcodes = LinkedHashSet<String>()
            var primaryAssigned = false
            val barcodeEntities = request.barcodes.map { b ->
                val cleanBarcode = validateAndCleanBarcode(b.barcode)
                if (!seenBarcodes.add(cleanBarcode)) {
                    throw CatalogTxAbortException(
                        AppResult.Error("الباركود \"$cleanBarcode\" مكرر ضمن نفس الطلب.", AppErrorCode.DUPLICATE_RECORD)
                    )
                }
                if (allConversions.none { it.unitId == b.unitId }) {
                    throw CatalogTxAbortException(
                        AppResult.Error("الباركود مرتبط بوحدة غير مفعّلة لهذا الصنف.", AppErrorCode.VALIDATION_ERROR)
                    )
                }
                if (catalogDao.findByBarcode(request.storeId, cleanBarcode) != null) {
                    throw CatalogTxAbortException(
                        AppResult.Error("الباركود \"$cleanBarcode\" مسجّل مسبقاً لصنف آخر في هذا المتجر.", AppErrorCode.DUPLICATE_RECORD)
                    )
                }
                val markPrimary = b.isPrimary && !primaryAssigned
                if (markPrimary) primaryAssigned = true
                ProductBarcodeEntity(
                    barcodeId = ArabicFormatters.generateRecordId("BRC"),
                    storeId = request.storeId,
                    productId = productId,
                    unitId = b.unitId,
                    barcode = cleanBarcode,
                    isPrimary = markPrimary,
                    createdAt = now
                )
            }
            if (barcodeEntities.isNotEmpty()) {
                catalogDao.insertBarcodes(barcodeEntities)
            }

            insertAuditLogInTx(
                db = db,
                storeId = request.storeId,
                actor = actor,
                action = AuditAction.PRODUCT_CREATED,
                entityType = AuditEntityType.PRODUCT,
                entityId = productId,
                summary = "إضافة صنف جديد \"$cleanName\" (SKU: $cleanSku)",
                financialAmount = normalizedSalePrice,
                timestamp = now
            )
            productEntity.toDomain()
        }
    }

    override suspend fun updateProduct(
        actor: UserAccount,
        request: UpdateProductRequest
    ): AppResult<Product> {
        checkWriteAccess(
            actor = actor,
            storeId = request.storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = request.productId,
            deniedSummary = "محاولة غير مصرح بها لتعديل بيانات صنف"
        )?.let { return it }

        val cleanSku = request.sku.trim().uppercase()
        val cleanName = request.name.trim()
        if (cleanSku.isEmpty() || cleanName.length < 2) {
            return AppResult.Error("رمز الصنف (SKU) واسمه (حرفان على الأقل) مطلوبان.", AppErrorCode.VALIDATION_ERROR)
        }
        if (request.defaultSalePrice < BigDecimal.ZERO) {
            return AppResult.Error("سعر البيع الافتراضي لا يمكن أن يكون سالباً.", AppErrorCode.VALIDATION_ERROR)
        }
        if (request.minStockLevel < BigDecimal.ZERO) {
            return AppResult.Error("حد التنبيه للمخزون لا يمكن أن يكون سالباً.", AppErrorCode.VALIDATION_ERROR)
        }
        if (hasMoreThanFourDecimalPlaces(request.minStockLevel)) {
            return AppResult.Error("حد التنبيه للمخزون لا يمكن أن يتجاوز 4 خانات عشرية.", AppErrorCode.VALIDATION_ERROR)
        }
        if (request.taxRatePercent != null && (request.taxRatePercent < BigDecimal.ZERO || request.taxRatePercent > BigDecimal("100"))) {
            return AppResult.Error("نسبة الضريبة يجب أن تكون بين 0 و 100.", AppErrorCode.VALIDATION_ERROR)
        }

        val now = System.currentTimeMillis()
        val normalizedSalePrice = request.defaultSalePrice.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)
        val normalizedMinStock = WacCalculator.normalizeQty(request.minStockLevel)
        val normalizedTax = request.taxRatePercent?.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)
        val cleanCategoryId = request.categoryId?.trim()?.takeIf { it.isNotEmpty() }

        return executeWriteTransaction(
            actor = actor,
            storeId = request.storeId,
            defaultDuplicateMessage = "تعذر تعديل الصنف. تحقق من عدم تكرار رمز SKU داخل المتجر."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = request.storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = request.productId,
                deniedSummary = "محاولة غير مصرح بها لتعديل بيانات صنف"
            )
            val catalogDao = db.catalogDao()
            val existing = catalogDao.getProductById(request.storeId, request.productId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("الصنف المطلوب غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )

            val dupSku = catalogDao.getProductBySku(request.storeId, cleanSku)
            if (dupSku != null && dupSku.productId != existing.productId) {
                throw CatalogTxAbortException(
                    AppResult.Error("رمز الصنف (SKU: $cleanSku) مستخدم لصنف آخر في هذا المتجر.", AppErrorCode.DUPLICATE_RECORD)
                )
            }

            if (cleanCategoryId != null) {
                val category = catalogDao.getCategoryById(request.storeId, cleanCategoryId)
                    ?: throw CatalogTxAbortException(
                        AppResult.Error("التصنيف المحدد غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                    )
                if (cleanCategoryId != existing.categoryId && !category.isActive) {
                    throw CatalogTxAbortException(
                        AppResult.Error("لا يمكن ربط الصنف بتصنيف غير نشط.", AppErrorCode.VALIDATION_ERROR)
                    )
                }
            }

            val targetBaseUnit = catalogDao.getUnitById(request.storeId, request.baseUnitId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("وحدة القياس الأساسية غير موجودة في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )
            if (!targetBaseUnit.isActive) {
                throw CatalogTxAbortException(
                    AppResult.Error("وحدة القياس الأساسية غير نشطة.", AppErrorCode.VALIDATION_ERROR)
                )
            }

            // فحوصات الحماية المحاسبية داخل نفس معاملة الكتابة
            val hasHistory = hasProductStockHistory(catalogDao, request.storeId, existing.productId)
            if (request.trackExpiry != existing.trackExpiry && hasHistory) {
                throw CatalogTxAbortException(
                    AppResult.Error(
                        message = "لا يمكن تغيير خاصية تتبع الصلاحية بعد وجود تاريخ مخزني أو أرصدة أو دفعات للصنف.",
                        code = AppErrorCode.VALIDATION_ERROR
                    )
                )
            }

            val conversions = catalogDao.getUnitConversions(request.storeId, existing.productId)
            val baseConversion = conversions.firstOrNull { it.isBaseUnit }
                ?: throw CatalogTxAbortException(
                    AppResult.Error("سجل الوحدة الأساسية غير موجود في تحويلات الصنف.", AppErrorCode.DATABASE_ERROR)
                )

            if (request.baseUnitId != existing.baseUnitId) {
                if (hasHistory) {
                    throw CatalogTxAbortException(
                        AppResult.Error(
                            message = "لا يمكن تغيير الوحدة الأساسية للصنف بعد وجود تاريخ مخزني أو أرصدة أو دفعات.",
                            code = AppErrorCode.VALIDATION_ERROR
                        )
                    )
                }
                if (conversions.any { !it.isBaseUnit }) {
                    throw CatalogTxAbortException(
                        AppResult.Error(
                            message = "لا يمكن تغيير الوحدة الأساسية مع وجود تحويلات فرعية مرتبطة؛ احذف التحويلات الفرعية غير المستخدمة أولاً.",
                            code = AppErrorCode.VALIDATION_ERROR
                        )
                    )
                }
                val barcodes = catalogDao.getBarcodesForProduct(request.storeId, existing.productId)
                if (barcodes.any { it.unitId == existing.baseUnitId }) {
                    throw CatalogTxAbortException(
                        AppResult.Error(
                            message = "لا يمكن تغيير الوحدة الأساسية لوجود باركود مرتبط بها؛ احذف الباركود المرتبط أولاً.",
                            code = AppErrorCode.VALIDATION_ERROR
                        )
                    )
                }
                val convUpdated = catalogDao.updateUnitConversionScoped(
                    storeId = request.storeId,
                    productId = existing.productId,
                    conversionId = baseConversion.conversionId,
                    unitId = request.baseUnitId,
                    factorToBase = WacCalculator.normalizeQty(BigDecimal.ONE),
                    salePrice = normalizedSalePrice,
                    isDefaultPurchaseUnit = baseConversion.isDefaultPurchaseUnit,
                    isDefaultSaleUnit = baseConversion.isDefaultSaleUnit,
                    updatedAt = now
                )
                if (convUpdated != 1) {
                    throw CatalogTxAbortException(
                        AppResult.Error("تعذر تحديث تحويل الوحدة الأساسية للصنف.", AppErrorCode.DATABASE_ERROR)
                    )
                }
            } else if (normalizedSalePrice.compareTo(baseConversion.salePrice) != 0) {
                val convUpdated = catalogDao.updateUnitConversionScoped(
                    storeId = request.storeId,
                    productId = existing.productId,
                    conversionId = baseConversion.conversionId,
                    unitId = baseConversion.unitId,
                    factorToBase = WacCalculator.normalizeQty(BigDecimal.ONE),
                    salePrice = normalizedSalePrice,
                    isDefaultPurchaseUnit = baseConversion.isDefaultPurchaseUnit,
                    isDefaultSaleUnit = baseConversion.isDefaultSaleUnit,
                    updatedAt = now
                )
                if (convUpdated != 1) {
                    throw CatalogTxAbortException(
                        AppResult.Error("تعذر مزامنة سعر البيع مع الوحدة الأساسية للصنف.", AppErrorCode.DATABASE_ERROR)
                    )
                }
            }

            val updatedRows = catalogDao.updateProductScoped(
                storeId = request.storeId,
                productId = existing.productId,
                categoryId = cleanCategoryId,
                sku = cleanSku,
                name = cleanName,
                description = request.description.trim(),
                baseUnitId = request.baseUnitId,
                defaultSalePrice = normalizedSalePrice,
                taxRatePercent = normalizedTax,
                minStockLevel = normalizedMinStock,
                trackExpiry = request.trackExpiry,
                allowFractionalQty = request.allowFractionalQty,
                updatedAt = now
            )
            if (updatedRows != 1) {
                throw CatalogTxAbortException(
                    AppResult.Error("تعذر تحديث بيانات الصنف.", AppErrorCode.DATABASE_ERROR)
                )
            }

            insertAuditLogInTx(
                db = db,
                storeId = request.storeId,
                actor = actor,
                action = AuditAction.PRODUCT_UPDATED,
                entityType = AuditEntityType.PRODUCT,
                entityId = existing.productId,
                summary = "تعديل بيانات الصنف \"$cleanName\" (SKU: $cleanSku)",
                financialAmount = normalizedSalePrice,
                timestamp = now
            )
            existing.copy(
                categoryId = cleanCategoryId,
                sku = cleanSku,
                name = cleanName,
                description = request.description.trim(),
                baseUnitId = request.baseUnitId,
                defaultSalePrice = normalizedSalePrice,
                taxRatePercent = normalizedTax,
                minStockLevel = normalizedMinStock,
                trackExpiry = request.trackExpiry,
                allowFractionalQty = request.allowFractionalQty,
                updatedAt = now
            ).toDomain()
        }
    }

    override suspend fun archiveProduct(
        actor: UserAccount,
        storeId: String,
        productId: String
    ): AppResult<Unit> {
        checkWriteAccess(
            actor = actor,
            storeId = storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = productId,
            deniedSummary = "محاولة غير مصرح بها لأرشفة صنف"
        )?.let { return it }

        val now = System.currentTimeMillis()
        return executeWriteTransaction(
            actor = actor,
            storeId = storeId,
            defaultDuplicateMessage = "تعذر أرشفة الصنف."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = productId,
                deniedSummary = "محاولة غير مصرح بها لأرشفة صنف"
            )
            val catalogDao = db.catalogDao()
            val product = catalogDao.getProductById(storeId, productId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("الصنف غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )
            if (product.isArchived) {
                throw CatalogTxAbortException(
                    AppResult.Error("الصنف \"${product.name}\" مؤرشف مسبقاً.", AppErrorCode.VALIDATION_ERROR)
                )
            }
            val rows = catalogDao.archiveProductScoped(storeId, productId, now)
            if (rows != 1) {
                throw CatalogTxAbortException(
                    AppResult.Error("تعذر أرشفة الصنف.", AppErrorCode.DATABASE_ERROR)
                )
            }
            insertAuditLogInTx(
                db = db,
                storeId = storeId,
                actor = actor,
                action = AuditAction.PRODUCT_ARCHIVED,
                entityType = AuditEntityType.PRODUCT,
                entityId = productId,
                summary = "أرشفة الصنف \"${product.name}\" (${product.sku}) مع الحفاظ على تاريخ الدفتر",
                financialAmount = null,
                timestamp = now
            )
        }
    }

    override suspend fun unarchiveProduct(
        actor: UserAccount,
        storeId: String,
        productId: String
    ): AppResult<Unit> {
        checkWriteAccess(
            actor = actor,
            storeId = storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = productId,
            deniedSummary = "محاولة غير مصرح بها لإلغاء أرشفة صنف"
        )?.let { return it }

        val now = System.currentTimeMillis()
        return executeWriteTransaction(
            actor = actor,
            storeId = storeId,
            defaultDuplicateMessage = "تعذر إلغاء أرشفة الصنف."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = productId,
                deniedSummary = "محاولة غير مصرح بها لإلغاء أرشفة صنف"
            )
            val catalogDao = db.catalogDao()
            val product = catalogDao.getProductById(storeId, productId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("الصنف غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )
            if (!product.isArchived) {
                throw CatalogTxAbortException(
                    AppResult.Error("الصنف \"${product.name}\" نشط بالفعل وليس مؤرشفاً.", AppErrorCode.VALIDATION_ERROR)
                )
            }
            val rows = catalogDao.unarchiveProductScoped(storeId, productId, now)
            if (rows != 1) {
                throw CatalogTxAbortException(
                    AppResult.Error("تعذر إلغاء أرشفة الصنف.", AppErrorCode.DATABASE_ERROR)
                )
            }
            insertAuditLogInTx(
                db = db,
                storeId = storeId,
                actor = actor,
                action = AuditAction.PRODUCT_UNARCHIVED,
                entityType = AuditEntityType.PRODUCT,
                entityId = productId,
                summary = "إلغاء أرشفة الصنف \"${product.name}\" (${product.sku}) وإعادة تفعيله",
                financialAmount = null,
                timestamp = now
            )
        }
    }

    // ======================== تحويلات الوحدات (Unit Conversions) ========================

    override fun observeUnitConversions(storeId: String, productId: String): Flow<List<ProductUnitConversion>> =
        databaseHolder.observe { db ->
            db.catalogDao().observeUnitConversions(storeId, productId).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getUnitConversions(
        actor: UserAccount,
        storeId: String,
        productId: String
    ): AppResult<List<ProductUnitConversion>> {
        checkReadAccess(actor, storeId, AuditEntityType.PRODUCT, productId)?.let { return it }
        return executeRead(actor, storeId) { db ->
            verifyPersistedActorReadAccess(db, actor, storeId)
            db.catalogDao().getUnitConversions(storeId, productId).map { it.toDomain() }
        }
    }

    override suspend fun addUnitConversion(
        actor: UserAccount,
        request: AddUnitConversionRequest
    ): AppResult<ProductUnitConversion> {
        checkWriteAccess(
            actor = actor,
            storeId = request.storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = request.productId,
            deniedSummary = "محاولة غير مصرح بها لإضافة تحويل وحدة لصنف"
        )?.let { return it }

        if (request.factorToBase <= BigDecimal.ZERO) {
            return AppResult.Error("معامل التحويل يجب أن يكون أكبر من صفر.", AppErrorCode.VALIDATION_ERROR)
        }
        if (hasMoreThanFourDecimalPlaces(request.factorToBase)) {
            return AppResult.Error("معامل التحويل لا يمكن أن يتجاوز 4 خانات عشرية.", AppErrorCode.VALIDATION_ERROR)
        }
        if (request.salePrice < BigDecimal.ZERO) {
            return AppResult.Error("سعر بيع الوحدة لا يمكن أن يكون سالباً.", AppErrorCode.VALIDATION_ERROR)
        }

        val now = System.currentTimeMillis()
        val normalizedFactor = WacCalculator.normalizeQty(request.factorToBase)
        val normalizedPrice = request.salePrice.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)

        return executeWriteTransaction(
            actor = actor,
            storeId = request.storeId,
            defaultDuplicateMessage = "هذه الوحدة مرتبطة مسبقاً بهذا الصنف."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = request.storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = request.productId,
                deniedSummary = "محاولة غير مصرح بها لإضافة تحويل وحدة لصنف"
            )
            val catalogDao = db.catalogDao()
            val product = catalogDao.getProductById(request.storeId, request.productId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("الصنف غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )
            if (request.unitId == product.baseUnitId) {
                throw CatalogTxAbortException(
                    AppResult.Error("لا يمكن إضافة الوحدة الأساسية كتحويل فرعي؛ الوحدة الأساسية مرتبطة تلقائياً.", AppErrorCode.DUPLICATE_RECORD)
                )
            }
            val unit = catalogDao.getUnitById(request.storeId, request.unitId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("وحدة القياس غير موجودة في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )
            if (!unit.isActive) {
                throw CatalogTxAbortException(
                    AppResult.Error("وحدة القياس المحددة غير نشطة.", AppErrorCode.VALIDATION_ERROR)
                )
            }
            if (catalogDao.getUnitConversionByUnit(request.storeId, product.productId, request.unitId) != null) {
                throw CatalogTxAbortException(
                    AppResult.Error("وحدة القياس \"${unit.nameAr}\" مرتبطة مسبقاً بهذا الصنف.", AppErrorCode.DUPLICATE_RECORD)
                )
            }

            if (request.isDefaultPurchaseUnit) {
                catalogDao.clearDefaultPurchaseUnitScoped(request.storeId, product.productId, now)
            }
            if (request.isDefaultSaleUnit) {
                catalogDao.clearDefaultSaleUnitScoped(request.storeId, product.productId, now)
            }

            val entity = ProductUnitConversionEntity(
                conversionId = ArabicFormatters.generateRecordId("PUC"),
                storeId = request.storeId,
                productId = product.productId,
                unitId = unit.unitId,
                factorToBase = normalizedFactor,
                isBaseUnit = false,
                salePrice = normalizedPrice,
                isDefaultPurchaseUnit = request.isDefaultPurchaseUnit,
                isDefaultSaleUnit = request.isDefaultSaleUnit,
                isActive = true,
                createdAt = now,
                updatedAt = now
            )
            catalogDao.insertUnitConversion(entity)

            insertAuditLogInTx(
                db = db,
                storeId = request.storeId,
                actor = actor,
                action = AuditAction.PRODUCT_UPDATED,
                entityType = AuditEntityType.PRODUCT,
                entityId = product.productId,
                summary = "إضافة تحويل وحدة \"${unit.nameAr}\" (${unit.code}) للصنف \"${product.name}\" بمعامل ${normalizedFactor.toPlainString()}",
                financialAmount = normalizedPrice,
                timestamp = now
            )
            entity.toDomain()
        }
    }

    override suspend fun updateUnitConversion(
        actor: UserAccount,
        request: UpdateUnitConversionRequest
    ): AppResult<ProductUnitConversion> {
        checkWriteAccess(
            actor = actor,
            storeId = request.storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = request.productId,
            deniedSummary = "محاولة غير مصرح بها لتعديل تحويل وحدة لصنف"
        )?.let { return it }

        // قرار E5 المعتمد: يُمنع تعطيل تحويلات الوحدات في U7 (تُحذف غير المستخدمة فقط)
        if (!request.isActive) {
            return AppResult.Error(
                message = "يُمنع تعطيل تحويلات الوحدات في هذه المرحلة (قرار E5)؛ يمكن حذف التحويل غير المستخدم فقط.",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }
        if (request.factorToBase <= BigDecimal.ZERO) {
            return AppResult.Error("معامل التحويل يجب أن يكون أكبر من صفر.", AppErrorCode.VALIDATION_ERROR)
        }
        if (hasMoreThanFourDecimalPlaces(request.factorToBase)) {
            return AppResult.Error("معامل التحويل لا يمكن أن يتجاوز 4 خانات عشرية.", AppErrorCode.VALIDATION_ERROR)
        }
        if (request.salePrice < BigDecimal.ZERO) {
            return AppResult.Error("سعر بيع الوحدة لا يمكن أن يكون سالباً.", AppErrorCode.VALIDATION_ERROR)
        }

        val now = System.currentTimeMillis()
        val normalizedFactor = WacCalculator.normalizeQty(request.factorToBase)
        val normalizedPrice = request.salePrice.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)

        return executeWriteTransaction(
            actor = actor,
            storeId = request.storeId,
            defaultDuplicateMessage = "تعذر تعديل تحويل الوحدة."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = request.storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = request.productId,
                deniedSummary = "محاولة غير مصرح بها لتعديل تحويل وحدة لصنف"
            )
            val catalogDao = db.catalogDao()
            val product = catalogDao.getProductById(request.storeId, request.productId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("الصنف غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )
            val existing = catalogDao.getUnitConversionById(request.storeId, request.productId, request.conversionId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("تحويل الوحدة المطلوب غير موجود لهذا الصنف.", AppErrorCode.NOT_FOUND)
                )

            if (existing.isBaseUnit) {
                if (normalizedFactor.compareTo(WacCalculator.normalizeQty(BigDecimal.ONE)) != 0) {
                    throw CatalogTxAbortException(
                        AppResult.Error("معامل تحويل الوحدة الأساسية يجب أن يبقى 1.0000 دائماً.", AppErrorCode.VALIDATION_ERROR)
                    )
                }
            } else if (normalizedFactor.compareTo(existing.factorToBase) != 0) {
                // قفل factorToBase داخل المعاملة بعد استخدام التحويل في أي حركة مخزون
                val usedInStore = catalogDao.countMovementLinesForProductUnit(
                    request.storeId,
                    product.productId,
                    existing.unitId
                )
                val usedAny = catalogDao.countAnyMovementLinesForProductUnit(
                    product.productId,
                    existing.unitId
                )
                if (usedInStore > 0 || usedAny > 0) {
                    throw CatalogTxAbortException(
                        AppResult.Error(
                            message = "لا يمكن تعديل معامل التحويل (factorToBase) بعد استخدام هذه الوحدة في حركات المخزون.",
                            code = AppErrorCode.VALIDATION_ERROR
                        )
                    )
                }
            }

            // الحفاظ على وجود وحدة افتراضية واحدة على الأقل للشراء والبيع
            var finalDefaultPurchase = request.isDefaultPurchaseUnit
            var finalDefaultSale = request.isDefaultSaleUnit

            if (finalDefaultPurchase && !existing.isDefaultPurchaseUnit) {
                catalogDao.clearDefaultPurchaseUnitScoped(request.storeId, product.productId, now)
            } else if (!finalDefaultPurchase && existing.isDefaultPurchaseUnit) {
                if (existing.isBaseUnit) {
                    val others = catalogDao.getUnitConversions(request.storeId, product.productId)
                        .filter { it.conversionId != existing.conversionId }
                    if (others.none { it.isDefaultPurchaseUnit }) {
                        finalDefaultPurchase = true
                    }
                } else {
                    catalogDao.setBaseAsDefaultPurchaseUnitScoped(request.storeId, product.productId, now)
                }
            }

            if (finalDefaultSale && !existing.isDefaultSaleUnit) {
                catalogDao.clearDefaultSaleUnitScoped(request.storeId, product.productId, now)
            } else if (!finalDefaultSale && existing.isDefaultSaleUnit) {
                if (existing.isBaseUnit) {
                    val others = catalogDao.getUnitConversions(request.storeId, product.productId)
                        .filter { it.conversionId != existing.conversionId }
                    if (others.none { it.isDefaultSaleUnit }) {
                        finalDefaultSale = true
                    }
                } else {
                    catalogDao.setBaseAsDefaultSaleUnitScoped(request.storeId, product.productId, now)
                }
            }

            val rows = catalogDao.updateUnitConversionScoped(
                storeId = request.storeId,
                productId = product.productId,
                conversionId = existing.conversionId,
                unitId = existing.unitId,
                factorToBase = normalizedFactor,
                salePrice = normalizedPrice,
                isDefaultPurchaseUnit = finalDefaultPurchase,
                isDefaultSaleUnit = finalDefaultSale,
                updatedAt = now
            )
            if (rows != 1) {
                throw CatalogTxAbortException(
                    AppResult.Error("تعذر تحديث تحويل الوحدة.", AppErrorCode.DATABASE_ERROR)
                )
            }

            // مزامنة سعر البيع الافتراضي على بطاقة الصنف عند تعديل سعر الوحدة الأساسية
            if (existing.isBaseUnit && normalizedPrice.compareTo(product.defaultSalePrice) != 0) {
                val productRows = catalogDao.updateProductDefaultSalePriceScoped(
                    storeId = request.storeId,
                    productId = product.productId,
                    defaultSalePrice = normalizedPrice,
                    updatedAt = now
                )
                if (productRows != 1) {
                    throw CatalogTxAbortException(
                        AppResult.Error("تعذر مزامنة سعر البيع الافتراضي للصنف.", AppErrorCode.DATABASE_ERROR)
                    )
                }
            }

            insertAuditLogInTx(
                db = db,
                storeId = request.storeId,
                actor = actor,
                action = AuditAction.PRODUCT_UPDATED,
                entityType = AuditEntityType.PRODUCT,
                entityId = product.productId,
                summary = "تعديل تحويل الوحدة (${existing.unitId}) للصنف \"${product.name}\" — المعامل: ${normalizedFactor.toPlainString()}، السعر: ${normalizedPrice.toPlainString()}",
                financialAmount = normalizedPrice,
                timestamp = now
            )
            existing.copy(
                factorToBase = normalizedFactor,
                salePrice = normalizedPrice,
                isDefaultPurchaseUnit = finalDefaultPurchase,
                isDefaultSaleUnit = finalDefaultSale,
                updatedAt = now
            ).toDomain()
        }
    }

    override suspend fun deleteUnusedUnitConversion(
        actor: UserAccount,
        storeId: String,
        productId: String,
        conversionId: String
    ): AppResult<Unit> {
        checkWriteAccess(
            actor = actor,
            storeId = storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = productId,
            deniedSummary = "محاولة غير مصرح بها لحذف تحويل وحدة لصنف"
        )?.let { return it }

        val now = System.currentTimeMillis()
        return executeWriteTransaction(
            actor = actor,
            storeId = storeId,
            defaultDuplicateMessage = "تعذر حذف تحويل الوحدة."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = productId,
                deniedSummary = "محاولة غير مصرح بها لحذف تحويل وحدة لصنف"
            )
            val catalogDao = db.catalogDao()
            val product = catalogDao.getProductById(storeId, productId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("الصنف غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )
            val existing = catalogDao.getUnitConversionById(storeId, productId, conversionId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("تحويل الوحدة المطلوب غير موجود لهذا الصنف.", AppErrorCode.NOT_FOUND)
                )

            // فحص شامل لجميع مراجع التحويل داخل Schema v3 ضمن نفس المعاملة:
            // 1. الوحدة الأساسية على product_unit_conversions و products.base_unit_id
            if (existing.isBaseUnit ||
                existing.unitId == product.baseUnitId ||
                catalogDao.countProductBaseUnitReference(storeId, productId, existing.unitId) > 0
            ) {
                throw CatalogTxAbortException(
                    AppResult.Error("لا يمكن حذف تحويل الوحدة الأساسية للصنف.", AppErrorCode.VALIDATION_ERROR)
                )
            }

            // 2. مراجع الوحدة الافتراضية للشراء أو البيع على التحويل نفسه
            if (existing.isDefaultPurchaseUnit || existing.isDefaultSaleUnit) {
                throw CatalogTxAbortException(
                    AppResult.Error(
                        message = "لا يمكن حذف التحويل لأنه معيّن كوحدة افتراضية للشراء أو البيع؛ انقل الافتراضي لوحدة أخرى أولاً.",
                        code = AppErrorCode.VALIDATION_ERROR
                    )
                )
            }

            // 3. مراجع سطور دفتر المخزون stock_movement_lines (على مستوى المتجر والشامل)
            if (catalogDao.countMovementLinesForProductUnit(storeId, productId, existing.unitId) > 0 ||
                catalogDao.countAnyMovementLinesForProductUnit(productId, existing.unitId) > 0
            ) {
                throw CatalogTxAbortException(
                    AppResult.Error(
                        message = "لا يمكن حذف هذا التحويل لوجود حركات مخزون تاريخية مسجّلة بهذه الوحدة.",
                        code = AppErrorCode.VALIDATION_ERROR
                    )
                )
            }

            // 4. مراجع جدول الباركود product_barcodes (على مستوى المتجر والشامل)
            if (catalogDao.countBarcodesForProductUnit(storeId, productId, existing.unitId) > 0 ||
                catalogDao.countAnyBarcodesForProductUnit(productId, existing.unitId) > 0
            ) {
                throw CatalogTxAbortException(
                    AppResult.Error(
                        message = "لا يمكن حذف هذا التحويل لوجود باركود مرتبط بهذه الوحدة؛ احذف الباركود المرتبط أولاً.",
                        code = AppErrorCode.VALIDATION_ERROR
                    )
                )
            }

            val deletedRows = catalogDao.deleteUnitConversionScoped(storeId, productId, conversionId)
            if (deletedRows != 1) {
                throw CatalogTxAbortException(
                    AppResult.Error("تعذر حذف تحويل الوحدة.", AppErrorCode.DATABASE_ERROR)
                )
            }

            insertAuditLogInTx(
                db = db,
                storeId = storeId,
                actor = actor,
                action = AuditAction.PRODUCT_UPDATED,
                entityType = AuditEntityType.PRODUCT,
                entityId = productId,
                summary = "حذف تحويل وحدة غير مستخدم (${existing.unitId}) من الصنف \"${product.name}\"",
                financialAmount = null,
                timestamp = now
            )
        }
    }

    // ======================== الباركود (Barcodes) ========================

    override fun observeBarcodes(storeId: String, productId: String): Flow<List<ProductBarcode>> =
        databaseHolder.observe { db ->
            db.catalogDao().observeBarcodes(storeId, productId).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getBarcodes(
        actor: UserAccount,
        storeId: String,
        productId: String
    ): AppResult<List<ProductBarcode>> {
        checkReadAccess(actor, storeId, AuditEntityType.PRODUCT, productId)?.let { return it }
        return executeRead(actor, storeId) { db ->
            verifyPersistedActorReadAccess(db, actor, storeId)
            db.catalogDao().getBarcodesForProduct(storeId, productId).map { it.toDomain() }
        }
    }

    override suspend fun findProductByBarcode(
        actor: UserAccount,
        storeId: String,
        barcode: String
    ): AppResult<Pair<Product, ProductBarcode>?> {
        checkReadAccess(actor, storeId, AuditEntityType.PRODUCT, storeId)?.let { return it }
        val clean = barcode.trim()
        if (clean.isEmpty()) return AppResult.Success(null)
        return executeRead(actor, storeId) { db ->
            verifyPersistedActorReadAccess(db, actor, storeId)
            val catalogDao = db.catalogDao()
            val barcodeEntity = catalogDao.findByBarcode(storeId, clean) ?: return@executeRead null
            val productEntity = catalogDao.getProductById(storeId, barcodeEntity.productId)
                ?: return@executeRead null
            productEntity.toDomain() to barcodeEntity.toDomain()
        }
    }

    override suspend fun addBarcode(
        actor: UserAccount,
        request: AddBarcodeRequest
    ): AppResult<ProductBarcode> {
        checkWriteAccess(
            actor = actor,
            storeId = request.storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = request.productId,
            deniedSummary = "محاولة غير مصرح بها لإضافة باركود لصنف"
        )?.let { return it }

        val cleanBarcode = try {
            validateAndCleanBarcode(request.barcode)
        } catch (e: CatalogTxAbortException) {
            return e.error
        }
        val now = System.currentTimeMillis()

        return executeWriteTransaction(
            actor = actor,
            storeId = request.storeId,
            defaultDuplicateMessage = "الباركود \"$cleanBarcode\" مسجّل مسبقاً داخل هذا المتجر."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = request.storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = request.productId,
                deniedSummary = "محاولة غير مصرح بها لإضافة باركود لصنف"
            )
            val catalogDao = db.catalogDao()
            val product = catalogDao.getProductById(request.storeId, request.productId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("الصنف غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )
            val conversion = catalogDao.getUnitConversionByUnit(request.storeId, product.productId, request.unitId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("الوحدة المحددة غير مرتبطة بهذا الصنف.", AppErrorCode.VALIDATION_ERROR)
                )
            if (!conversion.isActive) {
                throw CatalogTxAbortException(
                    AppResult.Error("لا يمكن ربط باركود بوحدة غير نشطة.", AppErrorCode.VALIDATION_ERROR)
                )
            }
            if (catalogDao.findByBarcode(request.storeId, cleanBarcode) != null) {
                throw CatalogTxAbortException(
                    AppResult.Error("الباركود \"$cleanBarcode\" مسجّل مسبقاً في هذا المتجر.", AppErrorCode.DUPLICATE_RECORD)
                )
            }

            if (request.isPrimary) {
                catalogDao.clearPrimaryBarcodeForProductScoped(request.storeId, product.productId)
            }

            val entity = ProductBarcodeEntity(
                barcodeId = ArabicFormatters.generateRecordId("BRC"),
                storeId = request.storeId,
                productId = product.productId,
                unitId = request.unitId,
                barcode = cleanBarcode,
                isPrimary = request.isPrimary,
                createdAt = now
            )
            catalogDao.insertBarcode(entity)

            insertAuditLogInTx(
                db = db,
                storeId = request.storeId,
                actor = actor,
                action = AuditAction.PRODUCT_UPDATED,
                entityType = AuditEntityType.PRODUCT,
                entityId = product.productId,
                summary = "إضافة باركود \"$cleanBarcode\" للصنف \"${product.name}\" (وحدة: ${request.unitId})",
                financialAmount = null,
                timestamp = now
            )
            entity.toDomain()
        }
    }

    override suspend fun setPrimaryBarcode(
        actor: UserAccount,
        storeId: String,
        productId: String,
        barcodeId: String
    ): AppResult<Unit> {
        checkWriteAccess(
            actor = actor,
            storeId = storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = productId,
            deniedSummary = "محاولة غير مصرح بها لتعيين الباركود الأساسي لصنف"
        )?.let { return it }

        val now = System.currentTimeMillis()
        return executeWriteTransaction(
            actor = actor,
            storeId = storeId,
            defaultDuplicateMessage = "تعذر تعيين الباركود الأساسي."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = productId,
                deniedSummary = "محاولة غير مصرح بها لتعيين الباركود الأساسي لصنف"
            )
            val catalogDao = db.catalogDao()
            val product = catalogDao.getProductById(storeId, productId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("الصنف غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )
            val target = catalogDao.getBarcodeById(storeId, productId, barcodeId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("الباركود المطلوب غير موجود لهذا الصنف.", AppErrorCode.NOT_FOUND)
                )

            catalogDao.clearPrimaryBarcodeForProductScoped(storeId, productId)
            val updatedRows = catalogDao.setBarcodePrimaryScoped(storeId, productId, barcodeId, true)
            if (updatedRows != 1) {
                throw CatalogTxAbortException(
                    AppResult.Error("تعذر تحديث حالة الباركود الأساسي.", AppErrorCode.DATABASE_ERROR)
                )
            }

            insertAuditLogInTx(
                db = db,
                storeId = storeId,
                actor = actor,
                action = AuditAction.PRODUCT_UPDATED,
                entityType = AuditEntityType.PRODUCT,
                entityId = productId,
                summary = "تعيين الباركود \"${target.barcode}\" كأساسي للصنف \"${product.name}\"",
                financialAmount = null,
                timestamp = now
            )
        }
    }

    override suspend fun deleteBarcode(
        actor: UserAccount,
        storeId: String,
        productId: String,
        barcodeId: String
    ): AppResult<Unit> {
        checkWriteAccess(
            actor = actor,
            storeId = storeId,
            entityType = AuditEntityType.PRODUCT,
            entityId = productId,
            deniedSummary = "محاولة غير مصرح بها لحذف باركود لصنف"
        )?.let { return it }

        val now = System.currentTimeMillis()
        return executeWriteTransaction(
            actor = actor,
            storeId = storeId,
            defaultDuplicateMessage = "تعذر حذف الباركود."
        ) { db ->
            verifyPersistedActorWriteAccess(
                db = db,
                actor = actor,
                storeId = storeId,
                entityType = AuditEntityType.PRODUCT,
                entityId = productId,
                deniedSummary = "محاولة غير مصرح بها لحذف باركود لصنف"
            )
            val catalogDao = db.catalogDao()
            val product = catalogDao.getProductById(storeId, productId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("الصنف غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                )
            val target = catalogDao.getBarcodeById(storeId, productId, barcodeId)
                ?: throw CatalogTxAbortException(
                    AppResult.Error("الباركود المطلوب غير موجود لهذا الصنف.", AppErrorCode.NOT_FOUND)
                )

            val deletedRows = catalogDao.deleteBarcodeScoped(storeId, productId, barcodeId)
            if (deletedRows != 1) {
                throw CatalogTxAbortException(
                    AppResult.Error("تعذر حذف الباركود المطلوب.", AppErrorCode.DATABASE_ERROR)
                )
            }

            insertAuditLogInTx(
                db = db,
                storeId = storeId,
                actor = actor,
                action = AuditAction.PRODUCT_UPDATED,
                entityType = AuditEntityType.PRODUCT,
                entityId = productId,
                summary = "حذف الباركود \"${target.barcode}\" من الصنف \"${product.name}\"",
                financialAmount = null,
                timestamp = now
            )
        }
    }

    // ======================== دوال الحماية الداخلية ========================

    /**
     * فحص دقيق لوجود تاريخ مخزني للصنف داخل نفس معاملة الكتابة:
     * 1. وجود أي سطر في `stock_movement_lines` (على مستوى المتجر والشامل).
     * 2. وجود أي دفعة في `product_batches` (على مستوى المتجر والشامل).
     * 3. وجود أي صف في `stock_balances` يحمل `lastLedgerSeq > 0` أو قيمة عشرية غير صفرية
     *    (`qtyOnHand`, `totalCostValue`, `avgUnitCost`) أو `lastMovementAt != null` — مفحوصة بدقة `BigDecimal`
     *    بدون `CAST(qty_on_hand AS REAL)` ودون كشف أي تكلفة أو رصيد لطبقة العرض.
     */
    private suspend fun hasProductStockHistory(
        catalogDao: CatalogDao,
        storeId: String,
        productId: String
    ): Boolean {
        if (catalogDao.countMovementLinesForProduct(storeId, productId) > 0) return true
        if (catalogDao.countAnyMovementLinesForProduct(productId) > 0) return true
        if (catalogDao.countBatchesForProduct(storeId, productId) > 0) return true
        if (catalogDao.countAnyBatchesForProduct(productId) > 0) return true

        val scopedBalances = catalogDao.getBalancesForProduct(storeId, productId)
        val anyBalances = catalogDao.getAnyBalancesForProduct(productId)
        val allBalances = scopedBalances + anyBalances
        return allBalances.any { bal ->
            bal.lastLedgerSeq > 0L ||
                bal.qtyOnHand.compareTo(BigDecimal.ZERO) != 0 ||
                bal.totalCostValue.compareTo(BigDecimal.ZERO) != 0 ||
                bal.avgUnitCost.compareTo(BigDecimal.ZERO) != 0 ||
                bal.lastMovementAt != null
        }
    }

    /**
     * التحقق الحتمي من عدم وجود دورات في شجرة التصنيفات (الذاتية والمباشرة ومتعددة المستويات)
     * والتأكد من قابلية الفرز الطوبولوجي بنفس معيار [com.example.data.backup.BackupSerializer].
     */
    private fun isCategoryTreeAcyclicAndValid(categories: List<ProductCategoryEntity>): Boolean {
        if (categories.isEmpty()) return true
        val byId = categories.associateBy { it.categoryId }
        // 1. فحص سلسلة الآباء لكل عقدة
        for (cat in categories) {
            val visited = HashSet<String>()
            visited.add(cat.categoryId)
            var currentParentId = cat.parentCategoryId
            while (currentParentId != null) {
                if (!visited.add(currentParentId)) return false
                val parent = byId[currentParentId] ?: return false
                if (parent.storeId != cat.storeId) return false
                currentParentId = parent.parentCategoryId
            }
        }
        // 2. فحص الفرز الطوبولوجي (Kahn's Algorithm) لضمان التوافق التام مع Backup/Restore V3
        val remaining = categories.toMutableList()
        val resolvedIds = HashSet<String>(categories.size)
        var progressed = true
        while (remaining.isNotEmpty() && progressed) {
            progressed = false
            val iter = remaining.iterator()
            while (iter.hasNext()) {
                val cat = iter.next()
                val parentId = cat.parentCategoryId
                if (parentId == null || parentId in resolvedIds) {
                    resolvedIds.add(cat.categoryId)
                    iter.remove()
                    progressed = true
                }
            }
        }
        return remaining.isEmpty()
    }

    private fun validateAndCleanBarcode(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty()) {
            throw CatalogTxAbortException(
                AppResult.Error("قيمة الباركود لا يمكن أن تكون فارغة.", AppErrorCode.VALIDATION_ERROR)
            )
        }
        if (clean.any { it.isISOControl() }) {
            throw CatalogTxAbortException(
                AppResult.Error("قيمة الباركود تحتوي على محارف تحكم غير صالحة.", AppErrorCode.VALIDATION_ERROR)
            )
        }
        return clean
    }

    private fun hasMoreThanFourDecimalPlaces(value: BigDecimal): Boolean =
        value.stripTrailingZeros().scale() > WacCalculator.QTY_SCALE

    private suspend fun checkReadAccess(
        actor: UserAccount,
        storeId: String,
        entityType: AuditEntityType,
        entityId: String
    ): AppResult.Error? {
        if (databaseHolder.isRecoveryUnverified.value) {
            return AppResult.Error(
                message = "قاعدة البيانات في حالة تعافٍ غير مُتحقَّق منه (CRITICAL_RECOVERY_UNVERIFIED). تم إيقاف القراءة والكتابة حمايةً للبيانات.",
                code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
            )
        }
        if (!actor.isActive || actor.storeId != storeId) {
            return recordDeniedAndFail(
                actor = actor,
                storeId = storeId,
                entityType = entityType,
                entityId = entityId,
                summary = "محاولة غير مصرح بها لقراءة بيانات دليل الأصناف"
            )
        }
        return null
    }

    private suspend fun checkWriteAccess(
        actor: UserAccount,
        storeId: String,
        entityType: AuditEntityType,
        entityId: String,
        deniedSummary: String
    ): AppResult.Error? {
        if (databaseHolder.isRecoveryUnverified.value) {
            return AppResult.Error(
                message = "قاعدة البيانات في حالة تعافٍ غير مُتحقَّق منه (CRITICAL_RECOVERY_UNVERIFIED). تم إيقاف القراءة والكتابة حمايةً للبيانات.",
                code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
            )
        }
        val allowed = actor.isActive &&
            actor.storeId == storeId &&
            actor.hasPermission(Permission.MANAGE_INVENTORY)
        if (!allowed) {
            return recordDeniedAndFail(
                actor = actor,
                storeId = storeId,
                entityType = entityType,
                entityId = entityId,
                summary = deniedSummary
            )
        }
        return null
    }

    private suspend fun verifyPersistedActorReadAccess(
        db: SmartGroceryDatabase,
        actor: UserAccount,
        storeId: String
    ) {
        val persisted = db.userDao().getUserById(actor.userId)
        val valid = persisted != null &&
            persisted.isActive &&
            persisted.storeId == storeId
        if (!valid) {
            throw CatalogTxPermissionDeniedException(
                entityType = AuditEntityType.PRODUCT,
                entityId = storeId,
                summary = "محاولة قراءة بيانات دليل الأصناف بحساب غير نشط أو غير مطابق للقاعدة"
            )
        }
    }

    private suspend fun verifyPersistedActorWriteAccess(
        db: SmartGroceryDatabase,
        actor: UserAccount,
        storeId: String,
        entityType: AuditEntityType,
        entityId: String,
        deniedSummary: String
    ) {
        val persisted = db.userDao().getUserById(actor.userId)
        val persistedRole = persisted?.let { UserRole.fromNameOrDefault(it.role) }
        val valid = persisted != null &&
            persisted.isActive &&
            persisted.storeId == storeId &&
            persistedRole != null &&
            RolePermissionMatrix.hasPermission(persistedRole, Permission.MANAGE_INVENTORY)
        if (!valid) {
            throw CatalogTxPermissionDeniedException(
                entityType = entityType,
                entityId = entityId,
                summary = deniedSummary
            )
        }
    }

    private suspend fun insertAuditLogInTx(
        db: SmartGroceryDatabase,
        storeId: String,
        actor: UserAccount,
        action: AuditAction,
        entityType: AuditEntityType,
        entityId: String,
        summary: String,
        financialAmount: BigDecimal?,
        timestamp: Long
    ) {
        if (BuildConfig.DEBUG) {
            beforeAuditInsertHook?.invoke()
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                logId = ArabicFormatters.generateRecordId("AUD"),
                storeId = storeId,
                actorUserId = actor.userId,
                actorName = actor.fullName,
                actorRole = actor.role.name,
                action = action.name,
                entityType = entityType.name,
                entityId = entityId,
                summary = summary,
                financialAmount = financialAmount,
                timestamp = timestamp
            )
        )
    }

    private suspend fun <T> executeRead(
        actor: UserAccount,
        storeId: String,
        block: suspend (SmartGroceryDatabase) -> T
    ): AppResult<T> = runCatching {
        val result = databaseHolder.withDbOperation { db -> block(db) }
        AppResult.Success(result)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        if (error is CatalogTxAbortException) return error.error
        if (error is CatalogTxPermissionDeniedException) {
            runCatching {
                recordDeniedAndFail(
                    actor = actor,
                    storeId = storeId,
                    entityType = error.entityType,
                    entityId = error.entityId,
                    summary = error.summary
                )
            }.onFailure { auditError ->
                if (auditError is CancellationException) throw auditError
            }
            return AppResult.Error("ليس لديك صلاحية تنفيذ هذه العملية.", AppErrorCode.PERMISSION_DENIED)
        }
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        AppResult.Error("تعذر قراءة بيانات الدليل.", AppErrorCode.DATABASE_ERROR, error)
    }

    private suspend fun <T> executeWriteTransaction(
        actor: UserAccount,
        storeId: String,
        defaultDuplicateMessage: String,
        block: suspend (SmartGroceryDatabase) -> T
    ): AppResult<T> = runCatching {
        val result = databaseHolder.withDbOperation { db ->
            db.withTransaction {
                block(db)
            }
        }
        AppResult.Success(result)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        if (error is CatalogTxAbortException) return error.error
        if (error is CatalogTxPermissionDeniedException) {
            return recordDeniedAndFail(
                actor = actor,
                storeId = storeId,
                entityType = error.entityType,
                entityId = error.entityId,
                summary = error.summary
            )
        }
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        if (isConstraintViolation(error)) {
            return AppResult.Error(defaultDuplicateMessage, AppErrorCode.DUPLICATE_RECORD, error)
        }
        AppResult.Error(
            message = "فشل تنفيذ العملية وتم التراجع الذري الكامل (Rollback).",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }

    private fun isConstraintViolation(error: Throwable): Boolean {
        return generateSequence(error) { it.cause }.any { cause ->
            cause is SQLiteConstraintException ||
                cause.message?.contains("UNIQUE constraint failed", ignoreCase = true) == true
        }
    }

    private suspend fun recordDeniedAndFail(
        actor: UserAccount,
        storeId: String,
        entityType: AuditEntityType,
        entityId: String,
        summary: String
    ): AppResult.Error {
        if (databaseHolder.isRecoveryUnverified.value) {
            return AppResult.Error(
                message = "قاعدة البيانات في حالة تعافٍ غير مُتحقَّق منه (CRITICAL_RECOVERY_UNVERIFIED).",
                code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
            )
        }
        val isCrossStore = actor.storeId != storeId
        val auditStoreId = actor.storeId
        if (auditStoreId.isNotBlank()) {
            val auditEntityType = if (isCrossStore) AuditEntityType.SECURITY else entityType
            val auditEntityId = if (isCrossStore) CROSS_STORE_ACCESS_ATTEMPT else entityId
            val auditSummary = if (isCrossStore) {
                "$CROSS_STORE_ACCESS_ATTEMPT: محاولة وصول مرفوضة خارج نطاق متجر المستخدم"
            } else {
                summary
            }
            runCatching {
                databaseHolder.withDbOperation { db ->
                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            logId = ArabicFormatters.generateRecordId("AUD"),
                            storeId = auditStoreId,
                            actorUserId = actor.userId,
                            actorName = actor.fullName,
                            actorRole = actor.role.name,
                            action = AuditAction.PERMISSION_DENIED.name,
                            entityType = auditEntityType.name,
                            entityId = auditEntityId,
                            summary = auditSummary,
                            financialAmount = null,
                            timestamp = System.currentTimeMillis()
                        )
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            }
        }
        return AppResult.Error("ليس لديك صلاحية تنفيذ هذه العملية.", AppErrorCode.PERMISSION_DENIED)
    }

    companion object {
        private const val CROSS_STORE_ACCESS_ATTEMPT = "CROSS_STORE_ACCESS_ATTEMPT"
    }
}
