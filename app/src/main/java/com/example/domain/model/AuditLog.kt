package com.example.domain.model

import com.example.core.money.Money

enum class AuditAction(val arabicTitle: String) {
    STORE_CREATED("تأسيس المتجر"),
    STORE_UPDATED("تعديل بيانات المتجر"),
    SETTINGS_UPDATED("تحديث إعدادات النظام"),
    EXCHANGE_RATE_UPDATED("تحديث أسعار الصرف"),
    USER_CREATED("إضافة مستخدم"),
    USER_UPDATED("تعديل بيانات مستخدم"),
    USER_STATUS_CHANGED("تغيير حالة مستخدم"),
    USER_SWITCHED("تبديل الجلسة النشطة"),
    BACKUP_CREATED("إنشاء نسخة احتياطية"),
    BACKUP_RESTORED("استعادة نسخة احتياطية"),
    PERMISSION_DENIED("رفض محاولة غير مصرح بها"),
    WAREHOUSE_CREATED("إضافة مستودع"),
    CATEGORY_CREATED("إضافة تصنيف منتجات"),
    CATEGORY_UPDATED("تعديل تصنيف منتجات"),
    UOM_CREATED("إضافة وحدة قياس"),
    UOM_UPDATED("تعديل وحدة قياس"),
    PRODUCT_CREATED("إضافة صنف جديد"),
    PRODUCT_UPDATED("تعديل بيانات صنف"),
    PRODUCT_ARCHIVED("أرشفة صنف"),
    PRODUCT_UNARCHIVED("إلغاء أرشفة صنف"),
    STOCK_MOVEMENT_POSTED("ترحيل حركة مخزون"),
    SECURITY_KEY_REENROLLED("إعادة تأسيس مفتاح الاستعادة");

    companion object {
        fun fromNameOrDefault(value: String?): AuditAction =
            entries.firstOrNull { it.name == value } ?: SETTINGS_UPDATED
    }
}

enum class AuditEntityType(val arabicTitle: String) {
    STORE("المتجر"),
    CURRENCY("العملات وأسعار الصرف"),
    USER("المستخدمون"),
    SETTINGS("الإعدادات"),
    BACKUP("النسخ الاحتياطي"),
    SECURITY("الأمان والصلاحيات"),
    WAREHOUSE("المستودعات"),
    PRODUCT("الأصناف والمنتجات"),
    INVENTORY("دفتر المخزون");

    companion object {
        fun fromNameOrDefault(value: String?): AuditEntityType =
            entries.firstOrNull { it.name == value } ?: STORE
    }
}

/**
 * سجل تدقيق محاسبي غير قابل للتعديل لتوثيق العمليات الحساسة داخل المتجر.
 */
data class AuditLog(
    val logId: String,
    val storeId: String,
    val actorUserId: String,
    val actorName: String,
    val actorRole: UserRole,
    val action: AuditAction,
    val entityType: AuditEntityType,
    val entityId: String,
    val summary: String,
    val financialAmount: Money?,
    val timestamp: Long
)
