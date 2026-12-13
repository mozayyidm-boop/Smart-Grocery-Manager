package com.example.ui.screens.pos

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.feedback.FeedbackManager
import com.example.core.money.Money
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.local.database.RecoveryUnverifiedException
import com.example.domain.inventory.FefoAllocator
import com.example.domain.inventory.WacCalculator
import com.example.domain.model.Currency
import com.example.domain.model.Permission
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.PostedStockMovementResult
import com.example.domain.model.Product
import com.example.domain.model.RolePermissionMatrix
import com.example.domain.model.StockMovementLineInput
import com.example.domain.model.StockMovementType
import com.example.domain.model.Store
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.model.Warehouse
import com.example.domain.repository.InventoryRepository
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UserRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * مفتاح نطاق الجلسة الشامل لنقطة البيع: أي تغيير في أي حقل يمسح فوراً السلة والمعاينات وملخص الصرف والحمولة المجمدة.
 */
data class PosSessionScopeKey(
    val storeId: String?,
    val userId: String?,
    val role: UserRole?,
    val isActive: Boolean,
    val effectivePermissions: Set<Permission>,
    val isRecoveryUnverified: Boolean
) {
    companion object {
        fun from(
            storeId: String?,
            user: UserAccount?,
            isRecoveryUnverified: Boolean
        ): PosSessionScopeKey {
            val active = user?.isActive == true
            val effective = if (active && !isRecoveryUnverified) {
                RolePermissionMatrix.permissionsFor(user.role)
            } else {
                emptySet()
            }
            return PosSessionScopeKey(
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

data class PosUnitOption(
    val unitId: String,
    val unitName: String,
    val factorToBase: BigDecimal,
    val salePrice: BigDecimal,
    val isBaseUnit: Boolean,
    val allowFractionalQty: Boolean
)

data class PosCatalogProductItem(
    val product: Product,
    val baseUnitName: String,
    val qtyOnHand: BigDecimal
)

data class PosCartLine(
    val lineKey: String,
    val product: Product,
    val availableUnits: List<PosUnitOption>,
    val selectedUnit: PosUnitOption,
    val qtyInput: String,
    val parsedQty: BigDecimal?,
    val validationError: String? = null
)

/**
 * حالات معاينة FEFO التقديرية لكل صنف في السلة.
 * المعاينة استرشادية فقط وليست حجزاً للدفعات.
 */
sealed interface PosFefoPreviewState {
    data object NotTracked : PosFefoPreviewState
    data object Loading : PosFefoPreviewState
    data class Ready(
        val requestedBaseQty: BigDecimal,
        val allocations: List<FefoAllocator.Allocation>,
        val isEstimativeOnly: Boolean = true
    ) : PosFefoPreviewState

    data class Insufficient(
        val requestedBaseQty: BigDecimal,
        val availableValidBaseQty: BigDecimal,
        val message: String
    ) : PosFefoPreviewState

    data class IntegrityWarning(val message: String) : PosFefoPreviewState
    data class ValidationIssue(val message: String) : PosFefoPreviewState
    data class Error(val code: AppErrorCode, val message: String) : PosFefoPreviewState
}

/**
 * حمولة بيع مجمدة وغير قابلة للتعديل تُنشأ لحظة بدء الإرسال وتُعاد حرفياً عند Retry.
 */
data class PendingSalePayload(
    val scopeKey: PosSessionScopeKey,
    val idempotencyKey: String,
    val referenceId: String,
    val movementTimestamp: Long,
    val cartFingerprint: String,
    val request: PostStockMovementRequest,
    val requestedUnitIdByProduct: Map<String, String>
)

data class PosUiError(
    val code: AppErrorCode,
    val message: String,
    val allowsVerbatimRetry: Boolean
)

/**
 * سطر صرف نهائي مبني حصراً من PostedStockMovementResult.lines.
 */
data class PosDispatchedLineItem(
    val lineId: String,
    val productId: String,
    val productName: String,
    val inputQty: BigDecimal,
    val inputUnitId: String,
    val inputUnitName: String,
    val baseQty: BigDecimal,
    val baseUnitId: String,
    val baseUnitName: String,
    val usedBaseUnitFallback: Boolean,
    val batchNumber: String?,
    val expiryDateEpochDay: Long?,
    /** يُملأ فقط عند canViewCosts == true؛ وإلا null دائماً */
    val lineTotalCostBase: BigDecimal?
)

/**
 * ملخص صرف مبيعات مخزني (SALE_OUT) مبني حصراً من PostedStockMovementResult.lines.
 * ليس فاتورة ضريبية معتمدة ولا قيداً مالياً.
 */
data class PosSaleDispatchSummary(
    val scopeKey: PosSessionScopeKey,
    val movementId: String,
    val referenceId: String,
    val warehouseId: String,
    val warehouseName: String,
    val postedAtEpochMillis: Long,
    val wasIdempotentReplay: Boolean,
    val currency: Currency,
    val estimatedSubtotal: Money,
    val estimatedTaxTotal: Money,
    val estimatedGrandTotal: Money,
    val isOperationalInventorySummaryOnly: Boolean = true,
    /** يُملأ فقط عندما canViewCosts == true؛ وإلا null دائماً */
    val totalCogsBase: BigDecimal?,
    val dispatchedLines: List<PosDispatchedLineItem>
)

data class PosUiState(
    val storeId: String? = null,
    val storeName: String = "",
    val storeCurrency: Currency = Currency.SAR,
    val storeDefaultTaxRatePercent: BigDecimal = BigDecimal.ZERO,
    val activeUser: UserAccount? = null,
    val isRecoveryUnverified: Boolean = false,
    val warehouses: List<Warehouse> = emptyList(),
    val selectedWarehouseId: String? = null,
    val catalogRows: List<PosCatalogProductItem> = emptyList(),
    val searchQuery: String = "",
    val barcodeInput: String = "",
    val isScanningBarcode: Boolean = false,
    val barcodeError: String? = null,
    val cartLines: List<PosCartLine> = emptyList(),
    val fefoPreviewByProductId: Map<String, PosFefoPreviewState> = emptyMap(),
    val saleNotes: String = "",
    val estimatedSubtotal: Money = Money.ZERO,
    val estimatedTaxTotal: Money = Money.ZERO,
    val estimatedGrandTotal: Money = Money.ZERO,
    val isSubmitting: Boolean = false,
    val pendingSalePayload: PendingSalePayload? = null,
    val lastPostedSale: PosSaleDispatchSummary? = null,
    val lastError: PosUiError? = null,
    val isLoading: Boolean = true
) {
    val canRecordSales: Boolean
        get() = !isRecoveryUnverified &&
            activeUser?.isActive == true &&
            (activeUser.hasPermission(Permission.RECORD_SALES) ||
                activeUser.hasPermission(Permission.MANAGE_INVENTORY))

    val canScanBarcode: Boolean
        get() = canRecordSales &&
            !isRecoveryUnverified &&
            !isSubmitting &&
            !storeId.isNullOrBlank()

    val canPlanFefoDispatch: Boolean
        get() = canRecordSales

    val canReadValidBatches: Boolean
        get() = !isRecoveryUnverified &&
            activeUser?.isActive == true &&
            (activeUser.hasPermission(Permission.MANAGE_INVENTORY) ||
                activeUser.hasPermission(Permission.RECORD_SALES) ||
                activeUser.hasPermission(Permission.VIEW_PRODUCT_COST))

    val canViewCosts: Boolean
        get() = !isRecoveryUnverified &&
            activeUser?.isActive == true &&
            activeUser.hasPermission(Permission.VIEW_PRODUCT_COST)

    val hasLineValidationErrors: Boolean
        get() = cartLines.any {
            it.validationError != null || it.parsedQty == null || it.parsedQty <= BigDecimal.ZERO
        }

    /**
     * بوابة FEFO Fail-Closed:
     * - أي صنف متتبع للصلاحية (trackExpiry == true) يُسمح بالإرسال له فقط عند PosFefoPreviewState.Ready.
     *   (null / Loading / Error / Insufficient / IntegrityWarning / ValidationIssue => منع الإرسال).
     * - أي صنف غير متتبع للصلاحية (trackExpiry == false) يُشترط أن تكون حالته NotTracked صراحةً.
     */
    val allCartPreviewsReady: Boolean
        get() = cartLines.isNotEmpty() && cartLines.all { line ->
            val preview = fefoPreviewByProductId[line.product.productId]
            if (line.product.trackExpiry) {
                preview is PosFefoPreviewState.Ready
            } else {
                preview is PosFefoPreviewState.NotTracked
            }
        }

    val canSubmitSale: Boolean
        get() = canRecordSales &&
            !isRecoveryUnverified &&
            !isSubmitting &&
            selectedWarehouseId != null &&
            cartLines.isNotEmpty() &&
            !hasLineValidationErrors &&
            allCartPreviewsReady

    val canRetryPendingSale: Boolean
        get() = canRecordSales &&
            !isRecoveryUnverified &&
            !isSubmitting &&
            pendingSalePayload != null &&
            lastError?.allowsVerbatimRetry == true
}

internal fun computeCartFingerprint(
    storeId: String,
    warehouseId: String,
    sourceCurrency: Currency?,
    notes: String,
    cartLines: List<PosCartLine>
): String {
    val linesCanonical = cartLines.joinToString(separator = ";") { line ->
        val canonicalQty = line.parsedQty
            ?.let { WacCalculator.normalizeQty(it).stripTrailingZeros().toPlainString() }
            ?: "INVALID:${line.qtyInput.trim()}"
        "${line.product.productId}:${line.selectedUnit.unitId}:$canonicalQty"
    }
    val raw = listOf(
        "store=$storeId",
        "wh=$warehouseId",
        "type=${StockMovementType.SALE_OUT.name}",
        "refType=POS_SALE",
        "cur=${sourceCurrency?.code ?: "BASE"}",
        "notes=${notes.trim()}",
        "lines=$linesCanonical"
    ).joinToString(separator = "|")
    val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
    return digest.joinToString(separator = "") { "%02x".format(it) }
}

private data class PosSessionContext(
    val store: Store?,
    val activeUser: UserAccount?,
    val scopeKey: PosSessionScopeKey
)

private data class PosCatalogBundle(
    val warehouses: List<Warehouse>,
    val products: List<Product>,
    val units: List<UnitOfMeasure>,
    val resolvedWarehouse: Warehouse?
)

private data class PosDraftBundle(
    val cartLines: List<PosCartLine>,
    val previews: Map<String, PosFefoPreviewState>,
    val notes: String,
    val isSubmitting: Boolean,
    val pendingPayload: PendingSalePayload?
)

private data class PosBarcodeBundle(
    val input: String,
    val isScanning: Boolean,
    val error: String?
)

private data class PosAuxiliaryBundle(
    val lastPostedSale: PosSaleDispatchSummary?,
    val lastError: PosUiError?,
    val barcode: PosBarcodeBundle
)

private data class BarcodeScanRequest(
    val normalizedBarcode: String,
    val storeId: String,
    val capturedScope: PosSessionScopeKey,
    val capturedGeneration: Long,
    val capturedInputRevision: Long,
    val clearInputOnSuccess: Boolean
)

@OptIn(ExperimentalCoroutinesApi::class)
class PosViewModel(
    storeRepository: StoreRepository,
    userRepository: UserRepository,
    private val inventoryRepository: InventoryRepository,
    private val isRecoveryUnverifiedFlow: StateFlow<Boolean>,
    private val currentEpochDayProvider: () -> Long,
    private val feedbackManager: FeedbackManager,
    private val clockMillisProvider: () -> Long = { System.currentTimeMillis() },
    private val uuidProvider: () -> String = { UUID.randomUUID().toString() }
) : ViewModel() {

    companion object {
        internal const val BARCODE_QUEUE_CAPACITY: Int = 32
    }

    private val selectedWarehouseIdFlow = MutableStateFlow<String?>(null)
    private val searchQueryFlow = MutableStateFlow("")
    private val barcodeInputFlow = MutableStateFlow("")
    private val isScanningBarcodeFlow = MutableStateFlow(false)
    private val barcodeErrorFlow = MutableStateFlow<String?>(null)
    private val cartLinesFlow = MutableStateFlow<List<PosCartLine>>(emptyList())
    private val fefoPreviewFlow = MutableStateFlow<Map<String, PosFefoPreviewState>>(emptyMap())
    private val saleNotesFlow = MutableStateFlow("")
    private val isSubmittingFlow = MutableStateFlow(false)
    private val pendingSalePayloadFlow = MutableStateFlow<PendingSalePayload?>(null)
    private val lastPostedSaleFlow = MutableStateFlow<PosSaleDispatchSummary?>(null)
    private val lastErrorFlow = MutableStateFlow<PosUiError?>(null)

    private val submitLock = AtomicBoolean(false)
    private val previewJobs = ConcurrentHashMap<String, Job>()
    private val sessionGeneration = AtomicLong(0L)
    private val barcodeInputRevision = AtomicLong(0L)
    private val barcodeQueueLock = Any()
    private var barcodeChannel: Channel<BarcodeScanRequest> = Channel(capacity = BARCODE_QUEUE_CAPACITY)
    private var barcodeProcessorJob: Job? = null
    @Volatile
    private var latestUnitsById: Map<String, UnitOfMeasure> = emptyMap()

    @Volatile
    private var latestScopeKey: PosSessionScopeKey = PosSessionScopeKey.from(
        storeId = null,
        user = null,
        isRecoveryUnverified = isRecoveryUnverifiedFlow.value
    )

    private val sessionContextFlow: Flow<PosSessionContext> = isRecoveryUnverifiedFlow
        .flatMapLatest { unverified ->
            if (unverified) {
                flowOf(
                    PosSessionContext(
                        store = null,
                        activeUser = null,
                        scopeKey = PosSessionScopeKey.from(null, null, true)
                    )
                )
            } else {
                storeRepository.observeActiveStore().flatMapLatest { store ->
                    if (store == null) {
                        flowOf(
                            PosSessionContext(
                                store = null,
                                activeUser = null,
                                scopeKey = PosSessionScopeKey.from(null, null, false)
                            )
                        )
                    } else {
                        userRepository.observeActiveUser(store.storeId).map { user ->
                            PosSessionContext(
                                store = store,
                                activeUser = user,
                                scopeKey = PosSessionScopeKey.from(
                                    storeId = store.storeId,
                                    user = user,
                                    isRecoveryUnverified = false
                                )
                            )
                        }
                    }
                }
            }
        }
        .distinctUntilChanged()
        .onEach { ctx ->
            synchronizeSessionScope(ctx.scopeKey)
        }
        .shareIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            replay = 1
        )

    private val draftBundleFlow: Flow<PosDraftBundle> = combine(
        cartLinesFlow,
        fefoPreviewFlow,
        saleNotesFlow,
        isSubmittingFlow,
        pendingSalePayloadFlow
    ) { cartLines, previews, notes, submitting, pendingPayload ->
        PosDraftBundle(
            cartLines = cartLines,
            previews = previews,
            notes = notes,
            isSubmitting = submitting,
            pendingPayload = pendingPayload
        )
    }

    private val barcodeBundleFlow: Flow<PosBarcodeBundle> = combine(
        barcodeInputFlow,
        isScanningBarcodeFlow,
        barcodeErrorFlow
    ) { input, scanning, error ->
        PosBarcodeBundle(
            input = input,
            isScanning = scanning,
            error = error
        )
    }

    private val auxiliaryBundleFlow: Flow<PosAuxiliaryBundle> = combine(
        lastPostedSaleFlow,
        lastErrorFlow,
        barcodeBundleFlow
    ) { postedSale, lastError, barcode ->
        PosAuxiliaryBundle(
            lastPostedSale = postedSale,
            lastError = lastError,
            barcode = barcode
        )
    }

    val uiState: StateFlow<PosUiState> = sessionContextFlow
        .flatMapLatest { ctx ->
            val scopeKey = ctx.scopeKey
            val store = ctx.store
            val user = ctx.activeUser
            if (scopeKey.isRecoveryUnverified || store == null) {
                flowOf(
                    PosUiState(
                        storeId = null,
                        storeName = "",
                        storeCurrency = Currency.SAR,
                        storeDefaultTaxRatePercent = BigDecimal.ZERO,
                        activeUser = null,
                        isRecoveryUnverified = scopeKey.isRecoveryUnverified,
                        warehouses = emptyList(),
                        selectedWarehouseId = null,
                        catalogRows = emptyList(),
                        cartLines = emptyList(),
                        fefoPreviewByProductId = emptyMap(),
                        saleNotes = "",
                        isSubmitting = false,
                        pendingSalePayload = null,
                        lastPostedSale = null,
                        lastError = null,
                        isLoading = false
                    )
                )
            } else {
                combine(
                    inventoryRepository.observeWarehouses(store.storeId),
                    inventoryRepository.observeProducts(store.storeId, includeArchived = false),
                    inventoryRepository.observeUnits(store.storeId),
                    selectedWarehouseIdFlow
                ) { warehouses, products, units, preferredWarehouseId ->
                    latestUnitsById = units.associateBy { it.unitId }
                    val activeWarehouses = warehouses.filter { it.isActive }
                    val resolved = activeWarehouses.firstOrNull { it.warehouseId == preferredWarehouseId }
                        ?: activeWarehouses.firstOrNull { it.isDefault }
                        ?: activeWarehouses.firstOrNull()
                    PosCatalogBundle(activeWarehouses, products, units, resolved)
                }.flatMapLatest { bundle ->
                    val resolvedWarehouse = bundle.resolvedWarehouse
                    val operationalBalancesFlow =
                        if (resolvedWarehouse == null || user == null || !user.isActive || scopeKey.isRecoveryUnverified) {
                            flowOf(emptyList())
                        } else {
                            // قراءة الأرصدة التشغيلية الآمنة فقط (بلا تكلفة وبلا سجلات PERMISSION_DENIED لأي دور نشط)
                            inventoryRepository.observeOperationalBalancesForWarehouse(
                                actor = user,
                                storeId = store.storeId,
                                warehouseId = resolvedWarehouse.warehouseId
                            )
                        }

                    combine(
                        operationalBalancesFlow,
                        searchQueryFlow,
                        draftBundleFlow,
                        auxiliaryBundleFlow
                    ) { balances, query, draft, aux ->
                        val rawPostedSale = aux.lastPostedSale
                        val rawError = aux.lastError
                        val barcodeState = aux.barcode
                        val unitMap = bundle.units.associateBy { it.unitId }
                        val balanceMap = balances.associateBy { it.productId }
                        val trimmed = query.trim()

                        val catalogRows = bundle.products
                            .filter { it.isActive && !it.isArchived }
                            .filter { product ->
                                trimmed.isEmpty() ||
                                    product.name.contains(trimmed, ignoreCase = true) ||
                                    product.sku.contains(trimmed, ignoreCase = true)
                            }
                            .map { product ->
                                PosCatalogProductItem(
                                    product = product,
                                    baseUnitName = unitMap[product.baseUnitId]?.nameAr ?: product.baseUnitId,
                                    qtyOnHand = balanceMap[product.productId]?.qtyOnHand ?: WacCalculator.ZERO_QTY
                                )
                            }

                        val canViewCost = !scopeKey.isRecoveryUnverified &&
                            user?.isActive == true &&
                            user.hasPermission(Permission.VIEW_PRODUCT_COST)

                        val scopedPostedSale = rawPostedSale
                            ?.takeIf { it.scopeKey == scopeKey && !scopeKey.isRecoveryUnverified }
                            ?.let { summary ->
                                if (canViewCost) {
                                    summary
                                } else {
                                    summary.copy(
                                        totalCogsBase = null,
                                        dispatchedLines = summary.dispatchedLines.map { it.copy(lineTotalCostBase = null) }
                                    )
                                }
                            }

                        val scopedPendingPayload = draft.pendingPayload?.takeIf {
                            it.scopeKey == scopeKey && !scopeKey.isRecoveryUnverified
                        }

                        val totals = calculateEstimatedTotals(
                            cartLines = draft.cartLines,
                            storeDefaultTaxRatePercent = store.defaultTaxRatePercent
                        )

                        PosUiState(
                            storeId = store.storeId,
                            storeName = store.name,
                            storeCurrency = store.currency,
                            storeDefaultTaxRatePercent = store.defaultTaxRatePercent,
                            activeUser = user,
                            isRecoveryUnverified = false,
                            warehouses = bundle.warehouses,
                            selectedWarehouseId = resolvedWarehouse?.warehouseId,
                            catalogRows = catalogRows,
                            searchQuery = query,
                            barcodeInput = barcodeState.input,
                            isScanningBarcode = barcodeState.isScanning,
                            barcodeError = barcodeState.error,
                            cartLines = draft.cartLines,
                            fefoPreviewByProductId = draft.previews,
                            saleNotes = draft.notes,
                            estimatedSubtotal = totals.subtotal,
                            estimatedTaxTotal = totals.taxTotal,
                            estimatedGrandTotal = totals.grandTotal,
                            isSubmitting = draft.isSubmitting,
                            pendingSalePayload = scopedPendingPayload,
                            lastPostedSale = scopedPostedSale,
                            lastError = rawError,
                            isLoading = false
                        )
                    }
                }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = PosUiState(
                isRecoveryUnverified = isRecoveryUnverifiedFlow.value,
                isLoading = !isRecoveryUnverifiedFlow.value
            )
        )

    fun onSearchQueryChange(query: String) {
        searchQueryFlow.value = query
    }

    fun onSelectWarehouse(warehouseId: String) {
        if (isMutationFrozen()) return
        if (selectedWarehouseIdFlow.value != warehouseId) {
            selectedWarehouseIdFlow.value = warehouseId
            invalidatePendingSaleAndErrors()
            refreshAllCartPreviews(overrideWarehouseId = warehouseId)
        }
    }

    fun onNotesChange(notes: String) {
        if (isMutationFrozen()) return
        if (saleNotesFlow.value != notes) {
            saleNotesFlow.value = notes
            invalidatePendingSaleAndErrors()
        }
    }

    fun onAddProductToCart(productId: String) {
        if (isMutationFrozen()) return
        val state = uiState.value
        if (!state.canRecordSales) return
        val storeId = state.storeId ?: return
        val item = state.catalogRows.firstOrNull { it.product.productId == productId } ?: return
        addProductInternal(storeId = storeId, product = item.product, preferredUnitId = null)
    }

    fun onBarcodeInputChange(raw: String) {
        if (isMutationFrozen() || isRecoveryUnverifiedFlow.value) return
        val state = uiState.value
        if (!state.canScanBarcode) return
        // D6-B: تنظيف محارف CR/LF دون تنفيذ إضافة تلقائية من onValueChange
        val cleaned = raw.replace("\r", "").replace("\n", "")
        if (barcodeInputFlow.value != cleaned) {
            barcodeInputRevision.incrementAndGet()
            barcodeInputFlow.value = cleaned
        }
        if (barcodeErrorFlow.value != null) {
            barcodeErrorFlow.value = null
        }
    }

    fun onDismissBarcodeError() {
        barcodeErrorFlow.value = null
    }

    fun onSubmitBarcodeInput() {
        enqueueBarcodeScan(
            rawBarcode = barcodeInputFlow.value,
            clearInputOnSuccess = true
        )
    }

    fun onAddProductByBarcode(rawBarcode: String) {
        enqueueBarcodeScan(
            rawBarcode = rawBarcode,
            clearInputOnSuccess = false
        )
    }

    private fun enqueueBarcodeScan(
        rawBarcode: String,
        clearInputOnSuccess: Boolean
    ) {
        if (isMutationFrozen() || isRecoveryUnverifiedFlow.value) return
        val state = uiState.value
        if (!state.canRecordSales || state.isRecoveryUnverified) return
        val storeId = state.storeId?.takeIf { it.isNotBlank() } ?: return

        val capturedScope = latestScopeKey
        if (capturedScope.isRecoveryUnverified || !capturedScope.isActive || capturedScope.storeId != storeId) {
            return
        }

        // M1: التقاط رقم إصدار حقل الباركود لحظة استقبال الطلب وقبل إدخاله في الطابور
        val capturedInputRevision = barcodeInputRevision.get()

        // تنظيف CR/LF أولاً ثم رفض محارف التحكم الأخرى أو الإدخال الفارغ دون أي استعلام DB
        val withoutLineBreaks = rawBarcode.replace("\r", "").replace("\n", "")
        if (withoutLineBreaks.any { it.isISOControl() }) {
            if (barcodeInputRevision.get() == capturedInputRevision) {
                barcodeErrorFlow.value = "قيمة الباركود تحتوي على محارف تحكم غير صالحة."
            }
            return
        }
        val normalized = withoutLineBreaks.trim()
        if (normalized.isEmpty()) return

        val capturedGeneration = sessionGeneration.get()
        val request = BarcodeScanRequest(
            normalizedBarcode = normalized,
            storeId = storeId,
            capturedScope = capturedScope,
            capturedGeneration = capturedGeneration,
            capturedInputRevision = capturedInputRevision,
            clearInputOnSuccess = clearInputOnSuccess
        )

        val enqueued = synchronized(barcodeQueueLock) {
            if (sessionGeneration.get() != capturedGeneration ||
                latestScopeKey != capturedScope ||
                isMutationFrozen() ||
                isRecoveryUnverifiedFlow.value
            ) {
                return
            }
            ensureBarcodeProcessorLocked()
            barcodeChannel.trySend(request).isSuccess
        }

        if (!enqueued) {
            setBarcodeErrorIfCurrent(
                request,
                "طابور مسح الباركود ممتلئ مؤقتاً؛ انتظر لحظة ثم أعد المحاولة."
            )
        }
    }

    private fun ensureBarcodeProcessorLocked() {
        val existing = barcodeProcessorJob
        if (existing != null && existing.isActive) return
        val channelRef = barcodeChannel
        val job = viewModelScope.launch {
            try {
                for (request in channelRef) {
                    processBarcodeScanRequest(request)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                synchronized(barcodeQueueLock) {
                    if (barcodeChannel === channelRef) {
                        isScanningBarcodeFlow.value = false
                    }
                }
            }
        }
        barcodeProcessorJob = job
    }

    private fun isRequestStillValid(request: BarcodeScanRequest): Boolean =
        sessionGeneration.get() == request.capturedGeneration &&
            latestScopeKey == request.capturedScope &&
            !request.capturedScope.isRecoveryUnverified &&
            !isRecoveryUnverifiedFlow.value &&
            !isMutationFrozen() &&
            uiState.value.canRecordSales &&
            uiState.value.storeId == request.storeId

    private fun setBarcodeErrorIfCurrent(request: BarcodeScanRequest, message: String) {
        if (isRequestStillValid(request) && barcodeInputRevision.get() == request.capturedInputRevision) {
            barcodeErrorFlow.value = message
        }
    }

    private suspend fun processBarcodeScanRequest(request: BarcodeScanRequest) {
        // L1: التحقق من الجيل وضبط isScanningBarcodeFlow داخل نفس قفل الطابور
        val startedScanning = synchronized(barcodeQueueLock) {
            if (sessionGeneration.get() != request.capturedGeneration || !isRequestStillValid(request)) {
                false
            } else {
                isScanningBarcodeFlow.value = true
                true
            }
        }
        if (!startedScanning) return

        try {
            val found = try {
                inventoryRepository.findProductByBarcode(request.storeId, request.normalizedBarcode)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RecoveryUnverifiedException) {
                return
            } catch (_: Exception) {
                setBarcodeErrorIfCurrent(request, "تعذر البحث عن الباركود حالياً؛ حاول مجدداً.")
                return
            }

            if (!isRequestStillValid(request)) return

            if (found == null) {
                setBarcodeErrorIfCurrent(
                    request,
                    "لم يتم العثور على صنف مطابق للباركود \"${request.normalizedBarcode}\"."
                )
                return
            }

            val (product, barcode) = found
            if (product.storeId != request.storeId ||
                barcode.storeId != request.storeId ||
                barcode.productId != product.productId
            ) {
                setBarcodeErrorIfCurrent(
                    request,
                    "بيانات الباركود غير متطابقة مع الصنف أو نطاق المتجر النشط."
                )
                return
            }

            if (product.isArchived || !product.isActive) {
                setBarcodeErrorIfCurrent(
                    request,
                    "لا يمكن بيع الصنف \"${product.name}\" لأنه مؤرشف أو غير نشط."
                )
                return
            }

            val allConversions = try {
                inventoryRepository.getUnitConversions(request.storeId, product.productId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RecoveryUnverifiedException) {
                return
            } catch (_: Exception) {
                setBarcodeErrorIfCurrent(request, "تعذر تحميل وحدات الصنف حالياً؛ حاول مجدداً.")
                return
            }

            if (!isRequestStillValid(request)) return

            val unitsById = try {
                val dbUnits = inventoryRepository.getUnits(request.storeId)
                val resolvedMap = dbUnits.associateBy { it.unitId }
                if (isRequestStillValid(request)) {
                    latestUnitsById = resolvedMap
                }
                resolvedMap
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RecoveryUnverifiedException) {
                return
            } catch (_: Exception) {
                latestUnitsById
            }

            if (!isRequestStillValid(request)) return

            val targetUnitId = barcode.unitId
            val targetUnit = unitsById[targetUnitId]
            if (targetUnit == null || !targetUnit.isActive) {
                setBarcodeErrorIfCurrent(
                    request,
                    "الوحدة المرتبطة بهذا الباركود غير نشطة أو غير متوفرة حالياً."
                )
                return
            }

            val isBaseTarget = targetUnitId == product.baseUnitId
            val matchingUnitConversions = allConversions.filter {
                it.storeId == request.storeId &&
                    it.productId == product.productId &&
                    it.unitId == targetUnitId
            }

            if (isBaseTarget) {
                val activeBaseMatches = matchingUnitConversions.filter { it.isActive }
                if (matchingUnitConversions.isNotEmpty() && activeBaseMatches.isEmpty()) {
                    setBarcodeErrorIfCurrent(
                        request,
                        "الوحدة الأساسية المرتبطة بهذا الباركود معطّلة لهذا الصنف."
                    )
                    return
                }
                if (activeBaseMatches.size > 1) {
                    setBarcodeErrorIfCurrent(
                        request,
                        "توجد تحويلات متعارضة للوحدة المرتبطة بهذا الباركود."
                    )
                    return
                }
            } else {
                val activeSubMatches = matchingUnitConversions.filter { it.isActive }
                if (activeSubMatches.isEmpty()) {
                    setBarcodeErrorIfCurrent(
                        request,
                        "الوحدة الفرعية المرتبطة بهذا الباركود غير نشطة أو غير مفعّلة لهذا الصنف."
                    )
                    return
                }
                if (activeSubMatches.size > 1) {
                    setBarcodeErrorIfCurrent(
                        request,
                        "توجد تحويلات متعارضة للوحدة الفرعية المرتبطة بهذا الباركود."
                    )
                    return
                }
            }

            val unitOptions = buildUnitOptions(product, allConversions, unitsById)
            val chosenUnit = unitOptions.firstOrNull { it.unitId == targetUnitId }
            if (chosenUnit == null) {
                setBarcodeErrorIfCurrent(request, "لا توجد وحدة بيع نشطة مطابقة للباركود الممسوح.")
                return
            }

            if (!isRequestStillValid(request)) return

            var rejectedInvalidExistingLine = false
            val updated = cartLinesFlow.updateAndGet { current ->
                // L2: إعادة تصفير العلم في بداية كل محاولة CAS داخل updateAndGet
                rejectedInvalidExistingLine = false
                val existingIdx = current.indexOfFirst {
                    it.product.productId == product.productId && it.selectedUnit.unitId == chosenUnit.unitId
                }

                if (existingIdx >= 0) {
                    val existing = current[existingIdx]
                    val existingQty = existing.parsedQty
                    // D3-A: رفض التراكم عند وجود كمية غير صالحة في السطر المطابق دون استبدالها بصمت
                    if (existingQty == null || existing.validationError != null) {
                        rejectedInvalidExistingLine = true
                        current
                    } else {
                        val nextQty = existingQty.add(BigDecimal.ONE)
                        val nextText = nextQty.stripTrailingZeros().toPlainString()
                        current.toMutableList().apply {
                            this[existingIdx] = validateCartLine(
                                existing.copy(qtyInput = nextText)
                            )
                        }
                    }
                } else {
                    current + validateCartLine(
                        PosCartLine(
                            lineKey = "LINE-${uuidProvider().take(8)}",
                            product = product,
                            availableUnits = unitOptions,
                            selectedUnit = chosenUnit,
                            qtyInput = "1",
                            parsedQty = BigDecimal.ONE,
                            validationError = null
                        )
                    )
                }
            }

            if (rejectedInvalidExistingLine) {
                setBarcodeErrorIfCurrent(
                    request,
                    "السطر الحالي للصنف \"${product.name}\" يحتوي على كمية غير صالحة؛ يرجى تصحيحها قبل إعادة المسح."
                )
                return
            }

            // D2-A + M1: تفريغ الحقل ومسح خطأ الباركود فقط إذا لم يتغير إصدار الإدخال وكان الطلب من الحقل
            if (request.clearInputOnSuccess &&
                barcodeInputRevision.compareAndSet(
                    request.capturedInputRevision,
                    request.capturedInputRevision + 1L
                )
            ) {
                barcodeInputFlow.value = ""
                barcodeErrorFlow.value = null
            }
            invalidatePendingSaleAndErrors()
            refreshPreviewForProduct(product.productId, updated)
        } finally {
            synchronized(barcodeQueueLock) {
                if (sessionGeneration.get() == request.capturedGeneration) {
                    isScanningBarcodeFlow.value = false
                }
            }
        }
    }

    private fun addProductInternal(
        storeId: String,
        product: Product,
        preferredUnitId: String?
    ) {
        viewModelScope.launch {
            val capturedScope = latestScopeKey
            val capturedGeneration = sessionGeneration.get()
            val allConversions = try {
                inventoryRepository.getUnitConversions(storeId, product.productId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RecoveryUnverifiedException) {
                return@launch
            }
            val unitsById = latestUnitsById.ifEmpty {
                try {
                    inventoryRepository.getUnits(storeId).associateBy { it.unitId }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: RecoveryUnverifiedException) {
                    return@launch
                }
            }
            if (latestScopeKey != capturedScope ||
                sessionGeneration.get() != capturedGeneration ||
                isMutationFrozen()
            ) return@launch

            val unitOptions = buildUnitOptions(product, allConversions, unitsById)
            val chosenUnit = unitOptions.firstOrNull { it.unitId == preferredUnitId }
                ?: unitOptions.firstOrNull { it.isBaseUnit }
                ?: unitOptions.firstOrNull()
                ?: return@launch

            val updated = cartLinesFlow.updateAndGet { current ->
                val existingIdx = current.indexOfFirst {
                    it.product.productId == product.productId && it.selectedUnit.unitId == chosenUnit.unitId
                }

                if (existingIdx >= 0) {
                    val existing = current[existingIdx]
                    val nextQty = (existing.parsedQty ?: BigDecimal.ZERO).add(BigDecimal.ONE)
                    val nextText = nextQty.stripTrailingZeros().toPlainString()
                    current.toMutableList().apply {
                        this[existingIdx] = validateCartLine(
                            existing.copy(qtyInput = nextText)
                        )
                    }
                } else {
                    current + validateCartLine(
                        PosCartLine(
                            lineKey = "LINE-${uuidProvider().take(8)}",
                            product = product,
                            availableUnits = unitOptions,
                            selectedUnit = chosenUnit,
                            qtyInput = "1",
                            parsedQty = BigDecimal.ONE,
                            validationError = null
                        )
                    )
                }
            }

            invalidatePendingSaleAndErrors()
            refreshPreviewForProduct(product.productId, updated)
        }
    }

    /**
     * يضيف سطراً منفصلاً لنفس الصنف (مثلاً بوحدة أخرى أو للاختبار التجميعي للسطور المكررة).
     */
    fun onAddSeparateCartLine(productId: String, preferredUnitId: String? = null, qtyInput: String = "1") {
        if (isMutationFrozen()) return
        val state = uiState.value
        if (!state.canRecordSales) return
        val storeId = state.storeId ?: return
        val item = state.catalogRows.firstOrNull { it.product.productId == productId } ?: return

        viewModelScope.launch {
            val capturedScope = latestScopeKey
            val capturedGeneration = sessionGeneration.get()
            val allConversions = try {
                inventoryRepository.getUnitConversions(storeId, item.product.productId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RecoveryUnverifiedException) {
                return@launch
            }
            val unitsById = latestUnitsById.ifEmpty {
                try {
                    inventoryRepository.getUnits(storeId).associateBy { it.unitId }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: RecoveryUnverifiedException) {
                    return@launch
                }
            }
            if (latestScopeKey != capturedScope ||
                sessionGeneration.get() != capturedGeneration ||
                isMutationFrozen()
            ) return@launch

            val unitOptions = buildUnitOptions(item.product, allConversions, unitsById)
            val chosenUnit = unitOptions.firstOrNull { it.unitId == preferredUnitId }
                ?: unitOptions.firstOrNull { it.isBaseUnit }
                ?: unitOptions.firstOrNull()
                ?: return@launch

            val newLine = validateCartLine(
                PosCartLine(
                    lineKey = "LINE-${uuidProvider().take(8)}",
                    product = item.product,
                    availableUnits = unitOptions,
                    selectedUnit = chosenUnit,
                    qtyInput = qtyInput,
                    parsedQty = null,
                    validationError = null
                )
            )
            val updated = cartLinesFlow.updateAndGet { it + newLine }
            invalidatePendingSaleAndErrors()
            refreshPreviewForProduct(item.product.productId, updated)
        }
    }

    fun onUpdateLineQty(lineKey: String, newQtyInput: String) {
        if (isMutationFrozen()) return
        val current = cartLinesFlow.value
        val idx = current.indexOfFirst { it.lineKey == lineKey }
        if (idx < 0) return

        val target = current[idx]
        val updatedLine = validateCartLine(target.copy(qtyInput = newQtyInput))
        val updated = current.toMutableList().apply { this[idx] = updatedLine }
        cartLinesFlow.value = updated
        invalidatePendingSaleAndErrors()
        refreshPreviewForProduct(target.product.productId, updated)
    }

    fun onUpdateLineUnit(lineKey: String, newUnitId: String) {
        if (isMutationFrozen()) return
        val current = cartLinesFlow.value
        val idx = current.indexOfFirst { it.lineKey == lineKey }
        if (idx < 0) return

        val target = current[idx]
        val unit = target.availableUnits.firstOrNull { it.unitId == newUnitId } ?: return
        val updatedLine = validateCartLine(target.copy(selectedUnit = unit))
        val updated = current.toMutableList().apply { this[idx] = updatedLine }
        cartLinesFlow.value = updated
        invalidatePendingSaleAndErrors()
        refreshPreviewForProduct(target.product.productId, updated)
    }

    fun onRemoveLine(lineKey: String) {
        if (isMutationFrozen()) return
        val current = cartLinesFlow.value
        val removed = current.firstOrNull { it.lineKey == lineKey } ?: return
        val updated = current.filterNot { it.lineKey == lineKey }
        cartLinesFlow.value = updated
        invalidatePendingSaleAndErrors()
        val stillHasProduct = updated.any { it.product.productId == removed.product.productId }
        if (stillHasProduct) {
            refreshPreviewForProduct(removed.product.productId, updated)
        } else {
            previewJobs.remove(removed.product.productId)?.cancel()
            fefoPreviewFlow.value = fefoPreviewFlow.value - removed.product.productId
        }
    }

    fun onClearCart() {
        if (isMutationFrozen()) return
        cancelAllPreviewJobs()
        cartLinesFlow.value = emptyList()
        fefoPreviewFlow.value = emptyMap()
        saleNotesFlow.value = ""
        invalidatePendingSaleAndErrors()
    }

    fun onDismissError() {
        lastErrorFlow.value = null
    }

    fun onDismissLastPostedSale() {
        lastPostedSaleFlow.value = null
    }

    /**
     * يجمّد حمولة البيع في PendingSalePayload غير قابل للتعديل ويُرحّل حركة SALE_OUT.
     */
    fun submitSale() {
        val state = uiState.value
        if (!state.canSubmitSale) return
        val storeId = state.storeId ?: return
        val warehouseId = state.selectedWarehouseId ?: return
        val actor = state.activeUser ?: return
        if (!submitLock.compareAndSet(false, true)) return

        val capturedScope = PosSessionScopeKey.from(
            storeId = storeId,
            user = actor,
            isRecoveryUnverified = state.isRecoveryUnverified
        )
        val currentLines = cartLinesFlow.value.toList()
        val currentNotes = saleNotesFlow.value.trim()
        val currentFingerprint = computeCartFingerprint(
            storeId = storeId,
            warehouseId = warehouseId,
            sourceCurrency = null,
            notes = currentNotes,
            cartLines = currentLines
        )

        val existingPending = pendingSalePayloadFlow.value
        val frozenPayload = if (
            existingPending != null &&
            existingPending.scopeKey == capturedScope &&
            existingPending.cartFingerprint == currentFingerprint
        ) {
            existingPending
        } else {
            val token = uuidProvider()
            val idempotencyKey = "pos_sale_$token"
            val referenceId = "POS-${token.replace("-", "").take(8).uppercase(Locale.US)}"
            val timestamp = clockMillisProvider()
            val requestLines = currentLines.map { line ->
                val qty = requireNotNull(line.parsedQty)
                StockMovementLineInput(
                    productId = line.product.productId,
                    inputUnitId = line.selectedUnit.unitId,
                    inputQty = WacCalculator.normalizeQty(qty),
                    inputUnitCostInSourceCurrency = null,
                    explicitLineTotalCostInSourceCurrency = null,
                    batchNumber = null,
                    expiryDateEpochDay = null
                )
            }.toList()
            val requestedUnitMap = currentLines.associate { it.product.productId to it.selectedUnit.unitId }
            val frozenRequest = PostStockMovementRequest(
                storeId = storeId,
                warehouseId = warehouseId,
                movementType = StockMovementType.SALE_OUT,
                referenceType = "POS_SALE",
                referenceId = referenceId,
                idempotencyKey = idempotencyKey,
                sourceCurrency = null,
                notes = currentNotes,
                movementTimestamp = timestamp,
                lines = requestLines
            )
            PendingSalePayload(
                scopeKey = capturedScope,
                idempotencyKey = idempotencyKey,
                referenceId = referenceId,
                movementTimestamp = timestamp,
                cartFingerprint = currentFingerprint,
                request = frozenRequest,
                requestedUnitIdByProduct = requestedUnitMap
            )
        }

        pendingSalePayloadFlow.value = frozenPayload
        isSubmittingFlow.value = true
        lastErrorFlow.value = null

        executeFrozenSubmission(
            payload = frozenPayload,
            capturedScope = capturedScope,
            actor = actor,
            stateSnapshot = state,
            cartSnapshot = currentLines
        )
    }

    /**
     * يعيد إرسال الحمولة المجمدة PendingSalePayload حرفياً بنفس الثلاثية (idempotencyKey, referenceId, movementTimestamp).
     */
    fun retryPendingSale() {
        val state = uiState.value
        if (!state.canRetryPendingSale) return
        val actor = state.activeUser ?: return
        val frozenPayload = pendingSalePayloadFlow.value ?: return
        if (!submitLock.compareAndSet(false, true)) return

        val capturedScope = PosSessionScopeKey.from(
            storeId = state.storeId,
            user = actor,
            isRecoveryUnverified = state.isRecoveryUnverified
        )
        if (frozenPayload.scopeKey != capturedScope) {
            pendingSalePayloadFlow.value = null
            submitLock.set(false)
            return
        }

        isSubmittingFlow.value = true
        lastErrorFlow.value = null

        executeFrozenSubmission(
            payload = frozenPayload,
            capturedScope = capturedScope,
            actor = actor,
            stateSnapshot = state,
            cartSnapshot = cartLinesFlow.value.toList()
        )
    }

    private fun executeFrozenSubmission(
        payload: PendingSalePayload,
        capturedScope: PosSessionScopeKey,
        actor: UserAccount,
        stateSnapshot: PosUiState,
        cartSnapshot: List<PosCartLine>
    ) {
        viewModelScope.launch {
            try {
                val result = inventoryRepository.postStockMovement(
                    actor = actor,
                    request = payload.request
                )
                if (latestScopeKey != capturedScope || uiState.value.isRecoveryUnverified) {
                    wipeSessionSensitiveState(resetWarehouse = uiState.value.isRecoveryUnverified)
                    return@launch
                }

                when (result) {
                    is AppResult.Success -> {
                        val summary = buildDispatchSummary(
                            posted = result.data,
                            payload = payload,
                            stateSnapshot = stateSnapshot,
                            cartSnapshot = cartSnapshot,
                            capturedScope = capturedScope
                        )
                        cancelAllPreviewJobs()
                        cartLinesFlow.value = emptyList()
                        fefoPreviewFlow.value = emptyMap()
                        saleNotesFlow.value = ""
                        pendingSalePayloadFlow.value = null
                        lastErrorFlow.value = null
                        lastPostedSaleFlow.value = summary
                        val replaySuffix = if (result.data.wasIdempotentReplay) " (استرداد مطابق بدون تكرار)" else ""
                        feedbackManager.showSuccess(
                            title = "تم ترحيل صرف المبيعات بنجاح$replaySuffix",
                            details = "المرجع: ${result.data.movement.referenceId}"
                        )
                    }

                    is AppResult.Error -> {
                        handleSubmissionError(result)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                isSubmittingFlow.value = false
                submitLock.set(false)
            }
        }
    }

    private fun handleSubmissionError(error: AppResult.Error) {
        when (error.code) {
            AppErrorCode.DATABASE_ERROR,
            AppErrorCode.IO_ERROR,
            AppErrorCode.UNKNOWN -> {
                // الإبقاء على pendingSalePayload مجمداً لإعادة المحاولة الحرفية بنفس الثلاثية
                lastErrorFlow.value = PosUiError(
                    code = error.code,
                    message = error.message,
                    allowsVerbatimRetry = true
                )
            }

            AppErrorCode.INSUFFICIENT_STOCK,
            AppErrorCode.VALIDATION_ERROR,
            AppErrorCode.LEDGER_INTEGRITY_ERROR -> {
                // الإبقاء على الحمولة حتى يغيّر المستخدم السلة مع تحديث المعاينات فوراً
                lastErrorFlow.value = PosUiError(
                    code = error.code,
                    message = error.message,
                    allowsVerbatimRetry = false
                )
                refreshAllCartPreviews()
            }

            AppErrorCode.DUPLICATE_RECORD -> {
                // تصفير فوري لمنع حلقة التعارض اللانهائية
                pendingSalePayloadFlow.value = null
                lastErrorFlow.value = PosUiError(
                    code = error.code,
                    message = "تعارض مفتاح الترحيل (${error.message}). يرجى إعادة تأكيد الصرف بمفتاح جديد.",
                    allowsVerbatimRetry = false
                )
            }

            AppErrorCode.PERMISSION_DENIED -> {
                pendingSalePayloadFlow.value = null
                lastErrorFlow.value = PosUiError(
                    code = error.code,
                    message = error.message,
                    allowsVerbatimRetry = false
                )
            }

            AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED -> {
                wipeSessionSensitiveState(resetWarehouse = true)
                lastErrorFlow.value = PosUiError(
                    code = error.code,
                    message = error.message,
                    allowsVerbatimRetry = false
                )
            }

            else -> {
                pendingSalePayloadFlow.value = null
                lastErrorFlow.value = PosUiError(
                    code = error.code,
                    message = error.message,
                    allowsVerbatimRetry = false
                )
            }
        }
        feedbackManager.showError(title = "تعذر ترحيل صرف المبيعات", details = error.message)
    }

    private fun buildDispatchSummary(
        posted: PostedStockMovementResult,
        payload: PendingSalePayload,
        stateSnapshot: PosUiState,
        cartSnapshot: List<PosCartLine>,
        capturedScope: PosSessionScopeKey
    ): PosSaleDispatchSummary {
        val canViewCost = !capturedScope.isRecoveryUnverified &&
            stateSnapshot.activeUser?.isActive == true &&
            stateSnapshot.activeUser.hasPermission(Permission.VIEW_PRODUCT_COST)

        val productById = cartSnapshot.associate { it.product.productId to it.product } +
            stateSnapshot.catalogRows.associate { it.product.productId to it.product }
        val warehouseName = stateSnapshot.warehouses
            .firstOrNull { it.warehouseId == posted.movement.warehouseId }
            ?.name ?: posted.movement.warehouseId

        val totals = calculateEstimatedTotals(
            cartLines = cartSnapshot,
            storeDefaultTaxRatePercent = stateSnapshot.storeDefaultTaxRatePercent
        )

        // بناء ملخص الصرف حصراً من PostedStockMovementResult.lines كمصدر الحقيقة الوحيد
        val dispatchedLines = posted.lines.map { line ->
            val product = productById[line.productId]
            val baseUnitId = product?.baseUnitId ?: line.inputUnitId
            val inputUnitName = latestUnitsById[line.inputUnitId]?.nameAr ?: line.inputUnitId
            val baseUnitName = latestUnitsById[baseUnitId]?.nameAr ?: baseUnitId
            val requestedUnitId = payload.requestedUnitIdByProduct[line.productId]
            val usedBaseUnitFallback = requestedUnitId != null &&
                requestedUnitId != baseUnitId &&
                line.inputUnitId == baseUnitId

            PosDispatchedLineItem(
                lineId = line.lineId,
                productId = line.productId,
                productName = product?.name ?: line.productId,
                inputQty = line.inputQty,
                inputUnitId = line.inputUnitId,
                inputUnitName = inputUnitName,
                baseQty = line.baseQtyDelta.abs(),
                baseUnitId = baseUnitId,
                baseUnitName = baseUnitName,
                usedBaseUnitFallback = usedBaseUnitFallback,
                batchNumber = line.batchNumber,
                expiryDateEpochDay = line.expiryDateEpochDay,
                lineTotalCostBase = if (canViewCost) line.lineTotalCostBase else null
            )
        }

        return PosSaleDispatchSummary(
            scopeKey = capturedScope,
            movementId = posted.movement.movementId,
            referenceId = posted.movement.referenceId,
            warehouseId = posted.movement.warehouseId,
            warehouseName = warehouseName,
            postedAtEpochMillis = posted.movement.movementTimestamp,
            wasIdempotentReplay = posted.wasIdempotentReplay,
            currency = stateSnapshot.storeCurrency,
            estimatedSubtotal = totals.subtotal,
            estimatedTaxTotal = totals.taxTotal,
            estimatedGrandTotal = totals.grandTotal,
            isOperationalInventorySummaryOnly = true,
            totalCogsBase = if (canViewCost) posted.movement.totalCostValue else null,
            dispatchedLines = dispatchedLines
        )
    }

    private fun refreshAllCartPreviews(overrideWarehouseId: String? = null) {
        val current = cartLinesFlow.value
        val distinctProductIds = current.map { it.product.productId }.distinct()
        distinctProductIds.forEach { productId ->
            refreshPreviewForProduct(productId, current, overrideWarehouseId)
        }
    }

    private fun refreshPreviewForProduct(
        productId: String,
        cartSnapshot: List<PosCartLine>,
        overrideWarehouseId: String? = null
    ) {
        val productLines = cartLinesFlow.value.filter { it.product.productId == productId }
        if (productLines.isEmpty()) {
            previewJobs.remove(productId)?.cancel()
            fefoPreviewFlow.update { it - productId }
            return
        }

        val product = productLines.first().product
        if (!product.trackExpiry) {
            previewJobs.remove(productId)?.cancel()
            fefoPreviewFlow.update { it + (productId to PosFefoPreviewState.NotTracked) }
            return
        }

        val state = uiState.value
        val actor = state.activeUser
        val storeId = state.storeId
        val warehouseId = overrideWarehouseId ?: state.selectedWarehouseId

        // حراسة RBAC مسبقة: يُمنع استدعاء planFefoAllocation للأدوار التي تفتقر RECORD_SALES || MANAGE_INVENTORY
        if (!state.canPlanFefoDispatch || actor == null || storeId == null || warehouseId == null) {
            previewJobs.remove(productId)?.cancel()
            fefoPreviewFlow.update { it - productId }
            return
        }

        val invalidLine = productLines.firstOrNull {
            it.validationError != null || it.parsedQty == null || it.parsedQty <= BigDecimal.ZERO
        }
        if (invalidLine != null) {
            previewJobs.remove(productId)?.cancel()
            fefoPreviewFlow.update {
                it + (
                    productId to PosFefoPreviewState.ValidationIssue(
                        invalidLine.validationError ?: "الكمية المدخلة غير صالحة"
                    )
                )
            }
            return
        }

        // تجميع السطور المكررة لنفس الصنف بالوحدة الأساسية قبل استدعاء planFefoAllocation
        val totalRequestedBaseQty = productLines.fold(BigDecimal.ZERO) { acc, line ->
            val baseQty = WacCalculator.convertInputToBaseQty(
                inputQty = requireNotNull(line.parsedQty),
                factorToBase = line.selectedUnit.factorToBase
            )
            acc.add(baseQty)
        }.let { WacCalculator.normalizeQty(it) }

        val capturedScope = latestScopeKey
        val todayEpochDay = currentEpochDayProvider()

        previewJobs.remove(productId)?.cancel()
        // Fail-Closed: وضع Loading يمنع canSubmitSale حتى تكتمل المعاينة بـ Ready
        fefoPreviewFlow.update { it + (productId to PosFefoPreviewState.Loading) }

        previewJobs[productId] = viewModelScope.launch {
            try {
                val res = inventoryRepository.planFefoAllocation(
                    actor = actor,
                    storeId = storeId,
                    warehouseId = warehouseId,
                    productId = productId,
                    requestedQty = totalRequestedBaseQty,
                    todayEpochDay = todayEpochDay
                )

                if (latestScopeKey != capturedScope || uiState.value.isRecoveryUnverified) return@launch
                if (cartLinesFlow.value.none { it.product.productId == productId }) return@launch

                val mappedState = when (res) {
                    is AppResult.Success -> mapAllocatorResult(res.data, totalRequestedBaseQty)
                    is AppResult.Error -> when (res.code) {
                        AppErrorCode.LEDGER_INTEGRITY_ERROR -> PosFefoPreviewState.IntegrityWarning(res.message)
                        AppErrorCode.INSUFFICIENT_STOCK -> PosFefoPreviewState.Insufficient(
                            requestedBaseQty = totalRequestedBaseQty,
                            availableValidBaseQty = WacCalculator.ZERO_QTY,
                            message = res.message
                        )
                        AppErrorCode.VALIDATION_ERROR -> PosFefoPreviewState.ValidationIssue(res.message)
                        else -> PosFefoPreviewState.Error(res.code, res.message)
                    }
                }
                fefoPreviewFlow.update { it + (productId to mappedState) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    private fun mapAllocatorResult(
        result: FefoAllocator.Result,
        requestedBaseQty: BigDecimal
    ): PosFefoPreviewState = when (result) {
        is FefoAllocator.Result.Allocated -> PosFefoPreviewState.Ready(
            requestedBaseQty = requestedBaseQty,
            allocations = result.allocations,
            isEstimativeOnly = true
        )

        is FefoAllocator.Result.Insufficient -> PosFefoPreviewState.Insufficient(
            requestedBaseQty = result.requested,
            availableValidBaseQty = result.available,
            message = "المخزون الصالح المتاح (${result.available.stripTrailingZeros().toPlainString()}) أقل من المطلوب (${result.requested.stripTrailingZeros().toPlainString()})."
        )

        is FefoAllocator.Result.InvalidQty -> PosFefoPreviewState.ValidationIssue(
            "الكمية المطلوبة بعد التطبيع غير صالحة."
        )

        is FefoAllocator.Result.DuplicateBatchId -> PosFefoPreviewState.IntegrityWarning(
            "تحذير سلامة بيانات: تكرار معرفات الدفعات (${result.duplicateBatchIds.joinToString(", ")})."
        )

        is FefoAllocator.Result.InvalidBatchQuantityPrecision -> PosFefoPreviewState.IntegrityWarning(
            "تحذير سلامة بيانات: رصيد دفعة بدقة غير مطابقة (${result.invalidBatchIds.joinToString(", ")})."
        )
    }

    private fun buildUnitOptions(
        product: Product,
        conversions: List<com.example.domain.model.ProductUnitConversion>,
        unitsById: Map<String, UnitOfMeasure> = latestUnitsById
    ): List<PosUnitOption> {
        val activeConversions = conversions.filter { conv ->
            conv.isActive && unitsById[conv.unitId]?.isActive == true
        }
        val mapped = activeConversions.map { conv ->
            val uom = unitsById[conv.unitId]
            PosUnitOption(
                unitId = conv.unitId,
                unitName = uom?.nameAr ?: conv.unitId,
                factorToBase = conv.factorToBase,
                salePrice = conv.salePrice,
                isBaseUnit = conv.isBaseUnit || conv.unitId == product.baseUnitId,
                allowFractionalQty = product.allowFractionalQty || (uom?.allowFractionalQty == true)
            )
        }
        val hasBaseOption = mapped.any { it.unitId == product.baseUnitId }
        val baseConversionExplicitlyDisabled = conversions.any {
            (it.isBaseUnit || it.unitId == product.baseUnitId) && !it.isActive
        }
        if (hasBaseOption || baseConversionExplicitlyDisabled) {
            return mapped
        }
        val baseUom = unitsById[product.baseUnitId]
        if (baseUom == null || !baseUom.isActive) {
            return mapped
        }
        val baseOption = PosUnitOption(
            unitId = product.baseUnitId,
            unitName = baseUom.nameAr,
            factorToBase = BigDecimal.ONE,
            salePrice = product.defaultSalePrice,
            isBaseUnit = true,
            allowFractionalQty = product.allowFractionalQty || baseUom.allowFractionalQty
        )
        return listOf(baseOption) + mapped
    }

    private fun validateCartLine(line: PosCartLine): PosCartLine {
        val raw = Money.normalizeDigits(line.qtyInput).replace("٫", ".").trim()
        if (raw.isEmpty()) {
            return line.copy(parsedQty = null, validationError = "أدخل كمية صالحة")
        }
        val parsed = runCatching { BigDecimal(raw) }.getOrNull()
            ?: return line.copy(parsedQty = null, validationError = "صيغة الكمية غير صحيحة")

        if (parsed <= BigDecimal.ZERO) {
            return line.copy(parsedQty = null, validationError = "الكمية يجب أن تكون أكبر من صفر")
        }
        val normalized = WacCalculator.normalizeQty(parsed)
        if (parsed.compareTo(normalized) != 0) {
            return line.copy(
                parsedQty = null,
                validationError = "الحد الأقصى للكسور هو 4 خانات عشرية"
            )
        }
        if (!line.selectedUnit.allowFractionalQty && parsed.stripTrailingZeros().scale() > 0) {
            return line.copy(
                parsedQty = null,
                validationError = "هذا الصنف لا يقبل كميات كسرية"
            )
        }
        return line.copy(parsedQty = parsed, validationError = null)
    }

    private fun isMutationFrozen(): Boolean =
        submitLock.get() || isSubmittingFlow.value || uiState.value.isRecoveryUnverified || isRecoveryUnverifiedFlow.value

    private fun invalidatePendingSaleAndErrors() {
        val existing = pendingSalePayloadFlow.value
        if (existing != null) {
            val state = uiState.value
            val storeId = state.storeId
            val warehouseId = selectedWarehouseIdFlow.value ?: state.selectedWarehouseId
            val newFingerprint = if (storeId != null && warehouseId != null) {
                computeCartFingerprint(
                    storeId = storeId,
                    warehouseId = warehouseId,
                    sourceCurrency = null,
                    notes = saleNotesFlow.value.trim(),
                    cartLines = cartLinesFlow.value
                )
            } else {
                ""
            }
            if (existing.cartFingerprint != newFingerprint) {
                pendingSalePayloadFlow.value = null
            }
        }
        lastErrorFlow.value = null
    }

    private fun cancelAllPreviewJobs() {
        previewJobs.values.forEach { it.cancel() }
        previewJobs.clear()
    }

    private fun synchronizeSessionScope(newScope: PosSessionScopeKey) {
        val resetWarehouse: Boolean? = synchronized(barcodeQueueLock) {
            val previous = latestScopeKey
            if (previous == newScope) {
                null
            } else {
                latestScopeKey = newScope
                resetBarcodeQueueAndStateLocked()
                newScope.isRecoveryUnverified || previous.storeId != newScope.storeId
            }
        }
        if (resetWarehouse != null) {
            wipeRemainingSessionSensitiveState(resetWarehouse = resetWarehouse)
        }
    }

    private fun resetBarcodeQueueAndStateLocked() {
        sessionGeneration.incrementAndGet()
        barcodeInputRevision.incrementAndGet()
        val oldChannel = barcodeChannel
        barcodeProcessorJob?.cancel()
        barcodeProcessorJob = null
        oldChannel.close()
        while (oldChannel.tryReceive().isSuccess) {
            // تفريغ جميع الطلبات المعلقة من الجلسة السابقة بأمان
        }
        barcodeChannel = Channel(capacity = BARCODE_QUEUE_CAPACITY)
        barcodeInputFlow.value = ""
        barcodeErrorFlow.value = null
        isScanningBarcodeFlow.value = false
    }

    private fun resetBarcodeQueueAndState() {
        synchronized(barcodeQueueLock) {
            resetBarcodeQueueAndStateLocked()
        }
    }

    private fun wipeRemainingSessionSensitiveState(resetWarehouse: Boolean) {
        cancelAllPreviewJobs()
        cartLinesFlow.value = emptyList()
        fefoPreviewFlow.value = emptyMap()
        saleNotesFlow.value = ""
        pendingSalePayloadFlow.value = null
        lastPostedSaleFlow.value = null
        lastErrorFlow.value = null
        if (resetWarehouse) {
            selectedWarehouseIdFlow.value = null
        }
    }

    private fun wipeSessionSensitiveState(resetWarehouse: Boolean) {
        resetBarcodeQueueAndState()
        wipeRemainingSessionSensitiveState(resetWarehouse = resetWarehouse)
    }

    private data class EstimatedTotals(
        val subtotal: Money,
        val taxTotal: Money,
        val grandTotal: Money
    )

    private fun calculateEstimatedTotals(
        cartLines: List<PosCartLine>,
        storeDefaultTaxRatePercent: BigDecimal
    ): EstimatedTotals {
        var subtotal = Money.ZERO
        var taxTotal = Money.ZERO
        for (line in cartLines) {
            val qty = line.parsedQty ?: continue
            if (qty <= BigDecimal.ZERO) continue
            val lineSub = Money.of(line.selectedUnit.salePrice).multiply(qty)
            val taxRate = line.product.taxRatePercent ?: storeDefaultTaxRatePercent
            val lineTax = if (taxRate > BigDecimal.ZERO) lineSub.percentage(taxRate) else Money.ZERO
            subtotal += lineSub
            taxTotal += lineTax
        }
        return EstimatedTotals(
            subtotal = subtotal,
            taxTotal = taxTotal,
            grandTotal = subtotal + taxTotal
        )
    }
}
