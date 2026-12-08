package com.example.domain.usecase

import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.util.ArabicFormatters
import com.example.data.local.security.OobVerifierHealth
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.AuditLog
import com.example.domain.model.BackupMetadata
import com.example.domain.model.BackupPayload
import com.example.domain.model.Permission
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.AuditLogRepository
import com.example.domain.repository.BackupRepository
import kotlinx.coroutines.flow.StateFlow

/**
 * حالات استخدام النسخ الاحتياطي والاستعادة مع التحقق من الصلاحيات وبصمة SHA-256 وسجل التدقيق.
 */
class BackupRestoreUseCase(
    private val backupRepository: BackupRepository,
    private val auditLogRepository: AuditLogRepository
) {
    suspend fun createLocalSnapshot(
        storeId: String,
        actor: UserAccount
    ): AppResult<BackupMetadata> {
        val guard = verifyPermission(storeId, actor, "إنشاء لقطة احتياطية محلية")
        if (guard != null) return guard

        val result = backupRepository.saveLocalSnapshot(storeId, actor)
        if (result is AppResult.Success) {
            auditLogRepository.recordLog(
                AuditLog(
                    logId = ArabicFormatters.generateRecordId("AUD"),
                    storeId = storeId,
                    actorUserId = actor.userId,
                    actorName = actor.fullName,
                    actorRole = actor.role,
                    action = AuditAction.BACKUP_CREATED,
                    entityType = AuditEntityType.BACKUP,
                    entityId = result.data.backupId,
                    summary = "إنشاء لقطة احتياطية محلية (${result.data.fileName}) بعدد ${result.data.recordCount} سجل",
                    financialAmount = null,
                    timestamp = System.currentTimeMillis()
                )
            )
        }
        return result
    }

    suspend fun prepareExportPayload(
        storeId: String,
        actor: UserAccount
    ): AppResult<BackupPayload> {
        val guard = verifyPermission(storeId, actor, "تصدير نسخة احتياطية خارجية")
        if (guard != null) return guard
        return backupRepository.buildBackupPayload(storeId, actor)
    }

    suspend fun confirmExternalExport(
        storeId: String,
        fileName: String,
        payload: BackupPayload,
        actor: UserAccount
    ): AppResult<BackupMetadata> {
        val result = backupRepository.recordExportedBackup(storeId, fileName, payload, actor)
        if (result is AppResult.Success) {
            auditLogRepository.recordLog(
                AuditLog(
                    logId = ArabicFormatters.generateRecordId("AUD"),
                    storeId = storeId,
                    actorUserId = actor.userId,
                    actorName = actor.fullName,
                    actorRole = actor.role,
                    action = AuditAction.BACKUP_CREATED,
                    entityType = AuditEntityType.BACKUP,
                    entityId = result.data.backupId,
                    summary = "تصدير نسخة احتياطية خارجية ($fileName) ببصمة تحقق SHA-256",
                    financialAmount = null,
                    timestamp = System.currentTimeMillis()
                )
            )
        }
        return result
    }

    suspend fun restoreFromJson(
        storeId: String,
        jsonContent: String,
        sourceFileName: String,
        actor: UserAccount
    ): AppResult<BackupMetadata> {
        val guard = verifyPermission(storeId, actor, "استعادة نسخة احتياطية")
        if (guard != null) return guard

        val result = backupRepository.restoreFromJson(jsonContent, sourceFileName, actor)
        if (result is AppResult.Success) {
            auditLogRepository.recordLog(
                AuditLog(
                    logId = ArabicFormatters.generateRecordId("AUD"),
                    storeId = result.data.storeId,
                    actorUserId = actor.userId,
                    actorName = actor.fullName,
                    actorRole = actor.role,
                    action = AuditAction.BACKUP_RESTORED,
                    entityType = AuditEntityType.BACKUP,
                    entityId = result.data.backupId,
                    summary = "استعادة نسخة احتياطية موثقة ($sourceFileName) بعدد ${result.data.recordCount} سجل",
                    financialAmount = null,
                    timestamp = System.currentTimeMillis()
                )
            )
        }
        return result
    }

    suspend fun restoreFromLocalSnapshot(
        storeId: String,
        fileName: String,
        actor: UserAccount
    ): AppResult<BackupMetadata> {
        val guard = verifyPermission(storeId, actor, "استعادة لقطة احتياطية محلية")
        if (guard != null) return guard

        val jsonRes = backupRepository.readLocalSnapshotJson(fileName)
        if (jsonRes is AppResult.Error) return jsonRes
        val jsonContent = (jsonRes as AppResult.Success).data
        return restoreFromJson(storeId, jsonContent, fileName, actor)
    }

    /**
     * استعادة الطوارئ من ملف JSON موثّق مع التحقق الإلزامي من رمز PIN للمالك خارج القاعدة (Out-of-Band RBAC).
     */
    suspend fun emergencyRestoreFromJson(
        jsonContent: String,
        sourceFileName: String,
        ownerPin: String,
        storeId: String? = null
    ): AppResult<BackupMetadata> {
        val result = backupRepository.emergencyRestoreFromJson(
            jsonContent = jsonContent,
            sourceFileName = sourceFileName,
            ownerPin = ownerPin,
            storeId = storeId
        )
        if (result is AppResult.Success) {
            auditLogRepository.recordLog(
                AuditLog(
                    logId = ArabicFormatters.generateRecordId("AUD"),
                    storeId = result.data.storeId,
                    actorUserId = result.data.createdByUserId,
                    actorName = result.data.createdByName,
                    actorRole = com.example.domain.model.UserRole.OWNER,
                    action = AuditAction.BACKUP_RESTORED,
                    entityType = AuditEntityType.BACKUP,
                    entityId = result.data.backupId,
                    summary = "استعادة طوارئ موثقة بـ PIN المالك ($sourceFileName) بعدد ${result.data.recordCount} سجل",
                    financialAmount = null,
                    timestamp = System.currentTimeMillis()
                )
            )
        }
        return result
    }

    /**
     * استعادة الطوارئ المباشرة من ملف التراجع المحفوظ (`rollbackFile`) مع التحقق الإلزامي من رمز PIN للمالك.
     */
    suspend fun emergencyRestoreFromRollback(
        ownerPin: String,
        storeId: String? = null
    ): AppResult<BackupMetadata> {
        val result = backupRepository.emergencyRestoreFromRollback(
            ownerPin = ownerPin,
            storeId = storeId
        )
        if (result is AppResult.Success) {
            auditLogRepository.recordLog(
                AuditLog(
                    logId = ArabicFormatters.generateRecordId("AUD"),
                    storeId = result.data.storeId,
                    actorUserId = result.data.createdByUserId,
                    actorName = result.data.createdByName,
                    actorRole = com.example.domain.model.UserRole.OWNER,
                    action = AuditAction.BACKUP_RESTORED,
                    entityType = AuditEntityType.BACKUP,
                    entityId = result.data.backupId,
                    summary = "استعادة طوارئ مباشرة من ملف التراجع الأصلي (${result.data.fileName}) بتفويض المالك",
                    financialAmount = null,
                    timestamp = System.currentTimeMillis()
                )
            )
        }
        return result
    }

    fun hasPreservedRollbackArtifact(): Boolean =
        backupRepository.hasPreservedRollbackArtifact()

    suspend fun inspectPreservedRollbackArtifact(): Boolean =
        backupRepository.inspectPreservedRollbackArtifact()

    suspend fun resolveRecoveryStoreIdOutOfBand(): String? =
        backupRepository.resolveRecoveryStoreIdOutOfBand()

    fun observeOobVerifierHealth(): StateFlow<OobVerifierHealth> =
        backupRepository.observeOobVerifierHealth()

    /**
     * المسار (A): إعادة تأسيس مخزن تفويض المالك (Keystore Re-enrollment) بعد التحقق من دور المالك وصلاحيته.
     */
    suspend fun reinitializeOwnerRecoveryStore(
        storeId: String,
        actor: UserAccount,
        enteredOwnerPin: String
    ): AppResult<Unit> {
        if (actor.role != UserRole.OWNER || !actor.isActive || actor.storeId != storeId || !actor.hasPermission(Permission.MANAGE_BACKUP)) {
            if (!backupRepository.observeRecoveryUnverified().value) {
                runCatching {
                    auditLogRepository.recordLog(
                        AuditLog(
                            logId = ArabicFormatters.generateRecordId("AUD"),
                            storeId = storeId,
                            actorUserId = actor.userId,
                            actorName = actor.fullName,
                            actorRole = actor.role,
                            action = AuditAction.PERMISSION_DENIED,
                            entityType = AuditEntityType.SECURITY,
                            entityId = storeId,
                            summary = "رفض محاولة غير مصرح بها لإعادة تأسيس مفتاح استعادة المالك (Path A)",
                            financialAmount = null,
                            timestamp = System.currentTimeMillis()
                        )
                    )
                }
            }
            return AppResult.Error(
                message = "يتطلب إعادة تأسيس مفتاح استعادة المالك حساب مالك المتجر النشط حصراً.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }
        return backupRepository.reinitializeOwnerRecoveryStore(
            storeId = storeId,
            actor = actor,
            enteredOwnerPin = enteredOwnerPin
        )
    }

    private suspend fun verifyPermission(
        storeId: String,
        actor: UserAccount,
        actionDescription: String
    ): AppResult.Error? {
        if (actor.hasPermission(Permission.MANAGE_BACKUP)) return null
        auditLogRepository.recordLog(
            AuditLog(
                logId = ArabicFormatters.generateRecordId("AUD"),
                storeId = storeId,
                actorUserId = actor.userId,
                actorName = actor.fullName,
                actorRole = actor.role,
                action = AuditAction.PERMISSION_DENIED,
                entityType = AuditEntityType.SECURITY,
                entityId = storeId,
                summary = "رفض محاولة غير مصرح بها: $actionDescription",
                financialAmount = null,
                timestamp = System.currentTimeMillis()
            )
        )
        return AppResult.Error(
            message = "ليس لديك صلاحية تنفيذ عمليات النسخ الاحتياطي أو الاستعادة.",
            code = AppErrorCode.PERMISSION_DENIED
        )
    }
}
