package com.example.core.feedback

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.UUID

enum class FeedbackType {
    SUCCESS,
    ERROR,
    WARNING,
    INFO
}

data class FeedbackMessage(
    val id: String = UUID.randomUUID().toString(),
    val type: FeedbackType,
    val title: String,
    val details: String? = null
)

/**
 * مدير موحد لرسائل النجاح والخطأ والتنبيه في كامل التطبيق.
 */
class FeedbackManager {
    private val _messages = MutableSharedFlow<FeedbackMessage>(extraBufferCapacity = 16)
    val messages: SharedFlow<FeedbackMessage> = _messages.asSharedFlow()

    fun showSuccess(title: String, details: String? = null) {
        _messages.tryEmit(FeedbackMessage(type = FeedbackType.SUCCESS, title = title, details = details))
    }

    fun showError(title: String, details: String? = null) {
        _messages.tryEmit(FeedbackMessage(type = FeedbackType.ERROR, title = title, details = details))
    }

    fun showWarning(title: String, details: String? = null) {
        _messages.tryEmit(FeedbackMessage(type = FeedbackType.WARNING, title = title, details = details))
    }

    fun showInfo(title: String, details: String? = null) {
        _messages.tryEmit(FeedbackMessage(type = FeedbackType.INFO, title = title, details = details))
    }
}
