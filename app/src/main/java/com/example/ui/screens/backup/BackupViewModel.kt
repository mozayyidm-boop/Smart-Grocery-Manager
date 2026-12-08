package com.example.ui.screens.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.feedback.FeedbackManager
import com.example.core.result.AppResult
import com.example.data.local.security.OobVerifierHealth
import com.example.domain.model.BackupMetadata
import com.example.domain.model.BackupPayload
import com.example.domain.model.Permission
import com.example.domain.model.Store
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.BackupRepository
import com.example.domain.repository.StoreRepository
import com.example.domain.repository.UserRepository
import com.example.domain.usecase.BackupRestoreUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BackupUiState(
    val isLoading: Boolean = true,
    val isBusy: Boolean = false,
    val isRecoveryUnverified: Boolean = false,
    val oobVerifierHealth: OobVerifierHealth = OobVerifierHealth.HEALTHY,
    val hasPreservedRollback: Boolean = false,
    val recoveryStoreId: String? = null,
    val store: Store? = null,
    val activeUser: UserAccount? = null,
    val history: List<BackupMetadata> = emptyList(),
    val pendingExportPayload: BackupPayload? = null,
    val schemaVersion: Int = 1
) {
    val canManageBackup: Boolean
        get() = activeUser?.hasPermission(Permission.MANAGE_BACKUP) == true

    val isOwner: Boolean
        get() = activeUser?.role == UserRole.OWNER

    val needsKeystoreReenrollment: Boolean
        get() = !isRecoveryUnverified && isOwner && oobVerifierHealth != OobVerifierHealth.HEALTHY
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
    private val preservedRollbackState = MutableStateFlow(false)
    private val outOfBandRecoveryStoreId = MutableStateFlow<String?>(null)

    init {
        // جميع فحوص ملفات التراجع وتحديد متجر الاستعادة خارج القاعدة تتم على Dispatchers.IO دون حجب خيط الواجهة
        viewModelScope.launch {
            backupRepository.observeRecoveryUnverified().collect { unverified ->
                if (unverified) {
                    preservedRollbackState.value = backupRestoreUseCase.inspectPreservedRollbackArtifact()
                    outOfBandRecoveryStoreId.value = backupRestoreUseCase.resolveRecoveryStoreIdOutOfBand()
                } else {
                    preservedRollbackState.value = false
                    outOfBandRecoveryStoreId.value = null
                }
            }
        }
    }

    // عند وجود isRecoveryUnverified == true يُمنع الاعتماد على StoreRepository أو UserRepository
    private val baseUiState = backupRepository.observeRecoveryUnverified()
        .flatMapLatest { unverified ->
            if (unverified) {
                flowOf(
                    BackupUiState(
                        isLoading = false,
                        isRecoveryUnverified = true,
                        schemaVersion = backupRepository.currentSchemaVersion
                    )
                )
            } else {
                storeRepository.observeActiveStore()
                    .flatMapLatest { store ->
                        if (store == null) {
                            flowOf(BackupUiState(isLoading = false, schemaVersion = backupRepository.currentSchemaVersion))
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
            }
        }
        .onStart {
            emit(
                BackupUiState(
                    isLoading = !backupRepository.observeRecoveryUnverified().value,
                    isRecoveryUnverified = backupRepository.observeRecoveryUnverified().value,
                    schemaVersion = backupRepository.currentSchemaVersion
                )
            )
        }

    val uiState: StateFlow<BackupUiState> = combine(
        combine(
            backupRepository.observeRecoveryUnverified(),
            backupRepository.observeOobVerifierHealth()
        ) { unverified, health -> unverified to health },
        isBusy,
        preservedRollbackState,
        outOfBandRecoveryStoreId,
        baseUiState
    ) { (unverified, health), busyFlag, hasRollback, recoverySid, baseState ->
        baseState.copy(
            isLoading = if (unverified) false else baseState.isLoading,
            isBusy = busyFlag || baseState.isBusy,
            isRecoveryUnverified = unverified,
            oobVerifierHealth = health,
            hasPreservedRollback = if (unverified) hasRollback else false,
            recoveryStoreId = if (unverified) recoverySid else baseState.store?.storeId
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = BackupUiState(
            isLoading = !backupRepository.observeRecoveryUnverified().value,
            isRecoveryUnverified = backupRepository.observeRecoveryUnverified().value,
            oobVerifierHealth = backupRepository.observeOobVerifierHealth().value,
            hasPreservedRollback = false,
            recoveryStoreId = null,
            schemaVersion = backupRepository.currentSchemaVersion
        )
    )

    fun createLocalSnapshot() {
        val current = uiState.value
        if (current.isRecoveryUnverified) {
            feedbackManager.showError(
                title = "النظام مقفول لحماية البيانات",
                details = "تعذّر التحقق من تعافي قاعدة البيانات (CRITICAL_RECOVERY_UNVERIFIED). يُمنع إنشاء لقطة جديدة قبل الاستعادة الآمنة."
            )
            return
        }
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
        if (current.isRecoveryUnverified) {
            feedbackManager.showError(
                title = "النظام مقفول لحماية البيانات",
                details = "تعذّر التحقق من تعافي قاعدة البيانات (CRITICAL_RECOVERY_UNVERIFIED). يُمنع التصدير قبل استعادة نسخة موثقة."
            )
            return
        }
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

    fun restoreFromJsonContent(jsonContent: String, sourceFileName: String, ownerPinForEmergency: String? = null) {
        val current = uiState.value
        if (current.isBusy) return

        if (current.isRecoveryUnverified) {
            val pin = ownerPinForEmergency.orEmpty().trim()
            if (pin.isBlank()) {
                feedbackManager.showError(
                    title = "تفويض المالك مطلوب (RBAC)",
                    details = "يرجى إدخال رمز الدخول (PIN) الخاص بمالك المتجر لتنفيذ استعادة الطوارئ."
                )
                return
            }
            emergencyRestoreFromJsonContent(jsonContent, sourceFileName, pin)
            return
        }

        val store = current.store ?: return
        val actor = current.activeUser ?: return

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

    fun emergencyRestoreFromJsonContent(jsonContent: String, sourceFileName: String, ownerPin: String) {
        val current = uiState.value
        if (current.isBusy) return

        viewModelScope.launch {
            isBusy.value = true
            try {
                withContext(NonCancellable) {
                    val resolvedStoreId = outOfBandRecoveryStoreId.value
                        ?: backupRestoreUseCase.resolveRecoveryStoreIdOutOfBand()
                    when (
                        val res = backupRestoreUseCase.emergencyRestoreFromJson(
                            jsonContent = jsonContent,
                            sourceFileName = sourceFileName,
                            ownerPin = ownerPin,
                            storeId = resolvedStoreId
                        )
                    ) {
                        is AppResult.Success -> {
                            feedbackManager.showSuccess(
                                title = "تمت استعادة الطوارئ بنجاح",
                                details = "تم التحقق من تفويض المالك واسترجاع ${res.data.recordCount} سجل وإعادة فتح قاعدة البيانات بأمان."
                            )
                        }
                        is AppResult.Error -> {
                            feedbackManager.showError("فشلت استعادة الطوارئ", res.message)
                        }
                    }
                    preservedRollbackState.value = backupRestoreUseCase.inspectPreservedRollbackArtifact()
                }
            } finally {
                isBusy.value = false
            }
        }
    }

    fun emergencyRestoreFromRollback(ownerPin: String) {
        val current = uiState.value
        if (current.isBusy) return

        viewModelScope.launch {
            isBusy.value = true
            try {
                withContext(NonCancellable) {
                    val resolvedStoreId = outOfBandRecoveryStoreId.value
                        ?: backupRestoreUseCase.resolveRecoveryStoreIdOutOfBand()
                    when (
                        val res = backupRestoreUseCase.emergencyRestoreFromRollback(
                            ownerPin = ownerPin,
                            storeId = resolvedStoreId
                        )
                    ) {
                        is AppResult.Success -> {
                            feedbackManager.showSuccess(
                                title = "تمت استعادة ملف التراجع الأصلي بنجاح",
                                details = "تم التحقق من تفويض المالك واستعادة القاعدة الأصلية بنجاح."
                            )
                        }
                        is AppResult.Error -> {
                            feedbackManager.showError("فشلت استعادة ملف التراجع", res.message)
                        }
                    }
                    preservedRollbackState.value = backupRestoreUseCase.inspectPreservedRollbackArtifact()
                }
            } finally {
                isBusy.value = false
            }
        }
    }

    /**
     * المسار (A): إعادة تأسيس مفتاح ومخزن استعادة المالك بعد فقدان/إبطال AndroidKeyStore
     * (متاح للمالك فقط عندما تكون القاعدة الحية في وضع READY وسليمة بالكامل).
     */
    fun reinitializeOwnerRecoveryStore(ownerPin: String) {
        val current = uiState.value
        if (current.isRecoveryUnverified) {
            feedbackManager.showError(
                title = "العملية محظورة في وضع الطوارئ",
                details = "يُمنع إعادة تأسيس مفتاح الاستعادة أثناء قفل التعافي غير المتحقق منه."
            )
            return
        }
        val store = current.store ?: return
        val actor = current.activeUser ?: return
        if (current.isBusy) return

        viewModelScope.launch {
            isBusy.value = true
            when (val res = backupRestoreUseCase.reinitializeOwnerRecoveryStore(store.storeId, actor, ownerPin)) {
                is AppResult.Success -> {
                    feedbackManager.showSuccess(
                        title = "تمت إعادة تأسيس مفتاح الاستعادة بنجاح",
                        details = "تم إنشاء مفتاح حماية جديد وتوثيق العملية في سجل التدقيق الأمني."
                    )
                }
                is AppResult.Error -> {
                    feedbackManager.showError("فشل إعادة تأسيس مفتاح الاستعادة", res.message)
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
