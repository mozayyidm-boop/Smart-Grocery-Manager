package com.example.data.repository

import androidx.room.withTransaction
import com.example.core.money.Money
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.security.PinHasher
import com.example.core.util.ArabicFormatters
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.entity.AuditLogEntity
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
import com.example.data.mapper.toDomain
import com.example.data.mapper.toFefoCandidate
import com.example.data.mapper.toOperational
import com.example.data.mapper.toPostedSummary
import com.example.domain.inventory.FefoAllocator
import com.example.domain.inventory.WacCalculator
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.BatchConsistencyStatus
import com.example.domain.model.Currency
import com.example.domain.model.LedgerReconciliationReport
import com.example.domain.model.OperationalStockBalance
import com.example.domain.model.OperationalStockMovement
import com.example.domain.model.OperationalStockMovementLine
import com.example.domain.model.Permission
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
import com.example.domain.model.StockDirection
import com.example.domain.model.StockMovement
import com.example.domain.model.StockMovementLine
import com.example.domain.model.StockMovementType
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.UserAccount
import com.example.domain.model.Warehouse
import com.example.domain.repository.CreateProductRequest
import com.example.domain.repository.InventoryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

private class InventoryTxAbortException(val error: AppResult.Error) : RuntimeException(error.message)

/**
 * مستودع المخزون ودفتر الحركات (WAC + FEFO).
 *
 * ملاحظة أمان للتاريخ (Offline-First):
 * - يعتمد حساب يوم الصلاحية الفعلي على [currentEpochDayProvider] (بالتقويم المحلي للجهاز) مع
 *   مقارنته بتاريخ `movementTimestamp` لمنع التجاوز عبر الإرجاع الزمني (Backdating).
 * - تغيير تاريخ ساعة النظام على الجهاز نفسه يظل قيداً معروفاً في تطبيق Offline-First ولا يوفر
 *   حماية مطلقة ضد التلاعب بساعة نظام التشغيل دون خادم توقيت خارجي موثوق.
 */
class InventoryRepositoryImpl(
    private val databaseHolder: DatabaseHolder,
    private val currentEpochDayProvider: () -> Long = { defaultSystemEpochDay() }
) : InventoryRepository {

    override fun observeWarehouses(storeId: String): Flow<List<Warehouse>> =
        databaseHolder.observe { db ->
            db.warehouseDao().observeWarehouses(storeId).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getWarehouses(storeId: String): List<Warehouse> =
        databaseHolder.withDbOperation { db ->
            db.warehouseDao().getWarehouses(storeId).map { it.toDomain() }
        }

    override suspend fun getDefaultWarehouse(storeId: String): Warehouse? =
        databaseHolder.withDbOperation { db ->
            db.warehouseDao().getDefaultWarehouse(storeId)?.toDomain()
        }

    override suspend fun createWarehouse(
        actor: UserAccount,
        storeId: String,
        code: String,
        name: String,
        isDefault: Boolean
    ): AppResult<Warehouse> {
        if (!canManageInventory(actor, storeId)) {
            return recordDeniedAndFail(actor, storeId, AuditEntityType.WAREHOUSE, storeId, "محاولة غير مصرح بها لإضافة مستودع")
        }
        val cleanCode = code.trim().uppercase()
        val cleanName = name.trim()
        if (cleanCode.length < 2 || cleanName.length < 2) {
            return AppResult.Error("رمز المستودع واسمه مطلوبان (حرفان على الأقل).", AppErrorCode.VALIDATION_ERROR)
        }
        val now = System.currentTimeMillis()
        val entity = WarehouseEntity(
            warehouseId = ArabicFormatters.generateRecordId("WH"),
            storeId = storeId,
            code = cleanCode,
            name = cleanName,
            isDefault = isDefault,
            isActive = true,
            createdAt = now,
            updatedAt = now
        )
        return runCatching {
            databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    db.warehouseDao().insertWarehouse(entity)
                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            logId = ArabicFormatters.generateRecordId("AUD"),
                            storeId = storeId,
                            actorUserId = actor.userId,
                            actorName = actor.fullName,
                            actorRole = actor.role.name,
                            action = AuditAction.WAREHOUSE_CREATED.name,
                            entityType = AuditEntityType.WAREHOUSE.name,
                            entityId = entity.warehouseId,
                            summary = "إنشاء مستودع جديد \"$cleanName\" ($cleanCode)",
                            financialAmount = null,
                            timestamp = now
                        )
                    )
                }
            }
            AppResult.Success(entity.toDomain())
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر إنشاء المستودع. تحقق من عدم تكرار الرمز أو الاسم أو المستودع الافتراضي.", AppErrorCode.DUPLICATE_RECORD, error)
        }
    }

    override fun observeCategories(storeId: String): Flow<List<ProductCategory>> =
        databaseHolder.observe { db ->
            db.productCategoryDao().observeCategories(storeId).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun createCategory(
        actor: UserAccount,
        storeId: String,
        name: String,
        description: String,
        parentCategoryId: String?,
        sortOrder: Int
    ): AppResult<ProductCategory> {
        if (!canManageInventory(actor, storeId)) {
            return recordDeniedAndFail(actor, storeId, AuditEntityType.PRODUCT, storeId, "محاولة غير مصرح بها لإضافة تصنيف منتجات")
        }
        val cleanName = name.trim()
        if (cleanName.length < 2) {
            return AppResult.Error("اسم التصنيف مطلوب (حرفان على الأقل).", AppErrorCode.VALIDATION_ERROR)
        }
        val now = System.currentTimeMillis()
        val entity = ProductCategoryEntity(
            categoryId = ArabicFormatters.generateRecordId("CAT"),
            storeId = storeId,
            name = cleanName,
            description = description.trim(),
            parentCategoryId = parentCategoryId,
            sortOrder = sortOrder,
            isActive = true,
            createdAt = now,
            updatedAt = now
        )
        return runCatching {
            databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    if (parentCategoryId != null && db.productCategoryDao().getCategoryById(storeId, parentCategoryId) == null) {
                        throw InventoryTxAbortException(AppResult.Error("التصنيف الأب غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND))
                    }
                    db.productCategoryDao().insertCategory(entity)
                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            logId = ArabicFormatters.generateRecordId("AUD"),
                            storeId = storeId,
                            actorUserId = actor.userId,
                            actorName = actor.fullName,
                            actorRole = actor.role.name,
                            action = AuditAction.CATEGORY_CREATED.name,
                            entityType = AuditEntityType.PRODUCT.name,
                            entityId = entity.categoryId,
                            summary = "إنشاء تصنيف منتجات \"$cleanName\"",
                            financialAmount = null,
                            timestamp = now
                        )
                    )
                }
            }
            AppResult.Success(entity.toDomain())
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (error is InventoryTxAbortException) return error.error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر إنشاء التصنيف. تحقق من عدم تكرار الاسم داخل المتجر.", AppErrorCode.DUPLICATE_RECORD, error)
        }
    }

    override fun observeUnits(storeId: String): Flow<List<UnitOfMeasure>> =
        databaseHolder.observe { db ->
            db.unitOfMeasureDao().observeUnits(storeId).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getUnits(storeId: String): List<UnitOfMeasure> =
        databaseHolder.withDbOperation { db ->
            db.unitOfMeasureDao().getUnits(storeId).map { it.toDomain() }
        }

    override suspend fun createUnit(
        actor: UserAccount,
        storeId: String,
        code: String,
        nameAr: String,
        allowFractionalQty: Boolean
    ): AppResult<UnitOfMeasure> {
        if (!canManageInventory(actor, storeId)) {
            return recordDeniedAndFail(actor, storeId, AuditEntityType.PRODUCT, storeId, "محاولة غير مصرح بها لإضافة وحدة قياس")
        }
        val cleanCode = code.trim().uppercase()
        val cleanName = nameAr.trim()
        if (cleanCode.length < 2 || cleanName.isEmpty()) {
            return AppResult.Error("رمز وحدة القياس واسمها العربي مطلوبان.", AppErrorCode.VALIDATION_ERROR)
        }
        val now = System.currentTimeMillis()
        val entity = UnitOfMeasureEntity(
            unitId = ArabicFormatters.generateRecordId("UOM"),
            storeId = storeId,
            code = cleanCode,
            nameAr = cleanName,
            allowFractionalQty = allowFractionalQty,
            isActive = true,
            createdAt = now,
            updatedAt = now
        )
        return runCatching {
            databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    db.unitOfMeasureDao().insertUnit(entity)
                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            logId = ArabicFormatters.generateRecordId("AUD"),
                            storeId = storeId,
                            actorUserId = actor.userId,
                            actorName = actor.fullName,
                            actorRole = actor.role.name,
                            action = AuditAction.UOM_CREATED.name,
                            entityType = AuditEntityType.PRODUCT.name,
                            entityId = entity.unitId,
                            summary = "إضافة وحدة قياس \"$cleanName\" ($cleanCode)",
                            financialAmount = null,
                            timestamp = now
                        )
                    )
                }
            }
            AppResult.Success(entity.toDomain())
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر إضافة وحدة القياس. تحقق من عدم تكرار الرمز أو الاسم.", AppErrorCode.DUPLICATE_RECORD, error)
        }
    }

    override fun observeProducts(storeId: String, includeArchived: Boolean): Flow<List<Product>> =
        databaseHolder.observe { db ->
            db.productDao().observeProducts(storeId, includeArchived).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getProductById(storeId: String, productId: String): Product? =
        databaseHolder.withDbOperation { db ->
            db.productDao().getProductById(storeId, productId)?.toDomain()
        }

    override suspend fun findProductByBarcode(storeId: String, barcode: String): Pair<Product, ProductBarcode>? {
        val clean = barcode.trim()
        if (clean.isEmpty()) return null
        return databaseHolder.withDbOperation { db ->
            val barcodeEntity = db.productDao().findByBarcode(storeId, clean) ?: return@withDbOperation null
            val productEntity = db.productDao().getProductById(storeId, barcodeEntity.productId) ?: return@withDbOperation null
            productEntity.toDomain() to barcodeEntity.toDomain()
        }
    }

    override suspend fun getUnitConversions(storeId: String, productId: String): List<ProductUnitConversion> =
        databaseHolder.withDbOperation { db ->
            db.productDao().getUnitConversions(storeId, productId).map { it.toDomain() }
        }

    override suspend fun createProduct(
        actor: UserAccount,
        request: CreateProductRequest
    ): AppResult<Product> {
        if (!canManageInventory(actor, request.storeId)) {
            return recordDeniedAndFail(actor, request.storeId, AuditEntityType.PRODUCT, request.storeId, "محاولة غير مصرح بها لإضافة صنف")
        }
        val cleanSku = request.sku.trim().uppercase()
        val cleanName = request.name.trim()
        if (cleanSku.isEmpty() || cleanName.length < 2) {
            return AppResult.Error("رمز الصنف (SKU) واسمه مطلوبان.", AppErrorCode.VALIDATION_ERROR)
        }
        if (request.defaultSalePrice < BigDecimal.ZERO) {
            return AppResult.Error("سعر البيع الافتراضي لا يمكن أن يكون سالباً.", AppErrorCode.VALIDATION_ERROR)
        }
        if (request.minStockLevel < BigDecimal.ZERO) {
            return AppResult.Error("حد التنبيه للمخزون لا يمكن أن يكون سالباً.", AppErrorCode.VALIDATION_ERROR)
        }
        if (request.taxRatePercent != null && (request.taxRatePercent < BigDecimal.ZERO || request.taxRatePercent > BigDecimal("100"))) {
            return AppResult.Error("نسبة الضريبة يجب أن تكون بين 0 و 100.", AppErrorCode.VALIDATION_ERROR)
        }

        val now = System.currentTimeMillis()
        val productId = ArabicFormatters.generateRecordId("PRD")
        val normalizedSalePrice = request.defaultSalePrice.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)
        val normalizedMinStock = WacCalculator.normalizeQty(request.minStockLevel)
        val normalizedTax = request.taxRatePercent?.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)

        return runCatching {
            var created: ProductEntity? = null
            databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    if (db.unitOfMeasureDao().getUnitById(request.storeId, request.baseUnitId) == null) {
                        throw InventoryTxAbortException(AppResult.Error("وحدة القياس الأساسية غير موجودة في هذا المتجر.", AppErrorCode.NOT_FOUND))
                    }
                    if (request.categoryId != null && db.productCategoryDao().getCategoryById(request.storeId, request.categoryId) == null) {
                        throw InventoryTxAbortException(AppResult.Error("التصنيف المحدد غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND))
                    }

                    val productEntity = ProductEntity(
                        productId = productId,
                        storeId = request.storeId,
                        categoryId = request.categoryId,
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
                    db.productDao().insertProduct(productEntity)

                    // إدراج سجل الوحدة الأساسية (factor_to_base = 1.0000) تلقائياً
                    val conversions = mutableListOf(
                        ProductUnitConversionEntity(
                            conversionId = ArabicFormatters.generateRecordId("PUC"),
                            storeId = request.storeId,
                            productId = productId,
                            unitId = request.baseUnitId,
                            factorToBase = WacCalculator.normalizeQty(BigDecimal.ONE),
                            isBaseUnit = true,
                            salePrice = normalizedSalePrice,
                            isDefaultPurchaseUnit = request.additionalConversions.none { it.isDefaultPurchaseUnit },
                            isDefaultSaleUnit = request.additionalConversions.none { it.isDefaultSaleUnit },
                            isActive = true,
                            createdAt = now,
                            updatedAt = now
                        )
                    )

                    for (conv in request.additionalConversions) {
                        if (conv.unitId == request.baseUnitId) continue
                        if (conv.factorToBase <= BigDecimal.ZERO) {
                            throw InventoryTxAbortException(AppResult.Error("معامل التحويل يجب أن يكون أكبر من صفر.", AppErrorCode.VALIDATION_ERROR))
                        }
                        if (conv.salePrice < BigDecimal.ZERO) {
                            throw InventoryTxAbortException(AppResult.Error("سعر بيع الوحدة لا يمكن أن يكون سالباً.", AppErrorCode.VALIDATION_ERROR))
                        }
                        if (db.unitOfMeasureDao().getUnitById(request.storeId, conv.unitId) == null) {
                            throw InventoryTxAbortException(AppResult.Error("وحدة العبوة غير موجودة في هذا المتجر.", AppErrorCode.NOT_FOUND))
                        }
                        conversions.add(
                            ProductUnitConversionEntity(
                                conversionId = ArabicFormatters.generateRecordId("PUC"),
                                storeId = request.storeId,
                                productId = productId,
                                unitId = conv.unitId,
                                factorToBase = WacCalculator.normalizeQty(conv.factorToBase),
                                isBaseUnit = false,
                                salePrice = conv.salePrice.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE),
                                isDefaultPurchaseUnit = conv.isDefaultPurchaseUnit,
                                isDefaultSaleUnit = conv.isDefaultSaleUnit,
                                isActive = true,
                                createdAt = now,
                                updatedAt = now
                            )
                        )
                    }
                    db.productDao().insertUnitConversions(conversions)

                    val barcodeEntities = request.barcodes.map { b ->
                        val cleanBarcode = b.barcode.trim()
                        if (cleanBarcode.isEmpty()) {
                            throw InventoryTxAbortException(AppResult.Error("قيمة الباركود لا يمكن أن تكون فارغة.", AppErrorCode.VALIDATION_ERROR))
                        }
                        if (conversions.none { it.unitId == b.unitId }) {
                            throw InventoryTxAbortException(AppResult.Error("الباركود مرتبط بوحدة غير مفعّلة لهذا الصنف.", AppErrorCode.VALIDATION_ERROR))
                        }
                        ProductBarcodeEntity(
                            barcodeId = ArabicFormatters.generateRecordId("BRC"),
                            storeId = request.storeId,
                            productId = productId,
                            unitId = b.unitId,
                            barcode = cleanBarcode,
                            isPrimary = b.isPrimary,
                            createdAt = now
                        )
                    }
                    if (barcodeEntities.isNotEmpty()) {
                        db.productDao().insertBarcodes(barcodeEntities)
                    }

                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            logId = ArabicFormatters.generateRecordId("AUD"),
                            storeId = request.storeId,
                            actorUserId = actor.userId,
                            actorName = actor.fullName,
                            actorRole = actor.role.name,
                            action = AuditAction.PRODUCT_CREATED.name,
                            entityType = AuditEntityType.PRODUCT.name,
                            entityId = productId,
                            summary = "إضافة صنف جديد \"$cleanName\" (SKU: $cleanSku)",
                            financialAmount = normalizedSalePrice,
                            timestamp = now
                        )
                    )
                    created = productEntity
                }
            }
            AppResult.Success(created!!.toDomain())
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (error is InventoryTxAbortException) return error.error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر حفظ الصنف. تحقق من عدم تكرار رمز SKU أو الباركود داخل المتجر.", AppErrorCode.DUPLICATE_RECORD, error)
        }
    }

    override suspend fun archiveProduct(
        actor: UserAccount,
        storeId: String,
        productId: String
    ): AppResult<Unit> {
        if (!canManageInventory(actor, storeId)) {
            return recordDeniedAndFail(actor, storeId, AuditEntityType.PRODUCT, productId, "محاولة غير مصرح بها لأرشفة صنف")
        }
        val now = System.currentTimeMillis()
        return runCatching {
            databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    val product = db.productDao().getProductById(storeId, productId)
                        ?: throw InventoryTxAbortException(AppResult.Error("الصنف غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND))
                    db.productDao().archiveProduct(storeId, productId, now)
                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            logId = ArabicFormatters.generateRecordId("AUD"),
                            storeId = storeId,
                            actorUserId = actor.userId,
                            actorName = actor.fullName,
                            actorRole = actor.role.name,
                            action = AuditAction.PRODUCT_ARCHIVED.name,
                            entityType = AuditEntityType.PRODUCT.name,
                            entityId = productId,
                            summary = "أرشفة الصنف \"${product.name}\" (${product.sku}) مع الحفاظ على تاريخ الدفتر",
                            financialAmount = null,
                            timestamp = now
                        )
                    )
                }
            }
            AppResult.Success(Unit)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (error is InventoryTxAbortException) return error.error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر أرشفة الصنف.", AppErrorCode.DATABASE_ERROR, error)
        }
    }

    override suspend fun hasAnyStockMovements(storeId: String): Boolean =
        databaseHolder.withDbOperation { db ->
            db.stockLedgerDao().countMovementsForStore(storeId) > 0
        }

    override suspend fun postStockMovement(
        actor: UserAccount,
        request: PostStockMovementRequest
    ): AppResult<PostedStockMovementResult> {
        val actorAllowed = actor.isActive && actor.storeId == request.storeId && when (request.movementType) {
            StockMovementType.SALE_OUT, StockMovementType.RETURN_IN ->
                actor.hasPermission(Permission.RECORD_SALES) || actor.hasPermission(Permission.MANAGE_INVENTORY)
            else -> actor.hasPermission(Permission.MANAGE_INVENTORY)
        }
        if (!actorAllowed) {
            return recordDeniedAndFail(
                actor,
                request.storeId,
                AuditEntityType.INVENTORY,
                request.referenceId,
                "محاولة غير مصرح بها لترحيل حركة مخزون (${request.movementType.arabicTitle})"
            )
        }
        val includeCostsInResponse = actor.hasPermission(Permission.VIEW_PRODUCT_COST)

        val cleanIdempotencyKey = request.idempotencyKey.trim()
        if (cleanIdempotencyKey.isEmpty()) {
            return AppResult.Error("مفتاح عدم التكرار (idempotencyKey) مطلوب لكل حركة مخزون.", AppErrorCode.VALIDATION_ERROR)
        }
        if (request.lines.isEmpty()) {
            return AppResult.Error("يجب أن تحتوي حركة المخزون على سطر واحد على الأقل.", AppErrorCode.VALIDATION_ERROR)
        }
        // حارس دقة وصحة الكمية المدخلة قبل فحص مفتاح Idempotency لمنع تصادم الكميات المقرّبة صامتاً (U5)
        for (input in request.lines) {
            if (input.inputQty <= BigDecimal.ZERO) {
                return AppResult.Error("الكمية المدخلة يجب أن تكون أكبر من صفر.", AppErrorCode.VALIDATION_ERROR)
            }
            if (hasMoreThanFourDecimalPlaces(input.inputQty)) {
                return AppResult.Error(
                    "الكمية المدخلة (${input.inputQty.toPlainString()}) تتجاوز دقة 4 منازل عشرية ولا يجوز تقريبها صامتاً.",
                    AppErrorCode.VALIDATION_ERROR
                )
            }
        }

        val requestHash = computeCanonicalRequestHash(request)
        val now = System.currentTimeMillis()
        val direction = request.movementType.direction

        return runCatching {
            var postedResult: PostedStockMovementResult? = null
            databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    val ledgerDao = db.stockLedgerDao()

                    // 1. التحقق الصارم من Idempotency Key (منع التكرار + كشف تعارض الحمولة)
                    val existingMovement = ledgerDao.getMovementByIdempotencyKey(request.storeId, cleanIdempotencyKey)
                    if (existingMovement != null) {
                        if (existingMovement.requestHash != requestHash) {
                            throw InventoryTxAbortException(
                                AppResult.Error(
                                    message = "تعارض مفتاح عدم التكرار: المفتاح ($cleanIdempotencyKey) مستخدم مسبقاً لعملية مخزنية مختلفة.",
                                    code = AppErrorCode.DUPLICATE_RECORD
                                )
                            )
                        }
                        val existingLines = ledgerDao.getLinesByMovementId(existingMovement.movementId)
                        postedResult = PostedStockMovementResult(
                            movement = existingMovement.toPostedSummary(includeCostsInResponse),
                            lines = existingLines.map { it.toPostedSummary(includeCostsInResponse) },
                            wasIdempotentReplay = true,
                            costsIncluded = includeCostsInResponse
                        )
                        return@withTransaction
                    }

                    // 2. التحقق من المتجر والمستودع والعملة الأساسية/التاريخية
                    val store = db.storeDao().getStoreById(request.storeId)
                        ?: throw InventoryTxAbortException(AppResult.Error("المتجر غير موجود.", AppErrorCode.NOT_FOUND))
                    val warehouse = db.warehouseDao().getWarehouseById(request.storeId, request.warehouseId)
                        ?: throw InventoryTxAbortException(AppResult.Error("المستودع غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND))
                    if (!warehouse.isActive) {
                        throw InventoryTxAbortException(AppResult.Error("المستودع المحدد غير نشط.", AppErrorCode.VALIDATION_ERROR))
                    }

                    val baseCurrency = Currency.fromCode(store.currencyCode)
                    val sourceCurrency = request.sourceCurrency ?: baseCurrency
                    val exchangeRateId: String?
                    val exchangeRateToBase: BigDecimal
                    if (sourceCurrency == baseCurrency) {
                        exchangeRateId = null
                        exchangeRateToBase = WacCalculator.ONE_RATE
                    } else {
                        val historicalRate = db.currencyDao().getHistoricalRateAt(
                            storeId = request.storeId,
                            fromCurrencyCode = sourceCurrency.code,
                            toBaseCurrencyCode = baseCurrency.code,
                            atTimestamp = request.movementTimestamp
                        ) ?: throw InventoryTxAbortException(
                            AppResult.Error(
                                message = "لا يوجد سعر صرف تاريخي معتمد لتحويل ${sourceCurrency.code} إلى ${baseCurrency.code} في وقت الحركة.",
                                code = AppErrorCode.VALIDATION_ERROR
                            )
                        )
                        exchangeRateId = historicalRate.rateId
                        exchangeRateToBase = WacCalculator.normalizeRate(historicalRate.rateToBase)
                    }

                    // تاريخ اليوم الفعلي للتحقق من الصلاحية (باستخدام المنطقة الزمنية المحلية ذاتها):
                    // نأخذ القيمة الأكبر بين اليوم الحالي ويوم movementTimestamp لمنع تجاوز المنع عبر Backdating.
                    // ملاحظة: تغيير ساعة الجهاز نفسها يظل قيداً معروفاً في التطبيقات المحلية (Offline-First).
                    val effectiveTodayEpochDay = maxOf(
                        currentEpochDayProvider(),
                        epochDayFromMillis(request.movementTimestamp)
                    )

                    // 3. التحضير الحتمي والفحوص المسبقة الكاملة لجميع السطور قبل أي كتابة على قاعدة البيانات
                    data class BatchLookupKey(
                        val productId: String,
                        val batchNumber: String,
                        val expiryDateEpochDay: Long
                    )

                    data class WorkingOutboundBatch(
                        val entity: ProductBatchEntity,
                        var remainingQty: BigDecimal
                    )

                    data class ResolvedDispatchPiece(
                        val inputUnitId: String,
                        val inputQty: BigDecimal,
                        val unitFactorToBase: BigDecimal,
                        val baseQtyAbs: BigDecimal,
                        val batchId: String?,
                        val batchNumber: String?,
                        val expiryDateEpochDay: Long?
                    )

                    data class PreparedLine(
                        val lineEntity: StockMovementLineEntity,
                        val expectedOldSeq: Long,
                        val productId: String,
                        val batchId: String?,
                        val batchNumber: String?,
                        val expiryDateEpochDay: Long?,
                        val baseQtyAbs: BigDecimal
                    )

                    val movementId = ArabicFormatters.generateRecordId("STK")
                    val workingSnapshots = LinkedHashMap<String, Pair<WacCalculator.BalanceSnapshot, Long>>()
                    val productsNeedingZeroBalance = LinkedHashSet<String>()
                    val workingOutboundBatchRemaining = LinkedHashMap<BatchLookupKey, Pair<ProductBatchEntity, BigDecimal>>()
                    val explicitConsumedByBatchId = LinkedHashMap<String, BigDecimal>()
                    val workingProductBatches = LinkedHashMap<String, LinkedHashMap<String, WorkingOutboundBatch>>()
                    val preparedLines = mutableListOf<PreparedLine>()
                    var movementTotalCostBase = WacCalculator.ZERO_VALUE

                    for (input in request.lines) {
                        if (input.inputQty <= BigDecimal.ZERO) {
                            throw InventoryTxAbortException(AppResult.Error("الكمية المدخلة يجب أن تكون أكبر من صفر.", AppErrorCode.VALIDATION_ERROR))
                        }
                        val product = db.productDao().getProductById(request.storeId, input.productId)
                            ?: throw InventoryTxAbortException(AppResult.Error("الصنف (${input.productId}) غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND))
                        if (product.isArchived && (direction == StockDirection.IN || request.movementType == StockMovementType.SALE_OUT)) {
                            throw InventoryTxAbortException(AppResult.Error("لا يمكن تنفيذ هذه الحركة على الصنف المؤرشف \"${product.name}\".", AppErrorCode.VALIDATION_ERROR))
                        }

                        val unit = db.unitOfMeasureDao().getUnitById(request.storeId, input.inputUnitId)
                            ?: throw InventoryTxAbortException(AppResult.Error("وحدة القياس (${input.inputUnitId}) غير موجودة في هذا المتجر.", AppErrorCode.NOT_FOUND))

                        val conversion = db.productDao().getUnitConversion(request.storeId, input.productId, input.inputUnitId)
                        val factorToBase = when {
                            conversion != null -> WacCalculator.normalizeQty(conversion.factorToBase)
                            input.inputUnitId == product.baseUnitId -> WacCalculator.normalizeQty(BigDecimal.ONE)
                            else -> throw InventoryTxAbortException(
                                AppResult.Error("الوحدة (${unit.nameAr}) غير معرّفة كوحدة تحويل للصنف \"${product.name}\".", AppErrorCode.VALIDATION_ERROR)
                            )
                        }

                        val hasFractionalPart = input.inputQty.stripTrailingZeros().scale() > 0
                        if (hasFractionalPart && !product.allowFractionalQty && !unit.allowFractionalQty) {
                            throw InventoryTxAbortException(
                                AppResult.Error("الصنف \"${product.name}\" لا يسمح بكميات كسرية لوحدة (${unit.nameAr}).", AppErrorCode.VALIDATION_ERROR)
                            )
                        }

                        val cleanBatchNumber = input.batchNumber?.trim()?.takeIf { it.isNotEmpty() }
                        val inputExpiryDateEpochDay = input.expiryDateEpochDay
                        val isAutoFefoSale = request.movementType == StockMovementType.SALE_OUT &&
                            product.trackExpiry &&
                            cleanBatchNumber == null &&
                            inputExpiryDateEpochDay == null

                        if (product.trackExpiry && !isAutoFefoSale && (cleanBatchNumber == null || inputExpiryDateEpochDay == null)) {
                            throw InventoryTxAbortException(
                                AppResult.Error("الصنف \"${product.name}\" يتطلب رقم الدفعة وتاريخ الصلاحية.", AppErrorCode.VALIDATION_ERROR)
                            )
                        }

                        val baseQtyAbs = WacCalculator.convertInputToBaseQty(input.inputQty, factorToBase)

                        val resolvedPieces: List<ResolvedDispatchPiece> = if (isAutoFefoSale) {
                            // 1. منع التقريب الصامت عند تحويل الإدخال إلى الوحدة الأساسية
                            val exactBaseQty = input.inputQty.multiply(factorToBase)
                            if (exactBaseQty.compareTo(baseQtyAbs) != 0) {
                                throw InventoryTxAbortException(
                                    AppResult.Error(
                                        message = "الكمية المحوّلة إلى الوحدة الأساسية للصنف \"${product.name}\" تتجاوز دقة 4 منازل عشرية ولا يجوز تقريبها صامتاً.",
                                        code = AppErrorCode.VALIDATION_ERROR
                                    )
                                )
                            }

                            // 2. تحميل الدفعات وفحص السلامة الدفترية ومطابقة stock_balances == totalBatchesQty (شاملاً المنتهي) لأول مرة في المعاملة
                            val productBatchMap = workingProductBatches[input.productId] ?: run {
                                val initialDbBalance = ledgerDao.getBalance(request.storeId, request.warehouseId, input.productId)
                                val initialDbBatches = ledgerDao.getBatchesForProductFefo(
                                    storeId = request.storeId,
                                    warehouseId = request.warehouseId,
                                    productId = input.productId
                                )
                                if (initialDbBalance != null && hasMoreThanFourDecimalPlaces(initialDbBalance.qtyOnHand)) {
                                    throw InventoryTxAbortException(
                                        AppResult.Error(
                                            message = "رصيد المخزون للصنف \"${product.name}\" يحتوي دقة عشرية تتجاوز 4 منازل.",
                                            code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                        )
                                    )
                                }
                                if (initialDbBalance != null && initialDbBalance.qtyOnHand.compareTo(BigDecimal.ZERO) < 0) {
                                    throw InventoryTxAbortException(
                                        AppResult.Error(
                                            message = "رُصد رصيد مخزون سالب غير صالح للصنف \"${product.name}\".",
                                            code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                        )
                                    )
                                }

                                val seenBatchIds = HashSet<String>(initialDbBatches.size)
                                var totalBatchesQty = BigDecimal.ZERO
                                for (dbBatch in initialDbBatches) {
                                    if (dbBatch.storeId != request.storeId ||
                                        dbBatch.warehouseId != request.warehouseId ||
                                        dbBatch.productId != input.productId
                                    ) {
                                        throw InventoryTxAbortException(
                                            AppResult.Error(
                                                message = "عدم تطابق نطاق دفعة الصلاحية (${dbBatch.batchNumber}) مع المتجر أو المستودع أو الصنف.",
                                                code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                            )
                                        )
                                    }
                                    if (!seenBatchIds.add(dbBatch.batchId)) {
                                        throw InventoryTxAbortException(
                                            AppResult.Error(
                                                message = "تكرر معرّف دفعة الصلاحية (${dbBatch.batchId}) للصنف \"${product.name}\".",
                                                code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                            )
                                        )
                                    }
                                    if (hasMoreThanFourDecimalPlaces(dbBatch.qtyRemaining)) {
                                        throw InventoryTxAbortException(
                                            AppResult.Error(
                                                message = "دفعة الصلاحية (${dbBatch.batchNumber}) للصنف \"${product.name}\" تتجاوز دقة 4 منازل عشرية.",
                                                code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                            )
                                        )
                                    }
                                    if (dbBatch.qtyRemaining.compareTo(BigDecimal.ZERO) < 0) {
                                        throw InventoryTxAbortException(
                                            AppResult.Error(
                                                message = "رُصدت كمية سالبة غير صالحة في دفعة الصلاحية (${dbBatch.batchNumber}).",
                                                code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                            )
                                        )
                                    }
                                    totalBatchesQty = totalBatchesQty.add(dbBatch.qtyRemaining)
                                }

                                val initialBalanceQty = initialDbBalance?.qtyOnHand ?: BigDecimal.ZERO
                                if (initialBalanceQty.compareTo(totalBatchesQty) != 0) {
                                    throw InventoryTxAbortException(
                                        AppResult.Error(
                                            message = "عدم تطابق بين رصيد stock_balances (${initialBalanceQty.toPlainString()}) ومجموع دفعات product_batches (${totalBatchesQty.toPlainString()}) للصنف \"${product.name}\".",
                                            code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                        )
                                    )
                                }

                                val map = LinkedHashMap<String, WorkingOutboundBatch>(initialDbBatches.size)
                                for (dbBatch in initialDbBatches) {
                                    val alreadyConsumed = explicitConsumedByBatchId[dbBatch.batchId] ?: BigDecimal.ZERO
                                    val remaining = WacCalculator.normalizeQty(dbBatch.qtyRemaining.subtract(alreadyConsumed))
                                    if (remaining.compareTo(BigDecimal.ZERO) < 0) {
                                        throw InventoryTxAbortException(
                                            AppResult.Error(
                                                message = "رصيد دفعة الصلاحية (${dbBatch.batchNumber}) غير كافٍ للصرف.",
                                                code = AppErrorCode.INSUFFICIENT_STOCK
                                            )
                                        )
                                    }
                                    map[dbBatch.batchId] = WorkingOutboundBatch(entity = dbBatch, remainingQty = remaining)
                                }
                                workingProductBatches[input.productId] = map
                                map
                            }

                            // 3. تشغيل FefoAllocator على النسخة العاملة للدفعات في الذاكرة
                            val candidates = productBatchMap.values.map { wb ->
                                FefoAllocator.Candidate(
                                    batchId = wb.entity.batchId,
                                    batchNumber = wb.entity.batchNumber,
                                    expiryDateEpochDay = wb.entity.expiryDateEpochDay,
                                    qtyRemaining = wb.remainingQty
                                )
                            }
                            val allocationResult = FefoAllocator.allocate(
                                requested = baseQtyAbs,
                                candidates = candidates,
                                todayEpochDay = effectiveTodayEpochDay
                            )
                            val allocations = when (allocationResult) {
                                is FefoAllocator.Result.Allocated -> allocationResult.allocations
                                is FefoAllocator.Result.InvalidQty -> throw InventoryTxAbortException(
                                    AppResult.Error(
                                        message = "الكمية المطلوبة للصرف غير صالحة للصنف \"${product.name}\".",
                                        code = AppErrorCode.VALIDATION_ERROR
                                    )
                                )
                                is FefoAllocator.Result.DuplicateBatchId -> throw InventoryTxAbortException(
                                    AppResult.Error(
                                        message = "تعارض في سلامة الدفعات: معرّفات دفعات مكررة (${allocationResult.duplicateBatchIds.joinToString(", ")}).",
                                        code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                    )
                                )
                                is FefoAllocator.Result.InvalidBatchQuantityPrecision -> throw InventoryTxAbortException(
                                    AppResult.Error(
                                        message = "فساد دقة عشرية في دفعات الصلاحية (${allocationResult.invalidBatchIds.joinToString(", ")}).",
                                        code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                    )
                                )
                                is FefoAllocator.Result.Insufficient -> throw InventoryTxAbortException(
                                    AppResult.Error(
                                        message = "الرصيد الصالح غير المنتهي للصنف \"${product.name}\" (${allocationResult.available.toPlainString()}) غير كافٍ لصرف (${allocationResult.requested.toPlainString()}).",
                                        code = AppErrorCode.INSUFFICIENT_STOCK
                                    )
                                )
                            }

                            // 4. فحوص دفاعية صارمة على مخرجات FefoAllocator (موجبة، دقة <= 4، غير مكررة، مجموع == baseQtyAbs)
                            if (allocations.isEmpty() || allocations.any { it.qty.compareTo(BigDecimal.ZERO) <= 0 }) {
                                throw InventoryTxAbortException(
                                    AppResult.Error("نتيجة تخصيص FEFO تحتوي على كمية غير موجبة.", AppErrorCode.LEDGER_INTEGRITY_ERROR)
                                )
                            }
                            if (allocations.any { hasMoreThanFourDecimalPlaces(it.qty) }) {
                                throw InventoryTxAbortException(
                                    AppResult.Error("نتيجة تخصيص FEFO تتجاوز دقة 4 منازل عشرية.", AppErrorCode.LEDGER_INTEGRITY_ERROR)
                                )
                            }
                            val seenAllocatedBatchIds = HashSet<String>(allocations.size)
                            if (allocations.any { !seenAllocatedBatchIds.add(it.batchId) }) {
                                throw InventoryTxAbortException(
                                    AppResult.Error("نتيجة تخصيص FEFO تحتوي على معرّف دفعة مكرر.", AppErrorCode.LEDGER_INTEGRITY_ERROR)
                                )
                            }
                            val allocatedSum = allocations.fold(BigDecimal.ZERO) { acc, alloc -> acc.add(alloc.qty) }
                            if (allocatedSum.compareTo(baseQtyAbs) != 0) {
                                throw InventoryTxAbortException(
                                    AppResult.Error("انحراف داخلي في مجموع كميات تخصيص FEFO مقارنة بالكمية المطلوبة.", AppErrorCode.LEDGER_INTEGRITY_ERROR)
                                )
                            }

                            // 5. سياسة تمثيل الوحدة المتسقة لجميع أسطر الإدخال الواحد دون تقريب صامت
                            val inputAllowsFractional = product.allowFractionalQty || unit.allowFractionalQty
                            val exactInputSplits = allocations.map { alloc ->
                                val splitQty = tryDivideExactWithinQtyScale(alloc.qty, factorToBase)
                                if (splitQty != null &&
                                    splitQty.compareTo(BigDecimal.ZERO) > 0 &&
                                    (inputAllowsFractional || splitQty.stripTrailingZeros().scale() <= 0)
                                ) {
                                    splitQty
                                } else {
                                    null
                                }
                            }
                            val canKeepInputUnit = exactInputSplits.all { it != null } &&
                                exactInputSplits.fold(BigDecimal.ZERO) { acc, q -> acc.add(q!!) }.compareTo(input.inputQty) == 0

                            val pieces = if (canKeepInputUnit) {
                                allocations.mapIndexed { idx, alloc ->
                                    ResolvedDispatchPiece(
                                        inputUnitId = input.inputUnitId,
                                        inputQty = exactInputSplits[idx]!!,
                                        unitFactorToBase = factorToBase,
                                        baseQtyAbs = WacCalculator.normalizeQty(alloc.qty),
                                        batchId = alloc.batchId,
                                        batchNumber = alloc.batchNumber,
                                        expiryDateEpochDay = alloc.expiryDateEpochDay
                                    )
                                }
                            } else {
                                val baseUnit = if (input.inputUnitId == product.baseUnitId) {
                                    unit
                                } else {
                                    db.unitOfMeasureDao().getUnitById(request.storeId, product.baseUnitId)
                                        ?: throw InventoryTxAbortException(
                                            AppResult.Error(
                                                message = "الوحدة الأساسية للصنف \"${product.name}\" غير موجودة في هذا المتجر.",
                                                code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                            )
                                        )
                                }
                                val baseAllowsFractional = product.allowFractionalQty || baseUnit.allowFractionalQty
                                val hasFractionalBaseSplit = allocations.any { it.qty.stripTrailingZeros().scale() > 0 }
                                if (hasFractionalBaseSplit && !baseAllowsFractional) {
                                    throw InventoryTxAbortException(
                                        AppResult.Error(
                                            message = "تعذر تمثيل تقسيم FEFO للصنف \"${product.name}\" دون كمية كسرية في الوحدة الأساسية (${baseUnit.nameAr})، بينما الصنف والوحدة الأساسية لا يسمحان بالكسور.",
                                            code = AppErrorCode.VALIDATION_ERROR
                                        )
                                    )
                                }
                                val oneFactor = WacCalculator.normalizeQty(BigDecimal.ONE)
                                allocations.map { alloc ->
                                    val normalizedAllocQty = WacCalculator.normalizeQty(alloc.qty)
                                    ResolvedDispatchPiece(
                                        inputUnitId = product.baseUnitId,
                                        inputQty = normalizedAllocQty,
                                        unitFactorToBase = oneFactor,
                                        baseQtyAbs = normalizedAllocQty,
                                        batchId = alloc.batchId,
                                        batchNumber = alloc.batchNumber,
                                        expiryDateEpochDay = alloc.expiryDateEpochDay
                                    )
                                }
                            }

                            // 6. خصم الكميات المخصّصة من النسخة العاملة للدفعات في الذاكرة لخدمة أي سطر لاحق لنفس الصنف
                            for (alloc in allocations) {
                                val workingBatch = productBatchMap[alloc.batchId]
                                    ?: throw InventoryTxAbortException(
                                        AppResult.Error("تعارض داخلي: معرّف الدفعة المخصّصة (${alloc.batchId}) غير موجود في الذاكرة.", AppErrorCode.LEDGER_INTEGRITY_ERROR)
                                    )
                                val remainingAfter = WacCalculator.normalizeQty(workingBatch.remainingQty.subtract(alloc.qty))
                                if (remainingAfter.compareTo(BigDecimal.ZERO) < 0) {
                                    throw InventoryTxAbortException(
                                        AppResult.Error("تعارض داخلي: كمية الدفعة المتبقية أصبحت سالبة بعد التخصيص.", AppErrorCode.LEDGER_INTEGRITY_ERROR)
                                    )
                                }
                                workingBatch.remainingQty = remainingAfter
                            }

                            pieces
                        } else {
                            // المسار الصريح القائم (U4 / U4-R2) مع التزامن مع خريطة الدفعات العاملة إن وُجدت لسطر FEFO سابق لنفس الصنف
                            var resolvedExplicitBatchId: String? = null
                            if (cleanBatchNumber != null && inputExpiryDateEpochDay != null && direction == StockDirection.OUT) {
                                val loadedProductMap = workingProductBatches[input.productId]
                                if (loadedProductMap != null) {
                                    val workingBatch = loadedProductMap.values.firstOrNull {
                                        it.entity.batchNumber == cleanBatchNumber &&
                                            it.entity.expiryDateEpochDay == inputExpiryDateEpochDay
                                    } ?: throw InventoryTxAbortException(
                                        AppResult.Error(
                                            message = "رصيد دفعة الصلاحية ($cleanBatchNumber) غير كافٍ للصرف أو غير موجودة في هذا المستودع.",
                                            code = AppErrorCode.INSUFFICIENT_STOCK
                                        )
                                    )
                                    val actualBatch = workingBatch.entity
                                    if (actualBatch.storeId != request.storeId ||
                                        actualBatch.warehouseId != request.warehouseId ||
                                        actualBatch.productId != input.productId ||
                                        actualBatch.batchNumber != cleanBatchNumber ||
                                        actualBatch.expiryDateEpochDay != inputExpiryDateEpochDay
                                    ) {
                                        throw InventoryTxAbortException(
                                            AppResult.Error(
                                                message = "عدم تطابق نطاق دفعة الصلاحية ($cleanBatchNumber) مع المتجر أو المستودع أو الصنف.",
                                                code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                            )
                                        )
                                    }
                                    when (request.movementType) {
                                        StockMovementType.SALE_OUT -> {
                                            if (actualBatch.expiryDateEpochDay < effectiveTodayEpochDay) {
                                                throw InventoryTxAbortException(
                                                    AppResult.Error(
                                                        message = "لا يمكن بيع الدفعة (${actualBatch.batchNumber}) للصنف \"${product.name}\" لأنها منتهية الصلاحية.",
                                                        code = AppErrorCode.VALIDATION_ERROR
                                                    )
                                                )
                                            }
                                        }
                                        else -> Unit
                                    }
                                    if (workingBatch.remainingQty < baseQtyAbs) {
                                        throw InventoryTxAbortException(
                                            AppResult.Error(
                                                message = "رصيد دفعة الصلاحية (${actualBatch.batchNumber}) غير كافٍ للصرف.",
                                                code = AppErrorCode.INSUFFICIENT_STOCK
                                            )
                                        )
                                    }
                                    workingBatch.remainingQty = WacCalculator.normalizeQty(workingBatch.remainingQty.subtract(baseQtyAbs))
                                    resolvedExplicitBatchId = actualBatch.batchId
                                } else {
                                    val batchKey = BatchLookupKey(
                                        productId = input.productId,
                                        batchNumber = cleanBatchNumber,
                                        expiryDateEpochDay = inputExpiryDateEpochDay
                                    )
                                    val (actualBatch, remainingBeforeLine) = workingOutboundBatchRemaining[batchKey] ?: run {
                                        val dbBatch = ledgerDao.getBatch(
                                            storeId = request.storeId,
                                            warehouseId = request.warehouseId,
                                            productId = input.productId,
                                            batchNumber = cleanBatchNumber,
                                            expiryDateEpochDay = inputExpiryDateEpochDay
                                        ) ?: throw InventoryTxAbortException(
                                            AppResult.Error(
                                                message = "رصيد دفعة الصلاحية ($cleanBatchNumber) غير كافٍ للصرف أو غير موجودة في هذا المستودع.",
                                                code = AppErrorCode.INSUFFICIENT_STOCK
                                            )
                                        )
                                        if (dbBatch.storeId != request.storeId ||
                                            dbBatch.warehouseId != request.warehouseId ||
                                            dbBatch.productId != input.productId ||
                                            dbBatch.batchNumber != cleanBatchNumber ||
                                            dbBatch.expiryDateEpochDay != inputExpiryDateEpochDay
                                        ) {
                                            throw InventoryTxAbortException(
                                                AppResult.Error(
                                                    message = "عدم تطابق نطاق دفعة الصلاحية ($cleanBatchNumber) مع المتجر أو المستودع أو الصنف.",
                                                    code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                                )
                                            )
                                        }
                                        if (dbBatch.qtyRemaining < BigDecimal.ZERO) {
                                            throw InventoryTxAbortException(
                                                AppResult.Error(
                                                    message = "رُصدت كمية سالبة غير صالحة في دفعة الصلاحية (${dbBatch.batchNumber}).",
                                                    code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                                )
                                            )
                                        }
                                        dbBatch to WacCalculator.normalizeQty(dbBatch.qtyRemaining)
                                    }

                                    when (request.movementType) {
                                        StockMovementType.SALE_OUT -> {
                                            if (actualBatch.expiryDateEpochDay < effectiveTodayEpochDay) {
                                                throw InventoryTxAbortException(
                                                    AppResult.Error(
                                                        message = "لا يمكن بيع الدفعة (${actualBatch.batchNumber}) للصنف \"${product.name}\" لأنها منتهية الصلاحية.",
                                                        code = AppErrorCode.VALIDATION_ERROR
                                                    )
                                                )
                                            }
                                        }
                                        // EXPIRY_OUT / DAMAGE_OUT / ADJUSTMENT_OUT / TRANSFER_OUT / RETURN_OUT:
                                        // لا يُفرض عليها حظر تاريخي في U4 وتبقى خاضعة لصلاحيات RBAC ورصيد الدفعة.
                                        else -> Unit
                                    }

                                    if (remainingBeforeLine < baseQtyAbs) {
                                        throw InventoryTxAbortException(
                                            AppResult.Error(
                                                message = "رصيد دفعة الصلاحية (${actualBatch.batchNumber}) غير كافٍ للصرف.",
                                                code = AppErrorCode.INSUFFICIENT_STOCK
                                            )
                                        )
                                    }
                                    workingOutboundBatchRemaining[batchKey] =
                                        actualBatch to WacCalculator.normalizeQty(remainingBeforeLine.subtract(baseQtyAbs))
                                    explicitConsumedByBatchId[actualBatch.batchId] = WacCalculator.normalizeQty(
                                        (explicitConsumedByBatchId[actualBatch.batchId] ?: BigDecimal.ZERO).add(baseQtyAbs)
                                    )
                                    resolvedExplicitBatchId = actualBatch.batchId
                                }
                            }

                            listOf(
                                ResolvedDispatchPiece(
                                    inputUnitId = input.inputUnitId,
                                    inputQty = WacCalculator.normalizeQty(input.inputQty),
                                    unitFactorToBase = factorToBase,
                                    baseQtyAbs = baseQtyAbs,
                                    batchId = resolvedExplicitBatchId,
                                    batchNumber = cleanBatchNumber,
                                    expiryDateEpochDay = inputExpiryDateEpochDay
                                )
                            )
                        }

                        for (piece in resolvedPieces) {
                            val (currentSnapshot, currentSeq) = workingSnapshots[input.productId] ?: run {
                                val dbBalance = ledgerDao.getBalance(request.storeId, request.warehouseId, input.productId)
                                if (dbBalance == null) {
                                    productsNeedingZeroBalance.add(input.productId)
                                    WacCalculator.BalanceSnapshot(
                                        qty = WacCalculator.ZERO_QTY,
                                        totalValue = WacCalculator.ZERO_VALUE,
                                        wac = WacCalculator.ZERO_WAC
                                    ).normalized() to 0L
                                } else {
                                    WacCalculator.BalanceSnapshot(
                                        qty = dbBalance.qtyOnHand,
                                        totalValue = dbBalance.totalCostValue,
                                        wac = dbBalance.avgUnitCost
                                    ).normalized() to dbBalance.lastLedgerSeq
                                }
                            }

                            val wacStep = when (direction) {
                                StockDirection.IN -> {
                                    val lineTotalCostInSource: BigDecimal = when {
                                        input.explicitLineTotalCostInSourceCurrency != null -> {
                                            if (input.explicitLineTotalCostInSourceCurrency < BigDecimal.ZERO) {
                                                throw InventoryTxAbortException(AppResult.Error("تكلفة السطر لا يمكن أن تكون سالبة.", AppErrorCode.VALIDATION_ERROR))
                                            }
                                            input.explicitLineTotalCostInSourceCurrency
                                        }
                                        input.inputUnitCostInSourceCurrency != null -> {
                                            if (input.inputUnitCostInSourceCurrency < BigDecimal.ZERO) {
                                                throw InventoryTxAbortException(AppResult.Error("تكلفة الوحدة لا يمكن أن تكون سالبة.", AppErrorCode.VALIDATION_ERROR))
                                            }
                                            input.inputQty.multiply(input.inputUnitCostInSourceCurrency, HIGH_MC)
                                        }
                                        request.movementType == StockMovementType.RETURN_IN && currentSnapshot.wac > BigDecimal.ZERO -> {
                                            piece.baseQtyAbs.multiply(currentSnapshot.wac, HIGH_MC)
                                                .divide(exchangeRateToBase, 6, WacCalculator.ROUNDING_MODE)
                                        }
                                        else -> throw InventoryTxAbortException(
                                            AppResult.Error("تكلفة الشراء/التوريد مطلوبة لحركات الوارد للصنف \"${product.name}\".", AppErrorCode.VALIDATION_ERROR)
                                        )
                                    }
                                    val lineTotalCostBase = WacCalculator.normalizeValue(
                                        lineTotalCostInSource.multiply(exchangeRateToBase, HIGH_MC)
                                    )
                                    WacCalculator.applyInbound(
                                        current = currentSnapshot,
                                        baseQtyIn = piece.baseQtyAbs,
                                        lineTotalCostBase = lineTotalCostBase
                                    )
                                }
                                StockDirection.OUT -> {
                                    if (currentSnapshot.qty < piece.baseQtyAbs) {
                                        throw InventoryTxAbortException(
                                            AppResult.Error(
                                                message = "الرصيد المتوفر للصنف \"${product.name}\" (${currentSnapshot.qty.toPlainString()}) غير كافٍ لصرف (${piece.baseQtyAbs.toPlainString()}). المخزون السالب ممنوع مطلقاً.",
                                                code = AppErrorCode.INSUFFICIENT_STOCK
                                            )
                                        )
                                    }
                                    WacCalculator.applyOutbound(
                                        current = currentSnapshot,
                                        baseQtyOut = piece.baseQtyAbs
                                    )
                                }
                            }

                            val nextSeq = currentSeq + 1L
                            workingSnapshots[input.productId] = wacStep.after to nextSeq
                            movementTotalCostBase = WacCalculator.normalizeValue(
                                movementTotalCostBase.add(wacStep.lineTotalCostBase)
                            )

                            preparedLines.add(
                                PreparedLine(
                                    lineEntity = StockMovementLineEntity(
                                        lineId = ArabicFormatters.generateRecordId("SML"),
                                        movementId = movementId,
                                        storeId = request.storeId,
                                        warehouseId = request.warehouseId,
                                        productId = input.productId,
                                        ledgerSeq = nextSeq,
                                        direction = direction.name,
                                        inputUnitId = piece.inputUnitId,
                                        inputQty = piece.inputQty,
                                        unitFactorToBase = piece.unitFactorToBase,
                                        baseQtyDelta = wacStep.baseQtyDelta,
                                        unitCostBase = wacStep.unitCostBase,
                                        lineTotalCostBase = wacStep.lineTotalCostBase,
                                        qtyBefore = wacStep.before.qty,
                                        qtyAfter = wacStep.after.qty,
                                        valueBefore = wacStep.before.totalValue,
                                        valueAfter = wacStep.after.totalValue,
                                        wacBefore = wacStep.before.wac,
                                        wacAfter = wacStep.after.wac,
                                        batchNumber = piece.batchNumber,
                                        expiryDateEpochDay = piece.expiryDateEpochDay,
                                        createdAt = now
                                    ),
                                    expectedOldSeq = currentSeq,
                                    productId = input.productId,
                                    batchId = piece.batchId,
                                    batchNumber = piece.batchNumber,
                                    expiryDateEpochDay = piece.expiryDateEpochDay,
                                    baseQtyAbs = piece.baseQtyAbs
                                )
                            )
                        }
                    }

                    // 4. تهيئة الأرصدة الصفرية الناقصة وإدراج رأس الحركة مرة واحدة (Append-Only) بعد نجاح جميع الفحوص
                    for (productId in productsNeedingZeroBalance) {
                        ledgerDao.insertZeroBalanceIfMissing(
                            StockBalanceEntity(
                                storeId = request.storeId,
                                warehouseId = request.warehouseId,
                                productId = productId,
                                qtyOnHand = WacCalculator.ZERO_QTY,
                                totalCostValue = WacCalculator.ZERO_VALUE,
                                avgUnitCost = WacCalculator.ZERO_WAC,
                                lastLedgerSeq = 0L,
                                lastMovementAt = null,
                                updatedAt = now
                            )
                        )
                    }

                    val movementEntity = StockMovementEntity(
                        movementId = movementId,
                        storeId = request.storeId,
                        warehouseId = request.warehouseId,
                        movementType = request.movementType.name,
                        referenceType = request.referenceType.trim(),
                        referenceId = request.referenceId.trim(),
                        idempotencyKey = cleanIdempotencyKey,
                        requestHash = requestHash,
                        currencyCode = baseCurrency.code,
                        sourceCurrencyCode = sourceCurrency.code,
                        exchangeRateId = exchangeRateId,
                        exchangeRateToBase = exchangeRateToBase,
                        totalCostValue = movementTotalCostBase,
                        notes = request.notes.trim(),
                        createdByUserId = actor.userId,
                        createdByName = actor.fullName,
                        movementTimestamp = request.movementTimestamp,
                        createdAt = now
                    )
                    ledgerDao.insertMovement(movementEntity)

                    // 5. إدراج سطور الدفتر وتحديث stock_balances ودفعات الصلاحية بتحديث مقيد النطاق وتدقيق مشغّلات SQLite
                    for (prep in preparedLines) {
                        val line = prep.lineEntity
                        ledgerDao.insertMovementLine(line)

                        val rowsUpdated = ledgerDao.updateBalanceChecked(
                            storeId = line.storeId,
                            warehouseId = line.warehouseId,
                            productId = line.productId,
                            expectedOldSeq = prep.expectedOldSeq,
                            newLedgerSeq = line.ledgerSeq,
                            qtyAfter = line.qtyAfter,
                            valueAfter = line.valueAfter,
                            wacAfter = line.wacAfter,
                            movementTimestamp = request.movementTimestamp,
                            updatedAt = now
                        )
                        if (rowsUpdated != 1) {
                            throw InventoryTxAbortException(
                                AppResult.Error("تعارض تزامن في تحديث رصيد المخزون وتسلسل الدفتر.", AppErrorCode.LEDGER_INTEGRITY_ERROR)
                            )
                        }

                        // تحديث دفعة الصلاحية إن وُجدت باستخدام التحديث المقيد بالنطاق والتحقق من rowsUpdated == 1
                        if (prep.batchNumber != null && prep.expiryDateEpochDay != null) {
                            val existingBatch = ledgerDao.getBatch(
                                storeId = line.storeId,
                                warehouseId = line.warehouseId,
                                productId = line.productId,
                                batchNumber = prep.batchNumber,
                                expiryDateEpochDay = prep.expiryDateEpochDay
                            )
                            if (direction == StockDirection.IN) {
                                if (existingBatch == null) {
                                    ledgerDao.insertBatch(
                                        ProductBatchEntity(
                                            batchId = ArabicFormatters.generateRecordId("BCH"),
                                            storeId = line.storeId,
                                            warehouseId = line.warehouseId,
                                            productId = line.productId,
                                            batchNumber = prep.batchNumber,
                                            expiryDateEpochDay = prep.expiryDateEpochDay,
                                            qtyRemaining = prep.baseQtyAbs,
                                            createdAt = now,
                                            updatedAt = now
                                        )
                                    )
                                } else {
                                    if (existingBatch.storeId != line.storeId ||
                                        existingBatch.warehouseId != line.warehouseId ||
                                        existingBatch.productId != line.productId ||
                                        existingBatch.qtyRemaining < BigDecimal.ZERO
                                    ) {
                                        throw InventoryTxAbortException(
                                            AppResult.Error(
                                                message = "تعارض في سلامة نطاق سجل دفعة الصلاحية (${prep.batchNumber}).",
                                                code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                            )
                                        )
                                    }
                                    val batchRowsUpdated = ledgerDao.updateBatchQtyScoped(
                                        batchId = existingBatch.batchId,
                                        storeId = line.storeId,
                                        warehouseId = line.warehouseId,
                                        productId = line.productId,
                                        newQty = WacCalculator.normalizeQty(existingBatch.qtyRemaining.add(prep.baseQtyAbs)),
                                        updatedAt = now
                                    )
                                    if (batchRowsUpdated != 1) {
                                        throw InventoryTxAbortException(
                                            AppResult.Error(
                                                message = "تعارض تزامن أو نطاق عند تحديث دفعة الصلاحية (${prep.batchNumber}).",
                                                code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                            )
                                        )
                                    }
                                }
                            } else {
                                if (existingBatch == null ||
                                    existingBatch.storeId != line.storeId ||
                                    existingBatch.warehouseId != line.warehouseId ||
                                    existingBatch.productId != line.productId ||
                                    (prep.batchId != null && existingBatch.batchId != prep.batchId)
                                ) {
                                    throw InventoryTxAbortException(
                                        AppResult.Error(
                                            message = "تعارض في سلامة نطاق دفعة الصلاحية (${prep.batchNumber}) أثناء الصرف.",
                                            code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                        )
                                    )
                                }
                                if (existingBatch.qtyRemaining < prep.baseQtyAbs) {
                                    throw InventoryTxAbortException(
                                        AppResult.Error("رصيد دفعة الصلاحية (${prep.batchNumber}) غير كافٍ للصرف.", AppErrorCode.INSUFFICIENT_STOCK)
                                    )
                                }
                                val batchRowsUpdated = ledgerDao.updateBatchQtyScoped(
                                    batchId = existingBatch.batchId,
                                    storeId = line.storeId,
                                    warehouseId = line.warehouseId,
                                    productId = line.productId,
                                    newQty = WacCalculator.normalizeQty(existingBatch.qtyRemaining.subtract(prep.baseQtyAbs)),
                                    updatedAt = now
                                )
                                if (batchRowsUpdated != 1) {
                                    throw InventoryTxAbortException(
                                        AppResult.Error(
                                            message = "تعارض تزامن أو نطاق عند خصم دفعة الصلاحية (${prep.batchNumber}).",
                                            code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                        )
                                    )
                                }
                            }
                        }
                    }

                    // 6. قيد تدقيق محاسبي ذري ضمن نفس المعاملة
                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            logId = ArabicFormatters.generateRecordId("AUD"),
                            storeId = request.storeId,
                            actorUserId = actor.userId,
                            actorName = actor.fullName,
                            actorRole = actor.role.name,
                            action = AuditAction.STOCK_MOVEMENT_POSTED.name,
                            entityType = AuditEntityType.INVENTORY.name,
                            entityId = movementId,
                            summary = "${request.movementType.arabicTitle} (${request.referenceType}:${request.referenceId}) — عدد السطور: ${preparedLines.size}",
                            financialAmount = movementTotalCostBase,
                            timestamp = now
                        )
                    )

                    postedResult = PostedStockMovementResult(
                        movement = movementEntity.toPostedSummary(includeCostsInResponse),
                        lines = preparedLines.map { it.lineEntity.toPostedSummary(includeCostsInResponse) },
                        wasIdempotentReplay = false,
                        costsIncluded = includeCostsInResponse
                    )
                }
            }
            AppResult.Success(postedResult!!)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (error is InventoryTxAbortException) return error.error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error(
                message = "فشل ترحيل حركة المخزون وتم التراجع الذري الكامل (Rollback): ${error.message.orEmpty()}",
                code = AppErrorCode.DATABASE_ERROR,
                cause = error
            )
        }
    }

    override suspend fun getStockBalance(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<StockBalance?> {
        if (!canViewProductCost(actor, storeId)) {
            return recordDeniedAndFail(
                actor,
                storeId,
                AuditEntityType.INVENTORY,
                productId,
                "محاولة غير مصرح بها لقراءة رصيد وتكلفة المخزون (WAC)"
            )
        }
        return runCatching {
            val balance = databaseHolder.withDbOperation { db ->
                db.stockLedgerDao().getBalance(storeId, warehouseId, productId)?.toDomain()
            }
            AppResult.Success(balance)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر قراءة رصيد المخزون.", AppErrorCode.DATABASE_ERROR, error)
        }
    }

    override fun observeBalancesForWarehouse(
        actor: UserAccount,
        storeId: String,
        warehouseId: String
    ): Flow<List<StockBalance>> {
        if (!canViewProductCost(actor, storeId)) return flowOf(emptyList())
        return databaseHolder.observe { db ->
            db.stockLedgerDao().observeBalancesForWarehouse(storeId, warehouseId)
                .map { list -> list.map { it.toDomain() } }
        }
    }

    override suspend fun getLedgerLines(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<List<StockMovementLine>> {
        if (!canViewProductCost(actor, storeId)) {
            return recordDeniedAndFail(
                actor,
                storeId,
                AuditEntityType.INVENTORY,
                productId,
                "محاولة غير مصرح بها لقراءة سطور دفتر المخزون المالية وتكاليف WAC"
            )
        }
        return runCatching {
            val lines = databaseHolder.withDbOperation { db ->
                db.stockLedgerDao().getLedgerLinesOrdered(storeId, warehouseId, productId)
                    .map { it.toDomain() }
            }
            AppResult.Success(lines)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر قراءة سطور دفتر المخزون.", AppErrorCode.DATABASE_ERROR, error)
        }
    }

    override fun observeRecentMovements(
        actor: UserAccount,
        storeId: String,
        limit: Int
    ): Flow<List<StockMovement>> {
        if (!canViewProductCost(actor, storeId)) return flowOf(emptyList())
        return databaseHolder.observe { db ->
            db.stockLedgerDao().observeRecentMovements(storeId, limit)
                .map { list -> list.map { it.toDomain() } }
        }
    }

    override suspend fun getOperationalStockBalance(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<OperationalStockBalance?> {
        if (!actor.isActive || actor.storeId != storeId) {
            return recordDeniedAndFail(
                actor,
                storeId,
                AuditEntityType.INVENTORY,
                productId,
                "محاولة غير مصرح بها لقراءة الكمية التشغيلية من خارج نطاق المتجر أو بحساب معطّل"
            )
        }
        return runCatching {
            val balance = databaseHolder.withDbOperation { db ->
                db.stockLedgerDao().getBalance(storeId, warehouseId, productId)?.toOperational()
            }
            AppResult.Success(balance)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر قراءة الكمية التشغيلية للمخزون.", AppErrorCode.DATABASE_ERROR, error)
        }
    }

    override fun observeOperationalBalancesForWarehouse(
        actor: UserAccount,
        storeId: String,
        warehouseId: String
    ): Flow<List<OperationalStockBalance>> {
        if (!actor.isActive || actor.storeId != storeId) return flowOf(emptyList())
        return databaseHolder.observe { db ->
            db.stockLedgerDao().observeBalancesForWarehouse(storeId, warehouseId)
                .map { list -> list.map { it.toOperational() } }
        }
    }

    override suspend fun getOperationalLedgerLines(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<List<OperationalStockMovementLine>> {
        if (!actor.isActive || actor.storeId != storeId) {
            return recordDeniedAndFail(
                actor,
                storeId,
                AuditEntityType.INVENTORY,
                productId,
                "محاولة غير مصرح بها لقراءة حركات الكميات التشغيلية"
            )
        }
        return runCatching {
            val lines = databaseHolder.withDbOperation { db ->
                db.stockLedgerDao().getLedgerLinesOrdered(storeId, warehouseId, productId)
                    .map { it.toOperational() }
            }
            AppResult.Success(lines)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر قراءة حركات الكميات التشغيلية.", AppErrorCode.DATABASE_ERROR, error)
        }
    }

    override fun observeOperationalRecentMovements(
        actor: UserAccount,
        storeId: String,
        limit: Int
    ): Flow<List<OperationalStockMovement>> {
        if (!actor.isActive || actor.storeId != storeId) return flowOf(emptyList())
        return databaseHolder.observe { db ->
            db.stockLedgerDao().observeRecentMovements(storeId, limit)
                .map { list -> list.map { it.toOperational() } }
        }
    }

    override fun observeBatchesForProduct(
        storeId: String,
        warehouseId: String,
        productId: String
    ): Flow<List<ProductBatch>> =
        databaseHolder.observe { db ->
            db.stockLedgerDao().observeBatchesForProduct(storeId, warehouseId, productId)
                .map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getAllBatchesForProductFefo(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<List<ProductBatch>> {
        if (!canManageOrAuditBatches(actor, storeId)) {
            return recordDeniedAndFail(
                actor,
                storeId,
                AuditEntityType.INVENTORY,
                productId,
                "محاولة غير مصرح بها لاستعراض جميع دفعات الصلاحية"
            )
        }
        return runCatching {
            val batches = databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    requireScopedWarehouseAndProduct(db, storeId, warehouseId, productId)
                    db.stockLedgerDao()
                        .getBatchesForProductFefo(storeId, warehouseId, productId)
                        .map { it.toDomain() }
                        .sortedWith(FEFO_BATCH_COMPARATOR)
                }
            }
            AppResult.Success(batches)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (error is InventoryTxAbortException) return error.error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر قراءة دفعات الصلاحية.", AppErrorCode.DATABASE_ERROR, error)
        }
    }

    override suspend fun getValidBatchesForProductFefo(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String,
        todayEpochDay: Long
    ): AppResult<List<ProductBatch>> {
        if (!canReadValidBatches(actor, storeId)) {
            return recordDeniedAndFail(
                actor,
                storeId,
                AuditEntityType.INVENTORY,
                productId,
                "محاولة غير مصرح بها لاستعراض دفعات الصلاحية السارية (FEFO)"
            )
        }
        return runCatching {
            val batches = databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    requireScopedWarehouseAndProduct(db, storeId, warehouseId, productId)
                    db.stockLedgerDao()
                        .getNonExpiredBatchesForProductFefo(storeId, warehouseId, productId, todayEpochDay)
                        .filter { it.qtyRemaining.compareTo(BigDecimal.ZERO) > 0 }
                        .map { it.toDomain() }
                        .sortedWith(FEFO_BATCH_COMPARATOR)
                }
            }
            AppResult.Success(batches)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (error is InventoryTxAbortException) return error.error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر قراءة دفعات الصلاحية السارية.", AppErrorCode.DATABASE_ERROR, error)
        }
    }

    override suspend fun getExpiredBatchesForProduct(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String,
        todayEpochDay: Long
    ): AppResult<List<ProductBatch>> {
        if (!canManageOrAuditBatches(actor, storeId)) {
            return recordDeniedAndFail(
                actor,
                storeId,
                AuditEntityType.INVENTORY,
                productId,
                "محاولة غير مصرح بها لاستعراض الدفعات منتهية الصلاحية"
            )
        }
        return runCatching {
            val batches = databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    requireScopedWarehouseAndProduct(db, storeId, warehouseId, productId)
                    db.stockLedgerDao()
                        .getExpiredBatchesForProductFefo(storeId, warehouseId, productId, todayEpochDay)
                        .filter { it.qtyRemaining.compareTo(BigDecimal.ZERO) > 0 }
                        .map { it.toDomain() }
                        .sortedWith(FEFO_BATCH_COMPARATOR)
                }
            }
            AppResult.Success(batches)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (error is InventoryTxAbortException) return error.error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر قراءة الدفعات منتهية الصلاحية.", AppErrorCode.DATABASE_ERROR, error)
        }
    }

    override suspend fun planFefoAllocation(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String,
        requestedQty: BigDecimal,
        todayEpochDay: Long
    ): AppResult<FefoAllocator.Result> {
        if (!canPlanFefoDispatch(actor, storeId)) {
            return recordDeniedAndFail(
                actor,
                storeId,
                AuditEntityType.INVENTORY,
                productId,
                "محاولة غير مصرح بها لتخطيط تخصيص الدفعات وفق FEFO"
            )
        }
        return runCatching {
            val allocationResult = databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    val product = requireScopedWarehouseAndProduct(db, storeId, warehouseId, productId)
                    if (!product.trackExpiry) {
                        throw InventoryTxAbortException(
                            AppResult.Error(
                                message = "الصنف \"${product.name}\" لا يتتبع تواريخ الصلاحية؛ لا ينطبق عليه تخصيص FEFO.",
                                code = AppErrorCode.VALIDATION_ERROR
                            )
                        )
                    }
                    // جلب جميع دفعات النطاق (بما فيها المنتهية والصفرية) دون تصفية مسبقة أو تقريب
                    // لكي ينفّذ FefoAllocator فحوص التكرار والدقة على كامل مجموعة المرشحين.
                    val candidates = db.stockLedgerDao()
                        .getBatchesForProductFefo(storeId, warehouseId, productId)
                        .map { it.toFefoCandidate() }
                    FefoAllocator.allocate(
                        requested = requestedQty,
                        candidates = candidates,
                        todayEpochDay = todayEpochDay
                    )
                }
            }
            AppResult.Success(allocationResult)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (error is InventoryTxAbortException) return error.error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر إعداد خطة تخصيص FEFO.", AppErrorCode.DATABASE_ERROR, error)
        }
    }

    override suspend fun checkProductBatchConsistency(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String,
        todayEpochDay: Long
    ): AppResult<ProductBatchConsistencyReport> {
        if (!canManageOrAuditBatches(actor, storeId)) {
            return recordDeniedAndFail(
                actor,
                storeId,
                AuditEntityType.INVENTORY,
                productId,
                "محاولة غير مصرح بها لتشغيل فحص اتساق دفعات المخزون"
            )
        }
        return runCatching {
            val report = databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    val product = requireScopedWarehouseAndProduct(db, storeId, warehouseId, productId)
                    val balance = db.stockLedgerDao().getBalance(storeId, warehouseId, productId)
                    val batches = db.stockLedgerDao()
                        .getBatchesForProductFefo(storeId, warehouseId, productId)
                        .sortedWith(
                            compareBy<ProductBatchEntity> { it.expiryDateEpochDay }
                                .thenBy { it.batchNumber }
                                .thenBy { it.batchId }
                        )

                    val stockBalanceQtyOnHand = balance?.qtyOnHand ?: BigDecimal.ZERO
                    var totalBatchesQty = BigDecimal.ZERO
                    var nonExpiredBatchesQty = BigDecimal.ZERO
                    var expiredBatchesQty = BigDecimal.ZERO
                    var nonExpiredBatchCount = 0
                    var expiredBatchCount = 0
                    val invalidPrecisionBatchIds = sortedSetOf<String>()
                    val negativeBatchIds = sortedSetOf<String>()
                    val zeroQtyBatchIds = sortedSetOf<String>()

                    for (batch in batches) {
                        val qty = batch.qtyRemaining
                        totalBatchesQty = totalBatchesQty.add(qty)
                        if (batch.expiryDateEpochDay >= todayEpochDay) {
                            nonExpiredBatchesQty = nonExpiredBatchesQty.add(qty)
                            nonExpiredBatchCount++
                        } else {
                            expiredBatchesQty = expiredBatchesQty.add(qty)
                            expiredBatchCount++
                        }
                        if (hasMoreThanFourDecimalPlaces(qty)) {
                            invalidPrecisionBatchIds.add(batch.batchId)
                        }
                        if (qty.compareTo(BigDecimal.ZERO) < 0) {
                            negativeBatchIds.add(batch.batchId)
                        } else if (qty.compareTo(BigDecimal.ZERO) == 0) {
                            zeroQtyBatchIds.add(batch.batchId)
                        }
                    }

                    val balanceHasInvalidPrecision = balance != null &&
                        hasMoreThanFourDecimalPlaces(balance.qtyOnHand)
                    val balanceIsNegative = balance != null &&
                        balance.qtyOnHand.compareTo(BigDecimal.ZERO) < 0
                    val difference = stockBalanceQtyOnHand.subtract(totalBatchesQty)

                    val notes = mutableListOf<String>()
                    if (invalidPrecisionBatchIds.isNotEmpty()) {
                        notes.add(
                            "توجد دفعات بدقة عشرية تتجاوز 4 خانات (بدون تقريب): ${invalidPrecisionBatchIds.joinToString(", ")}"
                        )
                    }
                    if (balanceHasInvalidPrecision) {
                        notes.add(
                            "رصيد stock_balances.qty_on_hand (${stockBalanceQtyOnHand.toPlainString()}) يتجاوز دقة 4 خانات عشرية."
                        )
                    }
                    if (negativeBatchIds.isNotEmpty()) {
                        notes.add(
                            "توجد دفعات بكمية سالبة غير صالحة: ${negativeBatchIds.joinToString(", ")}"
                        )
                    }
                    if (balanceIsNegative) {
                        notes.add(
                            "رصيد stock_balances.qty_on_hand سالب (${stockBalanceQtyOnHand.toPlainString()})."
                        )
                    }

                    val hasPrecisionViolation = invalidPrecisionBatchIds.isNotEmpty() || balanceHasInvalidPrecision
                    val hasNegativeViolation = negativeBatchIds.isNotEmpty() || balanceIsNegative

                    val status = if (!product.trackExpiry) {
                        if (batches.isNotEmpty()) {
                            val batchDetails = batches.joinToString(", ") { b ->
                                "${b.batchNumber}[${b.batchId}]=${b.qtyRemaining.toPlainString()}"
                            }
                            notes.add(
                                "بيانات دفعات غير متوقعة لصنف غير متتبع للصلاحية (trackExpiry=false): " +
                                    "عدد الدفعات=${batches.size}، إجمالي الكمية=${totalBatchesQty.toPlainString()} " +
                                    "(غير منتهية=${nonExpiredBatchesQty.toPlainString()} [$nonExpiredBatchCount]، " +
                                    "منتهية=${expiredBatchesQty.toPlainString()} [$expiredBatchCount]) — التفاصيل: $batchDetails"
                            )
                            if (zeroQtyBatchIds.isNotEmpty()) {
                                notes.add(
                                    "توجد دفعات صفرية (${zeroQtyBatchIds.size}) مسجّلة لصنف غير متتبع للصلاحية: " +
                                        zeroQtyBatchIds.joinToString(", ")
                                )
                            }
                        }
                        when {
                            hasPrecisionViolation -> BatchConsistencyStatus.INVALID_PRECISION
                            hasNegativeViolation -> BatchConsistencyStatus.NEGATIVE_QUANTITY
                            batches.isNotEmpty() -> BatchConsistencyStatus.UNEXPECTED_BATCH_DATA
                            else -> BatchConsistencyStatus.NOT_TRACKED
                        }
                    } else {
                        val missingBatchesForPositiveBalance =
                            batches.isEmpty() && stockBalanceQtyOnHand.compareTo(BigDecimal.ZERO) > 0
                        val missingBalanceForPositiveBatches =
                            balance == null && totalBatchesQty.compareTo(BigDecimal.ZERO) > 0

                        if (missingBatchesForPositiveBalance) {
                            notes.add(
                                "نقص بيانات دفعات: الرصيد الدفتري (${stockBalanceQtyOnHand.toPlainString()}) موجب ولا توجد سجلات دفعات للصنف المتتبع للصلاحية."
                            )
                        }
                        if (missingBalanceForPositiveBatches) {
                            notes.add(
                                "نقص صف stock_balances: مجموع الدفعات (${totalBatchesQty.toPlainString()}) موجب بينما لا يوجد سجل رصيد مخزون."
                            )
                        }
                        if (difference.compareTo(BigDecimal.ZERO) != 0) {
                            notes.add(
                                "عدم تطابق بين stock_balances.qty_on_hand (${stockBalanceQtyOnHand.toPlainString()}) ومجموع الدفعات (${totalBatchesQty.toPlainString()}) بفرق (${difference.toPlainString()})."
                            )
                        }

                        when {
                            hasPrecisionViolation -> BatchConsistencyStatus.INVALID_PRECISION
                            hasNegativeViolation -> BatchConsistencyStatus.NEGATIVE_QUANTITY
                            missingBatchesForPositiveBalance || missingBalanceForPositiveBatches ->
                                BatchConsistencyStatus.MISSING_DATA
                            difference.compareTo(BigDecimal.ZERO) != 0 -> BatchConsistencyStatus.MISMATCH
                            else -> BatchConsistencyStatus.MATCH
                        }
                    }

                    ProductBatchConsistencyReport(
                        storeId = storeId,
                        warehouseId = warehouseId,
                        productId = productId,
                        todayEpochDay = todayEpochDay,
                        trackExpiry = product.trackExpiry,
                        isBalanceRowPresent = balance != null,
                        stockBalanceQtyOnHand = stockBalanceQtyOnHand,
                        totalBatchesQty = totalBatchesQty,
                        nonExpiredBatchesQty = nonExpiredBatchesQty,
                        expiredBatchesQty = expiredBatchesQty,
                        difference = difference,
                        batchCount = batches.size,
                        nonExpiredBatchCount = nonExpiredBatchCount,
                        expiredBatchCount = expiredBatchCount,
                        invalidPrecisionBatchIds = invalidPrecisionBatchIds.toList(),
                        negativeBatchIds = negativeBatchIds.toList(),
                        status = status,
                        discrepancyNotes = notes
                    )
                }
            }
            AppResult.Success(report)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (error is InventoryTxAbortException) return error.error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر تشغيل فحص اتساق الدفعات.", AppErrorCode.DATABASE_ERROR, error)
        }
    }

    override suspend fun getProductValuationForActor(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<RoleFilteredProductValuation> {
        if (!actor.isActive || actor.storeId != storeId) {
            return recordDeniedAndFail(
                actor,
                storeId,
                AuditEntityType.INVENTORY,
                productId,
                "محاولة غير مصرح بها للاستعلام عن تقييم الصنف"
            )
        }
        return runCatching {
            val (product, balance) = databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    val prod = db.productDao().getProductById(storeId, productId)?.toDomain()
                    val bal = if (prod != null) {
                        db.stockLedgerDao().getBalance(storeId, warehouseId, productId)
                    } else {
                        null
                    }
                    prod to bal
                }
            }
            if (product == null) {
                return AppResult.Error("الصنف غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
            }
            val qty = balance?.qtyOnHand ?: WacCalculator.ZERO_QTY

            // قرار محاسبي ملزم: الكاشير وأمين المخزن والمشاهد ممنوعون منعاً تاماً من رؤية التكلفة أو الأرباح أو الهوامش بغض النظر عن أي إعداد
            val canSeeCostAndProfit = canViewProductCost(actor, storeId)
            if (!canSeeCostAndProfit) {
                return AppResult.Success(
                    RoleFilteredProductValuation(
                        product = product,
                        warehouseId = warehouseId,
                        qtyOnHand = qty,
                        avgUnitCost = null,
                        totalCostValue = null,
                        estimatedUnitProfit = null,
                        estimatedMarginPercent = null
                    )
                )
            }

            val wac = balance?.avgUnitCost ?: WacCalculator.ZERO_WAC
            val totalVal = balance?.totalCostValue ?: WacCalculator.ZERO_VALUE
            val unitProfit = product.defaultSalePrice.subtract(wac).setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)
            val marginPercent = if (product.defaultSalePrice > BigDecimal.ZERO) {
                unitProfit.multiply(BigDecimal("100"), HIGH_MC)
                    .divide(product.defaultSalePrice, Money.DEFAULT_SCALE, Money.ROUNDING_MODE)
            } else {
                BigDecimal.ZERO.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)
            }

            AppResult.Success(
                RoleFilteredProductValuation(
                    product = product,
                    warehouseId = warehouseId,
                    qtyOnHand = qty,
                    avgUnitCost = wac,
                    totalCostValue = totalVal,
                    estimatedUnitProfit = unitProfit,
                    estimatedMarginPercent = marginPercent
                )
            )
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر قراءة تقييم الصنف.", AppErrorCode.DATABASE_ERROR, error)
        }
    }

    override suspend fun verifyLedgerReconciliation(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<LedgerReconciliationReport> {
        if (!canViewProductCost(actor, storeId)) {
            return recordDeniedAndFail(
                actor,
                storeId,
                AuditEntityType.INVENTORY,
                productId,
                "محاولة غير مصرح بها لتشغيل مطابقة دفتر المخزون وتكاليف WAC"
            )
        }
        return runCatching {
            val (balance, lines) = databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    val bal = db.stockLedgerDao().getBalance(storeId, warehouseId, productId)
                    val lns = db.stockLedgerDao().getLedgerLinesOrdered(storeId, warehouseId, productId)
                        .map { it.toDomain() }
                    bal to lns
                }
            }

            val (rebuilt, issues) = WacCalculator.rebuildDeterministically(lines)
            val storedQty = balance?.qtyOnHand?.let(WacCalculator::normalizeQty) ?: WacCalculator.ZERO_QTY
            val storedVal = balance?.totalCostValue?.let(WacCalculator::normalizeValue) ?: WacCalculator.ZERO_VALUE
            val storedWac = balance?.avgUnitCost?.let(WacCalculator::normalizeWac) ?: WacCalculator.ZERO_WAC
            val storedSeq = balance?.lastLedgerSeq ?: 0L
            val rebuiltSeq = lines.lastOrNull()?.ledgerSeq ?: 0L

            val allIssues = issues.toMutableList()
            if (storedQty.compareTo(rebuilt.qty) != 0) {
                allIssues.add("عدم تطابق الكمية بين stock_balances ($storedQty) والدفتر المعاد بناؤه (${rebuilt.qty})")
            }
            if (storedVal.compareTo(rebuilt.totalValue) != 0) {
                allIssues.add("عدم تطابق القيمة الدفترية بين stock_balances ($storedVal) والدفتر المعاد بناؤه (${rebuilt.totalValue})")
            }
            if (storedWac.compareTo(rebuilt.wac) != 0) {
                allIssues.add("عدم تطابق WAC بين stock_balances ($storedWac) والدفتر المعاد بناؤه (${rebuilt.wac})")
            }
            if (storedSeq != rebuiltSeq) {
                allIssues.add("عدم تطابق last_ledger_seq ($storedSeq) مع آخر سطر في الدفتر ($rebuiltSeq)")
            }

            AppResult.Success(
                LedgerReconciliationReport(
                    storeId = storeId,
                    warehouseId = warehouseId,
                    productId = productId,
                    storedQty = storedQty,
                    rebuiltQty = rebuilt.qty,
                    storedTotalValue = storedVal,
                    rebuiltTotalValue = rebuilt.totalValue,
                    storedWac = storedWac,
                    rebuiltWac = rebuilt.wac,
                    storedLastSeq = storedSeq,
                    rebuiltLastSeq = rebuiltSeq,
                    lineCount = lines.size,
                    isConsistent = allIssues.isEmpty(),
                    discrepancyNotes = allIssues
                )
            )
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error("تعذر تشغيل مطابقة دفتر المخزون.", AppErrorCode.DATABASE_ERROR, error)
        }
    }

    private fun canManageInventory(actor: UserAccount, storeId: String): Boolean =
        actor.isActive && actor.storeId == storeId && actor.hasPermission(Permission.MANAGE_INVENTORY)

    private fun canViewProductCost(actor: UserAccount, storeId: String): Boolean =
        actor.isActive && actor.storeId == storeId && actor.hasPermission(Permission.VIEW_PRODUCT_COST)

    private fun canReadValidBatches(actor: UserAccount, storeId: String): Boolean =
        actor.isActive &&
            actor.storeId == storeId &&
            (actor.hasPermission(Permission.MANAGE_INVENTORY) ||
                actor.hasPermission(Permission.RECORD_SALES) ||
                actor.hasPermission(Permission.VIEW_PRODUCT_COST))

    private fun canManageOrAuditBatches(actor: UserAccount, storeId: String): Boolean =
        actor.isActive &&
            actor.storeId == storeId &&
            (actor.hasPermission(Permission.MANAGE_INVENTORY) ||
                actor.hasPermission(Permission.VIEW_PRODUCT_COST))

    private fun canPlanFefoDispatch(actor: UserAccount, storeId: String): Boolean =
        actor.isActive &&
            actor.storeId == storeId &&
            (actor.hasPermission(Permission.MANAGE_INVENTORY) ||
                actor.hasPermission(Permission.RECORD_SALES))

    private fun hasMoreThanFourDecimalPlaces(value: BigDecimal): Boolean =
        value.stripTrailingZeros().scale() > WacCalculator.QTY_SCALE

    private fun tryDivideExactWithinQtyScale(dividend: BigDecimal, divisor: BigDecimal): BigDecimal? {
        if (divisor.compareTo(BigDecimal.ZERO) == 0) return null
        return runCatching {
            val quotient = dividend.divide(divisor, WacCalculator.QTY_SCALE, RoundingMode.UNNECESSARY)
            if (quotient.multiply(divisor).compareTo(dividend) == 0 && !hasMoreThanFourDecimalPlaces(quotient)) {
                WacCalculator.normalizeQty(quotient)
            } else {
                null
            }
        }.getOrNull()
    }

    private suspend fun requireScopedWarehouseAndProduct(
        db: com.example.data.local.database.SmartGroceryDatabase,
        storeId: String,
        warehouseId: String,
        productId: String
    ): ProductEntity {
        db.warehouseDao().getWarehouseById(storeId, warehouseId)
            ?: throw InventoryTxAbortException(
                AppResult.Error("المستودع غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
            )
        return db.productDao().getProductById(storeId, productId)
            ?: throw InventoryTxAbortException(
                AppResult.Error("الصنف غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
            )
    }

    private suspend fun recordDeniedAndFail(
        actor: UserAccount,
        storeId: String,
        entityType: AuditEntityType,
        entityId: String,
        summary: String
    ): AppResult.Error {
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
                // إذا تعذر حفظ سجل التدقيق لأي سبب، لا نسمح بالوصول وتبقى النتيجة PERMISSION_DENIED.
            }
        }
        return AppResult.Error("ليس لديك صلاحية تنفيذ هذه العملية.", AppErrorCode.PERMISSION_DENIED)
    }

    /**
     * حساب البصمة الحتمية الكاملة لطلب حركة المخزون (Phase 7.1-C):
     * - يشمل [PostStockMovementRequest.movementTimestamp] لأنه يحدد تاريخ القيد المحاسبي
     *   ويتحكم مباشرة في سعر الصرف التاريخي المختار (getHistoricalRateAt).
     * - يشمل [PostStockMovementRequest.notes] (بعد trim) لأنها جزء من رأس المستند غير القابل للتعديل.
     * بالتالي فإن إعادة استخدام نفس idempotencyKey مع اختلاف التوقيت أو الملاحظات أو الأصناف تُرفض فوراً كـ DUPLICATE_RECORD.
     */
    private fun computeCanonicalRequestHash(request: PostStockMovementRequest): String {
        val sb = StringBuilder()
        sb.append(request.storeId).append('|')
            .append(request.warehouseId).append('|')
            .append(request.movementType.name).append('|')
            .append(request.referenceType.trim()).append('|')
            .append(request.referenceId.trim()).append('|')
            .append(request.sourceCurrency?.code ?: "BASE").append('|')
            .append(request.movementTimestamp).append('|')
            .append(request.notes.trim()).append('|')
        for (line in request.lines) {
            val canonicalInputQty = if (hasMoreThanFourDecimalPlaces(line.inputQty)) {
                line.inputQty.stripTrailingZeros().toPlainString()
            } else {
                WacCalculator.normalizeQty(line.inputQty).toPlainString()
            }
            val canonicalBatchNumber = when (val trimmed = line.batchNumber?.trim()) {
                null -> "NULL"
                else -> if (trimmed == "NULL" || trimmed.startsWith("\u0000")) "\u0000$trimmed" else trimmed
            }
            sb.append(line.productId).append(':')
                .append(line.inputUnitId).append(':')
                .append(canonicalInputQty).append(':')
                .append(line.inputUnitCostInSourceCurrency?.stripTrailingZeros()?.toPlainString() ?: "NULL").append(':')
                .append(line.explicitLineTotalCostInSourceCurrency?.stripTrailingZeros()?.toPlainString() ?: "NULL").append(':')
                .append(canonicalBatchNumber).append(':')
                .append(line.expiryDateEpochDay?.toString() ?: "NULL").append(';')
        }
        return PinHasher.sha256Hex(sb.toString())
    }

    companion object {
        private const val CROSS_STORE_ACCESS_ATTEMPT = "CROSS_STORE_ACCESS_ATTEMPT"
        private val HIGH_MC = MathContext(24, WacCalculator.ROUNDING_MODE)
        private val FEFO_BATCH_COMPARATOR: Comparator<ProductBatch> =
            compareBy<ProductBatch> { it.expiryDateEpochDay }
                .thenBy { it.batchNumber }
                .thenBy { it.batchId }

        /**
         * حساب يوم Epoch Day الحالي وفق التاريخ المدني والمنطقة الزمنية المحلية للجهاز
         * باستخدام [Calendar.getInstance] دون الاعتماد على `java.time.LocalDate` (متوافق مع API 24+).
         *
         * ملاحظة: يظل التلاعب بساعة نظام التشغيل على الجهاز قيداً معروفاً في تطبيقات Offline-First.
         */
        fun defaultSystemEpochDay(timeZone: TimeZone = TimeZone.getDefault()): Long {
            val cal = Calendar.getInstance(timeZone, Locale.US)
            return calendarToEpochDay(cal)
        }

        /**
         * تحويل طابع زمني بالملي ثانية إلى Epoch Day مدني باستخدام نفس المنطقة الزمنية المحلية
         * لتفادي أخطاء منتصف الليل والإزاحات الموجبة والسالبة (UTC+ / UTC-).
         */
        internal fun epochDayFromMillis(
            timestampMillis: Long,
            timeZone: TimeZone = TimeZone.getDefault()
        ): Long {
            val cal = Calendar.getInstance(timeZone, Locale.US)
            cal.timeInMillis = timestampMillis
            return calendarToEpochDay(cal)
        }

        internal fun calendarToEpochDay(cal: Calendar): Long {
            val rawYear = cal.get(Calendar.YEAR)
            val year = if (cal.get(Calendar.ERA) == GregorianCalendar.BC) 1 - rawYear else rawYear
            val month = cal.get(Calendar.MONTH) + 1
            val day = cal.get(Calendar.DAY_OF_MONTH)
            return civilDateToEpochDay(year, month, day)
        }

        /**
         * خوارزمية تحويل التاريخ المدني الميلادي (year, month 1..12, day 1..31)
         * إلى عدد الأيام منذ 1970-01-01 (Howard Hinnant civil-to-days) بحساب صحيح خالص.
         */
        internal fun civilDateToEpochDay(year: Int, month: Int, day: Int): Long {
            val y = year.toLong() - if (month <= 2) 1L else 0L
            val era = if (y >= 0L) y / 400L else (y - 399L) / 400L
            val yoe = y - era * 400L
            val m = month.toLong()
            val doy = (153L * (m + if (m > 2L) -3L else 9L) + 2L) / 5L + day.toLong() - 1L
            val doe = yoe * 365L + yoe / 4L - yoe / 100L + doy
            return era * 146097L + doe - 719468L
        }
    }
}
