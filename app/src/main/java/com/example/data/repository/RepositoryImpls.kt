package com.example.data.repository

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import com.example.core.money.Money
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.util.ArabicFormatters
import com.example.data.backup.BackupSerializer
import com.example.data.backup.StagedAtomicRestoreEngine
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.DatabaseMigrations
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.ExchangeRateHistoryEntity
import com.example.data.local.entity.StoreCurrencyEntity
import com.example.data.local.entity.UnitOfMeasureEntity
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
import com.example.domain.repository.AuditLogRepository
import com.example.domain.repository.BackupRepository
import com.example.domain.repository.CurrencyRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UserRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.math.BigDecimal

private class AtomicStoreUpdateAbortException(val error: AppResult.Error) : RuntimeException(error.message)

private fun isBaseCurrencyLockTriggerError(error: Throwable): Boolean {
    val msg = generateSequence(error) { it.cause }
        .mapNotNull { it.message }
        .joinToString(" | ")
    return msg.contains("STORE_ERR_BASE_CURRENCY_LOCKED") ||
        msg.contains("CURRENCY_ERR_BASE_CURRENCY_LOCKED")
}

class StoreRepositoryImpl(
    private val databaseHolder: DatabaseHolder
) : StoreRepository {

    private val database: SmartGroceryDatabase
        get() = databaseHolder.db

    override fun observeActiveStore(): Flow<Store?> =
        databaseHolder.observe { db ->
            db.storeDao().observeActiveStore().map { it?.toDomain() }
        }

    override suspend fun getActiveStore(): Store? =
        database.storeDao().getActiveStore()?.toDomain()

    override suspend fun hasConfiguredStore(): Boolean =
        database.storeDao().countActiveStores() > 0

    override suspend fun initializeStoreAtomically(
        store: Store,
        ownerAccount: UserAccount,
        initialSettings: AppSettings,
        initialCurrencies: List<StoreCurrencyConfig>,
        initialExchangeRates: List<ExchangeRateRecord>,
        initialAuditLog: AuditLog
    ): AppResult<Store> = runCatching {
        val enforcedSettings = initialSettings.copy(
            allowNegativeStock = false,
            allowCashierViewCost = false
        )
        database.withTransaction {
            database.storeDao().upsertStore(store.toEntity())
            database.userDao().insertUser(ownerAccount.toEntity())
            database.settingsDao().upsertSettings(enforcedSettings.toEntity())
            if (initialCurrencies.isNotEmpty()) {
                database.currencyDao().upsertStoreCurrencies(initialCurrencies.map { it.toEntity() })
            }
            initialExchangeRates.forEach { rate ->
                database.currencyDao().insertExchangeRate(rate.toEntity())
            }
            // تهيئة المستودع الرئيسي الافتراضي ووحدات القياس القياسية للمتجر الجديد ذرياً
            database.warehouseDao().insertWarehouseIfMissing(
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
            database.unitOfMeasureDao().insertUnitsIfMissing(
                defaultUnitsForStore(store.storeId, store.createdAt, store.updatedAt)
            )
            database.auditLogDao().insertLog(initialAuditLog.toEntity())
        }
        AppResult.Success(store)
    }.getOrElse { error ->
        AppResult.Error(
            message = "حدث خطأ أثناء تأسيس قاعدة البيانات للمتجر.",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }

    override suspend fun updateStore(store: Store): AppResult<Unit> = runCatching {
        database.withTransaction {
            val persisted = database.storeDao().getStoreById(store.storeId)
            if (persisted != null && persisted.currencyCode != store.currency.code) {
                val movementCount = database.stockLedgerDao().countMovementsForStore(store.storeId)
                if (movementCount > 0) {
                    throw AtomicStoreUpdateAbortException(
                        AppResult.Error(
                            message = "لا يمكن تغيير العملة الأساسية للمتجر بعد تسجيل أول حركة مخزون ($movementCount حركة مسجلة).",
                            code = AppErrorCode.CURRENCY_LOCKED
                        )
                    )
                }
            }
            database.storeDao().updateStore(store.toEntity())
        }
        AppResult.Success(Unit)
    }.getOrElse { error ->
        if (error is AtomicStoreUpdateAbortException) return error.error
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

        database.withTransaction {
            // قفل تغيير العملة الأساسية بالتحقق من السجل الفعلي المخزّن في قاعدة البيانات (وليس كائن الذاكرة فقط)
            val persistedStore = database.storeDao().getStoreById(updatedStore.storeId)
            val persistedCurrencyCode = persistedStore?.currencyCode ?: existingStore.currency.code
            if (persistedCurrencyCode != baseCurrency.code) {
                val movementCount = database.stockLedgerDao().countMovementsForStore(updatedStore.storeId)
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
            database.storeDao().updateStore(updatedStore.toEntity())

            // 2. تحديث عملات المتجر وإدراج نسخ أسعار الصرف التاريخية (Append-Only)
            val currencyDao = database.currencyDao()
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
            database.settingsDao().upsertSettings(enforcedSettings.toEntity())

            // 4. توثيق سجل التدقيق ذرياً ضمن نفس المعاملة
            database.auditLogDao().insertLog(settingsAuditLog.toEntity())
            if (appendedCount > 0) {
                val ratesSummary = ratesToBase.entries.joinToString(" | ") { (curr, rate) ->
                    "1 ${curr.code} = ${rate.stripTrailingZeros().toPlainString()} ${baseCurrency.code}"
                }
                database.auditLogDao().insertLog(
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
        AppResult.Success(appendedCount)
    }.getOrElse { error ->
        if (error is AtomicStoreUpdateAbortException) return error.error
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

    private val database: SmartGroceryDatabase
        get() = databaseHolder.db

    override fun observeStoreCurrencies(storeId: String): Flow<List<StoreCurrencyConfig>> =
        databaseHolder.observe { db ->
            db.currencyDao().observeStoreCurrencies(storeId).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getStoreCurrencies(storeId: String): List<StoreCurrencyConfig> =
        database.currencyDao().getStoreCurrencies(storeId).map { it.toDomain() }

    override fun observeActiveExchangeRates(storeId: String): Flow<List<ExchangeRateRecord>> =
        databaseHolder.observe { db ->
            db.currencyDao().observeActiveExchangeRates(storeId).map { list -> list.map { it.toDomain() } }
        }

    override suspend fun getActiveExchangeRates(storeId: String): List<ExchangeRateRecord> =
        database.currencyDao().getActiveExchangeRates(storeId).map { it.toDomain() }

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
        database.currencyDao()
            .getHistoricalRateAt(storeId, fromCurrency.code, toBaseCurrency.code, atTimestamp)
            ?.toDomain()

    override suspend fun getRateById(rateId: String): ExchangeRateRecord? =
        database.currencyDao().getRateById(rateId)?.toDomain()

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

        database.withTransaction {
            val dao = database.currencyDao()
            val persistedStore = database.storeDao().getStoreById(storeId)
            val existingBaseRow = dao.getStoreCurrencies(storeId).firstOrNull { it.isBaseCurrency }
            val currentBaseCode = persistedStore?.currencyCode ?: existingBaseRow?.currencyCode
            if (currentBaseCode != null && currentBaseCode != baseCurrency.code) {
                val movementCount = database.stockLedgerDao().countMovementsForStore(storeId)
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
        AppResult.Success(appendedCount)
    }.getOrElse { error ->
        if (error is AtomicStoreUpdateAbortException) return error.error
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

    private val database: SmartGroceryDatabase
        get() = databaseHolder.db

    override fun observeUsersByStore(storeId: String): Flow<List<UserAccount>> =
        databaseHolder.observe { db ->
            db.userDao().observeUsersByStore(storeId).map { list -> list.map { it.toDomain() } }
        }

    override fun observeActiveUser(storeId: String): Flow<UserAccount?> =
        databaseHolder.observe { db ->
            db.userDao().observeActiveUser(storeId).map { it?.toDomain() }
        }

    override suspend fun getActiveUser(storeId: String): UserAccount? =
        database.userDao().getActiveUser(storeId)?.toDomain()

    override suspend fun getUserById(userId: String): UserAccount? =
        database.userDao().getUserById(userId)?.toDomain()

    override suspend fun getUserByUsername(storeId: String, username: String): UserAccount? =
        database.userDao().getUserByUsername(storeId, username)?.toDomain()

    override suspend fun createUser(user: UserAccount): AppResult<Unit> = runCatching {
        database.userDao().insertUser(user.toEntity())
        AppResult.Success(Unit)
    }.getOrElse { error ->
        AppResult.Error(
            message = "تعذر حفظ حساب المستخدم الجديد. تحقق من عدم تكرار اسم المستخدم.",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }

    override suspend fun updateUserStatus(userId: String, isActive: Boolean): AppResult<Unit> = runCatching {
        database.userDao().updateUserStatus(userId, isActive)
        AppResult.Success(Unit)
    }.getOrElse { error ->
        AppResult.Error(
            message = "تعذر تحديث حالة المستخدم.",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }

    override suspend fun switchActiveSession(
        storeId: String,
        targetUserId: String,
        loginTimestamp: Long
    ): AppResult<Unit> = runCatching {
        database.withTransaction {
            database.userDao().clearSessionsForStore(storeId)
            database.userDao().activateSession(targetUserId, loginTimestamp)
        }
        AppResult.Success(Unit)
    }.getOrElse { error ->
        AppResult.Error(
            message = "تعذر تبديل الجلسة النشطة.",
            code = AppErrorCode.DATABASE_ERROR,
            cause = error
        )
    }
}

class SettingsRepositoryImpl(
    private val databaseHolder: DatabaseHolder
) : SettingsRepository {

    private val database: SmartGroceryDatabase
        get() = databaseHolder.db

    override fun observeSettings(storeId: String): Flow<AppSettings?> =
        databaseHolder.observe { db ->
            db.settingsDao().observeSettings(storeId).map { it?.toDomain() }
        }

    override suspend fun getSettings(storeId: String): AppSettings? =
        database.settingsDao().getSettings(storeId)?.toDomain()

    override suspend fun saveSettings(settings: AppSettings): AppResult<Unit> = runCatching {
        val policyEnforced = settings.copy(
            allowNegativeStock = false,
            allowCashierViewCost = false
        )
        database.settingsDao().upsertSettings(policyEnforced.toEntity())
        AppResult.Success(Unit)
    }.getOrElse { error ->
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

    private val database: SmartGroceryDatabase
        get() = databaseHolder.db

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
        database.auditLogDao().insertLog(log.toEntity())
        AppResult.Success(Unit)
    }.getOrElse { error ->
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

    private val database: SmartGroceryDatabase
        get() = databaseHolder.db

    override val currentSchemaVersion: Int = DatabaseMigrations.CURRENT_VERSION

    private val localSnapshotsDir: File
        get() = File(context.filesDir, "backups").apply { if (!exists()) mkdirs() }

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
            val db = database
            val store = db.storeDao().getStoreById(storeId)
                ?: return@withContext AppResult.Error("تعذر العثور على بيانات المتجر للنسخ الاحتياطي.", AppErrorCode.NOT_FOUND)
            val storeCurrencies = db.currencyDao().getStoreCurrencies(storeId)
            val exchangeRates = db.currencyDao().getAllExchangeRateHistoryForStore(storeId)
            val settings = db.settingsDao().getSettings(storeId)
            val users = db.userDao().getUsersByStore(storeId)
            val logs = db.auditLogDao().getAllLogsForStore(storeId)
            val records = db.backupRecordDao().getAllBackupsForStore(storeId)
            val warehouses = db.warehouseDao().getWarehouses(storeId)
            val categories = db.productCategoryDao().getCategories(storeId)
            val units = db.unitOfMeasureDao().getUnits(storeId)
            val products = db.productDao().getAllProductsForStore(storeId)
            val conversions = db.productDao().getAllConversionsForStore(storeId)
            val barcodes = db.productDao().getAllBarcodesForStore(storeId)
            val balances = db.stockLedgerDao().getAllBalancesForStore(storeId)
            val movements = db.stockLedgerDao().getAllMovementsForStore(storeId)
            val movementLines = db.stockLedgerDao().getAllMovementLinesForStore(storeId)
            val batches = db.stockLedgerDao().getAllBatchesForStore(storeId)
            val now = System.currentTimeMillis()

            val (json, checksum) = BackupSerializer.serialize(
                store = store,
                settings = settings,
                users = users,
                auditLogs = logs,
                backupRecords = records,
                storeCurrencies = storeCurrencies,
                exchangeRates = exchangeRates,
                warehouses = warehouses,
                productCategories = categories,
                unitsOfMeasure = units,
                products = products,
                productUnitConversions = conversions,
                productBarcodes = barcodes,
                stockBalances = balances,
                stockMovements = movements,
                stockMovementLines = movementLines,
                productBatches = batches,
                exportedAt = now
            )

            val fileName = "smart_grocery_${store.storeId}_${ArabicFormatters.formatFileTimestamp(now)}.json"
            val totalCount = 1 +
                storeCurrencies.size +
                exchangeRates.size +
                (if (settings != null) 1 else 0) +
                users.size +
                logs.size +
                records.size +
                warehouses.size +
                categories.size +
                units.size +
                products.size +
                conversions.size +
                barcodes.size +
                balances.size +
                movements.size +
                movementLines.size +
                batches.size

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
            database.backupRecordDao().insertBackupRecord(metadata.toEntity())
            AppResult.Success(metadata)
        }.getOrElse { error ->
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
        database.backupRecordDao().insertBackupRecord(metadata.toEntity())
        AppResult.Success(metadata)
    }.getOrElse { error ->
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
        database.backupRecordDao().insertBackupRecord(metadata.copy(operationType = operationType).toEntity())
        AppResult.Success(Unit)
    }.getOrElse { error ->
        AppResult.Error("تعذر حفظ سجل النسخة الاحتياطية.", AppErrorCode.DATABASE_ERROR, error)
    }
}
