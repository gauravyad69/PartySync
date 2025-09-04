package io.github.gauravyad69.partysync

import android.app.Application
import timber.log.Timber

class PartyApp : Application() {
    override fun onCreate() {
        super.onCreate()

        // Initialize Timber for better logging
        // Note: BuildConfig is generated at compile time, using direct debug check
        Timber.plant(Timber.DebugTree())

        Timber.d("PartySync app started")
    }
}
