package com.example.data.repository

import androidx.room.withTransaction
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.util.ArabicFormatters
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.AuditLogEntity
import com.example.data.mapper.toDomain
import com.example.data.mapper.toPostedSummary
import com.example.domain.inventory.WacCalculator
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.Currency
import com.example.domain.model.InventoryOperationReason
import com.example.domain.model.OpeningBalanceEligibility
import com.example.domain.model.Permission
import com.example.domain.model.PostOpeningBalanceRequest
import com.example.domain.model.PostStockAdjustmentRequest
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.PostedStockOperationResult
import com.example.domain.model.RolePermissionMatrix
import com.example.domain.model.StockAdjustmentType
import com.example.domain.model.StockDirection
import com.example.domain.model.StockMovementLineInput
import com.example.domain.model.StockMovementType
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.StockOperationsRepository
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.math.MathContext
import java.security.MessageDigest

private class StockOpTxAbortException(val error: AppResult.Error) : RuntimeException(error.message)

private class StockOpPermissionDeniedException(
    val entityType: AuditEntityType,
    val entityId: String,
    val summary: String,
    val persistedStoreId: String?
) : RuntimeException(summary)

/**
 * تنفيذ مستودع عمليات المخزون التخصصية فوق Schema v3 (Phase 7.2-U8-A):
 * - الأرصدة الافتتاحية (`OPENING_BALANCE`) وفق B1(أ) وB2(أ) والذرية الكاملة.
 * - التسويات المخزنية (`ADJUSTMENT_IN` / `ADJUSTMENT_OUT` / `DAMAGE_OUT` / `EXPIRY_OUT`)
 *   وفق B2(أ) وB3(ب) وB4(ب) وB5(أ) وC5.
 * - معاملة `db.withTransaction` واحدة مسطّحة (صفر معاملات متداخلة) بالتفويض إلى [StockMovementPostingEngine].
 * - `Canonical Hash V2` حتمي بطول بايتات UTF-8 مع تمييز صريح بين `NULL` و`EMPTY`.
 * - إعادة التحقق من المستخدم المخزّن في قاعدة البيانات داخل المعاملة قبل أي إعادة إرسال حرفية (`Verbatim Retry`).
 * - حراسة `CRITICAL_RECOVERY_UNVERIFIED` والتدقيق الأمني خارج المعاملة المُجهضة (C6).
 */
class StockOperationsRepositoryImpl internal constructor(
    private val databaseHolder: DatabaseHolder,
    private val postingEngine: StockMovementPostingEngine,
    private val currentEpochDayProvider: () -> Long = { InventoryRepositoryImpl.defaultSystemEpochDay() }
) : StockOperationsRepository {

    constructor(
        databaseHolder: DatabaseHolder,
        currentEpochDayProvider: () -> Long = { InventoryRepositoryImpl.defaultSystemEpochDay() }
    ) : this(
        databaseHolder = databaseHolder,
        postingEngine = StockMovementPostingEngine(currentEpochDayProvider),
        currentEpochDayProvider = currentEpochDayProvider
    )

    /**
     * ترحيل مستند رصيد افتتاحي (`OPENING_BALANCE`) ذري بالكامل.
     *
     * عقد إعادة الإرسال الحرفي (`Verbatim Retry` — C3):
     * - مضمون دائماً (قبل وبعد Backup/Restore): استرجاع كامل البيانات المحاسبية والتشغيلية
     *   وترتيب دفعات الصنف الواحد (`ledger_seq ASC`) دون إعادة حساب WAC أو إنشاء حركة جديدة.
     * - مضمون ضمن دورة حياة القاعدة الحية فقط: الحفاظ على ترتيب الأصناف المختلفة عبر `rowid ASC`
     *   (وليس ضماناً أبدياً أمام إعادة بناء الجدول أو `VACUUM`).
     * - غير مضمون بعد دورة Backup/Restore فوق Schema v3 لغياب `line_index` وإعادة إدراج السطور
     *   مجمّعة حسب `(warehouse_id, product_id, ledger_seq ASC)`.
     */
    override suspend fun postOpeningBalance(
        actor: UserAccount,
        request: PostOpeningBalanceRequest
    ): AppResult<PostedStockOperationResult> {
        if (databaseHolder.isRecoveryUnverified.value) {
            return recoveryUnverifiedError()
        }

        return runCatching {
            val result = databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    val cleanRefId = request.referenceId.trim()
                    val persistedActor = verifyPersistedActorOrDeny(
                        db = db,
                        actor = actor,
                        targetStoreId = request.storeId,
                        requiredPermissions = setOf(Permission.MANAGE_INVENTORY, Permission.VIEW_PRODUCT_COST),
                        entityType = AuditEntityType.INVENTORY,
                        entityId = cleanRefId.ifBlank { request.storeId },
                        deniedSummary = "محاولة غير مصرح بها لترحيل رصيد افتتاحي"
                    )
                    val includeCostsInResponse = RolePermissionMatrix.hasPermission(
                        persistedActor.role,
                        Permission.VIEW_PRODUCT_COST
                    )

                    val cleanIdempotencyKey = request.idempotencyKey.trim()
                    if (cleanIdempotencyKey.isEmpty()) {
                        throw StockOpTxAbortException(
                            AppResult.Error("مفتاح عدم التكرار (idempotencyKey) مطلوب لكل عملية مخزنية.", AppErrorCode.VALIDATION_ERROR)
                        )
                    }
                    if (cleanRefId.isEmpty()) {
                        throw StockOpTxAbortException(
                            AppResult.Error("الرقم المرجعي لمستند الرصيد الافتتاحي مطلوب.", AppErrorCode.VALIDATION_ERROR)
                        )
                    }
                    if (request.lines.isEmpty()) {
                        throw StockOpTxAbortException(
                            AppResult.Error("يجب أن يحتوي مستند الرصيد الافتتاحي على سطر واحد على الأقل.", AppErrorCode.VALIDATION_ERROR)
                        )
                    }
                    for (line in request.lines) {
                        validatePositiveQty(line.inputQty)
                        validatePositiveUnitCost(line.inputUnitCostInSourceCurrency, isOpeningBalance = true)
                    }

                    val requestHashV2 = computeOpeningBalanceHashV2(request)
                    val ledgerDao = db.stockLedgerDao()

                    // فحص Verbatim Retry بعد إعادة التحقق من المستخدم وقبل فحص الأهلية الحي
                    val existingMovement = ledgerDao.getMovementByIdempotencyKey(request.storeId, cleanIdempotencyKey)
                    if (existingMovement != null) {
                        if (existingMovement.requestHash != requestHashV2 ||
                            existingMovement.movementType != StockMovementType.OPENING_BALANCE.name
                        ) {
                            throw StockOpTxAbortException(
                                AppResult.Error(
                                    message = "تعارض مفتاح عدم التكرار: المفتاح ($cleanIdempotencyKey) مستخدم مسبقاً لعملية مخزنية مختلفة.",
                                    code = AppErrorCode.DUPLICATE_RECORD
                                )
                            )
                        }
                        val existingLines = ledgerDao.getLinesByMovementIdInInsertionOrder(existingMovement.movementId)
                        val (parsedReason, parsedUserNotes) = InventoryOperationReason.extractStructuredNotes(existingMovement.notes)
                        return@withTransaction PostedStockOperationResult(
                            movement = existingMovement.toPostedSummary(includeCostsInResponse),
                            lines = existingLines.map { it.toPostedSummary(includeCostsInResponse) },
                            reason = parsedReason,
                            userNotes = parsedUserNotes,
                            wasIdempotentReplay = true,
                            costsIncluded = includeCostsInResponse
                        )
                    }

                    // التحقق من المتجر والمستودع وسعر الصرف التاريخي
                    val exchangeRateToBase = resolveStoreWarehouseAndRateOrAbort(
                        db = db,
                        storeId = request.storeId,
                        warehouseId = request.warehouseId,
                        sourceCurrency = request.sourceCurrency,
                        movementTimestamp = request.movementTimestamp
                    )

                    // فحص أهلية الرصيد الافتتاحي مرة واحدة لكل (store_id, warehouse_id, product_id) مميّز
                    val distinctProductIds = LinkedHashSet<String>()
                    for (line in request.lines) {
                        distinctProductIds.add(line.productId)
                    }
                    for (productId in distinctProductIds) {
                        val product = db.productDao().getProductById(request.storeId, productId)
                            ?: throw StockOpTxAbortException(
                                AppResult.Error("الصنف ($productId) غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                            )
                        if (product.isArchived) {
                            throw StockOpTxAbortException(
                                AppResult.Error("لا يمكن تسجيل رصيد افتتاحي للصنف المؤرشف \"${product.name}\".", AppErrorCode.VALIDATION_ERROR)
                            )
                        }
                        val eligibility = evaluateOpeningEligibilityInTx(
                            db = db,
                            storeId = request.storeId,
                            warehouseId = request.warehouseId,
                            productId = productId
                        )
                        if (!eligibility.isEligible) {
                            throw StockOpTxAbortException(
                                AppResult.Error(
                                    message = eligibility.reasonMessage
                                        ?: "لا يمكن تسجيل رصيد افتتاحي لهذا الصنف لوجود رصيد أو حركات أو دفعات سابقة.",
                                    code = AppErrorCode.VALIDATION_ERROR
                                )
                            )
                        }
                    }

                    // منع إنتاج سطر افتتاحي بقيمة أساسية صفرية بعد التطبيع (B1 أ)
                    for (line in request.lines) {
                        val lineTotalCostBase = WacCalculator.normalizeValue(
                            line.inputQty
                                .multiply(line.inputUnitCostInSourceCurrency, HIGH_MC)
                                .multiply(exchangeRateToBase, HIGH_MC)
                        )
                        if (lineTotalCostBase.compareTo(BigDecimal.ZERO) <= 0) {
                            throw StockOpTxAbortException(
                                AppResult.Error(
                                    message = "يجب أن تكون القيمة الإجمالية لكل سطر رصيد افتتاحي أكبر من صفر.",
                                    code = AppErrorCode.VALIDATION_ERROR
                                )
                            )
                        }
                    }

                    val structuredNotes = InventoryOperationReason.formatStructuredNotes(
                        reason = request.reason,
                        userNotes = request.userNotes
                    )
                    val movementRequest = PostStockMovementRequest(
                        storeId = request.storeId,
                        warehouseId = request.warehouseId,
                        movementType = StockMovementType.OPENING_BALANCE,
                        referenceType = REFERENCE_TYPE_OPENING_BALANCE,
                        referenceId = cleanRefId,
                        idempotencyKey = cleanIdempotencyKey,
                        sourceCurrency = request.sourceCurrency,
                        notes = structuredNotes,
                        movementTimestamp = request.movementTimestamp,
                        lines = request.lines.map { line ->
                            StockMovementLineInput(
                                productId = line.productId,
                                inputUnitId = line.inputUnitId,
                                inputQty = line.inputQty,
                                inputUnitCostInSourceCurrency = line.inputUnitCostInSourceCurrency,
                                explicitLineTotalCostInSourceCurrency = null,
                                batchNumber = line.batchNumber,
                                expiryDateEpochDay = line.expiryDateEpochDay
                            )
                        }
                    )

                    val postingOptions = StockMovementPostingEngine.PostingOptions(
                        requestHash = requestHashV2,
                        includeCostsInResponse = includeCostsInResponse,
                        useInsertionOrderOnReplay = true,
                        skipIdempotencyReplayLookup = true,
                        precomputedAutoWacLineTotalCostBaseByIndex = emptyMap(),
                        customAuditSummary = { _, lineCount ->
                            "${StockMovementType.OPENING_BALANCE.arabicTitle} ($REFERENCE_TYPE_OPENING_BALANCE:$cleanRefId) — السبب: ${request.reason.arabicTitle} — عدد السطور: $lineCount"
                        },
                        redactRawDatabaseError = true
                    )

                    val posted = postingEngine.postWithinActiveTransaction(
                        db = db,
                        actor = persistedActor,
                        request = movementRequest,
                        options = postingOptions
                    )

                    PostedStockOperationResult(
                        movement = posted.movement,
                        lines = posted.lines,
                        reason = request.reason,
                        userNotes = request.userNotes.trim(),
                        wasIdempotentReplay = false,
                        costsIncluded = includeCostsInResponse
                    )
                }
            }
            AppResult.Success(result)
        }.getOrElse { error ->
            handleOperationException(actor = actor, targetStoreId = request.storeId, error = error)
        }
    }

    /**
     * ترحيل مستند تسوية مخزنية (`ADJUSTMENT_IN` / `ADJUSTMENT_OUT` / `DAMAGE_OUT` / `EXPIRY_OUT`).
     *
     * عقد إعادة الإرسال الحرفي (`Verbatim Retry` — C3):
     * - يعيد التحقق من المستخدم الحالي المخزّن في DB قبل قراءة أي حركة مخزّنة، ويشتق تنقيح التكلفة
     *   حصراً من صلاحية `VIEW_PRODUCT_COST` للمستخدم الحالي (وليس منشئ الحركة الأصلية).
     * - مضمون دائماً (قبل وبعد Backup/Restore): كامل البيانات المحاسبية والتشغيلية وترتيب دفعات
     *   الصنف الواحد (`ledger_seq ASC`).
     * - مضمون في القاعدة الحية فقط: ترتيب الأصناف المختلفة عبر `rowid ASC` (غير مضمون بعد
     *   `VACUUM` أو إعادة بناء الجدول أو دورة Backup/Restore فوق Schema v3 لغياب `line_index`).
     */
    override suspend fun postStockAdjustment(
        actor: UserAccount,
        request: PostStockAdjustmentRequest
    ): AppResult<PostedStockOperationResult> {
        if (databaseHolder.isRecoveryUnverified.value) {
            return recoveryUnverifiedError()
        }

        return runCatching {
            val result = databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    val cleanRefId = request.referenceId.trim()
                    val persistedActor = verifyPersistedActorOrDeny(
                        db = db,
                        actor = actor,
                        targetStoreId = request.storeId,
                        requiredPermissions = setOf(Permission.MANAGE_INVENTORY),
                        entityType = AuditEntityType.INVENTORY,
                        entityId = cleanRefId.ifBlank { request.storeId },
                        deniedSummary = "محاولة غير مصرح بها لترحيل تسوية مخزنية (${request.adjustmentType.arabicTitle})"
                    )
                    val actorHasViewCost = RolePermissionMatrix.hasPermission(
                        persistedActor.role,
                        Permission.VIEW_PRODUCT_COST
                    )

                    // B5 (أ): منع أي مستخدم بلا VIEW_PRODUCT_COST من تمرير تكلفة أو تأكيد تكلفة (قبل فحص Replay)
                    val hasExplicitCostPayload = request.lines.any {
                        it.explicitUnitCostInSourceCurrency != null || it.explicitCostConfirmed
                    }
                    if (!actorHasViewCost && hasExplicitCostPayload) {
                        throw StockOpPermissionDeniedException(
                            entityType = AuditEntityType.INVENTORY,
                            entityId = cleanRefId.ifBlank { request.storeId },
                            summary = "محاولة غير مصرح بها لتمرير تكلفة في تسوية مخزنية",
                            persistedStoreId = persistedActor.storeId
                        )
                    }

                    val cleanIdempotencyKey = request.idempotencyKey.trim()
                    if (cleanIdempotencyKey.isEmpty()) {
                        throw StockOpTxAbortException(
                            AppResult.Error("مفتاح عدم التكرار (idempotencyKey) مطلوب لكل عملية مخزنية.", AppErrorCode.VALIDATION_ERROR)
                        )
                    }
                    if (cleanRefId.isEmpty()) {
                        throw StockOpTxAbortException(
                            AppResult.Error("الرقم المرجعي لمستند التسوية المخزنية مطلوب.", AppErrorCode.VALIDATION_ERROR)
                        )
                    }
                    if (request.lines.isEmpty()) {
                        throw StockOpTxAbortException(
                            AppResult.Error("يجب أن يحتوي مستند التسوية على سطر واحد على الأقل.", AppErrorCode.VALIDATION_ERROR)
                        )
                    }
                    for (line in request.lines) {
                        validatePositiveQty(line.inputQty)
                        if (request.adjustmentType.direction == StockDirection.OUT) {
                            if (line.explicitUnitCostInSourceCurrency != null || line.explicitCostConfirmed) {
                                throw StockOpTxAbortException(
                                    AppResult.Error(
                                        message = "لا يجوز تمرير تكلفة يدوية في تسويات الصادر.",
                                        code = AppErrorCode.VALIDATION_ERROR
                                    )
                                )
                            }
                        } else if (line.explicitUnitCostInSourceCurrency != null) {
                            validatePositiveUnitCost(line.explicitUnitCostInSourceCurrency, isOpeningBalance = false)
                        }
                    }

                    val requestHashV2 = computeStockAdjustmentHashV2(request)
                    val ledgerDao = db.stockLedgerDao()

                    // فحص Verbatim Retry بعد إعادة التحقق من المستخدم وقبل فحص الرصيد الحي
                    val existingMovement = ledgerDao.getMovementByIdempotencyKey(request.storeId, cleanIdempotencyKey)
                    if (existingMovement != null) {
                        if (existingMovement.requestHash != requestHashV2 ||
                            existingMovement.movementType != request.adjustmentType.movementType.name
                        ) {
                            throw StockOpTxAbortException(
                                AppResult.Error(
                                    message = "تعارض مفتاح عدم التكرار: المفتاح ($cleanIdempotencyKey) مستخدم مسبقاً لعملية مخزنية مختلفة.",
                                    code = AppErrorCode.DUPLICATE_RECORD
                                )
                            )
                        }
                        val existingLines = ledgerDao.getLinesByMovementIdInInsertionOrder(existingMovement.movementId)
                        val (parsedReason, parsedUserNotes) = InventoryOperationReason.extractStructuredNotes(existingMovement.notes)
                        return@withTransaction PostedStockOperationResult(
                            movement = existingMovement.toPostedSummary(actorHasViewCost),
                            lines = existingLines.map { it.toPostedSummary(actorHasViewCost) },
                            reason = parsedReason,
                            userNotes = parsedUserNotes,
                            wasIdempotentReplay = true,
                            costsIncluded = actorHasViewCost
                        )
                    }

                    val exchangeRateToBase = resolveStoreWarehouseAndRateOrAbort(
                        db = db,
                        storeId = request.storeId,
                        warehouseId = request.warehouseId,
                        sourceCurrency = request.sourceCurrency,
                        movementTimestamp = request.movementTimestamp
                    )

                    val precomputedAutoWacByIndex = LinkedHashMap<Int, BigDecimal>()
                    val engineLines = mutableListOf<StockMovementLineInput>()

                    if (request.adjustmentType == StockAdjustmentType.ADJUSTMENT_IN) {
                        // تقييم initialSnapshot لكل صنف مرة واحدة في بداية معاملة ADJUSTMENT_IN قبل معالجة السطور
                        val initialSnapshots = LinkedHashMap<String, WacCalculator.BalanceSnapshot>()
                        val workingSnapshots = LinkedHashMap<String, WacCalculator.BalanceSnapshot>()
                        for (line in request.lines) {
                            if (line.productId !in initialSnapshots) {
                                val dbBal = ledgerDao.getBalance(request.storeId, request.warehouseId, line.productId)
                                val snap = if (dbBal == null) {
                                    WacCalculator.BalanceSnapshot(
                                        qty = WacCalculator.ZERO_QTY,
                                        totalValue = WacCalculator.ZERO_VALUE,
                                        wac = WacCalculator.ZERO_WAC
                                    ).normalized()
                                } else {
                                    WacCalculator.BalanceSnapshot(
                                        qty = dbBal.qtyOnHand,
                                        totalValue = dbBal.totalCostValue,
                                        wac = dbBal.avgUnitCost
                                    ).normalized()
                                }
                                initialSnapshots[line.productId] = snap
                                workingSnapshots[line.productId] = snap
                            }
                        }

                        for ((index, line) in request.lines.withIndex()) {
                            val product = db.productDao().getProductById(request.storeId, line.productId)
                                ?: throw StockOpTxAbortException(
                                    AppResult.Error("الصنف (${line.productId}) غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                                )
                            if (product.isArchived) {
                                throw StockOpTxAbortException(
                                    AppResult.Error("لا يمكن تنفيذ تسوية زيادة على الصنف المؤرشف \"${product.name}\".", AppErrorCode.VALIDATION_ERROR)
                                )
                            }
                            val unit = db.unitOfMeasureDao().getUnitById(request.storeId, line.inputUnitId)
                                ?: throw StockOpTxAbortException(
                                    AppResult.Error("وحدة القياس (${line.inputUnitId}) غير موجودة في هذا المتجر.", AppErrorCode.NOT_FOUND)
                                )
                            val conversion = db.productDao().getUnitConversion(request.storeId, line.productId, line.inputUnitId)
                            val factorToBase = when {
                                conversion != null -> WacCalculator.normalizeQty(conversion.factorToBase)
                                line.inputUnitId == product.baseUnitId -> WacCalculator.normalizeQty(BigDecimal.ONE)
                                else -> throw StockOpTxAbortException(
                                    AppResult.Error("الوحدة (${unit.nameAr}) غير معرّفة كوحدة تحويل للصنف \"${product.name}\".", AppErrorCode.VALIDATION_ERROR)
                                )
                            }
                            val baseQtyAbs = WacCalculator.convertInputToBaseQty(line.inputQty, factorToBase)

                            val initialSnap = initialSnapshots[line.productId]
                                ?: throw StockOpTxAbortException(
                                    AppResult.Error("تعذر تحديد الحالة الأولية للصنف.", AppErrorCode.DATABASE_ERROR)
                                )
                            val workingSnap = workingSnapshots[line.productId]
                                ?: initialSnap

                            // B3 (ب): qty == 0 أو (qty > 0 && WAC == 0)
                            val requiresExplicitCost = initialSnap.qty.compareTo(BigDecimal.ZERO) == 0 ||
                                (initialSnap.qty.compareTo(BigDecimal.ZERO) > 0 && initialSnap.wac.compareTo(BigDecimal.ZERO) == 0)

                            if (requiresExplicitCost) {
                                if (!actorHasViewCost) {
                                    // رفض INVENTORY_CLERK برسالة محايدة لا تذكر WAC
                                    throw StockOpPermissionDeniedException(
                                        entityType = AuditEntityType.INVENTORY,
                                        entityId = cleanRefId,
                                        summary = "محاولة غير مصرح بها لتنفيذ تسوية زيادة لصنف يتطلب صلاحية تكلفة الصنف",
                                        persistedStoreId = persistedActor.storeId
                                    )
                                }
                                val explicitCost = line.explicitUnitCostInSourceCurrency
                                if (explicitCost == null || explicitCost.compareTo(BigDecimal.ZERO) <= 0 || !line.explicitCostConfirmed) {
                                    throw StockOpTxAbortException(
                                        AppResult.Error(
                                            message = "تتطلب تسوية الزيادة لهذا الصنف إدخال تكلفة وحدة موجبة وتأكيدها صراحةً.",
                                            code = AppErrorCode.VALIDATION_ERROR
                                        )
                                    )
                                }
                                val lineTotalCostBase = WacCalculator.normalizeValue(
                                    line.inputQty
                                        .multiply(explicitCost, HIGH_MC)
                                        .multiply(exchangeRateToBase, HIGH_MC)
                                )
                                if (lineTotalCostBase.compareTo(BigDecimal.ZERO) <= 0) {
                                    throw StockOpTxAbortException(
                                        AppResult.Error(
                                            message = "القيمة الإجمالية لسطر تسوية الزيادة يجب أن تكون أكبر من صفر.",
                                            code = AppErrorCode.VALIDATION_ERROR
                                        )
                                    )
                                }
                                val step = WacCalculator.applyInbound(
                                    current = workingSnap,
                                    baseQtyIn = baseQtyAbs,
                                    lineTotalCostBase = lineTotalCostBase
                                )
                                workingSnapshots[line.productId] = step.after
                                engineLines.add(
                                    StockMovementLineInput(
                                        productId = line.productId,
                                        inputUnitId = line.inputUnitId,
                                        inputQty = line.inputQty,
                                        inputUnitCostInSourceCurrency = explicitCost,
                                        explicitLineTotalCostInSourceCurrency = null,
                                        batchNumber = line.batchNumber,
                                        expiryDateEpochDay = line.expiryDateEpochDay
                                    )
                                )
                            } else {
                                // AUTO_WAC إلزامي عند qty > 0 && WAC > 0
                                if (line.explicitUnitCostInSourceCurrency != null || line.explicitCostConfirmed) {
                                    throw StockOpTxAbortException(
                                        AppResult.Error(
                                            message = "التسعير التلقائي مُلزم لهذا الصنف ولا يُسمح بتمرير تكلفة يدوية في تسوية الزيادة.",
                                            code = AppErrorCode.VALIDATION_ERROR
                                        )
                                    )
                                }
                                val autoLineCostBase = WacCalculator.normalizeValue(
                                    baseQtyAbs.multiply(workingSnap.wac, HIGH_MC)
                                )
                                // B4 (ب): منع التسعير التلقائي بصفر للكميات المجهرية برسالة محايدة لا تسرّب WAC
                                if (autoLineCostBase.compareTo(BigDecimal.ZERO) <= 0) {
                                    throw StockOpTxAbortException(
                                        AppResult.Error(
                                            message = "الكمية المدخلة صغيرة جداً ولا يمكن ترحيل تسوية الزيادة بها.",
                                            code = AppErrorCode.VALIDATION_ERROR
                                        )
                                    )
                                }
                                precomputedAutoWacByIndex[index] = autoLineCostBase
                                val step = WacCalculator.applyInbound(
                                    current = workingSnap,
                                    baseQtyIn = baseQtyAbs,
                                    lineTotalCostBase = autoLineCostBase
                                )
                                workingSnapshots[line.productId] = step.after
                                engineLines.add(
                                    StockMovementLineInput(
                                        productId = line.productId,
                                        inputUnitId = line.inputUnitId,
                                        inputQty = line.inputQty,
                                        inputUnitCostInSourceCurrency = null,
                                        explicitLineTotalCostInSourceCurrency = null,
                                        batchNumber = line.batchNumber,
                                        expiryDateEpochDay = line.expiryDateEpochDay
                                    )
                                )
                            }
                        }
                    } else {
                        for (line in request.lines) {
                            engineLines.add(
                                StockMovementLineInput(
                                    productId = line.productId,
                                    inputUnitId = line.inputUnitId,
                                    inputQty = line.inputQty,
                                    inputUnitCostInSourceCurrency = null,
                                    explicitLineTotalCostInSourceCurrency = null,
                                    batchNumber = line.batchNumber,
                                    expiryDateEpochDay = line.expiryDateEpochDay
                                )
                            )
                        }
                    }

                    val structuredNotes = InventoryOperationReason.formatStructuredNotes(
                        reason = request.reason,
                        userNotes = request.userNotes
                    )
                    val movementRequest = PostStockMovementRequest(
                        storeId = request.storeId,
                        warehouseId = request.warehouseId,
                        movementType = request.adjustmentType.movementType,
                        referenceType = REFERENCE_TYPE_STOCK_ADJUSTMENT,
                        referenceId = cleanRefId,
                        idempotencyKey = cleanIdempotencyKey,
                        sourceCurrency = request.sourceCurrency,
                        notes = structuredNotes,
                        movementTimestamp = request.movementTimestamp,
                        lines = engineLines
                    )

                    val postingOptions = StockMovementPostingEngine.PostingOptions(
                        requestHash = requestHashV2,
                        includeCostsInResponse = actorHasViewCost,
                        useInsertionOrderOnReplay = true,
                        skipIdempotencyReplayLookup = true,
                        precomputedAutoWacLineTotalCostBaseByIndex = precomputedAutoWacByIndex,
                        customAuditSummary = { _, lineCount ->
                            "${request.adjustmentType.arabicTitle} ($REFERENCE_TYPE_STOCK_ADJUSTMENT:$cleanRefId) — السبب: ${request.reason.arabicTitle} — عدد السطور: $lineCount"
                        },
                        redactRawDatabaseError = true
                    )

                    val posted = postingEngine.postWithinActiveTransaction(
                        db = db,
                        actor = persistedActor,
                        request = movementRequest,
                        options = postingOptions
                    )

                    PostedStockOperationResult(
                        movement = posted.movement,
                        lines = posted.lines,
                        reason = request.reason,
                        userNotes = request.userNotes.trim(),
                        wasIdempotentReplay = false,
                        costsIncluded = actorHasViewCost
                    )
                }
            }
            AppResult.Success(result)
        }.getOrElse { error ->
            handleOperationException(actor = actor, targetStoreId = request.storeId, error = error)
        }
    }

    override suspend fun checkOpeningBalanceEligibility(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<OpeningBalanceEligibility> {
        if (databaseHolder.isRecoveryUnverified.value) {
            return recoveryUnverifiedError()
        }

        return runCatching {
            val eligibility = databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    verifyPersistedActorOrDeny(
                        db = db,
                        actor = actor,
                        targetStoreId = storeId,
                        requiredPermissions = setOf(Permission.MANAGE_INVENTORY, Permission.VIEW_PRODUCT_COST),
                        entityType = AuditEntityType.INVENTORY,
                        entityId = productId,
                        deniedSummary = "محاولة غير مصرح بها لفحص أهلية الرصيد الافتتاحي"
                    )
                    db.warehouseDao().getWarehouseById(storeId, warehouseId)
                        ?: throw StockOpTxAbortException(
                            AppResult.Error("المستودع غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                        )
                    db.productDao().getProductById(storeId, productId)
                        ?: throw StockOpTxAbortException(
                            AppResult.Error("الصنف غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                        )
                    evaluateOpeningEligibilityInTx(db, storeId, warehouseId, productId)
                }
            }
            AppResult.Success(eligibility)
        }.getOrElse { error ->
            handleOperationException(actor = actor, targetStoreId = storeId, error = error)
        }
    }

    override suspend fun getLastPositiveUnitCostForProduct(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<BigDecimal?> {
        if (databaseHolder.isRecoveryUnverified.value) {
            return recoveryUnverifiedError()
        }

        return runCatching {
            val lastCost = databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    verifyPersistedActorOrDeny(
                        db = db,
                        actor = actor,
                        targetStoreId = storeId,
                        requiredPermissions = setOf(Permission.VIEW_PRODUCT_COST),
                        entityType = AuditEntityType.INVENTORY,
                        entityId = productId,
                        deniedSummary = "محاولة غير مصرح بها لقراءة آخر تكلفة وحدة موجبة للصنف"
                    )
                    db.warehouseDao().getWarehouseById(storeId, warehouseId)
                        ?: throw StockOpTxAbortException(
                            AppResult.Error("المستودع غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                        )
                    db.productDao().getProductById(storeId, productId)
                        ?: throw StockOpTxAbortException(
                            AppResult.Error("الصنف غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND)
                        )
                    db.stockLedgerDao()
                        .getLastPositiveUnitCostForProduct(storeId, warehouseId, productId)
                        ?.let(WacCalculator::normalizeWac)
                }
            }
            AppResult.Success(lastCost)
        }.getOrElse { error ->
            handleOperationException(actor = actor, targetStoreId = storeId, error = error)
        }
    }

    private suspend fun evaluateOpeningEligibilityInTx(
        db: SmartGroceryDatabase,
        storeId: String,
        warehouseId: String,
        productId: String
    ): OpeningBalanceEligibility {
        val ledgerDao = db.stockLedgerDao()
        val bal = ledgerDao.getBalance(storeId, warehouseId, productId)
        val hasExistingBalanceHistory = bal != null && (
            bal.lastLedgerSeq != 0L ||
                bal.qtyOnHand.compareTo(BigDecimal.ZERO) != 0 ||
                bal.totalCostValue.compareTo(BigDecimal.ZERO) != 0 ||
                bal.avgUnitCost.compareTo(BigDecimal.ZERO) != 0
            )
        val existingLineCount = ledgerDao.countLedgerLinesForProduct(storeId, warehouseId, productId)
        val existingBatchCount = ledgerDao.getBatchesForProductFefo(storeId, warehouseId, productId).size
        val eligible = !hasExistingBalanceHistory && existingLineCount == 0 && existingBatchCount == 0
        val reasonMsg = if (eligible) {
            null
        } else {
            "لا يمكن تسجيل رصيد افتتاحي لهذا الصنف في هذا المستودع لوجود رصيد أو حركات أو دفعات سابقة."
        }
        return OpeningBalanceEligibility(
            storeId = storeId,
            warehouseId = warehouseId,
            productId = productId,
            isEligible = eligible,
            hasExistingBalanceHistory = hasExistingBalanceHistory,
            existingLedgerLineCount = existingLineCount,
            existingBatchCount = existingBatchCount,
            reasonMessage = reasonMsg
        )
    }

    private suspend fun resolveStoreWarehouseAndRateOrAbort(
        db: SmartGroceryDatabase,
        storeId: String,
        warehouseId: String,
        sourceCurrency: Currency?,
        movementTimestamp: Long
    ): BigDecimal {
        val store = db.storeDao().getStoreById(storeId)
            ?: throw StockOpTxAbortException(AppResult.Error("المتجر غير موجود.", AppErrorCode.NOT_FOUND))
        val warehouse = db.warehouseDao().getWarehouseById(storeId, warehouseId)
            ?: throw StockOpTxAbortException(AppResult.Error("المستودع غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND))
        if (!warehouse.isActive) {
            throw StockOpTxAbortException(AppResult.Error("المستودع المحدد غير نشط.", AppErrorCode.VALIDATION_ERROR))
        }
        val baseCurrency = Currency.fromCode(store.currencyCode)
        val resolvedSource = sourceCurrency ?: baseCurrency
        return if (resolvedSource == baseCurrency) {
            WacCalculator.ONE_RATE
        } else {
            val historicalRate = db.currencyDao().getHistoricalRateAt(
                storeId = storeId,
                fromCurrencyCode = resolvedSource.code,
                toBaseCurrencyCode = baseCurrency.code,
                atTimestamp = movementTimestamp
            ) ?: throw StockOpTxAbortException(
                AppResult.Error(
                    message = "لا يوجد سعر صرف تاريخي معتمد لتحويل ${resolvedSource.code} إلى ${baseCurrency.code} في وقت الحركة.",
                    code = AppErrorCode.VALIDATION_ERROR
                )
            )
            WacCalculator.normalizeRate(historicalRate.rateToBase)
        }
    }

    private suspend fun verifyPersistedActorOrDeny(
        db: SmartGroceryDatabase,
        actor: UserAccount,
        targetStoreId: String,
        requiredPermissions: Set<Permission>,
        entityType: AuditEntityType,
        entityId: String,
        deniedSummary: String
    ): UserAccount {
        val persisted = db.userDao().getUserById(actor.userId)
        val persistedRole = persisted?.let { UserRole.fromNameOrDefault(it.role) }
        val persistedStoreId = persisted?.storeId
        val hasPermissions = persistedRole != null && requiredPermissions.all { perm ->
            RolePermissionMatrix.hasPermission(persistedRole, perm)
        }
        val isValid = persisted != null &&
            persisted.isActive &&
            persisted.storeId == targetStoreId &&
            persistedRole == actor.role &&
            hasPermissions

        if (!isValid) {
            throw StockOpPermissionDeniedException(
                entityType = entityType,
                entityId = entityId,
                summary = deniedSummary,
                persistedStoreId = persistedStoreId
            )
        }
        return persisted.toDomain()
    }

    private suspend fun handleOperationException(
        actor: UserAccount,
        targetStoreId: String,
        error: Throwable
    ): AppResult.Error {
        if (error is CancellationException) throw error
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        if (error is StockOpTxAbortException) return error.error
        if (error is PostingEngineTxAbortException) return error.error
        if (error is StockOpPermissionDeniedException) {
            return recordDeniedAndFail(
                actor = actor,
                storeId = targetStoreId,
                entityType = error.entityType,
                entityId = error.entityId,
                summary = error.summary,
                persistedStoreId = error.persistedStoreId
            )
        }
        return AppResult.Error(
            message = "فشل تنفيذ العملية المخزنية وتم التراجع الذري الكامل (Rollback).",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }

    /**
     * C6 — نمط التدقيق الأمني المطابق لـ `CatalogRepositoryImpl.kt:2000-2047`:
     * - فحص `databaseHolder.isRecoveryUnverified.value` أولاً وإعادة `CRITICAL_RECOVERY_UNVERIFIED`
     *   فوراً دون ابتلاعه ودون كتابة أي سجل تدقيق.
     * - كتابة قيد `AuditAction.PERMISSION_DENIED` خارج المعاملة المُجهضة في متجر المستخدم فقط
     *   (`persistedStoreId ?: actor.storeId`) مع `CROSS_STORE_ACCESS_ATTEMPT` و`AuditEntityType.SECURITY`
     *   و`financialAmount = null` لمحاولات العبور بين المتاجر.
     */
    private suspend fun recordDeniedAndFail(
        actor: UserAccount,
        storeId: String,
        entityType: AuditEntityType,
        entityId: String,
        summary: String,
        persistedStoreId: String?
    ): AppResult.Error {
        if (databaseHolder.isRecoveryUnverified.value) {
            return recoveryUnverifiedError()
        }
        val auditStoreId = persistedStoreId ?: actor.storeId
        val isCrossStore = auditStoreId != storeId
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

    private fun recoveryUnverifiedError(): AppResult.Error = AppResult.Error(
        message = "قاعدة البيانات في حالة تعافٍ غير مُتحقَّق منه (CRITICAL_RECOVERY_UNVERIFIED).",
        code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
    )

    private fun validatePositiveQty(qty: BigDecimal) {
        if (qty.compareTo(BigDecimal.ZERO) <= 0) {
            throw StockOpTxAbortException(
                AppResult.Error("الكمية المدخلة يجب أن تكون أكبر من صفر.", AppErrorCode.VALIDATION_ERROR)
            )
        }
        if (qty.stripTrailingZeros().scale() > WacCalculator.QTY_SCALE) {
            throw StockOpTxAbortException(
                AppResult.Error(
                    message = "الكمية المدخلة تتجاوز دقة 4 منازل عشرية ولا يجوز تقريبها صامتاً.",
                    code = AppErrorCode.VALIDATION_ERROR
                )
            )
        }
    }

    private fun validatePositiveUnitCost(unitCost: BigDecimal, isOpeningBalance: Boolean) {
        if (unitCost.compareTo(BigDecimal.ZERO) <= 0) {
            val msg = if (isOpeningBalance) {
                "تكلفة الوحدة في الرصيد الافتتاحي يجب أن تكون أكبر من صفر."
            } else {
                "تكلفة الوحدة يجب أن تكون أكبر من صفر."
            }
            throw StockOpTxAbortException(AppResult.Error(msg, AppErrorCode.VALIDATION_ERROR))
        }
        if (unitCost.stripTrailingZeros().scale() > WacCalculator.WAC_SCALE) {
            throw StockOpTxAbortException(
                AppResult.Error(
                    message = "تكلفة الوحدة تتجاوز دقة 6 منازل عشرية ولا يجوز تقريبها صامتاً.",
                    code = AppErrorCode.VALIDATION_ERROR
                )
            )
        }
    }

    companion object {
        const val REFERENCE_TYPE_OPENING_BALANCE = "OPENING_BALANCE"
        const val REFERENCE_TYPE_STOCK_ADJUSTMENT = "STOCK_ADJUSTMENT"
        private const val CROSS_STORE_ACCESS_ATTEMPT = "CROSS_STORE_ACCESS_ATTEMPT"
        private const val HASH_V2_VERSION_TAG = "STOCK_OP_CANONICAL_V2"
        private val HIGH_MC = MathContext(24, WacCalculator.ROUNDING_MODE)

        /**
         * حساب `Canonical Hash V2` الحتمي لطلب الرصيد الافتتاحي (`OPENING_BALANCE`).
         * - يعتمد طول بايتات UTF-8 (`toByteArray(Charsets.UTF_8).size`) وليس `String.length`.
         * - يميّز صراحةً بين `NULL` (`N;`) والقيمة الفارغة `EMPTY` (`S:0:;`).
         * - يثبّت ترتيب الحقول وتطبيع `BigDecimal` (`QTY_SCALE=4`, `WAC_SCALE=6`).
         * - يحفظ ترتيب سطور العميل الأصلي دون أي فرز، ولا يُدخل أي WAC أو تكلفة محسوبة داخلياً.
         */
        internal fun computeOpeningBalanceHashV2(request: PostOpeningBalanceRequest): String {
            val out = ByteArrayOutputStream()
            writeTagString(out, HASH_V2_VERSION_TAG)
            writeTagString(out, REFERENCE_TYPE_OPENING_BALANCE)
            writeTagString(out, request.storeId)
            writeTagString(out, request.warehouseId)
            writeTagString(out, StockMovementType.OPENING_BALANCE.name)
            writeTagString(out, REFERENCE_TYPE_OPENING_BALANCE)
            writeTagString(out, request.referenceId.trim())
            writeNullableString(out, request.sourceCurrency?.code)
            writeTagString(out, request.reason.name)
            writeNullableString(out, request.userNotes.trim())
            writeNullableLong(out, request.movementTimestamp)
            writeNullableLong(out, request.lines.size.toLong())

            for (line in request.lines) {
                writeTagString(out, line.productId)
                writeTagString(out, line.inputUnitId)
                writeNullableDecimal(out, line.inputQty, WacCalculator.QTY_SCALE)
                writeNullableDecimal(out, line.inputUnitCostInSourceCurrency, WacCalculator.WAC_SCALE)
                writeBoolean(out, true)
                writeNullableString(out, line.batchNumber?.trim())
                writeNullableLong(out, line.expiryDateEpochDay)
            }
            return sha256Hex(out.toByteArray())
        }

        /**
         * حساب `Canonical Hash V2` الحتمي لطلب التسوية المخزنية (`STOCK_ADJUSTMENT`).
         * - لا يُدخل إطلاقاً أي قيمة WAC أو تكلفة محسوبة داخلياً (`AUTO_WAC`) ضمن البصمة.
         * - يعتمد طول بايتات UTF-8 ويميز صراحةً بين `NULL` و`EMPTY` ويحافظ على ترتيب السطور الأصلي.
         */
        internal fun computeStockAdjustmentHashV2(request: PostStockAdjustmentRequest): String {
            val out = ByteArrayOutputStream()
            writeTagString(out, HASH_V2_VERSION_TAG)
            writeTagString(out, REFERENCE_TYPE_STOCK_ADJUSTMENT)
            writeTagString(out, request.storeId)
            writeTagString(out, request.warehouseId)
            writeTagString(out, request.adjustmentType.movementType.name)
            writeTagString(out, REFERENCE_TYPE_STOCK_ADJUSTMENT)
            writeTagString(out, request.referenceId.trim())
            writeNullableString(out, request.sourceCurrency?.code)
            writeTagString(out, request.reason.name)
            writeNullableString(out, request.userNotes.trim())
            writeNullableLong(out, request.movementTimestamp)
            writeNullableLong(out, request.lines.size.toLong())

            for (line in request.lines) {
                writeTagString(out, line.productId)
                writeTagString(out, line.inputUnitId)
                writeNullableDecimal(out, line.inputQty, WacCalculator.QTY_SCALE)
                writeNullableDecimal(out, line.explicitUnitCostInSourceCurrency, WacCalculator.WAC_SCALE)
                writeBoolean(out, line.explicitCostConfirmed)
                writeNullableString(out, line.batchNumber?.trim())
                writeNullableLong(out, line.expiryDateEpochDay)
            }
            return sha256Hex(out.toByteArray())
        }

        private fun writeTagString(out: ByteArrayOutputStream, value: String) {
            writeNullableString(out, value)
        }

        private fun writeNullableString(out: ByteArrayOutputStream, value: String?) {
            if (value == null) {
                out.write("N;".toByteArray(Charsets.UTF_8))
                return
            }
            val bytes = value.toByteArray(Charsets.UTF_8)
            out.write("S:${bytes.size}:".toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.write(';'.code)
        }

        private fun writeNullableLong(out: ByteArrayOutputStream, value: Long?) {
            if (value == null) {
                out.write("N;".toByteArray(Charsets.UTF_8))
                return
            }
            out.write("L:$value;".toByteArray(Charsets.UTF_8))
        }

        private fun writeBoolean(out: ByteArrayOutputStream, value: Boolean) {
            out.write((if (value) "B:1;" else "B:0;").toByteArray(Charsets.UTF_8))
        }

        private fun writeNullableDecimal(out: ByteArrayOutputStream, value: BigDecimal?, scale: Int) {
            if (value == null) {
                out.write("N;".toByteArray(Charsets.UTF_8))
                return
            }
            val normalized = value.setScale(scale, WacCalculator.ROUNDING_MODE).toPlainString()
            val bytes = normalized.toByteArray(Charsets.UTF_8)
            out.write("D:${bytes.size}:".toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.write(';'.code)
        }

        private fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                sb.append("%02x".format(b))
            }
            return sb.toString()
        }
    }
}
