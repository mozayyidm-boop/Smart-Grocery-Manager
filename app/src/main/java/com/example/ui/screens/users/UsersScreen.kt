package com.example.ui.screens.users

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.Permission
import com.example.domain.model.RolePermissionMatrix
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.ui.components.BadgeTone
import com.example.ui.components.ErpAlertStrip
import com.example.ui.components.ErpDropdownSelector
import com.example.ui.components.ErpOutlinedButton
import com.example.ui.components.ErpPageHeader
import com.example.ui.components.ErpPinTextField
import com.example.ui.components.ErpPrimaryButton
import com.example.ui.components.ErpSectionCard
import com.example.ui.components.ErpStatusBadge
import com.example.ui.components.ErpTextField
import com.example.ui.components.SwitchUserDialog
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import com.example.ui.theme.ErpTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UsersScreen(
    viewModel: UsersViewModel
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showAddDialog by remember { mutableStateOf(false) }
    var showSwitchDialog by remember { mutableStateOf(false) }
    var inspectedRole by remember { mutableStateOf(UserRole.OWNER) }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = ErpSizes.maxContentWidth)
                .verticalScroll(rememberScrollState())
                .padding(ErpSpacing.screenPadding)
                .testTag("users_screen"),
            verticalArrangement = Arrangement.spacedBy(ErpSpacing.sectionGap)
        ) {
            ErpPageHeader(
                title = stringResource(id = R.string.users_title),
                subtitle = "إدارة الحسابات والأدوار الوظيفية ضمن نطاق المتجر (${state.store?.storeId ?: "-"})"
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.itemGap)
            ) {
                ErpPrimaryButton(
                    text = stringResource(id = R.string.users_add_button),
                    icon = Icons.Rounded.PersonAdd,
                    enabled = state.canManageUsers,
                    onClick = { showAddDialog = true },
                    modifier = Modifier.weight(1f),
                    testTag = "add_user_button"
                )
                ErpOutlinedButton(
                    text = stringResource(id = R.string.action_switch_user),
                    icon = Icons.Rounded.SwapHoriz,
                    enabled = state.users.count { it.isActive } > 1,
                    onClick = { showSwitchDialog = true },
                    modifier = Modifier.weight(1f),
                    testTag = "users_switch_session_button"
                )
            }

            if (!state.isLoading && !state.canManageUsers) {
                ErpAlertStrip(
                    title = "إدارة المستخدمين مقيدة بالدور الوظيفي",
                    description = "حسابك الحالي (${state.activeUser?.role?.arabicTitle ?: "-"}) لا يملك صلاحية إضافة أو تعديل المستخدمين. بدّل الجلسة إلى حساب المالك للإدارة.",
                    tone = BadgeTone.WARNING,
                    icon = Icons.Rounded.Lock
                )
            }

            // قائمة المستخدمين المسجلين في المتجر
            ErpSectionCard(
                title = "حسابات المتجر (${state.users.size})",
                subtitle = "يمكن تفعيل أو تعطيل الحسابات غير الأساسية مع توثيق فوري في سجل التدقيق",
                icon = Icons.Rounded.AdminPanelSettings
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    state.users.forEach { user ->
                        UserAccountRowCard(
                            user = user,
                            canManage = state.canManageUsers &&
                                user.userId != state.activeUser?.userId &&
                                user.role != UserRole.OWNER,
                            onToggleStatus = { viewModel.toggleUserStatus(user) }
                        )
                    }
                }
            }

            // مصفوفة الصلاحيات المرجعية (RBAC Matrix)
            ErpSectionCard(
                title = stringResource(id = R.string.users_permissions_matrix),
                subtitle = "اختر أي دور وظيفي لاستعراض الصلاحيات الممنوحة له بدقة",
                icon = Icons.Rounded.Security
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        UserRole.entries.forEach { role ->
                            FilterChip(
                                selected = inspectedRole == role,
                                onClick = { inspectedRole = role },
                                label = { Text(role.arabicTitle, style = MaterialTheme.typography.labelMedium) }
                            )
                        }
                    }

                    Text(
                        text = inspectedRole.arabicDescription,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    val granted = remember(inspectedRole) {
                        RolePermissionMatrix.permissionsFor(inspectedRole)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Permission.entries.forEach { permission ->
                            val isGranted = granted.contains(permission)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = if (isGranted) Icons.Rounded.CheckCircle else Icons.Rounded.Block,
                                        contentDescription = null,
                                        tint = if (isGranted) ErpTheme.semanticColors.success
                                        else MaterialTheme.colorScheme.outline,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = permission.arabicTitle,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (isGranted) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                ErpStatusBadge(
                                    text = if (isGranted) "مسموح" else "مقيّد",
                                    tone = if (isGranted) BadgeTone.SUCCESS else BadgeTone.NEUTRAL
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    if (showAddDialog) {
        AddUserDialog(
            onConfirm = { fullName, username, role, pin ->
                viewModel.createUser(fullName, username, role, pin) {
                    showAddDialog = false
                }
            },
            onDismiss = { showAddDialog = false }
        )
    }

    if (showSwitchDialog) {
        SwitchUserDialog(
            users = state.users,
            currentUserId = state.activeUser?.userId,
            requirePin = state.settings?.requirePinOnUserSwitch ?: true,
            onSwitchUser = { targetId, pin ->
                viewModel.switchUser(targetId, pin) {
                    showSwitchDialog = false
                }
            },
            onDismiss = { showSwitchDialog = false }
        )
    }
}

@Composable
private fun UserAccountRowCard(
    user: UserAccount,
    canManage: Boolean,
    onToggleStatus: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = user.fullName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    if (user.isCurrentSession) {
                        ErpStatusBadge(text = "الجلسة النشطة", tone = BadgeTone.INFO)
                    }
                }
                Text(
                    text = "@${user.username} • ${user.role.arabicTitle}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ErpStatusBadge(
                    text = if (user.isActive) "نشط" else "معطّل",
                    tone = if (user.isActive) BadgeTone.SUCCESS else BadgeTone.ERROR
                )
                if (canManage) {
                    Switch(
                        checked = user.isActive,
                        onCheckedChange = { onToggleStatus() }
                    )
                }
            }
        }
    }
}

@Composable
private fun AddUserDialog(
    onConfirm: (fullName: String, username: String, role: UserRole, pin: String) -> Unit,
    onDismiss: () -> Unit
) {
    var fullName by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var role by remember { mutableStateOf(UserRole.CASHIER) }
    var pin by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إضافة مستخدم جديد للمتجر", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ErpTextField(
                    value = fullName,
                    onValueChange = { fullName = it },
                    label = "الاسم الكامل *",
                    placeholder = "مثال: أحمد صالح",
                    testTag = "dialog_user_fullname_input"
                )
                ErpTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = "اسم المستخدم *",
                    placeholder = "مثال: ahmed_cashier",
                    testTag = "dialog_user_username_input"
                )
                ErpDropdownSelector(
                    label = "الدور الوظيفي والصلاحيات",
                    selectedItem = role,
                    items = UserRole.entries.filter { it != UserRole.OWNER },
                    itemLabel = { it.arabicTitle },
                    onItemSelected = { role = it },
                    testTag = "dialog_user_role_selector"
                )
                ErpPinTextField(
                    value = pin,
                    onValueChange = { pin = it },
                    label = "رمز الدخول (PIN) *",
                    supportingText = "من 4 إلى 8 أرقام (يُحفظ مشفراً)",
                    testTag = "dialog_user_pin_input"
                )
            }
        },
        confirmButton = {
            ErpPrimaryButton(
                text = "حفظ المستخدم",
                onClick = { onConfirm(fullName, username, role, pin) },
                testTag = "dialog_save_user_button"
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("إلغاء", style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}
