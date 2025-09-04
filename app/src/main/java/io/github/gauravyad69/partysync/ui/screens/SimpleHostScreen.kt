package io.github.gauravyad69.partysync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.gauravyad69.partysync.audio.AudioStreamingMode
import io.github.gauravyad69.partysync.network.hotspot.HotspotManager
import io.github.gauravyad69.partysync.ui.viewmodels.SimpleHostViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SimpleHostScreen(
    viewModel: SimpleHostViewModel = viewModel(),
    onNavigateToJoin: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsState()
    
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header
        Card {
            Column(
                modifier = Modifier.padding(16.dp)
            ) {
                Text(
                    text = "🔥 Host PartySync Room",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Share audio with friends via WiFi hotspot",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        
        // Room Setup
        if (!uiState.isHosting) {
            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Room Settings",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    
                    OutlinedTextField(
                        value = uiState.roomName,
                        onValueChange = viewModel::updateRoomName,
                        label = { Text("Room Name") },
                        placeholder = { Text("Enter room name...") },
                        leadingIcon = {
                            Icon(Icons.Default.Room, contentDescription = null)
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    
                    Text(
                        text = "Audio Source",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    
                    // Audio Mode Selection
                    AudioModeSelector(
                        selectedMode = uiState.streamingMode,
                        onModeSelected = viewModel::updateStreamingMode,
                        enabled = !uiState.isStreaming
                    )
                    
                    // Debug info for permissions
                    if (!uiState.hasPermissions) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.Lock,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Permissions Required",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Some permissions are missing. Please grant all required permissions in Settings.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                
                                Spacer(modifier = Modifier.height(8.dp))
                                OutlinedButton(
                                    onClick = { viewModel.refreshPermissions() },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Refresh Permissions")
                                }
                            }
                        }
                    }
                    
                    // Hotspot Readiness Status
                    uiState.hotspotReadiness?.let { readiness ->
                        if (!readiness.isReady) {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.Warning,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "Device Setup Needed",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    readiness.issues.forEach { issue ->
                                        Text(
                                            text = "• $issue",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    
                                    if (viewModel.needsUserIntervention()) {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        OutlinedButton(
                                            onClick = { viewModel.refreshHotspotReadiness() },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("Refresh Status")
                                        }
                                    }
                                }
                            }
                        }
                    }
                    
                    // WiFi State Message
                    uiState.wifiStateMessage?.let { message ->
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                    
                    Button(
                        onClick = viewModel::startHosting,
                        enabled = uiState.hasPermissions && 
                                uiState.roomName.isNotBlank() && 
                                !uiState.isPreparingHotspot,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (uiState.isPreparingHotspot) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Preparing...")
                        } else {
                            Icon(Icons.Default.Wifi, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Start Hotspot")
                        }
                    }
                }
            }
        }
        
        // Hosting Status
        if (uiState.isHosting) {
            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Wifi,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Hosting: ${uiState.roomName}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    
                    Text(
                        text = "⚠️ Important: Share this info with others",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    
                    uiState.wifiStateMessage?.let { message ->
                        if (message.contains("Hotspot:")) {
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Others need to manually connect to this WiFi network, then join your room in the app.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    } ?: run {
                        Text("Room: ${uiState.roomName}")
                        Text("IP Address: ${HotspotManager.HOST_IP}")
                        Text("Audio Port: ${HotspotManager.AUDIO_PORT}")
                    }
                    
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!uiState.isStreaming) {
                            Button(
                                onClick = viewModel::startStreaming,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Start Audio")
                            }
                        } else {
                            Button(
                                onClick = viewModel::stopStreaming,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = null)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Stop Audio")
                            }
                        }
                        
                        OutlinedButton(
                            onClick = viewModel::stopHosting,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Stop Host")
                        }
                    }
                }
            }
        }
        
        // Audio Streaming Status
        if (uiState.isStreaming) {
            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.MusicNote,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "🎵 Streaming ${uiState.streamingMode.displayName}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    
                    if (uiState.audioLevel > 0) {
                        LinearProgressIndicator(
                            progress = uiState.audioLevel,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "Audio Level: ${(uiState.audioLevel * 100).toInt()}%",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
        
        // Error Display
                    // Error Message with Help
                    uiState.errorMessage?.let { error ->
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.Error,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Error",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = error,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                
                                // Show disconnect button if error is WiFi-related
                                if (error.contains("disconnect from WiFi", ignoreCase = true) || 
                                    error.contains("WiFi", ignoreCase = true)) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    OutlinedButton(
                                        onClick = { viewModel.disconnectFromWifi() },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.WifiOff, contentDescription = null)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Disconnect from WiFi")
                                    }
                                }
                            }
                        }
                    }

                    // Debug Section (for troubleshooting)
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp)
                        ) {
                            Text(
                                text = "Debug Tools",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = { viewModel.logDiagnosticInfo() },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.BugReport, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Log Diagnostic Info")
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                // Room Name Input
                OutlinedTextField(
                    value = uiState.roomName,
                    onValueChange = viewModel::updateRoomName,
                    label = { Text("Room Name") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Start Hosting Button
                if (!uiState.isHosting) {
                    Button(
                        onClick = viewModel::startHosting,
                        enabled = uiState.hasPermissions && !uiState.isPreparingHotspot,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (uiState.isPreparingHotspot) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Default.Wifi, contentDescription = null)
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (uiState.isPreparingHotspot) "Starting..." else "Start Hotspot")
                    }
                } else {
                    // Stop Hosting Button
                    OutlinedButton(
                        onClick = viewModel::stopHosting,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Stop Hotspot")
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Audio Streaming Section
                if (uiState.isHosting) {
                    Card {
                        Column(
                            modifier = Modifier.padding(16.dp)
                        ) {
                            Text(
                                text = "Audio Streaming",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )

                            Spacer(modifier = Modifier.height(8.dp))

                            // Streaming Mode Selection
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                AudioStreamingMode.values().forEach { mode ->
                                    FilterChip(
                                        onClick = { viewModel.updateStreamingMode(mode) },
                                        label = { Text(mode.displayName) },
                                        selected = uiState.streamingMode == mode,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            // Start/Stop Streaming Button
                            if (!uiState.isStreaming) {
                                Button(
                                    onClick = viewModel::startStreaming,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Start Streaming")
                                }
                            } else {
                                OutlinedButton(
                                    onClick = viewModel::stopStreaming,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.Stop, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Stop Streaming")
                                }

                                // Audio Level Indicator
                                if (uiState.audioLevel > 0) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    LinearProgressIndicator(
                                        progress = { uiState.audioLevel },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Text(
                                        text = "Audio Level: ${(uiState.audioLevel * 100).toInt()}%",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(top = 4.dp)
                                    )
                                }
                            }

                            // Connected Clients
                            if (uiState.connectedClients.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = "Connected: ${uiState.connectedClients.size} client(s)",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                // Navigation
        OutlinedButton(
            onClick = onNavigateToJoin,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.PersonAdd, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Join Room Instead")
        }
    }
}

@Composable
private fun AudioModeSelector(
    selectedMode: AudioStreamingMode,
    onModeSelected: (AudioStreamingMode) -> Unit,
    enabled: Boolean = true
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AudioModeCard(
            mode = AudioStreamingMode.MICROPHONE,
            icon = Icons.Default.Mic,
            title = "Microphone",
            description = "Stream live audio from your microphone",
            isSelected = selectedMode == AudioStreamingMode.MICROPHONE,
            enabled = enabled,
            onClick = { onModeSelected(AudioStreamingMode.MICROPHONE) }
        )
        
        AudioModeCard(
            mode = AudioStreamingMode.SYSTEM_AUDIO,
            icon = Icons.Default.PhoneAndroid,
            title = "System Audio",
            description = "Stream all device audio (Android 10+)",
            isSelected = selectedMode == AudioStreamingMode.SYSTEM_AUDIO,
            enabled = enabled,
            onClick = { onModeSelected(AudioStreamingMode.SYSTEM_AUDIO) }
        )
        
        AudioModeCard(
            mode = AudioStreamingMode.CUSTOM_PLAYER,
            icon = Icons.Default.LibraryMusic,
            title = "Music Player",
            description = "Synchronized music playback",
            isSelected = selectedMode == AudioStreamingMode.CUSTOM_PLAYER,
            enabled = enabled,
            onClick = { onModeSelected(AudioStreamingMode.CUSTOM_PLAYER) }
        )
    }
}

@Composable
private fun AudioModeCard(
    mode: AudioStreamingMode,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    isSelected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        enabled = enabled,
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        border = if (isSelected) {
            CardDefaults.outlinedCardBorder().copy(
                brush = androidx.compose.foundation.BorderStroke(
                    2.dp,
                    MaterialTheme.colorScheme.primary
                ).brush
            )
        } else null
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (isSelected) {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
