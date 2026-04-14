package com.offride.audio

import android.app.*
import android.content.Intent
import android.media.AudioManager
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.offride.MainActivity
import com.offride.network.ChannelSocket
import kotlinx.coroutines.*

private const val NOTIFICATION_ID = 1
private const val CHANNEL_ID = "offride_audio"

/**
 * Foreground service that keeps the mic and voice channel alive when the
 * screen turns off or the user switches apps.
 *
 * Audio routing is delegated entirely to [AudioDeviceManager], which:
 *   - Enumerates available communication devices
 *   - Auto-switches when headphones / BT intercom connect mid-ride
 *   - Handles the modern [AudioManager.setCommunicationDevice] API (Android 12+)
 *     and the legacy speakerphone / Bluetooth SCO toggles (Android 9–11)
 */
class AudioService : Service() {

    companion object {
        const val ACTION_START       = "com.offride.START_AUDIO"
        const val ACTION_STOP        = "com.offride.STOP_AUDIO"
        const val ACTION_SET_MUTED   = "com.offride.SET_MUTED"

        const val EXTRA_DEVICE_ID      = "device_id"
        const val EXTRA_IS_GROUP_OWNER = "is_group_owner"
        const val EXTRA_MUTED          = "muted"

        // Set to true when the user taps "Leave" from the notification.
        // The ViewModel reads this in the disconnect handler to suppress
        // auto-reconnect — notification leave is intentional, not a drop.
        @Volatile var pendingLeave = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var audioManager: AudioManager? = null
    private var socket: ChannelSocket? = null
    private var capturer: AudioCapturer? = null
    private var player: AudioPlayer? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // Signal the ViewModel that this is an intentional leave so it
                // doesn't trigger auto-reconnect when the P2P group dissolves.
                pendingLeave = true
                // Tear down the P2P group immediately. This fires
                // WIFI_P2P_CONNECTION_CHANGED_ACTION on this device, which causes
                // the ViewModel to navigate to Discover screen (not Channel screen
                // with dead audio). Without this, the group stays "connected" until
                // the GO evicts the peer ~6 s later.
                val p2p = getSystemService(WIFI_P2P_SERVICE) as? WifiP2pManager
                val ch  = p2p?.initialize(this, mainLooper, null)
                if (p2p != null && ch != null) {
                    p2p.removeGroup(ch, object : WifiP2pManager.ActionListener {
                        override fun onSuccess()         { ch.close() }
                        override fun onFailure(r: Int)   { ch.close() }
                    })
                }
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_MUTED -> {
                if (capturer == null) {
                    // Service was accidentally restarted just by this command
                    // (the real audio session isn't running). Stop immediately
                    // to avoid a zombie service with no audio context.
                    stopSelf()
                    return START_NOT_STICKY
                }
                capturer?.setMuted(intent.getBooleanExtra(EXTRA_MUTED, false))
                return START_STICKY
            }
            else -> {
                // Guard: if audio is already running, ignore duplicate starts.
                // Without this, a second onStartCommand leaks AudioRecord/AudioTrack
                // instances and causes two coroutines to fight over port 50005.
                if (capturer != null) return START_STICKY

                val deviceId     = intent?.getIntExtra(EXTRA_DEVICE_ID, 0) ?: 0
                val isGroupOwner = intent?.getBooleanExtra(EXTRA_IS_GROUP_OWNER, false) ?: false
                startForeground(NOTIFICATION_ID, buildNotification())
                setupAudio()
                startAudio(deviceId, isGroupOwner)
            }
        }
        return START_STICKY
    }

    /**
     * Initialise AudioManager, set communication mode, and hand off to
     * AudioDeviceManager which handles all device enumeration and routing
     * (including auto-switching when the user plugs in headphones mid-ride).
     */
    private fun setupAudio() {
        audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager
        audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
        audioManager?.let { AudioDeviceManager.attach(it) }
    }

    private fun teardownAudio() {
        AudioDeviceManager.detach() // resets routing, unregisters device callback
        audioManager?.mode = AudioManager.MODE_NORMAL
        audioManager = null
    }

    private fun startAudio(deviceId: Int, isGroupOwner: Boolean) {
        player = AudioPlayer().also { it.start(scope) }

        socket = ChannelSocket(
            deviceId        = deviceId,
            isGroupOwner    = isGroupOwner,
            onAudioReceived = { data, len -> player?.queueAudio(data, len) },
            onPeerJoined    = { _, _ -> },
            onPeerLeft      = { _ -> }
        ).also { it.start(scope) }

        capturer = AudioCapturer(
            onAudioReady = { data, len -> socket?.sendAudio(data, len) }
        ).also { it.start(scope) }
    }

    override fun onDestroy() {
        capturer?.stop()
        socket?.stop()
        player?.stop()
        teardownAudio()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, AudioService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("OffRide — Channel active")
            .setContentText("Tap to open  |  Channel is live")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openApp)
            .addAction(android.R.drawable.ic_delete, "Leave", stop)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "OffRide Channel",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Shows while a voice channel is active" }
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }
}
