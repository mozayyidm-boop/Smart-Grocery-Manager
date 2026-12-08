package com.example.domain.inventory

import java.math.BigDecimal

/**
 * محرك التخصيص النقي لصرف الدفعات وفق FEFO (First-Expired-First-Out):
 * الأقرب انتهاءً للصلاحية يُصرف أولاً.
 *
 * القواعد المعتمدة (Phase 7.2 / U2):
 * 1. دالة نقية (Pure Function): بدون قاعدة بيانات، بدون ساعة نظام، بدون أي آثار جانبية.
 *    تاريخ اليوم يصل كمدخل مستقل [todayEpochDay] ولا يُقرأ من النظام.
 * 2. الدفعة المنتهية (expiryDateEpochDay < todayEpochDay) تُستبعد كلياً،
 *    ويوم الصلاحية نفسه يبقى صالحاً حتى نهايته.
 * 3. الدفعات ذات الكمية الصفرية أو السالبة تُستبعد.
 * 4. الترتيب كلي وحتمي: تاريخ الصلاحية تصاعدياً، ثم رقم الدفعة، ثم معرف الدفعة.
 * 5. التوزيع جشع (Greedy): كل دفعة تأخذ min(المتبقي فيها، الكمية المتبقية من الطلب).
 * 6. عند عدم كفاية المخزون الصالح لا يُنفَّذ أي تخصيص جزئي، وتُعاد [Result.Insufficient].
 * 7. الكمية المطلوبة الصفرية أو السالبة تُعاد [Result.InvalidQty].
 * 8. لا يحتوي أي منطق لتقييم التكلفة؛ [WacCalculator] يبقى المسؤول الحصري عن التكلفة.
 * 9. الكمية المطلوبة [requested] تُطبَّع بـ [WacCalculator.normalizeQty] (scale = 4, HALF_UP)
 *    كما هي سياسة النظام الحالية (0.00005 تصبح 0.0001، و0.00004 تصبح 0).
 *    أما رصيد الدفعة [Candidate.qtyRemaining] فلا يُقرَّب أبداً: يجب أن يطابق دقة النظام
 *    (4 خانات عشرية) تماماً. يُستخدم [WacCalculator.normalizeQty] للتحقق فقط: إن اختلفت
 *    القيمة الأصلية عن المطبَّعة (مقارنة compareTo) تُعاد [Result.InvalidBatchQuantityPrecision]
 *    دون استبدال القيمة بقيمة مقرّبة، ودون HALF_UP أو DOWN على رصيد الدفعة. القيم ذات
 *    scale أقل من 4 لكن بقيمة متطابقة (مثل "2.0" أو "3.500") مقبولة، ويُوحَّد scale فقط
 *    دون تغيير القيمة. يُنفَّذ التحقق على كل المرشحين (منتهية أو صفرية أو سالبة) قبل
 *    حساب أي إجمالي أو تخصيص، ولا يُسمح بأي تخصيص إن وُجدت دفعة غير مطابقة.
 * 10. معرّف الدفعة [Candidate.batchId] يجب أن يكون فريداً في كامل قائمة المرشحين.
 *    يُفحص التكرار على كل المرشحين قبل أي تصفية (منتهية أو صفرية أو سالبة تُحسب أيضاً).
 *    عند التكرار تُعاد [Result.DuplicateBatchId] ولا يُنشأ أي تخصيص، ولا تُدمج الدفعات
 *    ولا تُجمع كمياتها. المقارنة حرفية تامة: حساسة لحالة الأحرف وبلا قص مسافات.
 * 11. ترتيب [Candidate.batchNumber] نصي (lexicographic) وحساس لحالة الأحرف حسب
 *    String.compareTo المستخدمة حالياً في thenBy، وليس ترتيباً رقمياً:
 *    مثلاً "B-10" قبل "B-2"، و"B-2" قبل "b-1". لم يُغيَّر إلى ترتيب رقمي لعدم وجود سبب مثبت.
 *    لأن batchId فريد (البند 10) فالمفتاح (expiry, batchNumber, batchId) لا يتعارض أبداً،
 *    فالترتيب كلي ولا يعتمد على ترتيب المدخلات.
 * 12. ترتيب فحص المدخلات: الكمية المطلوبة غير الصالحة (InvalidQty) أولاً، ثم تكرار المعرّف
 *    (DuplicateBatchId)، ثم دقة أرصدة الدفعات (InvalidBatchQuantityPrecision)، ثم الصلاحية،
 *    ثم كفاية المخزون، ثم إنشاء التخصيص النهائي.
 * 13. الحقل expiryDateEpochDay من نوع Long غير قابل للقيمة الفارغة، فهذا المحرك لا يمثّل
 *    "دفعة بلا تاريخ صلاحية". انظر ملاحظة التوافق مع ProductBatch في تقرير U2.
 */
object FefoAllocator {

    /**
     * دفعة مرشحة للتخصيص: لقطة قراءة فقط من بيانات الدفعة،
     * بلا أي ارتباط بقاعدة البيانات أو بكيانات Room.
     */
    data class Candidate(
        val batchId: String,
        val batchNumber: String,
        val expiryDateEpochDay: Long,
        val qtyRemaining: BigDecimal
    )

    /** سطر تخصيص واحد: الكمية المأخوذة من دفعة محددة. */
    data class Allocation(
        val batchId: String,
        val batchNumber: String,
        val expiryDateEpochDay: Long,
        val qty: BigDecimal
    )

    /** نتيجة التخصيص. */
    sealed class Result {

        /** نجاح: قائمة التخصيصات مرتبة وفق FEFO، ومجموع كمياتها يساوي الكمية المطلوبة. */
        data class Allocated(val allocations: List<Allocation>) : Result()

        /** الكمية المطلوبة غير صالحة (صفر أو سالبة بعد التطبيع). */
        object InvalidQty : Result()

        /**
         * تكرر معرّف دفعة واحد على الأقل بين المرشحين (قبل أي تصفية).
         * [duplicateBatchIds] المعرفات المكررة، فريدة ومرتبة تصاعدياً حرفياً.
         * لا دمج ولا تخصيص.
         */
        data class DuplicateBatchId(val duplicateBatchIds: List<String>) : Result()

        /**
         * رصيد دفعة واحدة على الأقل بدقة تتجاوز 4 خانات عشرية (قيمته الأصلية تختلف عن
         * [WacCalculator.normalizeQty] لها). [invalidBatchIds] معرفات هذه الدفعات،
         * فريدة ومرتبة تصاعدياً حرفياً. لا تقريب صامت ولا تخصيص.
         */
        data class InvalidBatchQuantityPrecision(val invalidBatchIds: List<String>) : Result()

        /** المخزون الصالح غير كافٍ؛ لا يُعاد أي تخصيص جزئي. */
        data class Insufficient(
            val available: BigDecimal,
            val requested: BigDecimal
        ) : Result()
    }

    /**
     * يوزّع [requested] على [candidates] وفق FEFO.
     *
     * @param requested الكمية المطلوبة بالوحدة الأساسية.
     * @param candidates الدفعات المرشحة، بأي ترتيب، وقد تشمل دفعات منتهية أو فارغة.
     * @param todayEpochDay تاريخ اليوم كـ epoch day؛ مدخل مستقل ولا يُقرأ من ساعة النظام.
     */
    fun allocate(
        requested: BigDecimal,
        candidates: List<Candidate>,
        todayEpochDay: Long
    ): Result {
        val normalizedRequested = WacCalculator.normalizeQty(requested)
        if (normalizedRequested <= BigDecimal.ZERO) return Result.InvalidQty

        val seen = HashSet<String>()
        val duplicates = sortedSetOf<String>()
        for (candidate in candidates) {
            if (!seen.add(candidate.batchId)) duplicates.add(candidate.batchId)
        }
        if (duplicates.isNotEmpty()) return Result.DuplicateBatchId(duplicates.toList())

        // تحقق الدقة على كل المرشحين قبل أي تصفية أو إجمالي: لا تقريب، ولا استبدال للقيمة الأصلية.
        val invalidPrecision = sortedSetOf<String>()
        for (candidate in candidates) {
            if (candidate.qtyRemaining.compareTo(WacCalculator.normalizeQty(candidate.qtyRemaining)) != 0) {
                invalidPrecision.add(candidate.batchId)
            }
        }
        if (invalidPrecision.isNotEmpty()) {
            return Result.InvalidBatchQuantityPrecision(invalidPrecision.toList())
        }

        val valid = candidates
            .filter { it.expiryDateEpochDay >= todayEpochDay }
            // القيمة هنا مطابقة للدقة المعتمدة (تم التحقق أعلاه)؛ توحيد scale فقط دون تغيير القيمة.
            .map { it.copy(qtyRemaining = WacCalculator.normalizeQty(it.qtyRemaining)) }
            .filter { it.qtyRemaining > BigDecimal.ZERO }
            .sortedWith(
                compareBy<Candidate> { it.expiryDateEpochDay }
                    .thenBy { it.batchNumber }
                    .thenBy { it.batchId }
            )

        val available = valid.fold(BigDecimal.ZERO) { acc, candidate -> acc.add(candidate.qtyRemaining) }
        if (available < normalizedRequested) {
            return Result.Insufficient(
                available = WacCalculator.normalizeQty(available),
                requested = normalizedRequested
            )
        }

        val allocations = ArrayList<Allocation>(valid.size)
        var need = normalizedRequested
        for (candidate in valid) {
            if (need <= BigDecimal.ZERO) break
            val take = minOf(candidate.qtyRemaining, need)
            allocations.add(
                Allocation(
                    batchId = candidate.batchId,
                    batchNumber = candidate.batchNumber,
                    expiryDateEpochDay = candidate.expiryDateEpochDay,
                    qty = take
                )
            )
            need = need.subtract(take)
        }
        return Result.Allocated(allocations)
    }
}
