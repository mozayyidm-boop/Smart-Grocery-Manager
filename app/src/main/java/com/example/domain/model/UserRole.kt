package com.example.domain.model

/**
 * الأدوار الوظيفية القياسية لنظام صلاحيات البقالة (RBAC).
 */
enum class UserRole(
    val arabicTitle: String,
    val arabicDescription: String
) {
    OWNER(
        arabicTitle = "مالك المتجر",
        arabicDescription = "صلاحيات كاملة لإدارة المتجر والمستخدمين والنسخ الاحتياطي والعمليات المحاسبية"
    ),
    MANAGER(
        arabicTitle = "مدير المتجر",
        arabicDescription = "إدارة العمليات اليومية والمخزون والتقارير ومراجعة سجل التدقيق"
    ),
    ACCOUNTANT(
        arabicTitle = "محاسب",
        arabicDescription = "إدارة القيود المحاسبية والذمم وسجل التدقيق والتقارير المالية والنسخ الاحتياطي"
    ),
    CASHIER(
        arabicTitle = "كاشير / أمين صندوق",
        arabicDescription = "تنفيذ عمليات البيع اليومي وتحصيل الفواتير وفق صلاحيات الصندوق"
    ),
    INVENTORY_CLERK(
        arabicTitle = "أمين مخزن",
        arabicDescription = "إدارة الأصناف والجرد وحركات المخزون والمشتريات"
    ),
    VIEWER(
        arabicTitle = "مشاهد / قراءة فقط",
        arabicDescription = "استعراض البيانات التشغيلية الأساسية دون تعديل أو وصول للتكاليف والأرباح وسجل التدقيق"
    );

    companion object {
        fun fromNameOrDefault(value: String?): UserRole =
            entries.firstOrNull { it.name == value } ?: CASHIER
    }
}

/**
 * الصلاحيات التفصيلية القابلة للتوسع عبر مراحل النظام.
 */
enum class Permission(
    val arabicTitle: String,
    val category: String
) {
    VIEW_DASHBOARD("عرض لوحة التحكم", "عام"),
    MANAGE_STORE_SETTINGS("تعديل إعدادات المتجر والنظام", "الإعدادات"),
    MANAGE_USERS("إدارة المستخدمين والأدوار", "الأمان"),
    VIEW_AUDIT_LOG("استعراض سجل التدقيق المحاسبي", "الأمان"),
    MANAGE_BACKUP("إنشاء النسخ الاحتياطي والاستعادة", "الأمان"),
    VIEW_FINANCIAL_SUMMARY("عرض الملخصات والأرصدة المالية", "المحاسبة"),
    VIEW_PRODUCT_COST("عرض تكاليف الشراء والربحية", "المحاسبة"),
    RECORD_SALES("تنفيذ عمليات البيع والفواتير", "التشغيل"),
    MANAGE_INVENTORY("إدارة الأصناف والمخزون", "المخزون");
}

/**
 * مصفوفة الصلاحيات المرجعية لكل دور.
 * قرار محاسبي ملزم: يُمنع الكاشير (CASHIER) وأمين المخزن (INVENTORY_CLERK) والمشاهد (VIEWER)
 * منعاً تاماً من عرض تكاليف الشراء أو WAC أو الأرباح أو هوامش الربح.
 */
object RolePermissionMatrix {
    private val map: Map<UserRole, Set<Permission>> = mapOf(
        UserRole.OWNER to Permission.entries.toSet(),
        UserRole.MANAGER to setOf(
            Permission.VIEW_DASHBOARD,
            Permission.MANAGE_STORE_SETTINGS,
            Permission.VIEW_AUDIT_LOG,
            Permission.MANAGE_BACKUP,
            Permission.VIEW_FINANCIAL_SUMMARY,
            Permission.VIEW_PRODUCT_COST,
            Permission.RECORD_SALES,
            Permission.MANAGE_INVENTORY
        ),
        UserRole.ACCOUNTANT to setOf(
            Permission.VIEW_DASHBOARD,
            Permission.VIEW_AUDIT_LOG,
            Permission.MANAGE_BACKUP,
            Permission.VIEW_FINANCIAL_SUMMARY,
            Permission.VIEW_PRODUCT_COST
        ),
        UserRole.CASHIER to setOf(
            Permission.VIEW_DASHBOARD,
            Permission.RECORD_SALES
        ),
        UserRole.INVENTORY_CLERK to setOf(
            Permission.VIEW_DASHBOARD,
            Permission.MANAGE_INVENTORY
        ),
        UserRole.VIEWER to setOf(
            Permission.VIEW_DASHBOARD
        )
    )

    fun permissionsFor(role: UserRole): Set<Permission> = map[role].orEmpty()

    fun hasPermission(role: UserRole, permission: Permission): Boolean =
        permissionsFor(role).contains(permission)
}
