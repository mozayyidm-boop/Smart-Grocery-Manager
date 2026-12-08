package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.local.entity.AppSettingEntity
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.BackupRecordEntity
import com.example.data.local.entity.ExchangeRateHistoryEntity
import com.example.data.local.entity.StoreCurrencyEntity
import com.example.data.local.entity.StoreEntity
import com.example.data.local.entity.UserAccountEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface StoreDao {
    @Query("SELECT * FROM stores WHERE is_active = 1 ORDER BY created_at ASC LIMIT 1")
    fun observeActiveStore(): Flow<StoreEntity?>

    @Query("SELECT * FROM stores WHERE is_active = 1 ORDER BY created_at ASC LIMIT 1")
    suspend fun getActiveStore(): StoreEntity?

    @Query("SELECT * FROM stores WHERE store_id = :storeId LIMIT 1")
    suspend fun getStoreById(storeId: String): StoreEntity?

    @Query("SELECT COUNT(*) FROM stores WHERE is_active = 1")
    suspend fun countActiveStores(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStore(store: StoreEntity)

    @Update
    suspend fun updateStore(store: StoreEntity)

    @Query("DELETE FROM stores")
    suspend fun clearAll()
}

@Dao
interface CurrencyDao {
    @Query("SELECT * FROM store_currencies WHERE store_id = :storeId ORDER BY is_base_currency DESC, currency_code ASC")
    fun observeStoreCurrencies(storeId: String): Flow<List<StoreCurrencyEntity>>

    @Query("SELECT * FROM store_currencies WHERE store_id = :storeId ORDER BY is_base_currency DESC, currency_code ASC")
    suspend fun getStoreCurrencies(storeId: String): List<StoreCurrencyEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStoreCurrencies(currencies: List<StoreCurrencyEntity>)

    @Query("DELETE FROM store_currencies WHERE store_id = :storeId")
    suspend fun clearStoreCurrencies(storeId: String)

    @Query(
        """
        SELECT * FROM exchange_rate_history
        WHERE store_id = :storeId AND effective_to IS NULL
        ORDER BY from_currency_code ASC
        """
    )
    fun observeActiveExchangeRates(storeId: String): Flow<List<ExchangeRateHistoryEntity>>

    @Query(
        """
        SELECT * FROM exchange_rate_history
        WHERE store_id = :storeId AND effective_to IS NULL
        ORDER BY from_currency_code ASC
        """
    )
    suspend fun getActiveExchangeRates(storeId: String): List<ExchangeRateHistoryEntity>

    @Query(
        """
        SELECT * FROM exchange_rate_history
        WHERE store_id = :storeId
        ORDER BY effective_from DESC, created_at DESC
        LIMIT :limit
        """
    )
    fun observeExchangeRateHistory(storeId: String, limit: Int): Flow<List<ExchangeRateHistoryEntity>>

    @Query("SELECT * FROM exchange_rate_history WHERE store_id = :storeId ORDER BY effective_from ASC")
    suspend fun getAllExchangeRateHistoryForStore(storeId: String): List<ExchangeRateHistoryEntity>

    @Query("SELECT * FROM exchange_rate_history WHERE rate_id = :rateId LIMIT 1")
    suspend fun getRateById(rateId: String): ExchangeRateHistoryEntity?

    /**
     * استرجاع سعر الصرف التاريخي الساري في لحظة زمنية محددة (effective_from <= atTimestamp)
     * بحيث تبقى أي فواتير أو قيود قديمة مرتبطة بسعر صرفها التاريخي الدقيق مهما تغير السعر لاحقاً.
     */
    @Query(
        """
        SELECT * FROM exchange_rate_history
        WHERE store_id = :storeId
          AND from_currency_code = :fromCurrencyCode
          AND to_base_currency_code = :toBaseCurrencyCode
          AND effective_from <= :atTimestamp
          AND (effective_to IS NULL OR effective_to > :atTimestamp)
        ORDER BY effective_from DESC
        LIMIT 1
        """
    )
    suspend fun getHistoricalRateAt(
        storeId: String,
        fromCurrencyCode: String,
        toBaseCurrencyCode: String,
        atTimestamp: Long
    ): ExchangeRateHistoryEntity?

    /**
     * إغلاق فترة سريان السعر النشط فقط دون تعديل قيمته المالية أو حذفه.
     */
    @Query("UPDATE exchange_rate_history SET effective_to = :effectiveTo WHERE rate_id = :rateId AND effective_to IS NULL")
    suspend fun closeActiveRate(rateId: String, effectiveTo: Long)

    @Query("UPDATE exchange_rate_history SET effective_to = :effectiveTo WHERE store_id = :storeId AND effective_to IS NULL")
    suspend fun closeAllActiveRatesForStore(storeId: String, effectiveTo: Long)

    /**
     * إدراج نسخة جديدة فقط (ABORT يمنع استبدال أو تعديل أي سعر صرف تاريخي مسجل).
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertExchangeRate(rate: ExchangeRateHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAllExchangeRates(rates: List<ExchangeRateHistoryEntity>)
}

@Dao
interface UserDao {
    @Query("SELECT * FROM user_accounts WHERE store_id = :storeId ORDER BY created_at ASC")
    fun observeUsersByStore(storeId: String): Flow<List<UserAccountEntity>>

    @Query("SELECT * FROM user_accounts WHERE store_id = :storeId ORDER BY created_at ASC")
    suspend fun getUsersByStore(storeId: String): List<UserAccountEntity>

    @Query("SELECT * FROM user_accounts WHERE store_id = :storeId AND is_current_session = 1 LIMIT 1")
    fun observeActiveUser(storeId: String): Flow<UserAccountEntity?>

    @Query("SELECT * FROM user_accounts WHERE store_id = :storeId AND is_current_session = 1 LIMIT 1")
    suspend fun getActiveUser(storeId: String): UserAccountEntity?

    @Query("SELECT * FROM user_accounts WHERE user_id = :userId LIMIT 1")
    suspend fun getUserById(userId: String): UserAccountEntity?

    @Query("SELECT * FROM user_accounts WHERE store_id = :storeId AND LOWER(username) = LOWER(:username) LIMIT 1")
    suspend fun getUserByUsername(storeId: String, username: String): UserAccountEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertUser(user: UserAccountEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(users: List<UserAccountEntity>)

    @Query("UPDATE user_accounts SET is_active = :isActive WHERE user_id = :userId")
    suspend fun updateUserStatus(userId: String, isActive: Boolean)

    @Query("UPDATE user_accounts SET is_current_session = 0 WHERE store_id = :storeId")
    suspend fun clearSessionsForStore(storeId: String)

    @Query("UPDATE user_accounts SET is_current_session = 1, last_login_at = :loginTimestamp WHERE user_id = :userId")
    suspend fun activateSession(userId: String, loginTimestamp: Long)

    @Query(
        """
        UPDATE user_accounts
        SET pin_hash = :newPinHash, pin_salt = :newPinSalt
        WHERE user_id = :userId
          AND store_id = :storeId
          AND pin_hash = :expectedOldPinHash
          AND pin_salt = :expectedOldPinSalt
        """
    )
    suspend fun upgradePinHashIfMatches(
        storeId: String,
        userId: String,
        expectedOldPinHash: String,
        expectedOldPinSalt: String,
        newPinHash: String,
        newPinSalt: String
    ): Int
}

@Dao
interface SettingsDao {
    @Query("SELECT * FROM app_settings WHERE store_id = :storeId LIMIT 1")
    fun observeSettings(storeId: String): Flow<AppSettingEntity?>

    @Query("SELECT * FROM app_settings WHERE store_id = :storeId LIMIT 1")
    suspend fun getSettings(storeId: String): AppSettingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSettings(settings: AppSettingEntity)
}

@Dao
interface AuditLogDao {
    @Query(
        """
        SELECT * FROM audit_logs
        WHERE store_id = :storeId
          AND (:entityType IS NULL OR entity_type = :entityType)
          AND (:searchQuery = '' OR summary LIKE '%' || :searchQuery || '%' OR actor_name LIKE '%' || :searchQuery || '%' OR action LIKE '%' || :searchQuery || '%')
        ORDER BY timestamp DESC
        """
    )
    fun observeLogs(
        storeId: String,
        entityType: String?,
        searchQuery: String
    ): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs WHERE store_id = :storeId ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecentLogs(storeId: String, limit: Int): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs WHERE store_id = :storeId ORDER BY timestamp ASC")
    suspend fun getAllLogsForStore(storeId: String): List<AuditLogEntity>

    @Query("SELECT COUNT(*) FROM audit_logs WHERE store_id = :storeId")
    fun observeLogCount(storeId: String): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLog(log: AuditLogEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(logs: List<AuditLogEntity>)
}

@Dao
interface BackupRecordDao {
    @Query("SELECT * FROM backup_records WHERE store_id = :storeId ORDER BY created_at DESC")
    fun observeBackupHistory(storeId: String): Flow<List<BackupRecordEntity>>

    @Query("SELECT * FROM backup_records WHERE store_id = :storeId ORDER BY created_at DESC LIMIT 1")
    fun observeLatestBackup(storeId: String): Flow<BackupRecordEntity?>

    @Query("SELECT * FROM backup_records WHERE store_id = :storeId ORDER BY created_at ASC")
    suspend fun getAllBackupsForStore(storeId: String): List<BackupRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBackupRecord(record: BackupRecordEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(records: List<BackupRecordEntity>)
}
