package com.example.core.result

/**
 * غلاف موحد لنتائج العمليات في طبقتي Domain و Data.
 */
sealed class AppResult<out T> {
    data class Success<T>(val data: T) : AppResult<T>()
    data class Error(
        val message: String,
        val code: AppErrorCode = AppErrorCode.UNKNOWN,
        val cause: Throwable? = null
    ) : AppResult<Nothing>()

    val isSuccess: Boolean get() = this is Success
    val isError: Boolean get() = this is Error

    fun getOrNull(): T? = (this as? Success)?.data

    inline fun onSuccess(action: (T) -> Unit): AppResult<T> {
        if (this is Success) action(data)
        return this
    }

    inline fun onError(action: (Error) -> Unit): AppResult<T> {
        if (this is Error) action(this)
        return this
    }
}

enum class AppErrorCode {
    VALIDATION_ERROR,
    PERMISSION_DENIED,
    AUTHENTICATION_FAILED,
    NOT_FOUND,
    DUPLICATE_RECORD,
    INSUFFICIENT_STOCK,
    CURRENCY_LOCKED,
    LEDGER_INTEGRITY_ERROR,
    DATABASE_ERROR,
    BACKUP_INTEGRITY_ERROR,
    CRITICAL_RECOVERY_UNVERIFIED,
    IO_ERROR,
    UNKNOWN
}
