# حالة المشروع — مدير البقالة الذكي (Smart Grocery Manager)

> **تاريخ التحديث:** 2026-12-03  
> **معرّف التطبيق (`applicationId`):** `com.aistudio.smartgrocery.mkrvtx`  
> **حزمة المصدر (`namespace`):** `com.example`  
> **إعدادات SDK / الإصدار في `app/build.gradle.kts`:** `minSdk = 24`, `targetSdk = 36`, `versionCode = 1`, `versionName = "1.0.0-phase1"` *(ملاحظة: لم يُرقَّ `versionName` بعد في Gradle رغم تطور المخطط إلى الإصدار 3)*  
> **المرحلة الحالية:** المرحلة `7.2` — تم تنفيذ الوحدة **`U1` فقط** (مواءمة وتحديث `PROJECT_STATUS.md` مع الواقع الفعلي على القرص).  
> **حالة `Phase 7.1-C.8-R2`:** منفّذة برمجياً ومغطاة بملفات اختبارات مكتوبة، لكنها **غير مُغلقة نهائياً بعد وبانتظار التدقيق المستقل والاعتماد الرسمي**.

---

## 1. البنية الفعلية الحالية للمشروع (Verified Current Architecture on Disk)

تطبيق Android أصلي بلغة **Kotlin** وواجهة **Jetpack Compose** (Material 3) بنمط **Clean Architecture + MVVM** مع دعم كامل للغة العربية واتجاه **RTL** والعمل المحلي أولاً (**Offline-First**) عبر **Room + SQLite (WAL Mode)**.

إجمالي الملفات البرمجية المتحقَّق منها فعلياً على القرص:
- **`app/src/main/java/com/example/`:** **70 ملف Kotlin إنتاجياً**.
- **`app/src/test/java/com/example/`:** **12 ملف Kotlin** (**11** ملف اختبار تحتوي إجمالاً على **86** دالة `@Test` + ملف مساعد `TestSmartGroceryApplication.kt`).
- **`app/schemas/com.example.data.local.database.SmartGroceryDatabase/`:** **3 ملفات مخطط مُصدَّرة** (`1.json`, `2.json`, `3.json`).
- **`app/src/main/res/xml/`:** ملفا قواعد استثناء النسخ الاحتياطي السحابي ونقل الأجهزة (`backup_rules.xml`, `data_extraction_rules.xml`).

```text
app/src/main/java/com/example/ (70 Kotlin files)
├── MainActivity.kt                           # نقطة الدخول، Edge-to-Edge، والسمة التفاعلية
├── SmartGroceryApplication.kt                # تهيئة AppContainer وتشغيل التحقق غير المتزامن للإقلاع
├── di/ (1)
│   └── AppContainer.kt                       # حقن الاعتماديات اليدوي (Constructor Injection)
├── core/ (6)
│   ├── feedback/FeedbackManager.kt           # ناقل موحد لرسائل النجاح والخطأ والتنبيه
│   ├── money/Money.kt                        # نوع مالي دقيق مبني على BigDecimal فقط
│   ├── result/AppResult.kt                   # نتائج موحدة Success / Error ورموز أخطاء
│   ├── security/PinHasher.kt                 # اشتقاق PBKDF2-HMAC-SHA256 (100,000 دورة، نطاق 10k..1M) وتوافق ترقية SHA-256 القديم
│   ├── storage/StoreLogoStorage.kt           # حفظ وإدارة شعار المتجر محلياً
│   └── util/ArabicFormatters.kt              # تنسيق العملات والتواريخ والأحجام وتوليد المعرفات
├── domain/ (15)
│   ├── inventory/WacCalculator.kt            # محرك المتوسط المرجح المتحرك (WAC) بدقة BigDecimal
│   ├── model/ (8)                            # Store, Currency, UserAccount, UserRole, AppSettings, AuditLog, BackupMetadata, InventoryModels
│   ├── repository/ (2)                       # Repositories.kt (الأساسية), InventoryRepositories.kt (المخزون والمستودعات)
│   └── usecase/ (4)                          # InitializeStoreUseCase, ManageUsersUseCase, UpdateStoreAndSettingsUseCase, BackupRestoreUseCase
├── data/ (17)
│   ├── backup/ (3)
│   │   ├── BackupSerializer.kt               # تسلسل/فك تسلسل JSON لـ 17 جدولاً + تحقق SHA-256
│   │   ├── RecoveryJournalManager.kt         # سجل التعافي (STAGE_VERIFIED / RESTORE_COMMITTED) وفحص WAL المعزول
│   │   └── StagedAtomicRestoreEngine.kt      # محرك الاستعادة الذرية على مرحلتين مع التحقق الكامل بعد الاستبدال
│   ├── local/
│   │   ├── dao/ (2)                          # CoreDaos.kt (6 DAOs), InventoryDaos.kt (5 DAOs)
│   │   ├── database/ (5)                     # SmartGroceryDatabase.kt (v3), DatabaseMigrations.kt (1->2, 2->3),
│   │   │                                     # DatabaseHolder.kt (بوابة الإقلاع غير المتزامنة), InventorySchemaTriggers.kt (16 Trigger), Converters.kt
│   │   ├── entity/ (2)                       # CoreEntities.kt (7 جداول), InventoryEntities.kt (10 جداول)
│   │   └── security/ (1)                     # OwnerRecoveryVerifierStore.kt (AES-256-GCM + Key Ratchet v3)
│   ├── mapper/ (2)                           # EntityMappers.kt, InventoryMappers.kt
│   └── repository/ (2)                       # RepositoryImpls.kt (الأساسية + Path A/B + ترقية PIN بـ CAS), InventoryRepositoryImpl.kt
└── ui/ (29)
    ├── theme/ (4)                            # Color.kt, DesignTokens.kt, Theme.kt, Type.kt
    ├── components/ (7)                       # ErpButtons, ErpCards, ErpDataTable, ErpDialogs, ErpFeedbackHost, ErpTextFields, StoreConfigSections
    ├── navigation/ (2)                       # AppRoute.kt, AppNavGraph.kt
    └── screens/ (16)                         # Splash (2), StoreSetup (2), Dashboard (2), Users (2), AuditLog (2),
                                              # Backup (2), Settings (2), MoreMenuScreen (1), ErpModuleScreens (1)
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

### واجهات الوصول للبيانات (11 DAOs)
- **في `CoreDaos.kt` (6 DAOs):** `StoreDao`, `CurrencyDao`, `UserDao`, `SettingsDao`, `AuditLogDao`, `BackupRecordDao`.
- **في `InventoryDaos.kt` (5 DAOs):** `WarehouseDao`, `ProductCategoryDao`, `UnitOfMeasureDao`, `ProductDao`, `StockLedgerDao`.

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

### 4.2 ترتيب صرف الدفعات: `FEFO` (الأقرب انتهاءً للصلاحية يُصرف أولاً)
- **القرار المعتمد:** اعتماد قاعدة **FEFO (First-Expired, First-Out)** لترتيب صرف الدفعات للأصناف ذات الصلاحية.
- **الحالة الفعلية في الكود (تمييز دقيق):**
  - **موجود حالياً على القرص:** جدول `product_batches` (`ProductBatchEntity`)، حقل `trackExpiry` في `ProductEntity`، واستعلام `StockLedgerDao.observeBatchesForProduct` الذي يرتّب الدفعات بـ `ORDER BY expiry_date_epoch_day ASC` (ترتيب FEFO للعرض)، إضافةً إلى إلزام تمرير `(batchNumber, expiryDateEpochDay)` الصريح عند تسجيل حركة لصنف له `trackExpiry == true` في `InventoryRepositoryImpl.postStockMovement`.
  - **غير منفّذ بعد في الكود:** **لا يوجد حالياً** محرك تخصيص/صرف FEFO تلقائي (Automatic FEFO Allocation / Multi-Batch Splitting) في طبقة Domain/Data عند حركات الصرف الصادرة (`OUT`)، كما لا توجد شاشات واجهة مخزون أو بيع متصلة بتخصيص الدفعات تلقائياً.

### 4.3 منع بيع الأصناف منتهية الصلاحية والسماح بحركات `EXPIRY_OUT`
- **القرار المعتمد:**
  1. **حظر بيع المنتجات أو الدفعات منتهية الصلاحية** (`SALE_OUT` مرفوض قطعياً لأي دفعة انتهت صلاحيتها).
  2. **السماح الصريح بحركات `EXPIRY_OUT`** (إخراج منتهي الصلاحية) لتنزيل الكميات المنتهية من المخزون محاسبياً وتوثيقها في الدفتر.
- **الحالة الفعلية في الكود (تمييز دقيق):**
  - **موجود حالياً على القرص:** قيمة التعداد `StockMovementType.EXPIRY_OUT(StockDirection.OUT, "إخراج منتهي الصلاحية")` معرّفة في `InventoryModels.kt`، وتواريخ الصلاحية محفوظة في `product_batches` و`stock_movement_lines`.
  - **غير منفّذ بعد في الكود:** **لا يوجد حالياً** في `InventoryRepositoryImpl.postStockMovement` فحص زمني يرفض حركة `SALE_OUT` عند كون `expiryDateEpochDay` أقدم من تاريخ اليوم، ولا يوجد مسار تحقق مخصص يفرّق سلوكياً بين منع `SALE_OUT` على الدفعة المنتهية والسماح بـ `EXPIRY_OUT` عليها. *(تم التحقق المباشر من `InventoryRepositoryImpl.kt`: صفر مطابقات لـ `EXPIRY_OUT` في منطق التحقق الحالي).*

### 4.4 المرتجعات (Returns) — مؤجلة للمرحلة 9 (توثيق العقد المعماري فقط)
- **القرار المعتمد:** **تأجيل التنفيذ الكامل لوظائف المرتجعات إلى المرحلة 9 (Phase 9)**، والاكتفاء حالياً بتوثيق **العقد المعماري فقط**.
- **العقد المعماري الموثّق للمرحلة 9:**
  1. جميع قيود المرتجعات تُسجَّل كحركات إضافية غير قابلة للتعديل أو الحذف (`Append-Only`) في `stock_movements` و`stock_movement_lines` وموثّقة في `audit_logs`.
  2. مرتجع المبيعات (`RETURN_IN`) يعيد الكمية إلى المستودع والدفعة وفق تكلفة المرجع/المتوسط المرجح (`WAC`) مع احترام صلاحية الدفعة (عدم السماح بإعادة بيع دفعة منتهية).
  3. مرتجع المشتريات (`RETURN_OUT`) يخصم من رصيد المستودع والدفعة المحددة دون السماح برصيد سالب أو كسر اتساق `WAC`.
  4. الربط الكامل بفواتير البيع والشراء الأصلية، والذمم (العملاء/الموردون)، وحركة الصندوق، وواجهات المستخدم يُنفَّذ حصراً في المرحلة 9.
- **الحالة الفعلية في الكود (للشفافية):**
  - تحتوي `InventoryModels.kt` على قيمتي التعداد `StockMovementType.RETURN_IN` و`StockMovementType.RETURN_OUT` ضمن دفتر المخزون منخفض المستوى، ويوجد في `InventoryRepositoryImpl.kt` سطران لتمرير تكلفة `RETURN_IN` من الـ WAC الحالي عند عدم تحديد تكلفة، بينما **لا يوجد** أي تنفيذ لفواتير المرتجعات أو شاشاتها أو سير عملها (ومطابقات `RETURN_OUT` في `InventoryRepositoryImpl.kt` = `0`).

---

## 5. حالة الواجهات والوظائف الفعلية مقابل ما لم يُربط بعد

- **الشاشات والوظائف المربوطة فعلياً بقاعدة البيانات وViewModels:**
  - `SplashScreen`, `StoreSetupScreen`, `DashboardScreen`, `UsersScreen` (5 أدوار ومصفوفة صلاحيات)، `AuditLogScreen`, `BackupScreen` (النسخ الاحتياطي والاستعادة الذرية عبر SAF ولقطات محلية)، `SettingsScreen`، والتنقل المتجاوب RTL (`AppNavGraph`, `MoreMenuScreen`).
- **طبقة بيانات ومنطق المخزون (مكتوبة في `data/` و`domain/`):**
  - `WacCalculator.kt`، الجداول الـ 10 للمخزون، الـ 5 DAOs في `InventoryDaos.kt`، `InventoryRepositoryImpl.kt`، والـ 16 Trigger.
- **شاشات الأقسام التي لا تزال واجهات تمهيدية (`ErpModuleScreens.kt` — غير مربوطة بـ `InventoryRepository` بعد):**
  - `نقطة البيع (POS)`، `المبيعات`، `المشتريات`، `المخزون`، `الصناديق`، `العملاء والديون`، `المصروفات`، `التقارير` — تعرض بيانات المتجر الفعلية وحالات فارغة صريحة دون ربط تشغيلي كامل بعمليات البيع أو المخزون بعد.

---

## 6. حالة المرحلة `7.2` ووحداتها (`U1` – `U8`)

| الوحدة | الحالة الحالية | التوضيح الدقيق |
|---|---|---|
| **`U1`** | **مكتملة التنفيذ (ضمن التفويض الحالي فقط)** | تحديث `PROJECT_STATUS.md` ليعكس الواقع الفعلي للمشروع والسياسات المعتمدة والفجوات بدقة، بانتظار المراجعة قبل أي خطوة تالية. |
| **`U2`** | **لم تبدأ (Not Started)** | بانتظار تفويض مستقل. *(التوصيف التفصيلي غير مضمّن كملف داخل المستودع).* |
| **`U3`** | **لم تبدأ (Not Started)** | بانتظار تفويض مستقل. |
| **`U4`** | **لم تبدأ (Not Started)** | بانتظار تفويض مستقل. |
| **`U5`** | **لم تبدأ (Not Started)** | بانتظار تفويض مستقل. |
| **`U6`** | **لم تبدأ (Not Started)** | بانتظار تفويض مستقل. |
| **`U7`** | **لم تبدأ (Not Started)** | بانتظار تفويض مستقل. |
| **`U8`** | **لم تبدأ (Not Started)** | بانتظار تفويض مستقل. |

> **تنبيه التزام:** يُحظر البدء في `U2` أو أي وحدة لاحقة أو تعديل أي ملف كود/اختبار/مخطط/Gradle دون تفويض صريح ومستقل.

---

## 7. حالة الاختبارات والبناء (فصل صارم بين المكتوب والمشغَّل فعلياً)

### 7.1 ملفات الاختبارات المكتوبة فعلياً على القرص (`app/src/test/java/com/example/`)

| ملف الاختبار | عدد دوال `@Test` المكتوبة في الملف | النطاق المغطى في الكود |
|---|---:|---|
| `Phase71C8R2SecurityRemediationTest.kt` | 19 | Key Ratchet v3، بوابة الإقلاع غير المتزامنة، فحص WAL المعزول، Path A/B، CAS PIN، قواعد Auto Backup |
| `RestoreConcurrencySafetyTest.kt` | 11 | سلامة التزامن وإلغاء التدفقات وحواجز الاستعادة |
| `FileBackedAtomicRestoreSafetyTest.kt` | 10 | الاستعادة الذرية على ملفات SQLite الحقيقية وسيناريوهات التعطل |
| `Phase71C8R1RemediationTest.kt` | 10 | معالجات C.8-R1 لعزل المالك وسجل التعافي |
| `Phase71CSecurityAndBackupTest.kt` | 8 | أمن PBKDF2 والنسخ الاحتياطي والاستعادة لـ 17 جدولاً |
| `StoreSetupAndSettingsTest.kt` | 8 | تأسيس المتجر والإعدادات والعملات وتحديثها |
| `Phase71InventoryFoundationTest.kt` | 7 | أساس المخزون، WAC، المشغّلات الـ 16، ودفتر الحركات |
| `Phase1AuditVerificationTest.kt` | 6 | تدقيق المرحلة الأولى، RTL، واستمرارية البيانات |
| `SmartGroceryFoundationTest.kt` | 5 | الأساس المعماري، `Money`، الصلاحيات، وسجل التدقيق |
| `ExampleRobolectricTest.kt` | 1 | اختبار تهيئة Robolectric الأساسي |
| `ExampleUnitTest.kt` | 1 | اختبار وحدة JVM أساسي |
| `TestSmartGroceryApplication.kt` | 0 | تطبيق اختباري مساعد لـ Robolectric |
| **الإجمالي المكتوب على القرص** | **86 دالة `@Test`** | موزعة على **11 ملف اختبار** + ملف تطبيق اختباري واحد |

### 7.2 حالة التشغيل الفعلي للبناء والاختبارات ومخرجات القرص
- **التشغيل الفعلي خلال الوحدة `U1`:** **لم يتم تشغيل أي اختبارات (`gradle test`) ولا أي عملية بناء (`compile_applet` / `assembleDebug`) خلال `U1`**، لأن التفويض حصر `U1` في التوثيق فقط ومنع تشغيل البناء والاختبارات.
- **حالة تقارير JUnit XML على القرص حالياً (`app/build/test-results/`):** يوجد حالياً **`0` ملفات XML** في `app/build/test-results/` ضمن حالة الحاوية الحالية؛ وبالتالي **لا توجد تقارير تشغيل حية حديثة على القرص** في هذه اللحظة لإثبات إعادة تشغيل الـ 86 اختباراً حديثاً، وأي تحقق تنفيذي جديد يتطلب تشغيلاً مصرحاً به لاحقاً.
- **حالة حزمة Debug APK الموجودة على القرص:** يوجد ملف سابق `app/build/outputs/apk/debug/app-debug.apk` (الحجم: `19,601,141` بايت، `SHA-256`: `d2f39dcb5372501b54d3f7204b9f650b4814a6faed9e4492c20a59e48179fd65`) وهو أثر بناء سابق لم يُنتَج ولم يُعَد التحقق منه خلال `U1`.
- **مستودع Git:** لا يوجد مجلد `.git` داخل جذر المشروع في هذه البيئة (`GIT_PRESENT = false`).

---

## 8. الخطوة التالية المعتمدة (بانتظار التفويض)

1. مراجعة واعتماد تحديث `PROJECT_STATUS.md` (إغلاق الوحدة `U1`).
2. انتظار قرار التدقيق المستقل بخصوص إغلاق `Phase 7.1-C.8-R2` أو تسجيل أي ملاحظات إضافية.
3. عدم البدء في الوحدة **`U2`** من المرحلة `7.2` إلا بعد صدور تفويض صريح ومستقل يحدد نطاقها.
