package com.example.domain.inventory

import com.example.domain.model.StockDirection
import com.example.domain.model.StockMovementLine
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * محرك تقييم المخزون بالمتوسط المرجح المتحرك (Moving Weighted Average Cost - WAC)
 * وفق المعادلات المعتمدة في Phase 7.0-C و Phase 7.0-D:
 *
 * 1. الكميات بالوحدة الأساسية: scale = 4, RoundingMode.HALF_UP.
 * 2. القيمة الدفترية الإجمالية وتكلفة السطر بالعملة الأساسية: scale = 2, RoundingMode.HALF_UP.
 * 3. متوسط تكلفة الوحدة (WAC): scale = 6, RoundingMode.HALF_UP.
 * 4. منع المخزون السالب منعاً مطلقاً (Q_after >= 0.0000 دائماً).
 * 5. حتمية إعادة البناء (Deterministic Rebuild):
 *    - عند IN:
 *        Q_after = Q_before + delta
 *        V_after = V_before + lineTotalCost
 *        WAC_after = V_after / Q_after (scale 6, HALF_UP)
 *    - عند OUT مع بقاء رصيد (Q_after > 0):
 *        lineTotalCost = min((delta * WAC_before).setScale(2, HALF_UP), V_before)
 *        Q_after = Q_before - delta
 *        V_after = V_before - lineTotalCost
 *        WAC_after = V_after / Q_after (scale 6, HALF_UP)
 *    - عند OUT مع تصفير كامل للرصيد (Q_after == 0):
 *        lineTotalCost = V_before (امتصاص أي فرق تقريب نهائي لمنع بقاء قيمة دفترية مع كمية صفر)
 *        V_after = 0.00
 *        WAC_after = 0.000000
 */
object WacCalculator {

    const val QTY_SCALE = 4
    const val VALUE_SCALE = 2
    const val WAC_SCALE = 6
    const val RATE_SCALE = 6

    val ROUNDING_MODE: RoundingMode = RoundingMode.HALF_UP
    private val HIGH_PRECISION_MC = MathContext(24, ROUNDING_MODE)

    val ZERO_QTY: BigDecimal = BigDecimal.ZERO.setScale(QTY_SCALE, ROUNDING_MODE)
    val ZERO_VALUE: BigDecimal = BigDecimal.ZERO.setScale(VALUE_SCALE, ROUNDING_MODE)
    val ZERO_WAC: BigDecimal = BigDecimal.ZERO.setScale(WAC_SCALE, ROUNDING_MODE)
    val ONE_RATE: BigDecimal = BigDecimal.ONE.setScale(RATE_SCALE, ROUNDING_MODE)

    data class BalanceSnapshot(
        val qty: BigDecimal = ZERO_QTY,
        val totalValue: BigDecimal = ZERO_VALUE,
        val wac: BigDecimal = ZERO_WAC
    ) {
        fun normalized(): BalanceSnapshot = BalanceSnapshot(
            qty = normalizeQty(qty),
            totalValue = normalizeValue(totalValue),
            wac = normalizeWac(wac)
        )
    }

    data class WacStepResult(
        val direction: StockDirection,
        val baseQtyDelta: BigDecimal,
        val unitCostBase: BigDecimal,
        val lineTotalCostBase: BigDecimal,
        val before: BalanceSnapshot,
        val after: BalanceSnapshot
    )

    fun normalizeQty(value: BigDecimal): BigDecimal = value.setScale(QTY_SCALE, ROUNDING_MODE)

    fun normalizeValue(value: BigDecimal): BigDecimal = value.setScale(VALUE_SCALE, ROUNDING_MODE)

    fun normalizeWac(value: BigDecimal): BigDecimal = value.setScale(WAC_SCALE, ROUNDING_MODE)

    fun normalizeRate(value: BigDecimal): BigDecimal = value.setScale(RATE_SCALE, ROUNDING_MODE)

    fun convertInputToBaseQty(inputQty: BigDecimal, factorToBase: BigDecimal): BigDecimal {
        require(inputQty > BigDecimal.ZERO) { "الكمية المدخلة يجب أن تكون أكبر من صفر." }
        require(factorToBase > BigDecimal.ZERO) { "معامل التحويل إلى الوحدة الأساسية يجب أن يكون أكبر من صفر." }
        return inputQty.multiply(factorToBase, HIGH_PRECISION_MC).setScale(QTY_SCALE, ROUNDING_MODE)
    }

    /**
     * احتساب حركة وارد (IN): تزيد الكمية والقيمة الدفترية وتعيد حساب المتوسط المرجح المتحرك.
     */
    fun applyInbound(
        current: BalanceSnapshot,
        baseQtyIn: BigDecimal,
        lineTotalCostBase: BigDecimal
    ): WacStepResult {
        val before = current.normalized()
        val qtyIn = normalizeQty(baseQtyIn)
        val totalCostIn = normalizeValue(lineTotalCostBase)

        require(qtyIn > BigDecimal.ZERO) { "كمية الوارد يجب أن تكون أكبر من صفر." }
        require(totalCostIn >= BigDecimal.ZERO) { "تكلفة الوارد لا يمكن أن تكون سالبة." }
        require(before.qty >= BigDecimal.ZERO && before.totalValue >= BigDecimal.ZERO) {
            "رصيد المخزون الحالي غير صالح (قيم سالبة)."
        }

        val unitCostApplied = totalCostIn.divide(qtyIn, WAC_SCALE, ROUNDING_MODE)
        val qtyAfter = normalizeQty(before.qty.add(qtyIn))
        val valueAfter = normalizeValue(before.totalValue.add(totalCostIn))
        val wacAfter = if (qtyAfter.compareTo(BigDecimal.ZERO) == 0) {
            ZERO_WAC
        } else {
            valueAfter.divide(qtyAfter, WAC_SCALE, ROUNDING_MODE)
        }

        return WacStepResult(
            direction = StockDirection.IN,
            baseQtyDelta = qtyIn,
            unitCostBase = unitCostApplied,
            lineTotalCostBase = totalCostIn,
            before = before,
            after = BalanceSnapshot(
                qty = qtyAfter,
                totalValue = valueAfter,
                wac = wacAfter
            )
        )
    }

    /**
     * احتساب حركة صادر (OUT): تمنع المخزون السالب مطلقاً، وتُسعّر الصادر بـ WAC الحالي،
     * وتمتص أي فرق تقريب عند تصفير الرصيد، وتعيد اشتقاق WAC حتمياً من V_after / Q_after.
     */
    fun applyOutbound(
        current: BalanceSnapshot,
        baseQtyOut: BigDecimal
    ): WacStepResult {
        val before = current.normalized()
        val qtyOut = normalizeQty(baseQtyOut)

        require(qtyOut > BigDecimal.ZERO) { "كمية الصادر يجب أن تكون أكبر من صفر." }
        require(before.qty >= qtyOut) {
            "الرصيد المتاح (${before.qty.toPlainString()}) غير كافٍ لصرف الكمية المطلوبة (${qtyOut.toPlainString()}). يُمنع المخزون السالب مطلقاً."
        }

        val qtyAfter = normalizeQty(before.qty.subtract(qtyOut))
        val lineCostBase: BigDecimal
        val valueAfter: BigDecimal
        val wacAfter: BigDecimal
        val unitCostApplied: BigDecimal

        if (qtyAfter.compareTo(BigDecimal.ZERO) == 0) {
            // تصفير كامل: امتصاص كامل القيمة الدفترية المتبقية لمنع أي كسور يتيمة عند كمية صفر
            lineCostBase = before.totalValue
            valueAfter = ZERO_VALUE
            wacAfter = ZERO_WAC
            unitCostApplied = if (lineCostBase.compareTo(BigDecimal.ZERO) == 0) {
                ZERO_WAC
            } else {
                lineCostBase.divide(qtyOut, WAC_SCALE, ROUNDING_MODE)
            }
        } else {
            unitCostApplied = before.wac
            val rawCost = qtyOut.multiply(before.wac, HIGH_PRECISION_MC).setScale(VALUE_SCALE, ROUNDING_MODE)
            lineCostBase = rawCost.coerceIn(ZERO_VALUE, before.totalValue)
            valueAfter = normalizeValue(before.totalValue.subtract(lineCostBase))
            wacAfter = valueAfter.divide(qtyAfter, WAC_SCALE, ROUNDING_MODE)
        }

        return WacStepResult(
            direction = StockDirection.OUT,
            baseQtyDelta = qtyOut.negate(),
            unitCostBase = unitCostApplied,
            lineTotalCostBase = lineCostBase,
            before = before,
            after = BalanceSnapshot(
                qty = qtyAfter,
                totalValue = valueAfter,
                wac = wacAfter
            )
        )
    }

    /**
     * إعادة بناء حتمية كاملة لرصيد المخزون وتقييمه عبر إعادة تشغيل سطور الدفتر
     * بترتيب [StockMovementLine.ledgerSeq] التصاعدي من الصفر والتحقق من عدم وجود فجوات أو انحراف.
     */
    fun rebuildDeterministically(linesOrderedBySeq: List<StockMovementLine>): Pair<BalanceSnapshot, List<String>> {
        var state = BalanceSnapshot()
        val issues = mutableListOf<String>()
        var expectedSeq = 1L

        for (line in linesOrderedBySeq) {
            if (line.ledgerSeq != expectedSeq) {
                issues.add("فجوة أو خلل في تسلسل الدفتر: المتوقع $expectedSeq لكن الموجود ${line.ledgerSeq} للسطر ${line.lineId}")
            }
            expectedSeq = line.ledgerSeq + 1L

            if (normalizeQty(line.qtyBefore).compareTo(state.qty) != 0) {
                issues.add("عدم تطابق qty_before في السطر ${line.ledgerSeq}: المسجل=${line.qtyBefore} المحسوب=${state.qty}")
            }
            if (normalizeValue(line.valueBefore).compareTo(state.totalValue) != 0) {
                issues.add("عدم تطابق value_before في السطر ${line.ledgerSeq}: المسجل=${line.valueBefore} المحسوب=${state.totalValue}")
            }
            if (normalizeWac(line.wacBefore).compareTo(state.wac) != 0) {
                issues.add("عدم تطابق wac_before في السطر ${line.ledgerSeq}: المسجل=${line.wacBefore} المحسوب=${state.wac}")
            }

            val step = when (line.direction) {
                StockDirection.IN -> applyInbound(
                    current = state,
                    baseQtyIn = line.baseQtyDelta,
                    lineTotalCostBase = line.lineTotalCostBase
                )
                StockDirection.OUT -> applyOutbound(
                    current = state,
                    baseQtyOut = line.baseQtyDelta.abs()
                )
            }

            if (normalizeQty(line.qtyAfter).compareTo(step.after.qty) != 0 ||
                normalizeValue(line.valueAfter).compareTo(step.after.totalValue) != 0 ||
                normalizeWac(line.wacAfter).compareTo(step.after.wac) != 0 ||
                normalizeValue(line.lineTotalCostBase).compareTo(step.lineTotalCostBase) != 0
            ) {
                issues.add(
                    "انحراف حسابي في السطر ${line.ledgerSeq}: المسجل(Q=${line.qtyAfter}, V=${line.valueAfter}, WAC=${line.wacAfter}, Cost=${line.lineTotalCostBase}) " +
                        "مقابل المعاد بناؤه(Q=${step.after.qty}, V=${step.after.totalValue}, WAC=${step.after.wac}, Cost=${step.lineTotalCostBase})"
                )
            }

            state = step.after
        }
        return state to issues
    }
}
