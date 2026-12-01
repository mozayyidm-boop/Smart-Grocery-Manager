package com.example.domain.model

enum class BackupOperationType(val arabicLabel: String) {
    LOCAL_SNAPSHOT("لقطة محلية"),
    EXPORTED_FILE("تصدير إلى ملف"),
    RESTORED_FILE("استعادة من ملف");

    companion object {
        fun fromNameOrDefault(value: String?): BackupOperationType =
            entries.firstOrNull { it.name == value } ?: LOCAL_SNAPSHOT
    }
}

/**
 * سجل يوثّق كل عملية نسخ احتياطي أو استعادة مع بصمة التحقق SHA-256 وإصدار المخطط.
 */
data class BackupMetadata(
    val backupId: String,
    val storeId: String,
    val fileName: String,
    val operationType: BackupOperationType,
    val schemaVersion: Int,
    val recordCount: Int,
    val sizeBytes: Long,
    val checksumSha256: String,
    val createdByUserId: String,
    val createdByName: String,
    val createdAt: Long
)

/**
 * نتيجة عملية إنشاء لقطة أو تصدير نسخة احتياطية.
 */
data class BackupPayload(
    val jsonContent: String,
    val suggestedFileName: String,
    val checksumSha256: String,
    val recordCount: Int,
    val schemaVersion: Int
)
