package com.example

import android.app.Application
import com.example.di.AppContainer

open class SmartGroceryApplication : Application() {
    lateinit var container: AppContainer
        protected set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    internal fun replaceContainerForTests(newContainer: AppContainer) {
        if (::container.isInitialized) {
            runCatching { container.closeDatabase() }
        }
        container = newContainer
    }
}
