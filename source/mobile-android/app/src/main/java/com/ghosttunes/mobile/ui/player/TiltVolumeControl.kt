package com.ghosttunes.mobile.ui.player

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ghosttunes.mobile.handoff.TiltVolume
import com.ghosttunes.mobile.ui.components.rememberHaptics
import com.ghosttunes.mobile.ui.theme.GT
import com.ghosttunes.mobile.ui.theme.TypeScale
import kotlinx.coroutines.delay

/**
 * While this screen shows the PC playing: tilt the phone right for louder, left for quieter (see
 * [TiltVolume]). A small meter shows the PC's volume for a moment after each step, with a light buzz.
 */
@Composable
fun TiltVolumeControl(enabled: Boolean, volume: Double?, onStep: (Int) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val step by rememberUpdatedState(onStep)
    var lastStep by remember { mutableLongStateOf(0L) }
    var lastDir by remember { mutableIntStateOf(0) }
    val haptics = rememberHaptics()

    DisposableEffect(enabled) {
        if (!enabled) return@DisposableEffect onDispose {}
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accel = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return@DisposableEffect onDispose {}
        val tilt = TiltVolume()
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val dir = tilt.feed(e.values[0], e.values[1], e.values[2], SystemClock.elapsedRealtime())
                if (dir != 0) {
                    lastDir = dir
                    lastStep = SystemClock.elapsedRealtime()
                    haptics.tick()
                    step(dir)
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensors.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI)
        onDispose { sensors.unregisterListener(listener) }
    }

    // Show the meter for a moment after a step.
    var visible by remember { androidx.compose.runtime.mutableStateOf(false) }
    LaunchedEffect(lastStep) {
        if (lastStep == 0L) return@LaunchedEffect
        visible = true
        delay(1_500)
        visible = false
    }
    AnimatedVisibility(visible, modifier, enter = fadeIn(), exit = fadeOut()) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (lastDir > 0) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeDown, null, tint = Color.White, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            val v = volume
            if (v != null) {
                Box(Modifier.width(120.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.25f))) {
                    Box(Modifier.fillMaxHeight().width((120 * v.coerceIn(0.0, 1.0)).dp).background(GT.Accent))
                }
                Spacer(Modifier.width(10.dp))
                Text("PC ${(v * 100).toInt()}%", style = TypeScale.label, color = Color.White)
            } else {
                Text(if (lastDir > 0) "PC louder" else "PC quieter", style = TypeScale.label, color = Color.White)
            }
        }
    }
}
