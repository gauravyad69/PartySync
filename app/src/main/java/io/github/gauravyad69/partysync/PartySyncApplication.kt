package io.github.gauravyad69.partysync

import android.app.Application
import io.github.gauravyad69.partysync.audio.AudioStreamingManager
import io.github.gauravyad69.partysync.network.hotspot.HotspotManager
import io.github.gauravyad69.partysync.network.hotspot.SimpleNetworkManager

class PartySyncApplication : Application() {

    // Lazy initialization of managers
    val hotspotManager by lazy { HotspotManager(this) }
    val networkManager by lazy { SimpleNetworkManager(this) }
    val audioStreamingManager by lazy { AudioStreamingManager(this) }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        lateinit var instance: PartySyncApplication
            private set
    }
}
