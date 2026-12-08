package com.example.data.mapper

import com.example.data.local.entity.ProductBarcodeEntity
import com.example.data.local.entity.ProductBatchEntity
import com.example.data.local.entity.ProductCategoryEntity
import com.example.data.local.entity.ProductEntity
import com.example.data.local.entity.ProductUnitConversionEntity
import com.example.data.local.entity.StockBalanceEntity
import com.example.data.local.entity.StockMovementEntity
import com.example.data.local.entity.StockMovementLineEntity
import com.example.data.local.entity.UnitOfMeasureEntity
import com.example.data.local.entity.WarehouseEntity
import com.example.domain.inventory.FefoAllocator
import com.example.domain.model.OperationalStockBalance
import com.example.domain.model.OperationalStockMovement
import com.example.domain.model.OperationalStockMovementLine
import com.example.domain.model.PostedStockMovementLineSummary
import com.example.domain.model.PostedStockMovementSummary
import com.example.domain.model.Product
import com.example.domain.model.ProductBarcode
import com.example.domain.model.ProductBatch
import com.example.domain.model.ProductCategory
import com.example.domain.model.ProductUnitConversion
import com.example.domain.model.StockBalance
import com.example.domain.model.StockDirection
import com.example.domain.model.StockMovement
import com.example.domain.model.StockMovementLine
import com.example.domain.model.StockMovementType
import com.example.domain.model.UnitOfMeasure
import com.example.domain.model.Warehouse

fun WarehouseEntity.toDomain(): Warehouse = Warehouse(
    warehouseId = warehouseId,
    storeId = storeId,
    code = code,
    name = name,
    isDefault = isDefault,
    isActive = isActive,
    createdAt = createdAt,
    updatedAt = updatedAt
)

fun ProductCategoryEntity.toDomain(): ProductCategory = ProductCategory(
    categoryId = categoryId,
    storeId = storeId,
    name = name,
    description = description,
    parentCategoryId = parentCategoryId,
    sortOrder = sortOrder,
    isActive = isActive,
    createdAt = createdAt,
    updatedAt = updatedAt
)

fun UnitOfMeasureEntity.toDomain(): UnitOfMeasure = UnitOfMeasure(
    unitId = unitId,
    storeId = storeId,
    code = code,
    nameAr = nameAr,
    allowFractionalQty = allowFractionalQty,
    isActive = isActive,
    createdAt = createdAt,
    updatedAt = updatedAt
)

fun ProductEntity.toDomain(): Product = Product(
    productId = productId,
    storeId = storeId,
    categoryId = categoryId,
    sku = sku,
    name = name,
    description = description,
    baseUnitId = baseUnitId,
    defaultSalePrice = defaultSalePrice,
    taxRatePercent = taxRatePercent,
    minStockLevel = minStockLevel,
    trackExpiry = trackExpiry,
    allowFractionalQty = allowFractionalQty,
    isActive = isActive,
    isArchived = isArchived,
    createdAt = createdAt,
    updatedAt = updatedAt
)

fun ProductUnitConversionEntity.toDomain(): ProductUnitConversion = ProductUnitConversion(
    conversionId = conversionId,
    storeId = storeId,
    productId = productId,
    unitId = unitId,
    factorToBase = factorToBase,
    isBaseUnit = isBaseUnit,
    salePrice = salePrice,
    isDefaultPurchaseUnit = isDefaultPurchaseUnit,
    isDefaultSaleUnit = isDefaultSaleUnit,
    isActive = isActive,
    createdAt = createdAt,
    updatedAt = updatedAt
)

fun ProductBarcodeEntity.toDomain(): ProductBarcode = ProductBarcode(
    barcodeId = barcodeId,
    storeId = storeId,
    productId = productId,
    unitId = unitId,
    barcode = barcode,
    isPrimary = isPrimary,
    createdAt = createdAt
)

fun StockBalanceEntity.toDomain(): StockBalance = StockBalance(
    storeId = storeId,
    warehouseId = warehouseId,
    productId = productId,
    qtyOnHand = qtyOnHand,
    totalCostValue = totalCostValue,
    avgUnitCost = avgUnitCost,
    lastLedgerSeq = lastLedgerSeq,
    lastMovementAt = lastMovementAt,
    updatedAt = updatedAt
)

fun StockBalanceEntity.toOperational(): OperationalStockBalance = OperationalStockBalance(
    storeId = storeId,
    warehouseId = warehouseId,
    productId = productId,
    qtyOnHand = qtyOnHand,
    lastLedgerSeq = lastLedgerSeq,
    lastMovementAt = lastMovementAt,
    updatedAt = updatedAt
)

fun StockMovementEntity.toDomain(): StockMovement = StockMovement(
    movementId = movementId,
    storeId = storeId,
    warehouseId = warehouseId,
    movementType = StockMovementType.fromName(movementType),
    referenceType = referenceType,
    referenceId = referenceId,
    idempotencyKey = idempotencyKey,
    requestHash = requestHash,
    currencyCode = currencyCode,
    sourceCurrencyCode = sourceCurrencyCode,
    exchangeRateId = exchangeRateId,
    exchangeRateToBase = exchangeRateToBase,
    totalCostValue = totalCostValue,
    notes = notes,
    createdByUserId = createdByUserId,
    createdByName = createdByName,
    movementTimestamp = movementTimestamp,
    createdAt = createdAt
)

fun StockMovementEntity.toOperational(): OperationalStockMovement = OperationalStockMovement(
    movementId = movementId,
    storeId = storeId,
    warehouseId = warehouseId,
    movementType = StockMovementType.fromName(movementType),
    referenceType = referenceType,
    referenceId = referenceId,
    idempotencyKey = idempotencyKey,
    currencyCode = currencyCode,
    sourceCurrencyCode = sourceCurrencyCode,
    notes = notes,
    createdByUserId = createdByUserId,
    createdByName = createdByName,
    movementTimestamp = movementTimestamp,
    createdAt = createdAt
)

fun StockMovementEntity.toPostedSummary(includeCosts: Boolean): PostedStockMovementSummary = PostedStockMovementSummary(
    movementId = movementId,
    storeId = storeId,
    warehouseId = warehouseId,
    movementType = StockMovementType.fromName(movementType),
    referenceType = referenceType,
    referenceId = referenceId,
    idempotencyKey = idempotencyKey,
    requestHash = requestHash,
    currencyCode = currencyCode,
    sourceCurrencyCode = sourceCurrencyCode,
    exchangeRateId = exchangeRateId,
    exchangeRateToBase = exchangeRateToBase,
    totalCostValue = if (includeCosts) totalCostValue else null,
    notes = notes,
    createdByUserId = createdByUserId,
    createdByName = createdByName,
    movementTimestamp = movementTimestamp,
    createdAt = createdAt
)

fun StockMovementLineEntity.toDomain(): StockMovementLine = StockMovementLine(
    lineId = lineId,
    movementId = movementId,
    storeId = storeId,
    warehouseId = warehouseId,
    productId = productId,
    ledgerSeq = ledgerSeq,
    direction = StockDirection.fromName(direction),
    inputUnitId = inputUnitId,
    inputQty = inputQty,
    unitFactorToBase = unitFactorToBase,
    baseQtyDelta = baseQtyDelta,
    unitCostBase = unitCostBase,
    lineTotalCostBase = lineTotalCostBase,
    qtyBefore = qtyBefore,
    qtyAfter = qtyAfter,
    valueBefore = valueBefore,
    valueAfter = valueAfter,
    wacBefore = wacBefore,
    wacAfter = wacAfter,
    batchNumber = batchNumber,
    expiryDateEpochDay = expiryDateEpochDay,
    createdAt = createdAt
)

fun StockMovementLineEntity.toOperational(): OperationalStockMovementLine = OperationalStockMovementLine(
    lineId = lineId,
    movementId = movementId,
    storeId = storeId,
    warehouseId = warehouseId,
    productId = productId,
    ledgerSeq = ledgerSeq,
    direction = StockDirection.fromName(direction),
    inputUnitId = inputUnitId,
    inputQty = inputQty,
    unitFactorToBase = unitFactorToBase,
    baseQtyDelta = baseQtyDelta,
    qtyBefore = qtyBefore,
    qtyAfter = qtyAfter,
    batchNumber = batchNumber,
    expiryDateEpochDay = expiryDateEpochDay,
    createdAt = createdAt
)

fun StockMovementLineEntity.toPostedSummary(includeCosts: Boolean): PostedStockMovementLineSummary =
    PostedStockMovementLineSummary(
        lineId = lineId,
        movementId = movementId,
        storeId = storeId,
        warehouseId = warehouseId,
        productId = productId,
        ledgerSeq = ledgerSeq,
        direction = StockDirection.fromName(direction),
        inputUnitId = inputUnitId,
        inputQty = inputQty,
        unitFactorToBase = unitFactorToBase,
        baseQtyDelta = baseQtyDelta,
        unitCostBase = if (includeCosts) unitCostBase else null,
        lineTotalCostBase = if (includeCosts) lineTotalCostBase else null,
        qtyBefore = qtyBefore,
        qtyAfter = qtyAfter,
        valueBefore = if (includeCosts) valueBefore else null,
        valueAfter = if (includeCosts) valueAfter else null,
        wacBefore = if (includeCosts) wacBefore else null,
        wacAfter = if (includeCosts) wacAfter else null,
        batchNumber = batchNumber,
        expiryDateEpochDay = expiryDateEpochDay,
        createdAt = createdAt
    )

fun ProductBatchEntity.toDomain(): ProductBatch = ProductBatch(
    batchId = batchId,
    storeId = storeId,
    warehouseId = warehouseId,
    productId = productId,
    batchNumber = batchNumber,
    expiryDateEpochDay = expiryDateEpochDay,
    qtyRemaining = qtyRemaining,
    createdAt = createdAt,
    updatedAt = updatedAt
)

/**
 * تحويل مباشر بدون أي تقريب أو تغيير في [qtyRemaining] لضمان تنفيذ فحوص الدقة داخل [FefoAllocator].
 */
fun ProductBatchEntity.toFefoCandidate(): FefoAllocator.Candidate = FefoAllocator.Candidate(
    batchId = batchId,
    batchNumber = batchNumber,
    expiryDateEpochDay = expiryDateEpochDay,
    qtyRemaining = qtyRemaining
)

/**
 * تحويل مباشر بدون أي تقريب أو تغيير في [qtyRemaining] لضمان تنفيذ فحوص الدقة داخل [FefoAllocator].
 */
fun ProductBatch.toFefoCandidate(): FefoAllocator.Candidate = FefoAllocator.Candidate(
    batchId = batchId,
    batchNumber = batchNumber,
    expiryDateEpochDay = expiryDateEpochDay,
    qtyRemaining = qtyRemaining
)
