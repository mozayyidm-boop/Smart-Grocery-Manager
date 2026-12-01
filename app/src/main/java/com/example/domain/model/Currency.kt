package com.example.domain.model

import java.math.BigDecimal

/**
 * العملات المدعومة محاسبياً في نظام مدير البقالة الذكي.
 * لا توجد أي أسعار صرف افتراضية أو ثابتة؛ يتم إدخال الأسعار صراحةً من قِبل المتجر وتُحفظ بنسخ تاريخية.
 */
enum class Currency(
    val code: String,
    val arabicName: String,
    val symbol: String
) {
    YER_NEW("YER_NEW", "ريال يمني (طبعة جديدة)", "ر.ي.ج"),
    YER_OLD("YER_OLD", "ريال يمني (طبعة قديمة)", "ر.ي.ق"),
    SAR("SAR", "ريال سعودي", "ر.س"),
    USD("USD", "دولار أمريكي", "$");

    companion object {
        fun fromCode(code: String?): Currency {
            val normalized = code?.trim()?.uppercase() ?: return YER_NEW
            if (normalized == "YER") return YER_NEW
            return entries.firstOrNull { it.code == normalized } ?: YER_NEW
        }
    }
}

/**
 * تفعيل العملات المعتمدة للمتجر (عملة أساسية واحدة + عملات إضافية اختيارية).
 */
data class StoreCurrencyConfig(
    val storeId: String,
    val currency: Currency,
    val isBaseCurrency: Boolean,
    val isEnabled: Boolean,
    val updatedAt: Long
)

/**
 * سجل سعر صرف تاريخي غير قابل للتعديل (Append-Only Versioned Rate).
 * كل تحديث لسعر الصرف يغلق السجل السابق (effectiveTo) وينشئ سجلاً جديداً بمعرّف فريد (rateId)
 * حتى لا تؤثر التغييرات المستقبلية على أي عمليات أو فواتير تاريخية.
 */
data class ExchangeRateRecord(
    val rateId: String,
    val storeId: String,
    val fromCurrency: Currency,
    val toBaseCurrency: Currency,
    val rateToBase: BigDecimal,
    val effectiveFrom: Long,
    val effectiveTo: Long?,
    val createdByUserId: String,
    val createdByName: String,
    val notes: String,
    val createdAt: Long
) {
    val isActive: Boolean
        get() = effectiveTo == null
}
