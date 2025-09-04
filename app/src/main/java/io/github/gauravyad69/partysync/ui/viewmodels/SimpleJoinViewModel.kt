package io.github.gauravyad69.partysync.ui.viewmodels

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.gauravyad69.partysync.audio.AudioPlaybackManager
import io.github.gauravyad69.partysync.audio.AudioStreamingManager
import io.github.gauravyad69.partysync.audio.AudioStreamingMode
import io.github.gauravyad69.partysync.audio.KtorAudioStreamProtocol
import io.github.gauravyad69.partysync.network.hotspot.HotspotRoom
import io.github.gauravyad69.partysync.utils.PermissionHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

data class SimpleJoinUiState(
    val isScanning: Boolean = false,
    val availableRooms: List<HotspotRoom> = emptyList(),
    val isConnecting: Boolean = false,
    val isConnected: Boolean = false,
    val connectedRoomName: String? = null,
    val isPlayingAudio: Boolean = false,
    val hasPermissions: Boolean = false,
    val errorMessage: String? = null,
    // Audio playback properties
    val serverIp: String? = null,
    val isReceivingAudio: Boolean = false,
    val volume: Float = 1.0f,
    val audioLevel: Float = 0f,
    val latencyMs: Long = 0L,
    // Streaming configuration
    val streamingMode: AudioStreamingMode = AudioStreamingMode.SYSTEM_AUDIO,
    // UI state
    val showTroubleshooting: Boolean = false
)

/**
 * Simplified Join ViewModel using only hotspot connectivity
 * Much cleaner and more reliable than the complex multi-protocol version
 */
class SimpleJoinViewModel(application: Application) : AndroidViewModel(application) {

    private val hotspotManager =
        io.github.gauravyad69.partysync.network.hotspot.HotspotManager(application)
    private val audioStreamingManager =
        AudioStreamingManager(application, KtorAudioStreamProtocol())
    private val audioPlaybackManager = AudioPlaybackManager()
    private val permissionHandler = PermissionHandler(application)

    private val _uiState = MutableStateFlow(SimpleJoinUiState())
    val uiState: StateFlow<SimpleJoinUiState> = _uiState.asStateFlow()

    init {
        checkPermissions()
        observeHotspotState()
        observeAudioState()
        initializeAudioPlayback()
    }

    private fun checkPermissions() {
        _uiState.value = _uiState.value.copy(
            hasPermissions = permissionHandler.hasHotspotPermissions()
        )
    }

    private fun observeHotspotState() {
        viewModelScope.launch {
            hotspotManager.isConnected.collectLatest { isConnected ->
                _uiState.value = _uiState.value.copy(isConnected = isConnected)

                if (isConnected) {
                    // Auto-start audio playback when connected
                    startAudioPlayback()
                }
            }
        }

        viewModelScope.launch {
            hotspotManager.availableRooms.collectLatest { rooms ->
                _uiState.value = _uiState.value.copy(availableRooms = rooms)
            }
        }
    }

    private fun observeAudioState() {
        viewModelScope.launch {
            audioPlaybackManager.isPlaying.collectLatest { isPlaying ->
                _uiState.value = _uiState.value.copy(isPlayingAudio = isPlaying)
            }
        }
    }

    private fun initializeAudioPlayback() {
        Timber.d("🎧 Initializing audio playback...")

        val initResult = audioPlaybackManager.initialize()
        Timber.d("Audio playback initialization result: $initResult")
    }

    /**
     * Scan for available PartySync rooms
     */
    fun startScanning() {
        if (!_uiState.value.hasPermissions) {
            _uiState.value = _uiState.value.copy(
                errorMessage = "Missing required permissions"
            )
            return
        }

        viewModelScope.launch {
            try {
                _uiState.value = _uiState.value.copy(
                    isScanning = true,
                    errorMessage = null
                )

                Timber.d("🔍 Scanning for PartySync rooms...")

                // Start continuous scanning
                repeat(10) { // Scan for 10 seconds
                    val rooms = hotspotManager.scanForRooms()
                    Timber.d("📡 Found ${rooms.size} rooms")

                    delay(1000) // Scan every second
                }

            } catch (e: Exception) {
                Timber.e(e, "❌ Error during scanning")
                _uiState.value = _uiState.value.copy(
                    errorMessage = e.message ?: "Scanning failed"
                )
            } finally {
                _uiState.value = _uiState.value.copy(isScanning = false)
            }
        }
    }

    /**
     * Stop scanning
     */
    fun stopScanning() {
        _uiState.value = _uiState.value.copy(isScanning = false)
    }

    /**
     * Connect to a specific room
     */
    fun connectToRoom(room: HotspotRoom) {
        if (!_uiState.value.hasPermissions) {
            _uiState.value = _uiState.value.copy(
                errorMessage = "Missing required permissions"
            )
            return
        }

        viewModelScope.launch {
            try {
                _uiState.value = _uiState.value.copy(
                    isConnecting = true,
                    errorMessage = null
                )

                Timber.d("🔗 Connecting to room: ${room.name}")

                val result = hotspotManager.connectToRoom(room)
                if (result.isSuccess) {
                    Timber.d("✅ Connected to room: ${room.name}")
                    _uiState.value = _uiState.value.copy(
                        connectedRoomName = room.name,
                        isConnecting = false
                    )
                } else {
                    val error = result.exceptionOrNull()?.message ?: "Connection failed"
                    Timber.e("❌ Failed to connect: $error")
                    _uiState.value = _uiState.value.copy(
                        errorMessage = error,
                        isConnecting = false
                    )
                }

            } catch (e: Exception) {
                Timber.e(e, "❌ Error connecting to room")
                _uiState.value = _uiState.value.copy(
                    errorMessage = e.message ?: "Connection error",
                    isConnecting = false
                )
            }
        }
    }

    /**
     * Start audio playback from host
     */
    private fun startAudioPlayback() {
        if (!_uiState.value.isConnected) {
            Timber.w("Cannot start audio playback - not connected")
            return
        }

        viewModelScope.launch {
            try {
                Timber.d("🎵 Starting audio playback...")

                val hostIP = hotspotManager.getConnectionInfo().hostIP
                val audioPort = hotspotManager.getConnectionInfo().audioPort

                if (hostIP == null) {
                    Timber.e("❌ No host IP available")
                    return@launch
                }

                Timber.d("🎯 Connecting to audio stream: $hostIP:$audioPort")

                // Start audio stream client
                val config = io.github.gauravyad69.partysync.audio.AudioStreamingConfig(
                    mode = uiState.value.streamingMode,
                    connectionType = io.github.gauravyad69.partysync.network.ConnectionType.LocalHotspot,
                    roomName = "PartySync_Room", // Default room name for joining
                    hostAddress = hostIP
                )
                val clientSuccess = audioStreamingManager.startClientStreaming(config)
                if (!clientSuccess) {
                    Timber.e("❌ Failed to start audio client")
                    return@launch
                }

                // Register with the audio server
                delay(500) // Small delay to ensure client is ready

                val ktorProtocol = KtorAudioStreamProtocol()
                val registerSuccess = ktorProtocol.registerWithServer(hostIP, audioPort)
                if (!registerSuccess) {
                    Timber.e("❌ Failed to register with audio server")
                    return@launch
                }

                // Set up audio packet reception
                ktorProtocol.setOnAudioPacketReceived { packet, hostId ->
                    Timber.v("🎵 Audio packet received: seq=${packet.sequenceNumber}")
                    audioPlaybackManager.addAudioPacket(packet)
                }

                // Start audio playback
                audioPlaybackManager.startPlayback()

                Timber.d("✅ Audio playback started successfully")

            } catch (e: Exception) {
                Timber.e(e, "❌ Error starting audio playback")
                _uiState.value = _uiState.value.copy(
                    errorMessage = "Failed to start audio: ${e.message}"
                )
            }
        }
    }

    /**
     * Stop audio playback
     */
    fun stopAudioPlayback() {
        viewModelScope.launch {
            try {
                Timber.d("🛑 Stopping audio playback...")
                audioPlaybackManager.stopPlayback()
                audioStreamingManager.stopStreaming()
            } catch (e: Exception) {
                Timber.e(e, "❌ Error stopping audio playback")
            }
        }
    }

    /**
     * Disconnect from current room
     */
    fun disconnect() {
        viewModelScope.launch {
            try {
                Timber.d("🔌 Disconnecting from room...")

                // Stop audio first
                stopAudioPlayback()

                // Then disconnect network
                hotspotManager.disconnect()

                _uiState.value = _uiState.value.copy(
                    connectedRoomName = null,
                    errorMessage = null
                )

            } catch (e: Exception) {
                Timber.e(e, "❌ Error disconnecting")
            }
        }
    }

    /**
     * Clear error message
     */
    fun clearError() {
        _uiState.value = _uiState.value.copy(errorMessage = null)
    }

    /**
     * Handle permissions result
     */
    fun onPermissionsResult(granted: Boolean) {
        _uiState.value = _uiState.value.copy(hasPermissions = granted)
    }

    // === MISSING UI METHODS ===

    /**
     * Start connecting to available rooms
     */
    fun startConnecting() {
        Timber.d("🔍 Starting room discovery...")
        if (!_uiState.value.hasPermissions) {
            Timber.w("⚠️ Missing permissions for room discovery")
            return
        }

        _uiState.value = _uiState.value.copy(isScanning = true, errorMessage = null)
        viewModelScope.launch {
            try {
                val rooms = hotspotManager.scanForRooms()
                _uiState.value = _uiState.value.copy(
                    isScanning = false,
                    availableRooms = rooms
                )
            } catch (e: Exception) {
                Timber.e(e, "❌ Failed to start scanning")
                _uiState.value = _uiState.value.copy(
                    isScanning = false,
                    errorMessage = "Failed to scan for rooms: ${e.message}"
                )
            }
        }
    }

    /**
     * Cancel connection attempt
     */
    fun cancelConnection() {
        Timber.d("🚫 Cancelling connection...")
        viewModelScope.launch {
            hotspotManager.disconnect()
            _uiState.value = _uiState.value.copy(
                isConnecting = false,
                isScanning = false,
                errorMessage = null
            )
        }
    }

    /**
     * Update audio volume
     */
    fun updateVolume(volume: Float) {
        _uiState.value = _uiState.value.copy(volume = volume)
        // For the simplified hotspot implementation, volume control will be added later
        // when we implement proper audio session management
        Timber.d("🔊 Volume updated to: $volume")
    }

    /**
     * Show troubleshooting panel
     */
    fun showTroubleshooting() {
        _uiState.update { it.copy(showTroubleshooting = true) }
    }

    /**
     * Hide troubleshooting panel
     */
    fun hideTroubleshooting() {
        _uiState.update { it.copy(showTroubleshooting = false) }
    }
}
