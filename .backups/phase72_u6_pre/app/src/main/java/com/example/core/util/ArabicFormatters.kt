package com.example.core.util

import com.example.core.money.Money
import com.example.domain.model.Currency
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
