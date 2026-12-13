package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.result.AppErrorCode
import com.example.core.result.AppResult
import com.example.data.local.database.DatabaseHolder
import com.example.data.local.database.DatabaseMigrations
import com.example.data.local.database.SmartGroceryDatabase
import com.example.data.repository.CatalogRepositoryImpl
import com.example.di.AppContainer
import com.example.domain.model.AuditAction
import com.example.domain.model.AuditEntityType
import com.example.domain.model.Currency
import com.example.domain.model.Permission
import com.example.domain.model.PostStockMovementRequest
import com.example.domain.model.Product
import com.example.domain.model.ProductBarcode
import com.example.domain.model.ProductCategory
import com.example.domain.model.ProductUnitConversion
import com.example.domain.model.StockMovementLineInput
import com.example.domain.model.StockMovementType
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.UserAccount
import com.example.domain.model.UserRole
import com.example.domain.repository.AddBarcodeRequest
import com.example.domain.repository.AddUnitConversionRequest
import com.example.domain.repository.AdditionalUnitConversionInput
import com.example.domain.repository.BarcodeInput
import com.example.domain.repository.CatalogRepository
import com.example.domain.repository.CatalogSessionScopeKey
import com.example.domain.repository.CreateCategoryRequest
import com.example.domain.repository.CreateProductRequest
import com.example.domain.repository.CreateUnitRequest
import com.example.domain.repository.ProductCatalogLockInfo
import com.example.domain.repository.UpdateCategoryRequest
import com.example.domain.repository.UpdateProductRequest
import com.example.domain.repository.UpdateUnitConversionRequest
import com.example.domain.repository.UpdateUnitRequest
import com.example.domain.usecase.CreateUserRequest
import com.example.domain.usecase.ManageCatalogUseCase
import com.example.domain.usecase.StoreInitializationRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

/**
 * حزمة اختبارات Phase 7.2-U7-A — إدارة دليل الأصناف والتصنيفات والوحدات والتحويلات والباركود
 * فوق Schema v3 دون تعديل InventoryRepositoryImpl أو أي ملف Zero-Touch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase72U7ACatalogFoundationTest {

    private fun createInMemoryV3Database(context: Context): SmartGroceryDatabase =
        Room.inMemoryDatabaseBuilder(context, SmartGroceryDatabase::class.java)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()

    private fun createDiskV3Database(context: Context, dbName: String): SmartGroceryDatabase =
        Room.databaseBuilder(context, SmartGroceryDatabase::class.java, dbName)
            .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .addCallback(SmartGroceryDatabase.integrityCallback())
            .allowMainThreadQueries()
            .build()

    private suspend fun setupStore(
        container: AppContainer,
        storeName: String = "بقالة السند — اختبار U7-A",
        ownerUsername: String = "owner_u7a"
    ): Pair<String, UserAccount> {
        val initRes = container.initializeStoreUseCase(
            StoreInitializationRequest(
                storeName = storeName,
                commercialRegistration = "CR-U7A",
                taxNumber = "TX-U7A",
                phone = "777555111",
                address = "صنعاء",
                currency = Currency.YER_NEW,
                openingCapitalInput = "1000000.00",
                defaultTaxRateInput = "0.00",
                ownerFullName = "مالك الاختبار",
                ownerUsername = ownerUsername,
                ownerPin = "1234"
            )
        )
        assertTrue("Store init failed: $initRes", initRes is AppResult.Success)
        val storeId = (initRes as AppResult.Success).data.storeId
        val owner = container.userRepository.getActiveUser(storeId)!!
        return storeId to owner
    }

    private suspend fun createUser(
        container: AppContainer,
        storeId: String,
        owner: UserAccount,
        username: String,
        fullName: String,
        role: UserRole,
        pin: String = "4321"
    ): UserAccount {
        val res = container.manageUsersUseCase.createUser(
            storeId = storeId,
            actor = owner,
            request = CreateUserRequest(
                fullName = fullName,
                username = username,
                role = role,
                pin = pin
            )
        )
        assertTrue("Create user $role failed: $res", res is AppResult.Success)
        return (res as AppResult.Success).data
    }

    @Test
    fun catalogCrud_categoriesUnitsProductsConversionsBarcodes_andArchiveUnarchive_workEndToEnd() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val catalog = container.manageCatalogUseCase

            // 1. التصنيفات: إنشاء جذر وفرع ثم تعديلهما
            val rootCat = (catalog.createCategory(
                actor = owner,
                request = CreateCategoryRequest(storeId = storeId, name = "مشروبات", description = "قسم المشروبات", sortOrder = 1)
            ) as AppResult.Success).data

            val childCat = (catalog.createCategory(
                actor = owner,
                request = CreateCategoryRequest(
                    storeId = storeId,
                    name = "عصائر طبيعية",
                    parentCategoryId = rootCat.categoryId,
                    sortOrder = 2
                )
            ) as AppResult.Success).data

            val updatedChildCat = (catalog.updateCategory(
                actor = owner,
                request = UpdateCategoryRequest(
                    storeId = storeId,
                    categoryId = childCat.categoryId,
                    name = "عصائر ومشروبات باردة",
                    description = "محدث",
                    parentCategoryId = rootCat.categoryId,
                    sortOrder = 5,
                    isActive = true
                )
            ) as AppResult.Success).data
            assertEquals("عصائر ومشروبات باردة", updatedChildCat.name)
            assertEquals(5, updatedChildCat.sortOrder)

            // 2. وحدات القياس: إنشاء وتعديل ومنع التعطيل (قرار E5)
            val customUnit = (catalog.createUnit(
                actor = owner,
                request = CreateUnitRequest(storeId = storeId, code = "bkt", nameAr = "سطل", allowFractionalQty = false)
            ) as AppResult.Success).data
            assertEquals("BKT", customUnit.code)

            val updatedUnit = (catalog.updateUnit(
                actor = owner,
                request = UpdateUnitRequest(
                    storeId = storeId,
                    unitId = customUnit.unitId,
                    code = "BKT2",
                    nameAr = "سطل كبير",
                    allowFractionalQty = true,
                    isActive = true
                )
            ) as AppResult.Success).data
            assertEquals("BKT2", updatedUnit.code)
            assertEquals("سطل كبير", updatedUnit.nameAr)
            assertTrue(updatedUnit.allowFractionalQty)

            val disableUnitRes = catalog.updateUnit(
                actor = owner,
                request = UpdateUnitRequest(
                    storeId = storeId,
                    unitId = customUnit.unitId,
                    code = "BKT2",
                    nameAr = "سطل كبير",
                    allowFractionalQty = true,
                    isActive = false
                )
            )
            assertTrue(disableUnitRes is AppResult.Error && disableUnitRes.code == AppErrorCode.VALIDATION_ERROR)

            val units = (catalog.getUnits(owner, storeId) as AppResult.Success).data
            val pcs = units.first { it.code == "PCS" }
            val box = units.first { it.code == "CTN" }

            // 3. الأصناف: إنشاء + تعديل + مزامنة السعر + أرشفة + إلغاء أرشفة (بدون حذف فعلي)
            val createdProduct = (catalog.createProduct(
                actor = owner,
                request = CreateProductRequest(
                    storeId = storeId,
                    categoryId = updatedChildCat.categoryId,
                    sku = "juc-001",
                    name = "عصير مانجو 250مل",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("250.00"),
                    minStockLevel = BigDecimal("10"),
                    trackExpiry = true,
                    additionalConversions = listOf(
                        AdditionalUnitConversionInput(
                            unitId = box.unitId,
                            factorToBase = BigDecimal("24"),
                            salePrice = BigDecimal("5600.00")
                        )
                    ),
                    barcodes = listOf(
                        BarcodeInput(unitId = pcs.unitId, barcode = "628100000001", isPrimary = true)
                    )
                )
            ) as AppResult.Success).data
            assertEquals("JUC-001", createdProduct.sku)

            val updatedProduct = (catalog.updateProduct(
                actor = owner,
                request = UpdateProductRequest(
                    storeId = storeId,
                    productId = createdProduct.productId,
                    categoryId = rootCat.categoryId,
                    sku = "JUC-001",
                    name = "عصير مانجو طبيعي 250مل",
                    description = "عبوة زجاجية",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("275.50"),
                    taxRatePercent = BigDecimal("5.00"),
                    minStockLevel = BigDecimal("15"),
                    trackExpiry = true,
                    allowFractionalQty = false
                )
            ) as AppResult.Success).data
            assertEquals("عصير مانجو طبيعي 250مل", updatedProduct.name)
            assertEquals(0, BigDecimal("275.50").compareTo(updatedProduct.defaultSalePrice))

            // التحقق من مزامنة سعر الوحدة الأساسية
            val conversionsAfterProdUpdate = (catalog.getUnitConversions(owner, storeId, createdProduct.productId) as AppResult.Success).data
            val baseConv = conversionsAfterProdUpdate.first { it.isBaseUnit }
            assertEquals(0, BigDecimal("275.50").compareTo(baseConv.salePrice))

            // 4. التحويلات والباركود
            val addedConv = (catalog.addUnitConversion(
                actor = owner,
                request = AddUnitConversionRequest(
                    storeId = storeId,
                    productId = createdProduct.productId,
                    unitId = updatedUnit.unitId,
                    factorToBase = BigDecimal("48"),
                    salePrice = BigDecimal("10800.00")
                )
            ) as AppResult.Success).data

            val updatedAddedConv = (catalog.updateUnitConversion(
                actor = owner,
                request = UpdateUnitConversionRequest(
                    storeId = storeId,
                    productId = createdProduct.productId,
                    conversionId = addedConv.conversionId,
                    factorToBase = BigDecimal("50"),
                    salePrice = BigDecimal("11000.00"),
                    isDefaultPurchaseUnit = true,
                    isDefaultSaleUnit = false,
                    isActive = true
                )
            ) as AppResult.Success).data
            assertEquals(0, BigDecimal("50").compareTo(updatedAddedConv.factorToBase))
            assertTrue(updatedAddedConv.isDefaultPurchaseUnit)

            // إرجاع الافتراضي للوحدة الأساسية ثم حذف التحويل غير المستخدم بنجاح
            val resetDefault = catalog.updateUnitConversion(
                actor = owner,
                request = UpdateUnitConversionRequest(
                    storeId = storeId,
                    productId = createdProduct.productId,
                    conversionId = updatedAddedConv.conversionId,
                    factorToBase = BigDecimal("50"),
                    salePrice = BigDecimal("11000.00"),
                    isDefaultPurchaseUnit = false,
                    isDefaultSaleUnit = false,
                    isActive = true
                )
            )
            assertTrue(resetDefault is AppResult.Success)
            val delConvRes = catalog.deleteUnusedUnitConversion(owner, storeId, createdProduct.productId, updatedAddedConv.conversionId)
            assertTrue("Delete unused conversion failed: $delConvRes", delConvRes is AppResult.Success)

            // التأكد أن محرك المخزون يرفض الوحدة المحذوفة فوراً دون تعديل InventoryRepositoryImpl
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val postWithDeletedUnit = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.OPENING_BALANCE,
                    referenceType = "TEST",
                    referenceId = "REF-DEL-UNIT",
                    idempotencyKey = "IDEMP-DEL-UNIT",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = createdProduct.productId,
                            inputUnitId = updatedUnit.unitId,
                            inputQty = BigDecimal("1"),
                            inputUnitCostInSourceCurrency = BigDecimal("5000.00"),
                            batchNumber = "B1",
                            expiryDateEpochDay = 30000L
                        )
                    )
                )
            )
            assertTrue(postWithDeletedUnit is AppResult.Error && postWithDeletedUnit.code == AppErrorCode.VALIDATION_ERROR)

            // الباركود: إضافة باركود للكرتون، تعيينه كأساسي، ثم حذفه
            val boxBarcode = (catalog.addBarcode(
                actor = owner,
                request = AddBarcodeRequest(
                    storeId = storeId,
                    productId = createdProduct.productId,
                    unitId = box.unitId,
                    barcode = "628100000024",
                    isPrimary = false
                )
            ) as AppResult.Success).data

            val setPrimaryRes = catalog.setPrimaryBarcode(owner, storeId, createdProduct.productId, boxBarcode.barcodeId)
            assertTrue(setPrimaryRes is AppResult.Success)
            val barcodesAfterPrimary = (catalog.getBarcodes(owner, storeId, createdProduct.productId) as AppResult.Success).data
            assertEquals(1, barcodesAfterPrimary.count { it.isPrimary })
            assertEquals(boxBarcode.barcodeId, barcodesAfterPrimary.first { it.isPrimary }.barcodeId)

            val foundByBarcode = (catalog.findProductByBarcode(owner, storeId, "628100000024") as AppResult.Success).data
            assertNotNull(foundByBarcode)
            assertEquals(createdProduct.productId, foundByBarcode!!.first.productId)
            assertEquals(box.unitId, foundByBarcode.second.unitId)

            val delBarcodeRes = catalog.deleteBarcode(owner, storeId, createdProduct.productId, boxBarcode.barcodeId)
            assertTrue(delBarcodeRes is AppResult.Success)
            assertNull((catalog.findProductByBarcode(owner, storeId, "628100000024") as AppResult.Success).data)

            // الأرشفة وإلغاء الأرشفة + التحقق من غياب أي دالة حذف فعلي للصنف
            assertTrue(catalog.archiveProduct(owner, storeId, createdProduct.productId) is AppResult.Success)
            val archived = (catalog.getProductById(owner, storeId, createdProduct.productId) as AppResult.Success).data!!
            assertTrue(archived.isArchived)
            assertFalse(archived.isActive)

            val doubleArchive = catalog.archiveProduct(owner, storeId, createdProduct.productId)
            assertTrue(doubleArchive is AppResult.Error && doubleArchive.code == AppErrorCode.VALIDATION_ERROR)

            assertTrue(catalog.unarchiveProduct(owner, storeId, createdProduct.productId) is AppResult.Success)
            val unarchived = (catalog.getProductById(owner, storeId, createdProduct.productId) as AppResult.Success).data!!
            assertFalse(unarchived.isArchived)
            assertTrue(unarchived.isActive)

            val activeUnarchive = catalog.unarchiveProduct(owner, storeId, createdProduct.productId)
            assertTrue(activeUnarchive is AppResult.Error && activeUnarchive.code == AppErrorCode.VALIDATION_ERROR)

            val deleteProductMethods = CatalogRepository::class.java.methods.filter {
                it.name.contains("deleteProduct", ignoreCase = true)
            }
            assertTrue("CatalogRepository must never provide physical product deletion", deleteProductMethods.isEmpty())

            // التحقق من تسجيل الأحداث الثلاثة الجديدة في audit_logs
            val auditLogs = container.auditLogRepository.observeLogs(owner, storeId).first()
            assertTrue(auditLogs.any { it.action == AuditAction.CATEGORY_UPDATED && it.entityId == childCat.categoryId })
            assertTrue(auditLogs.any { it.action == AuditAction.UOM_UPDATED && it.entityId == customUnit.unitId })
            assertTrue(auditLogs.any { it.action == AuditAction.PRODUCT_ARCHIVED && it.entityId == createdProduct.productId })
            assertTrue(auditLogs.any { it.action == AuditAction.PRODUCT_UNARCHIVED && it.entityId == createdProduct.productId })
        } finally {
            container.closeDatabase()
        }
    }

    @Test
    fun skuAndBarcodeUniqueness_crossStoreIsolation_andConcurrentDuplicateProtection() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "u7a_concurrency_uniqueness_test.db"
        context.deleteDatabase(dbName)
        val db = createDiskV3Database(context, dbName)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (store1Id, owner1) = setupStore(container, storeName = "متجر 1", ownerUsername = "owner_s1")
            val (store2Id, owner2) = setupStore(container, storeName = "متجر 2", ownerUsername = "owner_s2")
            val catalog = container.manageCatalogUseCase
            val pcs1 = (catalog.getUnits(owner1, store1Id) as AppResult.Success).data.first { it.code == "PCS" }
            val pcs2 = (catalog.getUnits(owner2, store2Id) as AppResult.Success).data.first { it.code == "PCS" }

            // 1. سباق متزامن لإنشاء 6 أصناف بنفس SKU داخل نفس المتجر
            val concurrentSkuResults = withContext(Dispatchers.Default) {
                (1..6).map { idx ->
                    async {
                        catalog.createProduct(
                            actor = owner1,
                            request = CreateProductRequest(
                                storeId = store1Id,
                                sku = "RACE-SKU-001",
                                name = "صنف سباق $idx",
                                baseUnitId = pcs1.unitId,
                                defaultSalePrice = BigDecimal("100.00")
                            )
                        )
                    }
                }.awaitAll()
            }
            val skuSuccesses = concurrentSkuResults.filterIsInstance<AppResult.Success<Product>>()
            val skuErrors = concurrentSkuResults.filterIsInstance<AppResult.Error>()
            assertEquals("Exactly 1 concurrent SKU create must win", 1, skuSuccesses.size)
            assertEquals(5, skuErrors.size)
            assertTrue(skuErrors.all { it.code == AppErrorCode.DUPLICATE_RECORD })

            val winnerProduct = skuSuccesses.single().data
            val store1Products = catalog.observeProducts(store1Id, includeArchived = true).first()
            assertEquals(1, store1Products.count { it.sku == "RACE-SKU-001" })

            // نفس SKU مسموح به في متجر آخر (store2)
            val store2SameSku = catalog.createProduct(
                actor = owner2,
                request = CreateProductRequest(
                    storeId = store2Id,
                    sku = "RACE-SKU-001",
                    name = "صنف المتجر الثاني",
                    baseUnitId = pcs2.unitId,
                    defaultSalePrice = BigDecimal("150.00")
                )
            )
            assertTrue("Same SKU in another store must be allowed: $store2SameSku", store2SameSku is AppResult.Success)
            val store2Product = (store2SameSku as AppResult.Success).data

            // 2. سباق متزامن لإضافة نفس الباركود 6 مرات داخل نفس المتجر
            val concurrentBarcodeResults = withContext(Dispatchers.Default) {
                (1..6).map {
                    async {
                        catalog.addBarcode(
                            actor = owner1,
                            request = AddBarcodeRequest(
                                storeId = store1Id,
                                productId = winnerProduct.productId,
                                unitId = pcs1.unitId,
                                barcode = "628999888777",
                                isPrimary = true
                            )
                        )
                    }
                }.awaitAll()
            }
            val brcSuccesses = concurrentBarcodeResults.filterIsInstance<AppResult.Success<ProductBarcode>>()
            val brcErrors = concurrentBarcodeResults.filterIsInstance<AppResult.Error>()
            assertEquals("Exactly 1 concurrent barcode insert must win", 1, brcSuccesses.size)
            assertEquals(5, brcErrors.size)
            assertTrue(brcErrors.all { it.code == AppErrorCode.DUPLICATE_RECORD })

            // نفس الباركود مسموح به في متجر آخر (store2)
            val store2SameBarcode = catalog.addBarcode(
                actor = owner2,
                request = AddBarcodeRequest(
                    storeId = store2Id,
                    productId = store2Product.productId,
                    unitId = pcs2.unitId,
                    barcode = "628999888777",
                    isPrimary = true
                )
            )
            assertTrue("Same barcode in another store must be allowed: $store2SameBarcode", store2SameBarcode is AppResult.Success)
        } finally {
            container.closeDatabase()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun conversionProtection_blocksBaseDefaultStockUsedAndBarcodeReferenced_andBlocksDisablingE5() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val catalog = container.manageCatalogUseCase
            val units = (catalog.getUnits(owner, storeId) as AppResult.Success).data
            val pcs = units.first { it.code == "PCS" }
            val box = units.first { it.code == "CTN" }
            val pack = (catalog.createUnit(
                actor = owner,
                request = CreateUnitRequest(storeId = storeId, code = "PCK", nameAr = "شدة", allowFractionalQty = false)
            ) as AppResult.Success).data

            val product = (catalog.createProduct(
                actor = owner,
                request = CreateProductRequest(
                    storeId = storeId,
                    sku = "CONV-LOCK-1",
                    name = "حليب مبخر",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("200.00"),
                    additionalConversions = listOf(
                        AdditionalUnitConversionInput(
                            unitId = box.unitId,
                            factorToBase = BigDecimal("48"),
                            salePrice = BigDecimal("9200.00")
                        ),
                        AdditionalUnitConversionInput(
                            unitId = pack.unitId,
                            factorToBase = BigDecimal("6"),
                            salePrice = BigDecimal("1150.00"),
                            isDefaultSaleUnit = true
                        )
                    )
                )
            ) as AppResult.Success).data

            val convs = (catalog.getUnitConversions(owner, storeId, product.productId) as AppResult.Success).data
            val baseConv = convs.first { it.isBaseUnit }
            val boxConv = convs.first { it.unitId == box.unitId }
            val packConv = convs.first { it.unitId == pack.unitId }

            // 1. منع حذف الوحدة الأساسية أو تغيير معاملها عن 1 أو تعطيلها
            assertEquals(
                AppErrorCode.VALIDATION_ERROR,
                (catalog.deleteUnusedUnitConversion(owner, storeId, product.productId, baseConv.conversionId) as AppResult.Error).code
            )
            assertEquals(
                AppErrorCode.VALIDATION_ERROR,
                (catalog.updateUnitConversion(
                    owner,
                    UpdateUnitConversionRequest(
                        storeId = storeId,
                        productId = product.productId,
                        conversionId = baseConv.conversionId,
                        factorToBase = BigDecimal("2"),
                        salePrice = BigDecimal("200.00"),
                        isDefaultPurchaseUnit = true,
                        isDefaultSaleUnit = false,
                        isActive = true
                    )
                ) as AppResult.Error).code
            )
            assertEquals(
                AppErrorCode.VALIDATION_ERROR,
                (catalog.updateUnitConversion(
                    owner,
                    UpdateUnitConversionRequest(
                        storeId = storeId,
                        productId = product.productId,
                        conversionId = boxConv.conversionId,
                        factorToBase = BigDecimal("48"),
                        salePrice = BigDecimal("9200.00"),
                        isDefaultPurchaseUnit = false,
                        isDefaultSaleUnit = false,
                        isActive = false
                    )
                ) as AppResult.Error).code
            )

            // 2. منع حذف تحويل معيّن كوحدة بيع افتراضية حتى نقل الافتراضي
            val delDefaultSaleRes = catalog.deleteUnusedUnitConversion(owner, storeId, product.productId, packConv.conversionId)
            assertTrue(delDefaultSaleRes is AppResult.Error && delDefaultSaleRes.code == AppErrorCode.VALIDATION_ERROR)

            // 3. ربط باركود بالشدة ونقل الافتراضي -> لا يزال الحذف محظوراً بسبب الباركود
            val packBarcode = (catalog.addBarcode(
                owner,
                AddBarcodeRequest(storeId = storeId, productId = product.productId, unitId = pack.unitId, barcode = "628777000006")
            ) as AppResult.Success).data
            assertTrue(
                catalog.updateUnitConversion(
                    owner,
                    UpdateUnitConversionRequest(
                        storeId = storeId,
                        productId = product.productId,
                        conversionId = packConv.conversionId,
                        factorToBase = BigDecimal("6"),
                        salePrice = BigDecimal("1150.00"),
                        isDefaultPurchaseUnit = false,
                        isDefaultSaleUnit = false,
                        isActive = true
                    )
                ) is AppResult.Success
            )
            val delWithBarcodeRes = catalog.deleteUnusedUnitConversion(owner, storeId, product.productId, packConv.conversionId)
            assertTrue(delWithBarcodeRes is AppResult.Error && delWithBarcodeRes.code == AppErrorCode.VALIDATION_ERROR)

            // بعد حذف الباركود، يصبح حذف التحويل غير المستخدم مسموحاً
            assertTrue(catalog.deleteBarcode(owner, storeId, product.productId, packBarcode.barcodeId) is AppResult.Success)
            assertTrue(catalog.deleteUnusedUnitConversion(owner, storeId, product.productId, packConv.conversionId) is AppResult.Success)

            // 4. ترحيل حركة مخزون باستخدام وحدة BOX -> قفل حذف BOX وقفل تعديل factorToBase والسماح بتعديل السعر فقط
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val postRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.OPENING_BALANCE,
                    referenceType = "OPENING",
                    referenceId = "OP-BOX-1",
                    idempotencyKey = "IDEMP-OP-BOX-1",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = product.productId,
                            inputUnitId = box.unitId,
                            inputQty = BigDecimal("2"),
                            inputUnitCostInSourceCurrency = BigDecimal("7200.00")
                        )
                    )
                )
            )
            assertTrue("Posting opening balance failed: $postRes", postRes is AppResult.Success)

            // منع حذف تحويل BOX المستخدم في الدفتر
            val delUsedBox = catalog.deleteUnusedUnitConversion(owner, storeId, product.productId, boxConv.conversionId)
            assertTrue(delUsedBox is AppResult.Error && delUsedBox.code == AppErrorCode.VALIDATION_ERROR)

            // منع تغيير factorToBase لتحويل BOX المستخدم
            val changeUsedFactor = catalog.updateUnitConversion(
                owner,
                UpdateUnitConversionRequest(
                    storeId = storeId,
                    productId = product.productId,
                    conversionId = boxConv.conversionId,
                    factorToBase = BigDecimal("24"),
                    salePrice = BigDecimal("9200.00"),
                    isDefaultPurchaseUnit = false,
                    isDefaultSaleUnit = false,
                    isActive = true
                )
            )
            assertTrue(changeUsedFactor is AppResult.Error && changeUsedFactor.code == AppErrorCode.VALIDATION_ERROR)

            // السماح بتعديل سعر البيع فقط لنفس المعامل
            val changeUsedPriceOnly = catalog.updateUnitConversion(
                owner,
                UpdateUnitConversionRequest(
                    storeId = storeId,
                    productId = product.productId,
                    conversionId = boxConv.conversionId,
                    factorToBase = BigDecimal("48"),
                    salePrice = BigDecimal("9500.00"),
                    isDefaultPurchaseUnit = false,
                    isDefaultSaleUnit = false,
                    isActive = true
                )
            )
            assertTrue("Updating salePrice on used conversion must succeed: $changeUsedPriceOnly", changeUsedPriceOnly is AppResult.Success)
            assertEquals(0, BigDecimal("9500.00").compareTo((changeUsedPriceOnly as AppResult.Success).data.salePrice))
        } finally {
            container.closeDatabase()
        }
    }

    @Test
    fun productHistoryLocks_allowBeforeHistory_andBlockBaseUnitAndTrackExpiryEvenAfterZeroBalance() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val catalog = container.manageCatalogUseCase
            val units = (catalog.getUnits(owner, storeId) as AppResult.Success).data
            val pcs = units.first { it.code == "PCS" }
            val kg = units.first { it.code == "KG" }
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!

            val product = (catalog.createProduct(
                actor = owner,
                request = CreateProductRequest(
                    storeId = storeId,
                    sku = "HIST-LOCK-1",
                    name = "تمر سكري",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("1500.00"),
                    trackExpiry = false
                )
            ) as AppResult.Success).data

            // قبل وجود أي تاريخ مخزني: يسمح بتعديل baseUnitId وtrackExpiry
            val lockBefore = (catalog.getProductLockInfo(owner, storeId, product.productId) as AppResult.Success).data
            assertFalse(lockBefore.hasStockHistory)
            assertTrue(lockBefore.canEditBaseUnit)
            assertTrue(lockBefore.canEditTrackExpiry)

            val editedBefore = (catalog.updateProduct(
                owner,
                UpdateProductRequest(
                    storeId = storeId,
                    productId = product.productId,
                    categoryId = null,
                    sku = "HIST-LOCK-1",
                    name = "تمر سكري فاخر",
                    description = "بالكيلو",
                    baseUnitId = kg.unitId,
                    defaultSalePrice = BigDecimal("3000.00"),
                    taxRatePercent = null,
                    minStockLevel = BigDecimal("5"),
                    trackExpiry = true,
                    allowFractionalQty = true
                )
            ) as AppResult.Success).data
            assertEquals(kg.unitId, editedBefore.baseUnitId)
            assertTrue(editedBefore.trackExpiry)
            val updatedBaseConv = (catalog.getUnitConversions(owner, storeId, product.productId) as AppResult.Success).data.single()
            assertEquals(kg.unitId, updatedBaseConv.unitId)
            assertTrue(updatedBaseConv.isBaseUnit)

            // ترحيل رصيد افتتاحي ثم صرف كامل الرصيد ليصبح qty_on_hand == 0 ولكن last_ledger_seq == 2
            val inRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.OPENING_BALANCE,
                    referenceType = "OPENING",
                    referenceId = "OP-HIST-1",
                    idempotencyKey = "IDEMP-HIST-IN",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = product.productId,
                            inputUnitId = kg.unitId,
                            inputQty = BigDecimal("5"),
                            inputUnitCostInSourceCurrency = BigDecimal("2000.00"),
                            batchNumber = "B-HIST-1",
                            expiryDateEpochDay = 30000L
                        )
                    )
                )
            )
            assertTrue("Opening balance failed: $inRes", inRes is AppResult.Success)

            val outRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "SALE",
                    referenceId = "SL-HIST-1",
                    idempotencyKey = "IDEMP-HIST-OUT",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = product.productId,
                            inputUnitId = kg.unitId,
                            inputQty = BigDecimal("5")
                        )
                    )
                )
            )
            assertTrue("Sale out failed: $outRes", outRes is AppResult.Success)

            val balAfterZero = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, product.productId) as AppResult.Success).data!!
            assertEquals(0, BigDecimal.ZERO.compareTo(balAfterZero.qtyOnHand))
            assertEquals(2L, balAfterZero.lastLedgerSeq)

            // بعد التاريخ المخزني (حتى مع رصيد صفري): قفل baseUnitId وtrackExpiry
            val lockAfter = (catalog.getProductLockInfo(owner, storeId, product.productId) as AppResult.Success).data
            assertTrue(lockAfter.hasStockHistory)
            assertFalse(lockAfter.canEditBaseUnit)
            assertFalse(lockAfter.canEditTrackExpiry)

            val changeBaseAfter = catalog.updateProduct(
                owner,
                UpdateProductRequest(
                    storeId = storeId,
                    productId = product.productId,
                    categoryId = null,
                    sku = "HIST-LOCK-1",
                    name = "تمر سكري فاخر",
                    description = "",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("3000.00"),
                    taxRatePercent = null,
                    minStockLevel = BigDecimal("5"),
                    trackExpiry = true,
                    allowFractionalQty = true
                )
            )
            assertTrue(changeBaseAfter is AppResult.Error && changeBaseAfter.code == AppErrorCode.VALIDATION_ERROR)

            val changeTrackAfter = catalog.updateProduct(
                owner,
                UpdateProductRequest(
                    storeId = storeId,
                    productId = product.productId,
                    categoryId = null,
                    sku = "HIST-LOCK-1",
                    name = "تمر سكري فاخر",
                    description = "",
                    baseUnitId = kg.unitId,
                    defaultSalePrice = BigDecimal("3000.00"),
                    taxRatePercent = null,
                    minStockLevel = BigDecimal("5"),
                    trackExpiry = false,
                    allowFractionalQty = true
                )
            )
            assertTrue(changeTrackAfter is AppResult.Error && changeTrackAfter.code == AppErrorCode.VALIDATION_ERROR)

            // تعديل الاسم والسعر فقط ما يزال مسموحاً
            val safeEdit = catalog.updateProduct(
                owner,
                UpdateProductRequest(
                    storeId = storeId,
                    productId = product.productId,
                    categoryId = null,
                    sku = "HIST-LOCK-1",
                    name = "تمر سكري ممتاز",
                    description = "تحديث وصف",
                    baseUnitId = kg.unitId,
                    defaultSalePrice = BigDecimal("3200.00"),
                    taxRatePercent = null,
                    minStockLevel = BigDecimal("8"),
                    trackExpiry = true,
                    allowFractionalQty = true
                )
            )
            assertTrue("Non-locked field update must succeed: $safeEdit", safeEdit is AppResult.Success)
        } finally {
            container.closeDatabase()
        }
    }

    @Test
    fun categoryCycleDetection_blocksSelfDirectAndMultiLevelCycles_andCrossStoreParent() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (store1Id, owner1) = setupStore(container, storeName = "متجر الشجرة 1", ownerUsername = "owner_t1")
            val (store2Id, owner2) = setupStore(container, storeName = "متجر الشجرة 2", ownerUsername = "owner_t2")
            val catalog = container.manageCatalogUseCase

            val catA = (catalog.createCategory(owner1, CreateCategoryRequest(store1Id, "ألبان")) as AppResult.Success).data
            val catB = (catalog.createCategory(owner1, CreateCategoryRequest(store1Id, "أجبان", parentCategoryId = catA.categoryId)) as AppResult.Success).data
            val catC = (catalog.createCategory(owner1, CreateCategoryRequest(store1Id, "جبن أبيض", parentCategoryId = catB.categoryId)) as AppResult.Success).data
            val store2Cat = (catalog.createCategory(owner2, CreateCategoryRequest(store2Id, "تصنيف متجر 2")) as AppResult.Success).data

            // 1. دورة ذاتية (A -> A)
            val selfCycle = catalog.updateCategory(
                owner1,
                UpdateCategoryRequest(store1Id, catA.categoryId, catA.name, parentCategoryId = catA.categoryId)
            )
            assertTrue(selfCycle is AppResult.Error && selfCycle.code == AppErrorCode.VALIDATION_ERROR)

            // 2. دورة مباشرة (A -> B بينما B -> A)
            val directCycle = catalog.updateCategory(
                owner1,
                UpdateCategoryRequest(store1Id, catA.categoryId, catA.name, parentCategoryId = catB.categoryId)
            )
            assertTrue(directCycle is AppResult.Error && directCycle.code == AppErrorCode.VALIDATION_ERROR)

            // 3. دورة متعددة المستويات (A -> C بينما C -> B -> A)
            val deepCycle = catalog.updateCategory(
                owner1,
                UpdateCategoryRequest(store1Id, catA.categoryId, catA.name, parentCategoryId = catC.categoryId)
            )
            assertTrue(deepCycle is AppResult.Error && deepCycle.code == AppErrorCode.VALIDATION_ERROR)

            // 4. مرجع أب من متجر آخر
            val crossStoreParent = catalog.updateCategory(
                owner1,
                UpdateCategoryRequest(store1Id, catC.categoryId, catC.name, parentCategoryId = store2Cat.categoryId)
            )
            assertTrue(crossStoreParent is AppResult.Error && crossStoreParent.code == AppErrorCode.NOT_FOUND)

            // 5. إعادة ربط صالحة (نقل C ليكون تحت A مباشرة)
            val validReparent = catalog.updateCategory(
                owner1,
                UpdateCategoryRequest(store1Id, catC.categoryId, catC.name, parentCategoryId = catA.categoryId)
            )
            assertTrue("Valid reparenting failed: $validReparent", validReparent is AppResult.Success)
            assertEquals(catA.categoryId, (validReparent as AppResult.Success).data.parentCategoryId)
        } finally {
            container.closeDatabase()
        }
    }

    @Test
    fun auditAtomicity_rollsBackEntireMutationWhenAuditInsertFails_andWritesNoOrphanAuditOnValidationFailure() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        val failingHolder = DatabaseHolder(context = context, initialDatabase = db)
        try {
            val (storeId, owner) = setupStore(container)
            val catalog = container.manageCatalogUseCase
            val failingCatalogRepo = CatalogRepositoryImpl(failingHolder) {
                throw IllegalStateException("Injected audit insert failure for atomicity proof")
            }
            val failingCatalog = ManageCatalogUseCase(failingCatalogRepo)
            val units = (catalog.getUnits(owner, storeId) as AppResult.Success).data
            val pcs = units.first { it.code == "PCS" }
            val box = units.first { it.code == "CTN" }

            // تهيئة صنف مسبق لاختبار التعديل والأرشفة والباركود والتحويلات
            val existingProduct = (catalog.createProduct(
                owner,
                CreateProductRequest(
                    storeId = storeId,
                    sku = "ATOM-1",
                    name = "أرز بسمتي",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("500.00"),
                    additionalConversions = listOf(
                        AdditionalUnitConversionInput(box.unitId, BigDecimal("10"), BigDecimal("4800.00"))
                    )
                )
            ) as AppResult.Success).data
            val boxConv = (catalog.getUnitConversions(owner, storeId, existingProduct.productId) as AppResult.Success).data
                .first { it.unitId == box.unitId }

            val logsBeforeFailure = container.auditLogRepository.observeLogs(owner, storeId).first().size

            // 1. فشل createCategory -> لا يُحفظ التصنيف ولا سجل التدقيق
            val catFail = failingCatalog.createCategory(owner, CreateCategoryRequest(storeId, "تصنيف متراجع"))
            assertTrue(catFail is AppResult.Error && catFail.code == AppErrorCode.DATABASE_ERROR)
            assertTrue((catalog.getCategories(owner, storeId) as AppResult.Success).data.none { it.name == "تصنيف متراجع" })

            // 2. فشل createUnit -> لا تُحفظ الوحدة ولا سجل التدقيق
            val unitFail = failingCatalog.createUnit(owner, CreateUnitRequest(storeId, "TNK", "تنكة", false))
            assertTrue(unitFail is AppResult.Error && unitFail.code == AppErrorCode.DATABASE_ERROR)
            assertTrue((catalog.getUnits(owner, storeId) as AppResult.Success).data.none { it.code == "TNK" })

            // 3. فشل createProduct -> لا يُحفظ الصنف ولا تحويلاته ولا باركوده
            val prodFail = failingCatalog.createProduct(
                owner,
                CreateProductRequest(
                    storeId = storeId,
                    sku = "ATOM-FAIL",
                    name = "صنف متراجع",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("100.00"),
                    barcodes = listOf(BarcodeInput(pcs.unitId, "628000999111", isPrimary = true))
                )
            )
            assertTrue(prodFail is AppResult.Error && prodFail.code == AppErrorCode.DATABASE_ERROR)
            assertNull((catalog.findProductByBarcode(owner, storeId, "628000999111") as AppResult.Success).data)
            assertTrue(catalog.observeProducts(storeId, includeArchived = true).first().none { it.sku == "ATOM-FAIL" })

            // 4. فشل updateProduct -> تبقى القيم الأصلية كما هي
            val updFail = failingCatalog.updateProduct(
                owner,
                UpdateProductRequest(
                    storeId = storeId,
                    productId = existingProduct.productId,
                    sku = "ATOM-1",
                    name = "اسم لن يُحفظ",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("999.00")
                )
            )
            assertTrue(updFail is AppResult.Error && updFail.code == AppErrorCode.DATABASE_ERROR)
            val reloaded = (catalog.getProductById(owner, storeId, existingProduct.productId) as AppResult.Success).data!!
            assertEquals("أرز بسمتي", reloaded.name)
            assertEquals(0, BigDecimal("500.00").compareTo(reloaded.defaultSalePrice))

            // 5. فشل archiveProduct -> يبقى الصنف غير مؤرشف
            val arcFail = failingCatalog.archiveProduct(owner, storeId, existingProduct.productId)
            assertTrue(arcFail is AppResult.Error && arcFail.code == AppErrorCode.DATABASE_ERROR)
            assertFalse((catalog.getProductById(owner, storeId, existingProduct.productId) as AppResult.Success).data!!.isArchived)

            // 6. فشل deleteUnusedUnitConversion -> يبقى التحويل موجوداً
            val delConvFail = failingCatalog.deleteUnusedUnitConversion(owner, storeId, existingProduct.productId, boxConv.conversionId)
            assertTrue(delConvFail is AppResult.Error && delConvFail.code == AppErrorCode.DATABASE_ERROR)
            assertTrue(
                (catalog.getUnitConversions(owner, storeId, existingProduct.productId) as AppResult.Success).data
                    .any { it.conversionId == boxConv.conversionId }
            )

            // التحقق من عدم إضافة أي سجل تدقيق يتيم
            val logsAfterFailure = container.auditLogRepository.observeLogs(owner, storeId).first().size
            assertEquals("Zero orphan audit logs allowed after rolled-back mutations", logsBeforeFailure, logsAfterFailure)

            // فشل تحقق بيانات (SKU مكرر) -> صفر سجلات تدقيق إضافية
            val dupRes = catalog.createProduct(
                owner,
                CreateProductRequest(storeId = storeId, sku = "ATOM-1", name = "مكرر", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("100.00"))
            )
            assertTrue(dupRes is AppResult.Error && dupRes.code == AppErrorCode.DUPLICATE_RECORD)
            assertEquals(logsBeforeFailure, container.auditLogRepository.observeLogs(owner, storeId).first().size)
        } finally {
            failingHolder.closeForShutdown()
            container.closeDatabase()
        }
    }

    @Test
    fun rbacSixRolesMatrix_crossStoreIsolation_deactivatedActor_andZeroCostExposure() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (store1Id, owner) = setupStore(container, storeName = "متجر الصلاحيات 1", ownerUsername = "owner_rbac1")
            val (store2Id, ownerStore2) = setupStore(container, storeName = "متجر الصلاحيات 2", ownerUsername = "owner_rbac2")

            val manager = createUser(container, store1Id, owner, "mgr_u7", "المدير", UserRole.MANAGER)
            val clerk = createUser(container, store1Id, owner, "clk_u7", "أمين المخزن", UserRole.INVENTORY_CLERK)
            val accountant = createUser(container, store1Id, owner, "acc_u7", "المحاسب", UserRole.ACCOUNTANT)
            val cashier = createUser(container, store1Id, owner, "csh_u7", "الكاشير", UserRole.CASHIER)
            val viewer = createUser(container, store1Id, owner, "vwr_u7", "المشاهد", UserRole.VIEWER)

            val catalog = container.manageCatalogUseCase
            val pcs = (catalog.getUnits(owner, store1Id) as AppResult.Success).data.first { it.code == "PCS" }

            // 1. الأدوار الثلاثة المخولة بالكتابة: OWNER, MANAGER, INVENTORY_CLERK
            for ((idx, writer) in listOf(owner, manager, clerk).withIndex()) {
                val catRes = catalog.createCategory(writer, CreateCategoryRequest(store1Id, "تصنيف_${writer.role.name}_$idx"))
                assertTrue("${writer.role} must be allowed to createCategory: $catRes", catRes is AppResult.Success)
                val prodRes = catalog.createProduct(
                    writer,
                    CreateProductRequest(
                        storeId = store1Id,
                        sku = "RBAC-${writer.role.name}-$idx",
                        name = "صنف ${writer.role.name}",
                        baseUnitId = pcs.unitId,
                        defaultSalePrice = BigDecimal("100.00")
                    )
                )
                assertTrue("${writer.role} must be allowed to createProduct: $prodRes", prodRes is AppResult.Success)
            }

            val seedProduct = catalog.observeProducts(store1Id, includeArchived = false).first().first()

            // 2. الأدوار الثلاثة غير المخولة بالكتابة: ACCOUNTANT, CASHIER, VIEWER
            // القراءة مسموحة بدون أي سجل تدقيق (audit_logs Delta == 0)
            val logsBeforeBrowsing = container.auditLogRepository.observeLogs(owner, store1Id).first().size
            for (reader in listOf(accountant, cashier, viewer)) {
                assertTrue(catalog.getCategories(reader, store1Id) is AppResult.Success)
                assertTrue(catalog.getUnits(reader, store1Id) is AppResult.Success)
                assertTrue(catalog.getProductById(reader, store1Id, seedProduct.productId) is AppResult.Success)
                assertTrue(catalog.getUnitConversions(reader, store1Id, seedProduct.productId) is AppResult.Success)
                assertTrue(catalog.getBarcodes(reader, store1Id, seedProduct.productId) is AppResult.Success)
                assertTrue(catalog.getProductLockInfo(reader, store1Id, seedProduct.productId) is AppResult.Success)
            }
            val logsAfterBrowsing = container.auditLogRepository.observeLogs(owner, store1Id).first().size
            assertEquals("Read-only catalog browsing must produce audit_logs Delta == 0", logsBeforeBrowsing, logsAfterBrowsing)

            // جميع عمليات الكتابة مرفوضة مع تسجيل PERMISSION_DENIED
            for (nonWriter in listOf(accountant, cashier, viewer)) {
                assertEquals(
                    AppErrorCode.PERMISSION_DENIED,
                    (catalog.createCategory(nonWriter, CreateCategoryRequest(store1Id, "مرفوض_${nonWriter.role}")) as AppResult.Error).code
                )
                assertEquals(
                    AppErrorCode.PERMISSION_DENIED,
                    (catalog.createUnit(nonWriter, CreateUnitRequest(store1Id, "D${nonWriter.role.ordinal}", "وحدة مرفوضة", false)) as AppResult.Error).code
                )
                assertEquals(
                    AppErrorCode.PERMISSION_DENIED,
                    (catalog.createProduct(
                        nonWriter,
                        CreateProductRequest(store1Id, sku = "DENY-${nonWriter.role}", name = "مرفوض", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("10.00"))
                    ) as AppResult.Error).code
                )
                assertEquals(
                    AppErrorCode.PERMISSION_DENIED,
                    (catalog.archiveProduct(nonWriter, store1Id, seedProduct.productId) as AppResult.Error).code
                )
                assertEquals(
                    AppErrorCode.PERMISSION_DENIED,
                    (catalog.addBarcode(nonWriter, AddBarcodeRequest(store1Id, seedProduct.productId, pcs.unitId, "999${nonWriter.role.ordinal}")) as AppResult.Error).code
                )
            }
            val deniedLogs = container.auditLogRepository.observeLogs(owner, store1Id).first()
                .filter { it.action == AuditAction.PERMISSION_DENIED }
            assertEquals(15, deniedLogs.size)

            // 3. عزل المتاجر: مالك المتجر 2 يحاول القراءة أو الكتابة على المتجر 1
            val crossRead = catalog.getCategories(ownerStore2, store1Id)
            assertTrue(crossRead is AppResult.Error && crossRead.code == AppErrorCode.PERMISSION_DENIED)
            val crossWrite = catalog.archiveProduct(ownerStore2, store1Id, seedProduct.productId)
            assertTrue(crossWrite is AppResult.Error && crossWrite.code == AppErrorCode.PERMISSION_DENIED)

            val store2SecurityLogs = container.auditLogRepository.observeLogs(ownerStore2, store2Id).first()
                .filter {
                    it.action == AuditAction.PERMISSION_DENIED &&
                        it.entityType == AuditEntityType.SECURITY &&
                        it.entityId == "CROSS_STORE_ACCESS_ATTEMPT"
                }
            assertEquals(2, store2SecurityLogs.size)

            // 4. تعطيل أمين المخزن في القاعدة ثم استخدام نسخة UserAccount قديمة (isActive = true) -> رفض Fail-Closed
            assertTrue(container.manageUsersUseCase.toggleUserActiveStatus(store1Id, owner, clerk) is AppResult.Success)
            val staleClerkWrite = catalog.createCategory(clerk, CreateCategoryRequest(store1Id, "محاولة بعد التعطيل"))
            assertTrue(staleClerkWrite is AppResult.Error && staleClerkWrite.code == AppErrorCode.PERMISSION_DENIED)
            val staleClerkRead = catalog.getCategories(clerk, store1Id)
            assertTrue(staleClerkRead is AppResult.Error && staleClerkRead.code == AppErrorCode.PERMISSION_DENIED)

            // 5. إثبات عدم وجود أي حقول تكلفة أو WAC أو ربح في نماذج الدليل المعادة من CatalogRepository
            val forbiddenFieldTokens = listOf("cost", "wac", "profit", "margin")
            val catalogModels = listOf(
                Product::class.java,
                ProductCategory::class.java,
                UnitOfMeasure::class.java,
                ProductUnitConversion::class.java,
                ProductBarcode::class.java,
                ProductCatalogLockInfo::class.java
            )
            for (modelClass in catalogModels) {
                val offending = modelClass.declaredFields.filter { field ->
                    forbiddenFieldTokens.any { token -> field.name.contains(token, ignoreCase = true) }
                }
                assertTrue("${modelClass.simpleName} must not expose cost/WAC/profit fields: $offending", offending.isEmpty())
            }
        } finally {
            container.closeDatabase()
        }
    }

    @Test
    fun recoveryGateAndSessionScopeKey_failClosedOnUnverifiedRecoveryAndScopeMismatch() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val holder = DatabaseHolder(context = context, initialDatabase = db)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val cashier = createUser(container, storeId, owner, "csh_scope", "كاشير النطاق", UserRole.CASHIER)
            val catalogRepo = CatalogRepositoryImpl(holder)
            val useCase = ManageCatalogUseCase(catalogRepo)

            // 1. فحص تطابق SessionScopeKey الصالح
            val validOwnerScope = useCase.buildSessionScopeKey(storeId, owner)
            assertTrue(validOwnerScope.canManageCatalog)
            assertTrue(validOwnerScope.canReadCatalog)
            assertTrue(
                useCase.createCategory(
                    actor = owner,
                    request = CreateCategoryRequest(storeId, "تصنيف بنطاق صالح"),
                    expectedScopeKey = validOwnerScope
                ) is AppResult.Success
            )

            // 2. فحص رفض جميع أبعاد عدم التطابق الـ 6 في SessionScopeKey
            val wrongStoreScope = validOwnerScope.copy(storeId = "OTHER_STORE")
            val wrongUserScope = validOwnerScope.copy(userId = cashier.userId)
            val wrongRoleScope = validOwnerScope.copy(role = UserRole.CASHIER)
            val inactiveScope = validOwnerScope.copy(isActive = false)
            val reducedPermsScope = validOwnerScope.copy(effectivePermissions = setOf(Permission.VIEW_DASHBOARD))
            val recoveryScope = validOwnerScope.copy(isRecoveryUnverified = true)

            for (staleScope in listOf(wrongStoreScope, wrongUserScope, wrongRoleScope, inactiveScope, reducedPermsScope)) {
                val res = useCase.createCategory(
                    actor = owner,
                    request = CreateCategoryRequest(storeId, "لن يُنشأ"),
                    expectedScopeKey = staleScope
                )
                assertTrue("Stale scope $staleScope must fail closed with PERMISSION_DENIED: $res", res is AppResult.Error && res.code == AppErrorCode.PERMISSION_DENIED)
            }
            val staleRecoveryRes = useCase.createCategory(
                actor = owner,
                request = CreateCategoryRequest(storeId, "لن يُنشأ بالتعافي"),
                expectedScopeKey = recoveryScope
            )
            assertTrue(staleRecoveryRes is AppResult.Error && staleRecoveryRes.code == AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED)

            // 3. تفعيل بوابة التعافي الحقيقية في DatabaseHolder -> إغلاق شامل للقراءة والكتابة (Fail-Closed)
            holder.markRecoveryUnverified()
            assertTrue(useCase.isRecoveryUnverified.value)

            val scopeDuringRecovery = useCase.buildSessionScopeKey(storeId, owner)
            assertFalse(scopeDuringRecovery.canManageCatalog)
            assertFalse(scopeDuringRecovery.canReadCatalog)
            assertTrue(scopeDuringRecovery.effectivePermissions.isEmpty())

            assertEquals(
                AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED,
                (useCase.getCategories(owner, storeId) as AppResult.Error).code
            )
            assertEquals(
                AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED,
                (useCase.createCategory(owner, CreateCategoryRequest(storeId, "محظور أثناء التعافي")) as AppResult.Error).code
            )
            assertEquals(
                AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED,
                (catalogRepo.createUnit(owner, CreateUnitRequest(storeId, "BLK", "محظور", false)) as AppResult.Error).code
            )
            assertEquals(
                AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED,
                (catalogRepo.getUnits(owner, storeId) as AppResult.Error).code
            )
        } finally {
            holder.closeForShutdown()
            container.closeDatabase()
        }
    }

    @Test
    fun backupRestoreV3RoundTrip_preservesCatalogAndNewAuditActions_andSchemaVersionRemainsV3() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "u7a_backup_restore_v3_test.db"
        context.deleteDatabase(dbName)
        val initialDb = createDiskV3Database(context, dbName)
        val container = AppContainer(
            context = context,
            databaseOverride = initialDb,
            databaseReopenFactory = { ctx, name -> createDiskV3Database(ctx, name) }
        )
        try {
            // إثبات بقاء إصدار قاعدة البيانات 3 دون تغيير
            assertEquals(3, DatabaseMigrations.CURRENT_VERSION)
            assertEquals(3, initialDb.openHelper.readableDatabase.version)

            val (storeId, owner) = setupStore(container, storeName = "بقالة النسخ V3", ownerUsername = "owner_v3")
            val catalog = container.manageCatalogUseCase
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!
            val units = (catalog.getUnits(owner, storeId) as AppResult.Success).data
            val pcs = units.first { it.code == "PCS" }
            val box = units.first { it.code == "CTN" }

            // بناء حالة دليل غنية تشمل جميع العمليات الجديدة والأحداث الثلاثة الجديدة
            val cat1 = (catalog.createCategory(owner, CreateCategoryRequest(storeId, "معلبات")) as AppResult.Success).data
            val cat2 = (catalog.createCategory(owner, CreateCategoryRequest(storeId, "فول وبقول", parentCategoryId = cat1.categoryId)) as AppResult.Success).data
            assertTrue(
                catalog.updateCategory(
                    owner,
                    UpdateCategoryRequest(storeId, cat2.categoryId, "بقوليات ومعلبات", parentCategoryId = cat1.categoryId, sortOrder = 3)
                ) is AppResult.Success
            )
            val customUnit = (catalog.createUnit(owner, CreateUnitRequest(storeId, "TRAY", "طبق", false)) as AppResult.Success).data
            assertTrue(
                catalog.updateUnit(owner, UpdateUnitRequest(storeId, customUnit.unitId, "TRY", "طبق 30", false, isActive = true)) is AppResult.Success
            )

            val prod = (catalog.createProduct(
                owner,
                CreateProductRequest(
                    storeId = storeId,
                    categoryId = cat2.categoryId,
                    sku = "V3-CAT-01",
                    name = "فول مدمس 400جم",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("350.00"),
                    additionalConversions = listOf(
                        AdditionalUnitConversionInput(box.unitId, BigDecimal("24"), BigDecimal("8000.00")),
                        AdditionalUnitConversionInput(customUnit.unitId, BigDecimal("12"), BigDecimal("4100.00"))
                    ),
                    barcodes = listOf(
                        BarcodeInput(pcs.unitId, "628333000001", isPrimary = true),
                        BarcodeInput(box.unitId, "628333000024", isPrimary = false)
                    )
                )
            ) as AppResult.Success).data

            // حذف التحويل غير المستخدم وتحديث الباركود الأساسي ثم أرشفة وإلغاء أرشفة
            val convs = (catalog.getUnitConversions(owner, storeId, prod.productId) as AppResult.Success).data
            val trayConv = convs.first { it.unitId == customUnit.unitId }
            assertTrue(catalog.deleteUnusedUnitConversion(owner, storeId, prod.productId, trayConv.conversionId) is AppResult.Success)
            val barcodes = (catalog.getBarcodes(owner, storeId, prod.productId) as AppResult.Success).data
            val boxBarcode = barcodes.first { it.unitId == box.unitId }
            assertTrue(catalog.setPrimaryBarcode(owner, storeId, prod.productId, boxBarcode.barcodeId) is AppResult.Success)
            assertTrue(catalog.archiveProduct(owner, storeId, prod.productId) is AppResult.Success)
            assertTrue(catalog.unarchiveProduct(owner, storeId, prod.productId) is AppResult.Success)

            // ترحيل حركة رصيد افتتاحي لضمان التوافق الكامل مع محرك WAC والنسخة الاحتياطية V3
            assertTrue(
                container.inventoryRepository.postStockMovement(
                    actor = owner,
                    request = PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.OPENING_BALANCE,
                        referenceType = "OPENING",
                        referenceId = "OP-V3-1",
                        idempotencyKey = "IDEMP-OP-V3-1",
                        lines = listOf(
                            StockMovementLineInput(
                                productId = prod.productId,
                                inputUnitId = box.unitId,
                                inputQty = BigDecimal("3"),
                                inputUnitCostInSourceCurrency = BigDecimal("6000.00")
                            )
                        )
                    )
                ) is AppResult.Success
            )

            // إنشاء نسخة احتياطية V3 كاملة (17 جدولاً مع بصمة SHA-256)
            val payloadRes = container.backupRestoreUseCase.prepareExportPayload(storeId = storeId, actor = owner)
            assertTrue("Backup V3 export failed: $payloadRes", payloadRes is AppResult.Success)
            val payload = (payloadRes as AppResult.Success).data
            assertTrue(payload.jsonContent.isNotBlank())
            assertEquals(3, payload.schemaVersion)

            // تعديل لاحق بعد النسخ (يجب أن يختفي بعد الاستعادة)
            val postBackupProd = (catalog.createProduct(
                owner,
                CreateProductRequest(storeId, sku = "AFTER-BK-99", name = "صنف بعد النسخ", baseUnitId = pcs.unitId, defaultSalePrice = BigDecimal("50.00"))
            ) as AppResult.Success).data
            assertNotNull(postBackupProd)

            // استعادة النسخة الاحتياطية V3
            val restoreRes = container.backupRestoreUseCase.restoreFromJson(
                storeId = storeId,
                jsonContent = payload.jsonContent,
                sourceFileName = "u7a_roundtrip_v3.json",
                actor = owner
            )
            assertTrue("Restore V3 failed: $restoreRes", restoreRes is AppResult.Success)

            // التحقق من عودة جميع بيانات الدليل والأحداث الجديدة وتطابق WAC
            val restoredCategories = (catalog.getCategories(owner, storeId) as AppResult.Success).data
            assertTrue(restoredCategories.any { it.categoryId == cat2.categoryId && it.name == "بقوليات ومعلبات" && it.parentCategoryId == cat1.categoryId })

            val restoredUnits = (catalog.getUnits(owner, storeId) as AppResult.Success).data
            assertTrue(restoredUnits.any { it.unitId == customUnit.unitId && it.code == "TRY" && it.nameAr == "طبق 30" })

            val restoredProducts = catalog.observeProducts(storeId, includeArchived = true).first()
            assertTrue(restoredProducts.none { it.sku == "AFTER-BK-99" })
            val restoredProd = restoredProducts.single { it.productId == prod.productId }
            assertFalse(restoredProd.isArchived)
            assertTrue(restoredProd.isActive)

            val restoredConvs = (catalog.getUnitConversions(owner, storeId, prod.productId) as AppResult.Success).data
            assertEquals(2, restoredConvs.size)
            assertTrue(restoredConvs.none { it.unitId == customUnit.unitId })

            val restoredBarcodes = (catalog.getBarcodes(owner, storeId, prod.productId) as AppResult.Success).data
            assertEquals(boxBarcode.barcodeId, restoredBarcodes.single { it.isPrimary }.barcodeId)

            val reconcile = (container.inventoryRepository.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, prod.productId) as AppResult.Success).data
            assertTrue("Ledger reconciliation after V3 restore must be consistent", reconcile.isConsistent)

            val restoredLogs = container.auditLogRepository.observeLogs(owner, storeId).first()
            assertTrue(restoredLogs.any { it.action == AuditAction.CATEGORY_UPDATED })
            assertTrue(restoredLogs.any { it.action == AuditAction.UOM_UPDATED })
            assertTrue(restoredLogs.any { it.action == AuditAction.PRODUCT_UNARCHIVED })

            // التحقق من التوافق الرجعي لقراءة جميع قيم AuditAction الـ 19 القديمة + القيم الـ 3 الجديدة + القيمة المجهولة
            val legacyNames = listOf(
                "STORE_CREATED", "STORE_UPDATED", "SETTINGS_UPDATED", "EXCHANGE_RATE_UPDATED",
                "USER_CREATED", "USER_UPDATED", "USER_STATUS_CHANGED", "USER_SWITCHED",
                "BACKUP_CREATED", "BACKUP_RESTORED", "PERMISSION_DENIED", "WAREHOUSE_CREATED",
                "CATEGORY_CREATED", "UOM_CREATED", "PRODUCT_CREATED", "PRODUCT_UPDATED",
                "PRODUCT_ARCHIVED", "STOCK_MOVEMENT_POSTED", "SECURITY_KEY_REENROLLED"
            )
            for (name in legacyNames) {
                assertEquals(name, AuditAction.fromNameOrDefault(name).name)
            }
            assertEquals(AuditAction.CATEGORY_UPDATED, AuditAction.fromNameOrDefault("CATEGORY_UPDATED"))
            assertEquals(AuditAction.UOM_UPDATED, AuditAction.fromNameOrDefault("UOM_UPDATED"))
            assertEquals(AuditAction.PRODUCT_UNARCHIVED, AuditAction.fromNameOrDefault("PRODUCT_UNARCHIVED"))
            assertEquals(AuditAction.SETTINGS_UPDATED, AuditAction.fromNameOrDefault("UNKNOWN_FUTURE_ACTION"))
        } finally {
            container.closeDatabase()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun historyLock_exactBigDecimalFourDecimalBalance_blocksBaseUnitAndTrackExpiryWithoutRealCast() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container)
            val catalog = container.manageCatalogUseCase
            val units = (catalog.getUnits(owner, storeId) as AppResult.Success).data
            val kg = units.first { it.code == "KG" }
            val pcs = units.first { it.code == "PCS" }
            val wh = container.inventoryRepository.getDefaultWarehouse(storeId)!!

            val product = (catalog.createProduct(
                actor = owner,
                request = CreateProductRequest(
                    storeId = storeId,
                    sku = "DEC-0001",
                    name = "زعفران فاخر",
                    baseUnitId = kg.unitId,
                    defaultSalePrice = BigDecimal("50000.00"),
                    trackExpiry = false,
                    allowFractionalQty = true
                )
            ) as AppResult.Success).data

            // ترحيل أصغر كمية عشرية صالحة (0.0001 كجم)
            val postRes = container.inventoryRepository.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.OPENING_BALANCE,
                    referenceType = "OPENING",
                    referenceId = "OP-DEC-1",
                    idempotencyKey = "IDEMP-OP-DEC-1",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = product.productId,
                            inputUnitId = kg.unitId,
                            inputQty = BigDecimal("0.0001"),
                            explicitLineTotalCostInSourceCurrency = BigDecimal("5.00")
                        )
                    )
                )
            )
            assertTrue("Fractional 0.0001 opening balance failed: $postRes", postRes is AppResult.Success)

            // إثبات أن الرصيد العشري 0.0001 يولّد last_ledger_seq == 1 ويقفل baseUnitId وtrackExpiry
            val bal = (container.inventoryRepository.getStockBalance(owner, storeId, wh.warehouseId, product.productId) as AppResult.Success).data!!
            assertEquals(1L, bal.lastLedgerSeq)
            assertEquals(0, BigDecimal("0.0001").compareTo(bal.qtyOnHand))

            val lock = (catalog.getProductLockInfo(owner, storeId, product.productId) as AppResult.Success).data
            assertTrue(lock.hasStockHistory)
            assertFalse(lock.canEditBaseUnit)
            assertFalse(lock.canEditTrackExpiry)

            val changeBaseRes = catalog.updateProduct(
                owner,
                UpdateProductRequest(
                    storeId = storeId,
                    productId = product.productId,
                    sku = "DEC-0001",
                    name = "زعفران فاخر",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("50000.00"),
                    trackExpiry = false,
                    allowFractionalQty = true
                )
            )
            assertTrue(changeBaseRes is AppResult.Error && changeBaseRes.code == AppErrorCode.VALIDATION_ERROR)

            val changeExpiryRes = catalog.updateProduct(
                owner,
                UpdateProductRequest(
                    storeId = storeId,
                    productId = product.productId,
                    sku = "DEC-0001",
                    name = "زعفران فاخر",
                    baseUnitId = kg.unitId,
                    defaultSalePrice = BigDecimal("50000.00"),
                    trackExpiry = true,
                    allowFractionalQty = true
                )
            )
            assertTrue(changeExpiryRes is AppResult.Error && changeExpiryRes.code == AppErrorCode.VALIDATION_ERROR)
        } finally {
            container.closeDatabase()
        }
    }

    // ======================== Phase 7.2-U7-A-R1 اختبارات التدقيق الجراحي ========================

    private fun cleanupDbFamily(context: Context, dbName: String) {
        context.deleteDatabase(dbName)
        val dbFile = context.getDatabasePath(dbName)
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
        File("${dbFile.absolutePath}-journal").delete()
    }

    @Test
    fun auditAtomicity_remainingEightWriteOperations_rollBackCompletelyWithZeroOrphanAudits() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        val failingHolder = DatabaseHolder(context = context, initialDatabase = db)
        try {
            val (storeId, owner) = setupStore(container)
            val catalog = container.manageCatalogUseCase
            val failingRepo = CatalogRepositoryImpl(failingHolder) {
                throw IllegalStateException("Injected audit insert failure for remaining 8 write operations")
            }
            val failingCatalog = ManageCatalogUseCase(failingRepo)

            val units = (catalog.getUnits(owner, storeId) as AppResult.Success).data
            val pcs = units.first { it.code == "PCS" }
            val ctn = units.first { it.code == "CTN" }
            val pack = units.first { it.code == "PACK" }

            val category = (catalog.createCategory(
                owner,
                CreateCategoryRequest(storeId, name = "أجبان أصلية", sortOrder = 1)
            ) as AppResult.Success).data
            val customUnit = (catalog.createUnit(
                owner,
                CreateUnitRequest(storeId, code = "DRUM", nameAr = "برميل", allowFractionalQty = false)
            ) as AppResult.Success).data

            val activeProduct = (catalog.createProduct(
                owner,
                CreateProductRequest(
                    storeId = storeId,
                    sku = "ATOM8-ACT",
                    name = "منتج نشط للتراجع",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("120.00"),
                    additionalConversions = listOf(
                        AdditionalUnitConversionInput(ctn.unitId, BigDecimal("12"), BigDecimal("1400.00"))
                    ),
                    barcodes = listOf(
                        BarcodeInput(pcs.unitId, "628880000001", isPrimary = true),
                        BarcodeInput(ctn.unitId, "628880000012", isPrimary = false)
                    )
                )
            ) as AppResult.Success).data

            val archivedProduct = (catalog.createProduct(
                owner,
                CreateProductRequest(
                    storeId = storeId,
                    sku = "ATOM8-ARC",
                    name = "منتج مؤرشف للتراجع",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("90.00")
                )
            ) as AppResult.Success).data
            assertTrue(catalog.archiveProduct(owner, storeId, archivedProduct.productId) is AppResult.Success)

            val ctnConv = (catalog.getUnitConversions(owner, storeId, activeProduct.productId) as AppResult.Success).data
                .first { it.unitId == ctn.unitId }
            val initialBarcodes = (catalog.getBarcodes(owner, storeId, activeProduct.productId) as AppResult.Success).data
            val primaryBarcode = initialBarcodes.single { it.isPrimary }
            val secondaryBarcode = initialBarcodes.single { !it.isPrimary }

            val logsBefore = container.auditLogRepository.observeLogs(owner, storeId).first().size

            // 1. فشل updateCategory -> تبقى القيم الأصلية
            val updCatFail = failingCatalog.updateCategory(
                owner,
                UpdateCategoryRequest(storeId, category.categoryId, name = "اسم متراجع", sortOrder = 99)
            )
            assertTrue(updCatFail is AppResult.Error && updCatFail.code == AppErrorCode.DATABASE_ERROR)
            val catAfter = (catalog.getCategories(owner, storeId) as AppResult.Success).data.single { it.categoryId == category.categoryId }
            assertEquals("أجبان أصلية", catAfter.name)
            assertEquals(1, catAfter.sortOrder)

            // 2. فشل updateUnit -> تبقى القيم الأصلية
            val updUnitFail = failingCatalog.updateUnit(
                owner,
                UpdateUnitRequest(storeId, customUnit.unitId, code = "DRM2", nameAr = "برميل متراجع", allowFractionalQty = true, isActive = true)
            )
            assertTrue(updUnitFail is AppResult.Error && updUnitFail.code == AppErrorCode.DATABASE_ERROR)
            val unitAfter = (catalog.getUnits(owner, storeId) as AppResult.Success).data.single { it.unitId == customUnit.unitId }
            assertEquals("DRUM", unitAfter.code)
            assertEquals("برميل", unitAfter.nameAr)
            assertFalse(unitAfter.allowFractionalQty)

            // 3. فشل unarchiveProduct -> يبقى الصنف مؤرشفاً وغير نشط
            val unarcFail = failingCatalog.unarchiveProduct(owner, storeId, archivedProduct.productId)
            assertTrue(unarcFail is AppResult.Error && unarcFail.code == AppErrorCode.DATABASE_ERROR)
            val arcAfter = (catalog.getProductById(owner, storeId, archivedProduct.productId) as AppResult.Success).data!!
            assertTrue(arcAfter.isArchived)
            assertFalse(arcAfter.isActive)

            // 4. فشل addUnitConversion -> لا يُضاف التحويل الجديد
            val addConvFail = failingCatalog.addUnitConversion(
                owner,
                AddUnitConversionRequest(storeId, activeProduct.productId, pack.unitId, BigDecimal("6"), BigDecimal("680.00"))
            )
            assertTrue(addConvFail is AppResult.Error && addConvFail.code == AppErrorCode.DATABASE_ERROR)
            val convsAfterAdd = (catalog.getUnitConversions(owner, storeId, activeProduct.productId) as AppResult.Success).data
            assertTrue(convsAfterAdd.none { it.unitId == pack.unitId })

            // 5. فشل updateUnitConversion -> يبقى المعامل والسعر الأصليان
            val updConvFail = failingCatalog.updateUnitConversion(
                owner,
                UpdateUnitConversionRequest(
                    storeId = storeId,
                    productId = activeProduct.productId,
                    conversionId = ctnConv.conversionId,
                    factorToBase = BigDecimal("24"),
                    salePrice = BigDecimal("2500.00"),
                    isDefaultPurchaseUnit = true,
                    isDefaultSaleUnit = true,
                    isActive = true
                )
            )
            assertTrue(updConvFail is AppResult.Error && updConvFail.code == AppErrorCode.DATABASE_ERROR)
            val ctnConvAfter = (catalog.getUnitConversions(owner, storeId, activeProduct.productId) as AppResult.Success).data
                .single { it.conversionId == ctnConv.conversionId }
            assertEquals(0, BigDecimal("12").compareTo(ctnConvAfter.factorToBase))
            assertEquals(0, BigDecimal("1400.00").compareTo(ctnConvAfter.salePrice))
            assertFalse(ctnConvAfter.isDefaultPurchaseUnit)

            // 6. فشل addBarcode -> لا يُضاف الباركود ولا يتأثر الباركود الأساسي الحالي
            val addBrcFail = failingCatalog.addBarcode(
                owner,
                AddBarcodeRequest(storeId, activeProduct.productId, pcs.unitId, barcode = "628880009999", isPrimary = true)
            )
            assertTrue(addBrcFail is AppResult.Error && addBrcFail.code == AppErrorCode.DATABASE_ERROR)
            assertNull((catalog.findProductByBarcode(owner, storeId, "628880009999") as AppResult.Success).data)
            val brcsAfterAddFail = (catalog.getBarcodes(owner, storeId, activeProduct.productId) as AppResult.Success).data
            assertEquals(primaryBarcode.barcodeId, brcsAfterAddFail.single { it.isPrimary }.barcodeId)

            // 7. فشل setPrimaryBarcode -> يبقى الباركود الأساسي الأصلي كما هو
            val setPrimFail = failingCatalog.setPrimaryBarcode(owner, storeId, activeProduct.productId, secondaryBarcode.barcodeId)
            assertTrue(setPrimFail is AppResult.Error && setPrimFail.code == AppErrorCode.DATABASE_ERROR)
            val brcsAfterSetPrim = (catalog.getBarcodes(owner, storeId, activeProduct.productId) as AppResult.Success).data
            assertEquals(1, brcsAfterSetPrim.count { it.isPrimary })
            assertEquals(primaryBarcode.barcodeId, brcsAfterSetPrim.single { it.isPrimary }.barcodeId)

            // 8. فشل deleteBarcode -> يبقى الباركود موجوداً
            val delBrcFail = failingCatalog.deleteBarcode(owner, storeId, activeProduct.productId, secondaryBarcode.barcodeId)
            assertTrue(delBrcFail is AppResult.Error && delBrcFail.code == AppErrorCode.DATABASE_ERROR)
            assertNotNull((catalog.findProductByBarcode(owner, storeId, secondaryBarcode.barcode) as AppResult.Success).data)

            // التحقق النهائي: صفر سجلات تدقيق يتيمة بعد تراجع جميع الدوال الـ 8
            val logsAfter = container.auditLogRepository.observeLogs(owner, storeId).first().size
            assertEquals("Zero orphan audit logs allowed after remaining 8 rolled-back writes", logsBefore, logsAfter)
        } finally {
            failingHolder.closeForShutdown()
            container.closeDatabase()
        }
    }

    @Test
    fun deactivatedPersistedActor_readAccessLogsPermissionDeniedAudit_andStaysFailClosed() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryV3Database(context)
        val container = AppContainer(context = context, databaseOverride = db)
        val recoveryHolder = DatabaseHolder(context = context, initialDatabase = db)
        try {
            val (storeId, owner) = setupStore(container)
            val clerk = createUser(container, storeId, owner, "clk_read_audit", "أمين مخزن للقراءة", UserRole.INVENTORY_CLERK)
            val catalog = container.manageCatalogUseCase
            val pcs = (catalog.getUnits(owner, storeId) as AppResult.Success).data.first { it.code == "PCS" }

            val product = (catalog.createProduct(
                owner,
                CreateProductRequest(
                    storeId = storeId,
                    sku = "RD-AUD-1",
                    name = "منتج فحص تدقيق القراءة",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("100.00"),
                    barcodes = listOf(BarcodeInput(pcs.unitId, "628555000001", isPrimary = true))
                )
            ) as AppResult.Success).data

            // تعطيل أمين المخزن في قاعدة البيانات مع الاحتفاظ بنسخة قديمة في الذاكرة تحمل isActive = true
            assertTrue(container.manageUsersUseCase.toggleUserActiveStatus(storeId, owner, clerk) is AppResult.Success)
            assertTrue("Stale in-memory UserAccount still has isActive = true", clerk.isActive)

            val deniedBefore = container.auditLogRepository.observeLogs(owner, storeId).first()
                .count { it.action == AuditAction.PERMISSION_DENIED && it.actorUserId == clerk.userId }

            val readResults = listOf(
                catalog.getCategories(clerk, storeId),
                catalog.getUnits(clerk, storeId),
                catalog.getProductById(clerk, storeId, product.productId),
                catalog.getProductLockInfo(clerk, storeId, product.productId),
                catalog.getUnitConversions(clerk, storeId, product.productId),
                catalog.getBarcodes(clerk, storeId, product.productId),
                catalog.findProductByBarcode(clerk, storeId, "628555000001")
            )
            for (res in readResults) {
                assertTrue("Stale deactivated actor read must fail closed with PERMISSION_DENIED: $res", res is AppResult.Error && res.code == AppErrorCode.PERMISSION_DENIED)
            }

            val deniedLogs = container.auditLogRepository.observeLogs(owner, storeId).first()
                .filter { it.action == AuditAction.PERMISSION_DENIED && it.actorUserId == clerk.userId }
            assertEquals("Every denied read by deactivated persisted actor must write a PERMISSION_DENIED audit log", deniedBefore + 7, deniedLogs.size)
            assertTrue(deniedLogs.all { it.entityType == AuditEntityType.PRODUCT })

            // التحقق من بقاء الرفض Fail-Closed بـ CRITICAL_RECOVERY_UNVERIFIED إذا كانت بوابة التعافي مفعلة
            val recoveryRepo = CatalogRepositoryImpl(recoveryHolder)
            recoveryHolder.markRecoveryUnverified()
            val duringRecovery = recoveryRepo.getCategories(clerk, storeId)
            assertTrue(duringRecovery is AppResult.Error && duringRecovery.code == AppErrorCode.CRITICAL_RECOVERY_UNVERIFIED)
        } finally {
            recoveryHolder.closeForShutdown()
            container.closeDatabase()
        }
    }

    @Test
    fun archiveUnarchive_interactionAndConcurrencyWithPostStockMovement_preservesLedgerIntegrity() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "u7a_archive_stock_concurrency_test.db"
        cleanupDbFamily(context, dbName)
        val db = createDiskV3Database(context, dbName)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container, storeName = "متجر أرشفة وحركة", ownerUsername = "owner_arc_stk")
            val catalog = container.manageCatalogUseCase
            val inventory = container.inventoryRepository
            val wh = inventory.getDefaultWarehouse(storeId)!!
            val pcs = (catalog.getUnits(owner, storeId) as AppResult.Success).data.first { it.code == "PCS" }

            // 1. صنف متتبع للصلاحية بدفعة صالحة وأخرى منتهية الصلاحية
            val trackedProduct = (catalog.createProduct(
                owner,
                CreateProductRequest(
                    storeId = storeId,
                    sku = "ARC-STK-01",
                    name = "لبن طازج",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("300.00"),
                    trackExpiry = true
                )
            ) as AppResult.Success).data

            assertTrue(
                inventory.postStockMovement(
                    actor = owner,
                    request = PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.OPENING_BALANCE,
                        referenceType = "OPENING",
                        referenceId = "OP-ARC-1",
                        idempotencyKey = "IDEMP-OP-ARC-1",
                        lines = listOf(
                            StockMovementLineInput(
                                productId = trackedProduct.productId,
                                inputUnitId = pcs.unitId,
                                inputQty = BigDecimal("10"),
                                inputUnitCostInSourceCurrency = BigDecimal("200.00"),
                                batchNumber = "B-VALID",
                                expiryDateEpochDay = 30000L
                            ),
                            StockMovementLineInput(
                                productId = trackedProduct.productId,
                                inputUnitId = pcs.unitId,
                                inputQty = BigDecimal("5"),
                                inputUnitCostInSourceCurrency = BigDecimal("200.00"),
                                batchNumber = "B-EXPIRED",
                                expiryDateEpochDay = 1000L
                            )
                        )
                    )
                ) is AppResult.Success
            )

            // أرشفة الصنف عبر CatalogRepository
            assertTrue(catalog.archiveProduct(owner, storeId, trackedProduct.productId) is AppResult.Success)

            // (أ) رفض SALE_OUT و PURCHASE_IN بعد الأرشفة
            val archivedSale = inventory.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "SALE",
                    referenceId = "SL-ARC-DENY",
                    idempotencyKey = "IDEMP-SL-ARC-DENY",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = trackedProduct.productId,
                            inputUnitId = pcs.unitId,
                            inputQty = BigDecimal("1")
                        )
                    )
                )
            )
            assertTrue("SALE_OUT on archived product must fail: $archivedSale", archivedSale is AppResult.Error && archivedSale.code == AppErrorCode.VALIDATION_ERROR)

            val archivedPurchase = inventory.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-ARC-DENY",
                    idempotencyKey = "IDEMP-PO-ARC-DENY",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = trackedProduct.productId,
                            inputUnitId = pcs.unitId,
                            inputQty = BigDecimal("4"),
                            inputUnitCostInSourceCurrency = BigDecimal("210.00"),
                            batchNumber = "B-NEW",
                            expiryDateEpochDay = 31000L
                        )
                    )
                )
            )
            assertTrue("PURCHASE_IN on archived product must fail: $archivedPurchase", archivedPurchase is AppResult.Error && archivedPurchase.code == AppErrorCode.VALIDATION_ERROR)

            // (ب) استمرار السماح بـ DAMAGE_OUT و EXPIRY_OUT لتصفية الأرصدة التالفة/المنتهية على الصنف المؤرشف
            val archivedDamage = inventory.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.DAMAGE_OUT,
                    referenceType = "DMG",
                    referenceId = "DMG-ARC-1",
                    idempotencyKey = "IDEMP-DMG-ARC-1",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = trackedProduct.productId,
                            inputUnitId = pcs.unitId,
                            inputQty = BigDecimal("2"),
                            batchNumber = "B-VALID",
                            expiryDateEpochDay = 30000L
                        )
                    )
                )
            )
            assertTrue("DAMAGE_OUT on archived product must remain allowed: $archivedDamage", archivedDamage is AppResult.Success)

            val archivedExpiry = inventory.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.EXPIRY_OUT,
                    referenceType = "EXP",
                    referenceId = "EXP-ARC-1",
                    idempotencyKey = "IDEMP-EXP-ARC-1",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = trackedProduct.productId,
                            inputUnitId = pcs.unitId,
                            inputQty = BigDecimal("5"),
                            batchNumber = "B-EXPIRED",
                            expiryDateEpochDay = 1000L
                        )
                    )
                )
            )
            assertTrue("EXPIRY_OUT on archived product must remain allowed: $archivedExpiry", archivedExpiry is AppResult.Success)

            // (ج) إلغاء الأرشفة عبر CatalogRepository -> عودة السماح بالشراء والبيع
            assertTrue(catalog.unarchiveProduct(owner, storeId, trackedProduct.productId) is AppResult.Success)

            val purchaseAfterUnarchive = inventory.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.PURCHASE_IN,
                    referenceType = "PO",
                    referenceId = "PO-UNARC-1",
                    idempotencyKey = "IDEMP-PO-UNARC-1",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = trackedProduct.productId,
                            inputUnitId = pcs.unitId,
                            inputQty = BigDecimal("4"),
                            inputUnitCostInSourceCurrency = BigDecimal("220.00"),
                            batchNumber = "B-VALID",
                            expiryDateEpochDay = 30000L
                        )
                    )
                )
            )
            assertTrue("PURCHASE_IN after unarchive must succeed: $purchaseAfterUnarchive", purchaseAfterUnarchive is AppResult.Success)

            val saleAfterUnarchive = inventory.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "SALE",
                    referenceId = "SL-UNARC-1",
                    idempotencyKey = "IDEMP-SL-UNARC-1",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = trackedProduct.productId,
                            inputUnitId = pcs.unitId,
                            inputQty = BigDecimal("3")
                        )
                    )
                )
            )
            assertTrue("SALE_OUT after unarchive must succeed: $saleAfterUnarchive", saleAfterUnarchive is AppResult.Success)

            val reconTracked = (inventory.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, trackedProduct.productId) as AppResult.Success).data
            assertTrue("Tracked product ledger must remain consistent", reconTracked.isConsistent)
            assertEquals(0, BigDecimal("9").compareTo(reconTracked.storedQty))

            // (د) تزامن archiveProduct مع عدة عمليات postStockMovement(SALE_OUT) متوازية
            val raceProduct = (catalog.createProduct(
                owner,
                CreateProductRequest(
                    storeId = storeId,
                    sku = "ARC-RACE-02",
                    name = "منتج سباق الأرشفة",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("100.00"),
                    trackExpiry = false
                )
            ) as AppResult.Success).data

            assertTrue(
                inventory.postStockMovement(
                    actor = owner,
                    request = PostStockMovementRequest(
                        storeId = storeId,
                        warehouseId = wh.warehouseId,
                        movementType = StockMovementType.OPENING_BALANCE,
                        referenceType = "OPENING",
                        referenceId = "OP-RACE-2",
                        idempotencyKey = "IDEMP-OP-RACE-2",
                        lines = listOf(
                            StockMovementLineInput(
                                productId = raceProduct.productId,
                                inputUnitId = pcs.unitId,
                                inputQty = BigDecimal("20"),
                                inputUnitCostInSourceCurrency = BigDecimal("60.00")
                            )
                        )
                    )
                ) is AppResult.Success
            )

            val barrier = CompletableDeferred<Unit>()
            val (archiveResult, saleResults) = withContext(Dispatchers.IO) {
                val archiveJob = async {
                    barrier.await()
                    catalog.archiveProduct(owner, storeId, raceProduct.productId)
                }
                val saleJobs = (1..6).map { idx ->
                    async {
                        barrier.await()
                        inventory.postStockMovement(
                            actor = owner,
                            request = PostStockMovementRequest(
                                storeId = storeId,
                                warehouseId = wh.warehouseId,
                                movementType = StockMovementType.SALE_OUT,
                                referenceType = "SALE",
                                referenceId = "SL-RACE-$idx",
                                idempotencyKey = "IDEMP-SL-RACE-$idx",
                                lines = listOf(
                                    StockMovementLineInput(
                                        productId = raceProduct.productId,
                                        inputUnitId = pcs.unitId,
                                        inputQty = BigDecimal("2")
                                    )
                                )
                            )
                        )
                    }
                }
                barrier.complete(Unit)
                archiveJob.await() to saleJobs.awaitAll()
            }

            assertTrue("Concurrent archiveProduct must succeed: $archiveResult", archiveResult is AppResult.Success)
            var succeededSales = 0
            for (res in saleResults) {
                when (res) {
                    is AppResult.Success -> succeededSales++
                    is AppResult.Error -> assertEquals(
                        "Rejected concurrent SALE_OUT must fail cleanly with VALIDATION_ERROR: $res",
                        AppErrorCode.VALIDATION_ERROR,
                        res.code
                    )
                }
            }

            val raceProductAfter = (catalog.getProductById(owner, storeId, raceProduct.productId) as AppResult.Success).data!!
            assertTrue(raceProductAfter.isArchived)
            assertFalse(raceProductAfter.isActive)

            val reconRace = (inventory.verifyLedgerReconciliation(owner, storeId, wh.warehouseId, raceProduct.productId) as AppResult.Success).data
            assertTrue("Ledger reconciliation after archive/sale concurrency must be 100% consistent", reconRace.isConsistent)
            val expectedRemaining = BigDecimal("20").subtract(BigDecimal(succeededSales * 2))
            assertEquals(0, expectedRemaining.compareTo(reconRace.storedQty))

            // أي بيع لاحق بعد اكتمال الأرشفة يجب أن يُرفض حتماً
            val postRaceSale = inventory.postStockMovement(
                actor = owner,
                request = PostStockMovementRequest(
                    storeId = storeId,
                    warehouseId = wh.warehouseId,
                    movementType = StockMovementType.SALE_OUT,
                    referenceType = "SALE",
                    referenceId = "SL-POST-RACE",
                    idempotencyKey = "IDEMP-SL-POST-RACE",
                    lines = listOf(
                        StockMovementLineInput(
                            productId = raceProduct.productId,
                            inputUnitId = pcs.unitId,
                            inputQty = BigDecimal("1")
                        )
                    )
                )
            )
            assertTrue(postRaceSale is AppResult.Error && postRaceSale.code == AppErrorCode.VALIDATION_ERROR)
        } finally {
            container.closeDatabase()
            cleanupDbFamily(context, dbName)
        }
    }

    @Test
    fun primaryBarcode_concurrentAssignmentKeepsSinglePrimary_andDeletingPrimaryLeavesCleanState() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "u7a_primary_barcode_concurrency_test.db"
        cleanupDbFamily(context, dbName)
        val db = createDiskV3Database(context, dbName)
        val container = AppContainer(context = context, databaseOverride = db)
        try {
            val (storeId, owner) = setupStore(container, storeName = "متجر تزامن الباركود", ownerUsername = "owner_brc_conc")
            val catalog = container.manageCatalogUseCase
            val units = (catalog.getUnits(owner, storeId) as AppResult.Success).data
            val pcs = units.first { it.code == "PCS" }
            val ctn = units.first { it.code == "CTN" }

            val product = (catalog.createProduct(
                owner,
                CreateProductRequest(
                    storeId = storeId,
                    sku = "BRC-CONC-1",
                    name = "قهوة يمنية محمصة",
                    baseUnitId = pcs.unitId,
                    defaultSalePrice = BigDecimal("1800.00"),
                    additionalConversions = listOf(
                        AdditionalUnitConversionInput(ctn.unitId, BigDecimal("12"), BigDecimal("21000.00"))
                    ),
                    barcodes = listOf(
                        BarcodeInput(pcs.unitId, "628444000001", isPrimary = true),
                        BarcodeInput(ctn.unitId, "628444000002", isPrimary = false)
                    )
                )
            ) as AppResult.Success).data

            val initialBarcodes = (catalog.getBarcodes(owner, storeId, product.productId) as AppResult.Success).data
            val b1 = initialBarcodes.first { it.barcode == "628444000001" }
            val b2 = initialBarcodes.first { it.barcode == "628444000002" }

            // 1. سباق متزامن على Dispatchers.IO بين setPrimaryBarcode و addBarcode(isPrimary = true)
            val barrier = CompletableDeferred<Unit>()
            val allResults = withContext(Dispatchers.IO) {
                val setPrimaryJobs = listOf(
                    async {
                        barrier.await()
                        catalog.setPrimaryBarcode(owner, storeId, product.productId, b1.barcodeId)
                    },
                    async {
                        barrier.await()
                        catalog.setPrimaryBarcode(owner, storeId, product.productId, b2.barcodeId)
                    },
                    async {
                        barrier.await()
                        catalog.setPrimaryBarcode(owner, storeId, product.productId, b1.barcodeId)
                    },
                    async {
                        barrier.await()
                        catalog.setPrimaryBarcode(owner, storeId, product.productId, b2.barcodeId)
                    }
                )
                val addPrimaryJobs = (3..6).map { idx ->
                    async {
                        barrier.await()
                        catalog.addBarcode(
                            owner,
                            AddBarcodeRequest(
                                storeId = storeId,
                                productId = product.productId,
                                unitId = if (idx % 2 == 0) ctn.unitId else pcs.unitId,
                                barcode = "62844400000$idx",
                                isPrimary = true
                            )
                        )
                    }
                }
                barrier.complete(Unit)
                setPrimaryJobs.awaitAll() + addPrimaryJobs.awaitAll()
            }

            assertTrue("All concurrent primary barcode operations must succeed: $allResults", allResults.all { it is AppResult.Success })

            val barcodesAfterRace = (catalog.getBarcodes(owner, storeId, product.productId) as AppResult.Success).data
            assertEquals("Expected all 6 unique barcodes to be persisted", 6, barcodesAfterRace.size)
            assertEquals("Exactly ONE barcode must remain isPrimary == true after concurrent assignments", 1, barcodesAfterRace.count { it.isPrimary })

            // 2. حذف الباركود الأساسي الحالي -> عدم بقاء أي صف تالف، وبقاء الصنف بلا باركود أساسي بوضوح مع إمكانية تعيين بديل
            val currentPrimary = barcodesAfterRace.single { it.isPrimary }
            val delPrimaryRes = catalog.deleteBarcode(owner, storeId, product.productId, currentPrimary.barcodeId)
            assertTrue("Deleting current primary barcode must succeed: $delPrimaryRes", delPrimaryRes is AppResult.Success)
            assertNull((catalog.findProductByBarcode(owner, storeId, currentPrimary.barcode) as AppResult.Success).data)

            val barcodesAfterDelete = (catalog.getBarcodes(owner, storeId, product.productId) as AppResult.Success).data
            assertEquals(5, barcodesAfterDelete.size)
            assertEquals("After deleting the primary barcode, 0 barcodes remain primary until explicitly promoted", 0, barcodesAfterDelete.count { it.isPrimary })
            assertTrue(barcodesAfterDelete.none { it.barcodeId == currentPrimary.barcodeId })

            // الترقية اللاحقة لباركود آخر كأساسي تعمل بسلام وتعيد count { isPrimary } == 1
            val replacement = barcodesAfterDelete.first()
            assertTrue(catalog.setPrimaryBarcode(owner, storeId, product.productId, replacement.barcodeId) is AppResult.Success)
            val barcodesAfterPromote = (catalog.getBarcodes(owner, storeId, product.productId) as AppResult.Success).data
            assertEquals(1, barcodesAfterPromote.count { it.isPrimary })
            assertEquals(replacement.barcodeId, barcodesAfterPromote.single { it.isPrimary }.barcodeId)
        } finally {
            container.closeDatabase()
            cleanupDbFamily(context, dbName)
        }
    }
}

