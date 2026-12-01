package com.example.data.local.database

import android.content.Context
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicReference

/**
 * غلاف داخلي آمن لقاعدة بيانات Room:
 * 1. يمنع تسريب [SmartGroceryDatabase] أو الـ DAOs الخام خارج طبقة Data لتفادي تجاوز RBAC.
 * 2. يدعم الاستبدال الذري الكامل لملف قاعدة البيانات أثناء الاستعادة المرحلية (Staged Atomic Restore)
 *    مع إعادة فتح المقبض وتحديث جميع تدفقات [Flow] النشطة تلقائياً عبر [epochFlow].
 */
class DatabaseHolder(
    context: Context,
    initialDatabase: SmartGroceryDatabase? = null,
    private val reopenFactory: ((Context, String) -> SmartGroceryDatabase)? = null
) {
    private val appContext: Context = context.applicationContext
    private val currentRef = AtomicReference(initialDatabase ?: SmartGroceryDatabase.create(appContext))
    private val swapMutex = Mutex()

    private val _epochFlow = MutableStateFlow(0L)
    val epochFlow: StateFlow<Long> = _epochFlow.asStateFlow()

    val db: SmartGroceryDatabase
        get() = currentRef.get()

    val databaseName: String?
        get() = db.openHelper.databaseName

    val isFileBacked: Boolean
        get() = !databaseName.isNullOrBlank()

    suspend fun <T> withSwapLock(block: suspend () -> T): T = swapMutex.withLock { block() }

    /**
     * يعيد فتح قاعدة البيانات الملفية الحالية بنفس اسمها ويحدّث جميع التدفقات التفاعلية.
     */
    fun reopenFileBackedDatabase(dbName: String): SmartGroceryDatabase {
        val reopened = reopenFactory?.invoke(appContext, dbName)
            ?: SmartGroceryDatabase.create(appContext, dbName)
        currentRef.set(reopened)
        _epochFlow.value = _epochFlow.value + 1L
        return reopened
    }

    /**
     * تغليف أي Flow صادر من Room بحيث يعيد الاشتراك تلقائياً بعد أي عملية استعادة ذرية.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun <T> observe(query: (SmartGroceryDatabase) -> Flow<T>): Flow<T> =
        epochFlow.flatMapLatest { query(db) }
}
