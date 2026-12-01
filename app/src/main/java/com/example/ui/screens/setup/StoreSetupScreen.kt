package com.example.ui.screens.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.components.AlertsSettingsCard
import com.example.ui.components.BackupSettingsCard
import com.example.ui.components.BadgeTone
import com.example.ui.components.CurrenciesAndExchangeRatesCard
import com.example.ui.components.DiscountSettingsCard
import com.example.ui.components.ErpHeroHeader
import com.example.ui.components.ErpMoneyTextField
import com.example.ui.components.ErpOutlinedButton
import com.example.ui.components.ErpPinTextField
import com.example.ui.components.ErpPrimaryButton
import com.example.ui.components.ErpSectionCard
import com.example.ui.components.ErpStatusBadge
import com.example.ui.components.ErpTextField
import com.example.ui.components.InventorySettingsCard
import com.example.ui.components.InvoiceSettingsCard
import com.example.ui.components.StoreLogoPickerRow
import com.example.ui.components.UserPermissionsPolicyCard
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import com.example.ui.theme.ErpTheme

@Composable
fun StoreSetupScreen(
    viewModel: StoreSetupViewModel,
    onSetupSuccess: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val semantic = ErpTheme.semanticColors

    LaunchedEffect(state.setupCompleted) {
        if (state.setupCompleted) {
            onSetupSuccess()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .safeDrawingPadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = ErpSizes.formMaxWidth)
                    .verticalScroll(rememberScrollState())
                    .padding(ErpSpacing.screenPadding)
                    .testTag("store_setup_screen"),
                verticalArrangement = Arrangement.spacedBy(ErpSpacing.sectionGap)
            ) {
                ErpHeroHeader {
                    ErpStatusBadge(
                        text = "الإعداد الأولي للمتجر • حفظ محلي Offline-First",
                        tone = BadgeTone.SUCCESS
                    )
                    Spacer(modifier = Modifier.height(ErpSpacing.sm))
                    Text(
                        text = stringResource(id = R.string.setup_title),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = semantic.onBannerText
                    )
                    Spacer(modifier = Modifier.height(ErpSpacing.xxs))
                    Text(
                        text = stringResource(id = R.string.setup_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = semantic.onBannerText.copy(alpha = 0.85f)
                    )
                }

                // 1. بيانات المتجر والشعار والتواصل
                ErpSectionCard(
                    title = stringResource(id = R.string.setup_section_store),
                    subtitle = "اسم المتجر، الشعار، وبيانات التواصل الرسمية للفواتير والتقارير",
                    icon = Icons.Rounded.Storefront
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
                        StoreLogoPickerRow(
                            logoPath = state.logoPath,
                            enabled = !state.isSubmitting,
                            onLogoSaved = viewModel::onLogoPathChange,
                            onLogoError = viewModel::onLogoError,
                            onRemoveLogo = { viewModel.onLogoPathChange("") }
                        )
                        ErpTextField(
                            value = state.storeName,
                            onValueChange = viewModel::onStoreNameChange,
                            label = "اسم البقالة / المتجر *",
                            placeholder = "مثال: تموينات البركة الحديثة",
                            leadingIcon = Icons.Rounded.Storefront,
                            testTag = "setup_store_name_input"
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(ErpSpacing.itemGap)
                        ) {
                            ErpTextField(
                                value = state.phone,
                                onValueChange = viewModel::onPhoneChange,
                                label = "رقم الهاتف الأساسي",
                                placeholder = "770000000",
                                leadingIcon = Icons.Rounded.Phone,
                                keyboardType = KeyboardType.Phone,
                                modifier = Modifier.weight(1f),
                                testTag = "setup_phone_input"
                            )
                            ErpTextField(
                                value = state.secondaryPhone,
                                onValueChange = viewModel::onSecondaryPhoneChange,
                                label = "هاتف إضافي / واتساب",
                                placeholder = "اختياري",
                                leadingIcon = Icons.Rounded.Phone,
                                keyboardType = KeyboardType.Phone,
                                modifier = Modifier.weight(1f),
                                testTag = "setup_secondary_phone_input"
                            )
                        }
                        ErpTextField(
                            value = state.email,
                            onValueChange = viewModel::onEmailChange,
                            label = "البريد الإلكتروني (اختياري)",
                            placeholder = "store@example.com",
                            leadingIcon = Icons.Rounded.Email,
                            keyboardType = KeyboardType.Email,
                            testTag = "setup_email_input"
                        )
                        ErpTextField(
                            value = state.address,
                            onValueChange = viewModel::onAddressChange,
                            label = "العنوان / الموقع",
                            placeholder = "المدينة - الحي - الشارع",
                            leadingIcon = Icons.Rounded.LocationOn,
                            testTag = "setup_address_input"
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(ErpSpacing.itemGap)
                        ) {
                            ErpTextField(
                                value = state.commercialRegistration,
                                onValueChange = viewModel::onCommercialRegChange,
                                label = "السجل التجاري (اختياري)",
                                leadingIcon = Icons.Rounded.Badge,
                                modifier = Modifier.weight(1f),
                                testTag = "setup_cr_input"
                            )
                            ErpTextField(
                                value = state.taxNumber,
                                onValueChange = viewModel::onTaxNumberChange,
                                label = "الرقم الضريبي (اختياري)",
                                leadingIcon = Icons.AutoMirrored.Rounded.ReceiptLong,
                                modifier = Modifier.weight(1f),
                                testTag = "setup_tax_number_input"
                            )
                        }
                    }
                }

                // 2. العملة الأساسية والعملات الأخرى وأسعار الصرف التاريخية
                CurrenciesAndExchangeRatesCard(
                    baseCurrency = state.currency,
                    enabledSecondaryCurrencies = state.enabledSecondaryCurrencies,
                    exchangeRateInputs = state.exchangeRateInputs,
                    exchangeRateNotes = "",
                    showNotesField = false,
                    exchangeRateHistory = emptyList(),
                    enabled = !state.isSubmitting,
                    tagPrefix = "setup",
                    onBaseCurrencyChange = viewModel::onCurrencyChange,
                    onToggleSecondaryCurrency = viewModel::onToggleSecondaryCurrency,
                    onExchangeRateInputChange = viewModel::onExchangeRateInputChange,
                    onExchangeRateNotesChange = {}
                )

                // 3. رأس المال الافتتاحي والضريبة
                ErpSectionCard(
                    title = stringResource(id = R.string.setup_section_finance),
                    subtitle = "جميع القيم المالية تُحفظ بدقة BigDecimal دون أي تقريب عائم",
                    icon = Icons.Rounded.AccountBalance
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
                        ErpMoneyTextField(
                            value = state.openingCapital,
                            onValueChange = viewModel::onOpeningCapitalChange,
                            label = "رأس المال الافتتاحي",
                            currencySymbol = state.currency.symbol,
                            supportingText = "يمثل رصيد التأسيس المحاسبي للمتجر بالعملة الأساسية (${state.currency.code})",
                            testTag = "setup_opening_capital_input"
                        )
                        ErpMoneyTextField(
                            value = state.defaultTaxRate,
                            onValueChange = viewModel::onDefaultTaxRateChange,
                            label = "نسبة الضريبة الافتراضية (%)",
                            currencySymbol = "%",
                            supportingText = "أدخل 0.00 في حال عدم تطبيق ضريبة مضافة",
                            testTag = "setup_tax_rate_input"
                        )
                    }
                }

                // 4. حساب المالك الأول
                ErpSectionCard(
                    title = stringResource(id = R.string.setup_section_owner),
                    subtitle = "يحصل هذا الحساب تلقائياً على دور مالك المتجر وكامل الصلاحيات",
                    icon = Icons.Rounded.AdminPanelSettings
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
                        ErpTextField(
                            value = state.ownerFullName,
                            onValueChange = viewModel::onOwnerFullNameChange,
                            label = "الاسم الكامل للمالك *",
                            placeholder = "مثال: محمد عبدالله السالمي",
                            leadingIcon = Icons.Rounded.Person,
                            testTag = "setup_owner_name_input"
                        )
                        ErpTextField(
                            value = state.ownerUsername,
                            onValueChange = viewModel::onOwnerUsernameChange,
                            label = "اسم المستخدم للدخول *",
                            supportingText = "بدون مسافات، 3 أحرف على الأقل",
                            testTag = "setup_owner_username_input"
                        )
                        ErpPinTextField(
                            value = state.ownerPin,
                            onValueChange = viewModel::onOwnerPinChange,
                            label = "رمز الدخول السري (PIN) *",
                            supportingText = "يُحفظ مشفراً بملح عشوائي (Salted SHA-256)",
                            testTag = "setup_owner_pin_input"
                        )
                        ErpPinTextField(
                            value = state.confirmPin,
                            onValueChange = viewModel::onConfirmPinChange,
                            label = "تأكيد رمز الدخول السري *",
                            supportingText = "أعد إدخال نفس الرمز للتأكيد",
                            testTag = "setup_confirm_pin_input"
                        )
                    }
                }

                // 5. إعدادات النظام التشغيلية التفصيلية (الفواتير، المخزون، الخصومات، الصلاحيات، التنبيهات، النسخ)
                ErpOutlinedButton(
                    text = if (state.showSystemPolicies) {
                        "إخفاء إعدادات النظام التفصيلية"
                    } else {
                        "تخصيص إعدادات الفواتير والمخزون والخصومات والصلاحيات والتنبيهات والنسخ"
                    },
                    icon = if (state.showSystemPolicies) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    onClick = viewModel::onToggleSystemPolicies,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "setup_toggle_policies_button"
                )

                if (state.showSystemPolicies) {
                    InvoiceSettingsCard(
                        invoicePrefix = state.invoicePrefix,
                        invoiceNextNumber = state.invoiceNextNumber,
                        invoiceHeaderNote = state.invoiceHeaderNote,
                        receiptFooterNote = state.receiptFooterNote,
                        showLogoOnInvoice = state.showLogoOnInvoice,
                        autoPrintInvoice = state.autoPrintInvoice,
                        allowCreditSales = state.allowCreditSales,
                        enabled = !state.isSubmitting,
                        tagPrefix = "setup",
                        onInvoicePrefixChange = viewModel::onInvoicePrefixChange,
                        onInvoiceNextNumberChange = viewModel::onInvoiceNextNumberChange,
                        onInvoiceHeaderNoteChange = viewModel::onInvoiceHeaderNoteChange,
                        onReceiptFooterChange = viewModel::onReceiptFooterNoteChange,
                        onShowLogoOnInvoiceChange = viewModel::onShowLogoOnInvoiceChange,
                        onAutoPrintInvoiceChange = viewModel::onAutoPrintInvoiceChange,
                        onAllowCreditSalesChange = viewModel::onAllowCreditSalesChange
                    )

                    InventorySettingsCard(
                        lowStockAlertThreshold = state.lowStockAlertThreshold,
                        allowNegativeStock = state.allowNegativeStock,
                        trackExpiryDates = state.trackExpiryDates,
                        expiryAlertDaysBefore = state.expiryAlertDaysBefore,
                        enabled = !state.isSubmitting,
                        tagPrefix = "setup",
                        onLowStockThresholdChange = viewModel::onLowStockThresholdChange,
                        onAllowNegativeStockChange = viewModel::onAllowNegativeStockChange,
                        onTrackExpiryDatesChange = viewModel::onTrackExpiryDatesChange,
                        onExpiryAlertDaysChange = viewModel::onExpiryAlertDaysChange
                    )

                    DiscountSettingsCard(
                        allowDiscounts = state.allowDiscounts,
                        maxCashierDiscountPercent = state.maxCashierDiscountPercent,
                        requireManagerApprovalAboveDiscount = state.requireManagerApprovalAboveDiscount,
                        enabled = !state.isSubmitting,
                        tagPrefix = "setup",
                        onAllowDiscountsChange = viewModel::onAllowDiscountsChange,
                        onMaxCashierDiscountChange = viewModel::onMaxCashierDiscountChange,
                        onRequireManagerApprovalChange = viewModel::onRequireManagerApprovalChange
                    )

                    UserPermissionsPolicyCard(
                        requirePinOnUserSwitch = state.requirePinOnUserSwitch,
                        allowCashierPriceOverride = state.allowCashierPriceOverride,
                        allowCashierReturns = state.allowCashierReturns,
                        allowCashierViewCost = state.allowCashierViewCost,
                        enabled = !state.isSubmitting,
                        tagPrefix = "setup",
                        onRequirePinChange = viewModel::onRequirePinToggle,
                        onAllowCashierPriceOverrideChange = viewModel::onAllowCashierPriceOverrideChange,
                        onAllowCashierReturnsChange = viewModel::onAllowCashierReturnsChange,
                        onAllowCashierViewCostChange = viewModel::onAllowCashierViewCostChange
                    )

                    AlertsSettingsCard(
                        enableLowStockAlerts = state.enableLowStockAlerts,
                        enableExpiryAlerts = state.enableExpiryAlerts,
                        enableDebtDueAlerts = state.enableDebtDueAlerts,
                        debtDueAlertDays = state.debtDueAlertDays,
                        enabled = !state.isSubmitting,
                        tagPrefix = "setup",
                        onEnableLowStockAlertsChange = viewModel::onEnableLowStockAlertsChange,
                        onEnableExpiryAlertsChange = viewModel::onEnableExpiryAlertsChange,
                        onEnableDebtDueAlertsChange = viewModel::onEnableDebtDueAlertsChange,
                        onDebtDueAlertDaysChange = viewModel::onDebtDueAlertDaysChange
                    )

                    BackupSettingsCard(
                        backupReminderDays = state.backupReminderDays,
                        autoLocalBackupEnabled = state.autoLocalBackupEnabled,
                        maxLocalBackupsToKeep = state.maxLocalBackupsToKeep,
                        enabled = !state.isSubmitting,
                        tagPrefix = "setup",
                        onBackupReminderDaysChange = viewModel::onBackupReminderDaysChange,
                        onAutoLocalBackupChange = viewModel::onAutoLocalBackupChange,
                        onMaxLocalBackupsChange = viewModel::onMaxLocalBackupsChange
                    )
                }

                if (!state.validationError.isNullOrBlank()) {
                    Text(
                        text = state.validationError.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = ErpSpacing.xxs)
                    )
                }

                ErpPrimaryButton(
                    text = stringResource(id = R.string.setup_submit),
                    icon = Icons.Rounded.CheckCircle,
                    isLoading = state.isSubmitting,
                    onClick = viewModel::submitSetup,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "setup_submit_button"
                )

                Spacer(modifier = Modifier.height(ErpSpacing.md))
            }
        }
    }
}
