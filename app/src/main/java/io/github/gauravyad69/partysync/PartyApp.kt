package io.github.gauravyad69.partysync

import android.app.Application
import io.github.gauravyad69.partysync.BuildConfig
import timber.log.Timber

class PartyApp : Application() {
    override fun onCreate() {
        super.onCreate()

        // Initialize Timber for better logging
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        } else {
            // You can add crash reporting trees here (Crashlytics, etc.)
        }

        Timber.d("PartySync app started")
    }
}
