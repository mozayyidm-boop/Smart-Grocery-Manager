package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.feedback.FeedbackManager
import com.example.core.feedback.FeedbackMessage
import com.example.core.feedback.FeedbackType
import com.example.ui.theme.ErpBorders
import com.example.ui.theme.ErpSizes
import com.example.ui.theme.ErpSpacing
import com.example.ui.theme.ErpTheme
import kotlinx.coroutines.delay

/**
 * مستضيف موحد لرسائل الخطأ والنجاح والتنبيه في أعلى الشاشة، مرتبط بـ [FeedbackManager].
 */
@Composable
fun ErpFeedbackHost(
    feedbackManager: FeedbackManager,
    modifier: Modifier = Modifier
) {
    var activeMessage by remember { mutableStateOf<FeedbackMessage?>(null) }

    LaunchedEffect(feedbackManager) {
        feedbackManager.messages.collect { message ->
            activeMessage = message
        }
    }

    LaunchedEffect(activeMessage?.id) {
        if (activeMessage != null) {
            val durationMs = if (activeMessage?.type == FeedbackType.ERROR) 5000L else 3500L
            delay(durationMs)
            activeMessage = null
        }
    }

    AnimatedVisibility(
        visible = activeMessage != null,
        enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ErpSpacing.md, vertical = ErpSpacing.xs)
    ) {
        activeMessage?.let { message ->
            val semantic = ErpTheme.semanticColors
            val (bg, fg, border, icon) = when (message.type) {
                FeedbackType.SUCCESS -> Quadruple(
                    semantic.successContainer,
                    semantic.onSuccessContainer,
                    semantic.success,
                    Icons.Rounded.CheckCircle
                )
                FeedbackType.ERROR -> Quadruple(
                    MaterialTheme.colorScheme.errorContainer,
                    MaterialTheme.colorScheme.onErrorContainer,
                    MaterialTheme.colorScheme.error,
                    Icons.Rounded.Error
                )
                FeedbackType.WARNING -> Quadruple(
                    semantic.warningContainer,
                    semantic.onWarningContainer,
                    semantic.warning,
                    Icons.Rounded.Warning
                )
                FeedbackType.INFO -> Quadruple(
                    semantic.infoContainer,
                    semantic.onInfoContainer,
                    semantic.info,
                    Icons.Rounded.Info
                )
            }

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = bg,
                contentColor = fg,
                border = BorderStroke(ErpBorders.hairline, border.copy(alpha = 0.55f)),
                shadowElevation = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("erp_feedback_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ErpSpacing.sm, vertical = ErpSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ErpSpacing.itemGap)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = border,
                        modifier = Modifier.size(ErpSizes.iconMd)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = message.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = fg
                        )
                        if (!message.details.isNullOrBlank()) {
                            Text(
                                text = message.details,
                                style = MaterialTheme.typography.bodySmall,
                                color = fg.copy(alpha = 0.9f)
                            )
                        }
                    }
                    IconButton(
                        onClick = { activeMessage = null },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "إغلاق الرسالة",
                            tint = fg,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
