package io.github.gauravyad69.partysync.audio

import android.content.Context
import android.media.projection.MediaProjection
import android.os.Build
import timber.log.Timber
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine

/**
 * Unified manager that coordinates between different audio streaming modes:
 * - Microphone: Live audio from microphone
 * - System Audio: Stream device's audio output
 * - Custom Player: Synchronized music playback
 */
class AudioStreamingManager(
    private val context: Context,
    private val externalKtorStreamProtocol: KtorAudioStreamProtocol? = null,
    private val externalAudioStreamProtocol: AudioStreamProtocol? = null // Legacy fallback
) {
    
    // Mode-specific managers
    private val microphoneManager = MicrophoneAudioManager()
    private val systemAudioManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        SystemAudioManager()
    } else null
    private val customPlayerManager = CustomPlayerManager(context)
    
    // Network streaming - prefer Ktor, fallback to legacy
    private val ktorStreamProtocol = externalKtorStreamProtocol ?: KtorAudioStreamProtocol()
    private val audioStreamProtocol = externalAudioStreamProtocol ?: AudioStreamProtocol()
    
    // Flag to determine which protocol to use
    private var useKtorProtocol = true
    
    // State management
    private val _currentMode = MutableStateFlow(AudioStreamingMode.MICROPHONE)
    val currentMode: StateFlow<AudioStreamingMode> = _currentMode
    
    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming
    
    private val _streamingConfig = MutableStateFlow<AudioStreamingConfig?>(null)
    val streamingConfig: StateFlow<AudioStreamingConfig?> = _streamingConfig
    
    private val _connectedClients = MutableStateFlow<Set<String>>(emptySet())
    val connectedClients: StateFlow<Set<String>> = _connectedClients
    
    // Combined audio level from active mode
    val audioLevel = combine(
        microphoneManager.audioLevel,
        systemAudioManager?.audioLevel ?: MutableStateFlow(0f),
        _currentMode
    ) { micLevel: Float, sysLevel: Float, mode: AudioStreamingMode ->
        when (mode) {
            AudioStreamingMode.MICROPHONE -> micLevel
            AudioStreamingMode.SYSTEM_AUDIO -> sysLevel
            AudioStreamingMode.CUSTOM_PLAYER -> 0f // Custom player doesn't have audio level
        }
    }
    
    // Combined playback state
    val playbackState = customPlayerManager.getPlaybackState()
    
    init {
        setupNetworkCallbacks()
    }
    
    /**
     * Set streaming mode
     */
    fun setStreamingMode(mode: AudioStreamingMode) {
        if (_isStreaming.value) {
            Timber.w("Cannot change mode while streaming")
            return
        }
        
        _currentMode.value = mode
        Timber.d("Changed streaming mode to: ${mode.displayName}")
    }
    
    /**
     * Start streaming as host
     */
    suspend fun startHostStreaming(config: AudioStreamingConfig, mediaProjection: MediaProjection? = null): Boolean {
        if (_isStreaming.value) {
            Timber.w("Already streaming")
            return true
        }
        
        _streamingConfig.value = config
        _currentMode.value = config.mode
        
        return when (config.mode) {
            AudioStreamingMode.MICROPHONE -> startMicrophoneStreaming()
            AudioStreamingMode.SYSTEM_AUDIO -> startSystemAudioStreaming(mediaProjection)
            AudioStreamingMode.CUSTOM_PLAYER -> startCustomPlayerStreaming()
        }
    }
    
    /**
     * Start streaming as client (receive-only)
     */
    suspend fun startClientStreaming(config: AudioStreamingConfig): Boolean {
        if (_isStreaming.value) {
            Timber.w("Already streaming")
            return true
        }
        
        _streamingConfig.value = config
        _currentMode.value = config.mode
        
        return when (config.mode) {
            AudioStreamingMode.MICROPHONE,
            AudioStreamingMode.SYSTEM_AUDIO -> {
                // Start as audio stream client (receive audio packets)
                startAudioStreamClient()
            }
            AudioStreamingMode.CUSTOM_PLAYER -> {
                // Start as sync client (receive play/pause commands)
                startCustomPlayerClient()
            }
        }
    }
    
    /**
     * Check if currently streaming
     */
    fun isStreamingActive(): Boolean {
        return _isStreaming.value
    }
    
    /**
     * Stop all streaming
     */
    suspend fun stopStreaming() {
        Timber.d("Stopping streaming")
        
        // Stop all managers
        microphoneManager.stopCapture()
        systemAudioManager?.stopCapture()
        
        // Stop both protocols
        if (useKtorProtocol) {
            ktorStreamProtocol.stop()
        } else {
            audioStreamProtocol.stop()
        }
        
        _isStreaming.value = false
        _connectedClients.value = emptySet()
        _streamingConfig.value = null
        
        Timber.d("Streaming stopped")
    }
    
    // Private streaming methods
    
    private suspend fun startMicrophoneStreaming(): Boolean {
        Timber.d("Starting microphone streaming")
        
        if (!microphoneManager.isMicrophoneAvailable()) {
            Timber.e("Microphone not available")
            return false
        }
        
        if (!microphoneManager.initialize()) {
            Timber.e("Failed to initialize microphone")
            return false
        }
        
        val serverResult = if (useKtorProtocol) {
            ktorStreamProtocol.startAsServer(bindAddress = _streamingConfig.value?.hostAddress)
        } else {
            Result.success(audioStreamProtocol.startAsServer(bindAddress = _streamingConfig.value?.hostAddress))
        }
        
        if (!serverResult.isSuccess) {
            Timber.e("Failed to start audio stream server")
            return false
        }
        
        microphoneManager.startCapture { audioData ->
            Timber.v("Microphone captured ${audioData.size} bytes")
            
            // Use coroutine for async broadcast
            CoroutineScope(Dispatchers.IO).launch {
                if (useKtorProtocol) {
                    ktorStreamProtocol.broadcastAudioPacket(audioData)
                } else {
                    audioStreamProtocol.broadcastAudioPacket(audioData)
                }
            }
        }
        
        _isStreaming.value = true
        return true
    }
    
    private suspend fun startSystemAudioStreaming(mediaProjection: MediaProjection?): Boolean {
        Timber.d("Starting system audio streaming")
        
        if (systemAudioManager == null) {
            Timber.e("System audio not supported on this device")
            return false
        }
        
        if (mediaProjection == null) {
            Timber.e("MediaProjection required for system audio")
            return false
        }
        
        if (!systemAudioManager.initialize(mediaProjection)) {
            Timber.e("Failed to initialize system audio")
            return false
        }
        
        val serverResult = if (useKtorProtocol) {
            ktorStreamProtocol.startAsServer(bindAddress = _streamingConfig.value?.hostAddress)
        } else {
            Result.success(audioStreamProtocol.startAsServer(bindAddress = _streamingConfig.value?.hostAddress))
        }
        
        if (!serverResult.isSuccess) {
            Timber.e("Failed to start audio stream server")
            return false
        }
        
        systemAudioManager.startCapture { audioData ->
            Timber.v("System audio captured ${audioData.size} bytes")
            
            CoroutineScope(Dispatchers.IO).launch {
                if (useKtorProtocol) {
                    ktorStreamProtocol.broadcastAudioPacket(audioData)
                } else {
                    audioStreamProtocol.broadcastAudioPacket(audioData)
                }
            }
        }
        
        _isStreaming.value = true
        return true
    }
    
    private suspend fun startCustomPlayerStreaming(): Boolean {
        Timber.d("Starting custom player streaming")
        setupCustomPlayerNetworkCallbacks()
        _isStreaming.value = true
        return true
    }
    
    private suspend fun startAudioStreamClient(): Boolean {
        Timber.d("Starting audio stream client")
        
        val clientResult = if (useKtorProtocol) {
            ktorStreamProtocol.startAsClient()
        } else {
            Result.success(audioStreamProtocol.startAsClient())
        }
        
        if (!clientResult.isSuccess) {
            Timber.e("Failed to start audio stream client")
            return false
        }
        
        _isStreaming.value = true
        return true
    }
    
    private suspend fun startCustomPlayerClient(): Boolean {
        Timber.d("Starting custom player client")
        _isStreaming.value = true
        return true
    }
    
    private fun setupNetworkCallbacks() {
        if (useKtorProtocol) {
            // Ktor protocol callbacks
            ktorStreamProtocol.setOnClientConnected { clientId ->
                val current = _connectedClients.value.toMutableSet()
                current.add(clientId)
                _connectedClients.value = current
                Timber.d("Client connected via Ktor: $clientId")
            }
            
            ktorStreamProtocol.setOnAudioPacketReceived { audioPacket, sourceId ->
                Timber.v("Audio packet received from $sourceId via Ktor")
                // Handle audio packet (play it)
            }
        } else {
            // Legacy audio stream protocol callbacks
            audioStreamProtocol.setOnClientConnected { clientId ->
                val current = _connectedClients.value.toMutableSet()
                current.add(clientId)
                _connectedClients.value = current
                Timber.d("Client connected: $clientId")
            }
            
            audioStreamProtocol.setOnClientDisconnected { clientId ->
                val current = _connectedClients.value.toMutableSet()
                current.remove(clientId)
                _connectedClients.value = current
                Timber.d("Client disconnected: $clientId")
            }
        }
    }
    
    private fun setupCustomPlayerNetworkCallbacks() {
        // Custom player sync callbacks would go here
        Timber.d("Custom player network callbacks setup")
    }
    
    /**
     * Release resources
     */
    fun release() {
        microphoneManager.release()
        systemAudioManager?.release()
        customPlayerManager.release()
        
        // Stop protocols
        runBlocking {
            if (useKtorProtocol) {
                ktorStreamProtocol.stop()
            } else {
                audioStreamProtocol.stop()
            }
        }
    }
    
    // Music control methods for custom player
    fun playMusic() {
        customPlayerManager.play()
    }
    
    fun pauseMusic() {
        customPlayerManager.pause()
    }
    
    fun seekTo(position: Long) {
        customPlayerManager.seekTo(position)
    }
}
