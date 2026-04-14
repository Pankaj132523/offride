package com.offride

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.offride.ui.screens.ChannelScreen
import com.offride.ui.screens.DiscoverScreen
import com.offride.ui.screens.SplashScreen
import com.offride.ui.theme.OffRideTheme
import com.offride.viewmodel.OffRideViewModel
import com.offride.viewmodel.Screen

class MainActivity : ComponentActivity() {

    private val viewModel: OffRideViewModel by viewModels()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* permissions handled by system dialogs */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestRequiredPermissions()

        setContent {
            OffRideTheme {
                var splashDone by rememberSaveable { mutableStateOf(false) }

                if (!splashDone) {
                    SplashScreen(onFinished = { splashDone = true })
                } else {

                val screen           by viewModel.screen.collectAsStateWithLifecycle()
                val wifiState        by viewModel.wifiState.collectAsStateWithLifecycle()
                val discoverMode     by viewModel.discoverMode.collectAsStateWithLifecycle()
                val isMuted          by viewModel.isMuted.collectAsStateWithLifecycle()
                val availableDevices by viewModel.availableDevices.collectAsStateWithLifecycle()
                val activeDevice     by viewModel.activeDevice.collectAsStateWithLifecycle()

                when (screen) {
                    is Screen.Discover -> {
                        DiscoverScreen(
                            mode = discoverMode,
                            peers = wifiState.peers,
                            onCreateChannel = { viewModel.createChannel() },
                            onFindAndJoin   = { viewModel.startSearching() },
                            onPeerClick     = { peer -> viewModel.connect(peer) },
                            onCancelHosting = { viewModel.cancelHosting() },
                            onBack          = { viewModel.goBackToIdle() }
                        )
                    }
                    is Screen.Channel -> {
                        ChannelScreen(
                            isGroupOwner     = wifiState.isGroupOwner,
                            isMuted          = isMuted,
                            availableDevices = availableDevices,
                            activeDevice     = activeDevice,
                            onToggleMic      = { viewModel.toggleMic() },
                            onSelectDevice   = { viewModel.selectAudioDevice(it) },
                            onLeave          = { viewModel.leaveChannel() }
                        )
                    }
                }
                } // end splashDone else
            }
        }
    }

    private fun requestRequiredPermissions() {
        val permissions = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
        }
        permissionLauncher.launch(permissions.toTypedArray())
    }
}
