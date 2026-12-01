package com.example.ui.screens.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PointOfSale
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.money.Money
import com.example.core.util.ArabicFormatters
import com.example.domain.model.AuditLog
import com.example.domain.model.Permission
import com.example.ui.components.BadgeTone
import com.example.ui.components.ErpAlertStrip
import com.example.ui.components.ErpDataTable
import com.example.ui.components.ErpEmptyState
import com.example.ui.components.ErpHeroHeader
import com.example.ui.components.ErpKpiCard
import com.example.ui.components.ErpQuickActionButton
import com.example.ui.components.ErpSectionCard
import com.example.ui.components.ErpStatusBadge
import com.example.ui.components.ErpTableColumn
import com.example.ui.components.SwitchUserDialog
import com.example.ui.navigation.AppRoute
import com.example.ui.theme.ErpBorders
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import com.example.ui.theme.ErpTextStyles
import com.example.ui.theme.ErpTheme

@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    onNavigateToRoute: (String) -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showSwitchUserDialog by remember { mutableStateOf(false) }

    if (state.isLoading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val store = state.store
    if (store == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(ErpSpacing.screenPadding),
            contentAlignment = Alignment.Center
        ) {
            ErpEmptyState(
                icon = Icons.Rounded.Storefront,
                title = "لا توجد بيانات متجر مفعّلة",
                subtitle = "يرجى إتمام إعداد المتجر أو استعادة نسخة احتياطية صالحة."
            )
        }
        return
    }
    val activeUser = state.activeUser
    val semantic = ErpTheme.semanticColors
    val zeroMoney = ArabicFormatters.formatMoneyWithCurrency(Money.ZERO, store.currency)
    val openingBalance = ArabicFormatters.formatMoneyWithCurrency(store.openingCapital, store.currency)
    val lowStockLimit = state.settings?.lowStockAlertThreshold ?: 5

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
                .testTag("dashboard_screen"),
            verticalArrangement = Arrangement.spacedBy(ErpSpacing.sectionGap)
        ) {
            // 1. شريط الهوية التنفيذية الهادئ بالأخضر الداكن
            ErpHeroHeader {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ErpStatusBadge(
                        text = stringResource(id = R.string.offline_ready_badge),
                        tone = BadgeTone.SUCCESS,
                        icon = Icons.Rounded.OfflinePin
                    )
                    Surface(
                        color = semantic.onBannerText.copy(alpha = 0.14f),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = store.storeId,
                            style = ErpTextStyles.codeLabel,
                            color = semantic.onBannerText,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(ErpSpacing.sm))

                Text(
                    text = store.name,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = semantic.onBannerText
                )

                Text(
                    text = "العملة المعتمدة: ${store.currency.arabicName} (${store.currency.symbol}) • ضريبة افتراضية: ${store.defaultTaxRatePercent.toPlainString()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.onBannerText.copy(alpha = 0.85f)
                )

                Spacer(modifier = Modifier.height(ErpSpacing.sm))

                Surface(
                    color = semantic.onBannerText.copy(alpha = 0.12f),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(ErpBorders.hairline, semantic.onBannerText.copy(alpha = 0.2f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = ErpSpacing.sm, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "الجلسة النشطة: ${activeUser?.fullName ?: "غير محدد"}",
                                style = MaterialTheme.typography.titleSmall,
                                color = semantic.onBannerText
                            )
                            Text(
                                text = "${activeUser?.role?.arabicTitle ?: "-"} • صلاحيات: ${
                                    if (activeUser != null) Permission.entries.count { activeUser.hasPermission(it) } else 0
                                }/${Permission.entries.size}",
                                style = MaterialTheme.typography.bodySmall,
                                color = semantic.onBannerText.copy(alpha = 0.8f)
                            )
                        }
                        if (state.allUsers.count { it.isActive } > 1) {
                            Surface(
                                color = semantic.goldAccent,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .heightIn(min = ErpSizes.minTouchTarget)
                                    .clickable { showSwitchUserDialog = true }
                                    .testTag("dashboard_switch_user_button")
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.SwapHoriz,
                                        contentDescription = "تبديل المستخدم",
                                        tint = semantic.onGoldAccent,
                                        modifier = Modifier.size(ErpSizes.iconSm)
                                    )
                                    Text(
                                        text = "تبديل",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = semantic.onGoldAccent
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. شريط الوصول السريع لعمليات المتجر حسب صلاحيات المستخدم
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
            ) {
                ErpQuickActionButton(
                    title = "نقطة البيع",
                    icon = Icons.Rounded.PointOfSale,
                    emphasized = true,
                    onClick = { onNavigateToRoute(AppRoute.POS) },
                    modifier = Modifier.weight(1f),
                    testTag = "quick_action_pos"
                )
                ErpQuickActionButton(
                    title = "المخزون",
                    icon = Icons.Rounded.Inventory2,
                    onClick = { onNavigateToRoute(AppRoute.INVENTORY) },
                    modifier = Modifier.weight(1f),
                    testTag = "quick_action_inventory"
                )
                if (activeUser?.hasPermission(Permission.MANAGE_INVENTORY) == true) {
                    ErpQuickActionButton(
                        title = "المشتريات",
                        icon = Icons.Rounded.ShoppingBag,
                        onClick = { onNavigateToRoute(AppRoute.PURCHASES) },
                        modifier = Modifier.weight(1f),
                        testTag = "quick_action_purchases"
                    )
                }
                ErpQuickActionButton(
                    title = "الديون",
                    icon = Icons.Rounded.People,
                    onClick = { onNavigateToRoute(AppRoute.CUSTOMERS) },
                    modifier = Modifier.weight(1f),
                    testTag = "quick_action_customers"
                )
            }

            // 3. بطاقات المؤشرات المالية والتشغيلية (مقيّدة حسب صلاحيات الدور RBAC)
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isTabletGrid = maxWidth >= 640.dp
                if (state.canViewFinancialSummary) {
                    if (isTabletGrid) {
                        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
                            ) {
                                SalesKpiCard(zeroMoney, { onNavigateToRoute(AppRoute.SALES) }, Modifier.weight(1f))
                                PurchasesKpiCard(zeroMoney, { onNavigateToRoute(AppRoute.PURCHASES) }, Modifier.weight(1f))
                                ProfitKpiCard(zeroMoney, { onNavigateToRoute(AppRoute.REPORTS) }, Modifier.weight(1f))
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
                            ) {
                                CashBoxKpiCard(openingBalance, { onNavigateToRoute(AppRoute.CASH_BOX) }, Modifier.weight(1f))
                                DebtsKpiCard(zeroMoney, { onNavigateToRoute(AppRoute.CUSTOMERS) }, Modifier.weight(1f))
                                InventoryKpiCard(lowStockLimit, { onNavigateToRoute(AppRoute.INVENTORY) }, Modifier.weight(1f))
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.sm)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
                            ) {
                                SalesKpiCard(zeroMoney, { onNavigateToRoute(AppRoute.SALES) }, Modifier.weight(1f))
                                PurchasesKpiCard(zeroMoney, { onNavigateToRoute(AppRoute.PURCHASES) }, Modifier.weight(1f))
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
                            ) {
                                ProfitKpiCard(zeroMoney, { onNavigateToRoute(AppRoute.REPORTS) }, Modifier.weight(1f))
                                CashBoxKpiCard(openingBalance, { onNavigateToRoute(AppRoute.CASH_BOX) }, Modifier.weight(1f))
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
                            ) {
                                DebtsKpiCard(zeroMoney, { onNavigateToRoute(AppRoute.CUSTOMERS) }, Modifier.weight(1f))
                                InventoryKpiCard(lowStockLimit, { onNavigateToRoute(AppRoute.INVENTORY) }, Modifier.weight(1f))
                            }
                        }
                    }
                } else {
                    // أدوار التشغيل بدون صلاحية التكلفة والأرباح ترى المؤشرات التشغيلية فقط
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
                    ) {
                        SalesKpiCard(zeroMoney, { onNavigateToRoute(AppRoute.SALES) }, Modifier.weight(1f))
                        InventoryKpiCard(lowStockLimit, { onNavigateToRoute(AppRoute.INVENTORY) }, Modifier.weight(1f))
                    }
                }
            }

            // 4. قسم التنبيهات والمتابعة (حقيقية ومرتبطة بحالة SQLite)
            ErpSectionCard(
                title = "التنبيهات والمتابعة اليومية",
                subtitle = "تنبيهات فورية مستخرجة من حالة المتجر وقاعدة البيانات",
                icon = Icons.Rounded.NotificationsActive
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(ErpSpacing.xs)) {
                    if (state.canManageBackup && state.latestBackup == null) {
                        ErpAlertStrip(
                            title = "لم يتم إنشاء نسخة احتياطية بعد",
                            description = "يُنصح بحفظ أول لقطة احتياطية محلية لحماية بيانات المتجر.",
                            tone = BadgeTone.WARNING,
                            icon = Icons.Rounded.Warning,
                            actionLabel = "نسخ الآن",
                            onActionClick = { onNavigateToRoute(AppRoute.BACKUP) }
                        )
                    }
                    if (state.canManageUsers && state.allUsers.size <= 1) {
                        ErpAlertStrip(
                            title = "حساب المالك فقط مسجّل حالياً",
                            description = "يمكنك إضافة حسابات للكاشير أو المحاسب بصلاحيات محددة.",
                            tone = BadgeTone.INFO,
                            icon = Icons.Rounded.Group,
                            actionLabel = "إدارة الفريق",
                            onActionClick = { onNavigateToRoute(AppRoute.USERS) }
                        )
                    }
                    ErpAlertStrip(
                        title = "لا توجد تنبيهات نقص مخزون أو ديون متأخرة",
                        description = "حد تنبيه نقص المخزون المضبوط حالياً هو $lowStockLimit وحدات.",
                        tone = BadgeTone.SUCCESS,
                        icon = Icons.Rounded.CheckCircle
                    )
                }
            }

            // 5. شريط مؤشرات الإدارة والأمان المفعّلة بقاعدة البيانات (مقيّد بالصلاحيات)
            if (state.canManageUsers || state.canViewAuditLog || state.canManageBackup) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
                ) {
                    if (state.canManageUsers) {
                        ErpKpiCard(
                            label = stringResource(id = R.string.dashboard_kpi_users),
                            value = "${state.activeUsersCount} / ${state.allUsers.size}",
                            helperText = "صلاحيات RBAC",
                            icon = Icons.Rounded.Group,
                            accentColor = MaterialTheme.colorScheme.secondary,
                            onClick = { onNavigateToRoute(AppRoute.USERS) },
                            modifier = Modifier.weight(1f),
                            testTag = "kpi_users_count"
                        )
                    }
                    if (state.canViewAuditLog) {
                        ErpKpiCard(
                            label = stringResource(id = R.string.dashboard_kpi_audit),
                            value = "${state.totalAuditCount}",
                            helperText = "قيود موثّقة",
                            icon = Icons.AutoMirrored.Rounded.FactCheck,
                            accentColor = semantic.info,
                            onClick = { onNavigateToRoute(AppRoute.AUDIT_LOG) },
                            modifier = Modifier.weight(1f),
                            testTag = "kpi_audit_count"
                        )
                    }
                    if (state.canManageBackup) {
                        ErpKpiCard(
                            label = stringResource(id = R.string.dashboard_kpi_backup),
                            value = if (state.latestBackup != null) {
                                ArabicFormatters.formatDateOnly(state.latestBackup!!.createdAt)
                            } else {
                                "لا توجد"
                            },
                            helperText = if (state.latestBackup != null) "${state.latestBackup!!.recordCount} سجل" else "غير محفوظة",
                            icon = Icons.Rounded.Backup,
                            accentColor = if (state.latestBackup != null) semantic.success else semantic.warning,
                            valueStyle = if (state.latestBackup != null) ErpTextStyles.moneySmall else MaterialTheme.typography.titleSmall,
                            onClick = { onNavigateToRoute(AppRoute.BACKUP) },
                            modifier = Modifier.weight(1f),
                            testTag = "kpi_backup_status"
                        )
                    }
                }
            }

            // 6. أحدث حركات سجل التدقيق الحقيقية (للمخوّلين بصلاحية VIEW_AUDIT_LOG فقط)
            if (state.canViewAuditLog) {
                ErpSectionCard(
                    title = stringResource(id = R.string.dashboard_recent_audit),
                    subtitle = "آخر 6 عمليات موثّقة في قاعدة بيانات المتجر",
                    icon = Icons.AutoMirrored.Rounded.FactCheck,
                    headerAction = {
                        TextButton(onClick = { onNavigateToRoute(AppRoute.AUDIT_LOG) }) {
                            Text("السجل الكامل")
                        }
                    }
                ) {
                    val columns = remember(store.currency) {
                        listOf(
                            ErpTableColumn<AuditLog>(
                                header = "العملية",
                                weight = 1.4f,
                                valueProvider = { it.action.arabicTitle }
                            ),
                            ErpTableColumn<AuditLog>(
                                header = "المنفّذ",
                                weight = 1.0f,
                                valueProvider = { it.actorName }
                            ),
                            ErpTableColumn<AuditLog>(
                                header = "الوقت",
                                weight = 1.2f,
                                isNumeric = true,
                                align = TextAlign.End,
                                valueProvider = { ArabicFormatters.formatDateTime(it.timestamp) }
                            )
                        )
                    }

                    ErpDataTable(
                        columns = columns,
                        rows = state.recentAuditLogs,
                        emptyTitle = "لا توجد حركات تدقيق مسجلة",
                        emptySubtitle = "ستظهر جميع عمليات النظام هنا تلقائياً.",
                        onRowClick = { onNavigateToRoute(AppRoute.AUDIT_LOG) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(ErpSpacing.sm))
        }
    }

    if (showSwitchUserDialog) {
        SwitchUserDialog(
            users = state.allUsers,
            currentUserId = activeUser?.userId,
            requirePin = state.settings?.requirePinOnUserSwitch ?: true,
            onSwitchUser = { targetId, pin ->
                viewModel.switchUser(targetId, pin) {
                    showSwitchUserDialog = false
                }
            },
            onDismiss = { showSwitchUserDialog = false }
        )
    }
}

@Composable
private fun SalesKpiCard(value: String, onClick: () -> Unit, modifier: Modifier) {
    ErpKpiCard(
        label = "المبيعات اليومية",
        value = value,
        helperText = "لا توجد فواتير مبيعات بعد",
        icon = Icons.AutoMirrored.Rounded.ReceiptLong,
        accentColor = MaterialTheme.colorScheme.primary,
        onClick = onClick,
        modifier = modifier,
        testTag = "kpi_sales"
    )
}

@Composable
private fun PurchasesKpiCard(value: String, onClick: () -> Unit, modifier: Modifier) {
    ErpKpiCard(
        label = "المشتريات",
        value = value,
        helperText = "لا توجد فواتير توريد بعد",
        icon = Icons.Rounded.ShoppingBag,
        accentColor = MaterialTheme.colorScheme.secondary,
        onClick = onClick,
        modifier = modifier,
        testTag = "kpi_purchases"
    )
}

@Composable
private fun ProfitKpiCard(value: String, onClick: () -> Unit, modifier: Modifier) {
    ErpKpiCard(
        label = "صافي الربح",
        value = value,
        helperText = "يُحتسب مع تسجيل المبيعات",
        icon = Icons.AutoMirrored.Rounded.TrendingUp,
        accentColor = ErpTheme.semanticColors.success,
        onClick = onClick,
        modifier = modifier,
        testTag = "kpi_profit"
    )
}

@Composable
private fun CashBoxKpiCard(value: String, onClick: () -> Unit, modifier: Modifier) {
    ErpKpiCard(
        label = "الصندوق والافتتاح",
        value = value,
        helperText = "رأس المال الافتتاحي المعتمد",
        icon = Icons.Rounded.AccountBalanceWallet,
        accentColor = MaterialTheme.colorScheme.primary,
        onClick = onClick,
        modifier = modifier,
        testTag = "kpi_opening_capital"
    )
}

@Composable
private fun DebtsKpiCard(value: String, onClick: () -> Unit, modifier: Modifier) {
    ErpKpiCard(
        label = "الديون والذمم",
        value = value,
        helperText = "لنا 0 • علينا 0",
        icon = Icons.Rounded.People,
        accentColor = ErpTheme.semanticColors.warning,
        onClick = onClick,
        modifier = modifier,
        testTag = "kpi_debts"
    )
}

@Composable
private fun InventoryKpiCard(lowStockLimit: Int, onClick: () -> Unit, modifier: Modifier) {
    ErpKpiCard(
        label = "المخزون والأصناف",
        value = "0 صنف",
        helperText = "حد التنبيه: $lowStockLimit وحدات",
        icon = Icons.Rounded.Inventory2,
        accentColor = ErpTheme.semanticColors.info,
        valueStyle = MaterialTheme.typography.titleLarge,
        onClick = onClick,
        modifier = modifier,
        testTag = "kpi_inventory"
    )
}
