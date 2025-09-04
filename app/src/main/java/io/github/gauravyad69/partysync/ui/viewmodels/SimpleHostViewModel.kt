package io.github.gauravyad69.partysync.ui.viewmodels

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.gauravyad69.partysync.audio.AudioStreamingManager
import io.github.gauravyad69.partysync.audio.AudioStreamingMode
import io.github.gauravyad69.partysync.audio.KtorAudioStreamProtocol
import io.github.gauravyad69.partysync.network.hotspot.HotspotConnectionInfo
import io.github.gauravyad69.partysync.network.hotspot.SimpleNetworkManager
import io.github.gauravyad69.partysync.utils.PermissionHandler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import timber.log.Timber

data class SimpleHostUiState(
    val roomName: String = "",
    val isHosting: Boolean = false,
    val isStreaming: Boolean = false,
    val streamingMode: AudioStreamingMode = AudioStreamingMode.MICROPHONE,
    val connectedClients: Set<String> = emptySet(),
    val audioLevel: Float = 0f,
    val hasPermissions: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Simplified Host ViewModel using only hotspot connectivity
 * Much cleaner and more reliable than the complex multi-protocol version
 */
class SimpleHostViewModel(application: Application) : AndroidViewModel(application) {
    
    private val networkManager = SimpleNetworkManager(application)
    private val audioStreamingManager = AudioStreamingManager(application, KtorAudioStreamProtocol())
    private val permissionHandler = PermissionHandler(application)
    
    private val _uiState = MutableStateFlow(SimpleHostUiState())
    val uiState: StateFlow<SimpleHostUiState> = _uiState.asStateFlow()
    
    init {
        checkPermissions()
        observeNetworkState()
        observeAudioState()
    }
    
    private fun checkPermissions() {
        _uiState.value = _uiState.value.copy(
            hasPermissions = permissionHandler.hasAllPermissions()
        )
    }
    
    private fun observeNetworkState() {
        viewModelScope.launch {
            networkManager.isHosting.collectLatest { isHosting ->
                _uiState.value = _uiState.value.copy(isHosting = isHosting)
            }
        }
        
        viewModelScope.launch {
            networkManager.connectedClients.collectLatest { clients ->
                _uiState.value = _uiState.value.copy(connectedClients = clients)
            }
        }
    }
    
    private fun observeAudioState() {
        viewModelScope.launch {
            audioStreamingManager.isStreaming.collectLatest { isStreaming ->
                _uiState.value = _uiState.value.copy(isStreaming = isStreaming)
            }
        }
        
        viewModelScope.launch {
            audioStreamingManager.audioLevel.collectLatest { level ->
                _uiState.value = _uiState.value.copy(audioLevel = level)
            }
        }
    }
    
    /**
     * Update room name
     */
    fun updateRoomName(name: String) {
        _uiState.value = _uiState.value.copy(roomName = name)
    }
    
    /**
     * Update streaming mode
     */
    fun updateStreamingMode(mode: AudioStreamingMode) {
        if (!_uiState.value.isStreaming) {
            _uiState.value = _uiState.value.copy(streamingMode = mode)
        }
    }
    
    /**
     * Start hosting a room
     */
    fun startHosting() {
        if (!_uiState.value.hasPermissions) {
            _uiState.value = _uiState.value.copy(
                errorMessage = "Missing required permissions"
            )
            return
        }
        
        val roomName = _uiState.value.roomName.ifEmpty { "Room_${System.currentTimeMillis()}" }
        
        viewModelScope.launch {
            try {
                Timber.d("🚀 Starting hotspot host for room: $roomName")
                
                val result = networkManager.startHost(roomName)
                if (result.isSuccess) {
                    Timber.d("✅ Host started successfully")
                    _uiState.value = _uiState.value.copy(
                        roomName = roomName,
                        errorMessage = null
                    )
                } else {
                    val error = result.exceptionOrNull()?.message ?: "Failed to start host"
                    Timber.e("❌ Failed to start host: $error")
                    _uiState.value = _uiState.value.copy(errorMessage = error)
                }
                
            } catch (e: Exception) {
                Timber.e(e, "❌ Error starting host")
                _uiState.value = _uiState.value.copy(
                    errorMessage = e.message ?: "Unknown error"
                )
            }
        }
    }
    
    /**
     * Start audio streaming
     */
    fun startStreaming() {
        if (!_uiState.value.isHosting) {
            _uiState.value = _uiState.value.copy(
                errorMessage = "Must be hosting to start streaming"
            )
            return
        }
        
        viewModelScope.launch {
            try {
                Timber.d("🎵 Starting audio streaming...")
                
                val config = io.github.gauravyad69.partysync.audio.AudioStreamingConfig(
                    mode = _uiState.value.streamingMode,
                    connectionType = io.github.gauravyad69.partysync.network.ConnectionType.LocalHotspot,
                    roomName = _uiState.value.roomName.ifEmpty { "PartySync_${System.currentTimeMillis()}" },
                    hostAddress = networkManager.getHostIP()
                )
                
                val success = audioStreamingManager.startHostStreaming(config)
                if (success) {
                    Timber.d("✅ Audio streaming started")
                    _uiState.value = _uiState.value.copy(errorMessage = null)
                } else {
                    Timber.e("❌ Failed to start audio streaming")
                    _uiState.value = _uiState.value.copy(
                        errorMessage = "Failed to start audio streaming"
                    )
                }
                
            } catch (e: Exception) {
                Timber.e(e, "❌ Error starting streaming")
                _uiState.value = _uiState.value.copy(
                    errorMessage = e.message ?: "Streaming error"
                )
            }
        }
    }
    
    /**
     * Stop audio streaming
     */
    fun stopStreaming() {
        viewModelScope.launch {
            try {
                Timber.d("🛑 Stopping audio streaming...")
                audioStreamingManager.stopStreaming()
                _uiState.value = _uiState.value.copy(errorMessage = null)
            } catch (e: Exception) {
                Timber.e(e, "❌ Error stopping streaming")
            }
        }
    }
    
    /**
     * Stop hosting
     */
    fun stopHosting() {
        viewModelScope.launch {
            try {
                Timber.d("🛑 Stopping host...")
                
                // Stop streaming first
                audioStreamingManager.stopStreaming()
                
                // Then stop hosting
                networkManager.disconnect()
                
                _uiState.value = _uiState.value.copy(errorMessage = null)
                
            } catch (e: Exception) {
                Timber.e(e, "❌ Error stopping host")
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
}
