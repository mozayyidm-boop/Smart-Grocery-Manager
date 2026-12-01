package com.example.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CurrencyExchange
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Percent
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.core.storage.StoreLogoStorage
import com.example.core.util.ArabicFormatters
import com.example.domain.model.Currency
import com.example.domain.model.ExchangeRateRecord
import com.example.ui.theme.ErpBorders
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import kotlinx.coroutines.launch

/**
 * بطاقة اختيار ومعاينة شعار المتجر باستخدام Android Photo Picker (بدون صلاحيات تخزين واسعة).
 */
@Composable
fun StoreLogoPickerRow(
    logoPath: String,
    enabled: Boolean,
    onLogoSaved: (String) -> Unit,
    onLogoError: (String) -> Unit,
    onRemoveLogo: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val logoBitmap = remember(logoPath) {
        StoreLogoStorage.decodeLogoBitmapOrNull(logoPath)?.asImageBitmap()
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                StoreLogoStorage.copyPickedLogoToInternalStorage(context, uri)
                    .onSuccess { savedPath -> onLogoSaved(savedPath) }
                    .onFailure { err -> onLogoError(err.message ?: "تعذر حفظ شعار المتجر.") }
            }
        }
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ErpSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
        ) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.size(68.dp)
            ) {
                if (logoBitmap != null) {
                    Image(
                        bitmap = logoBitmap,
                        contentDescription = "شعار المتجر",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(MaterialTheme.shapes.medium)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Storefront,
                            contentDescription = "شعار المتجر الافتراضي",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(ErpSpacing.xxs)
            ) {
                Text(
                    text = "شعار المتجر",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (logoPath.isNotBlank()) {
                        "تم حفظ الشعار محلياً ليظهر في الفواتير والتقارير"
                    } else {
                        "اختياري — يُحفظ محلياً داخل مساحة التطبيق الآمنة"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs),
                    modifier = Modifier.padding(top = ErpSpacing.xxs)
                ) {
                    ErpOutlinedButton(
                        text = if (logoPath.isNotBlank()) "تغيير الشعار" else "اختيار شعار",
                        icon = Icons.Rounded.AddPhotoAlternate,
                        enabled = enabled,
                        onClick = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        testTag = "pick_store_logo_button"
                    )
                    if (logoPath.isNotBlank() && enabled) {
                        ErpOutlinedButton(
                            text = "إزالة",
                            icon = Icons.Rounded.DeleteOutline,
                            onClick = onRemoveLogo,
                            testTag = "remove_store_logo_button"
                        )
                    }
                }
            }
        }
    }
}

/**
 * قسم العملة الأساسية، العملات الأخرى (YER_NEW, YER_OLD, SAR, USD)، وأسعار الصرف التاريخية.
 * لا توجد أي أسعار صرف افتراضية أو ثابتة.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CurrenciesAndExchangeRatesCard(
    baseCurrency: Currency,
    enabledSecondaryCurrencies: Set<Currency>,
    exchangeRateInputs: Map<Currency, String>,
    exchangeRateNotes: String,
    showNotesField: Boolean,
    exchangeRateHistory: List<ExchangeRateRecord>,
    enabled: Boolean,
    tagPrefix: String,
    onBaseCurrencyChange: (Currency) -> Unit,
    onToggleSecondaryCurrency: (Currency) -> Unit,
    onExchangeRateInputChange: (Currency, String) -> Unit,
    onExchangeRateNotesChange: (String) -> Unit
) {
    ErpSectionCard(
        title = "العملات وأسعار الصرف التاريخية",
        subtitle = "يدعم YER_NEW وYER_OLD وSAR وUSD دون افتراض أي سعر صرف ثابت",
        icon = Icons.Rounded.CurrencyExchange
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
            ErpDropdownSelector(
                label = "العملة الأساسية للمتجر *",
                selectedItem = baseCurrency,
                items = Currency.entries,
                itemLabel = { "${it.arabicName} (${it.code} - ${it.symbol})" },
                onItemSelected = onBaseCurrencyChange,
                enabled = enabled,
                testTag = "${tagPrefix}_currency_selector"
            )

            Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.xs)) {
                Text(
                    text = "العملات الأخرى المفعّلة في المتجر",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "اختر العملات الإضافية التي يتعامل بها المتجر في البيع أو الشراء أو الديون:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
                ) {
                    Currency.entries
                        .filter { it != baseCurrency }
                        .forEach { secondary ->
                            val selected = secondary in enabledSecondaryCurrencies
                            FilterChip(
                                selected = selected,
                                onClick = { if (enabled) onToggleSecondaryCurrency(secondary) },
                                enabled = enabled,
                                label = {
                                    Text("${secondary.arabicName} (${secondary.code})")
                                },
                                modifier = Modifier.testTag("${tagPrefix}_secondary_currency_${secondary.code}")
                            )
                        }
                }
            }

            if (enabledSecondaryCurrencies.isNotEmpty()) {
                ErpAlertStrip(
                    title = "حماية العمليات التاريخية من تغيّر أسعار الصرف",
                    description = "لا توجد أسعار صرف افتراضية؛ أدخل السعر الفعلي لكل عملة مقابل ${baseCurrency.code}. عند أي تحديث مستقبلي يُحفظ السعر كنسخة جديدة مؤرّخة دون المساس بالعمليات السابقة.",
                    tone = BadgeTone.INFO,
                    icon = Icons.Rounded.Info
                )

                enabledSecondaryCurrencies
                    .filter { it != baseCurrency }
                    .forEach { secondary ->
                        ErpMoneyTextField(
                            value = exchangeRateInputs[secondary].orEmpty(),
                            onValueChange = { onExchangeRateInputChange(secondary, it) },
                            label = "سعر صرف 1 ${secondary.code} مقابل ${baseCurrency.code} *",
                            currencySymbol = baseCurrency.symbol,
                            supportingText = "أدخل عدد وحدات ${baseCurrency.arabicName} لكل 1 ${secondary.arabicName} (بدقة BigDecimal)",
                            enabled = enabled,
                            testTag = "${tagPrefix}_exchange_rate_${secondary.code}"
                        )
                    }

                if (showNotesField) {
                    ErpTextField(
                        value = exchangeRateNotes,
                        onValueChange = onExchangeRateNotesChange,
                        label = "ملاحظة تحديث سعر الصرف (اختياري)",
                        placeholder = "مثال: تحديث سعر السوق اليومي",
                        enabled = enabled,
                        testTag = "${tagPrefix}_exchange_rate_notes_input"
                    )
                }
            }

            if (exchangeRateHistory.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(ErpSizes.iconSm)
                    )
                    Text(
                        text = "سجل نسخ أسعار الصرف التاريخية (${exchangeRateHistory.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(ErpSpacing.xs),
                    modifier = Modifier.testTag("exchange_rate_history_list")
                ) {
                    exchangeRateHistory.take(10).forEach { record ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (record.isActive) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                            },
                            border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = ErpSpacing.sm, vertical = ErpSpacing.xs),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "1 ${record.fromCurrency.code} = ${record.rateToBase.stripTrailingZeros().toPlainString()} ${record.toBaseCurrency.code}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "ساري من: ${ArabicFormatters.formatDateTime(record.effectiveFrom)} • بواسطة: ${record.createdByName}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (record.effectiveTo != null) {
                                        Text(
                                            text = "أُغلق في: ${ArabicFormatters.formatDateTime(record.effectiveTo)} (محفوظ للعمليات التاريخية)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                ErpStatusBadge(
                                    text = if (record.isActive) "نشط" else "تاريخي",
                                    tone = if (record.isActive) BadgeTone.SUCCESS else BadgeTone.NEUTRAL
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
fun InvoiceSettingsCard(
    invoicePrefix: String,
    invoiceNextNumber: String,
    invoiceHeaderNote: String,
    receiptFooterNote: String,
    showLogoOnInvoice: Boolean,
    autoPrintInvoice: Boolean,
    allowCreditSales: Boolean,
    enabled: Boolean,
    tagPrefix: String,
    onInvoicePrefixChange: (String) -> Unit,
    onInvoiceNextNumberChange: (String) -> Unit,
    onInvoiceHeaderNoteChange: (String) -> Unit,
    onReceiptFooterChange: (String) -> Unit,
    onShowLogoOnInvoiceChange: (Boolean) -> Unit,
    onAutoPrintInvoiceChange: (Boolean) -> Unit,
    onAllowCreditSalesChange: (Boolean) -> Unit
) {
    ErpSectionCard(
        title = "إعدادات الفواتير",
        subtitle = "ترقيم الفواتير، الترويسة والتذييل، والطباعة والبيع الآجل",
        icon = Icons.AutoMirrored.Rounded.ReceiptLong
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.itemGap)
            ) {
                ErpTextField(
                    value = invoicePrefix,
                    onValueChange = onInvoicePrefixChange,
                    label = "بادئة رقم الفاتورة",
                    placeholder = "INV-",
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    testTag = "${tagPrefix}_invoice_prefix_input"
                )
                ErpTextField(
                    value = invoiceNextNumber,
                    onValueChange = onInvoiceNextNumberChange,
                    label = "الرقم التالي للفاتورة",
                    keyboardType = KeyboardType.Number,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    testTag = "${tagPrefix}_invoice_next_number_input"
                )
            }
            ErpTextField(
                value = invoiceHeaderNote,
                onValueChange = onInvoiceHeaderNoteChange,
                label = "ملاحظة ترويسة الفاتورة (اختياري)",
                placeholder = "مثال: فاتورة ضريبية مبسطة",
                enabled = enabled,
                testTag = "${tagPrefix}_invoice_header_input"
            )
            ErpTextField(
                value = receiptFooterNote,
                onValueChange = onReceiptFooterChange,
                label = "تذييل الفاتورة الافتراضي",
                singleLine = false,
                enabled = enabled,
                testTag = "${tagPrefix}_receipt_footer_input"
            )
            ErpSwitchRow(
                title = "إظهار شعار المتجر في الفاتورة",
                subtitle = "طباعة الشعار المحفوظ أعلى الفواتير الصادرة",
                checked = showLogoOnInvoice,
                enabled = enabled,
                onCheckedChange = onShowLogoOnInvoiceChange,
                testTag = "${tagPrefix}_show_logo_invoice_switch"
            )
            ErpSwitchRow(
                title = "طباعة الفاتورة تلقائياً بعد الحفظ",
                subtitle = "تجهيز الطباعة المباشرة لسرعة عمل الكاشير",
                checked = autoPrintInvoice,
                enabled = enabled,
                onCheckedChange = onAutoPrintInvoiceChange,
                testTag = "${tagPrefix}_auto_print_switch"
            )
            ErpSwitchRow(
                title = "السماح بالبيع الآجل (الديون)",
                subtitle = "تفعيل تسجيل فواتير على حسابات العملاء المعتمدين",
                checked = allowCreditSales,
                enabled = enabled,
                onCheckedChange = onAllowCreditSalesChange,
                testTag = "${tagPrefix}_allow_credit_sales_switch"
            )
        }
    }
}

@Composable
fun InventorySettingsCard(
    lowStockAlertThreshold: String,
    allowNegativeStock: Boolean,
    trackExpiryDates: Boolean,
    expiryAlertDaysBefore: String,
    enabled: Boolean,
    tagPrefix: String,
    onLowStockThresholdChange: (String) -> Unit,
    onAllowNegativeStockChange: (Boolean) -> Unit,
    onTrackExpiryDatesChange: (Boolean) -> Unit,
    onExpiryAlertDaysChange: (String) -> Unit
) {
    ErpSectionCard(
        title = "إعدادات المخزون",
        subtitle = "سياسة الجرد، المخزون السالب، وتتبع تواريخ الصلاحية",
        icon = Icons.Rounded.Inventory2
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.itemGap)
            ) {
                ErpTextField(
                    value = lowStockAlertThreshold,
                    onValueChange = onLowStockThresholdChange,
                    label = "حد تنبيه نقص المخزون",
                    keyboardType = KeyboardType.Number,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    testTag = "${tagPrefix}_low_stock_threshold_input"
                )
                ErpTextField(
                    value = expiryAlertDaysBefore,
                    onValueChange = onExpiryAlertDaysChange,
                    label = "التنبيه قبل الانتهاء (أيام)",
                    keyboardType = KeyboardType.Number,
                    enabled = enabled && trackExpiryDates,
                    modifier = Modifier.weight(1f),
                    testTag = "${tagPrefix}_expiry_alert_days_input"
                )
            }
            ErpSwitchRow(
                title = "تتبع تواريخ الصلاحية للأصناف",
                subtitle = "مهم للبقالة والمواد الغذائية لتفادي التلف والخسائر",
                checked = trackExpiryDates,
                enabled = enabled,
                onCheckedChange = onTrackExpiryDatesChange,
                testTag = "${tagPrefix}_track_expiry_switch"
            )
            ErpSwitchRow(
                title = "السماح بالبيع مع مخزون سالب (مُغلق بالسياسة)",
                subtitle = "مُغلق إلزامياً وفق السياسة المحاسبية المعتمدة لحماية دقة التكلفة (WAC) وسلامة دفتر المخزون",
                checked = false,
                enabled = false,
                onCheckedChange = {},
                testTag = "${tagPrefix}_allow_negative_stock_switch"
            )
        }
    }
}

@Composable
fun DiscountSettingsCard(
    allowDiscounts: Boolean,
    maxCashierDiscountPercent: String,
    requireManagerApprovalAboveDiscount: Boolean,
    enabled: Boolean,
    tagPrefix: String,
    onAllowDiscountsChange: (Boolean) -> Unit,
    onMaxCashierDiscountChange: (String) -> Unit,
    onRequireManagerApprovalChange: (Boolean) -> Unit
) {
    ErpSectionCard(
        title = "إعدادات الخصومات",
        subtitle = "ضبط سقف الخصومات المسموح به بدقة مالية BigDecimal",
        icon = Icons.Rounded.Percent
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
            ErpSwitchRow(
                title = "تفعيل الخصومات على الفواتير والأصناف",
                subtitle = "السماح بتطبيق خصومات تجارية عند نقطة البيع",
                checked = allowDiscounts,
                enabled = enabled,
                onCheckedChange = onAllowDiscountsChange,
                testTag = "${tagPrefix}_allow_discounts_switch"
            )
            ErpMoneyTextField(
                value = maxCashierDiscountPercent,
                onValueChange = onMaxCashierDiscountChange,
                label = "الحد الأقصى لخصم الكاشير (%)",
                currencySymbol = "%",
                supportingText = "النسبة المسموحة للكاشير مباشرة (من 0 إلى 100%)",
                enabled = enabled && allowDiscounts,
                testTag = "${tagPrefix}_max_discount_input"
            )
            ErpSwitchRow(
                title = "اشتراط موافقة المدير لتجاوز السقف",
                subtitle = "منع أي خصم أعلى من الحد دون تفويض مدير أو مالك",
                checked = requireManagerApprovalAboveDiscount,
                enabled = enabled && allowDiscounts,
                onCheckedChange = onRequireManagerApprovalChange,
                testTag = "${tagPrefix}_require_manager_discount_switch"
            )
        }
    }
}

@Composable
fun UserPermissionsPolicyCard(
    requirePinOnUserSwitch: Boolean,
    allowCashierPriceOverride: Boolean,
    allowCashierReturns: Boolean,
    allowCashierViewCost: Boolean,
    enabled: Boolean,
    tagPrefix: String,
    onRequirePinChange: (Boolean) -> Unit,
    onAllowCashierPriceOverrideChange: (Boolean) -> Unit,
    onAllowCashierReturnsChange: (Boolean) -> Unit,
    onAllowCashierViewCostChange: (Boolean) -> Unit
) {
    ErpSectionCard(
        title = "إعدادات صلاحيات المستخدمين والأمان",
        subtitle = "قيود تشغيلية إضافية لحماية الأسعار والتكاليف والمرتجعات",
        icon = Icons.Rounded.Security
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
            ErpSwitchRow(
                title = "طلب رمز PIN عند تبديل المستخدم",
                subtitle = "يعزز الأمان المحاسبي عند مشاركة الجهاز بين الموظفين",
                checked = requirePinOnUserSwitch,
                enabled = enabled,
                onCheckedChange = onRequirePinChange,
                testTag = "${tagPrefix}_require_pin_switch"
            )
            ErpSwitchRow(
                title = "السماح للكاشير بتعديل سعر البيع",
                subtitle = "إيقاف هذا الخيار يمنع التلاعب بأسعار الأصناف المعتمدة",
                checked = allowCashierPriceOverride,
                enabled = enabled,
                onCheckedChange = onAllowCashierPriceOverrideChange,
                testTag = "${tagPrefix}_cashier_price_override_switch"
            )
            ErpSwitchRow(
                title = "السماح للكاشير بإصدار المرتجعات",
                subtitle = "يتيح تنفيذ مرتجع مبيعات من حساب الكاشير مباشرة",
                checked = allowCashierReturns,
                enabled = enabled,
                onCheckedChange = onAllowCashierReturnsChange,
                testTag = "${tagPrefix}_cashier_returns_switch"
            )
            ErpSwitchRow(
                title = "السماح للكاشير بعرض سعر التكلفة والربح (مُغلق بالسياسة)",
                subtitle = "مُغلق إلزامياً وفق سياسة صلاحيات RBAC المعتمدة؛ التكلفة والأرباح محجوبة دائماً عن الكاشير",
                checked = false,
                enabled = false,
                onCheckedChange = {},
                testTag = "${tagPrefix}_cashier_view_cost_switch"
            )
        }
    }
}

@Composable
fun AlertsSettingsCard(
    enableLowStockAlerts: Boolean,
    enableExpiryAlerts: Boolean,
    enableDebtDueAlerts: Boolean,
    debtDueAlertDays: String,
    enabled: Boolean,
    tagPrefix: String,
    onEnableLowStockAlertsChange: (Boolean) -> Unit,
    onEnableExpiryAlertsChange: (Boolean) -> Unit,
    onEnableDebtDueAlertsChange: (Boolean) -> Unit,
    onDebtDueAlertDaysChange: (String) -> Unit
) {
    ErpSectionCard(
        title = "إعدادات التنبيهات",
        subtitle = "التحكم في تنبيهات المخزون والصلاحية ومواعيد سداد الديون",
        icon = Icons.Rounded.NotificationsActive
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
            ErpSwitchRow(
                title = "تفعيل تنبيهات نقص المخزون",
                subtitle = "إظهار تنبيه عند وصول أي صنف لحد إعادة الطلب",
                checked = enableLowStockAlerts,
                enabled = enabled,
                onCheckedChange = onEnableLowStockAlertsChange,
                testTag = "${tagPrefix}_enable_low_stock_alerts_switch"
            )
            ErpSwitchRow(
                title = "تفعيل تنبيهات قرب انتهاء الصلاحية",
                subtitle = "التحذير المبكر للأصناف القريبة من تاريخ الانتهاء",
                checked = enableExpiryAlerts,
                enabled = enabled,
                onCheckedChange = onEnableExpiryAlertsChange,
                testTag = "${tagPrefix}_enable_expiry_alerts_switch"
            )
            ErpSwitchRow(
                title = "تفعيل تنبيهات استحقاق الديون",
                subtitle = "متابعة الديون المستحقة على العملاء أو للموردين",
                checked = enableDebtDueAlerts,
                enabled = enabled,
                onCheckedChange = onEnableDebtDueAlertsChange,
                testTag = "${tagPrefix}_enable_debt_alerts_switch"
            )
            ErpTextField(
                value = debtDueAlertDays,
                onValueChange = onDebtDueAlertDaysChange,
                label = "التنبيه قبل استحقاق الدين (أيام)",
                keyboardType = KeyboardType.Number,
                enabled = enabled && enableDebtDueAlerts,
                testTag = "${tagPrefix}_debt_alert_days_input"
            )
        }
    }
}

@Composable
fun BackupSettingsCard(
    backupReminderDays: String,
    autoLocalBackupEnabled: Boolean,
    maxLocalBackupsToKeep: String,
    enabled: Boolean,
    tagPrefix: String,
    onBackupReminderDaysChange: (String) -> Unit,
    onAutoLocalBackupChange: (Boolean) -> Unit,
    onMaxLocalBackupsChange: (String) -> Unit
) {
    ErpSectionCard(
        title = "إعدادات النسخ الاحتياطي",
        subtitle = "حماية البيانات المحلية وتحديد فترة التذكير والاحتفاظ بالنسخ",
        icon = Icons.Rounded.Backup
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
            ErpSwitchRow(
                title = "تفعيل النسخ الاحتياطي المحلي التلقائي",
                subtitle = "تنظيم حفظ لقطات احتياطية مشفّرة التحقق (SHA-256) محلياً",
                checked = autoLocalBackupEnabled,
                enabled = enabled,
                onCheckedChange = onAutoLocalBackupChange,
                testTag = "${tagPrefix}_auto_backup_switch"
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.itemGap)
            ) {
                ErpTextField(
                    value = backupReminderDays,
                    onValueChange = onBackupReminderDaysChange,
                    label = "التذكير كل (أيام)",
                    keyboardType = KeyboardType.Number,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    testTag = "${tagPrefix}_backup_reminder_days_input"
                )
                ErpTextField(
                    value = maxLocalBackupsToKeep,
                    onValueChange = onMaxLocalBackupsChange,
                    label = "أقصى عدد نسخ محلية",
                    keyboardType = KeyboardType.Number,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    testTag = "${tagPrefix}_max_backups_input"
                )
            }
        }
    }
}

@Composable
fun ErpSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = ErpSpacing.sm)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier
        )
    }
}
