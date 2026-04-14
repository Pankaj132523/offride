package com.offride.ui.screens

import android.media.AudioDeviceInfo
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offride.audio.displayName
import com.offride.ui.theme.Green
import com.offride.ui.theme.OnSurfaceVariant
import com.offride.ui.theme.SurfaceVariant

@Composable
fun ChannelScreen(
    isGroupOwner: Boolean,
    isMuted: Boolean,
    availableDevices: List<AudioDeviceInfo>,
    activeDevice: AudioDeviceInfo?,
    onToggleMic: () -> Unit,
    onSelectDevice: (AudioDeviceInfo) -> Unit,
    onLeave: () -> Unit
) {
    var showDevicePicker by remember { mutableStateOf(false) }

    if (showDevicePicker) {
        AudioDevicePickerDialog(
            devices = availableDevices,
            activeDevice = activeDevice,
            onSelect = { device ->
                onSelectDevice(device)
                showDevicePicker = false
            },
            onDismiss = { showDevicePicker = false }
        )
    }

    // Pulse stops when muted — clear visual that mic is off
    val pulseScale by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 1f,
        targetValue = if (isMuted) 1f else 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // Live badge
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Green.copy(alpha = 0.15f))
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Green)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "LIVE",
                color = Green,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                letterSpacing = 2.sp
            )
        }

        Spacer(Modifier.height(40.dp))

        // Pulsing mic circle — dims and stops pulsing when muted
        Box(
            modifier = Modifier
                .size(160.dp)
                .scale(pulseScale)
                .clip(CircleShape)
                .background(
                    if (isMuted) SurfaceVariant
                    else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                )
                .border(
                    2.dp,
                    if (isMuted) OnSurfaceVariant.copy(alpha = 0.3f)
                    else MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                    CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(100.dp)
                    .clip(CircleShape)
                    .background(
                        if (isMuted) OnSurfaceVariant.copy(alpha = 0.4f)
                        else MaterialTheme.colorScheme.primary
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isMuted) "MUTED" else "MIC",
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = if (isMuted) 13.sp else 18.sp
                )
            }
        }

        Spacer(Modifier.height(40.dp))

        Text(
            text = "Channel Active",
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.onSurface
        )

        Spacer(Modifier.height(12.dp))

        Text(
            text = if (isGroupOwner) "You are the host of this channel"
                   else "Connected to channel",
            style = MaterialTheme.typography.bodyLarge,
            color = OnSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(8.dp))

        Text(
            text = if (isMuted) "Microphone is off — tap MIC to unmute."
                   else "Speak normally — everyone hears you.",
            style = MaterialTheme.typography.bodyLarge,
            color = if (isMuted) MaterialTheme.colorScheme.error.copy(alpha = 0.8f)
                    else OnSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(36.dp))

        // ── Controls ─────────────────────────────────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Mic mute/unmute
            OutlinedButton(
                onClick = onToggleMic,
                modifier = Modifier
                    .weight(1f)
                    .height(72.dp),
                shape = RoundedCornerShape(14.dp),
                colors = if (isMuted) {
                    ButtonDefaults.outlinedButtonColors(
                        containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                        contentColor = MaterialTheme.colorScheme.error
                    )
                } else {
                    ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.primary
                    )
                }
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("MIC", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        text = if (isMuted) "MUTED" else "LIVE",
                        fontSize = 11.sp
                    )
                }
            }

            // Audio device selector
            OutlinedButton(
                onClick = { showDevicePicker = true },
                modifier = Modifier
                    .weight(1f)
                    .height(72.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.primary
                )
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("AUDIO", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        text = activeDevice?.displayName() ?: "DEFAULT",
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))

        // Leave — large, red, easy to tap with gloves
        Button(
            onClick = onLeave,
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error
            )
        ) {
            Text(text = "Leave Channel", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }

        Spacer(Modifier.height(16.dp))

        Text(
            text = "Channel stays active if you lock your phone",
            style = MaterialTheme.typography.labelLarge,
            color = OnSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

// ── Device picker dialog ──────────────────────────────────────────────────────

@Composable
private fun AudioDevicePickerDialog(
    devices: List<AudioDeviceInfo>,
    activeDevice: AudioDeviceInfo?,
    onSelect: (AudioDeviceInfo) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Select Audio Device",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            if (devices.isEmpty()) {
                Text(
                    text = "No devices available.\nConnect headphones or a Bluetooth intercom.",
                    color = OnSurfaceVariant
                )
            } else {
                Column {
                    devices.forEach { device ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSelect(device) }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = activeDevice?.id == device.id,
                                onClick = { onSelect(device) }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = device.displayName(),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (activeDevice?.id == device.id)
                                    FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        }
    )
}
