package com.example.core.util

import com.example.core.money.Money
import com.example.domain.model.Currency
import java.math.BigDecimal
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * أدوات التنسيق المحاسبي والعرض باللغة العربية مع أرقام واضحة في الجداول.
 */
object ArabicFormatters {

    fun formatMoneyWithCurrency(money: Money, currency: Currency): String =
        "${money.toFormattedString()} ${currency.symbol}"

    /**
     * تنسيق الكميات العشرية الدقيقة (BigDecimal) دون أصفار عشرية زائدة مع أرقام واضحة.
     */
    fun formatQty(qty: BigDecimal): String {
        val normalized = if (qty.compareTo(BigDecimal.ZERO) == 0) {
            BigDecimal.ZERO
        } else {
            qty.stripTrailingZeros()
        }
        val symbols = DecimalFormatSymbols(Locale.US).apply {
            groupingSeparator = ','
            decimalSeparator = '.'
        }
        val formatter = DecimalFormat("#,##0.####", symbols)
        return formatter.format(normalized)
    }

    /**
     * تحويل epochDay (أيام منذ 1970-01-01) إلى نص تاريخ yyyy/MM/dd بحساب تقويم مدني صحيح
     * متوافق تماماً مع minSdk = 24 دون استخدام java.time.* ودون اعتماد على المنطقة الزمنية.
     */
    fun formatEpochDay(epochDay: Long): String {
        val z = epochDay + 719468L
        val era = (if (z >= 0L) z else z - 146096L) / 146097L
        val doe = z - era * 146097L // [0, 146096]
        val yoe = (doe - doe / 1460L + doe / 36524L - doe / 146096L) / 365L // [0, 399]
        val y = yoe + era * 400L
        val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L) // [0, 365]
        val mp = (5L * doy + 2L) / 153L // [0, 11]
        val day = doy - (153L * mp + 2L) / 5L + 1L // [1, 31]
        val month = mp + if (mp < 10L) 3L else -9L // [1, 12]
        val year = y + if (month <= 2L) 1L else 0L
        return String.format(Locale.US, "%04d/%02d/%02d", year, month, day)
    }

    fun formatDateTime(epochMillis: Long): String {
        val sdf = SimpleDateFormat("yyyy/MM/dd - HH:mm", Locale.US)
        return sdf.format(Date(epochMillis))
    }

    fun formatDateOnly(epochMillis: Long): String {
        val sdf = SimpleDateFormat("yyyy/MM/dd", Locale.US)
        return sdf.format(Date(epochMillis))
    }

    fun formatFileTimestamp(epochMillis: Long): String {
        val sdf = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        return sdf.format(Date(epochMillis))
    }

    fun formatFileSize(bytes: Long): String = when {
        bytes < 1024L -> "$bytes بايت"
        bytes < 1024L * 1024L -> "${bytes / 1024L} كيلوبايت"
        else -> "${bytes / (1024L * 1024L)} ميجابايت"
    }

    fun generateStoreId(): String =
        "STR-" + UUID.randomUUID().toString().substring(0, 8).uppercase(Locale.US)

    fun generateRecordId(prefix: String): String =
        "$prefix-" + UUID.randomUUID().toString().substring(0, 12).uppercase(Locale.US)
}
