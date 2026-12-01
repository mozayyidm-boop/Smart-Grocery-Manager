package com.example.domain.usecase

import com.example.core.money.Money
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.security.PinHasher
import com.example.core.util.ArabicFormatters
import com.example.domain.model.AppSettings
import com.example.domain.model.AppThemeMode
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.AuditLog
import com.example.domain.model.Currency
import com.example.domain.model.ExchangeRateRecord
import com.example.domain.model.Store
import com.example.domain.model.StoreCurrencyConfig
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.StoreRepository
import java.math.BigDecimal

data class StoreInitializationRequest(
    val storeName: String,
    val logoPath: String = "",
    val commercialRegistration: String,
    val taxNumber: String,
    val phone: String,
    val secondaryPhone: String = "",
    val email: String = "",
    val address: String,
    val currency: Currency,
    val enabledSecondaryCurrencies: Set<Currency> = emptySet(),
    val exchangeRateInputs: Map<Currency, String> = emptyMap(),
    val openingCapitalInput: String,
    val defaultTaxRateInput: String,
    val ownerFullName: String,
    val ownerUsername: String,
    val ownerPin: String,
    // إعدادات النظام الأولية (مع قيم افتراضية منطقية قابلة للتعديل أثناء التأسيس)
    val invoicePrefix: String = "INV-",
    val invoiceNextNumber: Long = 1L,
    val invoiceHeaderNote: String = "",
    val receiptFooterNote: String = "",
    val showLogoOnInvoice: Boolean = true,
    val autoPrintInvoice: Boolean = false,
    val allowCreditSales: Boolean = true,
    val lowStockAlertThreshold: Int = 5,
    val allowNegativeStock: Boolean = false,
    val trackExpiryDates: Boolean = true,
    val expiryAlertDaysBefore: Int = 30,
    val allowDiscounts: Boolean = true,
    val maxCashierDiscountPercentInput: String = "5.00",
    val requireManagerApprovalAboveDiscount: Boolean = true,
    val requirePinOnUserSwitch: Boolean = true,
    val allowCashierPriceOverride: Boolean = false,
    val allowCashierReturns: Boolean = false,
    val allowCashierViewCost: Boolean = false,
    val enableLowStockAlerts: Boolean = true,
    val enableExpiryAlerts: Boolean = true,
    val enableDebtDueAlerts: Boolean = true,
    val debtDueAlertDays: Int = 7,
    val backupReminderDays: Int = 7,
    val autoLocalBackupEnabled: Boolean = true,
    val maxLocalBackupsToKeep: Int = 10
)

/**
 * حالة استخدام تأسيس المتجر الأولي بشكل ذري (Atomic Transaction):
 * تنشئ المتجر + العملات وأسعار الصرف التاريخية (بدون أي أسعار مفترضة) + حساب المالك + إعدادات النظام الشاملة + سجل التدقيق.
 */
class InitializeStoreUseCase(
    private val storeRepository: StoreRepository
) {
    suspend operator fun invoke(request: StoreInitializationRequest): AppResult<Store> {
        val cleanStoreName = request.storeName.trim()
        if (cleanStoreName.length < 2) {
            return AppResult.Error(
                message = "يرجى إدخال اسم المتجر (حرفين على الأقل).",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }

        val cleanOwnerName = request.ownerFullName.trim()
        if (cleanOwnerName.length < 2) {
            return AppResult.Error(
                message = "يرجى إدخال اسم المالك الكامل.",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }

        val cleanUsername = request.ownerUsername.trim().lowercase()
        if (cleanUsername.length < 3 || cleanUsername.contains(" ")) {
            return AppResult.Error(
                message = "اسم المستخدم يجب أن يكون 3 أحرف على الأقل بدون مسافات.",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }

        val cleanPin = Money.normalizeDigits(request.ownerPin.trim())
        if (cleanPin.length !in 4..8 || !cleanPin.all { it.isDigit() }) {
            return AppResult.Error(
                message = "رمز الدخول (PIN) يجب أن يتكون من 4 إلى 8 أرقام.",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }

        val cleanEmail = request.email.trim()
        if (cleanEmail.isNotEmpty() && (!cleanEmail.contains("@") || !cleanEmail.contains("."))) {
            return AppResult.Error(
                message = "صيغة البريد الإلكتروني غير صالحة.",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }

        val openingCapital = if (request.openingCapitalInput.isBlank()) {
            Money.ZERO
        } else {
            Money.parseOrNull(request.openingCapitalInput) ?: return AppResult.Error(
                message = "قيمة رأس المال الافتتاحي غير صالحة. أدخل رقماً صحيحاً أو عشرياً.",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }
        if (openingCapital.isNegative) {
            return AppResult.Error(
                message = "رأس المال الافتتاحي لا يمكن أن يكون قيمة سالبة.",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }

        val taxRate = parsePercentageOrError(request.defaultTaxRateInput) ?: return AppResult.Error(
            message = "نسبة الضريبة الافتراضية غير صالحة (يجب أن تكون بين 0 و 100).",
            code = AppErrorCode.VALIDATION_ERROR
        )

        val maxDiscountPercent = parsePercentageOrError(request.maxCashierDiscountPercentInput) ?: return AppResult.Error(
            message = "الحد الأقصى لخصم الكاشير غير صالح (يجب أن يكون بين 0 و 100%).",
            code = AppErrorCode.VALIDATION_ERROR
        )

        val cleanPrefix = request.invoicePrefix.trim().ifBlank { "INV-" }
        if (request.invoiceNextNumber < 1L) {
            return AppResult.Error(
                message = "رقم بداية تسلسل الفواتير يجب أن يكون 1 أو أكبر.",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }

        if (request.allowNegativeStock) {
            return AppResult.Error(
                message = "سياسة النظام المحاسبية المعتمدة تمنع تفعيل المخزون السالب حفاظاً على سلامة التكلفة ودفتر المخزون.",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }

        if (request.allowCashierViewCost) {
            return AppResult.Error(
                message = "سياسة الصلاحيات المعتمدة تمنع إظهار سعر التكلفة والأرباح للكاشير.",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }

        // التحقق الصارم من أسعار الصرف للعملات الإضافية المفعلة (لا توجد أسعار صرف افتراضية أبداً)
        val secondaryCurrencies = request.enabledSecondaryCurrencies.filter { it != request.currency }.toSet()
        val parsedRates = LinkedHashMap<Currency, BigDecimal>()
        for (secondary in secondaryCurrencies) {
            val rawRate = request.exchangeRateInputs[secondary].orEmpty().trim()
            val parsedRate = parsePositiveExchangeRate(rawRate) ?: return AppResult.Error(
                message = "يرجى إدخال سعر صرف موجب وصالح لعملة ${secondary.arabicName} (${secondary.code}) مقابل ${request.currency.code}.",
                code = AppErrorCode.VALIDATION_ERROR
            )
            parsedRates[secondary] = parsedRate
        }

        val now = System.currentTimeMillis()
        val storeId = ArabicFormatters.generateStoreId()
        val ownerUserId = ArabicFormatters.generateRecordId("USR")
        val salt = PinHasher.generateSaltHex()
        val pinHash = PinHasher.hashPin(cleanPin, salt)

        val store = Store(
            storeId = storeId,
            name = cleanStoreName,
            logoPath = request.logoPath.trim(),
            commercialRegistration = request.commercialRegistration.trim(),
            taxNumber = request.taxNumber.trim(),
            phone = Money.normalizeDigits(request.phone.trim()),
            secondaryPhone = Money.normalizeDigits(request.secondaryPhone.trim()),
            email = cleanEmail,
            address = request.address.trim(),
            currency = request.currency,
            openingCapital = openingCapital,
            defaultTaxRatePercent = taxRate,
            fiscalYearStartMonth = 1,
            isActive = true,
            createdAt = now,
            updatedAt = now
        )

        val ownerAccount = UserAccount(
            userId = ownerUserId,
            storeId = storeId,
            fullName = cleanOwnerName,
            username = cleanUsername,
            role = UserRole.OWNER,
            pinHash = pinHash,
            pinSalt = salt,
            isActive = true,
            isCurrentSession = true,
            createdAt = now,
            lastLoginAt = now
        )

        val initialCurrencies = Currency.entries.map { curr ->
            StoreCurrencyConfig(
                storeId = storeId,
                currency = curr,
                isBaseCurrency = curr == request.currency,
                isEnabled = curr == request.currency || curr in secondaryCurrencies,
                updatedAt = now
            )
        }

        val initialExchangeRates = parsedRates.map { (fromCurrency, rate) ->
            ExchangeRateRecord(
                rateId = ArabicFormatters.generateRecordId("FX"),
                storeId = storeId,
                fromCurrency = fromCurrency,
                toBaseCurrency = request.currency,
                rateToBase = rate,
                effectiveFrom = now,
                effectiveTo = null,
                createdByUserId = ownerUserId,
                createdByName = cleanOwnerName,
                notes = "سعر الصرف الافتتاحي عند تأسيس المتجر",
                createdAt = now
            )
        }

        val resolvedFooter = request.receiptFooterNote.trim()
            .ifBlank { "شكراً لتعاملكم مع $cleanStoreName" }

        val initialSettings = AppSettings(
            storeId = storeId,
            themeMode = AppThemeMode.LIGHT,
            invoicePrefix = cleanPrefix,
            invoiceNextNumber = request.invoiceNextNumber,
            invoiceHeaderNote = request.invoiceHeaderNote.trim(),
            receiptFooterNote = resolvedFooter,
            showLogoOnInvoice = request.showLogoOnInvoice,
            autoPrintInvoice = request.autoPrintInvoice,
            allowCreditSales = request.allowCreditSales,
            lowStockAlertThreshold = request.lowStockAlertThreshold.coerceIn(1, 10000),
            allowNegativeStock = false,
            trackExpiryDates = request.trackExpiryDates,
            expiryAlertDaysBefore = request.expiryAlertDaysBefore.coerceIn(1, 365),
            allowDiscounts = request.allowDiscounts,
            maxCashierDiscountPercent = maxDiscountPercent,
            requireManagerApprovalAboveDiscount = request.requireManagerApprovalAboveDiscount,
            requirePinOnUserSwitch = request.requirePinOnUserSwitch,
            allowCashierPriceOverride = request.allowCashierPriceOverride,
            allowCashierReturns = request.allowCashierReturns,
            allowCashierViewCost = false,
            enableLowStockAlerts = request.enableLowStockAlerts,
            enableExpiryAlerts = request.enableExpiryAlerts,
            enableDebtDueAlerts = request.enableDebtDueAlerts,
            debtDueAlertDays = request.debtDueAlertDays.coerceIn(1, 365),
            backupReminderDays = request.backupReminderDays.coerceIn(1, 90),
            autoLocalBackupEnabled = request.autoLocalBackupEnabled,
            maxLocalBackupsToKeep = request.maxLocalBackupsToKeep.coerceIn(1, 100),
            updatedAt = now
        )

        val currenciesSummary = if (secondaryCurrencies.isEmpty()) {
            request.currency.code
        } else {
            "${request.currency.code} + ${secondaryCurrencies.joinToString(", ") { it.code }}"
        }

        val initialAuditLog = AuditLog(
            logId = ArabicFormatters.generateRecordId("AUD"),
            storeId = storeId,
            actorUserId = ownerUserId,
            actorName = cleanOwnerName,
            actorRole = UserRole.OWNER,
            action = AuditAction.STORE_CREATED,
            entityType = AuditEntityType.STORE,
            entityId = storeId,
            summary = "تأسيس متجر \"$cleanStoreName\" (العملات: $currenciesSummary) وحساب المالك \"$cleanOwnerName\"",
            financialAmount = openingCapital,
            timestamp = now
        )

        return storeRepository.initializeStoreAtomically(
            store = store,
            ownerAccount = ownerAccount,
            initialSettings = initialSettings,
            initialCurrencies = initialCurrencies,
            initialExchangeRates = initialExchangeRates,
            initialAuditLog = initialAuditLog
        )
    }

    private fun parsePercentageOrError(raw: String): BigDecimal? {
        if (raw.isBlank()) return BigDecimal.ZERO.setScale(2, Money.ROUNDING_MODE)
        val normalized = Money.normalizeDigits(raw.trim()).replace(",", ".")
        val parsed = runCatching { BigDecimal(normalized) }.getOrNull() ?: return null
        if (parsed < BigDecimal.ZERO || parsed > BigDecimal("100")) return null
        return parsed.setScale(2, Money.ROUNDING_MODE)
    }

    private fun parsePositiveExchangeRate(raw: String): BigDecimal? {
        if (raw.isBlank()) return null
        val normalized = Money.normalizeDigits(raw.trim()).replace(",", ".")
        val parsed = runCatching { BigDecimal(normalized) }.getOrNull() ?: return null
        if (parsed <= BigDecimal.ZERO) return null
        return parsed.setScale(6, Money.ROUNDING_MODE)
    }
}
