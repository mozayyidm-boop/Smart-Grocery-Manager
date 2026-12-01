package com.example.ui.screens.more

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.Store
import com.example.domain.model.UserAccount
import com.example.ui.components.BadgeTone
import com.example.ui.components.ErpPageHeader
import com.example.ui.components.ErpStatusBadge
import com.example.ui.navigation.ErpNavCategory
import com.example.ui.navigation.ErpSection
import com.example.ui.theme.ErpBorders
import com.example.ui.theme.ErpRadii
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing

/**
 * شاشة "المزيد" المنظمة للأقسام الكثيرة في نظام المحاسبة على الهواتف.
 */
@Composable
fun MoreMenuScreen(
    store: Store?,
    activeUser: UserAccount?,
    onNavigateToRoute: (String) -> Unit
) {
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
                .testTag("more_menu_screen"),
            verticalArrangement = Arrangement.spacedBy(ErpSpacing.sectionGap)
        ) {
            ErpPageHeader(
                title = "جميع أقسام النظام",
                subtitle = if (store != null) {
                    "${store.name} • ${activeUser?.fullName ?: ""} (${activeUser?.role?.arabicTitle ?: ""})"
                } else {
                    "الوصول السريع لكافة الوحدات المحاسبية والإدارية"
                }
            )

            ErpNavCategory.entries.forEach { category ->
                val sections = ErpSection.entries.filter { it.category == category }
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = ErpSpacing.md, vertical = ErpSpacing.sm),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = category.arabicTitle,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (category == ErpNavCategory.ADMIN_SECURITY) {
                                ErpStatusBadge(text = "نشط بالكامل", tone = BadgeTone.SUCCESS)
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        sections.forEachIndexed { index, section ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 60.dp)
                                    .clickable { onNavigateToRoute(section.route) }
                                    .padding(horizontal = ErpSpacing.md, vertical = ErpSpacing.sm)
                                    .testTag("more_${section.testTag}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(ErpRadii.md),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = section.selectedIcon,
                                            contentDescription = section.arabicTitle,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(ErpSizes.iconMd)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = section.arabicTitle,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = section.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            if (index < sections.lastIndex) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                                    modifier = Modifier.padding(horizontal = ErpSpacing.md)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(ErpSpacing.sm))
        }
    }
}
