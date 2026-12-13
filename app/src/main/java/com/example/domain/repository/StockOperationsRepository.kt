package com.example.domain.repository

import com.example.core.result.AppResult
import com.example.domain.model.OpeningBalanceEligibility
import com.example.domain.model.PostOpeningBalanceRequest
import com.example.domain.model.PostStockAdjustmentRequest
import com.example.domain.model.PostedStockOperationResult
import com.example.domain.model.UserAccount
import java.math.BigDecimal

/**
 * عقد مستودع عمليات المخزون التخصصية فوق Schema v3 (Phase 7.2-U8-A):
 * - الأرصدة الافتتاحية (`OPENING_BALANCE`)
 * - التسويات المخزنية (`ADJUSTMENT_IN` / `ADJUSTMENT_OUT` / `DAMAGE_OUT` / `EXPIRY_OUT`)
 * - فحص أهلية الرصيد الافتتاحي واستعلام آخر تكلفة وحدة موجبة للمخولين بـ `VIEW_PRODUCT_COST` فقط.
 */
interface StockOperationsRepository {

    /**
     * ترحيل مستند رصيد افتتاحي ذري بالكامل مع دعم عدة أصناف وعدة دفعات للصنف الواحد.
     * يتطلب صلاحيتي `MANAGE_INVENTORY` و`VIEW_PRODUCT_COST` مع إعادة التحقق من المستخدم داخل DB.
     */
    suspend fun postOpeningBalance(
        actor: UserAccount,
        request: PostOpeningBalanceRequest
    ): AppResult<PostedStockOperationResult>

    /**
     * ترحيل مستند تسوية مخزنية ذري (`ADJUSTMENT_IN` / `ADJUSTMENT_OUT` / `DAMAGE_OUT` / `EXPIRY_OUT`)
     * وفق سياسات التكلفة WAC (B3 ب / B4 ب) وحماية الصلاحية (B2 أ) وإعادة التحقق من المستخدم داخل DB.
     */
    suspend fun postStockAdjustment(
        actor: UserAccount,
        request: PostStockAdjustmentRequest
    ): AppResult<PostedStockOperationResult>

    /**
     * فحص قرائي لأهلية `(storeId, warehouseId, productId)` لتسجيل رصيد افتتاحي جديد.
     */
    suspend fun checkOpeningBalanceEligibility(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<OpeningBalanceEligibility>

    /**
     * يعيد آخر تكلفة وحدة أساسية موجبة (`unit_cost_base > 0`) كتلميح اختياري لأصحاب `VIEW_PRODUCT_COST` فقط.
     * محجوب كلياً عن `INVENTORY_CLERK` والأدوار غير المخوّلة (`PERMISSION_DENIED`).
     */
    suspend fun getLastPositiveUnitCostForProduct(
        actor: UserAccount,
        storeId: String,
        warehouseId: String,
        productId: String
    ): AppResult<BigDecimal?>
}
