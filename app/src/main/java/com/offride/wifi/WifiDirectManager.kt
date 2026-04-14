package com.offride.wifi

import android.content.Context
import android.content.IntentFilter
import android.os.Build
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import kotlinx.coroutines.flow.*

// DNS-SD service type used to identify OffRide channels.
// Only phones running OffRide will advertise / discover this type,
// so random Wi-Fi Direct devices (TVs, laptops, headphones) never appear.
private const val OFFRIDE_SERVICE_TYPE = "_offride._tcp"

data class WifiDirectState(
    val isEnabled: Boolean = false,
    val peers: List<WifiP2pDevice> = emptyList(),
    val isConnected: Boolean = false,
    val isGroupOwner: Boolean = false,
    val groupOwnerAddress: String? = null,
    val connectionInfo: WifiP2pInfo? = null
)

/**
 * Thin wrapper around [WifiP2pManager] that exposes state as a [StateFlow].
 *
 * **Peer discovery** uses Wi-Fi Direct DNS-SD rather than the raw peer list:
 *   - Hosts call [startAdvertising] to register an `_offride._tcp` service.
 *   - Seekers call [discoverOffRideServices] to find only OffRide hosts.
 *
 * This ensures only OffRide channels appear in the "Find & Join" list,
 * not every Wi-Fi Direct device in range.
 *
 * Call [register] in onResume and [unregister] in onPause (or equivalent
 * in the ViewModel lifecycle).
 */
class WifiDirectManager(private val context: Context) {

    private val p2pManager =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager

    // initialize() can return null if the system service isn't ready.
    // Fail fast here rather than getting a cryptic NPE on first use.
    private val p2pChannel = p2pManager.initialize(context, context.mainLooper, null)
        ?: throw IllegalStateException("Wi-Fi Direct is not available on this device")

    private val _state = MutableStateFlow(WifiDirectState())
    val state: StateFlow<WifiDirectState> = _state.asStateFlow()

    // When true, the DNS-SD callback owns the peers list. The PEERS_CHANGED
    // broadcast is suppressed so unfiltered devices don't overwrite it.
    @Volatile private var isServiceDiscovering = false

    private var localService: WifiP2pDnsSdServiceInfo? = null
    private var serviceRequest: WifiP2pDnsSdServiceRequest? = null

    private val receiver = WifiDirectReceiver(
        manager = p2pManager,
        channel = p2pChannel,
        onWifiEnabled = { enabled ->
            _state.update { it.copy(isEnabled = enabled) }
        },
        onPeersChanged = { peers ->
            // Ignore the raw peer broadcast during service discovery — peers
            // are populated exclusively by the DNS-SD callback so only OffRide
            // hosts appear in the list.
            if (!isServiceDiscovering) {
                _state.update { it.copy(peers = peers) }
            }
        },
        onConnectionChanged = { info ->
            if (info != null && info.groupFormed) {
                _state.update {
                    it.copy(
                        isConnected = true,
                        isGroupOwner = info.isGroupOwner,
                        groupOwnerAddress = info.groupOwnerAddress?.hostAddress,
                        connectionInfo = info
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        isConnected = false,
                        isGroupOwner = false,
                        groupOwnerAddress = null,
                        connectionInfo = null
                    )
                }
            }
        }
    )

    private val intentFilter = IntentFilter().apply {
        addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
    }

    fun register() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, intentFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, intentFilter)
        }
    }

    fun unregister() {
        try {
            context.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            // Receiver was never registered (e.g. ViewModel cleared before
            // register() was called). Safe to ignore.
        }
    }

    /**
     * Advertise this device as an OffRide channel host via DNS-SD.
     *
     * Only devices that call [discoverOffRideServices] will see this
     * advertisement — all other Wi-Fi Direct devices are excluded.
     * Call this after [createGroup].
     */
    fun startAdvertising() {
        // Remove any previous registration before adding a new one.
        // If called twice (e.g. GO reconnects and recreates the group), the old
        // entry would linger and the system would see two identical services.
        localService?.let { p2pManager.removeLocalService(p2pChannel, it, noopListener) }
        val record = mapOf("app" to "offride")
        val svc = WifiP2pDnsSdServiceInfo.newInstance("OffRide", OFFRIDE_SERVICE_TYPE, record)
        localService = svc
        p2pManager.addLocalService(p2pChannel, svc, noopListener)
    }

    /**
     * Remove the OffRide service advertisement.
     * Call when the channel is cancelled or the session ends.
     */
    fun stopAdvertising() {
        val svc = localService ?: return
        p2pManager.removeLocalService(p2pChannel, svc, noopListener)
        localService = null
    }

    /**
     * Discover only OffRide channels nearby using DNS-SD.
     *
     * Only phones running OffRide with an active channel are added to
     * [WifiDirectState.peers]. All other Wi-Fi Direct devices are ignored.
     *
     * Call this on a timer (every few seconds) to catch new hosts that
     * appear after the scan starts.
     */
    fun discoverOffRideServices() {
        isServiceDiscovering = true

        // DNS-SD listener: fires whenever a device advertising _offride._tcp is found.
        p2pManager.setDnsSdResponseListeners(
            p2pChannel,
            { _, registrationType, srcDevice ->
                if (registrationType.contains(OFFRIDE_SERVICE_TYPE)) {
                    _state.update { current ->
                        // Deduplicate by device address
                        if (current.peers.any { it.deviceAddress == srcDevice.deviceAddress }) {
                            current
                        } else {
                            current.copy(peers = current.peers + srcDevice)
                        }
                    }
                }
            },
            { _, _, _ -> } // TXT record callback — not needed
        )

        // Remove any previous service request before registering a new one
        serviceRequest?.let { p2pManager.removeServiceRequest(p2pChannel, it, noopListener) }

        val req = WifiP2pDnsSdServiceRequest.newInstance(OFFRIDE_SERVICE_TYPE)
        serviceRequest = req
        p2pManager.addServiceRequest(p2pChannel, req, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                p2pManager.discoverServices(p2pChannel, noopListener)
            }
            override fun onFailure(reason: Int) {}
        })
    }

    /** Stop service discovery and clear the discovered peer list. */
    fun stopDiscovery() {
        isServiceDiscovering = false
        val req = serviceRequest ?: return
        p2pManager.removeServiceRequest(p2pChannel, req, noopListener)
        serviceRequest = null
        _state.update { it.copy(peers = emptyList()) }
    }

    /** Clear the peer list (call before starting a fresh search). */
    fun clearPeers() {
        _state.update { it.copy(peers = emptyList()) }
    }

    /**
     * Connect to a discovered peer.
     * Android will show a system dialog on the other device asking to accept.
     */
    fun connect(device: WifiP2pDevice) {
        val config = WifiP2pConfig().apply {
            deviceAddress = device.deviceAddress
            wps.setup = WpsInfo.PBC
        }
        p2pManager.connect(p2pChannel, config, noopListener)
    }

    /**
     * Explicitly create a Wi-Fi Direct group with this device as Group Owner.
     * Other devices discover this device via [discoverOffRideServices] and call [connect].
     */
    fun createGroup() {
        p2pManager.createGroup(p2pChannel, noopListener)
    }

    /** Leave and dissolve the current group. */
    fun disconnect() {
        p2pManager.removeGroup(p2pChannel, noopListener)
    }

    // Reusable no-op listener — avoids allocating a new anonymous object for every call.
    private val noopListener = object : WifiP2pManager.ActionListener {
        override fun onSuccess() {}
        override fun onFailure(reason: Int) {}
    }
}
