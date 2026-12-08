package com.example.ui.screens.splash

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.components.BadgeTone
import com.example.ui.components.ErpStatusBadge
import com.example.ui.theme.ErpBorders
import com.example.ui.theme.ErpRadii
import com.example.ui.theme.ErpSpacing
import com.example.ui.theme.ErpTheme

@Composable
fun SplashScreen(
    viewModel: SplashViewModel,
    onNavigateToSetup: () -> Unit,
    onNavigateToDashboard: () -> Unit,
    onNavigateToRecovery: () -> Unit = {}
) {
    val destination by viewModel.destination.collectAsStateWithLifecycle()

    LaunchedEffect(destination) {
        when (destination) {
            SplashDestination.StoreSetup -> onNavigateToSetup()
            SplashDestination.Dashboard -> onNavigateToDashboard()
            SplashDestination.RecoveryRequired -> onNavigateToRecovery()
            SplashDestination.Loading -> Unit
        }
    }

    val semantic = ErpTheme.semanticColors

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(semantic.bannerSurface)
            .testTag("splash_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = ErpSpacing.xl, vertical = ErpSpacing.xxl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                shape = RoundedCornerShape(ErpRadii.xl),
                border = BorderStroke(ErpBorders.active, semantic.onBannerText.copy(alpha = 0.25f)),
                shadowElevation = 0.dp,
                color = semantic.brandIconSurface,
                modifier = Modifier.size(96.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_smart_grocery_logo_1796047055899),
                    contentDescription = stringResource(id = R.string.app_name),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(ErpRadii.xl))
                )
            }

            Spacer(modifier = Modifier.height(ErpSpacing.lg))

            Text(
                text = stringResource(id = R.string.app_name),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                color = semantic.onBannerText,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(ErpSpacing.xs))

            Text(
                text = stringResource(id = R.string.app_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = semantic.onBannerText.copy(alpha = 0.84f),
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(ErpSpacing.md))

            ErpStatusBadge(
                text = stringResource(id = R.string.offline_ready_badge),
                tone = BadgeTone.SUCCESS,
                icon = Icons.Rounded.VerifiedUser
            )

            Spacer(modifier = Modifier.height(ErpSpacing.xxl))

            CircularProgressIndicator(
                color = semantic.onBannerText,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(30.dp)
            )

            Spacer(modifier = Modifier.height(ErpSpacing.sm))

            Text(
                text = stringResource(id = R.string.splash_loading_db),
                style = MaterialTheme.typography.bodySmall,
                color = semantic.onBannerText.copy(alpha = 0.78f),
                textAlign = TextAlign.Center
            )
        }

        Text(
            text = stringResource(id = R.string.splash_version_label),
            style = MaterialTheme.typography.labelSmall,
            color = semantic.onBannerText.copy(alpha = 0.65f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .safeDrawingPadding()
                .padding(bottom = ErpSpacing.lg)
        )
    }
}
