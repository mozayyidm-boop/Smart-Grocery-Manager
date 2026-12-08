package com.example.data.local.database

import android.content.Context
import com.example.data.backup.RecoveryJournalManager
import com.example.data.backup.StagedAtomicRestoreEngine
import com.example.data.backup.StartupRecoveryAssessment
import com.example.data.local.security.OobVerifierHealth
import com.example.data.local.security.OwnerRecoveryVerifierStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * حالات بوابة التحقق الموحدة عند الإقلاع البارد (Phase 7.1-C.8-R2):
 * - [VERIFYING]: التحقق الخلفي من ملفات القاعدة وWAL والمشغّلات جارٍ على [Dispatchers.IO]؛ لا توجد قاعدة مفتوحة بعد.
 * - [READY]: اجتازت القاعدة الفحص الكامل وفُتحت بنجاح وأصبحت جاهزة للاستخدام.
 * - [RECOVERY_UNVERIFIED]: فشل الفحص أو وُجدت حالة تعافٍ غير مكتملة؛ جميع العمليات مقفولة لحماية البيانات.
 */
enum class StartupVerificationState {
    VERIFYING,
    READY,
    RECOVERY_UNVERIFIED
}

/**
 * استثناء حرج يُرمى فورياً عند محاولة تنفيذ أي عملية قراءة أو كتابة على قاعدة البيانات
 * بينما تكون حالة التعافي غير مُتحقَّق منها ([DatabaseHolder.isRecoveryUnverified] == true).
 */
class RecoveryUnverifiedException(
    message: String = "قاعدة البيانات في حالة تعافٍ غير مُتحقَّق منه (CRITICAL_RECOVERY_UNVERIFIED). تم إيقاف القراءة والكتابة حمايةً للبيانات حتى إتمام الاستعادة الآمنة."
) : IllegalStateException(message)

/**
 * عقد إيجار عملية قاعدة بيانات مع عدّاد مراجع (Ref-Counted Lease) ورمز صلاحية حي (Permit Liveness Token):
 * - يُبطَل [isLivenessTokenValid] فور خروج الكوروتين الأب من `finally` لمنع أي كوروتين فرعي موروث
 *   من بدء عملية جديدة خارج البوابة.
 * - أي عملية متداخلة بدأت فعلياً قبل انتهاء الأب تزيد [activeLeaseRefCount] وتمنع تحرير حصة البوابة
 *   ([DatabaseHolder.activeOperations]) حتى تنتهي فعلياً.
 */
internal class DbOperationLease(
    val holder: DatabaseHolder
) {
    var isLivenessTokenValid: Boolean = true
    var activeLeaseRefCount: Int = 1
    var gateSlotReleased: Boolean = false
}

/**
 * عنصر سياق كوروتين لتتبع إعادة الدخول الآمنة (Re-entrancy) عبر [DbOperationLease]
 * ومنع الترقية الذاتية (Self-Deadlock) أو التسرب بعد انتهاء الكوروتين الأب.
 */
internal class DbOperationContextElement(
    val leases: Map<DatabaseHolder, DbOperationLease>
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<DbOperationContextElement>
}

/**
 * غلاف داخلي محصّن لقاعدة بيانات Room (Phase 7.1-C.8):
 * 1. يخفي مقبض [SmartGroceryDatabase] بمدى `internal` لمنع تجاوز البوابة أو سياسات RBAC.
 * 2. يفحص سجل الاستعادة الدائم (`<dbName>.recovery_journal`) وملفات `*.rollback_*` اليتيمة عند الإقلاع
 *    **قبل** استدعاء `SmartGroceryDatabase.create` لمنع إنشاء قاعدة بيانات فارغة صامتة بعد انقطاع مفاجئ.
 * 3. يطبّق طابور انتظار FIFO فعلياً ([ArrayDeque]) يمنع مجاعة القراء (Reader Starvation) ومجاعة الكاتب
 *    (Writer Starvation) مع السماح بالتوازي للقراء المتجاورين في مقدمة الطابور.
 * 4. يطبّق حاجز إلغاء Flow حتمياً عبر `activeObserveCollectors` و`onCompletion/finally` دون `yield()`.
 * 5. يمنع الترقية الذاتية (`withDbOperation` -> `withSwapLock`) ويرفض أي سياق موروث منتهي الصلاحية.
 */
class DatabaseHolder(
    context: Context,
    initialDatabase: SmartGroceryDatabase? = null,
    private val reopenFactory: ((Context, String) -> SmartGroceryDatabase)? = null,
    private val configuredDatabaseName: String = SmartGroceryDatabase.DATABASE_NAME,
    private val startupDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private sealed class GateWaiter {
        val signal = CompletableDeferred<Unit>()
        var granted: Boolean = false

        class Reader : GateWaiter()
        class Writer : GateWaiter()
    }

    internal val appContext: Context = context.applicationContext
    private val resolvedDatabaseName: String? =
        if (initialDatabase != null) initialDatabase.openHelper.databaseName else configuredDatabaseName

    private val gateMonitor = Any()
    private val waitQueue = ArrayDeque<GateWaiter>()
    private var activeOperations: Int = 0
    private var swapActive: Boolean = false
    private var closedForShutdown: Boolean = false

    private var activeObserveCollectors: Int = 0
    private var observeCollectorsDrainedSignal: CompletableDeferred<Unit>? = null

    private val _epochFlow = MutableStateFlow(0L)
    val epochFlow: StateFlow<Long> = _epochFlow.asStateFlow()

    private val _isSwapping = MutableStateFlow(false)
    val isSwapping: StateFlow<Boolean> = _isSwapping.asStateFlow()

    private val _recoveryUnverified = MutableStateFlow(false)
    val isRecoveryUnverified: StateFlow<Boolean> = _recoveryUnverified.asStateFlow()

    private val _startupState = MutableStateFlow(StartupVerificationState.VERIFYING)
    val startupState: StateFlow<StartupVerificationState> = _startupState.asStateFlow()

    private val _oobVerifierHealth = MutableStateFlow(OobVerifierHealth.MISSING)
    val oobVerifierHealth: StateFlow<OobVerifierHealth> = _oobVerifierHealth.asStateFlow()

    private val startupGate = CompletableDeferred<StartupRecoveryAssessment>()
    private val startupScope = CoroutineScope(SupervisorJob() + startupDispatcher)

    @Volatile
    var startupRecoveryAssessment: StartupRecoveryAssessment =
        StartupRecoveryAssessment(isRecoveryUnverified = false)
        private set

    private val currentRef: AtomicReference<SmartGroceryDatabase?>

    init {
        if (initialDatabase != null) {
            currentRef = AtomicReference(initialDatabase)
            val assessment = if (resolvedDatabaseName.isNullOrBlank()) {
                StartupRecoveryAssessment(isRecoveryUnverified = false)
            } else {
                RecoveryJournalManager.inspectStartupRecoveryState(
                    context = appContext,
                    dbName = resolvedDatabaseName,
                    verifyLiveDbWithoutJournal = false
                )
            }
            startupRecoveryAssessment = assessment
            if (assessment.isRecoveryUnverified) {
                _recoveryUnverified.value = true
                _startupState.value = StartupVerificationState.RECOVERY_UNVERIFIED
            } else {
                _recoveryUnverified.value = false
                _startupState.value = StartupVerificationState.READY
            }
            _oobVerifierHealth.value = runCatching {
                OwnerRecoveryVerifierStore.assessHealth(appContext)
            }.getOrDefault(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT)
            startupGate.complete(assessment)
        } else {
            // B4: المرحلة A المتزامنة الخفيفة في init — ممنوع استدعاء SmartGroceryDatabase.create أو فتح SQLite أو SHA-256 هنا!
            currentRef = AtomicReference(null)
            val liveDbFile = appContext.getDatabasePath(configuredDatabaseName)
            val presence = RecoveryJournalManager.inspectStartupPresenceLight(liveDbFile)
            when {
                presence.clearlyUnverified -> {
                    startupRecoveryAssessment = StartupRecoveryAssessment(
                        isRecoveryUnverified = true,
                        journalEntry = presence.journalEntry,
                        orphanRollbackFiles = presence.orphanRollbackFiles,
                        reason = presence.prelimReason
                    )
                    _recoveryUnverified.value = true
                    _startupState.value = StartupVerificationState.RECOVERY_UNVERIFIED
                }
                presence.hasJournalFiles -> {
                    startupRecoveryAssessment = StartupRecoveryAssessment(
                        isRecoveryUnverified = false,
                        journalEntry = presence.journalEntry,
                        orphanRollbackFiles = presence.orphanRollbackFiles
                    )
                    _recoveryUnverified.value = true
                    _startupState.value = StartupVerificationState.VERIFYING
                }
                else -> {
                    startupRecoveryAssessment = StartupRecoveryAssessment(
                        isRecoveryUnverified = false,
                        journalEntry = null,
                        orphanRollbackFiles = presence.orphanRollbackFiles
                    )
                    _recoveryUnverified.value = false
                    _startupState.value = StartupVerificationState.VERIFYING
                }
            }
            // المرحلة B غير المتزامنة على startupDispatcher (Dispatchers.IO في الإنتاج)
            startupScope.launch {
                runAsyncStartupVerification(liveDbFile)
            }
        }
    }

    private fun runAsyncStartupVerification(liveDbFile: File) {
        val assessment = runCatching {
            RecoveryJournalManager.inspectStartupRecoveryState(liveDbFile)
        }.getOrElse { err ->
            StartupRecoveryAssessment(
                isRecoveryUnverified = true,
                reason = "فشل فحص الإقلاع الأمني لقاعدة البيانات: ${err.message.orEmpty()}"
            )
        }
        val health = runCatching {
            OwnerRecoveryVerifierStore.assessHealth(appContext)
        }.getOrDefault(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT)

        if (assessment.isRecoveryUnverified) {
            synchronized(gateMonitor) {
                startupRecoveryAssessment = assessment
                _oobVerifierHealth.value = health
                _recoveryUnverified.value = true
                _startupState.value = StartupVerificationState.RECOVERY_UNVERIFIED
            }
            startupGate.complete(assessment)
            return
        }

        if (synchronized(gateMonitor) { closedForShutdown }) {
            startupGate.complete(assessment)
            return
        }

        val openedDb = try {
            reopenFactory?.invoke(appContext, configuredDatabaseName)
                ?: SmartGroceryDatabase.create(appContext, configuredDatabaseName)
        } catch (e: Exception) {
            val failAssess = StartupRecoveryAssessment(
                isRecoveryUnverified = true,
                orphanRollbackFiles = assessment.orphanRollbackFiles,
                reason = "فشل فتح قاعدة البيانات عند الإقلاع: ${e.message.orEmpty()}"
            )
            synchronized(gateMonitor) {
                startupRecoveryAssessment = failAssess
                _oobVerifierHealth.value = health
                _recoveryUnverified.value = true
                _startupState.value = StartupVerificationState.RECOVERY_UNVERIFIED
            }
            startupGate.complete(failAssess)
            return
        }

        // التحقق الفعلي من سلامة القاعدة المفتوحة ومشغّلات V3 الـ 16 (بعد أي ترقية قانونية V1/V2 -> V3)
        try {
            StagedAtomicRestoreEngine.verifyOpenedDatabaseIntegrity(openedDb.openHelper.writableDatabase)
        } catch (e: Exception) {
            runCatching { openedDb.close() }
            val failAssess = StartupRecoveryAssessment(
                isRecoveryUnverified = true,
                orphanRollbackFiles = assessment.orphanRollbackFiles,
                reason = "فشل التحقق من سلامة قاعدة البيانات أو مشغّلات الحماية بعد فتحها عند الإقلاع: ${e.message.orEmpty()}"
            )
            synchronized(gateMonitor) {
                startupRecoveryAssessment = failAssess
                _oobVerifierHealth.value = health
                _recoveryUnverified.value = true
                _startupState.value = StartupVerificationState.RECOVERY_UNVERIFIED
            }
            startupGate.complete(failAssess)
            return
        }

        var shouldCloseOrphan = false
        synchronized(gateMonitor) {
            if (closedForShutdown) {
                shouldCloseOrphan = true
            } else if (currentRef.get() == null) {
                currentRef.set(openedDb)
                startupRecoveryAssessment = assessment
                _oobVerifierHealth.value = health
                _recoveryUnverified.value = false
                _startupState.value = StartupVerificationState.READY
                _epochFlow.value = _epochFlow.value + 1L
            } else {
                shouldCloseOrphan = true
            }
        }
        if (shouldCloseOrphan) {
            runCatching { openedDb.close() }
        }
        startupGate.complete(assessment)
    }

    internal suspend fun awaitStartupVerification(): StartupRecoveryAssessment = startupGate.await()

    private suspend fun awaitStartupVerificationIfNeeded() {
        if (!startupGate.isCompleted) {
            startupGate.await()
        }
    }

    internal fun updateOobVerifierHealth(health: OobVerifierHealth) {
        _oobVerifierHealth.value = health
    }

    internal fun refreshOobVerifierHealth(): OobVerifierHealth {
        val assessed = runCatching {
            OwnerRecoveryVerifierStore.assessHealth(appContext)
        }.getOrDefault(OobVerifierHealth.COMPROMISED_NEEDS_REENROLLMENT)
        _oobVerifierHealth.value = assessed
        return assessed
    }

    internal val db: SmartGroceryDatabase
        get() = currentRef.get()
            ?: throw RecoveryUnverifiedException(
                "قاعدة البيانات غير مفتوحة بسبب حالة التحقق أو التعافي غير المُتحقَّق منه عند الإقلاع (${_startupState.value})."
            )

    internal fun peekDatabaseOrNull(): SmartGroceryDatabase? = currentRef.get()

    internal fun hasOpenDatabase(): Boolean = currentRef.get()?.isOpen == true

    internal fun hasUsableDatabaseHandle(): Boolean =
        synchronized(gateMonitor) {
            !closedForShutdown && currentRef.get() != null
        }

    val databaseName: String?
        get() = currentRef.get()?.openHelper?.databaseName ?: resolvedDatabaseName

    val isFileBacked: Boolean
        get() = !databaseName.isNullOrBlank()

    internal val activeOperationCount: Int
        get() = synchronized(gateMonitor) { activeOperations }

    internal val activeObserveCollectorCount: Int
        get() = synchronized(gateMonitor) { activeObserveCollectors }

    internal val queuedWaiterCount: Int
        get() = synchronized(gateMonitor) { waitQueue.size }

    /**
     * ينفّذ عملية قراءة أو كتابة عادية على قاعدة البيانات خلف طابور التزامن FIFO:
     * - يسمح بالتنفيذ المتوازي للقراء المتجاورين عندما لا يوجد كاتب استبدال أمامهم في الطابور.
     * - يصطف في طابور FIFO خلف أي عملية استبدال منتظرة، ويتقدم على أي عملية استبدال تصل بعده.
     * - يدعم إعادة الدخول الآمنة عبر [DbOperationLease] ويرفض أي سياق فرعي موروث بعد انتهاء الأب.
     * - يرفض العملية فوراً برمي [RecoveryUnverifiedException] إذا كانت [isRecoveryUnverified] مفعّلة.
     */
    suspend fun <T> withDbOperation(block: suspend (SmartGroceryDatabase) -> T): T {
        if (_startupState.value == StartupVerificationState.RECOVERY_UNVERIFIED && _recoveryUnverified.value) {
            throw RecoveryUnverifiedException()
        }
        awaitStartupVerificationIfNeeded()
        if (_startupState.value != StartupVerificationState.READY || _recoveryUnverified.value) {
            throw RecoveryUnverifiedException()
        }

        val existingElement = coroutineContext[DbOperationContextElement]
        val inheritedLease = existingElement?.leases?.get(this)
        if (inheritedLease != null) {
            synchronized(gateMonitor) {
                if (!inheritedLease.isLivenessTokenValid) {
                    throw IllegalStateException(
                        "تصريح عملية قاعدة البيانات الموروث (DbOperationContextElement) منتهي الصلاحية بعد خروج الكوروتين الأب؛ يُمنع الوصول المتأخر خارج البوابة."
                    )
                }
                if (_startupState.value != StartupVerificationState.READY || _recoveryUnverified.value) {
                    throw RecoveryUnverifiedException()
                }
                inheritedLease.activeLeaseRefCount++
            }
            return try {
                if (_startupState.value != StartupVerificationState.READY || _recoveryUnverified.value) {
                    throw RecoveryUnverifiedException()
                }
                block(db)
            } finally {
                releaseLeaseReference(inheritedLease, revokeLivenessToken = false)
            }
        }

        val waiter: GateWaiter.Reader? = synchronized(gateMonitor) {
            if (_startupState.value != StartupVerificationState.READY || _recoveryUnverified.value) {
                throw RecoveryUnverifiedException()
            }
            if (!swapActive && waitQueue.isEmpty()) {
                activeOperations++
                null
            } else {
                GateWaiter.Reader().also { waitQueue.addLast(it) }
            }
        }

        if (waiter != null) {
            try {
                waiter.signal.await()
            } catch (t: Throwable) {
                handleCancelledReaderWaiter(waiter)
                throw t
            }
        }

        val rootLease = DbOperationLease(this)
        return try {
            if (_startupState.value != StartupVerificationState.READY || _recoveryUnverified.value) {
                throw RecoveryUnverifiedException()
            }
            val nextElement = DbOperationContextElement(
                leases = (existingElement?.leases ?: emptyMap()) + (this to rootLease)
            )
            withContext(nextElement) {
                block(db)
            }
        } finally {
            releaseLeaseReference(rootLease, revokeLivenessToken = true)
        }
    }

    /**
     * قفل الاستبدال الذري الحصري بطابور FIFO وحاجز إلغاء Flow حتمي:
     * 1. يرفض فوراً أي ترقية ذاتية (`withDbOperation` -> `withSwapLock`) لمنع Self-Deadlock.
     * 2. ينتظر اكتمال بوابة الإقلاع غير المتزامنة ([startupGate]) قبل حجز دوره في الطابور لمنع السباق مع فحص الإقلاع.
     * 3. يحجز دوره في طابور FIFO وينتظر انتهاء جميع العمليات التي سبقته (`activeOperations == 0`).
     * 4. يفعّل `_isSwapping = true` لمنع أي اشتراك `observe` جديد وإلغاء الاشتراكات الجارية عبر `flatMapLatest`.
     * 5. ينتظر بشكل حتمي خارج `gateMonitor` اكتمال `finally` لجميع مجمّعات `observe` حتى يصل `activeObserveCollectors == 0`.
     * 6. ينفّذ الاستبدال ثم يمرر الدور في طابور FIFO للقراء أو الكاتب التالي في `finally`.
     */
    suspend fun <T> withSwapLock(block: suspend () -> T): T {
        val existingElement = coroutineContext[DbOperationContextElement]
        if (existingElement != null && this in existingElement.leases) {
            throw IllegalStateException(
                "يُمنع استدعاء withSwapLock من داخل withDbOperation على نفس DatabaseHolder لمنع الترقية الذاتية (Self-Deadlock)."
            )
        }

        awaitStartupVerificationIfNeeded()

        val waiter: GateWaiter.Writer? = synchronized(gateMonitor) {
            if (!swapActive && activeOperations == 0 && waitQueue.isEmpty()) {
                swapActive = true
                _isSwapping.value = true
                null
            } else {
                GateWaiter.Writer().also { waitQueue.addLast(it) }
            }
        }

        if (waiter != null) {
            try {
                waiter.signal.await()
            } catch (t: Throwable) {
                handleCancelledWriterWaiter(waiter)
                throw t
            }
        }

        val epochBeforeSwap = _epochFlow.value
        return try {
            _isSwapping.value = true

            // حاجز حتمي لانتظار اكتمال finally/onCompletion لجميع اشتراكات observe النشطة
            // خارج gateMonitor تماماً قبل السماح بتنفيذ checkpointWalTruncate أو closeDatabase.
            while (true) {
                val observeDrainSignal: CompletableDeferred<Unit>? = synchronized(gateMonitor) {
                    if (activeObserveCollectors == 0) {
                        null
                    } else {
                        val existing = observeCollectorsDrainedSignal
                        if (existing != null && !existing.isCompleted) {
                            existing
                        } else {
                            CompletableDeferred<Unit>().also { observeCollectorsDrainedSignal = it }
                        }
                    }
                }
                if (observeDrainSignal == null) break
                observeDrainSignal.await()
            }

            block()
        } finally {
            var nextTurnIsWriter = false
            val signalsToWake: List<CompletableDeferred<Unit>> = synchronized(gateMonitor) {
                swapActive = false
                val woken = wakeNextWaitersLocked()
                nextTurnIsWriter = swapActive
                woken
            }

            if (!nextTurnIsWriter) {
                if (!_recoveryUnverified.value &&
                    _startupState.value == StartupVerificationState.READY &&
                    _epochFlow.value == epochBeforeSwap
                ) {
                    _epochFlow.value = _epochFlow.value + 1L
                }
                _isSwapping.value = false
            } else {
                _isSwapping.value = true
            }

            signalsToWake.forEach { it.complete(Unit) }
        }
    }

    private fun releaseLeaseReference(lease: DbOperationLease, revokeLivenessToken: Boolean) {
        val signalsToWake: List<CompletableDeferred<Unit>> = synchronized(gateMonitor) {
            if (revokeLivenessToken) {
                lease.isLivenessTokenValid = false
            }
            lease.activeLeaseRefCount--
            if (lease.activeLeaseRefCount <= 0 && !lease.gateSlotReleased) {
                lease.gateSlotReleased = true
                activeOperations--
                if (activeOperations == 0) {
                    wakeNextWaitersLocked()
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }
        }
        if (synchronized(gateMonitor) { swapActive }) {
            _isSwapping.value = true
        }
        signalsToWake.forEach { it.complete(Unit) }
    }

    private fun handleCancelledReaderWaiter(waiter: GateWaiter.Reader) {
        val signalsToWake: List<CompletableDeferred<Unit>> = synchronized(gateMonitor) {
            if (!waiter.granted) {
                waitQueue.remove(waiter)
                wakeNextWaitersLocked()
            } else {
                activeOperations--
                if (activeOperations == 0) {
                    wakeNextWaitersLocked()
                } else {
                    emptyList()
                }
            }
        }
        if (synchronized(gateMonitor) { swapActive }) {
            _isSwapping.value = true
        }
        signalsToWake.forEach { it.complete(Unit) }
    }

    private fun handleCancelledWriterWaiter(waiter: GateWaiter.Writer) {
        var shouldResumeFlows = false
        val signalsToWake: List<CompletableDeferred<Unit>> = synchronized(gateMonitor) {
            if (!waiter.granted) {
                waitQueue.remove(waiter)
                wakeNextWaitersLocked()
            } else {
                swapActive = false
                val woken = wakeNextWaitersLocked()
                shouldResumeFlows = !swapActive
                woken
            }
        }
        if (shouldResumeFlows) {
            _isSwapping.value = false
        } else if (synchronized(gateMonitor) { swapActive }) {
            _isSwapping.value = true
        }
        signalsToWake.forEach { it.complete(Unit) }
    }

    /**
     * يوقظ المنتظرين في مقدمة طابور FIFO:
     * - إذا كان أول المنتظرين قارئاً ([GateWaiter.Reader]) ولا يوجد استبدال نشط:
     *   يمنح التصريح لجميع القراء المتجاورين في مقدمة الطابور حتى يصادف أول [GateWaiter.Writer].
     * - إذا كان أول المنتظرين كاتباً ([GateWaiter.Writer]) ووصل `activeOperations == 0`:
     *   يمنح التصريح لهذا الكاتب فقط ويضبط `swapActive = true`.
     */
    private fun wakeNextWaitersLocked(): List<CompletableDeferred<Unit>> {
        if (swapActive || waitQueue.isEmpty()) return emptyList()
        val first = waitQueue.first()
        return when (first) {
            is GateWaiter.Reader -> {
                val woken = mutableListOf<CompletableDeferred<Unit>>()
                while (waitQueue.isNotEmpty() && waitQueue.first() is GateWaiter.Reader) {
                    val reader = waitQueue.removeFirst() as GateWaiter.Reader
                    reader.granted = true
                    activeOperations++
                    woken.add(reader.signal)
                }
                woken
            }
            is GateWaiter.Writer -> {
                if (activeOperations == 0) {
                    val writer = waitQueue.removeFirst() as GateWaiter.Writer
                    writer.granted = true
                    swapActive = true
                    listOf(writer.signal)
                } else {
                    emptyList()
                }
            }
        }
    }

    /**
     * يفتح مقبض قاعدة بيانات ملفية موجودة فعلياً على القرص دون نشره بعد إلى [currentRef]،
     * ويرفض إنشاء قاعدة بيانات فارغة صامتة إذا كان الملف مفقوداً أو فارغاً.
     */
    internal fun openExistingFileBackedDatabaseUncommitted(dbName: String): SmartGroceryDatabase {
        val dbFile = appContext.getDatabasePath(dbName)
        if (!dbFile.exists() || !dbFile.isFile || dbFile.length() <= 0L) {
            throw IllegalStateException(
                "ملف قاعدة البيانات الحية مفقود أو فارغ ($dbName)؛ يُمنع فتح أو إنشاء قاعدة بيانات فارغة."
            )
        }
        return reopenFactory?.invoke(appContext, dbName)
            ?: SmartGroceryDatabase.create(appContext, dbName)
    }

    /**
     * يعتمد مقبض قاعدة البيانات الذي اجتاز جميع فحوصات السلامة والمشغّلات،
     * ويمسح سجل الاستعادة الدائم (`<dbName>.recovery_journal`) بعد الاعتماد، ويحدّث جميع التدفقات.
     */
    internal fun commitOpenedDatabase(verifiedDb: SmartGroceryDatabase) {
        synchronized(gateMonitor) {
            currentRef.set(verifiedDb)
            closedForShutdown = false
            val dbName = verifiedDb.openHelper.databaseName ?: resolvedDatabaseName
            if (!dbName.isNullOrBlank()) {
                val liveDbFile = appContext.getDatabasePath(dbName)
                RecoveryJournalManager.clearJournalAfterVerifiedCommit(liveDbFile)
            }
            val cleared = StartupRecoveryAssessment(isRecoveryUnverified = false)
            startupRecoveryAssessment = cleared
            _recoveryUnverified.value = false
            _startupState.value = StartupVerificationState.READY
            _epochFlow.value = _epochFlow.value + 1L
            if (!startupGate.isCompleted) {
                startupGate.complete(cleared)
            }
        }
    }

    /**
     * يوسم الحالة بأن تعافي قاعدة البيانات لم يتحقق بعد إثر فشل حرج في التراجع أو اكتشاف تلف.
     */
    internal fun markRecoveryUnverified() {
        synchronized(gateMonitor) {
            _recoveryUnverified.value = true
            _startupState.value = StartupVerificationState.RECOVERY_UNVERIFIED
        }
    }

    /**
     * يعيد فتح قاعدة البيانات الملفية الحالية بنفس اسمها ويحدّث جميع التدفقات التفاعلية (مدى داخلي فقط).
     */
    internal fun reopenFileBackedDatabase(dbName: String): SmartGroceryDatabase {
        val reopened = openExistingFileBackedDatabaseUncommitted(dbName)
        commitOpenedDatabase(reopened)
        return reopened
    }

    /**
     * إغلاق آمن لمقبض قاعدة البيانات وإلغاء مهمة الإقلاع الخلفية عند إيقاف الحاوية أو انتهاء الاختبار.
     */
    internal fun closeForShutdown() {
        val current = synchronized(gateMonitor) {
            closedForShutdown = true
            currentRef.get()
        }
        startupScope.cancel()
        if (!startupGate.isCompleted) {
            startupGate.complete(
                StartupRecoveryAssessment(
                    isRecoveryUnverified = true,
                    reason = "تم إغلاق DatabaseHolder قبل اكتمال التحقق من الإقلاع."
                )
            )
        }
        runCatching { current?.close() }
    }

    /**
     * تغليف أي Flow صادر من Room بحاجز إلغاء حتمي وموحد مع بوابة الإقلاع ([startupState]):
     * 1. يلتقط مرجع القاعدة ويزيد `activeObserveCollectors` ذرياً تحت [gateMonitor] فقط عندما تكون
     *    `startupState == READY` والبوابة مفتوحة، مما يغلق نافذة TOCTOU تماماً.
     * 2. عند تفعيل [isSwapping] أو خروج [startupState] عن [StartupVerificationState.READY]،
     *    يلغي `flatMapLatest` التدفق الداخلي فوراً وينفّذ `finally` لإنقاص `activeObserveCollectors`.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun <T> observe(query: (SmartGroceryDatabase) -> Flow<T>): Flow<T> =
        combine(epochFlow, isSwapping, startupState) { epoch, swapping, state ->
            Triple(epoch, swapping, state)
        }
            .distinctUntilChanged()
            .flatMapLatest { (_, swapping, state) ->
                if (swapping || state != StartupVerificationState.READY) {
                    emptyFlow()
                } else {
                    flow {
                        val capturedDb: SmartGroceryDatabase = synchronized(gateMonitor) {
                            if (swapActive ||
                                _isSwapping.value ||
                                _recoveryUnverified.value ||
                                _startupState.value != StartupVerificationState.READY
                            ) {
                                null
                            } else {
                                val current = currentRef.get()
                                if (current != null && !closedForShutdown) {
                                    activeObserveCollectors++
                                    current
                                } else {
                                    null
                                }
                            }
                        } ?: return@flow

                        try {
                            emitAll(query(capturedDb))
                        } finally {
                            val drainedToComplete: CompletableDeferred<Unit>? = synchronized(gateMonitor) {
                                activeObserveCollectors--
                                if (activeObserveCollectors == 0) {
                                    observeCollectorsDrainedSignal.also { observeCollectorsDrainedSignal = null }
                                } else {
                                    null
                                }
                            }
                            drainedToComplete?.complete(Unit)
                        }
                    }
                }
            }
}
