package com.example.ui.screens.catalog

import com.example.core.result.AppErrorCode
import com.example.domain.model.Currency
import com.example.domain.model.Product
import com.example.domain.model.ProductBarcode
import com.example.domain.model.ProductCategory
import com.example.domain.model.ProductUnitConversion
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.UserAccount
import com.example.domain.repository.CatalogSessionScopeKey
import com.example.domain.repository.ProductCatalogLockInfo
import java.math.BigDecimal

/**
 * تبويبات شاشة إدارة الدليل (Phase 7.2-U7-B1).
 */
enum class CatalogTab(val arabicTitle: String) {
    PRODUCTS("الأصناف"),
    CATEGORIES("التصنيفات"),
    UNITS("وحدات القياس")
}

/**
 * مرشّح حالة الأرشفة للأصناف.
 */
enum class ProductArchiveFilter(val arabicTitle: String) {
    ACTIVE_ONLY("النشطة"),
    ARCHIVED_ONLY("المؤرشفة"),
    ALL("الكل")
}

/**
 * ثوابت ترشيح التصنيفات في شاشة الدليل.
 */
object CatalogCategoryFilter {
    const val UNCATEGORIZED: String = "__UNCATEGORIZED__"
}

/**
 * صف تصنيف في العرض الهرمي مع عمق التداخل وعدد الأصناف المرتبطة.
 */
data class CategoryTreeRow(
    val category: ProductCategory,
    val depth: Int,
    val parentName: String?,
    val productCount: Int
)

/**
 * ملخص أقفال تعديل بطاقة الصنف وفق [ProductCatalogLockInfo] وبيانات التحويلات والباركود.
 */
data class ProductEditLockSummary(
    val canEditBaseUnit: Boolean,
    val baseUnitLockReason: String?,
    val canEditTrackExpiry: Boolean,
    val trackExpiryLockReason: String?
)

/**
 * حالة إجراءات صف تحويل وحدة واحد مع تطبيق قرار E5 (لا تعطيل؛ حذف غير المستخدم فقط بأسباب قفل صريحة).
 */
data class ConversionActionState(
    val conversion: ProductUnitConversion,
    val unitName: String,
    val unitCode: String,
    val canEditFactor: Boolean,
    val factorLockReason: String?,
    val canDelete: Boolean,
    val deleteLockReason: String?
)

/**
 * تفاصيل الصنف المختار في لوحة التفاصيل — خالية تماماً من أي حقول تكلفة أو ربح.
 */
data class CatalogProductDetailState(
    val scopeKey: CatalogSessionScopeKey,
    val product: Product,
    val baseUnitName: String,
    val categoryName: String?,
    val conversions: List<ProductUnitConversion> = emptyList(),
    val conversionStates: List<ConversionActionState> = emptyList(),
    val activeConversionsForBarcode: List<ProductUnitConversion> = emptyList(),
    val barcodes: List<ProductBarcode> = emptyList(),
    val lockInfo: ProductCatalogLockInfo? = null,
    val isLoadingLockInfo: Boolean = false,
    val lockInfoError: String? = null,
    val editLocks: ProductEditLockSummary = ProductEditLockSummary(
        canEditBaseUnit = false,
        baseUnitLockReason = "جارٍ التحقق من أقفال الصنف...",
        canEditTrackExpiry = false,
        trackExpiryLockReason = "جارٍ التحقق من أقفال الصنف..."
    )
) {
    /**
     * قراءة آمنة للباركود الأساسي عند غيابه (مثلاً بعد حذفه) دون استخدام دالة تفترض وجود عنصر وحيد.
     */
    val primaryBarcode: ProductBarcode?
        get() = barcodes.firstOrNull { it.isPrimary }

    val hasNoPrimaryBarcodeNotice: Boolean
        get() = barcodes.isNotEmpty() && primaryBarcode == null
}

/**
 * مسودة نموذج إنشاء/تعديل الصنف (قرار D3-A المبسّط: إنشاء الصنف الأساسي فقط دون باركود أو تحويلات فرعية).
 * خالية تماماً من أي حقول تكلفة أو هامش ربح.
 */
data class ProductFormDraft(
    val editingProductId: String? = null,
    val sku: String = "",
    val name: String = "",
    val description: String = "",
    val categoryId: String? = null,
    val baseUnitId: String = "",
    val defaultSalePriceInput: String = "",
    val taxRatePercentInput: String = "",
    val minStockLevelInput: String = "0",
    val trackExpiry: Boolean = false,
    val allowFractionalQty: Boolean = false,
    val canEditBaseUnit: Boolean = true,
    val baseUnitLockReason: String? = null,
    val canEditTrackExpiry: Boolean = true,
    val trackExpiryLockReason: String? = null,
    val validationError: String? = null
) {
    val isEditMode: Boolean
        get() = editingProductId != null
}

/**
 * مسودة نموذج إنشاء/تعديل تصنيف مع قائمة المعرّفات المحظورة كأب (الذات + الأحفاد) لمنع الدورات.
 */
data class CategoryFormDraft(
    val editingCategoryId: String? = null,
    val name: String = "",
    val description: String = "",
    val parentCategoryId: String? = null,
    val originalParentCategoryId: String? = null,
    val sortOrderInput: String = "0",
    val isActive: Boolean = true,
    val forbiddenParentIds: Set<String> = emptySet(),
    val validationError: String? = null
) {
    val isEditMode: Boolean
        get() = editingCategoryId != null
}

/**
 * مسودة نموذج إنشاء/تعديل وحدة قياس (قرار E5: لا يوجد مفتاح تعطيل isActive).
 */
data class UnitFormDraft(
    val editingUnitId: String? = null,
    val code: String = "",
    val nameAr: String = "",
    val allowFractionalQty: Boolean = false,
    val validationError: String? = null
) {
    val isEditMode: Boolean
        get() = editingUnitId != null
}

/**
 * مسودة نموذج إضافة/تعديل تحويل وحدة لصنف (قرار E5: لا يوجد مفتاح تعطيل isActive).
 */
data class ConversionFormDraft(
    val productId: String,
    val editingConversionId: String? = null,
    val unitId: String = "",
    val factorToBaseInput: String = "",
    val salePriceInput: String = "",
    val isDefaultPurchaseUnit: Boolean = false,
    val isDefaultSaleUnit: Boolean = false,
    val isBaseUnit: Boolean = false,
    val canEditFactor: Boolean = true,
    val factorLockReason: String? = null,
    val validationError: String? = null
) {
    val isEditMode: Boolean
        get() = editingConversionId != null
}

/**
 * مسودة نموذج إضافة باركود لصنف مرتبط بوحدة تحويل نشطة.
 */
data class BarcodeFormDraft(
    val productId: String,
    val barcodeInput: String = "",
    val unitId: String = "",
    val isPrimary: Boolean = false,
    val validationError: String? = null
)

/**
 * حالة الحوارات المفتوحة موسومة بـ [CatalogSessionScopeKey] للحجب المتزامن الفوري عند تبديل الجلسة.
 */
sealed interface CatalogDialogState {
    val scopeKey: CatalogSessionScopeKey

    data class ProductForm(
        override val scopeKey: CatalogSessionScopeKey,
        val draft: ProductFormDraft
    ) : CatalogDialogState

    data class CategoryForm(
        override val scopeKey: CatalogSessionScopeKey,
        val draft: CategoryFormDraft
    ) : CatalogDialogState

    data class UnitForm(
        override val scopeKey: CatalogSessionScopeKey,
        val draft: UnitFormDraft
    ) : CatalogDialogState

    data class ConversionForm(
        override val scopeKey: CatalogSessionScopeKey,
        val draft: ConversionFormDraft
    ) : CatalogDialogState

    data class BarcodeForm(
        override val scopeKey: CatalogSessionScopeKey,
        val draft: BarcodeFormDraft
    ) : CatalogDialogState

    data class ConfirmArchiveProduct(
        override val scopeKey: CatalogSessionScopeKey,
        val product: Product
    ) : CatalogDialogState

    data class ConfirmUnarchiveProduct(
        override val scopeKey: CatalogSessionScopeKey,
        val product: Product
    ) : CatalogDialogState

    data class ConfirmDeleteConversion(
        override val scopeKey: CatalogSessionScopeKey,
        val product: Product,
        val conversion: ProductUnitConversion,
        val unitName: String
    ) : CatalogDialogState

    data class ConfirmDeleteBarcode(
        override val scopeKey: CatalogSessionScopeKey,
        val product: Product,
        val barcode: ProductBarcode
    ) : CatalogDialogState
}

/**
 * رسالة خطأ أو تنبيه مضمّنة موسومة بـ [CatalogSessionScopeKey] لمنع تسربها بين الجلسات.
 */
data class CatalogScopedMessage(
    val scopeKey: CatalogSessionScopeKey,
    val message: String,
    val code: AppErrorCode? = null
)

/**
 * حالة واجهة إدارة الدليل الكاملة (Phase 7.2-U7-B1).
 * - [storeCurrency] تكون null حتى تحميل المتجر الفعلي (بلا أي عملة افتراضية مضللة).
 * - خالية تماماً من أي حقول تكلفة أو متوسط تكلفة أو هوامش ربح.
 */
data class CatalogUiState(
    val scopeKey: CatalogSessionScopeKey = CatalogSessionScopeKey.from(null, null, false),
    val storeId: String? = null,
    val storeName: String = "",
    val storeCurrency: Currency? = null,
    val storeDefaultTaxRatePercent: BigDecimal = BigDecimal.ZERO,
    val activeUser: UserAccount? = null,
    val isRecoveryUnverified: Boolean = false,
    val selectedTab: CatalogTab = CatalogTab.PRODUCTS,
    val searchQuery: String = "",
    val archiveFilter: ProductArchiveFilter = ProductArchiveFilter.ACTIVE_ONLY,
    val selectedCategoryFilterId: String? = null,
    val products: List<Product> = emptyList(),
    val totalProductCount: Int = 0,
    val activeProductCount: Int = 0,
    val archivedProductCount: Int = 0,
    val categories: List<ProductCategory> = emptyList(),
    val hierarchicalCategories: List<CategoryTreeRow> = emptyList(),
    val units: List<UnitOfMeasure> = emptyList(),
    val activeUnitsForSelection: List<UnitOfMeasure> = emptyList(),
    val selectedProductDetail: CatalogProductDetailState? = null,
    val activeDialog: CatalogDialogState? = null,
    val isSubmitting: Boolean = false,
    val inlineError: CatalogScopedMessage? = null,
    val isLoading: Boolean = true
) {
    val canReadCatalog: Boolean
        get() = scopeKey.canReadCatalog

    val canManageCatalog: Boolean
        get() = scopeKey.canManageCatalog

    /**
     * التصنيفات المتاحة كأب في حوار التصنيف الحالي بعد استبعاد الذات والأحفاد وغير النشطة.
     */
    fun availableParentCategoriesFor(draft: CategoryFormDraft): List<ProductCategory> =
        CatalogHierarchyHelper.availableParentCategoriesFor(
            targetCategoryId = draft.editingCategoryId,
            currentParentId = draft.originalParentCategoryId,
            allCategories = categories
        )

    /**
     * الوحدات المتاحة لإضافة تحويل فرعي جديد للصنف المختار (النشطة وغير المرتبطة مسبقاً بالصنف).
     */
    fun availableUnitsForNewConversion(productId: String): List<UnitOfMeasure> {
        val existingUnitIds = selectedProductDetail
            ?.takeIf { it.product.productId == productId }
            ?.conversions
            ?.map { it.unitId }
            ?.toSet()
            .orEmpty()
        return activeUnitsForSelection.filterNot { it.unitId in existingUnitIds }
    }
}

/**
 * مساعد بناء شجرة التصنيفات الهرمية ومنع الدورات المرجعية.
 */
object CatalogHierarchyHelper {

    fun buildHierarchicalCategories(
        categories: List<ProductCategory>,
        products: List<Product>
    ): List<CategoryTreeRow> {
        if (categories.isEmpty()) return emptyList()
        val byId = categories.associateBy { it.categoryId }
        val productCountByCategoryId = products
            .mapNotNull { it.categoryId }
            .groupingBy { it }
            .eachCount()

        val sorted = categories.sortedWith(
            compareBy<ProductCategory> { it.sortOrder }.thenBy { it.name.lowercase() }
        )
        val childrenMap = LinkedHashMap<String?, MutableList<ProductCategory>>()
        sorted.forEach { cat ->
            val effectiveParent = cat.parentCategoryId?.takeIf { it in byId && it != cat.categoryId }
            childrenMap.getOrPut(effectiveParent) { mutableListOf() }.add(cat)
        }

        val result = ArrayList<CategoryTreeRow>(categories.size)
        val visited = HashSet<String>(categories.size)

        fun dfs(parentId: String?, depth: Int) {
            val children = childrenMap[parentId].orEmpty()
            for (child in children) {
                if (!visited.add(child.categoryId)) continue
                result.add(
                    CategoryTreeRow(
                        category = child,
                        depth = depth,
                        parentName = child.parentCategoryId?.let { byId[it]?.name },
                        productCount = productCountByCategoryId[child.categoryId] ?: 0
                    )
                )
                dfs(child.categoryId, depth + 1)
            }
        }

        dfs(parentId = null, depth = 0)

        // إضافة أي صفوف لم تُزر (حماية احترازية إذا وُجدت بيانات قديمة بدورة غير متوقعة)
        for (cat in sorted) {
            if (visited.add(cat.categoryId)) {
                result.add(
                    CategoryTreeRow(
                        category = cat,
                        depth = 0,
                        parentName = cat.parentCategoryId?.let { byId[it]?.name },
                        productCount = productCountByCategoryId[cat.categoryId] ?: 0
                    )
                )
            }
        }
        return result
    }

    /**
     * يحسب معرّفات التصنيفات المحظور اختيارها كأب لتصنيف معيّن (الذات + جميع الأحفاد المباشرين وغير المباشرين).
     */
    fun computeForbiddenParentIds(
        targetCategoryId: String?,
        allCategories: List<ProductCategory>
    ): Set<String> {
        if (targetCategoryId.isNullOrBlank()) return emptySet()
        val childrenByParent = HashMap<String, MutableList<String>>()
        allCategories.forEach { cat ->
            val parentId = cat.parentCategoryId
            if (!parentId.isNullOrBlank()) {
                childrenByParent.getOrPut(parentId) { mutableListOf() }.add(cat.categoryId)
            }
        }
        val forbidden = LinkedHashSet<String>()
        val queue = ArrayDeque<String>()
        forbidden.add(targetCategoryId)
        queue.addLast(targetCategoryId)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val children = childrenByParent[current].orEmpty()
            for (childId in children) {
                if (forbidden.add(childId)) {
                    queue.addLast(childId)
                }
            }
        }
        return forbidden
    }

    fun availableParentCategoriesFor(
        targetCategoryId: String?,
        currentParentId: String?,
        allCategories: List<ProductCategory>
    ): List<ProductCategory> {
        val forbidden = computeForbiddenParentIds(targetCategoryId, allCategories)
        return allCategories
            .filter { cat ->
                cat.categoryId !in forbidden && (cat.isActive || cat.categoryId == currentParentId)
            }
            .sortedWith(compareBy<ProductCategory> { it.sortOrder }.thenBy { it.name.lowercase() })
    }
}

/**
 * مساعد حساب أقفال التعديل والحذف بدقة متطابقة مع قواعد طبقة البيانات وقرار E5.
 */
object CatalogLockHelper {

    fun resolveProductEditLocks(
        product: Product,
        conversions: List<ProductUnitConversion>,
        barcodes: List<ProductBarcode>,
        lockInfo: ProductCatalogLockInfo?
    ): ProductEditLockSummary {
        if (lockInfo == null) {
            return ProductEditLockSummary(
                canEditBaseUnit = false,
                baseUnitLockReason = "جارٍ التحقق من أقفال الصنف...",
                canEditTrackExpiry = false,
                trackExpiryLockReason = "جارٍ التحقق من أقفال الصنف..."
            )
        }

        val hasSecondaryConversions = conversions.any { !it.isBaseUnit }
        val hasBarcodeOnBaseUnit = barcodes.any { it.unitId == product.baseUnitId }
        val baseUnitReason = when {
            lockInfo.canEditBaseUnit -> null
            lockInfo.hasStockHistory ->
                "مقفل لوجود تاريخ مخزني أو دفعات أو أرصدة مسجّلة للصنف."
            hasSecondaryConversions ->
                "مقفل لوجود تحويلات وحدات فرعية مرتبطة؛ احذف التحويلات الفرعية غير المستخدمة أولاً."
            hasBarcodeOnBaseUnit ->
                "مقفل لوجود باركود مرتبط بالوحدة الأساسية؛ احذف الباركود المرتبط أولاً."
            else ->
                "تغيير الوحدة الأساسية غير متاح حالياً لهذا الصنف."
        }

        val trackExpiryReason = if (lockInfo.canEditTrackExpiry) {
            null
        } else {
            "مقفل لوجود تاريخ مخزني أو دفعات أو أرصدة مسجّلة للصنف حفاظاً على سلامة FEFO."
        }

        return ProductEditLockSummary(
            canEditBaseUnit = lockInfo.canEditBaseUnit,
            baseUnitLockReason = baseUnitReason,
            canEditTrackExpiry = lockInfo.canEditTrackExpiry,
            trackExpiryLockReason = trackExpiryReason
        )
    }

    fun resolveConversionActionState(
        conversion: ProductUnitConversion,
        unit: UnitOfMeasure?,
        barcodes: List<ProductBarcode>,
        lockInfo: ProductCatalogLockInfo?,
        canManageCatalog: Boolean
    ): ConversionActionState {
        val unitName = unit?.nameAr ?: conversion.unitId
        val unitCode = unit?.code ?: conversion.unitId

        val (canEditFactor, factorLockReason) = when {
            conversion.isBaseUnit ->
                false to "معامل تحويل الوحدة الأساسية ثابت عند 1.0000 دائماً."
            !canManageCatalog ->
                false to "تعديل معامل التحويل يتطلب صلاحية إدارة المخزون."
            lockInfo == null ->
                false to "جارٍ التحقق من أقفال التحويل..."
            conversion.unitId in lockInfo.lockedConversionUnitIds ->
                false to "مقفل لوجود حركات مخزون تاريخية بهذه الوحدة — يُمنع تعديل المعامل."
            else ->
                true to null
        }

        // الشروط الأربعة الصارمة لحذف التحويل غير المستخدم (قرار E5)
        val hasLinkedBarcode = barcodes.any { it.unitId == conversion.unitId }
        val (canDelete, deleteLockReason) = when {
            !canManageCatalog ->
                false to "حذف التحويل يتطلب صلاحية إدارة المخزون."
            conversion.isBaseUnit ->
                false to "لا يمكن حذف تحويل الوحدة الأساسية للصنف."
            conversion.isDefaultPurchaseUnit || conversion.isDefaultSaleUnit ->
                false to "لا يمكن حذف التحويل لأنه معيّن كوحدة افتراضية للشراء أو البيع؛ انقل الافتراضي لوحدة أخرى أولاً."
            lockInfo == null ->
                false to "جارٍ التحقق من أقفال التحويل..."
            conversion.unitId in lockInfo.lockedConversionUnitIds ->
                false to "مقفل لوجود حركات مخزون تاريخية بهذه الوحدة — يُمنع حذفه أو تعطيله (قرار E5)."
            hasLinkedBarcode ->
                false to "لا يمكن حذف هذا التحويل لوجود باركود مرتبط بهذه الوحدة؛ احذف الباركود المرتبط أولاً."
            else ->
                true to null
        }

        return ConversionActionState(
            conversion = conversion,
            unitName = unitName,
            unitCode = unitCode,
            canEditFactor = canEditFactor,
            factorLockReason = factorLockReason,
            canDelete = canDelete,
            deleteLockReason = deleteLockReason
        )
    }
}

/**
 * محلّل أرقام عشرية وصحيحة يدعم الأرقام العربية والغربية بدقة BigDecimal دون تقريب عشوائي.
 */
object CatalogInputParser {
    private const val MAX_QTY_FRACTION_DIGITS = 4

    fun normalizeNumericInput(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw.trim()) {
            when (ch) {
                in '\u0660'..'\u0669' -> sb.append(('0'.code + (ch.code - '\u0660'.code)).toChar())
                in '\u06F0'..'\u06F9' -> sb.append(('0'.code + (ch.code - '\u06F0'.code)).toChar())
                '٫', ',' -> sb.append('.')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun parseBigDecimalOrNull(raw: String): BigDecimal? {
        val normalized = normalizeNumericInput(raw)
        if (normalized.isEmpty()) return null
        return runCatching { BigDecimal(normalized) }.getOrNull()
    }

    fun parseIntOrNull(raw: String): Int? {
        val normalized = normalizeNumericInput(raw)
        if (normalized.isEmpty()) return null
        return normalized.toIntOrNull()
    }

    fun hasMoreThanFourDecimalPlaces(value: BigDecimal): Boolean =
        value.stripTrailingZeros().scale() > MAX_QTY_FRACTION_DIGITS
}
