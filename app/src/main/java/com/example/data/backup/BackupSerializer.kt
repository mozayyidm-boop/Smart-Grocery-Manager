package com.example.data.backup

import com.example.core.money.Money
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.security.PinHasher
import com.example.data.local.database.DatabaseMigrations
import com.example.data.local.entity.AppSettingEntity
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.BackupRecordEntity
import com.example.data.local.entity.ExchangeRateHistoryEntity
import com.example.data.local.entity.ProductBarcodeEntity
import com.example.data.local.entity.ProductBatchEntity
import com.example.data.local.entity.ProductCategoryEntity
import com.example.data.local.entity.ProductEntity
import com.example.data.local.entity.ProductUnitConversionEntity
import com.example.data.local.entity.StockBalanceEntity
import com.example.data.local.entity.StockMovementEntity
import com.example.data.local.entity.StockMovementLineEntity
import com.example.data.local.entity.StoreCurrencyEntity
import com.example.data.local.entity.StoreEntity
import com.example.data.local.entity.UnitOfMeasureEntity
import com.example.data.local.entity.UserAccountEntity
import com.example.data.local.entity.WarehouseEntity
import com.example.data.mapper.toDomain
import com.example.domain.inventory.WacCalculator
import com.example.domain.model.Currency
import com.example.domain.model.StockDirection
import com.example.domain.model.StockMovementType
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

/**
 * لقطة النسخة الاحتياطية الكاملة لجميع جداول قاعدة البيانات (17 جدولاً في V3)
 * مع التوافق الخلفي الكامل مع نسخ V1 و V2.
 */
data class BackupSnapshotData(
    val schemaVersion: Int,
    val exportedAt: Long,
    val store: StoreEntity,
    val storeCurrencies: List<StoreCurrencyEntity>,
    val exchangeRates: List<ExchangeRateHistoryEntity>,
    val settings: AppSettingEntity?,
    val users: List<UserAccountEntity>,
    val auditLogs: List<AuditLogEntity>,
    val backupRecords: List<BackupRecordEntity>,
    val warehouses: List<WarehouseEntity> = emptyList(),
    val productCategories: List<ProductCategoryEntity> = emptyList(),
    val unitsOfMeasure: List<UnitOfMeasureEntity> = emptyList(),
    val products: List<ProductEntity> = emptyList(),
    val productUnitConversions: List<ProductUnitConversionEntity> = emptyList(),
    val productBarcodes: List<ProductBarcodeEntity> = emptyList(),
    val stockBalances: List<StockBalanceEntity> = emptyList(),
    val stockMovements: List<StockMovementEntity> = emptyList(),
    val stockMovementLines: List<StockMovementLineEntity> = emptyList(),
    val productBatches: List<ProductBatchEntity> = emptyList(),
    val checksumSha256: String
) {
    val totalRecordCount: Int
        get() = 1 +
            storeCurrencies.size +
            exchangeRates.size +
            (if (settings != null) 1 else 0) +
            users.size +
            auditLogs.size +
            backupRecords.size +
            warehouses.size +
            productCategories.size +
            unitsOfMeasure.size +
            products.size +
            productUnitConversions.size +
            productBarcodes.size +
            stockBalances.size +
            stockMovements.size +
            stockMovementLines.size +
            productBatches.size
}

/**
 * محرّك تسلسل وفحص سلامة النسخ الاحتياطية الكاملة بصيغة JSON (جميع الـ 17 جدولاً في V3):
 * - يحفظ جميع القيم المالية والكميات وWAC وأسعار الصرف كنصوص عشرية صريحة (BigDecimal toPlainString).
 * - يتحقق من بصمة SHA-256 واتساق storeId عبر جميع الجداول السبعة عشر.
 * - يتحقق حتمياً من سلامة تسلسل الدفتر (ledger_seq) وتطابق WAC والأرصدة قبل لمس قاعدة البيانات الحية.
 * - يحافظ على التوافق الخلفي مع نسخ V1 و V2.
 */
object BackupSerializer {

    private const val FORMAT_MARKER = "SMART_GROCERY_ERP_BACKUP"

    fun serialize(
        store: StoreEntity,
        settings: AppSettingEntity?,
        users: List<UserAccountEntity>,
        auditLogs: List<AuditLogEntity>,
        backupRecords: List<BackupRecordEntity>,
        storeCurrencies: List<StoreCurrencyEntity> = emptyList(),
        exchangeRates: List<ExchangeRateHistoryEntity> = emptyList(),
        warehouses: List<WarehouseEntity> = emptyList(),
        productCategories: List<ProductCategoryEntity> = emptyList(),
        unitsOfMeasure: List<UnitOfMeasureEntity> = emptyList(),
        products: List<ProductEntity> = emptyList(),
        productUnitConversions: List<ProductUnitConversionEntity> = emptyList(),
        productBarcodes: List<ProductBarcodeEntity> = emptyList(),
        stockBalances: List<StockBalanceEntity> = emptyList(),
        stockMovements: List<StockMovementEntity> = emptyList(),
        stockMovementLines: List<StockMovementLineEntity> = emptyList(),
        productBatches: List<ProductBatchEntity> = emptyList(),
        exportedAt: Long = System.currentTimeMillis()
    ): Pair<String, String> {
        val dataJson = JSONObject().apply {
            put("store", encodeStore(store))
            put("storeCurrencies", JSONArray().apply { storeCurrencies.forEach { put(encodeStoreCurrency(it)) } })
            put("exchangeRates", JSONArray().apply { exchangeRates.forEach { put(encodeExchangeRate(it)) } })
            put("settings", settings?.let(::encodeSettings) ?: JSONObject.NULL)
            put("users", JSONArray().apply { users.forEach { put(encodeUser(it)) } })
            put("auditLogs", JSONArray().apply { auditLogs.forEach { put(encodeAuditLog(it)) } })
            put("backupRecords", JSONArray().apply { backupRecords.forEach { put(encodeBackupRecord(it)) } })
            put("warehouses", JSONArray().apply { warehouses.forEach { put(encodeWarehouse(it)) } })
            put("productCategories", JSONArray().apply { productCategories.forEach { put(encodeCategory(it)) } })
            put("unitsOfMeasure", JSONArray().apply { unitsOfMeasure.forEach { put(encodeUnit(it)) } })
            put("products", JSONArray().apply { products.forEach { put(encodeProduct(it)) } })
            put("productUnitConversions", JSONArray().apply { productUnitConversions.forEach { put(encodeConversion(it)) } })
            put("productBarcodes", JSONArray().apply { productBarcodes.forEach { put(encodeBarcode(it)) } })
            put("stockBalances", JSONArray().apply { stockBalances.forEach { put(encodeBalance(it)) } })
            put("stockMovements", JSONArray().apply { stockMovements.forEach { put(encodeMovement(it)) } })
            put("stockMovementLines", JSONArray().apply { stockMovementLines.forEach { put(encodeMovementLine(it)) } })
            put("productBatches", JSONArray().apply { productBatches.forEach { put(encodeBatch(it)) } })
        }

        val canonicalData = dataJson.toString()
        val checksum = PinHasher.sha256Hex(canonicalData)

        val envelope = JSONObject().apply {
            put("format", FORMAT_MARKER)
            put("schemaVersion", DatabaseMigrations.CURRENT_VERSION)
            put("storeId", store.storeId)
            put("exportedAt", exportedAt)
            put("checksumSha256", checksum)
            put("dataPayload", canonicalData)
        }
        return envelope.toString(2) to checksum
    }

    fun deserializeAndVerify(rawJson: String): AppResult<BackupSnapshotData> {
        return try {
            val envelope = JSONObject(rawJson)
            val format = envelope.optString("format", "")
            if (format != FORMAT_MARKER) {
                return integrityError("ملف غير صالح: هذا الملف ليس نسخة احتياطية خاصة بنظام مدير البقالة الذكي.")
            }

            val schemaVersion = envelope.optInt("schemaVersion", -1)
            if (schemaVersion <= 0 || schemaVersion > DatabaseMigrations.CURRENT_VERSION) {
                return integrityError(
                    "إصدار مخطط النسخة الاحتياطية ($schemaVersion) غير متوافق مع الإصدار الحالي (${DatabaseMigrations.CURRENT_VERSION})."
                )
            }

            val expectedChecksum = envelope.optString("checksumSha256", "")
            val canonicalData = envelope.optString("dataPayload", "")
            if (expectedChecksum.isBlank() || canonicalData.isBlank()) {
                return integrityError("ملف النسخة الاحتياطية ناقص أو تالف.")
            }

            val computedChecksum = PinHasher.sha256Hex(canonicalData)
            if (!computedChecksum.equals(expectedChecksum, ignoreCase = true)) {
                return integrityError("فشل التحقق من سلامة الملف (SHA-256 غير مطابق). ربما تم تعديل الملف أو تلفه.")
            }

            val dataJson = JSONObject(canonicalData)
            val store = decodeStore(dataJson.getJSONObject("store"))
            val envelopeStoreId = envelope.optString("storeId", store.storeId)
            if (store.storeId.isBlank() || store.name.isBlank() || envelopeStoreId != store.storeId) {
                return integrityError("بيانات المتجر داخل النسخة الاحتياطية غير مكتملة أو غير متطابقة.")
            }
            if (store.openingCapital < BigDecimal.ZERO) {
                return integrityError("النسخة الاحتياطية تحتوي على رأس مال افتتاحي سالب غير صالح.")
            }
            if (store.defaultTaxRatePercent < BigDecimal.ZERO || store.defaultTaxRatePercent > BigDecimal("100")) {
                return integrityError("النسخة الاحتياطية تحتوي على نسبة ضريبة غير صالحة.")
            }

            val currenciesArr = dataJson.optJSONArray("storeCurrencies")
            val storeCurrencies = if (currenciesArr != null) {
                List(currenciesArr.length()) { idx -> decodeStoreCurrency(currenciesArr.getJSONObject(idx)) }
            } else {
                listOf(
                    StoreCurrencyEntity(
                        storeId = store.storeId,
                        currencyCode = store.currencyCode,
                        isBaseCurrency = true,
                        isEnabled = true,
                        updatedAt = store.updatedAt
                    )
                )
            }
            if (storeCurrencies.any { it.storeId != store.storeId }) {
                return integrityError("تعارض في معرّف المتجر داخل بيانات العملات بالنسخة الاحتياطية.")
            }

            val ratesArr = dataJson.optJSONArray("exchangeRates")
            val exchangeRates = if (ratesArr != null) {
                List(ratesArr.length()) { idx -> decodeExchangeRate(ratesArr.getJSONObject(idx)) }
            } else {
                emptyList()
            }
            if (exchangeRates.any { it.storeId != store.storeId || it.rateToBase <= BigDecimal.ZERO }) {
                return integrityError("بيانات أسعار الصرف في النسخة الاحتياطية غير صالحة.")
            }

            val settings = if (dataJson.isNull("settings")) null else decodeSettings(dataJson.getJSONObject("settings"))
            if (settings != null && settings.storeId != store.storeId) {
                return integrityError("تعارض في معرّف المتجر (storeId) داخل إعدادات النسخة الاحتياطية.")
            }

            val usersArr = dataJson.getJSONArray("users")
            val users = List(usersArr.length()) { idx -> decodeUser(usersArr.getJSONObject(idx)) }
            if (users.isEmpty() || users.any { it.storeId != store.storeId }) {
                return integrityError("حسابات المستخدمين في النسخة الاحتياطية فارغة أو لا تطابق معرّف المتجر.")
            }
            if (users.none { it.role == "OWNER" && it.isActive }) {
                return integrityError("النسخة الاحتياطية لا تحتوي على حساب مالك نشط (OWNER).")
            }

            val logsArr = dataJson.getJSONArray("auditLogs")
            val logs = List(logsArr.length()) { idx -> decodeAuditLog(logsArr.getJSONObject(idx)) }
            if (logs.any { it.storeId != store.storeId }) {
                return integrityError("تعارض في معرّف المتجر داخل سجل التدقيق بالنسخة الاحتياطية.")
            }

            val recordsArr = dataJson.getJSONArray("backupRecords")
            val records = List(recordsArr.length()) { idx -> decodeBackupRecord(recordsArr.getJSONObject(idx)) }
            if (records.any { it.storeId != store.storeId }) {
                return integrityError("تعارض في معرّف المتجر داخل سجلات النسخ الاحتياطي.")
            }

            // جداول المخزون V3 (مطلوبة عند schemaVersion >= 3 واختيارية للتوافق الخلفي مع V1/V2)
            val warehouses = decodeOptionalArray(dataJson, "warehouses", schemaVersion >= 3, ::decodeWarehouse)
                ?: return integrityError("النسخة الاحتياطية V3 تفتقد جدول المستودعات (warehouses).")
            val productCategories = decodeOptionalArray(dataJson, "productCategories", schemaVersion >= 3, ::decodeCategory)
                ?: return integrityError("النسخة الاحتياطية V3 تفتقد جدول تصنيفات المنتجات (productCategories).")
            val unitsOfMeasure = decodeOptionalArray(dataJson, "unitsOfMeasure", schemaVersion >= 3, ::decodeUnit)
                ?: return integrityError("النسخة الاحتياطية V3 تفتقد جدول وحدات القياس (unitsOfMeasure).")
            val products = decodeOptionalArray(dataJson, "products", schemaVersion >= 3, ::decodeProduct)
                ?: return integrityError("النسخة الاحتياطية V3 تفتقد جدول الأصناف (products).")
            val conversions = decodeOptionalArray(dataJson, "productUnitConversions", schemaVersion >= 3, ::decodeConversion)
                ?: return integrityError("النسخة الاحتياطية V3 تفتقد جدول تحويلات الوحدات (productUnitConversions).")
            val barcodes = decodeOptionalArray(dataJson, "productBarcodes", schemaVersion >= 3, ::decodeBarcode)
                ?: return integrityError("النسخة الاحتياطية V3 تفتقد جدول الباركودات (productBarcodes).")
            val balances = decodeOptionalArray(dataJson, "stockBalances", schemaVersion >= 3, ::decodeBalance)
                ?: return integrityError("النسخة الاحتياطية V3 تفتقد جدول أرصدة المخزون (stockBalances).")
            val movements = decodeOptionalArray(dataJson, "stockMovements", schemaVersion >= 3, ::decodeMovement)
                ?: return integrityError("النسخة الاحتياطية V3 تفتقد جدول رؤوس حركات المخزون (stockMovements).")
            val movementLines = decodeOptionalArray(dataJson, "stockMovementLines", schemaVersion >= 3, ::decodeMovementLine)
                ?: return integrityError("النسخة الاحتياطية V3 تفتقد جدول سطور دفتر المخزون (stockMovementLines).")
            val batches = decodeOptionalArray(dataJson, "productBatches", schemaVersion >= 3, ::decodeBatch)
                ?: return integrityError("النسخة الاحتياطية V3 تفتقد جدول دفعات الصلاحية (productBatches).")

            // التحقق من تطابق storeId عبر جميع الجداول العشرة للمخزون
            val sid = store.storeId
            if (warehouses.any { it.storeId != sid } ||
                productCategories.any { it.storeId != sid } ||
                unitsOfMeasure.any { it.storeId != sid } ||
                products.any { it.storeId != sid } ||
                conversions.any { it.storeId != sid } ||
                barcodes.any { it.storeId != sid } ||
                balances.any { it.storeId != sid } ||
                movements.any { it.storeId != sid } ||
                movementLines.any { it.storeId != sid } ||
                batches.any { it.storeId != sid }
            ) {
                return integrityError("تعارض في معرّف المتجر (storeId) داخل جداول المخزون بالنسخة الاحتياطية.")
            }

            if (warehouses.count { it.isDefault } > 1) {
                return integrityError("النسخة الاحتياطية تحتوي على أكثر من مستودع افتراضي واحد.")
            }

            // التحقق من عدم وجود دورات في شجرة التصنيفات
            if (topologicallySortCategories(productCategories) == null) {
                return integrityError("النسخة الاحتياطية تحتوي على مرجع أب غير صالح أو دائري في تصنيفات المنتجات.")
            }

            if (products.any {
                    it.defaultSalePrice < BigDecimal.ZERO ||
                        it.minStockLevel < BigDecimal.ZERO ||
                        (it.taxRatePercent != null && (it.taxRatePercent < BigDecimal.ZERO || it.taxRatePercent > BigDecimal("100")))
                }
            ) {
                return integrityError("بيانات الأصناف في النسخة الاحتياطية تحتوي على قيم مالية أو كميات غير صالحة.")
            }

            if (conversions.any { it.factorToBase <= BigDecimal.ZERO || it.salePrice < BigDecimal.ZERO }) {
                return integrityError("تحويلات الوحدات في النسخة الاحتياطية تحتوي على معاملات أو أسعار غير صالحة.")
            }

            if (balances.any {
                    it.qtyOnHand < BigDecimal.ZERO ||
                        it.totalCostValue < BigDecimal.ZERO ||
                        it.avgUnitCost < BigDecimal.ZERO ||
                        it.lastLedgerSeq < 0L
                }
            ) {
                return integrityError("أرصدة المخزون في النسخة الاحتياطية تحتوي على كميات أو تكاليف سالبة.")
            }

            if (movements.any { it.exchangeRateToBase <= BigDecimal.ZERO || it.totalCostValue < BigDecimal.ZERO }) {
                return integrityError("رؤوس حركات المخزون في النسخة الاحتياطية تحتوي على قيم غير صالحة.")
            }

            if (batches.any { it.qtyRemaining < BigDecimal.ZERO }) {
                return integrityError("دفعات الصلاحية في النسخة الاحتياطية تحتوي على كمية سالبة.")
            }

            // التحقق المحاسبي الحتمي من دفتر المخزون (ledger_seq + WAC + تطابق stock_balances)
            val linesByKey = movementLines.groupBy { it.warehouseId to it.productId }
            val balanceByKey = balances.associateBy { it.warehouseId to it.productId }
            for ((key, keyLines) in linesByKey) {
                val sorted = keyLines.sortedBy { it.ledgerSeq }
                val (rebuilt, issues) = WacCalculator.rebuildDeterministically(sorted.map { it.toDomain() })
                if (issues.isNotEmpty()) {
                    return integrityError("فشل التحقق الحتمي لدفتر المخزون في النسخة الاحتياطية: ${issues.first()}")
                }
                val bal = balanceByKey[key]
                    ?: return integrityError("سطور دفتر المخزون للصنف (${key.second}) لا تقابلها بطاقة رصيد في stock_balances.")
                val lastSeq = sorted.last().ledgerSeq
                if (bal.lastLedgerSeq != lastSeq ||
                    WacCalculator.normalizeQty(bal.qtyOnHand).compareTo(rebuilt.qty) != 0 ||
                    WacCalculator.normalizeValue(bal.totalCostValue).compareTo(rebuilt.totalValue) != 0 ||
                    WacCalculator.normalizeWac(bal.avgUnitCost).compareTo(rebuilt.wac) != 0
                ) {
                    return integrityError("عدم تطابق بين أرصدة المخزون (stock_balances) ودفتر الحركات (stock_movement_lines) في النسخة الاحتياطية.")
                }
            }

            // أي رصيد بدون سطور دفتر يجب أن يكون صفرياً تماماً
            for (bal in balances) {
                val key = bal.warehouseId to bal.productId
                if (key !in linesByKey) {
                    if (bal.lastLedgerSeq != 0L ||
                        bal.qtyOnHand.compareTo(BigDecimal.ZERO) != 0 ||
                        bal.totalCostValue.compareTo(BigDecimal.ZERO) != 0 ||
                        bal.avgUnitCost.compareTo(BigDecimal.ZERO) != 0
                    ) {
                        return integrityError("رصيد مخزون غير صفري بلا سطور دفتر مقابلة في النسخة الاحتياطية.")
                    }
                }
            }

            AppResult.Success(
                BackupSnapshotData(
                    schemaVersion = schemaVersion,
                    exportedAt = envelope.optLong("exportedAt", System.currentTimeMillis()),
                    store = store,
                    storeCurrencies = storeCurrencies,
                    exchangeRates = exchangeRates,
                    settings = settings,
                    users = users,
                    auditLogs = logs,
                    backupRecords = records,
                    warehouses = warehouses,
                    productCategories = productCategories,
                    unitsOfMeasure = unitsOfMeasure,
                    products = products,
                    productUnitConversions = conversions,
                    productBarcodes = barcodes,
                    stockBalances = balances,
                    stockMovements = movements,
                    stockMovementLines = movementLines,
                    productBatches = batches,
                    checksumSha256 = computedChecksum
                )
            )
        } catch (e: Exception) {
            AppResult.Error(
                message = "تعذر قراءة ملف النسخة الاحتياطية: تأكد من اختيار ملف JSON صحيح.",
                code = AppErrorCode.BACKUP_INTEGRITY_ERROR,
                cause = e
            )
        }
    }

    /**
     * ترتيب طبولوجي للتصنيفات بحيث يُدرج كل تصنيف أب قبل أبنائه (الاحترام الصارم للـ Self-Referential FK).
     */
    fun topologicallySortCategories(categories: List<ProductCategoryEntity>): List<ProductCategoryEntity>? {
        if (categories.isEmpty()) return emptyList()
        val byId = categories.associateBy { it.categoryId }
        val result = mutableListOf<ProductCategoryEntity>()
        val placed = HashSet<String>()
        val remaining = categories.toMutableList()
        while (remaining.isNotEmpty()) {
            val ready = remaining.filter { cat ->
                val parent = cat.parentCategoryId
                parent == null || parent in placed
            }
            if (ready.isEmpty()) {
                return null // مرجع أب مفقود أو حلقة دائرية
            }
            for (cat in ready) {
                val parent = cat.parentCategoryId
                if (parent != null && parent !in byId) return null
                result.add(cat)
                placed.add(cat.categoryId)
            }
            remaining.removeAll(ready.toSet())
        }
        return result
    }

    private fun <T> decodeOptionalArray(
        root: JSONObject,
        key: String,
        required: Boolean,
        decoder: (JSONObject) -> T
    ): List<T>? {
        val arr = root.optJSONArray(key)
        if (arr == null) {
            return if (required) null else emptyList()
        }
        return List(arr.length()) { idx -> decoder(arr.getJSONObject(idx)) }
    }

    private fun integrityError(message: String): AppResult.Error =
        AppResult.Error(message = message, code = AppErrorCode.BACKUP_INTEGRITY_ERROR)

    private fun encodeStore(s: StoreEntity) = JSONObject().apply {
        put("storeId", s.storeId)
        put("name", s.name)
        put("logoPath", s.logoPath)
        put("commercialRegistration", s.commercialRegistration)
        put("taxNumber", s.taxNumber)
        put("phone", s.phone)
        put("secondaryPhone", s.secondaryPhone)
        put("email", s.email)
        put("address", s.address)
        put("currencyCode", s.currencyCode)
        put("openingCapital", s.openingCapital.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE).toPlainString())
        put("defaultTaxRatePercent", s.defaultTaxRatePercent.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE).toPlainString())
        put("fiscalYearStartMonth", s.fiscalYearStartMonth)
        put("isActive", s.isActive)
        put("createdAt", s.createdAt)
        put("updatedAt", s.updatedAt)
    }

    private fun decodeStore(j: JSONObject) = StoreEntity(
        storeId = j.getString("storeId"),
        name = j.getString("name"),
        logoPath = j.optString("logoPath", ""),
        commercialRegistration = j.optString("commercialRegistration", ""),
        taxNumber = j.optString("taxNumber", ""),
        phone = j.optString("phone", ""),
        secondaryPhone = j.optString("secondaryPhone", ""),
        email = j.optString("email", ""),
        address = j.optString("address", ""),
        currencyCode = Currency.fromCode(j.getString("currencyCode")).code,
        openingCapital = BigDecimal(j.getString("openingCapital")).setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE),
        defaultTaxRatePercent = BigDecimal(j.getString("defaultTaxRatePercent")).setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE),
        fiscalYearStartMonth = j.optInt("fiscalYearStartMonth", 1),
        isActive = j.optBoolean("isActive", true),
        createdAt = j.getLong("createdAt"),
        updatedAt = j.getLong("updatedAt")
    )

    private fun encodeStoreCurrency(c: StoreCurrencyEntity) = JSONObject().apply {
        put("storeId", c.storeId)
        put("currencyCode", c.currencyCode)
        put("isBaseCurrency", c.isBaseCurrency)
        put("isEnabled", c.isEnabled)
        put("updatedAt", c.updatedAt)
    }

    private fun decodeStoreCurrency(j: JSONObject) = StoreCurrencyEntity(
        storeId = j.getString("storeId"),
        currencyCode = Currency.fromCode(j.getString("currencyCode")).code,
        isBaseCurrency = j.getBoolean("isBaseCurrency"),
        isEnabled = j.getBoolean("isEnabled"),
        updatedAt = j.getLong("updatedAt")
    )

    private fun encodeExchangeRate(r: ExchangeRateHistoryEntity) = JSONObject().apply {
        put("rateId", r.rateId)
        put("storeId", r.storeId)
        put("fromCurrencyCode", r.fromCurrencyCode)
        put("toBaseCurrencyCode", r.toBaseCurrencyCode)
        put("rateToBase", r.rateToBase.toPlainString())
        put("effectiveFrom", r.effectiveFrom)
        put("effectiveTo", r.effectiveTo ?: JSONObject.NULL)
        put("createdByUserId", r.createdByUserId)
        put("createdByName", r.createdByName)
        put("notes", r.notes)
        put("createdAt", r.createdAt)
    }

    private fun decodeExchangeRate(j: JSONObject) = ExchangeRateHistoryEntity(
        rateId = j.getString("rateId"),
        storeId = j.getString("storeId"),
        fromCurrencyCode = Currency.fromCode(j.getString("fromCurrencyCode")).code,
        toBaseCurrencyCode = Currency.fromCode(j.getString("toBaseCurrencyCode")).code,
        rateToBase = BigDecimal(j.getString("rateToBase")),
        effectiveFrom = j.getLong("effectiveFrom"),
        effectiveTo = if (j.isNull("effectiveTo")) null else j.getLong("effectiveTo"),
        createdByUserId = j.getString("createdByUserId"),
        createdByName = j.getString("createdByName"),
        notes = j.optString("notes", ""),
        createdAt = j.getLong("createdAt")
    )

    private fun encodeSettings(s: AppSettingEntity) = JSONObject().apply {
        put("storeId", s.storeId)
        put("themeMode", s.themeMode)
        put("backupReminderDays", s.backupReminderDays)
        put("requirePinOnUserSwitch", s.requirePinOnUserSwitch)
        put("receiptFooterNote", s.receiptFooterNote)
        put("lowStockAlertThreshold", s.lowStockAlertThreshold)
        put("invoicePrefix", s.invoicePrefix)
        put("invoiceNextNumber", s.invoiceNextNumber)
        put("invoiceHeaderNote", s.invoiceHeaderNote)
        put("showLogoOnInvoice", s.showLogoOnInvoice)
        put("autoPrintInvoice", s.autoPrintInvoice)
        put("allowCreditSales", s.allowCreditSales)
        put("allowNegativeStock", s.allowNegativeStock)
        put("trackExpiryDates", s.trackExpiryDates)
        put("expiryAlertDaysBefore", s.expiryAlertDaysBefore)
        put("allowDiscounts", s.allowDiscounts)
        put("maxCashierDiscountPercent", s.maxCashierDiscountPercent.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE).toPlainString())
        put("requireManagerApprovalAboveDiscount", s.requireManagerApprovalAboveDiscount)
        put("allowCashierPriceOverride", s.allowCashierPriceOverride)
        put("allowCashierReturns", s.allowCashierReturns)
        put("allowCashierViewCost", s.allowCashierViewCost)
        put("enableLowStockAlerts", s.enableLowStockAlerts)
        put("enableExpiryAlerts", s.enableExpiryAlerts)
        put("enableDebtDueAlerts", s.enableDebtDueAlerts)
        put("debtDueAlertDays", s.debtDueAlertDays)
        put("autoLocalBackupEnabled", s.autoLocalBackupEnabled)
        put("maxLocalBackupsToKeep", s.maxLocalBackupsToKeep)
        put("updatedAt", s.updatedAt)
    }

    private fun decodeSettings(j: JSONObject) = AppSettingEntity(
        storeId = j.getString("storeId"),
        themeMode = j.getString("themeMode"),
        backupReminderDays = j.optInt("backupReminderDays", 7),
        requirePinOnUserSwitch = j.optBoolean("requirePinOnUserSwitch", true),
        receiptFooterNote = j.optString("receiptFooterNote", ""),
        lowStockAlertThreshold = j.optInt("lowStockAlertThreshold", 5),
        invoicePrefix = j.optString("invoicePrefix", "INV-"),
        invoiceNextNumber = j.optLong("invoiceNextNumber", 1L),
        invoiceHeaderNote = j.optString("invoiceHeaderNote", ""),
        showLogoOnInvoice = j.optBoolean("showLogoOnInvoice", true),
        autoPrintInvoice = j.optBoolean("autoPrintInvoice", false),
        allowCreditSales = j.optBoolean("allowCreditSales", true),
        allowNegativeStock = j.optBoolean("allowNegativeStock", false),
        trackExpiryDates = j.optBoolean("trackExpiryDates", true),
        expiryAlertDaysBefore = j.optInt("expiryAlertDaysBefore", 30),
        allowDiscounts = j.optBoolean("allowDiscounts", true),
        maxCashierDiscountPercent = BigDecimal(j.optString("maxCashierDiscountPercent", "5.00"))
            .setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE),
        requireManagerApprovalAboveDiscount = j.optBoolean("requireManagerApprovalAboveDiscount", true),
        allowCashierPriceOverride = j.optBoolean("allowCashierPriceOverride", false),
        allowCashierReturns = j.optBoolean("allowCashierReturns", false),
        allowCashierViewCost = j.optBoolean("allowCashierViewCost", false),
        enableLowStockAlerts = j.optBoolean("enableLowStockAlerts", true),
        enableExpiryAlerts = j.optBoolean("enableExpiryAlerts", true),
        enableDebtDueAlerts = j.optBoolean("enableDebtDueAlerts", true),
        debtDueAlertDays = j.optInt("debtDueAlertDays", 7),
        autoLocalBackupEnabled = j.optBoolean("autoLocalBackupEnabled", true),
        maxLocalBackupsToKeep = j.optInt("maxLocalBackupsToKeep", 10),
        updatedAt = j.getLong("updatedAt")
    )

    private fun encodeUser(u: UserAccountEntity) = JSONObject().apply {
        put("userId", u.userId)
        put("storeId", u.storeId)
        put("fullName", u.fullName)
        put("username", u.username)
        put("role", u.role)
        put("pinHash", u.pinHash)
        put("pinSalt", u.pinSalt)
        put("isActive", u.isActive)
        put("isCurrentSession", u.isCurrentSession)
        put("createdAt", u.createdAt)
        put("lastLoginAt", u.lastLoginAt ?: JSONObject.NULL)
    }

    private fun decodeUser(j: JSONObject) = UserAccountEntity(
        userId = j.getString("userId"),
        storeId = j.getString("storeId"),
        fullName = j.getString("fullName"),
        username = j.getString("username"),
        role = j.getString("role"),
        pinHash = j.getString("pinHash"),
        pinSalt = j.getString("pinSalt"),
        isActive = j.getBoolean("isActive"),
        isCurrentSession = j.getBoolean("isCurrentSession"),
        createdAt = j.getLong("createdAt"),
        lastLoginAt = if (j.isNull("lastLoginAt")) null else j.getLong("lastLoginAt")
    )

    private fun encodeAuditLog(a: AuditLogEntity) = JSONObject().apply {
        put("logId", a.logId)
        put("storeId", a.storeId)
        put("actorUserId", a.actorUserId)
        put("actorName", a.actorName)
        put("actorRole", a.actorRole)
        put("action", a.action)
        put("entityType", a.entityType)
        put("entityId", a.entityId)
        put("summary", a.summary)
        put(
            "financialAmount",
            a.financialAmount?.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)?.toPlainString() ?: JSONObject.NULL
        )
        put("timestamp", a.timestamp)
    }

    private fun decodeAuditLog(j: JSONObject) = AuditLogEntity(
        logId = j.getString("logId"),
        storeId = j.getString("storeId"),
        actorUserId = j.getString("actorUserId"),
        actorName = j.getString("actorName"),
        actorRole = j.getString("actorRole"),
        action = j.getString("action"),
        entityType = j.getString("entityType"),
        entityId = j.getString("entityId"),
        summary = j.getString("summary"),
        financialAmount = if (j.isNull("financialAmount")) {
            null
        } else {
            BigDecimal(j.getString("financialAmount")).setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)
        },
        timestamp = j.getLong("timestamp")
    )

    private fun encodeBackupRecord(b: BackupRecordEntity) = JSONObject().apply {
        put("backupId", b.backupId)
        put("storeId", b.storeId)
        put("fileName", b.fileName)
        put("operationType", b.operationType)
        put("schemaVersion", b.schemaVersion)
        put("recordCount", b.recordCount)
        put("sizeBytes", b.sizeBytes)
        put("checksumSha256", b.checksumSha256)
        put("createdByUserId", b.createdByUserId)
        put("createdByName", b.createdByName)
        put("createdAt", b.createdAt)
    }

    private fun decodeBackupRecord(j: JSONObject) = BackupRecordEntity(
        backupId = j.getString("backupId"),
        storeId = j.getString("storeId"),
        fileName = j.getString("fileName"),
        operationType = j.getString("operationType"),
        schemaVersion = j.getInt("schemaVersion"),
        recordCount = j.getInt("recordCount"),
        sizeBytes = j.getLong("sizeBytes"),
        checksumSha256 = j.getString("checksumSha256"),
        createdByUserId = j.getString("createdByUserId"),
        createdByName = j.getString("createdByName"),
        createdAt = j.getLong("createdAt")
    )

    private fun encodeWarehouse(w: WarehouseEntity) = JSONObject().apply {
        put("warehouseId", w.warehouseId)
        put("storeId", w.storeId)
        put("code", w.code)
        put("name", w.name)
        put("isDefault", w.isDefault)
        put("isActive", w.isActive)
        put("createdAt", w.createdAt)
        put("updatedAt", w.updatedAt)
    }

    private fun decodeWarehouse(j: JSONObject) = WarehouseEntity(
        warehouseId = j.getString("warehouseId"),
        storeId = j.getString("storeId"),
        code = j.getString("code"),
        name = j.getString("name"),
        isDefault = j.getBoolean("isDefault"),
        isActive = j.getBoolean("isActive"),
        createdAt = j.getLong("createdAt"),
        updatedAt = j.getLong("updatedAt")
    )

    private fun encodeCategory(c: ProductCategoryEntity) = JSONObject().apply {
        put("categoryId", c.categoryId)
        put("storeId", c.storeId)
        put("name", c.name)
        put("description", c.description)
        put("parentCategoryId", c.parentCategoryId ?: JSONObject.NULL)
        put("sortOrder", c.sortOrder)
        put("isActive", c.isActive)
        put("createdAt", c.createdAt)
        put("updatedAt", c.updatedAt)
    }

    private fun decodeCategory(j: JSONObject) = ProductCategoryEntity(
        categoryId = j.getString("categoryId"),
        storeId = j.getString("storeId"),
        name = j.getString("name"),
        description = j.optString("description", ""),
        parentCategoryId = if (j.isNull("parentCategoryId")) null else j.getString("parentCategoryId"),
        sortOrder = j.optInt("sortOrder", 0),
        isActive = j.optBoolean("isActive", true),
        createdAt = j.getLong("createdAt"),
        updatedAt = j.getLong("updatedAt")
    )

    private fun encodeUnit(u: UnitOfMeasureEntity) = JSONObject().apply {
        put("unitId", u.unitId)
        put("storeId", u.storeId)
        put("code", u.code)
        put("nameAr", u.nameAr)
        put("allowFractionalQty", u.allowFractionalQty)
        put("isActive", u.isActive)
        put("createdAt", u.createdAt)
        put("updatedAt", u.updatedAt)
    }

    private fun decodeUnit(j: JSONObject) = UnitOfMeasureEntity(
        unitId = j.getString("unitId"),
        storeId = j.getString("storeId"),
        code = j.getString("code"),
        nameAr = j.getString("nameAr"),
        allowFractionalQty = j.getBoolean("allowFractionalQty"),
        isActive = j.optBoolean("isActive", true),
        createdAt = j.getLong("createdAt"),
        updatedAt = j.getLong("updatedAt")
    )

    private fun encodeProduct(p: ProductEntity) = JSONObject().apply {
        put("productId", p.productId)
        put("storeId", p.storeId)
        put("categoryId", p.categoryId ?: JSONObject.NULL)
        put("sku", p.sku)
        put("name", p.name)
        put("description", p.description)
        put("baseUnitId", p.baseUnitId)
        put("defaultSalePrice", p.defaultSalePrice.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE).toPlainString())
        put("taxRatePercent", p.taxRatePercent?.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)?.toPlainString() ?: JSONObject.NULL)
        put("minStockLevel", WacCalculator.normalizeQty(p.minStockLevel).toPlainString())
        put("trackExpiry", p.trackExpiry)
        put("allowFractionalQty", p.allowFractionalQty)
        put("isActive", p.isActive)
        put("isArchived", p.isArchived)
        put("createdAt", p.createdAt)
        put("updatedAt", p.updatedAt)
    }

    private fun decodeProduct(j: JSONObject) = ProductEntity(
        productId = j.getString("productId"),
        storeId = j.getString("storeId"),
        categoryId = if (j.isNull("categoryId")) null else j.getString("categoryId"),
        sku = j.getString("sku"),
        name = j.getString("name"),
        description = j.optString("description", ""),
        baseUnitId = j.getString("baseUnitId"),
        defaultSalePrice = BigDecimal(j.getString("defaultSalePrice")).setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE),
        taxRatePercent = if (j.isNull("taxRatePercent")) {
            null
        } else {
            BigDecimal(j.getString("taxRatePercent")).setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE)
        },
        minStockLevel = WacCalculator.normalizeQty(BigDecimal(j.getString("minStockLevel"))),
        trackExpiry = j.getBoolean("trackExpiry"),
        allowFractionalQty = j.getBoolean("allowFractionalQty"),
        isActive = j.getBoolean("isActive"),
        isArchived = j.getBoolean("isArchived"),
        createdAt = j.getLong("createdAt"),
        updatedAt = j.getLong("updatedAt")
    )

    private fun encodeConversion(c: ProductUnitConversionEntity) = JSONObject().apply {
        put("conversionId", c.conversionId)
        put("storeId", c.storeId)
        put("productId", c.productId)
        put("unitId", c.unitId)
        put("factorToBase", WacCalculator.normalizeQty(c.factorToBase).toPlainString())
        put("isBaseUnit", c.isBaseUnit)
        put("salePrice", c.salePrice.setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE).toPlainString())
        put("isDefaultPurchaseUnit", c.isDefaultPurchaseUnit)
        put("isDefaultSaleUnit", c.isDefaultSaleUnit)
        put("isActive", c.isActive)
        put("createdAt", c.createdAt)
        put("updatedAt", c.updatedAt)
    }

    private fun decodeConversion(j: JSONObject) = ProductUnitConversionEntity(
        conversionId = j.getString("conversionId"),
        storeId = j.getString("storeId"),
        productId = j.getString("productId"),
        unitId = j.getString("unitId"),
        factorToBase = WacCalculator.normalizeQty(BigDecimal(j.getString("factorToBase"))),
        isBaseUnit = j.getBoolean("isBaseUnit"),
        salePrice = BigDecimal(j.getString("salePrice")).setScale(Money.DEFAULT_SCALE, Money.ROUNDING_MODE),
        isDefaultPurchaseUnit = j.getBoolean("isDefaultPurchaseUnit"),
        isDefaultSaleUnit = j.getBoolean("isDefaultSaleUnit"),
        isActive = j.getBoolean("isActive"),
        createdAt = j.getLong("createdAt"),
        updatedAt = j.getLong("updatedAt")
    )

    private fun encodeBarcode(b: ProductBarcodeEntity) = JSONObject().apply {
        put("barcodeId", b.barcodeId)
        put("storeId", b.storeId)
        put("productId", b.productId)
        put("unitId", b.unitId)
        put("barcode", b.barcode)
        put("isPrimary", b.isPrimary)
        put("createdAt", b.createdAt)
    }

    private fun decodeBarcode(j: JSONObject) = ProductBarcodeEntity(
        barcodeId = j.getString("barcodeId"),
        storeId = j.getString("storeId"),
        productId = j.getString("productId"),
        unitId = j.getString("unitId"),
        barcode = j.getString("barcode"),
        isPrimary = j.getBoolean("isPrimary"),
        createdAt = j.getLong("createdAt")
    )

    private fun encodeBalance(b: StockBalanceEntity) = JSONObject().apply {
        put("storeId", b.storeId)
        put("warehouseId", b.warehouseId)
        put("productId", b.productId)
        put("qtyOnHand", WacCalculator.normalizeQty(b.qtyOnHand).toPlainString())
        put("totalCostValue", WacCalculator.normalizeValue(b.totalCostValue).toPlainString())
        put("avgUnitCost", WacCalculator.normalizeWac(b.avgUnitCost).toPlainString())
        put("lastLedgerSeq", b.lastLedgerSeq)
        put("lastMovementAt", b.lastMovementAt ?: JSONObject.NULL)
        put("updatedAt", b.updatedAt)
    }

    private fun decodeBalance(j: JSONObject) = StockBalanceEntity(
        storeId = j.getString("storeId"),
        warehouseId = j.getString("warehouseId"),
        productId = j.getString("productId"),
        qtyOnHand = WacCalculator.normalizeQty(BigDecimal(j.getString("qtyOnHand"))),
        totalCostValue = WacCalculator.normalizeValue(BigDecimal(j.getString("totalCostValue"))),
        avgUnitCost = WacCalculator.normalizeWac(BigDecimal(j.getString("avgUnitCost"))),
        lastLedgerSeq = j.getLong("lastLedgerSeq"),
        lastMovementAt = if (j.isNull("lastMovementAt")) null else j.getLong("lastMovementAt"),
        updatedAt = j.getLong("updatedAt")
    )

    private fun encodeMovement(m: StockMovementEntity) = JSONObject().apply {
        put("movementId", m.movementId)
        put("storeId", m.storeId)
        put("warehouseId", m.warehouseId)
        put("movementType", m.movementType)
        put("referenceType", m.referenceType)
        put("referenceId", m.referenceId)
        put("idempotencyKey", m.idempotencyKey)
        put("requestHash", m.requestHash)
        put("currencyCode", m.currencyCode)
        put("sourceCurrencyCode", m.sourceCurrencyCode)
        put("exchangeRateId", m.exchangeRateId ?: JSONObject.NULL)
        put("exchangeRateToBase", WacCalculator.normalizeRate(m.exchangeRateToBase).toPlainString())
        put("totalCostValue", WacCalculator.normalizeValue(m.totalCostValue).toPlainString())
        put("notes", m.notes)
        put("createdByUserId", m.createdByUserId)
        put("createdByName", m.createdByName)
        put("movementTimestamp", m.movementTimestamp)
        put("createdAt", m.createdAt)
    }

    private fun decodeMovement(j: JSONObject): StockMovementEntity {
        val type = StockMovementType.fromName(j.getString("movementType"))
        return StockMovementEntity(
            movementId = j.getString("movementId"),
            storeId = j.getString("storeId"),
            warehouseId = j.getString("warehouseId"),
            movementType = type.name,
            referenceType = j.getString("referenceType"),
            referenceId = j.getString("referenceId"),
            idempotencyKey = j.getString("idempotencyKey"),
            requestHash = j.getString("requestHash"),
            currencyCode = Currency.fromCode(j.getString("currencyCode")).code,
            sourceCurrencyCode = Currency.fromCode(j.getString("sourceCurrencyCode")).code,
            exchangeRateId = if (j.isNull("exchangeRateId")) null else j.getString("exchangeRateId"),
            exchangeRateToBase = WacCalculator.normalizeRate(BigDecimal(j.getString("exchangeRateToBase"))),
            totalCostValue = WacCalculator.normalizeValue(BigDecimal(j.getString("totalCostValue"))),
            notes = j.optString("notes", ""),
            createdByUserId = j.getString("createdByUserId"),
            createdByName = j.getString("createdByName"),
            movementTimestamp = j.getLong("movementTimestamp"),
            createdAt = j.getLong("createdAt")
        )
    }

    private fun encodeMovementLine(l: StockMovementLineEntity) = JSONObject().apply {
        put("lineId", l.lineId)
        put("movementId", l.movementId)
        put("storeId", l.storeId)
        put("warehouseId", l.warehouseId)
        put("productId", l.productId)
        put("ledgerSeq", l.ledgerSeq)
        put("direction", l.direction)
        put("inputUnitId", l.inputUnitId)
        put("inputQty", WacCalculator.normalizeQty(l.inputQty).toPlainString())
        put("unitFactorToBase", WacCalculator.normalizeQty(l.unitFactorToBase).toPlainString())
        put("baseQtyDelta", WacCalculator.normalizeQty(l.baseQtyDelta).toPlainString())
        put("unitCostBase", WacCalculator.normalizeWac(l.unitCostBase).toPlainString())
        put("lineTotalCostBase", WacCalculator.normalizeValue(l.lineTotalCostBase).toPlainString())
        put("qtyBefore", WacCalculator.normalizeQty(l.qtyBefore).toPlainString())
        put("qtyAfter", WacCalculator.normalizeQty(l.qtyAfter).toPlainString())
        put("valueBefore", WacCalculator.normalizeValue(l.valueBefore).toPlainString())
        put("valueAfter", WacCalculator.normalizeValue(l.valueAfter).toPlainString())
        put("wacBefore", WacCalculator.normalizeWac(l.wacBefore).toPlainString())
        put("wacAfter", WacCalculator.normalizeWac(l.wacAfter).toPlainString())
        put("batchNumber", l.batchNumber ?: JSONObject.NULL)
        put("expiryDateEpochDay", l.expiryDateEpochDay ?: JSONObject.NULL)
        put("createdAt", l.createdAt)
    }

    private fun decodeMovementLine(j: JSONObject): StockMovementLineEntity {
        val dir = StockDirection.fromName(j.getString("direction"))
        return StockMovementLineEntity(
            lineId = j.getString("lineId"),
            movementId = j.getString("movementId"),
            storeId = j.getString("storeId"),
            warehouseId = j.getString("warehouseId"),
            productId = j.getString("productId"),
            ledgerSeq = j.getLong("ledgerSeq"),
            direction = dir.name,
            inputUnitId = j.getString("inputUnitId"),
            inputQty = WacCalculator.normalizeQty(BigDecimal(j.getString("inputQty"))),
            unitFactorToBase = WacCalculator.normalizeQty(BigDecimal(j.getString("unitFactorToBase"))),
            baseQtyDelta = WacCalculator.normalizeQty(BigDecimal(j.getString("baseQtyDelta"))),
            unitCostBase = WacCalculator.normalizeWac(BigDecimal(j.getString("unitCostBase"))),
            lineTotalCostBase = WacCalculator.normalizeValue(BigDecimal(j.getString("lineTotalCostBase"))),
            qtyBefore = WacCalculator.normalizeQty(BigDecimal(j.getString("qtyBefore"))),
            qtyAfter = WacCalculator.normalizeQty(BigDecimal(j.getString("qtyAfter"))),
            valueBefore = WacCalculator.normalizeValue(BigDecimal(j.getString("valueBefore"))),
            valueAfter = WacCalculator.normalizeValue(BigDecimal(j.getString("valueAfter"))),
            wacBefore = WacCalculator.normalizeWac(BigDecimal(j.getString("wacBefore"))),
            wacAfter = WacCalculator.normalizeWac(BigDecimal(j.getString("wacAfter"))),
            batchNumber = if (j.isNull("batchNumber")) null else j.getString("batchNumber"),
            expiryDateEpochDay = if (j.isNull("expiryDateEpochDay")) null else j.getLong("expiryDateEpochDay"),
            createdAt = j.getLong("createdAt")
        )
    }

    private fun encodeBatch(b: ProductBatchEntity) = JSONObject().apply {
        put("batchId", b.batchId)
        put("storeId", b.storeId)
        put("warehouseId", b.warehouseId)
        put("productId", b.productId)
        put("batchNumber", b.batchNumber)
        put("expiryDateEpochDay", b.expiryDateEpochDay)
        put("qtyRemaining", WacCalculator.normalizeQty(b.qtyRemaining).toPlainString())
        put("createdAt", b.createdAt)
        put("updatedAt", b.updatedAt)
    }

    private fun decodeBatch(j: JSONObject) = ProductBatchEntity(
        batchId = j.getString("batchId"),
        storeId = j.getString("storeId"),
        warehouseId = j.getString("warehouseId"),
        productId = j.getString("productId"),
        batchNumber = j.getString("batchNumber"),
        expiryDateEpochDay = j.getLong("expiryDateEpochDay"),
        qtyRemaining = WacCalculator.normalizeQty(BigDecimal(j.getString("qtyRemaining"))),
        createdAt = j.getLong("createdAt"),
        updatedAt = j.getLong("updatedAt")
    )
}
