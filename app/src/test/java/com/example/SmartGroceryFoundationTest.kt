package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.money.Money
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.backup.BackupSerializer
import com.example.data.local.database.SmartGroceryDatabase
import com.example.di.AppContainer
import com.example.domain.model.AppThemeMode
import com.example.domain.model.Currency
import com.example.domain.model.Permission
import com.example.domain.model.UserRole
import com.example.domain.usecase.CreateUserRequest
import com.example.domain.usecase.StoreInitializationRequest
import com.example.domain.usecase.UpdateStoreAndSettingsRequest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SmartGroceryFoundationTest {

    private lateinit var context: Context
    private lateinit var database: SmartGroceryDatabase
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()
        container = AppContainer(context = context, databaseOverride = database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun money_usesExactBigDecimalArithmetic_withoutFloatingPointDrift() {
        val a = Money.of("0.10")
        val b = Money.of("0.20")
        assertEquals("0.30", (a + b).toStorageString())

        val arabicInput = Money.parseOrNull("١٢٥٠٠٫٧٥")
        assertNotNull(arabicInput)
        assertEquals("12500.75", arabicInput!!.toStorageString())

        val vat = Money.of("1000.00").percentage(BigDecimal("15"))
        assertEquals("150.00", vat.toStorageString())
    }

    @Test
    fun storeInitialization_persistsStoreOwnerSettingsAndAuditAtomically() = runTest {
        assertFalse(container.storeRepository.hasConfiguredStore())

        val initRes = container.initializeStoreUseCase(
            StoreInitializationRequest(
                storeName = "بقالة الأمانة",
                commercialRegistration = "CR-1020",
                taxNumber = "TAX-5500",
                phone = "777123456",
                address = "صنعاء - شارع حدة",
                currency = Currency.YER_NEW,
                openingCapitalInput = "250000.50",
                defaultTaxRateInput = "5.00",
                ownerFullName = "خالد المنصور",
                ownerUsername = "khaled",
                ownerPin = "1234"
            )
        )

        assertTrue(initRes is AppResult.Success)
        val store = (initRes as AppResult.Success).data
        assertTrue(container.storeRepository.hasConfiguredStore())
        assertEquals("250000.50", store.openingCapital.toStorageString())

        val activeUser = container.userRepository.getActiveUser(store.storeId)
        assertNotNull(activeUser)
        assertEquals(UserRole.OWNER, activeUser!!.role)
        assertTrue(activeUser.hasPermission(Permission.MANAGE_USERS))

        val settings = container.settingsRepository.getSettings(store.storeId)
        assertNotNull(settings)
        assertEquals(AppThemeMode.LIGHT, settings!!.themeMode)

        val logs = container.auditLogRepository.observeRecentLogs(activeUser, store.storeId, 5).first()
        assertEquals(1, logs.size)
        assertEquals("250000.50", logs.first().financialAmount?.toStorageString())
    }

    @Test
    fun rbacAndSessionSwitch_enforcesPermissionsAndPinVerification() = runTest {
        val store = (container.initializeStoreUseCase(
            StoreInitializationRequest(
                storeName = "تموينات النور",
                commercialRegistration = "",
                taxNumber = "",
                phone = "",
                address = "",
                currency = Currency.SAR,
                openingCapitalInput = "10000",
                defaultTaxRateInput = "15",
                ownerFullName = "علي الحربي",
                ownerUsername = "owner",
                ownerPin = "4321"
            )
        ) as AppResult.Success).data

        val owner = container.userRepository.getActiveUser(store.storeId)!!

        // المالك يضيف كاشير
        val cashierRes = container.manageUsersUseCase.createUser(
            storeId = store.storeId,
            actor = owner,
            request = CreateUserRequest(
                fullName = "سعيد الكاشير",
                username = "saeed",
                role = UserRole.CASHIER,
                pin = "9988"
            )
        )
        assertTrue(cashierRes is AppResult.Success)
        val cashier = (cashierRes as AppResult.Success).data

        // محاولة التبديل برمز خاطئ تفشل
        val wrongPin = container.manageUsersUseCase.switchActiveUser(store.storeId, owner, cashier.userId, "0000")
        assertTrue(wrongPin is AppResult.Error)
        assertEquals(AppErrorCode.AUTHENTICATION_FAILED, (wrongPin as AppResult.Error).code)

        // التبديل بالرمز الصحيح ينجح
        val switched = container.manageUsersUseCase.switchActiveUser(store.storeId, owner, cashier.userId, "9988")
        assertTrue(switched is AppResult.Success)
        val activeNow = container.userRepository.getActiveUser(store.storeId)!!
        assertEquals(cashier.userId, activeNow.userId)

        // الكاشير ممنوع من تعديل إعدادات المتجر
        val deniedSettings = container.updateStoreAndSettingsUseCase(
            existingStore = store,
            actor = activeNow,
            request = UpdateStoreAndSettingsRequest(
                storeName = "اسم جديد",
                commercialRegistration = "",
                taxNumber = "",
                phone = "",
                address = "",
                currency = Currency.SAR,
                openingCapitalInput = "10000",
                defaultTaxRateInput = "15",
                themeMode = AppThemeMode.DARK,
                backupReminderDays = 7,
                requirePinOnUserSwitch = true,
                receiptFooterNote = "",
                lowStockAlertThreshold = 5
            )
        )
        assertTrue(deniedSettings is AppResult.Error)
        assertEquals(AppErrorCode.PERMISSION_DENIED, (deniedSettings as AppResult.Error).code)
    }

    @Test
    fun backupAndRestore_preservesExactBigDecimalAndDetectsTampering() = runTest {
        val store = (container.initializeStoreUseCase(
            StoreInitializationRequest(
                storeName = "سوبرماركت الفجر",
                commercialRegistration = "9911",
                taxNumber = "",
                phone = "0500000000",
                address = "الرياض",
                currency = Currency.SAR,
                openingCapitalInput = "987654.32",
                defaultTaxRateInput = "15.00",
                ownerFullName = "فهد العتيبي",
                ownerUsername = "fahad",
                ownerPin = "1122"
            )
        ) as AppResult.Success).data

        val owner = container.userRepository.getActiveUser(store.storeId)!!

        // إنشاء النسخة الاحتياطية
        val payloadRes = container.backupRestoreUseCase.prepareExportPayload(store.storeId, owner)
        assertTrue(payloadRes is AppResult.Success)
        val payload = (payloadRes as AppResult.Success).data

        // التلاعب بملف النسخة يجب أن يُرفض عبر SHA-256
        val tampered = payload.jsonContent.replace("سوبرماركت الفجر", "اسم مزور")
        val tamperedCheck = BackupSerializer.deserializeAndVerify(tampered)
        assertTrue(tamperedCheck is AppResult.Error)
        assertEquals(AppErrorCode.BACKUP_INTEGRITY_ERROR, (tamperedCheck as AppResult.Error).code)

        // تعديل الاسم ثم الاستعادة من النسخة الأصلية يعيد الاسم والمبلغ بدقة
        val updateRes = container.updateStoreAndSettingsUseCase(
            existingStore = store,
            actor = owner,
            request = UpdateStoreAndSettingsRequest(
                storeName = "اسم مؤقت",
                commercialRegistration = "9911",
                taxNumber = "",
                phone = "0500000000",
                address = "الرياض",
                currency = Currency.SAR,
                openingCapitalInput = "100.00",
                defaultTaxRateInput = "15.00",
                themeMode = AppThemeMode.DARK,
                backupReminderDays = 7,
                requirePinOnUserSwitch = true,
                receiptFooterNote = "تذييل",
                lowStockAlertThreshold = 5
            )
        )
        assertTrue(updateRes is AppResult.Success)
        assertEquals("اسم مؤقت", container.storeRepository.getActiveStore()?.name)

        val restoreRes = container.backupRestoreUseCase.restoreFromJson(
            storeId = store.storeId,
            jsonContent = payload.jsonContent,
            sourceFileName = payload.suggestedFileName,
            actor = owner
        )
        assertTrue(restoreRes is AppResult.Success)

        val restoredStore = container.storeRepository.getActiveStore()
        assertNotNull(restoredStore)
        assertEquals("سوبرماركت الفجر", restoredStore!!.name)
        assertEquals("987654.32", restoredStore.openingCapital.toStorageString())
    }

    @Test
    fun failedInMemoryRestoreVerification_rollsBackAtomically_andPreservesOriginalDatabaseState() = runTest {
        val isolatedDb = Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()
        val isolatedContainer = AppContainer(context = context, databaseOverride = isolatedDb)

        try {
            // التحقق أولاً من وجود جميع مشغّلات الحماية الستة عشر فعلياً في قاعدة الذاكرة
            val initialTriggers = mutableSetOf<String>()
            isolatedDb.openHelper.writableDatabase
                .query("SELECT name FROM sqlite_master WHERE type = 'trigger'")
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        initialTriggers.add(cursor.getString(0))
                    }
                }
            assertEquals(16, initialTriggers.size)

            // 1. تأسيس متجر وتصدير نسخة احتياطية سليمة
            val store = (isolatedContainer.initializeStoreUseCase(
                StoreInitializationRequest(
                    storeName = "المتجر الأصلي في النسخة",
                    commercialRegistration = "CR-100",
                    taxNumber = "TX-100",
                    phone = "0511111111",
                    address = "الرياض",
                    currency = Currency.SAR,
                    openingCapitalInput = "500000.00",
                    defaultTaxRateInput = "15.00",
                    ownerFullName = "فهد المالك",
                    ownerUsername = "owner_atomic",
                    ownerPin = "1234"
                )
            ) as AppResult.Success).data
            val owner = isolatedContainer.userRepository.getActiveUser(store.storeId)!!

            val payloadRes = isolatedContainer.backupRestoreUseCase.prepareExportPayload(store.storeId, owner)
            assertTrue(payloadRes is AppResult.Success)
            val payload = (payloadRes as AppResult.Success).data

            // 2. تعديل القاعدة إلى حالة أصلية معروفة ومميزة وإضافة مستخدم إضافي قبل محاولة الاستعادة
            val updateRes = isolatedContainer.updateStoreAndSettingsUseCase(
                existingStore = store,
                actor = owner,
                request = UpdateStoreAndSettingsRequest(
                    storeName = "المتجر الحالي المحمي قبل الاستعادة",
                    commercialRegistration = "CR-999",
                    taxNumber = "TX-999",
                    phone = "0599999999",
                    address = "جدة",
                    currency = Currency.SAR,
                    openingCapitalInput = "777777.77",
                    defaultTaxRateInput = "5.00",
                    themeMode = AppThemeMode.DARK,
                    backupReminderDays = 14,
                    requirePinOnUserSwitch = true,
                    receiptFooterNote = "تذييل أصلي يجب بقاؤه",
                    lowStockAlertThreshold = 42
                )
            )
            assertTrue(updateRes is AppResult.Success)

            val cashierRes = isolatedContainer.manageUsersUseCase.createUser(
                storeId = store.storeId,
                actor = owner,
                request = CreateUserRequest(
                    fullName = "سالم الكاشير الحالي",
                    username = "salem_current",
                    role = UserRole.CASHIER,
                    pin = "5678"
                )
            )
            assertTrue(cashierRes is AppResult.Success)

            val auditCountBefore = isolatedDb.auditLogDao().getAllLogsForStore(store.storeId).size
            val backupRecordsBefore = isolatedDb.backupRecordDao().getAllBackupsForStore(store.storeId).size
            assertEquals(0, backupRecordsBefore)

            // 3. إسقاط أحد مشغّلات الحماية عمداً لإفشال verifySqliteIntegrityAndTriggers داخل معاملة الاستعادة
            isolatedDb.openHelper.writableDatabase.execSQL("DROP TRIGGER trg_sb_validate_update")

            val failedRestoreRes = isolatedContainer.backupRestoreUseCase.restoreFromJson(
                storeId = store.storeId,
                jsonContent = payload.jsonContent,
                sourceFileName = payload.suggestedFileName,
                actor = owner
            )

            // 4. التحقق من إرجاع AppResult.Error بسبب نقص المشغّل
            assertTrue(failedRestoreRes is AppResult.Error)
            val error = failedRestoreRes as AppResult.Error
            assertEquals(AppErrorCode.BACKUP_INTEGRITY_ERROR, error.code)
            assertTrue(error.message.contains("trg_sb_validate_update"))

            // 5. التحقق الفعلي من بقاء جميع البيانات الأصلية سليمة (ROLLBACK كامل) دون أي بيانات جزئية من الاستعادة الفاشلة
            val preservedStore = isolatedContainer.storeRepository.getActiveStore()
            assertNotNull(preservedStore)
            assertEquals("المتجر الحالي المحمي قبل الاستعادة", preservedStore!!.name)
            assertEquals("CR-999", preservedStore.commercialRegistration)
            assertEquals("777777.77", preservedStore.openingCapital.toStorageString())

            val preservedSettings = isolatedContainer.settingsRepository.getSettings(store.storeId)
            assertNotNull(preservedSettings)
            assertEquals(AppThemeMode.DARK, preservedSettings!!.themeMode)
            assertEquals("تذييل أصلي يجب بقاؤه", preservedSettings.receiptFooterNote)
            assertEquals(42, preservedSettings.lowStockAlertThreshold)

            val preservedUsers = isolatedDb.userDao().getUsersByStore(store.storeId)
            assertEquals(2, preservedUsers.size)
            assertTrue(preservedUsers.any { it.username == "salem_current" })

            // التحقق من عدم تسرب سجل الاستعادة الفاشلة (restoreRecord) أو سجل تدقيق BACKUP_RESTORED
            val backupRecordsAfter = isolatedDb.backupRecordDao().getAllBackupsForStore(store.storeId)
            assertEquals(0, backupRecordsAfter.size)

            val auditLogsAfter = isolatedDb.auditLogDao().getAllLogsForStore(store.storeId)
            assertEquals(auditCountBefore, auditLogsAfter.size)
            assertFalse(auditLogsAfter.any { it.action == "BACKUP_RESTORED" })
        } finally {
            isolatedDb.close()
        }
    }
}
