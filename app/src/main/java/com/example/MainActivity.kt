package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.model.AppThemeMode
import com.example.ui.navigation.SmartGroceryAppRoot
import com.example.ui.theme.SmartGroceryTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val container = (application as SmartGroceryApplication).container
        val themeFlow = container.storeRepository.observeActiveStore()
            .flatMapLatest { store ->
                if (store == null) {
                    flowOf(AppThemeMode.LIGHT)
                } else {
                    container.settingsRepository.observeSettings(store.storeId)
                        .map { it?.themeMode ?: AppThemeMode.LIGHT }
                }
            }

        setContent {
            val themeMode by themeFlow.collectAsStateWithLifecycle(initialValue = AppThemeMode.LIGHT)
            SmartGroceryTheme(themeMode = themeMode) {
                SmartGroceryAppRoot(container = container)
            }
        }
    }
}
