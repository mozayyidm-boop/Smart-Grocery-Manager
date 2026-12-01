package com.example.core.money

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * نوع مالي دقيق يعتمد حصرياً على [BigDecimal] لمنع أي أخطاء تقريب ناتجة عن Float أو Double.
 * يلتزم بقاعدة التقريب المحاسبي التجاري HALF_UP مع منزلتين عشريتين كمعيار افتراضي.
 */
@JvmInline
value class Money private constructor(val amount: BigDecimal) : Comparable<Money> {

    val isZero: Boolean get() = amount.compareTo(BigDecimal.ZERO) == 0
    val isPositive: Boolean get() = amount.compareTo(BigDecimal.ZERO) > 0
    val isNegative: Boolean get() = amount.compareTo(BigDecimal.ZERO) < 0

    operator fun plus(other: Money): Money = of(amount.add(other.amount))

    operator fun minus(other: Money): Money = of(amount.subtract(other.amount))

    operator fun unaryMinus(): Money = of(amount.negate())

    fun multiply(quantity: BigDecimal): Money = of(amount.multiply(quantity, MATH_CONTEXT))

    fun multiply(quantity: Int): Money = of(amount.multiply(BigDecimal.valueOf(quantity.toLong())))

    fun divideBy(divisor: BigDecimal): Money {
        require(divisor.compareTo(BigDecimal.ZERO) != 0) { "لا يمكن القسمة على صفر" }
        return of(amount.divide(divisor, DEFAULT_SCALE, ROUNDING_MODE))
    }

    /**
     * حساب نسبة مئوية دقيقة (مثلاً ضريبة 15% من المبلغ).
     */
    fun percentage(ratePercent: BigDecimal): Money =
        of(amount.multiply(ratePercent, MATH_CONTEXT).divide(ONE_HUNDRED, DEFAULT_SCALE, ROUNDING_MODE))

    fun abs(): Money = of(amount.abs())

    override fun compareTo(other: Money): Int = amount.compareTo(other.amount)

    /**
     * نص خام دقيق للتخزين في قاعدة البيانات والنسخ الاحتياطي دون أي فقدان للمنازل.
     */
    fun toStorageString(): String = amount.setScale(DEFAULT_SCALE, ROUNDING_MODE).toPlainString()

    /**
     * تنسيق محاسبي واضح بفواصل الآلاف والأرقام القياسية المناسبة للجداول (Tabular Numerals).
     */
    fun toFormattedString(): String {
        val symbols = DecimalFormatSymbols(Locale.US).apply {
            groupingSeparator = ','
            decimalSeparator = '.'
        }
        val formatter = DecimalFormat("#,##0.00", symbols)
        return formatter.format(amount)
    }

    companion object {
        const val DEFAULT_SCALE = 2
        val ROUNDING_MODE: RoundingMode = RoundingMode.HALF_UP
        private val MATH_CONTEXT = MathContext(18, ROUNDING_MODE)
        private val ONE_HUNDRED = BigDecimal("100")

        val ZERO: Money = Money(BigDecimal.ZERO.setScale(DEFAULT_SCALE, ROUNDING_MODE))

        fun of(value: BigDecimal): Money = Money(value.setScale(DEFAULT_SCALE, ROUNDING_MODE))

        fun of(value: Long): Money = of(BigDecimal.valueOf(value))

        fun of(value: String): Money =
            parseOrNull(value) ?: throw IllegalArgumentException("قيمة مالية غير صالحة: $value")

        /**
         * يحوّل النص المدخل (يدعم الأرقام العربية ٠-٩ والغربية 0-9 وفواصل الآلاف) إلى [Money] بدقة تامة.
         */
        fun parseOrNull(raw: String?): Money? {
            if (raw.isNullOrBlank()) return null
            val normalized = normalizeDigits(raw)
                .replace(",", "")
                .replace("٬", "")
                .replace("٫", ".")
                .replace(" ", "")
                .trim()
            if (normalized.isEmpty()) return null
            return runCatching {
                of(BigDecimal(normalized))
            }.getOrNull()
        }

        fun normalizeDigits(input: String): String {
            val sb = StringBuilder(input.length)
            for (ch in input) {
                val mapped = when (ch) {
                    in '٠'..'٩' -> ('0'.code + (ch.code - '٠'.code)).toChar()
                    in '۰'..'۹' -> ('0'.code + (ch.code - '۰'.code)).toChar()
                    else -> ch
                }
                sb.append(mapped)
            }
            return sb.toString()
        }
    }
}
