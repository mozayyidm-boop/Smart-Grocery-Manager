package com.example.ui.screens.audit

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.AuditEntityType
import com.example.domain.model.AuditLog
import com.example.domain.model.Permission
import com.example.domain.model.Store
import com.example.domain.model.UserAccount
import com.example.domain.repository.AuditLogRepository
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UserRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

data class AuditLogUiState(
    val isLoading: Boolean = true,
    val store: Store? = null,
    val activeUser: UserAccount? = null,
    val selectedFilter: AuditEntityType? = null,
    val searchQuery: String = "",
    val logs: List<AuditLog> = emptyList()
) {
    val canViewAuditLog: Boolean
        get() = activeUser?.hasPermission(Permission.VIEW_AUDIT_LOG) == true
}

@OptIn(ExperimentalCoroutinesApi::class)
class AuditLogViewModel(
    storeRepository: StoreRepository,
    userRepository: UserRepository,
    private val auditLogRepository: AuditLogRepository
) : ViewModel() {

    private val selectedFilter = MutableStateFlow<AuditEntityType?>(null)
    private val searchQuery = MutableStateFlow("")

    val uiState: StateFlow<AuditLogUiState> = storeRepository.observeActiveStore()
        .flatMapLatest { store ->
            if (store == null) {
                flowOf(AuditLogUiState(isLoading = false))
            } else {
                combine(
                    userRepository.observeActiveUser(store.storeId),
                    selectedFilter,
                    searchQuery
                ) { activeUser, filter, query ->
                    Triple(activeUser, filter, query)
                }.flatMapLatest { (activeUser, filter, query) ->
                    if (activeUser == null || !activeUser.isActive || !activeUser.hasPermission(Permission.VIEW_AUDIT_LOG)) {
                        flowOf(
                            AuditLogUiState(
                                isLoading = false,
                                store = store,
                                activeUser = activeUser,
                                selectedFilter = filter,
                                searchQuery = query,
                                logs = emptyList()
                            )
                        )
                    } else {
                        auditLogRepository.observeLogs(activeUser, store.storeId, filter, query).map { logs ->
                            AuditLogUiState(
                                isLoading = false,
                                store = store,
                                activeUser = activeUser,
                                selectedFilter = filter,
                                searchQuery = query,
                                logs = logs
                            )
                        }
                    }
                }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = AuditLogUiState(isLoading = true)
        )

    fun onFilterSelected(filter: AuditEntityType?) {
        selectedFilter.value = filter
    }

    fun onSearchQueryChanged(query: String) {
        searchQuery.value = query
    }
}
