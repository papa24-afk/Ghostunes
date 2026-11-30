package com.ghosttunes.mobile.handoff

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.os.SystemClock

/**
 * Feeds [WaveDetector] from the proximity sensor ("Wave over phone"). The proximity sensor lights
 * its own infrared, so this works in the dark. Ignored during phone and voice calls (the phone at
 * your ear reads "near" and you may wave it about while talking).
 */
class WaveSensor(
    private val context: Context,
    private val onWave: () -> Unit,
) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val proximity: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val detector = WaveDetector()
    private var running = false

    val available: Boolean get() = proximity != null

    fun start() {
        if (running || manager == null || proximity == null) return
        running = true
        detector.reset()
        manager.registerListener(this, proximity, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop() {
        if (!running) return
        running = false
        manager?.unregisterListener(this)
        detector.reset()
    }

    private fun inCall(): Boolean = when (audio?.mode) {
        AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_RINGTONE -> true
        else -> false
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_PROXIMITY) return
        if (inCall()) { detector.reset(); return }
        val range = proximity?.maximumRange ?: 5f
        val near = event.values[0] < range * 0.5f
        if (detector.feed(near, SystemClock.elapsedRealtime())) {
            context.vibrate(70)
            onWave()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
