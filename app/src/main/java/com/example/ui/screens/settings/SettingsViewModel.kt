package com.example.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.feedback.FeedbackManager
import com.example.core.money.Money
import com.example.core.result.AppResult
import com.example.domain.model.AppSettings
import com.example.domain.model.AppThemeMode
import com.example.domain.model.Currency
import com.example.domain.model.ExchangeRateRecord
import com.example.domain.model.Permission
import com.example.domain.model.Store
import com.example.domain.model.StoreCurrencyConfig
import com.example.domain.model.UserAccount
import com.example.domain.repository.CurrencyRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UserRepository
import com.example.domain.usecase.UpdateStoreAndSettingsRequest
import com.example.domain.usecase.UpdateStoreAndSettingsUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val store: Store? = null,
    val activeUser: UserAccount? = null,

    // بيانات المتجر والشعار والتواصل
    val storeName: String = "",
    val logoPath: String = "",
    val commercialRegistration: String = "",
    val taxNumber: String = "",
    val phone: String = "",
    val secondaryPhone: String = "",
    val email: String = "",
    val address: String = "",

    // العملات وأسعار الصرف التاريخية
    val currency: Currency = Currency.YER_NEW,
    val enabledSecondaryCurrencies: Set<Currency> = emptySet(),
    val exchangeRateInputs: Map<Currency, String> = emptyMap(),
    val exchangeRateNotes: String = "",
    val exchangeRateHistory: List<ExchangeRateRecord> = emptyList(),
    val openingCapital: String = "0.00",
    val defaultTaxRate: String = "0.00",

    // المظهر
    val themeMode: AppThemeMode = AppThemeMode.LIGHT,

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

    val lastHydratedStoreId: String? = null,
    val lastHydratedVersionKey: String = ""
) {
    val canEditSettings: Boolean
        get() = activeUser?.hasPermission(Permission.MANAGE_STORE_SETTINGS) == true
}

private data class SettingsBundle(
    val store: Store?,
    val activeUser: UserAccount?,
    val settings: AppSettings?,
    val currencies: List<StoreCurrencyConfig>,
    val activeRates: List<ExchangeRateRecord>,
    val rateHistory: List<ExchangeRateRecord>
)

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModel(
    storeRepository: StoreRepository,
    userRepository: UserRepository,
    currencyRepository: CurrencyRepository,
    settingsRepository: SettingsRepository,
    private val updateStoreAndSettingsUseCase: UpdateStoreAndSettingsUseCase,
    private val feedbackManager: FeedbackManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            storeRepository.observeActiveStore()
                .flatMapLatest { store ->
                    if (store == null) {
                        flowOf(SettingsBundle(null, null, null, emptyList(), emptyList(), emptyList()))
                    } else {
                        combine(
                            userRepository.observeActiveUser(store.storeId),
                            settingsRepository.observeSettings(store.storeId),
                            currencyRepository.observeStoreCurrencies(store.storeId),
                            currencyRepository.observeActiveExchangeRates(store.storeId),
                            currencyRepository.observeExchangeRateHistory(store.storeId, limit = 30)
                        ) { user, settings, currencies, activeRates, rateHistory ->
                            SettingsBundle(store, user, settings, currencies, activeRates, rateHistory)
                        }
                    }
                }
                .collect { bundle ->
                    _uiState.update { prev ->
                        val store = bundle.store
                        if (store == null) {
                            prev.copy(isLoading = false, store = null, activeUser = null)
                        } else {
                            val latestTimestamp = maxOf(
                                store.updatedAt,
                                bundle.settings?.updatedAt ?: 0L,
                                bundle.currencies.maxOfOrNull { it.updatedAt } ?: 0L,
                                bundle.rateHistory.maxOfOrNull { it.createdAt } ?: 0L
                            )
                            val versionKey = "${store.storeId}_$latestTimestamp"
                            val shouldHydrate = prev.lastHydratedStoreId != store.storeId ||
                                prev.lastHydratedVersionKey != versionKey

                            if (shouldHydrate) {
                                val enabledSecondaries = bundle.currencies
                                    .filter { it.isEnabled && !it.isBaseCurrency && it.currency != store.currency }
                                    .map { it.currency }
                                    .toSet()

                                val activeRatesMap = bundle.activeRates
                                    .filter { it.toBaseCurrency == store.currency && it.fromCurrency in enabledSecondaries }
                                    .associate { rate ->
                                        rate.fromCurrency to rate.rateToBase.stripTrailingZeros().toPlainString()
                                    }

                                val s = bundle.settings
                                prev.copy(
                                    isLoading = false,
                                    store = store,
                                    activeUser = bundle.activeUser,
                                    storeName = store.name,
                                    logoPath = store.logoPath,
                                    commercialRegistration = store.commercialRegistration,
                                    taxNumber = store.taxNumber,
                                    phone = store.phone,
                                    secondaryPhone = store.secondaryPhone,
                                    email = store.email,
                                    address = store.address,
                                    currency = store.currency,
                                    enabledSecondaryCurrencies = enabledSecondaries,
                                    exchangeRateInputs = activeRatesMap,
                                    exchangeRateNotes = "",
                                    exchangeRateHistory = bundle.rateHistory,
                                    openingCapital = store.openingCapital.toStorageString(),
                                    defaultTaxRate = store.defaultTaxRatePercent.toPlainString(),
                                    themeMode = s?.themeMode ?: AppThemeMode.LIGHT,
                                    invoicePrefix = s?.invoicePrefix ?: "INV-",
                                    invoiceNextNumber = (s?.invoiceNextNumber ?: 1L).toString(),
                                    invoiceHeaderNote = s?.invoiceHeaderNote.orEmpty(),
                                    receiptFooterNote = s?.receiptFooterNote.orEmpty(),
                                    showLogoOnInvoice = s?.showLogoOnInvoice ?: true,
                                    autoPrintInvoice = s?.autoPrintInvoice ?: false,
                                    allowCreditSales = s?.allowCreditSales ?: true,
                                    lowStockAlertThreshold = (s?.lowStockAlertThreshold ?: 5).toString(),
                                    allowNegativeStock = false,
                                    trackExpiryDates = s?.trackExpiryDates ?: true,
                                    expiryAlertDaysBefore = (s?.expiryAlertDaysBefore ?: 30).toString(),
                                    allowDiscounts = s?.allowDiscounts ?: true,
                                    maxCashierDiscountPercent = (s?.maxCashierDiscountPercent ?: java.math.BigDecimal("5.00")).toPlainString(),
                                    requireManagerApprovalAboveDiscount = s?.requireManagerApprovalAboveDiscount ?: true,
                                    requirePinOnUserSwitch = s?.requirePinOnUserSwitch ?: true,
                                    allowCashierPriceOverride = s?.allowCashierPriceOverride ?: false,
                                    allowCashierReturns = s?.allowCashierReturns ?: false,
                                    allowCashierViewCost = false,
                                    enableLowStockAlerts = s?.enableLowStockAlerts ?: true,
                                    enableExpiryAlerts = s?.enableExpiryAlerts ?: true,
                                    enableDebtDueAlerts = s?.enableDebtDueAlerts ?: true,
                                    debtDueAlertDays = (s?.debtDueAlertDays ?: 7).toString(),
                                    backupReminderDays = (s?.backupReminderDays ?: 7).toString(),
                                    autoLocalBackupEnabled = s?.autoLocalBackupEnabled ?: true,
                                    maxLocalBackupsToKeep = (s?.maxLocalBackupsToKeep ?: 10).toString(),
                                    lastHydratedStoreId = store.storeId,
                                    lastHydratedVersionKey = versionKey
                                )
                            } else {
                                prev.copy(
                                    isLoading = false,
                                    store = store,
                                    activeUser = bundle.activeUser,
                                    exchangeRateHistory = bundle.rateHistory
                                )
                            }
                        }
                    }
                }
        }
    }

    fun onStoreNameChange(value: String) = _uiState.update { it.copy(storeName = value) }
    fun onLogoPathChange(path: String) = _uiState.update { it.copy(logoPath = path) }
    fun onLogoError(message: String) = feedbackManager.showError("تعذر تحميل الشعار", message)
    fun onCommercialRegChange(value: String) = _uiState.update { it.copy(commercialRegistration = value) }
    fun onTaxNumberChange(value: String) = _uiState.update { it.copy(taxNumber = value) }
    fun onPhoneChange(value: String) = _uiState.update { it.copy(phone = value) }
    fun onSecondaryPhoneChange(value: String) = _uiState.update { it.copy(secondaryPhone = value) }
    fun onEmailChange(value: String) = _uiState.update { it.copy(email = value) }
    fun onAddressChange(value: String) = _uiState.update { it.copy(address = value) }

    fun onCurrencyChange(value: Currency) = _uiState.update { prev ->
        if (prev.currency == value) return@update prev
        // عند تغيير العملة الأساسية نُفرغ حقول الأسعار للعملات الثانوية حتى يُدخلها المستخدم صراحةً دون افتراض
        prev.copy(
            currency = value,
            enabledSecondaryCurrencies = prev.enabledSecondaryCurrencies - value,
            exchangeRateInputs = emptyMap()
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
            exchangeRateInputs = nextRates
        )
    }

    fun onExchangeRateInputChange(currency: Currency, value: String) = _uiState.update { prev ->
        val updated = prev.exchangeRateInputs.toMutableMap()
        updated[currency] = value
        prev.copy(exchangeRateInputs = updated)
    }

    fun onExchangeRateNotesChange(value: String) = _uiState.update { it.copy(exchangeRateNotes = value) }
    fun onOpeningCapitalChange(value: String) = _uiState.update { it.copy(openingCapital = value) }
    fun onDefaultTaxRateChange(value: String) = _uiState.update { it.copy(defaultTaxRate = value) }
    fun onThemeModeChange(value: AppThemeMode) = _uiState.update { it.copy(themeMode = value) }

    // سياسات الفواتير والمخزون والخصومات والصلاحيات والتنبيهات والنسخ
    fun onInvoicePrefixChange(value: String) = _uiState.update { it.copy(invoicePrefix = value) }
    fun onInvoiceNextNumberChange(value: String) = _uiState.update { it.copy(invoiceNextNumber = digitsOnly(value)) }
    fun onInvoiceHeaderNoteChange(value: String) = _uiState.update { it.copy(invoiceHeaderNote = value) }
    fun onReceiptFooterChange(value: String) = _uiState.update { it.copy(receiptFooterNote = value) }
    fun onShowLogoOnInvoiceChange(value: Boolean) = _uiState.update { it.copy(showLogoOnInvoice = value) }
    fun onAutoPrintInvoiceChange(value: Boolean) = _uiState.update { it.copy(autoPrintInvoice = value) }
    fun onAllowCreditSalesChange(value: Boolean) = _uiState.update { it.copy(allowCreditSales = value) }
    fun onLowStockThresholdChange(value: String) = _uiState.update { it.copy(lowStockAlertThreshold = digitsOnly(value)) }
    fun onAllowNegativeStockChange(value: Boolean) = _uiState.update { it.copy(allowNegativeStock = false) }
    fun onTrackExpiryDatesChange(value: Boolean) = _uiState.update { it.copy(trackExpiryDates = value) }
    fun onExpiryAlertDaysChange(value: String) = _uiState.update { it.copy(expiryAlertDaysBefore = digitsOnly(value)) }
    fun onAllowDiscountsChange(value: Boolean) = _uiState.update { it.copy(allowDiscounts = value) }
    fun onMaxCashierDiscountChange(value: String) = _uiState.update { it.copy(maxCashierDiscountPercent = value) }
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

    fun saveSettings() {
        val current = _uiState.value
        val store = current.store ?: return
        val actor = current.activeUser ?: return
        if (current.isSaving) return

        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            val result = updateStoreAndSettingsUseCase(
                existingStore = store,
                actor = actor,
                request = UpdateStoreAndSettingsRequest(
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
                    exchangeRateNotes = current.exchangeRateNotes,
                    openingCapitalInput = current.openingCapital,
                    defaultTaxRateInput = current.defaultTaxRate,
                    themeMode = current.themeMode,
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
                        title = "تم حفظ الإعدادات بنجاح",
                        details = "تم تحديث بيانات المتجر والعملات وأسعار الصرف التاريخية وتوثيق التعديل في سجل التدقيق."
                    )
                }
                is AppResult.Error -> {
                    feedbackManager.showError("تعذر حفظ الإعدادات", result.message)
                }
            }
            _uiState.update { it.copy(isSaving = false) }
        }
    }

    private fun digitsOnly(value: String): String =
        Money.normalizeDigits(value).filter { it.isDigit() }
}
