package com.example.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.math.BigDecimal

@Entity(tableName = "stores")
data class StoreEntity(
    @PrimaryKey
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "logo_path")
    val logoPath: String = "",
    @ColumnInfo(name = "commercial_registration")
    val commercialRegistration: String,
    @ColumnInfo(name = "tax_number")
    val taxNumber: String,
    @ColumnInfo(name = "phone")
    val phone: String,
    @ColumnInfo(name = "secondary_phone")
    val secondaryPhone: String = "",
    @ColumnInfo(name = "email")
    val email: String = "",
    @ColumnInfo(name = "address")
    val address: String,
    @ColumnInfo(name = "currency_code")
    val currencyCode: String,
    @ColumnInfo(name = "opening_capital")
    val openingCapital: BigDecimal,
    @ColumnInfo(name = "default_tax_rate_percent")
    val defaultTaxRatePercent: BigDecimal,
    @ColumnInfo(name = "fiscal_year_start_month")
    val fiscalYearStartMonth: Int,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

@Entity(
    tableName = "store_currencies",
    primaryKeys = ["store_id", "currency_code"],
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["store_id"])
    ]
)
data class StoreCurrencyEntity(
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "currency_code")
    val currencyCode: String,
    @ColumnInfo(name = "is_base_currency")
    val isBaseCurrency: Boolean,
    @ColumnInfo(name = "is_enabled")
    val isEnabled: Boolean,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

@Entity(
    tableName = "exchange_rate_history",
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["store_id", "from_currency_code", "effective_from"]),
        Index(value = ["store_id", "effective_to"])
    ]
)
data class ExchangeRateHistoryEntity(
    @PrimaryKey
    @ColumnInfo(name = "rate_id")
    val rateId: String,
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "from_currency_code")
    val fromCurrencyCode: String,
    @ColumnInfo(name = "to_base_currency_code")
    val toBaseCurrencyCode: String,
    @ColumnInfo(name = "rate_to_base")
    val rateToBase: BigDecimal,
    @ColumnInfo(name = "effective_from")
    val effectiveFrom: Long,
    @ColumnInfo(name = "effective_to")
    val effectiveTo: Long?,
    @ColumnInfo(name = "created_by_user_id")
    val createdByUserId: String,
    @ColumnInfo(name = "created_by_name")
    val createdByName: String,
    @ColumnInfo(name = "notes")
    val notes: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long
)

@Entity(
    tableName = "user_accounts",
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["store_id"]),
        Index(value = ["store_id", "username"], unique = true)
    ]
)
data class UserAccountEntity(
    @PrimaryKey
    @ColumnInfo(name = "user_id")
    val userId: String,
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "full_name")
    val fullName: String,
    @ColumnInfo(name = "username")
    val username: String,
    @ColumnInfo(name = "role")
    val role: String,
    @ColumnInfo(name = "pin_hash")
    val pinHash: String,
    @ColumnInfo(name = "pin_salt")
    val pinSalt: String,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean,
    @ColumnInfo(name = "is_current_session")
    val isCurrentSession: Boolean,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "last_login_at")
    val lastLoginAt: Long?
)

@Entity(
    tableName = "app_settings",
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class AppSettingEntity(
    @PrimaryKey
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "theme_mode")
    val themeMode: String,
    @ColumnInfo(name = "backup_reminder_days")
    val backupReminderDays: Int,
    @ColumnInfo(name = "require_pin_on_user_switch")
    val requirePinOnUserSwitch: Boolean,
    @ColumnInfo(name = "receipt_footer_note")
    val receiptFooterNote: String,
    @ColumnInfo(name = "low_stock_alert_threshold")
    val lowStockAlertThreshold: Int,
    @ColumnInfo(name = "invoice_prefix")
    val invoicePrefix: String = "INV-",
    @ColumnInfo(name = "invoice_next_number")
    val invoiceNextNumber: Long = 1L,
    @ColumnInfo(name = "invoice_header_note")
    val invoiceHeaderNote: String = "",
    @ColumnInfo(name = "show_logo_on_invoice")
    val showLogoOnInvoice: Boolean = true,
    @ColumnInfo(name = "auto_print_invoice")
    val autoPrintInvoice: Boolean = false,
    @ColumnInfo(name = "allow_credit_sales")
    val allowCreditSales: Boolean = true,
    @ColumnInfo(name = "allow_negative_stock")
    val allowNegativeStock: Boolean = false,
    @ColumnInfo(name = "track_expiry_dates")
    val trackExpiryDates: Boolean = true,
    @ColumnInfo(name = "expiry_alert_days_before")
    val expiryAlertDaysBefore: Int = 30,
    @ColumnInfo(name = "allow_discounts")
    val allowDiscounts: Boolean = true,
    @ColumnInfo(name = "max_cashier_discount_percent")
    val maxCashierDiscountPercent: BigDecimal = BigDecimal("5.00"),
    @ColumnInfo(name = "require_manager_approval_above_discount")
    val requireManagerApprovalAboveDiscount: Boolean = true,
    @ColumnInfo(name = "allow_cashier_price_override")
    val allowCashierPriceOverride: Boolean = false,
    @ColumnInfo(name = "allow_cashier_returns")
    val allowCashierReturns: Boolean = false,
    @ColumnInfo(name = "allow_cashier_view_cost")
    val allowCashierViewCost: Boolean = false,
    @ColumnInfo(name = "enable_low_stock_alerts")
    val enableLowStockAlerts: Boolean = true,
    @ColumnInfo(name = "enable_expiry_alerts")
    val enableExpiryAlerts: Boolean = true,
    @ColumnInfo(name = "enable_debt_due_alerts")
    val enableDebtDueAlerts: Boolean = true,
    @ColumnInfo(name = "debt_due_alert_days")
    val debtDueAlertDays: Int = 7,
    @ColumnInfo(name = "auto_local_backup_enabled")
    val autoLocalBackupEnabled: Boolean = true,
    @ColumnInfo(name = "max_local_backups_to_keep")
    val maxLocalBackupsToKeep: Int = 10,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

@Entity(
    tableName = "audit_logs",
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["store_id", "timestamp"]),
        Index(value = ["store_id", "entity_type"])
    ]
)
data class AuditLogEntity(
    @PrimaryKey
    @ColumnInfo(name = "log_id")
    val logId: String,
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "actor_user_id")
    val actorUserId: String,
    @ColumnInfo(name = "actor_name")
    val actorName: String,
    @ColumnInfo(name = "actor_role")
    val actorRole: String,
    @ColumnInfo(name = "action")
    val action: String,
    @ColumnInfo(name = "entity_type")
    val entityType: String,
    @ColumnInfo(name = "entity_id")
    val entityId: String,
    @ColumnInfo(name = "summary")
    val summary: String,
    @ColumnInfo(name = "financial_amount")
    val financialAmount: BigDecimal?,
    @ColumnInfo(name = "timestamp")
    val timestamp: Long
)

@Entity(
    tableName = "backup_records",
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["store_id", "created_at"])
    ]
)
data class BackupRecordEntity(
    @PrimaryKey
    @ColumnInfo(name = "backup_id")
    val backupId: String,
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "file_name")
    val fileName: String,
    @ColumnInfo(name = "operation_type")
    val operationType: String,
    @ColumnInfo(name = "schema_version")
    val schemaVersion: Int,
    @ColumnInfo(name = "record_count")
    val recordCount: Int,
    @ColumnInfo(name = "size_bytes")
    val sizeBytes: Long,
    @ColumnInfo(name = "checksum_sha256")
    val checksumSha256: String,
    @ColumnInfo(name = "created_by_user_id")
    val createdByUserId: String,
    @ColumnInfo(name = "created_by_name")
    val createdByName: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long
)
