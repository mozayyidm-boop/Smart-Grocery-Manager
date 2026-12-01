package com.example.ui.screens.settings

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
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.AppThemeMode
import com.example.ui.components.AlertsSettingsCard
import com.example.ui.components.BackupSettingsCard
import com.example.ui.components.BadgeTone
import com.example.ui.components.CurrenciesAndExchangeRatesCard
import com.example.ui.components.DiscountSettingsCard
import com.example.ui.components.ErpAlertStrip
import com.example.ui.components.ErpDropdownSelector
import com.example.ui.components.ErpMoneyTextField
import com.example.ui.components.ErpPageHeader
import com.example.ui.components.ErpPrimaryButton
import com.example.ui.components.ErpSectionCard
import com.example.ui.components.ErpTextField
import com.example.ui.components.InventorySettingsCard
import com.example.ui.components.InvoiceSettingsCard
import com.example.ui.components.StoreLogoPickerRow
import com.example.ui.components.UserPermissionsPolicyCard
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val editable = state.canEditSettings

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
                .testTag("settings_screen"),
            verticalArrangement = Arrangement.spacedBy(ErpSpacing.sectionGap)
        ) {
            ErpPageHeader(
                title = stringResource(id = R.string.settings_title),
                subtitle = "معرّف المتجر الموحّد: ${state.store?.storeId ?: "-"} • تخزين محلي في SQLite"
            )

            if (!state.isLoading && !editable) {
                ErpAlertStrip(
                    title = "وضع القراءة فقط",
                    description = "تعديل إعدادات المتجر والعملات وأسعار الصرف متاح للمالك أو المدير فقط.",
                    tone = BadgeTone.WARNING,
                    icon = Icons.Rounded.Lock
                )
            }

            // 1. بيانات المتجر والشعار والتواصل
            ErpSectionCard(
                title = "بيانات المتجر والشعار والتواصل",
                subtitle = "تظهر في الفواتير والتقارير الرسمية للمتجر",
                icon = Icons.Rounded.Storefront
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
                    StoreLogoPickerRow(
                        logoPath = state.logoPath,
                        enabled = editable,
                        onLogoSaved = viewModel::onLogoPathChange,
                        onLogoError = viewModel::onLogoError,
                        onRemoveLogo = { viewModel.onLogoPathChange("") }
                    )
                    ErpTextField(
                        value = state.storeName,
                        onValueChange = viewModel::onStoreNameChange,
                        label = "اسم المتجر *",
                        enabled = editable,
                        testTag = "settings_store_name_input"
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ErpSpacing.itemGap)
                    ) {
                        ErpTextField(
                            value = state.phone,
                            onValueChange = viewModel::onPhoneChange,
                            label = "رقم الهاتف الأساسي",
                            leadingIcon = Icons.Rounded.Phone,
                            keyboardType = KeyboardType.Phone,
                            enabled = editable,
                            modifier = Modifier.weight(1f),
                            testTag = "settings_phone_input"
                        )
                        ErpTextField(
                            value = state.secondaryPhone,
                            onValueChange = viewModel::onSecondaryPhoneChange,
                            label = "هاتف إضافي / واتساب",
                            leadingIcon = Icons.Rounded.Phone,
                            keyboardType = KeyboardType.Phone,
                            enabled = editable,
                            modifier = Modifier.weight(1f),
                            testTag = "settings_secondary_phone_input"
                        )
                    }
                    ErpTextField(
                        value = state.email,
                        onValueChange = viewModel::onEmailChange,
                        label = "البريد الإلكتروني",
                        leadingIcon = Icons.Rounded.Email,
                        keyboardType = KeyboardType.Email,
                        enabled = editable,
                        testTag = "settings_email_input"
                    )
                    ErpTextField(
                        value = state.address,
                        onValueChange = viewModel::onAddressChange,
                        label = "العنوان",
                        enabled = editable,
                        testTag = "settings_address_input"
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ErpSpacing.itemGap)
                    ) {
                        ErpTextField(
                            value = state.commercialRegistration,
                            onValueChange = viewModel::onCommercialRegChange,
                            label = "السجل التجاري",
                            enabled = editable,
                            modifier = Modifier.weight(1f)
                        )
                        ErpTextField(
                            value = state.taxNumber,
                            onValueChange = viewModel::onTaxNumberChange,
                            label = "الرقم الضريبي",
                            enabled = editable,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // 2. العملة الأساسية، العملات الأخرى، وأسعار الصرف التاريخية
            CurrenciesAndExchangeRatesCard(
                baseCurrency = state.currency,
                enabledSecondaryCurrencies = state.enabledSecondaryCurrencies,
                exchangeRateInputs = state.exchangeRateInputs,
                exchangeRateNotes = state.exchangeRateNotes,
                showNotesField = true,
                exchangeRateHistory = state.exchangeRateHistory,
                enabled = editable,
                tagPrefix = "settings",
                onBaseCurrencyChange = viewModel::onCurrencyChange,
                onToggleSecondaryCurrency = viewModel::onToggleSecondaryCurrency,
                onExchangeRateInputChange = viewModel::onExchangeRateInputChange,
                onExchangeRateNotesChange = viewModel::onExchangeRateNotesChange
            )

            // 3. رأس المال الافتتاحي والضريبة
            ErpSectionCard(
                title = "رأس المال والضريبة",
                subtitle = "حسابات مالية دقيقة بصيغة BigDecimal",
                icon = Icons.Rounded.AccountBalance
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
                    ErpMoneyTextField(
                        value = state.openingCapital,
                        onValueChange = viewModel::onOpeningCapitalChange,
                        label = "رأس المال الافتتاحي",
                        currencySymbol = state.currency.symbol,
                        enabled = editable,
                        testTag = "settings_opening_capital_input"
                    )
                    ErpMoneyTextField(
                        value = state.defaultTaxRate,
                        onValueChange = viewModel::onDefaultTaxRateChange,
                        label = "نسبة الضريبة الافتراضية (%)",
                        currencySymbol = "%",
                        enabled = editable,
                        testTag = "settings_tax_rate_input"
                    )
                }
            }

            // 4. إعدادات الفواتير
            InvoiceSettingsCard(
                invoicePrefix = state.invoicePrefix,
                invoiceNextNumber = state.invoiceNextNumber,
                invoiceHeaderNote = state.invoiceHeaderNote,
                receiptFooterNote = state.receiptFooterNote,
                showLogoOnInvoice = state.showLogoOnInvoice,
                autoPrintInvoice = state.autoPrintInvoice,
                allowCreditSales = state.allowCreditSales,
                enabled = editable,
                tagPrefix = "settings",
                onInvoicePrefixChange = viewModel::onInvoicePrefixChange,
                onInvoiceNextNumberChange = viewModel::onInvoiceNextNumberChange,
                onInvoiceHeaderNoteChange = viewModel::onInvoiceHeaderNoteChange,
                onReceiptFooterChange = viewModel::onReceiptFooterChange,
                onShowLogoOnInvoiceChange = viewModel::onShowLogoOnInvoiceChange,
                onAutoPrintInvoiceChange = viewModel::onAutoPrintInvoiceChange,
                onAllowCreditSalesChange = viewModel::onAllowCreditSalesChange
            )

            // 5. إعدادات المخزون
            InventorySettingsCard(
                lowStockAlertThreshold = state.lowStockAlertThreshold,
                allowNegativeStock = state.allowNegativeStock,
                trackExpiryDates = state.trackExpiryDates,
                expiryAlertDaysBefore = state.expiryAlertDaysBefore,
                enabled = editable,
                tagPrefix = "settings",
                onLowStockThresholdChange = viewModel::onLowStockThresholdChange,
                onAllowNegativeStockChange = viewModel::onAllowNegativeStockChange,
                onTrackExpiryDatesChange = viewModel::onTrackExpiryDatesChange,
                onExpiryAlertDaysChange = viewModel::onExpiryAlertDaysChange
            )

            // 6. إعدادات الخصومات
            DiscountSettingsCard(
                allowDiscounts = state.allowDiscounts,
                maxCashierDiscountPercent = state.maxCashierDiscountPercent,
                requireManagerApprovalAboveDiscount = state.requireManagerApprovalAboveDiscount,
                enabled = editable,
                tagPrefix = "settings",
                onAllowDiscountsChange = viewModel::onAllowDiscountsChange,
                onMaxCashierDiscountChange = viewModel::onMaxCashierDiscountChange,
                onRequireManagerApprovalChange = viewModel::onRequireManagerApprovalChange
            )

            // 7. إعدادات صلاحيات المستخدمين والأمان
            UserPermissionsPolicyCard(
                requirePinOnUserSwitch = state.requirePinOnUserSwitch,
                allowCashierPriceOverride = state.allowCashierPriceOverride,
                allowCashierReturns = state.allowCashierReturns,
                allowCashierViewCost = state.allowCashierViewCost,
                enabled = editable,
                tagPrefix = "settings",
                onRequirePinChange = viewModel::onRequirePinToggle,
                onAllowCashierPriceOverrideChange = viewModel::onAllowCashierPriceOverrideChange,
                onAllowCashierReturnsChange = viewModel::onAllowCashierReturnsChange,
                onAllowCashierViewCostChange = viewModel::onAllowCashierViewCostChange
            )

            // 8. إعدادات التنبيهات
            AlertsSettingsCard(
                enableLowStockAlerts = state.enableLowStockAlerts,
                enableExpiryAlerts = state.enableExpiryAlerts,
                enableDebtDueAlerts = state.enableDebtDueAlerts,
                debtDueAlertDays = state.debtDueAlertDays,
                enabled = editable,
                tagPrefix = "settings",
                onEnableLowStockAlertsChange = viewModel::onEnableLowStockAlertsChange,
                onEnableExpiryAlertsChange = viewModel::onEnableExpiryAlertsChange,
                onEnableDebtDueAlertsChange = viewModel::onEnableDebtDueAlertsChange,
                onDebtDueAlertDaysChange = viewModel::onDebtDueAlertDaysChange
            )

            // 9. إعدادات النسخ الاحتياطي
            BackupSettingsCard(
                backupReminderDays = state.backupReminderDays,
                autoLocalBackupEnabled = state.autoLocalBackupEnabled,
                maxLocalBackupsToKeep = state.maxLocalBackupsToKeep,
                enabled = editable,
                tagPrefix = "settings",
                onBackupReminderDaysChange = viewModel::onBackupReminderDaysChange,
                onAutoLocalBackupChange = viewModel::onAutoLocalBackupChange,
                onMaxLocalBackupsChange = viewModel::onMaxLocalBackupsChange
            )

            // 10. مظهر التطبيق
            ErpSectionCard(
                title = "مظهر التطبيق",
                subtitle = "يُطبق فور الحفظ ويُحفظ محلياً في SQLite",
                icon = Icons.Rounded.Palette
            ) {
                ErpDropdownSelector(
                    label = "السمة (الوضع النهاري / الليلي)",
                    selectedItem = state.themeMode,
                    items = AppThemeMode.entries,
                    itemLabel = { it.arabicLabel },
                    onItemSelected = viewModel::onThemeModeChange,
                    enabled = editable,
                    testTag = "settings_theme_selector"
                )
            }

            if (editable) {
                ErpPrimaryButton(
                    text = "حفظ جميع الإعدادات",
                    icon = Icons.Rounded.Save,
                    isLoading = state.isSaving,
                    onClick = viewModel::saveSettings,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "settings_save_button"
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
