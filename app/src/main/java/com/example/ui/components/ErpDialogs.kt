package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.domain.model.UserAccount

@Composable
fun ErpConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    isDestructive: Boolean = false
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = title, style = MaterialTheme.typography.titleLarge) },
        text = { Text(text = message, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            if (isDestructive) {
                ErpDangerButton(text = confirmText, onClick = onConfirm, testTag = "dialog_confirm_button")
            } else {
                ErpPrimaryButton(text = confirmText, onClick = onConfirm, testTag = "dialog_confirm_button")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "إلغاء", style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

@Composable
fun SwitchUserDialog(
    users: List<UserAccount>,
    currentUserId: String?,
    requirePin: Boolean,
    onSwitchUser: (targetUserId: String, pin: String) -> Unit,
    onDismiss: () -> Unit
) {
    val activeUsers = remember(users) { users.filter { it.isActive } }
    var selectedUserId by remember(activeUsers, currentUserId) {
        mutableStateOf(
            activeUsers.firstOrNull { it.userId != currentUserId }?.userId
                ?: activeUsers.firstOrNull()?.userId
                ?: ""
        )
    }
    var enteredPin by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = "تبديل المستخدم النشط", style = MaterialTheme.typography.titleLarge)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "اختر الحساب المراد التبديل إليه للعمل بصلاحياته في المتجر:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                ) {
                    items(activeUsers, key = { it.userId }) { user ->
                        val isSelected = user.userId == selectedUserId
                        val isCurrent = user.userId == currentUserId
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedUserId = user.userId }
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.Person,
                                    contentDescription = null,
                                    tint = if (isSelected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = user.fullName,
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = "${user.role.arabicTitle} • @${user.username}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isCurrent) {
                                    ErpStatusBadge(text = "نشط حالياً", tone = BadgeTone.SUCCESS)
                                }
                            }
                        }
                    }
                }

                if (requirePin && selectedUserId.isNotBlank() && selectedUserId != currentUserId) {
                    ErpPinTextField(
                        value = enteredPin,
                        onValueChange = { enteredPin = it },
                        label = "رمز الدخول (PIN) للحساب المختار",
                        supportingText = "أدخل رمز الدخول للتحقق الأمني",
                        testTag = "switch_user_pin_input"
                    )
                }
            }
        },
        confirmButton = {
            ErpPrimaryButton(
                text = "تبديل الجلسة",
                enabled = selectedUserId.isNotBlank() && selectedUserId != currentUserId &&
                    (!requirePin || enteredPin.length >= 4),
                onClick = { onSwitchUser(selectedUserId, enteredPin) },
                testTag = "confirm_switch_user_button"
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("إلغاء", style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}
