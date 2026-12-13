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
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.storage.StoreLogoStorage
import com.example.data.local.database.StartupVerificationState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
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
import com.example.ui.screens.catalog.CatalogScreen
import com.example.ui.screens.catalog.CatalogViewModel
import com.example.ui.screens.dashboard.DashboardScreen
import com.example.ui.screens.dashboard.DashboardViewModel
import com.example.ui.screens.inventory.InventoryScreen
import com.example.ui.screens.inventory.InventoryViewModel
import com.example.ui.screens.modules.CashBoxScreen
import com.example.ui.screens.modules.CustomersDebtsScreen
import com.example.ui.screens.modules.ExpensesScreen
import com.example.ui.screens.modules.PurchasesScreen
import com.example.ui.screens.modules.ReportsScreen
import com.example.ui.screens.modules.SalesScreen
import com.example.ui.screens.more.MoreMenuScreen
import com.example.ui.screens.pos.PosScreen
import com.example.ui.screens.pos.PosViewModel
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

@Volatile
internal var onEmergencyRecoveryStoreClearedForTests: (() -> Unit)? = null

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartGroceryAppRoot(
    container: AppContainer,
    navController: NavHostController = rememberNavController()
) {
    val startupState by container.startupState.collectAsStateWithLifecycle()

    // بوابة الإقلاع الموحدة (Phase 7.1-C.8-R2):
    // - VERIFYING: شاشة تحقق خفيفة بدون أي ViewModel أو اشتراك Room حتى يكتمل فحص الإقلاع على Dispatchers.IO.
    // - RECOVERY_UNVERIFIED: واجهة الاستعادة الطارئة المعزولة بـ ViewModelStore محلي يُصفّى فور الخروج.
    // - READY: مسار التطبيق الاعتيادي بعد التحقق الكامل من القاعدة والمشغّلات.
    when (startupState) {
        StartupVerificationState.VERIFYING -> {
            StartupVerificationGuardScreen()
            return
        }
        StartupVerificationState.RECOVERY_UNVERIFIED -> {
            EmergencyRecoveryOnlyRoot(container = container)
            return
        }
        StartupVerificationState.READY -> {
            SmartGroceryNormalAppRoot(
                container = container,
                navController = navController
            )
        }
    }
}

@Composable
private fun StartupVerificationGuardScreen() {
    BackHandler(enabled = true) {
        // يُمنع تجاوز فحص الإقلاع الأمني بزر الرجوع
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(ErpSpacing.lg)
                .testTag("startup_verification_guard_screen"),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(ErpBorders.hairline, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(ErpSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(ErpSpacing.md),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VerifiedUser,
                        contentDescription = "فحص سلامة قاعدة البيانات عند الإقلاع",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(44.dp)
                    )
                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                    Text(
                        text = "جارٍ التحقق من سلامة قاعدة البيانات...",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "يُفحص سجل الاستعادة وملفات القاعدة ومشغّلات الحماية المحاسبية قبل فتح العمليات.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EmergencyRecoveryOnlyRoot(
    container: AppContainer
) {
    BackHandler(enabled = true) {
        // يُمنع الخروج من وضع الاستعادة الطارئة قبل إتمام التحقق والاعتماد
    }

    // B7: عزل BackupViewModel الخاص بالاستعادة الطارئة في ViewModelStore محلي يُفرّغ فور مغادرة وضع الطوارئ
    val localStoreOwner = remember {
        object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = ViewModelStore()
        }
    }
    DisposableEffect(localStoreOwner) {
        onDispose {
            localStoreOwner.viewModelStore.clear()
            onEmergencyRecoveryStoreClearedForTests?.invoke()
        }
    }

    CompositionLocalProvider(LocalViewModelStoreOwner provides localStoreOwner) {
        val recoveryBackupVm: BackupViewModel = viewModel(
            key = "emergency_recovery_backup_vm",
            viewModelStoreOwner = localStoreOwner,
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

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                Column {
                    TopAppBar(
                        title = {
                            Column {
                                Text(
                                    text = "وضع الاستعادة الطارئة",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "النظام مقفول لحماية البيانات المالية والمخزنية",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            titleContentColor = MaterialTheme.colorScheme.onErrorContainer
                        )
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.error.copy(alpha = 0.4f))
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .testTag("emergency_recovery_only_root")
            ) {
                BackupScreen(viewModel = recoveryBackupVm)
                ErpFeedbackHost(
                    feedbackManager = container.feedbackManager,
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SmartGroceryNormalAppRoot(
    container: AppContainer,
    navController: NavHostController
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
    val isRecoveryUnverified by container.isRecoveryUnverified.collectAsStateWithLifecycle()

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
                                        if (!isTablet && !isRecoveryUnverified) {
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
                        if (showMainChrome && !isTablet && !isRecoveryUnverified) {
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
                        if (showMainChrome && isTablet && !isRecoveryUnverified) {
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
                                    factory = simpleFactory {
                                        SplashViewModel(
                                            storeRepository = container.storeRepository,
                                            isRecoveryUnverified = container.isRecoveryUnverified
                                        )
                                    }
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
                                    },
                                    onNavigateToRecovery = {
                                        navController.navigate(AppRoute.BACKUP) {
                                            popUpTo(AppRoute.SPLASH) { inclusive = true }
                                            launchSingleTop = true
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
                                val vm: PosViewModel = viewModel(
                                    factory = simpleFactory {
                                        PosViewModel(
                                            storeRepository = container.storeRepository,
                                            userRepository = container.userRepository,
                                            inventoryRepository = container.inventoryRepository,
                                            isRecoveryUnverifiedFlow = container.isRecoveryUnverified,
                                            currentEpochDayProvider = container.currentEpochDayProvider,
                                            feedbackManager = container.feedbackManager
                                        )
                                    }
                                )
                                PosScreen(
                                    viewModel = vm,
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
                                val vm: InventoryViewModel = viewModel(
                                    factory = simpleFactory {
                                        InventoryViewModel(
                                            storeRepository = container.storeRepository,
                                            userRepository = container.userRepository,
                                            settingsRepository = container.settingsRepository,
                                            inventoryRepository = container.inventoryRepository,
                                            isRecoveryUnverifiedFlow = container.isRecoveryUnverified,
                                            currentEpochDayProvider = container.currentEpochDayProvider
                                        )
                                    }
                                )
                                InventoryScreen(
                                    viewModel = vm,
                                    onOpenSettings = { navigateToSection(AppRoute.SETTINGS) },
                                    onOpenCatalog = {
                                        navController.navigate(AppRoute.CATALOG) {
                                            launchSingleTop = true
                                        }
                                    }
                                )
                            }

                            composable(AppRoute.CATALOG) {
                                val vm: CatalogViewModel = viewModel(
                                    factory = simpleFactory {
                                        CatalogViewModel(
                                            storeRepository = container.storeRepository,
                                            userRepository = container.userRepository,
                                            manageCatalogUseCase = container.manageCatalogUseCase,
                                            feedbackManager = container.feedbackManager
                                        )
                                    }
                                )
                                CatalogScreen(
                                    viewModel = vm,
                                    onNavigateBack = { navController.popBackStack() }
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

                        // حاجز أمان غير قابل للتجاهل عند فشل التحقق من تعافي قاعدة البيانات (CRITICAL_RECOVERY_UNVERIFIED)
                        if (isRecoveryUnverified && currentRoute != AppRoute.BACKUP) {
                            BackHandler(enabled = true) {
                                // يُمنع تجاوز شاشة الحماية بزر الرجوع قبل إتمام الاستعادة الموثّقة
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.72f))
                                    .clickable(enabled = false) {}
                                    .padding(ErpSpacing.lg)
                                    .testTag("global_recovery_unverified_guard"),
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    shape = MaterialTheme.shapes.extraLarge,
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.error),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(ErpSpacing.lg),
                                        verticalArrangement = Arrangement.spacedBy(ErpSpacing.md),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ErrorOutline,
                                            contentDescription = "توقف أمان حرج لقاعدة البيانات",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(44.dp)
                                        )
                                        Text(
                                            text = "تم إيقاف العمليات لحماية البيانات",
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                        Text(
                                            text = "تعذّر التحقق من تعافي قاعدة البيانات بعد خطأ حرج أثناء الاستعادة (CRITICAL_RECOVERY_UNVERIFIED). تم حجب جميع عمليات البيع والمخزون والتعديل تلقائياً مع الحفاظ على ملف التراجع الأصلي دون حذف.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                        Button(
                                            onClick = {
                                                navController.navigate(AppRoute.BACKUP) {
                                                    if (currentRoute == AppRoute.SPLASH) {
                                                        popUpTo(AppRoute.SPLASH) { inclusive = true }
                                                    } else {
                                                        popUpTo(navController.graph.findStartDestination().id) {
                                                            saveState = true
                                                        }
                                                    }
                                                    launchSingleTop = true
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = MaterialTheme.colorScheme.error,
                                                contentColor = MaterialTheme.colorScheme.onError
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = ErpSizes.minTouchTarget)
                                                .testTag("recovery_unverified_open_backup_button")
                                        ) {
                                            Text(
                                                text = "الانتقال إلى شاشة الاستعادة الطارئة",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
        }

        LaunchedEffect(showMainChrome, isTablet, isRecoveryUnverified) {
            if ((!showMainChrome || isTablet || isRecoveryUnverified) && drawerState.isOpen) {
                drawerState.close()
            }
        }

        BackHandler(enabled = showMainChrome && !isTablet && !isRecoveryUnverified && drawerState.isOpen) {
            scope.launch { drawerState.close() }
        }

        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = showMainChrome && !isTablet && !isRecoveryUnverified,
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
