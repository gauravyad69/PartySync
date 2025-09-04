package io.github.gauravyad69.partysync.ui.viewmodels

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.gauravyad69.partysync.audio.AudioPlaybackManager
import io.github.gauravyad69.partysync.audio.AudioStreamProtocol
import io.github.gauravyad69.partysync.audio.ExoPlayerAudioStreamer
import io.github.gauravyad69.partysync.audio.KtorAudioStreamProtocol
import io.github.gauravyad69.partysync.audio.PlaybackStats
import io.github.gauravyad69.partysync.audio.SyncedPlayback
import io.github.gauravyad69.partysync.network.ConnectionState
import io.github.gauravyad69.partysync.network.ConnectionType
import io.github.gauravyad69.partysync.network.NetworkConnection
import io.github.gauravyad69.partysync.network.NetworkDevice
import io.github.gauravyad69.partysync.network.NetworkManager
import io.github.gauravyad69.partysync.network.wifi.WiFiDirectConnection
import io.github.gauravyad69.partysync.session.SessionManager
import io.github.gauravyad69.partysync.sync.SyncManager
import io.github.gauravyad69.partysync.utils.PermissionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.net.InetSocketAddress

data class JoinUiState(
    val availableHosts: List<NetworkDevice> = emptyList(),
    val connectionState: ConnectionState = ConnectionState.Disconnected,
    val isScanning: Boolean = false,
    val isConnected: Boolean = false,
    val connectedHostName: String = "",
    val connectedHostAddress: String = "",
    val playbackState: SyncedPlayback? = null,
    val hasPermissions: Boolean = false,
    // New audio playback states
    val isPlayingAudio: Boolean = false,
    val isWaitingForServerAddress: Boolean = false, // Indicates waiting for WiFi Direct server IP
    val bufferLevel: Float = 0f,
    val playbackLatency: Long = 0L,
    val playbackStats: PlaybackStats? = null
)

class JoinViewModel(application: Application) : AndroidViewModel(application) {

    private val networkManager = NetworkManager(application)
    private val audioStreamer = ExoPlayerAudioStreamer(application)
    val permissionHandler = PermissionHandler(application)

    // New audio playback components - using Ktor for improved networking
    private val audioPlaybackManager = AudioPlaybackManager()
    private val ktorAudioStreamProtocol = KtorAudioStreamProtocol()
    private val audioStreamProtocol = AudioStreamProtocol() // Legacy fallback

    // Session management
    private val sessionManager = SessionManager(application)

    private var currentConnection: NetworkConnection? = null
    private var syncManager: SyncManager? = null
    private var hostAudioAddress: InetSocketAddress? = null
    private var serverAddress: String? = null  // Track the actual server IP address for restart
    private var currentConnectionType: ConnectionType = ConnectionType.WiFiDirect
    private var isObservingServerAddress = false  // Prevent duplicate observations
    private var useKtorProtocol = true  // Flag to determine which protocol to use

    private val _uiState = MutableStateFlow(JoinUiState())
    val uiState: StateFlow<JoinUiState> = _uiState.asStateFlow()

    init {
        checkPermissions()
        observePlaybackState()
        initializeAudioPlayback()
    }

    private fun initializeAudioPlayback() {
        Timber.d("=== INITIALIZING AUDIO PLAYBACK ===")

        // Initialize audio playback manager
        val initResult = audioPlaybackManager.initialize()
        Log.d("JoinViewModel", "AudioPlaybackManager initialization result: $initResult")

        // Observe audio playback states
        viewModelScope.launch {
            audioPlaybackManager.isPlaying.collectLatest { isPlaying ->
                Log.d("JoinViewModel", "Audio playing state changed: $isPlaying")
                _uiState.value = _uiState.value.copy(isPlayingAudio = isPlaying)
            }
        }

        viewModelScope.launch {
            audioPlaybackManager.bufferLevel.collectLatest { level ->
                Log.v("JoinViewModel", "Buffer level changed: $level")
                _uiState.value = _uiState.value.copy(bufferLevel = level)
            }
        }

        viewModelScope.launch {
            audioPlaybackManager.playbackLatency.collectLatest { latency ->
                Log.v("JoinViewModel", "Playback latency changed: ${latency}ms")
                _uiState.value = _uiState.value.copy(playbackLatency = latency)
            }
        }

        // Set up audio stream protocol for receiving
        Log.d("JoinViewModel", "Setting up audio packet callback...")
        audioStreamProtocol.setOnAudioPacketReceived { packet, hostId ->
            Log.d("JoinViewModel", "=== AUDIO PACKET RECEIVED CALLBACK ===")
            Log.d(
                "JoinViewModel",
                "Received audio packet from $hostId: seq=${packet.sequenceNumber}, size=${packet.audioData.size}"
            )
            // Add received audio packet to playback buffer
            audioPlaybackManager.addAudioPacket(packet)
        }

        Log.d("JoinViewModel", "Audio playback initialization completed")
    }

    private fun checkPermissions() {
        _uiState.value = _uiState.value.copy(
            hasPermissions = permissionHandler.hasAllPermissions()
        )
    }

    fun onPermissionsResult(granted: Boolean) {
        _uiState.value = _uiState.value.copy(hasPermissions = granted)
    }

    // New audio playback functions

    /**
     * Start receiving and playing audio stream from host
     */
    fun startAudioPlayback(hostAddress: String, port: Int = 8889) {
        if (!_uiState.value.hasPermissions) {
            Log.w("JoinViewModel", "Cannot start audio playback - missing permissions")
            return
        }

        if (!_uiState.value.isConnected) {
            Log.w("JoinViewModel", "Cannot start audio playback - not connected to host")
            return
        }

        if (_uiState.value.isPlayingAudio) {
            Log.w("JoinViewModel", "Audio playback already started")
            return
        }

        Log.d("JoinViewModel", "Starting audio playback with host: $hostAddress:$port")

        // Validate that hostAddress looks like an IP address
        if (!isValidIPAddress(hostAddress)) {
            Log.e("JoinViewModel", "Invalid IP address: $hostAddress")
            return
        }

        // Store the server address for future restarts
        serverAddress = hostAddress

        // Set playing state immediately to prevent duplicate calls
        _uiState.value = _uiState.value.copy(isPlayingAudio = true)

        viewModelScope.launch(Dispatchers.IO) {
            try {
                Log.d("JoinViewModel", "=== STARTING AUDIO PLAYBACK ===")
                Log.d("JoinViewModel", "Host address: $hostAddress, port: $port")

                // Test UDP connectivity first
                Timber.d("Testing UDP connectivity...")
                val connectivityTest = testUdpConnectivity(hostAddress, port)
                Timber.d("UDP connectivity test result: $connectivityTest")

                // Parse host address on background thread
                hostAudioAddress = InetSocketAddress(hostAddress, port)
                Timber.d("Resolved host address: $hostAudioAddress")

                // Start audio stream client with Ktor
                Timber.d("Starting audio stream client via Ktor...")
                val clientResult = if (useKtorProtocol) {
                    ktorAudioStreamProtocol.startAsClient()
                } else {
                    Result.success(audioStreamProtocol.startAsClient())
                }

                if (clientResult.isFailure) {
                    Timber.e("Failed to start audio stream client: ${clientResult.exceptionOrNull()}")
                    // Reset state on failure
                    withContext(Dispatchers.Main) {
                        _uiState.value = _uiState.value.copy(isPlayingAudio = false)
                    }
                    return@launch
                }

                // Give a small delay to ensure the client is fully ready
                delay(500)

                Timber.d("Registering with server...")
                // Register with the server
                val registerResult = if (useKtorProtocol) {
                    ktorAudioStreamProtocol.registerWithServer(hostAddress, port)
                } else {
                    audioStreamProtocol.registerWithServer(hostAudioAddress!!)
                }

                if (registerResult == false) {
                    Timber.e("Failed to register with server")
                } else {
                    Timber.d("Registration attempt completed: $registerResult")
                }

                Timber.d("Setting up packet reception callback (again for safety)...")
                // Set up packet reception
                if (useKtorProtocol) {
                    ktorAudioStreamProtocol.setOnAudioPacketReceived { packet, hostId ->
                        Timber.d("Audio packet received via Ktor: seq=${packet.sequenceNumber}")
                        audioPlaybackManager.addAudioPacket(packet)
                    }
                } else {
                    audioStreamProtocol.setOnAudioPacketReceived { packet, hostId ->
                        Timber.d("Audio packet received: seq=${packet.sequenceNumber}")
                        audioPlaybackManager.addAudioPacket(packet)
                    }
                }

                Timber.d("Starting audio playback manager...")
                // Start audio playback
                audioPlaybackManager.startPlayback()

                Timber.d("Audio playback setup completed for host: $hostAddress:$port")

            } catch (e: Exception) {
                Timber.e(e, "Failed to start audio playback")
                // Reset state on failure
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(isPlayingAudio = false)
                }
            }
        }
    }

    /**
     * Stop audio playback
     */
    fun stopAudioPlayback() {
        audioPlaybackManager.stopPlayback()
        audioStreamProtocol.stop()
        hostAudioAddress = null
        Log.d("JoinViewModel", "Audio playback stopped")
    }

    /**
     * Restart audio playback with the currently connected host
     */
    fun restartAudioPlayback() {
        // Prioritize the stored server address from WiFi Direct
        val hostAddress = serverAddress ?: _uiState.value.connectedHostAddress

        if (hostAddress.isNullOrEmpty()) {
            Log.w("JoinViewModel", "No host address available for restart - waiting for connection")
            return
        }

        // Don't attempt restart with invalid IP addresses (MAC addresses)
        if (!isValidIPAddress(hostAddress)) {
            Log.w(
                "JoinViewModel",
                "Invalid IP address for restart: $hostAddress - waiting for proper WiFi Direct IP"
            )

            // Set waiting state for UI feedback
            _uiState.value = _uiState.value.copy(isWaitingForServerAddress = true)

            // For WiFi Direct connections, try to re-observe the server address
            if (currentConnectionType == ConnectionType.WiFiDirect && currentConnection is WiFiDirectConnection) {
                viewModelScope.launch {
                    (currentConnection as WiFiDirectConnection).serverAddress.collectLatest { newServerAddress ->
                        if (!newServerAddress.isNullOrEmpty() && isValidIPAddress(newServerAddress)) {
                            Log.d(
                                "JoinViewModel",
                                "Got valid server address for restart: $newServerAddress"
                            )
                            _uiState.value = _uiState.value.copy(isWaitingForServerAddress = false)
                            startAudioPlayback(newServerAddress)
                        }
                    }
                }
            }
            return
        }

        Log.d("JoinViewModel", "Restarting audio playback with address: $hostAddress")
        startAudioPlayback(hostAddress)
    }

    /**
     * Clear audio buffer (useful for resync)
     */
    fun clearAudioBuffer() {
        audioPlaybackManager.clearBuffer()
        Log.d("JoinViewModel", "Audio buffer cleared")
    }

    /**
     * Get current playback statistics
     */
    fun getPlaybackStats(): PlaybackStats {
        return audioPlaybackManager.getPlaybackStats()
    }

    /**
     * Request permissions for audio recording
     */
    fun requestPermissions() {
        checkPermissions()
    }

    // Existing functions

    fun startScanning(connectionType: ConnectionType = ConnectionType.WiFiDirect) {
        // Store the current connection type
        currentConnectionType = connectionType

        if (!permissionHandler.hasAllPermissions()) {
            return
        }

        viewModelScope.launch {
            try {
                _uiState.value = _uiState.value.copy(isScanning = true)

                val connection = networkManager.createConnection(connectionType)
                currentConnection = connection

                observeConnectionState(connection)

                connection.discoverHosts().collectLatest { hosts ->
                    _uiState.value = _uiState.value.copy(
                        availableHosts = hosts,
                        isScanning = false
                    )
                }
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isScanning = false,
                    connectionState = ConnectionState.Error(e.message ?: "Scan failed")
                )
            }
        }
    }

    fun joinHost(device: NetworkDevice) {
        viewModelScope.launch {
            try {
                currentConnection?.let { connection ->
                    val result = connection.connectToHost(device)

                    if (result.isSuccess) {
                        _uiState.value = _uiState.value.copy(
                            connectionState = ConnectionState.Connected,
                            isConnected = true,
                            connectedHostName = device.name,
                            connectedHostAddress = device.address
                        )                        // Start session notification
                        sessionManager.startJoinSession(
                            roomCode = device.name, // Using device name as room identifier
                            connectionType = currentConnectionType
                        )

                        syncManager = SyncManager(
                            networkConnection = connection,
                            audioStreamer = audioStreamer,
                            isHost = false,
                            scope = viewModelScope
                        )

                        // Start audio playback with the correct server IP
                        // For WiFi Direct, wait for the server address to be available
                        if (connection is WiFiDirectConnection) {
                            viewModelScope.launch {
                                connection.serverAddress.collectLatest { serverAddress ->
                                    if (!serverAddress.isNullOrEmpty()) {
                                        Log.d(
                                            "JoinViewModel",
                                            "Using server address: $serverAddress"
                                        )
                                        startAudioPlayback(serverAddress)
                                    }
                                }
                            }
                        } else {
                            // For other connection types, use device address (fallback)
                            startAudioPlayback(device.address)
                        }

                        // Ensure continuous observation for reconnections
                        ensureWifiDirectServerAddressObservation()

                        Log.d("JoinViewModel", "Successfully joined host: ${device.name}")
                    }
                }
            } catch (e: Exception) {
                Log.e("JoinViewModel", "Failed to join host", e)
                _uiState.value = _uiState.value.copy(
                    connectionState = ConnectionState.Error(e.message ?: "Connection failed")
                )
            }
        }
    }

    fun disconnect() {
        Log.d("JoinViewModel", "Disconnecting from host")

        // Stop audio playback first
        stopAudioPlayback()

        viewModelScope.launch {
            networkManager.disconnect()
            currentConnection = null
            syncManager = null
            serverAddress = null  // Clear the stored server address
            isObservingServerAddress = false  // Reset observation flag

            _uiState.value = _uiState.value.copy(
                isConnected = false,
                connectedHostName = "",
                connectedHostAddress = "", // Clear this too
                connectionState = ConnectionState.Disconnected,
                availableHosts = emptyList(),
                isPlayingAudio = false,
                isWaitingForServerAddress = false, // Clear waiting state
                bufferLevel = 0f,
                playbackLatency = 0L
            )

            // Stop session notification
            sessionManager.stopSession()
        }
    }

    fun refreshHosts() {
        _uiState.value = _uiState.value.copy(availableHosts = emptyList())
        startScanning()
    }

    private fun observeConnectionState(connection: NetworkConnection) {
        viewModelScope.launch {
            connection.connectionState.collectLatest { state: ConnectionState ->
                _uiState.value = _uiState.value.copy(connectionState = state)

                // When connection becomes established, ensure WiFi Direct server address observation
                if (state == ConnectionState.Connected && currentConnectionType == ConnectionType.WiFiDirect) {
                    ensureWifiDirectServerAddressObservation()
                }
            }
        }
    }

    private fun observePlaybackState() {
        viewModelScope.launch {
            audioStreamer.getPlaybackState().collectLatest { playback: SyncedPlayback ->
                _uiState.value = _uiState.value.copy(playbackState = playback)
            }
        }
    }

    /**
     * Ensure we're observing the WiFi Direct server address for reconnections
     */
    private fun ensureWifiDirectServerAddressObservation() {
        if (isObservingServerAddress || currentConnectionType != ConnectionType.WiFiDirect || currentConnection !is WiFiDirectConnection) {
            return
        }

        isObservingServerAddress = true
        viewModelScope.launch {
            try {
                (currentConnection as WiFiDirectConnection).serverAddress.collectLatest { serverAddress ->
                    if (!serverAddress.isNullOrEmpty() && isValidIPAddress(serverAddress)) {
                        Log.d("JoinViewModel", "WiFi Direct server address updated: $serverAddress")
                        this@JoinViewModel.serverAddress = serverAddress
                        _uiState.value = _uiState.value.copy(isWaitingForServerAddress = false)

                        // If we're connected but not playing audio, auto-start it
                        if (_uiState.value.isConnected && !_uiState.value.isPlayingAudio) {
                            Log.d(
                                "JoinViewModel",
                                "Auto-starting audio playback with new server address"
                            )
                            startAudioPlayback(serverAddress)
                        }
                    }
                }
            } finally {
                isObservingServerAddress = false
            }
        }
    }

    private fun isValidIPAddress(address: String): Boolean {
        val isValid = try {
            val parts = address.split(".")
            if (parts.size != 4) return false
            parts.forEach { part ->
                val num = part.toInt()
                if (num < 0 || num > 255) return false
            }
            true
        } catch (e: Exception) {
            false
        }
        Log.d("JoinViewModel", "IP address validation for '$address': $isValid")
        return isValid
    }

    /**
     * Test UDP connectivity to the host
     */
    private suspend fun testUdpConnectivity(hostAddress: String, port: Int): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                Log.d("JoinViewModel", "=== TESTING UDP CONNECTIVITY ===")
                Log.d("JoinViewModel", "Target: $hostAddress:$port")

                val socket = java.net.DatagramSocket()
                socket.soTimeout = 5000 // 5 second timeout

                val testMessage = "TEST_UDP_CONNECTIVITY".toByteArray()
                val address = java.net.InetAddress.getByName(hostAddress)
                val packet = java.net.DatagramPacket(testMessage, testMessage.size, address, port)

                Log.d("JoinViewModel", "Sending test UDP packet...")
                socket.send(packet)
                Log.d("JoinViewModel", "Test UDP packet sent successfully")

                socket.close()
                true
            } catch (e: Exception) {
                Log.e("JoinViewModel", "UDP connectivity test failed", e)
                false
            }
        }
    }

    override fun onCleared() {
        super.onCleared()

        // Clean up audio playback resources
        audioPlaybackManager.release()
        audioStreamProtocol.stop()

        // Clean up existing resources
        audioStreamer.release()
        sessionManager.cleanup()
        viewModelScope.launch {
            networkManager.disconnect()
        }

        Log.d("JoinViewModel", "ViewModel cleared and resources released")
    }
}