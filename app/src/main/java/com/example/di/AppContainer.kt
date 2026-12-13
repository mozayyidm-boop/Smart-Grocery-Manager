package com.example.di

import android.content.Context
import com.example.core.feedback.FeedbackManager
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.database.StartupVerificationState
import com.example.data.local.security.OobVerifierHealth
import com.example.data.repository.AuditLogRepositoryImpl
import com.example.data.repository.BackupRepositoryImpl
import com.example.data.repository.CatalogRepositoryImpl
import com.example.data.repository.CurrencyRepositoryImpl
import com.example.data.repository.InventoryRepositoryImpl
import com.example.data.repository.SettingsRepositoryImpl
import com.example.data.repository.StockMovementPostingEngine
import com.example.data.repository.StockOperationsRepositoryImpl
import com.example.data.repository.StoreRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.repository.AuditLogRepository
import com.example.domain.repository.BackupRepository
import com.example.domain.repository.CatalogRepository
import com.example.domain.repository.CurrencyRepository
import com.example.domain.repository.InventoryRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.StockOperationsRepository
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UserRepository
import com.example.domain.usecase.BackupRestoreUseCase
import com.example.domain.usecase.InitializeStoreUseCase
import com.example.domain.usecase.ManageCatalogUseCase
import com.example.domain.usecase.ManageUsersUseCase
import com.example.domain.usecase.UpdateStoreAndSettingsUseCase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow

/**
 * حاوية حقن الاعتماديات بالحقن المباشر عبر البنّاء (Constructor Injection).
 *
 * حماية معمارية (Phase 7.1-C / C.8-R2):
 * - تم إخفاء مقبض [SmartGroceryDatabase] خلف [DatabaseHolder] الخاص (private) داخل الحاوية
 *   لمنع أي طبقة UI أو مستهلك خارجي من الوصول المباشر إلى DAOs وتجاوز سياسات RBAC.
 */
class AppContainer(
    context: Context,
    databaseOverride: SmartGroceryDatabase? = null,
    databaseReopenFactory: ((Context, String) -> SmartGroceryDatabase)? = null,
    startupDispatcher: CoroutineDispatcher = Dispatchers.IO,
    val currentEpochDayProvider: () -> Long = { InventoryRepositoryImpl.defaultSystemEpochDay() }
) {
    private val appContext = context.applicationContext

    private val databaseHolder: DatabaseHolder = DatabaseHolder(
        context = appContext,
        initialDatabase = databaseOverride,
        reopenFactory = databaseReopenFactory,
        startupDispatcher = startupDispatcher
    )

    val startupState: StateFlow<StartupVerificationState>
        get() = databaseHolder.startupState

    val isRecoveryUnverified: StateFlow<Boolean>
        get() = databaseHolder.isRecoveryUnverified

    val oobVerifierHealth: StateFlow<OobVerifierHealth>
        get() = databaseHolder.oobVerifierHealth

    val feedbackManager: FeedbackManager = FeedbackManager()

    val storeRepository: StoreRepository = StoreRepositoryImpl(databaseHolder)
    val currencyRepository: CurrencyRepository = CurrencyRepositoryImpl(databaseHolder)
    val userRepository: UserRepository = UserRepositoryImpl(databaseHolder)
    val settingsRepository: SettingsRepository = SettingsRepositoryImpl(databaseHolder)
    val auditLogRepository: AuditLogRepository = AuditLogRepositoryImpl(databaseHolder)
    val backupRepository: BackupRepository = BackupRepositoryImpl(appContext, databaseHolder)
    private val stockMovementPostingEngine: StockMovementPostingEngine =
        StockMovementPostingEngine(currentEpochDayProvider = currentEpochDayProvider)

    val inventoryRepository: InventoryRepository = InventoryRepositoryImpl(
        databaseHolder = databaseHolder,
        currentEpochDayProvider = currentEpochDayProvider,
        postingEngine = stockMovementPostingEngine
    )
    val stockOperationsRepository: StockOperationsRepository = StockOperationsRepositoryImpl(
        databaseHolder = databaseHolder,
        postingEngine = stockMovementPostingEngine,
        currentEpochDayProvider = currentEpochDayProvider
    )
    val catalogRepository: CatalogRepository = CatalogRepositoryImpl(databaseHolder)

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
    val manageCatalogUseCase: ManageCatalogUseCase = ManageCatalogUseCase(catalogRepository)

    internal fun closeDatabase() {
        databaseHolder.closeForShutdown()
    }
}
