package com.example.ui.screens.inventory

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.EventBusy
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.money.Money
import com.example.core.util.ArabicFormatters
import com.example.domain.model.BatchConsistencyStatus
import com.example.domain.model.Currency
import com.example.domain.model.ProductBatch
import com.example.domain.model.ProductBatchConsistencyReport
import com.example.ui.components.BadgeTone
import com.example.ui.components.ErpAlertStrip
import com.example.ui.components.ErpEmptyState
import com.example.ui.components.ErpKpiCard
import com.example.ui.components.ErpOutlinedButton
import com.example.ui.components.ErpPageHeader
import com.example.ui.components.ErpSecondaryButton
import com.example.ui.components.ErpSectionCard
import com.example.ui.components.ErpStatusBadge
import com.example.ui.components.ErpTextField
import com.example.ui.theme.ErpBorders
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import com.example.ui.theme.ErpTextStyles
import com.example.ui.theme.ErpTheme

@Composable
fun InventoryScreen(
    viewModel: InventoryViewModel,
    onOpenSettings: () -> Unit,
    onOpenCatalog: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    InventoryScreenContent(
        uiState = uiState,
        onSearchQueryChange = viewModel::onSearchQueryChange,
        onFilterChange = viewModel::onFilterChange,
        onSelectWarehouse = viewModel::onSelectWarehouse,
        onSelectProduct = viewModel::onSelectProduct,
        onDismissProductDetail = viewModel::onDismissProductDetail,
        onOpenSettings = onOpenSettings,
        onOpenCatalog = onOpenCatalog
    )
}

@Composable
fun InventoryScreenContent(
    uiState: InventoryUiState,
    onSearchQueryChange: (String) -> Unit,
    onFilterChange: (InventoryFilter) -> Unit,
    onSelectWarehouse: (String) -> Unit,
    onSelectProduct: (String) -> Unit,
    onDismissProductDetail: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenCatalog: () -> Unit = {}
) {
    val currency = uiState.storeCurrency

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = ErpSizes.maxContentWidth)
                .verticalScroll(rememberScrollState())
                .padding(ErpSpacing.screenPadding)
                .testTag("inventory_screen"),
            verticalArrangement = Arrangement.spacedBy(ErpSpacing.sectionGap)
        ) {
            ErpPageHeader(
                title = "الأصناف والمخزون",
                subtitle = "إدارة الأرصدة وتتبع دفعات الصلاحية بترتيب FEFO وتقييم WAC",
                badge = {
                    ErpStatusBadge(
                        text = "حد التنبيه: ${uiState.lowStockAlertThreshold}",
                        tone = BadgeTone.INFO
                    )
                }
            )

            if (uiState.isRecoveryUnverified) {
                ErpAlertStrip(
                    title = "المخزون محجوب مؤقتاً لحماية البيانات",
                    description = "تعذّر التحقق من تعافي قاعدة البيانات؛ تم إخفاء بيانات المخزون والتكاليف تلقائياً حتى إتمام الاستعادة الموثقة.",
                    tone = BadgeTone.ERROR,
                    icon = Icons.Rounded.Lock,
                    modifier = Modifier.testTag("inventory_recovery_banner")
                )
                return@Column
            }

            if (uiState.activeUser?.isActive == true) {
                ErpSecondaryButton(
                    text = "إدارة دليل الأصناف والتصنيفات والوحدات",
                    icon = Icons.Rounded.Category,
                    onClick = onOpenCatalog,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "inventory_open_catalog_button"
                )
            }

            if (uiState.warehouses.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
                ) {
                    uiState.warehouses.forEach { warehouse ->
                        FilterChip(
                            selected = uiState.selectedWarehouseId == warehouse.warehouseId,
                            onClick = { onSelectWarehouse(warehouse.warehouseId) },
                            label = {
                                Text(
                                    text = warehouse.name,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            modifier = Modifier.testTag("inventory_warehouse_chip_${warehouse.warehouseId}")
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
            ) {
                ErpKpiCard(
                    label = "إجمالي الأصناف",
                    value = uiState.totalProductCount.toString(),
                    helperText = "نقص مخزون: ${uiState.lowStockCount} صنف",
                    icon = Icons.Rounded.Inventory2,
                    modifier = Modifier.weight(1f),
                    testTag = "inventory_total_products_kpi"
                )
                if (uiState.canViewProductCost && uiState.totalInventoryCostValue != null) {
                    val formattedCost = ArabicFormatters.formatMoneyWithCurrency(
                        Money.of(uiState.totalInventoryCostValue),
                        currency
                    )
                    ErpKpiCard(
                        label = "قيمة المخزون بالتكلفة (WAC)",
                        value = formattedCost,
                        helperText = "عملة التقييم: ${currency.code}",
                        icon = Icons.Rounded.AccountBalanceWallet,
                        modifier = Modifier.weight(1f),
                        testTag = "inventory_total_cost_value"
                    )
                } else {
                    ErpKpiCard(
                        label = "أصناف بتتبع صلاحية",
                        value = uiState.trackedExpiryCount.toString(),
                        helperText = "ترتيب الصرف: FEFO",
                        icon = Icons.Rounded.Schedule,
                        accentColor = ErpTheme.semanticColors.info,
                        modifier = Modifier.weight(1f),
                        testTag = "inventory_tracked_expiry_kpi"
                    )
                }
            }

            ErpTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChange,
                label = "بحث في الأصناف بالاسم أو الرمز",
                leadingIcon = Icons.Rounded.Search,
                testTag = "inventory_search_input"
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
            ) {
                InventoryFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = uiState.activeFilter == filter,
                        onClick = { onFilterChange(filter) },
                        label = {
                            Text(
                                text = filter.arabicTitle,
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        modifier = Modifier.testTag("inventory_filter_${filter.name.lowercase()}")
                    )
                }
            }

            uiState.selectedProductDetail?.let { detail ->
                InventoryBatchDetailSection(
                    detail = detail,
                    expiryAlertDaysBefore = uiState.expiryAlertDaysBefore,
                    onDismiss = onDismissProductDetail
                )
            }

            ErpSectionCard(
                title = "دليل الأصناف والأرصدة",
                subtitle = "اضغط على أي صنف لاستعراض دفعات الصلاحية بترتيب FEFO",
                icon = Icons.Rounded.Inventory2
            ) {
                if (uiState.rows.isEmpty()) {
                    val trimmed = uiState.searchQuery.trim()
                    ErpEmptyState(
                        icon = Icons.Rounded.Inventory2,
                        title = if (trimmed.isEmpty()) {
                            "المخزون فارغ حالياً"
                        } else {
                            "لا توجد أصناف مطابقة لـ \"$trimmed\""
                        },
                        subtitle = "ستظهر الأصناف وأرصدتها ودفعات الصلاحية هنا فور إضافتها للمستودع، ويمكنك ضبط حد تنبيه النقص من الإعدادات.",
                        actionButton = {
                            ErpOutlinedButton(
                                text = "ضبط حد تنبيه المخزون (${uiState.lowStockAlertThreshold})",
                                icon = Icons.Rounded.Settings,
                                onClick = onOpenSettings
                            )
                        }
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
                        uiState.rows.forEach { row ->
                            InventoryProductRowCard(
                                row = row,
                                currency = currency,
                                canViewProductCost = uiState.canViewProductCost,
                                isSelected = uiState.selectedProductDetail?.product?.productId == row.product.productId,
                                onClick = { onSelectProduct(row.product.productId) }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(ErpSpacing.sm))
        }
    }
}

@Composable
private fun InventoryProductRowCard(
    row: InventoryStockRow,
    currency: Currency,
    canViewProductCost: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val borderColor = if (isSelected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(if (isSelected) 1.5.dp else ErpBorders.hairline, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ErpSizes.minTouchTarget)
            .clickable(onClick = onClick)
            .testTag("inventory_product_row_${row.product.productId}")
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = row.product.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "SKU: ${row.product.sku} • الوحدة: ${row.baseUnitName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${ArabicFormatters.formatQty(row.qtyOnHand)} ${row.baseUnitName}",
                        style = ErpTextStyles.moneySmall,
                        fontWeight = FontWeight.Bold,
                        color = if (row.isLowStock) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "سعر البيع: ${ArabicFormatters.formatMoneyWithCurrency(Money.of(row.product.defaultSalePrice), currency)}",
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
                if (row.product.trackExpiry) {
                    ErpStatusBadge(
                        text = "متتبع للصلاحية (FEFO)",
                        tone = BadgeTone.INFO,
                        icon = Icons.Rounded.Schedule
                    )
                } else {
                    ErpStatusBadge(text = "غير متتبع للصلاحية", tone = BadgeTone.NEUTRAL)
                }
                if (row.isLowStock) {
                    ErpStatusBadge(
                        text = "نقص مخزون",
                        tone = BadgeTone.WARNING,
                        icon = Icons.Rounded.WarningAmber
                    )
                }
            }

            if (canViewProductCost && row.weightedAverageCost != null && row.totalStockValue != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "متوسط التكلفة (WAC): ${ArabicFormatters.formatMoneyWithCurrency(Money.of(row.weightedAverageCost), currency)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("inventory_wac_${row.product.productId}")
                    )
                    Text(
                        text = "القيمة الدفترية: ${ArabicFormatters.formatMoneyWithCurrency(Money.of(row.totalStockValue), currency)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("inventory_cost_value_${row.product.productId}")
                    )
                }
            }
        }
    }
}

@Composable
private fun InventoryBatchDetailSection(
    detail: InventoryProductBatchDetailState,
    expiryAlertDaysBefore: Int,
    onDismiss: () -> Unit
) {
    ErpSectionCard(
        title = "تفاصيل دفعات FEFO: ${detail.product.name}",
        subtitle = "المستودع: ${detail.warehouseName} • تاريخ الفحص: ${ArabicFormatters.formatEpochDay(detail.todayEpochDay)}",
        icon = Icons.AutoMirrored.Rounded.FactCheck,
        modifier = Modifier.testTag("inventory_batch_detail_panel"),
        headerAction = {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("inventory_close_detail_button")
            ) {
                Icon(imageVector = Icons.Rounded.Close, contentDescription = "إغلاق تفاصيل الدفعات")
            }
        }
    ) {
        if (!detail.canReadValidBatches) {
            ErpAlertStrip(
                title = "عرض الدفعات غير متاح لهذا الدور",
                description = "دورك الحالي للعرض التشغيلي الأساسي فقط ولا يتضمن صلاحية قراءة أو تدقيق دفعات الصلاحية.",
                tone = BadgeTone.INFO,
                icon = Icons.Rounded.Lock,
                modifier = Modifier.testTag("inventory_batch_restricted_notice")
            )
            return@ErpSectionCard
        }

        if (detail.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = ErpSpacing.md),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
            return@ErpSectionCard
        }

        if (!detail.errorMessage.isNullOrBlank()) {
            ErpAlertStrip(
                title = "تعذر تحميل جزء من بيانات الدفعات",
                description = detail.errorMessage,
                tone = BadgeTone.ERROR,
                icon = Icons.Rounded.WarningAmber
            )
            Spacer(modifier = Modifier.height(ErpSpacing.xs))
        }

        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
            if (detail.canAuditBatches && detail.consistencyReport != null) {
                BatchConsistencyBadgeRow(report = detail.consistencyReport)
            }

            Text(
                text = "الدفعات الصالحة مرتبة حسب الأقرب انتهاءً (FEFO) — (${detail.validBatches.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            if (detail.validBatches.isEmpty()) {
                Text(
                    text = if (detail.product.trackExpiry) {
                        "لا توجد دفعات صالحة متبقية حالياً لهذا الصنف في هذا المستودع."
                    } else {
                        "هذا الصنف غير متتبع لتواريخ الصلاحية."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                detail.validBatches.forEach { batch ->
                    BatchRowItem(
                        batch = batch,
                        baseUnitName = detail.baseUnitName,
                        todayEpochDay = detail.todayEpochDay,
                        expiryAlertDaysBefore = expiryAlertDaysBefore,
                        isExpired = false
                    )
                }
            }

            if (detail.canAuditBatches) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = "الدفعات المنتهية الصلاحية (مستبعدة تلقائياً من البيع) — (${detail.expiredBatches.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("inventory_expired_batches_section")
                )
                if (detail.expiredBatches.isEmpty()) {
                    Text(
                        text = "لا توجد دفعات منتهية الصلاحية مسجلة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    detail.expiredBatches.forEach { batch ->
                        BatchRowItem(
                            batch = batch,
                            baseUnitName = detail.baseUnitName,
                            todayEpochDay = detail.todayEpochDay,
                            expiryAlertDaysBefore = expiryAlertDaysBefore,
                            isExpired = true
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchConsistencyBadgeRow(report: ProductBatchConsistencyReport) {
    val (label, tone) = when (report.status) {
        BatchConsistencyStatus.MATCH -> "اتساق الدفعات مع الرصيد الدفتري: مطابق" to BadgeTone.SUCCESS
        BatchConsistencyStatus.NOT_TRACKED -> "حالة الدفعات: صنف غير متتبع للصلاحية" to BadgeTone.NEUTRAL
        BatchConsistencyStatus.MISMATCH -> "تحذير اتساق: فرق بين الدفعات والرصيد الدفتري (${ArabicFormatters.formatQty(report.difference)})" to BadgeTone.ERROR
        BatchConsistencyStatus.MISSING_DATA -> "تحذير اتساق: نقص سجلات دفعات مقابل الرصيد" to BadgeTone.WARNING
        BatchConsistencyStatus.NEGATIVE_QUANTITY -> "تحذير حرج: رصيد دفعة سالب" to BadgeTone.ERROR
        BatchConsistencyStatus.INVALID_PRECISION -> "تحذير حرج: دقة عشرية غير مطابقة" to BadgeTone.ERROR
        BatchConsistencyStatus.UNEXPECTED_BATCH_DATA -> "تنبيه: توجد دفعات لصنف غير متتبع" to BadgeTone.WARNING
    }
    ErpStatusBadge(
        text = label,
        tone = tone,
        icon = Icons.AutoMirrored.Rounded.FactCheck,
        modifier = Modifier.testTag("inventory_consistency_badge")
    )
}

@Composable
private fun BatchRowItem(
    batch: ProductBatch,
    baseUnitName: String,
    todayEpochDay: Long,
    expiryAlertDaysBefore: Int,
    isExpired: Boolean
) {
    val daysRemaining = batch.expiryDateEpochDay - todayEpochDay
    val isNearExpiry = !isExpired && daysRemaining in 0L..expiryAlertDaysBefore.toLong()
    val tone = when {
        isExpired -> BadgeTone.ERROR
        isNearExpiry -> BadgeTone.WARNING
        else -> BadgeTone.SUCCESS
    }
    val statusText = when {
        isExpired -> "منتهية الصلاحية"
        daysRemaining == 0L -> "تنتهي اليوم"
        isNearExpiry -> "قريبة الانتهاء ($daysRemaining يوم)"
        else -> "صالحة ($daysRemaining يوم)"
    }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("inventory_batch_item_${batch.batchNumber}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ErpSpacing.sm, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "دفعة: ${batch.batchNumber}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "الانتهاء: ${ArabicFormatters.formatEpochDay(batch.expiryDateEpochDay)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "${ArabicFormatters.formatQty(batch.qtyRemaining)} $baseUnitName",
                    style = ErpTextStyles.moneySmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                ErpStatusBadge(
                    text = statusText,
                    tone = tone,
                    icon = if (isExpired) Icons.Rounded.EventBusy else Icons.Rounded.Schedule
                )
            }
        }
    }
}
