package io.github.gauravyad69.partysync.ui.viewmodels

import android.app.Application
import android.os.Build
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

/**
 * UI state for simple host screen
 */
data class SimpleHostUiState(
    val isHosting: Boolean = false,
    val isStreaming: Boolean = false,
    val roomName: String = "",
    val streamingMode: AudioStreamingMode = AudioStreamingMode.MICROPHONE,
    val connectedClients: Set<String> = emptySet(),
    val audioLevel: Float = 0f,
    val hasPermissions: Boolean = false,
    val errorMessage: String? = null,
    val wifiStateMessage: String? = null,
    val isPreparingHotspot: Boolean = false,
    val hotspotReadiness: io.github.gauravyad69.partysync.network.hotspot.HotspotReadinessResult? = null
)

/**
 * Simplified Host ViewModel using only hotspot connectivity
 * Much cleaner and more reliable than the complex multi-protocol version
 */
class SimpleHostViewModel(application: Application) : AndroidViewModel(application) {
    
    private val hotspotManager = io.github.gauravyad69.partysync.network.hotspot.HotspotManager(application)
    private val audioStreamingManager = AudioStreamingManager(application, KtorAudioStreamProtocol())
    private val permissionHandler = PermissionHandler(application)
    
    private val _uiState = MutableStateFlow(SimpleHostUiState())
    val uiState: StateFlow<SimpleHostUiState> = _uiState.asStateFlow()
    
    init {
        checkPermissions()
        observeHotspotState()
        observeAudioState()
        checkHotspotReadiness()
    }
    
    private fun checkPermissions() {
        val hasBasicPermissions = permissionHandler.hasAllPermissions()
        val missingPermissions = permissionHandler.getMissingPermissions()
        val specialPermissions = permissionHandler.getHotspotSpecialPermissions()
        
        _uiState.value = _uiState.value.copy(
            hasPermissions = hasBasicPermissions // Allow starting even without WRITE_SETTINGS for testing
        )
        
        Timber.d("🔒 Permission check:")
        Timber.d("  - Basic permissions: $hasBasicPermissions")
        Timber.d("  - Missing permissions: $missingPermissions")
        Timber.d("  - Special permissions needed: $specialPermissions")
        Timber.d("  - Button enabled: $hasBasicPermissions")
    }
    
    private fun checkHotspotReadiness() {
        val readiness = hotspotManager.checkHotspotReadiness()
        _uiState.value = _uiState.value.copy(
            hotspotReadiness = readiness
        )
    }
    
    private fun observeHotspotState() {
        viewModelScope.launch {
            hotspotManager.isHosting.collectLatest { isHosting ->
                _uiState.value = _uiState.value.copy(isHosting = isHosting)
            }
        }
        
        viewModelScope.launch {
            hotspotManager.connectedClients.collectLatest { clients ->
                _uiState.value = _uiState.value.copy(connectedClients = clients)
            }
        }
        
        viewModelScope.launch {
            hotspotManager.wifiStateMessage.collectLatest { message ->
                _uiState.value = _uiState.value.copy(wifiStateMessage = message)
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
        val missingPermissions = permissionHandler.getMissingPermissions()
        if (missingPermissions.isNotEmpty()) {
            _uiState.value = _uiState.value.copy(
                errorMessage = "Missing permissions: ${missingPermissions.joinToString(", ")}"
            )
            return
        }
        
        val roomName = _uiState.value.roomName.ifEmpty { "Room_${System.currentTimeMillis()}" }
        
        viewModelScope.launch {
            try {
                _uiState.value = _uiState.value.copy(
                    isPreparingHotspot = true,
                    errorMessage = null
                )
                
                Timber.d("🚀 Starting hotspot host for room: $roomName")
                
                // Check hotspot readiness first
                val readiness = hotspotManager.checkHotspotReadiness()
                if (!readiness.isReady) {
                    val issues = readiness.issues.joinToString(", ")
                    _uiState.value = _uiState.value.copy(
                        errorMessage = "Device not ready: $issues"
                    )
                    return@launch
                }
                
                val result = hotspotManager.startHosting(roomName)
                if (result.isSuccess) {
                    Timber.d("✅ Host started successfully")
                    _uiState.value = _uiState.value.copy(
                        roomName = roomName,
                        errorMessage = null
                    )
                } else {
                    val error = result.exceptionOrNull()?.message ?: "Failed to start host"
                    Timber.e("❌ Failed to start host: $error")
                    
                    // Provide specific guidance for common hotspot failures
                    val userFriendlyError = when {
                        error.contains("ERROR_TETHERING_DISALLOWED") -> {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                "Hotspot not allowed. Check device settings, location services, or carrier restrictions."
                            } else {
                                "Cannot start hotspot. Try disconnecting from WiFi first (older device)."
                            }
                        }
                        error.contains("ERROR_INCOMPATIBLE_MODE") -> 
                            "WiFi is in an incompatible mode. Try turning WiFi off and on again."
                        error.contains("ERROR_NO_CHANNEL") -> 
                            "No WiFi channel available. Try again in a moment."
                        else -> error
                    }
                    
                    _uiState.value = _uiState.value.copy(errorMessage = userFriendlyError)
                }
                
            } catch (e: Exception) {
                Timber.e(e, "❌ Error starting host")
                _uiState.value = _uiState.value.copy(
                    errorMessage = e.message ?: "Unknown error"
                )
            } finally {
                _uiState.value = _uiState.value.copy(isPreparingHotspot = false)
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
                    hostAddress = hotspotManager.getConnectionInfo().hostIP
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
                Timber.d("🛑 Stopping hosting...")
                
                // Stop streaming first
                if (_uiState.value.isStreaming) {
                    stopStreaming()
                }
                
                // Then stop hosting
                hotspotManager.disconnect()
                
                _uiState.value = _uiState.value.copy(
                    roomName = "",
                    errorMessage = null
                )
                
            } catch (e: Exception) {
                Timber.e(e, "❌ Error stopping hosting")
                _uiState.value = _uiState.value.copy(
                    errorMessage = e.message ?: "Error stopping host"
                )
            }
        }
    }
    
    /**
     * Refresh hotspot readiness check
     */
    fun refreshHotspotReadiness() {
        checkHotspotReadiness()
    }
    
    /**
     * Help users disconnect from WiFi to enable hotspot
     */
    fun disconnectFromWifi() {
        viewModelScope.launch {
            try {
                _uiState.value = _uiState.value.copy(
                    wifiStateMessage = "Resetting WiFi state..."
                )
                
                val result = hotspotManager.prepareForHosting()
                if (result.isSuccess) {
                    _uiState.value = _uiState.value.copy(
                        wifiStateMessage = "WiFi reset complete - ready to start hotspot",
                        errorMessage = null
                    )
                    // Refresh readiness after resetting
                    checkHotspotReadiness()
                } else {
                    _uiState.value = _uiState.value.copy(
                        errorMessage = "Failed to reset WiFi: ${result.exceptionOrNull()?.message}"
                    )
                }
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    errorMessage = "Error disconnecting: ${e.message}"
                )
            }
        }
    }
    
    /**
     * Request write settings permission if needed
     */
    fun requestWriteSettingsPermission(activity: android.app.Activity) {
        permissionHandler.requestWriteSettingsPermission(activity)
    }
    
    /**
     * Get hotspot readiness issues for UI display
     */
    fun getHotspotIssues(): List<String> {
        return _uiState.value.hotspotReadiness?.issues ?: emptyList()
    }
    
    /**
     * Check if device needs user intervention
     */
    fun needsUserIntervention(): Boolean {
        return hotspotManager.needsUserIntervention()
    }
    
    /**
     * Refresh permissions and readiness checks
     */
    fun refreshPermissions() {
        checkPermissions()
        checkHotspotReadiness()
    }

    /**
     * Get diagnostic information for troubleshooting
     */
    fun getDiagnosticInfo(): String {
        return hotspotManager.getDiagnosticInfo()
    }

    /**
     * Log diagnostic info for debugging
     */
    fun logDiagnosticInfo() {
        val diagnosticInfo = getDiagnosticInfo()
        Timber.d(diagnosticInfo)
        _uiState.value = _uiState.value.copy(
            wifiStateMessage = "Diagnostic info logged - check app logs"
        )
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
