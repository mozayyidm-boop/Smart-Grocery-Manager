package com.example

import com.example.domain.inventory.FefoAllocator
import com.example.domain.inventory.FefoAllocator.Allocation
import com.example.domain.inventory.FefoAllocator.Candidate
import com.example.domain.inventory.FefoAllocator.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/**
 * اختبارات الوحدة لمحرك [FefoAllocator] (Phase 7.2 / U2).
 *
 * المحرك دالة نقية، لذلك هذه الاختبارات لا تحتاج Room ولا Android ولا Robolectric
 * ولا ساعة النظام؛ تاريخ اليوم يمرَّر كمدخل مستقل في كل اختبار.
 */
class FefoAllocatorTest {

    private val today: Long = 20_000L

    private fun candidate(batchId: String, batchNumber: String, expiry: Long, qty: String) =
        Candidate(batchId, batchNumber, expiry, BigDecimal(qty))

    private fun allocated(result: Result): Result.Allocated {
        assertTrue("expected Allocated but was $result", result is Result.Allocated)
        return result as Result.Allocated
    }

    private fun assertQty(expected: String, actual: BigDecimal) {
        assertEquals("value mismatch: expected $expected but was $actual", 0, BigDecimal(expected).compareTo(actual))
        assertEquals("qty must be normalized to scale 4", 4, actual.scale())
    }

    private fun assertAllocation(allocation: Allocation, batchId: String, qty: String) {
        assertEquals(batchId, allocation.batchId)
        assertQty(qty, allocation.qty)
    }

    @Test
    fun singleBatch_partialTake() {
        val result = FefoAllocator.allocate(
            requested = BigDecimal("4"),
            candidates = listOf(candidate("b1", "B-1", today + 10, "10")),
            todayEpochDay = today
        )
        val allocations = allocated(result).allocations
        assertEquals(1, allocations.size)
        assertAllocation(allocations[0], "b1", "4.0000")
    }

    @Test
    fun multipleBatches_fefoOrder_5_7_3_for_15() {
        // المدخلات مرتبة عكسياً عمداً: الترتيب يجب أن يكون بأقرب صلاحية.
        val candidates = listOf(
            candidate("b3", "B-3", today + 200, "3"),
            candidate("b1", "B-1", today + 100, "5"),
            candidate("b2", "B-2", today + 50, "7")
        )
        val result = FefoAllocator.allocate(BigDecimal("15"), candidates, today)
        val allocations = allocated(result).allocations
        assertEquals(3, allocations.size)
        assertAllocation(allocations[0], "b2", "7.0000")
        assertAllocation(allocations[1], "b1", "5.0000")
        assertAllocation(allocations[2], "b3", "3.0000")
    }

    @Test
    fun equalExpiry_tieBreakByBatchNumberThenBatchId() {
        val candidates = listOf(
            candidate("id-2", "B-2", today + 10, "5"),
            candidate("id-9", "B-1", today + 10, "5"),
            candidate("id-1", "B-1", today + 10, "5")
        )
        val result = FefoAllocator.allocate(BigDecimal("12"), candidates, today)
        val allocations = allocated(result).allocations
        assertEquals(3, allocations.size)
        // نفس الصلاحية: رقم الدفعة أولاً، ثم معرف الدفعة عند تساوي الرقم.
        assertAllocation(allocations[0], "id-1", "5.0000")
        assertAllocation(allocations[1], "id-9", "5.0000")
        assertAllocation(allocations[2], "id-2", "2.0000")
    }

    @Test
    fun requestBiggerThanFirstBatch_spillsToNextBatch() {
        val candidates = listOf(
            candidate("b1", "B-1", today + 5, "2"),
            candidate("b2", "B-2", today + 9, "10")
        )
        val result = FefoAllocator.allocate(BigDecimal("8"), candidates, today)
        val allocations = allocated(result).allocations
        assertEquals(2, allocations.size)
        assertAllocation(allocations[0], "b1", "2.0000")
        assertAllocation(allocations[1], "b2", "6.0000")
    }

    @Test
    fun requestExactlyEqualsTotal_succeeds() {
        val candidates = listOf(
            candidate("b1", "B-1", today + 50, "7"),
            candidate("b2", "B-2", today + 100, "5"),
            candidate("b3", "B-3", today + 200, "3")
        )
        val result = FefoAllocator.allocate(BigDecimal("15"), candidates, today)
        val allocations = allocated(result).allocations
        assertEquals(3, allocations.size)
        assertAllocation(allocations[0], "b1", "7.0000")
        assertAllocation(allocations[1], "b2", "5.0000")
        assertAllocation(allocations[2], "b3", "3.0000")
    }

    @Test
    fun insufficientStock_returnsInsufficientWithoutPartialAllocation() {
        val candidates = listOf(
            candidate("b1", "B-1", today + 50, "7"),
            candidate("b2", "B-2", today + 100, "5"),
            candidate("b3", "B-3", today + 200, "3")
        )
        val result = FefoAllocator.allocate(BigDecimal("16"), candidates, today)
        assertTrue("expected Insufficient but was $result", result is Result.Insufficient)
        val insufficient = result as Result.Insufficient
        assertQty("15.0000", insufficient.available)
        assertQty("16.0000", insufficient.requested)
    }

    @Test
    fun expiredBatches_areSkippedAndNotCountedAsAvailable() {
        val candidates = listOf(
            candidate("expired", "B-0", today - 30, "100"),
            candidate("valid", "B-1", today + 10, "4")
        )
        val ok = FefoAllocator.allocate(BigDecimal("4"), candidates, today)
        val allocations = allocated(ok).allocations
        assertEquals(1, allocations.size)
        assertAllocation(allocations[0], "valid", "4.0000")

        val notEnough = FefoAllocator.allocate(BigDecimal("5"), candidates, today)
        assertTrue(notEnough is Result.Insufficient)
        assertQty("4.0000", (notEnough as Result.Insufficient).available)
    }

    @Test
    fun expiryDayItself_isValid_yesterdayIsNot() {
        val candidates = listOf(
            candidate("yesterday", "B-0", today - 1, "50"),
            candidate("todayBatch", "B-1", today, "6")
        )
        val result = FefoAllocator.allocate(BigDecimal("6"), candidates, today)
        val allocations = allocated(result).allocations
        assertEquals(1, allocations.size)
        assertAllocation(allocations[0], "todayBatch", "6.0000")
    }

    @Test
    fun zeroOrNegativeRequest_returnsInvalidQty() {
        val candidates = listOf(candidate("b1", "B-1", today + 10, "10"))
        assertTrue(FefoAllocator.allocate(BigDecimal.ZERO, candidates, today) is Result.InvalidQty)
        assertTrue(FefoAllocator.allocate(BigDecimal("-5"), candidates, today) is Result.InvalidQty)
        // كمية موجبة أصغر من دقة التطبيع تتحول إلى صفر وتُرفض.
        assertTrue(FefoAllocator.allocate(BigDecimal("0.00001"), candidates, today) is Result.InvalidQty)
    }

    @Test
    fun zeroAndNegativeQtyBatches_areIgnored() {
        val candidates = listOf(
            candidate("empty", "B-0", today + 1, "0"),
            candidate("negative", "B-00", today + 2, "-3"),
            candidate("valid", "B-1", today + 10, "5")
        )
        val result = FefoAllocator.allocate(BigDecimal("5"), candidates, today)
        val allocations = allocated(result).allocations
        assertEquals(1, allocations.size)
        assertAllocation(allocations[0], "valid", "5.0000")
    }

    @Test
    fun shuffledInput_givesIdenticalOutput() {
        val base = listOf(
            candidate("b1", "B-1", today + 100, "5"),
            candidate("b2", "B-2", today + 50, "7"),
            candidate("b3", "B-3", today + 200, "3")
        )
        val shuffled = listOf(base[2], base[0], base[1])
        val first = allocated(FefoAllocator.allocate(BigDecimal("15"), base, today)).allocations
        val second = allocated(FefoAllocator.allocate(BigDecimal("15"), shuffled, today)).allocations
        assertEquals(first, second)
    }

    @Test
    fun repeatCall_givesIdenticalResults_andDoesNotMutateInput() {
        val candidates = listOf(
            candidate("b1", "B-1", today + 100, "5"),
            candidate("b2", "B-2", today + 50, "7")
        )
        val snapshot = candidates.toList()
        val first = FefoAllocator.allocate(BigDecimal("9"), candidates, today)
        val second = FefoAllocator.allocate(BigDecimal("9"), candidates, today)
        assertEquals(first, second)
        assertEquals("input candidates must not be mutated", snapshot, candidates)
    }

    @Test
    fun decimalScale_normalizedToFour_andCompareToSemantics() {
        // "2.0" و"2.00" متساويتان قيمةً رغم اختلاف scale؛ المقارنة بـ compareTo.
        val candidates = listOf(
            candidate("b1", "B-1", today + 10, "2.0"),
            candidate("b2", "B-2", today + 20, "3.500")
        )
        val result = FefoAllocator.allocate(BigDecimal("2.00"), candidates, today)
        val allocations = allocated(result).allocations
        assertEquals(1, allocations.size)
        assertAllocation(allocations[0], "b1", "2.0000")
    }

    @Test
    fun fractionalQuantities_fourthDecimalPrecision() {
        val candidates = listOf(
            candidate("b1", "B-1", today + 10, "0.3333"),
            candidate("b2", "B-2", today + 20, "0.3333"),
            candidate("b3", "B-3", today + 30, "0.3333")
        )
        val result = FefoAllocator.allocate(BigDecimal("0.9999"), candidates, today)
        val allocations = allocated(result).allocations
        assertEquals(3, allocations.size)
        assertAllocation(allocations[0], "b1", "0.3333")
        assertAllocation(allocations[1], "b2", "0.3333")
        assertAllocation(allocations[2], "b3", "0.3333")

        val tiny = FefoAllocator.allocate(BigDecimal("0.0001"), candidates, today)
        val tinyAllocations = allocated(tiny).allocations
        assertEquals(1, tinyAllocations.size)
        assertAllocation(tinyAllocations[0], "b1", "0.0001")
    }

    // ---------- U2 remediation: معرفات مكررة ----------

    private fun assertDuplicate(result: Result, vararg ids: String) {
        assertTrue("expected DuplicateBatchId but was $result", result is Result.DuplicateBatchId)
        assertEquals(ids.toList(), (result as Result.DuplicateBatchId).duplicateBatchIds)
    }

    @Test
    fun duplicateBatchId_equalQuantities_returnsDuplicateError() {
        val candidates = listOf(
            candidate("dup", "B-1", today + 10, "5"),
            candidate("dup", "B-1", today + 10, "5"),
            candidate("ok", "B-2", today + 20, "5")
        )
        assertDuplicate(FefoAllocator.allocate(BigDecimal("3"), candidates, today), "dup")
    }

    @Test
    fun duplicateBatchId_differentQuantities_noMergeNoSum() {
        val candidates = listOf(
            candidate("dup", "B-1", today + 10, "2"),
            candidate("dup", "B-2", today + 15, "9"),
            candidate("ok", "B-3", today + 20, "50")
        )
        // لو دُمجت أو جُمعت الكميات (2+9=11) لنجح طلب 10 أو 11؛ يجب أن يفشل بخطأ التكرار.
        assertDuplicate(FefoAllocator.allocate(BigDecimal("10"), candidates, today), "dup")
        assertDuplicate(FefoAllocator.allocate(BigDecimal("11"), candidates, today), "dup")
        assertDuplicate(FefoAllocator.allocate(BigDecimal("1"), candidates, today), "dup")
    }

    @Test
    fun duplicateBatchId_oneCopyExpired_stillDuplicateError() {
        val candidates = listOf(
            candidate("dup", "B-1", today - 5, "5"),
            candidate("dup", "B-1", today + 10, "5"),
            candidate("ok", "B-2", today + 20, "5")
        )
        assertDuplicate(FefoAllocator.allocate(BigDecimal("3"), candidates, today), "dup")
    }

    @Test
    fun duplicateBatchId_oneCopyZeroQty_stillDuplicateError() {
        val candidates = listOf(
            candidate("dup", "B-1", today + 10, "0"),
            candidate("dup", "B-1", today + 10, "5"),
            candidate("ok", "B-2", today + 20, "5")
        )
        assertDuplicate(FefoAllocator.allocate(BigDecimal("3"), candidates, today), "dup")
    }

    @Test
    fun duplicateBatchId_bothCopiesUnusable_stillDuplicateError() {
        val candidates = listOf(
            candidate("dup", "B-1", today - 5, "5"),
            candidate("dup", "B-2", today + 10, "-1"),
            candidate("ok", "B-3", today + 20, "5")
        )
        assertDuplicate(FefoAllocator.allocate(BigDecimal("3"), candidates, today), "dup")
    }

    @Test
    fun duplicateBatchId_multipleDuplicates_reportedSortedAndDistinct_orderIndependent() {
        val a = listOf(
            candidate("z", "B-1", today + 10, "5"),
            candidate("a", "B-2", today + 11, "5"),
            candidate("z", "B-3", today + 12, "5"),
            candidate("a", "B-4", today + 13, "5"),
            candidate("z", "B-5", today + 14, "5")
        )
        val b = a.reversed()
        assertDuplicate(FefoAllocator.allocate(BigDecimal("1"), a, today), "a", "z")
        assertDuplicate(FefoAllocator.allocate(BigDecimal("1"), b, today), "a", "z")
    }

    @Test
    fun duplicateBatchId_comparisonIsExactCaseSensitive() {
        val candidates = listOf(
            candidate("Id", "B-1", today + 10, "5"),
            candidate("id", "B-2", today + 11, "5"),
            candidate("id ", "B-3", today + 12, "5")
        )
        val result = FefoAllocator.allocate(BigDecimal("12"), candidates, today)
        assertEquals(3, allocated(result).allocations.size)
    }

    @Test
    fun invalidRequestedQty_isCheckedBeforeDuplicateBatchId() {
        val candidates = listOf(
            candidate("dup", "B-1", today + 10, "5"),
            candidate("dup", "B-1", today + 10, "5")
        )
        assertTrue(FefoAllocator.allocate(BigDecimal.ZERO, candidates, today) is Result.InvalidQty)
    }

    @Test
    fun duplicateBatchId_withInsufficientStock_returnsDuplicateNotInsufficient() {
        val candidates = listOf(
            candidate("dup", "B-1", today + 10, "1"),
            candidate("dup", "B-2", today + 10, "1")
        )
        assertDuplicate(FefoAllocator.allocate(BigDecimal("100"), candidates, today), "dup")
    }

    // ---------- U2 remediation: ترتيب batchNumber النصي ----------

    @Test
    fun batchNumberOrdering_isLexicographicAndCaseSensitive_notNumeric() {
        val candidates = listOf(
            candidate("i1", "B-2", today + 10, "1"),
            candidate("i2", "B-10", today + 10, "1"),
            candidate("i3", "b-1", today + 10, "1"),
            candidate("i4", "B-1", today + 10, "1")
        )
        val allocations = allocated(FefoAllocator.allocate(BigDecimal("4"), candidates, today)).allocations
        // String.compareTo: "B-1" < "B-10" < "B-2" < "b-1" (الحرف الكبير قبل الصغير).
        assertEquals(listOf("i4", "i2", "i1", "i3"), allocations.map { it.batchId })
    }

    @Test
    fun fullTieKey_sameExpiryAndBatchNumber_resolvedByBatchId_orderIndependent() {
        val a = listOf(
            candidate("id-b", "B-1", today + 10, "1"),
            candidate("id-a", "B-1", today + 10, "1"),
            candidate("id-c", "B-1", today + 10, "1")
        )
        val first = allocated(FefoAllocator.allocate(BigDecimal("3"), a, today)).allocations
        val second = allocated(FefoAllocator.allocate(BigDecimal("3"), a.reversed(), today)).allocations
        assertEquals(listOf("id-a", "id-b", "id-c"), first.map { it.batchId })
        assertEquals(first, second)
    }

    // ---------- U2 remediation: حدود التقريب (HALF_UP، scale 4، سياسة WacCalculator) ----------

    @Test
    fun rounding_requested_000005_roundsUpToOneTenThousandth() {
        val candidates = listOf(candidate("b1", "B-1", today + 10, "1"))
        val result = FefoAllocator.allocate(BigDecimal("0.00005"), candidates, today)
        val allocations = allocated(result).allocations
        assertEquals(1, allocations.size)
        assertAllocation(allocations[0], "b1", "0.0001")
    }

    @Test
    fun rounding_requested_000004_and_000049_belowHalfUp() {
        val candidates = listOf(candidate("b1", "B-1", today + 10, "1"))
        assertTrue(FefoAllocator.allocate(BigDecimal("0.00004"), candidates, today) is Result.InvalidQty)
        assertTrue(FefoAllocator.allocate(BigDecimal("0.000049"), candidates, today) is Result.InvalidQty)
        val atBoundary = allocated(FefoAllocator.allocate(BigDecimal("0.00014"), candidates, today)).allocations
        assertAllocation(atBoundary[0], "b1", "0.0001")
        val upper = allocated(FefoAllocator.allocate(BigDecimal("0.00015"), candidates, today)).allocations
        assertAllocation(upper[0], "b1", "0.0002")
    }

    @Test
    fun rounding_negativeRequestAtBoundary_isInvalidQty() {
        val candidates = listOf(candidate("b1", "B-1", today + 10, "1"))
        assertTrue(FefoAllocator.allocate(BigDecimal("-0.00005"), candidates, today) is Result.InvalidQty)
        assertTrue(FefoAllocator.allocate(BigDecimal("-0.00001"), candidates, today) is Result.InvalidQty)
    }

    @Test
    fun validBatchQty_00001_isAllocatedAndZeroBatchNotCounted() {
        val candidates = listOf(
            candidate("tinyValid", "B-1", today + 10, "0.0001"),
            candidate("zeroBatch", "B-2", today + 11, "0.0000")
        )
        val result = FefoAllocator.allocate(BigDecimal("0.0001"), candidates, today)
        val allocations = allocated(result).allocations
        assertEquals(1, allocations.size)
        assertAllocation(allocations[0], "tinyValid", "0.0001")
        // الدفعة الصفرية 0.0000 صالحة الدقة لكنها تُستبعد ولا تُحسب ضمن المتاح.
        val notEnough = FefoAllocator.allocate(BigDecimal("0.0002"), candidates, today)
        assertTrue(notEnough is Result.Insufficient)
        assertQty("0.0001", (notEnough as Result.Insufficient).available)
        assertQty("0.0002", notEnough.requested)
    }

    @Test
    fun rounding_matchesWacCalculatorNormalizeQty_forBoundaryValues() {
        val values = listOf(
            "0.00004", "0.00005", "0.00006", "0.00014", "0.00015",
            "0.99995", "0.99994", "1.00005", "2.5", "3.33335"
        )
        for (v in values) {
            val expected = com.example.domain.inventory.WacCalculator.normalizeQty(BigDecimal(v))
            val candidates = listOf(candidate("b1", "B-1", today + 10, "1000"))
            val result = FefoAllocator.allocate(BigDecimal(v), candidates, today)
            if (expected.signum() <= 0) {
                assertTrue("value $v should be InvalidQty", result is Result.InvalidQty)
            } else {
                val allocations = allocated(result).allocations
                assertEquals(1, allocations.size)
                assertEquals("allocation for $v must equal normalizeQty", 0, expected.compareTo(allocations[0].qty))
                assertEquals(4, allocations[0].qty.scale())
            }
        }
    }

    @Test
    fun sumOfValidFourDecimalBatches_matchesExactRequestAndTotal() {
        val candidates = listOf(
            candidate("b1", "B-1", today + 10, "0.3333"),
            candidate("b2", "B-2", today + 20, "0.3333"),
            candidate("b3", "B-3", today + 30, "0.3333")
        )
        // ثلاث دفعات صالحة بدقة 4 خانات عشرية (0.3333 × 3 = 0.9999).
        val result = FefoAllocator.allocate(BigDecimal("0.9999"), candidates, today)
        val allocations = allocated(result).allocations
        assertEquals(3, allocations.size)
        assertAllocation(allocations[0], "b1", "0.3333")
        assertAllocation(allocations[1], "b2", "0.3333")
        assertAllocation(allocations[2], "b3", "0.3333")
        val totalAllocated = allocations.fold(BigDecimal.ZERO) { acc, a -> acc.add(a.qty) }
        assertQty("0.9999", totalAllocated)
        val tooMuch = FefoAllocator.allocate(BigDecimal("1.0000"), candidates, today)
        assertTrue(tooMuch is Result.Insufficient)
        assertQty("0.9999", (tooMuch as Result.Insufficient).available)
        assertQty("1.0000", tooMuch.requested)
    }

    // ---------- U2 final precision fix: دقة رصيد الدفعة (4 خانات، بلا تقريب صامت) ----------

    private fun assertPrecisionError(result: Result, vararg ids: String) {
        assertTrue("expected InvalidBatchQuantityPrecision but was $result", result is Result.InvalidBatchQuantityPrecision)
        assertEquals(ids.toList(), (result as Result.InvalidBatchQuantityPrecision).invalidBatchIds)
    }

    @Test
    fun precision_batchQty_100000_isAccepted() {
        val candidates = listOf(candidate("b1", "B-1", today + 10, "10.0000"))
        val allocations = allocated(FefoAllocator.allocate(BigDecimal("10"), candidates, today)).allocations
        assertEquals(1, allocations.size)
        assertAllocation(allocations[0], "b1", "10.0000")
    }

    @Test
    fun precision_batchQty_03334_isAccepted() {
        val candidates = listOf(candidate("b1", "B-1", today + 10, "0.3334"))
        val allocations = allocated(FefoAllocator.allocate(BigDecimal("0.3334"), candidates, today)).allocations
        assertEquals(1, allocations.size)
        assertAllocation(allocations[0], "b1", "0.3334")
    }

    @Test
    fun precision_batchQty_00001_isAccepted() {
        val candidates = listOf(candidate("b1", "B-1", today + 10, "0.0001"))
        val allocations = allocated(FefoAllocator.allocate(BigDecimal("0.0001"), candidates, today)).allocations
        assertEquals(1, allocations.size)
        assertAllocation(allocations[0], "b1", "0.0001")
    }

    @Test
    fun precision_batchQty_000005_isRejected() {
        val candidates = listOf(candidate("b1", "B-1", today + 10, "0.00005"))
        assertPrecisionError(FefoAllocator.allocate(BigDecimal("0.0001"), candidates, today), "b1")
    }

    @Test
    fun precision_batchQty_033335_isRejected() {
        val candidates = listOf(candidate("b1", "B-1", today + 10, "0.33335"))
        assertPrecisionError(FefoAllocator.allocate(BigDecimal("0.3334"), candidates, today), "b1")
    }

    @Test
    fun precision_expiredBatchWithBadPrecision_isStillRejected() {
        val candidates = listOf(
            candidate("good", "B-1", today + 10, "5"),
            candidate("expiredBad", "B-2", today - 1, "1.00001")
        )
        assertPrecisionError(FefoAllocator.allocate(BigDecimal("1"), candidates, today), "expiredBad")
    }

    @Test
    fun precision_batchThatNormalizesToZero_isStillRejected() {
        val candidates = listOf(
            candidate("good", "B-1", today + 10, "5"),
            candidate("zeroAfterNormalize", "B-2", today + 20, "0.00004")
        )
        assertPrecisionError(FefoAllocator.allocate(BigDecimal("1"), candidates, today), "zeroAfterNormalize")
    }

    @Test
    fun precision_negativeBatchWithBadPrecision_isStillRejected() {
        val candidates = listOf(
            candidate("good", "B-1", today + 10, "5"),
            candidate("negBad", "B-2", today + 20, "-0.00005")
        )
        assertPrecisionError(FefoAllocator.allocate(BigDecimal("1"), candidates, today), "negBad")
    }

    @Test
    fun precision_invalidBatch_producesNoAllocationEvenWhenStockIsAmple() {
        val candidates = listOf(
            candidate("good1", "B-1", today + 10, "100"),
            candidate("good2", "B-2", today + 20, "100"),
            candidate("bad", "B-3", today + 30, "0.33335")
        )
        val result = FefoAllocator.allocate(BigDecimal("1"), candidates, today)
        assertTrue(result !is Result.Allocated)
        assertPrecisionError(result, "bad")
    }

    @Test
    fun precision_multipleInvalidIds_reportedSortedAndDistinct_orderIndependent() {
        val candidates = listOf(
            candidate("z", "B-1", today + 10, "0.00005"),
            candidate("ok", "B-2", today + 10, "1"),
            candidate("a", "B-3", today + 10, "0.33335")
        )
        assertPrecisionError(FefoAllocator.allocate(BigDecimal("1"), candidates, today), "a", "z")
        assertPrecisionError(FefoAllocator.allocate(BigDecimal("1"), candidates.reversed(), today), "a", "z")
    }

    @Test
    fun precision_scaleBelowFourWithSameValue_isAccepted_andValueIsNotChanged() {
        val candidates = listOf(
            candidate("b1", "B-1", today + 10, "2.0"),
            candidate("b2", "B-2", today + 20, "3.500")
        )
        val allocations = allocated(FefoAllocator.allocate(BigDecimal("5.5"), candidates, today)).allocations
        assertEquals(2, allocations.size)
        assertAllocation(allocations[0], "b1", "2.0000")
        assertAllocation(allocations[1], "b2", "3.5000")
    }

    @Test
    fun precision_isCheckedBeforeInsufficientStockAndTotals() {
        // لو جُمعت القيم قبل التحقق لظهر Insufficient؛ المطلوب خطأ الدقة أولاً.
        val candidates = listOf(
            candidate("b1", "B-1", today + 10, "0.00005"),
            candidate("b2", "B-2", today + 20, "0.00005")
        )
        assertPrecisionError(FefoAllocator.allocate(BigDecimal("100"), candidates, today), "b1", "b2")
    }

    @Test
    fun precision_isCheckedBeforeExpiryFiltering() {
        val candidates = listOf(
            candidate("expired1", "B-1", today - 5, "0.33335"),
            candidate("good", "B-2", today + 10, "1")
        )
        assertPrecisionError(FefoAllocator.allocate(BigDecimal("1"), candidates, today), "expired1")
    }

    @Test
    fun checkOrder_invalidQty_thenDuplicate_thenPrecision() {
        val dupAndBadPrecision = listOf(
            candidate("dup", "B-1", today + 10, "0.33335"),
            candidate("dup", "B-2", today + 10, "1")
        )
        // InvalidQty قبل كل شيء.
        assertTrue(FefoAllocator.allocate(BigDecimal.ZERO, dupAndBadPrecision, today) is Result.InvalidQty)
        // DuplicateBatchId قبل خطأ الدقة.
        assertDuplicate(FefoAllocator.allocate(BigDecimal("1"), dupAndBadPrecision, today), "dup")
        // بعد إزالة التكرار يظهر خطأ الدقة.
        val unique = listOf(
            candidate("a", "B-1", today + 10, "0.33335"),
            candidate("b", "B-2", today + 10, "1")
        )
        assertPrecisionError(FefoAllocator.allocate(BigDecimal("1"), unique, today), "a")
    }
}
