package com.example.ui.navigation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.activity.compose.BackHandler
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.storage.StoreLogoStorage
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.di.AppContainer
import com.example.ui.components.ErpFeedbackHost
import com.example.ui.screens.audit.AuditLogScreen
import com.example.ui.screens.audit.AuditLogViewModel
import com.example.ui.screens.backup.BackupScreen
import com.example.ui.screens.backup.BackupViewModel
import com.example.ui.screens.dashboard.DashboardScreen
import com.example.ui.screens.dashboard.DashboardViewModel
import com.example.ui.screens.modules.CashBoxScreen
import com.example.ui.screens.modules.CustomersDebtsScreen
import com.example.ui.screens.modules.ExpensesScreen
import com.example.ui.screens.modules.InventoryScreen
import com.example.ui.screens.modules.PosScreen
import com.example.ui.screens.modules.PurchasesScreen
import com.example.ui.screens.modules.ReportsScreen
import com.example.ui.screens.modules.SalesScreen
import com.example.ui.screens.more.MoreMenuScreen
import com.example.ui.screens.settings.SettingsScreen
import com.example.ui.screens.settings.SettingsViewModel
import com.example.ui.screens.setup.StoreSetupScreen
import com.example.ui.screens.setup.StoreSetupViewModel
import com.example.ui.screens.splash.SplashScreen
import com.example.ui.screens.splash.SplashViewModel
import com.example.ui.screens.users.UsersScreen
import com.example.ui.screens.users.UsersViewModel
import com.example.ui.theme.ErpBorders
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartGroceryAppRoot(
    container: AppContainer,
    navController: NavHostController = rememberNavController()
) {
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val currentSection = ErpSection.fromRoute(currentRoute)
    val showMainChrome = ErpSection.isMainAppRoute(currentRoute)

    // مراقب مشترك لحالة المتجر والمستخدم لإمداد شاشات التنقل والأقسام بالبيانات الحقيقية من SQLite
    val sharedDashboardVm: DashboardViewModel = viewModel(
        factory = simpleFactory {
            DashboardViewModel(
                storeRepository = container.storeRepository,
                userRepository = container.userRepository,
                settingsRepository = container.settingsRepository,
                auditLogRepository = container.auditLogRepository,
                backupRepository = container.backupRepository,
                manageUsersUseCase = container.manageUsersUseCase,
                feedbackManager = container.feedbackManager
            )
        }
    )
    val sharedState by sharedDashboardVm.uiState.collectAsStateWithLifecycle()

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val navigateToSection: (String) -> Unit = remember(navController) {
        { route ->
            if (navController.currentDestination?.route != route) {
                navController.navigate(route) {
                    popUpTo(AppRoute.DASHBOARD) {
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isTablet = maxWidth >= ErpSizes.tabletBreakpoint

        val appContent: @Composable () -> Unit = {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets.safeDrawing,
                    topBar = {
                        if (showMainChrome) {
                            Column {
                                TopAppBar(
                                    navigationIcon = {
                                        if (!isTablet) {
                                            IconButton(
                                                onClick = { scope.launch { drawerState.open() } },
                                                modifier = Modifier.testTag("open_erp_drawer_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Menu,
                                                    contentDescription = "فتح قائمة الأقسام"
                                                )
                                            }
                                        }
                                    },
                                    title = {
                                        Column {
                                            Text(
                                                text = when {
                                                    currentRoute == AppRoute.MORE -> "جميع الأقسام"
                                                    currentSection != null -> currentSection.arabicTitle
                                                    else -> "مدير البقالة الذكي"
                                                },
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            sharedState.store?.let { store ->
                                                Text(
                                                    text = store.name,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    },
                                    colors = TopAppBarDefaults.topAppBarColors(
                                        containerColor = MaterialTheme.colorScheme.surface,
                                        titleContentColor = MaterialTheme.colorScheme.onSurface,
                                        navigationIconContentColor = MaterialTheme.colorScheme.primary
                                    )
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    },
                    bottomBar = {
                        if (showMainChrome && !isTablet) {
                            Column {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                NavigationBar(
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    tonalElevation = 0.dp
                                ) {
                                    PhoneBottomTab.entries.forEach { tab ->
                                        val isInMoreGroup = tab == PhoneBottomTab.MORE &&
                                            currentRoute != null &&
                                            PhoneBottomTab.entries.none { it.route == currentRoute }
                                        val selected = currentRoute == tab.route || isInMoreGroup

                                        NavigationBarItem(
                                            selected = selected,
                                            onClick = { navigateToSection(tab.route) },
                                            icon = {
                                                Icon(
                                                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                    contentDescription = tab.label
                                                )
                                            },
                                            label = {
                                                Text(
                                                    text = tab.label,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            },
                                            colors = NavigationBarItemDefaults.colors(
                                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                            ),
                                            modifier = Modifier.testTag(tab.testTag)
                                        )
                                    }
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        Row(modifier = Modifier.fillMaxSize()) {
                        if (showMainChrome && isTablet) {
                            ErpSidebarMenu(
                                storeName = sharedState.store?.name ?: "مدير البقالة الذكي",
                                storeLogoPath = sharedState.store?.logoPath.orEmpty(),
                                userSubtitle = sharedState.activeUser?.let { "${it.fullName} • ${it.role.arabicTitle}" },
                                currentRoute = currentRoute,
                                onSelectRoute = navigateToSection,
                                modifier = Modifier
                                    .width(ErpSizes.tabletSidebarWidth)
                                    .fillMaxHeight()
                            )
                            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }

                        NavHost(
                            navController = navController,
                            startDestination = AppRoute.SPLASH,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        ) {
                            composable(AppRoute.SPLASH) {
                                val vm: SplashViewModel = viewModel(
                                    factory = simpleFactory { SplashViewModel(container.storeRepository) }
                                )
                                SplashScreen(
                                    viewModel = vm,
                                    onNavigateToSetup = {
                                        navController.navigate(AppRoute.STORE_SETUP) {
                                            popUpTo(AppRoute.SPLASH) { inclusive = true }
                                        }
                                    },
                                    onNavigateToDashboard = {
                                        navController.navigate(AppRoute.DASHBOARD) {
                                            popUpTo(AppRoute.SPLASH) { inclusive = true }
                                        }
                                    }
                                )
                            }

                            composable(AppRoute.STORE_SETUP) {
                                val vm: StoreSetupViewModel = viewModel(
                                    factory = simpleFactory {
                                        StoreSetupViewModel(
                                            initializeStoreUseCase = container.initializeStoreUseCase,
                                            feedbackManager = container.feedbackManager
                                        )
                                    }
                                )
                                StoreSetupScreen(
                                    viewModel = vm,
                                    onSetupSuccess = {
                                        navController.navigate(AppRoute.DASHBOARD) {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                inclusive = true
                                            }
                                        }
                                    }
                                )
                            }

                            composable(AppRoute.DASHBOARD) {
                                DashboardScreen(
                                    viewModel = sharedDashboardVm,
                                    onNavigateToRoute = navigateToSection
                                )
                            }

                            composable(AppRoute.POS) {
                                PosScreen(
                                    store = sharedState.store,
                                    activeUser = sharedState.activeUser,
                                    onOpenSettings = { navigateToSection(AppRoute.SETTINGS) },
                                    onOpenInventory = { navigateToSection(AppRoute.INVENTORY) }
                                )
                            }

                            composable(AppRoute.SALES) {
                                SalesScreen(
                                    store = sharedState.store,
                                    onOpenPos = { navigateToSection(AppRoute.POS) }
                                )
                            }

                            composable(AppRoute.PURCHASES) {
                                PurchasesScreen(store = sharedState.store)
                            }

                            composable(AppRoute.INVENTORY) {
                                InventoryScreen(
                                    store = sharedState.store,
                                    settings = sharedState.settings,
                                    onOpenSettings = { navigateToSection(AppRoute.SETTINGS) }
                                )
                            }

                            composable(AppRoute.CASH_BOX) {
                                CashBoxScreen(
                                    store = sharedState.store,
                                    activeUser = sharedState.activeUser,
                                    onOpenSettings = { navigateToSection(AppRoute.SETTINGS) }
                                )
                            }

                            composable(AppRoute.CUSTOMERS) {
                                CustomersDebtsScreen(store = sharedState.store)
                            }

                            composable(AppRoute.EXPENSES) {
                                ExpensesScreen(store = sharedState.store)
                            }

                            composable(AppRoute.REPORTS) {
                                ReportsScreen(
                                    store = sharedState.store,
                                    auditLogCount = sharedState.totalAuditCount,
                                    onOpenAuditLog = { navigateToSection(AppRoute.AUDIT_LOG) }
                                )
                            }

                            composable(AppRoute.MORE) {
                                MoreMenuScreen(
                                    store = sharedState.store,
                                    activeUser = sharedState.activeUser,
                                    onNavigateToRoute = navigateToSection
                                )
                            }

                            composable(AppRoute.USERS) {
                                val vm: UsersViewModel = viewModel(
                                    factory = simpleFactory {
                                        UsersViewModel(
                                            storeRepository = container.storeRepository,
                                            userRepository = container.userRepository,
                                            settingsRepository = container.settingsRepository,
                                            manageUsersUseCase = container.manageUsersUseCase,
                                            feedbackManager = container.feedbackManager
                                        )
                                    }
                                )
                                UsersScreen(viewModel = vm)
                            }

                            composable(AppRoute.AUDIT_LOG) {
                                val vm: AuditLogViewModel = viewModel(
                                    factory = simpleFactory {
                                        AuditLogViewModel(
                                            storeRepository = container.storeRepository,
                                            userRepository = container.userRepository,
                                            auditLogRepository = container.auditLogRepository
                                        )
                                    }
                                )
                                AuditLogScreen(viewModel = vm)
                            }

                            composable(AppRoute.BACKUP) {
                                val vm: BackupViewModel = viewModel(
                                    factory = simpleFactory {
                                        BackupViewModel(
                                            storeRepository = container.storeRepository,
                                            userRepository = container.userRepository,
                                            backupRepository = container.backupRepository,
                                            backupRestoreUseCase = container.backupRestoreUseCase,
                                            feedbackManager = container.feedbackManager
                                        )
                                    }
                                )
                                BackupScreen(viewModel = vm)
                            }

                            composable(AppRoute.SETTINGS) {
                                val vm: SettingsViewModel = viewModel(
                                    factory = simpleFactory {
                                        SettingsViewModel(
                                            storeRepository = container.storeRepository,
                                            userRepository = container.userRepository,
                                            currencyRepository = container.currencyRepository,
                                            settingsRepository = container.settingsRepository,
                                            updateStoreAndSettingsUseCase = container.updateStoreAndSettingsUseCase,
                                            feedbackManager = container.feedbackManager
                                        )
                                    }
                                )
                                SettingsScreen(viewModel = vm)
                            }
                        }
                        }

                        // مستضيف رسائل النجاح والخطأ الموحد أسفل الشريط العلوي دون حجب أزرار التنقل
                        ErpFeedbackHost(
                            feedbackManager = container.feedbackManager,
                            modifier = Modifier.align(Alignment.TopCenter)
                        )
                    }
                }
        }

        LaunchedEffect(showMainChrome, isTablet) {
            if ((!showMainChrome || isTablet) && drawerState.isOpen) {
                drawerState.close()
            }
        }

        BackHandler(enabled = showMainChrome && !isTablet && drawerState.isOpen) {
            scope.launch { drawerState.close() }
        }

        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = showMainChrome && !isTablet,
            drawerContent = {
                ModalDrawerSheet(
                    drawerContainerColor = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.width(296.dp)
                ) {
                    if (showMainChrome && !isTablet) {
                        ErpSidebarMenu(
                            storeName = sharedState.store?.name ?: "مدير البقالة الذكي",
                            storeLogoPath = sharedState.store?.logoPath.orEmpty(),
                            userSubtitle = sharedState.activeUser?.let { "${it.fullName} • ${it.role.arabicTitle}" },
                            currentRoute = currentRoute,
                            onSelectRoute = { route ->
                                scope.launch { drawerState.close() }
                                navigateToSection(route)
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            },
            content = appContent
        )
    }
}

/**
 * القائمة الجانبية المصنّفة (تُستخدم كقائمة دائمة على التابلت وكدرج جانبي على الهاتف).
 */
@Composable
private fun ErpSidebarMenu(
    storeName: String,
    storeLogoPath: String,
    userSubtitle: String?,
    currentRoute: String?,
    onSelectRoute: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val logoBitmap = remember(storeLogoPath) {
        StoreLogoStorage.decodeLogoBitmapOrNull(storeLogoPath)?.asImageBitmap()
    }
    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface)
            .verticalScroll(rememberScrollState())
            .padding(vertical = ErpSpacing.md, horizontal = ErpSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
    ) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.primaryContainer,
            border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(ErpSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ErpSpacing.xs)
            ) {
                if (logoBitmap != null) {
                    Image(
                        bitmap = logoBitmap,
                        contentDescription = "شعار المتجر",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(MaterialTheme.shapes.small)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Storefront,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(ErpSizes.iconMd)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = storeName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!userSubtitle.isNullOrBlank()) {
                        Text(
                            text = userSubtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(ErpSpacing.xxs))

        ErpNavCategory.entries.forEach { category ->
            Text(
                text = category.arabicTitle,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = ErpSpacing.sm, vertical = ErpSpacing.xxs)
            )
            ErpSection.entries
                .filter { it.category == category }
                .forEach { section ->
                    val selected = currentRoute == section.route
                    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
                    val contentColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = ErpSizes.minTouchTarget)
                            .clip(MaterialTheme.shapes.medium)
                            .background(bg)
                            .clickable { onSelectRoute(section.route) }
                            .padding(horizontal = ErpSpacing.sm, vertical = 10.dp)
                            .testTag("drawer_${section.testTag}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ErpSpacing.sm)
                    ) {
                        Icon(
                            imageVector = if (selected) section.selectedIcon else section.unselectedIcon,
                            contentDescription = section.arabicTitle,
                            tint = contentColor,
                            modifier = Modifier.size(ErpSizes.iconSm)
                        )
                        Text(
                            text = section.arabicTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            Spacer(modifier = Modifier.height(ErpSpacing.xxs))
        }
    }
}

private inline fun <reified VM : ViewModel> simpleFactory(
    crossinline creator: () -> VM
): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = creator() as T
}
