package com.example.ui.screens.pos

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.AddShoppingCart
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PointOfSale
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.money.Money
import com.example.core.util.ArabicFormatters
import com.example.domain.model.Currency
import com.example.ui.components.BadgeTone
import com.example.ui.components.ErpAlertStrip
import com.example.ui.components.ErpEmptyState
import com.example.ui.components.ErpOutlinedButton
import com.example.ui.components.ErpPageHeader
import com.example.ui.components.ErpPrimaryButton
import com.example.ui.components.ErpSecondaryButton
import com.example.ui.components.ErpSectionCard
import com.example.ui.components.ErpStatusBadge
import com.example.ui.components.ErpTextField
import com.example.ui.theme.ErpBorders
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import com.example.ui.theme.ErpTextStyles

@Composable
fun PosScreen(
    viewModel: PosViewModel,
    onOpenSettings: () -> Unit,
    onOpenInventory: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    PosScreenContent(
        uiState = uiState,
        onSearchQueryChange = viewModel::onSearchQueryChange,
        onSelectWarehouse = viewModel::onSelectWarehouse,
        onAddProductToCart = viewModel::onAddProductToCart,
        onUpdateLineQty = viewModel::onUpdateLineQty,
        onUpdateLineUnit = viewModel::onUpdateLineUnit,
        onRemoveLine = viewModel::onRemoveLine,
        onClearCart = viewModel::onClearCart,
        onNotesChange = viewModel::onNotesChange,
        onSubmitSale = viewModel::submitSale,
        onRetryPendingSale = viewModel::retryPendingSale,
        onDismissError = viewModel::onDismissError,
        onDismissLastPostedSale = viewModel::onDismissLastPostedSale,
        onOpenSettings = onOpenSettings,
        onOpenInventory = onOpenInventory,
        onBarcodeInputChange = viewModel::onBarcodeInputChange,
        onSubmitBarcode = viewModel::onSubmitBarcodeInput,
        onDismissBarcodeError = viewModel::onDismissBarcodeError
    )
}

@Composable
fun PosScreenContent(
    uiState: PosUiState,
    onSearchQueryChange: (String) -> Unit,
    onSelectWarehouse: (String) -> Unit,
    onAddProductToCart: (String) -> Unit,
    onUpdateLineQty: (String, String) -> Unit,
    onUpdateLineUnit: (String, String) -> Unit,
    onRemoveLine: (String) -> Unit,
    onClearCart: () -> Unit,
    onNotesChange: (String) -> Unit,
    onSubmitSale: () -> Unit,
    onRetryPendingSale: () -> Unit,
    onDismissError: () -> Unit,
    onDismissLastPostedSale: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenInventory: () -> Unit,
    onBarcodeInputChange: (String) -> Unit = {},
    onSubmitBarcode: () -> Unit = {},
    onDismissBarcodeError: () -> Unit = {}
) {
    val currency = uiState.storeCurrency
    val taxRateDisplay = uiState.storeDefaultTaxRatePercent.stripTrailingZeros().toPlainString()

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
                .testTag("pos_screen"),
            verticalArrangement = Arrangement.spacedBy(ErpSpacing.sectionGap)
        ) {
            ErpPageHeader(
                title = "نقطة البيع (الكاشير)",
                subtitle = "المستخدم النشط: ${uiState.activeUser?.fullName ?: "-"} • العملة: ${currency.arabicName}",
                badge = {
                    ErpStatusBadge(text = "ضريبة افتراضية $taxRateDisplay%", tone = BadgeTone.INFO)
                }
            )

            if (uiState.isRecoveryUnverified) {
                ErpAlertStrip(
                    title = "نقطة البيع مقفولة لحماية البيانات",
                    description = "تعذّر التحقق من تعافي قاعدة البيانات؛ تم حجب البيع وتصفير السلة وبيانات التكلفة تلقائياً.",
                    tone = BadgeTone.ERROR,
                    icon = Icons.Rounded.Lock,
                    modifier = Modifier.testTag("pos_recovery_banner")
                )
                return@Column
            }

            if (!uiState.canRecordSales && uiState.activeUser != null) {
                ErpAlertStrip(
                    title = "وضع القراءة فقط — لا تملك صلاحية تنفيذ البيع",
                    description = "دورك الحالي (${uiState.activeUser.role.arabicTitle}) لا يتضمن صلاحية تنفيذ صرف المبيعات أو تخطيط دفعات FEFO.",
                    tone = BadgeTone.WARNING,
                    icon = Icons.Rounded.Lock,
                    modifier = Modifier.testTag("pos_read_only_role_banner")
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
                            enabled = !uiState.isSubmitting,
                            label = { Text(warehouse.name, style = MaterialTheme.typography.labelMedium) },
                            modifier = Modifier.testTag("pos_warehouse_chip_${warehouse.warehouseId}")
                        )
                    }
                }
            }

            uiState.lastError?.let { error ->
                ErpAlertStrip(
                    title = "تعذر إتمام العملية",
                    description = error.message,
                    tone = BadgeTone.ERROR,
                    icon = Icons.Rounded.ErrorOutline,
                    actionLabel = if (uiState.canRetryPendingSale) "إعادة المحاولة" else "إغلاق",
                    onActionClick = if (uiState.canRetryPendingSale) onRetryPendingSale else onDismissError,
                    modifier = Modifier.testTag("pos_error_banner")
                )
            }

            uiState.lastPostedSale?.let { summary ->
                PosDispatchSummaryCard(
                    summary = summary,
                    canViewCosts = uiState.canViewCosts,
                    onDismiss = onDismissLastPostedSale
                )
            }

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isWide = maxWidth >= 680.dp
                if (isWide) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ErpSpacing.md)
                    ) {
                        PosCatalogSection(
                            uiState = uiState,
                            currency = currency,
                            onSearchQueryChange = onSearchQueryChange,
                            onBarcodeInputChange = onBarcodeInputChange,
                            onSubmitBarcode = onSubmitBarcode,
                            onDismissBarcodeError = onDismissBarcodeError,
                            onAddProductToCart = onAddProductToCart,
                            onOpenInventory = onOpenInventory,
                            modifier = Modifier.weight(1.25f)
                        )
                        PosCartAndSummarySection(
                            uiState = uiState,
                            currency = currency,
                            onUpdateLineQty = onUpdateLineQty,
                            onUpdateLineUnit = onUpdateLineUnit,
                            onRemoveLine = onRemoveLine,
                            onClearCart = onClearCart,
                            onNotesChange = onNotesChange,
                            onSubmitSale = onSubmitSale,
                            onRetryPendingSale = onRetryPendingSale,
                            onOpenSettings = onOpenSettings,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.md)) {
                        PosCatalogSection(
                            uiState = uiState,
                            currency = currency,
                            onSearchQueryChange = onSearchQueryChange,
                            onBarcodeInputChange = onBarcodeInputChange,
                            onSubmitBarcode = onSubmitBarcode,
                            onDismissBarcodeError = onDismissBarcodeError,
                            onAddProductToCart = onAddProductToCart,
                            onOpenInventory = onOpenInventory,
                            modifier = Modifier.fillMaxWidth()
                        )
                        PosCartAndSummarySection(
                            uiState = uiState,
                            currency = currency,
                            onUpdateLineQty = onUpdateLineQty,
                            onUpdateLineUnit = onUpdateLineUnit,
                            onRemoveLine = onRemoveLine,
                            onClearCart = onClearCart,
                            onNotesChange = onNotesChange,
                            onSubmitSale = onSubmitSale,
                            onRetryPendingSale = onRetryPendingSale,
                            onOpenSettings = onOpenSettings,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(ErpSpacing.sm))
        }
    }
}

private class BarcodeSubmitDeduplicator(
    private val imeDedupeWindowMs: Long = 350L
) {
    private var suppressNextImeDone: Boolean = false
    private var lastKeyDownSubmitUptimeMs: Long = 0L

    fun onKeyDownSubmit(submit: () -> Unit) {
        suppressNextImeDone = true
        lastKeyDownSubmitUptimeMs = SystemClock.uptimeMillis()
        submit()
    }

    fun onImeDoneSubmit(submit: () -> Unit) {
        val elapsed = SystemClock.uptimeMillis() - lastKeyDownSubmitUptimeMs
        if (suppressNextImeDone && elapsed in 0L..imeDedupeWindowMs) {
            suppressNextImeDone = false
            return
        }
        suppressNextImeDone = false
        submit()
    }

    fun onInputMutated() {
        suppressNextImeDone = false
    }
}

@Composable
private fun PosBarcodeInputBar(
    barcodeInput: String,
    barcodeError: String?,
    isScanning: Boolean,
    enabled: Boolean,
    onBarcodeInputChange: (String) -> Unit,
    onSubmitBarcode: () -> Unit,
    onDismissBarcodeError: () -> Unit
) {
    val deduplicator = remember { BarcodeSubmitDeduplicator() }
    val canSubmit = enabled && barcodeInput.isNotBlank()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ErpSpacing.xxs)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
        ) {
            OutlinedTextField(
                value = barcodeInput,
                onValueChange = { raw ->
                    // D6-B: تنظيف CR/LF دون تنفيذ الإضافة تلقائياً من onValueChange
                    deduplicator.onInputMutated()
                    val cleaned = raw.replace("\r", "").replace("\n", "")
                    onBarcodeInputChange(cleaned)
                },
                label = {
                    Text(
                        text = "مسح أو إدخال الباركود (HID / يدوي)",
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                placeholder = {
                    Text(
                        text = "امسح بالماسح ثم Enter أو أدخل الباركود",
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.QrCodeScanner,
                        contentDescription = "ماسح الباركود"
                    )
                },
                trailingIcon = {
                    if (barcodeInput.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                deduplicator.onInputMutated()
                                onBarcodeInputChange("")
                                onDismissBarcodeError()
                            },
                            enabled = enabled,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("pos_barcode_clear_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "مسح حقل الباركود"
                            )
                        }
                    }
                },
                isError = barcodeError != null,
                singleLine = true,
                enabled = enabled,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (canSubmit) {
                            deduplicator.onImeDoneSubmit(onSubmitBarcode)
                        }
                    }
                ),
                shape = MaterialTheme.shapes.medium,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline
                ),
                modifier = Modifier
                    .weight(1f)
                    .onPreviewKeyEvent { keyEvent ->
                        val isEnterKey = keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter
                        if (!isEnterKey) {
                            false
                        } else {
                            if (keyEvent.type == KeyEventType.KeyDown &&
                                keyEvent.nativeKeyEvent.repeatCount == 0 &&
                                canSubmit
                            ) {
                                deduplicator.onKeyDownSubmit(onSubmitBarcode)
                            }
                            // استهلاك KeyDown وKeyUp وrepeatCount > 0 لمنع التكرار أو التسرب
                            true
                        }
                    }
                    .testTag("pos_barcode_input")
            )

            Button(
                onClick = {
                    if (canSubmit) {
                        deduplicator.onInputMutated()
                        onSubmitBarcode()
                    }
                },
                enabled = canSubmit,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .heightIn(min = ErpSizes.minTouchTarget)
                    .testTag("pos_barcode_submit_button")
            ) {
                if (isScanning) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Text(
                        text = "إضافة",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        if (barcodeError != null) {
            Text(
                text = barcodeError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ErpSpacing.xxs)
                    .testTag("pos_barcode_error_text")
            )
        }
    }
}

@Composable
private fun PosCatalogSection(
    uiState: PosUiState,
    currency: Currency,
    onSearchQueryChange: (String) -> Unit,
    onBarcodeInputChange: (String) -> Unit,
    onSubmitBarcode: () -> Unit,
    onDismissBarcodeError: () -> Unit,
    onAddProductToCart: (String) -> Unit,
    onOpenInventory: () -> Unit,
    modifier: Modifier = Modifier
) {
    ErpSectionCard(
        title = "البحث السريع ودليل الأصناف",
        subtitle = "امسح الباركود أو اختر الصنف لإضافته إلى سلة الصرف بالتخصيص التلقائي FEFO",
        icon = Icons.Rounded.QrCodeScanner,
        modifier = modifier
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
            // D1-A + D4-A: حقل باركود مستقل أعلى البحث النصي ومخفي لغير المخولين بالبيع أو أثناء التعافي
            if (!uiState.isRecoveryUnverified && uiState.canRecordSales) {
                PosBarcodeInputBar(
                    barcodeInput = uiState.barcodeInput,
                    barcodeError = uiState.barcodeError,
                    isScanning = uiState.isScanningBarcode,
                    enabled = !uiState.isSubmitting,
                    onBarcodeInputChange = onBarcodeInputChange,
                    onSubmitBarcode = onSubmitBarcode,
                    onDismissBarcodeError = onDismissBarcodeError
                )
            }

            ErpTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChange,
                label = "بحث سريع بالاسم أو رمز الصنف",
                leadingIcon = Icons.Rounded.Search,
                enabled = !uiState.isSubmitting,
                testTag = "pos_search_input"
            )

            if (uiState.catalogRows.isEmpty()) {
                val trimmed = uiState.searchQuery.trim()
                ErpEmptyState(
                    icon = Icons.Rounded.PointOfSale,
                    title = if (trimmed.isEmpty()) {
                        "لا توجد أصناف مسجلة للبيع بعد"
                    } else {
                        "لا توجد نتائج مطابقة لـ \"$trimmed\""
                    },
                    subtitle = "ستظهر الأصناف الجاهزة للبيع هنا فور إضافتها في المخزون.",
                    actionButton = {
                        ErpOutlinedButton(
                            text = "استعراض شاشة المخزون",
                            icon = Icons.Rounded.Inventory2,
                            onClick = onOpenInventory
                        )
                    }
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.xs)) {
                    uiState.catalogRows.forEach { item ->
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("pos_catalog_item_${item.product.productId}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(ErpSpacing.sm),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = item.product.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "المتاح: ${ArabicFormatters.formatQty(item.qtyOnHand)} ${item.baseUnitName} • السعر: ${ArabicFormatters.formatMoneyWithCurrency(Money.of(item.product.defaultSalePrice), currency)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (item.product.trackExpiry) {
                                        ErpStatusBadge(
                                            text = "صرف FEFO تلقائي",
                                            tone = BadgeTone.INFO,
                                            icon = Icons.Rounded.Schedule
                                        )
                                    }
                                }
                                ErpSecondaryButton(
                                    text = "إضافة",
                                    icon = Icons.Rounded.AddShoppingCart,
                                    enabled = uiState.canRecordSales && !uiState.isSubmitting,
                                    onClick = { onAddProductToCart(item.product.productId) },
                                    testTag = "pos_add_product_${item.product.productId}"
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PosCartAndSummarySection(
    uiState: PosUiState,
    currency: Currency,
    onUpdateLineQty: (String, String) -> Unit,
    onUpdateLineUnit: (String, String) -> Unit,
    onRemoveLine: (String) -> Unit,
    onClearCart: () -> Unit,
    onNotesChange: (String) -> Unit,
    onSubmitSale: () -> Unit,
    onRetryPendingSale: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    ErpSectionCard(
        title = "سلة الصرف وملخص العرض التقديري",
        subtitle = "ملخص صرف مبيعات مخزني (SALE_OUT) — للعرض التشغيلي فقط وليس فاتورة ضريبية أو قيداً مالياً معتمداً",
        icon = Icons.AutoMirrored.Rounded.ReceiptLong,
        modifier = modifier,
        headerAction = {
            if (uiState.cartLines.isNotEmpty() && uiState.canRecordSales) {
                IconButton(
                    onClick = onClearCart,
                    enabled = !uiState.isSubmitting,
                    modifier = Modifier.testTag("pos_clear_cart_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "تفريغ السلة"
                    )
                }
            }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
            if (uiState.cartLines.any { it.product.trackExpiry }) {
                ErpAlertStrip(
                    title = "معاينة FEFO تقديرية فقط — ليست حجزاً للدفعات",
                    description = "قد يختلف التوزيع الفعلي للدفعات لحظة الترحيل بسبب تغير المخزون أو التزامن، والمرجع الرسمي النهائي هو سطور الصرف المرحّلة.",
                    tone = BadgeTone.INFO,
                    icon = Icons.Rounded.Info,
                    modifier = Modifier.testTag("pos_fefo_estimative_disclaimer")
                )
            }

            if (uiState.cartLines.isEmpty()) {
                Text(
                    text = "السلة فارغة حالياً. أضف أصنافاً من الدليل لبدء معاينة FEFO وترحيل الصرف.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                uiState.cartLines.forEach { line ->
                    PosCartLineCard(
                        line = line,
                        previewState = uiState.fefoPreviewByProductId[line.product.productId],
                        currency = currency,
                        isSubmitting = uiState.isSubmitting,
                        onUpdateQty = { onUpdateLineQty(line.lineKey, it) },
                        onUpdateUnit = { onUpdateLineUnit(line.lineKey, it) },
                        onRemove = { onRemoveLine(line.lineKey) }
                    )
                }

                ErpTextField(
                    value = uiState.saleNotes,
                    onValueChange = onNotesChange,
                    label = "ملاحظات عملية الصرف (اختياري)",
                    enabled = uiState.canRecordSales && !uiState.isSubmitting,
                    testTag = "pos_notes_input"
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            PosAmountSummaryRow("عدد السطور", uiState.cartLines.size.toString())
            PosAmountSummaryRow(
                "المجموع الفرعي التقديري",
                ArabicFormatters.formatMoneyWithCurrency(uiState.estimatedSubtotal, currency)
            )
            PosAmountSummaryRow(
                "الضريبة التقديرية",
                ArabicFormatters.formatMoneyWithCurrency(uiState.estimatedTaxTotal, currency)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "الإجمالي التقديري للعرض",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = ArabicFormatters.formatMoneyWithCurrency(uiState.estimatedGrandTotal, currency),
                    style = ErpTextStyles.moneyLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (uiState.canRetryPendingSale) {
                ErpSecondaryButton(
                    text = "إعادة إرسال نفس العملية المجمدة",
                    icon = Icons.Rounded.Refresh,
                    enabled = !uiState.isSubmitting,
                    onClick = onRetryPendingSale,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "pos_retry_sale_button"
                )
            }

            ErpPrimaryButton(
                text = if (uiState.isSubmitting) "جارٍ ترحيل الصرف..." else "تأكيد وترحيل صرف المبيعات (SALE_OUT)",
                icon = Icons.Rounded.CheckCircle,
                enabled = uiState.canSubmitSale,
                isLoading = uiState.isSubmitting,
                largeForCashier = true,
                onClick = onSubmitSale,
                modifier = Modifier.fillMaxWidth(),
                testTag = "pos_submit_sale_button"
            )

            ErpOutlinedButton(
                text = "ضبط إعدادات الضريبة والعملة",
                icon = Icons.Rounded.Settings,
                enabled = !uiState.isSubmitting,
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun PosCartLineCard(
    line: PosCartLine,
    previewState: PosFefoPreviewState?,
    currency: Currency,
    isSubmitting: Boolean,
    onUpdateQty: (String) -> Unit,
    onUpdateUnit: (String) -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pos_cart_line_${line.lineKey}")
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
                        text = line.product.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "سعر الوحدة: ${ArabicFormatters.formatMoneyWithCurrency(Money.of(line.selectedUnit.salePrice), currency)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onRemove,
                    enabled = !isSubmitting,
                    modifier = Modifier.testTag("pos_remove_line_${line.lineKey}")
                ) {
                    Icon(imageVector = Icons.Rounded.Close, contentDescription = "حذف السطر")
                }
            }

            if (line.availableUnits.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
                ) {
                    line.availableUnits.forEach { unit ->
                        FilterChip(
                            selected = line.selectedUnit.unitId == unit.unitId,
                            onClick = { onUpdateUnit(unit.unitId) },
                            enabled = !isSubmitting,
                            label = { Text(unit.unitName, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("pos_unit_chip_${line.lineKey}_${unit.unitId}")
                        )
                    }
                }
            }

            ErpTextField(
                value = line.qtyInput,
                onValueChange = onUpdateQty,
                label = "الكمية (${line.selectedUnit.unitName})",
                isError = line.validationError != null,
                supportingText = line.validationError,
                enabled = !isSubmitting,
                keyboardType = KeyboardType.Decimal,
                testTag = "pos_qty_input_${line.lineKey}"
            )

            PosFefoPreviewBadge(
                trackExpiry = line.product.trackExpiry,
                previewState = previewState,
                productId = line.product.productId
            )
        }
    }
}

@Composable
private fun PosFefoPreviewBadge(
    trackExpiry: Boolean,
    previewState: PosFefoPreviewState?,
    productId: String
) {
    if (!trackExpiry) {
        ErpStatusBadge(
            text = "غير متتبع للصلاحية",
            tone = BadgeTone.NEUTRAL,
            modifier = Modifier.testTag("pos_fefo_badge_$productId")
        )
        return
    }

    when (previewState) {
        null, is PosFefoPreviewState.Loading -> {
            ErpStatusBadge(
                text = "جارٍ معاينة دفعات FEFO (تقديرية)...",
                tone = BadgeTone.INFO,
                icon = Icons.Rounded.Schedule,
                modifier = Modifier.testTag("pos_fefo_badge_$productId")
            )
        }

        is PosFefoPreviewState.Ready -> {
            val summaryText = previewState.allocations.joinToString(" + ") { alloc ->
                "${alloc.batchNumber} (${ArabicFormatters.formatQty(alloc.qty)} • ${ArabicFormatters.formatEpochDay(alloc.expiryDateEpochDay)})"
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ErpStatusBadge(
                    text = "معاينة FEFO جاهزة (تقديرية): ${previewState.allocations.size} دفعة",
                    tone = BadgeTone.SUCCESS,
                    icon = Icons.Rounded.CheckCircle,
                    modifier = Modifier.testTag("pos_fefo_badge_$productId")
                )
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        is PosFefoPreviewState.Insufficient -> {
            ErpStatusBadge(
                text = "رصيد صالح غير كافٍ: ${previewState.message}",
                tone = BadgeTone.ERROR,
                icon = Icons.Rounded.WarningAmber,
                modifier = Modifier.testTag("pos_fefo_badge_$productId")
            )
        }

        is PosFefoPreviewState.IntegrityWarning -> {
            ErpStatusBadge(
                text = previewState.message,
                tone = BadgeTone.ERROR,
                icon = Icons.Rounded.WarningAmber,
                modifier = Modifier.testTag("pos_fefo_badge_$productId")
            )
        }

        is PosFefoPreviewState.ValidationIssue -> {
            ErpStatusBadge(
                text = previewState.message,
                tone = BadgeTone.WARNING,
                icon = Icons.Rounded.WarningAmber,
                modifier = Modifier.testTag("pos_fefo_badge_$productId")
            )
        }

        is PosFefoPreviewState.Error -> {
            ErpStatusBadge(
                text = "تعذر معاينة FEFO: ${previewState.message}",
                tone = BadgeTone.ERROR,
                icon = Icons.Rounded.ErrorOutline,
                modifier = Modifier.testTag("pos_fefo_badge_$productId")
            )
        }

        PosFefoPreviewState.NotTracked -> {
            ErpStatusBadge(
                text = "غير متتبع للصلاحية",
                tone = BadgeTone.NEUTRAL,
                modifier = Modifier.testTag("pos_fefo_badge_$productId")
            )
        }
    }
}

@Composable
private fun PosDispatchSummaryCard(
    summary: PosSaleDispatchSummary,
    canViewCosts: Boolean,
    onDismiss: () -> Unit
) {
    ErpSectionCard(
        title = "ملخص صرف مبيعات مخزني (SALE_OUT)",
        subtitle = "للعملية المرجعية ${summary.referenceId} • المستودع: ${summary.warehouseName}",
        icon = Icons.Rounded.CheckCircle,
        modifier = Modifier.testTag("pos_dispatch_summary_card"),
        headerAction = {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("pos_close_summary_button")
            ) {
                Icon(imageVector = Icons.Rounded.Close, contentDescription = "إغلاق ملخص الصرف")
            }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.xs)) {
            ErpAlertStrip(
                title = "ملخص صرف مبيعات مخزني (SALE_OUT) — للعرض التشغيلي فقط وليس فاتورة ضريبية أو قيداً مالياً معتمداً",
                description = "الدفعات والكميات والوحدات أدناه مستخرجة حصراً من سطور الحركة المرحّلة رسمياً (PostedStockMovementResult.lines).",
                tone = BadgeTone.INFO,
                icon = Icons.Rounded.Info,
                modifier = Modifier.testTag("pos_non_tax_invoice_notice")
            )

            if (summary.wasIdempotentReplay) {
                ErpStatusBadge(
                    text = "تم استرداد نفس عملية الصرف السابقة دون تكرار",
                    tone = BadgeTone.INFO,
                    modifier = Modifier.testTag("pos_idempotent_replay_badge")
                )
            }

            summary.dispatchedLines.forEach { line ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pos_dispatched_line_${line.lineId}")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(ErpSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = line.productName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "المصروف فعلياً: ${ArabicFormatters.formatQty(line.inputQty)} ${line.inputUnitName} (أساسي: ${ArabicFormatters.formatQty(line.baseQty)} ${line.baseUnitName})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (line.usedBaseUnitFallback) {
                            Text(
                                text = "ملاحظة: تم الترحيل بالوحدة الأساسية (${line.baseUnitName}) تلقائياً.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (line.batchNumber != null || line.expiryDateEpochDay != null) {
                            val expiryText = line.expiryDateEpochDay?.let { ArabicFormatters.formatEpochDay(it) } ?: "-"
                            Text(
                                text = "الدفعة المصروفة: ${line.batchNumber ?: "-"} • الانتهاء: $expiryText",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (canViewCosts && line.lineTotalCostBase != null) {
                            Text(
                                text = "تكلفة السطر (WAC): ${ArabicFormatters.formatMoneyWithCurrency(Money.of(line.lineTotalCostBase), summary.currency)}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("pos_dispatched_line_cogs_${line.lineId}")
                            )
                        }
                    }
                }
            }

            if (canViewCosts && summary.totalCogsBase != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                PosAmountSummaryRow(
                    label = "إجمالي تكلفة البضاعة المباعة (COGS - WAC)",
                    value = ArabicFormatters.formatMoneyWithCurrency(Money.of(summary.totalCogsBase), summary.currency),
                    testTag = "pos_summary_total_cogs"
                )
            }
        }
    }
}

@Composable
private fun PosAmountSummaryRow(
    label: String,
    value: String,
    testTag: String = ""
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ErpSpacing.sm, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = ErpTextStyles.moneySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
