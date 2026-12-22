package com.alvimio.vision

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Head orientation from the game rotation vector (gyro + accel, no compass jumps).
 * Keeps a lightly smoothed quaternion: tiny jitter is filtered, real turns pass through.
 */
class HeadTracker(ctx: Context) : SensorEventListener {
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    val steady = Steady()

    val available: Boolean get() = sensor != null

    @Volatile var ready = false
        private set

    // quaternion as x, y, z, w (the order getRotationMatrixFromVector expects)
    private val q = FloatArray(4)
    private val t = FloatArray(4)

    fun start() { if (ready) steady.resume = true; gyro?.let { sm.registerListener(this, it, 8333) }; sensor?.let { sm.registerListener(this, it, 8333) } }
    fun stop() { sm.unregisterListener(this) }

    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) { steady.gyro(v[0], v[1], v[2], e.timestamp); return }
        t[0] = v[0]; t[1] = v[1]; t[2] = v[2]
        t[3] = if (v.size >= 4) v[3] else sqrt(max(0f, 1f - v[0] * v[0] - v[1] * v[1] - v[2] * v[2]))
        val s = steady.turn(Quat(t[0], t[1], t[2], t[3]), e.timestamp); t[0] = s.x; t[1] = s.y; t[2] = s.z; t[3] = s.w
        if (!ready) { System.arraycopy(t, 0, q, 0, 4); ready = true; return }
        slerpToward(t)
    }

    private fun slerpToward(b: FloatArray) {
        var d = q[0] * b[0] + q[1] * b[1] + q[2] * b[2] + q[3] * b[3]
        var s = 1f
        if (d < 0) { d = -d; s = -1f }
        val angle = 2.0 * acos(d.coerceAtMost(1f).toDouble())
        // adaptive: ~0.45 for micro-jitter, 1.0 for turns faster than ~3 degrees per sample
        val k = (0.45 + angle * 10.0).coerceIn(0.45, 1.0).toFloat()
        if (d > 0.9995f) {
            for (i in 0..3) q[i] = q[i] + (s * b[i] - q[i]) * k
        } else {
            val th = acos(d.toDouble())
            val sn = sin(th)
            val wa = (sin((1 - k) * th) / sn).toFloat()
            val wb = (sin(k * th) / sn).toFloat() * s
            for (i in 0..3) q[i] = wa * q[i] + wb * b[i]
        }
        val n = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
        if (abs(n) > 1e-6f) for (i in 0..3) q[i] /= n
    }

    /** Row-major 3x3 device-to-world matrix (world = East, North, Up). */
    fun matrix(out: FloatArray) = SensorManager.getRotationMatrixFromVector(out, q)
}
