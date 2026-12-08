package com.example.domain.usecase

import com.example.core.money.Money
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.security.PinHasher
import com.example.core.util.ArabicFormatters
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.AuditLog
import com.example.domain.model.Permission
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.AuditLogRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.repository.UserRepository

data class CreateUserRequest(
    val fullName: String,
    val username: String,
    val role: UserRole,
    val pin: String
)

/**
 * حالات استخدام إدارة المستخدمين وتبديل الجلسات مع فرض صلاحيات RBAC وتوثيق كل حدث في سجل التدقيق.
 */
class ManageUsersUseCase(
    private val userRepository: UserRepository,
    private val settingsRepository: SettingsRepository,
    private val auditLogRepository: AuditLogRepository
) {
    suspend fun createUser(
        storeId: String,
        actor: UserAccount,
        request: CreateUserRequest
    ): AppResult<UserAccount> {
        if (!actor.hasPermission(Permission.MANAGE_USERS)) {
            auditLogRepository.recordLog(
                AuditLog(
                    logId = ArabicFormatters.generateRecordId("AUD"),
                    storeId = storeId,
                    actorUserId = actor.userId,
                    actorName = actor.fullName,
                    actorRole = actor.role,
                    action = AuditAction.PERMISSION_DENIED,
                    entityType = AuditEntityType.SECURITY,
                    entityId = actor.userId,
                    summary = "محاولة غير مصرح بها لإضافة مستخدم جديد (${request.username})",
                    financialAmount = null,
                    timestamp = System.currentTimeMillis()
                )
            )
            return AppResult.Error(
                message = "ليس لديك صلاحية إضافة مستخدمين جدد. يتطلب دور المالك.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }

        val cleanName = request.fullName.trim()
        val cleanUsername = request.username.trim().lowercase()
        val cleanPin = Money.normalizeDigits(request.pin.trim())

        if (cleanName.length < 2) {
            return AppResult.Error("يرجى إدخال الاسم الكامل للمستخدم.", AppErrorCode.VALIDATION_ERROR)
        }
        if (cleanUsername.length < 3 || cleanUsername.contains(" ")) {
            return AppResult.Error("اسم المستخدم يجب أن يكون 3 أحرف على الأقل بدون مسافات.", AppErrorCode.VALIDATION_ERROR)
        }
        if (cleanPin.length !in 4..8 || !cleanPin.all { it.isDigit() }) {
            return AppResult.Error("رمز الدخول (PIN) يجب أن يتكون من 4 إلى 8 أرقام.", AppErrorCode.VALIDATION_ERROR)
        }

        val existing = userRepository.getUserByUsername(storeId, cleanUsername)
        if (existing != null) {
            return AppResult.Error("اسم المستخدم \"$cleanUsername\" مسجل مسبقاً في هذا المتجر.", AppErrorCode.DUPLICATE_RECORD)
        }

        val now = System.currentTimeMillis()
        val salt = PinHasher.generateSaltHex()
        val user = UserAccount(
            userId = ArabicFormatters.generateRecordId("USR"),
            storeId = storeId,
            fullName = cleanName,
            username = cleanUsername,
            role = request.role,
            pinHash = PinHasher.hashPin(cleanPin, salt),
            pinSalt = salt,
            isActive = true,
            isCurrentSession = false,
            createdAt = now,
            lastLoginAt = null
        )

        val result = userRepository.createUser(user)
        if (result is AppResult.Error) return result

        auditLogRepository.recordLog(
            AuditLog(
                logId = ArabicFormatters.generateRecordId("AUD"),
                storeId = storeId,
                actorUserId = actor.userId,
                actorName = actor.fullName,
                actorRole = actor.role,
                action = AuditAction.USER_CREATED,
                entityType = AuditEntityType.USER,
                entityId = user.userId,
                summary = "إضافة مستخدم جديد \"${user.fullName}\" بدور (${user.role.arabicTitle})",
                financialAmount = null,
                timestamp = now
            )
        )
        return AppResult.Success(user)
    }

    suspend fun toggleUserActiveStatus(
        storeId: String,
        actor: UserAccount,
        targetUser: UserAccount
    ): AppResult<Unit> {
        if (!actor.hasPermission(Permission.MANAGE_USERS)) {
            return AppResult.Error(
                message = "ليس لديك صلاحية تعديل حالة المستخدمين.",
                code = AppErrorCode.PERMISSION_DENIED
            )
        }
        if (targetUser.userId == actor.userId) {
            return AppResult.Error(
                message = "لا يمكن تعطيل حساب الجلسة النشطة حالياً.",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }
        if (targetUser.role == UserRole.OWNER && targetUser.isActive) {
            return AppResult.Error(
                message = "لا يمكن تعطيل حساب مالك المتجر الأساسي.",
                code = AppErrorCode.VALIDATION_ERROR
            )
        }

        val newStatus = !targetUser.isActive
        val result = userRepository.updateUserStatus(targetUser.userId, newStatus)
        if (result is AppResult.Error) return result

        val statusLabel = if (newStatus) "تفعيل" else "تعطيل"
        auditLogRepository.recordLog(
            AuditLog(
                logId = ArabicFormatters.generateRecordId("AUD"),
                storeId = storeId,
                actorUserId = actor.userId,
                actorName = actor.fullName,
                actorRole = actor.role,
                action = AuditAction.USER_STATUS_CHANGED,
                entityType = AuditEntityType.USER,
                entityId = targetUser.userId,
                summary = "$statusLabel حساب المستخدم \"${targetUser.fullName}\" (${targetUser.role.arabicTitle})",
                financialAmount = null,
                timestamp = System.currentTimeMillis()
            )
        )
        return AppResult.Success(Unit)
    }

    suspend fun switchActiveUser(
        storeId: String,
        currentActor: UserAccount,
        targetUserId: String,
        enteredPin: String
    ): AppResult<UserAccount> {
        val targetUser = userRepository.getUserById(targetUserId)
            ?: return AppResult.Error("الحساب المطلوب غير موجود.", AppErrorCode.NOT_FOUND)

        if (targetUser.storeId != storeId) {
            return AppResult.Error("هذا الحساب لا ينتمي إلى المتجر النشط.", AppErrorCode.PERMISSION_DENIED)
        }
        if (!targetUser.isActive) {
            return AppResult.Error("هذا الحساب معطّل ولا يمكن تسجيل الدخول إليه.", AppErrorCode.AUTHENTICATION_FAILED)
        }

        val settings = settingsRepository.getSettings(storeId)
        val requirePin = settings?.requirePinOnUserSwitch ?: true
        var verifiedPinForUpgrade: String? = null
        if (requirePin) {
            val normalizedPin = Money.normalizeDigits(enteredPin.trim())
            val valid = PinHasher.verifyPin(normalizedPin, targetUser.pinSalt, targetUser.pinHash)
            if (!valid) {
                auditLogRepository.recordLog(
                    AuditLog(
                        logId = ArabicFormatters.generateRecordId("AUD"),
                        storeId = storeId,
                        actorUserId = currentActor.userId,
                        actorName = currentActor.fullName,
                        actorRole = currentActor.role,
                        action = AuditAction.PERMISSION_DENIED,
                        entityType = AuditEntityType.SECURITY,
                        entityId = targetUser.userId,
                        summary = "فشل تبديل الجلسة إلى \"${targetUser.fullName}\" بسبب رمز PIN غير صحيح",
                        financialAmount = null,
                        timestamp = System.currentTimeMillis()
                    )
                )
                return AppResult.Error("رمز الدخول (PIN) غير صحيح.", AppErrorCode.AUTHENTICATION_FAILED)
            }
            if (PinHasher.needsPbkdf2Upgrade(targetUser.pinHash)) {
                verifiedPinForUpgrade = normalizedPin
            }
        }

        val now = System.currentTimeMillis()
        val switchedUser: UserAccount = if (verifiedPinForUpgrade != null) {
            when (
                val upgradeRes = userRepository.switchActiveSessionAndUpgradePinIfVerified(
                    storeId = storeId,
                    targetUserId = targetUser.userId,
                    verifiedRawPin = verifiedPinForUpgrade,
                    loginTimestamp = now
                )
            ) {
                is AppResult.Error -> return upgradeRes
                is AppResult.Success -> upgradeRes.data
            }
        } else {
            val switchResult = userRepository.switchActiveSession(storeId, targetUser.userId, now)
            if (switchResult is AppResult.Error) return switchResult
            targetUser.copy(isCurrentSession = true, lastLoginAt = now)
        }

        auditLogRepository.recordLog(
            AuditLog(
                logId = ArabicFormatters.generateRecordId("AUD"),
                storeId = storeId,
                actorUserId = switchedUser.userId,
                actorName = switchedUser.fullName,
                actorRole = switchedUser.role,
                action = AuditAction.USER_SWITCHED,
                entityType = AuditEntityType.USER,
                entityId = switchedUser.userId,
                summary = "تبديل الجلسة النشطة من \"${currentActor.fullName}\" إلى \"${switchedUser.fullName}\" (${switchedUser.role.arabicTitle})",
                financialAmount = null,
                timestamp = now
            )
        )
        return AppResult.Success(switchedUser)
    }
}
