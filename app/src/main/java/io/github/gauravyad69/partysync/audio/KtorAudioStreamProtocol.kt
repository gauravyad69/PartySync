package io.github.gauravyad69.partysync.audio

import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.BoundDatagramSocket
import io.ktor.network.sockets.Datagram
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.SocketAddress
import io.ktor.network.sockets.aSocket
import io.ktor.utils.io.core.ByteReadPacket
import io.ktor.utils.io.core.readBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Improved audio streaming protocol using Ktor for better network handling
 * Fixes IPv4/IPv6 issues and provides better error handling
 */
class KtorAudioStreamProtocol {
    companion object {
        const val DEFAULT_AUDIO_PORT = 8889
        const val CLEANUP_INTERVAL_MS = 30000L
    }

    // Network components
    private var serverSocket: BoundDatagramSocket? = null
    private var clientSocket: BoundDatagramSocket? = null
    private val selectorManager = SelectorManager()

    // Protocol state
    private val protocolScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val sequenceCounter = AtomicInteger(1)
    private var isRunning = false

    // Client management
    private val clientAddresses = ConcurrentHashMap<String, SocketAddress>()
    private val packetStats = ConcurrentHashMap<String, AudioPacketStats>()

    // State flows
    private val _connectedClients = MutableStateFlow<Set<String>>(emptySet())
    val connectedClients: StateFlow<Set<String>> = _connectedClients

    private val _streamStats = MutableStateFlow(AudioPacketStats())
    val streamStats: StateFlow<AudioPacketStats> = _streamStats

    // Callbacks
    private var onAudioPacketReceived: ((AudioPacket, String) -> Unit)? = null
    private var onClientConnected: ((String) -> Unit)? = null

    /**
     * Start as UDP server for audio streaming
     */
    suspend fun startAsServer(
        port: Int = DEFAULT_AUDIO_PORT,
        bindAddress: String? = null
    ): Result<String> {
        return withContext(Dispatchers.IO) {
            try {
                Timber.d("=== STARTING KTOR SERVER ===")
                Timber.d("Port: $port, Bind address: $bindAddress")

                // Clean up previous server
                cleanup()

                // Create server socket with Ktor - force IPv4 for WiFi Direct compatibility
                val socketAddress = if (bindAddress != null) {
                    InetSocketAddress(bindAddress, port)
                } else {
                    // Force IPv4 binding for better WiFi Direct compatibility
                    InetSocketAddress("0.0.0.0", port)
                }

                Timber.d("Binding to address: $socketAddress")
                serverSocket = aSocket(selectorManager).udp().bind(socketAddress)

                isRunning = true
                Timber.d("Ktor server socket created successfully")
                Timber.d("Server bound to: ${serverSocket?.localAddress}")
                Timber.d("Server socket details: ${socketAddress}")

                // Start server receive loop
                protocolScope.launch {
                    serverReceiveLoop()
                }

                // Start cleanup task
                protocolScope.launch {
                    cleanupTask()
                }

                Result.success(getServerAddress())
            } catch (e: Exception) {
                Timber.e(e, "Failed to start Ktor server")
                cleanup()
                Result.failure(e)
            }
        }
    }

    /**
     * Start as UDP client for receiving audio
     */
    suspend fun startAsClient(): Result<Boolean> {
        return withContext(Dispatchers.IO) {
            try {
                Timber.d("=== STARTING KTOR CLIENT ===")

                // Clean up previous client
                cleanup()

                // Create client socket (bind to receive from any address)
                val socket = aSocket(selectorManager).udp().bind()
                clientSocket = socket

                isRunning = true
                Timber.d("Ktor client socket created successfully: ${socket.localAddress}")

                // Start client receive loop
                protocolScope.launch {
                    clientReceiveLoop()
                }

                Result.success(true)
            } catch (e: Exception) {
                Timber.e(e, "Failed to start Ktor client")
                cleanup()
                Result.failure(e)
            }
        }
    }

    /**
     * Server receive loop using Ktor
     */
    private suspend fun serverReceiveLoop() {
        Timber.d("=== KTOR SERVER RECEIVE LOOP STARTED ===")

        try {
            while (isRunning && serverSocket != null) {
                try {
                    Timber.v("Server waiting for incoming packets...")
                    val datagram = serverSocket!!.incoming.receive()
                    val packet = datagram.packet
                    val address = datagram.address as InetSocketAddress

                    Timber.d("🔵 SERVER RECEIVED PACKET from ${address.hostname}:${address.port} (${packet.remaining} bytes)")

                    val clientKey = "${address.hostname}:${address.port}"

                    // Register new client
                    if (!clientAddresses.containsKey(clientKey)) {
                        clientAddresses[clientKey] = address
                        _connectedClients.value = clientAddresses.keys.toSet()
                        onClientConnected?.invoke(clientKey)
                        Timber.d("🎉 NEW CLIENT REGISTERED via Ktor: $clientKey (Total clients: ${clientAddresses.size})")
                    } else {
                        Timber.v("Packet from known client: $clientKey")
                    }

                    // Parse audio packet
                    val packetBytes = packet.readBytes()
                    val audioPacket = AudioPacket.fromBytes(packetBytes)
                    packet.close()

                    if (audioPacket != null && audioPacket.isValid()) {
                        Timber.d("Valid audio packet from $clientKey, seq: ${audioPacket.sequenceNumber}")
                        onAudioPacketReceived?.invoke(audioPacket, clientKey)

                        // Update stats
                        val stats = packetStats[clientKey] ?: AudioPacketStats()
                        packetStats[clientKey] = stats.copy(
                            totalPacketsReceived = stats.totalPacketsReceived + 1,
                            lastSequenceNumber = audioPacket.sequenceNumber,
                            lastTimestamp = audioPacket.timestamp
                        )
                    } else {
                        Timber.w("Invalid audio packet from $clientKey")
                    }

                } catch (e: Exception) {
                    if (isRunning) {
                        Timber.e(e, "Error in server receive loop")
                    }
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Server receive loop crashed")
        }

        Timber.d("=== KTOR SERVER RECEIVE LOOP ENDED ===")
    }

    /**
     * Client receive loop using Ktor
     */
    private suspend fun clientReceiveLoop() {
        Timber.d("=== KTOR CLIENT RECEIVE LOOP STARTED ===")

        try {
            while (isRunning && clientSocket != null) {
                try {
                    val datagram = clientSocket!!.incoming.receive()
                    val packet = datagram.packet
                    val address = datagram.address as InetSocketAddress

                    Timber.v("Client received packet from ${address.hostname}:${address.port} (${packet.remaining} bytes)")

                    // Parse audio packet
                    val packetBytes = packet.readBytes()
                    val audioPacket = AudioPacket.fromBytes(packetBytes)
                    packet.close()

                    if (audioPacket != null && audioPacket.isValid()) {
                        Timber.d("Valid audio packet received, seq: ${audioPacket.sequenceNumber}")
                        onAudioPacketReceived?.invoke(
                            audioPacket,
                            "${address.hostname}:${address.port}"
                        )

                        _streamStats.value = _streamStats.value.copy(
                            totalPacketsReceived = _streamStats.value.totalPacketsReceived + 1,
                            lastSequenceNumber = audioPacket.sequenceNumber,
                            lastTimestamp = audioPacket.timestamp
                        )
                    } else {
                        Timber.w("Invalid audio packet received from server")
                    }

                } catch (e: Exception) {
                    if (isRunning) {
                        Timber.e(e, "Error in client receive loop")
                    }
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Client receive loop crashed")
        }

        Timber.d("=== KTOR CLIENT RECEIVE LOOP ENDED ===")
    }

    /**
     * Broadcast audio packet to all connected clients (server mode)
     */
    suspend fun broadcastAudioPacket(audioData: ByteArray): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                if (!isRunning || serverSocket == null) {
                    if (sequenceCounter.get() % 100 == 1) {
                        Timber.w("Server not running for broadcast")
                    }
                    return@withContext false
                }

                val audioPacket = AudioPacket(
                    sequenceNumber = sequenceCounter.incrementAndGet(),
                    timestamp = System.currentTimeMillis(),
                    audioData = audioData
                )

                val packetBytes = audioPacket.toBytes()
                Timber.v("🔊 Broadcasting packet seq ${audioPacket.sequenceNumber} to ${clientAddresses.size} clients")
                
                if (clientAddresses.isEmpty()) {
                    if (sequenceCounter.get() % 100 == 1) {
                        Timber.w("⚠️ NO CLIENTS REGISTERED - Broadcasting to empty list")
                    }
                }

                // Send to all registered clients
                clientAddresses.values.forEach { clientAddress ->
                    try {
                        val datagram = Datagram(
                            packet = ByteReadPacket(packetBytes),
                            address = clientAddress
                        )
                        serverSocket!!.send(datagram)
                        Timber.v("Sent packet to client: $clientAddress")
                    } catch (e: Exception) {
                        Timber.e(e, "Failed to send packet to client: $clientAddress")
                    }
                }

                if (clientAddresses.isEmpty() && sequenceCounter.get() % 100 == 1) {
                    Timber.w("No clients registered for broadcast")
                }

                true
            } catch (e: Exception) {
                Timber.e(e, "Failed to broadcast audio packet")
                false
            }
        }
    }

    /**
     * Register with server (client mode)
     */
    suspend fun registerWithServer(
        serverAddress: String,
        serverPort: Int = DEFAULT_AUDIO_PORT
    ): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                if (!isRunning || clientSocket == null) {
                    Timber.w("Client not running for registration")
                    return@withContext false
                }

                Timber.d("🚀 REGISTERING WITH KTOR SERVER: $serverAddress:$serverPort")
                Timber.d("Client socket local address: ${clientSocket?.localAddress}")

                // Create registration packet
                val registrationData = "REGISTER_CLIENT".toByteArray()
                val registrationPacket = AudioPacket(
                    sequenceNumber = sequenceCounter.incrementAndGet(),
                    timestamp = System.currentTimeMillis(),
                    audioData = registrationData
                )

                val datagram = Datagram(
                    packet = ByteReadPacket(registrationPacket.toBytes()),
                    address = InetSocketAddress(serverAddress, serverPort)
                )

                clientSocket!!.send(datagram)
                Timber.d("📤 REGISTRATION PACKET SENT to $serverAddress:$serverPort (seq: ${registrationPacket.sequenceNumber})")

                true
            } catch (e: Exception) {
                Timber.e(e, "Failed to register with Ktor server")
                false
            }
        }
    }

    /**
     * Cleanup task to remove inactive clients
     */
    private suspend fun cleanupTask() {
        while (isRunning) {
            delay(CLEANUP_INTERVAL_MS)

            val currentTime = System.currentTimeMillis()
            val inactiveClients = mutableListOf<String>()

            packetStats.entries.forEach { (clientKey, stats) ->
                if (currentTime - stats.lastTimestamp > 60000) { // 1 minute timeout
                    inactiveClients.add(clientKey)
                }
            }

            inactiveClients.forEach { clientKey ->
                clientAddresses.remove(clientKey)
                packetStats.remove(clientKey)
                Timber.d("Removed inactive client: $clientKey")
            }

            if (inactiveClients.isNotEmpty()) {
                _connectedClients.value = clientAddresses.keys.toSet()
            }
        }
    }

    /**
     * Stop the protocol and cleanup resources
     */
    suspend fun stop() {
        Timber.d("Stopping Ktor audio stream protocol")
        cleanup()
    }

    /**
     * Cleanup all resources
     */
    private suspend fun cleanup() {
        isRunning = false

        try {
            serverSocket?.close()
            clientSocket?.close()
        } catch (e: Exception) {
            Timber.e(e, "Error closing sockets")
        }

        serverSocket = null
        clientSocket = null
        clientAddresses.clear()
        packetStats.clear()
        sequenceCounter.set(1)
        _connectedClients.value = emptySet()
        _streamStats.value = AudioPacketStats()

        Timber.d("Ktor protocol cleanup complete")
    }

    /**
     * Get server address for sharing
     */
    private fun getServerAddress(): String {
        return serverSocket?.localAddress?.let { address ->
            when (address) {
                is InetSocketAddress -> "${address.hostname}:${address.port}"
                else -> "Unknown:$DEFAULT_AUDIO_PORT"
            }
        } ?: "Unknown:$DEFAULT_AUDIO_PORT"
    }

    // Setter methods for callbacks
    fun setOnAudioPacketReceived(callback: (AudioPacket, String) -> Unit) {
        this.onAudioPacketReceived = callback
    }

    fun setOnClientConnected(callback: (String) -> Unit) {
        this.onClientConnected = callback
    }
}
