package com.example.ui.screens.modules

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PointOfSale
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.core.money.Money
import com.example.core.util.ArabicFormatters
import com.example.domain.model.AppSettings
import com.example.domain.model.Currency
import com.example.domain.model.Store
import com.example.domain.model.UserAccount
import com.example.ui.components.BadgeTone
import com.example.ui.components.ErpDataTable
import com.example.ui.components.ErpEmptyState
import com.example.ui.components.ErpKpiCard
import com.example.ui.components.ErpOutlinedButton
import com.example.ui.components.ErpPageHeader
import com.example.ui.components.ErpSectionCard
import com.example.ui.components.ErpStatusBadge
import com.example.ui.components.ErpTableColumn
import com.example.ui.components.ErpTextField
import com.example.ui.theme.ErpBorders
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import com.example.ui.theme.ErpTextStyles
import com.example.ui.theme.ErpTheme

/**
 * شاشة نقطة البيع (الكاشير):
 * مصممة لسرعة العمل اليومي مع تخطيط عمودين على التابلت وعمود واحد على الهاتف،
 * وتعرض القيم الحقيقية فقط (0.00 ونسبة الضريبة والعملة من قاعدة البيانات) دون أي منتجات وهمية.
 */
@Composable
fun PosScreen(
    store: Store?,
    activeUser: UserAccount?,
    onOpenSettings: () -> Unit,
    onOpenInventory: () -> Unit
) {
    var barcodeOrSearch by remember { mutableStateOf("") }
    val currency = store?.currency ?: Currency.SAR
    val zeroMoney = ArabicFormatters.formatMoneyWithCurrency(Money.ZERO, currency)
    val taxRate = store?.defaultTaxRatePercent?.toPlainString() ?: "0.00"

    ModuleScreenContainer(testTag = "pos_screen") {
        ErpPageHeader(
            title = "نقطة البيع (الكاشير)",
            subtitle = "الكاشير النشط: ${activeUser?.fullName ?: "-"} • العملة: ${currency.arabicName}",
            badge = {
                ErpStatusBadge(text = "ضريبة $taxRate%", tone = BadgeTone.INFO)
            }
        )

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isWide = maxWidth >= 680.dp
            if (isWide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ErpSpacing.md)
                ) {
                    PosCatalogPane(
                        searchQuery = barcodeOrSearch,
                        onSearchChange = { barcodeOrSearch = it },
                        onOpenInventory = onOpenInventory,
                        modifier = Modifier.weight(1.35f)
                    )
                    PosInvoiceSummaryPane(
                        zeroMoney = zeroMoney,
                        taxRate = taxRate,
                        onOpenSettings = onOpenSettings,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.md)) {
                    PosCatalogPane(
                        searchQuery = barcodeOrSearch,
                        onSearchChange = { barcodeOrSearch = it },
                        onOpenInventory = onOpenInventory,
                        modifier = Modifier.fillMaxWidth()
                    )
                    PosInvoiceSummaryPane(
                        zeroMoney = zeroMoney,
                        taxRate = taxRate,
                        onOpenSettings = onOpenSettings,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun PosCatalogPane(
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onOpenInventory: () -> Unit,
    modifier: Modifier = Modifier
) {
    ErpSectionCard(
        title = "البحث السريع والباركود",
        subtitle = "ابحث باسم الصنف أو امسح الباركود لإضافته للفاتورة",
        icon = Icons.Rounded.QrCodeScanner,
        modifier = modifier
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
            ErpTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                label = "بحث سريع بالاسم أو الباركود",
                leadingIcon = Icons.Rounded.Search,
                testTag = "pos_search_input"
            )
            val trimmedQuery = searchQuery.trim()
            ErpEmptyState(
                icon = Icons.Rounded.PointOfSale,
                title = if (trimmedQuery.isEmpty()) {
                    "لا توجد أصناف مسجلة للبيع بعد"
                } else {
                    "لا توجد نتائج مطابقة لـ \"$trimmedQuery\""
                },
                subtitle = "ستظهر الأصناف الجاهزة للبيع هنا فور تفعيل إدارة الأصناف والمخزون وإضافة بضاعة المتجر.",
                actionButton = {
                    ErpOutlinedButton(
                        text = "استعراض شاشة المخزون",
                        icon = Icons.Rounded.Inventory2,
                        onClick = onOpenInventory
                    )
                }
            )
        }
    }
}

@Composable
private fun PosInvoiceSummaryPane(
    zeroMoney: String,
    taxRate: String,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    ErpSectionCard(
        title = "ملخص الفاتورة الحالية",
        subtitle = "حساب تلقائي دقيق عبر BigDecimal",
        icon = Icons.AutoMirrored.Rounded.ReceiptLong,
        modifier = modifier
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
            SummaryAmountRow("عدد الأصناف", "0")
            SummaryAmountRow("المجموع الفرعي", zeroMoney)
            SummaryAmountRow("الضريبة ($taxRate%)", zeroMoney)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "الإجمالي المستحق",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = zeroMoney,
                    style = ErpTextStyles.moneyLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(modifier = Modifier.height(ErpSpacing.xxs))
            ErpOutlinedButton(
                text = "ضبط تذييل الفاتورة والضريبة",
                icon = Icons.Rounded.Settings,
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun SalesScreen(
    store: Store?,
    onOpenPos: () -> Unit
) {
    val currency = store?.currency ?: Currency.SAR
    val zeroMoney = ArabicFormatters.formatMoneyWithCurrency(Money.ZERO, currency)

    ModuleScreenContainer(testTag = "sales_screen") {
        ErpPageHeader(
            title = "فواتير المبيعات",
            subtitle = "سجل جميع الفواتير الصادرة والمرتجعات للمتجر"
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
        ) {
            ErpKpiCard(
                label = "مبيعات اليوم",
                value = zeroMoney,
                helperText = "0 فاتورة",
                icon = Icons.AutoMirrored.Rounded.ReceiptLong,
                modifier = Modifier.weight(1f)
            )
            ErpKpiCard(
                label = "المبيعات الآجلة",
                value = zeroMoney,
                helperText = "لا توجد فواتير آجلة",
                icon = Icons.Rounded.People,
                accentColor = ErpTheme.semanticColors.warning,
                modifier = Modifier.weight(1f)
            )
        }
        ErpSectionCard(
            title = "جدول فواتير المبيعات",
            icon = Icons.AutoMirrored.Rounded.ReceiptLong
        ) {
            ErpDataTable<Unit>(
                columns = listOf(
                    ErpTableColumn("رقم الفاتورة", 1.1f, isNumeric = true) { "" },
                    ErpTableColumn("العميل", 1.2f) { "" },
                    ErpTableColumn("الدفع", 0.9f) { "" },
                    ErpTableColumn("الإجمالي", 1.1f, isNumeric = true, align = TextAlign.End) { "" }
                ),
                rows = emptyList(),
                emptyTitle = "لا توجد فواتير مبيعات مسجلة",
                emptySubtitle = "ستُدرج الفواتير هنا تلقائياً عند تسجيل أول عملية بيع من نقطة البيع.",
                emptyAction = {
                    ErpOutlinedButton(
                        text = "الانتقال إلى نقطة البيع",
                        icon = Icons.Rounded.PointOfSale,
                        onClick = onOpenPos
                    )
                }
            )
        }
    }
}

@Composable
fun PurchasesScreen(
    store: Store?
) {
    val currency = store?.currency ?: Currency.SAR
    val zeroMoney = ArabicFormatters.formatMoneyWithCurrency(Money.ZERO, currency)

    ModuleScreenContainer(testTag = "purchases_screen") {
        ErpPageHeader(
            title = "المشتريات والموردون",
            subtitle = "فواتير التوريد وتكاليف الشراء وحسابات الموردين"
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
        ) {
            ErpKpiCard(
                label = "إجمالي المشتريات",
                value = zeroMoney,
                helperText = "0 فاتورة توريد",
                icon = Icons.Rounded.ShoppingBag,
                modifier = Modifier.weight(1f)
            )
            ErpKpiCard(
                label = "مستحقات الموردين",
                value = zeroMoney,
                helperText = "0 مورد مسجل",
                icon = Icons.Rounded.AccountBalanceWallet,
                accentColor = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f)
            )
        }
        ErpSectionCard(
            title = "سجل فواتير المشتريات",
            icon = Icons.Rounded.ShoppingBag
        ) {
            ErpDataTable<Unit>(
                columns = listOf(
                    ErpTableColumn("رقم الفاتورة", 1.1f, isNumeric = true) { "" },
                    ErpTableColumn("المورد", 1.3f) { "" },
                    ErpTableColumn("الحالة", 0.9f) { "" },
                    ErpTableColumn("الإجمالي", 1.1f, isNumeric = true, align = TextAlign.End) { "" }
                ),
                rows = emptyList(),
                emptyTitle = "لا توجد فواتير مشتريات بعد",
                emptySubtitle = "عند بدء تسجيل التوريدات والموردين في المراحل القادمة ستظهر جميع فواتير الشراء هنا."
            )
        }
    }
}

@Composable
fun InventoryScreen(
    store: Store?,
    settings: AppSettings?,
    onOpenSettings: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    val currency = store?.currency ?: Currency.SAR
    val zeroMoney = ArabicFormatters.formatMoneyWithCurrency(Money.ZERO, currency)
    val lowStockLimit = settings?.lowStockAlertThreshold ?: 5

    ModuleScreenContainer(testTag = "inventory_screen") {
        ErpPageHeader(
            title = "الأصناف والمخزون",
            subtitle = "إدارة المنتجات، الوحدات، الجرد، وحدود التنبيه",
            badge = {
                ErpStatusBadge(text = "حد التنبيه: $lowStockLimit", tone = BadgeTone.INFO)
            }
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
        ) {
            ErpKpiCard(
                label = "إجمالي الأصناف",
                value = "0",
                helperText = "نقص مخزون: 0 صنف",
                icon = Icons.Rounded.Inventory2,
                modifier = Modifier.weight(1f)
            )
            ErpKpiCard(
                label = "قيمة المخزون بالتكلفة",
                value = zeroMoney,
                helperText = "عملة التقييم: ${currency.code}",
                icon = Icons.Rounded.AccountBalanceWallet,
                modifier = Modifier.weight(1f)
            )
        }
        ErpTextField(
            value = search,
            onValueChange = { search = it },
            label = "بحث في الأصناف بالاسم أو الباركود",
            leadingIcon = Icons.Rounded.Search,
            testTag = "inventory_search_input"
        )
        ErpSectionCard(
            title = "دليل الأصناف والكميات",
            icon = Icons.Rounded.Inventory2
        ) {
            ErpDataTable<Unit>(
                columns = listOf(
                    ErpTableColumn("الصنف", 1.5f) { "" },
                    ErpTableColumn("الوحدة", 0.8f) { "" },
                    ErpTableColumn("السعر", 1.0f, isNumeric = true, align = TextAlign.End) { "" },
                    ErpTableColumn("المتوفر", 0.8f, isNumeric = true, align = TextAlign.End) { "" }
                ),
                rows = emptyList(),
                emptyTitle = if (search.trim().isEmpty()) {
                    "المخزون فارغ حالياً"
                } else {
                    "لا توجد أصناف مطابقة لـ \"${search.trim()}\""
                },
                emptySubtitle = "لم تُضف أصناف بعد. سيتم تفعيل إضافة الأصناف وحركات الجرد في المرحلة الثانية، ويمكنك الآن ضبط حد تنبيه النقص من الإعدادات.",
                emptyAction = {
                    ErpOutlinedButton(
                        text = "ضبط حد تنبيه المخزون ($lowStockLimit)",
                        icon = Icons.Rounded.Settings,
                        onClick = onOpenSettings
                    )
                }
            )
        }
    }
}

@Composable
fun CashBoxScreen(
    store: Store?,
    activeUser: UserAccount?,
    onOpenSettings: () -> Unit
) {
    val currency = store?.currency ?: Currency.SAR
    val openingBalance = store?.openingCapital ?: Money.ZERO
    val formattedOpening = ArabicFormatters.formatMoneyWithCurrency(openingBalance, currency)
    val zeroMoney = ArabicFormatters.formatMoneyWithCurrency(Money.ZERO, currency)

    ModuleScreenContainer(testTag = "cash_box_screen") {
        ErpPageHeader(
            title = "الصناديق والورديات",
            subtitle = "الرصيد الافتتاحي الحقيقي وحركة السيولة اليومية للمتجر"
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
        ) {
            ErpKpiCard(
                label = "الرصيد الافتتاحي المسجّل",
                value = formattedOpening,
                helperText = "مسؤول الجلسة: ${activeUser?.fullName ?: "-"}",
                icon = Icons.Rounded.AccountBalanceWallet,
                accentColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            ErpKpiCard(
                label = "صافي حركة اليوم",
                value = zeroMoney,
                helperText = "لا توجد سندات قبض أو صرف اليوم",
                icon = Icons.Rounded.Payments,
                accentColor = ErpTheme.semanticColors.info,
                modifier = Modifier.weight(1f)
            )
        }
        ErpSectionCard(
            title = "حركات الصندوق النقدي",
            subtitle = "تُحتسب الأرصدة بدقة BigDecimal انطلاقاً من رأس المال الافتتاحي",
            icon = Icons.Rounded.AccountBalanceWallet
        ) {
            ErpDataTable<Unit>(
                columns = listOf(
                    ErpTableColumn("نوع الحركة", 1.2f) { "" },
                    ErpTableColumn("البيان", 1.4f) { "" },
                    ErpTableColumn("المبلغ", 1.1f, isNumeric = true, align = TextAlign.End) { "" }
                ),
                rows = emptyList(),
                emptyTitle = "لا توجد حركات صندوق إضافية بعد",
                emptySubtitle = "الرصيد الحالي يعكس رأس المال الافتتاحي المعتمد في إعدادات المتجر ($formattedOpening).",
                emptyAction = {
                    ErpOutlinedButton(
                        text = "تعديل رأس المال الافتتاحي",
                        icon = Icons.Rounded.Settings,
                        onClick = onOpenSettings
                    )
                }
            )
        }
    }
}

@Composable
fun CustomersDebtsScreen(
    store: Store?
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val currency = store?.currency ?: Currency.SAR
    val zeroMoney = ArabicFormatters.formatMoneyWithCurrency(Money.ZERO, currency)

    ModuleScreenContainer(testTag = "customers_screen") {
        ErpPageHeader(
            title = "العملاء والديون",
            subtitle = "إدارة الذمم المدينة (لنا) والذمم الدائنة (علينا) وسندات السداد"
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
        ) {
            ErpKpiCard(
                label = "ديون لنا (العملاء)",
                value = zeroMoney,
                helperText = "0 عميل بمديونية",
                icon = Icons.Rounded.People,
                accentColor = ErpTheme.semanticColors.warning,
                modifier = Modifier.weight(1f)
            )
            ErpKpiCard(
                label = "ديون علينا (الموردون)",
                value = zeroMoney,
                helperText = "0 مورد بمستحقات",
                icon = Icons.Rounded.ShoppingBag,
                accentColor = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs)) {
            FilterChip(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                label = { Text("ذمم العملاء (لنا)", style = MaterialTheme.typography.labelMedium) }
            )
            FilterChip(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                label = { Text("ذمم الموردين (علينا)", style = MaterialTheme.typography.labelMedium) }
            )
        }
        ErpSectionCard(
            title = if (selectedTab == 0) "كشف حسابات العملاء" else "كشف حسابات الموردين",
            icon = Icons.Rounded.People
        ) {
            ErpDataTable<Unit>(
                columns = listOf(
                    ErpTableColumn("الاسم", 1.5f) { "" },
                    ErpTableColumn("الهاتف", 1.1f, isNumeric = true) { "" },
                    ErpTableColumn("الرصيد", 1.1f, isNumeric = true, align = TextAlign.End) { "" }
                ),
                rows = emptyList(),
                emptyTitle = if (selectedTab == 0) "لا يوجد عملاء مسجلون بعد" else "لا يوجد موردون مسجلون بعد",
                emptySubtitle = "ستظهر كشوفات الذمم وسندات القبض والصرف هنا فور إضافة العملاء والموردين."
            )
        }
    }
}

@Composable
fun ExpensesScreen(
    store: Store?
) {
    val currency = store?.currency ?: Currency.SAR
    val zeroMoney = ArabicFormatters.formatMoneyWithCurrency(Money.ZERO, currency)

    ModuleScreenContainer(testTag = "expenses_screen") {
        ErpPageHeader(
            title = "المصروفات التشغيلية",
            subtitle = "توثيق مصاريف الإيجار والكهرباء والرواتب والنقل"
        )
        ErpKpiCard(
            label = "إجمالي المصروفات المسجلة",
            value = zeroMoney,
            helperText = "0 سند صرف مسجل",
            icon = Icons.Rounded.Payments,
            accentColor = MaterialTheme.colorScheme.error,
            modifier = Modifier.fillMaxWidth()
        )
        ErpSectionCard(
            title = "سجل المصروفات",
            icon = Icons.Rounded.Payments
        ) {
            ErpDataTable<Unit>(
                columns = listOf(
                    ErpTableColumn("البند", 1.4f) { "" },
                    ErpTableColumn("التصنيف", 1.0f) { "" },
                    ErpTableColumn("المبلغ", 1.0f, isNumeric = true, align = TextAlign.End) { "" },
                    ErpTableColumn("التاريخ", 1.0f, isNumeric = true, align = TextAlign.End) { "" }
                ),
                rows = emptyList(),
                emptyTitle = "لا توجد مصروفات مسجلة",
                emptySubtitle = "لم يتم تسجيل أي مصروف تشغيلي بعد."
            )
        }
    }
}

@Composable
fun ReportsScreen(
    store: Store?,
    auditLogCount: Int,
    onOpenAuditLog: () -> Unit
) {
    val currency = store?.currency ?: Currency.SAR
    val opening = ArabicFormatters.formatMoneyWithCurrency(store?.openingCapital ?: Money.ZERO, currency)
    val zeroMoney = ArabicFormatters.formatMoneyWithCurrency(Money.ZERO, currency)

    ModuleScreenContainer(testTag = "reports_screen") {
        ErpPageHeader(
            title = "التقارير المالية",
            subtitle = "ملخص الأداء المالي الحقيقي المستخرج من قاعدة بيانات المتجر"
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
        ) {
            ErpKpiCard(
                label = "رأس المال الافتتاحي",
                value = opening,
                helperText = "قيمة فعلية من SQLite",
                icon = Icons.Rounded.AccountBalanceWallet,
                modifier = Modifier.weight(1f)
            )
            ErpKpiCard(
                label = "صافي الربح التقديري",
                value = zeroMoney,
                helperText = "بانتظار فواتير المبيعات والتكلفة",
                icon = Icons.Rounded.Assessment,
                accentColor = ErpTheme.semanticColors.success,
                modifier = Modifier.weight(1f)
            )
        }
        ErpSectionCard(
            title = "التقارير المحاسبية الدورية",
            subtitle = "تتضمن القائمة تقارير الأرباح والخسائر والضرائب والتدفقات النقدية",
            icon = Icons.Rounded.Assessment
        ) {
            ErpEmptyState(
                icon = Icons.Rounded.Assessment,
                title = "لا توجد حركات مالية لتوليد تقرير أرباح بعد",
                subtitle = "يوجد حالياً $auditLogCount قيد موثّق في سجل التدقيق. ستتفعّل تقارير المبيعات والربحية تلقائياً فور بدء التسجيل التجاري.",
                actionButton = {
                    ErpOutlinedButton(
                        text = "استعراض سجل التدقيق ($auditLogCount)",
                        icon = Icons.AutoMirrored.Rounded.FactCheck,
                        onClick = onOpenAuditLog
                    )
                }
            )
        }
    }
}

@Composable
private fun ModuleScreenContainer(
    testTag: String,
    content: @Composable () -> Unit
) {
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
                .testTag(testTag),
            verticalArrangement = Arrangement.spacedBy(ErpSpacing.sectionGap)
        ) {
            content()
            Spacer(modifier = Modifier.height(ErpSpacing.sm))
        }
    }
}

@Composable
private fun SummaryAmountRow(label: String, value: String) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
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
