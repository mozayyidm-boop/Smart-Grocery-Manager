package com.example.data.mapper

import com.example.core.money.Money
import com.example.data.local.entity.AppSettingEntity
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.BackupRecordEntity
import com.example.data.local.entity.ExchangeRateHistoryEntity
import com.example.data.local.entity.StoreCurrencyEntity
import com.example.data.local.entity.StoreEntity
import com.example.data.local.entity.UserAccountEntity
import com.example.domain.model.AppSettings
import com.example.domain.model.AppThemeMode
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.AuditLog
import com.example.domain.model.BackupMetadata
import com.example.domain.model.BackupOperationType
import com.example.domain.model.Currency
import com.example.domain.model.ExchangeRateRecord
import com.example.domain.model.Store
import com.example.domain.model.StoreCurrencyConfig
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole

fun StoreEntity.toDomain(): Store = Store(
    storeId = storeId,
    name = name,
    logoPath = logoPath,
    commercialRegistration = commercialRegistration,
    taxNumber = taxNumber,
    phone = phone,
    secondaryPhone = secondaryPhone,
    email = email,
    address = address,
    currency = Currency.fromCode(currencyCode),
    openingCapital = Money.of(openingCapital),
    defaultTaxRatePercent = defaultTaxRatePercent,
    fiscalYearStartMonth = fiscalYearStartMonth,
    isActive = isActive,
    createdAt = createdAt,
    updatedAt = updatedAt
)

fun Store.toEntity(): StoreEntity = StoreEntity(
    storeId = storeId,
    name = name,
    logoPath = logoPath,
    commercialRegistration = commercialRegistration,
    taxNumber = taxNumber,
    phone = phone,
    secondaryPhone = secondaryPhone,
    email = email,
    address = address,
    currencyCode = currency.code,
    openingCapital = openingCapital.amount,
    defaultTaxRatePercent = defaultTaxRatePercent,
    fiscalYearStartMonth = fiscalYearStartMonth,
    isActive = isActive,
    createdAt = createdAt,
    updatedAt = updatedAt
)

fun StoreCurrencyEntity.toDomain(): StoreCurrencyConfig = StoreCurrencyConfig(
    storeId = storeId,
    currency = Currency.fromCode(currencyCode),
    isBaseCurrency = isBaseCurrency,
    isEnabled = isEnabled,
    updatedAt = updatedAt
)

fun StoreCurrencyConfig.toEntity(): StoreCurrencyEntity = StoreCurrencyEntity(
    storeId = storeId,
    currencyCode = currency.code,
    isBaseCurrency = isBaseCurrency,
    isEnabled = isEnabled,
    updatedAt = updatedAt
)

fun ExchangeRateHistoryEntity.toDomain(): ExchangeRateRecord = ExchangeRateRecord(
    rateId = rateId,
    storeId = storeId,
    fromCurrency = Currency.fromCode(fromCurrencyCode),
    toBaseCurrency = Currency.fromCode(toBaseCurrencyCode),
    rateToBase = rateToBase,
    effectiveFrom = effectiveFrom,
    effectiveTo = effectiveTo,
    createdByUserId = createdByUserId,
    createdByName = createdByName,
    notes = notes,
    createdAt = createdAt
)

fun ExchangeRateRecord.toEntity(): ExchangeRateHistoryEntity = ExchangeRateHistoryEntity(
    rateId = rateId,
    storeId = storeId,
    fromCurrencyCode = fromCurrency.code,
    toBaseCurrencyCode = toBaseCurrency.code,
    rateToBase = rateToBase,
    effectiveFrom = effectiveFrom,
    effectiveTo = effectiveTo,
    createdByUserId = createdByUserId,
    createdByName = createdByName,
    notes = notes,
    createdAt = createdAt
)

fun UserAccountEntity.toDomain(): UserAccount = UserAccount(
    userId = userId,
    storeId = storeId,
    fullName = fullName,
    username = username,
    role = UserRole.fromNameOrDefault(role),
    pinHash = pinHash,
    pinSalt = pinSalt,
    isActive = isActive,
    isCurrentSession = isCurrentSession,
    createdAt = createdAt,
    lastLoginAt = lastLoginAt
)

fun UserAccount.toEntity(): UserAccountEntity = UserAccountEntity(
    userId = userId,
    storeId = storeId,
    fullName = fullName,
    username = username,
    role = role.name,
    pinHash = pinHash,
    pinSalt = pinSalt,
    isActive = isActive,
    isCurrentSession = isCurrentSession,
    createdAt = createdAt,
    lastLoginAt = lastLoginAt
)

fun AppSettingEntity.toDomain(): AppSettings = AppSettings(
    storeId = storeId,
    themeMode = AppThemeMode.fromNameOrDefault(themeMode),
    invoicePrefix = invoicePrefix,
    invoiceNextNumber = invoiceNextNumber,
    invoiceHeaderNote = invoiceHeaderNote,
    receiptFooterNote = receiptFooterNote,
    showLogoOnInvoice = showLogoOnInvoice,
    autoPrintInvoice = autoPrintInvoice,
    allowCreditSales = allowCreditSales,
    lowStockAlertThreshold = lowStockAlertThreshold,
    allowNegativeStock = allowNegativeStock,
    trackExpiryDates = trackExpiryDates,
    expiryAlertDaysBefore = expiryAlertDaysBefore,
    allowDiscounts = allowDiscounts,
    maxCashierDiscountPercent = maxCashierDiscountPercent,
    requireManagerApprovalAboveDiscount = requireManagerApprovalAboveDiscount,
    requirePinOnUserSwitch = requirePinOnUserSwitch,
    allowCashierPriceOverride = allowCashierPriceOverride,
    allowCashierReturns = allowCashierReturns,
    allowCashierViewCost = allowCashierViewCost,
    enableLowStockAlerts = enableLowStockAlerts,
    enableExpiryAlerts = enableExpiryAlerts,
    enableDebtDueAlerts = enableDebtDueAlerts,
    debtDueAlertDays = debtDueAlertDays,
    backupReminderDays = backupReminderDays,
    autoLocalBackupEnabled = autoLocalBackupEnabled,
    maxLocalBackupsToKeep = maxLocalBackupsToKeep,
    updatedAt = updatedAt
)

fun AppSettings.toEntity(): AppSettingEntity = AppSettingEntity(
    storeId = storeId,
    themeMode = themeMode.name,
    backupReminderDays = backupReminderDays,
    requirePinOnUserSwitch = requirePinOnUserSwitch,
    receiptFooterNote = receiptFooterNote,
    lowStockAlertThreshold = lowStockAlertThreshold,
    invoicePrefix = invoicePrefix,
    invoiceNextNumber = invoiceNextNumber,
    invoiceHeaderNote = invoiceHeaderNote,
    showLogoOnInvoice = showLogoOnInvoice,
    autoPrintInvoice = autoPrintInvoice,
    allowCreditSales = allowCreditSales,
    allowNegativeStock = allowNegativeStock,
    trackExpiryDates = trackExpiryDates,
    expiryAlertDaysBefore = expiryAlertDaysBefore,
    allowDiscounts = allowDiscounts,
    maxCashierDiscountPercent = maxCashierDiscountPercent,
    requireManagerApprovalAboveDiscount = requireManagerApprovalAboveDiscount,
    allowCashierPriceOverride = allowCashierPriceOverride,
    allowCashierReturns = allowCashierReturns,
    allowCashierViewCost = allowCashierViewCost,
    enableLowStockAlerts = enableLowStockAlerts,
    enableExpiryAlerts = enableExpiryAlerts,
    enableDebtDueAlerts = enableDebtDueAlerts,
    debtDueAlertDays = debtDueAlertDays,
    autoLocalBackupEnabled = autoLocalBackupEnabled,
    maxLocalBackupsToKeep = maxLocalBackupsToKeep,
    updatedAt = updatedAt
)

fun AuditLogEntity.toDomain(): AuditLog = AuditLog(
    logId = logId,
    storeId = storeId,
    actorUserId = actorUserId,
    actorName = actorName,
    actorRole = UserRole.fromNameOrDefault(actorRole),
    action = AuditAction.fromNameOrDefault(action),
    entityType = AuditEntityType.fromNameOrDefault(entityType),
    entityId = entityId,
    summary = summary,
    financialAmount = financialAmount?.let { Money.of(it) },
    timestamp = timestamp
)

fun AuditLog.toEntity(): AuditLogEntity = AuditLogEntity(
    logId = logId,
    storeId = storeId,
    actorUserId = actorUserId,
    actorName = actorName,
    actorRole = actorRole.name,
    action = action.name,
    entityType = entityType.name,
    entityId = entityId,
    summary = summary,
    financialAmount = financialAmount?.amount,
    timestamp = timestamp
)

fun BackupRecordEntity.toDomain(): BackupMetadata = BackupMetadata(
    backupId = backupId,
    storeId = storeId,
    fileName = fileName,
    operationType = BackupOperationType.fromNameOrDefault(operationType),
    schemaVersion = schemaVersion,
    recordCount = recordCount,
    sizeBytes = sizeBytes,
    checksumSha256 = checksumSha256,
    createdByUserId = createdByUserId,
    createdByName = createdByName,
    createdAt = createdAt
)

fun BackupMetadata.toEntity(): BackupRecordEntity = BackupRecordEntity(
    backupId = backupId,
    storeId = storeId,
    fileName = fileName,
    operationType = operationType.name,
    schemaVersion = schemaVersion,
    recordCount = recordCount,
    sizeBytes = sizeBytes,
    checksumSha256 = checksumSha256,
    createdByUserId = createdByUserId,
    createdByName = createdByName,
    createdAt = createdAt
)
