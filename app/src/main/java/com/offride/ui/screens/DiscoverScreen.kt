package com.offride.ui.screens

import android.net.wifi.p2p.WifiP2pDevice
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offride.ui.theme.Green
import com.offride.ui.theme.OnSurfaceVariant
import com.offride.ui.theme.SurfaceVariant
import com.offride.viewmodel.DiscoverMode

@Composable
fun DiscoverScreen(
    mode: DiscoverMode,
    peers: List<WifiP2pDevice>,
    onCreateChannel: () -> Unit,
    onFindAndJoin: () -> Unit,
    onPeerClick: (WifiP2pDevice) -> Unit,
    onCancelHosting: () -> Unit,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(64.dp))

        Text(
            text = "OffRide",
            fontSize = 40.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = "Offline voice for riders",
            style = MaterialTheme.typography.bodyLarge,
            color = OnSurfaceVariant,
            modifier = Modifier.padding(bottom = 48.dp)
        )

        when (mode) {
            DiscoverMode.IDLE -> IdleContent(
                onCreateChannel = onCreateChannel,
                onFindAndJoin = onFindAndJoin
            )
            DiscoverMode.HOSTING -> HostingContent(
                onCancel = onCancelHosting
            )
            DiscoverMode.SEARCHING -> SearchingContent(
                peers = peers,
                onPeerClick = onPeerClick,
                onBack = onBack
            )
            DiscoverMode.RECONNECTING -> ReconnectingContent(
                onGiveUp = onBack   // reuses goBackToIdle() — cancels the reconnect
            )
        }
    }
}

// ── IDLE: two big buttons ────────────────────────────────────────────────────

@Composable
private fun IdleContent(
    onCreateChannel: () -> Unit,
    onFindAndJoin: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Primary action
        Button(
            onClick = onCreateChannel,
            modifier = Modifier
                .fillMaxWidth()
                .height(80.dp),
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Create Channel", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("Start a ride — others join you", fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f))
            }
        }

        // Secondary action
        OutlinedButton(
            onClick = onFindAndJoin,
            modifier = Modifier
                .fillMaxWidth()
                .height(80.dp),
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Find & Join", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("Join someone else's channel", fontSize = 12.sp,
                    color = OnSurfaceVariant)
            }
        }

        Spacer(Modifier.height(32.dp))

        Text(
            text = "Make sure Wi-Fi is ON on all phones.\nNo internet needed.",
            style = MaterialTheme.typography.bodyLarge,
            color = OnSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

// ── HOSTING: waiting for riders to join ─────────────────────────────────────

@Composable
private fun HostingContent(onCancel: () -> Unit) {
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            tween(900, easing = FastOutSlowInEasing),
            RepeatMode.Reverse
        ),
        label = "scale"
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth()
    ) {
        // Pulsing circle
        Box(
            modifier = Modifier
                .size(140.dp)
                .scale(pulse)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(90.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center
            ) {
                Text("HOST", color = MaterialTheme.colorScheme.onPrimary,
                    fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        }

        Spacer(Modifier.height(32.dp))

        Text(
            text = "Channel Created",
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )

        Spacer(Modifier.height(12.dp))

        Text(
            text = "Tell other riders to open OffRide\nand tap \"Find & Join\"",
            style = MaterialTheme.typography.bodyLarge,
            color = OnSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(8.dp))

        Text(
            text = "They will see your device name in the list.\nTap their name to accept.",
            style = MaterialTheme.typography.bodyLarge,
            color = OnSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(48.dp))

        OutlinedButton(
            onClick = onCancel,
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error
            )
        ) {
            Text("Cancel Channel", fontSize = 16.sp)
        }
    }
}

// ── SEARCHING: discovery list ────────────────────────────────────────────────

@Composable
private fun SearchingContent(
    peers: List<WifiP2pDevice>,
    onPeerClick: (WifiP2pDevice) -> Unit,
    onBack: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = "Searching for channels...",
                style = MaterialTheme.typography.bodyLarge,
                color = OnSurfaceVariant
            )
        }

        Spacer(Modifier.height(24.dp))

        if (peers.isEmpty()) {
            Text(
                text = "No riders found yet.\n\nMake sure the host has tapped\n\"Create Channel\" and is nearby.",
                style = MaterialTheme.typography.bodyLarge,
                color = OnSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            Text(
                text = "Tap the host to join their channel",
                style = MaterialTheme.typography.bodyLarge,
                color = OnSurfaceVariant,
                modifier = Modifier.padding(bottom = 12.dp)
            )
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(peers) { peer ->
                    PeerCard(peer = peer, onClick = { onPeerClick(peer) })
                }
            }
        }

        Spacer(Modifier.height(24.dp))

        TextButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("Back", color = OnSurfaceVariant)
        }
    }
}

@Composable
private fun PeerCard(peer: WifiP2pDevice, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(SurfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(Green)
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = peer.deviceName.ifBlank { "Unknown Rider" },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Tap to join their channel",
                style = MaterialTheme.typography.labelLarge,
                color = OnSurfaceVariant
            )
        }
        Text(
            text = "Join",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold
        )
    }
}

// ── RECONNECTING: auto-rejoin after unexpected drop ──────────────────────────

@Composable
private fun ReconnectingContent(onGiveUp: () -> Unit) {
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 0.88f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            tween(900, easing = FastOutSlowInEasing),
            RepeatMode.Reverse
        ),
        label = "scale"
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth()
    ) {
        // Pulsing ring — signals active scanning
        Box(
            modifier = Modifier
                .size(140.dp)
                .scale(pulse)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(90.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error.copy(alpha = 0.7f)),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(32.dp),
                    strokeWidth = 3.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            }
        }

        Spacer(Modifier.height(32.dp))

        Text(
            text = "Reconnecting...",
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )

        Spacer(Modifier.height(12.dp))

        Text(
            text = "You went out of range.\nSearching for your channel automatically.",
            style = MaterialTheme.typography.bodyLarge,
            color = OnSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(8.dp))

        Text(
            text = "Move back within range of the host\nand you'll rejoin automatically.",
            style = MaterialTheme.typography.bodyLarge,
            color = OnSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(48.dp))

        OutlinedButton(
            onClick = onGiveUp,
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = OnSurfaceVariant
            )
        ) {
            Text("Give Up — Leave Channel", fontSize = 16.sp)
        }
    }
}
