package com.example.domain.model

import java.math.BigDecimal

/**
 * مستودع تخزين معزول بـ [storeId].
 */
data class Warehouse(
    val warehouseId: String,
    val storeId: String,
    val code: String,
    val name: String,
    val isDefault: Boolean,
    val isActive: Boolean,
    val createdAt: Long,
    val updatedAt: Long
)

/**
 * تصنيف منتجات شجري معزول بـ [storeId].
 */
data class ProductCategory(
    val categoryId: String,
    val storeId: String,
    val name: String,
    val description: String = "",
    val parentCategoryId: String? = null,
    val sortOrder: Int = 0,
    val isActive: Boolean = true,
    val createdAt: Long,
    val updatedAt: Long
)

/**
 * وحدة قياس مرجعية (حبة، كرتون، كيلو، لتر...) معزولة بـ [storeId].
 */
data class UnitOfMeasure(
    val unitId: String,
    val storeId: String,
    val code: String,
    val nameAr: String,
    val allowFractionalQty: Boolean,
    val isActive: Boolean = true,
    val createdAt: Long,
    val updatedAt: Long
)

/**
 * بطاقة الصنف الرئيسية بالعملة الأساسية للمتجر ووحدة التخزين الأساسية.
 */
data class Product(
    val productId: String,
    val storeId: String,
    val categoryId: String? = null,
    val sku: String,
    val name: String,
    val description: String = "",
    val baseUnitId: String,
    val defaultSalePrice: BigDecimal,
    val taxRatePercent: BigDecimal? = null,
    val minStockLevel: BigDecimal,
    val trackExpiry: Boolean = false,
    val allowFractionalQty: Boolean = false,
    val isActive: Boolean = true,
    val isArchived: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
)

/**
 * وحدة عبوة/بيع/شراء مرتبطة بالصنف ومعامل تحويلها إلى الوحدة الأساسية.
 */
data class ProductUnitConversion(
    val conversionId: String,
    val storeId: String,
    val productId: String,
    val unitId: String,
    val factorToBase: BigDecimal,
    val isBaseUnit: Boolean,
    val salePrice: BigDecimal,
    val isDefaultPurchaseUnit: Boolean = false,
    val isDefaultSaleUnit: Boolean = false,
    val isActive: Boolean = true,
    val createdAt: Long,
    val updatedAt: Long
)

/**
 * باركود مرتبط بصنف ووحدة قياس محددة (فريد داخل المتجر).
 */
data class ProductBarcode(
    val barcodeId: String,
    val storeId: String,
    val productId: String,
    val unitId: String,
    val barcode: String,
    val isPrimary: Boolean = false,
    val createdAt: Long
)

/**
 * رصيد المخزون الحالي وتقييم المتوسط المرجح المتحرك (WAC) لصنف في مستودع.
 */
data class StockBalance(
    val storeId: String,
    val warehouseId: String,
    val productId: String,
    val qtyOnHand: BigDecimal,
    val totalCostValue: BigDecimal,
    val avgUnitCost: BigDecimal,
    val lastLedgerSeq: Long,
    val lastMovementAt: Long?,
    val updatedAt: Long
)

/**
 * اتجاه حركة المخزون في الدفتر.
 */
enum class StockDirection {
    IN,
    OUT;

    companion object {
        fun fromName(value: String): StockDirection = valueOf(value)
    }
}

/**
 * أنواع حركات المخزون المعتمدة محاسبياً.
 */
enum class StockMovementType(val direction: StockDirection, val arabicTitle: String) {
    OPENING_BALANCE(StockDirection.IN, "رصيد افتتاحي"),
    PURCHASE_IN(StockDirection.IN, "توريد مشتريات"),
    SALE_OUT(StockDirection.OUT, "صرف مبيعات"),
    ADJUSTMENT_IN(StockDirection.IN, "تسوية جرد بالزيادة"),
    ADJUSTMENT_OUT(StockDirection.OUT, "تسوية جرد بالعجز"),
    DAMAGE_OUT(StockDirection.OUT, "إتلاف / تالف"),
    EXPIRY_OUT(StockDirection.OUT, "إخراج منتهي الصلاحية"),
    TRANSFER_OUT(StockDirection.OUT, "تحويل صادر"),
    TRANSFER_IN(StockDirection.IN, "تحويل وارد"),
    RETURN_IN(StockDirection.IN, "مرتجع مبيعات وارد"),
    RETURN_OUT(StockDirection.OUT, "مرتجع مشتريات صادر");

    companion object {
        fun fromName(value: String): StockMovementType = valueOf(value)
    }
}

/**
 * رأس مستند حركة المخزون (غير قابل للتعديل أو الحذف).
 */
data class StockMovement(
    val movementId: String,
    val storeId: String,
    val warehouseId: String,
    val movementType: StockMovementType,
    val referenceType: String,
    val referenceId: String,
    val idempotencyKey: String,
    val requestHash: String,
    val currencyCode: String,
    val sourceCurrencyCode: String,
    val exchangeRateId: String?,
    val exchangeRateToBase: BigDecimal,
    val totalCostValue: BigDecimal,
    val notes: String,
    val createdByUserId: String,
    val createdByName: String,
    val movementTimestamp: Long,
    val createdAt: Long
)

/**
 * سطر دفتر المخزون التفصيلي (Append-Only Ledger Line) بتسلسل حتمي [ledgerSeq].
 */
data class StockMovementLine(
    val lineId: String,
    val movementId: String,
    val storeId: String,
    val warehouseId: String,
    val productId: String,
    val ledgerSeq: Long,
    val direction: StockDirection,
    val inputUnitId: String,
    val inputQty: BigDecimal,
    val unitFactorToBase: BigDecimal,
    val baseQtyDelta: BigDecimal,
    val unitCostBase: BigDecimal,
    val lineTotalCostBase: BigDecimal,
    val qtyBefore: BigDecimal,
    val qtyAfter: BigDecimal,
    val valueBefore: BigDecimal,
    val valueAfter: BigDecimal,
    val wacBefore: BigDecimal,
    val wacAfter: BigDecimal,
    val batchNumber: String?,
    val expiryDateEpochDay: Long?,
    val createdAt: Long
)

/**
 * دفعة صلاحية لصنف يتتبع تواريخ الانتهاء.
 */
data class ProductBatch(
    val batchId: String,
    val storeId: String,
    val warehouseId: String,
    val productId: String,
    val batchNumber: String,
    val expiryDateEpochDay: Long,
    val qtyRemaining: BigDecimal,
    val createdAt: Long,
    val updatedAt: Long
)

/**
 * عرض محمي بالصلاحيات (RBAC-Safe Projection) للصنف:
 * - للمخولين بـ [Permission.VIEW_PRODUCT_COST] فقط تظهر حقول التكلفة والهامش.
 * - للكاشير (CASHIER) تكون حقول التكلفة والربحية null دائماً بغض النظر عن أي إعداد.
 */
data class RoleFilteredProductValuation(
    val product: Product,
    val warehouseId: String,
    val qtyOnHand: BigDecimal,
    val avgUnitCost: BigDecimal?,
    val totalCostValue: BigDecimal?,
    val estimatedUnitProfit: BigDecimal?,
    val estimatedMarginPercent: BigDecimal?
)

/**
 * طلب ترحيل سطر واحد داخل حركة مخزون.
 */
data class StockMovementLineInput(
    val productId: String,
    val inputUnitId: String,
    val inputQty: BigDecimal,
    /**
     * تكلفة الوحدة المدخلة (بالعملة المصدرية للحركة)؛ مطلوبة في حركات الوارد (IN)
     * ومهملة في حركات الصادر (OUT) التي تُسعّر حصراً بالمتوسط المرجح المتحرك WAC.
     */
    val inputUnitCostInSourceCurrency: BigDecimal? = null,
    /**
     * التكلفة الإجمالية الصريحة للسطر (اختياري في IN لمنع فروق ضرب الكسور عند الفواتير).
     */
    val explicitLineTotalCostInSourceCurrency: BigDecimal? = null,
    val batchNumber: String? = null,
    val expiryDateEpochDay: Long? = null
)

/**
 * طلب ترحيل مستند حركة مخزون كامل مع مفتاح عدم التكرار [idempotencyKey].
 */
data class PostStockMovementRequest(
    val storeId: String,
    val warehouseId: String,
    val movementType: StockMovementType,
    val referenceType: String,
    val referenceId: String,
    val idempotencyKey: String,
    val sourceCurrency: Currency? = null,
    val notes: String = "",
    val movementTimestamp: Long = System.currentTimeMillis(),
    val lines: List<StockMovementLineInput>
)

/**
 * عرض تشغيلي آمن لرصيد المخزون خالٍ تماماً من أي حقول تكلفة أو WAC أو قيمة دفترية
 * (مخصص للأدوار التشغيلية التي لا تملك صلاحية VIEW_PRODUCT_COST مثل الكاشير وأمين المخزن والمشاهد).
 */
data class OperationalStockBalance(
    val storeId: String,
    val warehouseId: String,
    val productId: String,
    val qtyOnHand: BigDecimal,
    val lastLedgerSeq: Long,
    val lastMovementAt: Long?,
    val updatedAt: Long
)

/**
 * عرض تشغيلي آمن لرأس حركة المخزون خالٍ تماماً من القيمة المالية للتكلفة.
 */
data class OperationalStockMovement(
    val movementId: String,
    val storeId: String,
    val warehouseId: String,
    val movementType: StockMovementType,
    val referenceType: String,
    val referenceId: String,
    val idempotencyKey: String,
    val currencyCode: String,
    val sourceCurrencyCode: String,
    val notes: String,
    val createdByUserId: String,
    val createdByName: String,
    val movementTimestamp: Long,
    val createdAt: Long
)

/**
 * عرض تشغيلي آمن لسطر حركة المخزون (كميات ودُفعات فقط دون أي تكاليف أو WAC).
 */
data class OperationalStockMovementLine(
    val lineId: String,
    val movementId: String,
    val storeId: String,
    val warehouseId: String,
    val productId: String,
    val ledgerSeq: Long,
    val direction: StockDirection,
    val inputUnitId: String,
    val inputQty: BigDecimal,
    val unitFactorToBase: BigDecimal,
    val baseQtyDelta: BigDecimal,
    val qtyBefore: BigDecimal,
    val qtyAfter: BigDecimal,
    val batchNumber: String?,
    val expiryDateEpochDay: Long?,
    val createdAt: Long
)

/**
 * ملخص رأس حركة مخزون مرحّلة محمي بالصلاحيات:
 * - [totalCostValue] تكون null قطعيّاً لأي مستخدم لا يملك [Permission.VIEW_PRODUCT_COST] (مثل الكاشير).
 */
data class PostedStockMovementSummary(
    val movementId: String,
    val storeId: String,
    val warehouseId: String,
    val movementType: StockMovementType,
    val referenceType: String,
    val referenceId: String,
    val idempotencyKey: String,
    val requestHash: String,
    val currencyCode: String,
    val sourceCurrencyCode: String,
    val exchangeRateId: String?,
    val exchangeRateToBase: BigDecimal,
    val totalCostValue: BigDecimal?,
    val notes: String,
    val createdByUserId: String,
    val createdByName: String,
    val movementTimestamp: Long,
    val createdAt: Long
)

/**
 * ملخص سطر حركة مخزون مرحّلة محمي بالصلاحيات:
 * - جميع حقول التكلفة والقيمة الدفترية وWAC تكون null قطعيّاً لأي مستخدم لا يملك [Permission.VIEW_PRODUCT_COST].
 */
data class PostedStockMovementLineSummary(
    val lineId: String,
    val movementId: String,
    val storeId: String,
    val warehouseId: String,
    val productId: String,
    val ledgerSeq: Long,
    val direction: StockDirection,
    val inputUnitId: String,
    val inputQty: BigDecimal,
    val unitFactorToBase: BigDecimal,
    val baseQtyDelta: BigDecimal,
    val unitCostBase: BigDecimal?,
    val lineTotalCostBase: BigDecimal?,
    val qtyBefore: BigDecimal,
    val qtyAfter: BigDecimal,
    val valueBefore: BigDecimal?,
    val valueAfter: BigDecimal?,
    val wacBefore: BigDecimal?,
    val wacAfter: BigDecimal?,
    val batchNumber: String?,
    val expiryDateEpochDay: Long?,
    val createdAt: Long
)

/**
 * نتيجة ترحيل حركة مخزون، محمية حسب صلاحيات المنفّذ (RBAC-Redacted)،
 * مع مؤشر واضح إن كانت إعادة تشغيل مطابقة لنفس مفتاح عدم التكرار.
 */
data class PostedStockMovementResult(
    val movement: PostedStockMovementSummary,
    val lines: List<PostedStockMovementLineSummary>,
    val wasIdempotentReplay: Boolean,
    val costsIncluded: Boolean
)

/**
 * نتيجة فحص وإعادة بناء رصيد المخزون من سطور الدفتر.
 */
data class LedgerReconciliationReport(
    val storeId: String,
    val warehouseId: String,
    val productId: String,
    val storedQty: BigDecimal,
    val rebuiltQty: BigDecimal,
    val storedTotalValue: BigDecimal,
    val rebuiltTotalValue: BigDecimal,
    val storedWac: BigDecimal,
    val rebuiltWac: BigDecimal,
    val storedLastSeq: Long,
    val rebuiltLastSeq: Long,
    val lineCount: Int,
    val isConsistent: Boolean,
    val discrepancyNotes: List<String>
)

/**
 * حالة اتساق أرصدة الدفعات مع رصيد المخزون الدفتري (فحص تشخيصي قرائي فقط — Phase 7.2-U3).
 */
enum class BatchConsistencyStatus {
    /** الصنف لا يتتبع تواريخ الصلاحية (trackExpiry = false) ولا توجد له سجلات دفعات. */
    NOT_TRACKED,
    /** الصنف لا يتتبع تواريخ الصلاحية (trackExpiry = false) لكن توجد له سجلات غير متوقعة في product_batches. */
    UNEXPECTED_BATCH_DATA,
    /** مجموع كميات جميع الدفعات يطابق stock_balances.qty_on_hand بدقة دون مخالفات دقة أو قيم سالبة. */
    MATCH,
    /** يوجد فرق عددي بين مجموع كميات الدفعات ورصيد stock_balances.qty_on_hand. */
    MISMATCH,
    /** نقص بيانات: رصيد دفتري موجب دون دفعات مسجّلة، أو دفعات موجبة دون صف stock_balances. */
    MISSING_DATA,
    /** وجود كمية سالبة (< 0) في إحدى الدفعات أو في رصيد stock_balances.qty_on_hand. */
    NEGATIVE_QUANTITY,
    /** فساد دقة عشرية يتجاوز 4 خانات عشرية في إحدى الدفعات أو في رصيد stock_balances.qty_on_hand. */
    INVALID_PRECISION
}

/**
 * تقرير تشخيصي قرائي فقط يقارن stock_balances.qty_on_hand مع مجاميع product_batches
 * باستخدام BigDecimal الدقيق دون تقريب أو تعديل أي بيانات.
 */
data class ProductBatchConsistencyReport(
    val storeId: String,
    val warehouseId: String,
    val productId: String,
    val todayEpochDay: Long,
    val trackExpiry: Boolean,
    val isBalanceRowPresent: Boolean,
    val stockBalanceQtyOnHand: BigDecimal,
    val totalBatchesQty: BigDecimal,
    val nonExpiredBatchesQty: BigDecimal,
    val expiredBatchesQty: BigDecimal,
    val difference: BigDecimal,
    val batchCount: Int,
    val nonExpiredBatchCount: Int,
    val expiredBatchCount: Int,
    val invalidPrecisionBatchIds: List<String>,
    val negativeBatchIds: List<String>,
    val status: BatchConsistencyStatus,
    val discrepancyNotes: List<String>
)
