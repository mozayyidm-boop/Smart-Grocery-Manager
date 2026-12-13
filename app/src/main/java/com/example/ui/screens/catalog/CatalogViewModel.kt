package com.example.ui.screens.catalog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.feedback.FeedbackManager
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.domain.model.Product
import com.example.domain.model.ProductBarcode
import com.example.domain.model.ProductCategory
import com.example.domain.model.ProductUnitConversion
import com.example.domain.model.Store
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.UserAccount
import com.example.domain.repository.AddBarcodeRequest
import com.example.domain.repository.AddUnitConversionRequest
import com.example.domain.repository.CatalogSessionScopeKey
import com.example.domain.repository.CreateCategoryRequest
import com.example.domain.repository.CreateProductRequest
import com.example.domain.repository.CreateUnitRequest
import com.example.domain.repository.ProductCatalogLockInfo
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UpdateCategoryRequest
import com.example.domain.repository.UpdateProductRequest
import com.example.domain.repository.UpdateUnitConversionRequest
import com.example.domain.repository.UpdateUnitRequest
import com.example.domain.repository.UserRepository
import com.example.domain.usecase.ManageCatalogUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private data class CatalogSessionContext(
    val store: Store?,
    val activeUser: UserAccount?,
    val scopeKey: CatalogSessionScopeKey
)

private data class ScopedProductSelection(
    val scopeKey: CatalogSessionScopeKey,
    val productId: String
)

private data class ScopedLockInfoState(
    val scopeKey: CatalogSessionScopeKey,
    val productId: String,
    val isLoading: Boolean,
    val lockInfo: ProductCatalogLockInfo? = null,
    val errorMessage: String? = null
)

private data class CatalogDataBundle(
    val products: List<Product>,
    val categories: List<ProductCategory>,
    val units: List<UnitOfMeasure>
)

private data class CatalogFilterBundle(
    val tab: CatalogTab,
    val searchQuery: String,
    val archiveFilter: ProductArchiveFilter,
    val categoryFilterId: String?
)

private data class CatalogOverlayBundle(
    val activeDialog: CatalogDialogState?,
    val isSubmitting: Boolean,
    val inlineError: CatalogScopedMessage?
)

private data class CatalogDetailInputs(
    val productId: String,
    val conversions: List<ProductUnitConversion>,
    val barcodes: List<ProductBarcode>,
    val lockState: ScopedLockInfoState?
)

/**
 * ViewModel مستقل ومحصّن لإدارة دليل الأصناف والتصنيفات ووحدات القياس وتحويلاتها والباركود (Phase 7.2-U7-B1).
 *
 * الضمانات الإلزامية:
 * 1. ارتباط حصري بـ [ManageCatalogUseCase] و[CatalogSessionScopeKey] دون أي اعتماد على طبقة التكاليف أو القاعدة مباشرةً.
 * 2. عدم بدء أي اشتراك في تدفقات القراءة إلا عند `scopeKey.canReadCatalog == true` وإلغاؤها فوراً عبر `flatMapLatest`.
 * 3. حارس تبديل الجلسة والنتائج المتأخرة بأربع طبقات صريحة (مقارنة النطاق، الحجب المتزامن، إلغاء المهام، تصفير الحوارات والمسودات).
 * 4. حماية النقر المزدوج بـ `submitLock` داخل `try/finally` مزدوج لمنع تسرب القفل في أي مسار.
 * 5. تطبيق قرار D3-A المبسّط وقرار E5 وقراءة الباركود الأساسي الآمنة عبر `firstOrNull`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CatalogViewModel(
    storeRepository: StoreRepository,
    userRepository: UserRepository,
    private val manageCatalogUseCase: ManageCatalogUseCase,
    private val feedbackManager: FeedbackManager
) : ViewModel() {

    private val selectedTabFlow = MutableStateFlow(CatalogTab.PRODUCTS)
    private val searchQueryFlow = MutableStateFlow("")
    private val archiveFilterFlow = MutableStateFlow(ProductArchiveFilter.ACTIVE_ONLY)
    private val selectedCategoryFilterIdFlow = MutableStateFlow<String?>(null)
    private val selectedProductSelectionFlow = MutableStateFlow<ScopedProductSelection?>(null)
    private val lockInfoStateFlow = MutableStateFlow<ScopedLockInfoState?>(null)
    private val activeDialogFlow = MutableStateFlow<CatalogDialogState?>(null)
    private val isSubmittingFlow = MutableStateFlow(false)
    private val inlineErrorFlow = MutableStateFlow<CatalogScopedMessage?>(null)

    private val submitLock = AtomicBoolean(false)
    private val activeSubmissionId = AtomicLong(0L)
    private val nextSubmissionSeq = AtomicLong(0L)
    private var lockInfoJob: Job? = null
    private var mutationJob: Job? = null

    private val initialScopeKey = CatalogSessionScopeKey.from(
        storeId = null,
        user = null,
        isRecoveryUnverified = manageCatalogUseCase.isRecoveryUnverified.value
    )
    private val lastHandledScopeKey = AtomicReference(initialScopeKey)

    private val _uiState = MutableStateFlow(
        CatalogUiState(
            scopeKey = initialScopeKey,
            storeCurrency = null,
            isRecoveryUnverified = initialScopeKey.isRecoveryUnverified,
            isLoading = !initialScopeKey.isRecoveryUnverified
        )
    )

    /**
     * حالة واجهة محجوبة فورياً ومتزامناً ضد أي تغيّر في [CatalogSessionScopeKey]
     * قبل وصول أول انبعاث من استعلامات Room التابعة للجلسة الجديدة (إصلاح H1).
     */
    val uiState: StateFlow<CatalogUiState> = _uiState.asStateFlow()

    private val sessionContextState: StateFlow<CatalogSessionContext> =
        manageCatalogUseCase.isRecoveryUnverified
            .flatMapLatest { unverified ->
                if (unverified) {
                    flowOf(
                        CatalogSessionContext(
                            store = null,
                            activeUser = null,
                            scopeKey = CatalogSessionScopeKey.from(null, null, isRecoveryUnverified = true)
                        )
                    )
                } else {
                    storeRepository.observeActiveStore().flatMapLatest { store ->
                        if (store == null) {
                            flowOf(
                                CatalogSessionContext(
                                    store = null,
                                    activeUser = null,
                                    scopeKey = CatalogSessionScopeKey.from(null, null, isRecoveryUnverified = false)
                                )
                            )
                        } else {
                            userRepository.observeActiveUser(store.storeId).map { user ->
                                CatalogSessionContext(
                                    store = store,
                                    activeUser = user,
                                    scopeKey = CatalogSessionScopeKey.from(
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
            .onEach { nextCtx -> onSessionContextChanged(nextCtx) }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = CatalogSessionContext(
                    store = null,
                    activeUser = null,
                    scopeKey = initialScopeKey
                )
            )

    private val filterBundleFlow: Flow<CatalogFilterBundle> = combine(
        selectedTabFlow,
        searchQueryFlow,
        archiveFilterFlow,
        selectedCategoryFilterIdFlow
    ) { tab, query, archiveFilter, categoryFilterId ->
        CatalogFilterBundle(
            tab = tab,
            searchQuery = query,
            archiveFilter = archiveFilter,
            categoryFilterId = categoryFilterId
        )
    }

    private val overlayBundleFlow: Flow<CatalogOverlayBundle> = combine(
        activeDialogFlow,
        isSubmittingFlow,
        inlineErrorFlow
    ) { dialog, submitting, error ->
        CatalogOverlayBundle(
            activeDialog = dialog,
            isSubmitting = submitting,
            inlineError = error
        )
    }

    private fun buildMaskedState(ctx: CatalogSessionContext): CatalogUiState {
        val scopeKey = ctx.scopeKey
        val isReadable = !scopeKey.isRecoveryUnverified &&
            scopeKey.canReadCatalog &&
            ctx.store != null &&
            ctx.activeUser != null
        return CatalogUiState(
            scopeKey = scopeKey,
            storeId = null,
            storeName = "",
            storeCurrency = null,
            storeDefaultTaxRatePercent = BigDecimal.ZERO,
            activeUser = if (isReadable) ctx.activeUser else null,
            isRecoveryUnverified = scopeKey.isRecoveryUnverified,
            selectedTab = CatalogTab.PRODUCTS,
            products = emptyList(),
            categories = emptyList(),
            hierarchicalCategories = emptyList(),
            units = emptyList(),
            activeUnitsForSelection = emptyList(),
            selectedProductDetail = null,
            activeDialog = null,
            isSubmitting = false,
            inlineError = null,
            isLoading = isReadable
        )
    }

    private fun buildStateFlowForContext(ctx: CatalogSessionContext): Flow<CatalogUiState> {
        val scopeKey = ctx.scopeKey
        val store = ctx.store
        val user = ctx.activeUser

        // بوابة قراءة صادقة: لا يُبدأ أي اشتراك observe* إلا عند scopeKey.canReadCatalog == true
        return if (scopeKey.isRecoveryUnverified || !scopeKey.canReadCatalog || store == null || user == null) {
            flowOf(buildMaskedState(ctx))
        } else {
                val catalogDataFlow: Flow<CatalogDataBundle> = combine(
                    manageCatalogUseCase.observeProducts(store.storeId, includeArchived = true),
                    manageCatalogUseCase.observeCategories(store.storeId),
                    manageCatalogUseCase.observeUnits(store.storeId)
                ) { products, categories, units ->
                    CatalogDataBundle(products = products, categories = categories, units = units)
                }

                val detailInputsFlow: Flow<CatalogDetailInputs?> = selectedProductSelectionFlow
                    .flatMapLatest { selection ->
                        if (selection == null || selection.scopeKey != scopeKey) {
                            flowOf(null)
                        } else {
                            val pid = selection.productId
                            combine(
                                manageCatalogUseCase.observeUnitConversions(store.storeId, pid),
                                manageCatalogUseCase.observeBarcodes(store.storeId, pid),
                                lockInfoStateFlow
                            ) { conversions, barcodes, rawLockState ->
                                val scopedLock = rawLockState?.takeIf {
                                    it.scopeKey == scopeKey && it.productId == pid
                                }
                                CatalogDetailInputs(
                                    productId = pid,
                                    conversions = conversions,
                                    barcodes = barcodes,
                                    lockState = scopedLock
                                )
                            }
                        }
                    }

                combine(
                    catalogDataFlow,
                    filterBundleFlow,
                    detailInputsFlow,
                    overlayBundleFlow
                ) { data, filters, detailInputs, overlay ->
                    val unitById = data.units.associateBy { it.unitId }
                    val categoryById = data.categories.associateBy { it.categoryId }
                    val trimmedQuery = filters.searchQuery.trim()

                    val filteredProducts = data.products.filter { product ->
                        val matchesArchive = when (filters.archiveFilter) {
                            ProductArchiveFilter.ACTIVE_ONLY -> !product.isArchived
                            ProductArchiveFilter.ARCHIVED_ONLY -> product.isArchived
                            ProductArchiveFilter.ALL -> true
                        }
                        val matchesCategory = when (val catFilter = filters.categoryFilterId) {
                            null -> true
                            CatalogCategoryFilter.UNCATEGORIZED -> product.categoryId == null
                            else -> product.categoryId == catFilter
                        }
                        val matchesSearch = trimmedQuery.isEmpty() ||
                            product.name.contains(trimmedQuery, ignoreCase = true) ||
                            product.sku.contains(trimmedQuery, ignoreCase = true)
                        matchesArchive && matchesCategory && matchesSearch
                    }

                    val hierarchicalCategories = CatalogHierarchyHelper.buildHierarchicalCategories(
                        categories = data.categories,
                        products = data.products
                    )

                    val selectedDetail = detailInputs?.let { inputs ->
                        val selectedProduct = data.products.firstOrNull { it.productId == inputs.productId }
                        selectedProduct?.let { product ->
                            val lockInfo = if (scopeKey.canManageCatalog) inputs.lockState?.lockInfo else null
                            val isLoadingLock = scopeKey.canManageCatalog && (inputs.lockState?.isLoading == true)
                            val lockError = if (scopeKey.canManageCatalog) inputs.lockState?.errorMessage else null
                            val conversionStates = inputs.conversions.map { conv ->
                                CatalogLockHelper.resolveConversionActionState(
                                    conversion = conv,
                                    unit = unitById[conv.unitId],
                                    barcodes = inputs.barcodes,
                                    lockInfo = lockInfo,
                                    canManageCatalog = scopeKey.canManageCatalog
                                )
                            }
                            val editLocks = CatalogLockHelper.resolveProductEditLocks(
                                product = product,
                                conversions = inputs.conversions,
                                barcodes = inputs.barcodes,
                                lockInfo = lockInfo
                            )
                            CatalogProductDetailState(
                                scopeKey = scopeKey,
                                product = product,
                                baseUnitName = unitById[product.baseUnitId]?.nameAr ?: product.baseUnitId,
                                categoryName = product.categoryId?.let { categoryById[it]?.name },
                                conversions = inputs.conversions,
                                conversionStates = conversionStates,
                                activeConversionsForBarcode = inputs.conversions.filter { it.isActive },
                                barcodes = inputs.barcodes,
                                lockInfo = lockInfo,
                                isLoadingLockInfo = isLoadingLock,
                                lockInfoError = lockError,
                                editLocks = editLocks
                            )
                        }
                    }

                    // الطبقة (ب): الحجب المتزامن الفوري لأي حوار أو رسالة خطأ لا تطابق النطاق الحالي
                    val scopedDialog = overlay.activeDialog?.takeIf {
                        it.scopeKey == scopeKey && scopeKey.canManageCatalog
                    }
                    val scopedError = overlay.inlineError?.takeIf { it.scopeKey == scopeKey }

                    val expectedScope = lastHandledScopeKey.get()
                    if (expectedScope != scopeKey) {
                        buildMaskedState(sessionContextState.value)
                    } else {
                        CatalogUiState(
                            scopeKey = scopeKey,
                            storeId = store.storeId,
                            storeName = store.name,
                            storeCurrency = store.currency,
                            storeDefaultTaxRatePercent = store.defaultTaxRatePercent,
                            activeUser = user,
                            isRecoveryUnverified = false,
                            selectedTab = filters.tab,
                            searchQuery = filters.searchQuery,
                            archiveFilter = filters.archiveFilter,
                            selectedCategoryFilterId = filters.categoryFilterId,
                            products = filteredProducts,
                            totalProductCount = data.products.size,
                            activeProductCount = data.products.count { !it.isArchived },
                            archivedProductCount = data.products.count { it.isArchived },
                            categories = data.categories,
                            hierarchicalCategories = hierarchicalCategories,
                            units = data.units,
                            activeUnitsForSelection = data.units.filter { it.isActive },
                            selectedProductDetail = selectedDetail,
                            activeDialog = scopedDialog,
                            isSubmitting = overlay.isSubmitting,
                            inlineError = scopedError,
                            isLoading = false
                        )
                    }
                }
                    .onStart { emit(buildMaskedState(ctx)) }
                    .catch { thrown ->
                        if (thrown is CancellationException) throw thrown
                        if (lastHandledScopeKey.get() == scopeKey) {
                            emit(buildMaskedState(ctx).copy(isLoading = false))
                        }
                    }
            }
    }

    init {
        viewModelScope.launch {
            _uiState.subscriptionCount
                .map { it > 0 }
                .distinctUntilChanged()
                .flatMapLatest { hasSubscribers ->
                    if (!hasSubscribers) {
                        emptyFlow()
                    } else {
                        sessionContextState.flatMapLatest { ctx ->
                            buildStateFlowForContext(ctx)
                        }
                    }
                }
                .collect { nextState ->
                    if (nextState.scopeKey == lastHandledScopeKey.get()) {
                        _uiState.value = nextState
                    }
                }
        }
    }

    // ======================== التصفح والمرشّحات ========================

    fun onSelectTab(tab: CatalogTab) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canReadCatalog) return
        selectedTabFlow.value = tab
    }

    fun onSearchQueryChange(query: String) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canReadCatalog) return
        searchQueryFlow.value = query
    }

    fun onArchiveFilterChange(filter: ProductArchiveFilter) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canReadCatalog) return
        archiveFilterFlow.value = filter
    }

    fun onCategoryFilterChange(categoryId: String?) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canReadCatalog) return
        selectedCategoryFilterIdFlow.value = categoryId
    }

    fun onDismissInlineError() {
        inlineErrorFlow.value = null
    }

    fun onSelectProduct(productId: String) {
        val ctx = sessionContextState.value
        val scope = ctx.scopeKey
        if (!scope.canReadCatalog) return
        val previous = selectedProductSelectionFlow.value
        if (previous?.scopeKey == scope && previous.productId == productId) {
            if (scope.canManageCatalog && lockInfoStateFlow.value?.productId != productId) {
                loadProductLockInfo(productId)
            }
            return
        }
        lockInfoJob?.cancel()
        lockInfoJob = null
        lockInfoStateFlow.value = null
        selectedProductSelectionFlow.value = ScopedProductSelection(scopeKey = scope, productId = productId)

        // لا يُستدعى getProductLockInfo إطلاقاً لغير المخولين بـ MANAGE_INVENTORY (حفاظاً على audit_logs Delta == 0)
        if (scope.canManageCatalog) {
            loadProductLockInfo(productId)
        }
    }

    fun onClearSelectedProduct() {
        lockInfoJob?.cancel()
        lockInfoJob = null
        lockInfoStateFlow.value = null
        selectedProductSelectionFlow.value = null
    }

    fun onRefreshSelectedProductLocks() {
        val ctx = sessionContextState.value
        val scope = ctx.scopeKey
        if (!scope.canReadCatalog || !scope.canManageCatalog) return
        val selection = selectedProductSelectionFlow.value?.takeIf { it.scopeKey == scope } ?: return
        loadProductLockInfo(selection.productId)
    }

    // ======================== فتح وتحديث الحوارات والمسودات ========================

    fun onOpenCreateProductDialog() {
        val ctx = sessionContextState.value
        val scope = ctx.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value || ctx.store == null || uiState.value.storeCurrency == null) return
        val defaultUnitId = uiState.value.activeUnitsForSelection.firstOrNull()?.unitId.orEmpty()
        activeDialogFlow.value = CatalogDialogState.ProductForm(
            scopeKey = scope,
            draft = ProductFormDraft(
                editingProductId = null,
                baseUnitId = defaultUnitId,
                minStockLevelInput = "0",
                canEditBaseUnit = true,
                canEditTrackExpiry = true
            )
        )
    }

    fun onOpenEditProductDialog(product: Product) {
        val ctx = sessionContextState.value
        val scope = ctx.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value || ctx.store == null || uiState.value.storeCurrency == null) return

        val detail = uiState.value.selectedProductDetail?.takeIf {
            it.scopeKey == scope && it.product.productId == product.productId
        }
        val editLocks = detail?.editLocks ?: ProductEditLockSummary(
            canEditBaseUnit = false,
            baseUnitLockReason = "جارٍ التحقق من أقفال الصنف...",
            canEditTrackExpiry = false,
            trackExpiryLockReason = "جارٍ التحقق من أقفال الصنف..."
        )

        activeDialogFlow.value = CatalogDialogState.ProductForm(
            scopeKey = scope,
            draft = ProductFormDraft(
                editingProductId = product.productId,
                sku = product.sku,
                name = product.name,
                description = product.description,
                categoryId = product.categoryId,
                baseUnitId = product.baseUnitId,
                defaultSalePriceInput = product.defaultSalePrice.stripTrailingZeros().toPlainString(),
                taxRatePercentInput = product.taxRatePercent?.stripTrailingZeros()?.toPlainString().orEmpty(),
                minStockLevelInput = product.minStockLevel.stripTrailingZeros().toPlainString(),
                trackExpiry = product.trackExpiry,
                allowFractionalQty = product.allowFractionalQty,
                canEditBaseUnit = editLocks.canEditBaseUnit,
                baseUnitLockReason = editLocks.baseUnitLockReason,
                canEditTrackExpiry = editLocks.canEditTrackExpiry,
                trackExpiryLockReason = editLocks.trackExpiryLockReason
            )
        )

        if (detail?.lockInfo == null) {
            selectedProductSelectionFlow.value = ScopedProductSelection(scopeKey = scope, productId = product.productId)
            loadProductLockInfo(product.productId)
        }
    }

    fun onUpdateProductDraft(transform: (ProductFormDraft) -> ProductFormDraft) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value) return
        val current = activeDialogFlow.value as? CatalogDialogState.ProductForm ?: return
        if (current.scopeKey != scope) return
        val updated = transform(current.draft).copy(validationError = null)
        activeDialogFlow.value = current.copy(draft = updated)
    }

    fun onOpenArchiveProductConfirm(product: Product) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value || product.isArchived) return
        activeDialogFlow.value = CatalogDialogState.ConfirmArchiveProduct(scopeKey = scope, product = product)
    }

    fun onOpenUnarchiveProductConfirm(product: Product) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value || !product.isArchived) return
        activeDialogFlow.value = CatalogDialogState.ConfirmUnarchiveProduct(scopeKey = scope, product = product)
    }

    fun onOpenCreateCategoryDialog(defaultParentCategoryId: String? = null) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value) return
        val validParent = defaultParentCategoryId?.takeIf { id ->
            uiState.value.categories.any { it.categoryId == id && it.isActive }
        }
        activeDialogFlow.value = CatalogDialogState.CategoryForm(
            scopeKey = scope,
            draft = CategoryFormDraft(
                editingCategoryId = null,
                parentCategoryId = validParent,
                originalParentCategoryId = null,
                sortOrderInput = "0",
                isActive = true,
                forbiddenParentIds = emptySet()
            )
        )
    }

    fun onOpenEditCategoryDialog(category: ProductCategory) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value) return
        val forbidden = CatalogHierarchyHelper.computeForbiddenParentIds(
            targetCategoryId = category.categoryId,
            allCategories = uiState.value.categories
        )
        activeDialogFlow.value = CatalogDialogState.CategoryForm(
            scopeKey = scope,
            draft = CategoryFormDraft(
                editingCategoryId = category.categoryId,
                name = category.name,
                description = category.description,
                parentCategoryId = category.parentCategoryId,
                originalParentCategoryId = category.parentCategoryId,
                sortOrderInput = category.sortOrder.toString(),
                isActive = category.isActive,
                forbiddenParentIds = forbidden
            )
        )
    }

    fun onUpdateCategoryDraft(transform: (CategoryFormDraft) -> CategoryFormDraft) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value) return
        val current = activeDialogFlow.value as? CatalogDialogState.CategoryForm ?: return
        if (current.scopeKey != scope) return
        val updated = transform(current.draft).copy(validationError = null)
        activeDialogFlow.value = current.copy(draft = updated)
    }

    fun onOpenCreateUnitDialog() {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value) return
        activeDialogFlow.value = CatalogDialogState.UnitForm(
            scopeKey = scope,
            draft = UnitFormDraft()
        )
    }

    fun onOpenEditUnitDialog(unit: UnitOfMeasure) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value) return
        activeDialogFlow.value = CatalogDialogState.UnitForm(
            scopeKey = scope,
            draft = UnitFormDraft(
                editingUnitId = unit.unitId,
                code = unit.code,
                nameAr = unit.nameAr,
                allowFractionalQty = unit.allowFractionalQty
            )
        )
    }

    fun onUpdateUnitDraft(transform: (UnitFormDraft) -> UnitFormDraft) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value) return
        val current = activeDialogFlow.value as? CatalogDialogState.UnitForm ?: return
        if (current.scopeKey != scope) return
        val updated = transform(current.draft).copy(validationError = null)
        activeDialogFlow.value = current.copy(draft = updated)
    }

    fun onOpenAddConversionDialog(product: Product) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value || uiState.value.storeCurrency == null) return
        val defaultUnitId = uiState.value.availableUnitsForNewConversion(product.productId)
            .firstOrNull()?.unitId.orEmpty()
        activeDialogFlow.value = CatalogDialogState.ConversionForm(
            scopeKey = scope,
            draft = ConversionFormDraft(
                productId = product.productId,
                editingConversionId = null,
                unitId = defaultUnitId,
                factorToBaseInput = "",
                salePriceInput = "",
                isBaseUnit = false,
                canEditFactor = true
            )
        )
    }

    fun onOpenEditConversionDialog(product: Product, conversion: ProductUnitConversion) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value || uiState.value.storeCurrency == null) return
        val detail = uiState.value.selectedProductDetail?.takeIf {
            it.scopeKey == scope && it.product.productId == product.productId
        }
        val actionState = detail?.conversionStates?.firstOrNull {
            it.conversion.conversionId == conversion.conversionId
        }
        val canEditFactor = actionState?.canEditFactor ?: false
        val factorLockReason = actionState?.factorLockReason ?: "جارٍ التحقق من أقفال التحويل..."
        activeDialogFlow.value = CatalogDialogState.ConversionForm(
            scopeKey = scope,
            draft = ConversionFormDraft(
                productId = product.productId,
                editingConversionId = conversion.conversionId,
                unitId = conversion.unitId,
                factorToBaseInput = conversion.factorToBase.stripTrailingZeros().toPlainString(),
                salePriceInput = conversion.salePrice.stripTrailingZeros().toPlainString(),
                isDefaultPurchaseUnit = conversion.isDefaultPurchaseUnit,
                isDefaultSaleUnit = conversion.isDefaultSaleUnit,
                isBaseUnit = conversion.isBaseUnit,
                canEditFactor = canEditFactor,
                factorLockReason = factorLockReason
            )
        )
    }

    fun onUpdateConversionDraft(transform: (ConversionFormDraft) -> ConversionFormDraft) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value) return
        val current = activeDialogFlow.value as? CatalogDialogState.ConversionForm ?: return
        if (current.scopeKey != scope) return
        val updated = transform(current.draft).copy(validationError = null)
        activeDialogFlow.value = current.copy(draft = updated)
    }

    fun onOpenDeleteConversionConfirm(product: Product, conversion: ProductUnitConversion) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value) return
        val detail = uiState.value.selectedProductDetail?.takeIf {
            it.scopeKey == scope && it.product.productId == product.productId
        } ?: return
        val actionState = detail.conversionStates.firstOrNull {
            it.conversion.conversionId == conversion.conversionId
        } ?: return
        if (!actionState.canDelete) {
            inlineErrorFlow.value = CatalogScopedMessage(
                scopeKey = scope,
                message = actionState.deleteLockReason ?: "لا يمكن حذف هذا التحويل.",
                code = AppErrorCode.VALIDATION_ERROR
            )
            return
        }
        activeDialogFlow.value = CatalogDialogState.ConfirmDeleteConversion(
            scopeKey = scope,
            product = product,
            conversion = conversion,
            unitName = actionState.unitName
        )
    }

    fun onOpenAddBarcodeDialog(product: Product) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value) return
        val activeConversions = uiState.value.selectedProductDetail
            ?.takeIf { it.scopeKey == scope && it.product.productId == product.productId }
            ?.activeConversionsForBarcode
            .orEmpty()
        val defaultUnitId = activeConversions.firstOrNull { it.isBaseUnit }?.unitId
            ?: activeConversions.firstOrNull()?.unitId
            ?: product.baseUnitId
        val shouldDefaultPrimary = uiState.value.selectedProductDetail
            ?.takeIf { it.scopeKey == scope && it.product.productId == product.productId }
            ?.primaryBarcode == null
        activeDialogFlow.value = CatalogDialogState.BarcodeForm(
            scopeKey = scope,
            draft = BarcodeFormDraft(
                productId = product.productId,
                barcodeInput = "",
                unitId = defaultUnitId,
                isPrimary = shouldDefaultPrimary
            )
        )
    }

    fun onUpdateBarcodeDraft(transform: (BarcodeFormDraft) -> BarcodeFormDraft) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value) return
        val current = activeDialogFlow.value as? CatalogDialogState.BarcodeForm ?: return
        if (current.scopeKey != scope) return
        val updated = transform(current.draft).copy(validationError = null)
        activeDialogFlow.value = current.copy(draft = updated)
    }

    fun onOpenDeleteBarcodeConfirm(product: Product, barcode: ProductBarcode) {
        val scope = sessionContextState.value.scopeKey
        if (!scope.canManageCatalog || isSubmittingFlow.value) return
        activeDialogFlow.value = CatalogDialogState.ConfirmDeleteBarcode(
            scopeKey = scope,
            product = product,
            barcode = barcode
        )
    }

    fun onDismissDialog() {
        if (isSubmittingFlow.value) return
        activeDialogFlow.value = null
    }

    // ======================== عمليات الحفظ والتعديل (محروسة بـ submitLock) ========================

    fun submitProductForm() {
        launchGuardedMutation { actor, storeId, capturedScope ->
            if (uiState.value.storeCurrency == null) return@launchGuardedMutation
            val dialog = activeDialogFlow.value as? CatalogDialogState.ProductForm ?: return@launchGuardedMutation
            if (dialog.scopeKey != capturedScope) return@launchGuardedMutation
            val draft = dialog.draft

            val cleanSku = draft.sku.trim().uppercase()
            val cleanName = draft.name.trim()
            if (cleanSku.isEmpty() || cleanName.length < 2) {
                setProductDraftError(capturedScope, "رمز الصنف (SKU) واسمه (حرفان على الأقل) مطلوبان.")
                return@launchGuardedMutation
            }
            if (draft.baseUnitId.isBlank()) {
                setProductDraftError(capturedScope, "يرجى اختيار وحدة القياس الأساسية للصنف.")
                return@launchGuardedMutation
            }
            val salePrice = CatalogInputParser.parseBigDecimalOrNull(draft.defaultSalePriceInput)
            if (salePrice == null || salePrice < BigDecimal.ZERO) {
                setProductDraftError(capturedScope, "أدخل سعر بيع افتراضي صالحاً (صفر أو أكبر).")
                return@launchGuardedMutation
            }
            val minStock = CatalogInputParser.parseBigDecimalOrNull(draft.minStockLevelInput.ifBlank { "0" })
            if (minStock == null || minStock < BigDecimal.ZERO || CatalogInputParser.hasMoreThanFourDecimalPlaces(minStock)) {
                setProductDraftError(capturedScope, "حد التنبيه للمخزون يجب أن يكون صفراً أو أكبر وبحد أقصى 4 خانات عشرية.")
                return@launchGuardedMutation
            }
            val taxRate = if (draft.taxRatePercentInput.trim().isEmpty()) {
                null
            } else {
                val parsedTax = CatalogInputParser.parseBigDecimalOrNull(draft.taxRatePercentInput)
                if (parsedTax == null || parsedTax < BigDecimal.ZERO || parsedTax > BigDecimal("100")) {
                    setProductDraftError(capturedScope, "نسبة الضريبة يجب أن تكون بين 0 و 100 أو تترك فارغة لوراثة ضريبة المتجر.")
                    return@launchGuardedMutation
                }
                parsedTax
            }

            if (draft.editingProductId == null) {
                // قرار D3-A المبسّط: إنشاء الصنف الأساسي فقط دون باركود أو تحويلات فرعية
                val result = manageCatalogUseCase.createProduct(
                    actor = actor,
                    request = CreateProductRequest(
                        storeId = storeId,
                        categoryId = draft.categoryId,
                        sku = cleanSku,
                        name = cleanName,
                        description = draft.description.trim(),
                        baseUnitId = draft.baseUnitId,
                        defaultSalePrice = salePrice,
                        taxRatePercent = taxRate,
                        minStockLevel = minStock,
                        trackExpiry = draft.trackExpiry,
                        allowFractionalQty = draft.allowFractionalQty,
                        additionalConversions = emptyList(),
                        barcodes = emptyList()
                    ),
                    expectedScopeKey = capturedScope
                )
                if (!isScopeStillCurrent(capturedScope)) return@launchGuardedMutation
                when (result) {
                    is AppResult.Success -> {
                        activeDialogFlow.value = null
                        selectedProductSelectionFlow.value = ScopedProductSelection(
                            scopeKey = capturedScope,
                            productId = result.data.productId
                        )
                        loadProductLockInfo(result.data.productId)
                        feedbackManager.showSuccess(
                            title = "تم إنشاء الصنف بنجاح",
                            details = "يمكنك الآن إضافة تحويلات الوحدات والباركود من لوحة التفاصيل."
                        )
                    }
                    is AppResult.Error -> {
                        setProductDraftError(capturedScope, result.message)
                        feedbackManager.showError(title = "تعذر إنشاء الصنف", details = result.message)
                    }
                }
            } else {
                val result = manageCatalogUseCase.updateProduct(
                    actor = actor,
                    request = UpdateProductRequest(
                        storeId = storeId,
                        productId = draft.editingProductId,
                        categoryId = draft.categoryId,
                        sku = cleanSku,
                        name = cleanName,
                        description = draft.description.trim(),
                        baseUnitId = draft.baseUnitId,
                        defaultSalePrice = salePrice,
                        taxRatePercent = taxRate,
                        minStockLevel = minStock,
                        trackExpiry = draft.trackExpiry,
                        allowFractionalQty = draft.allowFractionalQty
                    ),
                    expectedScopeKey = capturedScope
                )
                if (!isScopeStillCurrent(capturedScope)) return@launchGuardedMutation
                when (result) {
                    is AppResult.Success -> {
                        activeDialogFlow.value = null
                        if (selectedProductSelectionFlow.value?.productId == draft.editingProductId) {
                            loadProductLockInfo(draft.editingProductId)
                        }
                        feedbackManager.showSuccess(title = "تم تحديث بيانات الصنف بنجاح")
                    }
                    is AppResult.Error -> {
                        setProductDraftError(capturedScope, result.message)
                        feedbackManager.showError(title = "تعذر تعديل الصنف", details = result.message)
                    }
                }
            }
        }
    }

    fun confirmArchiveProduct() {
        launchGuardedMutation { actor, storeId, capturedScope ->
            val dialog = activeDialogFlow.value as? CatalogDialogState.ConfirmArchiveProduct
                ?: return@launchGuardedMutation
            if (dialog.scopeKey != capturedScope) return@launchGuardedMutation

            val result = manageCatalogUseCase.archiveProduct(
                actor = actor,
                storeId = storeId,
                productId = dialog.product.productId,
                expectedScopeKey = capturedScope
            )
            if (!isScopeStillCurrent(capturedScope)) return@launchGuardedMutation
            when (result) {
                is AppResult.Success -> {
                    activeDialogFlow.value = null
                    feedbackManager.showSuccess(
                        title = "تمت أرشفة الصنف بنجاح",
                        details = "تم الحفاظ على كامل التاريخ المخزني للصنف."
                    )
                }
                is AppResult.Error -> {
                    activeDialogFlow.value = null
                    publishInlineError(capturedScope, result.message, result.code)
                    feedbackManager.showError(title = "تعذر أرشفة الصنف", details = result.message)
                }
            }
        }
    }

    fun confirmUnarchiveProduct() {
        launchGuardedMutation { actor, storeId, capturedScope ->
            val dialog = activeDialogFlow.value as? CatalogDialogState.ConfirmUnarchiveProduct
                ?: return@launchGuardedMutation
            if (dialog.scopeKey != capturedScope) return@launchGuardedMutation

            val result = manageCatalogUseCase.unarchiveProduct(
                actor = actor,
                storeId = storeId,
                productId = dialog.product.productId,
                expectedScopeKey = capturedScope
            )
            if (!isScopeStillCurrent(capturedScope)) return@launchGuardedMutation
            when (result) {
                is AppResult.Success -> {
                    activeDialogFlow.value = null
                    feedbackManager.showSuccess(title = "تم إلغاء أرشفة الصنف وإعادة تفعيله")
                }
                is AppResult.Error -> {
                    activeDialogFlow.value = null
                    publishInlineError(capturedScope, result.message, result.code)
                    feedbackManager.showError(title = "تعذر إلغاء أرشفة الصنف", details = result.message)
                }
            }
        }
    }

    fun submitCategoryForm() {
        launchGuardedMutation { actor, storeId, capturedScope ->
            val dialog = activeDialogFlow.value as? CatalogDialogState.CategoryForm ?: return@launchGuardedMutation
            if (dialog.scopeKey != capturedScope) return@launchGuardedMutation
            val draft = dialog.draft

            val cleanName = draft.name.trim()
            if (cleanName.length < 2) {
                setCategoryDraftError(capturedScope, "اسم التصنيف مطلوب (حرفان على الأقل).")
                return@launchGuardedMutation
            }
            val sortOrder = CatalogInputParser.parseIntOrNull(draft.sortOrderInput.ifBlank { "0" })
            if (sortOrder == null) {
                setCategoryDraftError(capturedScope, "أدخل رقم ترتيب صحيحاً.")
                return@launchGuardedMutation
            }
            if (draft.parentCategoryId != null && draft.parentCategoryId in draft.forbiddenParentIds) {
                setCategoryDraftError(capturedScope, "لا يمكن اختيار التصنيف نفسه أو أحد فروعه كتصنيف أب.")
                return@launchGuardedMutation
            }

            val result = if (draft.editingCategoryId == null) {
                manageCatalogUseCase.createCategory(
                    actor = actor,
                    request = CreateCategoryRequest(
                        storeId = storeId,
                        name = cleanName,
                        description = draft.description.trim(),
                        parentCategoryId = draft.parentCategoryId,
                        sortOrder = sortOrder
                    ),
                    expectedScopeKey = capturedScope
                )
            } else {
                manageCatalogUseCase.updateCategory(
                    actor = actor,
                    request = UpdateCategoryRequest(
                        storeId = storeId,
                        categoryId = draft.editingCategoryId,
                        name = cleanName,
                        description = draft.description.trim(),
                        parentCategoryId = draft.parentCategoryId,
                        sortOrder = sortOrder,
                        isActive = draft.isActive
                    ),
                    expectedScopeKey = capturedScope
                )
            }
            if (!isScopeStillCurrent(capturedScope)) return@launchGuardedMutation
            when (result) {
                is AppResult.Success -> {
                    activeDialogFlow.value = null
                    feedbackManager.showSuccess(
                        title = if (draft.editingCategoryId == null) "تم إنشاء التصنيف بنجاح" else "تم تعديل التصنيف بنجاح"
                    )
                }
                is AppResult.Error -> {
                    setCategoryDraftError(capturedScope, result.message)
                    feedbackManager.showError(title = "تعذر حفظ التصنيف", details = result.message)
                }
            }
        }
    }

    fun submitUnitForm() {
        launchGuardedMutation { actor, storeId, capturedScope ->
            val dialog = activeDialogFlow.value as? CatalogDialogState.UnitForm ?: return@launchGuardedMutation
            if (dialog.scopeKey != capturedScope) return@launchGuardedMutation
            val draft = dialog.draft

            val cleanCode = draft.code.trim().uppercase()
            val cleanName = draft.nameAr.trim()
            if (cleanCode.length < 2 || cleanName.isEmpty()) {
                setUnitDraftError(capturedScope, "رمز الوحدة (حرفان على الأقل) واسمها العربي مطلوبان.")
                return@launchGuardedMutation
            }

            // قرار E5: لا تعطيل للوحدات (isActive = true دائماً ولا يُغيّر عمود is_active في القاعدة)
            val result = if (draft.editingUnitId == null) {
                manageCatalogUseCase.createUnit(
                    actor = actor,
                    request = CreateUnitRequest(
                        storeId = storeId,
                        code = cleanCode,
                        nameAr = cleanName,
                        allowFractionalQty = draft.allowFractionalQty
                    ),
                    expectedScopeKey = capturedScope
                )
            } else {
                manageCatalogUseCase.updateUnit(
                    actor = actor,
                    request = UpdateUnitRequest(
                        storeId = storeId,
                        unitId = draft.editingUnitId,
                        code = cleanCode,
                        nameAr = cleanName,
                        allowFractionalQty = draft.allowFractionalQty,
                        isActive = true
                    ),
                    expectedScopeKey = capturedScope
                )
            }
            if (!isScopeStillCurrent(capturedScope)) return@launchGuardedMutation
            when (result) {
                is AppResult.Success -> {
                    activeDialogFlow.value = null
                    feedbackManager.showSuccess(
                        title = if (draft.editingUnitId == null) "تمت إضافة وحدة القياس بنجاح" else "تم تعديل وحدة القياس بنجاح"
                    )
                }
                is AppResult.Error -> {
                    setUnitDraftError(capturedScope, result.message)
                    feedbackManager.showError(title = "تعذر حفظ وحدة القياس", details = result.message)
                }
            }
        }
    }

    fun submitConversionForm() {
        launchGuardedMutation { actor, storeId, capturedScope ->
            if (uiState.value.storeCurrency == null) return@launchGuardedMutation
            val dialog = activeDialogFlow.value as? CatalogDialogState.ConversionForm ?: return@launchGuardedMutation
            if (dialog.scopeKey != capturedScope) return@launchGuardedMutation
            val draft = dialog.draft

            val factor = CatalogInputParser.parseBigDecimalOrNull(draft.factorToBaseInput)
            if (factor == null || factor <= BigDecimal.ZERO || CatalogInputParser.hasMoreThanFourDecimalPlaces(factor)) {
                setConversionDraftError(capturedScope, "معامل التحويل يجب أن يكون أكبر من صفر وبحد أقصى 4 خانات عشرية.")
                return@launchGuardedMutation
            }
            val salePrice = CatalogInputParser.parseBigDecimalOrNull(draft.salePriceInput)
            if (salePrice == null || salePrice < BigDecimal.ZERO) {
                setConversionDraftError(capturedScope, "أدخل سعر بيع صالحاً للوحدة (صفر أو أكبر).")
                return@launchGuardedMutation
            }

            val result = if (draft.editingConversionId == null) {
                if (draft.unitId.isBlank()) {
                    setConversionDraftError(capturedScope, "يرجى اختيار وحدة القياس الفرعية.")
                    return@launchGuardedMutation
                }
                manageCatalogUseCase.addUnitConversion(
                    actor = actor,
                    request = AddUnitConversionRequest(
                        storeId = storeId,
                        productId = draft.productId,
                        unitId = draft.unitId,
                        factorToBase = factor,
                        salePrice = salePrice,
                        isDefaultPurchaseUnit = draft.isDefaultPurchaseUnit,
                        isDefaultSaleUnit = draft.isDefaultSaleUnit
                    ),
                    expectedScopeKey = capturedScope
                )
            } else {
                // قرار E5: isActive = true دائماً
                manageCatalogUseCase.updateUnitConversion(
                    actor = actor,
                    request = UpdateUnitConversionRequest(
                        storeId = storeId,
                        productId = draft.productId,
                        conversionId = draft.editingConversionId,
                        factorToBase = factor,
                        salePrice = salePrice,
                        isDefaultPurchaseUnit = draft.isDefaultPurchaseUnit,
                        isDefaultSaleUnit = draft.isDefaultSaleUnit,
                        isActive = true
                    ),
                    expectedScopeKey = capturedScope
                )
            }
            if (!isScopeStillCurrent(capturedScope)) return@launchGuardedMutation
            when (result) {
                is AppResult.Success -> {
                    activeDialogFlow.value = null
                    loadProductLockInfo(draft.productId)
                    feedbackManager.showSuccess(
                        title = if (draft.editingConversionId == null) "تمت إضافة تحويل الوحدة بنجاح" else "تم تحديث تحويل الوحدة بنجاح"
                    )
                }
                is AppResult.Error -> {
                    setConversionDraftError(capturedScope, result.message)
                    feedbackManager.showError(title = "تعذر حفظ تحويل الوحدة", details = result.message)
                }
            }
        }
    }

    fun confirmDeleteConversion() {
        launchGuardedMutation { actor, storeId, capturedScope ->
            val dialog = activeDialogFlow.value as? CatalogDialogState.ConfirmDeleteConversion
                ?: return@launchGuardedMutation
            if (dialog.scopeKey != capturedScope) return@launchGuardedMutation

            val result = manageCatalogUseCase.deleteUnusedUnitConversion(
                actor = actor,
                storeId = storeId,
                productId = dialog.product.productId,
                conversionId = dialog.conversion.conversionId,
                expectedScopeKey = capturedScope
            )
            if (!isScopeStillCurrent(capturedScope)) return@launchGuardedMutation
            when (result) {
                is AppResult.Success -> {
                    activeDialogFlow.value = null
                    loadProductLockInfo(dialog.product.productId)
                    feedbackManager.showSuccess(title = "تم حذف التحويل غير المستخدم بنجاح")
                }
                is AppResult.Error -> {
                    activeDialogFlow.value = null
                    publishInlineError(capturedScope, result.message, result.code)
                    feedbackManager.showError(title = "تعذر حذف التحويل", details = result.message)
                }
            }
        }
    }

    fun submitBarcodeForm() {
        launchGuardedMutation { actor, storeId, capturedScope ->
            val dialog = activeDialogFlow.value as? CatalogDialogState.BarcodeForm ?: return@launchGuardedMutation
            if (dialog.scopeKey != capturedScope) return@launchGuardedMutation
            val draft = dialog.draft

            val cleanBarcode = draft.barcodeInput.trim()
            if (cleanBarcode.isEmpty() || cleanBarcode.any { it.isISOControl() }) {
                setBarcodeDraftError(capturedScope, "أدخل قيمة باركود صالحة خالية من محارف التحكم.")
                return@launchGuardedMutation
            }
            if (draft.unitId.isBlank()) {
                setBarcodeDraftError(capturedScope, "يرجى اختيار وحدة التحويل النشطة المرتبطة بالباركود.")
                return@launchGuardedMutation
            }

            val result = manageCatalogUseCase.addBarcode(
                actor = actor,
                request = AddBarcodeRequest(
                    storeId = storeId,
                    productId = draft.productId,
                    unitId = draft.unitId,
                    barcode = cleanBarcode,
                    isPrimary = draft.isPrimary
                ),
                expectedScopeKey = capturedScope
            )
            if (!isScopeStillCurrent(capturedScope)) return@launchGuardedMutation
            when (result) {
                is AppResult.Success -> {
                    activeDialogFlow.value = null
                    loadProductLockInfo(draft.productId)
                    feedbackManager.showSuccess(title = "تمت إضافة الباركود بنجاح")
                }
                is AppResult.Error -> {
                    setBarcodeDraftError(capturedScope, result.message)
                    publishInlineError(capturedScope, result.message, result.code)
                    feedbackManager.showError(title = "تعذر إضافة الباركود", details = result.message)
                }
            }
        }
    }

    fun onSetPrimaryBarcode(productId: String, barcodeId: String) {
        launchGuardedMutation { actor, storeId, capturedScope ->
            val result = manageCatalogUseCase.setPrimaryBarcode(
                actor = actor,
                storeId = storeId,
                productId = productId,
                barcodeId = barcodeId,
                expectedScopeKey = capturedScope
            )
            if (!isScopeStillCurrent(capturedScope)) return@launchGuardedMutation
            when (result) {
                is AppResult.Success -> {
                    feedbackManager.showSuccess(title = "تم تعيين الباركود كأساسي بنجاح")
                }
                is AppResult.Error -> {
                    publishInlineError(capturedScope, result.message, result.code)
                    feedbackManager.showError(title = "تعذر تعيين الباركود الأساسي", details = result.message)
                }
            }
        }
    }

    fun confirmDeleteBarcode() {
        launchGuardedMutation { actor, storeId, capturedScope ->
            val dialog = activeDialogFlow.value as? CatalogDialogState.ConfirmDeleteBarcode
                ?: return@launchGuardedMutation
            if (dialog.scopeKey != capturedScope) return@launchGuardedMutation

            val result = manageCatalogUseCase.deleteBarcode(
                actor = actor,
                storeId = storeId,
                productId = dialog.product.productId,
                barcodeId = dialog.barcode.barcodeId,
                expectedScopeKey = capturedScope
            )
            if (!isScopeStillCurrent(capturedScope)) return@launchGuardedMutation
            when (result) {
                is AppResult.Success -> {
                    activeDialogFlow.value = null
                    loadProductLockInfo(dialog.product.productId)
                    feedbackManager.showSuccess(title = "تم حذف الباركود بنجاح")
                }
                is AppResult.Error -> {
                    activeDialogFlow.value = null
                    publishInlineError(capturedScope, result.message, result.code)
                    feedbackManager.showError(title = "تعذر حذف الباركود", details = result.message)
                }
            }
        }
    }

    // ======================== الحراسة الداخلية (4 طبقات + submitLock) ========================

    private fun onSessionContextChanged(nextCtx: CatalogSessionContext) {
        val nextScope = nextCtx.scopeKey
        val previous = lastHandledScopeKey.getAndSet(nextScope)
        if (previous == nextScope) return

        // الطبقة (ج): إلغاء جميع مهام القراءة والكتابة الجارية فوراً
        lockInfoJob?.cancel()
        lockInfoJob = null
        mutationJob?.cancel()
        mutationJob = null

        // الطبقة (د): تصفير جميع الحوارات والمسودات (بما فيها الباركود والتحويلات) والتفاصيل والأخطاء
        activeDialogFlow.value = null
        selectedProductSelectionFlow.value = null
        lockInfoStateFlow.value = null
        inlineErrorFlow.value = null

        if (nextScope.isRecoveryUnverified || previous.storeId != nextScope.storeId) {
            searchQueryFlow.value = ""
            archiveFilterFlow.value = ProductArchiveFilter.ACTIVE_ONLY
            selectedCategoryFilterIdFlow.value = null
            selectedTabFlow.value = CatalogTab.PRODUCTS
        }

        // إصلاح H1: حجب متزامن فوري لحالة uiState بالنطاق الجديد قبل وصول أول انبعاث من Room
        _uiState.value = buildMaskedState(nextCtx)
    }

    private fun isScopeStillCurrent(capturedScope: CatalogSessionScopeKey): Boolean {
        val liveScope = sessionContextState.value.scopeKey
        return !liveScope.isRecoveryUnverified &&
            liveScope.canReadCatalog &&
            liveScope == capturedScope &&
            lastHandledScopeKey.get() == capturedScope
    }

    private fun loadProductLockInfo(productId: String) {
        val ctx = sessionContextState.value
        val capturedScope = ctx.scopeKey
        val actor = ctx.activeUser ?: return
        val storeId = ctx.store?.storeId ?: return
        if (!capturedScope.canReadCatalog || !capturedScope.canManageCatalog) return

        lockInfoJob?.cancel()
        lockInfoStateFlow.value = ScopedLockInfoState(
            scopeKey = capturedScope,
            productId = productId,
            isLoading = true
        )

        lockInfoJob = viewModelScope.launch {
            try {
                val result = manageCatalogUseCase.getProductLockInfo(
                    actor = actor,
                    storeId = storeId,
                    productId = productId,
                    expectedScopeKey = capturedScope
                )
                // الطبقة (أ): إهمال أي نتيجة قراءة متأخرة بعد تبديل الجلسة أو تغيير الصنف المختار
                val currentSelection = selectedProductSelectionFlow.value
                if (!isScopeStillCurrent(capturedScope) ||
                    currentSelection?.scopeKey != capturedScope ||
                    currentSelection.productId != productId
                ) {
                    return@launch
                }

                when (result) {
                    is AppResult.Success -> {
                        lockInfoStateFlow.value = ScopedLockInfoState(
                            scopeKey = capturedScope,
                            productId = productId,
                            isLoading = false,
                            lockInfo = result.data,
                            errorMessage = null
                        )
                        syncOpenProductEditDialogLocks(capturedScope, productId, result.data)
                    }
                    is AppResult.Error -> {
                        lockInfoStateFlow.value = ScopedLockInfoState(
                            scopeKey = capturedScope,
                            productId = productId,
                            isLoading = false,
                            lockInfo = null,
                            errorMessage = result.message
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // إصلاح M2: إنهاء التحميل ونشر رسالة خطأ آمنة فقط إذا بقيت الجلسة والصنف مطابقين
                val currentSelection = selectedProductSelectionFlow.value
                if (isScopeStillCurrent(capturedScope) &&
                    currentSelection?.scopeKey == capturedScope &&
                    currentSelection.productId == productId
                ) {
                    lockInfoStateFlow.value = ScopedLockInfoState(
                        scopeKey = capturedScope,
                        productId = productId,
                        isLoading = false,
                        lockInfo = null,
                        errorMessage = "تعذر التحقق من أقفال الصنف حالياً."
                    )
                }
            }
        }
    }

    private fun syncOpenProductEditDialogLocks(
        capturedScope: CatalogSessionScopeKey,
        productId: String,
        lockInfo: ProductCatalogLockInfo
    ) {
        val openDialog = activeDialogFlow.value as? CatalogDialogState.ProductForm ?: return
        if (openDialog.scopeKey != capturedScope || openDialog.draft.editingProductId != productId) return
        val detail = uiState.value.selectedProductDetail?.takeIf {
            it.scopeKey == capturedScope && it.product.productId == productId
        }
        val product = detail?.product ?: uiState.value.products.firstOrNull { it.productId == productId } ?: return
        val locks = CatalogLockHelper.resolveProductEditLocks(
            product = product,
            conversions = detail?.conversions.orEmpty(),
            barcodes = detail?.barcodes.orEmpty(),
            lockInfo = lockInfo
        )
        activeDialogFlow.value = openDialog.copy(
            draft = openDialog.draft.copy(
                canEditBaseUnit = locks.canEditBaseUnit,
                baseUnitLockReason = locks.baseUnitLockReason,
                canEditTrackExpiry = locks.canEditTrackExpiry,
                trackExpiryLockReason = locks.trackExpiryLockReason
            )
        )
    }

    private fun launchGuardedMutation(
        block: suspend (actor: UserAccount, storeId: String, capturedScope: CatalogSessionScopeKey) -> Unit
    ) {
        val ctx = sessionContextState.value
        val capturedScope = ctx.scopeKey
        val actor = ctx.activeUser ?: return
        val storeId = ctx.store?.storeId ?: return
        if (!capturedScope.canManageCatalog) return
        if (!submitLock.compareAndSet(false, true)) return

        // إصلاح M1: ربط تحرير القفل برقم العملية المالكة + تحرير متماثل القوة عبر finally وinvokeOnCompletion
        val submissionId = nextSubmissionSeq.incrementAndGet()
        activeSubmissionId.set(submissionId)
        val released = AtomicBoolean(false)

        fun releaseOwnedLock() {
            if (!released.compareAndSet(false, true)) return
            if (activeSubmissionId.compareAndSet(submissionId, 0L)) {
                isSubmittingFlow.value = false
                submitLock.set(false)
            }
        }

        var launchedJob: Job? = null
        try {
            isSubmittingFlow.value = true
            inlineErrorFlow.value = null
            launchedJob = viewModelScope.launch {
                try {
                    block(actor, storeId, capturedScope)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    if (isScopeStillCurrent(capturedScope)) {
                        val fallbackMessage = "حدث خطأ غير متوقع أثناء تنفيذ العملية."
                        publishInlineError(capturedScope, fallbackMessage, AppErrorCode.UNKNOWN)
                        feedbackManager.showError(title = "تعذر إتمام العملية", details = fallbackMessage)
                    }
                } finally {
                    releaseOwnedLock()
                }
            }
            mutationJob = launchedJob
            launchedJob.invokeOnCompletion {
                releaseOwnedLock()
            }
        } finally {
            if (launchedJob == null) {
                releaseOwnedLock()
            }
        }
    }

    private fun publishInlineError(
        capturedScope: CatalogSessionScopeKey,
        message: String,
        code: AppErrorCode?
    ) {
        if (!isScopeStillCurrent(capturedScope)) return
        inlineErrorFlow.value = CatalogScopedMessage(
            scopeKey = capturedScope,
            message = message,
            code = code
        )
    }

    private fun setProductDraftError(capturedScope: CatalogSessionScopeKey, message: String) {
        if (!isScopeStillCurrent(capturedScope)) return
        val current = activeDialogFlow.value as? CatalogDialogState.ProductForm ?: return
        if (current.scopeKey != capturedScope) return
        activeDialogFlow.value = current.copy(draft = current.draft.copy(validationError = message))
    }

    private fun setCategoryDraftError(capturedScope: CatalogSessionScopeKey, message: String) {
        if (!isScopeStillCurrent(capturedScope)) return
        val current = activeDialogFlow.value as? CatalogDialogState.CategoryForm ?: return
        if (current.scopeKey != capturedScope) return
        activeDialogFlow.value = current.copy(draft = current.draft.copy(validationError = message))
    }

    private fun setUnitDraftError(capturedScope: CatalogSessionScopeKey, message: String) {
        if (!isScopeStillCurrent(capturedScope)) return
        val current = activeDialogFlow.value as? CatalogDialogState.UnitForm ?: return
        if (current.scopeKey != capturedScope) return
        activeDialogFlow.value = current.copy(draft = current.draft.copy(validationError = message))
    }

    private fun setConversionDraftError(capturedScope: CatalogSessionScopeKey, message: String) {
        if (!isScopeStillCurrent(capturedScope)) return
        val current = activeDialogFlow.value as? CatalogDialogState.ConversionForm ?: return
        if (current.scopeKey != capturedScope) return
        activeDialogFlow.value = current.copy(draft = current.draft.copy(validationError = message))
    }

    private fun setBarcodeDraftError(capturedScope: CatalogSessionScopeKey, message: String) {
        if (!isScopeStillCurrent(capturedScope)) return
        val current = activeDialogFlow.value as? CatalogDialogState.BarcodeForm ?: return
        if (current.scopeKey != capturedScope) return
        activeDialogFlow.value = current.copy(draft = current.draft.copy(validationError = message))
    }
}
