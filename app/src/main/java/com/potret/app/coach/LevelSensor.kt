package com.potret.app.coach

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

data class LevelState(
    val rollDegrees: Float = 0f,
    val isLevel: Boolean = true,
    val showHorizonBar: Boolean = false,
    val isTopDown: Boolean = false,
    val topDownOffsetX: Float = 0f,
    val topDownOffsetY: Float = 0f,
    val isTopDownLevel: Boolean = false
)

class LevelSensor(
    context: Context,
    private val onUpdate: (LevelState) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var gx = 0f
    private var gy = 9.81f
    private var gz = 0f
    private var initialized = false
    private var isListening = false

    fun start() {
        if (isListening || sensor == null) return
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
        isListening = true
    }

    fun stop() {
        if (!isListening) return
        sensorManager.unregisterListener(this)
        isListening = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        val alpha = 0.18f
        if (!initialized) {
            gx = event.values[0]
            gy = event.values[1]
            gz = event.values[2]
            initialized = true
        } else {
            gx += (event.values[0] - gx) * alpha
            gy += (event.values[1] - gy) * alpha
            gz += (event.values[2] - gz) * alpha
        }

        val mag = sqrt(gx * gx + gy * gy + gz * gz).coerceAtLeast(1e-3f)
        val nx = gx / mag
        val ny = gy / mag
        val nz = gz / mag

        if (abs(nz) > 0.87f) {
            val ox = (nx / 0.35f).coerceIn(-1f, 1f)
            val oy = (-ny / 0.35f).coerceIn(-1f, 1f)
            val flatDist = sqrt(ox * ox + oy * oy)
            onUpdate(
                LevelState(
                    rollDegrees = 0f,
                    isLevel = flatDist < 0.08f,
                    showHorizonBar = false,
                    isTopDown = true,
                    topDownOffsetX = ox,
                    topDownOffsetY = oy,
                    isTopDownLevel = flatDist < 0.08f
                )
            )
            return
        }

        val rawAngleDeg = Math.toDegrees(atan2(nx.toDouble(), ny.toDouble())).toFloat()
        val nearestCardinal = when {
            rawAngleDeg in -45f..45f -> 0f
            rawAngleDeg > 45f && rawAngleDeg <= 135f -> 90f
            rawAngleDeg < -45f && rawAngleDeg >= -135f -> -90f
            else -> if (rawAngleDeg > 0f) 180f else -180f
        }
        var roll = rawAngleDeg - nearestCardinal
        if (roll > 180f) roll -= 360f
        if (roll < -180f) roll += 360f

        val absRoll = abs(roll)
        onUpdate(
            LevelState(
                rollDegrees = roll,
                isLevel = absRoll <= 1.4f,
                showHorizonBar = absRoll <= 18f,
                isTopDown = false
            )
        )
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
