# حالة المشروع — مدير البقالة الذكي (Smart Grocery Manager)

> **تاريخ التحديث:** 2026-12-08  
> **معرّف التطبيق (`applicationId`):** `com.aistudio.smartgrocery.mkrvtx`  
> **حزمة المصدر (`namespace`):** `com.example`  
> **إعدادات SDK / الإصدار في `app/build.gradle.kts`:** `minSdk = 24`, `targetSdk = 36`, `versionCode = 1`, `versionName = "1.0.0-phase1"` *(ملاحظة: لم يُرقَّ `versionName` بعد في Gradle رغم تطور المخطط إلى الإصدار 3)*  
> **المرحلة الحالية:** المرحلة `7.2` — تم إغلاق الوحدات **`U1` و`U2` و`U3` و`U4` (بعد تصحيح `U4-R2`) و`U5` و`U6` (بجميع أجزائها `U6-A`, `U6-B-R1`, `U6-C` والتدقيق الجنائي التكميلي والنهائي — `APPROVED WITH NON-CRITICAL NOTES`) رسمياً**. الوحدة **`U7` (وما بعدها) لم تبدأ بعد** وبانتظار موافقة وتفويض مستقل.  
> **حالة `Phase 7.1-C.8-R2`:** منفّذة برمجياً ومغطاة بملفات اختبارات ناجحة، لكنها **غير مُغلقة نهائياً بعد وبانتظار التدقيق المستقل والاعتماد الرسمي**.

---

## 1. البنية الفعلية الحالية للمشروع (Verified Current Architecture on Disk)

تطبيق Android أصلي بلغة **Kotlin** وواجهة **Jetpack Compose** (Material 3) بنمط **Clean Architecture + MVVM** مع دعم كامل للغة العربية واتجاه **RTL** والعمل المحلي أولاً (**Offline-First**) عبر **Room + SQLite (WAL Mode)**.

إجمالي الملفات البرمجية المتحقَّق منها فعلياً على القرص:
- **`app/src/main/java/com/example/`:** **75 ملف Kotlin إنتاجياً**.
- **`app/src/test/java/com/example/`:** **17 ملف Kotlin** (**16** ملف اختبار تحتوي إجمالاً على **195** دالة `@Test` وتنتج **17** ملف JUnit XML + ملف مساعد `TestSmartGroceryApplication.kt`).
- **`app/schemas/com.example.data.local.database.SmartGroceryDatabase/`:** **3 ملفات مخطط مُصدَّرة** (`1.json`, `2.json`, `3.json`).
- **`app/src/main/res/xml/`:** ملفا قواعد استثناء النسخ الاحتياطي السحابي ونقل الأجهزة (`backup_rules.xml`, `data_extraction_rules.xml`).

```text
app/src/main/java/com/example/ (75 Kotlin files)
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
├── domain/ (16)
│   ├── inventory/ (2)                        # WacCalculator.kt (محرك WAC), FefoAllocator.kt (محرك تخصيص FEFO النقي — U2)
│   ├── model/ (8)                            # Store, Currency, UserAccount, UserRole, AppSettings, AuditLog, BackupMetadata, InventoryModels
│   ├── repository/ (2)                       # Repositories.kt (الأساسية), InventoryRepositories.kt (المخزون والمستودعات واستعلامات FEFO)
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
└── ui/ (33)
    ├── theme/ (4)                            # Color.kt, DesignTokens.kt, Theme.kt, Type.kt
    ├── components/ (7)                       # ErpButtons, ErpCards, ErpDataTable, ErpDialogs, ErpFeedbackHost, ErpTextFields, StoreConfigSections
    ├── navigation/ (2)                       # AppRoute.kt, AppNavGraph.kt
    └── screens/ (20)                         # Splash (2), StoreSetup (2), Dashboard (2), Users (2), AuditLog (2),
                                              # Backup (2), Settings (2), Pos (2 — U6), Inventory (2 — U6), MoreMenuScreen (1), ErpModuleScreens (1)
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
  - **السياسة المحاسبية المعتمدة عند تقسيم FEFO (`Phase 7.2-U5`):** يُطبَّق `WacCalculator.applyOutbound` (`RoundingMode.HALF_UP` لمنزلتين عشريتين لتكلفة السطر و6 منازل لـ `WAC`) بشكل متسلسل **لكل قطعة مقسّمة** وفق تسلسل `ledgerSeq` لضمان تطابق إعادة البناء الحتمية `WacCalculator.rebuildDeterministically`. قد يُحدث هذا التقسيم فرق تقريب طفيف (`±0.01` لكل قطعة إضافية) بين تكلفة البضاعة المباعة (`COGS`) وقيمة المخزون المتبقي في نهاية الفترة المحاسبية مقارنةً ببيع الكمية كسطر واحد، غير أن هذا الفرق **يُمتص ذاتياً بالكامل عند تصفير الرصيد (`qtyAfter == 0`)** بحيث يعود الرصيد إلى `Q = 0.0000` و`V = 0.00` و`WAC = 0.000000` دون أي كسور يتيمة.

### 4.2 ترتيب صرف الدفعات: `FEFO` (الأقرب انتهاءً للصلاحية يُصرف أولاً)
- **القرار المعتمد:** اعتماد قاعدة **FEFO (First-Expired, First-Out)** لترتيب صرف الدفعات للأصناف ذات الصلاحية مع إبقاء **WAC** طريقة التقييم المحاسبي الوحيدة.
- **الحالة الفعلية في الكود (تمييز دقيق):**
  - **موجود ومنفّذ حالياً على القرص (`U2` و`U3` و`U5` و`U6`):**
    - محرك التخصيص النقي `FefoAllocator.kt` (`U2`) المغطى بـ 45 اختبار وحدة (`FefoAllocatorTest.kt`).
    - طبقة استعلامات FEFO وتخطيط التخصيص وفحص اتساق الدفعات (`getAllBatchesForProductFefo`, `getValidBatchesForProductFefo`, `getExpiredBatchesForProduct`, `planFefoAllocation`, `checkProductBatchConsistency`) في `InventoryRepositoryImpl.kt` و`InventoryDaos.kt` (`U3`) المغطاة بـ 20 اختباراً (`Phase72U3FefoBatchQueryTest.kt`).
    - التخصيص التلقائي لدفعات FEFO داخل `SALE_OUT` (Automatic FEFO Allocation / Multi-Batch Splitting) في `InventoryRepositoryImpl.kt` (`U5`)، بما يشمل التزامن مع السطور الصريحة في الحركة نفسها، حارس دقة `inputQty` قبل Idempotency، ومعالجة تصادم `NULL` بالبديل B، والمغطى بـ 17 اختباراً (`Phase72U5FefoSaleAutoAllocationTest.kt`).
    - تكامل FEFO التشغيلي مع شاشتي نقطة البيع (`PosScreen`/`PosViewModel`) والمخزون (`InventoryScreen`/`InventoryViewModel`) (`U6` — معتمدة بحالة `APPROVED WITH NON-CRITICAL NOTES`)، بمبدأ Fail-Closed لمعاينات الأصناف المتتبعة للصلاحية، وتجميد `PendingSalePayload` وإعادة المحاولة الحرفية (`Verbatim Retry`)، وحماية `SessionScopeKey` و`Recovery`، ومصفوفة RBAC للأدوار الستة بتحقق `audit_logs Delta == 0`، والمغطى بـ 13 اختباراً جديداً (`Phase72U6PosAndInventoryUiTest.kt`).
  - **مؤجل للمراحل اللاحقة:** الفوترة الضريبية المعتمدة والقيود المالية والمرتجعات (مؤجلة إلى `Phase 9`)، والوحدات **`U7+`** لم تبدأ بعد وبانتظار تفويض مستقل.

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
  - **`PosScreen` + `PosViewModel` (`Phase 7.2-U6`):** شاشة نقطة بيع تشغيلية مربوطة بـ `InventoryRepository` وتخصيص FEFO التلقائي في `SALE_OUT` مع معاينة FEFO التقديرية بوضع Fail-Closed و`PendingSalePayload`/`Verbatim Retry` وملخص صرف مخزني تشغيلي (`PosSaleDispatchSummary` — ليس فاتورة ضريبية أو قيداً مالياً معتمداً).
  - **`InventoryScreen` + `InventoryViewModel` (`Phase 7.2-U6`):** شاشة مخزون مربوطة بـ `InventoryRepository` مع حجب التكلفة (`WAC` / إجمالي قيمة المخزون) لغير المخوّلين وأثناء `Recovery`، ولوحة تفاصيل دفعات FEFO والمنتهية وتقرير اتساق الدفعات (`U3`) المحروسة بـ RBAC للأدوار الستة.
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
| **`U7`** | **لم تبدأ بعد (Not Started)** | بانتظار موافقة وتفويض مستقل. |
| **`U8`** | **لم تبدأ بعد (Not Started)** | بانتظار موافقة وتفويض مستقل. |

> **تنبيه التزام:** **`Phase 7.2-U7` (وما بعدها) لم تبدأ بعد**؛ يُحظر البدء في `U7` أو أي وحدة/مرحلة لاحقة أو تنفيذ أي تحسين برمجي أو تعديل أي ملف كود/اختبار/مخطط/Gradle دون تفويض صريح ومستقل.

---

## 7. حالة الاختبارات والبناء والتحقق الجنائي (إغلاق `Phase 7.2-U6`)

### 7.1 ملفات الاختبارات ونتائج التشغيل الفعلية من تقارير JUnit XML (`app/build/test-results/testDebugUnitTest/`)

| ملف / صنف الاختبار (`JUnit XML`) | JUnit XML Tests | Passed | Failed | Errors | Skipped | النطاق المغطى |
|---|---:|---:|---:|---:|---:|---|
| `FefoAllocatorTest.kt` | 45 | 45 | 0 | 0 | 0 | محرك تخصيص FEFO النقي وحدود الدقة والترتيب (`U2`) |
| `Phase72U3FefoBatchQueryTest.kt` | 20 | 20 | 0 | 0 | 0 | استعلامات FEFO وتخطيط التخصيص واتساق الدفعات وعزل المتاجر (`U3`) |
| `Phase71C8R2SecurityRemediationTest.kt` | 19 | 19 | 0 | 0 | 0 | Key Ratchet v3، بوابة الإقلاع غير المتزامنة، فحص WAL المعزول، Path A/B، CAS PIN، قواعد Auto Backup |
| `Phase72U5FefoSaleAutoAllocationTest.kt` | 17 | 17 | 0 | 0 | 0 | التوزيع التلقائي FEFO في `SALE_OUT`، تقسيم WAC والتصفير، تزامن الصريح مع التلقائي، حارس دقة `inputQty`، بديل B لتصادم `NULL`، التزامن، واستعادة V3 (`U5`) |
| `Phase72U4ExpiredBatchSaleBlockTest.kt` | 14 | 14 | 0 | 0 | 0 | منع بيع المنتهي، `EXPIRY_OUT`، `DAMAGE_OUT`، التوافق الجزئي، RBAC، التحديث المقيد، WAC والاستعادة الملفية (`U4` + `U4-R2`) |
| `RestoreConcurrencySafetyTest.kt` *(بإصلاح خط الأساس المستقل)* | 11 | 11 | 0 | 0 | 0 | سلامة التزامن وإلغاء التدفقات وحواجز الاستعادة (إصلاح سباق `hasPreservedRollback` بتفويض مستقل سابق لـ U6-C) |
| `FileBackedAtomicRestoreSafetyTest.kt` | 10 | 10 | 0 | 0 | 0 | الاستعادة الذرية على ملفات SQLite الحقيقية وسيناريوهات التعطل |
| `Phase71C8R1RemediationTest.kt` | 10 | 10 | 0 | 0 | 0 | معالجات C.8-R1 لعزل المالك وسجل التعافي |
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
| **الإجمالي (`17` ملف JUnit XML)** | **195** | **195** | **0** | **0** | **0** | **`182` خط أساس + `13` جديد في `U6` (`9` ViewModel + `4` Compose UI) — جميع اختبارات JVM / Robolectric / Room SQLite V3 / Compose UI ناجحة** |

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

---

## 8. الخطوة التالية المعتمدة (بانتظار التفويض)

1. تم إغلاق الوحدة **`Phase 7.2-U6`** رسمياً بجميع أجزائها (`U6-A`, `U6-B-R1`, `U6-C`, التدقيق الجنائي التكميلي والنهائي) بحالة **`APPROVED WITH NON-CRITICAL NOTES`** وتوثيق أدلة التحقق والملاحظات غير الحرجة وحدود التحقق في `PROJECT_STATUS.md`.
2. **الوحدة `Phase 7.2-U7` (وما بعدها) لم تبدأ بعد**؛ التوقف الكامل هنا بانتظار موافقة وتفويض مستقل لبدء أي وحدة أو مرحلة لاحقة.
3. يبقى إغلاق `Phase 7.1-C.8-R2` النهائي خاضعاً لقرار التدقيق المستقل، كما يبقى الاختبار على جهاز Android فعلي غير منفَّذ بعد، وتبقى الفوترة الضريبية والاعتماد المالي مؤجلَين إلى **`Phase 9`**.
