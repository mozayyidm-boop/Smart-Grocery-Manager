package com.example.domain.repository

import com.example.core.result.AppResult
import com.example.data.local.security.OobVerifierHealth
import com.example.domain.model.AppSettings
import com.example.domain.model.AuditEntityType
import com.example.domain.model.AuditLog
import com.example.domain.model.BackupMetadata
import com.example.domain.model.BackupOperationType
import com.example.domain.model.BackupPayload
import com.example.domain.model.Currency
import com.example.domain.model.ExchangeRateRecord
import com.example.domain.model.Store
import com.example.domain.model.StoreCurrencyConfig
import com.example.domain.model.UserAccount
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.math.BigDecimal

interface StoreRepository {
    fun observeActiveStore(): Flow<Store?>
    suspend fun getActiveStore(): Store?
    suspend fun hasConfiguredStore(): Boolean
    suspend fun initializeStoreAtomically(
        store: Store,
        ownerAccount: UserAccount,
        initialSettings: AppSettings,
        initialCurrencies: List<StoreCurrencyConfig>,
        initialExchangeRates: List<ExchangeRateRecord>,
        initialAuditLog: AuditLog
    ): AppResult<Store>
    suspend fun updateStore(store: Store): AppResult<Unit>

    /**
     * تحديث ذري موحّد للمتجر + العملات + نسخ أسعار الصرف التاريخية + إعدادات النظام + سجل التدقيق
     * ضمن معاملة Room واحدة، مع منع تغيير العملة الأساسية بعد تسجيل أول حركة مخزون.
     */
    suspend fun updateStoreCurrenciesAndSettingsAtomically(
        existingStore: Store,
        updatedStore: Store,
        updatedSettings: AppSettings,
        enabledSecondaryCurrencies: Set<Currency>,
        ratesToBase: Map<Currency, BigDecimal>,
        actor: UserAccount,
        exchangeRateNotes: String,
        effectiveTimestamp: Long,
        settingsAuditLog: AuditLog
    ): AppResult<Int>
}

interface CurrencyRepository {
    fun observeStoreCurrencies(storeId: String): Flow<List<StoreCurrencyConfig>>
    suspend fun getStoreCurrencies(storeId: String): List<StoreCurrencyConfig>
    fun observeActiveExchangeRates(storeId: String): Flow<List<ExchangeRateRecord>>
    suspend fun getActiveExchangeRates(storeId: String): List<ExchangeRateRecord>
    fun observeExchangeRateHistory(storeId: String, limit: Int = 50): Flow<List<ExchangeRateRecord>>
    suspend fun getHistoricalRateAt(
        storeId: String,
        fromCurrency: Currency,
        toBaseCurrency: Currency,
        atTimestamp: Long
    ): ExchangeRateRecord?
    suspend fun getRateById(rateId: String): ExchangeRateRecord?
    /**
     * يحفظ العملات المفعّلة ويدرج نسخاً جديدة فقط لأسعار الصرف المتغيرة،
     * مع إغلاق النسخ السابقة بـ [effectiveTo] دون تعديل أو حذف أي سجل تاريخي.
     * يُرجع عدد نسخ أسعار الصرف الجديدة التي أضيفت فعلياً.
     */
    suspend fun saveCurrenciesAndAppendRates(
        storeId: String,
        baseCurrency: Currency,
        enabledSecondaryCurrencies: Set<Currency>,
        ratesToBase: Map<Currency, BigDecimal>,
        actor: UserAccount,
        notes: String,
        effectiveTimestamp: Long
    ): AppResult<Int>
}

interface UserRepository {
    fun observeUsersByStore(storeId: String): Flow<List<UserAccount>>
    fun observeActiveUser(storeId: String): Flow<UserAccount?>
    suspend fun getActiveUser(storeId: String): UserAccount?
    suspend fun getUserById(userId: String): UserAccount?
    suspend fun getUserByUsername(storeId: String, username: String): UserAccount?
    suspend fun createUser(user: UserAccount): AppResult<Unit>
    suspend fun updateUserStatus(userId: String, isActive: Boolean): AppResult<Unit>
    suspend fun switchActiveSession(storeId: String, targetUserId: String, loginTimestamp: Long): AppResult<Unit>
    suspend fun switchActiveSessionAndUpgradePinIfVerified(
        storeId: String,
        targetUserId: String,
        verifiedRawPin: String,
        loginTimestamp: Long
    ): AppResult<UserAccount>
    suspend fun revokeOwnerRecoveryAccess(storeId: String, ownerUserId: String): AppResult<Unit> =
        AppResult.Success(Unit)
    suspend fun reconcileOwnerRecoveryStore(storeId: String): AppResult<Unit> =
        AppResult.Success(Unit)
}

interface SettingsRepository {
    fun observeSettings(storeId: String): Flow<AppSettings?>
    suspend fun getSettings(storeId: String): AppSettings?
    suspend fun saveSettings(settings: AppSettings): AppResult<Unit>
}

interface AuditLogRepository {
    fun observeLogs(
        actor: UserAccount,
        storeId: String,
        entityTypeFilter: AuditEntityType? = null,
        searchQuery: String = ""
    ): Flow<List<AuditLog>>
    fun observeRecentLogs(actor: UserAccount, storeId: String, limit: Int = 8): Flow<List<AuditLog>>
    fun observeLogCount(actor: UserAccount, storeId: String): Flow<Int>
    suspend fun recordLog(log: AuditLog): AppResult<Unit>
}

interface BackupRepository {
    val currentSchemaVersion: Int
    fun observeRecoveryUnverified(): StateFlow<Boolean>
    fun observeOobVerifierHealth(): StateFlow<OobVerifierHealth> = MutableStateFlow(OobVerifierHealth.HEALTHY)
    fun observeBackupHistory(storeId: String): Flow<List<BackupMetadata>>
    fun observeLatestBackup(storeId: String): Flow<BackupMetadata?>
    suspend fun buildBackupPayload(storeId: String, actor: UserAccount): AppResult<BackupPayload>
    suspend fun saveLocalSnapshot(
        storeId: String,
        actor: UserAccount
    ): AppResult<BackupMetadata>
    suspend fun recordExportedBackup(
        storeId: String,
        fileName: String,
        payload: BackupPayload,
        actor: UserAccount
    ): AppResult<BackupMetadata>
    suspend fun restoreFromJson(
        jsonContent: String,
        sourceFileName: String,
        actor: UserAccount
    ): AppResult<BackupMetadata>
    suspend fun emergencyRestoreFromJson(
        jsonContent: String,
        sourceFileName: String,
        ownerPin: String,
        storeId: String? = null
    ): AppResult<BackupMetadata>
    suspend fun emergencyRestoreFromRollback(
        ownerPin: String,
        storeId: String? = null
    ): AppResult<BackupMetadata>
    suspend fun reinitializeOwnerRecoveryStore(
        storeId: String,
        actor: UserAccount,
        enteredOwnerPin: String
    ): AppResult<Unit>
    fun hasPreservedRollbackArtifact(): Boolean
    suspend fun inspectPreservedRollbackArtifact(): Boolean = hasPreservedRollbackArtifact()
    suspend fun resolveRecoveryStoreIdOutOfBand(): String? = null
    suspend fun readLocalSnapshotJson(fileName: String): AppResult<String>
    suspend fun recordBackupMetadata(metadata: BackupMetadata, operationType: BackupOperationType): AppResult<Unit>
}
