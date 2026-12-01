package com.example.ui.screens.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.feedback.FeedbackManager
import com.example.core.money.Money
import com.example.core.result.AppResult
import com.example.domain.model.Currency
import com.example.domain.usecase.InitializeStoreUseCase
import com.example.domain.usecase.StoreInitializationRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class StoreSetupUiState(
    // بيانات المتجر والشعار والتواصل
    val storeName: String = "",
    val logoPath: String = "",
    val commercialRegistration: String = "",
    val taxNumber: String = "",
    val phone: String = "",
    val secondaryPhone: String = "",
    val email: String = "",
    val address: String = "",

    // العملات وأسعار الصرف (بدون أي أسعار صرف مفترضة)
    val currency: Currency = Currency.YER_NEW,
    val enabledSecondaryCurrencies: Set<Currency> = emptySet(),
    val exchangeRateInputs: Map<Currency, String> = emptyMap(),
    val openingCapital: String = "0.00",
    val defaultTaxRate: String = "0.00",

    // حساب المالك
    val ownerFullName: String = "",
    val ownerUsername: String = "admin",
    val ownerPin: String = "",
    val confirmPin: String = "",

    // إعدادات الفواتير
    val invoicePrefix: String = "INV-",
    val invoiceNextNumber: String = "1",
    val invoiceHeaderNote: String = "",
    val receiptFooterNote: String = "",
    val showLogoOnInvoice: Boolean = true,
    val autoPrintInvoice: Boolean = false,
    val allowCreditSales: Boolean = true,

    // إعدادات المخزون
    val lowStockAlertThreshold: String = "5",
    val allowNegativeStock: Boolean = false,
    val trackExpiryDates: Boolean = true,
    val expiryAlertDaysBefore: String = "30",

    // إعدادات الخصومات
    val allowDiscounts: Boolean = true,
    val maxCashierDiscountPercent: String = "5.00",
    val requireManagerApprovalAboveDiscount: Boolean = true,

    // إعدادات صلاحيات المستخدمين
    val requirePinOnUserSwitch: Boolean = true,
    val allowCashierPriceOverride: Boolean = false,
    val allowCashierReturns: Boolean = false,
    val allowCashierViewCost: Boolean = false,

    // إعدادات التنبيهات
    val enableLowStockAlerts: Boolean = true,
    val enableExpiryAlerts: Boolean = true,
    val enableDebtDueAlerts: Boolean = true,
    val debtDueAlertDays: String = "7",

    // إعدادات النسخ الاحتياطي
    val backupReminderDays: String = "7",
    val autoLocalBackupEnabled: Boolean = true,
    val maxLocalBackupsToKeep: String = "10",

    val showSystemPolicies: Boolean = false,
    val isSubmitting: Boolean = false,
    val validationError: String? = null,
    val setupCompleted: Boolean = false
)

class StoreSetupViewModel(
    private val initializeStoreUseCase: InitializeStoreUseCase,
    private val feedbackManager: FeedbackManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(StoreSetupUiState())
    val uiState: StateFlow<StoreSetupUiState> = _uiState.asStateFlow()

    fun onStoreNameChange(value: String) = _uiState.update { it.copy(storeName = value, validationError = null) }
    fun onLogoPathChange(path: String) = _uiState.update { it.copy(logoPath = path, validationError = null) }
    fun onLogoError(message: String) = feedbackManager.showError("تعذر تحميل الشعار", message)
    fun onCommercialRegChange(value: String) = _uiState.update { it.copy(commercialRegistration = value) }
    fun onTaxNumberChange(value: String) = _uiState.update { it.copy(taxNumber = value) }
    fun onPhoneChange(value: String) = _uiState.update { it.copy(phone = value) }
    fun onSecondaryPhoneChange(value: String) = _uiState.update { it.copy(secondaryPhone = value) }
    fun onEmailChange(value: String) = _uiState.update { it.copy(email = value, validationError = null) }
    fun onAddressChange(value: String) = _uiState.update { it.copy(address = value) }

    fun onCurrencyChange(value: Currency) = _uiState.update { prev ->
        // عند تغيير العملة الأساسية نُزيلها من العملات الثانوية ونُفرغ أسعار الصرف القديمة لمنع أي افتراض غير مقصود
        prev.copy(
            currency = value,
            enabledSecondaryCurrencies = prev.enabledSecondaryCurrencies - value,
            exchangeRateInputs = emptyMap(),
            validationError = null
        )
    }

    fun onToggleSecondaryCurrency(target: Currency) = _uiState.update { prev ->
        if (target == prev.currency) return@update prev
        val nextSet = if (target in prev.enabledSecondaryCurrencies) {
            prev.enabledSecondaryCurrencies - target
        } else {
            prev.enabledSecondaryCurrencies + target
        }
        val nextRates = prev.exchangeRateInputs.toMutableMap()
        if (target !in nextSet) {
            nextRates.remove(target)
        }
        prev.copy(
            enabledSecondaryCurrencies = nextSet,
            exchangeRateInputs = nextRates,
            validationError = null
        )
    }

    fun onExchangeRateInputChange(currency: Currency, value: String) = _uiState.update { prev ->
        val updated = prev.exchangeRateInputs.toMutableMap()
        updated[currency] = value
        prev.copy(exchangeRateInputs = updated, validationError = null)
    }

    fun onOpeningCapitalChange(value: String) = _uiState.update { it.copy(openingCapital = value, validationError = null) }
    fun onDefaultTaxRateChange(value: String) = _uiState.update { it.copy(defaultTaxRate = value, validationError = null) }
    fun onOwnerFullNameChange(value: String) = _uiState.update { it.copy(ownerFullName = value, validationError = null) }
    fun onOwnerUsernameChange(value: String) = _uiState.update { it.copy(ownerUsername = value, validationError = null) }
    fun onOwnerPinChange(value: String) = _uiState.update { it.copy(ownerPin = value, validationError = null) }
    fun onConfirmPinChange(value: String) = _uiState.update { it.copy(confirmPin = value, validationError = null) }

    // سياسات النظام
    fun onToggleSystemPolicies() = _uiState.update { it.copy(showSystemPolicies = !it.showSystemPolicies) }
    fun onInvoicePrefixChange(value: String) = _uiState.update { it.copy(invoicePrefix = value) }
    fun onInvoiceNextNumberChange(value: String) = _uiState.update { it.copy(invoiceNextNumber = digitsOnly(value)) }
    fun onInvoiceHeaderNoteChange(value: String) = _uiState.update { it.copy(invoiceHeaderNote = value) }
    fun onReceiptFooterNoteChange(value: String) = _uiState.update { it.copy(receiptFooterNote = value) }
    fun onShowLogoOnInvoiceChange(value: Boolean) = _uiState.update { it.copy(showLogoOnInvoice = value) }
    fun onAutoPrintInvoiceChange(value: Boolean) = _uiState.update { it.copy(autoPrintInvoice = value) }
    fun onAllowCreditSalesChange(value: Boolean) = _uiState.update { it.copy(allowCreditSales = value) }
    fun onLowStockThresholdChange(value: String) = _uiState.update { it.copy(lowStockAlertThreshold = digitsOnly(value)) }
    fun onAllowNegativeStockChange(value: Boolean) = _uiState.update { it.copy(allowNegativeStock = false) }
    fun onTrackExpiryDatesChange(value: Boolean) = _uiState.update { it.copy(trackExpiryDates = value) }
    fun onExpiryAlertDaysChange(value: String) = _uiState.update { it.copy(expiryAlertDaysBefore = digitsOnly(value)) }
    fun onAllowDiscountsChange(value: Boolean) = _uiState.update { it.copy(allowDiscounts = value) }
    fun onMaxCashierDiscountChange(value: String) = _uiState.update { it.copy(maxCashierDiscountPercent = value, validationError = null) }
    fun onRequireManagerApprovalChange(value: Boolean) = _uiState.update { it.copy(requireManagerApprovalAboveDiscount = value) }
    fun onRequirePinToggle(value: Boolean) = _uiState.update { it.copy(requirePinOnUserSwitch = value) }
    fun onAllowCashierPriceOverrideChange(value: Boolean) = _uiState.update { it.copy(allowCashierPriceOverride = value) }
    fun onAllowCashierReturnsChange(value: Boolean) = _uiState.update { it.copy(allowCashierReturns = value) }
    fun onAllowCashierViewCostChange(value: Boolean) = _uiState.update { it.copy(allowCashierViewCost = false) }
    fun onEnableLowStockAlertsChange(value: Boolean) = _uiState.update { it.copy(enableLowStockAlerts = value) }
    fun onEnableExpiryAlertsChange(value: Boolean) = _uiState.update { it.copy(enableExpiryAlerts = value) }
    fun onEnableDebtDueAlertsChange(value: Boolean) = _uiState.update { it.copy(enableDebtDueAlerts = value) }
    fun onDebtDueAlertDaysChange(value: String) = _uiState.update { it.copy(debtDueAlertDays = digitsOnly(value)) }
    fun onBackupReminderDaysChange(value: String) = _uiState.update { it.copy(backupReminderDays = digitsOnly(value)) }
    fun onAutoLocalBackupChange(value: Boolean) = _uiState.update { it.copy(autoLocalBackupEnabled = value) }
    fun onMaxLocalBackupsChange(value: String) = _uiState.update { it.copy(maxLocalBackupsToKeep = digitsOnly(value)) }

    fun submitSetup() {
        val current = _uiState.value
        if (current.isSubmitting) return

        if (current.ownerPin != current.confirmPin) {
            val msg = "رمز الدخول (PIN) وتأكيده غير متطابقين."
            _uiState.update { it.copy(validationError = msg) }
            feedbackManager.showError("خطأ في التحقق", msg)
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSubmitting = true, validationError = null) }
            val result = initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = current.storeName,
                    logoPath = current.logoPath,
                    commercialRegistration = current.commercialRegistration,
                    taxNumber = current.taxNumber,
                    phone = current.phone,
                    secondaryPhone = current.secondaryPhone,
                    email = current.email,
                    address = current.address,
                    currency = current.currency,
                    enabledSecondaryCurrencies = current.enabledSecondaryCurrencies,
                    exchangeRateInputs = current.exchangeRateInputs,
                    openingCapitalInput = current.openingCapital,
                    defaultTaxRateInput = current.defaultTaxRate,
                    ownerFullName = current.ownerFullName,
                    ownerUsername = current.ownerUsername,
                    ownerPin = current.ownerPin,
                    invoicePrefix = current.invoicePrefix,
                    invoiceNextNumber = Money.normalizeDigits(current.invoiceNextNumber).toLongOrNull() ?: 1L,
                    invoiceHeaderNote = current.invoiceHeaderNote,
                    receiptFooterNote = current.receiptFooterNote,
                    showLogoOnInvoice = current.showLogoOnInvoice,
                    autoPrintInvoice = current.autoPrintInvoice,
                    allowCreditSales = current.allowCreditSales,
                    lowStockAlertThreshold = Money.normalizeDigits(current.lowStockAlertThreshold).toIntOrNull() ?: 5,
                    allowNegativeStock = false,
                    trackExpiryDates = current.trackExpiryDates,
                    expiryAlertDaysBefore = Money.normalizeDigits(current.expiryAlertDaysBefore).toIntOrNull() ?: 30,
                    allowDiscounts = current.allowDiscounts,
                    maxCashierDiscountPercentInput = current.maxCashierDiscountPercent,
                    requireManagerApprovalAboveDiscount = current.requireManagerApprovalAboveDiscount,
                    requirePinOnUserSwitch = current.requirePinOnUserSwitch,
                    allowCashierPriceOverride = current.allowCashierPriceOverride,
                    allowCashierReturns = current.allowCashierReturns,
                    allowCashierViewCost = false,
                    enableLowStockAlerts = current.enableLowStockAlerts,
                    enableExpiryAlerts = current.enableExpiryAlerts,
                    enableDebtDueAlerts = current.enableDebtDueAlerts,
                    debtDueAlertDays = Money.normalizeDigits(current.debtDueAlertDays).toIntOrNull() ?: 7,
                    backupReminderDays = Money.normalizeDigits(current.backupReminderDays).toIntOrNull() ?: 7,
                    autoLocalBackupEnabled = current.autoLocalBackupEnabled,
                    maxLocalBackupsToKeep = Money.normalizeDigits(current.maxLocalBackupsToKeep).toIntOrNull() ?: 10
                )
            )
            when (result) {
                is AppResult.Success -> {
                    feedbackManager.showSuccess(
                        title = "تم تأسيس المتجر بنجاح",
                        details = "تم حفظ بيانات المتجر والعملات وأسعار الصرف وإعدادات النظام محلياً في قاعدة البيانات."
                    )
                    _uiState.update { it.copy(isSubmitting = false, setupCompleted = true) }
                }
                is AppResult.Error -> {
                    _uiState.update { it.copy(isSubmitting = false, validationError = result.message) }
                    feedbackManager.showError("تعذر إتمام الإعداد الأولي", result.message)
                }
            }
        }
    }

    private fun digitsOnly(value: String): String =
        Money.normalizeDigits(value).filter { it.isDigit() }
}
