package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.TableRows
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.ErpBorders
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import com.example.ui.theme.ErpTextStyles
import com.example.ui.theme.ErpTheme

data class ErpTableColumn<T>(
    val header: String,
    val weight: Float,
    val isNumeric: Boolean = false,
    val align: TextAlign = TextAlign.Start,
    val valueProvider: (T) -> String
)

/**
 * مكوّن جدول محاسبي تجاري موحد (ErpDataTable):
 * يلتزم برموز Design System مع ترويسة مميزة، صفوف مريحة للمس، أرقام متساوية العرض، وحالة فارغة واضحة.
 */
@Composable
fun <T> ErpDataTable(
    columns: List<ErpTableColumn<T>>,
    rows: List<T>,
    modifier: Modifier = Modifier,
    emptyTitle: String = "لا توجد سجلات بعد",
    emptySubtitle: String = "ستظهر البيانات هنا تلقائياً فور تسجيل العمليات.",
    emptyAction: (@Composable () -> Unit)? = null,
    onRowClick: ((T) -> Unit)? = null
) {
    val semantic = ErpTheme.semanticColors

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // صف الترويسة
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(semantic.tableHeaderBg)
                    .padding(horizontal = ErpSpacing.sm, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                columns.forEach { col ->
                    Text(
                        text = col.header,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = semantic.tableHeaderText,
                        textAlign = col.align,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(col.weight)
                            .padding(horizontal = ErpSpacing.xxs)
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            if (rows.isEmpty()) {
                ErpEmptyState(
                    icon = Icons.Rounded.TableRows,
                    title = emptyTitle,
                    subtitle = emptySubtitle,
                    actionButton = emptyAction
                )
            } else {
                rows.forEachIndexed { index, item ->
                    val rowBg = if (index % 2 == 1) semantic.tableRowAltBg else MaterialTheme.colorScheme.surface
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = ErpSizes.tableRowMinHeight)
                            .background(rowBg)
                            .then(
                                if (onRowClick != null) Modifier.clickable { onRowClick(item) } else Modifier
                            )
                            .padding(horizontal = ErpSpacing.sm, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        columns.forEach { col ->
                            val style: TextStyle = if (col.isNumeric) {
                                ErpTextStyles.moneySmall
                            } else {
                                MaterialTheme.typography.bodySmall
                            }
                            Text(
                                text = col.valueProvider(item),
                                style = style,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = col.align,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(col.weight)
                                    .padding(horizontal = ErpSpacing.xxs)
                            )
                        }
                    }
                    if (index < rows.lastIndex) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                        )
                    }
                }
            }
        }
    }
}
