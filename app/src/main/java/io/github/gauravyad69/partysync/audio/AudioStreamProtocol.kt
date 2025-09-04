package io.github.gauravyad69.partysync.audio

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Handles audio streaming over UDP network connections
 * Manages packet transmission, reception, and stream synchronization
 */
class AudioStreamProtocol {
    private val tag = "AudioStreamProtocol"

    init {
        // Prefer IPv6 for UDP sockets to match client socket behavior
        System.setProperty("java.net.preferIPv6Addresses", "true")
    }

    // Network configuration
    companion object {
        const val DEFAULT_AUDIO_PORT = 8889  // Different port to avoid conflict with WiFi Direct
        const val MULTICAST_ADDRESS = "224.0.0.251" // mDNS multicast address
        const val MAX_CLIENTS = 16
        const val PACKET_TIMEOUT_MS = 5000L
        const val CLEANUP_INTERVAL_MS = 10000L
    }

    // Network components
    private var serverSocket: DatagramSocket? = null
    private var multicastSocket: MulticastSocket? = null
    private var isRunning = false
    private var protocolScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // Stream management
    private val sequenceCounter = AtomicInteger(0)
    private val clientAddresses = ConcurrentHashMap<String, InetSocketAddress>()
    private val packetStats = ConcurrentHashMap<String, AudioPacketStats>()

    // State flows
    private val _streamStats = MutableStateFlow(AudioPacketStats())
    val streamStats: StateFlow<AudioPacketStats> = _streamStats

    private val _connectedClients = MutableStateFlow<Set<String>>(emptySet())
    val connectedClients: StateFlow<Set<String>> = _connectedClients

    // Callbacks
    private var onAudioPacketReceived: ((AudioPacket, String) -> Unit)? = null
    private var onClientConnected: ((String) -> Unit)? = null
    private var onClientDisconnected: ((String) -> Unit)? = null

    /**
     * Start as audio stream server (host)
     */
    fun startAsServer(port: Int = DEFAULT_AUDIO_PORT, bindAddress: String? = null): Boolean {
        if (isRunning) {
            Log.w(tag, "Stream protocol already running")
            return true
        }

        // Recreate protocolScope if it was canceled
        if (!protocolScope.isActive) {
            Log.i(tag, "Recreating canceled protocolScope")
            protocolScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        }

        return try {
            // Create UDP server socket (bind to IPv4 for WiFi Direct compatibility)
            val socketAddress = if (bindAddress != null) {
                Log.d(tag, "Binding server socket to specific address: $bindAddress:$port")
                InetSocketAddress(bindAddress, port)
            } else {
                Log.d(tag, "Attempting to bind server socket to IPv4 0.0.0.0:$port for WiFi Direct compatibility")
                try {
                    // Bind to IPv4 for better WiFi Direct compatibility
                    val ipv4Any = java.net.Inet4Address.getByAddress(byteArrayOf(0, 0, 0, 0))
                    InetSocketAddress(ipv4Any, port)
                } catch (e: Exception) {
                    Log.w(tag, "IPv4 binding failed, falling back to IPv6", e)
                    // Fallback to IPv6
                    val ipv6Any = java.net.Inet6Address.getByAddress(ByteArray(16))
                    InetSocketAddress(ipv6Any, port)
                }
            }

            Log.d(tag, "Attempting to create server socket with address: $socketAddress")
            serverSocket = DatagramSocket(socketAddress)
            serverSocket?.soTimeout = 1000 // 1 second timeout for receive

            Log.d(tag, "Server socket created successfully: ${serverSocket?.localSocketAddress}")

            // Create multicast socket for discovery
            try {
                multicastSocket = MulticastSocket(port + 1)
                val group = InetAddress.getByName(MULTICAST_ADDRESS)
                multicastSocket?.joinGroup(group)
                Log.d(tag, "Multicast socket created successfully")
            } catch (e: Exception) {
                Log.w(tag, "Failed to create multicast socket (non-critical)", e)
                // Continue without multicast - it's not critical for basic functionality
            }

            isRunning = true

            // Start server receive loop
            Log.d(tag, "About to start server receive loop...")
            Log.d(tag, "ProtocolScope active: ${protocolScope.isActive}")
            Log.d(tag, "IsRunning flag: $isRunning")

            // Try both coroutine and thread approaches
            val job = protocolScope.launch {
                Log.d(tag, "Server receive loop coroutine started")
                try {
                    serverReceiveLoop()
                } catch (e: Exception) {
                    Log.e(tag, "Server receive loop crashed", e)
                }
                Log.d(tag, "Server receive loop coroutine ended")
            }

            Log.d(tag, "Server receive loop job created: ${job.isActive}")

            // Also try a backup Thread approach in case coroutines are failing
            Thread {
                Log.d(tag, "THREAD: Server receive loop thread started")
                try {
                    val buffer = ByteArray(AudioPacket.MAX_PACKET_SIZE)
                    var attempts = 0
                    while (isRunning && attempts < 3) {
                        attempts++
                        try {
                            Log.d(tag, "THREAD: Attempt $attempts - waiting for packet...")
                            val datagramPacket = DatagramPacket(buffer, buffer.size)
                            serverSocket?.receive(datagramPacket)
                            Log.d(tag, "THREAD: Received packet!")
                            break
                        } catch (e: java.net.SocketTimeoutException) {
                            Log.d(tag, "THREAD: Socket timeout (attempt $attempts)")
                        } catch (e: Exception) {
                            Log.e(tag, "THREAD: Error receiving packet", e)
                        }
                    }
                } catch (e: Exception) {
                    Log.e(tag, "THREAD: Server receive loop crashed", e)
                }
                Log.d(tag, "THREAD: Server receive loop thread ended")
            }.start()

            // Give the coroutine a moment to start
            Thread.sleep(10)
            Log.d(tag, "After sleep - job status: ${job.isActive}, completed: ${job.isCompleted}")

            // Start cleanup task
            protocolScope.launch { cleanupTask() }

            Log.d(tag, "Audio stream server started on port $port")
            true
        } catch (e: Exception) {
            Log.e(tag, "Failed to start audio stream server", e)
            cleanup()
            false
        }
    }

    /**
     * Start as audio stream client (joiner)
     */
    fun startAsClient(): Boolean {
        if (isRunning) {
            Log.w(tag, "Stream protocol already running")
            return true
        }

        // Recreate protocolScope if it was canceled (same fix as server)
        if (!protocolScope.isActive) {
            Log.i(tag, "Recreating canceled protocolScope for client")
            protocolScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        }

        return try {
            // Create client socket (use IPv4 for WiFi Direct compatibility)
            Log.d(tag, "Attempting to create client socket...")
            try {
                // Use IPv4 for better WiFi Direct compatibility
                val ipv4Any = java.net.Inet4Address.getByAddress(byteArrayOf(0, 0, 0, 0))
                serverSocket = DatagramSocket(InetSocketAddress(ipv4Any, 0))
                Log.d(tag, "IPv4 client socket created successfully")
            } catch (e: Exception) {
                Log.w(tag, "IPv4 client socket failed, falling back to IPv6", e)
                // Fallback to IPv6
                val ipv6Any = java.net.Inet6Address.getByAddress(ByteArray(16))
                serverSocket = DatagramSocket(InetSocketAddress(ipv6Any, 0))
                Log.d(tag, "IPv6 client socket created successfully")
            }

            serverSocket?.soTimeout = 1000

            isRunning = true

            // Start client receive loop
            Log.d(tag, "About to start client receive loop...")
            Log.d(tag, "Client protocolScope active: ${protocolScope.isActive}")
            protocolScope.launch { 
                Log.d(tag, "=== CLIENT RECEIVE LOOP COROUTINE STARTING ===")
                clientReceiveLoop() 
            }

            Log.d(tag, "Audio stream client started")
            true
        } catch (e: Exception) {
            Log.e(tag, "Failed to start audio stream client", e)
            cleanup()
            false
        }
    }

    /**
     * Register client with server by sending a connection packet
     */
    fun registerWithServer(serverAddress: InetSocketAddress) {
        Log.d(tag, "Attempting to register with server at $serverAddress")
        Log.d(tag, "Client socket bound to: ${serverSocket?.localSocketAddress}")
        Log.d(tag, "Is client socket bound: ${serverSocket?.isBound}")
        Log.d(tag, "Is client socket closed: ${serverSocket?.isClosed}")

        if (!isRunning || serverSocket == null) {
            Log.w(
                tag,
                "Cannot register - client not running (isRunning=$isRunning, socket=$serverSocket)"
            )
            return
        }

        if (serverAddress.address == null) {
            Log.e(tag, "Cannot register - server address is null")
            return
        }

        try {
            // Send registration packet to both IPv4 and IPv6 to ensure compatibility
            val registrationData = ByteArray(4) // Empty registration packet
            val packet = AudioPacket(
                sequenceNumber = 0, // Special sequence for registration
                timestamp = System.currentTimeMillis(),
                audioData = registrationData
            )

            val packetBytes = packet.toBytes()
            if (packetBytes.isEmpty()) {
                Log.e(tag, "Failed to create registration packet")
                return
            }

            Log.d(tag, "Registration packet created (${packetBytes.size} bytes)")
            
            // Try IPv4 first (direct address)
            try {
                Log.d(tag, "Sending registration via IPv4...")
                val ipv4Address = InetSocketAddress(serverAddress.address, serverAddress.port)
                val ipv4Packet = DatagramPacket(
                    packetBytes,
                    packetBytes.size,
                    ipv4Address.address,
                    ipv4Address.port
                )
                
                Log.d(tag, "IPv4 registration target: ${ipv4Address.address}:${ipv4Address.port}")
                serverSocket?.send(ipv4Packet)
                Log.d(tag, "IPv4 registration packet sent successfully")
            } catch (e: Exception) {
                Log.w(tag, "IPv4 registration failed", e)
            }

            // Also try IPv6-mapped address (as backup)
            if (serverAddress.address is java.net.Inet4Address) {
                try {
                    Log.d(tag, "Sending registration via IPv6-mapped...")
                    val ipv4 = serverAddress.address as java.net.Inet4Address
                    val ipv4Bytes = ipv4.address

                    // Create IPv4-mapped IPv6 address: ::ffff:x.x.x.x
                    val ipv6Bytes = ByteArray(16)
                    ipv6Bytes[10] = 0xFF.toByte()
                    ipv6Bytes[11] = 0xFF.toByte()
                    System.arraycopy(ipv4Bytes, 0, ipv6Bytes, 12, 4)

                    val ipv6Address = java.net.Inet6Address.getByAddress(null, ipv6Bytes, null)
                    val mappedAddress = InetSocketAddress(ipv6Address, serverAddress.port)

                    val ipv6Packet = DatagramPacket(
                        packetBytes,
                        packetBytes.size,
                        mappedAddress.address,
                        mappedAddress.port
                    )

                    Log.d(tag, "IPv6-mapped registration target: ${mappedAddress.address}:${mappedAddress.port}")
                    serverSocket?.send(ipv6Packet)
                    Log.d(tag, "IPv6-mapped registration packet sent successfully")
                } catch (e: Exception) {
                    Log.w(tag, "IPv6-mapped registration failed", e)
                }
            }

            Log.d(tag, "Registration complete - sent via both IPv4 and IPv6")
        } catch (e: Exception) {
            Log.e(tag, "Failed to register with server", e)
        }
    }


    /**
     * Send audio packet to all connected clients (server mode)
     */
    fun broadcastAudioPacket(audioData: ByteArray) {
        if (!isRunning || serverSocket == null) {
            Log.w(tag, "Cannot broadcast - server not running")
            return
        }

        val packet = AudioPacket(
            sequenceNumber = sequenceCounter.incrementAndGet(),
            timestamp = System.currentTimeMillis(),
            audioData = audioData
        )

        val packetBytes = packet.toBytes()
        val clients = clientAddresses.values.toList()

        if (clients.isEmpty()) {
            // Only log occasionally to avoid spam
            if (sequenceCounter.get() % 100 == 1) {
                Log.w(tag, "No clients connected - not broadcasting audio packet")
            }
            return
        }

        Log.v(tag, "Broadcasting audio packet to ${clients.size} clients: ${clients.map { "${it.address.hostAddress}:${it.port}" }}")

        for (clientAddress in clients) {
            try {
                val datagramPacket = DatagramPacket(
                    packetBytes,
                    packetBytes.size,
                    clientAddress.address,
                    clientAddress.port
                )

                serverSocket?.send(datagramPacket)

                // Update stats
                val clientKey = "${clientAddress.address.hostAddress}:${clientAddress.port}"
                val stats = packetStats[clientKey] ?: AudioPacketStats()
                packetStats[clientKey] = stats.copy(totalPacketsSent = stats.totalPacketsSent + 1)

            } catch (e: Exception) {
                Log.e(tag, "Failed to send audio packet to $clientAddress", e)
            }
        }

        // Update global stats
        _streamStats.value = _streamStats.value.copy(
            totalPacketsSent = _streamStats.value.totalPacketsSent + clients.size
        )
    }

    /**
     * Send audio packet to specific server (client mode)
     */
    fun sendAudioPacket(audioData: ByteArray, serverAddress: InetSocketAddress) {
        if (!isRunning || serverSocket == null) {
            Log.w(tag, "Cannot send packet - client not running")
            return
        }

        val packet = AudioPacket(
            sequenceNumber = sequenceCounter.incrementAndGet(),
            timestamp = System.currentTimeMillis(),
            audioData = audioData
        )

        try {
            val packetBytes = packet.toBytes()
            val datagramPacket = DatagramPacket(
                packetBytes,
                packetBytes.size,
                serverAddress.address,
                serverAddress.port
            )

            serverSocket?.send(datagramPacket)

            _streamStats.value = _streamStats.value.copy(
                totalPacketsSent = _streamStats.value.totalPacketsSent + 1
            )

        } catch (e: Exception) {
            Log.e(tag, "Failed to send audio packet to server", e)
        }
    }

    /**
     * Server receive loop - handles incoming packets from clients
     */
    private suspend fun serverReceiveLoop() {
        println("IMMEDIATE: serverReceiveLoop function entered")
        android.util.Log.e("AudioStreamProtocol", "IMMEDIATE: serverReceiveLoop function entered")

        Log.d(tag, "Server receive loop started")
        Log.d(tag, "Server socket bound to: ${serverSocket?.localSocketAddress}")
        Log.d(tag, "Is server socket bound: ${serverSocket?.isBound}")
        Log.d(tag, "Is server socket closed: ${serverSocket?.isClosed}")
        Log.d(tag, "Current thread: ${Thread.currentThread().name}")

        val buffer = ByteArray(AudioPacket.MAX_PACKET_SIZE)

        while (isRunning) {
            try {
                Log.v(tag, "Server waiting for packet...")
                val datagramPacket = DatagramPacket(buffer, buffer.size)
                serverSocket?.receive(datagramPacket)
                Log.v(tag, "Server received a packet!")

                val clientAddress = datagramPacket.socketAddress as InetSocketAddress
                val clientKey = "${clientAddress.address.hostAddress}:${clientAddress.port}"

                Log.d(tag, "Received packet from $clientKey (${datagramPacket.length} bytes)")

                // Register new client
                if (!clientAddresses.containsKey(clientKey)) {
                    clientAddresses[clientKey] = clientAddress
                    _connectedClients.value = clientAddresses.keys.toSet()
                    onClientConnected?.invoke(clientKey)
                    Log.d(tag, "New client connected: $clientKey")
                    Log.d(tag, "Client address details: ${clientAddress.address}, port: ${clientAddress.port}")
                    Log.d(tag, "Total connected clients: ${clientAddresses.size}")
                } else {
                    Log.v(tag, "Packet from known client: $clientKey")
                }

                // Parse audio packet
                val packetData = buffer.copyOf(datagramPacket.length)
                val audioPacket = AudioPacket.fromBytes(packetData)

                if (audioPacket != null && audioPacket.isValid()) {
                    Log.d(
                        tag,
                        "Valid audio packet from $clientKey, seq: ${audioPacket.sequenceNumber}"
                    )
                    Log.d(tag, "Invoking onAudioPacketReceived callback for client packet")
                    onAudioPacketReceived?.invoke(audioPacket, clientKey)

                    // Update client stats
                    val stats = packetStats[clientKey] ?: AudioPacketStats()
                    packetStats[clientKey] = stats.copy(
                        totalPacketsReceived = stats.totalPacketsReceived + 1,
                        lastSequenceNumber = audioPacket.sequenceNumber,
                        lastTimestamp = audioPacket.timestamp
                    )
                } else {
                    Log.w(tag, "Received invalid audio packet from $clientKey")
                }

            } catch (e: SocketTimeoutException) {
                // Normal timeout, continue loop
            } catch (e: Exception) {
                if (isRunning) {
                    Log.e(tag, "Error in server receive loop", e)
                }
            }
        }
    }

    /**
     * Client receive loop - handles incoming packets from server
     */
    private suspend fun clientReceiveLoop() {
        Log.d(tag, "=== CLIENT RECEIVE LOOP STARTED ===")
        Log.d(tag, "Client socket bound to: ${serverSocket?.localSocketAddress}")
        Log.d(tag, "Is client socket bound: ${serverSocket?.isBound}")
        Log.d(tag, "Is client socket closed: ${serverSocket?.isClosed}")
        Log.d(tag, "Current thread: ${Thread.currentThread().name}")

        val buffer = ByteArray(AudioPacket.MAX_PACKET_SIZE)

        while (isRunning) {
            try {
                Log.v(tag, "Client waiting for packet from server...")
                val datagramPacket = DatagramPacket(buffer, buffer.size)
                serverSocket?.receive(datagramPacket)
                Log.v(tag, "Client received a packet from server!")

                val serverAddress = datagramPacket.socketAddress as InetSocketAddress
                val serverKey = "${serverAddress.address.hostAddress}:${serverAddress.port}"

                Log.d(
                    tag,
                    "Client received packet from $serverKey (${datagramPacket.length} bytes)"
                )

                val packetData = buffer.copyOf(datagramPacket.length)
                val audioPacket = AudioPacket.fromBytes(packetData)

                if (audioPacket != null && audioPacket.isValid()) {
                    Log.d(
                        tag,
                        "Client received valid audio packet, seq: ${audioPacket.sequenceNumber}"
                    )
                    Log.d(tag, "Invoking onAudioPacketReceived callback for server packet")
                    onAudioPacketReceived?.invoke(audioPacket, serverKey)

                    _streamStats.value = _streamStats.value.copy(
                        totalPacketsReceived = _streamStats.value.totalPacketsReceived + 1,
                        lastSequenceNumber = audioPacket.sequenceNumber,
                        lastTimestamp = audioPacket.timestamp
                    )
                } else {
                    Log.w(tag, "Received invalid audio packet from server")
                }

            } catch (e: SocketTimeoutException) {
                // Normal timeout, continue loop
            } catch (e: Exception) {
                if (isRunning) {
                    Log.e(tag, "Error in client receive loop", e)
                }
            }
        }
    }

    /**
     * Cleanup disconnected clients
     */
    private suspend fun cleanupTask() {
        while (isRunning) {
            delay(CLEANUP_INTERVAL_MS)

            val currentTime = System.currentTimeMillis()
            val disconnectedClients = mutableListOf<String>()

            for ((clientKey, stats) in packetStats) {
                if (currentTime - stats.lastTimestamp > PACKET_TIMEOUT_MS) {
                    disconnectedClients.add(clientKey)
                }
            }

            // Remove disconnected clients
            for (clientKey in disconnectedClients) {
                clientAddresses.remove(clientKey)
                packetStats.remove(clientKey)
                onClientDisconnected?.invoke(clientKey)
                Log.d(tag, "Client disconnected due to timeout: $clientKey")
            }

            if (disconnectedClients.isNotEmpty()) {
                _connectedClients.value = clientAddresses.keys.toSet()
            }
        }
    }

    /**
     * Set callback for received audio packets
     */
    fun setOnAudioPacketReceived(callback: (AudioPacket, String) -> Unit) {
        Log.d(tag, "Setting onAudioPacketReceived callback")
        onAudioPacketReceived = callback
    }

    /**
     * Set callback for client connection events
     */
    fun setOnClientConnected(callback: (String) -> Unit) {
        onClientConnected = callback
    }

    /**
     * Set callback for client disconnection events
     */
    fun setOnClientDisconnected(callback: (String) -> Unit) {
        onClientDisconnected = callback
    }

    /**
     * Get current network statistics
     */
    fun getNetworkStats(): Map<String, AudioPacketStats> {
        return packetStats.toMap()
    }

    /**
     * Check if the audio stream server is currently running
     */
    fun isServerRunning(): Boolean {
        return isRunning && serverSocket != null && !serverSocket!!.isClosed
    }

    /**
     * Stop the audio stream protocol
     */
    fun stop() {
        Log.d(tag, "Stopping audio stream protocol")
        isRunning = false
        cleanup()
    }

    /**
     * Clean up resources
     */
    private fun cleanup() {
        try {
            serverSocket?.close()
            multicastSocket?.close()
        } catch (e: Exception) {
            Log.e(tag, "Error cleaning up sockets", e)
        }

        serverSocket = null
        multicastSocket = null
        clientAddresses.clear()
        packetStats.clear()
        
        // Only cancel scope if it's active to avoid exceptions
        if (protocolScope.isActive) {
            Log.d(tag, "Canceling active protocolScope during cleanup")
            protocolScope.cancel()
        }

        _connectedClients.value = emptySet()
        _streamStats.value = AudioPacketStats()
    }
}
