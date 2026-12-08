package com.example.ui.screens.backup

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.VerifiedUser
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.util.ArabicFormatters
import com.example.domain.model.BackupMetadata
import com.example.domain.model.BackupOperationType
import com.example.ui.components.BadgeTone
import com.example.ui.components.ErpConfirmDialog
import com.example.ui.components.ErpDataTable
import com.example.ui.components.ErpEmptyState
import com.example.ui.components.ErpOutlinedButton
import com.example.ui.components.ErpPageHeader
import com.example.ui.components.ErpPrimaryButton
import com.example.ui.components.ErpSecondaryButton
import com.example.ui.components.ErpSectionCard
import com.example.ui.components.ErpStatusBadge
import com.example.ui.components.ErpTableColumn
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import com.example.ui.theme.ErpTextStyles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun BackupScreen(
    viewModel: BackupViewModel
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var inspectedRecord by remember { mutableStateOf<BackupMetadata?>(null) }
    var pendingRestoreJson by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingLocalRestoreFile by remember { mutableStateOf<String?>(null) }
    var emergencyOwnerPin by remember { mutableStateOf("") }
    var reenrollOwnerPin by remember { mutableStateOf("") }

    // تصدير نسخة احتياطية عبر Android SAF دون الحاجة لأي صلاحيات تخزين على خيط IO
    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        val payload = state.pendingExportPayload
        if (uri == null || payload == null) {
            viewModel.onExternalExportCancelled()
            return@rememberLauncherForActivityResult
        }
        coroutineScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(payload.jsonContent.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error("تعذر فتح مجرى الكتابة للملف المختار.")
                    resolveDisplayName(context, uri) ?: payload.suggestedFileName
                }
            }.onSuccess { displayName ->
                viewModel.onExternalExportWritten(displayName)
            }.onFailure { err ->
                viewModel.onExternalExportIoError(err.localizedMessage ?: "تعذر حفظ الملف.")
            }
        }
    }

    // استيراد ملف نسخة احتياطية عبر Android SAF على خيط IO
    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val content = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: error("تعذر قراءة الملف المختار.")
                    val displayName = resolveDisplayName(context, uri) ?: "backup.json"
                    content to displayName
                }
            }.onSuccess { result ->
                pendingRestoreJson = result
            }.onFailure { err ->
                viewModel.onExternalExportIoError(err.localizedMessage ?: "تعذر قراءة ملف النسخة الاحتياطية.")
            }
        }
    }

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
                .testTag("backup_screen"),
            verticalArrangement = Arrangement.spacedBy(ErpSpacing.sectionGap)
        ) {
            ErpPageHeader(
                title = stringResource(id = R.string.backup_title),
                subtitle = stringResource(id = R.string.backup_subtitle)
            )

            if (state.isRecoveryUnverified) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.errorContainer,
                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("backup_recovery_unverified_banner")
                ) {
                    Column(
                        modifier = Modifier.padding(ErpSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = "تحذير حرج لتعافي قاعدة البيانات",
                                tint = MaterialTheme.colorScheme.error
                            )
                            Text(
                                text = "تنبيه حرج: تعذّر التحقق من تعافي قاعدة البيانات",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Text(
                            text = "تم إيقاف جميع عمليات القراءة والكتابة الاعتيادية تلقائياً (CRITICAL_RECOVERY_UNVERIFIED) لحماية البيانات المالية والمخزنية. أدخل رمز PIN للمالك لاستعادة ملف التراجع المحفوظ أو استيراد نسخة احتياطية موثقة.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        androidx.compose.material3.OutlinedTextField(
                            value = emergencyOwnerPin,
                            onValueChange = { emergencyOwnerPin = it },
                            label = { Text("رمز PIN للمالك (تفويض استعادة الطوارئ)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("emergency_owner_pin_input")
                        )
                        if (state.hasPreservedRollback) {
                            ErpPrimaryButton(
                                text = "استعادة ملف التراجع الأصلي المحفوظ (بتفويض المالك)",
                                icon = Icons.Rounded.History,
                                enabled = !state.isBusy && emergencyOwnerPin.isNotBlank(),
                                isLoading = state.isBusy,
                                onClick = {
                                    val pin = emergencyOwnerPin
                                    emergencyOwnerPin = ""
                                    viewModel.emergencyRestoreFromRollback(pin)
                                },
                                modifier = Modifier.fillMaxWidth(),
                                testTag = "emergency_restore_rollback_button"
                            )
                        }
                    }
                }
            }

            if (!state.isLoading && !state.canManageBackup && !state.isRecoveryUnverified) {
                ErpSectionCard(title = "صلاحية مقيدة", icon = Icons.Rounded.Lock) {
                    ErpEmptyState(
                        icon = Icons.Rounded.Lock,
                        title = "لا تملك صلاحية النسخ الاحتياطي والاستعادة",
                        subtitle = "هذه العمليات مخصصة للمالك أو المدير أو المحاسب فقط."
                    )
                }
                return@Column
            }

            // المسار (A): بطاقة إعادة تأسيس مفتاح استعادة المالك — تظهر للمالك فقط عندما تكون القاعدة READY وسليمة
            // ومخزن التحقق الخارجي مفقوداً أو بحاجة إعادة تأسيس (ممنوع ظهورها في وضع الطوارئ Path B).
            if (state.needsKeystoreReenrollment) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("path_a_reenrollment_card")
                ) {
                    Column(
                        modifier = Modifier.padding(ErpSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = "إعادة تأسيس مفتاح الاستعادة",
                                tint = MaterialTheme.colorScheme.secondary
                            )
                            Text(
                                text = "إعادة تأسيس مفتاح استعادة المالك (Keystore Re-enrollment)",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                        Text(
                            text = "مخزن تفويض استعادة الطوارئ الخارجي غير متاح أو يحتاج إعادة تأسيس بعد تغيّر أمان الجهاز. أدخل رمز PIN للمالك لإعادة بناء مفتاح الحماية وتوثيق العملية في سجل التدقيق.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        androidx.compose.material3.OutlinedTextField(
                            value = reenrollOwnerPin,
                            onValueChange = { reenrollOwnerPin = it },
                            label = { Text("رمز PIN للمالك لتأكيد إعادة التأسيس") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("path_a_owner_pin_input")
                        )
                        ErpPrimaryButton(
                            text = "إعادة تأسيس مفتاح الاستعادة الآن",
                            icon = Icons.Rounded.VerifiedUser,
                            enabled = !state.isBusy && reenrollOwnerPin.isNotBlank(),
                            isLoading = state.isBusy,
                            onClick = {
                                val pin = reenrollOwnerPin
                                reenrollOwnerPin = ""
                                viewModel.reinitializeOwnerRecoveryStore(pin)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            testTag = "path_a_reenroll_button"
                        )
                    }
                }
            }

            // بطاقة معلومات المحرك الاحتياطي والإجراءات الحقيقية
            ErpSectionCard(
                title = "محرك الحماية المحلية (Offline Backup Engine)",
                subtitle = "إصدار مخطط قاعدة البيانات الحالي: v${state.schemaVersion} • التحقق التشفيري: SHA-256",
                icon = Icons.Rounded.Backup,
                headerAction = {
                    ErpStatusBadge(
                        text = if (state.isRecoveryUnverified) "مقفول للأمان" else "بدون فقدان بيانات",
                        tone = if (state.isRecoveryUnverified) BadgeTone.ERROR else BadgeTone.SUCCESS,
                        icon = if (state.isRecoveryUnverified) Icons.Rounded.ErrorOutline else Icons.Rounded.VerifiedUser
                    )
                }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ErpPrimaryButton(
                        text = stringResource(id = R.string.backup_create_local),
                        icon = Icons.Rounded.Save,
                        enabled = !state.isBusy && !state.isRecoveryUnverified && state.canManageBackup,
                        isLoading = state.isBusy,
                        onClick = viewModel::createLocalSnapshot,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "backup_create_local_button"
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ErpSecondaryButton(
                            text = stringResource(id = R.string.backup_export_saf),
                            icon = Icons.Rounded.FileUpload,
                            enabled = !state.isBusy && !state.isRecoveryUnverified && state.canManageBackup,
                            onClick = {
                                viewModel.prepareExternalExport { suggestedName ->
                                    createDocumentLauncher.launch(suggestedName)
                                }
                            },
                            modifier = Modifier.weight(1f),
                            testTag = "backup_export_saf_button"
                        )
                        ErpOutlinedButton(
                            text = stringResource(id = R.string.backup_restore_saf),
                            icon = Icons.Rounded.FileDownload,
                            enabled = !state.isBusy && (state.canManageBackup || state.isRecoveryUnverified),
                            onClick = {
                                openDocumentLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            },
                            modifier = Modifier.weight(1f),
                            testTag = "backup_restore_saf_button"
                        )
                    }
                }
            }

            // جدول سجل النسخ الاحتياطية
            ErpSectionCard(
                title = "سجل النسخ الاحتياطية والاستعادة (${state.history.size})",
                subtitle = "اضغط على أي سجل لفحص بصمة التحقق SHA-256 أو استعادة اللقطة المحلية",
                icon = Icons.Rounded.History
            ) {
                val columns = remember {
                    listOf(
                        ErpTableColumn<BackupMetadata>(
                            header = "النوع",
                            weight = 1.1f,
                            valueProvider = { it.operationType.arabicLabel }
                        ),
                        ErpTableColumn<BackupMetadata>(
                            header = "السجلات",
                            weight = 0.7f,
                            isNumeric = true,
                            align = TextAlign.Center,
                            valueProvider = { "${it.recordCount}" }
                        ),
                        ErpTableColumn<BackupMetadata>(
                            header = "الحجم",
                            weight = 0.9f,
                            isNumeric = true,
                            align = TextAlign.End,
                            valueProvider = { ArabicFormatters.formatFileSize(it.sizeBytes) }
                        ),
                        ErpTableColumn<BackupMetadata>(
                            header = "التاريخ",
                            weight = 1.2f,
                            isNumeric = true,
                            align = TextAlign.End,
                            valueProvider = { ArabicFormatters.formatDateTime(it.createdAt) }
                        )
                    )
                }

                ErpDataTable(
                    columns = columns,
                    rows = state.history,
                    emptyTitle = "لم يتم إنشاء أي نسخة احتياطية بعد",
                    emptySubtitle = "اضغط على \"حفظ لقطة احتياطية سريعة\" لحماية بيانات المتجر فوراً.",
                    onRowClick = { inspectedRecord = it }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    inspectedRecord?.let { record ->
        AlertDialog(
            onDismissRequest = { inspectedRecord = null },
            title = { Text("تفاصيل النسخة الاحتياطية", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("الملف: ${record.fileName}", style = MaterialTheme.typography.bodyMedium)
                    Text("النوع: ${record.operationType.arabicLabel}", style = MaterialTheme.typography.bodyMedium)
                    Text("المنفّذ: ${record.createdByName}", style = MaterialTheme.typography.bodyMedium)
                    Text("عدد السجلات: ${record.recordCount} • مخطط v${record.schemaVersion}", style = MaterialTheme.typography.bodySmall)
                    Text(
                        text = "بصمة التحقق SHA-256:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = record.checksumSha256,
                        style = ErpTextStyles.codeLabel,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            confirmButton = {
                if (record.operationType == BackupOperationType.LOCAL_SNAPSHOT) {
                    ErpPrimaryButton(
                        text = "استعادة هذه اللقطة",
                        onClick = {
                            val fileName = record.fileName
                            inspectedRecord = null
                            pendingLocalRestoreFile = fileName
                        },
                        testTag = "restore_local_snapshot_confirm_trigger"
                    )
                } else {
                    TextButton(onClick = { inspectedRecord = null }) {
                        Text("إغلاق")
                    }
                }
            },
            dismissButton = {
                if (record.operationType == BackupOperationType.LOCAL_SNAPSHOT) {
                    TextButton(onClick = { inspectedRecord = null }) {
                        Text("إغلاق")
                    }
                }
            }
        )
    }

    pendingRestoreJson?.let { (json, fileName) ->
        ErpConfirmDialog(
            title = "تأكيد استعادة النسخة الاحتياطية",
            message = "سيتم التحقق من بصمة SHA-256 للملف \"$fileName\" ثم استبدال بيانات المتجر الحالية ببيانات النسخة المختارة ضمن معاملة آمنة. هل تريد المتابعة؟",
            confirmText = "نعم، استعادة الآن",
            isDestructive = true,
            onConfirm = {
                val pin = emergencyOwnerPin
                emergencyOwnerPin = ""
                pendingRestoreJson = null
                viewModel.restoreFromJsonContent(json, fileName, pin)
            },
            onDismiss = { pendingRestoreJson = null }
        )
    }

    pendingLocalRestoreFile?.let { fileName ->
        ErpConfirmDialog(
            title = "تأكيد استعادة اللقطة المحلية",
            message = "سيتم التحقق من سلامة اللقطة المحلية \"$fileName\" واستعادة حالتها الكاملة داخل قاعدة البيانات. هل تريد المتابعة؟",
            confirmText = "استعادة اللقطة",
            isDestructive = true,
            onConfirm = {
                pendingLocalRestoreFile = null
                viewModel.restoreFromLocalSnapshot(fileName)
            },
            onDismiss = { pendingLocalRestoreFile = null }
        )
    }
}

private fun resolveDisplayName(context: android.content.Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
}
