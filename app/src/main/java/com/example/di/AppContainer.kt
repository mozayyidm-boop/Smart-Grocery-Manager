package com.example.di

import android.content.Context
import com.example.core.feedback.FeedbackManager
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.repository.AuditLogRepositoryImpl
import com.example.data.repository.BackupRepositoryImpl
import com.example.data.repository.CurrencyRepositoryImpl
import com.example.data.repository.InventoryRepositoryImpl
import com.example.data.repository.SettingsRepositoryImpl
import com.example.data.repository.StoreRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.repository.AuditLogRepository
import com.example.domain.repository.BackupRepository
import com.example.domain.repository.CurrencyRepository
import com.example.domain.repository.InventoryRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UserRepository
import com.example.domain.usecase.BackupRestoreUseCase
import com.example.domain.usecase.InitializeStoreUseCase
import com.example.domain.usecase.ManageUsersUseCase
import com.example.domain.usecase.UpdateStoreAndSettingsUseCase

/**
 * حاوية حقن الاعتماديات بالحقن المباشر عبر البنّاء (Constructor Injection).
 *
 * حماية معمارية (Phase 7.1-C):
 * - تم إخفاء مقبض [SmartGroceryDatabase] خلف [DatabaseHolder] الخاص (private) داخل الحاوية
 *   لمنع أي طبقة UI أو مستهلك خارجي من الوصول المباشر إلى DAOs وتجاوز سياسات RBAC.
 */
class AppContainer(
    context: Context,
    databaseOverride: SmartGroceryDatabase? = null,
    databaseReopenFactory: ((Context, String) -> SmartGroceryDatabase)? = null
) {
    private val appContext = context.applicationContext

    private val databaseHolder: DatabaseHolder = DatabaseHolder(
        context = appContext,
        initialDatabase = databaseOverride,
        reopenFactory = databaseReopenFactory
    )

    val feedbackManager: FeedbackManager = FeedbackManager()

    val storeRepository: StoreRepository = StoreRepositoryImpl(databaseHolder)
    val currencyRepository: CurrencyRepository = CurrencyRepositoryImpl(databaseHolder)
    val userRepository: UserRepository = UserRepositoryImpl(databaseHolder)
    val settingsRepository: SettingsRepository = SettingsRepositoryImpl(databaseHolder)
    val auditLogRepository: AuditLogRepository = AuditLogRepositoryImpl(databaseHolder)
    val backupRepository: BackupRepository = BackupRepositoryImpl(appContext, databaseHolder)
    val inventoryRepository: InventoryRepository = InventoryRepositoryImpl(databaseHolder)

    val initializeStoreUseCase: InitializeStoreUseCase = InitializeStoreUseCase(storeRepository)
    val manageUsersUseCase: ManageUsersUseCase = ManageUsersUseCase(
        userRepository = userRepository,
        settingsRepository = settingsRepository,
        auditLogRepository = auditLogRepository
    )
    val updateStoreAndSettingsUseCase: UpdateStoreAndSettingsUseCase = UpdateStoreAndSettingsUseCase(
        storeRepository = storeRepository,
        currencyRepository = currencyRepository,
        settingsRepository = settingsRepository,
        auditLogRepository = auditLogRepository
    )
    val backupRestoreUseCase: BackupRestoreUseCase = BackupRestoreUseCase(
        backupRepository = backupRepository,
        auditLogRepository = auditLogRepository
    )

    internal fun closeDatabase() {
        runCatching { databaseHolder.db.close() }
    }
}
