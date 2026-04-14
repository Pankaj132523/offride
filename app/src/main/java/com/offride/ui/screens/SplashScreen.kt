package com.offride.ui.screens

import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offride.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val BackgroundColor = Color(0xFF141414)
private val OrangeColor     = Color(0xFFFF6600)
private val SubtleGray      = Color(0xFF888888)
private val DimGray         = Color(0xFF555555)

@Composable
fun SplashScreen(onFinished: () -> Unit) {

    // ── Animatables ──────────────────────────────────────────────────────────
    val iconAlpha  = remember { Animatable(0f) }
    val iconScale  = remember { Animatable(0.6f) }
    val titleAlpha = remember { Animatable(0f) }
    val titleSlide = remember { Animatable(30f) }   // dp, slides upward
    val bodyAlpha  = remember { Animatable(0f) }
    val creditAlpha = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        // 1. Icon fades + scales in
        delay(120)
        listOf(
            launch { iconAlpha.animateTo(1f,  tween(500, easing = FastOutSlowInEasing)) },
            launch { iconScale.animateTo(1f,  tween(500, easing = FastOutSlowInEasing)) }
        ).forEach { it.join() }

        // 2. Title slides up + fades in
        delay(80)
        listOf(
            launch { titleAlpha.animateTo(1f,   tween(420, easing = FastOutSlowInEasing)) },
            launch { titleSlide.animateTo(0f,   tween(420, easing = FastOutSlowInEasing)) }
        ).forEach { it.join() }

        // 3. Tagline fades in
        delay(60)
        bodyAlpha.animateTo(1f, tween(380, easing = FastOutSlowInEasing))

        // 4. Credits fade in
        delay(200)
        creditAlpha.animateTo(1f, tween(380, easing = FastOutSlowInEasing))

        // 5. Hold briefly then dismiss
        delay(900)
        onFinished()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundColor)
    ) {
        // ── Centre content ───────────────────────────────────────────────────
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Motorcycle icon
            Image(
                painter = painterResource(R.drawable.ic_launcher_foreground),
                contentDescription = "OffRide icon",
                modifier = Modifier
                    .size(120.dp)
                    .scale(iconScale.value)
                    .alpha(iconAlpha.value)
            )

            Spacer(Modifier.height(28.dp))

            // App name — large, spaced letters
            Text(
                text = "OFFRIDE",
                fontSize = 48.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 8.sp,
                color = OrangeColor,
                modifier = Modifier
                    .offset(y = titleSlide.value.dp)
                    .alpha(titleAlpha.value)
            )

            Spacer(Modifier.height(12.dp))

            // Thin orange rule
            HorizontalDivider(
                color = OrangeColor.copy(alpha = 0.4f),
                thickness = 1.dp,
                modifier = Modifier
                    .fillMaxWidth(0.5f)
                    .alpha(titleAlpha.value)
            )

            Spacer(Modifier.height(14.dp))

            // Tagline
            Text(
                text = "Offline voice for riders",
                fontSize = 15.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = 1.sp,
                color = SubtleGray,
                textAlign = TextAlign.Center,
                modifier = Modifier.alpha(bodyAlpha.value)
            )
        }

        // ── Credits pinned to bottom ─────────────────────────────────────────
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 48.dp)
                .alpha(creditAlpha.value),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "MADE BY",
                fontSize = 10.sp,
                letterSpacing = 2.sp,
                color = DimGray
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Pankaj Sharma  ×  Claude Code",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.5.sp,
                color = SubtleGray
            )
        }
    }
}
