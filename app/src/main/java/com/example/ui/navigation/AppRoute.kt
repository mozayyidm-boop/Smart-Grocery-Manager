package com.example.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.PointOfSale
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.ShoppingBag
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PointOfSale
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * مسارات التنقل المركزية لجميع أقسام نظام مدير البقالة الذكي.
 */
object AppRoute {
    const val SPLASH = "splash"
    const val STORE_SETUP = "store_setup"

    // التشغيل اليومي
    const val DASHBOARD = "dashboard"
    const val POS = "pos"
    const val SALES = "sales"
    const val PURCHASES = "purchases"

    // المخزون والأصناف
    const val INVENTORY = "inventory"
    const val CATALOG = "catalog"

    // المالية والمحاسبة
    const val CASH_BOX = "cash_box"
    const val CUSTOMERS = "customers"
    const val EXPENSES = "expenses"
    const val REPORTS = "reports"

    // الإدارة والأمان (مفعلة بالكامل بقاعدة البيانات)
    const val USERS = "users"
    const val AUDIT_LOG = "audit_log"
    const val BACKUP = "backup"
    const val SETTINGS = "settings"

    // قائمة جميع الأقسام للهواتف
    const val MORE = "more"
}

enum class ErpNavCategory(val arabicTitle: String) {
    DAILY_OPERATIONS("التشغيل اليومي"),
    INVENTORY_STOCK("المخزون والأصناف"),
    FINANCE_ACCOUNTING("المالية والمحاسبة"),
    ADMIN_SECURITY("الإدارة والأمان")
}

/**
 * تعريف موحد لكل قسم في النظام للعرض في القائمة الجانبية (تابلت/درج) وقائمة المزيد وترويسة الشاشة.
 */
enum class ErpSection(
    val route: String,
    val arabicTitle: String,
    val shortLabel: String,
    val subtitle: String,
    val category: ErpNavCategory,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    DASHBOARD(
        route = AppRoute.DASHBOARD,
        arabicTitle = "لوحة التحكم",
        shortLabel = "الرئيسية",
        subtitle = "الملخص المالي والتشغيلي اليومي",
        category = ErpNavCategory.DAILY_OPERATIONS,
        selectedIcon = Icons.Rounded.Dashboard,
        unselectedIcon = Icons.Outlined.Dashboard,
        testTag = "nav_dashboard"
    ),
    POS(
        route = AppRoute.POS,
        arabicTitle = "نقطة البيع (الكاشير)",
        shortLabel = "الكاشير",
        subtitle = "إصدار فواتير البيع السريعة بالباركود",
        category = ErpNavCategory.DAILY_OPERATIONS,
        selectedIcon = Icons.Rounded.PointOfSale,
        unselectedIcon = Icons.Outlined.PointOfSale,
        testTag = "nav_pos"
    ),
    SALES(
        route = AppRoute.SALES,
        arabicTitle = "فواتير المبيعات",
        shortLabel = "المبيعات",
        subtitle = "سجل الفواتير النقدية والآجلة والمرتجعات",
        category = ErpNavCategory.DAILY_OPERATIONS,
        selectedIcon = Icons.AutoMirrored.Rounded.ReceiptLong,
        unselectedIcon = Icons.AutoMirrored.Outlined.ReceiptLong,
        testTag = "nav_sales"
    ),
    PURCHASES(
        route = AppRoute.PURCHASES,
        arabicTitle = "المشتريات والموردون",
        shortLabel = "المشتريات",
        subtitle = "فواتير التوريد وحسابات الموردين",
        category = ErpNavCategory.DAILY_OPERATIONS,
        selectedIcon = Icons.Rounded.ShoppingBag,
        unselectedIcon = Icons.Outlined.ShoppingBag,
        testTag = "nav_purchases"
    ),
    INVENTORY(
        route = AppRoute.INVENTORY,
        arabicTitle = "الأصناف والمخزون",
        shortLabel = "المخزون",
        subtitle = "إدارة السلع، الوحدات، الجرد، وتنبيهات النقص",
        category = ErpNavCategory.INVENTORY_STOCK,
        selectedIcon = Icons.Rounded.Inventory2,
        unselectedIcon = Icons.Outlined.Inventory2,
        testTag = "nav_inventory"
    ),
    CASH_BOX(
        route = AppRoute.CASH_BOX,
        arabicTitle = "الصناديق والورديات",
        shortLabel = "الصناديق",
        subtitle = "متابعة الصندوق النقدي وحركة السيولة والورديات",
        category = ErpNavCategory.FINANCE_ACCOUNTING,
        selectedIcon = Icons.Rounded.AccountBalanceWallet,
        unselectedIcon = Icons.Outlined.AccountBalanceWallet,
        testTag = "nav_cash_box"
    ),
    CUSTOMERS(
        route = AppRoute.CUSTOMERS,
        arabicTitle = "العملاء والديون",
        shortLabel = "العملاء",
        subtitle = "الذمم المدينة والدائنة وسندات التحصيل",
        category = ErpNavCategory.FINANCE_ACCOUNTING,
        selectedIcon = Icons.Rounded.People,
        unselectedIcon = Icons.Outlined.People,
        testTag = "nav_customers"
    ),
    EXPENSES(
        route = AppRoute.EXPENSES,
        arabicTitle = "المصروفات",
        shortLabel = "المصروفات",
        subtitle = "توثيق المصروفات التشغيلية والإيجار والكهرباء",
        category = ErpNavCategory.FINANCE_ACCOUNTING,
        selectedIcon = Icons.Rounded.Payments,
        unselectedIcon = Icons.Outlined.Payments,
        testTag = "nav_expenses"
    ),
    REPORTS(
        route = AppRoute.REPORTS,
        arabicTitle = "التقارير المالية",
        shortLabel = "التقارير",
        subtitle = "ملخص الأرباح والخسائر والضرائب والتدفقات",
        category = ErpNavCategory.FINANCE_ACCOUNTING,
        selectedIcon = Icons.Rounded.Assessment,
        unselectedIcon = Icons.Outlined.Assessment,
        testTag = "nav_reports"
    ),
    USERS(
        route = AppRoute.USERS,
        arabicTitle = "المستخدمون والصلاحيات",
        shortLabel = "المستخدمون",
        subtitle = "حسابات الموظفين والأدوار وتبديل الجلسات",
        category = ErpNavCategory.ADMIN_SECURITY,
        selectedIcon = Icons.Rounded.Group,
        unselectedIcon = Icons.Outlined.Group,
        testTag = "nav_users"
    ),
    AUDIT(
        route = AppRoute.AUDIT_LOG,
        arabicTitle = "سجل التدقيق",
        shortLabel = "التدقيق",
        subtitle = "التوثيق المحاسبي غير القابل للتعديل للعمليات",
        category = ErpNavCategory.ADMIN_SECURITY,
        selectedIcon = Icons.AutoMirrored.Rounded.FactCheck,
        unselectedIcon = Icons.AutoMirrored.Outlined.FactCheck,
        testTag = "nav_audit"
    ),
    BACKUP(
        route = AppRoute.BACKUP,
        arabicTitle = "النسخ الاحتياطي",
        shortLabel = "النسخ",
        subtitle = "حماية البيانات المحلية والتصدير والاستعادة بـ SHA-256",
        category = ErpNavCategory.ADMIN_SECURITY,
        selectedIcon = Icons.Rounded.Backup,
        unselectedIcon = Icons.Outlined.Backup,
        testTag = "nav_backup"
    ),
    SETTINGS(
        route = AppRoute.SETTINGS,
        arabicTitle = "إعدادات المتجر",
        shortLabel = "الإعدادات",
        subtitle = "البيانات الرسمية، العملة، الضريبة، والمظهر",
        category = ErpNavCategory.ADMIN_SECURITY,
        selectedIcon = Icons.Rounded.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "nav_settings"
    );

    companion object {
        fun fromRoute(route: String?): ErpSection? = entries.firstOrNull { it.route == route }

        fun isMainAppRoute(route: String?): Boolean =
            route == AppRoute.MORE || fromRoute(route) != null
    }
}

/**
 * شريط التنقل السفلي المخصص للهواتف: 5 اختصارات عملية تركز على سرعة عمل الكاشير والوصول لقائمة المزيد.
 */
enum class PhoneBottomTab(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    DASHBOARD(
        route = AppRoute.DASHBOARD,
        label = "الرئيسية",
        selectedIcon = Icons.Rounded.Dashboard,
        unselectedIcon = Icons.Outlined.Dashboard,
        testTag = "nav_dashboard"
    ),
    POS(
        route = AppRoute.POS,
        label = "الكاشير",
        selectedIcon = Icons.Rounded.PointOfSale,
        unselectedIcon = Icons.Outlined.PointOfSale,
        testTag = "nav_pos"
    ),
    INVENTORY(
        route = AppRoute.INVENTORY,
        label = "المخزون",
        selectedIcon = Icons.Rounded.Inventory2,
        unselectedIcon = Icons.Outlined.Inventory2,
        testTag = "nav_inventory"
    ),
    CUSTOMERS(
        route = AppRoute.CUSTOMERS,
        label = "العملاء",
        selectedIcon = Icons.Rounded.People,
        unselectedIcon = Icons.Outlined.People,
        testTag = "nav_customers"
    ),
    MORE(
        route = AppRoute.MORE,
        label = "المزيد",
        selectedIcon = Icons.Rounded.GridView,
        unselectedIcon = Icons.Outlined.GridView,
        testTag = "nav_more"
    )
}
