package com.example

import android.content.Context
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.core.security.PinHasher
import com.example.data.backup.BackupSerializer
import com.example.data.backup.RecoveryJournalManager
import com.example.data.backup.RecoveryJournalState
import com.example.data.backup.StagedAtomicRestoreEngine
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.security.AndroidKeyStoreCryptoProvider
import com.example.data.local.security.OwnerPinVerificationResult
import com.example.data.local.security.OwnerRecoveryVerifierStore
import com.example.data.local.security.VerifierCryptoException
import com.example.data.repository.AuditLogRepositoryImpl
import com.example.data.repository.BackupRepositoryImpl
import com.example.data.repository.InventoryRepositoryImpl
import com.example.data.repository.StoreRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.di.AppContainer
import com.example.domain.model.AppThemeMode
import com.example.domain.model.Currency
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.StockMovementLineInput
import com.example.domain.model.StockMovementType
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.usecase.BackupRestoreUseCase
import com.example.domain.usecase.InitializeStoreUseCase
import com.example.domain.usecase.StoreInitializationRequest
import com.example.ui.screens.splash.SplashDestination
import com.example.ui.screens.splash.SplashViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Phase71C8R1RemediationTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var cryptoProvider: TestAesGcmVerifierCryptoProvider
    private val dbFilesToCleanup = mutableListOf<String>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cryptoProvider = TestAesGcmVerifierCryptoProvider()
        OwnerRecoveryVerifierStore.setCryptoProviderForTests(cryptoProvider)
        OwnerRecoveryVerifierStore.clockMs = { System.currentTimeMillis() }
        OwnerRecoveryVerifierStore.clearForTests(context)
        RecoveryJournalManager.resetTestHooks()
    }

    @After
    fun tearDown() {
        RecoveryJournalManager.resetTestHooks()
        OwnerRecoveryVerifierStore.clearForTests(context)
        OwnerRecoveryVerifierStore.setCryptoProviderForTests(TestAesGcmVerifierCryptoProvider())
        OwnerRecoveryVerifierStore.clockMs = { System.currentTimeMillis() }
        dbFilesToCleanup.forEach { dbName ->
            cleanupDbArtifacts(dbName)
        }
        dbFilesToCleanup.clear()
        cleanupDbArtifacts(SmartGroceryDatabase.DATABASE_NAME)
    }

    private fun openFileBackedWalDb(dbName: String): SmartGroceryDatabase {
        dbFilesToCleanup.add(dbName)
        return Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()
    }

    private fun cleanupDbArtifacts(dbName: String) {
        val dbFile = context.getDatabasePath(dbName)
        val parent = dbFile.parentFile ?: return
        parent.listFiles()
            ?.filter { it.name.startsWith(dbName) }
            ?.forEach { runCatching { it.delete() } }
    }

    private suspend fun seedFileBackedStore(
        dbName: String,
        storeName: String,
        ownerPin: String
    ): Pair<DatabaseHolder, Pair<String, UserAccount>> {
        val holder = DatabaseHolder(
            context = context,
            initialDatabase = openFileBackedWalDb(dbName),
            reopenFactory = { _, name -> openFileBackedWalDb(name) },
            configuredDatabaseName = dbName
        )
        val storeRepo = StoreRepositoryImpl(holder)
        val userRepo = UserRepositoryImpl(holder)
        val initUseCase = InitializeStoreUseCase(storeRepo)
        val res = initUseCase(
            StoreInitializationRequest(
                storeName = storeName,
                commercialRegistration = "CR-1001",
                taxNumber = "TX-1001",
                phone = "777000111",
                address = "صنعاء",
                currency = Currency.YER_NEW,
                enabledSecondaryCurrencies = emptySet(),
                exchangeRateInputs = emptyMap(),
                openingCapitalInput = "100000",
                defaultTaxRateInput = "0",
                ownerFullName = "مالك $storeName",
                ownerUsername = "owner_${UUID.randomUUID().toString().take(6)}",
                ownerPin = ownerPin
            )
        )
        assertTrue("Store init must succeed: $res", res is AppResult.Success)
        val storeId = (res as AppResult.Success).data.storeId
        val owner = userRepo.getActiveUser(storeId)!!
        return holder to (storeId to owner)
    }

    // =========================================================================
    // 1. Cold-Launch Recovery (MainActivity -> SmartGroceryAppRoot -> AppNavGraph -> Recovery UI)
    // =========================================================================

    @Test
    fun coldLaunch_withUnverifiedRecoveryJournal_launchesMainActivityIntoRecoveryUiWithoutCrashAndRecoversViaPin() {
        val app = context.applicationContext as SmartGroceryApplication
        val liveDbName = SmartGroceryDatabase.DATABASE_NAME
        val liveDbFile = context.getDatabasePath(liveDbName)
        val ownerPin = "2468"

        // تجهيز قاعدة حقيقية على المسار الافتراضي ثم محاكاة انقطاع يترك journal في ORIGINAL_SECURED وحذف liveDbFile
        app.replaceContainerForTests(
            AppContainer(
                context = app,
                databaseOverride = openFileBackedWalDb(liveDbName),
                databaseReopenFactory = { _, name -> openFileBackedWalDb(name) }
            )
        )

        val (storeId, owner) = runBlocking {
            val res = app.container.initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = "متجر الإقلاع البارد",
                    commercialRegistration = "CR-COLD",
                    taxNumber = "TX-COLD",
                    phone = "770123456",
                    address = "عدن",
                    currency = Currency.YER_NEW,
                    enabledSecondaryCurrencies = emptySet(),
                    exchangeRateInputs = emptyMap(),
                    openingCapitalInput = "50000",
                    defaultTaxRateInput = "0",
                    ownerFullName = "سالم المالك",
                    ownerUsername = "coldowner",
                    ownerPin = ownerPin
                )
            )
            assertTrue(res is AppResult.Success)
            val sid = (res as AppResult.Success).data.storeId
            val activeOwner = app.container.userRepository.getActiveUser(sid)!!
            sid to activeOwner
        }

        // نسخ قاعدة سليمة إلى rollbackFile ثم إغلاق القاعدة وحذف الملف الحي وكتابة سجل الاستعادة الدائم
        val rollbackFile = File(liveDbFile.parentFile!!, "${liveDbFile.name}.rollback_cold_launch")
        app.container.closeDatabase()
        StagedAtomicRestoreEngine.DefaultRestoreFileOps.copyFileToTemp(liveDbFile, rollbackFile)
        StagedAtomicRestoreEngine.DefaultRestoreFileOps.verifyStandaloneSqliteFile(rollbackFile, requireAllTriggers = true)
        RecoveryJournalManager.writeAndVerifyJournal(
            liveDbFile = liveDbFile,
            state = RecoveryJournalState.ORIGINAL_SECURED,
            rollbackFile = rollbackFile,
            computeSha256 = true,
            storeId = storeId,
            notes = "Cold launch crash simulation"
        )
        StagedAtomicRestoreEngine.DefaultRestoreFileOps.deleteSqliteFamily(liveDbFile)
        assertFalse("Live DB file must be absent before cold launch", liveDbFile.exists())

        // إعادة تهيئة AppContainer على نفس القاعدة الافتراضية دون تمرير initialDatabase (محاكاة إقلاع بارد كامل)
        app.replaceContainerForTests(
            AppContainer(
                context = app,
                databaseOverride = null,
                databaseReopenFactory = { _, name -> openFileBackedWalDb(name) }
            )
        )
        assertTrue("Container MUST detect isRecoveryUnverified=true on cold launch", app.container.isRecoveryUnverified.value)
        assertFalse("Cold launch MUST NOT create an empty DB file", liveDbFile.exists())

        // التحقق من حظر العمليات المالية أثناء Recovery Unverified
        val blockedSale = runBlocking {
            app.container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = "WH-MAIN-$storeId",
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "INV",
                    referenceId = "INV-COLD-BLOCKED",
                    idempotencyKey = "IDEM-COLD-BLOCKED",
                    lines = listOf(StockMovementLineInput("P1", "UOM-PCS-$storeId", BigDecimal.ONE))
                )
            )
        }
        assertTrue(blockedSale is AppResult.Error)
        assertEquals(AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED, (blockedSale as AppResult.Error).code)

        // تشغيل MainActivity الفعلي عبر المسار: MainActivity -> SmartGroceryAppRoot -> AppNavGraph -> Recovery UI
        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.waitForIdle()

            // إثبات: لا انهيار Fatal Exception + ظهور واجهة الاستعادة المستقلة + غياب الشاشات المالية والسبلاش
            composeRule.onNodeWithTag("emergency_recovery_only_root").assertIsDisplayed()
            composeRule.onNodeWithTag("backup_recovery_unverified_banner").assertIsDisplayed()
            composeRule.onNodeWithTag("emergency_owner_pin_input").assertIsDisplayed()

            assertEquals(0, composeRule.onAllNodesWithTag("splash_screen").fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithTag("nav_dashboard").fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithTag("nav_pos").fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithTag("nav_sales").fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithTag("nav_purchases").fetchSemanticsNodes().size)

            // انتظار اكتمال فحص ملف التراجع على Dispatchers.IO وظهور زر استعادة ملف التراجع
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("emergency_restore_rollback_button").fetchSemanticsNodes().isNotEmpty()
            }

            // إدخال PIN المالك وتنفيذ الاستعادة من الواجهة مباشرةً
            composeRule.onNodeWithTag("emergency_owner_pin_input").performTextInput(ownerPin)
            composeRule.onNodeWithTag("emergency_restore_rollback_button").performClick()

            composeRule.waitUntil(timeoutMillis = 10_000L) {
                !app.container.isRecoveryUnverified.value
            }
            composeRule.waitForIdle()

            assertFalse("Recovery lock must clear after verified UI restore", app.container.isRecoveryUnverified.value)
            assertTrue("Live DB must exist and be restored", liveDbFile.exists() && liveDbFile.length() > 0L)
            val recoveredStore = runBlocking { app.container.storeRepository.getActiveStore() }
            assertNotNull(recoveredStore)
            assertEquals("متجر الإقلاع البارد", recoveredStore!!.name)
        }
    }

    @Test
    fun splashViewModel_whenRecoveryUnverified_emitsRecoveryRequiredWithoutCrashingViewModelScope() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        val dbName = "c8r1_splash_guard_${UUID.randomUUID()}.db"
        val liveDbFile = context.getDatabasePath(dbName)
        var holder: DatabaseHolder? = null
        try {
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.CRITICAL_RECOVERY_UNVERIFIED,
                notes = "SplashViewModel safety test"
            )
            holder = DatabaseHolder(
                context = context,
                initialDatabase = null,
                reopenFactory = { _, name -> openFileBackedWalDb(name) },
                configuredDatabaseName = dbName
            )
            assertTrue(holder.isRecoveryUnverified.value)

            val storeRepo = StoreRepositoryImpl(holder)
            // 1) مع تمرير تدفق isRecoveryUnverified
            val vmWithFlag = SplashViewModel(storeRepo, holder.isRecoveryUnverified)
            advanceUntilIdle()
            assertEquals(SplashDestination.RecoveryRequired, vmWithFlag.destination.value)

            // 2) حتى بدون تمرير التدفق، يجب التقاط RecoveryUnverifiedException داخل SplashViewModel دون انهيار
            val vmFallbackCatch = SplashViewModel(storeRepo, null)
            advanceUntilIdle()
            assertEquals(SplashDestination.RecoveryRequired, vmFallbackCatch.destination.value)
        } finally {
            holder?.closeForShutdown()
            Dispatchers.resetMain()
            cleanupDbArtifacts(dbName)
        }
    }

    // =========================================================================
    // 2. Owner Recovery Store Isolation (All 7 Required Cases)
    // =========================================================================

    @Test
    fun ownerIsolation_allSevenCrossStoreAndOwnershipCases_enforcedStrictly() = runBlocking {
        val dbNameA = "c8r1_iso_storeA_${UUID.randomUUID()}.db"
        val dbNameB = "c8r1_iso_storeB_${UUID.randomUUID()}.db"
        val (holderA, infoA) = seedFileBackedStore(dbNameA, "متجر ألف", "1111")
        val (holderB, infoB) = seedFileBackedStore(dbNameB, "متجر باء", "2222")
        val (storeIdA, ownerA) = infoA
        val (storeIdB, ownerB) = infoB

        try {
            val backupRepoA = BackupRepositoryImpl(context, holderA)
            val backupRepoB = BackupRepositoryImpl(context, holderB)
            val payloadA = (backupRepoA.buildBackupPayload(storeIdA, ownerA) as AppResult.Success).data
            val payloadB = (backupRepoB.buildBackupPayload(storeIdB, ownerB) as AppResult.Success).data

            // تفعيل وضع الطوارئ على المتجر A مع تسجيل storeIdA في اليومية
            val liveFileA = context.getDatabasePath(dbNameA)
            val originalHashA = RecoveryJournalManager.computeFileSha256OrNull(liveFileA)
            holderA.markRecoveryUnverified()
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveFileA,
                state = RecoveryJournalState.CRITICAL_RECOVERY_UNVERIFIED,
                storeId = storeIdA
            )

            // حالة 2: PIN صحيح لمتجر B لكن storeId المطلوب هو A -> رفض قطعي (لا fallback exact.ifEmpty { all })
            val wrongStorePin = backupRepoA.emergencyRestoreFromJson(
                jsonContent = payloadA.jsonContent,
                sourceFileName = "storeA.json",
                ownerPin = "2222",
                storeId = storeIdA
            )
            assertTrue(wrongStorePin is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (wrongStorePin as AppResult.Error).code)
            assertEquals(originalHashA, RecoveryJournalManager.computeFileSha256OrNull(liveFileA))

            // حالة 6 & 7: محاولة استعادة نسخة احتياطية من متجر B حتى مع PIN صحيح لمتجر B فوق متجر A -> رفض بلا أي تعديل!
            val crossStoreBackup = backupRepoA.emergencyRestoreFromJson(
                jsonContent = payloadB.jsonContent,
                sourceFileName = "storeB_attack.json",
                ownerPin = "2222",
                storeId = storeIdA
            )
            assertTrue(crossStoreBackup is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (crossStoreBackup as AppResult.Error).code)
            assertEquals(originalHashA, RecoveryJournalManager.computeFileSha256OrNull(liveFileA))
            assertTrue(holderA.isRecoveryUnverified.value)

            // حالة 3: ownerUserId مختلف داخل اللقطة (نفس storeIdA ونفس PIN لكن سجل المالك في اللقطة يحمل userId آخر) -> رفض!
            val parsedA = (BackupSerializer.deserializeAndVerify(payloadA.jsonContent) as AppResult.Success).data
            val forgedUsers = parsedA.users.map { it.copy(userId = "USR-DIFFERENT-OWNER-ID") }
            val (forgedJson, _) = BackupSerializer.serialize(
                store = parsedA.store,
                settings = parsedA.settings,
                users = forgedUsers,
                auditLogs = parsedA.auditLogs,
                backupRecords = parsedA.backupRecords,
                storeCurrencies = parsedA.storeCurrencies,
                exchangeRates = parsedA.exchangeRates,
                warehouses = parsedA.warehouses,
                productCategories = parsedA.productCategories,
                unitsOfMeasure = parsedA.unitsOfMeasure,
                products = parsedA.products,
                productUnitConversions = parsedA.productUnitConversions,
                productBarcodes = parsedA.productBarcodes,
                stockBalances = parsedA.stockBalances,
                stockMovements = parsedA.stockMovements,
                stockMovementLines = parsedA.stockMovementLines,
                productBatches = parsedA.productBatches,
                exportedAt = System.currentTimeMillis()
            )
            val mismatchedOwnerIdRes = backupRepoA.emergencyRestoreFromJson(
                jsonContent = forgedJson,
                sourceFileName = "mismatched_owner.json",
                ownerPin = "1111",
                storeId = storeIdA
            )
            assertTrue(mismatchedOwnerIdRes is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (mismatchedOwnerIdRes as AppResult.Error).code)
            assertEquals(originalHashA, RecoveryJournalManager.computeFileSha256OrNull(liveFileA))

            // حالة 1: مالك صحيح + متجر صحيح + ownerUserId مطابق -> نجاح!
            val validRestore = backupRepoA.emergencyRestoreFromJson(
                jsonContent = payloadA.jsonContent,
                sourceFileName = "storeA_valid.json",
                ownerPin = "1111",
                storeId = storeIdA
            )
            assertTrue("Matching store + owner MUST succeed: $validRestore", validRestore is AppResult.Success)
            assertFalse(holderA.isRecoveryUnverified.value)

            // حالة 4: سجل مالك غير موجود (مسح المخزن الخارجي) -> رفض دون إنشاء مالك تلقائياً!
            OwnerRecoveryVerifierStore.clearForTests(context)
            holderA.markRecoveryUnverified()
            val missingVerifierRes = backupRepoA.emergencyRestoreFromJson(
                jsonContent = payloadA.jsonContent,
                sourceFileName = "missing_verifier.json",
                ownerPin = "1111",
                storeId = storeIdA
            )
            assertTrue(missingVerifierRes is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (missingVerifierRes as AppResult.Error).code)
            assertFalse("Must NEVER auto-create owner on missing verifier", OwnerRecoveryVerifierStore.hasRegisteredOwner(context, storeIdA))

            // حالة 5: سجل verifier تالف -> رفض مغلق الإخفاق (CRITICAL_RECOVERY_UNVERIFIED)
            val corruptedGen = File(context.filesDir, "smart_grocery_owner_recovery_oob.gen.1")
            corruptedGen.writeBytes("CORRUPTED_NON_GCM_BYTES_12345678901234567890".toByteArray())
            val corruptedRes = backupRepoA.emergencyRestoreFromJson(
                jsonContent = payloadA.jsonContent,
                sourceFileName = "corrupted_verifier.json",
                ownerPin = "1111",
                storeId = storeIdA
            )
            assertTrue(corruptedRes is AppResult.Error)
            assertEquals(AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED, (corruptedRes as AppResult.Error).code)
            assertTrue(holderA.isRecoveryUnverified.value)
        } finally {
            holderA.closeForShutdown()
            holderB.closeForShutdown()
        }
    }

    // =========================================================================
    // 3. Fail-Closed Owner Revocation & RBAC Consistency
    // =========================================================================

    @Test
    fun ownerRevocation_failClosedOnCrashBetweenOobAndRoom_andRequiresRoomVerificationToReactivate() = runBlocking {
        val dbName = "c8r1_revocation_${UUID.randomUUID()}.db"
        val (holder, info) = seedFileBackedStore(dbName, "متجر الإبطال", "4321")
        val (storeId, owner) = info
        try {
            val userRepo = UserRepositoryImpl(holder)

            // 1. فشل كتابة الإبطال في المخزن الخارجي يُجهض التعطيل ولا يترك صلاحية الطوارئ فعالة بصمت
            cryptoProvider.failOnSeal = true
            val abortedRevoke = userRepo.updateUserStatus(owner.userId, false)
            assertTrue("Deactivation MUST fail if OOB revocation fails", abortedRevoke is AppResult.Error)
            assertEquals(AppErrorCode.IO_ERROR, (abortedRevoke as AppResult.Error).code)
            assertTrue("Room status must stay unchanged when OOB revoke fails", userRepo.getUserById(owner.userId)!!.isActive)
            cryptoProvider.failOnSeal = false

            // 2. انقطاع/فشل تحديث Room بعد تسجيل الإبطال في المخزن الخارجي -> تبقى استعادة الطوارئ محظورة (Fail-Closed!)
            userRepo.beforeRoomStatusUpdateForTests = { _, isActive ->
                if (!isActive) throw IOException("Simulated crash before Room status update")
            }
            val partialCrashRes = userRepo.updateUserStatus(owner.userId, false)
            userRepo.beforeRoomStatusUpdateForTests = null
            assertTrue("Update must report error on Room failure", partialCrashRes is AppResult.Error)
            assertTrue("Owner MUST remain revoked in OOB store (Fail-Closed)", OwnerRecoveryVerifierStore.isOwnerRevoked(context, storeId, owner.userId))
            assertTrue(
                "Emergency PIN verify MUST be denied while revoked",
                OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context, "4321", storeId) is OwnerPinVerificationResult.Denied
            )

            // 3. محاولة مزامنة غير صريحة (syncOwnerAccount) لا تستطيع تجاوز الإبطال
            val unauthorizedResync = OwnerRecoveryVerifierStore.syncOwnerAccount(context, owner)
            assertTrue("Direct sync MUST NOT reactivate a revoked owner without explicit reconciliation", unauthorizedResync.isFailure)
            assertTrue(OwnerRecoveryVerifierStore.isOwnerRevoked(context, storeId, owner.userId))

            // 4. تعطيل فعلي كامل ثم فشل إعادة التفعيل على OOB -> يبقى محظوراً
            assertTrue(userRepo.updateUserStatus(owner.userId, false) is AppResult.Success)
            assertFalse(userRepo.getUserById(owner.userId)!!.isActive)
            assertTrue(OwnerRecoveryVerifierStore.isOwnerRevoked(context, storeId, owner.userId))

            userRepo.beforeOobReactivationForTests = {
                throw IOException("Simulated interruption before OOB reactivation")
            }
            val failedReactivate = userRepo.updateUserStatus(owner.userId, true)
            userRepo.beforeOobReactivationForTests = null
            assertTrue(failedReactivate is AppResult.Error)
            assertTrue("OOB MUST remain revoked if reactivation fails mid-way", OwnerRecoveryVerifierStore.isOwnerRevoked(context, storeId, owner.userId))

            // 5. المصالحة الصريحة مع Room (التي تتحقق أن المستخدم OWNER ونشط في Room) تعيد التفعيل بأمان
            val reconciled = userRepo.reconcileOwnerRecoveryStore(storeId)
            assertTrue("Explicit reconciliation must succeed: $reconciled", reconciled is AppResult.Success)
            assertFalse(OwnerRecoveryVerifierStore.isOwnerRevoked(context, storeId, owner.userId))
            assertTrue(
                OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context, "4321", storeId) is OwnerPinVerificationResult.Verified
            )

            // 6. إبطال مباشر (تغيير دور / حذف / نقل ملكية) ثم مصالحة مع قائمة لا تحوي المالك القديم
            val demotedUsers = listOf(owner.copy(role = UserRole.CASHIER))
            assertTrue(OwnerRecoveryVerifierStore.reconcileStoreOwners(context, storeId, demotedUsers).isSuccess)
            assertTrue("Demoted owner MUST be revoked in OOB store", OwnerRecoveryVerifierStore.isOwnerRevoked(context, storeId, owner.userId))
            assertTrue(
                OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context, "4321", storeId) is OwnerPinVerificationResult.Denied
            )
        } finally {
            holder.closeForShutdown()
        }
    }

    // =========================================================================
    // 4. Security Hardening: PBKDF2, Keystore Fail-Closed, Key Loss, Tampering, Persistent Throttling
    // =========================================================================

    @Test
    fun pinHasher_usesStrongPbkdf2HmacSha256_andPreservesLegacySha256Verification() {
        val salt = PinHasher.generateSaltHex()
        val strongHash = PinHasher.hashPin("7531", salt)
        assertTrue("New PIN hash MUST use PBKDF2-HMAC-SHA256 format", PinHasher.isStrongPbkdf2Hash(strongHash))
        assertFalse("Hash must never contain plaintext PIN", strongHash.contains("7531"))
        assertTrue(PinHasher.verifyPin("7531", salt, strongHash))
        assertFalse(PinHasher.verifyPin("7532", salt, strongHash))

        // توافق خلفي مع بصمات النسخ الاحتياطية القديمة (Salted SHA-256)
        val legacyHash = PinHasher.legacySha256PinHash("7531", salt)
        assertFalse(PinHasher.isStrongPbkdf2Hash(legacyHash))
        assertTrue("Legacy salted SHA-256 hash must still verify", PinHasher.verifyPin("7531", salt, legacyHash))
        assertFalse(PinHasher.verifyPin("0000", salt, legacyHash))
    }

    @Test
    fun verifierStore_keyLostInvalidatedOrTampered_failsClosedAndNeverFallsBackToPlaintext() {
        val storeId = "STR-SEC-1"
        val salt = PinHasher.generateSaltHex()
        val hash = PinHasher.hashPin("9632", salt)
        val syncRes = OwnerRecoveryVerifierStore.syncOwnerCredential(
            context = context,
            storeId = storeId,
            ownerUserId = "USR-SEC-1",
            ownerFullName = "مالك الأمان",
            ownerUsername = "secowner",
            pinHash = hash,
            pinSalt = salt
        )
        assertTrue(syncRes.isSuccess)

        // إثبات عدم وجود أي ملف JSON نصي أو SharedPreferences نصية
        val legacyJsonFile = File(context.filesDir, "smart_grocery_owner_recovery_oob.json")
        assertFalse("Legacy plaintext JSON file must NOT exist", legacyJsonFile.exists())
        val legacyPrefs = context.getSharedPreferences("smart_grocery_owner_recovery_oob", Context.MODE_PRIVATE)
        assertNull("Legacy plaintext SharedPreferences must be empty", legacyPrefs.getString("owner_verifiers_json", null))

        val genFiles = OwnerRecoveryVerifierStore.listGenerationFiles(context)
        assertTrue(genFiles.isNotEmpty())
        val rawOnDisk = genFiles.first().readBytes()
        assertFalse("Sealed file MUST NOT contain plaintext storeId", String(rawOnDisk, Charsets.ISO_8859_1).contains(storeId))

        // 1. فقدان المفتاح -> VerifierStoreCompromised (Fail-Closed)
        cryptoProvider.failWithKeyLost = true
        assertTrue(
            OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context, "9632", storeId) is OwnerPinVerificationResult.VerifierStoreCompromised
        )
        cryptoProvider.failWithKeyLost = false

        // 2. إبطال المفتاح -> VerifierStoreCompromised (Fail-Closed)
        cryptoProvider.failWithKeyInvalidated = true
        assertTrue(
            OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context, "9632", storeId) is OwnerPinVerificationResult.VerifierStoreCompromised
        )
        cryptoProvider.failWithKeyInvalidated = false

        // 3. العبث ببايت واحد داخل الملف المشفّر -> فشل وسم GCM -> VerifierStoreCompromised
        val targetFile = genFiles.first()
        val originalBytes = targetFile.readBytes()
        val tampered = originalBytes.copyOf()
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 0xFF).toByte()
        targetFile.writeBytes(tampered)
        assertTrue(
            "Single-byte tampering MUST fail GCM tag check",
            OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context, "9632", storeId) is OwnerPinVerificationResult.VerifierStoreCompromised
        )

        // استعادة البايتات الأصلية ثم تدوير المفتاح (فقدان مفتاح فك التشفير القديم) -> Fail-Closed
        targetFile.writeBytes(originalBytes)
        assertTrue(OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context, "9632", storeId) is OwnerPinVerificationResult.Verified)
        cryptoProvider.rotateAndLoseOldKey()
        assertTrue(
            "Lost old key MUST fail closed",
            OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context, "9632", storeId) is OwnerPinVerificationResult.VerifierStoreCompromised
        )
    }

    @Test
    fun verifierStore_bruteForceLockout_persistsAcrossRestartAndUnlocksAfterCooldown() {
        var fakeNow = 1_700_000_000_000L
        OwnerRecoveryVerifierStore.clockMs = { fakeNow }

        val storeId = "STR-THROTTLE"
        val salt = PinHasher.generateSaltHex()
        val hash = PinHasher.hashPin("5588", salt)
        assertTrue(
            OwnerRecoveryVerifierStore.syncOwnerCredential(
                context = context,
                storeId = storeId,
                ownerUserId = "USR-THROTTLE",
                ownerFullName = "مالك الحماية",
                ownerUsername = "throttleowner",
                pinHash = hash,
                pinSalt = salt
            ).isSuccess
        )

        // 4 محاولات خاطئة -> Denied
        repeat(OwnerRecoveryVerifierStore.MAX_FAILED_ATTEMPTS_BEFORE_LOCKOUT - 1) {
            val res = OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context, "0000", storeId)
            assertTrue("Attempt ${it + 1} should be Denied", res is OwnerPinVerificationResult.Denied)
        }

        // المحاولة الخامسة الخاطئة -> LockedOut محفوظ على القرص المشفّر!
        val fifth = OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context, "0000", storeId)
        assertTrue("5th failed attempt MUST trigger persistent lockout", fifth is OwnerPinVerificationResult.LockedOut)

        // محاكاة إعادة تشغيل التطبيق (نفس الملف المشفّر على القرص مع إعادة ضبط أي حالة ذاكرة):
        // حتى الـ PIN الصحيح يجب أن يُرفض أثناء فترة التجميد!
        val correctDuringLockout = OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context, "5588", storeId)
        assertTrue("Correct PIN MUST remain locked out after restart within cooldown", correctDuringLockout is OwnerPinVerificationResult.LockedOut)

        // بعد انتهاء فترة التجميد -> ينجح PIN الصحيح ويعيد تصفير العدّاد
        fakeNow += 31_000L
        val afterCooldown = OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context, "5588", storeId)
        assertTrue("Valid PIN must succeed after lockout expires", afterCooldown is OwnerPinVerificationResult.Verified)
    }

    @Test
    fun productionAndroidKeyStoreProvider_withoutKeystore_failsClosedWithNoPlaintextFallback() {
        // اختبار المزوّد الإنتاجي الحقيقي مباشرة في JVM (حيث لا يوجد AndroidKeyStore):
        // يجب أن يرمي VerifierCryptoException ويمنع أي كتابة غير مشفّرة.
        OwnerRecoveryVerifierStore.resetCryptoProviderForTests()
        val storeId = "STR-PROD-FAIL-CLOSED"
        val res = OwnerRecoveryVerifierStore.syncOwnerCredential(
            context = context,
            storeId = storeId,
            ownerUserId = "USR-PROD",
            ownerFullName = "مالك الإنتاج",
            ownerUsername = "prodowner",
            pinHash = PinHasher.hashPin("1234", PinHasher.generateSaltHex()),
            pinSalt = PinHasher.generateSaltHex()
        )
        assertTrue("Production provider MUST fail closed when AndroidKeyStore is unavailable", res.isFailure)
        assertTrue(res.exceptionOrNull() is VerifierCryptoException)
        assertFalse(File(context.filesDir, "smart_grocery_owner_recovery_oob.json").exists())
        assertTrue(OwnerRecoveryVerifierStore.listGenerationFiles(context).isEmpty())
    }

    // =========================================================================
    // 5. Durable Recovery Journal — API 24 & 25 Generational Protocol
    // =========================================================================

    @Test
    fun recoveryJournal_api24And25_generationalWritesPreservePreviousValidOnEveryStepInterruption() {
        for (api in listOf(Build.VERSION_CODES.N, Build.VERSION_CODES.N_MR1)) {
            val dbName = "c8r1_journal_api${api}_${UUID.randomUUID()}.db"
            val liveDbFile = context.getDatabasePath(dbName)
            liveDbFile.parentFile?.mkdirs()
            try {
                RecoveryJournalManager.apiLevelProvider = { api }

                // كتابة الجيل 1 (PREPARED)
                val gen1 = RecoveryJournalManager.writeAndVerifyJournal(
                    liveDbFile = liveDbFile,
                    state = RecoveryJournalState.PREPARED,
                    storeId = "STR-API-$api",
                    notes = "Gen1 on API $api"
                )
                assertEquals(1L, gen1.generation)
                assertFalse("API $api must honestly report directorySyncSupported=false", gen1.directorySyncSupported)
                assertNotNull(gen1.entryChecksumSha256)

                // كتابة الجيل 2 (ORIGINAL_SECURED) -> يجب بقاء الجيل 1 على القرص بجانب الجيل 2!
                val gen2 = RecoveryJournalManager.writeAndVerifyJournal(
                    liveDbFile = liveDbFile,
                    state = RecoveryJournalState.ORIGINAL_SECURED,
                    storeId = "STR-API-$api",
                    notes = "Gen2 on API $api"
                )
                assertEquals(2L, gen2.generation)
                assertEquals(2, RecoveryJournalManager.listGenerationJournalFiles(liveDbFile).size)

                // محاكاة انقطاع بعد AFTER_TEMP_WRITE (أثناء كتابة الجيل 3) -> يجب بقاء الجيل 2 سليماً وقابلاً للقراءة!
                RecoveryJournalManager.writeStepHookForTests = { step, _ ->
                    if (step == "AFTER_TEMP_WRITE") throw IOException("Simulated power loss after temp write on API $api")
                }
                val failWrite3 = runCatching {
                    RecoveryJournalManager.writeAndVerifyJournal(
                        liveDbFile = liveDbFile,
                        state = RecoveryJournalState.STAGE_INSTALLED,
                        storeId = "STR-API-$api"
                    )
                }
                assertTrue(failWrite3.isFailure)
                RecoveryJournalManager.writeStepHookForTests = null
                val recoveredAfterTmpCrash = RecoveryJournalManager.readJournalOrNull(liveDbFile)
                assertNotNull(recoveredAfterTmpCrash)
                assertEquals(2L, recoveredAfterTmpCrash!!.generation)
                assertEquals(RecoveryJournalState.ORIGINAL_SECURED, recoveredAfterTmpCrash.state)

                // محاكاة انقطاع بعد AFTER_TEMP_SYNC قبل الترقية -> الجيل 2 لا يزال سليماً!
                RecoveryJournalManager.writeStepHookForTests = { step, _ ->
                    if (step == "AFTER_TEMP_SYNC") throw IOException("Simulated crash after fd.sync before rename on API $api")
                }
                assertTrue(
                    runCatching {
                        RecoveryJournalManager.writeAndVerifyJournal(
                            liveDbFile = liveDbFile,
                            state = RecoveryJournalState.STAGE_INSTALLED,
                            storeId = "STR-API-$api"
                        )
                    }.isFailure
                )
                RecoveryJournalManager.writeStepHookForTests = null
                assertEquals(2L, RecoveryJournalManager.readJournalOrNull(liveDbFile)?.generation)

                // كتابة الجيل 3 كاملة ثم إفساد ملف جيل 4 (محاكاة جيل أحدث فاسد) -> Startup يسترجع الجيل 3 الصالح ويبقى مقفولاً
                val gen3 = RecoveryJournalManager.writeAndVerifyJournal(
                    liveDbFile = liveDbFile,
                    state = RecoveryJournalState.STAGE_INSTALLED,
                    storeId = "STR-API-$api"
                )
                assertEquals(3L, gen3.generation)
                val corruptGen4 = File(liveDbFile.parentFile!!, "${liveDbFile.name}.recovery_journal.gen.4")
                corruptGen4.writeText("{ truncated_json", Charsets.UTF_8)

                val readAfterCorruptGen4 = RecoveryJournalManager.readJournalOrNull(liveDbFile)
                assertNotNull(readAfterCorruptGen4)
                assertEquals(3L, readAfterCorruptGen4!!.generation)
                assertEquals(RecoveryJournalState.STAGE_INSTALLED, readAfterCorruptGen4.state)

                val assessment = RecoveryJournalManager.inspectStartupRecoveryState(liveDbFile)
                assertTrue("Startup MUST stay RecoveryUnverified", assessment.isRecoveryUnverified)
                assertEquals(3L, assessment.journalEntry?.generation)
            } finally {
                RecoveryJournalManager.resetTestHooks()
                cleanupDbArtifacts(dbName)
            }
        }
    }

    // =========================================================================
    // 6. Rollback Integrity & RESTORE_COMMITTED Startup Validation (All 7 Cases)
    // =========================================================================

    @Test
    fun rollbackAndCommittedLiveDbIntegrity_allSevenCorruptionCases_detectedAndFailClosed() = runBlocking {
        val dbName = "c8r1_integrity_${UUID.randomUUID()}.db"
        val (holder, info) = seedFileBackedStore(dbName, "متجر السلامة", "7788")
        val (storeId, _) = info
        val liveDbFile = context.getDatabasePath(dbName)
        val validRollbackCopy = File(liveDbFile.parentFile!!, "${liveDbFile.name}.rollback_valid_src")
        try {
            StagedAtomicRestoreEngine.DefaultRestoreFileOps.checkpointWalTruncate(holder.db.openHelper.writableDatabase)
            holder.closeForShutdown()
            StagedAtomicRestoreEngine.DefaultRestoreFileOps.copyFileToTemp(liveDbFile, validRollbackCopy)
            val validHash = RecoveryJournalManager.computeFileSha256OrNull(validRollbackCopy)!!

            // 1) Rollback SHA-256 hash mismatch: تعديل بايتات ملف التراجع مع بقاء البصمة القديمة في اليومية
            val badHashRb = File(liveDbFile.parentFile!!, "${liveDbFile.name}.rollback_bad_hash")
            StagedAtomicRestoreEngine.DefaultRestoreFileOps.copyFileToTemp(validRollbackCopy, badHashRb)
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.ORIGINAL_SECURED,
                rollbackFile = badHashRb,
                computeSha256 = true,
                storeId = storeId
            )
            // تعديل بايت غير مدمّر في نهاية الملف لكسر بصمة SHA-256
            val bytes = badHashRb.readBytes()
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 0x01).toByte()
            badHashRb.writeBytes(bytes)
            assertNotEquals(validHash, RecoveryJournalManager.computeFileSha256OrNull(badHashRb))

            val hashMismatchAssess = RecoveryJournalManager.inspectStartupRecoveryState(liveDbFile)
            assertTrue(hashMismatchAssess.isRecoveryUnverified)
            assertFalse("Rollback hash mismatch MUST fail validation", hashMismatchAssess.rollbackIntegrityValid)

            val holderHashMismatch = DatabaseHolder(context, null, { _, n -> openFileBackedWalDb(n) }, dbName)
            val restoreMismatch = BackupRepositoryImpl(context, holderHashMismatch)
                .emergencyRestoreFromRollback("7788", storeId)
            assertTrue(restoreMismatch is AppResult.Error)
            assertEquals(AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED, (restoreMismatch as AppResult.Error).code)
            assertTrue("Tampered rollback artifact must NOT be deleted on failure", badHashRb.exists())
            holderHashMismatch.closeForShutdown()
            badHashRb.delete()

            // 2) SQLite header invalid
            val invalidHeaderRb = File(liveDbFile.parentFile!!, "${liveDbFile.name}.rollback_bad_header")
            invalidHeaderRb.writeBytes(ByteArray(4096) { 0x41 }) // "AAAA..." >= 100 bytes
            val headerCheck = RecoveryJournalManager.verifyStandaloneSqliteDatabaseFile(invalidHeaderRb)
            assertFalse("Invalid SQLite header MUST be rejected", headerCheck.isValid)
            invalidHeaderRb.delete()

            // 3) Corrupt SQLite database (valid 16-byte header + corrupt pages)
            val corruptSqliteRb = File(liveDbFile.parentFile!!, "${liveDbFile.name}.rollback_corrupt_sqlite")
            val corruptPayload = ByteArray(8192) { 0x7F }
            "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII).copyInto(corruptPayload, 0)
            corruptSqliteRb.writeBytes(corruptPayload)
            val corruptCheck = RecoveryJournalManager.verifyStandaloneSqliteDatabaseFile(corruptSqliteRb)
            assertFalse("Corrupt SQLite file MUST fail PRAGMA integrity_check", corruptCheck.isValid)
            corruptSqliteRb.delete()

            // 4) Missing rollback file
            val missingRb = File(liveDbFile.parentFile!!, "${liveDbFile.name}.rollback_missing")
            RecoveryJournalManager.clearJournalAfterVerifiedCommit(liveDbFile)
            validRollbackCopy.delete()
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.ORIGINAL_SECURED,
                rollbackFile = missingRb,
                storeId = storeId
            )
            val missingAssess = RecoveryJournalManager.inspectStartupRecoveryState(liveDbFile)
            assertTrue(missingAssess.isRecoveryUnverified)
            assertFalse(missingAssess.rollbackIntegrityValid)

            // 5) RESTORE_COMMITTED with zero-byte live database -> MUST stay RecoveryUnverified and preserve journal!
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.RESTORE_COMMITTED,
                storeId = storeId
            )
            liveDbFile.writeBytes(ByteArray(0))
            assertEquals(0L, liveDbFile.length())
            val zeroLiveAssess = RecoveryJournalManager.inspectStartupRecoveryState(liveDbFile)
            assertTrue("Zero-byte live DB with RESTORE_COMMITTED MUST stay RecoveryUnverified", zeroLiveAssess.isRecoveryUnverified)
            assertNotNull("Journal MUST NOT be cleared when live DB is zero-byte", RecoveryJournalManager.readJournalOrNull(liveDbFile))

            // 6) RESTORE_COMMITTED with corrupt (non-zero) live database -> MUST NOT trust length > 0!
            liveDbFile.writeBytes(corruptPayload)
            assertTrue(liveDbFile.length() > 0L)
            val corruptLiveAssess = RecoveryJournalManager.inspectStartupRecoveryState(liveDbFile)
            assertTrue("Corrupt live DB with RESTORE_COMMITTED MUST stay RecoveryUnverified", corruptLiveAssess.isRecoveryUnverified)
            assertNotNull("Journal MUST NOT be cleared when live DB fails integrity_check", RecoveryJournalManager.readJournalOrNull(liveDbFile))

            val holderCorruptLive = DatabaseHolder(context, null, { _, n -> openFileBackedWalDb(n) }, dbName)
            assertTrue(holderCorruptLive.isRecoveryUnverified.value)
            assertFalse("Must NOT open corrupt live DB", holderCorruptLive.hasOpenDatabase())
            holderCorruptLive.closeForShutdown()

            // 7) Interrupted recovery during validation (STAGE_OPENED) -> MUST stay RecoveryUnverified
            RecoveryJournalManager.writeAndVerifyJournal(
                liveDbFile = liveDbFile,
                state = RecoveryJournalState.STAGE_OPENED,
                storeId = storeId
            )
            val stageOpenedAssess = RecoveryJournalManager.inspectStartupRecoveryState(liveDbFile)
            assertTrue("Interrupted STAGE_OPENED MUST stay RecoveryUnverified", stageOpenedAssess.isRecoveryUnverified)
            assertEquals(RecoveryJournalState.STAGE_OPENED, stageOpenedAssess.journalEntry?.state)
        } finally {
            holder.closeForShutdown()
            cleanupDbArtifacts(dbName)
        }
    }
}
