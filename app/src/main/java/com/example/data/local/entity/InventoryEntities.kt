package com.example.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.math.BigDecimal

@Entity(
    tableName = "warehouses",
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["store_id"]),
        Index(value = ["store_id", "code"], unique = true),
        Index(value = ["store_id", "name"], unique = true)
    ]
)
data class WarehouseEntity(
    @PrimaryKey
    @ColumnInfo(name = "warehouse_id")
    val warehouseId: String,
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "code")
    val code: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "is_default")
    val isDefault: Boolean,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

@Entity(
    tableName = "product_categories",
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ProductCategoryEntity::class,
            parentColumns = ["category_id"],
            childColumns = ["parent_category_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["store_id"]),
        Index(value = ["parent_category_id"]),
        Index(value = ["store_id", "name"], unique = true)
    ]
)
data class ProductCategoryEntity(
    @PrimaryKey
    @ColumnInfo(name = "category_id")
    val categoryId: String,
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "description")
    val description: String,
    @ColumnInfo(name = "parent_category_id")
    val parentCategoryId: String?,
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

@Entity(
    tableName = "units_of_measure",
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["store_id"]),
        Index(value = ["store_id", "code"], unique = true),
        Index(value = ["store_id", "name_ar"], unique = true)
    ]
)
data class UnitOfMeasureEntity(
    @PrimaryKey
    @ColumnInfo(name = "unit_id")
    val unitId: String,
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "code")
    val code: String,
    @ColumnInfo(name = "name_ar")
    val nameAr: String,
    @ColumnInfo(name = "allow_fractional_qty")
    val allowFractionalQty: Boolean,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

@Entity(
    tableName = "products",
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ProductCategoryEntity::class,
            parentColumns = ["category_id"],
            childColumns = ["category_id"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = UnitOfMeasureEntity::class,
            parentColumns = ["unit_id"],
            childColumns = ["base_unit_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["store_id"]),
        Index(value = ["category_id"]),
        Index(value = ["base_unit_id"]),
        Index(value = ["store_id", "sku"], unique = true),
        Index(value = ["store_id", "name"]),
        Index(value = ["store_id", "is_active", "is_archived"])
    ]
)
data class ProductEntity(
    @PrimaryKey
    @ColumnInfo(name = "product_id")
    val productId: String,
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "category_id")
    val categoryId: String?,
    @ColumnInfo(name = "sku")
    val sku: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "description")
    val description: String,
    @ColumnInfo(name = "base_unit_id")
    val baseUnitId: String,
    @ColumnInfo(name = "default_sale_price")
    val defaultSalePrice: BigDecimal,
    @ColumnInfo(name = "tax_rate_percent")
    val taxRatePercent: BigDecimal?,
    @ColumnInfo(name = "min_stock_level")
    val minStockLevel: BigDecimal,
    @ColumnInfo(name = "track_expiry")
    val trackExpiry: Boolean,
    @ColumnInfo(name = "allow_fractional_qty")
    val allowFractionalQty: Boolean,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean,
    @ColumnInfo(name = "is_archived")
    val isArchived: Boolean,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

@Entity(
    tableName = "product_unit_conversions",
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["product_id"],
            childColumns = ["product_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = UnitOfMeasureEntity::class,
            parentColumns = ["unit_id"],
            childColumns = ["unit_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["store_id"]),
        Index(value = ["product_id"]),
        Index(value = ["unit_id"]),
        Index(value = ["store_id", "product_id", "unit_id"], unique = true)
    ]
)
data class ProductUnitConversionEntity(
    @PrimaryKey
    @ColumnInfo(name = "conversion_id")
    val conversionId: String,
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "product_id")
    val productId: String,
    @ColumnInfo(name = "unit_id")
    val unitId: String,
    @ColumnInfo(name = "factor_to_base")
    val factorToBase: BigDecimal,
    @ColumnInfo(name = "is_base_unit")
    val isBaseUnit: Boolean,
    @ColumnInfo(name = "sale_price")
    val salePrice: BigDecimal,
    @ColumnInfo(name = "is_default_purchase_unit")
    val isDefaultPurchaseUnit: Boolean,
    @ColumnInfo(name = "is_default_sale_unit")
    val isDefaultSaleUnit: Boolean,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

@Entity(
    tableName = "product_barcodes",
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["product_id"],
            childColumns = ["product_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = UnitOfMeasureEntity::class,
            parentColumns = ["unit_id"],
            childColumns = ["unit_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["store_id"]),
        Index(value = ["product_id"]),
        Index(value = ["unit_id"]),
        Index(value = ["store_id", "barcode"], unique = true)
    ]
)
data class ProductBarcodeEntity(
    @PrimaryKey
    @ColumnInfo(name = "barcode_id")
    val barcodeId: String,
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "product_id")
    val productId: String,
    @ColumnInfo(name = "unit_id")
    val unitId: String,
    @ColumnInfo(name = "barcode")
    val barcode: String,
    @ColumnInfo(name = "is_primary")
    val isPrimary: Boolean,
    @ColumnInfo(name = "created_at")
    val createdAt: Long
)

@Entity(
    tableName = "stock_balances",
    primaryKeys = ["store_id", "warehouse_id", "product_id"],
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = WarehouseEntity::class,
            parentColumns = ["warehouse_id"],
            childColumns = ["warehouse_id"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["product_id"],
            childColumns = ["product_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["store_id"]),
        Index(value = ["warehouse_id"]),
        Index(value = ["product_id"]),
        Index(value = ["store_id", "product_id"])
    ]
)
data class StockBalanceEntity(
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "warehouse_id")
    val warehouseId: String,
    @ColumnInfo(name = "product_id")
    val productId: String,
    @ColumnInfo(name = "qty_on_hand")
    val qtyOnHand: BigDecimal,
    @ColumnInfo(name = "total_cost_value")
    val totalCostValue: BigDecimal,
    @ColumnInfo(name = "avg_unit_cost")
    val avgUnitCost: BigDecimal,
    @ColumnInfo(name = "last_ledger_seq")
    val lastLedgerSeq: Long,
    @ColumnInfo(name = "last_movement_at")
    val lastMovementAt: Long?,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

@Entity(
    tableName = "stock_movements",
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = WarehouseEntity::class,
            parentColumns = ["warehouse_id"],
            childColumns = ["warehouse_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["store_id"]),
        Index(value = ["warehouse_id"]),
        Index(value = ["store_id", "idempotency_key"], unique = true),
        Index(value = ["store_id", "movement_timestamp"]),
        Index(value = ["store_id", "reference_type", "reference_id"])
    ]
)
data class StockMovementEntity(
    @PrimaryKey
    @ColumnInfo(name = "movement_id")
    val movementId: String,
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "warehouse_id")
    val warehouseId: String,
    @ColumnInfo(name = "movement_type")
    val movementType: String,
    @ColumnInfo(name = "reference_type")
    val referenceType: String,
    @ColumnInfo(name = "reference_id")
    val referenceId: String,
    @ColumnInfo(name = "idempotency_key")
    val idempotencyKey: String,
    @ColumnInfo(name = "request_hash")
    val requestHash: String,
    @ColumnInfo(name = "currency_code")
    val currencyCode: String,
    @ColumnInfo(name = "source_currency_code")
    val sourceCurrencyCode: String,
    @ColumnInfo(name = "exchange_rate_id")
    val exchangeRateId: String?,
    @ColumnInfo(name = "exchange_rate_to_base")
    val exchangeRateToBase: BigDecimal,
    @ColumnInfo(name = "total_cost_value")
    val totalCostValue: BigDecimal,
    @ColumnInfo(name = "notes")
    val notes: String,
    @ColumnInfo(name = "created_by_user_id")
    val createdByUserId: String,
    @ColumnInfo(name = "created_by_name")
    val createdByName: String,
    @ColumnInfo(name = "movement_timestamp")
    val movementTimestamp: Long,
    @ColumnInfo(name = "created_at")
    val createdAt: Long
)

@Entity(
    tableName = "stock_movement_lines",
    foreignKeys = [
        ForeignKey(
            entity = StockMovementEntity::class,
            parentColumns = ["movement_id"],
            childColumns = ["movement_id"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = WarehouseEntity::class,
            parentColumns = ["warehouse_id"],
            childColumns = ["warehouse_id"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["product_id"],
            childColumns = ["product_id"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = UnitOfMeasureEntity::class,
            parentColumns = ["unit_id"],
            childColumns = ["input_unit_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["movement_id"]),
        Index(value = ["store_id"]),
        Index(value = ["warehouse_id"]),
        Index(value = ["product_id"]),
        Index(value = ["input_unit_id"]),
        Index(value = ["store_id", "warehouse_id", "product_id", "ledger_seq"], unique = true)
    ]
)
data class StockMovementLineEntity(
    @PrimaryKey
    @ColumnInfo(name = "line_id")
    val lineId: String,
    @ColumnInfo(name = "movement_id")
    val movementId: String,
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "warehouse_id")
    val warehouseId: String,
    @ColumnInfo(name = "product_id")
    val productId: String,
    @ColumnInfo(name = "ledger_seq")
    val ledgerSeq: Long,
    @ColumnInfo(name = "direction")
    val direction: String,
    @ColumnInfo(name = "input_unit_id")
    val inputUnitId: String,
    @ColumnInfo(name = "input_qty")
    val inputQty: BigDecimal,
    @ColumnInfo(name = "unit_factor_to_base")
    val unitFactorToBase: BigDecimal,
    @ColumnInfo(name = "base_qty_delta")
    val baseQtyDelta: BigDecimal,
    @ColumnInfo(name = "unit_cost_base")
    val unitCostBase: BigDecimal,
    @ColumnInfo(name = "line_total_cost_base")
    val lineTotalCostBase: BigDecimal,
    @ColumnInfo(name = "qty_before")
    val qtyBefore: BigDecimal,
    @ColumnInfo(name = "qty_after")
    val qtyAfter: BigDecimal,
    @ColumnInfo(name = "value_before")
    val valueBefore: BigDecimal,
    @ColumnInfo(name = "value_after")
    val valueAfter: BigDecimal,
    @ColumnInfo(name = "wac_before")
    val wacBefore: BigDecimal,
    @ColumnInfo(name = "wac_after")
    val wacAfter: BigDecimal,
    @ColumnInfo(name = "batch_number")
    val batchNumber: String?,
    @ColumnInfo(name = "expiry_date_epoch_day")
    val expiryDateEpochDay: Long?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long
)

@Entity(
    tableName = "product_batches",
    foreignKeys = [
        ForeignKey(
            entity = StoreEntity::class,
            parentColumns = ["store_id"],
            childColumns = ["store_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = WarehouseEntity::class,
            parentColumns = ["warehouse_id"],
            childColumns = ["warehouse_id"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["product_id"],
            childColumns = ["product_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["store_id"]),
        Index(value = ["warehouse_id"]),
        Index(value = ["product_id"]),
        Index(
            value = ["store_id", "warehouse_id", "product_id", "batch_number", "expiry_date_epoch_day"],
            unique = true
        ),
        Index(value = ["store_id", "expiry_date_epoch_day"])
    ]
)
data class ProductBatchEntity(
    @PrimaryKey
    @ColumnInfo(name = "batch_id")
    val batchId: String,
    @ColumnInfo(name = "store_id")
    val storeId: String,
    @ColumnInfo(name = "warehouse_id")
    val warehouseId: String,
    @ColumnInfo(name = "product_id")
    val productId: String,
    @ColumnInfo(name = "batch_number")
    val batchNumber: String,
    @ColumnInfo(name = "expiry_date_epoch_day")
    val expiryDateEpochDay: Long,
    @ColumnInfo(name = "qty_remaining")
    val qtyRemaining: BigDecimal,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)
