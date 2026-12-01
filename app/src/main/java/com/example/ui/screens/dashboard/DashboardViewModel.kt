package com.example.ui.screens.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.feedback.FeedbackManager
import com.example.core.result.AppResult
import com.example.domain.model.AppSettings
import com.example.domain.model.AuditLog
import com.example.domain.model.BackupMetadata
import com.example.domain.model.Permission
import com.example.domain.model.Store
import com.example.domain.model.UserAccount
import com.example.domain.repository.AuditLogRepository
import com.example.domain.repository.BackupRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UserRepository
import com.example.domain.usecase.ManageUsersUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DashboardUiState(
    val isLoading: Boolean = true,
    val store: Store? = null,
    val activeUser: UserAccount? = null,
    val allUsers: List<UserAccount> = emptyList(),
    val activeUsersCount: Int = 0,
    val totalAuditCount: Int = 0,
    val recentAuditLogs: List<AuditLog> = emptyList(),
    val latestBackup: BackupMetadata? = null,
    val settings: AppSettings? = null
) {
    val canViewFinancialSummary: Boolean
        get() = activeUser?.isActive == true &&
            activeUser.hasPermission(Permission.VIEW_PRODUCT_COST) &&
            activeUser.hasPermission(Permission.VIEW_FINANCIAL_SUMMARY)

    val canViewAuditLog: Boolean
        get() = activeUser?.isActive == true && activeUser.hasPermission(Permission.VIEW_AUDIT_LOG)

    val canManageBackup: Boolean
        get() = activeUser?.isActive == true && activeUser.hasPermission(Permission.MANAGE_BACKUP)

    val canManageUsers: Boolean
        get() = activeUser?.isActive == true && activeUser.hasPermission(Permission.MANAGE_USERS)
}

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModel(
    storeRepository: StoreRepository,
    userRepository: UserRepository,
    settingsRepository: SettingsRepository,
    auditLogRepository: AuditLogRepository,
    backupRepository: BackupRepository,
    private val manageUsersUseCase: ManageUsersUseCase,
    private val feedbackManager: FeedbackManager
) : ViewModel() {

    val uiState: StateFlow<DashboardUiState> = storeRepository.observeActiveStore()
        .flatMapLatest { store ->
            if (store == null) {
                flowOf(DashboardUiState(isLoading = false, store = null))
            } else {
                combine(
                    userRepository.observeUsersByStore(store.storeId),
                    userRepository.observeActiveUser(store.storeId)
                ) { users, active ->
                    val resolvedActive = active ?: users.firstOrNull { it.isActive }
                    users to resolvedActive
                }.flatMapLatest { (users, activeUser) ->
                    val canReadAudit = activeUser != null &&
                        activeUser.isActive &&
                        activeUser.hasPermission(Permission.VIEW_AUDIT_LOG)
                    val canReadBackup = activeUser != null &&
                        activeUser.isActive &&
                        activeUser.hasPermission(Permission.MANAGE_BACKUP)

                    val auditCountFlow = if (canReadAudit && activeUser != null) {
                        auditLogRepository.observeLogCount(activeUser, store.storeId)
                    } else {
                        flowOf(0)
                    }
                    val recentLogsFlow = if (canReadAudit && activeUser != null) {
                        auditLogRepository.observeRecentLogs(activeUser, store.storeId, limit = 6)
                    } else {
                        flowOf(emptyList())
                    }
                    val backupFlow = if (canReadBackup) {
                        backupRepository.observeLatestBackup(store.storeId)
                    } else {
                        flowOf(null)
                    }

                    combine(
                        auditCountFlow,
                        recentLogsFlow,
                        backupFlow,
                        settingsRepository.observeSettings(store.storeId)
                    ) { auditCount, recentLogs, latestBackup, settings ->
                        DashboardUiState(
                            isLoading = false,
                            store = store,
                            activeUser = activeUser,
                            allUsers = users,
                            activeUsersCount = users.count { it.isActive },
                            totalAuditCount = if (canReadAudit) auditCount else 0,
                            recentAuditLogs = if (canReadAudit) recentLogs else emptyList(),
                            latestBackup = if (canReadBackup) latestBackup else null,
                            settings = settings
                        )
                    }
                }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = DashboardUiState(isLoading = true)
        )

    fun switchUser(targetUserId: String, enteredPin: String, onCompleted: () -> Unit) {
        val current = uiState.value
        val store = current.store ?: return
        val actor = current.activeUser ?: return

        viewModelScope.launch {
            when (val res = manageUsersUseCase.switchActiveUser(store.storeId, actor, targetUserId, enteredPin)) {
                is AppResult.Success -> {
                    feedbackManager.showSuccess(
                        title = "تم تبديل الجلسة النشطة",
                        details = "المستخدم الحالي: ${res.data.fullName} (${res.data.role.arabicTitle})"
                    )
                    onCompleted()
                }
                is AppResult.Error -> {
                    feedbackManager.showError("تعذر تبديل المستخدم", res.message)
                }
            }
        }
    }
}
