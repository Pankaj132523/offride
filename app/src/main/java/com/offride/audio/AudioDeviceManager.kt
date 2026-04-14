package com.offride.audio

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private val RELEVANT_TYPES = setOf(
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_USB_HEADSET,
)

/** Human-readable label for a device, shown in the picker. */
fun AudioDeviceInfo.displayName(): String = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE  -> "Phone"
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER   -> "Speaker"
    AudioDeviceInfo.TYPE_WIRED_HEADSET     -> "Wired Headset"
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES  -> "Headphones"
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO     ->
        productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth"
    AudioDeviceInfo.TYPE_BLE_HEADSET       ->
        productName?.toString()?.takeIf { it.isNotBlank() } ?: "BLE Headset"
    AudioDeviceInfo.TYPE_USB_HEADSET       -> "USB Headset"
    else ->
        productName?.toString()?.takeIf { it.isNotBlank() } ?: "Audio Device"
}

/**
 * Singleton that tracks available audio devices and handles routing while
 * the AudioService is alive.
 *
 * [attach] is called when AudioService starts; [detach] when it stops.
 * Both operations are idempotent and safe to call multiple times.
 *
 * Automatically switches to the best device when a new one is connected
 * (e.g. rider plugs in headphones mid-ride). The priority is:
 *   BT headset > BLE headset > wired headset > headphones > earpiece > speaker
 *
 * On Android 12+ the modern [AudioManager.setCommunicationDevice] API is used.
 * On Android 9–11 the legacy speakerphone / Bluetooth SCO toggles are used.
 */
object AudioDeviceManager {

    private val _devices = MutableStateFlow<List<AudioDeviceInfo>>(emptyList())
    val devices: StateFlow<List<AudioDeviceInfo>> = _devices.asStateFlow()

    private val _activeDevice = MutableStateFlow<AudioDeviceInfo?>(null)
    val activeDevice: StateFlow<AudioDeviceInfo?> = _activeDevice.asStateFlow()

    // @Volatile: AudioDeviceCallback fires on the main thread Handler;
    // selectDevice() may be called from the UI thread. Both read/write this
    // field, so visibility must be guaranteed across threads.
    @Volatile private var audioManager: AudioManager? = null

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            refresh()
            // Auto-switch to the best newly connected device
            // (e.g. headphones plugged in while channel is live)
            val best = added.filter { it.type in RELEVANT_TYPES }
                .maxByOrNull { devicePriority(it.type) }
            if (best != null && devicePriority(best.type) > devicePriority(
                    _activeDevice.value?.type ?: -1)) {
                selectDevice(best)
            }
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            refresh()
            // If the active device was unplugged, fall back automatically
            val removedIds = removed.map { it.id }.toSet()
            if (_activeDevice.value?.id in removedIds) autoSelect()
        }
    }

    fun attach(am: AudioManager) {
        // Idempotency guard: if already attached (e.g. duplicate service start),
        // skip re-registration — registering the same callback twice causes each
        // device event to be delivered twice.
        if (audioManager != null) return
        audioManager = am
        am.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))

        // On Android 9–11 (API < 31), BT headsets do not appear in getDevices()
        // until SCO is already active — a chicken-and-egg problem. Proactively
        // start SCO here so the device appears in the list when refresh() runs.
        // On Android 12+ setCommunicationDevice() handles BT routing instead.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION")
            if (am.isBluetoothScoAvailableOffCall) {
                @Suppress("DEPRECATION")
                am.isBluetoothScoOn = true
                am.startBluetoothSco()
            }
        }

        refresh()
        autoSelect()
    }

    fun detach() {
        audioManager?.unregisterAudioDeviceCallback(callback)
        @Suppress("DEPRECATION")
        audioManager?.stopBluetoothSco()
        @Suppress("DEPRECATION")
        audioManager?.isBluetoothScoOn = false
        @Suppress("DEPRECATION")
        audioManager?.isSpeakerphoneOn = false
        audioManager = null
        _devices.value = emptyList()
        _activeDevice.value = null
    }

    /** Route audio to [device]. Called from UI when the user taps a device. */
    fun selectDevice(device: AudioDeviceInfo) {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.setCommunicationDevice(device)
            // Read back actual routing so _activeDevice always reflects reality
            _activeDevice.value = am.communicationDevice
        } else {
            routeLegacy(am, device)
            _activeDevice.value = device
        }
    }

    // ── private helpers ──────────────────────────────────────────────────────

    private fun refresh() {
        val am = audioManager ?: return
        _devices.value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.availableCommunicationDevices
        } else {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .filter { it.type in RELEVANT_TYPES }
        }
    }

    private fun autoSelect() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.clearCommunicationDevice()
            _activeDevice.value = am.communicationDevice
        } else {
            val best = _devices.value
                .maxByOrNull { devicePriority(it.type) }
            if (best != null) {
                routeLegacy(am, best)
                _activeDevice.value = best
            }
        }
    }

    /** Higher number = preferred when auto-selecting. */
    private fun devicePriority(type: Int): Int = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO    -> 6
        AudioDeviceInfo.TYPE_BLE_HEADSET      -> 5
        AudioDeviceInfo.TYPE_WIRED_HEADSET    -> 4
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> 3
        AudioDeviceInfo.TYPE_USB_HEADSET      -> 4
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> 2
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER  -> 1
        else                                  -> 0
    }

    @Suppress("DEPRECATION")
    private fun routeLegacy(am: AudioManager, device: AudioDeviceInfo) {
        when (device.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET -> {
                am.isSpeakerphoneOn = false
                am.isBluetoothScoOn = true
                am.startBluetoothSco()
            }
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> {
                am.stopBluetoothSco()
                am.isBluetoothScoOn = false
                am.isSpeakerphoneOn = true
            }
            else -> { // earpiece, wired headset, USB headset
                am.stopBluetoothSco()
                am.isBluetoothScoOn = false
                am.isSpeakerphoneOn = false
            }
        }
    }
}
