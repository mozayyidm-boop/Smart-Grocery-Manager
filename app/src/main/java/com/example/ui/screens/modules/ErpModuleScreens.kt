package com.example.ui.screens.modules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PointOfSale
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import com.example.core.money.Money
import com.example.core.util.ArabicFormatters
import com.example.domain.model.Currency
import com.example.domain.model.Store
import com.example.domain.model.UserAccount
import com.example.ui.components.ErpDataTable
import com.example.ui.components.ErpEmptyState
import com.example.ui.components.ErpKpiCard
import com.example.ui.components.ErpOutlinedButton
import com.example.ui.components.ErpPageHeader
import com.example.ui.components.ErpSectionCard
import com.example.ui.components.ErpTableColumn
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import com.example.ui.theme.ErpTheme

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
