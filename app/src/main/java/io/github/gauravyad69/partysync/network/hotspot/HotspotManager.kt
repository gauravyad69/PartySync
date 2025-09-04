package io.github.gauravyad69.partysync.network.hotspot

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresPermission
import androidx.core.app.ActivityCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.lang.reflect.Method

/**
 * Complete hotspot manager for PartySync
 * Handles WiFi state transitions, permissions, and hotspot creation/connection
 */
class HotspotManager(private val context: Context) {

    companion object {
        private const val TAG = "HotspotManager"
        const val HOTSPOT_PREFIX = "PartySync_"
        const val HOTSPOT_PASSWORD = "partysync123"
        const val HOST_IP = "192.168.43.1" // Standard hotspot IP
        const val AUDIO_PORT = 8889

        // WiFi state constants
        private const val WIFI_AP_STATE_DISABLED = 11
        private const val WIFI_AP_STATE_DISABLING = 10
        private const val WIFI_AP_STATE_ENABLED = 13
        private const val WIFI_AP_STATE_ENABLING = 12
        private const val WIFI_AP_STATE_FAILED = 14
    }

    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    // State management
    private val _isHosting = MutableStateFlow(false)
    val isHosting: StateFlow<Boolean> = _isHosting.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _connectedClients = MutableStateFlow<Set<String>>(emptySet())
    val connectedClients: StateFlow<Set<String>> = _connectedClients.asStateFlow()

    private val _availableRooms = MutableStateFlow<List<HotspotRoom>>(emptyList())
    val availableRooms: StateFlow<List<HotspotRoom>> = _availableRooms.asStateFlow()

    private val _wifiStateMessage = MutableStateFlow<String?>(null)
    val wifiStateMessage: StateFlow<String?> = _wifiStateMessage.asStateFlow()

    private var currentRoom: String? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var originalWifiState: Boolean = false
    private var hotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null

    /**
     * Check if device is ready for hotspot creation
     */
    fun checkHotspotReadiness(): HotspotReadinessResult {
        val issues = mutableListOf<String>()

        // Check if device supports hotspot
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            issues.add("Device doesn't support Local Hotspot (Android 8.0+ required)")
        }

        // Modern devices (Android 10+) support WiFi sharing - no need to disconnect
        // For older devices, WiFi connection might interfere with hotspot
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && isConnectedToWifi()) {
            issues.add("Older device: Please disconnect from WiFi to create hotspot.")
        }

        // Check if hotspot is already enabled
        if (isHotspotEnabled()) {
            issues.add("Hotspot is already enabled")
        }

        // Check if WiFi is enabled (needs to be on for LocalOnlyHotspot)
        if (!wifiManager.isWifiEnabled) {
            issues.add("WiFi is disabled. Please enable WiFi to create hotspot.")
        }

        // Check permissions
        if (!hasHotspotPermissions()) {
            issues.add("Missing required permissions")
        }

        // Check for potential system restrictions
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // On Android 10+, check if location is enabled (required for hotspot)
            // Temporarily disabled to troubleshoot the issue
            /*
            if (!isLocationEnabled()) {
                issues.add("Location services disabled. Please enable location for hotspot.")
            }
            */
            // Add debug info instead
            val locationStatus = isLocationEnabled()
            Timber.d("🗺️ Location check: enabled=$locationStatus, SDK=${Build.VERSION.SDK_INT}")
        }

        return HotspotReadinessResult(
            isReady = issues.isEmpty(),
            issues = issues
        )
    }

    /**
     * Prepare device for hotspot hosting
     */
    suspend fun prepareForHosting(): Result<String> {
        return try {
            Timber.d("🔧 Preparing device for hotspot hosting...")

            // Store original WiFi state
            originalWifiState = wifiManager.isWifiEnabled

            // For incompatible mode issues, try resetting WiFi state
            if (isConnectedToWifi() || wifiManager.isWifiEnabled) {
                _wifiStateMessage.value = "Resetting WiFi to resolve incompatible mode..."
                Timber.d("📶 Resetting WiFi state to resolve potential incompatible mode")

                // Reset WiFi state completely
                if (!resetWifiState()) {
                    return Result.failure(Exception("Failed to reset WiFi state"))
                }

                // Wait for reset to complete
                var attempts = 0
                while ((isConnectedToWifi() || !wifiManager.isWifiEnabled) && attempts < 15) {
                    delay(1000)
                    attempts++
                }

                if (isConnectedToWifi()) {
                    Timber.w("⚠️ Still connected to WiFi after reset, continuing anyway for modern devices")
                }
            }

            _wifiStateMessage.value = "Ready for hotspot creation"
            Timber.d("✅ Device prepared for hotspot hosting")
            Result.success("Device ready")

        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to prepare device for hosting")
            Result.failure(e)
        }
    }

    /**
     * Start hosting a hotspot room
     */
    @RequiresPermission(allOf = [Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.NEARBY_WIFI_DEVICES])
    suspend fun startHosting(roomName: String): Result<String> {
        return try {
            Timber.d("🔥 Starting hotspot for room: $roomName")
            Timber.d("📊 Pre-start status: WiFi=${wifiManager.isWifiEnabled}, Connected=${isConnectedToWifi()}, HotspotRunning=${isHotspotEnabled()}")

            // Check if hotspot is already running
            if (isHotspotEnabled()) {
                Timber.w("⚠️ Hotspot is already running, stopping it first")
                _wifiStateMessage.value = "Stopping existing hotspot..."
                stopHosting()
                delay(2000) // Wait for hotspot to stop
            }

            _wifiStateMessage.value = "Creating hotspot..."

            // Prepare device first
            Timber.d("🔧 Preparing device for hosting...")
            val prepareResult = prepareForHosting()
            if (!prepareResult.isSuccess) {
                Timber.e("❌ Device preparation failed: ${prepareResult.exceptionOrNull()?.message}")
                return prepareResult
            }
            Timber.d("✅ Device preparation completed")

            Timber.d("🚀 Starting hotspot creation...")
            val success = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Timber.d("📱 Using modern hotspot API (Android ${Build.VERSION.SDK_INT})")
                startModernHotspot(roomName)
            } else {
                Timber.d("📱 Using legacy hotspot API (Android ${Build.VERSION.SDK_INT})")
                startLegacyHotspot(roomName)
            }

            if (success) {
                currentRoom = roomName
                _isHosting.value = true
                _wifiStateMessage.value = "Hotspot active: $HOTSPOT_PREFIX$roomName"
                Timber.d("✅ Hotspot started successfully for room: $roomName")
                Result.success(HOST_IP)
            } else {
                _wifiStateMessage.value = "Failed to create hotspot"
                Timber.e("❌ Hotspot creation returned false")
                Result.failure(Exception("Failed to start hotspot - creation returned false"))
            }

        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to start hotspot")
            _wifiStateMessage.value = "Hotspot creation failed: ${e.message}"
            Result.failure(e)
        }
    }

    /**
     * Scan for available PartySync rooms
     * Instead of scanning for specific SSIDs, we scan the current network for PartySync hosts
     */
    fun scanForRooms(): List<HotspotRoom> {
        return try {
            Timber.d("🔍 Scanning for PartySync hosts on current network...")

            // For now, return a simple list since we'll use network discovery
            // In a real implementation, this would scan the current network for hosts running PartySync
            val discoveredRooms = mutableListOf<HotspotRoom>()

            // If we're connected to a WiFi network, scan for PartySync services
            val connectionInfo = wifiManager.connectionInfo
            if (connectionInfo?.networkId != -1) {
                Timber.d("📡 Connected to network: ${connectionInfo?.ssid}")

                // Add a placeholder room for testing
                // In real implementation, this would use mDNS or UDP broadcast discovery
                discoveredRooms.add(
                    HotspotRoom(
                        name = "Test Room",
                        ssid = connectionInfo?.ssid ?: "Unknown",
                        signalStrength = WifiManager.calculateSignalLevel(
                            connectionInfo?.rssi ?: -50, 5
                        ),
                        isSecure = true
                    )
                )
            }

            _availableRooms.value = discoveredRooms
            Timber.d("📡 Found ${discoveredRooms.size} PartySync hosts")

            discoveredRooms
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to scan for hosts")
            emptyList()
        }
    }

    /**
     * Connect to a PartySync room (host on current network)
     */
    suspend fun connectToRoom(room: HotspotRoom): Result<String> {
        return try {
            Timber.d("🔗 Connecting to PartySync host: ${room.name}")

            // Since we're already on the same network, we just need to discover the host IP
            // For now, we'll use the standard hotspot host IP
            currentRoom = room.name
            _isConnected.value = true

            Timber.d("✅ Connected to host at $HOST_IP")
            Result.success(HOST_IP)

        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to connect to host: ${room.name}")
            Result.failure(e)
        }
    }

    /**
     * Stop hosting hotspot
     */
    suspend fun stopHosting() {
        try {
            Timber.d("🛑 Stopping hotspot hosting...")

            if (!_isHosting.value) {
                Timber.w("⚠️ Not currently hosting, but stopping anyway")
            }

            stopHotspot()
            _isHosting.value = false
            currentRoom = null
            _wifiStateMessage.value = "Hotspot stopped"

            Timber.d("✅ Hotspot hosting stopped")
        } catch (e: Exception) {
            Timber.e(e, "❌ Error stopping hotspot hosting")
        }
    }

    /**
     * Disconnect from current room/stop hosting
     */
    suspend fun disconnect() {
        try {
            Timber.d("🔌 Disconnecting from PartySync...")
            _wifiStateMessage.value = "Disconnecting..."

            networkCallback?.let { callback ->
                connectivityManager.unregisterNetworkCallback(callback)
                networkCallback = null
            }

            if (_isHosting.value) {
                stopHotspot()

                // Restore original WiFi state if needed
                if (originalWifiState && !wifiManager.isWifiEnabled) {
                    _wifiStateMessage.value = "Restoring WiFi connection..."
                    Timber.d("📶 Restoring WiFi state")
                    wifiManager.isWifiEnabled = true

                    // Wait for WiFi to be restored
                    var attempts = 0
                    while (!wifiManager.isWifiEnabled && attempts < 10) {
                        delay(1000)
                        attempts++
                    }
                }
            }

            _isHosting.value = false
            _isConnected.value = false
            _connectedClients.value = emptySet()
            currentRoom = null
            _wifiStateMessage.value = null

            Timber.d("✅ Disconnected successfully")

        } catch (e: Exception) {
            Timber.e(e, "❌ Error during disconnect")
            _wifiStateMessage.value = "Disconnect error: ${e.message}"
        }
    }

    // Modern Android (API 26+) hotspot methods
    @RequiresPermission(allOf = [Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.NEARBY_WIFI_DEVICES])
    @RequiresApi(Build.VERSION_CODES.O)
    private suspend fun startModernHotspot(roomName: String): Boolean {
        return try {
            Timber.d("📱 Using LocalOnlyHotspot for Android 8+")
            Timber.d("🔍 Pre-callback status: WiFi=${wifiManager.isWifiEnabled}, Connected=${isConnectedToWifi()}")

            var success = false
            var callbackTriggered = false

            val callback = object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation?) {
                    Timber.d("✅ LocalOnlyHotspot started successfully")
                    callbackTriggered = true
                    hotspotReservation = reservation

                    // Get the actual hotspot configuration
                    reservation?.wifiConfiguration?.let { config ->
                        val actualSSID = config.SSID
                        val actualPassword = config.preSharedKey
                        Timber.d("🔥 Hotspot created - SSID: $actualSSID, Password: $actualPassword")

                        // Update UI with actual hotspot info
                        _wifiStateMessage.value = "Hotspot: $actualSSID (Password: $actualPassword)"
                    } ?: run {
                        Timber.w("⚠️ No WiFi configuration in reservation")
                    }

                    success = true
                }

                override fun onStopped() {
                    Timber.d("🛑 LocalOnlyHotspot stopped")
                    callbackTriggered = true
                    hotspotReservation = null
                }

                @RequiresApi(Build.VERSION_CODES.P)
                override fun onFailed(reason: Int) {
                    Timber.e("❌ LocalOnlyHotspot failed with reason: $reason")
                    callbackTriggered = true

                    // Log comprehensive diagnostic info
                    Timber.d(getDiagnosticInfo())

                    val errorMsg = when (reason) {
                        WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL -> "No WiFi channel available"
                        WifiManager.LocalOnlyHotspotCallback.ERROR_GENERIC -> "Generic error - try restarting WiFi"
                        WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE -> "WiFi in incompatible mode. Try: Turn WiFi off and on, or restart device."
                        WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED -> {
                            // More specific guidance for tethering disallowed
                            val suggestions = mutableListOf<String>()

                            // Only suggest WiFi disconnection for older devices
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && isConnectedToWifi()) {
                                suggestions.add("Disconnect from WiFi (older device)")
                            }

                            if (!wifiManager.isWifiEnabled) {
                                suggestions.add("Enable WiFi")
                            }

                            // Temporarily disable location suggestion to troubleshoot
                            /*
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !isLocationEnabled()) {
                                suggestions.add("Enable Location services")
                            }
                            */

                            // Debug location status
                            Timber.d("🗺️ Location status in error handler: enabled=${isLocationEnabled()}")

                            if (suggestions.isNotEmpty()) {
                                "Hotspot blocked. Try: ${suggestions.joinToString(", ")}"
                            } else {
                                val deviceInfo =
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                        "Modern device should support WiFi sharing. "
                                    } else {
                                        "Older device. "
                                    }
                                "${deviceInfo}Check device settings, battery saver, or carrier restrictions."
                            }
                        }

                        else -> "Unknown error (code: $reason)"
                    }
                    Timber.e("❌ LocalOnlyHotspot failed with reason $reason: $errorMsg")
                    _wifiStateMessage.value = "Hotspot failed: $errorMsg"
                }
            }

            // Check permissions before starting
            val fineLocationGranted = ActivityCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

            val nearbyWifiGranted = ActivityCompat.checkSelfPermission(
                context,
                Manifest.permission.NEARBY_WIFI_DEVICES
            ) == PackageManager.PERMISSION_GRANTED

            Timber.d("🔒 Permission check: FINE_LOCATION=$fineLocationGranted, NEARBY_WIFI=$nearbyWifiGranted")

            if (!fineLocationGranted || !nearbyWifiGranted) {
                Timber.e("❌ Missing required permissions for hotspot")
                return false
            }

            Timber.d("🚀 Starting LocalOnlyHotspot...")
            wifiManager.startLocalOnlyHotspot(callback, null)

            // Wait for callback with detailed logging
            var attempts = 0
            val maxAttempts = 15
            Timber.d("⏳ Waiting for hotspot callback (max ${maxAttempts}s)...")

            while (!callbackTriggered && attempts < maxAttempts) {
                delay(1000)
                attempts++
                if (attempts % 5 == 0) {
                    Timber.d("⏳ Still waiting for callback... ${attempts}s elapsed")
                }
            }

            if (!callbackTriggered) {
                Timber.w("⚠️ Callback timeout after ${maxAttempts}s")
            } else {
                Timber.d("✅ Callback received after ${attempts}s, success=$success")
            }

            success
        } catch (e: Exception) {
            Timber.e(e, "❌ Error starting modern hotspot")
            false
        }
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
    private fun startLegacyHotspot(roomName: String): Boolean {
        return try {
            Timber.d("📱 Using legacy hotspot methods for older Android")

            // For older Android versions, we use reflection to access hidden APIs
            val config = WifiConfiguration().apply {
                SSID = "$HOTSPOT_PREFIX$roomName"
                preSharedKey = HOTSPOT_PASSWORD
                allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
                allowedAuthAlgorithms.set(WifiConfiguration.AuthAlgorithm.OPEN)
            }

            // Use reflection to access setWifiApEnabled
            val method: Method = wifiManager.javaClass.getMethod(
                "setWifiApEnabled",
                WifiConfiguration::class.java,
                Boolean::class.javaPrimitiveType
            )

            method.invoke(wifiManager, config, true) as Boolean
        } catch (e: Exception) {
            Timber.e(e, "❌ Legacy hotspot creation failed")
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun connectLegacy(room: HotspotRoom): Boolean {
        return try {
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
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Timber.e(e, "❌ Legacy connection failed")
            false
        }
    }

    private suspend fun stopHotspot() {
        try {
            Timber.d("🛑 Stopping hotspot...")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // Stop LocalOnlyHotspot
                hotspotReservation?.close()
                hotspotReservation = null
            } else {
                // Stop legacy hotspot using reflection
                try {
                    val method: Method = wifiManager.javaClass.getMethod(
                        "setWifiApEnabled",
                        WifiConfiguration::class.java,
                        Boolean::class.javaPrimitiveType
                    )
                    method.invoke(wifiManager, null, false)
                } catch (e: Exception) {
                    Timber.e(e, "Failed to stop legacy hotspot")
                }
            }

            Timber.d("✅ Hotspot stopped")
        } catch (e: Exception) {
            Timber.e(e, "❌ Error stopping hotspot")
        }
    }

    // WiFi state management helpers
    private fun isConnectedToWifi(): Boolean {
        return try {
            val connectionInfo = wifiManager.connectionInfo
            connectionInfo?.networkId != -1 &&
                    connectionInfo?.ssid != null &&
                    connectionInfo.ssid != "<unknown ssid>" &&
                    connectionInfo.ssid != "\"<unknown ssid>\""
        } catch (e: Exception) {
            Timber.e(e, "Error checking WiFi connection")
            false
        }
    }

    private fun disconnectFromWifi(): Boolean {
        return try {
            wifiManager.disconnect()
            true
        } catch (e: Exception) {
            Timber.e(e, "Failed to disconnect from WiFi")
            false
        }
    }

    private fun isHotspotEnabled(): Boolean {
        return try {
            val enabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // For modern Android, check if we have an active reservation
                val hasReservation = hotspotReservation != null
                Timber.d("🔍 Modern hotspot check: hasReservation=$hasReservation")
                hasReservation
            } else {
                // For legacy, use reflection to check AP state
                val method: Method = wifiManager.javaClass.getMethod("getWifiApState")
                val state = method.invoke(wifiManager) as Int
                val enabled = state == WIFI_AP_STATE_ENABLED
                Timber.d("🔍 Legacy hotspot check: state=$state, enabled=$enabled")
                enabled
            }
            Timber.d("🔍 Hotspot enabled check result: $enabled")
            enabled
        } catch (e: Exception) {
            Timber.e(e, "❌ Error checking hotspot state")
            false
        }
    }

    private fun hasHotspotPermissions(): Boolean {
        // Basic permission check - more detailed checks would be done in PermissionHandler
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
    }

    /**
     * Comprehensive location services check for Android 10+
     */
    private fun isLocationEnabled(): Boolean {
        return try {
            val locationManager =
                context.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager

            // Check if location is enabled using different methods for better compatibility
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                    // Android 9+ method
                    locationManager.isLocationEnabled
                }

                else -> {
                    // Fallback for older versions - check individual providers
                    val gpsEnabled =
                        locationManager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)
                    val networkEnabled =
                        locationManager.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
                    gpsEnabled || networkEnabled
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Error checking location services")
            // If we can't determine, assume it's enabled to avoid false positives
            true
        }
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

    /**
     * Get current WiFi state message for UI
     */
    fun getWifiStateMessage(): String? = _wifiStateMessage.value

    /**
     * Check if device needs user intervention for hotspot creation
     */
    fun needsUserIntervention(): Boolean {
        val readiness = checkHotspotReadiness()
        return !readiness.isReady && readiness.issues.any {
            it.contains("WiFi network") || it.contains("permissions")
        }
    }

    /**
     * Reset WiFi state to resolve incompatible mode issues
     */
    private fun resetWifiState(): Boolean {
        return try {
            Timber.d("🔄 Resetting WiFi state...")

            // First disconnect from any current network
            if (isConnectedToWifi()) {
                wifiManager.disconnect()
                Thread.sleep(1000) // Give it time to disconnect
            }

            // Disable and re-enable WiFi to clear any incompatible state
            if (wifiManager.isWifiEnabled) {
                wifiManager.isWifiEnabled = false
                Thread.sleep(2000) // Wait for WiFi to fully disable
            }

            // Re-enable WiFi
            wifiManager.isWifiEnabled = true
            Thread.sleep(3000) // Wait for WiFi to fully enable

            Timber.d("✅ WiFi state reset completed")
            true
        } catch (e: Exception) {
            Timber.e(e, "❌ Failed to reset WiFi state")
            false
        }
    }

    /**
     * Comprehensive diagnostic for hotspot issues
     */
    @RequiresApi(Build.VERSION_CODES.P)
    fun getDiagnosticInfo(): String {
        val info = StringBuilder()
        info.appendLine("🔍 Hotspot Diagnostic Info:")
        info.appendLine("  Android Version: ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")

        // Device capability info
        val supportsWifiSharing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        info.appendLine("  Supports WiFi Sharing: $supportsWifiSharing")

        info.appendLine("  WiFi Enabled: ${wifiManager.isWifiEnabled}")
        info.appendLine("  Connected to WiFi: ${isConnectedToWifi()}")
        info.appendLine("  Hotspot Already Running: ${isHotspotEnabled()}")

        if (isConnectedToWifi()) {
            val connectionInfo = wifiManager.connectionInfo
            info.appendLine("  Current SSID: ${connectionInfo?.ssid}")
            info.appendLine("  Network ID: ${connectionInfo?.networkId}")

            if (supportsWifiSharing) {
                info.appendLine("  📱 Modern device: Can create hotspot while staying connected to WiFi")
            } else {
                info.appendLine("  📱 Older device: May need to disconnect from WiFi to create hotspot")
            }
        }

        // Check location services
        val locationManager =
            context.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        info.appendLine("  Location Enabled (isLocationEnabled): ${locationManager.isLocationEnabled}")
        info.appendLine("  Location Enabled (our check): ${isLocationEnabled()}")

        // Also check individual providers for debugging
        try {
            val gpsEnabled =
                locationManager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)
            val networkEnabled =
                locationManager.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
            info.appendLine("  GPS Provider Enabled: $gpsEnabled")
            info.appendLine("  Network Provider Enabled: $networkEnabled")
        } catch (e: Exception) {
            info.appendLine("  Provider check failed: ${e.message}")
        }

        // Check permissions
        val fineLocation = ActivityCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        info.appendLine("  Fine Location Permission: $fineLocation")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val nearbyDevices = ActivityCompat.checkSelfPermission(
                context,
                Manifest.permission.NEARBY_WIFI_DEVICES
            ) == PackageManager.PERMISSION_GRANTED
            info.appendLine("  Nearby WiFi Devices Permission: $nearbyDevices")
        }

        // Check readiness
        val readiness = checkHotspotReadiness()
        info.appendLine("  Ready for Hotspot: ${readiness.isReady}")
        if (!readiness.isReady) {
            readiness.issues.forEach { issue ->
                info.appendLine("    - $issue")
            }
        }

        return info.toString()
    }
}

/**
 * Result of hotspot readiness check
 */
data class HotspotReadinessResult(
    val isReady: Boolean,
    val issues: List<String>
)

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
