# حالة المشروع — مدير البقالة الذكي (Smart Grocery Manager)

> **تاريخ التحديث:** 2026-11-30  
> **الإصدار التأسيسي:** `1.0.0-phase1`  
> **المرحلة الحالية:** المرحلة الأولى — الأساس المعماري ونظام التصميم وقاعدة البيانات المحلية (مكتملة البناء والاختبار).

---

## 1. البنية الحالية (Current Architecture)

يعتمد المشروع على تطبيق Android أصلي بلغة **Kotlin** وواجهة **Jetpack Compose** بنمط **Clean Architecture + MVVM** مع دعم كامل للغة العربية واتجاه **RTL** ومبدأ العمل المحلي أولاً (**Offline-First**) عبر **Room + SQLite**:

```text
app/src/main/java/com/example/
├── MainActivity.kt                      # نقطة الدخول وتفعيل Edge-to-Edge والسمة التفاعلية
├── SmartGroceryApplication.kt           # تهيئة حاوية الحقن AppContainer
├── di/
│   └── AppContainer.kt                  # حقن الاعتماديات بالبنّاء (Constructor Injection)
├── core/
│   ├── money/Money.kt                   # نوع مالي دقيق مبني على BigDecimal فقط (scale=2, HALF_UP)
│   ├── result/AppResult.kt              # نتائج موحدة Success / Error ورموز أخطاء
│   ├── feedback/FeedbackManager.kt      # ناقل موحد لرسائل النجاح والخطأ والتنبيه
│   ├── security/PinHasher.kt            # تشفير PIN بملح عشوائي Salted SHA-256 وبصمة SHA-256
│   └── util/ArabicFormatters.kt         # تنسيق العملات والتواريخ والأحجام وتوليد المعرفات
├── domain/
│   ├── model/                           # Store, Currency, UserAccount, UserRole, Permission, AppSettings, AuditLog, BackupMetadata
│   ├── repository/Repositories.kt       # عقود المستودعات المجردة
│   └── usecase/                         # InitializeStore, ManageUsers, UpdateStoreAndSettings, BackupRestore
├── data/
│   ├── local/
│   │   ├── database/                    # SmartGroceryDatabase (WAL), DatabaseMigrations, Converters (BigDecimal <-> TEXT)
│   │   ├── entity/CoreEntities.kt       # 5 جداول أساسية معزولة بـ storeId ومفاتيح أجنبية وفهارس
│   │   └── dao/CoreDaos.kt              # استعلامات تفاعلية Flow وعمليات suspend
│   ├── backup/BackupSerializer.kt       # تصدير/استعادة JSON بدقة نصية لـ BigDecimal وتحقق SHA-256
│   ├── mapper/EntityMappers.kt          # التحويل بين كيانات Room ونماذج Domain
│   └── repository/RepositoryImpls.kt    # تطبيقات المستودعات ومعاملات Room الذرية
└── ui/
    ├── theme/                           # DesignTokens, Color (#0E4D30 + أبيض + رمادي فاتح), Type (Cairo + IBM Plex Mono), Theme (RTL)
    ├── components/                      # ErpButtons, ErpTextFields, ErpCards (PageHeader/Kpi/AlertStrip/EmptyState), ErpDataTable, ErpFeedbackHost, ErpDialogs
    ├── navigation/                      # AppRoute (14 مساراً)، AppNavGraph (هاتف: شريط سفلي + المزيد + درج RTL | تابلت: قائمة جانبية دائمة)
    └── screens/                         # Splash, StoreSetup, Dashboard, MoreMenu, ErpModuleScreens (POS/Sales/Purchases/Inventory/CashBox/Customers/Expenses/Reports), Users, AuditLog, Backup, Settings
```

---

## 2. الملفات التي تم إنشاؤها وتحديثها

### إعدادات المشروع والموارد والأيقونات
- `metadata.json` — توحيد اسم التطبيق ووصفه على المنصة (`مدير البقالة الذكي`).
- `settings.gradle.kts` — تحديث اسم المشروع إلى `Smart Grocery Manager`.
- `app/build.gradle.kts` — تعيين `applicationId` فريد (`com.aistudio.smartgrocery.mkrvtx`)، تفعيل `navigation-compose`، وتعطيل الحزم غير المستخدمة في المرحلة الأولى.
- `app/src/main/AndroidManifest.xml` — تسجيل `SmartGroceryApplication` ودعم RTL والأيقونة التكيفية.
- `app/src/main/res/values/strings.xml` — النصوص العربية الكاملة للواجهة.
- `app/src/main/res/font/cairo.ttf` و `ibm_plex_mono.ttf` — خطوط محلية مدمجة للواجهة العربية والأرقام المحاسبية التبادلية.
- `app/src/main/res/drawable/ic_smart_grocery_logo_*.jpg` و `img_erp_hero_pattern_*.jpg` وملفات `ic_launcher_*` و `mipmap-*` — هوية بصرية وأيقونة تكيفية مخصصة.

### الطبقات البرمجية والاختبارات
- `core/`: `Money.kt`, `AppResult.kt`, `FeedbackManager.kt`, `PinHasher.kt`, `ArabicFormatters.kt`.
- `domain/`: `Currency.kt`, `Store.kt`, `UserRole.kt`, `UserAccount.kt`, `AppSettings.kt`, `AuditLog.kt`, `BackupMetadata.kt`, `Repositories.kt`, `InitializeStoreUseCase.kt`, `ManageUsersUseCase.kt`, `UpdateStoreAndSettingsUseCase.kt`, `BackupRestoreUseCase.kt`.
- `data/`: `CoreEntities.kt`, `Converters.kt`, `CoreDaos.kt`, `DatabaseMigrations.kt`, `SmartGroceryDatabase.kt`, `EntityMappers.kt`, `BackupSerializer.kt`, `RepositoryImpls.kt`.
- `di/` و الجذر: `AppContainer.kt`, `SmartGroceryApplication.kt`, `MainActivity.kt`.
- `ui/`: `DesignTokens.kt`, `Color.kt`, `Type.kt`, `Theme.kt`, `ErpButtons.kt`, `ErpTextFields.kt`, `ErpCards.kt`, `ErpDataTable.kt`, `ErpFeedbackHost.kt`, `ErpDialogs.kt`, `AppRoute.kt`, `AppNavGraph.kt`, `MoreMenuScreen.kt`, `ErpModuleScreens.kt`, و7 شاشات تأسيسية مفعّلة بالكامل مع ViewModels الخاصة بها.
- `test/`: `SmartGroceryFoundationTest.kt`, `Phase1AuditVerificationTest.kt`, و `ExampleRobolectricTest.kt`.

---

## 3. الوظائف المنفذة فعلياً (متصلة بقاعدة البيانات)

1. **شاشة البداية (`SplashScreen`)**: تفحص قاعدة بيانات SQLite فعلياً وتوجّه تلقائياً إلى الإعداد الأولي عند التشغيل الأول، أو مباشرة إلى لوحة التحكم إذا كان المتجر مؤسساً.
2. **شاشة الإعداد الأولي للمتجر (`StoreSetupScreen`)**: تنشئ المتجر بـ `storeId` فريد + حساب المالك برمز PIN مشفّر (`Salted SHA-256`) + الإعدادات المالية الدقيقة (`BigDecimal`) + أول قيد تدقيق في معاملة ذرية واحدة (`withTransaction`).
3. **لوحة التحكم التجارية (`DashboardScreen`)**: ترويسة تنفيذية هادئة بالأخضر الداكن، شريط وصول سريع للكاشير، شبكة بطاقات مؤشرات متجاوبة (المبيعات، المشتريات، الربح، الصندوق ورأس المال الافتتاحي الحقيقي، الديون، المخزون وحد التنبيه الحقيقي)، لوحة تنبيهات مرتبطة بحالة SQLite (النسخ الاحتياطي، الفريق، المخزون)، مؤشرات الأمان، وجدول أحدث قيود التدقيق — بدون أي أرقام وهمية.
4. **واجهات أقسام النظام والتنقل المتجاوب (هاتف وتابلت)**:
   - شريط سفلي عملي للهواتف (`الرئيسية`، `الكاشير`، `المخزون`، `العملاء`، `المزيد`) مع قائمة `MoreMenuScreen` ودرج جانبي RTL للأقسام الكثيرة، وقائمة جانبية مصنّفة دائمة على التابلت (`>= 720dp`).
   - شاشات كاملة التصميم لجميع أقسام النظام (`نقطة البيع`، `المبيعات`، `المشتريات`، `المخزون`، `الصناديق`، `العملاء والديون`، `المصروفات`، `التقارير`) تعرض بيانات المتجر الحقيقية (العملة، الضريبة، الرصيد الافتتاحي، حد التنبيه) وحالات فارغة واضحة وصادقة عند عدم وجود سجلات.
5. **نظام المستخدمين والصلاحيات (`UsersScreen` + `RolePermissionMatrix`)**: 5 أدوار قياسية (`OWNER`, `MANAGER`, `ACCOUNTANT`, `CASHIER`, `INVENTORY_CLERK`)، إضافة مستخدمين، تفعيل/تعطيل الحسابات، تبديل الجلسة بالتحقق من PIN، واستعراض مصفوفة الصلاحيات الكاملة مع منع العمليات غير المصرح بها وتوثيق المحاولات المرفوضة.
6. **سجل التدقيق المحاسبي (`AuditLogScreen`)**: بحث فوري وتصفية حسب نوع الكيان عبر SQLite، وعرض جدولي منسّق مع نافذة تفاصيل القيد والأثر المالي.
7. **النسخ الاحتياطي والاستعادة (`BackupScreen` + `BackupSerializer`)**:
   - إنشاء لقطة احتياطية محلية محفوظة داخل الجهاز وموثقة في `backup_records`.
   - تصدير نسخة JSON إلى أي مجلد عبر Android SAF (`CreateDocument`) بدون أذونات تخزين حساسة.
   - استعادة ذرية من ملف خارجي (`OpenDocument`) أو من لقطة محلية بعد التحقق من إصدار المخطط وبصمة **SHA-256**.
8. **إعدادات المتجر والنظام (`SettingsScreen`)**: تعديل البيانات الرسمية والعملة ورأس المال الافتتاحي ونسبة الضريبة (`BigDecimal`)، وتبديل المظهر الفوري (نهاري / ليلي / تلقائي)، وإعدادات الأمان والتذكير مع التوثيق التلقائي في سجل التدقيق.
9. **نظام التصميم الموحد (`DesignTokens` + `ErpTheme`)**: ألوان محاسبية هادئة (أخضر داكن `#0E4D30` + أبيض نقي + رمادي فاتح `#F3F5F4`)، خط `Cairo` العربي و`IBM Plex Mono` للأرقام، بطاقات مسطحة بحدود دقيقة، أزرار قياسية (`48dp`) وأزرار كاشير (`56dp`)، جداول وحقول ورسائل موحدة (`ErpFeedbackHost`) واتجاه RTL حقيقي.

---

## 4. الوظائف غير المنفذة (مؤجلة للمراحل القادمة حسب الخطة)

- إدارة الأصناف والوحدات والباركود والمجموعات (المرحلة الثانية).
- إدارة المخزون، الجرد، وتواريخ الصلاحية (المرحلة الثانية).
- نقطة البيع (POS) وإصدار الفواتير النقدية والآجلة والمرتجعات (المرحلة الثالثة).
- دفتر العملاء (الذمم المدينة) والموردين (الذمم الدائنة) وسندات القبض والصرف (المرحلة الرابعة).
- المصروفات التشغيلية، الصناديق والورديات، والتقارير المالية والربحية (المرحلة الخامسة).
- الطباعة الحرارية ومشاركة الفواتير والتكاملات الإضافية (مراحل لاحقة).

---

## 5. الأخطاء والملاحظات المعروفة (Known Issues)

- تم إجراء مراجعة تقنية كاملة للمرحلة الأولى ومعالجة جميع التحذيرات وملاحظات البنية:
  - تفعيل تصدير مخطط Room تلقائياً (`exportSchema = true` إلى `app/schemas/`) ليكون مرجعاً رسمياً لترحيل `MIGRATION_1_2` في المرحلة الثانية.
  - الحفاظ على الدقة الكاملة لـ `BigDecimal` في `Converters.kt` دون اقتطاع قسري للمنازل العشرية لحماية الكميات الكسرية وتكاليف الوحدة مستقبلاً.
  - فك أي ارتباط مباشر بين طبقة `UI` وطبقة `Data` (`BackupScreen` -> `BackupViewModel`) ونقل قراءة/كتابة ملفات SAF إلى `Dispatchers.IO`.
  - إزالة جميع تحذيرات المترجم واستخدام أيقونات `Icons.AutoMirrored` الداعمة لـ RTL وتوحيد جميع الألوان داخل `ErpSemanticColors`.
  - تحديث إعادة مزامنة نموذج الإعدادات تلقائياً بعد استعادة النسخة الاحتياطية (`SettingsViewModel`) وتشديد التحقق من سلامة النسخ الاحتياطية وعدم قابلية استبدال قيود سجل التدقيق (`OnConflictStrategy.ABORT`).
- لا توجد أخطاء بناء أو تحذيرات Kotlin مؤثرة أو اختبارات فاشلة في المرحلة الأولى.
- البيئة الحالية لا تحتوي على محاكي ADB مباشر؛ تم التحقق الفعلي من الشاشات والتنقل والـ RTL واستمرارية البيانات بعد إغلاق وإعادة فتح قاعدة البيانات عبر `Phase1AuditVerificationTest` و`SmartGroceryFoundationTest`.

---

## 6. المرحلة الحالية

**المرحلة الأولى (Phase 1): مكتملة وجاهزة للتوسع.**  
تم بناء الأساس المعماري، قاعدة البيانات المحلية القابلة للترحيل دون فقدان بيانات (`DatabaseMigrations`)، محرك الحساب المالي الدقيق (`Money`/`BigDecimal`)، نظام التصميم العربي RTL، التنقل المتجاوب، إدارة المستخدمين والصلاحيات، سجل التدقيق، والنسخ الاحتياطي والاستعادة.

---

## 7. الخطوة التالية (Next Step — المرحلة الثانية)

1. ترقية `DatabaseMigrations.CURRENT_VERSION` من `1` إلى `2` وإضافة `MIGRATION_1_2` الصريح دون مسح أي بيانات موجودة.
2. إنشاء جداول وكيانات **الأصناف (`products`)، الفئات (`categories`)، الوحدات (`product_units`)، وحركات المخزون (`stock_movements`)** معزولة بـ `storeId` وبأسعار وتكاليف `BigDecimal`.
3. تحديث `BackupSerializer` ليشمل جداول المرحلة الثانية مع الحفاظ على التوافق الخلفي مع نسخ `v1`.
4. بناء شاشات إدارة الأصناف والبحث والباركود وتنبيهات نقص المخزون وربطها بلوحة التحكم والتنقل.
