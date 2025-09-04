package io.github.gauravyad69.partysync.network.hotspot

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber

/**
 * Simplified network manager focused only on hotspot connections
 * Much simpler and more reliable than the complex multi-protocol approach
 */
class SimpleNetworkManager(private val context: Context) {
    
    private val hotspotManager = HotspotManager(context)
    
    // Expose hotspot manager's state flows
    val isHosting: StateFlow<Boolean> = hotspotManager.isHosting
    val isConnected: StateFlow<Boolean> = hotspotManager.isConnected
    val connectedClients: StateFlow<Set<String>> = hotspotManager.connectedClients
    val availableRooms: StateFlow<List<HotspotRoom>> = hotspotManager.availableRooms
    
    /**
     * Start hosting a room
     */
    suspend fun startHost(roomName: String): Result<String> {
        Timber.d("🚀 Starting host with room: $roomName")
        return hotspotManager.startHosting(roomName)
    }
    
    /**
     * Scan for available rooms
     */
    fun scanForRooms(): List<HotspotRoom> {
        Timber.d("🔍 Scanning for available rooms...")
        return hotspotManager.scanForRooms()
    }
    
    /**
     * Join a specific room
     */
    suspend fun joinRoom(room: HotspotRoom): Result<String> {
        Timber.d("🔗 Joining room: ${room.name}")
        return hotspotManager.connectToRoom(room)
    }
    
    /**
     * Disconnect from current session
     */
    suspend fun disconnect() {
        Timber.d("🔌 Disconnecting...")
        hotspotManager.disconnect()
    }
    
    /**
     * Get current connection information
     */
    fun getConnectionInfo(): HotspotConnectionInfo {
        return hotspotManager.getConnectionInfo()
    }
    
    /**
     * Check if currently connected or hosting
     */
    fun isActiveSession(): Boolean {
        val info = getConnectionInfo()
        return info.isHost || info.isConnected
    }
    
    /**
     * Get the host IP for audio streaming
     * Always returns the standard hotspot IP when connected
     */
    fun getHostIP(): String? {
        return if (isActiveSession()) {
            HotspotManager.HOST_IP
        } else {
            null
        }
    }
    
    /**
     * Get the audio streaming port
     */
    fun getAudioPort(): Int {
        return HotspotManager.AUDIO_PORT
    }
}
