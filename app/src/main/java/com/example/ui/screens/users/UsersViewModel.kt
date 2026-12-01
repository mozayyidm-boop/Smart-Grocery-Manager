package com.example.ui.screens.users

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.feedback.FeedbackManager
import com.example.core.result.AppResult
import com.example.domain.model.AppSettings
import com.example.domain.model.Permission
import com.example.domain.model.Store
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UserRepository
import com.example.domain.usecase.CreateUserRequest
import com.example.domain.usecase.ManageUsersUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class UsersUiState(
    val isLoading: Boolean = true,
    val store: Store? = null,
    val activeUser: UserAccount? = null,
    val users: List<UserAccount> = emptyList(),
    val settings: AppSettings? = null
) {
    val canManageUsers: Boolean
        get() = activeUser?.hasPermission(Permission.MANAGE_USERS) == true
}

@OptIn(ExperimentalCoroutinesApi::class)
class UsersViewModel(
    storeRepository: StoreRepository,
    userRepository: UserRepository,
    settingsRepository: SettingsRepository,
    private val manageUsersUseCase: ManageUsersUseCase,
    private val feedbackManager: FeedbackManager
) : ViewModel() {

    val uiState: StateFlow<UsersUiState> = storeRepository.observeActiveStore()
        .flatMapLatest { store ->
            if (store == null) {
                flowOf(UsersUiState(isLoading = false))
            } else {
                combine(
                    userRepository.observeUsersByStore(store.storeId),
                    userRepository.observeActiveUser(store.storeId),
                    settingsRepository.observeSettings(store.storeId)
                ) { users, activeUser, settings ->
                    UsersUiState(
                        isLoading = false,
                        store = store,
                        activeUser = activeUser ?: users.firstOrNull { it.isActive },
                        users = users,
                        settings = settings
                    )
                }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = UsersUiState(isLoading = true)
        )

    fun createUser(
        fullName: String,
        username: String,
        role: UserRole,
        pin: String,
        onSuccess: () -> Unit
    ) {
        val current = uiState.value
        val store = current.store ?: return
        val actor = current.activeUser ?: return

        viewModelScope.launch {
            val result = manageUsersUseCase.createUser(
                storeId = store.storeId,
                actor = actor,
                request = CreateUserRequest(
                    fullName = fullName,
                    username = username,
                    role = role,
                    pin = pin
                )
            )
            when (result) {
                is AppResult.Success -> {
                    feedbackManager.showSuccess(
                        title = "تمت إضافة المستخدم بنجاح",
                        details = "${result.data.fullName} بدور (${result.data.role.arabicTitle})"
                    )
                    onSuccess()
                }
                is AppResult.Error -> {
                    feedbackManager.showError("تعذر إضافة المستخدم", result.message)
                }
            }
        }
    }

    fun toggleUserStatus(target: UserAccount) {
        val current = uiState.value
        val store = current.store ?: return
        val actor = current.activeUser ?: return

        viewModelScope.launch {
            when (val res = manageUsersUseCase.toggleUserActiveStatus(store.storeId, actor, target)) {
                is AppResult.Success -> {
                    val label = if (target.isActive) "تعطيل" else "تفعيل"
                    feedbackManager.showSuccess("تم $label الحساب", target.fullName)
                }
                is AppResult.Error -> {
                    feedbackManager.showError("تعذر تحديث حالة المستخدم", res.message)
                }
            }
        }
    }

    fun switchUser(targetUserId: String, enteredPin: String, onSuccess: () -> Unit) {
        val current = uiState.value
        val store = current.store ?: return
        val actor = current.activeUser ?: return

        viewModelScope.launch {
            when (val res = manageUsersUseCase.switchActiveUser(store.storeId, actor, targetUserId, enteredPin)) {
                is AppResult.Success -> {
                    feedbackManager.showSuccess(
                        title = "تم تبديل الجلسة النشطة",
                        details = "المستخدم النشط الآن: ${res.data.fullName} (${res.data.role.arabicTitle})"
                    )
                    onSuccess()
                }
                is AppResult.Error -> {
                    feedbackManager.showError("فشل تبديل المستخدم", res.message)
                }
            }
        }
    }
}
