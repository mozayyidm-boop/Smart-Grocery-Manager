package com.example.domain.model

import java.math.BigDecimal

enum class AppThemeMode(val arabicLabel: String) {
    SYSTEM("تلقائي حسب النظام"),
    LIGHT("الوضع النهاري الواضح"),
    DARK("الوضع الليلي المريح");

    companion object {
        fun fromNameOrDefault(value: String?): AppThemeMode =
            entries.firstOrNull { it.name == value } ?: LIGHT
    }
}

/**
 * إعدادات التطبيق والنظام الشاملة المخزنة محلياً في قاعدة البيانات لكل [storeId]:
 * تشمل المظهر، الفواتير، المخزون، الخصومات، سياسات صلاحيات المستخدمين، التنبيهات، والنسخ الاحتياطي.
 */
data class AppSettings(
    val storeId: String,
    val themeMode: AppThemeMode = AppThemeMode.LIGHT,

    // إعدادات الفواتير
    val invoicePrefix: String = "INV-",
    val invoiceNextNumber: Long = 1L,
    val invoiceHeaderNote: String = "",
    val receiptFooterNote: String = "شكراً لتسوقكم معنا — البضاعة المباعة ترد وتستبدل خلال 3 أيام",
    val showLogoOnInvoice: Boolean = true,
    val autoPrintInvoice: Boolean = false,
    val allowCreditSales: Boolean = true,

    // إعدادات المخزون
    val lowStockAlertThreshold: Int = 5,
    val allowNegativeStock: Boolean = false,
    val trackExpiryDates: Boolean = true,
    val expiryAlertDaysBefore: Int = 30,

    // إعدادات الخصومات (BigDecimal دقيق)
    val allowDiscounts: Boolean = true,
    val maxCashierDiscountPercent: BigDecimal = BigDecimal("5.00"),
    val requireManagerApprovalAboveDiscount: Boolean = true,

    // إعدادات صلاحيات المستخدمين والأمان
    val requirePinOnUserSwitch: Boolean = true,
    val allowCashierPriceOverride: Boolean = false,
    val allowCashierReturns: Boolean = false,
    val allowCashierViewCost: Boolean = false,

    // إعدادات التنبيهات
    val enableLowStockAlerts: Boolean = true,
    val enableExpiryAlerts: Boolean = true,
    val enableDebtDueAlerts: Boolean = true,
    val debtDueAlertDays: Int = 7,

    // إعدادات النسخ الاحتياطي
    val backupReminderDays: Int = 7,
    val autoLocalBackupEnabled: Boolean = true,
    val maxLocalBackupsToKeep: Int = 10,

    val updatedAt: Long = System.currentTimeMillis()
)
