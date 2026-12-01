package com.example.ui.screens.audit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.util.ArabicFormatters
import com.example.domain.model.AuditEntityType
import com.example.domain.model.AuditLog
import com.example.domain.model.Currency
import com.example.ui.components.ErpDataTable
import com.example.ui.components.ErpEmptyState
import com.example.ui.components.ErpPageHeader
import com.example.ui.components.ErpSectionCard
import com.example.ui.components.ErpTableColumn
import com.example.ui.components.ErpTextField
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import com.example.ui.theme.ErpTextStyles

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AuditLogScreen(
    viewModel: AuditLogViewModel
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var inspectedLog by remember { mutableStateOf<AuditLog?>(null) }
    val storeCurrency = state.store?.currency ?: Currency.SAR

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
                .testTag("audit_log_screen"),
            verticalArrangement = Arrangement.spacedBy(ErpSpacing.sectionGap)
        ) {
            ErpPageHeader(
                title = stringResource(id = R.string.audit_title),
                subtitle = stringResource(id = R.string.audit_subtitle)
            )

            if (!state.isLoading && !state.canViewAuditLog) {
                ErpSectionCard(
                    title = "الوصول مقيّد بالصلاحيات",
                    icon = Icons.Rounded.Lock
                ) {
                    ErpEmptyState(
                        icon = Icons.Rounded.Lock,
                        title = "لا تملك صلاحية استعراض سجل التدقيق",
                        subtitle = "استعراض سجل التدقيق المحاسبي متاح للمالك، المدير، أو المحاسب فقط."
                    )
                }
                return@Column
            }

            ErpTextField(
                value = state.searchQuery,
                onValueChange = viewModel::onSearchQueryChanged,
                label = "بحث في سجل التدقيق (العملية، المنفّذ، التفاصيل)",
                leadingIcon = Icons.Rounded.Search,
                testTag = "audit_search_input"
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = state.selectedFilter == null,
                    onClick = { viewModel.onFilterSelected(null) },
                    label = { Text("الكل", style = MaterialTheme.typography.labelMedium) }
                )
                AuditEntityType.entries.forEach { entityType ->
                    FilterChip(
                        selected = state.selectedFilter == entityType,
                        onClick = { viewModel.onFilterSelected(entityType) },
                        label = { Text(entityType.arabicTitle, style = MaterialTheme.typography.labelMedium) }
                    )
                }
            }

            ErpSectionCard(
                title = "السجل المحاسبي الموثّق (${state.logs.size})",
                subtitle = "اضغط على أي صف لعرض تفاصيل القيد والمبلغ المالي والمرجع",
                icon = Icons.AutoMirrored.Rounded.FactCheck
            ) {
                val columns = remember(storeCurrency) {
                    listOf(
                        ErpTableColumn<AuditLog>(
                            header = "العملية",
                            weight = 1.3f,
                            valueProvider = { it.action.arabicTitle }
                        ),
                        ErpTableColumn<AuditLog>(
                            header = "المنفّذ",
                            weight = 1.0f,
                            valueProvider = { it.actorName }
                        ),
                        ErpTableColumn<AuditLog>(
                            header = "الأثر المالي",
                            weight = 1.1f,
                            isNumeric = true,
                            align = TextAlign.End,
                            valueProvider = { log ->
                                log.financialAmount?.let {
                                    ArabicFormatters.formatMoneyWithCurrency(it, storeCurrency)
                                } ?: "—"
                            }
                        ),
                        ErpTableColumn<AuditLog>(
                            header = "الوقت",
                            weight = 1.1f,
                            isNumeric = true,
                            align = TextAlign.End,
                            valueProvider = { ArabicFormatters.formatDateTime(it.timestamp) }
                        )
                    )
                }

                ErpDataTable(
                    columns = columns,
                    rows = state.logs,
                    emptyTitle = "لا توجد سجلات مطابقة",
                    emptySubtitle = "جرّب إزالة الفلاتر أو تعديل عبارة البحث.",
                    onRowClick = { inspectedLog = it }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    inspectedLog?.let { log ->
        AlertDialog(
            onDismissRequest = { inspectedLog = null },
            title = { Text(log.action.arabicTitle, style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AuditDetailLine("معرّف السجل", log.logId, isCode = true)
                    AuditDetailLine("نطاق المتجر", log.storeId, isCode = true)
                    AuditDetailLine("المنفّذ", "${log.actorName} (${log.actorRole.arabicTitle})")
                    AuditDetailLine("القسم", log.entityType.arabicTitle)
                    AuditDetailLine("التاريخ والوقت", ArabicFormatters.formatDateTime(log.timestamp), isCode = true)
                    log.financialAmount?.let { amount ->
                        AuditDetailLine(
                            "القيمة المالية (BigDecimal)",
                            ArabicFormatters.formatMoneyWithCurrency(amount, storeCurrency),
                            isCode = true
                        )
                    }
                    Text(
                        text = "التفاصيل:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = log.summary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { inspectedLog = null }) {
                    Text("إغلاق", style = MaterialTheme.typography.labelLarge)
                }
            }
        )
    }
}

@Composable
private fun AuditDetailLine(label: String, value: String, isCode: Boolean = false) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = if (isCode) ErpTextStyles.codeLabel else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
