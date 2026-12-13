package com.example.data.repository

import androidx.room.withTransaction
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.security.PinHasher
import com.example.core.util.ArabicFormatters
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.ProductBatchEntity
import com.example.data.local.entity.StockBalanceEntity
import com.example.data.local.entity.StockMovementEntity
import com.example.data.local.entity.StockMovementLineEntity
import com.example.data.mapper.toPostedSummary
import com.example.domain.inventory.FefoAllocator
import com.example.domain.inventory.WacCalculator
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.Currency
import com.example.domain.model.Permission
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.PostedStockMovementResult
import com.example.domain.model.StockDirection
import com.example.domain.model.StockMovementType
import com.example.domain.model.UserAccount
import kotlinx.coroutines.CancellationException
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

internal class PostingEngineTxAbortException(val error: AppResult.Error) : RuntimeException(error.message)

/**
 * المحرك المشترك لترحيل حركات المخزون فوق Schema v3 (Phase 7.2-U8-A):
 *
 * - يوفّر نقطة دخول مستقلة [postStandalone] للمسار التراثي (`InventoryRepositoryImpl.postStockMovement`)
 *   مع الحفاظ الحرفي على `Legacy V1 Hash` وعقود `Phase 7.1` و`U3–U7`.
 * - يوفّر نقطة دخول معاملاتية مسطّحة [postWithinActiveTransaction] تُستدعى داخل معاملة
 *   `db.withTransaction` نشطة من `StockOperationsRepositoryImpl` دون أي معاملات متداخلة،
 *   مع تمرير `Canonical Hash V2` وخيارات التنقيح والـ `AUTO_WAC`.
 * - يفرض مركزياً في جميع المسارات:
 *   1. `C2`: منع تمرير بيانات الدفعة أو تاريخ الصلاحية لصنف `trackExpiry == false`.
 *   2. `B2 (أ)`: منع الدفعات المنتهية الصلاحية (`expiryDateEpochDay < effectiveTodayEpochDay`)
 *      في حركات `OPENING_BALANCE` و`ADJUSTMENT_IN` مع قبول الدفعة التي تنتهي اليوم.
 *   3. `B5 (أ)`: منع أي مستخدم لا يملك `Permission.VIEW_PRODUCT_COST` من تنفيذ `OPENING_BALANCE`
 *      أو `ADJUSTMENT_IN` بتكلفة ممرّرة من العميل (مع الحفاظ التام على توافق `PURCHASE_IN`).
 */
internal class StockMovementPostingEngine(
    private val currentEpochDayProvider: () -> Long = { InventoryRepositoryImpl.defaultSystemEpochDay() }
) {
    internal data class PostingOptions(
        val requestHash: String,
        val includeCostsInResponse: Boolean,
        val useInsertionOrderOnReplay: Boolean = false,
        val skipIdempotencyReplayLookup: Boolean = false,
        val precomputedAutoWacLineTotalCostBaseByIndex: Map<Int, BigDecimal> = emptyMap(),
        val customAuditSummary: ((movementId: String, lineCount: Int) -> String)? = null,
        val redactRawDatabaseError: Boolean = false
    )

    suspend fun postStandalone(
        databaseHolder: DatabaseHolder,
        actor: UserAccount,
        request: PostStockMovementRequest
    ): AppResult<PostedStockMovementResult> {
        if (databaseHolder.isRecoveryUnverified.value) {
            return AppResult.Error(
                message = "قاعدة البيانات في حالة تعافٍ غير مُتحقَّق منه (CRITICAL_RECOVERY_UNVERIFIED).",
                code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
            )
        }

        val actorAllowed = isActorAllowedForStandaloneRequest(actor, request)
        if (!actorAllowed) {
            return recordStandaloneDeniedAndFail(
                databaseHolder = databaseHolder,
                actor = actor,
                storeId = request.storeId,
                entityType = AuditEntityType.INVENTORY,
                entityId = request.referenceId,
                summary = "محاولة غير مصرح بها لترحيل حركة مخزون (${request.movementType.arabicTitle})"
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

        val legacyHashV1 = computeLegacyCanonicalRequestHashV1(request)
        val options = PostingOptions(
            requestHash = legacyHashV1,
            includeCostsInResponse = includeCostsInResponse,
            useInsertionOrderOnReplay = false,
            skipIdempotencyReplayLookup = false,
            precomputedAutoWacLineTotalCostBaseByIndex = emptyMap(),
            customAuditSummary = null,
            redactRawDatabaseError = false
        )

        return runCatching {
            val postedResult = databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    postWithinActiveTransaction(
                        db = db,
                        actor = actor,
                        request = request,
                        options = options
                    )
                }
            }
            AppResult.Success(postedResult)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (error is PostingEngineTxAbortException) return error.error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error(
                message = "فشل ترحيل حركة المخزون وتم التراجع الذري الكامل (Rollback).",
                code = AppErrorCode.DATABASE_ERROR,
                cause = error
            )
        }
    }

    /**
     * يُنفّذ الترحيل الكامل داخل معاملة `db.withTransaction` نشطة ومسطّحة (صفر معاملات متداخلة).
     * يجب على المستدعي استدعاؤها حصراً من داخل معاملة Room نشطة، والتقاط [PostingEngineTxAbortException].
     */
    suspend fun postWithinActiveTransaction(
        db: SmartGroceryDatabase,
        actor: UserAccount,
        request: PostStockMovementRequest,
        options: PostingOptions
    ): PostedStockMovementResult {
        enforceCentralCostPrivilegeGuard(actor, request, options)

        val cleanIdempotencyKey = request.idempotencyKey.trim()
        if (cleanIdempotencyKey.isEmpty()) {
            throw PostingEngineTxAbortException(
                AppResult.Error("مفتاح عدم التكرار (idempotencyKey) مطلوب لكل حركة مخزون.", AppErrorCode.VALIDATION_ERROR)
            )
        }
        if (request.lines.isEmpty()) {
            throw PostingEngineTxAbortException(
                AppResult.Error("يجب أن تحتوي حركة المخزون على سطر واحد على الأقل.", AppErrorCode.VALIDATION_ERROR)
            )
        }
        for (input in request.lines) {
            if (input.inputQty <= BigDecimal.ZERO) {
                throw PostingEngineTxAbortException(
                    AppResult.Error("الكمية المدخلة يجب أن تكون أكبر من صفر.", AppErrorCode.VALIDATION_ERROR)
                )
            }
            if (hasMoreThanFourDecimalPlaces(input.inputQty)) {
                throw PostingEngineTxAbortException(
                    AppResult.Error(
                        "الكمية المدخلة (${input.inputQty.toPlainString()}) تتجاوز دقة 4 منازل عشرية ولا يجوز تقريبها صامتاً.",
                        AppErrorCode.VALIDATION_ERROR
                    )
                )
            }
        }

        val now = System.currentTimeMillis()
        val direction = request.movementType.direction
        val ledgerDao = db.stockLedgerDao()

        // 1. التحقق الصارم من Idempotency Key (منع التكرار + كشف تعارض الحمولة)
        if (!options.skipIdempotencyReplayLookup) {
            val existingMovement = ledgerDao.getMovementByIdempotencyKey(request.storeId, cleanIdempotencyKey)
            if (existingMovement != null) {
                if (existingMovement.requestHash != options.requestHash) {
                    throw PostingEngineTxAbortException(
                        AppResult.Error(
                            message = "تعارض مفتاح عدم التكرار: المفتاح ($cleanIdempotencyKey) مستخدم مسبقاً لعملية مخزنية مختلفة.",
                            code = AppErrorCode.DUPLICATE_RECORD
                        )
                    )
                }
                val existingLines = if (options.useInsertionOrderOnReplay) {
                    ledgerDao.getLinesByMovementIdInInsertionOrder(existingMovement.movementId)
                } else {
                    ledgerDao.getLinesByMovementId(existingMovement.movementId)
                }
                return PostedStockMovementResult(
                    movement = existingMovement.toPostedSummary(options.includeCostsInResponse),
                    lines = existingLines.map { it.toPostedSummary(options.includeCostsInResponse) },
                    wasIdempotentReplay = true,
                    costsIncluded = options.includeCostsInResponse
                )
            }
        }

        // 2. التحقق من المتجر والمستودع والعملة الأساسية/التاريخية
        val store = db.storeDao().getStoreById(request.storeId)
            ?: throw PostingEngineTxAbortException(AppResult.Error("المتجر غير موجود.", AppErrorCode.NOT_FOUND))
        val warehouse = db.warehouseDao().getWarehouseById(request.storeId, request.warehouseId)
            ?: throw PostingEngineTxAbortException(AppResult.Error("المستودع غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND))
        if (!warehouse.isActive) {
            throw PostingEngineTxAbortException(AppResult.Error("المستودع المحدد غير نشط.", AppErrorCode.VALIDATION_ERROR))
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
            ) ?: throw PostingEngineTxAbortException(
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
        val effectiveTodayEpochDay = computeEffectiveTodayEpochDay(request.movementTimestamp)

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
            val trackExpiry: Boolean,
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

        for ((lineIndex, input) in request.lines.withIndex()) {
            if (input.inputQty <= BigDecimal.ZERO) {
                throw PostingEngineTxAbortException(AppResult.Error("الكمية المدخلة يجب أن تكون أكبر من صفر.", AppErrorCode.VALIDATION_ERROR))
            }
            val product = db.productDao().getProductById(request.storeId, input.productId)
                ?: throw PostingEngineTxAbortException(AppResult.Error("الصنف (${input.productId}) غير موجود في هذا المتجر.", AppErrorCode.NOT_FOUND))
            if (product.isArchived && (direction == StockDirection.IN || request.movementType == StockMovementType.SALE_OUT)) {
                throw PostingEngineTxAbortException(AppResult.Error("لا يمكن تنفيذ هذه الحركة على الصنف المؤرشف \"${product.name}\".", AppErrorCode.VALIDATION_ERROR))
            }

            val unit = db.unitOfMeasureDao().getUnitById(request.storeId, input.inputUnitId)
                ?: throw PostingEngineTxAbortException(AppResult.Error("وحدة القياس (${input.inputUnitId}) غير موجودة في هذا المتجر.", AppErrorCode.NOT_FOUND))

            val conversion = db.productDao().getUnitConversion(request.storeId, input.productId, input.inputUnitId)
            val factorToBase = when {
                conversion != null -> WacCalculator.normalizeQty(conversion.factorToBase)
                input.inputUnitId == product.baseUnitId -> WacCalculator.normalizeQty(BigDecimal.ONE)
                else -> throw PostingEngineTxAbortException(
                    AppResult.Error("الوحدة (${unit.nameAr}) غير معرّفة كوحدة تحويل للصنف \"${product.name}\".", AppErrorCode.VALIDATION_ERROR)
                )
            }

            val hasFractionalPart = input.inputQty.stripTrailingZeros().scale() > 0
            if (hasFractionalPart && !product.allowFractionalQty && !unit.allowFractionalQty) {
                throw PostingEngineTxAbortException(
                    AppResult.Error("الصنف \"${product.name}\" لا يسمح بكميات كسرية لوحدة (${unit.nameAr}).", AppErrorCode.VALIDATION_ERROR)
                )
            }

            val cleanBatchNumber = input.batchNumber?.trim()?.takeIf { it.isNotEmpty() }
            val inputExpiryDateEpochDay = input.expiryDateEpochDay

            // C2 — حظر مركزي في المحرك المشترك لتمرير بيانات الدفعة أو تاريخ الصلاحية لصنف trackExpiry == false
            if (!product.trackExpiry && (input.batchNumber != null || inputExpiryDateEpochDay != null)) {
                throw PostingEngineTxAbortException(
                    AppResult.Error(
                        message = "الصنف \"${product.name}\" لا يتتبع تواريخ الصلاحية ولا يجوز تمرير بيانات دفعة أو تاريخ صلاحية له.",
                        code = AppErrorCode.VALIDATION_ERROR
                    )
                )
            }

            val isAutoFefoSale = request.movementType == StockMovementType.SALE_OUT &&
                product.trackExpiry &&
                cleanBatchNumber == null &&
                inputExpiryDateEpochDay == null

            if (product.trackExpiry && !isAutoFefoSale && (cleanBatchNumber == null || inputExpiryDateEpochDay == null)) {
                throw PostingEngineTxAbortException(
                    AppResult.Error("الصنف \"${product.name}\" يتطلب رقم الدفعة وتاريخ الصلاحية.", AppErrorCode.VALIDATION_ERROR)
                )
            }

            // B2 (أ) — رفض الدفعات المنتهية الصلاحية في OPENING_BALANCE و ADJUSTMENT_IN (الدفعة التي تنتهي اليوم صالحة)
            if (product.trackExpiry &&
                inputExpiryDateEpochDay != null &&
                (request.movementType == StockMovementType.OPENING_BALANCE || request.movementType == StockMovementType.ADJUSTMENT_IN) &&
                inputExpiryDateEpochDay < effectiveTodayEpochDay
            ) {
                throw PostingEngineTxAbortException(
                    AppResult.Error(
                        message = "لا يمكن إدخال الدفعة (${cleanBatchNumber.orEmpty()}) للصنف \"${product.name}\" لأنها منتهية الصلاحية.",
                        code = AppErrorCode.VALIDATION_ERROR
                    )
                )
            }

            val baseQtyAbs = WacCalculator.convertInputToBaseQty(input.inputQty, factorToBase)

            val resolvedPieces: List<ResolvedDispatchPiece> = if (isAutoFefoSale) {
                // 1. منع التقريب الصامت عند تحويل الإدخال إلى الوحدة الأساسية
                val exactBaseQty = input.inputQty.multiply(factorToBase)
                if (exactBaseQty.compareTo(baseQtyAbs) != 0) {
                    throw PostingEngineTxAbortException(
                        AppResult.Error(
                            message = "الكمية المحوّلة إلى الوحدة الأساسية للصنف \"${product.name}\" تتجاوز دقة 4 منازل عشرية ولا يجوز تقريبها صامتاً.",
                            code = AppErrorCode.VALIDATION_ERROR
                        )
                    )
                }

                // 2. تحميل الدفعات وفحص السلامة الدفترية ومطابقة stock_balances == totalBatchesQty (شاملاً المنتهي)
                val productBatchMap = workingProductBatches[input.productId] ?: run {
                    val initialDbBalance = ledgerDao.getBalance(request.storeId, request.warehouseId, input.productId)
                    val initialDbBatches = ledgerDao.getBatchesForProductFefo(
                        storeId = request.storeId,
                        warehouseId = request.warehouseId,
                        productId = input.productId
                    )
                    if (initialDbBalance != null && hasMoreThanFourDecimalPlaces(initialDbBalance.qtyOnHand)) {
                        throw PostingEngineTxAbortException(
                            AppResult.Error(
                                message = "رصيد المخزون للصنف \"${product.name}\" يحتوي دقة عشرية تتجاوز 4 منازل.",
                                code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                            )
                        )
                    }
                    if (initialDbBalance != null && initialDbBalance.qtyOnHand.compareTo(BigDecimal.ZERO) < 0) {
                        throw PostingEngineTxAbortException(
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
                            throw PostingEngineTxAbortException(
                                AppResult.Error(
                                    message = "عدم تطابق نطاق دفعة الصلاحية (${dbBatch.batchNumber}) مع المتجر أو المستودع أو الصنف.",
                                    code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                )
                            )
                        }
                        if (!seenBatchIds.add(dbBatch.batchId)) {
                            throw PostingEngineTxAbortException(
                                AppResult.Error(
                                    message = "تكرر معرّف دفعة الصلاحية (${dbBatch.batchId}) للصنف \"${product.name}\".",
                                    code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                )
                            )
                        }
                        if (hasMoreThanFourDecimalPlaces(dbBatch.qtyRemaining)) {
                            throw PostingEngineTxAbortException(
                                AppResult.Error(
                                    message = "دفعة الصلاحية (${dbBatch.batchNumber}) للصنف \"${product.name}\" تتجاوز دقة 4 منازل عشرية.",
                                    code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                )
                            )
                        }
                        if (dbBatch.qtyRemaining.compareTo(BigDecimal.ZERO) < 0) {
                            throw PostingEngineTxAbortException(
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
                        throw PostingEngineTxAbortException(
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
                            throw PostingEngineTxAbortException(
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
                    is FefoAllocator.Result.InvalidQty -> throw PostingEngineTxAbortException(
                        AppResult.Error(
                            message = "الكمية المطلوبة للصرف غير صالحة للصنف \"${product.name}\".",
                            code = AppErrorCode.VALIDATION_ERROR
                        )
                    )
                    is FefoAllocator.Result.DuplicateBatchId -> throw PostingEngineTxAbortException(
                        AppResult.Error(
                            message = "تعارض في سلامة الدفعات: معرّفات دفعات مكررة (${allocationResult.duplicateBatchIds.joinToString(", ")}).",
                            code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                        )
                    )
                    is FefoAllocator.Result.InvalidBatchQuantityPrecision -> throw PostingEngineTxAbortException(
                        AppResult.Error(
                            message = "فساد دقة عشرية في دفعات الصلاحية (${allocationResult.invalidBatchIds.joinToString(", ")}).",
                            code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                        )
                    )
                    is FefoAllocator.Result.Insufficient -> throw PostingEngineTxAbortException(
                        AppResult.Error(
                            message = "الرصيد الصالح غير المنتهي للصنف \"${product.name}\" (${allocationResult.available.toPlainString()}) غير كافٍ لصرف (${allocationResult.requested.toPlainString()}).",
                            code = AppErrorCode.INSUFFICIENT_STOCK
                        )
                    )
                }

                // 4. فحوص دفاعية صارمة على مخرجات FefoAllocator
                if (allocations.isEmpty() || allocations.any { it.qty.compareTo(BigDecimal.ZERO) <= 0 }) {
                    throw PostingEngineTxAbortException(
                        AppResult.Error("نتيجة تخصيص FEFO تحتوي على كمية غير موجبة.", AppErrorCode.LEDGER_INTEGRITY_ERROR)
                    )
                }
                if (allocations.any { hasMoreThanFourDecimalPlaces(it.qty) }) {
                    throw PostingEngineTxAbortException(
                        AppResult.Error("نتيجة تخصيص FEFO تتجاوز دقة 4 منازل عشرية.", AppErrorCode.LEDGER_INTEGRITY_ERROR)
                    )
                }
                val seenAllocatedBatchIds = HashSet<String>(allocations.size)
                if (allocations.any { !seenAllocatedBatchIds.add(it.batchId) }) {
                    throw PostingEngineTxAbortException(
                        AppResult.Error("نتيجة تخصيص FEFO تحتوي على معرّف دفعة مكرر.", AppErrorCode.LEDGER_INTEGRITY_ERROR)
                    )
                }
                val allocatedSum = allocations.fold(BigDecimal.ZERO) { acc, alloc -> acc.add(alloc.qty) }
                if (allocatedSum.compareTo(baseQtyAbs) != 0) {
                    throw PostingEngineTxAbortException(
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
                            ?: throw PostingEngineTxAbortException(
                                AppResult.Error(
                                    message = "الوحدة الأساسية للصنف \"${product.name}\" غير موجودة في هذا المتجر.",
                                    code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                )
                            )
                    }
                    val baseAllowsFractional = product.allowFractionalQty || baseUnit.allowFractionalQty
                    val hasFractionalBaseSplit = allocations.any { it.qty.stripTrailingZeros().scale() > 0 }
                    if (hasFractionalBaseSplit && !baseAllowsFractional) {
                        throw PostingEngineTxAbortException(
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

                // 6. خصم الكميات المخصّصة من النسخة العاملة للدفعات في الذاكرة
                for (alloc in allocations) {
                    val workingBatch = productBatchMap[alloc.batchId]
                        ?: throw PostingEngineTxAbortException(
                            AppResult.Error("تعارض داخلي: معرّف الدفعة المخصّصة (${alloc.batchId}) غير موجود في الذاكرة.", AppErrorCode.LEDGER_INTEGRITY_ERROR)
                        )
                    val remainingAfter = WacCalculator.normalizeQty(workingBatch.remainingQty.subtract(alloc.qty))
                    if (remainingAfter.compareTo(BigDecimal.ZERO) < 0) {
                        throw PostingEngineTxAbortException(
                            AppResult.Error("تعارض داخلي: كمية الدفعة المتبقية أصبحت سالبة بعد التخصيص.", AppErrorCode.LEDGER_INTEGRITY_ERROR)
                        )
                    }
                    workingBatch.remainingQty = remainingAfter
                }

                pieces
            } else {
                var resolvedExplicitBatchId: String? = null
                if (product.trackExpiry && cleanBatchNumber != null && inputExpiryDateEpochDay != null && direction == StockDirection.OUT) {
                    val loadedProductMap = workingProductBatches[input.productId]
                    if (loadedProductMap != null) {
                        val workingBatch = loadedProductMap.values.firstOrNull {
                            it.entity.batchNumber == cleanBatchNumber &&
                                it.entity.expiryDateEpochDay == inputExpiryDateEpochDay
                        } ?: throw PostingEngineTxAbortException(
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
                            throw PostingEngineTxAbortException(
                                AppResult.Error(
                                    message = "عدم تطابق نطاق دفعة الصلاحية ($cleanBatchNumber) مع المتجر أو المستودع أو الصنف.",
                                    code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                )
                            )
                        }
                        if (request.movementType == StockMovementType.SALE_OUT &&
                            actualBatch.expiryDateEpochDay < effectiveTodayEpochDay
                        ) {
                            throw PostingEngineTxAbortException(
                                AppResult.Error(
                                    message = "لا يمكن بيع الدفعة (${actualBatch.batchNumber}) للصنف \"${product.name}\" لأنها منتهية الصلاحية.",
                                    code = AppErrorCode.VALIDATION_ERROR
                                )
                            )
                        }
                        if (workingBatch.remainingQty < baseQtyAbs) {
                            throw PostingEngineTxAbortException(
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
                            ) ?: throw PostingEngineTxAbortException(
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
                                throw PostingEngineTxAbortException(
                                    AppResult.Error(
                                        message = "عدم تطابق نطاق دفعة الصلاحية ($cleanBatchNumber) مع المتجر أو المستودع أو الصنف.",
                                        code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                    )
                                )
                            }
                            if (dbBatch.qtyRemaining < BigDecimal.ZERO) {
                                throw PostingEngineTxAbortException(
                                    AppResult.Error(
                                        message = "رُصدت كمية سالبة غير صالحة في دفعة الصلاحية (${dbBatch.batchNumber}).",
                                        code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                                    )
                                )
                            }
                            dbBatch to WacCalculator.normalizeQty(dbBatch.qtyRemaining)
                        }

                        if (request.movementType == StockMovementType.SALE_OUT &&
                            actualBatch.expiryDateEpochDay < effectiveTodayEpochDay
                        ) {
                            throw PostingEngineTxAbortException(
                                AppResult.Error(
                                    message = "لا يمكن بيع الدفعة (${actualBatch.batchNumber}) للصنف \"${product.name}\" لأنها منتهية الصلاحية.",
                                    code = AppErrorCode.VALIDATION_ERROR
                                )
                            )
                        }

                        if (remainingBeforeLine < baseQtyAbs) {
                            throw PostingEngineTxAbortException(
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
                        val precomputedAutoWacCostBase = options.precomputedAutoWacLineTotalCostBaseByIndex[lineIndex]
                        val lineTotalCostBase: BigDecimal = if (precomputedAutoWacCostBase != null) {
                            WacCalculator.normalizeValue(precomputedAutoWacCostBase)
                        } else {
                            val lineTotalCostInSource: BigDecimal = when {
                                input.explicitLineTotalCostInSourceCurrency != null -> {
                                    if (input.explicitLineTotalCostInSourceCurrency < BigDecimal.ZERO) {
                                        throw PostingEngineTxAbortException(AppResult.Error("تكلفة السطر لا يمكن أن تكون سالبة.", AppErrorCode.VALIDATION_ERROR))
                                    }
                                    input.explicitLineTotalCostInSourceCurrency
                                }
                                input.inputUnitCostInSourceCurrency != null -> {
                                    if (input.inputUnitCostInSourceCurrency < BigDecimal.ZERO) {
                                        throw PostingEngineTxAbortException(AppResult.Error("تكلفة الوحدة لا يمكن أن تكون سالبة.", AppErrorCode.VALIDATION_ERROR))
                                    }
                                    input.inputQty.multiply(input.inputUnitCostInSourceCurrency, HIGH_MC)
                                }
                                request.movementType == StockMovementType.RETURN_IN && currentSnapshot.wac > BigDecimal.ZERO -> {
                                    piece.baseQtyAbs.multiply(currentSnapshot.wac, HIGH_MC)
                                        .divide(exchangeRateToBase, 6, WacCalculator.ROUNDING_MODE)
                                }
                                else -> throw PostingEngineTxAbortException(
                                    AppResult.Error("تكلفة الشراء/التوريد مطلوبة لحركات الوارد للصنف \"${product.name}\".", AppErrorCode.VALIDATION_ERROR)
                                )
                            }
                            WacCalculator.normalizeValue(
                                lineTotalCostInSource.multiply(exchangeRateToBase, HIGH_MC)
                            )
                        }
                        WacCalculator.applyInbound(
                            current = currentSnapshot,
                            baseQtyIn = piece.baseQtyAbs,
                            lineTotalCostBase = lineTotalCostBase
                        )
                    }
                    StockDirection.OUT -> {
                        if (currentSnapshot.qty < piece.baseQtyAbs) {
                            throw PostingEngineTxAbortException(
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
                        trackExpiry = product.trackExpiry,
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
            requestHash = options.requestHash,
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

        // 5. إدراج سطور الدفتر وتحديث stock_balances ودفعات الصلاحية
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
                throw PostingEngineTxAbortException(
                    AppResult.Error("تعارض تزامن في تحديث رصيد المخزون وتسلسل الدفتر.", AppErrorCode.LEDGER_INTEGRITY_ERROR)
                )
            }

            if (prep.trackExpiry && prep.batchNumber != null && prep.expiryDateEpochDay != null) {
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
                            throw PostingEngineTxAbortException(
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
                            throw PostingEngineTxAbortException(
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
                        throw PostingEngineTxAbortException(
                            AppResult.Error(
                                message = "تعارض في سلامة نطاق دفعة الصلاحية (${prep.batchNumber}) أثناء الصرف.",
                                code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                            )
                        )
                    }
                    if (existingBatch.qtyRemaining < prep.baseQtyAbs) {
                        throw PostingEngineTxAbortException(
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
                        throw PostingEngineTxAbortException(
                            AppResult.Error(
                                message = "تعارض تزامن أو نطاق عند خصم دفعة الصلاحية (${prep.batchNumber}).",
                                code = AppErrorCode.LEDGER_INTEGRITY_ERROR
                            )
                        )
                    }
                }
            }
        }

        // 6. قيد تدقيق محاسبي ذري ضمن نفس المعاملة (بدون إضافة أي تكلفة أو WAC إلى summary)
        val auditSummary = options.customAuditSummary?.invoke(movementId, preparedLines.size)
            ?: "${request.movementType.arabicTitle} (${request.referenceType.trim()}:${request.referenceId.trim()}) — عدد السطور: ${preparedLines.size}"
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
                summary = auditSummary,
                financialAmount = movementTotalCostBase,
                timestamp = now
            )
        )

        return PostedStockMovementResult(
            movement = movementEntity.toPostedSummary(options.includeCostsInResponse),
            lines = preparedLines.map { it.lineEntity.toPostedSummary(options.includeCostsInResponse) },
            wasIdempotentReplay = false,
            costsIncluded = options.includeCostsInResponse
        )
    }

    internal fun computeEffectiveTodayEpochDay(movementTimestamp: Long): Long =
        maxOf(
            currentEpochDayProvider(),
            InventoryRepositoryImpl.epochDayFromMillis(movementTimestamp)
        )

    /**
     * B5 (أ) — الحارس المركزي لمنع من لا يملك [Permission.VIEW_PRODUCT_COST] من ترحيل
     * `OPENING_BALANCE` أو `ADJUSTMENT_IN` بتكلفة ممرّرة من العميل، مع الحفاظ على توافق `PURCHASE_IN`.
     */
    private fun isActorAllowedForStandaloneRequest(
        actor: UserAccount,
        request: PostStockMovementRequest
    ): Boolean {
        if (!actor.isActive || actor.storeId != request.storeId) return false
        val baseAllowed = when (request.movementType) {
            StockMovementType.SALE_OUT, StockMovementType.RETURN_IN ->
                actor.hasPermission(Permission.RECORD_SALES) || actor.hasPermission(Permission.MANAGE_INVENTORY)
            else -> actor.hasPermission(Permission.MANAGE_INVENTORY)
        }
        if (!baseAllowed) return false
        return satisfiesCentralCostPrivilegeRule(
            actor = actor,
            request = request,
            autoWacLineIndices = emptySet()
        )
    }

    private fun enforceCentralCostPrivilegeGuard(
        actor: UserAccount,
        request: PostStockMovementRequest,
        options: PostingOptions
    ) {
        if (!satisfiesCentralCostPrivilegeRule(
                actor = actor,
                request = request,
                autoWacLineIndices = options.precomputedAutoWacLineTotalCostBaseByIndex.keys
            )
        ) {
            throw PostingEngineTxAbortException(
                AppResult.Error("ليس لديك صلاحية تنفيذ هذه العملية.", AppErrorCode.PERMISSION_DENIED)
            )
        }
    }

    private fun satisfiesCentralCostPrivilegeRule(
        actor: UserAccount,
        request: PostStockMovementRequest,
        autoWacLineIndices: Set<Int>
    ): Boolean {
        val hasViewCost = actor.hasPermission(Permission.VIEW_PRODUCT_COST)
        return when (request.movementType) {
            StockMovementType.OPENING_BALANCE -> hasViewCost
            StockMovementType.ADJUSTMENT_IN -> {
                if (hasViewCost) {
                    true
                } else {
                    val hasCallerSuppliedCost = request.lines.withIndex().any { (idx, line) ->
                        idx !in autoWacLineIndices &&
                            (line.inputUnitCostInSourceCurrency != null || line.explicitLineTotalCostInSourceCurrency != null)
                    }
                    !hasCallerSuppliedCost
                }
            }
            else -> true
        }
    }

    private suspend fun recordStandaloneDeniedAndFail(
        databaseHolder: DatabaseHolder,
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

    /**
     * البصمة التراثية الحتمية (Legacy V1 Hash) المحفوظة حرفياً للمسار التراثي `InventoryRepository.postStockMovement`
     * لضمان التوافق الخلفي الكامل مع جميع حركات Phase 7.1 و U3–U7.
     */
    internal fun computeLegacyCanonicalRequestHashV1(request: PostStockMovementRequest): String {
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

    companion object {
        private const val CROSS_STORE_ACCESS_ATTEMPT = "CROSS_STORE_ACCESS_ATTEMPT"
        internal val HIGH_MC = MathContext(24, WacCalculator.ROUNDING_MODE)
    }
}
