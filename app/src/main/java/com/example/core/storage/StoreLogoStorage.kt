package com.example.core.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * تخزين محلي آمن لشعار المتجر داخل مساحة التطبيق الخاصة (filesDir/logos)
 * متوافق مع Android Photo Picker دون طلب أي صلاحيات تخزين واسعة.
 */
object StoreLogoStorage {

    private const val MAX_LOGO_DIMENSION_PX = 512

    suspend fun copyPickedLogoToInternalStorage(
        context: Context,
        sourceUri: Uri
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val logosDir = File(context.filesDir, "logos").apply {
                if (!exists()) mkdirs()
            }
            val rawBytes = context.contentResolver.openInputStream(sourceUri)?.use { it.readBytes() }
                ?: error("تعذر قراءة ملف الصورة المختار.")

            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                ?: error("الملف المختار ليس صورة صالحة.")

            val scaled = scaleDownIfNeeded(decoded, MAX_LOGO_DIMENSION_PX)
            val targetFile = File(logosDir, "store_logo_${System.currentTimeMillis()}.png")
            FileOutputStream(targetFile).use { output ->
                scaled.compress(Bitmap.CompressFormat.PNG, 92, output)
            }
            if (scaled !== decoded) {
                scaled.recycle()
            }
            decoded.recycle()
            targetFile.absolutePath
        }
    }

    fun decodeLogoBitmapOrNull(logoPath: String?): Bitmap? {
        if (logoPath.isNullOrBlank()) return null
        val file = File(logoPath)
        if (!file.exists() || !file.isFile) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= maxDim && height <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / maxOf(width, height).toFloat()
        val targetW = (width * ratio).toInt().coerceAtLeast(1)
        val targetH = (height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }
}
