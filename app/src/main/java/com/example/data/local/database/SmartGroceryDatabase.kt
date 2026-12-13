package com.example.data.local.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.dao.AuditLogDao
import com.example.data.local.dao.BackupRecordDao
import com.example.data.local.dao.CatalogDao
import com.example.data.local.dao.CurrencyDao
import com.example.data.local.dao.ProductCategoryDao
import com.example.data.local.dao.ProductDao
import com.example.data.local.dao.SettingsDao
import com.example.data.local.dao.StockLedgerDao
import com.example.data.local.dao.StoreDao
import com.example.data.local.dao.UnitOfMeasureDao
import com.example.data.local.dao.UserDao
import com.example.data.local.dao.WarehouseDao
import com.example.data.local.entity.AppSettingEntity
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.BackupRecordEntity
import com.example.data.local.entity.ExchangeRateHistoryEntity
import com.example.data.local.entity.ProductBarcodeEntity
import com.example.data.local.entity.ProductBatchEntity
import com.example.data.local.entity.ProductCategoryEntity
import com.example.data.local.entity.ProductEntity
import com.example.data.local.entity.ProductUnitConversionEntity
import com.example.data.local.entity.StockBalanceEntity
import com.example.data.local.entity.StockMovementEntity
import com.example.data.local.entity.StockMovementLineEntity
import com.example.data.local.entity.StoreCurrencyEntity
import com.example.data.local.entity.StoreEntity
import com.example.data.local.entity.UnitOfMeasureEntity
import com.example.data.local.entity.UserAccountEntity
import com.example.data.local.entity.WarehouseEntity

@Database(
    entities = [
        StoreEntity::class,
        StoreCurrencyEntity::class,
        ExchangeRateHistoryEntity::class,
        UserAccountEntity::class,
        AppSettingEntity::class,
        AuditLogEntity::class,
        BackupRecordEntity::class,
        WarehouseEntity::class,
        ProductCategoryEntity::class,
        UnitOfMeasureEntity::class,
        ProductEntity::class,
        ProductUnitConversionEntity::class,
        ProductBarcodeEntity::class,
        StockBalanceEntity::class,
        StockMovementEntity::class,
        StockMovementLineEntity::class,
        ProductBatchEntity::class
    ],
    version = DatabaseMigrations.CURRENT_VERSION,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class SmartGroceryDatabase : RoomDatabase() {
    abstract fun storeDao(): StoreDao
    abstract fun currencyDao(): CurrencyDao
    abstract fun userDao(): UserDao
    abstract fun settingsDao(): SettingsDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun backupRecordDao(): BackupRecordDao
    abstract fun warehouseDao(): WarehouseDao
    abstract fun productCategoryDao(): ProductCategoryDao
    abstract fun unitOfMeasureDao(): UnitOfMeasureDao
    abstract fun productDao(): ProductDao
    abstract fun stockLedgerDao(): StockLedgerDao
    abstract fun catalogDao(): CatalogDao

    companion object {
        const val DATABASE_NAME = "smart_grocery_erp.db"

        fun integrityCallback(): Callback = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                InventorySchemaTriggers.applyAll(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                InventorySchemaTriggers.applyAll(db)
            }
        }

        fun create(context: Context, dbName: String = DATABASE_NAME): SmartGroceryDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                SmartGroceryDatabase::class.java,
                dbName
            )
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
                .addCallback(integrityCallback())
                .build()
    }
}
