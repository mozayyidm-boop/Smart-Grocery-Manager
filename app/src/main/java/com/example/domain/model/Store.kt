package com.example.domain.model

import com.example.core.money.Money
import java.math.BigDecimal

/**
 * كيان المتجر (البقالة) — يمثل النطاق الجذري لجميع السجلات عبر [storeId].
 */
data class Store(
    val storeId: String,
    val name: String,
    val logoPath: String = "",
    val commercialRegistration: String,
    val taxNumber: String,
    val phone: String,
    val secondaryPhone: String = "",
    val email: String = "",
    val address: String,
    val currency: Currency,
    val openingCapital: Money,
    val defaultTaxRatePercent: BigDecimal,
    val fiscalYearStartMonth: Int,
    val isActive: Boolean,
    val createdAt: Long,
    val updatedAt: Long
)
