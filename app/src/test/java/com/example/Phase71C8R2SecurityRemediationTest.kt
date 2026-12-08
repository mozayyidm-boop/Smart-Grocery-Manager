package com.example

import android.content.Context
import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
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
import com.example.data.local.database.DatabaseMigrations
import com.example.data.local.database.RecoveryUnverifiedException
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.local.database.StartupVerificationState
import com.example.data.local.entity.BackupRecordEntity
import com.example.data.local.security.AndroidKeyStoreCryptoProvider
import com.example.data.local.security.OobVerifierHealth
import com.example.data.local.security.OwnerPinVerificationResult
import com.example.data.local.security.OwnerRecoveryVerifierStore
import com.example.data.repository.AuditLogRepositoryImpl
import com.example.data.repository.BackupRepositoryImpl
import com.example.data.repository.SettingsRepositoryImpl
import com.example.data.repository.StoreRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.di.AppContainer
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.AuditLog
import com.example.domain.model.BackupOperationType
import com.example.domain.model.Currency
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.usecase.BackupRestoreUseCase
import com.example.domain.usecase.InitializeStoreUseCase
import com.example.domain.usecase.ManageUsersUseCase
import com.example.domain.usecase.StoreInitializationRequest
import com.example.ui.navigation.onEmergencyRecoveryStoreClearedForTests
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withTimeout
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
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Phase71C8R2SecurityRemediationTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var cryptoProvider: TestAesGcmVerifierCryptoProvider
    private val dbFilesToCleanup = mutableListOf<String>()
    private val holdersToClose = mutableListOf<DatabaseHolder>()
    private val containersToClose = mutableListOf<AppContainer>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        runCatching { (context.applicationContext as SmartGroceryApplication).container.closeDatabase() }
        cleanupDbArtifacts(SmartGroceryDatabase.DATABASE_NAME)
        cryptoProvider = TestAesGcmVerifierCryptoProvider()
        OwnerRecoveryVerifierStore.resetCryptoProviderForTests()
        OwnerRecoveryVerifierStore.setCryptoProviderForTests(cryptoProvider)
        OwnerRecoveryVerifierStore.clearForTests(context)
        RecoveryJournalManager.resetTestHooks()
        onEmergencyRecoveryStoreClearedForTests = null
    }

    @After
    fun tearDown() {
        onEmergencyRecoveryStoreClearedForTests = null
        RecoveryJournalManager.resetTestHooks()
        containersToClose.forEach { container ->
            runCatching { container.closeDatabase() }
        }
        containersToClose.clear()
        holdersToClose.forEach { holder ->
            runCatching { holder.closeForShutdown() }
        }
        holdersToClose.clear()
        OwnerRecoveryVerifierStore.clearForTests(context)
        OwnerRecoveryVerifierStore.resetCryptoProviderForTests()
        OwnerRecoveryVerifierStore.setCryptoProviderForTests(TestAesGcmVerifierCryptoProvider())
        dbFilesToCleanup.forEach { cleanupDbArtifacts(it) }
        dbFilesToCleanup.clear()
        cleanupDbArtifacts(SmartGroceryDatabase.DATABASE_NAME)
    }

    private fun openFileBackedWalDb(dbName: String): SmartGroceryDatabase {
        dbFilesToCleanup.add(dbName)
        return Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()
    }

    private fun cleanupDbArtifacts(dbName: String) {
        val dbFile = context.getDatabasePath(dbName)
        val parent = dbFile.parentFile ?: return
        parent.listFiles()
            ?.filter { it.name.startsWith(dbName) || it.name.startsWith(".verify_scratch_") }
            ?.forEach { runCatching { it.delete() } }
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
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
        ).also { holdersToClose.add(it) }
        val storeRepo = StoreRepositoryImpl(holder)
        val userRepo = UserRepositoryImpl(holder)
        val initUseCase = InitializeStoreUseCase(storeRepo)
        val res = initUseCase(
            StoreInitializationRequest(
                storeName = storeName,
                commercialRegistration = "CR-R2",
                taxNumber = "TX-R2",
                phone = "777111222",
                address = "صنعاء",
                currency = Currency.YER_NEW,
                enabledSecondaryCurrencies = emptySet(),
                exchangeRateInputs = emptyMap(),
                openingCapitalInput = "150000",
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

    private fun listOobFiles(): List<File> =
        context.filesDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("smart_grocery_owner_recovery_oob") }
            ?.sortedBy { it.name }
            .orEmpty()

    private fun buildOwnerAccount(
        storeId: String,
        userId: String,
        username: String,
        pin: String,
        isActive: Boolean = true
    ): UserAccount {
        val salt = PinHasher.generateSaltHex()
        val now = System.currentTimeMillis()
        return UserAccount(
            userId = userId,
            storeId = storeId,
            fullName = "مالك $username",
            username = username,
            role = UserRole.OWNER,
            pinHash = PinHasher.hashPin(pin, salt),
            pinSalt = salt,
            isActive = isActive,
            isCurrentSession = isActive,
            createdAt = now,
            lastLoginAt = now
        )
    }

    // =========================================================================
    // B1: AndroidManifest allowBackup=false + backup_rules + data_extraction_rules
    // =========================================================================

    @Test
    fun b1_manifestAndXmlRules_disableAutoBackupAndExcludeAllSensitiveDomains() {
        val flags = context.applicationInfo.flags
        assertEquals(
            "AndroidManifest must set android:allowBackup=\"false\"",
            0,
            flags and ApplicationInfo.FLAG_ALLOW_BACKUP
        )

        val backupExcludes = mutableSetOf<Pair<String, String>>()
        context.resources.getXml(R.xml.backup_rules).use { parser ->
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "exclude") {
                    val domain = parser.getAttributeValue(null, "domain").orEmpty()
                    val path = parser.getAttributeValue(null, "path").orEmpty()
                    backupExcludes.add(domain to path)
                }
                event = parser.next()
            }
        }
        assertTrue("backup_rules must exclude database", ("database" to ".") in backupExcludes)
        assertTrue("backup_rules must exclude file", ("file" to ".") in backupExcludes)
        assertTrue("backup_rules must exclude sharedpref", ("sharedpref" to ".") in backupExcludes)

        val cloudExcludes = mutableSetOf<Pair<String, String>>()
        val transferExcludes = mutableSetOf<Pair<String, String>>()
        var currentSection: String? = null
        context.resources.getXml(R.xml.data_extraction_rules).use { parser ->
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "cloud-backup" -> currentSection = "cloud-backup"
                        "device-transfer" -> currentSection = "device-transfer"
                        "exclude" -> {
                            val domain = parser.getAttributeValue(null, "domain").orEmpty()
                            val path = parser.getAttributeValue(null, "path").orEmpty()
                            when (currentSection) {
                                "cloud-backup" -> cloudExcludes.add(domain to path)
                                "device-transfer" -> transferExcludes.add(domain to path)
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "cloud-backup" || parser.name == "device-transfer") {
                            currentSection = null
                        }
                    }
                }
                event = parser.next()
            }
        }
        for (domain in listOf("database", "file", "sharedpref")) {
            assertTrue("cloud-backup must exclude $domain", (domain to ".") in cloudExcludes)
            assertTrue("device-transfer must exclude $domain", (domain to ".") in transferExcludes)
        }
    }

    // =========================================================================
    // B2: Generation Key Ratchet v3 (Anti-Rollback, Rename, Wipe, Downgrade, R1..R6, API 24-25)
    // =========================================================================

    @Test
    fun b2_keyRatchetV3_rollbackRenameWipeAndLegacyDowngrade_allFailClosed() {
        val storeId = "STR-RATCHET-1"
        val owner1 = buildOwnerAccount(storeId, "USR-OWN-1", "owner1", "1122")
        val owner2 = buildOwnerAccount(storeId, "USR-OWN-2", "owner2", "3344")

        // Generation 1 (e1_g1)
        assertTrue(OwnerRecoveryVerifierStore.syncOwnerAccount(context, owner1).isSuccess)
        val gen1Backup = listOobFiles().associate { it.name to it.readBytes() }
        assertTrue(gen1Backup.keys.any { it.contains("e1.g1.dat") })
        assertTrue(gen1Backup.keys.any { it.contains("e1.g1.s2_committed") })
        assertTrue(cryptoProvider.containsKeyAlias("smart_grocery_owner_recovery_v3_e1_g1"))

        // Generation 2 (e1_g2) -> deletes old key e1_g1
        assertTrue(OwnerRecoveryVerifierStore.syncOwnerAccount(context, owner2).isSuccess)
        assertFalse(
            "Old generation key e1_g1 MUST be deleted after e1_g2 commit",
            cryptoProvider.containsKeyAlias("smart_grocery_owner_recovery_v3_e1_g1")
        )
        assertTrue(cryptoProvider.containsKeyAlias("smart_grocery_owner_recovery_v3_e1_g2"))
        val gen2Backup = listOobFiles().associate { it.name to it.readBytes() }

        // Attack 1: Rollback disk files to g=1 while Keystore has e1_g2
        listOobFiles().forEach { it.delete() }
        gen1Backup.forEach { (name, bytes) -> File(context.filesDir, name).writeBytes(bytes) }
        assertEquals(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT, OwnerRecoveryVerifierStore.assessHealth(context))
        assertTrue(
            OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context = context, rawPin = "1122", storeId = storeId)
                is OwnerPinVerificationResult.VerifierStoreCompromised
        )

        // Attack 2: Rename g=1 files to g=2 filenames (AAD & key mismatch)
        listOobFiles().forEach { it.delete() }
        gen1Backup.forEach { (name, bytes) ->
            val forgedName = name.replace(".g1.", ".g2.")
            File(context.filesDir, forgedName).writeBytes(bytes)
        }
        assertEquals(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT, OwnerRecoveryVerifierStore.assessHealth(context))
        assertTrue(
            OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context = context, rawPin = "1122", storeId = storeId)
                is OwnerPinVerificationResult.VerifierStoreCompromised
        )

        // Attack 3: Wipe all disk files while v3 key e1_g2 still exists in Keystore (must NOT treat as Empty!)
        listOobFiles().forEach { it.delete() }
        assertEquals(
            "Wiped disk files with live Keystore key must be COMPROMISED, never MISSING",
            OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT,
            OwnerRecoveryVerifierStore.assessHealth(context)
        )
        assertTrue(
            OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context = context, rawPin = "3344", storeId = storeId)
                is OwnerPinVerificationResult.VerifierStoreCompromised
        )

        // Attack 4: Downgrade to legacy v2 file while v3 key e1_g2 exists
        val forgedV2 = cryptoProvider.sealForKey(
            keyAlias = AndroidKeyStoreCryptoProvider.LEGACY_V2_KEY_ALIAS,
            plaintext = """{"formatVersion":2,"generation":1,"activeStoreId":"$storeId","owners":[]}""".toByteArray(),
            associatedData = "smart_grocery_owner_recovery_oob_v2".toByteArray(),
            createIfMissing = true
        )
        File(context.filesDir, "smart_grocery_owner_recovery_oob.gen.1").writeBytes(forgedV2)
        assertEquals(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT, OwnerRecoveryVerifierStore.assessHealth(context))
        assertTrue(
            OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context = context, rawPin = "3344", storeId = storeId)
                is OwnerPinVerificationResult.VerifierStoreCompromised
        )

        // Sanity restore of valid gen2 files works again
        listOobFiles().forEach { it.delete() }
        gen2Backup.forEach { (name, bytes) -> File(context.filesDir, name).writeBytes(bytes) }
        assertEquals(OobVerifierHealth.HEALTHY, OwnerRecoveryVerifierStore.assessHealth(context))
        assertTrue(
            OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context = context, rawPin = "3344", storeId = storeId)
                is OwnerPinVerificationResult.Verified
        )
    }

    @Test
    fun b2_keyRatchetV3_crashBeforeCommitted_R1_R2_R3_failsClosedWithoutFallback() {
        val preCommitSteps = listOf("R1_AFTER_KEY_CREATE", "R2_AFTER_PREPARED", "R3_AFTER_DATA_WRITE")
        for (crashStep in preCommitSteps) {
            OwnerRecoveryVerifierStore.clearForTests(context)
            cryptoProvider = TestAesGcmVerifierCryptoProvider()
            OwnerRecoveryVerifierStore.setCryptoProviderForTests(cryptoProvider)
            OwnerRecoveryVerifierStore.writeStepHookForTests = null

            val storeId = "STR-CRASH-$crashStep"
            val owner1 = buildOwnerAccount(storeId, "USR-1", "own1", "1234")
            val owner2 = buildOwnerAccount(storeId, "USR-2", "own2", "5678")

            assertTrue(OwnerRecoveryVerifierStore.syncOwnerAccount(context, owner1).isSuccess)

            OwnerRecoveryVerifierStore.writeStepHookForTests = { step, _ ->
                if (step == crashStep) throw IOException("Simulated crash at $crashStep")
            }
            val res = OwnerRecoveryVerifierStore.syncOwnerAccount(context, owner2)
            assertTrue("Sync must fail at $crashStep", res.isFailure)
            OwnerRecoveryVerifierStore.writeStepHookForTests = null

            // Highest key exists without valid s2_committed -> MUST fail closed, ZERO fallback to g=1!
            assertEquals(
                "Crash at $crashStep must report COMPROMISED_NEEDS_REENROLLMENT",
                OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT,
                OwnerRecoveryVerifierStore.assessHealth(context)
            )
            val verifyOld = OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context = context, rawPin = "1234", storeId = storeId)
            assertTrue(
                "Crash at $crashStep must NOT fall back to g=1; got $verifyOld",
                verifyOld is OwnerPinVerificationResult.VerifierStoreCompromised
            )
            val verifyNew = OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context = context, rawPin = "5678", storeId = storeId)
            assertTrue(
                "Crash at $crashStep must NOT accept unproven g=2; got $verifyNew",
                verifyNew is OwnerPinVerificationResult.VerifierStoreCompromised
            )
        }
    }

    @Test
    fun b2_keyRatchetV3_crashAfterCommitted_R4_R5_R6_deterministicallyRollsForwardAndDeletesOldKey() {
        val postCommitSteps = listOf("R4_AFTER_COMMITTED", "R5_AFTER_CLEANUP_PENDING", "R6_AFTER_OLD_KEY_DELETE")
        for (crashStep in postCommitSteps) {
            OwnerRecoveryVerifierStore.clearForTests(context)
            cryptoProvider = TestAesGcmVerifierCryptoProvider()
            OwnerRecoveryVerifierStore.setCryptoProviderForTests(cryptoProvider)
            OwnerRecoveryVerifierStore.writeStepHookForTests = null

            val storeId = "STR-ROLLFWD-$crashStep"
            val owner1 = buildOwnerAccount(storeId, "USR-1", "own1", "1234")
            val owner2 = buildOwnerAccount(storeId, "USR-2", "own2", "5678")

            assertTrue(OwnerRecoveryVerifierStore.syncOwnerAccount(context, owner1).isSuccess)

            OwnerRecoveryVerifierStore.writeStepHookForTests = { step, _ ->
                if (step == crashStep) throw IOException("Simulated crash at $crashStep")
            }
            val writeRes = OwnerRecoveryVerifierStore.syncOwnerAccount(context, owner2)
            assertTrue("Sync throws injected crash at $crashStep", writeRes.isFailure)
            OwnerRecoveryVerifierStore.writeStepHookForTests = null

            // Next read MUST deterministically roll forward to g=2, delete old key e1_g1, and clean up stale files
            assertEquals(
                "Crash at $crashStep must roll forward cleanly to HEALTHY",
                OobVerifierHealth.HEALTHY,
                OwnerRecoveryVerifierStore.assessHealth(context)
            )
            assertFalse(
                "Roll-forward after $crashStep must delete old key e1_g1",
                cryptoProvider.containsKeyAlias("smart_grocery_owner_recovery_v3_e1_g1")
            )
            assertTrue(
                "Roll-forward after $crashStep must preserve active key e1_g2",
                cryptoProvider.containsKeyAlias("smart_grocery_owner_recovery_v3_e1_g2")
            )
            val remainingFiles = listOobFiles().map { it.name }
            assertFalse(
                "Stale g=1 files must be cleaned after roll-forward ($remainingFiles)",
                remainingFiles.any { it.contains(".g1.") }
            )
            val verifyNew = OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context = context, rawPin = "5678", storeId = storeId)
            assertTrue("Owner 2 PIN must verify after roll-forward from $crashStep", verifyNew is OwnerPinVerificationResult.Verified)
        }
    }

    @Test
    fun b2_keyRatchetV3_api24And25FallbackPath_worksEndToEnd() {
        OwnerRecoveryVerifierStore.apiLevelProvider = { 24 }
        val storeId = "STR-API24"
        val owner1 = buildOwnerAccount(storeId, "USR-API24-1", "api24_own1", "4567")
        val owner2 = buildOwnerAccount(storeId, "USR-API24-2", "api24_own2", "8901")

        assertTrue(OwnerRecoveryVerifierStore.syncOwnerAccount(context, owner1).isSuccess)
        assertTrue(OwnerRecoveryVerifierStore.syncOwnerAccount(context, owner2).isSuccess)
        assertEquals(OobVerifierHealth.HEALTHY, OwnerRecoveryVerifierStore.assessHealth(context))
        assertFalse(cryptoProvider.containsKeyAlias("smart_grocery_owner_recovery_v3_e1_g1"))
        assertTrue(cryptoProvider.containsKeyAlias("smart_grocery_owner_recovery_v3_e1_g2"))

        val verify = OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context = context, rawPin = "8901", storeId = storeId)
        assertTrue(verify is OwnerPinVerificationResult.Verified)

        assertTrue(OwnerRecoveryVerifierStore.revokeOwner(context, storeId, owner2.userId).isSuccess)
        val afterRevoke = OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context = context, rawPin = "8901", storeId = storeId)
        assertTrue(afterRevoke is OwnerPinVerificationResult.Denied)
    }

    // =========================================================================
    // B3: Path A (Authenticated Two-Phase Re-enrollment) vs Path B (Emergency Isolation)
    // =========================================================================

    @Test
    fun b3_pathA_afterKeystoreWipe_succeedsWithNewEpochAuditAndRestoresEmergencyVerification() = runBlocking {
        val dbName = "r2_path_a_success_${UUID.randomUUID().toString().take(8)}.db"
        val ownerPin = "2580"
        val (holder, storeAndOwner) = seedFileBackedStore(dbName, "متجر إعادة التأسيس", ownerPin)
        val (storeId, owner) = storeAndOwner

        val backupRepo = BackupRepositoryImpl(context, holder)
        val auditRepo = AuditLogRepositoryImpl(holder)
        val backupUseCase = BackupRestoreUseCase(backupRepo, auditRepo)

        // Simulate complete AndroidKeyStore wipe while disk files remain
        cryptoProvider.wipeAllKeys()
        assertEquals(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT, holder.refreshOobVerifierHealth())
        assertTrue(
            OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context = context, rawPin = ownerPin, storeId = storeId)
                is OwnerPinVerificationResult.VerifierStoreCompromised
        )

        // Path A re-enrollment with verified OWNER PIN
        val res = backupUseCase.reinitializeOwnerRecoveryStore(storeId, owner, ownerPin)
        assertTrue("Path A must succeed: $res", res is AppResult.Success)
        assertEquals(OobVerifierHealth.HEALTHY, holder.oobVerifierHealth.value)
        assertEquals(OobVerifierHealth.HEALTHY, OwnerRecoveryVerifierStore.assessHealth(context))

        val activeKeys = cryptoProvider.listActiveKeyAliases(OwnerRecoveryVerifierStore.KEY_V3_PREFIX)
        assertEquals("Exactly one active key in new epoch must exist: $activeKeys", 1, activeKeys.size)
        assertTrue("New key must be in epoch 2 (e2_g1): $activeKeys", activeKeys.single().contains("_e2_g1"))

        val auditLogs = auditRepo.observeLogs(owner, storeId).first()
        assertTrue(
            "SECURITY_KEY_REENROLLED audit log must be recorded",
            auditLogs.any { it.action == AuditAction.SECURITY_KEY_REENROLLED && it.actorUserId == owner.userId }
        )

        // Emergency PIN verification works again with the newly enrolled epoch
        val verified = OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context = context, rawPin = ownerPin, storeId = storeId)
        assertTrue("Emergency PIN must verify after Path A: $verified", verified is OwnerPinVerificationResult.Verified)
    }

    @Test
    fun b3_pathA_wrongPinAndNonOwner_deniedWithAuditThrottleAndKeystoreUntouched() = runBlocking {
        val dbName = "r2_path_a_rbac_${UUID.randomUUID().toString().take(8)}.db"
        val ownerPin = "4321"
        val (holder, storeAndOwner) = seedFileBackedStore(dbName, "متجر قيود المسار A", ownerPin)
        val (storeId, owner) = storeAndOwner

        val userRepo = UserRepositoryImpl(holder)
        val backupRepo = BackupRepositoryImpl(context, holder)
        val auditRepo = AuditLogRepositoryImpl(holder)
        val backupUseCase = BackupRestoreUseCase(backupRepo, auditRepo)

        val cashierSalt = PinHasher.generateSaltHex()
        val cashier = UserAccount(
            userId = "USR-CASHIER-R2",
            storeId = storeId,
            fullName = "كاشير اختبار",
            username = "cashier_r2",
            role = UserRole.CASHIER,
            pinHash = PinHasher.hashPin("9999", cashierSalt),
            pinSalt = cashierSalt,
            isActive = true,
            isCurrentSession = false,
            createdAt = System.currentTimeMillis(),
            lastLoginAt = null
        )
        assertTrue(userRepo.createUser(cashier) is AppResult.Success)

        val keysBefore = cryptoProvider.listActiveKeyAliases(OwnerRecoveryVerifierStore.KEY_V3_PREFIX)

        // 1. Non-owner rejected
        val cashierRes = backupUseCase.reinitializeOwnerRecoveryStore(storeId, cashier, ownerPin)
        assertTrue(cashierRes is AppResult.Error)
        assertEquals(AppErrorCode.PERMISSION_DENIED, (cashierRes as AppResult.Error).code)
        assertEquals(keysBefore, cryptoProvider.listActiveKeyAliases(OwnerRecoveryVerifierStore.KEY_V3_PREFIX))

        // 2. Wrong PIN 5 times -> PERMISSION_DENIED audit logs + lockout throttle
        var nowMs = 1_750_000_000_000L
        OwnerRecoveryVerifierStore.clockMs = { nowMs }
        repeat(OwnerRecoveryVerifierStore.MAX_FAILED_ATTEMPTS_BEFORE_LOCKOUT) {
            val bad = backupUseCase.reinitializeOwnerRecoveryStore(storeId, owner, "0000")
            assertTrue(bad is AppResult.Error)
            assertEquals(AppErrorCode.PERMISSION_DENIED, (bad as AppResult.Error).code)
        }
        assertEquals(keysBefore, cryptoProvider.listActiveKeyAliases(OwnerRecoveryVerifierStore.KEY_V3_PREFIX))

        val logs = auditRepo.observeLogs(owner, storeId).first()
        val deniedCount = logs.count { it.action == AuditAction.PERMISSION_DENIED }
        assertTrue("Expected at least 5 PERMISSION_DENIED audit logs, found $deniedCount", deniedCount >= 5)

        // 3. Even correct PIN is throttled while locked out
        val lockedOutRes = backupUseCase.reinitializeOwnerRecoveryStore(storeId, owner, ownerPin)
        assertTrue(lockedOutRes is AppResult.Error)
        assertEquals(AppErrorCode.PERMISSION_DENIED, (lockedOutRes as AppResult.Error).code)

        // 4. Advance clock past 30s lockout -> succeeds
        nowMs += 35_000L
        val okAfterLockout = backupUseCase.reinitializeOwnerRecoveryStore(storeId, owner, ownerPin)
        assertTrue("Path A must succeed after lockout expires: $okAfterLockout", okAfterLockout is AppResult.Success)
    }

    @Test
    fun b3_pathA_failureBeforeAudit_onKeyCreate_orAtRoomCommit_preservesOldKeysAndRollsBackAudit() = runBlocking {
        val dbName = "r2_path_a_atomicity_${UUID.randomUUID().toString().take(8)}.db"
        val ownerPin = "6789"
        val (holder, storeAndOwner) = seedFileBackedStore(dbName, "متجر ذرية Path A", ownerPin)
        val (storeId, owner) = storeAndOwner

        val backupRepo = BackupRepositoryImpl(context, holder)
        val auditRepo = AuditLogRepositoryImpl(holder)

        val initialKeys = cryptoProvider.listActiveKeyAliases(OwnerRecoveryVerifierStore.KEY_V3_PREFIX)
        assertEquals(1, initialKeys.size)

        // Case 1: Failure BEFORE AuditLog insert -> Keystore completely untouched
        backupRepo.beforePathAAuditInsertForTests = { throw IOException("Injected pre-audit failure") }
        val res1 = backupRepo.reinitializeOwnerRecoveryStore(storeId, owner, ownerPin)
        backupRepo.beforePathAAuditInsertForTests = null
        assertTrue(res1 is AppResult.Error)
        assertEquals(initialKeys, cryptoProvider.listActiveKeyAliases(OwnerRecoveryVerifierStore.KEY_V3_PREFIX))
        assertFalse(
            auditRepo.observeLogs(owner, storeId).first().any { it.action == AuditAction.SECURITY_KEY_REENROLLED }
        )

        // Case 2: Failure during Keystore key creation -> Room tx rolls back (no SECURITY_KEY_REENROLLED), old key intact
        cryptoProvider.failOnKeyCreate = true
        val res2 = backupRepo.reinitializeOwnerRecoveryStore(storeId, owner, ownerPin)
        cryptoProvider.failOnKeyCreate = false
        assertTrue(res2 is AppResult.Error)
        assertEquals(initialKeys, cryptoProvider.listActiveKeyAliases(OwnerRecoveryVerifierStore.KEY_V3_PREFIX))
        assertFalse(
            "AuditLog MUST roll back when key creation fails",
            auditRepo.observeLogs(owner, storeId).first().any { it.action == AuditAction.SECURITY_KEY_REENROLLED }
        )

        // Case 3: Failure at Room COMMIT AFTER prepareReenrollmentEpoch -> Room rolls back, s2_committed NOT written, old key NOT deleted!
        backupRepo.beforePathACommitForTests = { throw IOException("Simulated Room COMMIT failure") }
        val res3 = backupRepo.reinitializeOwnerRecoveryStore(storeId, owner, ownerPin)
        backupRepo.beforePathACommitForTests = null
        assertTrue(res3 is AppResult.Error)
        assertFalse(
            "AuditLog MUST roll back when Room COMMIT fails",
            auditRepo.observeLogs(owner, storeId).first().any { it.action == AuditAction.SECURITY_KEY_REENROLLED }
        )
        assertTrue(
            "Old key MUST NOT be deleted if Room COMMIT fails",
            cryptoProvider.containsKeyAlias(initialKeys.single())
        )
        assertFalse(
            "s2_committed MUST NOT exist for aborted epoch e2",
            listOobFiles().any { it.name.contains("e2.g1.s2_committed") }
        )
        assertEquals(
            "Prepared uncommitted epoch must leave health COMPROMISED_NEEDS_REENROLLMENT",
            OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT,
            holder.oobVerifierHealth.value
        )
    }

    @Test
    fun b3_pathB_recoveryUnverified_strictlyRejectsReenrollmentAndNeverShowsPathACard() = runBlocking {
        val app = context.applicationContext as SmartGroceryApplication
        val liveDbName = SmartGroceryDatabase.DATABASE_NAME
        val liveDbFile = context.getDatabasePath(liveDbName)
        val ownerPin = "3690"

        val (seedHolder, storeAndOwner) = seedFileBackedStore(liveDbName, "متجر المسار B", ownerPin)
        val (storeId, owner) = storeAndOwner
        seedHolder.closeForShutdown()

        // Create ORIGINAL_SECURED journal + wipe Keystore -> Path B (RECOVERY_UNVERIFIED + COMPROMISED OOB)
        val rollbackFile = File(liveDbFile.parentFile!!, "$liveDbName.rollback_pathb")
        liveDbFile.copyTo(rollbackFile, overwrite = true)
        RecoveryJournalManager.writeAndVerifyJournal(
            liveDbFile = liveDbFile,
            state = RecoveryJournalState.ORIGINAL_SECURED,
            rollbackFile = rollbackFile,
            computeSha256 = true,
            storeId = storeId,
            notes = "Path B test"
        )
        cryptoProvider.wipeAllKeys()

        val testDispatcher = StandardTestDispatcher()
        val coldContainer = AppContainer(
            context = context,
            databaseOverride = null,
            databaseReopenFactory = { _, name -> openFileBackedWalDb(name) },
            startupDispatcher = testDispatcher
        ).also { containersToClose.add(it) }
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(StartupVerificationState.RECOVERY_UNVERIFIED, coldContainer.startupState.value)

        // API-level rejection in Path B
        val res = coldContainer.backupRestoreUseCase.reinitializeOwnerRecoveryStore(storeId, owner, ownerPin)
        assertTrue(res is AppResult.Error)
        assertEquals(AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED, (res as AppResult.Error).code)
        assertTrue(cryptoProvider.listActiveKeyAliases(OwnerRecoveryVerifierStore.KEY_V3_PREFIX).isEmpty())

        // UI-level verification: EmergencyRecoveryOnlyRoot shown, Path A card strictly absent
        app.replaceContainerForTests(coldContainer)
        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("emergency_recovery_only_root").assertIsDisplayed()
            assertEquals(
                "Path A re-enrollment card MUST NEVER render in Path B",
                0,
                composeRule.onAllNodesWithTag("path_a_reenrollment_card").fetchSemanticsNodes().size
            )
        }
    }

    // =========================================================================
    // B4: Async Startup Gate (Silent Corruption, Paused Dispatcher, Real V2->V3 Migration)
    // =========================================================================

    @Test
    fun b4_silentLiveDbCorruptionWithoutJournal_transitionsVerifyingToRecoveryUnverifiedWithoutOpeningRoom() = runBlocking {
        val dbName = "r2_silent_corrupt_${UUID.randomUUID().toString().take(8)}.db"
        val (seedHolder, _) = seedFileBackedStore(dbName, "متجر تلف صامت", "1111")
        seedHolder.closeForShutdown()

        // Silently corrupt live DB bytes WITHOUT any recovery journal or rollback files
        val liveDbFile = context.getDatabasePath(dbName)
        assertTrue(liveDbFile.exists())
        liveDbFile.writeBytes("CORRUPTED_NON_SQLITE_GARBAGE_BYTES_0123456789".repeat(16).toByteArray())

        val testDispatcher = StandardTestDispatcher()
        val coldHolder = DatabaseHolder(
            context = context,
            initialDatabase = null,
            reopenFactory = { _, name -> openFileBackedWalDb(name) },
            configuredDatabaseName = dbName,
            startupDispatcher = testDispatcher
        ).also { holdersToClose.add(it) }

        // While paused in Phase A -> VERIFYING, no Room handle opened
        assertEquals(StartupVerificationState.VERIFYING, coldHolder.startupState.value)
        assertFalse(coldHolder.hasOpenDatabase())

        // Run Phase B verification
        testDispatcher.scheduler.advanceUntilIdle()
        val assessment = coldHolder.awaitStartupVerification()
        assertTrue(assessment.isRecoveryUnverified)
        assertEquals(StartupVerificationState.RECOVERY_UNVERIFIED, coldHolder.startupState.value)
        assertTrue(coldHolder.isRecoveryUnverified.value)
        assertFalse("Corrupted live DB must NEVER be opened by Room", coldHolder.hasOpenDatabase())

        var threwUnverified = false
        try {
            coldHolder.withDbOperation { db -> db.storeDao().getActiveStore() }
        } catch (_: RecoveryUnverifiedException) {
            threwUnverified = true
        }
        assertTrue("withDbOperation must throw RecoveryUnverifiedException", threwUnverified)
    }

    @Test
    fun b4_pausedStartupDispatcher_gatesDbOpsAndShowsStartupVerificationGuardScreenUntilReady() = runBlocking {
        val app = context.applicationContext as SmartGroceryApplication
        val liveDbName = SmartGroceryDatabase.DATABASE_NAME
        val (seedHolder, _) = seedFileBackedStore(liveDbName, "متجر بوابة الإقلاع", "2222")
        seedHolder.closeForShutdown()

        val testDispatcher = StandardTestDispatcher()
        val coldContainer = AppContainer(
            context = context,
            databaseOverride = null,
            databaseReopenFactory = { _, name -> openFileBackedWalDb(name) },
            startupDispatcher = testDispatcher
        ).also { containersToClose.add(it) }

        assertEquals(StartupVerificationState.VERIFYING, coldContainer.startupState.value)

        // Start a DB operation while VERIFYING -> must remain suspended until startup completes
        val dbOpEntered = CompletableDeferred<Unit>()
        val dbOpCompleted = AtomicBoolean(false)
        val gatedJob = async(Dispatchers.Default) {
            dbOpEntered.complete(Unit)
            val activeStore = coldContainer.storeRepository.getActiveStore()
            dbOpCompleted.set(true)
            activeStore
        }
        dbOpEntered.await()
        assertFalse("DB operation must be gated while startupState == VERIFYING", dbOpCompleted.get())

        app.replaceContainerForTests(coldContainer)
        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("startup_verification_guard_screen").assertIsDisplayed()
            assertEquals(
                "Normal splash screen must NOT render while VERIFYING",
                0,
                composeRule.onAllNodesWithTag("splash_screen").fetchSemanticsNodes().size
            )
            assertEquals(
                "Emergency recovery UI must NOT render while VERIFYING",
                0,
                composeRule.onAllNodesWithTag("emergency_recovery_only_root").fetchSemanticsNodes().size
            )
            assertFalse("DB operation must STILL be gated before startup completes", dbOpCompleted.get())

            // Now complete Phase B async verification -> transitions cleanly to READY
            testDispatcher.scheduler.advanceUntilIdle()
            composeRule.waitForIdle()

            assertEquals(StartupVerificationState.READY, coldContainer.startupState.value)
            val resolvedStore = withTimeout(5_000L) { gatedJob.await() }
            assertTrue("Gated DB operation must finish once READY", dbOpCompleted.get())
            assertEquals("متجر بوابة الإقلاع", resolvedStore?.name)
            assertEquals(
                "Startup verification guard must disappear once READY",
                0,
                composeRule.onAllNodesWithTag("startup_verification_guard_screen").fetchSemanticsNodes().size
            )
        }
    }

    @Test
    fun b4_realV2DatabaseColdStartMigrationToV3_passesStartupVerificationAndTransitionsToReady() = runBlocking {
        val dbName = "r2_v2_to_v3_cold_${UUID.randomUUID().toString().take(8)}.db"
        dbFilesToCleanup.add(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create genuine populated V2 SQLite database (no V3 tables/triggers yet)
        val rawV2 = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawV2.version = 2
            rawV2.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `stores` (
                    `store_id` TEXT NOT NULL, `name` TEXT NOT NULL, `logo_path` TEXT NOT NULL,
                    `commercial_registration` TEXT NOT NULL, `tax_number` TEXT NOT NULL,
                    `phone` TEXT NOT NULL, `secondary_phone` TEXT NOT NULL, `email` TEXT NOT NULL,
                    `address` TEXT NOT NULL, `currency_code` TEXT NOT NULL, `opening_capital` TEXT NOT NULL,
                    `default_tax_rate_percent` TEXT NOT NULL, `fiscal_year_start_month` INTEGER NOT NULL,
                    `is_active` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`store_id`)
                )
                """.trimIndent()
            )
            rawV2.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `store_currencies` (
                    `store_id` TEXT NOT NULL, `currency_code` TEXT NOT NULL,
                    `is_base_currency` INTEGER NOT NULL, `is_enabled` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`store_id`, `currency_code`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_store_currencies_store_id` ON `store_currencies` (`store_id`)")
            rawV2.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `exchange_rate_history` (
                    `rate_id` TEXT NOT NULL, `store_id` TEXT NOT NULL,
                    `from_currency_code` TEXT NOT NULL, `to_base_currency_code` TEXT NOT NULL,
                    `rate_to_base` TEXT NOT NULL, `effective_from` INTEGER NOT NULL,
                    `effective_to` INTEGER, `created_by_user_id` TEXT NOT NULL,
                    `created_by_name` TEXT NOT NULL, `notes` TEXT NOT NULL, `created_at` INTEGER NOT NULL,
                    PRIMARY KEY(`rate_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_exchange_rate_history_store_id_from_currency_code_effective_from` ON `exchange_rate_history` (`store_id`, `from_currency_code`, `effective_from`)")
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_exchange_rate_history_store_id_effective_to` ON `exchange_rate_history` (`store_id`, `effective_to`)")
            rawV2.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `user_accounts` (
                    `user_id` TEXT NOT NULL, `store_id` TEXT NOT NULL, `full_name` TEXT NOT NULL,
                    `username` TEXT NOT NULL, `role` TEXT NOT NULL, `pin_hash` TEXT NOT NULL,
                    `pin_salt` TEXT NOT NULL, `is_active` INTEGER NOT NULL, `is_current_session` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL, `last_login_at` INTEGER,
                    PRIMARY KEY(`user_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_user_accounts_store_id` ON `user_accounts` (`store_id`)")
            rawV2.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_user_accounts_store_id_username` ON `user_accounts` (`store_id`, `username`)")
            rawV2.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `app_settings` (
                    `store_id` TEXT NOT NULL, `theme_mode` TEXT NOT NULL, `backup_reminder_days` INTEGER NOT NULL,
                    `require_pin_on_user_switch` INTEGER NOT NULL, `receipt_footer_note` TEXT NOT NULL,
                    `low_stock_alert_threshold` INTEGER NOT NULL, `invoice_prefix` TEXT NOT NULL,
                    `invoice_next_number` INTEGER NOT NULL, `invoice_header_note` TEXT NOT NULL,
                    `show_logo_on_invoice` INTEGER NOT NULL, `auto_print_invoice` INTEGER NOT NULL,
                    `allow_credit_sales` INTEGER NOT NULL, `allow_negative_stock` INTEGER NOT NULL,
                    `track_expiry_dates` INTEGER NOT NULL, `expiry_alert_days_before` INTEGER NOT NULL,
                    `allow_discounts` INTEGER NOT NULL, `max_cashier_discount_percent` TEXT NOT NULL,
                    `require_manager_approval_above_discount` INTEGER NOT NULL, `allow_cashier_price_override` INTEGER NOT NULL,
                    `allow_cashier_returns` INTEGER NOT NULL, `allow_cashier_view_cost` INTEGER NOT NULL,
                    `enable_low_stock_alerts` INTEGER NOT NULL, `enable_expiry_alerts` INTEGER NOT NULL,
                    `enable_debt_due_alerts` INTEGER NOT NULL, `debt_due_alert_days` INTEGER NOT NULL,
                    `auto_local_backup_enabled` INTEGER NOT NULL, `max_local_backups_to_keep` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    PRIMARY KEY(`store_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV2.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `audit_logs` (
                    `log_id` TEXT NOT NULL, `store_id` TEXT NOT NULL, `actor_user_id` TEXT NOT NULL,
                    `actor_name` TEXT NOT NULL, `actor_role` TEXT NOT NULL, `action` TEXT NOT NULL,
                    `entity_type` TEXT NOT NULL, `entity_id` TEXT NOT NULL, `summary` TEXT NOT NULL,
                    `financial_amount` TEXT, `timestamp` INTEGER NOT NULL,
                    PRIMARY KEY(`log_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_audit_logs_store_id_timestamp` ON `audit_logs` (`store_id`, `timestamp`)")
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_audit_logs_store_id_entity_type` ON `audit_logs` (`store_id`, `entity_type`)")
            rawV2.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `backup_records` (
                    `backup_id` TEXT NOT NULL, `store_id` TEXT NOT NULL, `file_name` TEXT NOT NULL,
                    `operation_type` TEXT NOT NULL, `schema_version` INTEGER NOT NULL, `record_count` INTEGER NOT NULL,
                    `size_bytes` INTEGER NOT NULL, `checksum_sha256` TEXT NOT NULL,
                    `created_by_user_id` TEXT NOT NULL, `created_by_name` TEXT NOT NULL, `created_at` INTEGER NOT NULL,
                    PRIMARY KEY(`backup_id`),
                    FOREIGN KEY(`store_id`) REFERENCES `stores`(`store_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawV2.execSQL("CREATE INDEX IF NOT EXISTS `index_backup_records_store_id_created_at` ON `backup_records` (`store_id`, `created_at`)")
            rawV2.execSQL(
                """
                INSERT INTO `stores` VALUES (
                    'STR-V2-COLD', 'متجر الترقية V2', '', 'CR-V2', 'TX-V2',
                    '777000111', '', '', 'عدن',
                    'YER_NEW', '500000.00', '0.00', 1, 1, 1710000000000, 1710000005000
                )
                """.trimIndent()
            )
            rawV2.execSQL("INSERT INTO `store_currencies` VALUES ('STR-V2-COLD', 'YER_NEW', 1, 1, 1710000005000)")
            rawV2.execSQL(
                """
                INSERT INTO `user_accounts` VALUES (
                    'USR-V2-OWN', 'STR-V2-COLD', 'مالك V2', 'owner_v2', 'OWNER',
                    'hash_v2', 'salt_v2', 1, 1, 1710000000100, 1710000004000
                )
                """.trimIndent()
            )
            rawV2.execSQL(
                """
                INSERT INTO `app_settings` VALUES (
                    'STR-V2-COLD', 'LIGHT', 7, 1, 'شكراً', 10, 'INV-', 1, '',
                    1, 0, 1, 0, 1, 30, 1, '5.00', 1, 0, 0, 0, 1, 1, 1, 7, 1, 10, 1710000005000
                )
                """.trimIndent()
            )
        } finally {
            rawV2.close()
        }

        // Cold-start DatabaseHolder -> Phase B accepts V2 via allowLegacySchemaVersion=true, Room runs MIGRATION_2_3, then verifies all 16 triggers!
        val testDispatcher = StandardTestDispatcher()
        val coldHolder = DatabaseHolder(
            context = context,
            initialDatabase = null,
            reopenFactory = { _, name -> openFileBackedWalDb(name) },
            configuredDatabaseName = dbName,
            startupDispatcher = testDispatcher
        ).also { holdersToClose.add(it) }

        testDispatcher.scheduler.advanceUntilIdle()
        val assessment = coldHolder.awaitStartupVerification()
        assertFalse("Real V2->V3 migration must NOT be flagged unverified: ${assessment.reason}", assessment.isRecoveryUnverified)
        assertEquals(StartupVerificationState.READY, coldHolder.startupState.value)
        assertTrue(coldHolder.hasOpenDatabase())

        val store = StoreRepositoryImpl(coldHolder).getActiveStore()
        assertNotNull(store)
        assertEquals("STR-V2-COLD", store!!.storeId)
    }

    // =========================================================================
    // B5: WAL Checkpoint before RESTORE_COMMITTED + Isolated Scratch Verify + 0-Byte Rollback
    // =========================================================================

    @Test
    fun b5_walCheckpointBusyBeforeRestoreCommitted_blocksCommitAndRollsBackToOriginalStore() = runBlocking {
        val dbNameA = "r2_wal_gate_a_${UUID.randomUUID().toString().take(8)}.db"
        val dbNameB = "r2_wal_gate_b_${UUID.randomUUID().toString().take(8)}.db"

        val (holderA, storeA) = seedFileBackedStore(dbNameA, "متجر أصلي سليم", "1111")
        val (holderB, storeB) = seedFileBackedStore(dbNameB, "متجر نسخة الاستعادة", "2222")

        val backupRepoB = BackupRepositoryImpl(context, holderB)
        val snapshotResult = backupRepoB.buildBackupPayload(storeB.first, storeB.second)
        assertTrue(snapshotResult is AppResult.Success)
        val parsed = BackupSerializer.deserializeAndVerify((snapshotResult as AppResult.Success).data.jsonContent)
        assertTrue(parsed is AppResult.Success)
        val snapshotData = (parsed as AppResult.Success).data
        holderB.closeForShutdown()

        // Track journal states written during restore and force busy=1 on the post-STAGE_VERIFIED checkpoint
        val observedStates = mutableListOf<RecoveryJournalState>()
        val liveDbFileA = context.getDatabasePath(dbNameA)
        val busyOps = object : StagedAtomicRestoreEngine.RestoreFileOps by StagedAtomicRestoreEngine.DefaultRestoreFileOps {
            override fun checkpointWalTruncate(db: SupportSQLiteDatabase): StagedAtomicRestoreEngine.WalCheckpointResult {
                val currentState = RecoveryJournalManager.readJournalOrNull(liveDbFileA)?.state
                if (currentState != null) {
                    observedStates.add(currentState)
                }
                if (currentState == RecoveryJournalState.STAGE_VERIFIED) {
                    return StagedAtomicRestoreEngine.WalCheckpointResult(
                        busy = 1,
                        logFrames = 5,
                        checkpointedFrames = 2
                    )
                }
                return StagedAtomicRestoreEngine.DefaultRestoreFileOps.checkpointWalTruncate(db)
            }
        }

        val restoreRecord = BackupRecordEntity(
            backupId = "BKP-WAL-TEST",
            storeId = snapshotData.store.storeId,
            fileName = "wal_test.json",
            operationType = BackupOperationType.RESTORED_FILE.name,
            schemaVersion = DatabaseMigrations.CURRENT_VERSION,
            recordCount = 10,
            sizeBytes = 1024L,
            checksumSha256 = "sha_wal_test",
            createdByUserId = storeB.second.userId,
            createdByName = storeB.second.fullName,
            createdAt = System.currentTimeMillis()
        )

        val res = StagedAtomicRestoreEngine.executeWithOps(
            context = context,
            databaseHolder = holderA,
            snapshot = snapshotData,
            restoreRecord = restoreRecord,
            fileOps = busyOps
        )
        assertTrue("Restore MUST fail when post-STAGE_VERIFIED WAL checkpoint is busy", res is AppResult.Error)
        assertTrue("Post-STAGE_VERIFIED state must have been reached before checkpoint abort", RecoveryJournalState.STAGE_VERIFIED in observedStates)
        assertFalse("RESTORE_COMMITTED must NEVER have been written", RecoveryJournalState.RESTORE_COMMITTED in observedStates)
        assertNull("Journal must be cleared after clean rollback", RecoveryJournalManager.readJournalOrNull(liveDbFileA))

        // Original Store A remains intact and active!
        assertFalse(holderA.isRecoveryUnverified.value)
        val activeAfterRollback = StoreRepositoryImpl(holderA).getActiveStore()
        assertNotNull(activeAfterRollback)
        assertEquals(storeA.first, activeAfterRollback!!.storeId)
        assertEquals("متجر أصلي سليم", activeAfterRollback.name)
    }

    @Test
    fun b5_isolatedScratchVerification_replaysActiveWalWithoutMutatingSourceFilesOrLeavingScratch() = runBlocking {
        val dbName = "r2_scratch_wal_${UUID.randomUUID().toString().take(8)}.db"
        val (holder, storeAndOwner) = seedFileBackedStore(dbName, "متجر اختبار WAL المعزول", "3333")

        // Write fresh data in WAL mode WITHOUT closing/checkpointing so -wal has live frames
        val auditRepo = AuditLogRepositoryImpl(holder)
        auditRepo.recordLog(
            AuditLog(
                logId = "AUD-WAL-LIVE-1",
                storeId = storeAndOwner.first,
                actorUserId = storeAndOwner.second.userId,
                actorName = storeAndOwner.second.fullName,
                actorRole = UserRole.OWNER,
                action = AuditAction.SETTINGS_UPDATED,
                entityType = AuditEntityType.SETTINGS,
                entityId = storeAndOwner.first,
                summary = "تحديث متزامن للتحقق من عدم تعديل WAL المصدر",
                financialAmount = null,
                timestamp = System.currentTimeMillis()
            )
        )

        val liveDbFile = context.getDatabasePath(dbName)
        val liveWalFile = File("${liveDbFile.path}-wal")
        assertTrue("Active WAL file must exist and be non-empty", liveWalFile.exists() && liveWalFile.length() > 0L)

        val dbShaBefore = sha256File(liveDbFile)
        val walShaBefore = sha256File(liveWalFile)

        val verifyRes = RecoveryJournalManager.verifyStandaloneSqliteDatabaseFile(
            dbFile = liveDbFile,
            requireAllTriggers = true,
            includeLiveWal = true
        )
        assertTrue("Isolated scratch verification with live WAL must succeed: ${verifyRes.failureReason}", verifyRes.isValid)

        val dbShaAfter = sha256File(liveDbFile)
        val walShaAfter = sha256File(liveWalFile)
        assertEquals("Source liveDbFile SHA-256 MUST remain 100% unchanged", dbShaBefore, dbShaAfter)
        assertEquals("Source liveDbFile-wal SHA-256 MUST remain 100% unchanged", walShaBefore, walShaAfter)

        val leftoverScratch = liveDbFile.parentFile?.listFiles()
            ?.filter { it.name.startsWith(".verify_scratch_") }
            .orEmpty()
        assertTrue("Zero scratch files may remain after verification: $leftoverScratch", leftoverScratch.isEmpty())
    }

    @Test
    fun b5_zeroByteOrphanRollbackFile_detectedAndRejectedAsRestoreCandidate() = runBlocking {
        val dbName = "r2_zero_rollback_${UUID.randomUUID().toString().take(8)}.db"
        val (holder, _) = seedFileBackedStore(dbName, "متجر تراجع صفري", "4444")
        val liveDbFile = context.getDatabasePath(dbName)
        holder.closeForShutdown()

        // Simulate interrupted restore where liveDbFile was removed and only a 0-byte orphan rollback remains
        StagedAtomicRestoreEngine.DefaultRestoreFileOps.deleteSqliteFamily(liveDbFile)
        val zeroRollback = File(liveDbFile.parentFile!!, "$dbName.rollback_zero_orphan")
        zeroRollback.writeBytes(ByteArray(0))
        assertEquals(0L, zeroRollback.length())

        val detected = RecoveryJournalManager.findRollbackFilesFor(liveDbFile, includeZeroByte = true)
        assertTrue("0-byte orphan rollback MUST be detected", detected.any { it.name == zeroRollback.name })
        assertTrue(
            "0-byte orphan rollback must be excluded when includeZeroByte=false",
            RecoveryJournalManager.findRollbackFilesFor(liveDbFile, includeZeroByte = false).isEmpty()
        )

        val assessment = RecoveryJournalManager.inspectStartupRecoveryState(liveDbFile)
        assertTrue("0-byte orphan rollback with missing live DB must flag recovery unverified (never silently create empty DB)", assessment.isRecoveryUnverified)
        assertFalse("0-byte orphan rollback must NOT be valid for restore", assessment.rollbackIntegrityValid)
        assertNull(assessment.verifiedRollbackFile)
    }

    // =========================================================================
    // B6 & B7: Atomic Room+OOB, Post-Restore OOB Failure, Emergency Store Cleanup & Rollback Metadata
    // =========================================================================

    @Test
    fun b6_storeInitAndOwnerCreate_rollBackRoomTransactionWhenOobWriteFails() = runBlocking {
        val dbName = "r2_oob_atomic_${UUID.randomUUID().toString().take(8)}.db"
        val holder = DatabaseHolder(
            context = context,
            initialDatabase = openFileBackedWalDb(dbName),
            reopenFactory = { _, name -> openFileBackedWalDb(name) },
            configuredDatabaseName = dbName
        ).also { holdersToClose.add(it) }

        val storeRepo = StoreRepositoryImpl(holder)
        val userRepo = UserRepositoryImpl(holder)
        val initUseCase = InitializeStoreUseCase(storeRepo)

        // 1. Store init fails when Keystore key creation fails -> Room rolls back completely!
        cryptoProvider.failOnKeyCreate = true
        val failedInit = initUseCase(
            StoreInitializationRequest(
                storeName = "متجر فشل OOB",
                commercialRegistration = "",
                taxNumber = "",
                phone = "777",
                address = "صنعاء",
                currency = Currency.YER_NEW,
                enabledSecondaryCurrencies = emptySet(),
                exchangeRateInputs = emptyMap(),
                openingCapitalInput = "10000",
                defaultTaxRateInput = "0",
                ownerFullName = "مالك فاشل",
                ownerUsername = "fail_owner",
                ownerPin = "1234"
            )
        )
        cryptoProvider.failOnKeyCreate = false
        assertTrue("Store init must fail when OOB write fails", failedInit is AppResult.Error)
        assertNull("Store MUST NOT be persisted when OOB sync fails", storeRepo.getActiveStore())

        // 2. Now initialize cleanly, then fail Keystore on creating a second OWNER -> second owner rolled back!
        val okInit = initUseCase(
            StoreInitializationRequest(
                storeName = "متجر سليم",
                commercialRegistration = "",
                taxNumber = "",
                phone = "777",
                address = "صنعاء",
                currency = Currency.YER_NEW,
                enabledSecondaryCurrencies = emptySet(),
                exchangeRateInputs = emptyMap(),
                openingCapitalInput = "10000",
                defaultTaxRateInput = "0",
                ownerFullName = "مالك أول",
                ownerUsername = "ok_owner",
                ownerPin = "1234"
            )
        )
        assertTrue(okInit is AppResult.Success)
        val storeId = (okInit as AppResult.Success).data.storeId

        val secondOwner = buildOwnerAccount(storeId, "USR-OWN-FAIL-2", "owner_second", "5678")
        cryptoProvider.failOnKeyCreate = true
        val createOwnerRes = userRepo.createUser(secondOwner)
        cryptoProvider.failOnKeyCreate = false
        assertTrue("Second owner creation must fail when OOB sync fails", createOwnerRes is AppResult.Error)
        assertNull("Second owner MUST NOT be persisted in Room after OOB failure", userRepo.getUserById(secondOwner.userId))
    }

    @Test
    fun b7_postRestoreOobReconcileFailure_surfacesCompromisedHealthAndAuditWarningWithoutRollingBackDb() = runBlocking {
        val dbNameA = "r2_post_restore_a_${UUID.randomUUID().toString().take(8)}.db"
        val dbNameB = "r2_post_restore_b_${UUID.randomUUID().toString().take(8)}.db"

        val (holderA, _) = seedFileBackedStore(dbNameA, "متجر قبل الاستعادة", "1111")
        val (holderB, storeB) = seedFileBackedStore(dbNameB, "متجر بعد الاستعادة", "2222")

        val backupRepoB = BackupRepositoryImpl(context, holderB)
        val exported = backupRepoB.buildBackupPayload(storeB.first, storeB.second)
        assertTrue(exported is AppResult.Success)
        val parsed = BackupSerializer.deserializeAndVerify((exported as AppResult.Success).data.jsonContent)
        assertTrue(parsed is AppResult.Success)
        val snapshot = (parsed as AppResult.Success).data
        holderB.closeForShutdown()

        // Force OOB reconcile failure during post-restore sync
        cryptoProvider.failOnKeyCreate = true
        val restoreRecord = BackupRecordEntity(
            backupId = "BKP-OOB-WARN",
            storeId = snapshot.store.storeId,
            fileName = "oob_warn.json",
            operationType = BackupOperationType.RESTORED_FILE.name,
            schemaVersion = DatabaseMigrations.CURRENT_VERSION,
            recordCount = 10,
            sizeBytes = 2048L,
            checksumSha256 = "sha_oob_warn",
            createdByUserId = storeB.second.userId,
            createdByName = storeB.second.fullName,
            createdAt = System.currentTimeMillis()
        )
        val res = StagedAtomicRestoreEngine.execute(context, holderA, snapshot, restoreRecord)
        cryptoProvider.failOnKeyCreate = false

        // DB restore MUST succeed without rollback, health MUST surface COMPROMISED, and AuditLog MUST record warning
        assertTrue("DB restore must succeed despite OOB reconcile failure: $res", res is AppResult.Success)
        assertEquals("متجر بعد الاستعادة", StoreRepositoryImpl(holderA).getActiveStore()?.name)
        assertEquals(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT, holderA.oobVerifierHealth.value)

        val logs = AuditLogRepositoryImpl(holderA).observeLogs(storeB.second, storeB.first).first()
        assertTrue(
            "Warning AuditLog must be inserted when OOB reconciliation fails after restore",
            logs.any { it.summary.contains("مخزن تفويض المالك الخارجي") }
        )
    }

    @Test
    fun b7_emergencyRecoveryRoot_clearsLocalViewModelStoreOnReadyAndPersistsAccurateRollbackMetadata() = runBlocking {
        val app = context.applicationContext as SmartGroceryApplication
        val liveDbName = SmartGroceryDatabase.DATABASE_NAME
        val liveDbFile = context.getDatabasePath(liveDbName)
        val ownerPin = "7531"

        val (seedHolder, storeAndOwner) = seedFileBackedStore(liveDbName, "متجر تنظيف الطوارئ", ownerPin)
        val (storeId, _) = storeAndOwner
        seedHolder.closeForShutdown()

        // Prepare valid rollback artifact and compute exact pre-restore size & SHA-256
        val rollbackFile = File(liveDbFile.parentFile!!, "$liveDbName.rollback_meta_verify")
        liveDbFile.copyTo(rollbackFile, overwrite = true)
        val expectedRollbackSize = rollbackFile.length()
        val expectedRollbackSha = sha256File(rollbackFile)
        assertTrue(expectedRollbackSize > 0L)

        // Corrupt live DB and write ORIGINAL_SECURED journal
        liveDbFile.writeBytes("CORRUPT_LIVE_BEFORE_EMERGENCY_ROLLBACK".toByteArray())
        RecoveryJournalManager.writeAndVerifyJournal(
            liveDbFile = liveDbFile,
            state = RecoveryJournalState.ORIGINAL_SECURED,
            rollbackFile = rollbackFile,
            computeSha256 = true,
            storeId = storeId,
            notes = "Rollback metadata verify test"
        )

        val testDispatcher = StandardTestDispatcher()
        val coldContainer = AppContainer(
            context = context,
            databaseOverride = null,
            databaseReopenFactory = { _, name -> openFileBackedWalDb(name) },
            startupDispatcher = testDispatcher
        ).also { containersToClose.add(it) }
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(StartupVerificationState.RECOVERY_UNVERIFIED, coldContainer.startupState.value)

        val recoveryStoreCleared = AtomicBoolean(false)
        onEmergencyRecoveryStoreClearedForTests = { recoveryStoreCleared.set(true) }

        app.replaceContainerForTests(coldContainer)
        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("emergency_recovery_only_root").assertIsDisplayed()
            composeRule.waitUntil(timeoutMillis = 10_000L) {
                composeRule.onAllNodesWithTag("emergency_restore_rollback_button").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("emergency_owner_pin_input").performTextInput(ownerPin)
            composeRule.onNodeWithTag("emergency_restore_rollback_button").performClick()

            composeRule.waitUntil(timeoutMillis = 10_000L) {
                coldContainer.startupState.value == StartupVerificationState.READY
            }
            composeRule.waitForIdle()

            assertTrue(
                "EmergencyRecoveryOnlyRoot local ViewModelStore MUST be cleared upon leaving recovery mode",
                recoveryStoreCleared.get()
            )
        }

        // Verify BackupRecord persisted for rollback restore has exact non-zero sizeBytes & pre-restore SHA-256
        val records = withTimeout(5_000L) {
            coldContainer.backupRepository.observeBackupHistory(storeId).first { list ->
                list.any { it.operationType == BackupOperationType.RESTORED_FILE }
            }
        }
        val rollbackRecord = records.firstOrNull { it.operationType == BackupOperationType.RESTORED_FILE }
        assertNotNull("Rollback restore BackupRecord must be recorded", rollbackRecord)
        assertEquals("sizeBytes must equal pre-restore rollback file size", expectedRollbackSize, rollbackRecord!!.sizeBytes)
        assertEquals("checksumSha256 must equal pre-restore rollback file SHA-256", expectedRollbackSha, rollbackRecord.checksumSha256)
    }

    // =========================================================================
    // Section 5: CAS PIN Hash Upgrade + PBKDF2 Iteration DoS Bounds
    // =========================================================================

    @Test
    fun sec5_legacySha256Pin_upgradesAtomicallyViaCasOnlyOnVerifiedPin_andEnforcesPbkdf2Bounds() = runBlocking {
        // 1. PBKDF2 DoS upper bound & malformed legacy hash rejection
        val salt = PinHasher.generateSaltHex()
        val hugeIterHash = "pbkdf2_sha256$${PinHasher.MAX_PBKDF2_ITERATIONS + 1}$" + "a".repeat(64)
        assertFalse("Iterations > 1,000,000 must be rejected", PinHasher.isStrongPbkdf2Hash(hugeIterHash))
        assertFalse("verifyPin must reject iterations > 1,000,000", PinHasher.verifyPin("1234", salt, hugeIterHash))
        assertFalse("Malformed short legacy hash must be rejected", PinHasher.verifyPin("1234", salt, "not_a_valid_64_hex_hash"))

        // 2. Seed store + legacy SHA-256 cashier & owner
        val dbName = "r2_pin_cas_${UUID.randomUUID().toString().take(8)}.db"
        val ownerPin = "2468"
        val cashierPin = "1357"
        val (holder, storeAndOwner) = seedFileBackedStore(dbName, "متجر ترقية PIN", ownerPin)
        val (storeId, owner) = storeAndOwner

        val userRepo = UserRepositoryImpl(holder)
        val settingsRepo = SettingsRepositoryImpl(holder)
        val auditRepo = AuditLogRepositoryImpl(holder)
        val manageUsers = ManageUsersUseCase(userRepo, settingsRepo, auditRepo)

        val legacyCashierSalt = PinHasher.generateSaltHex()
        val legacyCashierHash = PinHasher.legacySha256PinHash(cashierPin, legacyCashierSalt)
        assertTrue(PinHasher.needsPbkdf2Upgrade(legacyCashierHash))

        val cashier = UserAccount(
            userId = "USR-LEGACY-CSH",
            storeId = storeId,
            fullName = "كاشير بصمة قديمة",
            username = "legacy_cashier",
            role = UserRole.CASHIER,
            pinHash = legacyCashierHash,
            pinSalt = legacyCashierSalt,
            isActive = true,
            isCurrentSession = false,
            createdAt = System.currentTimeMillis(),
            lastLoginAt = null
        )
        assertTrue(userRepo.createUser(cashier) is AppResult.Success)

        // Wrong PIN -> ZERO upgrade
        val wrongPinRes = manageUsers.switchActiveUser(storeId, owner, cashier.userId, "9999")
        assertTrue(wrongPinRes is AppResult.Error)
        val afterWrong = userRepo.getUserById(cashier.userId)!!
        assertEquals(legacyCashierHash, afterWrong.pinHash)
        assertEquals(legacyCashierSalt, afterWrong.pinSalt)

        // requirePinOnUserSwitch = false -> ZERO upgrade!
        val currentSettings = settingsRepo.getSettings(storeId)!!
        assertTrue(settingsRepo.saveSettings(currentSettings.copy(requirePinOnUserSwitch = false)) is AppResult.Success)
        val noPinSwitch = manageUsers.switchActiveUser(storeId, owner, cashier.userId, "")
        assertTrue(noPinSwitch is AppResult.Success)
        val afterNoPin = userRepo.getUserById(cashier.userId)!!
        assertEquals("Legacy hash MUST NOT upgrade when requirePinOnUserSwitch == false", legacyCashierHash, afterNoPin.pinHash)
        assertEquals(legacyCashierSalt, afterNoPin.pinSalt)

        // Re-enable requirePinOnUserSwitch = true, switch back to owner, then switch to cashier with valid PIN -> upgrades atomically via CAS!
        assertTrue(settingsRepo.saveSettings(currentSettings.copy(requirePinOnUserSwitch = true)) is AppResult.Success)
        assertTrue(manageUsers.switchActiveUser(storeId, afterNoPin, owner.userId, ownerPin) is AppResult.Success)

        val verifiedSwitch = manageUsers.switchActiveUser(storeId, owner, cashier.userId, cashierPin)
        assertTrue("Verified PIN switch must succeed: $verifiedSwitch", verifiedSwitch is AppResult.Success)
        val upgradedCashier = userRepo.getUserById(cashier.userId)!!
        assertTrue("Cashier PIN hash must now be strong PBKDF2", PinHasher.isStrongPbkdf2Hash(upgradedCashier.pinHash))
        assertNotEquals("Salt must be regenerated on PBKDF2 upgrade", legacyCashierSalt, upgradedCashier.pinSalt)
        assertTrue(PinHasher.verifyPin(cashierPin, upgradedCashier.pinSalt, upgradedCashier.pinHash))

        // Verify OWNER CAS upgrade also syncs OOB verifier store
        val legacyOwnerSalt = PinHasher.generateSaltHex()
        val legacyOwnerHash = PinHasher.legacySha256PinHash(ownerPin, legacyOwnerSalt)
        holder.withDbOperation { db ->
            db.userDao().upgradePinHashIfMatches(
                userId = owner.userId,
                storeId = storeId,
                expectedOldPinHash = owner.pinHash,
                expectedOldPinSalt = owner.pinSalt,
                newPinHash = legacyOwnerHash,
                newPinSalt = legacyOwnerSalt
            )
        }
        val ownerSwitchRes = manageUsers.switchActiveUser(storeId, upgradedCashier, owner.userId, ownerPin)
        assertTrue("Verified OWNER switch must succeed and upgrade: $ownerSwitchRes", ownerSwitchRes is AppResult.Success)
        val upgradedOwner = userRepo.getUserById(owner.userId)!!
        assertTrue("Owner PIN hash must now be strong PBKDF2", PinHasher.isStrongPbkdf2Hash(upgradedOwner.pinHash))
        assertNotEquals(legacyOwnerSalt, upgradedOwner.pinSalt)
        val oobVerify = OwnerRecoveryVerifierStore.verifyOwnerPinDetailed(context = context, rawPin = ownerPin, storeId = storeId)
        assertTrue("OOB store must verify upgraded OWNER PBKDF2 hash", oobVerify is OwnerPinVerificationResult.Verified)
        assertTrue(
            "OOB stored credential must be strong PBKDF2",
            PinHasher.isStrongPbkdf2Hash((oobVerify as OwnerPinVerificationResult.Verified).credential.pinHash)
        )
    }
}
