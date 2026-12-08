package com.example.ui.screens.inventory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.result.AppResult
import com.example.domain.inventory.WacCalculator
import com.example.domain.model.AppSettings
import com.example.domain.model.Currency
import com.example.domain.model.OperationalStockBalance
import com.example.domain.model.Permission
import com.example.domain.model.Product
import com.example.domain.model.ProductBatch
import com.example.domain.model.ProductBatchConsistencyReport
import com.example.domain.model.RolePermissionMatrix
import com.example.domain.model.StockBalance
import com.example.domain.model.Store
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.model.Warehouse
import com.example.domain.repository.InventoryRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UserRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.math.BigDecimal

enum class InventoryFilter(val arabicTitle: String) {
    ALL("الكل"),
    LOW_STOCK("نقص المخزون"),
    TRACK_EXPIRY("متتبع للصلاحية")
}

/**
 * مفتاح نطاق الجلسة الشامل لحراسة تبديل المستخدم أو المتجر أو الدور أو التفعيل أو حاجز التعافي.
 */
data class InventorySessionScopeKey(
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
        ): InventorySessionScopeKey {
            val active = user?.isActive == true
            val effective = if (active && !isRecoveryUnverified) {
                RolePermissionMatrix.permissionsFor(user.role)
            } else {
                emptySet()
            }
            return InventorySessionScopeKey(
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

data class InventoryStockRow(
    val product: Product,
    val baseUnitName: String,
    val qtyOnHand: BigDecimal,
    /** تكون null قطعيّاً عند عدم امتلاك صلاحية VIEW_PRODUCT_COST أو أثناء isRecoveryUnverified */
    val weightedAverageCost: BigDecimal?,
    /** تكون null قطعيّاً عند عدم امتلاك صلاحية VIEW_PRODUCT_COST أو أثناء isRecoveryUnverified */
    val totalStockValue: BigDecimal?,
    val isLowStock: Boolean
)

data class InventoryProductBatchDetailState(
    val scopeKey: InventorySessionScopeKey,
    val product: Product,
    val warehouseId: String,
    val warehouseName: String,
    val baseUnitName: String,
    val todayEpochDay: Long,
    val isLoading: Boolean = false,
    val canReadValidBatches: Boolean = false,
    val canAuditBatches: Boolean = false,
    val validBatches: List<ProductBatch> = emptyList(),
    val expiredBatches: List<ProductBatch> = emptyList(),
    val consistencyReport: ProductBatchConsistencyReport? = null,
    val errorMessage: String? = null
)

data class InventoryUiState(
    val storeId: String? = null,
    val storeName: String = "",
    val storeCurrency: Currency = Currency.SAR,
    val activeUser: UserAccount? = null,
    val lowStockAlertThreshold: Int = 5,
    val expiryAlertDaysBefore: Int = 14,
    val isRecoveryUnverified: Boolean = false,
    val warehouses: List<Warehouse> = emptyList(),
    val selectedWarehouseId: String? = null,
    val searchQuery: String = "",
    val activeFilter: InventoryFilter = InventoryFilter.ALL,
    val rows: List<InventoryStockRow> = emptyList(),
    val totalProductCount: Int = 0,
    val lowStockCount: Int = 0,
    val trackedExpiryCount: Int = 0,
    /** يُحسب فقط عندما canViewProductCost == true؛ وإلا null دائماً */
    val totalInventoryCostValue: BigDecimal? = null,
    val selectedProductDetail: InventoryProductBatchDetailState? = null,
    val lastError: String? = null,
    val isLoading: Boolean = true
) {
    val canViewProductCost: Boolean
        get() = !isRecoveryUnverified &&
            activeUser?.isActive == true &&
            activeUser.hasPermission(Permission.VIEW_PRODUCT_COST)

    val canReadValidBatches: Boolean
        get() = !isRecoveryUnverified &&
            activeUser?.isActive == true &&
            (activeUser.hasPermission(Permission.MANAGE_INVENTORY) ||
                activeUser.hasPermission(Permission.RECORD_SALES) ||
                activeUser.hasPermission(Permission.VIEW_PRODUCT_COST))

    val canAuditBatches: Boolean
        get() = !isRecoveryUnverified &&
            activeUser?.isActive == true &&
            (activeUser.hasPermission(Permission.MANAGE_INVENTORY) ||
                activeUser.hasPermission(Permission.VIEW_PRODUCT_COST))
}

private data class SessionContext(
    val store: Store?,
    val activeUser: UserAccount?,
    val settings: AppSettings?,
    val scopeKey: InventorySessionScopeKey
)

private data class BalanceProjection(
    val productId: String,
    val qtyOnHand: BigDecimal,
    val avgUnitCost: BigDecimal?,
    val totalCostValue: BigDecimal?
)

@OptIn(ExperimentalCoroutinesApi::class)
class InventoryViewModel(
    storeRepository: StoreRepository,
    userRepository: UserRepository,
    settingsRepository: SettingsRepository,
    private val inventoryRepository: InventoryRepository,
    isRecoveryUnverifiedFlow: StateFlow<Boolean>,
    private val currentEpochDayProvider: () -> Long
) : ViewModel() {

    private val selectedWarehouseIdFlow = MutableStateFlow<String?>(null)
    private val searchQueryFlow = MutableStateFlow("")
    private val activeFilterFlow = MutableStateFlow(InventoryFilter.ALL)
    private val selectedProductDetailFlow = MutableStateFlow<InventoryProductBatchDetailState?>(null)
    private val lastErrorFlow = MutableStateFlow<String?>(null)

    private var detailLoadJob: Job? = null

    @Volatile
    private var latestScopeKey: InventorySessionScopeKey = InventorySessionScopeKey.from(
        storeId = null,
        user = null,
        isRecoveryUnverified = isRecoveryUnverifiedFlow.value
    )

    private val sessionContextFlow: Flow<SessionContext> = isRecoveryUnverifiedFlow
        .flatMapLatest { unverified ->
            if (unverified) {
                flowOf(
                    SessionContext(
                        store = null,
                        activeUser = null,
                        settings = null,
                        scopeKey = InventorySessionScopeKey.from(null, null, true)
                    )
                )
            } else {
                storeRepository.observeActiveStore().flatMapLatest { store ->
                    if (store == null) {
                        flowOf(
                            SessionContext(
                                store = null,
                                activeUser = null,
                                settings = null,
                                scopeKey = InventorySessionScopeKey.from(null, null, false)
                            )
                        )
                    } else {
                        combine(
                            userRepository.observeActiveUser(store.storeId),
                            settingsRepository.observeSettings(store.storeId)
                        ) { user, settings ->
                            SessionContext(
                                store = store,
                                activeUser = user,
                                settings = settings,
                                scopeKey = InventorySessionScopeKey.from(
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

    init {
        viewModelScope.launch {
            sessionContextFlow
                .map { it.scopeKey }
                .distinctUntilChanged()
                .collect { newScope ->
                    val previous = latestScopeKey
                    latestScopeKey = newScope
                    if (previous != newScope) {
                        detailLoadJob?.cancel()
                        detailLoadJob = null
                        selectedProductDetailFlow.value = null
                        lastErrorFlow.value = null
                        if (newScope.isRecoveryUnverified || previous.storeId != newScope.storeId) {
                            selectedWarehouseIdFlow.value = null
                        }
                    }
                }
        }
    }

    val uiState: StateFlow<InventoryUiState> = sessionContextFlow
        .flatMapLatest { ctx ->
            val scopeKey = ctx.scopeKey
            val store = ctx.store
            val user = ctx.activeUser
            if (scopeKey.isRecoveryUnverified || store == null) {
                flowOf(
                    InventoryUiState(
                        storeId = null,
                        storeName = "",
                        storeCurrency = Currency.SAR,
                        activeUser = null,
                        isRecoveryUnverified = scopeKey.isRecoveryUnverified,
                        rows = emptyList(),
                        totalInventoryCostValue = null,
                        selectedProductDetail = null,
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
                    val activeWarehouses = warehouses.filter { it.isActive }
                    val resolvedWarehouse = activeWarehouses.firstOrNull { it.warehouseId == preferredWarehouseId }
                        ?: activeWarehouses.firstOrNull { it.isDefault }
                        ?: activeWarehouses.firstOrNull()
                    Quadruple(activeWarehouses, products, units, resolvedWarehouse)
                }.flatMapLatest { (warehouses, products, units, resolvedWarehouse) ->
                    val canViewCost = !scopeKey.isRecoveryUnverified &&
                        user?.isActive == true &&
                        user.hasPermission(Permission.VIEW_PRODUCT_COST)

                    val balancesFlow: Flow<List<BalanceProjection>> =
                        if (resolvedWarehouse == null || user == null || !user.isActive || scopeKey.isRecoveryUnverified) {
                            flowOf(emptyList())
                        } else if (canViewCost) {
                            inventoryRepository.observeBalancesForWarehouse(
                                actor = user,
                                storeId = store.storeId,
                                warehouseId = resolvedWarehouse.warehouseId
                            ).map { list: List<StockBalance> ->
                                list.map { b ->
                                    BalanceProjection(
                                        productId = b.productId,
                                        qtyOnHand = b.qtyOnHand,
                                        avgUnitCost = b.avgUnitCost,
                                        totalCostValue = b.totalCostValue
                                    )
                                }
                            }
                        } else {
                            inventoryRepository.observeOperationalBalancesForWarehouse(
                                actor = user,
                                storeId = store.storeId,
                                warehouseId = resolvedWarehouse.warehouseId
                            ).map { list: List<OperationalStockBalance> ->
                                list.map { b ->
                                    BalanceProjection(
                                        productId = b.productId,
                                        qtyOnHand = b.qtyOnHand,
                                        avgUnitCost = null,
                                        totalCostValue = null
                                    )
                                }
                            }
                        }

                    combine(
                        balancesFlow,
                        searchQueryFlow,
                        activeFilterFlow,
                        selectedProductDetailFlow,
                        lastErrorFlow
                    ) { balances, query, filter, rawDetail, error ->
                        val unitMap: Map<String, UnitOfMeasure> = units.associateBy { it.unitId }
                        val balanceMap = balances.associateBy { it.productId }
                        val lowStockLimit = ctx.settings?.lowStockAlertThreshold ?: 5
                        val expiryAlertDays = ctx.settings?.expiryAlertDaysBefore ?: 14
                        val defaultThresholdQty = BigDecimal.valueOf(lowStockLimit.toLong())

                        val allRows = products.map { product ->
                            val bal = balanceMap[product.productId]
                            val qty = bal?.qtyOnHand ?: WacCalculator.ZERO_QTY
                            val effectiveThreshold = if (product.minStockLevel > BigDecimal.ZERO) {
                                product.minStockLevel
                            } else {
                                defaultThresholdQty
                            }
                            val isLow = qty <= effectiveThreshold
                            InventoryStockRow(
                                product = product,
                                baseUnitName = unitMap[product.baseUnitId]?.nameAr ?: product.baseUnitId,
                                qtyOnHand = qty,
                                weightedAverageCost = if (canViewCost) bal?.avgUnitCost ?: WacCalculator.ZERO_WAC else null,
                                totalStockValue = if (canViewCost) bal?.totalCostValue ?: WacCalculator.ZERO_VALUE else null,
                                isLowStock = isLow
                            )
                        }

                        val trimmedQuery = query.trim()
                        val filteredRows = allRows.filter { row ->
                            val matchesSearch = trimmedQuery.isEmpty() ||
                                row.product.name.contains(trimmedQuery, ignoreCase = true) ||
                                row.product.sku.contains(trimmedQuery, ignoreCase = true)
                            val matchesFilter = when (filter) {
                                InventoryFilter.ALL -> true
                                InventoryFilter.LOW_STOCK -> row.isLowStock
                                InventoryFilter.TRACK_EXPIRY -> row.product.trackExpiry
                            }
                            matchesSearch && matchesFilter
                        }

                        val totalCostValue: BigDecimal? = if (canViewCost) {
                            allRows.fold(WacCalculator.ZERO_VALUE) { acc, row ->
                                acc.add(row.totalStockValue ?: WacCalculator.ZERO_VALUE)
                            }.let { WacCalculator.normalizeValue(it) }
                        } else {
                            null
                        }

                        // عزل صارم يمنع تسرب أي بطاقة تفاصيل من جلسة سابقة أو مستودع سابق
                        val scopedDetail = rawDetail?.takeIf {
                            it.scopeKey == scopeKey &&
                                it.warehouseId == resolvedWarehouse?.warehouseId
                        }

                        InventoryUiState(
                            storeId = store.storeId,
                            storeName = store.name,
                            storeCurrency = store.currency,
                            activeUser = user,
                            lowStockAlertThreshold = lowStockLimit,
                            expiryAlertDaysBefore = expiryAlertDays,
                            isRecoveryUnverified = false,
                            warehouses = warehouses,
                            selectedWarehouseId = resolvedWarehouse?.warehouseId,
                            searchQuery = query,
                            activeFilter = filter,
                            rows = filteredRows,
                            totalProductCount = allRows.size,
                            lowStockCount = allRows.count { it.isLowStock },
                            trackedExpiryCount = allRows.count { it.product.trackExpiry },
                            totalInventoryCostValue = totalCostValue,
                            selectedProductDetail = scopedDetail,
                            lastError = error,
                            isLoading = false
                        )
                    }
                }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = InventoryUiState(
                isRecoveryUnverified = isRecoveryUnverifiedFlow.value,
                isLoading = !isRecoveryUnverifiedFlow.value
            )
        )

    fun onSearchQueryChange(query: String) {
        searchQueryFlow.value = query
    }

    fun onFilterChange(filter: InventoryFilter) {
        activeFilterFlow.value = filter
    }

    fun onSelectWarehouse(warehouseId: String) {
        if (uiState.value.isRecoveryUnverified) return
        if (selectedWarehouseIdFlow.value != warehouseId) {
            detailLoadJob?.cancel()
            detailLoadJob = null
            selectedProductDetailFlow.value = null
            selectedWarehouseIdFlow.value = warehouseId
        }
    }

    fun onDismissProductDetail() {
        detailLoadJob?.cancel()
        detailLoadJob = null
        selectedProductDetailFlow.value = null
    }

    fun onSelectProduct(productId: String) {
        val state = uiState.value
        val actor = state.activeUser
        val storeId = state.storeId
        val warehouseId = state.selectedWarehouseId
        if (state.isRecoveryUnverified || actor == null || !actor.isActive || storeId == null || warehouseId == null) {
            return
        }
        val row = state.rows.firstOrNull { it.product.productId == productId } ?: return
        val warehouseName = state.warehouses.firstOrNull { it.warehouseId == warehouseId }?.name ?: warehouseId
        val capturedScope = InventorySessionScopeKey.from(
            storeId = storeId,
            user = actor,
            isRecoveryUnverified = state.isRecoveryUnverified
        )
        val todayEpochDay = currentEpochDayProvider()
        val canReadValid = state.canReadValidBatches
        val canAudit = state.canAuditBatches

        detailLoadJob?.cancel()

        // لغير المخولين بقراءة الدفعات (مثل VIEWER): لا يُستدعى أي endpoint من U3 لتفادي أي سجل PERMISSION_DENIED
        if (!canReadValid) {
            selectedProductDetailFlow.value = InventoryProductBatchDetailState(
                scopeKey = capturedScope,
                product = row.product,
                warehouseId = warehouseId,
                warehouseName = warehouseName,
                baseUnitName = row.baseUnitName,
                todayEpochDay = todayEpochDay,
                isLoading = false,
                canReadValidBatches = false,
                canAuditBatches = false
            )
            return
        }

        selectedProductDetailFlow.value = InventoryProductBatchDetailState(
            scopeKey = capturedScope,
            product = row.product,
            warehouseId = warehouseId,
            warehouseName = warehouseName,
            baseUnitName = row.baseUnitName,
            todayEpochDay = todayEpochDay,
            isLoading = true,
            canReadValidBatches = true,
            canAuditBatches = canAudit
        )

        detailLoadJob = viewModelScope.launch {
            try {
                var errorMessage: String? = null
                val validBatches = when (
                    val res = inventoryRepository.getValidBatchesForProductFefo(
                        actor = actor,
                        storeId = storeId,
                        warehouseId = warehouseId,
                        productId = productId,
                        todayEpochDay = todayEpochDay
                    )
                ) {
                    is AppResult.Success -> res.data
                    is AppResult.Error -> {
                        errorMessage = res.message
                        emptyList()
                    }
                }

                val expiredBatches = if (canAudit) {
                    when (
                        val res = inventoryRepository.getExpiredBatchesForProduct(
                            actor = actor,
                            storeId = storeId,
                            warehouseId = warehouseId,
                            productId = productId,
                            todayEpochDay = todayEpochDay
                        )
                    ) {
                        is AppResult.Success -> res.data
                        is AppResult.Error -> {
                            if (errorMessage == null) errorMessage = res.message
                            emptyList()
                        }
                    }
                } else {
                    emptyList()
                }

                val consistencyReport = if (canAudit) {
                    when (
                        val res = inventoryRepository.checkProductBatchConsistency(
                            actor = actor,
                            storeId = storeId,
                            warehouseId = warehouseId,
                            productId = productId,
                            todayEpochDay = todayEpochDay
                        )
                    ) {
                        is AppResult.Success -> res.data
                        is AppResult.Error -> {
                            if (errorMessage == null) errorMessage = res.message
                            null
                        }
                    }
                } else {
                    null
                }

                if (latestScopeKey != capturedScope || uiState.value.isRecoveryUnverified) {
                    selectedProductDetailFlow.value = null
                    return@launch
                }

                selectedProductDetailFlow.value = InventoryProductBatchDetailState(
                    scopeKey = capturedScope,
                    product = row.product,
                    warehouseId = warehouseId,
                    warehouseName = warehouseName,
                    baseUnitName = row.baseUnitName,
                    todayEpochDay = todayEpochDay,
                    isLoading = false,
                    canReadValidBatches = true,
                    canAuditBatches = canAudit,
                    validBatches = validBatches,
                    expiredBatches = expiredBatches,
                    consistencyReport = consistencyReport,
                    errorMessage = errorMessage
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    private data class Quadruple<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D
    )
}
