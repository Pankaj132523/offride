package com.offride.viewmodel

import android.app.Application
import android.content.Intent
import android.media.AudioDeviceInfo
import android.net.wifi.p2p.WifiP2pDevice
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.offride.audio.AudioDeviceManager
import com.offride.audio.AudioService
import com.offride.wifi.WifiDirectManager
import com.offride.wifi.WifiDirectState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

sealed class Screen {
    object Discover : Screen()
    object Channel : Screen()
}

enum class DiscoverMode {
    IDLE,           // just opened the app — show two buttons
    HOSTING,        // created a group, waiting for riders to join
    SEARCHING,      // manually scanning for channels to join
    RECONNECTING    // lost connection mid-ride — auto-scanning to rejoin
}

class OffRideViewModel(app: Application) : AndroidViewModel(app) {

    val wifiState: StateFlow<WifiDirectState> get() = wifiManager.state

    private val _screen = MutableStateFlow<Screen>(Screen.Discover)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    private val _discoverMode = MutableStateFlow(DiscoverMode.IDLE)
    val discoverMode: StateFlow<DiscoverMode> = _discoverMode.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    // Device list and active device come directly from AudioDeviceManager —
    // it updates these whenever devices connect/disconnect mid-ride.
    val availableDevices: StateFlow<List<AudioDeviceInfo>> = AudioDeviceManager.devices
    val activeDevice: StateFlow<AudioDeviceInfo?> = AudioDeviceManager.activeDevice

    private val wifiManager = WifiDirectManager(app)
    private var searchJob: Job? = null

    // True when the user explicitly tapped "Leave Channel", "Cancel Hosting",
    // or "Give Up" — suppresses auto-reconnect on the next disconnect event.
    private var intentionalLeave = false

    // Remembers whether this device was the Group Owner in the last session,
    // so we know how to reconnect (recreate group vs. scan and join).
    private var wasGroupOwner = false

    private val deviceId: Int =
        Settings.Secure.getString(app.contentResolver, Settings.Secure.ANDROID_ID).hashCode()

    init {
        // Reset the notification-leave flag so a stale value from a previous
        // ViewModel instance never suppresses auto-reconnect in this session.
        AudioService.pendingLeave = false

        wifiManager.register()

        // ── Connection state watcher ────────────────────────────────────────
        viewModelScope.launch {
            wifiState.collect { state ->
                if (state.isConnected && _screen.value !is Screen.Channel) {
                    // Connection established (first join OR successful auto-reconnect).
                    searchJob?.cancel()
                    wifiManager.stopDiscovery()
                    intentionalLeave = false
                    // Save the GO role NOW while state still reflects it.
                    // The disconnect handler resets isGroupOwner to false in the
                    // same state update, so we can't read it there.
                    wasGroupOwner = state.isGroupOwner
                    _discoverMode.value = DiscoverMode.IDLE
                    startAudioService(state.isGroupOwner)
                    _screen.value = Screen.Channel

                } else if (!state.isConnected && _screen.value is Screen.Channel) {
                    // Lost connection while in a channel.
                    // NOTE: state.isGroupOwner is already false here — use wasGroupOwner.
                    wifiManager.stopAdvertising()
                    stopAudioService()
                    _isMuted.value = false
                    _screen.value = Screen.Discover

                    // intentionalLeave: set by leaveChannel/cancelHosting/goBackToIdle.
                    // AudioService.pendingLeave: set when user taps "Leave" in the
                    //   notification — bypasses the ViewModel, so we read the flag here.
                    val wasIntentional = intentionalLeave || AudioService.pendingLeave
                    intentionalLeave = false
                    AudioService.pendingLeave = false   // consume — never carry over

                    if (wasIntentional) {
                        // User tapped "Leave" — stay on the normal Discover screen.
                        _discoverMode.value = DiscoverMode.IDLE
                    } else {
                        // Unexpected drop (out of range, phone restart, etc.) —
                        // attempt to auto-reconnect without user interaction.
                        startAutoReconnect()
                    }
                }
            }
        }

        // ── Auto-connect watcher (peer side of reconnect) ───────────────────
        // Fires whenever DNS-SD finds a new OffRide host while reconnecting.
        // Immediately connects without user interaction — persistent Wi-Fi Direct
        // groups skip the acceptance dialog for previously paired devices.
        viewModelScope.launch {
            wifiState
                .map { it.peers }
                .distinctUntilChanged()
                .collect { peers ->
                    if (_discoverMode.value == DiscoverMode.RECONNECTING
                        && !wasGroupOwner
                        && peers.isNotEmpty()
                    ) {
                        wifiManager.connect(peers.first())
                    }
                }
        }
    }

    // ── Channel lifecycle ───────────────────────────────────────────────────

    /**
     * Create a group — this device becomes the Group Owner (host).
     * Also registers a DNS-SD _offride._tcp service so only OffRide seekers
     * find this device (not random Wi-Fi Direct devices).
     */
    fun createChannel() {
        wifiManager.disconnect()
        intentionalLeave = false
        _discoverMode.value = DiscoverMode.HOSTING
        viewModelScope.launch {
            delay(500)
            if (_discoverMode.value == DiscoverMode.HOSTING) {
                wifiManager.createGroup()
                wifiManager.startAdvertising()
            }
        }
    }

    /**
     * Scan for nearby OffRide channels using DNS-SD service discovery.
     * Only phones running OffRide with an active channel appear in the list.
     */
    fun startSearching() {
        searchJob?.cancel()
        intentionalLeave = false
        _discoverMode.value = DiscoverMode.SEARCHING
        wifiManager.clearPeers()
        wifiManager.discoverOffRideServices()
        searchJob = viewModelScope.launch {
            // Retry periodically — service discovery can miss hosts on first pass.
            repeat(6) {
                delay(5_000)
                if (_discoverMode.value == DiscoverMode.SEARCHING) {
                    wifiManager.discoverOffRideServices()
                }
            }
        }
    }

    fun connect(device: WifiP2pDevice) = wifiManager.connect(device)

    fun cancelHosting() {
        intentionalLeave = true
        wifiManager.stopAdvertising()
        wifiManager.disconnect()
        _discoverMode.value = DiscoverMode.IDLE
    }

    fun goBackToIdle() {
        intentionalLeave = true
        searchJob?.cancel()
        wifiManager.stopDiscovery()
        _discoverMode.value = DiscoverMode.IDLE
    }

    fun leaveChannel() {
        intentionalLeave = true
        wifiManager.stopAdvertising()
        stopAudioService()
        _isMuted.value = false
        _discoverMode.value = DiscoverMode.IDLE
        _screen.value = Screen.Discover
        viewModelScope.launch {
            delay(300)
            wifiManager.disconnect()
        }
    }

    // ── Auto-reconnect ──────────────────────────────────────────────────────

    /**
     * Called when the connection drops without the user asking to leave.
     *
     * Group Owner: recreates the channel group and re-advertises so peers
     *   can find and rejoin automatically. Shown as HOSTING on screen.
     *
     * Peer: starts DNS-SD discovery and immediately connects to the first
     *   OffRide host found (no dialog because Wi-Fi Direct persistent groups
     *   skip the acceptance prompt for previously paired devices).
     *   Shown as RECONNECTING on screen. Gives up after ~60 seconds.
     */
    private fun startAutoReconnect() {
        searchJob?.cancel()
        wifiManager.clearPeers()

        if (wasGroupOwner) {
            // ── Group Owner path ────────────────────────────────────────────
            // Re-create the group so peers can find us again.
            // The existing peer phones are in RECONNECTING mode scanning for
            // _offride._tcp — they will auto-connect as soon as we advertise.
            _discoverMode.value = DiscoverMode.HOSTING
            viewModelScope.launch {
                delay(1_000) // brief pause for the previous group to dissolve
                if (_discoverMode.value == DiscoverMode.HOSTING) {
                    wifiManager.createGroup()
                    wifiManager.startAdvertising()
                }
            }
        } else {
            // ── Peer path ───────────────────────────────────────────────────
            // Scan for the OffRide channel and auto-connect when found.
            // The auto-connect watcher in init() fires when peers.first() appears.
            _discoverMode.value = DiscoverMode.RECONNECTING
            wifiManager.discoverOffRideServices()
            searchJob = viewModelScope.launch {
                // Retry every 5 s for up to 60 s total (12 passes).
                repeat(12) {
                    delay(5_000)
                    if (_discoverMode.value == DiscoverMode.RECONNECTING) {
                        wifiManager.discoverOffRideServices()
                    }
                }
                // Timed out — give up and return to the normal Discover screen.
                if (_discoverMode.value == DiscoverMode.RECONNECTING) {
                    wifiManager.stopDiscovery()
                    _discoverMode.value = DiscoverMode.IDLE
                }
            }
        }
    }

    // ── Audio ───────────────────────────────────────────────────────────────

    fun toggleMic() {
        val newMuted = !_isMuted.value
        _isMuted.value = newMuted
        getApplication<Application>().startService(
            Intent(getApplication(), AudioService::class.java).apply {
                action = AudioService.ACTION_SET_MUTED
                putExtra(AudioService.EXTRA_MUTED, newMuted)
            }
        )
    }

    /**
     * Route audio to [device]. AudioDeviceManager handles the actual routing;
     * no intent needed since it runs in the same process.
     */
    fun selectAudioDevice(device: AudioDeviceInfo) {
        AudioDeviceManager.selectDevice(device)
    }

    // ── Private helpers ─────────────────────────────────────────────────────

    private fun startAudioService(isGroupOwner: Boolean) {
        getApplication<Application>().startForegroundService(
            Intent(getApplication(), AudioService::class.java).apply {
                action = AudioService.ACTION_START
                putExtra(AudioService.EXTRA_DEVICE_ID, deviceId)
                putExtra(AudioService.EXTRA_IS_GROUP_OWNER, isGroupOwner)
            }
        )
    }

    private fun stopAudioService() {
        getApplication<Application>().stopService(
            Intent(getApplication(), AudioService::class.java)
        )
    }

    override fun onCleared() {
        super.onCleared()
        searchJob?.cancel()
        // Stop any in-progress Wi-Fi Direct operations so the OS stack is
        // left clean. If the ViewModel is cleared while SEARCHING or HOSTING,
        // leaving the service request / advertisement registered would cause
        // stale DNS-SD entries visible to other devices until next launch.
        wifiManager.stopDiscovery()
        wifiManager.stopAdvertising()
        wifiManager.unregister()
    }
}
