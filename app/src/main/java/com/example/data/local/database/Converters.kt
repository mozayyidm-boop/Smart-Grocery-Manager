package com.example.data.local.database

import androidx.room.TypeConverter
import java.math.BigDecimal

/**
 * محوّلات Room لتخزين قيم [BigDecimal] بدقة نصية كاملة (TEXT) دون أي اقتطاع للمنازل العشرية.
 * هذا يحمي الكميات الكسرية (مثل 0.375 كجم) وتكاليف الوحدة (مثل 4.1667) في المراحل القادمة،
 * بينما يضمن نوع [com.example.core.money.Money] منزلتين عشريتين (HALF_UP) للمبالغ النقدية النهائية.
 */
class Converters {
    @TypeConverter
    fun fromBigDecimal(value: BigDecimal?): String? = value?.toPlainString()

    @TypeConverter
    fun toBigDecimal(value: String?): BigDecimal? = value?.let { BigDecimal(it) }
}
