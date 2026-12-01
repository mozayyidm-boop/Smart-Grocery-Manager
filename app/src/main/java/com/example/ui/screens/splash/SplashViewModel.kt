package com.example.ui.screens.splash

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.repository.StoreRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface SplashDestination {
    data object Loading : SplashDestination
    data object StoreSetup : SplashDestination
    data object Dashboard : SplashDestination
}

class SplashViewModel(
    private val storeRepository: StoreRepository
) : ViewModel() {

    private val _destination = MutableStateFlow<SplashDestination>(SplashDestination.Loading)
    val destination: StateFlow<SplashDestination> = _destination.asStateFlow()

    init {
        checkInitializationStatus()
    }

    private fun checkInitializationStatus() {
        viewModelScope.launch {
            // مهلة قصيرة سلسة لعرض هوية النظام أثناء فحص قاعدة البيانات المحلية
            val hasStore = storeRepository.hasConfiguredStore()
            delay(550L)
            _destination.value = if (hasStore) {
                SplashDestination.Dashboard
            } else {
                SplashDestination.StoreSetup
            }
        }
    }
}
