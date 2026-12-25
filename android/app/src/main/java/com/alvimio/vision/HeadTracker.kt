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
    private val accel: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val steady = Steady()
    val steps = Steps()
    /** How fast the phone turns around the upright, in rad/s. */
    @Volatile var spin = 0f; private set
    private val gv = FloatArray(3)

    val available: Boolean get() = sensor != null

    @Volatile var ready = false
        private set

    // quaternion as x, y, z, w (the order getRotationMatrixFromVector expects)
    private val q = FloatArray(4)
    private val t = FloatArray(4)

    /** A real gyro: without it the direction is too shaky to trust. */
    val hasGyro: Boolean get() = gyro != null

    // the last second of directions, to look up where the phone looked when a picture was taken
    private val hist = Array(HIST) { FloatArray(4) }
    private val histT = LongArray(HIST)
    private var histN = 0
    private var delay = Long.MAX_VALUE // smallest time an event took to reach us, on the sensor's own clock

    private fun remember(t: Long) = synchronized(hist) {
        System.arraycopy(q, 0, hist[histN % HIST], 0, 4); histT[histN % HIST] = t; histN++
        delay = minOf(delay, System.nanoTime() - t)
    }

    /** Direction [ageNs] ago, in between two sensor values. */
    fun matrixAgo(out: FloatArray, ageNs: Long) {
        val r = FloatArray(4)
        synchronized(hist) {
            if (histN == 0) { System.arraycopy(q, 0, r, 0, 4); return@synchronized }
            val want = System.nanoTime() - delay - ageNs
            var i = histN - 1
            val last = maxOf(0, histN - HIST)
            while (i > last && histT[i % HIST] > want) i--
            val a = hist[i % HIST]
            if (i == histN - 1) { System.arraycopy(a, 0, r, 0, 4); return@synchronized }
            val b = hist[(i + 1) % HIST]
            val k = ((want - histT[i % HIST]).toFloat() / maxOf(1L, histT[(i + 1) % HIST] - histT[i % HIST])).coerceIn(0f, 1f)
            val s = if (a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3] < 0) -1f else 1f
            for (j in 0..3) r[j] = a[j] + (s * b[j] - a[j]) * k
        }
        val n = sqrt(r[0] * r[0] + r[1] * r[1] + r[2] * r[2] + r[3] * r[3])
        if (n > 1e-6f) for (j in 0..3) r[j] /= n
        SensorManager.getRotationMatrixFromVector(out, r)
    }

    fun start() { if (ready) steady.resume = true; gyro?.let { sm.registerListener(this, it, 8333) }; accel?.let { sm.registerListener(this, it, 16666) }; sensor?.let { sm.registerListener(this, it, 8333) } }
    fun stop() { sm.unregisterListener(this) }

    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) {
            steady.gyro(v[0], v[1], v[2], e.timestamp)
            val g = sqrt(gv[0] * gv[0] + gv[1] * gv[1] + gv[2] * gv[2])
            if (g > 5f) spin += ((v[0] * gv[0] + v[1] * gv[1] + v[2] * gv[2]) / g - spin) * 0.1f
            return
        }
        if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) { for (i in 0..2) gv[i] += (v[i] - gv[i]) * 0.1f; steps.feed(v[0], v[1], v[2], e.timestamp); return }
        t[0] = v[0]; t[1] = v[1]; t[2] = v[2]
        t[3] = if (v.size >= 4) v[3] else sqrt(max(0f, 1f - v[0] * v[0] - v[1] * v[1] - v[2] * v[2]))
        val s = steady.turn(Quat(t[0], t[1], t[2], t[3]), e.timestamp); t[0] = s.x; t[1] = s.y; t[2] = s.z; t[3] = s.w
        if (!ready) { System.arraycopy(t, 0, q, 0, 4); ready = true; remember(e.timestamp); return }
        slerpToward(t)
        remember(e.timestamp)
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

    private companion object { const val HIST = 128 }
}
