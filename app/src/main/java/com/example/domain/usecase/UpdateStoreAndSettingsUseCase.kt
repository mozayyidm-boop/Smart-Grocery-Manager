package com.example.domain.usecase

import com.example.core.money.Money
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.util.ArabicFormatters
import com.example.domain.model.AppSettings
import com.example.domain.model.AppThemeMode
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.AuditLog
import com.example.domain.model.Currency
import com.example.domain.model.Permission
import com.example.domain.model.Store
import com.example.domain.model.UserAccount
import com.example.domain.repository.AuditLogRepository
import com.example.domain.repository.CurrencyRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.StoreRepository
import java.math.BigDecimal

data class UpdateStoreAndSettingsRequest(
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
    val exchangeRateNotes: String = "",
    val openingCapitalInput: String,
    val defaultTaxRateInput: String,
    val themeMode: AppThemeMode,
    // إعدادات الفواتير
    val invoicePrefix: String = "INV-",
    val invoiceNextNumber: Long = 1L,
    val invoiceHeaderNote: String = "",
    val receiptFooterNote: String,
    val showLogoOnInvoice: Boolean = true,
    val autoPrintInvoice: Boolean = false,
    val allowCreditSales: Boolean = true,
    // إعدادات المخزون
    val lowStockAlertThreshold: Int,
    val allowNegativeStock: Boolean = false,
    val trackExpiryDates: Boolean = true,
    val expiryAlertDaysBefore: Int = 30,
    // إعدادات الخصومات
    val allowDiscounts: Boolean = true,
    val maxCashierDiscountPercentInput: String = "5.00",
    val requireManagerApprovalAboveDiscount: Boolean = true,
    // إعدادات صلاحيات المستخدمين والأمان
    val requirePinOnUserSwitch: Boolean,
    val allowCashierPriceOverride: Boolean = false,
    val allowCashierReturns: Boolean = false,
    val allowCashierViewCost: Boolean = false,
    // إعدادات التنبيهات
    val enableLowStockAlerts: Boolean = true,
    val enableExpiryAlerts: Boolean = true,
    val enableDebtDueAlerts: Boolean = true,
    val debtDueAlertDays: Int = 7,
    // إعدادات النسخ الاحتياطي
    val backupReminderDays: Int,
    val autoLocalBackupEnabled: Boolean = true,
    val maxLocalBackupsToKeep: Int = 10
)

/**
 * حالة استخدام تحديث ملف المتجر وإعدادات النظام والعملات وأسعار الصرف التاريخية
 * بدقة مالية كاملة (BigDecimal) دون المساس بأي سجل سعر صرف تاريخي سابق.
 */
class UpdateStoreAndSettingsUseCase(
    private val storeRepository: StoreRepository,
    private val currencyRepository: CurrencyRepository,
    private val settingsRepository: SettingsRepository,
    private val auditLogRepository: AuditLogRepository
) {
    suspend operator fun invoke(
        existingStore: Store,
        actor: UserAccount,
        request: UpdateStoreAndSettingsRequest
    ): AppResult<Unit> {
        if (!actor.hasPermission(Permission.MANAGE_STORE_SETTINGS)) {
            auditLogRepository.recordLog(
                AuditLog(
                    logId = ArabicFormatters.generateRecordId("AUD"),
                    storeId = existingStore.storeId,
                    actorUserId = actor.userId,
                    actorName = actor.fullName,
                    actorRole = actor.role,
                    action = AuditAction.PERMISSION_DENIED,
                    entityType = AuditEntityType.SECURITY,
                    entityId = existingStore.storeId,
                    summary = "محاولة غير مصرح بها لتعديل إعدادات المتجر",
                    financialAmount = null,
                    timestamp = System.currentTimeMillis()
                )
            )
            return AppResult.Error(
                message = "ليس لديك صلاحية تعديل إعدادات المتجر. يتطلب دور المالك أو المدير.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }

        val cleanName = request.storeName.trim()
        if (cleanName.length < 2) {
            return AppResult.Error("اسم المتجر مطلوب (حرفين على الأقل).", AppErrorCode.VALIDATION_ERROR)
        }

        val cleanEmail = request.email.trim()
        if (cleanEmail.isNotEmpty() && (!cleanEmail.contains("@") || !cleanEmail.contains("."))) {
            return AppResult.Error("صيغة البريد الإلكتروني غير صالحة.", AppErrorCode.VALIDATION_ERROR)
        }

        val openingCapital = Money.parseOrNull(request.openingCapitalInput) ?: return AppResult.Error(
            message = "صيغة رأس المال الافتتاحي غير صالحة.",
            code = AppErrorCode.VALIDATION_ERROR
        )
        if (openingCapital.isNegative) {
            return AppResult.Error("رأس المال الافتتاحي لا يمكن أن يكون سالباً.", AppErrorCode.VALIDATION_ERROR)
        }

        val taxRate = parsePercentage(request.defaultTaxRateInput) ?: return AppResult.Error(
            message = "نسبة الضريبة يجب أن تكون بين 0 و 100.",
            code = AppErrorCode.VALIDATION_ERROR
        )

        val maxDiscountPercent = parsePercentage(request.maxCashierDiscountPercentInput) ?: return AppResult.Error(
            message = "الحد الأقصى لخصم الكاشير يجب أن يكون بين 0 و 100%.",
            code = AppErrorCode.VALIDATION_ERROR
        )

        if (request.invoiceNextNumber < 1L) {
            return AppResult.Error("رقم التسلسل التالي للفواتير يجب أن يكون 1 أو أكبر.", AppErrorCode.VALIDATION_ERROR)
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

        val secondaryCurrencies = request.enabledSecondaryCurrencies.filter { it != request.currency }.toSet()
        val parsedRates = LinkedHashMap<Currency, BigDecimal>()
        for (secondary in secondaryCurrencies) {
            val rawRate = request.exchangeRateInputs[secondary].orEmpty().trim()
            val rate = parsePositiveRate(rawRate) ?: return AppResult.Error(
                message = "يرجى إدخال سعر صرف موجب وصالح لعملة ${secondary.arabicName} (${secondary.code}) مقابل ${request.currency.code}.",
                code = AppErrorCode.VALIDATION_ERROR
            )
            parsedRates[secondary] = rate
        }

        val now = System.currentTimeMillis()
        val updatedStore = existingStore.copy(
            name = cleanName,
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
            updatedAt = now
        )

        val updatedSettings = AppSettings(
            storeId = existingStore.storeId,
            themeMode = request.themeMode,
            invoicePrefix = request.invoicePrefix.trim().ifBlank { "INV-" },
            invoiceNextNumber = request.invoiceNextNumber,
            invoiceHeaderNote = request.invoiceHeaderNote.trim(),
            receiptFooterNote = request.receiptFooterNote.trim(),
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

        val settingsAuditLog = AuditLog(
            logId = ArabicFormatters.generateRecordId("AUD"),
            storeId = existingStore.storeId,
            actorUserId = actor.userId,
            actorName = actor.fullName,
            actorRole = actor.role,
            action = AuditAction.SETTINGS_UPDATED,
            entityType = AuditEntityType.SETTINGS,
            entityId = existingStore.storeId,
            summary = "تحديث بيانات المتجر \"$cleanName\" والعملة الأساسية (${request.currency.code}) وإعدادات النظام",
            financialAmount = openingCapital,
            timestamp = now
        )

        val atomicRes = storeRepository.updateStoreCurrenciesAndSettingsAtomically(
            existingStore = existingStore,
            updatedStore = updatedStore,
            updatedSettings = updatedSettings,
            enabledSecondaryCurrencies = secondaryCurrencies,
            ratesToBase = parsedRates,
            actor = actor,
            exchangeRateNotes = request.exchangeRateNotes.trim().ifBlank { "تحديث أسعار الصرف من إعدادات المتجر" },
            effectiveTimestamp = now,
            settingsAuditLog = settingsAuditLog
        )
        return when (atomicRes) {
            is AppResult.Success -> AppResult.Success(Unit)
            is AppResult.Error -> atomicRes
        }
    }

    private fun parsePercentage(raw: String): BigDecimal? {
        if (raw.isBlank()) return BigDecimal.ZERO.setScale(2, Money.ROUNDING_MODE)
        val normalized = Money.normalizeDigits(raw.trim()).replace(",", ".")
        val parsed = runCatching { BigDecimal(normalized) }.getOrNull() ?: return null
        if (parsed < BigDecimal.ZERO || parsed > BigDecimal("100")) return null
        return parsed.setScale(2, Money.ROUNDING_MODE)
    }

    private fun parsePositiveRate(raw: String): BigDecimal? {
        if (raw.isBlank()) return null
        val normalized = Money.normalizeDigits(raw.trim()).replace(",", ".")
        val parsed = runCatching { BigDecimal(normalized) }.getOrNull() ?: return null
        if (parsed <= BigDecimal.ZERO) return null
        return parsed.setScale(6, Money.ROUNDING_MODE)
    }
}
