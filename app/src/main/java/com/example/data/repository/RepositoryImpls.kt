package com.example.data.repository

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import com.example.core.money.Money
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.security.PinHasher
import com.example.core.util.ArabicFormatters
import com.example.data.backup.BackupSerializer
import com.example.data.backup.RecoveryJournalManager
import com.example.data.backup.StagedAtomicRestoreEngine
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.DatabaseMigrations
import com.example.data.local.database.RecoveryUnverifiedException
import com.example.data.local.database.StartupVerificationState
import com.example.data.local.security.OobVerifierHealth
import com.example.data.local.security.OwnerPinVerificationResult
import com.example.data.local.security.OwnerRecoveryVerifierStore
import com.example.data.local.security.PreparedReenrollmentEpoch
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
import com.example.data.mapper.toEntity
import com.example.domain.model.AppSettings
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.AuditLog
import com.example.domain.model.BackupMetadata
import com.example.domain.model.BackupOperationType
import com.example.domain.model.BackupPayload
import com.example.domain.model.Currency
import com.example.domain.model.ExchangeRateRecord
import com.example.domain.model.Permission
import com.example.domain.model.Store
import com.example.domain.model.StoreCurrencyConfig
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.AuditLogRepository
import com.example.domain.repository.BackupRepository
import com.example.domain.repository.CurrencyRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UserRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.math.BigDecimal
import java.util.concurrent.ConcurrentHashMap

private class AtomicStoreUpdateAbortException(val error: AppResult.Error) : RuntimeException(error.message)
private class OobSyncAbortException(val error: AppResult.Error) : RuntimeException(error.message, error.cause)

internal fun Throwable.toRecoveryUnverifiedErrorOrNull(): AppResult.Error? {
    val recoveryError = generateSequence(this) { it.cause }
        .filterIsInstance<RecoveryUnverifiedException>()
        .firstOrNull()
    return recoveryError?.let {
        AppResult.Error(
            message = it.message ?: "قاعدة البيانات في حالة تعافٍ غير مُتحقَّق منه (CRITICAL_RECOVERY_UNVERIFIED).",
            code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED,
            cause = it
        )
    }
}

private fun isBaseCurrencyLockTriggerError(error: Throwable): Boolean {
    val msg = generateSequence(error) { it.cause }
        .mapNotNull { it.message }
        .joinToString(" | ")
    return msg.contains("STORE_ERR_BASE_CURRENCY_LOCKED") ||
        msg.contains("CURRENCY_ERR_BASE_CURRENCY_LOCKED")
}

private data class TransactionalBackupSnapshotRead(
    val store: StoreEntity,
    val storeCurrencies: List<StoreCurrencyEntity>,
    val exchangeRates: List<ExchangeRateHistoryEntity>,
    val settings: AppSettingEntity?,
    val users: List<UserAccountEntity>,
    val logs: List<AuditLogEntity>,
    val records: List<BackupRecordEntity>,
    val warehouses: List<WarehouseEntity>,
    val categories: List<ProductCategoryEntity>,
    val units: List<UnitOfMeasureEntity>,
    val products: List<ProductEntity>,
    val conversions: List<ProductUnitConversionEntity>,
    val barcodes: List<ProductBarcodeEntity>,
    val balances: List<StockBalanceEntity>,
    val movements: List<StockMovementEntity>,
    val movementLines: List<StockMovementLineEntity>,
    val batches: List<ProductBatchEntity>
)

class StoreRepositoryImpl(
    private val databaseHolder: DatabaseHolder
) : StoreRepository {

    override fun observeActiveStore(): Flow<Store?> =
        databaseHolder.observe { db ->
            db.storeDao().observeActiveStore().map { it?.toDomain() }
        }

    override suspend fun getActiveStore(): Store? =
        databaseHolder.withDbOperation { db ->
            db.storeDao().getActiveStore()?.toDomain()
        }

    override suspend fun hasConfiguredStore(): Boolean =
        databaseHolder.withDbOperation { db ->
            db.storeDao().countActiveStores() > 0
        }

    override suspend fun initializeStoreAtomically(
        store: Store,
        ownerAccount: UserAccount,
        initialSettings: AppSettings,
        initialCurrencies: List<StoreCurrencyConfig>,
        initialExchangeRates: List<ExchangeRateRecord>,
        initialAuditLog: AuditLog
    ): AppResult<Store> {
        var oobSyncedInsideTx = false
        return runCatching {
            val enforcedSettings = initialSettings.copy(
                allowNegativeStock = false,
                allowCashierViewCost = false
            )
            databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    db.storeDao().upsertStore(store.toEntity())
                    db.userDao().insertUser(ownerAccount.toEntity())
                    db.settingsDao().upsertSettings(enforcedSettings.toEntity())
                    if (initialCurrencies.isNotEmpty()) {
                        db.currencyDao().upsertStoreCurrencies(initialCurrencies.map { it.toEntity() })
                    }
                    initialExchangeRates.forEach { rate ->
                        db.currencyDao().insertExchangeRate(rate.toEntity())
                    }
                    // تهيئة المستودع الرئيسي الافتراضي ووحدات القياس القياسية للمتجر الجديد ذرياً
                    db.warehouseDao().insertWarehouseIfMissing(
                        WarehouseEntity(
                            warehouseId = "WH-MAIN-${store.storeId}",
                            storeId = store.storeId,
                            code = "MAIN",
                            name = "المستودع الرئيسي",
                            isDefault = true,
                            isActive = true,
                            createdAt = store.createdAt,
                            updatedAt = store.updatedAt
                        )
                    )
                    db.unitOfMeasureDao().insertUnitsIfMissing(
                        defaultUnitsForStore(store.storeId, store.createdAt, store.updatedAt)
                    )
                    db.auditLogDao().insertLog(initialAuditLog.toEntity())

                    // B6: تزامن ذري لمخزن تفويض المالك قبل اعتماد المعاملة؛ فشل OOB يتراجع عن تأسيس Room بالكامل
                    val syncRes = OwnerRecoveryVerifierStore.syncOwnerAccount(databaseHolder.appContext, ownerAccount)
                    if (syncRes.isFailure) {
                        throw OobSyncAbortException(
                            AppResult.Error(
                                message = "تعذر تأسيس مخزن تفويض المالك الخارجي؛ تم التراجع عن تأسيس المتجر حفاظاً على الأمان.",
                                code = AppErrorCode.IO_ERROR,
                                cause = syncRes.exceptionOrNull()
                            )
                        )
                    }
                    oobSyncedInsideTx = true
                }
            }
            databaseHolder.updateOobVerifierHealth(OobVerifierHealth.HEALTHY)
            AppResult.Success(store)
        }.getOrElse { error ->
            if (oobSyncedInsideTx) {
                runCatching {
                    OwnerRecoveryVerifierStore.revokeOwner(
                        context = databaseHolder.appContext,
                        storeId = store.storeId,
                        ownerUserId = ownerAccount.userId
                    )
                }
            }
            if (error is CancellationException) throw error
            if (error is OobSyncAbortException) {
                databaseHolder.updateOobVerifierHealth(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT)
                return error.error
            }
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error(
                message = "حدث خطأ أثناء تأسيس قاعدة البيانات للمتجر.",
                code = AppErrorCode.DATABASE_ERROR,
                cause = error
            )
        }
    }

    override suspend fun updateStore(store: Store): AppResult<Unit> = runCatching {
        databaseHolder.withDbOperation { db ->
            db.withTransaction {
                val persisted = db.storeDao().getStoreById(store.storeId)
                if (persisted != null && persisted.currencyCode != store.currency.code) {
                    val movementCount = db.stockLedgerDao().countMovementsForStore(store.storeId)
                    if (movementCount > 0) {
                        throw AtomicStoreUpdateAbortException(
                            AppResult.Error(
                                message = "لا يمكن تغيير العملة الأساسية للمتجر بعد تسجيل أول حركة مخزون ($movementCount حركة مسجلة).",
                                code = AppErrorCode.CURRENCY_LOCKED
                            )
                        )
                    }
                }
                db.storeDao().updateStore(store.toEntity())
            }
        }
        AppResult.Success(Unit)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        if (error is AtomicStoreUpdateAbortException) return error.error
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        if (isBaseCurrencyLockTriggerError(error)) {
            return AppResult.Error(
                message = "العملة الأساسية مقفولة على مستوى قاعدة البيانات بعد تسجيل أول حركة مخزون.",
                code = AppErrorCode.CURRENCY_LOCKED,
                cause = error
            )
        }
        AppResult.Error(
            message = "تعذر تحديث بيانات المتجر في قاعدة البيانات.",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }

    override suspend fun updateStoreCurrenciesAndSettingsAtomically(
        existingStore: Store,
        updatedStore: Store,
        updatedSettings: AppSettings,
        enabledSecondaryCurrencies: Set<Currency>,
        ratesToBase: Map<Currency, BigDecimal>,
        actor: UserAccount,
        exchangeRateNotes: String,
        effectiveTimestamp: Long,
        settingsAuditLog: AuditLog
    ): AppResult<Int> = runCatching {
        val baseCurrency = updatedStore.currency
        val cleanSecondaries = enabledSecondaryCurrencies.filter { it != baseCurrency }.toSet()
        val enforcedSettings = updatedSettings.copy(
            allowNegativeStock = false,
            allowCashierViewCost = false
        )
        var appendedCount = 0

        databaseHolder.withDbOperation { db ->
            db.withTransaction {
                // قفل تغيير العملة الأساسية بالتحقق من السجل الفعلي المخزّن في قاعدة البيانات (وليس كائن الذاكرة فقط)
                val persistedStore = db.storeDao().getStoreById(updatedStore.storeId)
                val persistedCurrencyCode = persistedStore?.currencyCode ?: existingStore.currency.code
                if (persistedCurrencyCode != baseCurrency.code) {
                    val movementCount = db.stockLedgerDao().countMovementsForStore(updatedStore.storeId)
                    if (movementCount > 0) {
                        throw AtomicStoreUpdateAbortException(
                            AppResult.Error(
                                message = "لا يمكن تغيير العملة الأساسية للمتجر بعد تسجيل أول حركة مخزون ($movementCount حركة مسجلة) إلا عبر عملية إعادة تقييم محاسبية مستقلة.",
                                code = AppErrorCode.CURRENCY_LOCKED
                            )
                        )
                    }
                }

                // 1. تحديث سجل المتجر
                db.storeDao().updateStore(updatedStore.toEntity())

                // 2. تحديث عملات المتجر وإدراج نسخ أسعار الصرف التاريخية (Append-Only)
                val currencyDao = db.currencyDao()
                val currencyEntities = Currency.entries.map { currency ->
                    val isBase = currency == baseCurrency
                    val isEnabled = isBase || currency in cleanSecondaries
                    StoreCurrencyEntity(
                        storeId = updatedStore.storeId,
                        currencyCode = currency.code,
                        isBaseCurrency = isBase,
                        isEnabled = isEnabled,
                        updatedAt = effectiveTimestamp
                    )
                }
                currencyDao.upsertStoreCurrencies(currencyEntities)

                val activeRates = currencyDao.getActiveExchangeRates(updatedStore.storeId)
                val baseChanged = activeRates.any { it.toBaseCurrencyCode != baseCurrency.code }

                if (baseChanged) {
                    val transitionTs = maxOf(
                        effectiveTimestamp,
                        (activeRates.maxOfOrNull { it.effectiveFrom } ?: 0L) + 1L
                    )
                    currencyDao.closeAllActiveRatesForStore(updatedStore.storeId, transitionTs)
                    cleanSecondaries.forEach { secondary ->
                        val normalizedRate = ratesToBase[secondary]
                            ?.setScale(CurrencyRepositoryImpl.EXCHANGE_RATE_SCALE, Money.ROUNDING_MODE)
                            ?: throw AtomicStoreUpdateAbortException(
                                AppResult.Error("سعر الصرف مفقود للعملة ${secondary.code}", AppErrorCode.VALIDATION_ERROR)
                            )
                        currencyDao.insertExchangeRate(
                            ExchangeRateHistoryEntity(
                                rateId = ArabicFormatters.generateRecordId("FX"),
                                storeId = updatedStore.storeId,
                                fromCurrencyCode = secondary.code,
                                toBaseCurrencyCode = baseCurrency.code,
                                rateToBase = normalizedRate,
                                effectiveFrom = transitionTs,
                                effectiveTo = null,
                                createdByUserId = actor.userId,
                                createdByName = actor.fullName,
                                notes = exchangeRateNotes,
                                createdAt = transitionTs
                            )
                        )
                        appendedCount++
                    }
                } else {
                    activeRates
                        .filter { Currency.fromCode(it.fromCurrencyCode) !in cleanSecondaries }
                        .forEach { disabledRate ->
                            val closeTs = maxOf(effectiveTimestamp, disabledRate.effectiveFrom + 1L)
                            currencyDao.closeActiveRate(disabledRate.rateId, closeTs)
                        }

                    cleanSecondaries.forEach { secondary ->
                        val normalizedRate = ratesToBase[secondary]
                            ?.setScale(CurrencyRepositoryImpl.EXCHANGE_RATE_SCALE, Money.ROUNDING_MODE)
                            ?: throw AtomicStoreUpdateAbortException(
                                AppResult.Error("سعر الصرف مفقود للعملة ${secondary.code}", AppErrorCode.VALIDATION_ERROR)
                            )

                        val existingActive = activeRates.firstOrNull {
                            it.fromCurrencyCode == secondary.code && it.toBaseCurrencyCode == baseCurrency.code
                        }

                        if (existingActive == null || existingActive.rateToBase.compareTo(normalizedRate) != 0) {
                            val transitionTs = if (existingActive != null) {
                                maxOf(effectiveTimestamp, existingActive.effectiveFrom + 1L)
                            } else {
                                effectiveTimestamp
                            }
                            if (existingActive != null) {
                                currencyDao.closeActiveRate(existingActive.rateId, transitionTs)
                            }
                            currencyDao.insertExchangeRate(
                                ExchangeRateHistoryEntity(
                                    rateId = ArabicFormatters.generateRecordId("FX"),
                                    storeId = updatedStore.storeId,
                                    fromCurrencyCode = secondary.code,
                                    toBaseCurrencyCode = baseCurrency.code,
                                    rateToBase = normalizedRate,
                                    effectiveFrom = transitionTs,
                                    effectiveTo = null,
                                    createdByUserId = actor.userId,
                                    createdByName = actor.fullName,
                                    notes = exchangeRateNotes,
                                    createdAt = transitionTs
                                )
                            )
                            appendedCount++
                        }
                    }
                }

                // 3. تحديث إعدادات النظام
                db.settingsDao().upsertSettings(enforcedSettings.toEntity())

                // 4. توثيق سجل التدقيق ذرياً ضمن نفس المعاملة
                db.auditLogDao().insertLog(settingsAuditLog.toEntity())
                if (appendedCount > 0) {
                    val ratesSummary = ratesToBase.entries.joinToString(" | ") { (curr, rate) ->
                        "1 ${curr.code} = ${rate.stripTrailingZeros().toPlainString()} ${baseCurrency.code}"
                    }
                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            logId = ArabicFormatters.generateRecordId("AUD"),
                            storeId = updatedStore.storeId,
                            actorUserId = actor.userId,
                            actorName = actor.fullName,
                            actorRole = actor.role.name,
                            action = AuditAction.EXCHANGE_RATE_UPDATED.name,
                            entityType = AuditEntityType.CURRENCY.name,
                            entityId = updatedStore.storeId,
                            summary = "تسجيل $appendedCount نسخة سعر صرف جديدة دون المساس بالسجل التاريخي: $ratesSummary",
                            financialAmount = null,
                            timestamp = effectiveTimestamp + 1L
                        )
                    )
                }
            }
        }
        AppResult.Success(appendedCount)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        if (error is AtomicStoreUpdateAbortException) return error.error
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        if (isBaseCurrencyLockTriggerError(error)) {
            return AppResult.Error(
                message = "العملة الأساسية مقفولة على مستوى قاعدة البيانات بعد تسجيل أول حركة مخزون.",
                code = AppErrorCode.CURRENCY_LOCKED,
                cause = error
            )
        }
        AppResult.Error(
            message = "تعذر تنفيذ التحديث الذري لبيانات المتجر والعملات والإعدادات.",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }

    private fun defaultUnitsForStore(storeId: String, createdAt: Long, updatedAt: Long): List<UnitOfMeasureEntity> = listOf(
        UnitOfMeasureEntity("UOM-PCS-$storeId", storeId, "PCS", "حبة", false, true, createdAt, updatedAt),
        UnitOfMeasureEntity("UOM-PACK-$storeId", storeId, "PACK", "باكت", false, true, createdAt, updatedAt),
        UnitOfMeasureEntity("UOM-CTN-$storeId", storeId, "CTN", "كرتون", false, true, createdAt, updatedAt),
        UnitOfMeasureEntity("UOM-KG-$storeId", storeId, "KG", "كيلو", true, true, createdAt, updatedAt),
        UnitOfMeasureEntity("UOM-LTR-$storeId", storeId, "LTR", "لتر", true, true, createdAt, updatedAt)
    )
}

class CurrencyRepositoryImpl(
    private val databaseHolder: DatabaseHolder
) : CurrencyRepository {

    override fun observeStoreCurrencies(storeId: String): Flow<List<StoreCurrencyConfig>> =
        databaseHolder.observe { db ->
            db.currencyDao().observeStoreCurrencies(storeId).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getStoreCurrencies(storeId: String): List<StoreCurrencyConfig> =
        databaseHolder.withDbOperation { db ->
            db.currencyDao().getStoreCurrencies(storeId).map { it.toDomain() }
        }

    override fun observeActiveExchangeRates(storeId: String): Flow<List<ExchangeRateRecord>> =
        databaseHolder.observe { db ->
            db.currencyDao().observeActiveExchangeRates(storeId).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getActiveExchangeRates(storeId: String): List<ExchangeRateRecord> =
        databaseHolder.withDbOperation { db ->
            db.currencyDao().getActiveExchangeRates(storeId).map { it.toDomain() }
        }

    override fun observeExchangeRateHistory(storeId: String, limit: Int): Flow<List<ExchangeRateRecord>> =
        databaseHolder.observe { db ->
            db.currencyDao().observeExchangeRateHistory(storeId, limit).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getHistoricalRateAt(
        storeId: String,
        fromCurrency: Currency,
        toBaseCurrency: Currency,
        atTimestamp: Long
    ): ExchangeRateRecord? =
        databaseHolder.withDbOperation { db ->
            db.currencyDao()
                .getHistoricalRateAt(storeId, fromCurrency.code, toBaseCurrency.code, atTimestamp)
                ?.toDomain()
        }

    override suspend fun getRateById(rateId: String): ExchangeRateRecord? =
        databaseHolder.withDbOperation { db ->
            db.currencyDao().getRateById(rateId)?.toDomain()
        }

    override suspend fun saveCurrenciesAndAppendRates(
        storeId: String,
        baseCurrency: Currency,
        enabledSecondaryCurrencies: Set<Currency>,
        ratesToBase: Map<Currency, BigDecimal>,
        actor: UserAccount,
        notes: String,
        effectiveTimestamp: Long
    ): AppResult<Int> = runCatching {
        val cleanSecondaries = enabledSecondaryCurrencies.filter { it != baseCurrency }.toSet()
        var appendedCount = 0

        databaseHolder.withDbOperation { db ->
            db.withTransaction {
                val dao = db.currencyDao()
                val persistedStore = db.storeDao().getStoreById(storeId)
                val existingBaseRow = dao.getStoreCurrencies(storeId).firstOrNull { it.isBaseCurrency }
                val currentBaseCode = persistedStore?.currencyCode ?: existingBaseRow?.currencyCode
                if (currentBaseCode != null && currentBaseCode != baseCurrency.code) {
                    val movementCount = db.stockLedgerDao().countMovementsForStore(storeId)
                    if (movementCount > 0) {
                        throw AtomicStoreUpdateAbortException(
                            AppResult.Error(
                                message = "لا يمكن تغيير العملة الأساسية في إعدادات العملات بعد تسجيل أول حركة مخزون ($movementCount حركة مسجلة).",
                                code = AppErrorCode.CURRENCY_LOCKED
                            )
                        )
                    }
                }

                val currencyEntities = Currency.entries.map { currency ->
                    val isBase = currency == baseCurrency
                    val isEnabled = isBase || currency in cleanSecondaries
                    StoreCurrencyEntity(
                        storeId = storeId,
                        currencyCode = currency.code,
                        isBaseCurrency = isBase,
                        isEnabled = isEnabled,
                        updatedAt = effectiveTimestamp
                    )
                }
                dao.upsertStoreCurrencies(currencyEntities)

                val activeRates = dao.getActiveExchangeRates(storeId)
                val baseChanged = activeRates.any { it.toBaseCurrencyCode != baseCurrency.code }

                if (baseChanged) {
                    val transitionTs = maxOf(
                        effectiveTimestamp,
                        (activeRates.maxOfOrNull { it.effectiveFrom } ?: 0L) + 1L
                    )
                    dao.closeAllActiveRatesForStore(storeId, transitionTs)
                    cleanSecondaries.forEach { secondary ->
                        val normalizedRate = ratesToBase[secondary]
                            ?.setScale(EXCHANGE_RATE_SCALE, Money.ROUNDING_MODE)
                            ?: error("سعر الصرف مفقود للعملة ${secondary.code}")
                        dao.insertExchangeRate(
                            ExchangeRateHistoryEntity(
                                rateId = ArabicFormatters.generateRecordId("FX"),
                                storeId = storeId,
                                fromCurrencyCode = secondary.code,
                                toBaseCurrencyCode = baseCurrency.code,
                                rateToBase = normalizedRate,
                                effectiveFrom = transitionTs,
                                effectiveTo = null,
                                createdByUserId = actor.userId,
                                createdByName = actor.fullName,
                                notes = notes,
                                createdAt = transitionTs
                            )
                        )
                        appendedCount++
                    }
                } else {
                    // إغلاق أسعار الصرف للعملات التي تم تعطيلها (دون حذف السجلات التاريخية)
                    activeRates
                        .filter { Currency.fromCode(it.fromCurrencyCode) !in cleanSecondaries }
                        .forEach { disabledRate ->
                            val closeTs = maxOf(effectiveTimestamp, disabledRate.effectiveFrom + 1L)
                            dao.closeActiveRate(disabledRate.rateId, closeTs)
                        }

                    // إضافة نسخة تاريخية جديدة فقط عند وجود سعر جديد أو تغيّر القيمة
                    cleanSecondaries.forEach { secondary ->
                        val normalizedRate = ratesToBase[secondary]
                            ?.setScale(EXCHANGE_RATE_SCALE, Money.ROUNDING_MODE)
                            ?: error("سعر الصرف مفقود للعملة ${secondary.code}")

                        val existingActive = activeRates.firstOrNull {
                            it.fromCurrencyCode == secondary.code && it.toBaseCurrencyCode == baseCurrency.code
                        }

                        if (existingActive == null || existingActive.rateToBase.compareTo(normalizedRate) != 0) {
                            val transitionTs = if (existingActive != null) {
                                maxOf(effectiveTimestamp, existingActive.effectiveFrom + 1L)
                            } else {
                                effectiveTimestamp
                            }
                            if (existingActive != null) {
                                dao.closeActiveRate(existingActive.rateId, transitionTs)
                            }
                            dao.insertExchangeRate(
                                ExchangeRateHistoryEntity(
                                    rateId = ArabicFormatters.generateRecordId("FX"),
                                    storeId = storeId,
                                    fromCurrencyCode = secondary.code,
                                    toBaseCurrencyCode = baseCurrency.code,
                                    rateToBase = normalizedRate,
                                    effectiveFrom = transitionTs,
                                    effectiveTo = null,
                                    createdByUserId = actor.userId,
                                    createdByName = actor.fullName,
                                    notes = notes,
                                    createdAt = transitionTs
                                )
                            )
                            appendedCount++
                        }
                    }
                }
            }
        }
        AppResult.Success(appendedCount)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        if (error is AtomicStoreUpdateAbortException) return error.error
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        if (error is SQLiteException || isBaseCurrencyLockTriggerError(error)) {
            if (isBaseCurrencyLockTriggerError(error)) {
                return AppResult.Error(
                    message = "العملة الأساسية مقفولة على مستوى قاعدة البيانات بعد تسجيل أول حركة مخزون.",
                    code = AppErrorCode.CURRENCY_LOCKED,
                    cause = error
                )
            }
        }
        AppResult.Error(
            message = "تعذر حفظ إعدادات العملات وأسعار الصرف التاريخية.",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }

    companion object {
        const val EXCHANGE_RATE_SCALE = 6
    }
}

class UserRepositoryImpl(
    private val databaseHolder: DatabaseHolder
) : UserRepository {

    /**
     * نقاط حقن اختبارية فقط لمحاكاة الانقطاع بين تحديث مخزن الاستعادة الخارجي وتحديث Room.
     */
    @Volatile
    internal var beforeRoomStatusUpdateForTests: ((userId: String, isActive: Boolean) -> Unit)? = null

    @Volatile
    internal var beforeOobReactivationForTests: ((userId: String) -> Unit)? = null

    override fun observeUsersByStore(storeId: String): Flow<List<UserAccount>> =
        databaseHolder.observe { db ->
            db.userDao().observeUsersByStore(storeId).map { list -> list.map { it.toDomain() } }
        }

    override fun observeActiveUser(storeId: String): Flow<UserAccount?> =
        databaseHolder.observe { db ->
            db.userDao().observeActiveUser(storeId).map { it?.toDomain() }
        }

    override suspend fun getActiveUser(storeId: String): UserAccount? =
        databaseHolder.withDbOperation { db ->
            db.userDao().getActiveUser(storeId)?.toDomain()
        }

    override suspend fun getUserById(userId: String): UserAccount? =
        databaseHolder.withDbOperation { db ->
            db.userDao().getUserById(userId)?.toDomain()
        }

    override suspend fun getUserByUsername(storeId: String, username: String): UserAccount? =
        databaseHolder.withDbOperation { db ->
            db.userDao().getUserByUsername(storeId, username)?.toDomain()
        }

    override suspend fun createUser(user: UserAccount): AppResult<Unit> {
        var oobSyncedInsideTx = false
        return runCatching {
            if (user.role == UserRole.OWNER && !user.isActive) {
                val revokeRes = OwnerRecoveryVerifierStore.revokeOwner(
                    context = databaseHolder.appContext,
                    storeId = user.storeId,
                    ownerUserId = user.userId
                )
                if (revokeRes.isFailure) {
                    databaseHolder.updateOobVerifierHealth(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT)
                    return AppResult.Error(
                        message = "تعذر تسجيل حالة حظر المالك المعطّل في مخزن الاستعادة الخارجي.",
                        code = AppErrorCode.IO_ERROR,
                        cause = revokeRes.exceptionOrNull()
                    )
                }
            }
            databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    db.userDao().insertUser(user.toEntity())
                    if (user.role == UserRole.OWNER && user.isActive) {
                        val syncRes = OwnerRecoveryVerifierStore.syncOwnerAccount(databaseHolder.appContext, user)
                        if (syncRes.isFailure) {
                            throw OobSyncAbortException(
                                AppResult.Error(
                                    message = "تعذر حفظ تفويض استعادة الطوارئ للمالك؛ تم التراجع عن إنشاء الحساب في قاعدة البيانات.",
                                    code = AppErrorCode.IO_ERROR,
                                    cause = syncRes.exceptionOrNull()
                                )
                            )
                        }
                        oobSyncedInsideTx = true
                    }
                }
            }
            if (user.role == UserRole.OWNER) {
                databaseHolder.updateOobVerifierHealth(OobVerifierHealth.HEALTHY)
            }
            AppResult.Success(Unit)
        }.getOrElse { error ->
            if (oobSyncedInsideTx) {
                runCatching {
                    OwnerRecoveryVerifierStore.revokeOwner(
                        context = databaseHolder.appContext,
                        storeId = user.storeId,
                        ownerUserId = user.userId
                    )
                }
            }
            if (error is CancellationException) throw error
            if (error is OobSyncAbortException) {
                databaseHolder.updateOobVerifierHealth(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT)
                return error.error
            }
            error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
            AppResult.Error(
                message = "تعذر حفظ حساب المستخدم الجديد. تحقق من عدم تكرار اسم المستخدم.",
                code = AppErrorCode.DATABASE_ERROR,
                cause = error
            )
        }
    }

    /**
     * بروتوكول إبطال مغلق الإخفاق (Fail-Closed Revocation — Phase 7.1-C.8-R1):
     * - عند تعطيل مالك (`OWNER`): يُسجَّل الإبطال أولاً ودائماً في [OwnerRecoveryVerifierStore] قبل تعديل Room.
     *   فإن فشل الإبطال الخارجي يُرفض التعديل؛ وإن فشل تحديث Room لاحقاً تبقى استعادة الطوارئ محظورة حتى المصالحة الآمنة.
     * - عند إعادة تفعيل مالك (`OWNER`): يُحدَّث Room أولاً ثم يُعاد قراءة السجل والتحقق الصريح من اتساقه (`OWNER && isActive`)
     *   قبل إعادة تفعيل مخزن الاستعادة الخارجي.
     */
    override suspend fun updateUserStatus(userId: String, isActive: Boolean): AppResult<Unit> = runCatching {
        val existing = databaseHolder.withDbOperation { db ->
            db.userDao().getUserById(userId)
        } ?: return AppResult.Error("الحساب المطلوب غير موجود.", AppErrorCode.NOT_FOUND)

        val isOwner = existing.role == UserRole.OWNER.name
        if (isOwner && !isActive) {
            val revokeRes = OwnerRecoveryVerifierStore.revokeOwner(
                context = databaseHolder.appContext,
                storeId = existing.storeId,
                ownerUserId = existing.userId
            )
            if (revokeRes.isFailure) {
                return AppResult.Error(
                    message = "تعذر تسجيل إبطال صلاحية المالك في مخزن الاستعادة الخارجي؛ أُوقف التعديل حمايةً للأمان.",
                    code = AppErrorCode.IO_ERROR,
                    cause = revokeRes.exceptionOrNull()
                )
            }
            beforeRoomStatusUpdateForTests?.invoke(userId, false)
            databaseHolder.withDbOperation { db ->
                db.userDao().updateUserStatus(userId, false)
            }
            return AppResult.Success(Unit)
        }

        if (isOwner && isActive) {
            beforeRoomStatusUpdateForTests?.invoke(userId, true)
            val confirmedActiveOwner = databaseHolder.withDbOperation { db ->
                db.userDao().updateUserStatus(userId, true)
                db.userDao().getUserById(userId)?.toDomain()
            }
            if (confirmedActiveOwner == null || !confirmedActiveOwner.isActive || confirmedActiveOwner.role != UserRole.OWNER) {
                return AppResult.Error(
                    message = "تعذر التحقق من اتساق تفعيل المالك في قاعدة البيانات؛ تبقى استعادة الطوارئ مقيدة.",
                    code = AppErrorCode.DATABASE_ERROR
                )
            }
            beforeOobReactivationForTests?.invoke(userId)
            val reactivateRes = OwnerRecoveryVerifierStore.reactivateVerifiedOwner(
                context = databaseHolder.appContext,
                verifiedActiveOwner = confirmedActiveOwner
            )
            if (reactivateRes.isFailure) {
                return AppResult.Error(
                    message = "تعذر إعادة تفعيل سجل تفويض الطوارئ بعد التحقق؛ تبقى استعادة الطوارئ مقيدة حتى المصالحة.",
                    code = AppErrorCode.IO_ERROR,
                    cause = reactivateRes.exceptionOrNull()
                )
            }
            return AppResult.Success(Unit)
        }

        databaseHolder.withDbOperation { db ->
            db.userDao().updateUserStatus(userId, isActive)
        }
        AppResult.Success(Unit)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        AppResult.Error(
            message = "تعذر تحديث حالة المستخدم.",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }

    override suspend fun revokeOwnerRecoveryAccess(
        storeId: String,
        ownerUserId: String
    ): AppResult<Unit> = runCatching {
        val revokeRes = OwnerRecoveryVerifierStore.revokeOwner(
            context = databaseHolder.appContext,
            storeId = storeId,
            ownerUserId = ownerUserId
        )
        if (revokeRes.isFailure) {
            return AppResult.Error(
                message = "تعذر إبطال تفويض المالك في مخزن الاستعادة الخارجي.",
                code = AppErrorCode.IO_ERROR,
                cause = revokeRes.exceptionOrNull()
            )
        }
        AppResult.Success(Unit)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        AppResult.Error("تعذر إبطال تفويض المالك في مخزن الاستعادة.", AppErrorCode.IO_ERROR, error)
    }

    override suspend fun reconcileOwnerRecoveryStore(storeId: String): AppResult<Unit> = runCatching {
        val authoritativeUsers = databaseHolder.withDbOperation { db ->
            db.userDao().getUsersByStore(storeId).map { it.toDomain() }
        }
        val reconcileRes = OwnerRecoveryVerifierStore.reconcileStoreOwners(
            context = databaseHolder.appContext,
            storeId = storeId,
            authoritativeUsers = authoritativeUsers
        )
        if (reconcileRes.isFailure) {
            databaseHolder.updateOobVerifierHealth(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT)
            return AppResult.Error(
                message = "تعذر مصالحة مخزن استعادة المالك مع قاعدة البيانات.",
                code = AppErrorCode.IO_ERROR,
                cause = reconcileRes.exceptionOrNull()
            )
        }
        databaseHolder.updateOobVerifierHealth(OobVerifierHealth.HEALTHY)
        AppResult.Success(Unit)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        AppResult.Error("تعذر مصالحة مخزن استعادة المالك.", AppErrorCode.DATABASE_ERROR, error)
    }

    override suspend fun switchActiveSession(
        storeId: String,
        targetUserId: String,
        loginTimestamp: Long
    ): AppResult<Unit> = runCatching {
        databaseHolder.withDbOperation { db ->
            db.withTransaction {
                db.userDao().clearSessionsForStore(storeId)
                db.userDao().activateSession(targetUserId, loginTimestamp)
            }
        }
        AppResult.Success(Unit)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        AppResult.Error(
            message = "تعذر تبديل الجلسة النشطة.",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }

    /**
     * ترقية تلقائية ذرية (CAS) لبصمة PIN من Salted SHA-256 إلى PBKDF2-HMAC-SHA256 مع تبديل الجلسة
     * حصراً بعد التحقق الفعلي من رمز PIN داخل معاملة Room واحدة.
     */
    override suspend fun switchActiveSessionAndUpgradePinIfVerified(
        storeId: String,
        targetUserId: String,
        verifiedRawPin: String,
        loginTimestamp: Long
    ): AppResult<UserAccount> = runCatching {
        val cleanPin = Money.normalizeDigits(verifiedRawPin.trim())
        var upgradedForOob = false
        val switchedAccount = databaseHolder.withDbOperation { db ->
            db.withTransaction {
                val persisted = db.userDao().getUserById(targetUserId)
                    ?: throw AtomicStoreUpdateAbortException(
                        AppResult.Error("الحساب المطلوب غير موجود.", AppErrorCode.NOT_FOUND)
                    )
                if (persisted.storeId != storeId) {
                    throw AtomicStoreUpdateAbortException(
                        AppResult.Error("هذا الحساب لا ينتمي إلى المتجر النشط.", AppErrorCode.PERMISSION_DENIED)
                    )
                }
                if (!persisted.isActive) {
                    throw AtomicStoreUpdateAbortException(
                        AppResult.Error("هذا الحساب معطّل ولا يمكن تسجيل الدخول إليه.", AppErrorCode.AUTHENTICATION_FAILED)
                    )
                }
                if (!PinHasher.verifyPin(cleanPin, persisted.pinSalt, persisted.pinHash)) {
                    throw AtomicStoreUpdateAbortException(
                        AppResult.Error("رمز الدخول (PIN) غير صحيح.", AppErrorCode.AUTHENTICATION_FAILED)
                    )
                }

                var currentEntity = persisted
                if (PinHasher.needsPbkdf2Upgrade(persisted.pinHash)) {
                    val newSalt = PinHasher.generateSaltHex()
                    val newHash = PinHasher.hashPin(cleanPin, newSalt)
                    val casUpdated = db.userDao().upgradePinHashIfMatches(
                        userId = persisted.userId,
                        storeId = storeId,
                        expectedOldPinHash = persisted.pinHash,
                        expectedOldPinSalt = persisted.pinSalt,
                        newPinHash = newHash,
                        newPinSalt = newSalt
                    )
                    if (casUpdated == 1) {
                        currentEntity = persisted.copy(pinHash = newHash, pinSalt = newSalt)
                        upgradedForOob = true
                    } else {
                        currentEntity = db.userDao().getUserById(targetUserId) ?: persisted
                    }
                }

                db.userDao().clearSessionsForStore(storeId)
                db.userDao().activateSession(targetUserId, loginTimestamp)
                currentEntity.toDomain().copy(isCurrentSession = true, lastLoginAt = loginTimestamp)
            }
        }

        // مزامنة مخزن OOB للمالك بعد اعتماد Room دون تعطيل تسجيل الدخول إذا كان Keystore بحاجة إعادة تأسيس (Path A)
        if (upgradedForOob && switchedAccount.role == UserRole.OWNER) {
            val syncRes = OwnerRecoveryVerifierStore.syncOwnerAccount(databaseHolder.appContext, switchedAccount)
            if (syncRes.isSuccess) {
                databaseHolder.updateOobVerifierHealth(OobVerifierHealth.HEALTHY)
            } else {
                databaseHolder.updateOobVerifierHealth(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT)
            }
        }
        AppResult.Success(switchedAccount)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        if (error is AtomicStoreUpdateAbortException) return error.error
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        AppResult.Error(
            message = "تعذر تبديل الجلسة النشطة وترقية تشفير رمز الدخول.",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }
}

class SettingsRepositoryImpl(
    private val databaseHolder: DatabaseHolder
) : SettingsRepository {

    override fun observeSettings(storeId: String): Flow<AppSettings?> =
        databaseHolder.observe { db ->
            db.settingsDao().observeSettings(storeId).map { it?.toDomain() }
        }

    override suspend fun getSettings(storeId: String): AppSettings? =
        databaseHolder.withDbOperation { db ->
            db.settingsDao().getSettings(storeId)?.toDomain()
        }

    override suspend fun saveSettings(settings: AppSettings): AppResult<Unit> = runCatching {
        val policyEnforced = settings.copy(
            allowNegativeStock = false,
            allowCashierViewCost = false
        )
        databaseHolder.withDbOperation { db ->
            db.settingsDao().upsertSettings(policyEnforced.toEntity())
        }
        AppResult.Success(Unit)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        AppResult.Error(
            message = "تعذر حفظ إعدادات التطبيق.",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }
}

class AuditLogRepositoryImpl(
    private val databaseHolder: DatabaseHolder
) : AuditLogRepository {

    override fun observeLogs(
        actor: UserAccount,
        storeId: String,
        entityTypeFilter: AuditEntityType?,
        searchQuery: String
    ): Flow<List<AuditLog>> {
        if (!canViewAuditLog(actor, storeId)) return flowOf(emptyList())
        val canSeeCosts = actor.hasPermission(Permission.VIEW_PRODUCT_COST)
        return databaseHolder.observe { db ->
            db.auditLogDao()
                .observeLogs(storeId, entityTypeFilter?.name, searchQuery.trim())
                .map { list -> list.map { it.toDomain().redactIfNeeded(canSeeCosts) } }
        }
    }

    override fun observeRecentLogs(
        actor: UserAccount,
        storeId: String,
        limit: Int
    ): Flow<List<AuditLog>> {
        if (!canViewAuditLog(actor, storeId)) return flowOf(emptyList())
        val canSeeCosts = actor.hasPermission(Permission.VIEW_PRODUCT_COST)
        return databaseHolder.observe { db ->
            db.auditLogDao().observeRecentLogs(storeId, limit)
                .map { list -> list.map { it.toDomain().redactIfNeeded(canSeeCosts) } }
        }
    }

    override fun observeLogCount(actor: UserAccount, storeId: String): Flow<Int> {
        if (!canViewAuditLog(actor, storeId)) return flowOf(0)
        return databaseHolder.observe { db ->
            db.auditLogDao().observeLogCount(storeId)
        }
    }

    override suspend fun recordLog(log: AuditLog): AppResult<Unit> = runCatching {
        databaseHolder.withDbOperation { db ->
            db.auditLogDao().insertLog(log.toEntity())
        }
        AppResult.Success(Unit)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        AppResult.Error(
            message = "تعذر تسجيل العملية في سجل التدقيق.",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }

    private fun canViewAuditLog(actor: UserAccount, storeId: String): Boolean =
        actor.isActive && actor.storeId == storeId && actor.hasPermission(Permission.VIEW_AUDIT_LOG)

    private fun AuditLog.redactIfNeeded(canSeeCosts: Boolean): AuditLog =
        if (!canSeeCosts && (entityType == AuditEntityType.INVENTORY || entityType == AuditEntityType.PRODUCT)) {
            copy(financialAmount = null)
        } else {
            this
        }
}

class BackupRepositoryImpl(
    private val context: Context,
    private val databaseHolder: DatabaseHolder
) : BackupRepository {

    private data class PathAThrottle(val failedAttempts: Int = 0, val lockedUntilMs: Long = 0L)
    private val pathAThrottleByStore = ConcurrentHashMap<String, PathAThrottle>()

    @Volatile
    internal var beforePathAAuditInsertForTests: (() -> Unit)? = null

    @Volatile
    internal var beforePathACommitForTests: (() -> Unit)? = null

    override val currentSchemaVersion: Int = DatabaseMigrations.CURRENT_VERSION

    private val localSnapshotsDir: File
        get() = File(context.filesDir, "backups").apply { if (!exists()) mkdirs() }

    override fun observeRecoveryUnverified(): StateFlow<Boolean> =
        databaseHolder.isRecoveryUnverified

    override fun observeOobVerifierHealth(): StateFlow<OobVerifierHealth> =
        databaseHolder.oobVerifierHealth

    override fun observeBackupHistory(storeId: String): Flow<List<BackupMetadata>> =
        databaseHolder.observe { db ->
            db.backupRecordDao().observeBackupHistory(storeId).map { list -> list.map { it.toDomain() } }
        }

    override fun observeLatestBackup(storeId: String): Flow<BackupMetadata?> =
        databaseHolder.observe { db ->
            db.backupRecordDao().observeLatestBackup(storeId).map { it?.toDomain() }
        }

    override suspend fun buildBackupPayload(
        storeId: String,
        actor: UserAccount
    ): AppResult<BackupPayload> = withContext(Dispatchers.IO) {
        if (!actor.isActive || actor.storeId != storeId || !actor.hasPermission(Permission.MANAGE_BACKUP)) {
            return@withContext AppResult.Error(
                message = "ليس لديك صلاحية إنشاء أو تصدير النسخ الاحتياطية.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }
        runCatching {
            // قراءة معاملاتية متسقة بالكامل للجداول الـ 17 داخل حاجز التزامن (Zero Torn Reads)
            val snapshotRead = databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    val store = db.storeDao().getStoreById(storeId)
                        ?: return@withTransaction null
                    TransactionalBackupSnapshotRead(
                        store = store,
                        storeCurrencies = db.currencyDao().getStoreCurrencies(storeId),
                        exchangeRates = db.currencyDao().getAllExchangeRateHistoryForStore(storeId),
                        settings = db.settingsDao().getSettings(storeId),
                        users = db.userDao().getUsersByStore(storeId),
                        logs = db.auditLogDao().getAllLogsForStore(storeId),
                        records = db.backupRecordDao().getAllBackupsForStore(storeId),
                        warehouses = db.warehouseDao().getWarehouses(storeId),
                        categories = db.productCategoryDao().getCategories(storeId),
                        units = db.unitOfMeasureDao().getUnits(storeId),
                        products = db.productDao().getAllProductsForStore(storeId),
                        conversions = db.productDao().getAllConversionsForStore(storeId),
                        barcodes = db.productDao().getAllBarcodesForStore(storeId),
                        balances = db.stockLedgerDao().getAllBalancesForStore(storeId),
                        movements = db.stockLedgerDao().getAllMovementsForStore(storeId),
                        movementLines = db.stockLedgerDao().getAllMovementLinesForStore(storeId),
                        batches = db.stockLedgerDao().getAllBatchesForStore(storeId)
                    )
                }
            } ?: return@withContext AppResult.Error(
                "تعذر العثور على بيانات المتجر للنسخ الاحتياطي.",
                AppErrorCode.NOT_FOUND
            )

            val now = System.currentTimeMillis()
            val (json, checksum) = BackupSerializer.serialize(
                store = snapshotRead.store,
                settings = snapshotRead.settings,
                users = snapshotRead.users,
                auditLogs = snapshotRead.logs,
                backupRecords = snapshotRead.records,
                storeCurrencies = snapshotRead.storeCurrencies,
                exchangeRates = snapshotRead.exchangeRates,
                warehouses = snapshotRead.warehouses,
                productCategories = snapshotRead.categories,
                unitsOfMeasure = snapshotRead.units,
                products = snapshotRead.products,
                productUnitConversions = snapshotRead.conversions,
                productBarcodes = snapshotRead.barcodes,
                stockBalances = snapshotRead.balances,
                stockMovements = snapshotRead.movements,
                stockMovementLines = snapshotRead.movementLines,
                productBatches = snapshotRead.batches,
                exportedAt = now
            )

            val fileName = "smart_grocery_${snapshotRead.store.storeId}_${ArabicFormatters.formatFileTimestamp(now)}.json"
            val totalCount = 1 +
                snapshotRead.storeCurrencies.size +
                snapshotRead.exchangeRates.size +
                (if (snapshotRead.settings != null) 1 else 0) +
                snapshotRead.users.size +
                snapshotRead.logs.size +
                snapshotRead.records.size +
                snapshotRead.warehouses.size +
                snapshotRead.categories.size +
                snapshotRead.units.size +
                snapshotRead.products.size +
                snapshotRead.conversions.size +
                snapshotRead.barcodes.size +
                snapshotRead.balances.size +
                snapshotRead.movements.size +
                snapshotRead.movementLines.size +
                snapshotRead.batches.size

            AppResult.Success(
                BackupPayload(
                    jsonContent = json,
                    suggestedFileName = fileName,
                    checksumSha256 = checksum,
                    recordCount = totalCount,
                    schemaVersion = DatabaseMigrations.CURRENT_VERSION
                )
            )
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return@withContext it }
            AppResult.Error(
                message = "فشل تجهيز بيانات النسخة الاحتياطية الكاملة (17 جدولاً).",
                code = AppErrorCode.IO_ERROR,
                cause = error
            )
        }
    }

    override suspend fun saveLocalSnapshot(
        storeId: String,
        actor: UserAccount
    ): AppResult<BackupMetadata> = withContext(Dispatchers.IO) {
        val payloadRes = buildBackupPayload(storeId, actor)
        if (payloadRes is AppResult.Error) return@withContext payloadRes
        val payload = (payloadRes as AppResult.Success).data

        runCatching {
            val outFile = File(localSnapshotsDir, payload.suggestedFileName)
            outFile.writeText(payload.jsonContent, Charsets.UTF_8)

            val metadata = BackupMetadata(
                backupId = ArabicFormatters.generateRecordId("BKP"),
                storeId = storeId,
                fileName = payload.suggestedFileName,
                operationType = BackupOperationType.LOCAL_SNAPSHOT,
                schemaVersion = payload.schemaVersion,
                recordCount = payload.recordCount,
                sizeBytes = outFile.length(),
                checksumSha256 = payload.checksumSha256,
                createdByUserId = actor.userId,
                createdByName = actor.fullName,
                createdAt = System.currentTimeMillis()
            )
            databaseHolder.withDbOperation { db ->
                db.backupRecordDao().insertBackupRecord(metadata.toEntity())
            }
            AppResult.Success(metadata)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            error.toRecoveryUnverifiedErrorOrNull()?.let { return@withContext it }
            AppResult.Error(
                message = "تعذر حفظ اللقطة الاحتياطية المحلية على الجهاز.",
                code = AppErrorCode.IO_ERROR,
                cause = error
            )
        }
    }

    override suspend fun recordExportedBackup(
        storeId: String,
        fileName: String,
        payload: BackupPayload,
        actor: UserAccount
    ): AppResult<BackupMetadata> = runCatching {
        if (!actor.isActive || actor.storeId != storeId || !actor.hasPermission(Permission.MANAGE_BACKUP)) {
            return AppResult.Error("ليس لديك صلاحية توثيق تصدير النسخ الاحتياطية.", AppErrorCode.PERMISSION_DENIED)
        }
        val metadata = BackupMetadata(
            backupId = ArabicFormatters.generateRecordId("BKP"),
            storeId = storeId,
            fileName = fileName,
            operationType = BackupOperationType.EXPORTED_FILE,
            schemaVersion = payload.schemaVersion,
            recordCount = payload.recordCount,
            sizeBytes = payload.jsonContent.toByteArray(Charsets.UTF_8).size.toLong(),
            checksumSha256 = payload.checksumSha256,
            createdByUserId = actor.userId,
            createdByName = actor.fullName,
            createdAt = System.currentTimeMillis()
        )
        databaseHolder.withDbOperation { db ->
            db.backupRecordDao().insertBackupRecord(metadata.toEntity())
        }
        AppResult.Success(metadata)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        AppResult.Error(
            message = "تم التصدير لكن تعذر حفظ سجل النسخة في قاعدة البيانات.",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }

    override suspend fun restoreFromJson(
        jsonContent: String,
        sourceFileName: String,
        actor: UserAccount
    ): AppResult<BackupMetadata> = withContext(Dispatchers.IO) {
        if (!actor.isActive || !actor.hasPermission(Permission.MANAGE_BACKUP)) {
            return@withContext AppResult.Error(
                message = "ليس لديك صلاحية استعادة النسخة الاحتياطية.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }
        val parsedRes = BackupSerializer.deserializeAndVerify(jsonContent)
        if (parsedRes is AppResult.Error) return@withContext parsedRes
        val snapshot = (parsedRes as AppResult.Success).data

        val now = System.currentTimeMillis()
        val restoreMetadata = BackupMetadata(
            backupId = ArabicFormatters.generateRecordId("RST"),
            storeId = snapshot.store.storeId,
            fileName = sourceFileName,
            operationType = BackupOperationType.RESTORED_FILE,
            schemaVersion = snapshot.schemaVersion,
            recordCount = snapshot.totalRecordCount,
            sizeBytes = jsonContent.toByteArray(Charsets.UTF_8).size.toLong(),
            checksumSha256 = snapshot.checksumSha256,
            createdByUserId = actor.userId,
            createdByName = actor.fullName,
            createdAt = now
        )

        when (val stageRes = StagedAtomicRestoreEngine.execute(
            context = context,
            databaseHolder = databaseHolder,
            snapshot = snapshot,
            restoreRecord = restoreMetadata.toEntity()
        )) {
            is AppResult.Success -> AppResult.Success(restoreMetadata)
            is AppResult.Error -> stageRes
        }
    }

    override suspend fun emergencyRestoreFromJson(
        jsonContent: String,
        sourceFileName: String,
        ownerPin: String,
        storeId: String?
    ): AppResult<BackupMetadata> = withContext(Dispatchers.IO) {
        val parsedRes = BackupSerializer.deserializeAndVerify(jsonContent)
        if (parsedRes is AppResult.Error) return@withContext parsedRes
        val snapshot = (parsedRes as AppResult.Success).data

        val journalStoreId = readJournalStoreIdOrNull()
        val requestedStoreId = storeId?.trim()?.takeIf { it.isNotBlank() }
        val targetStoreId = requestedStoreId
            ?: journalStoreId
            ?: OwnerRecoveryVerifierStore.getRegisteredActiveStoreIdOrNull(context)

        // عزل صارم بين المتاجر: يُرفض أي ملف احتياطي لمتجر مختلف قبل أي لمس للقاعدة أو الملفات
        if (requestedStoreId != null && snapshot.store.storeId != requestedStoreId) {
            return@withContext AppResult.Error(
                message = "رفض استعادة الطوارئ: ملف النسخة الاحتياطية ينتمي لمتجر مختلف عن المتجر المطلوب.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }
        if (journalStoreId != null && snapshot.store.storeId != journalStoreId) {
            return@withContext AppResult.Error(
                message = "رفض استعادة الطوارئ: ملف النسخة الاحتياطية لا يطابق متجر سجل التعافي النشط.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }
        if (targetStoreId.isNullOrBlank()) {
            if (OwnerRecoveryVerifierStore.isStoreCompromised(context)) {
                databaseHolder.markRecoveryUnverified()
                return@withContext AppResult.Error(
                    message = "تعذر التحقق من سلامة مخزن تفويض المالك أو مفتاح التشفير؛ تبقى الاستعادة مقفولة.",
                    code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
                )
            }
            return@withContext AppResult.Error(
                message = "رفض استعادة الطوارئ: لا يوجد متجر مفوّض أو سجل مالك صالح للتحقق.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }
        if (snapshot.store.storeId != targetStoreId) {
            return@withContext AppResult.Error(
                message = "رفض استعادة الطوارئ: النسخة الاحتياطية تعود لمتجر مختلف ولا يُسمح بالاستعادة العابرة للمتاجر.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }

        val verification = OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(
            context = context,
            rawPin = ownerPin,
            storeId = targetStoreId
        )
        val verifiedOwner = when (verification) {
            is OwnerPinVerificationResult.Verified -> verification.credential
            is OwnerPinVerificationResult.LockedOut -> {
                val waitSec = ((verification.remainingMs + 999L) / 1000L).coerceAtLeast(1L)
                return@withContext AppResult.Error(
                    message = "تم تجميد محاولات التحقق مؤقتاً لحماية الحساب. يرجى المحاولة بعد $waitSec ثانية.",
                    code = AppErrorCode.PERMISSION_DENIED
                )
            }
            is OwnerPinVerificationResult.VerifierStoreCompromised -> {
                databaseHolder.markRecoveryUnverified()
                return@withContext AppResult.Error(
                    message = "تعذر التحقق من سلامة مخزن تفويض المالك أو مفتاح الحماية؛ تبقى الاستعادة مقفولة (CRITICAL_RECOVERY_UNVERIFIED).",
                    code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
                )
            }
            is OwnerPinVerificationResult.Denied -> {
                return@withContext AppResult.Error(
                    message = "رفض استعادة الطوارئ: رمز الدخول (PIN) غير صحيح أو لا يملك صلاحية مالك لهذا المتجر (RBAC).",
                    code = AppErrorCode.PERMISSION_DENIED
                )
            }
        }

        // التحقق الصريح من ربط المتجر والهوية والدور وحالة التفعيل داخل اللقطة نفسها
        if (verifiedOwner.storeId != snapshot.store.storeId) {
            return@withContext AppResult.Error(
                message = "رفض استعادة الطوارئ: عدم تطابق معرّف المتجر بين تفويض المالك والنسخة الاحتياطية.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }
        val snapshotOwner = snapshot.users.firstOrNull {
            it.userId == verifiedOwner.ownerUserId && it.storeId == snapshot.store.storeId
        }
        if (snapshotOwner == null || snapshotOwner.role != UserRole.OWNER.name || !snapshotOwner.isActive) {
            return@withContext AppResult.Error(
                message = "رفض استعادة الطوارئ: حساب المالك المفوّض غير مطابق أو غير نشط أو لا يحمل دور OWNER في النسخة الاحتياطية.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }

        val now = System.currentTimeMillis()
        val restoreMetadata = BackupMetadata(
            backupId = ArabicFormatters.generateRecordId("RST"),
            storeId = snapshot.store.storeId,
            fileName = sourceFileName,
            operationType = BackupOperationType.RESTORED_FILE,
            schemaVersion = snapshot.schemaVersion,
            recordCount = snapshot.totalRecordCount,
            sizeBytes = jsonContent.toByteArray(Charsets.UTF_8).size.toLong(),
            checksumSha256 = snapshot.checksumSha256,
            createdByUserId = verifiedOwner.ownerUserId,
            createdByName = verifiedOwner.ownerFullName,
            createdAt = now
        )

        when (val stageRes = StagedAtomicRestoreEngine.execute(
            context = context,
            databaseHolder = databaseHolder,
            snapshot = snapshot,
            restoreRecord = restoreMetadata.toEntity()
        )) {
            is AppResult.Success -> AppResult.Success(restoreMetadata)
            is AppResult.Error -> stageRes
        }
    }

    override suspend fun emergencyRestoreFromRollback(
        ownerPin: String,
        storeId: String?
    ): AppResult<BackupMetadata> = withContext(Dispatchers.IO) {
        val journalStoreId = readJournalStoreIdOrNull()
        val requestedStoreId = storeId?.trim()?.takeIf { it.isNotBlank() }
        if (requestedStoreId != null && journalStoreId != null && requestedStoreId != journalStoreId) {
            return@withContext AppResult.Error(
                message = "رفض استعادة ملف التراجع: عدم تطابق معرّف المتجر المطلوب مع سجل التعافي.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }
        val targetStoreId = requestedStoreId
            ?: journalStoreId
            ?: OwnerRecoveryVerifierStore.getRegisteredActiveStoreIdOrNull(context)

        if (targetStoreId.isNullOrBlank()) {
            if (OwnerRecoveryVerifierStore.isStoreCompromised(context)) {
                databaseHolder.markRecoveryUnverified()
                return@withContext AppResult.Error(
                    message = "تعذر التحقق من سلامة مخزن تفويض المالك أو مفتاح الحماية؛ تبقى الاستعادة مقفولة.",
                    code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
                )
            }
            return@withContext AppResult.Error(
                message = "رفض استعادة ملف التراجع: لا يوجد متجر مفوّض للتحقق من المالك.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }

        val verification = OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(
            context = context,
            rawPin = ownerPin,
            storeId = targetStoreId
        )
        val verifiedOwner = when (verification) {
            is OwnerPinVerificationResult.Verified -> verification.credential
            is OwnerPinVerificationResult.LockedOut -> {
                val waitSec = ((verification.remainingMs + 999L) / 1000L).coerceAtLeast(1L)
                return@withContext AppResult.Error(
                    message = "تم تجميد محاولات التحقق مؤقتاً لحماية الحساب. يرجى المحاولة بعد $waitSec ثانية.",
                    code = AppErrorCode.PERMISSION_DENIED
                )
            }
            is OwnerPinVerificationResult.VerifierStoreCompromised -> {
                databaseHolder.markRecoveryUnverified()
                return@withContext AppResult.Error(
                    message = "تعذر التحقق من سلامة مخزن تفويض المالك أو مفتاح الحماية؛ تبقى الاستعادة مقفولة (CRITICAL_RECOVERY_UNVERIFIED).",
                    code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
                )
            }
            is OwnerPinVerificationResult.Denied -> {
                return@withContext AppResult.Error(
                    message = "رفض استعادة الطوارئ من ملف التراجع: رمز الدخول (PIN) للمالك غير صحيح أو غير مصرح به (RBAC).",
                    code = AppErrorCode.PERMISSION_DENIED
                )
            }
        }

        // B7: التقاط الحجم والبصمة الدقيقة لملف التراجع المرشّح قبل تنفيذ الاستعادة التي تحذفه بعد النجاح
        val preCapturedRollback = runCatching {
            val dbName = databaseHolder.databaseName ?: return@runCatching null
            val liveDbFile = context.getDatabasePath(dbName)
            val parentDir = liveDbFile.parentFile ?: context.filesDir
            val journalEntry = RecoveryJournalManager.readJournalOrNull(liveDbFile)
            val candidate = journalEntry?.rollbackFileName?.let { File(parentDir, it) }
                ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
                ?: RecoveryJournalManager.findRollbackFilesFor(liveDbFile, includeZeroByte = false).firstOrNull()
            candidate?.let { file ->
                Triple(file.name, file.length(), RecoveryJournalManager.computeFileSha256OrNull(file))
            }
        }.getOrNull()

        when (
            val res = StagedAtomicRestoreEngine.restoreFromRollbackArtifact(
                context = context,
                databaseHolder = databaseHolder,
                expectedStoreId = verifiedOwner.storeId,
                expectedOwnerUserId = verifiedOwner.ownerUserId
            )
        ) {
            is AppResult.Error -> res
            is AppResult.Success -> {
                val now = System.currentTimeMillis()
                val recoveredStoreId = runCatching {
                    databaseHolder.withDbOperation { db ->
                        db.storeDao().getActiveStore()?.storeId
                    }
                }.getOrNull() ?: verifiedOwner.storeId

                val capturedSize = preCapturedRollback?.second?.takeIf { it > 0L }
                    ?: context.getDatabasePath(databaseHolder.databaseName ?: "").length()
                val capturedHash = preCapturedRollback?.third?.takeIf { it.isNotBlank() }
                    ?: RecoveryJournalManager.computeFileSha256OrNull(
                        context.getDatabasePath(databaseHolder.databaseName ?: "")
                    )
                    ?: "ROLLBACK_VERIFIED"

                val metadata = BackupMetadata(
                    backupId = ArabicFormatters.generateRecordId("RST"),
                    storeId = recoveredStoreId,
                    fileName = res.data.name,
                    operationType = BackupOperationType.RESTORED_FILE,
                    schemaVersion = DatabaseMigrations.CURRENT_VERSION,
                    recordCount = 1,
                    sizeBytes = capturedSize,
                    checksumSha256 = capturedHash,
                    createdByUserId = verifiedOwner.ownerUserId,
                    createdByName = verifiedOwner.ownerFullName,
                    createdAt = now
                )
                runCatching {
                    databaseHolder.withDbOperation { db ->
                        db.backupRecordDao().insertBackupRecord(metadata.toEntity())
                    }
                }
                AppResult.Success(metadata)
            }
        }
    }

    /**
     * المسار (A): إعادة تأسيس مخزن تفويض المالك (Two-Phase Authenticated Keystore Re-enrollment — Phase 7.1-C.8-R2):
     * - محظور قطعياً في المسار (B) (`startupState != READY || isRecoveryUnverified`).
     * - المرحلة 1 (داخل معاملة Room): فحص حي لسلامة القاعدة والـ 16 Trigger + التحقق من المتجر النشط وهوية المالك
     *   والجلسة النشطة ورمز PIN (مع throttle + AuditLog `PERMISSION_DENIED` عند الخطأ) + إدراج `SECURITY_KEY_REENROLLED`
     *   + استدعاء `prepareReenrollmentEpoch` (كتابة `s1_prepared` + `.dat` دون `s2_committed` ودون حذف المفاتيح القديمة).
     * - المرحلة 2 (بعد Room COMMIT فقط): استدعاء `commitPreparedReenrollmentEpoch` لكتابة `s2_committed` ثم حذف المفاتيح القديمة.
     */
    override suspend fun reinitializeOwnerRecoveryStore(
        storeId: String,
        actor: UserAccount,
        enteredOwnerPin: String
    ): AppResult<Unit> = withContext(Dispatchers.IO) {
        if (databaseHolder.startupState.value != StartupVerificationState.READY ||
            databaseHolder.isRecoveryUnverified.value ||
            !databaseHolder.hasOpenDatabase()
        ) {
            return@withContext AppResult.Error(
                message = "يُمنع إعادة تأسيس مخزن تفويض المالك في وضع الاستعادة الطارئة أو قبل التحقق الكامل من سلامة قاعدة البيانات (Path B Blocked).",
                code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
            )
        }
        val cleanStoreId = storeId.trim()
        if (cleanStoreId.isBlank() ||
            actor.role != UserRole.OWNER ||
            !actor.isActive ||
            actor.storeId != cleanStoreId ||
            !actor.hasPermission(Permission.MANAGE_BACKUP)
        ) {
            return@withContext AppResult.Error(
                message = "يتطلب إعادة تأسيس مفتاح الاستعادة حساب المالك النشط للمتجر نفسه.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }

        val now = OwnerRecoveryVerifierStore.clockMs()
        val existingThrottle = pathAThrottleByStore[cleanStoreId] ?: PathAThrottle()
        if (existingThrottle.lockedUntilMs > now) {
            val waitSec = ((existingThrottle.lockedUntilMs - now + 999L) / 1000L).coerceAtLeast(1L)
            return@withContext AppResult.Error(
                message = "تم تجميد محاولات إعادة التأسيس مؤقتاً لحماية الحساب. يرجى المحاولة بعد $waitSec ثانية.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }

        val cleanPin = Money.normalizeDigits(enteredOwnerPin.trim())
        var preparedEpoch: PreparedReenrollmentEpoch? = null
        var pinFailureError: AppResult.Error? = null

        val phase1Res = runCatching {
            databaseHolder.withDbOperation { db ->
                db.withTransaction {
                    if (databaseHolder.startupState.value != StartupVerificationState.READY ||
                        databaseHolder.isRecoveryUnverified.value ||
                        !db.isOpen
                    ) {
                        throw AtomicStoreUpdateAbortException(
                            AppResult.Error(
                                message = "انتقلت قاعدة البيانات إلى حالة غير متحقق منها أثناء إعادة التأسيس.",
                                code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED
                            )
                        )
                    }

                    // 1. فحص حي فوري لسلامة Room (PRAGMA integrity_check + FK + 16 Triggers)
                    try {
                        StagedAtomicRestoreEngine.verifyOpenedDatabaseIntegrity(db.openHelper.writableDatabase)
                    } catch (integrityErr: Exception) {
                        databaseHolder.markRecoveryUnverified()
                        throw AtomicStoreUpdateAbortException(
                            AppResult.Error(
                                message = "رفض إعادة التأسيس: فشل فحص السلامة الحي لقاعدة البيانات: ${integrityErr.message.orEmpty()}",
                                code = AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED,
                                cause = integrityErr
                            )
                        )
                    }

                    // 2. التحقق من المتجر النشط ومالك الجلسة الحالية مباشرةً من Room
                    val activeStore = db.storeDao().getActiveStore()
                    val storeRow = db.storeDao().getStoreById(cleanStoreId)
                    if (activeStore == null || storeRow == null || activeStore.storeId != cleanStoreId || !storeRow.isActive) {
                        throw AtomicStoreUpdateAbortException(
                            AppResult.Error(
                                message = "المتجر المطلوب غير نشط أو غير مطابق للمتجر الحالي في قاعدة البيانات.",
                                code = AppErrorCode.PERMISSION_DENIED
                            )
                        )
                    }

                    val persistedActor = db.userDao().getUserById(actor.userId)
                    if (persistedActor == null ||
                        persistedActor.storeId != cleanStoreId ||
                        persistedActor.role != UserRole.OWNER.name ||
                        !persistedActor.isActive ||
                        !persistedActor.isCurrentSession
                    ) {
                        throw AtomicStoreUpdateAbortException(
                            AppResult.Error(
                                message = "يجب أن يكون المالك مصادَقاً عليه في الجلسة النشطة الحالية لإعادة تأسيس المفتاح.",
                                code = AppErrorCode.PERMISSION_DENIED
                            )
                        )
                    }

                    // 3. التحقق من رمز PIN للمالك (مع Throttle وتوثيق PERMISSION_DENIED في AuditLog عند الخطأ)
                    val pinFormatValid = cleanPin.length in 4..8 && cleanPin.all { it.isDigit() }
                    val pinValid = pinFormatValid && PinHasher.verifyPin(cleanPin, persistedActor.pinSalt, persistedActor.pinHash)
                    if (!pinValid) {
                        val nextAttempts = existingThrottle.failedAttempts + 1
                        val lockoutMs = computePathALockoutMs(nextAttempts)
                        val lockedUntil = if (lockoutMs > 0L) now + lockoutMs else 0L
                        pathAThrottleByStore[cleanStoreId] = PathAThrottle(nextAttempts, lockedUntil)
                        db.auditLogDao().insertLog(
                            AuditLogEntity(
                                logId = ArabicFormatters.generateRecordId("AUD"),
                                storeId = cleanStoreId,
                                actorUserId = persistedActor.userId,
                                actorName = persistedActor.fullName,
                                actorRole = persistedActor.role,
                                action = AuditAction.PERMISSION_DENIED.name,
                                entityType = AuditEntityType.SECURITY.name,
                                entityId = persistedActor.userId,
                                summary = "فشل مصادقة إعادة تأسيس مفتاح استعادة المالك (Path A) بسبب رمز PIN غير صحيح (محاولة #$nextAttempts)",
                                financialAmount = null,
                                timestamp = now
                            )
                        )
                        pinFailureError = if (lockoutMs > 0L) {
                            val waitSec = ((lockoutMs + 999L) / 1000L).coerceAtLeast(1L)
                            AppResult.Error(
                                message = "تم تجميد محاولات إعادة التأسيس مؤقتاً بعد تكرار الخطأ. يرجى المحاولة بعد $waitSec ثانية.",
                                code = AppErrorCode.PERMISSION_DENIED
                            )
                        } else {
                            AppResult.Error(
                                message = "رمز الدخول (PIN) للمالك غير صحيح؛ لم يتم تعديل مفتاح الاستعادة.",
                                code = AppErrorCode.PERMISSION_DENIED
                            )
                        }
                        // نُكمل معاملة Room لكي يُحفظ سجل PERMISSION_DENIED دون لمس Keystore إطلاقاً!
                        return@withTransaction
                    }

                    pathAThrottleByStore.remove(cleanStoreId)

                    // ترقية بصمة PIN إلى PBKDF2 عبر CAS إذا كان المالك لا يزال على SHA-256 القديم
                    if (PinHasher.needsPbkdf2Upgrade(persistedActor.pinHash)) {
                        val newSalt = PinHasher.generateSaltHex()
                        val newHash = PinHasher.hashPin(cleanPin, newSalt)
                        db.userDao().upgradePinHashIfMatches(
                            userId = persistedActor.userId,
                            storeId = cleanStoreId,
                            expectedOldPinHash = persistedActor.pinHash,
                            expectedOldPinSalt = persistedActor.pinSalt,
                            newPinHash = newHash,
                            newPinSalt = newSalt
                        )
                    }

                    // 4. توثيق SECURITY_KEY_REENROLLED داخل Room قبل أي إنشاء مفتاح في Keystore
                    beforePathAAuditInsertForTests?.invoke()
                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            logId = ArabicFormatters.generateRecordId("AUD"),
                            storeId = cleanStoreId,
                            actorUserId = persistedActor.userId,
                            actorName = persistedActor.fullName,
                            actorRole = persistedActor.role,
                            action = AuditAction.SECURITY_KEY_REENROLLED.name,
                            entityType = AuditEntityType.SECURITY.name,
                            entityId = cleanStoreId,
                            summary = "إعادة تأسيس مصادَق عليها لمفتاح ومخزن استعادة المالك (Path A — Key Ratchet v3)",
                            financialAmount = null,
                            timestamp = now
                        )
                    )

                    // 5. تحضير الحقبة الجديدة في OOB (s1_prepared + .dat فقط — بدون s2_committed وبدون حذف المفاتيح القديمة!)
                    val authoritativeUsers = db.userDao().getUsersByStore(cleanStoreId).map { it.toDomain() }
                    val prepareRes = OwnerRecoveryVerifierStore.prepareReenrollmentEpoch(
                        context = context,
                        storeId = cleanStoreId,
                        authoritativeUsers = authoritativeUsers
                    )
                    if (prepareRes.isFailure) {
                        throw OobSyncAbortException(
                            AppResult.Error(
                                message = "تعذر تحضير مفتاح الحقبة الجديدة لإعادة التأسيس؛ تم التراجع عن التوثيق وبقيت المفاتيح القديمة دون حذف.",
                                code = AppErrorCode.IO_ERROR,
                                cause = prepareRes.exceptionOrNull()
                            )
                        )
                    }
                    preparedEpoch = prepareRes.getOrThrow()

                    // نقطة اختبارية لمحاكاة فشل Room COMMIT بعد prepareReenrollmentEpoch
                    beforePathACommitForTests?.invoke()
                }
            }
        }

        if (pinFailureError != null) {
            return@withContext pinFailureError!!
        }

        if (phase1Res.isFailure) {
            val err = phase1Res.exceptionOrNull()!!
            if (err is CancellationException) throw err
            if (err is AtomicStoreUpdateAbortException) return@withContext err.error
            if (err is OobSyncAbortException) {
                databaseHolder.refreshOobVerifierHealth()
                return@withContext err.error
            }
            err.toRecoveryUnverifiedErrorOrNull()?.let { return@withContext it }
            // إذا فشل Room COMMIT بعد prepareReenrollmentEpoch: لا يُكتب s2_committed ولا تُحذف المفاتيح القديمة
            databaseHolder.refreshOobVerifierHealth()
            return@withContext AppResult.Error(
                message = "فشل إتمام معاملة توثيق إعادة التأسيس في قاعدة البيانات؛ لم يُعتمد المفتاح الجديد ولم تُحذف المفاتيح القديمة.",
                code = AppErrorCode.DATABASE_ERROR,
                cause = err
            )
        }

        val readyEpoch = preparedEpoch ?: return@withContext AppResult.Error(
            message = "تعذر استلام بيانات الحقبة المحضّرة بعد اعتماد قاعدة البيانات.",
            code = AppErrorCode.IO_ERROR
        )

        // المرحلة 2 (بعد Room COMMIT فقط): كتابة s2_committed ثم حذف المفاتيح القديمة والملفات السابقة
        val commitRes = OwnerRecoveryVerifierStore.commitPreparedReenrollmentEpoch(
            context = context,
            prepared = readyEpoch
        )
        return@withContext if (commitRes.isSuccess) {
            databaseHolder.updateOobVerifierHealth(OobVerifierHealth.HEALTHY)
            AppResult.Success(Unit)
        } else {
            databaseHolder.refreshOobVerifierHealth()
            AppResult.Error(
                message = "تم توثيق إعادة التأسيس لكن تعذر تثبيت الالتزام النهائي لمخزن المفتاح الخارجي.",
                code = AppErrorCode.IO_ERROR,
                cause = commitRes.exceptionOrNull()
            )
        }
    }

    private fun computePathALockoutMs(failedAttempts: Int): Long {
        if (failedAttempts < OwnerRecoveryVerifierStore.MAX_FAILED_ATTEMPTS_BEFORE_LOCKOUT) return 0L
        val step = (failedAttempts - OwnerRecoveryVerifierStore.MAX_FAILED_ATTEMPTS_BEFORE_LOCKOUT).coerceAtMost(5)
        return (30_000L * (1L shl step)).coerceAtMost(15 * 60_000L)
    }

    override fun hasPreservedRollbackArtifact(): Boolean {
        val dbName = databaseHolder.databaseName ?: return false
        val liveDbFile = context.getDatabasePath(dbName)
        return RecoveryJournalManager.findRollbackFilesFor(liveDbFile, includeZeroByte = false).isNotEmpty()
    }

    override suspend fun inspectPreservedRollbackArtifact(): Boolean = withContext(Dispatchers.IO) {
        hasPreservedRollbackArtifact()
    }

    override suspend fun resolveRecoveryStoreIdOutOfBand(): String? = withContext(Dispatchers.IO) {
        readJournalStoreIdOrNull()
            ?: OwnerRecoveryVerifierStore.getRegisteredActiveStoreIdOrNull(context)
    }

    private fun readJournalStoreIdOrNull(): String? {
        val dbName = databaseHolder.databaseName ?: return null
        val liveDbFile = context.getDatabasePath(dbName)
        return RecoveryJournalManager.readJournalOrNull(liveDbFile)?.storeId?.takeIf { it.isNotBlank() }
    }

    override suspend fun readLocalSnapshotJson(fileName: String): AppResult<String> = withContext(Dispatchers.IO) {
        val safeName = File(fileName).name
        val baseDir = localSnapshotsDir.canonicalFile
        val target = File(baseDir, safeName).canonicalFile
        if (!target.path.startsWith(baseDir.path + File.separator)) {
            return@withContext AppResult.Error(
                message = "مسار ملف اللقطة المحلية غير صالح.",
                code = AppErrorCode.BACKUP_INTEGRITY_ERROR
            )
        }
        if (!target.exists()) {
            return@withContext AppResult.Error(
                message = "ملف اللقطة المحلية غير موجود على الجهاز. استخدم خيار الاستعادة من ملف خارجي.",
                code = AppErrorCode.NOT_FOUND
            )
        }
        runCatching {
            AppResult.Success(target.readText(Charsets.UTF_8))
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            AppResult.Error(
                message = "تعذر قراءة ملف اللقطة المحلية.",
                code = AppErrorCode.IO_ERROR,
                cause = error
            )
        }
    }

    override suspend fun recordBackupMetadata(
        metadata: BackupMetadata,
        operationType: BackupOperationType
    ): AppResult<Unit> = runCatching {
        databaseHolder.withDbOperation { db ->
            db.backupRecordDao().insertBackupRecord(metadata.copy(operationType = operationType).toEntity())
        }
        AppResult.Success(Unit)
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        error.toRecoveryUnverifiedErrorOrNull()?.let { return it }
        AppResult.Error("تعذر حفظ سجل النسخة الاحتياطية.", AppErrorCode.DATABASE_ERROR, error)
    }
}
