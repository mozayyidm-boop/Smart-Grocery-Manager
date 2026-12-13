# حالة المشروع — مدير البقالة الذكي (Smart Grocery Manager)

> **تاريخ التحديث:** 2026-12-11  
> **معرّف التطبيق (`applicationId`):** `com.aistudio.smartgrocery.mkrvtx`  
> **حزمة المصدر (`namespace`):** `com.example`  
> **إعدادات SDK / الإصدار في `app/build.gradle.kts`:** `minSdk = 24`, `targetSdk = 36`, `versionCode = 1`, `versionName = "1.0.0-phase1"` *(ملاحظة: لم يُرقَّ `versionName` بعد في Gradle رغم تطور المخطط إلى الإصدار 3)*  
> **المرحلة الحالية:** المرحلة `7.2` — تم إغلاق الوحدات **`U1` و`U2` و`U3` و`U4` (بعد تصحيح `U4-R2`) و`U5` و`U6` (`APPROVED WITH NON-CRITICAL NOTES`) و`U7-A` (`Catalog Foundation` — `CLOSED / ACCEPTED`) و`U7-B1` (`CatalogUiState + CatalogViewModel + Acceptance Tests` — `CLOSED / ACCEPTED` بعد `R2` والتدقيق الجنائي `R3`) و`U7-B2` (`CatalogScreen + CatalogDialogs + Navigation + Acceptance Tests` — `CLOSED / ACCEPTED` بعد التدقيق الجنائي `R1`) و`U7-C` (`POS Barcode Input Wiring` — `CLOSED / ACCEPTED` بعد `R2` وإعادة التدقيق الجنائي `R3`) رسمياً**، وبذلك تكتمل **`Phase 7.2-U7` بالكامل (`U7-A + U7-B1 + U7-B2 + U7-C`)**. حالة المرحلة التالية: **`Phase 7.2-U8: NOT STARTED`** وبانتظار تفويض مستقل.  
> **حالة `Phase 7.1-C.8-R2`:** منفّذة برمجياً ومغطاة بملفات اختبارات ناجحة، لكنها **غير مُغلقة نهائياً بعد وبانتظار التدقيق المستقل والاعتماد الرسمي**.

---

## 1. البنية الفعلية الحالية للمشروع (Verified Current Architecture on Disk)

تطبيق Android أصلي بلغة **Kotlin** وواجهة **Jetpack Compose** (Material 3) بنمط **Clean Architecture + MVVM** مع دعم كامل للغة العربية واتجاه **RTL** والعمل المحلي أولاً (**Offline-First**) عبر **Room + SQLite (WAL Mode)**.

إجمالي الملفات البرمجية المتحقَّق منها فعلياً على القرص:
- **`app/src/main/java/com/example/`:** **83 ملف Kotlin إنتاجياً** *(بإضافة 4 ملفات أساس الدليل في `U7-A`: `CatalogDao.kt`, `CatalogRepository.kt`, `CatalogRepositoryImpl.kt`, `ManageCatalogUseCase.kt`، وملفي طبقة الحالة في `U7-B1`: `CatalogUiState.kt`, `CatalogViewModel.kt`، وملفي واجهات Compose في `U7-B2`: `CatalogScreen.kt`, `CatalogDialogs.kt`)*.
- **`app/src/test/java/com/example/`:** **21 ملف Kotlin** (**20** ملف اختبار سجّلت في تقارير التحقق السابقة خلال `Phase 7.2-U7-C-R2` إجمالي **267** اختباراً عبر **22** فئة اختبار / ملف JUnit XML موزعة على خمس دفعات غير متداخلة + ملف مساعد `TestSmartGroceryApplication.kt`؛ منقولة من تقارير التحقق السابقة ولم يُعَد تشغيل الاختبارات أو البناء خلال الإغلاق التوثيقي الحالي).
- **`app/schemas/com.example.data.local.database.SmartGroceryDatabase/`:** **3 ملفات مخطط مُصدَّرة** (`1.json`, `2.json`, `3.json`).
- **`app/src/main/res/xml/`:** ملفا قواعد استثناء النسخ الاحتياطي السحابي ونقل الأجهزة (`backup_rules.xml`, `data_extraction_rules.xml`).

```text
app/src/main/java/com/example/ (83 Kotlin files)
├── MainActivity.kt                           # نقطة الدخول، Edge-to-Edge، والسمة التفاعلية
├── SmartGroceryApplication.kt                # تهيئة AppContainer وتشغيل التحقق غير المتزامن للإقلاع
├── di/ (1)
│   └── AppContainer.kt                       # حقن الاعتماديات اليدوي (Constructor Injection) + كشف currentEpochDayProvider
├── core/ (6)
│   ├── feedback/FeedbackManager.kt           # ناقل موحد لرسائل النجاح والخطأ والتنبيه
│   ├── money/Money.kt                        # نوع مالي دقيق مبني على BigDecimal فقط
│   ├── result/AppResult.kt                   # نتائج موحدة Success / Error ورموز أخطاء
│   ├── security/PinHasher.kt                 # اشتقاق PBKDF2-HMAC-SHA256 (100,000 دورة، نطاق 10k..1M) وتوافق ترقية SHA-256 القديم
│   ├── storage/StoreLogoStorage.kt           # حفظ وإدارة شعار المتجر محلياً
│   └── util/ArabicFormatters.kt              # تنسيق العملات والكميات والتواريخ (بما فيها formatEpochDay المتوافقة مع minSdk 24 دون java.time) وتوليد المعرفات
├── domain/ (18)
│   ├── inventory/ (2)                        # WacCalculator.kt (محرك WAC), FefoAllocator.kt (محرك تخصيص FEFO النقي — U2)
│   ├── model/ (8)                            # Store, Currency, UserAccount, UserRole, AppSettings, AuditLog, BackupMetadata, InventoryModels
│   ├── repository/ (3)                       # Repositories.kt (الأساسية), InventoryRepositories.kt (المخزون والمستودعات واستعلامات FEFO), CatalogRepository.kt (U7-A)
│   └── usecase/ (5)                          # InitializeStoreUseCase, ManageUsersUseCase, UpdateStoreAndSettingsUseCase, BackupRestoreUseCase, ManageCatalogUseCase (U7-A)
├── data/ (19)
│   ├── backup/ (3)
│   │   ├── BackupSerializer.kt               # تسلسل/فك تسلسل JSON لـ 17 جدولاً + تحقق SHA-256
│   │   ├── RecoveryJournalManager.kt         # سجل التعافي (STAGE_VERIFIED / RESTORE_COMMITTED) وفحص WAL المعزول
│   │   └── StagedAtomicRestoreEngine.kt      # محرك الاستعادة الذرية على مرحلتين مع التحقق الكامل بعد الاستبدال
│   ├── local/
│   │   ├── dao/ (3)                          # CoreDaos.kt (6 DAOs), InventoryDaos.kt (5 DAOs), CatalogDao.kt (1 DAO — U7-A)
│   │   ├── database/ (5)                     # SmartGroceryDatabase.kt (v3), DatabaseMigrations.kt (1->2, 2->3),
│   │   │                                     # DatabaseHolder.kt (بوابة الإقلاع غير المتزامنة), InventorySchemaTriggers.kt (16 Trigger), Converters.kt
│   │   ├── entity/ (2)                       # CoreEntities.kt (7 جداول), InventoryEntities.kt (10 جداول)
│   │   └── security/ (1)                     # OwnerRecoveryVerifierStore.kt (AES-256-GCM + Key Ratchet v3)
│   ├── mapper/ (2)                           # EntityMappers.kt, InventoryMappers.kt
│   └── repository/ (3)                       # RepositoryImpls.kt (الأساسية + Path A/B + ترقية PIN بـ CAS), InventoryRepositoryImpl.kt, CatalogRepositoryImpl.kt (U7-A)
└── ui/ (37)
    ├── theme/ (4)                            # Color.kt, DesignTokens.kt, Theme.kt, Type.kt
    ├── components/ (7)                       # ErpButtons, ErpCards, ErpDataTable, ErpDialogs, ErpFeedbackHost, ErpTextFields, StoreConfigSections
    ├── navigation/ (2)                       # AppRoute.kt (مع AppRoute.CATALOG), AppNavGraph.kt
    └── screens/ (24)                         # Splash (2), StoreSetup (2), Dashboard (2), Users (2), AuditLog (2),
                                              # Backup (2), Settings (2), Pos (2 — U6 + U7-C), Inventory (2 — U6 + مدخل الدليل في U7-B2),
                                              # Catalog (4 — U7-B1 + U7-B2: CatalogUiState, CatalogViewModel, CatalogScreen, CatalogDialogs), MoreMenuScreen (1), ErpModuleScreens (1)
```

---

## 2. بنية قاعدة البيانات الفعلية (Room / SQLite Schema v3)

- **اسم ملف القاعدة:** `smart_grocery_erp.db`
- **إصدار المخطط الحالي:** `DatabaseMigrations.CURRENT_VERSION = 3`
- **تصدير المخطط:** `exportSchema = true` مع توفر الملفات الفعلية:
  - `app/schemas/com.example.data.local.database.SmartGroceryDatabase/1.json`
  - `app/schemas/com.example.data.local.database.SmartGroceryDatabase/2.json`
  - `app/schemas/com.example.data.local.database.SmartGroceryDatabase/3.json`
- **الترحيلات الصريحة (`DatabaseMigrations.ALL_MIGRATIONS`):**
  1. `MIGRATION_1_2` (من الإصدار `1` إلى `2`)
  2. `MIGRATION_2_3` (من الإصدار `2` إلى `3`)
- **وضع التسجيل:** `JournalMode.WRITE_AHEAD_LOGGING` مع `integrityCallback()` لتثبيت جميع مشغّلات السلامة (Triggers) تلقائياً.

### الجداول الـ 17 (Room Entities)

| المجموعة | الملف المصدر | عدد الجداول | أسماء الجداول الفعلية (`tableName`) |
|---|---|---|---|
| **الجداول الأساسية (Core)** | `CoreEntities.kt` | **7** | `stores`, `store_currencies`, `exchange_rate_history`, `user_accounts`, `app_settings`, `audit_logs`, `backup_records` |
| **جداول المخزون (Inventory)** | `InventoryEntities.kt` | **10** | `warehouses`, `product_categories`, `units_of_measure`, `products`, `product_unit_conversions`, `product_barcodes`, `stock_balances`, `stock_movements`, `stock_movement_lines`, `product_batches` |
| **الإجمالي** | — | **17 جدولاً** | معزولة بـ `store_id` وبتمثيل نصي دقيق لـ `BigDecimal` عبر `Converters.kt` |

### واجهات الوصول للبيانات (12 DAOs)
- **في `CoreDaos.kt` (6 DAOs):** `StoreDao`, `CurrencyDao`, `UserDao`, `SettingsDao`, `AuditLogDao`, `BackupRecordDao`.
- **في `InventoryDaos.kt` (5 DAOs):** `WarehouseDao`, `ProductCategoryDao`, `UnitOfMeasureDao`, `ProductDao`, `StockLedgerDao`.
- **في `CatalogDao.kt` (1 DAO — `Phase 7.2-U7-A`):** `CatalogDao` لإدارة دليل الأصناف والتصنيفات والوحدات والتحويلات والباركود معزولاً عن `InventoryRepositoryImpl`.

### مشغّلات سلامة SQLite (16 Trigger في `InventorySchemaTriggers.kt`)
1. `trg_warehouses_single_default_insert` / `trg_warehouses_single_default_update` — ضمان مستودع افتراضي واحد فقط لكل متجر.
2. `trg_sm_no_update` / `trg_sm_no_delete` — منع تعديل أو حذف رؤوس حركات المخزون (`stock_movements`) لفرض طبيعة Append-Only.
3. `trg_sml_no_update` / `trg_sml_no_delete` — منع تعديل أو حذف سطور حركات المخزون (`stock_movement_lines`).
4. `trg_sml_validate_insert` — التحقق من صحة سطر الحركة عند الإدراج.
5. `trg_sb_validate_insert` / `trg_sb_validate_update` — التحقق من صحة أرصدة المخزون (`stock_balances`) ومنع القيم السالبة أو غير المتسقة.
6. `trg_sb_no_delete_with_history` — منع حذف رصيد مخزون له سجل حركات تاريخي.
7. `trg_products_no_delete_with_ledger` — منع حذف صنف مرتبط بسجل حركات مخزنية.
8. `trg_batches_no_negative_insert` / `trg_batches_no_negative_update` — منع الكميات السالبة في جدول الدفعات (`product_batches`).
9. `trg_stores_lock_base_currency_update` — قفل العملة الأساسية للمتجر ضد التغيير غير المصرّح به.
10. `trg_store_currencies_lock_base_insert` / `trg_store_currencies_lock_base_update` — حماية اتساق العملة الأساسية في `store_currencies`.

---

## 3. حالة المرحلة `7.1-C.8-R2` وحالة الاعتماد والتدقيق

> **الحالة المعتمدة بدقة:** **منفّذة برمجياً على القرص ومغطاة باختبارات مكتوبة، لكنها غير مُغلقة نهائياً بعد — بانتظار التدقيق المستقل والاعتماد الرسمي (Pending Independent Audit & Sign-Off).**  
> لا يجوز اعتبار المرحلة `7.1-C.8-R2` مُغلقة نهائياً قبل صدور قرار تدقيق مستقل معتمد.

### ما تم تنفيذه فعلياً في الكود على القرص ضمن `7.1-C.8-R2`
1. **آلة حالات Key Ratchet في `OwnerRecoveryVerifierStore.kt`:**
   - تشفير `AES-256-GCM` عبر `AndroidKeyStore` مع AAD ديناميكي وتنسيق الحمولة `PAYLOAD_FORMAT_VERSION_V3` (مع دعم قراءة `V2`).
   - آلة حالات جيلية صريحة (`RatchetPhase`: `PREPARED` -> `COMMITTED` -> `CLEANUP_PENDING`) بملفات حالة منفصلة (`.s1_prepared`, `.s2_committed`, `.s3_cleanup_pending`) وتقدم تلقائي (`Roll-Forward`) عند الانقطاع لحذف المفتاح السابق ومنع هجمات التراجع الجيلي (Generation Rollback).
2. **بوابة الإقلاع غير المتزامنة وإغلاق نافذة السباق في `DatabaseHolder.kt`:**
   - حالة إقلاع تفاعلية `StartupVerificationState` (`VERIFYING`, `READY`, `RECOVERY_UNVERIFIED`) تمنع فتح أو قراءة القاعدة قبل إتمام التحقق من سجل التعافي، وتلغي تدفقات Room تلقائياً عند التبديل (`combine(epochFlow, isSwapping, startupState)`).
3. **سجل التعافي والاستعادة الذرية والتحقق من WAL (`RecoveryJournalManager.kt` و`StagedAtomicRestoreEngine.kt`):**
   - حالتا السجل `STAGE_VERIFIED` و`RESTORE_COMMITTED`.
   - فحص فعلي معزول للقاعدة الحية (بما يشمل WAL إن وُجد) للتحقق من الترويسة، `integrity_check`، `foreign_key_check`، ووجود المشغّلات الـ 16 قبل إعلان نجاح الاستعادة أو تنظيف السجل.
4. **أمن المصادقة وإعادة تأسيس المالك (`PinHasher.kt` و`RepositoryImpls.kt`):**
   - `PBKDF2-HMAC-SHA256` افتراضياً بـ `100,000` دورة مع حدود صارمة (`10,000..1,000,000`).
   - ترقية ذرية (CAS) لبصمات `Salted SHA-256` القديمة عند نجاح التحقق، ومسارات إعادة التأسيس المصادق عليها (Path A / Path B).
5. **عزل النسخ الاحتياطي التلقائي للنظام (`AndroidManifest.xml`, `backup_rules.xml`, `data_extraction_rules.xml`):**
   - تعيين `android:allowBackup="false"` في `AndroidManifest.xml` واستثناء نطاقات `database` و`file` و`sharedpref` بالكامل من `cloud-backup` و`device-transfer`.

### ما لم يُغلق أو لم يُتحقق منه بعد في `7.1-C.8-R2`
- **لم يصدر بعد تقرير تدقيق مستقل مُعتمد لإغلاق `7.1-C.8-R2` نهائياً.**
- **لم تُجرَ اختبارات على جهاز Android فعلي** (لأن بيئة التنفيذ لا توفر جهازاً فعلياً أو ADB)، ويشمل ذلك: `AndroidKeyStore` داخل TEE/StrongBox الحقيقي، اختبارات `bmgr` / D2D الفعلية، اختبارات فقدان الطاقة على نظام ملفات `ext4`/`f2fs`، وفحص `StrictMode` على عتاد حقيقي.

---

## 4. السياسات والقرارات المحاسبية والمخزنية المعتمدة (التمييز الصارم بين القرار المعتمد والكود الفعلي)

### 4.1 تقييم المخزون: المتوسط المرجح المتحرك (`WAC`)
- **القرار المعتمد:** **Moving Weighted Average Cost (`WAC`)** هو أسلوب تقييم المخزون **الوحيد المعتمد** في النظام.
- **الحالة الفعلية في الكود:** **منفّذ فعلياً في الكود** داخل `WacCalculator.kt` ومُدمج في `InventoryRepositoryImpl.kt` ومحمي بمشغّلات SQLite:
  - دقة الحساب عبر `BigDecimal` فقط (`QTY_SCALE = 4`, `VALUE_SCALE = 2`, `WAC_SCALE = 6`, `RATE_SCALE = 6`, `RoundingMode.HALF_UP`, `MathContext(24, HALF_UP)`).
  - منع الرصيد السالب، استيعاب فروق التقريب عند التصفير الكامل للكمية، وإعادة احتساب حتمية.
  - **السياسة المحاسبية المعتمدة عند تقسيم FEFO (`Phase 7.2-U5`):** يُطبَّق `WacCalculator.applyOutbound` (`RoundingMode.HALF_UP` لمنزلتين عشريتين لتكلفة السطر و6 منازل لـ `WAC`) بشكل متسلسل **لكل قطعة مقسّمة** وفق تسلسل `ledgerSeq` لضمان تطابق إعادة البناء الحتمية `WacCalculator.rebuildDeterministically`. قد يُحدث هذا التقسيم فرق تقريب طفيف (`±0.01` لكل قطعة إضافية) بين تكلفة البضاعة المباعة (`COGS`) وقيمة المخزون المتبقي في نهاية الفترة المحاسبية مقارنةً ببيع الكمية كسطر واحد، غير أن هذا الفرق **يُمتص ذاتياً بالكامل عند تصفير الرصيد (`qtyAfter == 0`)** بحيث يعود الرصيد إلى `Q = 0.0000` و`V = 0.00` و`WAC = 0.000000` دون أي كسور يتيمة.

### 4.2 ترتيب صرف الدفعات: `FEFO` (الأقرب انتهاءً للصلاحية يُصرف أولاً)
- **القرار المعتمد:** اعتماد قاعدة **FEFO (First-Expired, First-Out)** لترتيب صرف الدفعات للأصناف ذات الصلاحية مع إبقاء **WAC** طريقة التقييم المحاسبي الوحيدة.
- **الحالة الفعلية في الكود (تمييز دقيق):**
  - **موجود ومنفّذ حالياً على القرص (`U2` و`U3` و`U5` و`U6`):**
    - محرك التخصيص النقي `FefoAllocator.kt` (`U2`) المغطى بـ 45 اختبار وحدة (`FefoAllocatorTest.kt`).
    - طبقة استعلامات FEFO وتخطيط التخصيص وفحص اتساق الدفعات (`getAllBatchesForProductFefo`, `getValidBatchesForProductFefo`, `getExpiredBatchesForProduct`, `planFefoAllocation`, `checkProductBatchConsistency`) في `InventoryRepositoryImpl.kt` و`InventoryDaos.kt` (`U3`) المغطاة بـ 20 اختباراً (`Phase72U3FefoBatchQueryTest.kt`).
    - التخصيص التلقائي لدفعات FEFO داخل `SALE_OUT` (Automatic FEFO Allocation / Multi-Batch Splitting) في `InventoryRepositoryImpl.kt` (`U5`)، بما يشمل التزامن مع السطور الصريحة في الحركة نفسها، حارس دقة `inputQty` قبل Idempotency، ومعالجة تصادم `NULL` بالبديل B، والمغطى بـ 17 اختباراً (`Phase72U5FefoSaleAutoAllocationTest.kt`).
    - تكامل FEFO التشغيلي مع شاشتي نقطة البيع (`PosScreen`/`PosViewModel`) والمخزون (`InventoryScreen`/`InventoryViewModel`) (`U6` — معتمدة بحالة `APPROVED WITH NON-CRITICAL NOTES`)، بمبدأ Fail-Closed لمعاينات الأصناف المتتبعة للصلاحية، وتجميد `PendingSalePayload` وإعادة المحاولة الحرفية (`Verbatim Retry`)، وحماية `SessionScopeKey` و`Recovery`، ومصفوفة RBAC للأدوار الستة بتحقق `audit_logs Delta == 0`، والمغطى بـ 13 اختباراً جديداً (`Phase72U6PosAndInventoryUiTest.kt`).
  - **مؤجل للمراحل اللاحقة:** الفوترة الضريبية المعتمدة والقيود المالية والمرتجعات (مؤجلة إلى `Phase 9`)، وقد أُغلقت `Phase 7.2-U7-A` (`Catalog Foundation`) و`Phase 7.2-U7-B1` (`CatalogUiState + CatalogViewModel`) و`Phase 7.2-U7-B2` (`CatalogScreen + CatalogDialogs + Navigation`) و`Phase 7.2-U7-C` (`POS Barcode Input Wiring`) رسمياً — وبذلك اكتملت **`Phase 7.2-U7`** بالكامل — بينما تبقى **`Phase 7.2-U8: NOT STARTED`** بانتظار تفويض مستقل.

### 4.3 منع بيع الدفعات المنتهية الصلاحية وسياسات الإخراجات والتوافق القديم (`U4` + `U4-R2`)
- **القرار المعتمد والمنفّذ فعلياً في `InventoryRepositoryImpl.postStockMovement` (مُغلق رسمياً بعد `U4-R2`):**
  1. **منع `SALE_OUT` للدفعات المنتهية:** تُرفض محاولة بيع أي دفعة منتهية الصلاحية برمز `AppErrorCode.VALIDATION_ERROR` عندما يكون `actualBatch.expiryDateEpochDay < effectiveTodayEpochDay` استناداً إلى سجل الدفعة الفعلي في قاعدة البيانات. تُعد الدفعة صالحة في يوم الانتهاء نفسه (`==`) وفي الأيام المستقبلية (`>`).
  2. **حساب اليوم المحلي وحماية Backdating (متوافق مع `minSdk = 24`):** يُحسب اليوم المحلي باستخدام `Calendar.getInstance(timeZone, Locale.US)` و`TimeZone.getDefault()` وحساب مدني صحيح خالص دون أي استخدام لـ `java.time` في كود الإنتاج، مع حقن اختياري `currentEpochDayProvider` في `AppContainer` و`InventoryRepositoryImpl`، وتطبيق `effectiveTodayEpochDay = maxOf(currentEpochDayProvider(), epochDayFromMillis(request.movementTimestamp))` لمنع تجاوز المنع بتمرير `movementTimestamp` قديم.
  3. **الحفاظ على سلوك `EXPIRY_OUT` وبقية الإخراجات وفق التفويض (`U4-R2`):** لم يُفرض أي حظر تاريخي على `EXPIRY_OUT` أو `DAMAGE_OUT` أو `ADJUSTMENT_OUT` أو `TRANSFER_OUT` أو `RETURN_OUT`؛ وتبقى جميعها مسموحة للمستخدمين المخوّلين وفق صلاحيات RBAC (`MANAGE_INVENTORY`) ورصيد الدفعة (`INSUFFICIENT_STOCK`) مع الحفاظ على التحديث المقيد بالنطاق `updateBatchQtyScoped` والتحقق المسبق قبل أي كتابة على قاعدة البيانات.
  4. **الحفاظ على التوافق القديم للأصناف غير المتتبعة (`U4-R2`):** تستمر الأصناف المتتبعة للصلاحية (`trackExpiry = true`) في اشتراط رقم الدفعة وتاريخ الصلاحية معاً، بينما تحتفظ الأصناف غير المتتبعة (`trackExpiry = false`) بسلوك ما قبل `U4` عند إرسال بيانات دفعة جزئية (تسجيل الحقل الممرر على السطر دون المساس بـ `product_batches`)، وفي حال تمرير دفعة كاملة صريحة (`batchNumber` و`expiryDateEpochDay` معاً) في `SALE_OUT` يُتحقق من سجل الدفعة الفعلي ويُمنع البيع إن كانت منتهية.

### 4.4 المرتجعات (Returns) — مؤجلة للمرحلة 9 (توثيق العقد المعماري فقط)
- **القرار المعتمد:** **تأجيل التنفيذ الكامل لوظائف المرتجعات إلى المرحلة 9 (Phase 9)**، والاكتفاء حالياً بتوثيق **العقد المعماري فقط**.
- **العقد المعماري الموثّق للمرحلة 9:**
  1. جميع قيود المرتجعات تُسجَّل كحركات إضافية غير قابلة للتعديل أو الحذف (`Append-Only`) في `stock_movements` و`stock_movement_lines` وموثّقة في `audit_logs`.
  2. مرتجع المبيعات (`RETURN_IN`) يعيد الكمية إلى المستودع والدفعة وفق تكلفة المرجع/المتوسط المرجح (`WAC`) مع احترام صلاحية الدفعة (عدم السماح بإعادة بيع دفعة منتهية).
  3. مرتجع المشتريات (`RETURN_OUT`) يخصم من رصيد المستودع والدفعة المحددة دون السماح برصيد سالب أو كسر اتساق `WAC`.
  4. الربط الكامل بفواتير البيع والشراء الأصلية، والذمم (العملاء/الموردون)، وحركة الصندوق، وواجهات المستخدم يُنفَّذ حصراً في المرحلة 9.
- **الحالة الفعلية في الكود (للشفافية):**
  - تحتوي `InventoryModels.kt` على قيمتي التعداد `StockMovementType.RETURN_IN` و`StockMovementType.RETURN_OUT` ضمن دفتر المخزون منخفض المستوى، ويوجد في `InventoryRepositoryImpl.kt` سطران لتمرير تكلفة `RETURN_IN` من الـ WAC الحالي عند عدم تحديد تكلفة، بينما **لا يوجد** أي تنفيذ لفواتير المرتجعات أو شاشاتها أو سير عملها (ومطابقات `RETURN_OUT` في `InventoryRepositoryImpl.kt` = `0`).

### 4.5 استثناءات التوافق التاريخي لـ Idempotency والمهام المؤجلة (`Phase 7.2-U5`)
- **نطاق تعديل `U5` المحصور:** اقتصر التعديل البرمجي على ملفين فقط دون المساس بـ Entities أو Schemas أو Migrations أو Triggers أو `WacCalculator.kt` أو `FefoAllocator.kt`:
  1. `app/src/main/java/com/example/data/repository/InventoryRepositoryImpl.kt`
  2. `app/src/test/java/com/example/data/repository/Phase72U5FefoSaleAutoAllocationTest.kt`
- **استثناءات التوافق التاريخي المعتمدة لـ Idempotency:**
  1. **تصادم `batchNumber = null` مع `"NULL"` (البديل B):** الحركات التاريخية ما قبل `U5` التي كانت تحمل `batchNumber = "NULL"` أو `" NULL "` (أو بادئة `\u0000`) عند إعادة إرسالها بمفتاح Idempotency الأصلي نفسه تُعيد `AppErrorCode.DUPLICATE_RECORD` بدلاً من Replay نتيجة تغيّر `canonicalBatchNumber` إلى الصيغة المهرَّبة `"\u0000$trimmed"`، مع بقاء الدفعة صالحة وقابلة للتشغيل بمفاتيح Idempotency جديدة.
  2. **حارس دقة `inputQty` قبل فحص Idempotency:** الحركات التاريخية ذات `inputQty > 4` منازل عشرية تُرفض برمز `AppErrorCode.VALIDATION_ERROR` قبل فحص مفتاح Idempotency منعاً لأي تصادم صامت ناتج عن التقريب إلى 4 منازل.
- **المهام المؤجلة صراحةً:**
  - تأجيل تهريب الفواصل الخام (`|`, `:`, `;`) داخل الحقول النصية الحرة في `computeCanonicalRequestHash` إلى مهمة مستقلة لاحقة (**`Canonical Request Hash v2`**).

---

## 5. حالة الواجهات والوظائف الفعلية مقابل ما لم يُربط بعد

- **الشاشات والوظائف المربوطة فعلياً بقاعدة البيانات وViewModels:**
  - `SplashScreen`, `StoreSetupScreen`, `DashboardScreen`, `UsersScreen` (6 أدوار ومصفوفة صلاحيات)، `AuditLogScreen`, `BackupScreen` (النسخ الاحتياطي والاستعادة الذرية عبر SAF ولقطات محلية)، `SettingsScreen`، والتنقل المتجاوب RTL (`AppNavGraph`, `MoreMenuScreen`).
  - **`PosScreen` + `PosViewModel` (`Phase 7.2-U6` + `U7-C`):** شاشة نقطة بيع تشغيلية مربوطة بـ `InventoryRepository` وتخصيص FEFO التلقائي في `SALE_OUT` مع معاينة FEFO التقديرية بوضع Fail-Closed و`PendingSalePayload`/`Verbatim Retry` وملخص صرف مخزني تشغيلي (`PosSaleDispatchSummary` — ليس فاتورة ضريبية أو قيداً مالياً معتمداً)، بالإضافة إلى ربط إدخال ومسح الباركود في `U7-C` (قرارات `D1–D6`: حقل باركود مخصص بماسح HID و`ImeAction.Done` ومنع الإرسال المزدوج، وطابور مسح تسلسلي محدود، وحارس `barcodeInputRevision` لمنع فقدان الإدخال اللاحق، وإنفاذ RBAC `D4-A` بـ `audit_logs Delta == 0` وحجب كامل أثناء `Recovery`).
  - **`InventoryScreen` + `InventoryViewModel` (`Phase 7.2-U6` + مدخل الدليل في `U7-B2`):** شاشة مخزون مربوطة بـ `InventoryRepository` مع حجب التكلفة (`WAC` / إجمالي قيمة المخزون) لغير المخوّلين وأثناء `Recovery`، ولوحة تفاصيل دفعات FEFO والمنتهية وتقرير اتساق الدفعات (`U3`) المحروسة بـ RBAC للأدوار الستة، وزر الدخول `inventory_open_catalog_button` نحو مسار `AppRoute.CATALOG` للأدوار الستة النشطة خارج حالة Recovery.
  - **`CatalogScreen` + `CatalogDialogs` + `CatalogViewModel` (`Phase 7.2-U7-B1` و`U7-B2`):** شاشة وحوارات إدارة دليل الأصناف والتصنيفات ووحدات القياس وتحويلاتها والباركود (مع دعم ماسح HID وقرارَي `D3-A` و`E5`) مربوطة حصراً بـ `ManageCatalogUseCase` عبر `AppRoute.CATALOG`، معزولة تماماً عن التكلفة و`WAC` و`COGS` والهامش، ومحروسة بـ RBAC (`OWNER`/`MANAGER`/`INVENTORY_CLERK` للإدارة و`CASHIER`/`ACCOUNTANT`/`VIEWER` للقراءة فقط بـ `audit_logs Delta == 0`) وببوابة `Recovery`.
- **طبقة بيانات ومنطق المخزون (مكتوبة في `data/` و`domain/`):**
  - `WacCalculator.kt`، `FefoAllocator.kt`، الجداول الـ 10 للمخزون، الـ 5 DAOs في `InventoryDaos.kt`، `InventoryRepositoryImpl.kt`، والـ 16 Trigger.
- **شاشات الأقسام التي لا تزال واجهات تمهيدية (`ErpModuleScreens.kt` — غير مربوطة بـ `InventoryRepository` بعد):**
  - `المبيعات` (`SalesScreen`), `المشتريات` (`PurchasesScreen`), `الصناديق` (`CashBoxScreen`), `العملاء والديون` (`CustomersDebtsScreen`), `المصروفات` (`ExpensesScreen`), `التقارير` (`ReportsScreen`) — تعرض بيانات المتجر الفعلية وحالات فارغة صريحة دون ربط تشغيلي كامل بعد.

---

## 6. حالة المرحلة `7.2` ووحداتها (`U1` – `U8`)

| الوحدة | الحالة الحالية | التوضيح الدقيق |
|---|---|---|
| **`U1`** | **مكتملة ومُغلقة رسمياً (Closed)** | مواءمة وتحديث `PROJECT_STATUS.md` مع الواقع الفعلي والسياسات المحاسبية المعتمدة (`WAC` فقط + `FEFO`). |
| **`U2`** | **مكتملة ومُغلقة رسمياً (Closed)** | تنفيذ محرك تخصيص الدفعات النقي `FefoAllocator.kt` وتغطيته بـ 45 اختبار وحدة في `FefoAllocatorTest.kt`. |
| **`U3`** | **مكتملة ومُغلقة رسمياً (Closed)** | استعلامات دفعات FEFO وتخطيط التخصيص وفحص اتساق الدفعات (`ProductBatchConsistencyReport` بما فيها `UNEXPECTED_BATCH_DATA` و`NEGATIVE_QUANTITY`) وتغطيتها بـ 20 اختباراً في `Phase72U3FefoBatchQueryTest.kt`. |
| **`U4` (+ `U4-R2`)** | **مكتملة ومُغلقة رسمياً (Closed after U4-R2)** | منع `SALE_OUT` للدفعات المنتهية (`VALIDATION_ERROR`, API 24-safe `Calendar`/`TimeZone`, anti-backdating)، التحديث المقيد `updateBatchQtyScoped` والفحص المسبق قبل الكتابة، الحفاظ على سلوك `EXPIRY_OUT` وفق التفويض، استعادة التوافق القديم للبيانات الجزئية للأصناف غير المتتبعة (`trackExpiry = false`)، وتغطيتها بـ 14 اختباراً في `Phase72U4ExpiredBatchSaleBlockTest.kt`. |
| **`U5`** | **مكتملة ومُغلقة رسمياً (Closed)** | التوزيع التلقائي FEFO في `SALE_OUT` وتوليد سطور مقسّمة متتابعة مع تطبيق `WacCalculator.applyOutbound` لكل قطعة وفق `ledgerSeq` (مع إقرار سياسة تقريب WAC وامتصاص الفرق عند التصفير)، حارس دقة `inputQty` قبل Idempotency، معالجة تصادم `NULL` بالبديل B، مع حصر التعديل في ملفين فقط (`InventoryRepositoryImpl.kt` و`Phase72U5FefoSaleAutoAllocationTest.kt`) وتغطيتها بـ 17 اختباراً جديداً. |
| **`U6`** | **مكتملة ومُغلقة رسمياً (`APPROVED WITH NON-CRITICAL NOTES`)** | تغطي `U6-A` و`U6-B-R1` و`U6-C` والتدقيق الجنائي التكميلي والنهائي: تكامل FEFO مع `PosScreen` و`InventoryScreen`، معاينة Fail-Closed للأصناف المتتبعة للصلاحية، `PendingSalePayload` و`Verbatim Retry`، `SessionScopeKey` وحماية `Recovery`، RBAC للأدوار الستة وتحقق `audit_logs Delta == 0`، وتوافق `minSdk = 24` دون `java.time.*` في كود الإنتاج ضمن 9 ملفات مغلقة فقط مع 13 اختباراً جديداً (`Phase72U6PosAndInventoryUiTest.kt`). |
| **`U7-A`** | **مُغلقة ومعتمدة رسمياً (`CLOSED / ACCEPTED`)** | أساس إدارة دليل الأصناف والتصنيفات ووحدات القياس والتحويلات والباركود معزولاً في `CatalogDao` / `CatalogRepository` / `CatalogRepositoryImpl` / `ManageCatalogUseCase` فوق Schema v3 دون Migration وبقاء `InventoryRepositoryImpl.kt` ضمن Zero-Touch؛ مُغلقة بعد تنفيذ `U7-A-R1` والتدقيق الجنائي الختامي (`READY FOR CLOSURE`) مع 14 اختباراً في `Phase72U7ACatalogFoundationTest.kt` وتأجيل قيد SQLite لأحادية الباركود الأساسي إلى Schema v4 وU7-B. |
| **`U7-B1`** | **مُغلقة ومعتمدة رسمياً (`CLOSED / ACCEPTED`)** | طبقة الحالة وViewModel لإدارة الدليل في 3 ملفات جديدة فقط (`CatalogUiState.kt`, `CatalogViewModel.kt`, `Phase72U7B1CatalogViewModelTest.kt`)؛ أُغلقت رسمياً بعد تصحيحات `R2` والتحقق النهائي (`19/19` مستهدف و`228/228` عبر 5 دفعات غير متداخلة + `assembleDebug` + Zero-Touch `125/125`) والتدقيق الجنائي `R3` (`PASS — READY FOR B1 ACCEPTANCE`). |
| **`U7-B2`** | **مُغلقة ومعتمدة رسمياً (`CLOSED / ACCEPTED`)** | واجهات Compose لإدارة الدليل وربط التنقل واختبارات القبول (`T6 / T10 / T11`) ضمن Locked Manifest من 6 ملفات فقط (`CatalogScreen.kt`, `CatalogDialogs.kt`, `Phase72U7B2CatalogComposeUiTest.kt`, `AppRoute.kt`, `AppNavGraph.kt`, `InventoryScreen.kt`)؛ أُغلقت رسمياً بعد التحقق الكامل (`10/10` مستهدف B2، `4/4` مستهدف U6، `238/238` عبر 20 فئة، `assembleDebug`، Zero-Touch `142/142`) والتدقيق الجنائي `R1` (`PASS — READY FOR U7-B2 ACCEPTANCE` دون ملاحظات `H` أو `M`). |
| **`U7-C`** | **مُغلقة ومعتمدة رسمياً (`CLOSED / ACCEPTED`)** | ربط إدخال ومسح الباركود في نقطة البيع (`POS Barcode Input Wiring`) ضمن Locked Manifest من 3 ملفات فقط (`PosViewModel.kt`, `PosScreen.kt`, `Phase72U7CPosBarcodeTest.kt`) وتصحيح `R2` المقفول على ملفين (`PosViewModel.kt`, `Phase72U7CPosBarcodeTest.kt`) وفق القرارات `D1–D6` مع طابور مسح تسلسلي محدود وحارس `barcodeInputRevision` ومنع الإرسال المزدوج لـ HID وإنفاذ RBAC (`D4-A`)؛ أُغلقت رسمياً بعد التحقق الكامل في `R2` (`29/29` مستهدف `U7-C`، `13/13` انحدار `U6`، `267/267` عبر `22` فئة في 5 دفعات، `assembleDebug`، Zero-Touch `146/146`) وإعادة التدقيق الجنائي `R3` (`PASS — READY FOR U7-C ACCEPTANCE`؛ `0 H`, `0 M`) — وبذلك تكتمل **`Phase 7.2-U7` بالكامل (`U7-A + U7-B1 + U7-B2 + U7-C`)**. |
| **`U8`** | **`NOT STARTED`** | **`Phase 7.2-U8: NOT STARTED`** — لم تبدأ بعد وبانتظار موافقة وتفويض مستقل. |

> **تنبيه التزام:** **`Phase 7.2-U8: NOT STARTED`**؛ يُحظر البدء في `Phase 7.2-U8` أو إنشاء خطة تنفيذ لها أو بدء أي وحدة/مرحلة لاحقة أو تنفيذ أي تحسين برمجي أو تعديل أي ملف كود/اختبار/مخطط/Gradle دون تفويض صريح ومستقل.

---

## 7. حالة الاختبارات والبناء والتحقق الجنائي (آخر تشغيل فعلي مسجّل: `Phase 7.2-U7-C-R2`)

### 7.1 ملفات الاختبارات ونتائج التشغيل الفعلية المسجّلة من تقارير التحقق السابقة (`Phase 7.2-U7-C-R2`)
> **ملاحظة تحقق صادق:** الأرقام أدناه منقولـة من تقارير التنفيذ والتحقق السابقة خلال **`Phase 7.2-U7-C-R2`** (موزعة على خمس دفعات غير متداخلة)؛ **ولم يُعَد تشغيل الاختبارات أو البناء أثناء أمر الإغلاق التوثيقي الحالي لـ `U7-C`**.

| ملف / صنف الاختبار (`JUnit XML`) | JUnit XML Tests | Passed | Failed | Errors | Skipped | النطاق المغطى |
|---|---:|---:|---:|---:|---:|---|
| `FefoAllocatorTest.kt` | 45 | 45 | 0 | 0 | 0 | محرك تخصيص FEFO النقي وحدود الدقة والترتيب (`U2`) |
| `Phase72U3FefoBatchQueryTest.kt` | 20 | 20 | 0 | 0 | 0 | استعلامات FEFO وتخطيط التخصيص واتساق الدفعات وعزل المتاجر (`U3`) |
| `Phase71C8R2SecurityRemediationTest.kt` | 19 | 19 | 0 | 0 | 0 | Key Ratchet v3، بوابة الإقلاع غير المتزامنة، فحص WAL المعزول، Path A/B، CAS PIN، قواعد Auto Backup |
| `Phase72U7B1CatalogViewModelTest.kt` | 19 | 19 | 0 | 0 | 0 | طبقة الحالة و`CatalogViewModel` (`U7-B1` + `R2`): تصفح الأدوار الستة بـ `audit_logs Delta == 0`، دورة الصنف، أقفال التاريخ وقرار E5، منع دورات التصنيفات، غياب الباركود الأساسي، الحجب الفوري `H1` عند تبديل المتجر/الدور، `Recovery Unverified`، ملكية وتحرير `submitLock` في `M1` (بما فيها الإلغاء قبل بدء coroutine)، أخطاء `loadProductLockInfo` في `M2`، استبعاد النتائج المتأخرة و`FeedbackManager`، حالة `active store == null`، ورفض الكتابة المباشرة لغير المخولين |
| `Phase72U5FefoSaleAutoAllocationTest.kt` | 17 | 17 | 0 | 0 | 0 | التوزيع التلقائي FEFO في `SALE_OUT`، تقسيم WAC والتصفير، تزامن الصريح مع التلقائي، حارس دقة `inputQty`، بديل B لتصادم `NULL`، التزامن، واستعادة V3 (`U5`) |
| `Phase72U7CPosBarcodeViewModelTest` *(داخل `Phase72U7CPosBarcodeTest.kt`)* | 16 | 16 | 0 | 0 | 0 | ربط إدخال ومسح الباركود في `PosViewModel` (`U7-C` + `R2`): قرارات `D1–D6`، البحث بالباركود للوحدة الأساسية والفرعية والدمج والوحدة المعطّلة/المؤرشفة، طابور المسح التسلسلي المحدود (`MAX_QUEUED_BARCODE_SCANS`)، حارس `barcodeInputRevision` (`M1`) ومنع مسح إدخال جديد، عزل تبديل الجلسة والمتجر وحجب `Recovery`، ومصفوفة RBAC (`D4-A`) بـ `audit_logs Delta == 0` لغير المخوّلين |
| `Phase72U4ExpiredBatchSaleBlockTest.kt` | 14 | 14 | 0 | 0 | 0 | منع بيع المنتهي، `EXPIRY_OUT`، `DAMAGE_OUT`، التوافق الجزئي، RBAC، التحديث المقيد، WAC والاستعادة الملفية (`U4` + `U4-R2`) |
| `Phase72U7ACatalogFoundationTest.kt` | 14 | 14 | 0 | 0 | 0 | أساس الدليل (`U7-A` + `U7-A-R1`): CRUD، RBAC للأدوار الستة وعزل المتاجر، `PERMISSION_DENIED` للفاعل المعطّل، أقفال التاريخ المخزني بـ `BigDecimal`، منع دورات التصنيفات، قرار E5، ذرية التدقيق والتراجع لـ 14/14 دالة كتابة، تفاعل وتزامن الأرشفة مع `postStockMovement`، تزامن وحذف الباركود الأساسي، وبقاء Schema v3 واستعادة V3 |
| `Phase72U7CPosBarcodeComposeUiTest` *(داخل `Phase72U7CPosBarcodeTest.kt`)* | 13 | 13 | 0 | 0 | 0 | واجهات Compose للباركود في `PosScreen` (`U7-C` + `R2`): حقل الباركود، زر المسح، `ImeAction.Done`، أحداث HID (`Key.Enter`/`Key.NumPadEnter`) واختبار عدم الإرسال المزدوج (`L4`) وتجاهل `repeatCount > 0`، حالات التعطيل أثناء `isSubmitting` و`Recovery` وللأدوار غير المخوّلة، وRTL مع الحفاظ على معاينة FEFO Fail-Closed |
| `RestoreConcurrencySafetyTest.kt` *(بإصلاح خط الأساس المستقل)* | 11 | 11 | 0 | 0 | 0 | سلامة التزامن وإلغاء التدفقات وحواجز الاستعادة (إصلاح سباق `hasPreservedRollback` بتفويض مستقل سابق لـ U6-C) |
| `FileBackedAtomicRestoreSafetyTest.kt` | 10 | 10 | 0 | 0 | 0 | الاستعادة الذرية على ملفات SQLite الحقيقية وسيناريوهات التعطل |
| `Phase71C8R1RemediationTest.kt` | 10 | 10 | 0 | 0 | 0 | معالجات C.8-R1 لعزل المالك وسجل التعافي |
| `Phase72U7B2CatalogComposeUiTest.kt` | 10 | 10 | 0 | 0 | 0 | واجهات Compose وربط التنقل لإدارة الدليل (`U7-B2`): `T6a` نقطة الدخول للأدوار الستة وحجب Recovery، `T6b` عزل أزرار الإدارة للقراءة فقط، `T6c`/`T6d`/`T6e` قياس معزول لـ `audit_logs Delta == 0` لأدوار `CASHIER`/`ACCOUNTANT`/`VIEWER` عبر Room حقيقي، `T10a` تعطيل الحقول المقفلة، `T10b` بساطة `D3-A` و0 باركود أساسي و`storeCurrency == null` دون `SAR`/`ر.س`، `T11a` عزل التكلفة عبر جميع الجذور بما فيها `AlertDialog`، `T11b` حجب Recovery، واختبار التنقل `AppRoute.CATALOG` + RTL + HID Enter و`ImeAction.Done` |
| `Phase72U6PosAndInventoryViewModelTest` *(داخل `Phase72U6PosAndInventoryUiTest.kt`)* | 9 | 9 | 0 | 0 | 0 | Fail-Closed FEFO، تدفق `SALE_OUT`، الوحدات الفرعية والضريبة والتراجع للوحدة الأساسية، تجميد `PendingSalePayload`، `Verbatim Retry` و`DUPLICATE_RECORD`، `Recovery`، `SessionScopeKey`، مصفوفة RBAC للأدوار الستة مع `audit_logs Delta == 0` (`U6`) |
| `Phase71CSecurityAndBackupTest.kt` | 8 | 8 | 0 | 0 | 0 | أمن PBKDF2 والنسخ الاحتياطي والاستعادة لـ 17 جدولاً |
| `StoreSetupAndSettingsTest.kt` | 8 | 8 | 0 | 0 | 0 | تأسيس المتجر والإعدادات والعملات وتحديثها |
| `Phase71InventoryFoundationTest.kt` | 7 | 7 | 0 | 0 | 0 | أساس المخزون، WAC، المشغّلات الـ 16، ودفتر الحركات |
| `Phase1AuditVerificationTest.kt` | 6 | 6 | 0 | 0 | 0 | تدقيق المرحلة الأولى، RTL، واستمرارية البيانات |
| `SmartGroceryFoundationTest.kt` | 5 | 5 | 0 | 0 | 0 | الأساس المعماري، `Money`، الصلاحيات، وسجل التدقيق |
| `Phase72U6PosAndInventoryComposeUiTest` *(داخل `Phase72U6PosAndInventoryUiTest.kt`)* | 4 | 4 | 0 | 0 | 0 | واجهات `PosScreen` و`InventoryScreen`، إخلاء المسؤولية التقديري وغير الضريبي، حجب التكلفة للكاشير وأثناء Recovery، إظهار التكلفة للمحاسب مع POS قراءة فقط، RTL و`formatEpochDay` المتوافقة مع `minSdk 24` (`U6`) |
| `ExampleRobolectricTest.kt` | 1 | 1 | 0 | 0 | 0 | اختبار تهيئة Robolectric الأساسي |
| `ExampleUnitTest.kt` | 1 | 1 | 0 | 0 | 0 | اختبار وحدة JVM أساسي |
| `TestSmartGroceryApplication.kt` | 0 | — | — | — | — | تطبيق اختباري مساعد لـ Robolectric |
| **الإجمالي (`22` فئة / ملف JUnit XML)** | **267** | **267** | **0** | **0** | **0** | **`238` خط أساس (حتى `U7-B2`) + `29` في `U7-C` / `U7-C-R2` (`16` ViewModel + `13` Compose UI) — من تقارير التحقق السابقة عبر 5 دفعات غير متداخلة؛ لم يُعَد تشغيلها أثناء أمر الإغلاق الحالي** |

### 7.2 أدلة التحقق لإغلاق `Phase 7.2-U6` (`APPROVED WITH NON-CRITICAL NOTES`) والمراجع السابقة
- **حالة الاعتماد الرسمية:** **`APPROVED WITH NON-CRITICAL NOTES`** وتشمل: **`U6-A`**، **`U6-B-R1`**، **`U6-C`**، و**التدقيق الجنائي التكميلي والنهائي**.
- **القدرات والضوابط الموثَّقة في `Phase 7.2-U6`:**
  1. **تكامل FEFO مع `POS` و`Inventory`:** استبدال الشاشتين التمهيديتين بـ `PosScreen`/`PosViewModel` و`InventoryScreen`/`InventoryViewModel` وربطهما بـ `AppNavGraph` و`AppContainer.currentEpochDayProvider`.
  2. **مبدأ Fail-Closed لمعاينات الأصناف المتتبعة للصلاحية:** منع `canSubmitSale` في كل حالة غير `Ready` للصنف المتتبع (`null`, `Loading`, `Error`, `Insufficient`, `IntegrityWarning`, `ValidationIssue`) واشتراط `NotTracked` صراحةً لغير المتتبع، مع تجميع السطور المكررة بالوحدة الأساسية قبل `planFefoAllocation` وإظهار إخلاء مسؤولية بأن المعاينة تقديرية وليست حجزاً.
  3. **`PendingSalePayload` و`Verbatim Retry`:** تجميد الحمولة غير القابلة للتعديل وقفل `submitLock` وتجميد الطفرات أثناء `isSubmitting`، وإعادة إرسال نفس الثلاثي (`idempotencyKey`, `referenceId`, `movementTimestamp`) حرفياً عند `DATABASE_ERROR`/`IO_ERROR`/`UNKNOWN`، والتصفير الفوري للحمولة عند `DUPLICATE_RECORD` و`PERMISSION_DENIED` و`CRITICAL_RECOVERY_UNVERIFIED`، وبناء `PosSaleDispatchSummary` حصراً من `PostedStockMovementResult.lines`.
  4. **`SessionScopeKey` وحماية `Recovery`:** عزل الحالة الحساسة بمفتاح من 6 عناصر (`storeId`, `userId`, `role`, `isActive`, `effectivePermissions`, `isRecoveryUnverified`) مع حجب فوري للتكاليف والملخصات وتفاصيل الدفعات وحمولة الإرسال عند `isRecoveryUnverified` أو تغيّر الجلسة.
  5. **RBAC للأدوار الستة وتحقق `audit_logs Delta == 0`:** إنفاذ الصلاحيات قبل استدعاء `InventoryRepository` لجميع الأدوار الستة (`OWNER`, `MANAGER`, `INVENTORY_CLERK`, `CASHIER`, `ACCOUNTANT`, `VIEWER`)، مع إثبات أن `ACCOUNTANT` يملك قراءة وتدقيق الدفعات وعرض التكلفة ولا يملك `canPlanFefoDispatch` ولا `canRecordSales`، وتحقق `audit_logs Delta == 0` لـ `PERMISSION_DENIED` عبر سيناريوهات التصفح وتبديل الجلسة.
  6. **التوافق مع `minSdk = 24`:** تنفيذ `ArabicFormatters.formatEpochDay` و`formatQty` بحساب مدني صحيح دون أي استخدام لـ `java.time.*` في كود الإنتاج.
- **نطاق التعديل المغلق لـ `Phase 7.2-U6-C` (9 ملفات فقط: 4 معدّلة + 5 منشأة):**
  - **ملفات معدّلة (4):** `AppContainer.kt` (`40c28136d5c1acac9f33d1dd86062c8fe0933e54f4893b543512f13db40184b6`), `ArabicFormatters.kt` (`67efcd916f7b7a6eceb749a3069fb09d2e6fe139451361734fb6d0c5afed0c9e`), `ErpModuleScreens.kt` (`63753c8b5d932da24bf85adbe97f35570d1718c74feb705b0a030d7cf4edb4d8`), `AppNavGraph.kt` (`4c87021cdaff47f5203bdb15e551d9c7a33f622f2ccb86f2a74be43ec623046d`).
  - **ملفات منشأة (5):** `InventoryViewModel.kt` (`d9b2e6edd949d9084d8faf2f113c4bdeff885a62cff5a92fdc90079945e3ef39`), `InventoryScreen.kt` (`637baeff799b905f73186ccb157c23620ab412c79bcb5a94f49ec603cdaff414`), `PosViewModel.kt` (`6f85a6390a73b8b593fe5772009f99bdead24005f34f43b28246333310d3d6e9`), `PosScreen.kt` (`fd6f777f4df40fc4fa26a03b8ec5f48a941e4ca726294eb92fece9e60a06d2c0`), `Phase72U6PosAndInventoryUiTest.kt` (`51606e78bd97e1859a4b34ebd207f90a986dae72db200154e3e63265eeef5ed7`).
  - **سلامة الملفات المحمية:** **`18/18` ملفاً محمياً متطابق البصمة (`SHA-256 MATCH`)** دون أي مساس بـ `InventoryRepositoryImpl.kt` أو Entities أو Schemas (`1.json`, `2.json`, `3.json`) أو Migrations أو Triggers أو `WacCalculator.kt` أو `FefoAllocator.kt` أو `SalesScreen` أو مكونات الأمان والاستعادة.
- **نتائج الاختبارات والبناء لـ `Phase 7.2-U6`:**
  - **مجموعة الاختبارات الكاملة:** **`195/195`** اختباراً ناجحاً عبر **`17` ملف JUnit XML** (`0` Failed، `0` Errors، `0` Skipped).
  - **بناء Debug APK (`./gradlew :app:assembleDebug --rerun-tasks`):** **`BUILD SUCCESSFUL`** (صفر تحذيرات مترجم في الملفات التسعة).
  - **بصمة Debug APK (`app/build/outputs/apk/debug/app-debug.apk`):**
    `e40be3da09819bacefdb7336d1018e346656e076bd10e86002bfd31093eec26f`
- **الملاحظات غير الحرجة المسجّلة مع الاعتماد (Non-Critical Notes):**
  1. احتمال ظهور إطار واجهة عابر يحتوي `cartLines` أو `lastError` من الجلسة السابقة عند تبديل المستخدم غير المرتبط بـ `Recovery` (نتيجة سباق توقيت بين مجمّع `init` ومجمّع `uiState` على `sessionContextFlow` البارد)، **دون أي تسرب تكلفة مثبت** (التكاليف و`lastPostedSale` و`pendingSalePayload` و`selectedProductDetail` وبيانات `Recovery` محجوبة متزامناً).
  2. حافة نظرية في `submitSale()` تتعلق بحجز `submitLock` (`PosViewModel.kt:783`) قبل دخول كتلة `try/finally` (`executeFrozenSubmission:902–944`) مع إعادة قراءة `cartLinesFlow.value`، ولم يثبت حدوثها في المسار الطبيعي.
  3. **لا يُعد أي من الملاحظتين مانعاً لاعتماد `U6`**، ولم يُنفَّذ أي تعديل برمجي لهما ضمن تفويض الإغلاق التوثيقي.
- **الفصل التوثيقي لإصلاح خط الأساس المستقل السابق:**
  - تم إصلاح سباق الانتظار غير المتزامن لـ `hasPreservedRollback` في `app/src/test/java/com/example/RestoreConcurrencySafetyTest.kt` (`SHA-256`: `0c4d15075718a4aa2005131eee1dda777e9c6c20111d26e8c676681b98f4efd2`) بموجب **تفويض تصحيحي مستقل سابق** لإغلاق بوابة خط الأساس (`182/182`) قبل بدء `Phase 7.2-U6-C`، ويظل موثّقاً بهذه الصفة المنفصلة دون مساس به خلال `U6-C`.
- **أدلة المراجع التاريخية السابقة (`U5` و`U4-R2`):**
  - **`Phase 7.2-U5`:** ملفان فقط (`InventoryRepositoryImpl.kt`: `3d73e68cc51c5fd632acb8e2ff9cfaf0561cf8342cb5f0285dc7458002f81f29`، و`Phase72U5FefoSaleAutoAllocationTest.kt`: `0dd7a5ce58f61be042a2ae1c190a3ef7f37fef9a2b319018812a4d473d948493`)، `182/182` عبر `15` ملف XML.
  - **`Phase 7.2-U4` (`U4-R2`):** Debug APK السابق (`19,633,909` بايت، `SHA-256`: `e109e92e3165da9e04f8d7d87ff94aec017152649417fef60e2ef8a523ce18b9`).
- **مستودع Git:** لا يوجد مجلد `.git` داخل جذر المشروع في هذه البيئة (`GIT_PRESENT = false`).

### 7.3 حدود التحقق والتحذيرات المرصودة وما لم يُختبر على جهاز Android حقيقي
- **حدود النطاق المالي والتشغيلي في `Phase 7.2-U6`:**
  - ملخص صرف نقطة البيع المعروض في `PosScreen` (`PosSaleDispatchSummary`) هو **ملخص تشغيلي لحركة الصرف المخزني (`SALE_OUT`) فقط**، وليس فاتورة ضريبية معتمدة أو قيداً مالياً معتمداً.
  - **الفوترة الضريبية والاعتماد المالي والمرتجعات مؤجلة صراحةً إلى `Phase 9`.**
- **تحذيرات قائمة مسبقاً (دون إخفاء):**
  1. تحذيرات `CloseGuard` في Robolectric من `DatabaseHolder.runAsyncStartupVerification(DatabaseHolder.kt:258)` (لم يُعدَّل `DatabaseHolder.kt`).
  2. استثناء KSP غير القاتل في البيئة عديمة الشاشة (`AWT-EventQueue-0` NPE) أثناء `:app:kspDebugKotlin` و`:app:kspDebugUnitTestKotlin` مع انتهاء المهام بنجاح (Exit Code `0`).
  3. غياب ملف `google-services.json` في `:app:processDebugGoogleServices` (لم يُنشأ ملف بديل ولم تُدَّعَ وظائف Firebase).
  4. تحذير التغليف القياسي `Unable to strip ... libandroidx.graphics.path.so` في `:app:stripDebugDebugSymbols`.
  5. تحذيرات مترجم Kotlin القائمة مسبقاً في ملفات غير معدَّلة (`RecoveryJournalManager.kt`، `StagedAtomicRestoreEngine.kt`، `RepositoryImpls.kt`، `DashboardViewModel.kt`) مع صفر تحذيرات في ملفات `U5` و`U6`.
- **ما لم يُختبر على جهاز Android حقيقي (حدود التحقق الصادق):**
  - **لم يُجرَ أي اختبار على جهاز Android فعلي** (لا يتوفر جهاز Android فعلي أو محاكي أو ADB في بيئة التنفيذ)؛ وعليه لم تُختبر فعلياً على عتاد حقيقي: تشغيل وتثبيت APK على جهاز فعلي، `AndroidKeyStore` داخل TEE/StrongBox، تغير ساعة ومنطقة نظام التشغيل الحقيقية، اختبارات `bmgr`/D2D، فقدان الطاقة على `ext4`/`f2fs`، أو `StrictMode`.
  - يظل تلاعب المستخدم بساعة نظام التشغيل قيداً معروفاً في التطبيقات المحلية (`Offline-First`) دون خادم زمني موثوق.
  - تحتوي الاختبارات السابقة `Phase71CSecurityAndBackupTest.kt` (السطران `1209`/`1229`) على تاريخ صلاحية ثابت `21000L` (`2027-07-01`)، وسيلزم حقن مزود تاريخ ثابت لها إن شُغّلت بساعة نظام بعد ذلك التاريخ.

### 7.4 سجل الإغلاق الرسمي: `Phase 7.2-U7-A — CLOSED` (`Catalog Foundation`)
- **الحالة الرسمية:** **`CLOSED / ACCEPTED`** (بناءً على اعتماد تنفيذ **`Phase 7.2-U7-A-R1`** وتقرير التدقيق الجنائي الختامي `STRICT READ ONLY` بقرار **`READY FOR CLOSURE`**).
- **نطاق التنفيذ المعتمد:**
  - إنشاء 4 ملفات إنتاجية معزولة (`CatalogDao.kt`, `CatalogRepository.kt`, `CatalogRepositoryImpl.kt`, `ManageCatalogUseCase.kt`) + ملف اختبارات مستقل (`Phase72U7ACatalogFoundationTest.kt`)، وتحديث جراحي محدود لـ `SmartGroceryDatabase.kt` و`AuditLog.kt` (`CATEGORY_UPDATED`, `UOM_UPDATED`, `PRODUCT_UNARCHIVED`) و`AppContainer.kt` فوق **Schema v3** دون أي Migration مع بقاء `InventoryRepositoryImpl.kt` و`3.json` و`InventorySchemaTriggers.kt` وكامل ملفات النواة ضمن **Zero-Touch**.
  - تنفيذ التصحيح الجراحي المقفول **`Phase 7.2-U7-A-R1`** على ملفين فقط (`CatalogRepositoryImpl.kt` و`Phase72U7ACatalogFoundationTest.kt`).
- **نتائج نقاط التدقيق الجنائي الختامي الأربع:**
  1. **`PERMISSION_DENIED` Audit (`executeRead` -> `recordDeniedAndFail`):** **`PASS`** — خاضع لبوابة `Recovery Unverified`، يحافظ على Fail-Closed، ويعيد إطلاق `CancellationException` دون تكرار أو تسريب لمتجر خاطئ.
  2. **`beforeAuditInsertHook`:** **`PASS`** — إزالة المتغير القابل للتعديل `beforeAuditInsertForTests` بالكامل، وحصر الحقن في `@VisibleForTesting internal constructor` محروس بـ `BuildConfig.DEBUG` مع `null` دائم في مسار الإنتاج (`AppContainer.kt`).
  3. **`Archive / Inventory Concurrency`:** **`PASS`** — تسلسل صارم عبر معاملات `Room` (`db.withTransaction`) وقفل كتابة SQLite، ومنع `SALE_OUT`/`PURCHASE_IN` بعد الأرشفة مع بقاء `DAMAGE_OUT`/`EXPIRY_OUT` مسموحين لتصفية الأرصدة التالفة/المنتهية وسلامة دفتر الأستاذ (`verifyLedgerReconciliation`).
  4. **`Primary Barcode`:** **`NEEDS ATTENTION`** — **دين تقني موثّق ومؤجل إلى `Schema v4` و`U7-B`** (غير مانع للإغلاق ولا يمس المخزون أو القيود المحاسبية أو الصلاحيات):
     - **قيد SQLite الدائم لأحادية `is_primary = 1` غير موجود حالياً** (لا يوجد Partial Unique Index ولا Trigger على `product_barcodes` في Schema v3؛ الحماية الحالية مُنفّذة معاملاتياً على طبقة `CatalogRepositoryImpl` فقط).
     - **حالة صفر باركود أساسي بعد حذف الباركود الأساسي (`count { it.isPrimary } == 0`) حالة مسموحة ومتسقة وقابلة للاسترداد** عبر `setPrimaryBarcode`، ويجب أن تتعامل معها واجهات المستخدم بأمان.
- **أدلة الاختبارات والبناء السابقة المعتمدة (من تنفيذ `Phase 7.2-U7-A-R1` — ولم يُعَد تشغيلها خلال خطوة الإغلاق التوثيقي الحالية):**
  - نتائج الاختبارات المسجّلة سابقاً (`./gradlew :app:testDebugUnitTest --rerun-tasks`): **`209 passed`**، **`0 failed`**، **`0 errors`**، **`0 skipped`** عبر `18` ملف JUnit XML.
  - بصمة Debug APK الناتج عن `Phase 7.2-U7-A-R1` (`app/build/outputs/apk/debug/app-debug.apk`):
    `7e3e59698a0b24a553d976d803e721539f868eae68f694386c412973367eb75f`
- **حدود التحقق الصادق (ما لم يثبت بعد):**
  - **لم يثبت التشغيل على جهاز Android حقيقي**، و**لم يتم التحقق العتادي من `Android Keystore` / TEE / StrongBox** على جهاز فعلي.

### 7.5 سجل الإغلاق الرسمي: `Phase 7.2-U7-B1 — CLOSED / ACCEPTED` (`CatalogUiState + CatalogViewModel + Acceptance Tests`)
- **الحالة الرسمية:** **`CLOSED / ACCEPTED`** (بناءً على اعتماد تنفيذ `U7-B1`، تصحيحات وتحقق `Phase 7.2-U7-B1-R2`، والتدقيق الجنائي المستقل `Phase 7.2-U7-B1-R3` بحكم **`PASS — READY FOR B1 ACCEPTANCE`**).
- **أولاً — التنفيذ والنطاق:**
  - إنشاء الملفات الثلاثة المصرّح بها في `B1` فقط:
    - `app/src/main/java/com/example/ui/screens/catalog/CatalogUiState.kt`
    - `app/src/main/java/com/example/ui/screens/catalog/CatalogViewModel.kt`
    - `app/src/test/java/com/example/Phase72U7B1CatalogViewModelTest.kt`
  - اقتصرت إصلاحات `R2` على ملفين فقط (`CatalogViewModel.kt` و`Phase72U7B1CatalogViewModelTest.kt`)، ولم يتغير `CatalogUiState.kt` بعد بصمته المعتمدة.
- **ثانياً — بصمات الملفات النهائية (SHA-256):**
  - `PROJECT_STATUS.md` قبل الإغلاق: `eefefb51d3aed50e211ce4859d7a592449d06e182a3482bc9d2629e90f811d53`
  - `CatalogUiState.kt`: `bb56b4cf25d2ffe226f3064e5ed5de086d2b67c03d7c5ad86546559a738ed6c4`
  - `CatalogViewModel.kt`: `c58b6269686c150c4f1190afe85589161bfe414c44b25431132fc213905f8779`
  - `Phase72U7B1CatalogViewModelTest.kt`: `7299e142bf81c02249c0873e28a3fff97db8c3c4e06f8e797c38a4e117533ed8`
- **ثالثاً — التحقق والاختبارات (من تقارير التنفيذ والتحقق السابقة في `R2` — وليست اختبارات أُعيد تشغيلها أثناء أمر الإغلاق الحالي):**
  - اختبارات `R2` المستهدفة (`Phase72U7B1CatalogViewModelTest`): **`19/19 PASS`**.
  - مجموعة اختبارات المشروع الكاملة: **`228/228 PASS`** دون `failures` أو `errors` أو `skipped`، موزعة على خمس دفعات غير متداخلة.
  - `assembleDebug`: **`BUILD SUCCESSFUL`**.
  - بصمة Debug APK (`app/build/outputs/apk/debug/app-debug.apk`): `147033b6c4871d94fa05c8bdb7e5337f2fb49b437f8efef6c8568510ddb18916`.
  - التحقق من Zero-Touch: **`125/125`** بصمة مطابقة في تقرير التحقق النهائي.
- **رابعاً — نتائج التدقيق الجنائي `R3` (`STRICT READ ONLY`):**
  - **`H1`** (منع تسرب بيانات الجلسة السابقة عند تبديل المتجر أو الدور): **`PASS`**.
  - **`M1`** (سلامة تحرير `submitLock` ومنع التحرير الخاطئ عند الإلغاء قبل بدء coroutine أو أثناءها): **`PASS`**.
  - **`M2`** (معالجة أخطاء `loadProductLockInfo` مع حماية `CancellationException` والتحقق من حداثة السياق): **`PASS`**.
  - تطابق بصمات الملفات الخمسة التي أعاد التدقيق التحقق منها (`PROJECT_STATUS.md`, `3.json`, `CatalogUiState.kt`, `CatalogViewModel.kt`, `Phase72U7B1CatalogViewModelTest.kt`).
  - عدم وجود مؤشرات على إدخال تكاليف أو `WAC` أو `COGS` أو `Margin` أو `Currency.SAR` أو `java.time` في ملفات `B1`.
- **خامساً — الملاحظات والقيود المحتفظ بها صراحةً مع القبول:**
  1. **ملاحظة غير مانعة:** قد تعرض الواجهة `isSubmitting=false` أثناء إخفاء الحالة عند تبديل الجلسة، بينما قد يظل القفل الداخلي الفعلي محجوزاً إلى حين انتهاء عملية سابقة تعمل ضمن `NonCancellable` (ولا يُسجل هذا باعتباره تزامناً خاطئاً أو فشل اختبار).
  2. تعتمد إدارة `mutationJob` على عقد تشغيل ViewModel المعتاد على `Dispatchers.Main.immediate`.
  3. لم تُثبت اختبارات Android Instrumented أو التجربة على جهاز حقيقي.
  4. لم يُثبت التحقق العتادي من `Android Keystore` أو `TEE` أو `StrongBox`.
  5. لا يوجد `.git` في جذر مساحة العمل؛ لذلك استند التحقق إلى جرد الملفات والبصمات، لا إلى `git status`.
  6. يظل الدين التقني السابق الخاص بضمان تفرد `is_primary` في الباركود قائماً كما سُجل في إغلاق `U7-A`، ولا تعتبره هذه المرحلة محلولاً.

### 7.6 سجل الإغلاق الرسمي: `Phase 7.2-U7-B2 — CLOSED / ACCEPTED` (`CatalogScreen + CatalogDialogs + Navigation + Acceptance Tests`)
- **الحالة الرسمية:** **`CLOSED / ACCEPTED`** (اعتماداً على تقرير التدقيق الجنائي `Phase 7.2-U7-B2-R1 — Final Forensic Acceptance Audit` بحكم **`PASS — READY FOR U7-B2 ACCEPTANCE`**).
- **أولاً — نطاق Locked Manifest (`6` ملفات فقط) وبصماتها النهائية (`SHA-256`):**
  - **ملفات جديدة (`3`):**
    - `app/src/main/java/com/example/ui/screens/catalog/CatalogScreen.kt`: `ed24edebab25d79176b9d682907bca2b935d078e811234e5b7c83682580ed7fe`
    - `app/src/main/java/com/example/ui/screens/catalog/CatalogDialogs.kt`: `c1e8df3bb67f9d9c99376696c3a26020315161f5c1cd731ae7d666bf68730198`
    - `app/src/test/java/com/example/Phase72U7B2CatalogComposeUiTest.kt`: `1897d707cd14aa2ef709850b9eb3c548ba518bcb3dd076cdaec3fcb1d0b0d542`
  - **ملفات معدّلة جراحياً (`3`):**
    - `app/src/main/java/com/example/ui/navigation/AppRoute.kt`: `761cd20620214b62c607fbb50ccc9c96036d2fda08833505393e969c1c47f60b`
    - `app/src/main/java/com/example/ui/navigation/AppNavGraph.kt`: `5b743db4d3ce61696c3f5ef26dea252faa527b8399ff8d41450aa392c67b7413`
    - `app/src/main/java/com/example/ui/screens/inventory/InventoryScreen.kt`: `efa9d860b13b32b0db34d2dff527f16eb82aeb388c7f111f2d3b928b53fa4224`
  - **بصمة `PROJECT_STATUS.md` قبل الإغلاق:** `bb28490021d32d7a71afd58e92857fd7912cf9311845ca62c708d277609204b1`.
- **ثانياً — الأدلة المعتمدة (من تقرير التنفيذ والتدقيق الجنائي `R1` — دون إعادة تشغيل Build أو Tests أثناء الإغلاق التوثيقي):**
  - **Locked Manifest:** `6` ملفات فقط دون أي ملفات إضافية أو مفقودة.
  - **البصمات المرجعية الإحدى عشرة (`11` ملفاً):** **`MATCH`** (`100%`).
  - **التحقق من Zero-Touch:** **`142/142 OK`** وفق تقرير التنفيذ.
  - **الاختبارات المستهدفة `B2` (`Phase72U7B2CatalogComposeUiTest`):** **`10/10 PASS`**.
  - **اختبارات `U6` المستهدفة (`Phase72U6PosAndInventoryComposeUiTest`):** **`4/4 PASS`**.
  - **مجموعة الاختبارات الكاملة:** **`238/238 PASS`** عبر **`20`** فئة (`0 Failures`، `0 Errors`، `0 Skipped`) موزعة على خمس دفعات غير متداخلة.
  - **بناء `assembleDebug`:** **`BUILD SUCCESSFUL`**.
  - **بصمة `APK` (`app/build/outputs/apk/debug/app-debug.apk`):** `0ea0d13eff6ddb7559f66fd609a8e26d875e3db11583b49ac3e46e01ae030edf` (`20,389,861` بايت).
  - **التدقيق الجنائي `Forensic Audit R1` (`STRICT READ ONLY`):** **`PASS — READY FOR U7-B2 ACCEPTANCE`**.
  - **الملاحظات المانعة والمتوسطة:** لا توجد ملاحظات **`H`** أو **`M`** وفق التدقيق (`0 H`, `0 M`).
- **ثالثاً — الدين التقني غير المانع (`Non-blocking Technical Debt` — مسجّل دون فتح إصلاح حالي):**
  - **`L1`:** غياب فحص `nativeKeyEvent.repeatCount == 0` في معالجة HID Enter (`CatalogDialogs.kt:842`).
  - **`L2`:** الحاجة إلى اختبار مستقل لـ `Key.NumPadEnter` وحالة `isSubmitting` أثناء Enter.
  - **`L3`:** استكمال تغطية إخفاء زر تعيين الباركود الأساسي في وضع القراءة فقط، وفحص نص العملة داخل `ConversionForm` عند غياب العملة.
- **رابعاً — حدود التحقق الصادق (ما لم يُثبت بعد):**
  - لم تُجرَ اختبارات تشغيل أو ماسح باركود HID فعلي أو `Android Keystore` العتادي (TEE/StrongBox) على جهاز Android حقيقي.
  - يبقى الدين التقني السابق لقيد SQLite الدائم لأحادية الباركود الأساسي (`is_primary = 1`) مؤجلاً إلى **`Schema v4`** كما سُجل في إغلاق `U7-A`.

### 7.7 سجل الإغلاق الرسمي: `Phase 7.2-U7-C — CLOSED / ACCEPTED` (`POS Barcode Input Wiring` واكتمال `Phase 7.2-U7`)
- **الحالة الرسمية:** **`CLOSED / ACCEPTED`** (اعتماداً على تقارير التنفيذ `U7-C`، والتصحيح والتحقق `Phase 7.2-U7-C-R2`، وإعادة التدقيق الجنائي `Phase 7.2-U7-C-R3` بحكم **`PASS — READY FOR U7-C ACCEPTANCE`**)، وبذلك تكتمل **`Phase 7.2-U7`** بالكامل عبر **`U7-A + U7-B1 + U7-B2 + U7-C`**.
- **أولاً — نطاق Locked Manifest (`3` ملفات في `U7-C` و`2` ملفان في `R2`) وبصماتها النهائية المعتمدة (`SHA-256`):**
  - `app/src/main/java/com/example/ui/screens/pos/PosViewModel.kt`: `3d3314b0b5e677bbfdc2cd3cf3f64570f96b90caed41716de4014e20d5b589eb` *(معدّل في `U7-C` و`R2`)*
  - `app/src/main/java/com/example/ui/screens/pos/PosScreen.kt`: `a82255977f3b56a62c4080c673b15f7d08c02e42a2ee7c9ba4ff3b1d1c55546c` *(معدّل في `U7-C` فقط، دون مساس في `R2`)*
  - `app/src/test/java/com/example/Phase72U7CPosBarcodeTest.kt`: `4d8cacc32b5017520acc911edba600e1b775584b1fe85c278c13b82c82514f17` *(منشأ في `U7-C` ومحدّث في `R2`)*
  - **بصمة `PROJECT_STATUS.md` قبل الإغلاق:** `b01b051458251b9407f1a29c634fcd35ff42252f167fa4315c929519f0c5a531`.
- **ثانياً — الأدلة المعتمدة (منقولة من تقارير التحقق والتدقيق السابقة في `R2` و`R3` — وليست اختبارات أو بناءً أُعيد تشغيلها أثناء أمر الإغلاق التوثيقي الحالي):**
  - **اختبارات `U7-C` المستهدفة (`Phase72U7CPosBarcodeTest.kt`):** **`29/29 PASS`** (`16` ViewModel + `13` Compose UI).
  - **اختبارات انحدار `U6` (`Phase72U6PosAndInventoryUiTest.kt`):** **`13/13 PASS`** (`9` ViewModel + `4` Compose UI).
  - **مجموعة الاختبارات الكاملة للمشروع:** **`267/267 PASS`** عبر **`22`** فئة اختبار فريدة موزعة على خمس دفعات غير متداخلة (`0 Failures`، `0 Errors`، `0 Skipped`).
  - **بناء `assembleDebug`:** **`BUILD SUCCESSFUL`**.
  - **بصمة `APK` (`app/build/outputs/apk/debug/app-debug.apk`):** `a0c1d0ac9d252e9a248a343cc65417f134b4fd23db27e5773cfd8a7db251aa5a` (`20,611,805` بايت).
  - **التحقق من `Zero-Touch`:** **`146/146 OK`** (`Schema v3` / `3.json`، `InventoryDaos`، `InventoryRepositoryImpl`، `ErpTextFields`، `AppNavGraph`، `Phase72U6PosAndInventoryUiTest` دون أي مساس).
  - **التدقيق الجنائي `R1` + التصحيح `R2` + إعادة التدقيق `R3`:** إغلاق **`M1`** (`barcodeInputRevision`) و**`L1`** و**`L2`** واختبار **`L4`** (عدم الإرسال المزدوج لـ HID في الواجهة)، بنتيجة **`0 H`** و**`0 M`** وحكم نهائي **`PASS — READY FOR U7-C ACCEPTANCE`**.
- **ثالثاً — الملاحظات المؤجلة الصريحة (`DEFERRED / LOW RISK` — وليست عيوباً مغلقة) وحدود التحقق الصادق:**
  1. **`DEFERRED / LOW RISK`:** النافذة النظرية متعددة الخيوط بين `compareAndSet` و`barcodeInputFlow.value = ""` (غير ممكنة عملياً على عقد خيط واحد `Dispatchers.Main.immediate` في Android).
  2. **`DEFERRED / LOW RISK` (`L5`):** المعامل غير المستخدم `cartSnapshot` في `refreshPreviewForProduct` وعدم مسح `latestUnitsById` عند التصفير (آمن عملياً لأن معرفات الوحدات هي UUIDs معزولة بنطاق المتجر).
  3. **`DEFERRED / LOW RISK` (`D5-B`):** إبقاء `PosUiState.storeCurrency` الموروثة من `U6` دون تعديل، مع التحقق من عدم إضافة أي قيمة احتياطية `Currency.SAR` جديدة في `U7-C`.
  4. **حدود البيئة والعتاد الحقيقي:** غياب `.git` في جذر مساحة العمل؛ وعدم إجراء اختبارات على جهاز Android فعلي (لا اختبار لماسح باركود USB/Bluetooth HID فعلي ولا تحقق عتادي من `Android Keystore` داخل TEE/StrongBox).
  5. **دين المخطط السابق:** يظل قيد SQLite الدائم لأحادية الباركود الأساسي (`is_primary = 1`) مؤجلاً إلى **`Schema v4`** كما سُجل في إغلاق `U7-A`.

---

## 8. الحالة التالية المعتمدة

1. تم إغلاق الوحدات **`Phase 7.2-U7-A`** (`Catalog Foundation`) و**`Phase 7.2-U7-B1`** (`CatalogUiState + CatalogViewModel + Acceptance Tests`) و**`Phase 7.2-U7-B2`** (`CatalogScreen + CatalogDialogs + Navigation + Acceptance Tests`) و**`Phase 7.2-U7-C`** (`POS Barcode Input Wiring`) رسمياً بحالة **`CLOSED / ACCEPTED`**، وبذلك اكتملت **`Phase 7.2-U7`** بالكامل.
2. **حالة المرحلة التالية:** **`Phase 7.2-U8: NOT STARTED`** (ولا توجد أي خطة تنفيذ مفتوحة لها ولا يُسمح ببدء أي عمل في `Phase 7.2-U8` أو أي وحدة/مرحلة لاحقة إلا بتفويض مستقل صريح).
3. يبقى الدين التقني المسجّل لإضافة `Partial Unique Index` أو `Trigger` لأحادية الباركود الأساسي (`is_primary = 1`) مؤجلاً إلى **`Schema v4`**، كما يبقى الدين التقني غير المانع من `U7-B2` (`L1`, `L2`, `L3`) والملاحظات المؤجلة **`DEFERRED / LOW RISK`** من `U7-C` (النافذة النظرية متعددة الخيوط، `L5`، و`D5-B`) مسجّلة دون فتح إصلاح حالي.
4. يبقى إغلاق `Phase 7.1-C.8-R2` النهائي خاضعاً لقرار التدقيق المستقل، كما يبقى الاختبار على جهاز Android فعلي (بما يشمل ماسح USB/Bluetooth HID الفعلي و`Android Keystore` العتادي) غير مُثبتَين بعد، وتبقى الفوترة الضريبية والاعتماد المالي والمرتجعات مؤجلة إلى **`Phase 9`**.
