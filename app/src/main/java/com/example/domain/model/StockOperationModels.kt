package com.example.domain.model

import java.math.BigDecimal

/**
 * أسباب العمليات المخزنية المعتمدة للتدقيق في الأرصدة الافتتاحية والتسويات (Phase 7.2-U8).
 *
 * عقد التخزين فوق Schema v3 (C4):
 * - يُخزّن رمز السبب كبادئة مهيكلة `[REASON:<CODE>]` في بداية عمود `stock_movements.notes`
 *   متبوعاً بملاحظات المستخدم النصية دون إتلافها أو إضافة أي قيم تكلفة أو WAC من النظام.
 */
enum class InventoryOperationReason(
    val arabicTitle: String
) {
    OPENING_INVENTORY("جرد افتتاحي أول المدة"),
    STOCKTAKE_SURPLUS("فائض جرد مخزني"),
    STOCKTAKE_SHORTAGE("عجز جرد مخزني"),
    FOUND_UNRECORDED_STOCK("العثور على مخزون غير مسجل"),
    DAMAGED_GOODS("بضاعة تالفة"),
    BROKEN_PACKAGING("تلف عبوة / كسر"),
    EXPIRED_GOODS("بضاعة منتهية الصلاحية"),
    QUALITY_REJECTION("استبعاد لعدم مطابقة الجودة"),
    CORRECTION_OTHER("تسوية إدارية أخرى");

    companion object {
        private const val PREFIX = "[REASON:"
        private const val SUFFIX = "]"

        fun fromCodeOrNull(code: String?): InventoryOperationReason? {
            if (code.isNullOrBlank()) return null
            return entries.firstOrNull { it.name == code }
        }

        /**
         * يبني نص `stock_movements.notes` بصيغة `[REASON:<CODE>]` متبوعاً بملاحظة المستخدم كما هي
         * (بعد إزالة الفراغات الطرفية فقط) دون إضافة أي تكلفة أو WAC.
         */
        fun formatStructuredNotes(reason: InventoryOperationReason, userNotes: String): String {
            val cleanUserNotes = userNotes.trim()
            return if (cleanUserNotes.isEmpty()) {
                "$PREFIX${reason.name}$SUFFIX"
            } else {
                "$PREFIX${reason.name}$SUFFIX $cleanUserNotes"
            }
        }

        /**
         * يستخرج [InventoryOperationReason] وملاحظة المستخدم النصية الأصلية من `stock_movements.notes`
         * دون إتلاف محتوى الملاحظة (بما في ذلك وجود أرقام أو نصوص حرة داخلها).
         */
        fun extractStructuredNotes(storedNotes: String): Pair<InventoryOperationReason?, String> {
            if (!storedNotes.startsWith(PREFIX)) {
                return null to storedNotes
            }
            val endIndex = storedNotes.indexOf(SUFFIX)
            if (endIndex <= PREFIX.length) {
                return null to storedNotes
            }
            val code = storedNotes.substring(PREFIX.length, endIndex)
            val parsedReason = fromCodeOrNull(code) ?: return null to storedNotes
            val remainder = storedNotes.substring(endIndex + SUFFIX.length)
            val userNotes = if (remainder.startsWith(" ")) remainder.substring(1) else remainder
            return parsedReason to userNotes
        }
    }
}

/**
 * أنواع التسويات المخزنية المدعومة في وحدة عمليات المخزون.
 */
enum class StockAdjustmentType(val movementType: StockMovementType) {
    ADJUSTMENT_IN(StockMovementType.ADJUSTMENT_IN),
    ADJUSTMENT_OUT(StockMovementType.ADJUSTMENT_OUT),
    DAMAGE_OUT(StockMovementType.DAMAGE_OUT),
    EXPIRY_OUT(StockMovementType.EXPIRY_OUT);

    val direction: StockDirection
        get() = movementType.direction

    val arabicTitle: String
        get() = movementType.arabicTitle
}

/**
 * سياسة تحديد التكلفة في تسوية الزيادة (`ADJUSTMENT_IN`) وفق القرار المحاسبي B3(ب):
 * - [AUTO_WAC]: عند `initialSnapshot.qty > 0 && initialSnapshot.wac > 0` (إلزامي، ويُرفض أي سعر يدوي).
 * - [EXPLICIT_OWNER_OR_MANAGER_COST]: عند `initialSnapshot.qty == 0` أو (`initialSnapshot.qty > 0 && initialSnapshot.wac == 0`)
 *   حيث يُمنع أمين المخزن ويُلزم المالك/المدير بإدخال تكلفة موجبة وتأكيدها صراحةً.
 */
enum class AdjustmentInboundCostMode {
    AUTO_WAC,
    EXPLICIT_OWNER_OR_MANAGER_COST
}

/**
 * سطر واحد في مستند الرصيد الافتتاحي (`OPENING_BALANCE`).
 * - وفق B1(أ): يجب أن تكون [inputUnitCostInSourceCurrency] أكبر من صفر صراحةً.
 */
data class OpeningBalanceLineInput(
    val productId: String,
    val inputUnitId: String,
    val inputQty: BigDecimal,
    val inputUnitCostInSourceCurrency: BigDecimal,
    val batchNumber: String? = null,
    val expiryDateEpochDay: Long? = null
)

/**
 * طلب ترحيل مستند رصيد افتتاحي (`OPENING_BALANCE`) ذري فوق Schema v3.
 * يدعم عدة أصناف وعدة دفعات للصنف الواحد ضمن نفس المستند الافتتاحي.
 */
data class PostOpeningBalanceRequest(
    val storeId: String,
    val warehouseId: String,
    val referenceId: String,
    val idempotencyKey: String,
    val sourceCurrency: Currency? = null,
    val reason: InventoryOperationReason = InventoryOperationReason.OPENING_INVENTORY,
    val userNotes: String = "",
    val movementTimestamp: Long = System.currentTimeMillis(),
    val lines: List<OpeningBalanceLineInput>
)

/**
 * سطر واحد في مستند التسوية المخزنية (`ADJUSTMENT_IN` / `ADJUSTMENT_OUT` / `DAMAGE_OUT` / `EXPIRY_OUT`).
 */
data class StockAdjustmentLineInput(
    val productId: String,
    val inputUnitId: String,
    val inputQty: BigDecimal,
    /**
     * يُمرّر حصراً في `ADJUSTMENT_IN` لحالتي `qty == 0` أو `qty > 0 && WAC == 0`
     * من قِبل مخوّل بـ [Permission.VIEW_PRODUCT_COST] مع [explicitCostConfirmed] = true.
     * يُرفض تمريره في وضع `AUTO_WAC` أو في حركات الصادر.
     */
    val explicitUnitCostInSourceCurrency: BigDecimal? = null,
    val explicitCostConfirmed: Boolean = false,
    val batchNumber: String? = null,
    val expiryDateEpochDay: Long? = null
)

/**
 * طلب ترحيل مستند تسوية مخزنية ذري فوق Schema v3.
 */
data class PostStockAdjustmentRequest(
    val storeId: String,
    val warehouseId: String,
    val adjustmentType: StockAdjustmentType,
    val reason: InventoryOperationReason,
    val referenceId: String,
    val idempotencyKey: String,
    val sourceCurrency: Currency? = null,
    val userNotes: String = "",
    val movementTimestamp: Long = System.currentTimeMillis(),
    val lines: List<StockAdjustmentLineInput>
)

/**
 * نتيجة ترحيل عملية مخزنية (رصيد افتتاحي أو تسوية) محمية بالصلاحيات (RBAC-Redacted).
 *
 * عقد إعادة الإرسال الحرفي (`Verbatim Retry`) فوق Schema v3:
 * 1. مضمون دائماً (قبل وبعد أي Backup/Restore): استرجاع كامل البيانات المحاسبية والتشغيلية
 *    (رأس الحركة، جميع السطور، `ledger_seq`، لقطات WAC والكميات، بيانات الدفعات، [reason] و[userNotes]،
 *    وتنقيح حقول التكلفة وفق صلاحية المستخدم الحالي المخزّن في قاعدة البيانات) مع الحفاظ الحتمي
 *    على ترتيب دفعات الصنف الواحد (`ledger_seq ASC`) دون إعادة حساب WAC أو إنشاء حركة جديدة.
 * 2. مضمون ضمن دورة حياة القاعدة الحية فقط: الحفاظ الحرفي على ترتيب الأسطر بين الأصناف المختلفة
 *    داخل نفس المستند عبر `ORDER BY rowid ASC`، وليس ضماناً أبدياً أمام عمليات إعادة بناء الجدول أو `VACUUM`.
 * 3. غير مضمون بعد دورة Backup/Restore فوق Schema v3: الحفاظ على الترتيب البيني الأصلي للأصناف
 *    المختلفة داخل المستند الواحد لغياب عمود `line_index` في Schema v3 وإعادة إدراج السطور مجمّعةً
 *    حسب `(warehouse_id, product_id, ledger_seq ASC)`.
 */
data class PostedStockOperationResult(
    val movement: PostedStockMovementSummary,
    val lines: List<PostedStockMovementLineSummary>,
    val reason: InventoryOperationReason?,
    val userNotes: String,
    val wasIdempotentReplay: Boolean,
    val costsIncluded: Boolean
)

/**
 * نتيجة فحص أهلية صنف في مستودع لتسجيل رصيد افتتاحي (`OPENING_BALANCE`).
 */
data class OpeningBalanceEligibility(
    val storeId: String,
    val warehouseId: String,
    val productId: String,
    val isEligible: Boolean,
    val hasExistingBalanceHistory: Boolean,
    val existingLedgerLineCount: Int,
    val existingBatchCount: Int,
    val reasonMessage: String? = null
)
