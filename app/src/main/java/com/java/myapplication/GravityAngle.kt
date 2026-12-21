package com.java.myapplication

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import kotlin.math.PI
import kotlin.math.atan2

/** Default light direction; updated in real time by the accelerometer. */
internal val LocalGravityAngle = staticCompositionLocalOf { 45f }

@Composable
internal fun rememberGravityAngle(): Float {
    val context = LocalContext.current
    var angle by remember { mutableFloatStateOf(45f) }
    DisposableEffect(context) {
        val sensorManager =
            context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
                val alpha = 0.5f
                angle = angle * (1f - alpha) +
                    atan2(event.values[1], event.values[0]) * (180f / PI).toFloat() * alpha
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (accelerometer != null) {
            sensorManager.registerListener(
                listener,
                accelerometer,
                SensorManager.SENSOR_DELAY_UI,
            )
        }
        onDispose {
            sensorManager.unregisterListener(listener)
        }
    }
    return angle
}
