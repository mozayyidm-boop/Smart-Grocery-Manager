package com.example.ui.screens.catalog

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.money.Money
import com.example.core.util.ArabicFormatters
import com.example.domain.model.Currency
import com.example.domain.model.Product
import com.example.domain.model.ProductBarcode
import com.example.domain.model.ProductCategory
import com.example.domain.model.ProductUnitConversion
import com.example.domain.model.UnitOfMeasure
import com.example.ui.components.BadgeTone
import com.example.ui.components.ErpAlertStrip
import com.example.ui.components.ErpEmptyState
import com.example.ui.components.ErpKpiCard
import com.example.ui.components.ErpOutlinedButton
import com.example.ui.components.ErpPrimaryButton
import com.example.ui.components.ErpSecondaryButton
import com.example.ui.components.ErpSectionCard
import com.example.ui.components.ErpStatusBadge
import com.example.ui.components.ErpTextField
import com.example.ui.theme.ErpBorders
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import com.example.ui.theme.ErpTextStyles
import com.example.ui.theme.ErpTheme
import java.math.BigDecimal

/**
 * شاشة إدارة دليل الأصناف والتصنيفات ووحدات القياس وتحويلاتها والباركود (Phase 7.2-U7-B2).
 *
 * - تتصل حصراً بـ [CatalogViewModel] و[CatalogUiState] دون أي استدعاء مباشر للقاعدة أو المستودعات.
 * - تحترم عزل الأدوار الستة (قرار D2-B): إدارة كاملة لـ OWNER/MANAGER/INVENTORY_CLERK، وقراءة فقط لـ CASHIER/ACCOUNTANT/VIEWER.
 * - خالية تماماً من أي حقول تسعير شرائي أو متوسطات تقييم أو هوامش ربحية.
 */
@Composable
fun CatalogScreen(
    viewModel: CatalogViewModel,
    onNavigateBack: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    CatalogScreenContent(
        uiState = uiState,
        onNavigateBack = onNavigateBack,
        onSelectTab = viewModel::onSelectTab,
        onSearchQueryChange = viewModel::onSearchQueryChange,
        onArchiveFilterChange = viewModel::onArchiveFilterChange,
        onCategoryFilterChange = viewModel::onCategoryFilterChange,
        onDismissInlineError = viewModel::onDismissInlineError,
        onSelectProduct = viewModel::onSelectProduct,
        onClearSelectedProduct = viewModel::onClearSelectedProduct,
        onRefreshSelectedProductLocks = viewModel::onRefreshSelectedProductLocks,
        onOpenCreateProductDialog = viewModel::onOpenCreateProductDialog,
        onOpenEditProductDialog = viewModel::onOpenEditProductDialog,
        onUpdateProductDraft = viewModel::onUpdateProductDraft,
        onSubmitProductForm = viewModel::submitProductForm,
        onOpenArchiveProductConfirm = viewModel::onOpenArchiveProductConfirm,
        onConfirmArchiveProduct = viewModel::confirmArchiveProduct,
        onOpenUnarchiveProductConfirm = viewModel::onOpenUnarchiveProductConfirm,
        onConfirmUnarchiveProduct = viewModel::confirmUnarchiveProduct,
        onOpenCreateCategoryDialog = viewModel::onOpenCreateCategoryDialog,
        onOpenEditCategoryDialog = viewModel::onOpenEditCategoryDialog,
        onUpdateCategoryDraft = viewModel::onUpdateCategoryDraft,
        onSubmitCategoryForm = viewModel::submitCategoryForm,
        onOpenCreateUnitDialog = viewModel::onOpenCreateUnitDialog,
        onOpenEditUnitDialog = viewModel::onOpenEditUnitDialog,
        onUpdateUnitDraft = viewModel::onUpdateUnitDraft,
        onSubmitUnitForm = viewModel::submitUnitForm,
        onOpenAddConversionDialog = viewModel::onOpenAddConversionDialog,
        onOpenEditConversionDialog = viewModel::onOpenEditConversionDialog,
        onUpdateConversionDraft = viewModel::onUpdateConversionDraft,
        onSubmitConversionForm = viewModel::submitConversionForm,
        onOpenDeleteConversionConfirm = viewModel::onOpenDeleteConversionConfirm,
        onConfirmDeleteConversion = viewModel::confirmDeleteConversion,
        onOpenAddBarcodeDialog = viewModel::onOpenAddBarcodeDialog,
        onUpdateBarcodeDraft = viewModel::onUpdateBarcodeDraft,
        onSubmitBarcodeForm = viewModel::submitBarcodeForm,
        onSetPrimaryBarcode = viewModel::onSetPrimaryBarcode,
        onOpenDeleteBarcodeConfirm = viewModel::onOpenDeleteBarcodeConfirm,
        onConfirmDeleteBarcode = viewModel::confirmDeleteBarcode,
        onDismissDialog = viewModel::onDismissDialog
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogScreenContent(
    uiState: CatalogUiState,
    onNavigateBack: () -> Unit = {},
    onSelectTab: (CatalogTab) -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    onArchiveFilterChange: (ProductArchiveFilter) -> Unit = {},
    onCategoryFilterChange: (String?) -> Unit = {},
    onDismissInlineError: () -> Unit = {},
    onSelectProduct: (String) -> Unit = {},
    onClearSelectedProduct: () -> Unit = {},
    onRefreshSelectedProductLocks: () -> Unit = {},
    onOpenCreateProductDialog: () -> Unit = {},
    onOpenEditProductDialog: (Product) -> Unit = {},
    onUpdateProductDraft: ((ProductFormDraft) -> ProductFormDraft) -> Unit = {},
    onSubmitProductForm: () -> Unit = {},
    onOpenArchiveProductConfirm: (Product) -> Unit = {},
    onConfirmArchiveProduct: () -> Unit = {},
    onOpenUnarchiveProductConfirm: (Product) -> Unit = {},
    onConfirmUnarchiveProduct: () -> Unit = {},
    onOpenCreateCategoryDialog: (String?) -> Unit = {},
    onOpenEditCategoryDialog: (ProductCategory) -> Unit = {},
    onUpdateCategoryDraft: ((CategoryFormDraft) -> CategoryFormDraft) -> Unit = {},
    onSubmitCategoryForm: () -> Unit = {},
    onOpenCreateUnitDialog: () -> Unit = {},
    onOpenEditUnitDialog: (UnitOfMeasure) -> Unit = {},
    onUpdateUnitDraft: ((UnitFormDraft) -> UnitFormDraft) -> Unit = {},
    onSubmitUnitForm: () -> Unit = {},
    onOpenAddConversionDialog: (Product) -> Unit = {},
    onOpenEditConversionDialog: (Product, ProductUnitConversion) -> Unit = { _, _ -> },
    onUpdateConversionDraft: ((ConversionFormDraft) -> ConversionFormDraft) -> Unit = {},
    onSubmitConversionForm: () -> Unit = {},
    onOpenDeleteConversionConfirm: (Product, ProductUnitConversion) -> Unit = { _, _ -> },
    onConfirmDeleteConversion: () -> Unit = {},
    onOpenAddBarcodeDialog: (Product) -> Unit = {},
    onUpdateBarcodeDraft: ((BarcodeFormDraft) -> BarcodeFormDraft) -> Unit = {},
    onSubmitBarcodeForm: () -> Unit = {},
    onSetPrimaryBarcode: (String, String) -> Unit = { _, _ -> },
    onOpenDeleteBarcodeConfirm: (Product, ProductBarcode) -> Unit = { _, _ -> },
    onConfirmDeleteBarcode: () -> Unit = {},
    onDismissDialog: () -> Unit = {}
) {
    val categoryById = remember(uiState.categories) { uiState.categories.associateBy { it.categoryId } }
    val unitById = remember(uiState.units) { uiState.units.associateBy { it.unitId } }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = {
                        IconButton(
                            onClick = onNavigateBack,
                            modifier = Modifier.testTag("catalog_navigate_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "الرجوع إلى شاشة المخزون"
                            )
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = "إدارة دليل الأصناف",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (uiState.storeName.isNotBlank() && !uiState.isRecoveryUnverified && uiState.canReadCatalog) {
                                Text(
                                    text = uiState.storeName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        if (!uiState.isRecoveryUnverified && uiState.canReadCatalog && !uiState.canManageCatalog) {
                            ErpStatusBadge(
                                text = "قراءة فقط",
                                tone = BadgeTone.INFO,
                                modifier = Modifier
                                    .padding(end = ErpSpacing.sm)
                                    .testTag("catalog_read_only_badge")
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface,
                        navigationIconContentColor = MaterialTheme.colorScheme.primary
                    )
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = ErpSizes.maxContentWidth)
                    .verticalScroll(rememberScrollState())
                    .padding(ErpSpacing.screenPadding)
                    .testTag("catalog_screen"),
                verticalArrangement = Arrangement.spacedBy(ErpSpacing.sectionGap)
            ) {
                if (uiState.isRecoveryUnverified) {
                    ErpAlertStrip(
                        title = "دليل الأصناف محجوب مؤقتاً لحماية البيانات",
                        description = "تعذّر التحقق من تعافي قاعدة البيانات؛ تم إخفاء الأصناف والتصنيفات والوحدات تلقائياً حتى إتمام الاستعادة الموثّقة.",
                        tone = BadgeTone.ERROR,
                        icon = Icons.Rounded.Lock,
                        modifier = Modifier.testTag("catalog_recovery_banner")
                    )
                    return@Column
                }

                if (!uiState.canReadCatalog) {
                    ErpAlertStrip(
                        title = "عرض دليل الأصناف غير متاح حالياً",
                        description = "يتطلب تصفح دليل الأصناف جلسة مستخدم نشط داخل متجر فعّال.",
                        tone = BadgeTone.INFO,
                        icon = Icons.Rounded.Lock,
                        modifier = Modifier.testTag("catalog_access_denied_banner")
                    )
                    return@Column
                }

                if (uiState.isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = ErpSpacing.xl)
                            .testTag("catalog_loading_indicator"),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                    return@Column
                }

                if (!uiState.canManageCatalog) {
                    ErpAlertStrip(
                        title = "وضع القراءة فقط",
                        description = "يمكنك البحث وتصفح الأصناف والتصنيفات والوحدات والباركود؛ عمليات الإضافة والتعديل والأرشفة مخصصة للأدوار الإدارية المخوّلة.",
                        tone = BadgeTone.INFO,
                        icon = Icons.Rounded.Lock,
                        modifier = Modifier.testTag("catalog_read_only_notice")
                    )
                }

                if (uiState.storeCurrency == null) {
                    ErpAlertStrip(
                        title = "عملة المتجر غير محددة حالياً",
                        description = "تُعرض أسعار البيع دون رمز عملة وتُحجب نماذج التسعير مؤقتاً حتى تتوفر عملة المتجر الفعلية.",
                        tone = BadgeTone.WARNING,
                        icon = Icons.Rounded.WarningAmber,
                        modifier = Modifier.testTag("catalog_missing_currency_banner")
                    )
                }

                uiState.inlineError?.let { scopedError ->
                    ErpAlertStrip(
                        title = "تنبيه",
                        description = scopedError.message,
                        tone = BadgeTone.ERROR,
                        icon = Icons.Rounded.WarningAmber,
                        actionLabel = "إغلاق",
                        onActionClick = onDismissInlineError,
                        modifier = Modifier.testTag("catalog_inline_error_banner")
                    )
                }

                // مؤشرات تشغيلية للكميات والأعداد فقط
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
                ) {
                    ErpKpiCard(
                        label = "الأصناف النشطة",
                        value = uiState.activeProductCount.toString(),
                        helperText = "مؤرشف: ${uiState.archivedProductCount} • الإجمالي: ${uiState.totalProductCount}",
                        icon = Icons.Rounded.Inventory2,
                        modifier = Modifier.weight(1f),
                        testTag = "catalog_products_kpi"
                    )
                    ErpKpiCard(
                        label = "التصنيفات والوحدات",
                        value = "${uiState.categories.size} / ${uiState.units.size}",
                        helperText = "تصنيف / وحدة قياس",
                        icon = Icons.Rounded.Category,
                        accentColor = ErpTheme.semanticColors.info,
                        modifier = Modifier.weight(1f),
                        testTag = "catalog_structure_kpi"
                    )
                }

                // التبويبات الثلاثة: الأصناف / التصنيفات / وحدات القياس
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TabRow(
                        selectedTabIndex = uiState.selectedTab.ordinal,
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.primary
                    ) {
                        CatalogTab.entries.forEach { tab ->
                            val selected = uiState.selectedTab == tab
                            Tab(
                                selected = selected,
                                onClick = { onSelectTab(tab) },
                                text = {
                                    Text(
                                        text = tab.arabicTitle,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier
                                    .heightIn(min = ErpSizes.minTouchTarget)
                                    .testTag("catalog_tab_${tab.name.lowercase()}")
                            )
                        }
                    }
                }

                when (uiState.selectedTab) {
                    CatalogTab.PRODUCTS -> {
                        ProductsTabSection(
                            uiState = uiState,
                            categoryById = categoryById,
                            unitById = unitById,
                            onSearchQueryChange = onSearchQueryChange,
                            onArchiveFilterChange = onArchiveFilterChange,
                            onCategoryFilterChange = onCategoryFilterChange,
                            onSelectProduct = onSelectProduct,
                            onClearSelectedProduct = onClearSelectedProduct,
                            onRefreshSelectedProductLocks = onRefreshSelectedProductLocks,
                            onOpenCreateProductDialog = onOpenCreateProductDialog,
                            onOpenEditProductDialog = onOpenEditProductDialog,
                            onOpenArchiveProductConfirm = onOpenArchiveProductConfirm,
                            onOpenUnarchiveProductConfirm = onOpenUnarchiveProductConfirm,
                            onOpenAddConversionDialog = onOpenAddConversionDialog,
                            onOpenEditConversionDialog = onOpenEditConversionDialog,
                            onOpenDeleteConversionConfirm = onOpenDeleteConversionConfirm,
                            onOpenAddBarcodeDialog = onOpenAddBarcodeDialog,
                            onSetPrimaryBarcode = onSetPrimaryBarcode,
                            onOpenDeleteBarcodeConfirm = onOpenDeleteBarcodeConfirm
                        )
                    }

                    CatalogTab.CATEGORIES -> {
                        CategoriesTabSection(
                            uiState = uiState,
                            onOpenCreateCategoryDialog = onOpenCreateCategoryDialog,
                            onOpenEditCategoryDialog = onOpenEditCategoryDialog
                        )
                    }

                    CatalogTab.UNITS -> {
                        UnitsTabSection(
                            uiState = uiState,
                            onOpenCreateUnitDialog = onOpenCreateUnitDialog,
                            onOpenEditUnitDialog = onOpenEditUnitDialog
                        )
                    }
                }

                Spacer(modifier = Modifier.height(ErpSpacing.sm))
            }
        }
    }

    CatalogActiveDialogHost(
        uiState = uiState,
        onUpdateProductDraft = onUpdateProductDraft,
        onSubmitProductForm = onSubmitProductForm,
        onConfirmArchiveProduct = onConfirmArchiveProduct,
        onConfirmUnarchiveProduct = onConfirmUnarchiveProduct,
        onUpdateCategoryDraft = onUpdateCategoryDraft,
        onSubmitCategoryForm = onSubmitCategoryForm,
        onUpdateUnitDraft = onUpdateUnitDraft,
        onSubmitUnitForm = onSubmitUnitForm,
        onUpdateConversionDraft = onUpdateConversionDraft,
        onSubmitConversionForm = onSubmitConversionForm,
        onConfirmDeleteConversion = onConfirmDeleteConversion,
        onUpdateBarcodeDraft = onUpdateBarcodeDraft,
        onSubmitBarcodeForm = onSubmitBarcodeForm,
        onConfirmDeleteBarcode = onConfirmDeleteBarcode,
        onDismissDialog = onDismissDialog
    )
}

@Composable
private fun ProductsTabSection(
    uiState: CatalogUiState,
    categoryById: Map<String, ProductCategory>,
    unitById: Map<String, UnitOfMeasure>,
    onSearchQueryChange: (String) -> Unit,
    onArchiveFilterChange: (ProductArchiveFilter) -> Unit,
    onCategoryFilterChange: (String?) -> Unit,
    onSelectProduct: (String) -> Unit,
    onClearSelectedProduct: () -> Unit,
    onRefreshSelectedProductLocks: () -> Unit,
    onOpenCreateProductDialog: () -> Unit,
    onOpenEditProductDialog: (Product) -> Unit,
    onOpenArchiveProductConfirm: (Product) -> Unit,
    onOpenUnarchiveProductConfirm: (Product) -> Unit,
    onOpenAddConversionDialog: (Product) -> Unit,
    onOpenEditConversionDialog: (Product, ProductUnitConversion) -> Unit,
    onOpenDeleteConversionConfirm: (Product, ProductUnitConversion) -> Unit,
    onOpenAddBarcodeDialog: (Product) -> Unit,
    onSetPrimaryBarcode: (String, String) -> Unit,
    onOpenDeleteBarcodeConfirm: (Product, ProductBarcode) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.md)) {
        if (uiState.canManageCatalog) {
            ErpPrimaryButton(
                text = "إضافة صنف جديد",
                icon = Icons.Rounded.Add,
                enabled = !uiState.isSubmitting && uiState.storeCurrency != null,
                onClick = onOpenCreateProductDialog,
                modifier = Modifier.fillMaxWidth(),
                testTag = "catalog_add_product_button"
            )
        }

        ErpTextField(
            value = uiState.searchQuery,
            onValueChange = onSearchQueryChange,
            label = "بحث بالاسم أو رمز الصنف (SKU)",
            leadingIcon = Icons.Rounded.Search,
            testTag = "catalog_search_input"
        )

        // فلتر حالة الأرشفة
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
        ) {
            ProductArchiveFilter.entries.forEach { filter ->
                FilterChip(
                    selected = uiState.archiveFilter == filter,
                    onClick = { onArchiveFilterChange(filter) },
                    label = {
                        Text(
                            text = filter.arabicTitle,
                            style = MaterialTheme.typography.labelMedium
                        )
                    },
                    modifier = Modifier.testTag("catalog_archive_filter_${filter.name.lowercase()}")
                )
            }
        }

        // فلتر التصنيفات
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
        ) {
            FilterChip(
                selected = uiState.selectedCategoryFilterId == null,
                onClick = { onCategoryFilterChange(null) },
                label = { Text("كل التصنيفات", style = MaterialTheme.typography.labelMedium) },
                modifier = Modifier.testTag("catalog_category_filter_all")
            )
            FilterChip(
                selected = uiState.selectedCategoryFilterId == CatalogCategoryFilter.UNCATEGORIZED,
                onClick = { onCategoryFilterChange(CatalogCategoryFilter.UNCATEGORIZED) },
                label = { Text("بدون تصنيف", style = MaterialTheme.typography.labelMedium) },
                modifier = Modifier.testTag("catalog_category_filter_uncategorized")
            )
            uiState.categories.forEach { category ->
                FilterChip(
                    selected = uiState.selectedCategoryFilterId == category.categoryId,
                    onClick = { onCategoryFilterChange(category.categoryId) },
                    label = { Text(category.name, style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.testTag("catalog_category_filter_${category.categoryId}")
                )
            }
        }

        // لوحة تفاصيل الصنف المختار (التحويلات + الباركود + الأقفال + إجراءات الإدارة)
        uiState.selectedProductDetail?.let { detail ->
            ProductDetailPanel(
                uiState = uiState,
                detail = detail,
                unitById = unitById,
                onClose = onClearSelectedProduct,
                onRefreshLocks = onRefreshSelectedProductLocks,
                onEditProduct = { onOpenEditProductDialog(detail.product) },
                onArchiveProduct = { onOpenArchiveProductConfirm(detail.product) },
                onUnarchiveProduct = { onOpenUnarchiveProductConfirm(detail.product) },
                onAddConversion = { onOpenAddConversionDialog(detail.product) },
                onEditConversion = { conv -> onOpenEditConversionDialog(detail.product, conv) },
                onDeleteConversion = { conv -> onOpenDeleteConversionConfirm(detail.product, conv) },
                onAddBarcode = { onOpenAddBarcodeDialog(detail.product) },
                onSetPrimaryBarcode = { barcodeId -> onSetPrimaryBarcode(detail.product.productId, barcodeId) },
                onDeleteBarcode = { barcode -> onOpenDeleteBarcodeConfirm(detail.product, barcode) }
            )
        }

        // قائمة بطاقات الأصناف
        ErpSectionCard(
            title = "قائمة الأصناف (${uiState.products.size})",
            subtitle = "اضغط على أي صنف لعرض تحويلات الوحدات والباركود وإجراءات البطاقة",
            icon = Icons.Rounded.Inventory2
        ) {
            if (uiState.products.isEmpty()) {
                val trimmed = uiState.searchQuery.trim()
                ErpEmptyState(
                    icon = Icons.Rounded.Inventory2,
                    title = if (trimmed.isEmpty()) "لا توجد أصناف ضمن هذا العرض" else "لا توجد أصناف مطابقة لـ \"$trimmed\"",
                    subtitle = if (uiState.canManageCatalog) {
                        "يمكنك إضافة صنف جديد وتحديد وحدته الأساسية وسعر بيعه."
                    } else {
                        "لا توجد أصناف مطابقة لخيارات البحث والترشيح الحالية."
                    }
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
                    uiState.products.forEach { product ->
                        val selectedDetail = uiState.selectedProductDetail
                            ?.takeIf { it.product.productId == product.productId }
                        val isSelected = selectedDetail != null
                        val selectedPrimaryBarcode = selectedDetail
                            ?.barcodes
                            ?.firstOrNull { it.isPrimary }
                        ProductListCard(
                            product = product,
                            categoryName = product.categoryId?.let { categoryById[it]?.name },
                            baseUnitName = unitById[product.baseUnitId]?.nameAr ?: product.baseUnitId,
                            storeCurrency = uiState.storeCurrency,
                            primaryBarcode = selectedPrimaryBarcode,
                            showMissingPrimaryHint = selectedDetail?.hasNoPrimaryBarcodeNotice == true,
                            isSelected = isSelected,
                            onClick = { onSelectProduct(product.productId) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProductListCard(
    product: Product,
    categoryName: String?,
    baseUnitName: String,
    storeCurrency: Currency?,
    primaryBarcode: ProductBarcode?,
    showMissingPrimaryHint: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else ErpBorders.hairline,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ErpSizes.minTouchTarget)
            .clickable(onClick = onClick)
            .testTag("catalog_product_card_${product.productId}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ErpSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = product.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append("SKU: ${product.sku}")
                            append(" • الوحدة: $baseUnitName")
                            if (!categoryName.isNullOrBlank()) {
                                append(" • $categoryName")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = formatCatalogSalePrice(product.defaultSalePrice, storeCurrency),
                        style = ErpTextStyles.moneySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("catalog_product_price_${product.productId}")
                    )
                    Text(
                        text = "سعر البيع",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (product.isArchived) {
                    ErpStatusBadge(
                        text = "مؤرشف",
                        tone = BadgeTone.WARNING,
                        icon = Icons.Rounded.Archive
                    )
                }
                if (product.trackExpiry) {
                    ErpStatusBadge(
                        text = "متتبع للصلاحية (FEFO)",
                        tone = BadgeTone.INFO,
                        icon = Icons.Rounded.Schedule
                    )
                }
                if (primaryBarcode != null) {
                    ErpStatusBadge(
                        text = "باركود أساسي: ${primaryBarcode.barcode}",
                        tone = BadgeTone.SUCCESS,
                        icon = Icons.Rounded.QrCode2
                    )
                } else if (showMissingPrimaryHint) {
                    ErpStatusBadge(
                        text = "بلا باركود أساسي",
                        tone = BadgeTone.WARNING,
                        icon = Icons.Rounded.QrCode2
                    )
                }
            }
        }
    }
}

@Composable
private fun ProductDetailPanel(
    uiState: CatalogUiState,
    detail: CatalogProductDetailState,
    unitById: Map<String, UnitOfMeasure>,
    onClose: () -> Unit,
    onRefreshLocks: () -> Unit,
    onEditProduct: () -> Unit,
    onArchiveProduct: () -> Unit,
    onUnarchiveProduct: () -> Unit,
    onAddConversion: () -> Unit,
    onEditConversion: (ProductUnitConversion) -> Unit,
    onDeleteConversion: (ProductUnitConversion) -> Unit,
    onAddBarcode: () -> Unit,
    onSetPrimaryBarcode: (String) -> Unit,
    onDeleteBarcode: (ProductBarcode) -> Unit
) {
    val product = detail.product
    val primaryBarcode = detail.barcodes.firstOrNull { it.isPrimary }
    val taxLabel = if (product.taxRatePercent != null) {
        "${product.taxRatePercent.stripTrailingZeros().toPlainString()}%"
    } else {
        "وراثة المتجر (${uiState.storeDefaultTaxRatePercent.stripTrailingZeros().toPlainString()}%)"
    }

    ErpSectionCard(
        title = "تفاصيل الصنف: ${product.name}",
        subtitle = "SKU: ${product.sku} • الوحدة الأساسية: ${detail.baseUnitName}" +
            (detail.categoryName?.let { " • التصنيف: $it" } ?: " • بدون تصنيف"),
        icon = Icons.Rounded.Inventory2,
        modifier = Modifier.testTag("catalog_product_detail_panel"),
        headerAction = {
            IconButton(
                onClick = onClose,
                modifier = Modifier.testTag("catalog_close_detail_button")
            ) {
                Icon(imageVector = Icons.Rounded.Close, contentDescription = "إغلاق تفاصيل الصنف")
            }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.md)) {
            // معلومات بطاقة الصنف الأساسية
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(ErpSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DetailKeyValueRow(
                        label = "سعر البيع الافتراضي",
                        value = formatCatalogSalePrice(product.defaultSalePrice, uiState.storeCurrency),
                        valueTestTag = "catalog_detail_sale_price"
                    )
                    DetailKeyValueRow(
                        label = "الضريبة",
                        value = taxLabel
                    )
                    DetailKeyValueRow(
                        label = "حد التنبيه الأدنى",
                        value = "${ArabicFormatters.formatQty(product.minStockLevel)} ${detail.baseUnitName}"
                    )
                    DetailKeyValueRow(
                        label = "الباركود الأساسي",
                        value = primaryBarcode?.barcode ?: "غير معيّن",
                        valueTestTag = "catalog_detail_primary_barcode"
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
                    ) {
                        ErpStatusBadge(
                            text = if (product.isArchived) "مؤرشف" else "نشط",
                            tone = if (product.isArchived) BadgeTone.WARNING else BadgeTone.SUCCESS
                        )
                        ErpStatusBadge(
                            text = if (product.trackExpiry) "متتبع للصلاحية (FEFO)" else "غير متتبع للصلاحية",
                            tone = if (product.trackExpiry) BadgeTone.INFO else BadgeTone.NEUTRAL
                        )
                        if (product.allowFractionalQty) {
                            ErpStatusBadge(text = "يسمح بالكسور", tone = BadgeTone.NEUTRAL)
                        }
                    }
                }
            }

            // أزرار إدارة الصنف (تظهر فقط لمن يملك صلاحية الإدارة)
            if (uiState.canManageCatalog) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
                ) {
                    ErpSecondaryButton(
                        text = "تعديل البطاقة",
                        icon = Icons.Rounded.Edit,
                        enabled = !uiState.isSubmitting && uiState.storeCurrency != null,
                        onClick = onEditProduct,
                        modifier = Modifier.weight(1f),
                        testTag = "catalog_edit_product_button"
                    )
                    if (product.isArchived) {
                        ErpOutlinedButton(
                            text = "إلغاء الأرشفة",
                            icon = Icons.Rounded.Unarchive,
                            enabled = !uiState.isSubmitting,
                            onClick = onUnarchiveProduct,
                            modifier = Modifier.weight(1f),
                            testTag = "catalog_unarchive_product_button"
                        )
                    } else {
                        ErpOutlinedButton(
                            text = "أرشفة الصنف",
                            icon = Icons.Rounded.Archive,
                            enabled = !uiState.isSubmitting,
                            onClick = onArchiveProduct,
                            modifier = Modifier.weight(1f),
                            testTag = "catalog_archive_product_button"
                        )
                    }
                }

                // حالة أقفال الصنف (للمدير/المالك/أمين المخزن فقط)
                if (detail.isLoadingLockInfo) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs),
                        modifier = Modifier.testTag("catalog_lock_info_loading")
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = "جارٍ التحقق من أقفال التعديل...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else if (!detail.lockInfoError.isNullOrBlank()) {
                    ErpAlertStrip(
                        title = "تعذر تحميل أقفال الصنف",
                        description = detail.lockInfoError,
                        tone = BadgeTone.WARNING,
                        icon = Icons.Rounded.Refresh,
                        actionLabel = "إعادة المحاولة",
                        onActionClick = onRefreshLocks,
                        modifier = Modifier.testTag("catalog_lock_info_error")
                    )
                } else if (detail.lockInfo != null && (!detail.editLocks.canEditBaseUnit || !detail.editLocks.canEditTrackExpiry)) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.testTag("catalog_lock_info_summary")
                    ) {
                        detail.editLocks.baseUnitLockReason?.let { reason ->
                            ErpAlertStrip(
                                title = "تعديل الوحدة الأساسية مقفل",
                                description = reason,
                                tone = BadgeTone.INFO,
                                icon = Icons.Rounded.Lock
                            )
                        }
                        detail.editLocks.trackExpiryLockReason?.let { reason ->
                            ErpAlertStrip(
                                title = "تعديل تتبع الصلاحية مقفل",
                                description = reason,
                                tone = BadgeTone.INFO,
                                icon = Icons.Rounded.Lock
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // قسم تحويلات الوحدات
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "تحويلات الوحدات (${detail.conversionStates.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (uiState.canManageCatalog) {
                    val hasAvailableUnits = uiState.availableUnitsForNewConversion(product.productId).isNotEmpty()
                    ErpSecondaryButton(
                        text = "إضافة تحويل",
                        icon = Icons.Rounded.Add,
                        enabled = !uiState.isSubmitting && uiState.storeCurrency != null && hasAvailableUnits,
                        onClick = onAddConversion,
                        testTag = "catalog_add_conversion_button"
                    )
                }
            }

            if (detail.conversionStates.isEmpty()) {
                Text(
                    text = "لا توجد تحويلات وحدات مسجلة.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.xs)) {
                    detail.conversionStates.forEach { convState ->
                        ConversionRowCard(
                            state = convState,
                            storeCurrency = uiState.storeCurrency,
                            canManageCatalog = uiState.canManageCatalog,
                            isSubmitting = uiState.isSubmitting,
                            onEdit = { onEditConversion(convState.conversion) },
                            onDelete = { onDeleteConversion(convState.conversion) }
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // قسم الباركود
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "الباركود (${detail.barcodes.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (uiState.canManageCatalog) {
                    ErpSecondaryButton(
                        text = "إضافة باركود",
                        icon = Icons.Rounded.QrCode2,
                        enabled = !uiState.isSubmitting,
                        onClick = onAddBarcode,
                        testTag = "catalog_add_barcode_button"
                    )
                }
            }

            if (detail.hasNoPrimaryBarcodeNotice) {
                ErpAlertStrip(
                    title = "لا يوجد باركود أساسي حالياً",
                    description = "يمكنك الاستمرار بالتشغيل أو تعيين أحد الباركودات المسجلة أدناه كباركود أساسي.",
                    tone = BadgeTone.WARNING,
                    icon = Icons.Rounded.QrCode2,
                    modifier = Modifier.testTag("catalog_no_primary_barcode_notice")
                )
            }

            if (detail.barcodes.isEmpty()) {
                Text(
                    text = "لا توجد باركودات مسجلة لهذا الصنف.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("catalog_barcodes_empty")
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.xs)) {
                    detail.barcodes.forEach { barcode ->
                        val unitLabel = unitById[barcode.unitId]?.nameAr ?: barcode.unitId
                        BarcodeRowCard(
                            barcode = barcode,
                            unitLabel = unitLabel,
                            canManageCatalog = uiState.canManageCatalog,
                            isSubmitting = uiState.isSubmitting,
                            onSetPrimary = { onSetPrimaryBarcode(barcode.barcodeId) },
                            onDelete = { onDeleteBarcode(barcode) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversionRowCard(
    state: ConversionActionState,
    storeCurrency: Currency?,
    canManageCatalog: Boolean,
    isSubmitting: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val conv = state.conversion
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("catalog_conversion_row_${conv.conversionId}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ErpSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${state.unitName} (${state.unitCode})",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "المعامل: ${ArabicFormatters.formatQty(conv.factorToBase)} • سعر البيع: ${formatCatalogSalePrice(conv.salePrice, storeCurrency)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (canManageCatalog) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onEdit,
                            enabled = !isSubmitting && storeCurrency != null,
                            modifier = Modifier.testTag("catalog_edit_conversion_${conv.conversionId}")
                        ) {
                            Icon(imageVector = Icons.Rounded.Edit, contentDescription = "تعديل التحويل")
                        }
                        if (!conv.isBaseUnit) {
                            IconButton(
                                onClick = onDelete,
                                enabled = !isSubmitting && state.canDelete,
                                modifier = Modifier.testTag("catalog_delete_conversion_${conv.conversionId}")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "حذف التحويل غير المستخدم",
                                    tint = if (state.canDelete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
            ) {
                if (conv.isBaseUnit) {
                    ErpStatusBadge(text = "الوحدة الأساسية", tone = BadgeTone.INFO)
                }
                if (conv.isDefaultPurchaseUnit) {
                    ErpStatusBadge(text = "افتراضي للشراء", tone = BadgeTone.NEUTRAL)
                }
                if (conv.isDefaultSaleUnit) {
                    ErpStatusBadge(text = "افتراضي للبيع", tone = BadgeTone.SUCCESS)
                }
            }

            if (canManageCatalog && !conv.isBaseUnit && !state.canDelete && !state.deleteLockReason.isNullOrBlank()) {
                Text(
                    text = state.deleteLockReason,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun BarcodeRowCard(
    barcode: ProductBarcode,
    unitLabel: String,
    canManageCatalog: Boolean,
    isSubmitting: Boolean,
    onSetPrimary: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("catalog_barcode_row_${barcode.barcodeId}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ErpSpacing.sm, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
                ) {
                    Text(
                        text = barcode.barcode,
                        style = ErpTextStyles.moneySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (barcode.isPrimary) {
                        ErpStatusBadge(
                            text = "أساسي",
                            tone = BadgeTone.SUCCESS,
                            icon = Icons.Rounded.Star
                        )
                    }
                }
                Text(
                    text = "الوحدة: $unitLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (canManageCatalog) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!barcode.isPrimary) {
                        IconButton(
                            onClick = onSetPrimary,
                            enabled = !isSubmitting,
                            modifier = Modifier.testTag("catalog_set_primary_barcode_${barcode.barcodeId}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = "تعيين كباركود أساسي",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    IconButton(
                        onClick = onDelete,
                        enabled = !isSubmitting,
                        modifier = Modifier.testTag("catalog_delete_barcode_${barcode.barcodeId}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "حذف الباركود",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoriesTabSection(
    uiState: CatalogUiState,
    onOpenCreateCategoryDialog: (String?) -> Unit,
    onOpenEditCategoryDialog: (ProductCategory) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.md)) {
        if (uiState.canManageCatalog) {
            ErpPrimaryButton(
                text = "إضافة تصنيف جديد",
                icon = Icons.Rounded.Add,
                enabled = !uiState.isSubmitting,
                onClick = { onOpenCreateCategoryDialog(null) },
                modifier = Modifier.fillMaxWidth(),
                testTag = "catalog_add_category_button"
            )
        }

        ErpSectionCard(
            title = "شجرة التصنيفات (${uiState.hierarchicalCategories.size})",
            subtitle = "عرض هرمي للتصنيفات الرئيسية والفرعية وعدد الأصناف المرتبطة",
            icon = Icons.Rounded.Category
        ) {
            if (uiState.hierarchicalCategories.isEmpty()) {
                ErpEmptyState(
                    icon = Icons.Rounded.Category,
                    title = "لا توجد تصنيفات مسجلة بعد",
                    subtitle = "أضف تصنيفات لتنظيم الأصناف وتسهيل البحث والتصفح."
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.xs)) {
                    uiState.hierarchicalCategories.forEach { row ->
                        val indentDp = (row.depth.coerceAtMost(4) * 16).dp
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = indentDp)
                                .testTag("catalog_category_row_${row.category.categoryId}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = ErpSpacing.sm, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = row.category.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    val subMeta = buildString {
                                        if (!row.parentName.isNullOrBlank()) {
                                            append("الأب: ${row.parentName} • ")
                                        }
                                        append("الأصناف: ${row.productCount}")
                                    }
                                    Text(
                                        text = subMeta,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (!row.category.isActive) {
                                        ErpStatusBadge(text = "غير نشط", tone = BadgeTone.NEUTRAL)
                                    }
                                }

                                if (uiState.canManageCatalog) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (row.category.isActive) {
                                            IconButton(
                                                onClick = { onOpenCreateCategoryDialog(row.category.categoryId) },
                                                enabled = !uiState.isSubmitting,
                                                modifier = Modifier.testTag("catalog_add_subcategory_${row.category.categoryId}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Add,
                                                    contentDescription = "إضافة تصنيف فرعي"
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = { onOpenEditCategoryDialog(row.category) },
                                            enabled = !uiState.isSubmitting,
                                            modifier = Modifier.testTag("catalog_edit_category_${row.category.categoryId}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Edit,
                                                contentDescription = "تعديل التصنيف"
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnitsTabSection(
    uiState: CatalogUiState,
    onOpenCreateUnitDialog: () -> Unit,
    onOpenEditUnitDialog: (UnitOfMeasure) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.md)) {
        if (uiState.canManageCatalog) {
            ErpPrimaryButton(
                text = "إضافة وحدة قياس جديدة",
                icon = Icons.Rounded.Add,
                enabled = !uiState.isSubmitting,
                onClick = onOpenCreateUnitDialog,
                modifier = Modifier.fillMaxWidth(),
                testTag = "catalog_add_unit_button"
            )
        }

        ErpSectionCard(
            title = "وحدات القياس (${uiState.units.size})",
            subtitle = "الوحدات المعتمدة للأصناف وتحويلات العبوات (بدون تعطيل — قرار E5)",
            icon = Icons.Rounded.Straighten
        ) {
            if (uiState.units.isEmpty()) {
                ErpEmptyState(
                    icon = Icons.Rounded.Straighten,
                    title = "لا توجد وحدات قياس مسجلة",
                    subtitle = "أضف وحدات القياس الأساسية مثل الحبة والكرتون والكيلو."
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.xs)) {
                    uiState.units.forEach { unit ->
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("catalog_unit_row_${unit.unitId}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = ErpSpacing.sm, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "${unit.nameAr} (${unit.code})",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    ErpStatusBadge(
                                        text = if (unit.allowFractionalQty) "يسمح بالكسور العشرية" else "أعداد صحيحة فقط",
                                        tone = if (unit.allowFractionalQty) BadgeTone.INFO else BadgeTone.NEUTRAL
                                    )
                                }

                                if (uiState.canManageCatalog) {
                                    IconButton(
                                        onClick = { onOpenEditUnitDialog(unit) },
                                        enabled = !uiState.isSubmitting,
                                        modifier = Modifier.testTag("catalog_edit_unit_${unit.unitId}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Edit,
                                            contentDescription = "تعديل وحدة القياس"
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailKeyValueRow(
    label: String,
    value: String,
    valueTestTag: String = ""
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = if (valueTestTag.isNotEmpty()) Modifier.testTag(valueTestTag) else Modifier
        )
    }
}

internal fun formatCatalogSalePrice(amount: BigDecimal, currency: Currency?): String {
    val money = Money.of(amount)
    return if (currency != null) {
        ArabicFormatters.formatMoneyWithCurrency(money, currency)
    } else {
        "${money.toFormattedString()} (العملة غير محددة)"
    }
}
