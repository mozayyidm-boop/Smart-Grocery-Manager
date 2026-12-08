package com.example.ui.screens.splash

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.database.RecoveryUnverifiedException
import com.example.domain.repository.StoreRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface SplashDestination {
    data object Loading : SplashDestination
    data object StoreSetup : SplashDestination
    data object Dashboard : SplashDestination
    data object RecoveryRequired : SplashDestination
}

class SplashViewModel(
    private val storeRepository: StoreRepository,
    private val isRecoveryUnverified: StateFlow<Boolean>? = null
) : ViewModel() {

    private val _destination = MutableStateFlow<SplashDestination>(SplashDestination.Loading)
    val destination: StateFlow<SplashDestination> = _destination.asStateFlow()

    init {
        checkInitializationStatus()
    }

    private fun checkInitializationStatus() {
        viewModelScope.launch {
            if (isRecoveryUnverified?.value == true) {
                _destination.value = SplashDestination.RecoveryRequired
                return@launch
            }
            val hasStore = try {
                storeRepository.hasConfiguredStore()
            } catch (_: RecoveryUnverifiedException) {
                _destination.value = SplashDestination.RecoveryRequired
                return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (isRecoveryUnverified?.value == true) {
                    _destination.value = SplashDestination.RecoveryRequired
                    return@launch
                }
                false
            }
            delay(550L)
            if (isRecoveryUnverified?.value == true) {
                _destination.value = SplashDestination.RecoveryRequired
                return@launch
            }
            _destination.value = if (hasStore) {
                SplashDestination.Dashboard
            } else {
                SplashDestination.StoreSetup
            }
        }
    }
}
