package com.example.ui.screens.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.domain.model.ProductCategory
import com.example.domain.model.UnitOfMeasure
import com.example.ui.components.BadgeTone
import com.example.ui.components.ErpAlertStrip
import com.example.ui.components.ErpDangerButton
import com.example.ui.components.ErpDropdownSelector
import com.example.ui.components.ErpMoneyTextField
import com.example.ui.components.ErpPrimaryButton
import com.example.ui.components.ErpTextField
import com.example.ui.theme.ErpSpacing

/**
 * مستضيف جميع حوارات إدارة الدليل وفق [CatalogUiState.activeDialog] (Phase 7.2-U7-B2).
 *
 * - مرتبط حصراً بـ [CatalogUiState] ونداءات [CatalogViewModel].
 * - محروس بـ [CatalogUiState.canManageCatalog] و`!isRecoveryUnverified`.
 * - يطبق قرار D3-A المبسّط، وقرار E5 (لا تعطيل للوحدات أو التحويلات)، ودعم ماسح الباركود HID.
 */
@Composable
fun CatalogActiveDialogHost(
    uiState: CatalogUiState,
    onUpdateProductDraft: ((ProductFormDraft) -> ProductFormDraft) -> Unit,
    onSubmitProductForm: () -> Unit,
    onConfirmArchiveProduct: () -> Unit,
    onConfirmUnarchiveProduct: () -> Unit,
    onUpdateCategoryDraft: ((CategoryFormDraft) -> CategoryFormDraft) -> Unit,
    onSubmitCategoryForm: () -> Unit,
    onUpdateUnitDraft: ((UnitFormDraft) -> UnitFormDraft) -> Unit,
    onSubmitUnitForm: () -> Unit,
    onUpdateConversionDraft: ((ConversionFormDraft) -> ConversionFormDraft) -> Unit,
    onSubmitConversionForm: () -> Unit,
    onConfirmDeleteConversion: () -> Unit,
    onUpdateBarcodeDraft: ((BarcodeFormDraft) -> BarcodeFormDraft) -> Unit,
    onSubmitBarcodeForm: () -> Unit,
    onConfirmDeleteBarcode: () -> Unit,
    onDismissDialog: () -> Unit
) {
    if (uiState.isRecoveryUnverified || !uiState.canManageCatalog) return
    val dialog = uiState.activeDialog ?: return
    if (dialog.scopeKey != uiState.scopeKey) return

    when (dialog) {
        is CatalogDialogState.ProductForm -> {
            ProductFormDialog(
                uiState = uiState,
                draft = dialog.draft,
                onUpdateDraft = onUpdateProductDraft,
                onSubmit = onSubmitProductForm,
                onDismiss = onDismissDialog
            )
        }

        is CatalogDialogState.CategoryForm -> {
            CategoryFormDialog(
                uiState = uiState,
                draft = dialog.draft,
                onUpdateDraft = onUpdateCategoryDraft,
                onSubmit = onSubmitCategoryForm,
                onDismiss = onDismissDialog
            )
        }

        is CatalogDialogState.UnitForm -> {
            UnitFormDialog(
                draft = dialog.draft,
                isSubmitting = uiState.isSubmitting,
                onUpdateDraft = onUpdateUnitDraft,
                onSubmit = onSubmitUnitForm,
                onDismiss = onDismissDialog
            )
        }

        is CatalogDialogState.ConversionForm -> {
            ConversionFormDialog(
                uiState = uiState,
                draft = dialog.draft,
                onUpdateDraft = onUpdateConversionDraft,
                onSubmit = onSubmitConversionForm,
                onDismiss = onDismissDialog
            )
        }

        is CatalogDialogState.BarcodeForm -> {
            BarcodeFormDialog(
                uiState = uiState,
                draft = dialog.draft,
                onUpdateDraft = onUpdateBarcodeDraft,
                onSubmit = onSubmitBarcodeForm,
                onDismiss = onDismissDialog
            )
        }

        is CatalogDialogState.ConfirmArchiveProduct -> {
            CatalogConfirmActionDialog(
                title = "تأكيد أرشفة الصنف",
                message = "سيتم أرشفة الصنف \"${dialog.product.name}\" (${dialog.product.sku}) وإيقاف بيعه وتوريده مع الحفاظ الكامل على تاريخه المخزني.",
                confirmText = "أرشفة الصنف",
                isDestructive = true,
                isSubmitting = uiState.isSubmitting,
                dialogTestTag = "catalog_confirm_archive_dialog",
                confirmButtonTestTag = "catalog_confirm_archive_button",
                onConfirm = onConfirmArchiveProduct,
                onDismiss = onDismissDialog
            )
        }

        is CatalogDialogState.ConfirmUnarchiveProduct -> {
            CatalogConfirmActionDialog(
                title = "تأكيد إلغاء أرشفة الصنف",
                message = "سيتم إعادة تفعيل الصنف \"${dialog.product.name}\" (${dialog.product.sku}) ليصبح متاحاً للتشغيل مجدداً.",
                confirmText = "إلغاء الأرشفة",
                isDestructive = false,
                isSubmitting = uiState.isSubmitting,
                dialogTestTag = "catalog_confirm_unarchive_dialog",
                confirmButtonTestTag = "catalog_confirm_unarchive_button",
                onConfirm = onConfirmUnarchiveProduct,
                onDismiss = onDismissDialog
            )
        }

        is CatalogDialogState.ConfirmDeleteConversion -> {
            CatalogConfirmActionDialog(
                title = "حذف تحويل وحدة غير مستخدم",
                message = "هل تريد حذف تحويل الوحدة \"${dialog.unitName}\" من الصنف \"${dialog.product.name}\"؟ يُسمح بالحذف فقط للتحويلات الفرعية غير المستخدمة (قرار E5).",
                confirmText = "حذف التحويل",
                isDestructive = true,
                isSubmitting = uiState.isSubmitting,
                dialogTestTag = "catalog_confirm_delete_conversion_dialog",
                confirmButtonTestTag = "catalog_confirm_delete_conversion_button",
                onConfirm = onConfirmDeleteConversion,
                onDismiss = onDismissDialog
            )
        }

        is CatalogDialogState.ConfirmDeleteBarcode -> {
            val primaryNote = if (dialog.barcode.isPrimary) {
                "\nملاحظة: هذا الباركود معيّن كأساسي حالياً؛ بعد حذفه سيبقى الصنف بلا باركود أساسي حتى تعيين باركود آخر."
            } else {
                ""
            }
            CatalogConfirmActionDialog(
                title = "حذف الباركود",
                message = "هل تريد حذف الباركود \"${dialog.barcode.barcode}\" من الصنف \"${dialog.product.name}\"؟$primaryNote",
                confirmText = "حذف الباركود",
                isDestructive = true,
                isSubmitting = uiState.isSubmitting,
                dialogTestTag = "catalog_confirm_delete_barcode_dialog",
                confirmButtonTestTag = "catalog_confirm_delete_barcode_button",
                onConfirm = onConfirmDeleteBarcode,
                onDismiss = onDismissDialog
            )
        }
    }
}

private data class OptionalCategoryOption(
    val categoryId: String?,
    val label: String
)

private data class UnitOption(
    val unitId: String,
    val label: String
)

@Composable
private fun ProductFormDialog(
    uiState: CatalogUiState,
    draft: ProductFormDraft,
    onUpdateDraft: ((ProductFormDraft) -> ProductFormDraft) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit
) {
    val isSubmitting = uiState.isSubmitting
    val currency = uiState.storeCurrency
    val canSubmitPricing = currency != null && !isSubmitting

    val categoryOptions = remember(uiState.categories, draft.categoryId) {
        buildList {
            add(OptionalCategoryOption(null, "بدون تصنيف"))
            uiState.categories
                .filter { it.isActive || it.categoryId == draft.categoryId }
                .forEach { cat ->
                    add(OptionalCategoryOption(cat.categoryId, cat.name))
                }
        }
    }
    val selectedCategoryOption = categoryOptions.firstOrNull { it.categoryId == draft.categoryId }
        ?: categoryOptions.first()

    val unitOptions = remember(uiState.activeUnitsForSelection, uiState.units, draft.baseUnitId) {
        val baseList = uiState.activeUnitsForSelection.toMutableList()
        if (draft.baseUnitId.isNotBlank() && baseList.none { it.unitId == draft.baseUnitId }) {
            uiState.units.firstOrNull { it.unitId == draft.baseUnitId }?.let { baseList.add(0, it) }
        }
        baseList.map { UnitOption(it.unitId, "${it.nameAr} (${it.code})") }
    }
    val selectedUnitOption = unitOptions.firstOrNull { it.unitId == draft.baseUnitId }
        ?: UnitOption("", "اختر وحدة القياس الأساسية")

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        modifier = Modifier.testTag("catalog_product_form_dialog"),
        title = {
            Text(
                text = if (draft.isEditMode) "تعديل بيانات الصنف" else "إضافة صنف جديد",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
            ) {
                if (!draft.isEditMode) {
                    Text(
                        text = "أدخل البيانات الأساسية للصنف الآن؛ ويمكنك إضافة تحويلات الوحدات والباركود مباشرةً من لوحة التفاصيل بعد الحفظ.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("product_form_d3a_hint")
                    )
                }

                if (currency == null) {
                    ErpAlertStrip(
                        title = "عملة المتجر غير متوفرة",
                        description = "لا يمكن حفظ التسعير قبل تحميل عملة المتجر الفعلية.",
                        tone = BadgeTone.WARNING,
                        icon = Icons.Rounded.WarningAmber,
                        modifier = Modifier.testTag("product_form_missing_currency_notice")
                    )
                }

                ErpTextField(
                    value = draft.sku,
                    onValueChange = { value -> onUpdateDraft { it.copy(sku = value) } },
                    label = "رمز الصنف (SKU) *",
                    enabled = !isSubmitting,
                    testTag = "product_form_sku_input"
                )

                ErpTextField(
                    value = draft.name,
                    onValueChange = { value -> onUpdateDraft { it.copy(name = value) } },
                    label = "اسم الصنف *",
                    enabled = !isSubmitting,
                    testTag = "product_form_name_input"
                )

                ErpTextField(
                    value = draft.description,
                    onValueChange = { value -> onUpdateDraft { it.copy(description = value) } },
                    label = "وصف مختصر (اختياري)",
                    singleLine = false,
                    enabled = !isSubmitting,
                    testTag = "product_form_description_input"
                )

                ErpDropdownSelector(
                    label = "التصنيف",
                    selectedItem = selectedCategoryOption,
                    items = categoryOptions,
                    itemLabel = { it.label },
                    onItemSelected = { selected ->
                        onUpdateDraft { it.copy(categoryId = selected.categoryId) }
                    },
                    enabled = !isSubmitting,
                    testTag = "product_form_category_selector"
                )

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ErpDropdownSelector(
                        label = "وحدة القياس الأساسية *",
                        selectedItem = selectedUnitOption,
                        items = unitOptions,
                        itemLabel = { it.label },
                        onItemSelected = { selected ->
                            onUpdateDraft { it.copy(baseUnitId = selected.unitId) }
                        },
                        enabled = !isSubmitting && draft.canEditBaseUnit && unitOptions.isNotEmpty(),
                        testTag = "product_form_base_unit_selector"
                    )
                    if (!draft.canEditBaseUnit && !draft.baseUnitLockReason.isNullOrBlank()) {
                        LockReasonNoticeRow(
                            text = draft.baseUnitLockReason,
                            testTag = "product_form_base_unit_lock_reason"
                        )
                    }
                }

                ErpMoneyTextField(
                    value = draft.defaultSalePriceInput,
                    onValueChange = { value -> onUpdateDraft { it.copy(defaultSalePriceInput = value) } },
                    label = "سعر البيع الافتراضي *",
                    currencySymbol = currency?.symbol.orEmpty(),
                    enabled = canSubmitPricing,
                    testTag = "product_form_sale_price_input"
                )

                ErpTextField(
                    value = draft.taxRatePercentInput,
                    onValueChange = { value -> onUpdateDraft { it.copy(taxRatePercentInput = value) } },
                    label = "نسبة الضريبة % (اختياري)",
                    supportingText = "اتركه فارغاً لوراثة ضريبة المتجر (${uiState.storeDefaultTaxRatePercent.stripTrailingZeros().toPlainString()}%)",
                    keyboardType = KeyboardType.Decimal,
                    enabled = !isSubmitting,
                    testTag = "product_form_tax_rate_input"
                )

                ErpTextField(
                    value = draft.minStockLevelInput,
                    onValueChange = { value -> onUpdateDraft { it.copy(minStockLevelInput = value) } },
                    label = "حد التنبيه الأدنى للمخزون",
                    keyboardType = KeyboardType.Decimal,
                    enabled = !isSubmitting,
                    testTag = "product_form_min_stock_input"
                )

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    DialogSwitchRow(
                        title = "تتبع تواريخ الصلاحية (FEFO)",
                        subtitle = "يلزم تسجيل رقم الدفعة وتاريخ الانتهاء عند التوريد والصرف.",
                        checked = draft.trackExpiry,
                        enabled = !isSubmitting && draft.canEditTrackExpiry,
                        onCheckedChange = { checked -> onUpdateDraft { it.copy(trackExpiry = checked) } },
                        testTag = "product_form_track_expiry_switch"
                    )
                    if (!draft.canEditTrackExpiry && !draft.trackExpiryLockReason.isNullOrBlank()) {
                        LockReasonNoticeRow(
                            text = draft.trackExpiryLockReason,
                            testTag = "product_form_track_expiry_lock_reason"
                        )
                    }
                }

                DialogSwitchRow(
                    title = "السماح بالكميات الكسرية",
                    subtitle = "مناسب لأصناف الوزن والقياس (مثل 0.5 كجم).",
                    checked = draft.allowFractionalQty,
                    enabled = !isSubmitting,
                    onCheckedChange = { checked -> onUpdateDraft { it.copy(allowFractionalQty = checked) } },
                    testTag = "product_form_fractional_switch"
                )

                if (!draft.validationError.isNullOrBlank()) {
                    ValidationErrorText(
                        message = draft.validationError,
                        testTag = "product_form_validation_error"
                    )
                }
            }
        },
        confirmButton = {
            ErpPrimaryButton(
                text = if (draft.isEditMode) "حفظ التعديلات" else "إنشاء الصنف",
                onClick = onSubmit,
                enabled = canSubmitPricing,
                isLoading = isSubmitting,
                testTag = "product_form_submit_button"
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSubmitting,
                modifier = Modifier.testTag("product_form_cancel_button")
            ) {
                Text("إلغاء", style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

@Composable
private fun CategoryFormDialog(
    uiState: CatalogUiState,
    draft: CategoryFormDraft,
    onUpdateDraft: ((CategoryFormDraft) -> CategoryFormDraft) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit
) {
    val isSubmitting = uiState.isSubmitting
    val availableParents: List<ProductCategory> = remember(uiState.categories, draft.editingCategoryId, draft.originalParentCategoryId, draft.forbiddenParentIds) {
        uiState.availableParentCategoriesFor(draft)
            .filterNot { it.categoryId in draft.forbiddenParentIds }
    }
    val parentOptions = remember(availableParents) {
        buildList {
            add(OptionalCategoryOption(null, "تصنيف رئيسي (بدون أب)"))
            availableParents.forEach { cat ->
                add(OptionalCategoryOption(cat.categoryId, cat.name))
            }
        }
    }
    val selectedParent = parentOptions.firstOrNull { it.categoryId == draft.parentCategoryId }
        ?: parentOptions.first()

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        modifier = Modifier.testTag("catalog_category_form_dialog"),
        title = {
            Text(
                text = if (draft.isEditMode) "تعديل التصنيف" else "إضافة تصنيف جديد",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
            ) {
                ErpTextField(
                    value = draft.name,
                    onValueChange = { value -> onUpdateDraft { it.copy(name = value) } },
                    label = "اسم التصنيف *",
                    enabled = !isSubmitting,
                    testTag = "category_form_name_input"
                )

                ErpTextField(
                    value = draft.description,
                    onValueChange = { value -> onUpdateDraft { it.copy(description = value) } },
                    label = "وصف التصنيف (اختياري)",
                    singleLine = false,
                    enabled = !isSubmitting,
                    testTag = "category_form_description_input"
                )

                ErpDropdownSelector(
                    label = "التصنيف الأب",
                    selectedItem = selectedParent,
                    items = parentOptions,
                    itemLabel = { it.label },
                    onItemSelected = { selected ->
                        onUpdateDraft { it.copy(parentCategoryId = selected.categoryId) }
                    },
                    enabled = !isSubmitting,
                    testTag = "category_form_parent_selector"
                )

                ErpTextField(
                    value = draft.sortOrderInput,
                    onValueChange = { value -> onUpdateDraft { it.copy(sortOrderInput = value) } },
                    label = "ترتيب العرض",
                    keyboardType = KeyboardType.Number,
                    enabled = !isSubmitting,
                    testTag = "category_form_sort_order_input"
                )

                if (draft.isEditMode) {
                    DialogSwitchRow(
                        title = "التصنيف نشط",
                        subtitle = "التصنيفات غير النشطة لا تظهر عند ربط أصناف جديدة.",
                        checked = draft.isActive,
                        enabled = !isSubmitting,
                        onCheckedChange = { checked -> onUpdateDraft { it.copy(isActive = checked) } },
                        testTag = "category_form_active_switch"
                    )
                }

                if (!draft.validationError.isNullOrBlank()) {
                    ValidationErrorText(
                        message = draft.validationError,
                        testTag = "category_form_validation_error"
                    )
                }
            }
        },
        confirmButton = {
            ErpPrimaryButton(
                text = if (draft.isEditMode) "حفظ التعديلات" else "حفظ التصنيف",
                onClick = onSubmit,
                enabled = !isSubmitting,
                isLoading = isSubmitting,
                testTag = "category_form_submit_button"
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSubmitting,
                modifier = Modifier.testTag("category_form_cancel_button")
            ) {
                Text("إلغاء", style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

@Composable
private fun UnitFormDialog(
    draft: UnitFormDraft,
    isSubmitting: Boolean,
    onUpdateDraft: ((UnitFormDraft) -> UnitFormDraft) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        modifier = Modifier.testTag("catalog_unit_form_dialog"),
        title = {
            Text(
                text = if (draft.isEditMode) "تعديل وحدة القياس" else "إضافة وحدة قياس",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
            ) {
                ErpTextField(
                    value = draft.nameAr,
                    onValueChange = { value -> onUpdateDraft { it.copy(nameAr = value) } },
                    label = "اسم الوحدة بالعربية *",
                    placeholder = "مثل: حبة، كرتون، كيلو",
                    enabled = !isSubmitting,
                    testTag = "unit_form_name_input"
                )

                ErpTextField(
                    value = draft.code,
                    onValueChange = { value -> onUpdateDraft { it.copy(code = value) } },
                    label = "رمز / اختصار الوحدة *",
                    placeholder = "مثل: PCS، CTN، KG",
                    enabled = !isSubmitting,
                    testTag = "unit_form_code_input"
                )

                DialogSwitchRow(
                    title = "السماح بالكميات الكسرية",
                    subtitle = "تتيح إدخال كسور عشرية عند استخدام هذه الوحدة.",
                    checked = draft.allowFractionalQty,
                    enabled = !isSubmitting,
                    onCheckedChange = { checked -> onUpdateDraft { it.copy(allowFractionalQty = checked) } },
                    testTag = "unit_form_fractional_switch"
                )

                if (!draft.validationError.isNullOrBlank()) {
                    ValidationErrorText(
                        message = draft.validationError,
                        testTag = "unit_form_validation_error"
                    )
                }
            }
        },
        confirmButton = {
            ErpPrimaryButton(
                text = if (draft.isEditMode) "حفظ التعديلات" else "حفظ الوحدة",
                onClick = onSubmit,
                enabled = !isSubmitting,
                isLoading = isSubmitting,
                testTag = "unit_form_submit_button"
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSubmitting,
                modifier = Modifier.testTag("unit_form_cancel_button")
            ) {
                Text("إلغاء", style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

@Composable
private fun ConversionFormDialog(
    uiState: CatalogUiState,
    draft: ConversionFormDraft,
    onUpdateDraft: ((ConversionFormDraft) -> ConversionFormDraft) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit
) {
    val isSubmitting = uiState.isSubmitting
    val currency = uiState.storeCurrency
    val canSubmitPricing = currency != null && !isSubmitting

    val availableUnits: List<UnitOfMeasure> = remember(uiState.activeUnitsForSelection, uiState.selectedProductDetail, draft.productId) {
        uiState.availableUnitsForNewConversion(draft.productId)
    }
    val unitOptions = remember(availableUnits, uiState.units, draft.unitId, draft.isEditMode) {
        if (draft.isEditMode) {
            val current = uiState.units.firstOrNull { it.unitId == draft.unitId }
            listOf(UnitOption(draft.unitId, current?.let { "${it.nameAr} (${it.code})" } ?: draft.unitId))
        } else {
            availableUnits.map { UnitOption(it.unitId, "${it.nameAr} (${it.code})") }
        }
    }
    val selectedUnitOption = unitOptions.firstOrNull { it.unitId == draft.unitId }
        ?: UnitOption("", "لا توجد وحدات فرعية متاحة")

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        modifier = Modifier.testTag("catalog_conversion_form_dialog"),
        title = {
            Text(
                text = if (draft.isEditMode) "تعديل تحويل الوحدة" else "إضافة تحويل وحدة فرعية",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
            ) {
                if (currency == null) {
                    ErpAlertStrip(
                        title = "عملة المتجر غير متوفرة",
                        description = "لا يمكن حفظ سعر التحويل قبل تحميل عملة المتجر الفعلية.",
                        tone = BadgeTone.WARNING,
                        icon = Icons.Rounded.WarningAmber,
                        modifier = Modifier.testTag("conversion_form_missing_currency_notice")
                    )
                }

                ErpDropdownSelector(
                    label = "الوحدة الفرعية *",
                    selectedItem = selectedUnitOption,
                    items = unitOptions,
                    itemLabel = { it.label },
                    onItemSelected = { selected ->
                        onUpdateDraft { it.copy(unitId = selected.unitId) }
                    },
                    enabled = !isSubmitting && !draft.isEditMode && unitOptions.isNotEmpty(),
                    testTag = "conversion_form_unit_selector"
                )

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ErpTextField(
                        value = draft.factorToBaseInput,
                        onValueChange = { value -> onUpdateDraft { it.copy(factorToBaseInput = value) } },
                        label = "معامل التحويل إلى الوحدة الأساسية *",
                        placeholder = "مثال: 12 للكرتون",
                        keyboardType = KeyboardType.Decimal,
                        enabled = !isSubmitting && draft.canEditFactor,
                        testTag = "conversion_form_factor_input"
                    )
                    if (!draft.canEditFactor && !draft.factorLockReason.isNullOrBlank()) {
                        LockReasonNoticeRow(
                            text = draft.factorLockReason,
                            testTag = "conversion_form_factor_lock_reason"
                        )
                    }
                }

                ErpMoneyTextField(
                    value = draft.salePriceInput,
                    onValueChange = { value -> onUpdateDraft { it.copy(salePriceInput = value) } },
                    label = "سعر بيع هذه الوحدة *",
                    currencySymbol = currency?.symbol.orEmpty(),
                    enabled = canSubmitPricing,
                    testTag = "conversion_form_sale_price_input"
                )

                DialogSwitchRow(
                    title = "وحدة افتراضية للشراء",
                    subtitle = "تُقترح افتراضياً عند تسجيل المشتريات لهذا الصنف.",
                    checked = draft.isDefaultPurchaseUnit,
                    enabled = !isSubmitting,
                    onCheckedChange = { checked -> onUpdateDraft { it.copy(isDefaultPurchaseUnit = checked) } },
                    testTag = "conversion_form_default_purchase_switch"
                )

                DialogSwitchRow(
                    title = "وحدة افتراضية للبيع",
                    subtitle = "تُقترح افتراضياً في شاشة نقطة البيع.",
                    checked = draft.isDefaultSaleUnit,
                    enabled = !isSubmitting,
                    onCheckedChange = { checked -> onUpdateDraft { it.copy(isDefaultSaleUnit = checked) } },
                    testTag = "conversion_form_default_sale_switch"
                )

                if (!draft.validationError.isNullOrBlank()) {
                    ValidationErrorText(
                        message = draft.validationError,
                        testTag = "conversion_form_validation_error"
                    )
                }
            }
        },
        confirmButton = {
            ErpPrimaryButton(
                text = if (draft.isEditMode) "حفظ التحويل" else "إضافة التحويل",
                onClick = onSubmit,
                enabled = canSubmitPricing && (draft.isEditMode || unitOptions.isNotEmpty()),
                isLoading = isSubmitting,
                testTag = "conversion_form_submit_button"
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSubmitting,
                modifier = Modifier.testTag("conversion_form_cancel_button")
            ) {
                Text("إلغاء", style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

@Composable
private fun BarcodeFormDialog(
    uiState: CatalogUiState,
    draft: BarcodeFormDraft,
    onUpdateDraft: ((BarcodeFormDraft) -> BarcodeFormDraft) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit
) {
    val isSubmitting = uiState.isSubmitting
    val unitMap = remember(uiState.units) { uiState.units.associateBy { it.unitId } }
    val activeConversions = uiState.selectedProductDetail
        ?.takeIf { it.product.productId == draft.productId }
        ?.activeConversionsForBarcode
        .orEmpty()
    val unitOptions = remember(activeConversions, unitMap, draft.unitId) {
        val mapped = activeConversions.map { conv ->
            val unit = unitMap[conv.unitId]
            val label = unit?.let { "${it.nameAr} (${it.code})" } ?: conv.unitId
            UnitOption(conv.unitId, label)
        }
        if (mapped.isNotEmpty()) {
            mapped
        } else if (draft.unitId.isNotBlank()) {
            val fallbackUnit = unitMap[draft.unitId]
            listOf(UnitOption(draft.unitId, fallbackUnit?.let { "${it.nameAr} (${it.code})" } ?: draft.unitId))
        } else {
            emptyList()
        }
    }
    val selectedUnitOption = unitOptions.firstOrNull { it.unitId == draft.unitId }
        ?: unitOptions.firstOrNull()
        ?: UnitOption("", "اختر وحدة التحويل")

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        modifier = Modifier.testTag("catalog_barcode_form_dialog"),
        title = {
            Text(
                text = "إضافة باركود للصنف",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
            ) {
                OutlinedTextField(
                    value = draft.barcodeInput,
                    onValueChange = { raw ->
                        val cleaned = raw.replace("\r", "").replace("\n", "")
                        onUpdateDraft { it.copy(barcodeInput = cleaned) }
                    },
                    label = { Text("قيمة الباركود *", style = MaterialTheme.typography.bodyMedium) },
                    placeholder = { Text("امسح بالماسح (HID) أو أدخل يدوياً", style = MaterialTheme.typography.bodyMedium) },
                    leadingIcon = {
                        Icon(imageVector = Icons.Rounded.QrCodeScanner, contentDescription = null)
                    },
                    supportingText = {
                        Text(
                            text = "يدعم المسح المباشر بماسح الباركود HID والضغط على Enter للحفظ الفوري.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    },
                    singleLine = true,
                    enabled = !isSubmitting,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { if (!isSubmitting) onSubmit() }
                    ),
                    shape = MaterialTheme.shapes.medium,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onPreviewKeyEvent { keyEvent ->
                            val isEnterKey = keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter
                            if (isEnterKey) {
                                if (keyEvent.type == KeyEventType.KeyDown && !isSubmitting) {
                                    onSubmit()
                                }
                                true
                            } else {
                                false
                            }
                        }
                        .testTag("barcode_form_input")
                )

                ErpDropdownSelector(
                    label = "الوحدة المرتبطة بالباركود *",
                    selectedItem = selectedUnitOption,
                    items = unitOptions,
                    itemLabel = { it.label },
                    onItemSelected = { selected ->
                        onUpdateDraft { it.copy(unitId = selected.unitId) }
                    },
                    enabled = !isSubmitting && unitOptions.isNotEmpty(),
                    testTag = "barcode_form_unit_selector"
                )

                DialogSwitchRow(
                    title = "تعيين كباركود أساسي",
                    subtitle = "يُعرض كباركود رئيسي لبطاقة الصنف.",
                    checked = draft.isPrimary,
                    enabled = !isSubmitting,
                    onCheckedChange = { checked -> onUpdateDraft { it.copy(isPrimary = checked) } },
                    testTag = "barcode_form_primary_switch"
                )

                if (!draft.validationError.isNullOrBlank()) {
                    ValidationErrorText(
                        message = draft.validationError,
                        testTag = "barcode_form_validation_error"
                    )
                }
            }
        },
        confirmButton = {
            ErpPrimaryButton(
                text = "حفظ الباركود",
                onClick = onSubmit,
                enabled = !isSubmitting,
                isLoading = isSubmitting,
                testTag = "barcode_form_submit_button"
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSubmitting,
                modifier = Modifier.testTag("barcode_form_cancel_button")
            ) {
                Text("إلغاء", style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

@Composable
private fun CatalogConfirmActionDialog(
    title: String,
    message: String,
    confirmText: String,
    isDestructive: Boolean,
    isSubmitting: Boolean,
    dialogTestTag: String,
    confirmButtonTestTag: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        modifier = Modifier.testTag(dialogTestTag),
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            if (isDestructive) {
                ErpDangerButton(
                    text = confirmText,
                    onClick = onConfirm,
                    enabled = !isSubmitting,
                    testTag = confirmButtonTestTag
                )
            } else {
                ErpPrimaryButton(
                    text = confirmText,
                    onClick = onConfirm,
                    enabled = !isSubmitting,
                    isLoading = isSubmitting,
                    testTag = confirmButtonTestTag
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSubmitting,
                modifier = Modifier.testTag("catalog_confirm_cancel_button")
            ) {
                Text("إلغاء", style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

@Composable
private fun DialogSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = ErpSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun LockReasonNoticeRow(
    text: String,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ValidationErrorText(
    message: String,
    testTag: String
) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    )
}
