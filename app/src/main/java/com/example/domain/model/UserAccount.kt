package com.example.domain.model

/**
 * حساب مستخدم داخل المتجر المرتبط بـ [storeId] ودور صلاحيات محدد.
 */
data class UserAccount(
    val userId: String,
    val storeId: String,
    val fullName: String,
    val username: String,
    val role: UserRole,
    val pinHash: String,
    val pinSalt: String,
    val isActive: Boolean,
    val isCurrentSession: Boolean,
    val createdAt: Long,
    val lastLoginAt: Long?
) {
    fun hasPermission(permission: Permission): Boolean =
        isActive && RolePermissionMatrix.hasPermission(role, permission)
}
