package com.ghosttunes.mobile.ui.components

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ghosttunes.mobile.data.prefs.SettingsRepository
import com.ghosttunes.mobile.handoff.AirCamera
import com.ghosttunes.mobile.handoff.HandoffCoordinator
import com.ghosttunes.mobile.ui.theme.GT
import kotlinx.coroutines.launch

/**
 * Air transfer on the phone. A small button (top right) turns it on and off: the first time it asks
 * for the camera. While on, the front camera watches whenever the app is open on screen (grab / drop),
 * the button glows, and in a dark room the screen edges light your hand.
 */
@Composable
fun BoxScope.AirLayer(coordinator: HandoffCoordinator, settings: SettingsRepository) {
    val s by settings.settings.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var hasCamera by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCamera = granted
        if (granted) scope.launch { settings.setAirEnabled(true) }
        else coordinator.airProblem("Air transfer needs the camera")
    }
    val on = s.airEnabled && hasCamera
    var luma by remember { mutableFloatStateOf(128f) }

    if (on) {
        val owner = LocalLifecycleOwner.current
        DisposableEffect(owner) {
            val camera = AirCamera(
                context, owner,
                onGesture = { grab, size -> coordinator.onAirGesture(grab, size) },
                onFrame = { palm, l -> coordinator.setAirPalm(palm); luma = l },
                onProblem = { msg -> coordinator.airProblem(msg) },
                onWave = { coordinator.onWave() },
            )
            camera.start()
            onDispose { camera.stop(); coordinator.setAirPalm(null) }
        }
        // Screen as a light: 0 in a lit room .. 1 in the dark.
        val glow by animateFloatAsState(((95f - luma) / 80f).coerceIn(0f, 1f), tween(700), label = "airGlow")
        if (glow >= 0.02f) {
            Canvas(Modifier.fillMaxSize()) {
                val edge = size.minDimension * (0.18f + 0.22f * glow)
                val white = Color.White.copy(alpha = 0.35f + 0.6f * glow)
                drawRect(Brush.verticalGradient(listOf(white, Color.Transparent), startY = 0f, endY = edge))
                drawRect(Brush.verticalGradient(listOf(Color.Transparent, white), startY = size.height - edge, endY = size.height))
                drawRect(Brush.horizontalGradient(listOf(white, Color.Transparent), startX = 0f, endX = edge))
                drawRect(Brush.horizontalGradient(listOf(Color.Transparent, white), startX = size.width - edge, endX = size.width))
            }
        }
    }

    val pulse = rememberInfiniteTransition(label = "airPulse")
    val ring by pulse.animateFloat(0.35f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "airRing")
    // A song grabbed on another device hovers at the top, waiting: open your hand (or wave) to catch it.
    val incoming by coordinator.airIncoming.collectAsState()
    val shown = incoming
    val appear by animateFloatAsState(if (shown != null) 1f else 0f, tween(300), label = "airIncoming")
    val lastIncoming = remember { mutableStateOf(shown) }
    if (shown != null) lastIncoming.value = shown
    val track = lastIncoming.value
    val handAt by coordinator.airPalm.collectAsState()
    val hand = handAt
    val screen = androidx.compose.ui.platform.LocalConfiguration.current
    if (track != null && appear > 0.01f && hand != null) {
        val bob by pulse.animateFloat(-6f, 6f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "airBob")
        Box(
            Modifier
                .align(Alignment.TopStart)
                // In your fist: wherever your hand is over the front camera.
                .offset(x = (screen.screenWidthDp * hand.x).dp - 42.dp, y = (screen.screenHeightDp * hand.y).dp - 42.dp)
                .graphicsLayer {
                    translationY = bob.dp.toPx() - (1f - appear) * 40.dp.toPx()
                    rotationZ = bob * 0.5f
                    alpha = appear
                    shadowElevation = 18.dp.toPx()
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
                    clip = true
                }
                .size(84.dp)
                .border(2.dp, GT.Accent.copy(alpha = ring), androidx.compose.foundation.shape.RoundedCornerShape(16.dp)),
        ) {
            Artwork(trackArtModel(track, com.ghosttunes.mobile.data.net.ArtworkUrls.Size.Hero), null, Modifier.fillMaxSize(), androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
        }
    }

    // The on/off button.
    Box(
        Modifier
            .align(Alignment.TopEnd)
            .statusBarsPadding()
            .padding(top = 60.dp, end = 14.dp)
            .size(42.dp)
            .clip(CircleShape)
            .background(if (on) GT.Accent.copy(alpha = 0.22f) else Color.Black.copy(alpha = 0.45f))
            .border(2.dp, if (on) GT.Accent.copy(alpha = ring) else Color.White.copy(alpha = 0.25f), CircleShape)
            .clickable {
                when {
                    on -> scope.launch { settings.setAirEnabled(false) }
                    !hasCamera -> askCamera.launch(Manifest.permission.CAMERA)
                    else -> scope.launch { settings.setAirEnabled(true) }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Rounded.AutoAwesome,
            contentDescription = if (on) "Air transfer on (tap to turn off)" else "Turn on air transfer",
            tint = if (on) GT.Accent else Color.White.copy(alpha = 0.8f),
            modifier = Modifier.size(22.dp).graphicsLayer { alpha = if (on) 0.6f + 0.4f * ring else 1f },
        )
    }
}
