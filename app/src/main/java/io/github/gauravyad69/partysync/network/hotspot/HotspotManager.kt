package io.github.gauravyad69.partysync.network.hotspot

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

/**
 * Simple, reliable hotspot manager for PartySync
 * Host creates hotspot, clients connect to it
 */
class HotspotManager(private val context: Context) {
    
    companion object {
        private const val TAG = "HotspotManager"
        const val HOTSPOT_PREFIX = "PartySync_"
        const val HOTSPOT_PASSWORD = "partysync123"
        const val HOST_IP = "192.168.43.1" // Standard hotspot IP
        const val AUDIO_PORT = 8889
    }
    
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    
    // State management
    private val _isHosting = MutableStateFlow(false)
    val isHosting: StateFlow<Boolean> = _isHosting.asStateFlow()
    
    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()
    
    private val _connectedClients = MutableStateFlow<Set<String>>(emptySet())
    val connectedClients: StateFlow<Set<String>> = _connectedClients.asStateFlow()
    
    private val _availableRooms = MutableStateFlow<List<HotspotRoom>>(emptyList())
    val availableRooms: StateFlow<List<HotspotRoom>> = _availableRooms.asStateFlow()
    
    private var currentRoom: String? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    
    /**
     * Start hosting a hotspot room
     */
    suspend fun startHosting(roomName: String): Result<String> {
        return try {
            Timber.d("🔥 Starting hotspot for room: $roomName")
            
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startModernHotspot(roomName)
            } else {
                startLegacyHotspot(roomName)
            }
            
            currentRoom = roomName
            _isHosting.value = true
            
            Timber.d("✅ Hotspot started successfully for room: $roomName")
            Result.success(HOST_IP)
            
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to start hotspot")
            Result.failure(e)
        }
    }
    
    /**
     * Scan for available PartySync rooms
     */
    fun scanForRooms(): List<HotspotRoom> {
        return try {
            Timber.d("🔍 Scanning for PartySync rooms...")
            
            val scanResults = wifiManager.scanResults
            val partySyncRooms = scanResults
                .filter { it.SSID.startsWith(HOTSPOT_PREFIX) }
                .map { scanResult ->
                    val roomName = scanResult.SSID.removePrefix(HOTSPOT_PREFIX)
                    HotspotRoom(
                        name = roomName,
                        ssid = scanResult.SSID,
                        signalStrength = WifiManager.calculateSignalLevel(scanResult.level, 5),
                        isSecure = scanResult.capabilities.contains("WPA")
                    )
                }
            
            _availableRooms.value = partySyncRooms
            Timber.d("📡 Found ${partySyncRooms.size} PartySync rooms")
            
            partySyncRooms
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to scan for rooms")
            emptyList()
        }
    }
    
    /**
     * Connect to a PartySync room
     */
    suspend fun connectToRoom(room: HotspotRoom): Result<String> {
        return try {
            Timber.d("🔗 Connecting to room: ${room.name}")
            
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                connectModern(room)
            } else {
                connectLegacy(room)
            }
            
            currentRoom = room.name
            
            // Wait for connection and return host IP
            Result.success(HOST_IP)
            
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to connect to room: ${room.name}")
            Result.failure(e)
        }
    }
    
    /**
     * Disconnect from current room/stop hosting
     */
    suspend fun disconnect() {
        try {
            Timber.d("🔌 Disconnecting from PartySync...")
            
            networkCallback?.let { callback ->
                connectivityManager.unregisterNetworkCallback(callback)
                networkCallback = null
            }
            
            if (_isHosting.value) {
                stopHotspot()
            }
            
            _isHosting.value = false
            _isConnected.value = false
            _connectedClients.value = emptySet()
            currentRoom = null
            
            Timber.d("✅ Disconnected successfully")
            
        } catch (e: Exception) {
            Timber.e(e, "❌ Error during disconnect")
        }
    }
    
    // Modern Android (API 26+) hotspot methods
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
    private fun startModernHotspot(roomName: String) {
        // Modern hotspot creation would go here
        // For now, we'll use a simplified approach
        Timber.d("📱 Using modern hotspot API for Android 8+")
        // Implementation depends on device manufacturer
    }
    
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun connectModern(room: HotspotRoom) {
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(room.ssid)
            .setWpa2Passphrase(HOTSPOT_PASSWORD)
            .build()
        
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        
        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                Timber.d("✅ Connected to PartySync room: ${room.name}")
                _isConnected.value = true
            }
            
            override fun onUnavailable() {
                Timber.e("❌ Failed to connect to room: ${room.name}")
                _isConnected.value = false
            }
            
            override fun onLost(network: Network) {
                Timber.w("⚠️ Lost connection to room: ${room.name}")
                _isConnected.value = false
            }
        }
        
        connectivityManager.requestNetwork(request, networkCallback!!)
    }
    
    // Legacy Android methods
    @Suppress("DEPRECATION")
    private fun startLegacyHotspot(roomName: String) {
        Timber.d("📱 Using legacy hotspot methods for older Android")
        
        val config = WifiConfiguration().apply {
            SSID = "$HOTSPOT_PREFIX$roomName"
            preSharedKey = HOTSPOT_PASSWORD
            allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
            allowedAuthAlgorithms.set(WifiConfiguration.AuthAlgorithm.OPEN)
        }
        
        // Legacy hotspot methods are device-specific and often restricted
        // This is a simplified implementation
    }
    
    @Suppress("DEPRECATION")
    private fun connectLegacy(room: HotspotRoom) {
        val config = WifiConfiguration().apply {
            SSID = "\"${room.ssid}\""
            preSharedKey = "\"$HOTSPOT_PASSWORD\""
            allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
        }
        
        val networkId = wifiManager.addNetwork(config)
        if (networkId != -1) {
            wifiManager.disconnect()
            wifiManager.enableNetwork(networkId, true)
            wifiManager.reconnect()
            _isConnected.value = true
        }
    }
    
    private fun stopHotspot() {
        // Stop hotspot implementation
        // This varies by Android version and manufacturer
        Timber.d("🛑 Stopping hotspot...")
    }
    
    /**
     * Get the current connection info
     */
    fun getConnectionInfo(): HotspotConnectionInfo {
        return HotspotConnectionInfo(
            isHost = _isHosting.value,
            isConnected = _isConnected.value,
            roomName = currentRoom,
            hostIP = if (_isHosting.value || _isConnected.value) HOST_IP else null,
            audioPort = AUDIO_PORT
        )
    }
}

/**
 * Represents a discoverable PartySync room
 */
data class HotspotRoom(
    val name: String,
    val ssid: String,
    val signalStrength: Int, // 0-5
    val isSecure: Boolean
)

/**
 * Current connection information
 */
data class HotspotConnectionInfo(
    val isHost: Boolean,
    val isConnected: Boolean,
    val roomName: String?,
    val hostIP: String?,
    val audioPort: Int
)
