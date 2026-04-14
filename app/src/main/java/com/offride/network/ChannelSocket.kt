package com.offride.network

import kotlinx.coroutines.*
import java.net.*
import java.nio.ByteBuffer

private const val GO_IP = "192.168.49.1"
private const val PORT = 50005
private const val MAX_PACKET_SIZE = 2048

private const val TYPE_HELLO: Byte = 0x01
private const val TYPE_AUDIO: Byte = 0x02

/**
 * Unicast UDP socket for the OffRide voice channel.
 *
 * Key fix: explicitly bind to the Wi-Fi Direct interface (192.168.49.x).
 * If the phone is also on a regular WiFi network, Android may route UDP
 * through the wrong interface, causing one-way audio. Binding to the P2P
 * address forces all traffic through the correct interface.
 *
 * DHCP on the peer side can take 1-3 s after the P2P connection forms, so
 * we poll until the 192.168.49.x address appears before opening the socket.
 */
class ChannelSocket(
    private val deviceId: Int,
    private val isGroupOwner: Boolean,
    private val onAudioReceived: (ByteArray, Int) -> Unit,
    private val onPeerJoined: (String, Int) -> Unit,
    private val onPeerLeft: (String) -> Unit
) {
    // @Volatile ensures the IO thread sees socket = null immediately when
    // stop() nulls it out from the main thread after closing the socket.
    @Volatile private var socket: DatagramSocket? = null
    // Both maps are accessed concurrently from listenLoop (IO) and heartbeat (IO).
    // ConcurrentHashMap is thread-safe without explicit locking.
    private val peerIps: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val lastSeen = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private var listenJob: Job? = null
    private var heartbeatJob: Job? = null

    fun start(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            // Wait for Wi-Fi Direct interface to get its IP from DHCP
            val localAddr = waitForP2pAddress()

            // Guard: stop() may have been called while we were polling for the
            // address (e.g. user connected then immediately left). If the scope
            // is no longer active, bail out — otherwise we'd create a socket
            // that is never closed because listenLoop never starts.
            if (!isActive) return@launch

            // Create socket in a local first so we can safely close it if stop()
            // ran concurrently while the DatagramSocket constructor was executing.
            val newSocket = try {
                DatagramSocket(PORT, localAddr)
            } catch (e: Exception) {
                // Fallback: bind to all interfaces
                DatagramSocket(PORT)
            }

            // Second isActive guard: stop() may have closed+nulled socket while we
            // were in the constructor above. Assign and close locally to avoid leaking
            // a socket that stop() will never see.
            if (!isActive) {
                newSocket.close()
                return@launch
            }
            socket = newSocket

            listenJob = launch { listenLoop() }
            heartbeatJob = launch {
                while (isActive) {
                    sendHello()
                    evictStalePeers()
                    delay(2_000)
                }
            }
        }
    }

    /**
     * Polls for a 192.168.49.x address (the Wi-Fi Direct subnet) up to 10 s.
     * Returns the address when found, or the wildcard address as fallback.
     */
    private suspend fun waitForP2pAddress(): InetAddress {
        repeat(20) {
            findP2pAddress()?.let { return it }
            delay(500)
        }
        return InetAddress.getByName("0.0.0.0")
    }

    private fun findP2pAddress(): InetAddress? {
        NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { nic ->
            nic.inetAddresses.toList().forEach { addr ->
                if (addr.hostAddress?.startsWith("192.168.49.") == true) return addr
            }
        }
        return null
    }

    private suspend fun listenLoop() = coroutineScope {
        val buffer = ByteArray(MAX_PACKET_SIZE)
        val packet = DatagramPacket(buffer, buffer.size)
        while (isActive) {
            try {
                socket?.receive(packet) ?: break
                val senderIp = packet.address.hostAddress ?: continue
                handlePacket(packet.data, packet.length, senderIp)
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {}
        }
    }

    private fun handlePacket(raw: ByteArray, length: Int, senderIp: String) {
        if (length < 5) return
        val buf = ByteBuffer.wrap(raw)
        val type = buf.get()
        val senderId = buf.int

        if (senderId == deviceId) return // never process own packets

        when (type) {
            TYPE_HELLO -> {
                lastSeen[senderIp] = System.currentTimeMillis()
                if (peerIps.add(senderIp)) {
                    onPeerJoined(senderIp, senderId)
                }
            }
            TYPE_AUDIO -> {
                val payloadLen = length - 5
                if (payloadLen > 0) {
                    lastSeen[senderIp] = System.currentTimeMillis()
                    // GO relays to every peer except the original sender.
                    // Snapshot peerIps before iterating: evictStalePeers() runs on
                    // the same IO dispatcher and can remove IPs mid-iteration.
                    if (isGroupOwner) {
                        val relay = raw.copyOf(length)
                        peerIps.toList().forEach { ip ->
                            if (ip != senderIp) sendRaw(relay, ip)
                        }
                    }
                    onAudioReceived(raw.copyOfRange(5, 5 + payloadLen), payloadLen)
                }
            }
        }
    }

    /**
     * Remove peers whose last HELLO or audio packet arrived more than 6 s ago
     * (3 missed heartbeat cycles at 2 s each). A rider whose phone dies or
     * rides out of range will stop sending HELLOs, so their IP is evicted here
     * rather than staying in peerIps forever causing wasted sends.
     */
    private fun evictStalePeers() {
        val now = System.currentTimeMillis()
        val stale = lastSeen.entries.filter { now - it.value > 6_000 }.map { it.key }
        stale.forEach { ip ->
            if (peerIps.remove(ip)) {
                lastSeen.remove(ip)
                onPeerLeft(ip)
            }
        }
    }

    private fun sendHello() {
        val buf = ByteBuffer.allocate(5)
        buf.put(TYPE_HELLO)
        buf.putInt(deviceId)
        val data = buf.array()
        if (isGroupOwner) {
            val peers = peerIps.toList()
            if (peers.isEmpty()) return
            peers.forEach { ip -> sendRaw(data, ip) }
        } else {
            sendRaw(data, GO_IP)
        }
    }

    fun sendAudio(pcm: ByteArray, length: Int) {
        val buf = ByteBuffer.allocate(5 + length)
        buf.put(TYPE_AUDIO)
        buf.putInt(deviceId)
        buf.put(pcm, 0, length)
        val data = buf.array()
        if (isGroupOwner) {
            peerIps.toList().forEach { ip -> sendRaw(data, ip) }
        } else {
            sendRaw(data, GO_IP)
        }
    }

    private fun sendRaw(data: ByteArray, ip: String) {
        try {
            socket?.send(DatagramPacket(data, data.size, InetAddress.getByName(ip), PORT))
        } catch (_: Exception) {}
    }

    fun stop() {
        // Close socket FIRST — this throws SocketException inside the blocking
        // receive() call in listenLoop, which unblocks and exits cleanly.
        // Cancelling the job first would leave receive() blocked until timeout.
        socket?.close()
        socket = null
        heartbeatJob?.cancel()
        listenJob?.cancel()
        peerIps.clear()
        lastSeen.clear()
    }

    fun peerCount() = peerIps.size
}
