package com.example.ui.screens.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.feedback.FeedbackManager
import com.example.core.result.AppResult
import com.example.domain.model.BackupMetadata
import com.example.domain.model.BackupPayload
import com.example.domain.model.Permission
import com.example.domain.model.Store
import com.example.domain.model.UserAccount
import com.example.domain.repository.BackupRepository
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UserRepository
import com.example.domain.usecase.BackupRestoreUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class BackupUiState(
    val isLoading: Boolean = true,
    val isBusy: Boolean = false,
    val store: Store? = null,
    val activeUser: UserAccount? = null,
    val history: List<BackupMetadata> = emptyList(),
    val pendingExportPayload: BackupPayload? = null,
    val schemaVersion: Int = 1
) {
    val canManageBackup: Boolean
        get() = activeUser?.hasPermission(Permission.MANAGE_BACKUP) == true
}

@OptIn(ExperimentalCoroutinesApi::class)
class BackupViewModel(
    storeRepository: StoreRepository,
    userRepository: UserRepository,
    backupRepository: BackupRepository,
    private val backupRestoreUseCase: BackupRestoreUseCase,
    private val feedbackManager: FeedbackManager
) : ViewModel() {

    private val isBusy = MutableStateFlow(false)
    private val pendingExport = MutableStateFlow<BackupPayload?>(null)

    val uiState: StateFlow<BackupUiState> = storeRepository.observeActiveStore()
        .flatMapLatest { store ->
            if (store == null) {
                flowOf(BackupUiState(isLoading = false))
            } else {
                combine(
                    userRepository.observeActiveUser(store.storeId),
                    backupRepository.observeBackupHistory(store.storeId),
                    isBusy,
                    pendingExport
                ) { activeUser, history, busy, exportPayload ->
                    BackupUiState(
                        isLoading = false,
                        isBusy = busy,
                        store = store,
                        activeUser = activeUser,
                        history = history,
                        pendingExportPayload = exportPayload,
                        schemaVersion = backupRepository.currentSchemaVersion
                    )
                }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = BackupUiState(isLoading = true)
        )

    fun createLocalSnapshot() {
        val current = uiState.value
        val store = current.store ?: return
        val actor = current.activeUser ?: return
        if (current.isBusy) return

        viewModelScope.launch {
            isBusy.value = true
            when (val res = backupRestoreUseCase.createLocalSnapshot(store.storeId, actor)) {
                is AppResult.Success -> {
                    feedbackManager.showSuccess(
                        title = "تم إنشاء لقطة احتياطية محلية",
                        details = "الملف: ${res.data.fileName} (${res.data.recordCount} سجل)"
                    )
                }
                is AppResult.Error -> {
                    feedbackManager.showError("فشل إنشاء اللقطة الاحتياطية", res.message)
                }
            }
            isBusy.value = false
        }
    }

    fun prepareExternalExport(onReadyForFilePicker: (suggestedFileName: String) -> Unit) {
        val current = uiState.value
        val store = current.store ?: return
        val actor = current.activeUser ?: return
        if (current.isBusy) return

        viewModelScope.launch {
            isBusy.value = true
            when (val res = backupRestoreUseCase.prepareExportPayload(store.storeId, actor)) {
                is AppResult.Success -> {
                    pendingExport.value = res.data
                    onReadyForFilePicker(res.data.suggestedFileName)
                }
                is AppResult.Error -> {
                    feedbackManager.showError("تعذر تجهيز النسخة الاحتياطية", res.message)
                }
            }
            isBusy.value = false
        }
    }

    fun onExternalExportWritten(fileName: String) {
        val current = uiState.value
        val store = current.store ?: return
        val actor = current.activeUser ?: return
        val payload = pendingExport.value ?: return

        viewModelScope.launch {
            pendingExport.value = null
            when (val res = backupRestoreUseCase.confirmExternalExport(store.storeId, fileName, payload, actor)) {
                is AppResult.Success -> {
                    feedbackManager.showSuccess(
                        title = "تم تصدير النسخة الاحتياطية بنجاح",
                        details = "تم حفظ $fileName والتحقق من بصمة SHA-256."
                    )
                }
                is AppResult.Error -> {
                    feedbackManager.showWarning("تم حفظ الملف مع ملاحظة", res.message)
                }
            }
        }
    }

    fun onExternalExportCancelled() {
        pendingExport.value = null
    }

    fun onExternalExportIoError(message: String) {
        pendingExport.value = null
        feedbackManager.showError("فشل كتابة ملف النسخة الاحتياطية", message)
    }

    fun restoreFromJsonContent(jsonContent: String, sourceFileName: String) {
        val current = uiState.value
        val store = current.store ?: return
        val actor = current.activeUser ?: return
        if (current.isBusy) return

        viewModelScope.launch {
            isBusy.value = true
            when (val res = backupRestoreUseCase.restoreFromJson(store.storeId, jsonContent, sourceFileName, actor)) {
                is AppResult.Success -> {
                    feedbackManager.showSuccess(
                        title = "تمت الاستعادة بنجاح",
                        details = "تم استرجاع ${res.data.recordCount} سجل بنجاح مع التحقق الكامل من البصمة."
                    )
                }
                is AppResult.Error -> {
                    feedbackManager.showError("فشلت عملية الاستعادة", res.message)
                }
            }
            isBusy.value = false
        }
    }

    fun restoreFromLocalSnapshot(fileName: String) {
        val current = uiState.value
        val store = current.store ?: return
        val actor = current.activeUser ?: return
        if (current.isBusy) return

        viewModelScope.launch {
            isBusy.value = true
            when (val res = backupRestoreUseCase.restoreFromLocalSnapshot(store.storeId, fileName, actor)) {
                is AppResult.Success -> {
                    feedbackManager.showSuccess(
                        title = "تمت استعادة اللقطة المحلية",
                        details = "تم استرجاع ${res.data.recordCount} سجل من $fileName."
                    )
                }
                is AppResult.Error -> {
                    feedbackManager.showError("فشلت استعادة اللقطة المحلية", res.message)
                }
            }
            isBusy.value = false
        }
    }
}
