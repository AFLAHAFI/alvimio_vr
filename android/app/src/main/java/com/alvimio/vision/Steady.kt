package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Guards the direction sensor. When a phone stalls or wakes up, Android can restart its sensor maths and the
 * direction jumps although nobody moved. The raw gyro knows the truth: a jump that it did not feel is undone.
 */
class Steady {
    private var prev: Quat? = null
    private var off = Quat.ID
    private var turned = 0f
    private var before = 0f
    private var gT = 0L
    private var gyro = false
    /** Set after a pause: the next direction continues where the last one ended. */
    var resume = false
    var fixes = 0
        private set

    fun gyro(x: Float, y: Float, z: Float, tNs: Long) {
        if (gT != 0L) turned += sqrt(x * x + y * y + z * z) * min((tNs - gT) / 1e9f, 0.5f)
        gT = tNs; gyro = true
    }

    /** Takes the sensor's rotation (world z = up) and gives the one to use. */
    fun turn(raw: Quat): Quat {
        val p = prev
        if (p != null && (resume || (gyro && angle(p, raw) > (turned + before) * 1.3f + 0.14f))) {
            // the part of the jump around the vertical; up and down always come from gravity
            val d = (off * p) * raw.inv()
            off = if (d.z * d.z + d.w * d.w < 1e-6f) off else Quat(0f, 0f, d.z, d.w).norm()
            fixes++
        }
        resume = false
        before = turned; turned = 0f; prev = raw
        return (off * raw).norm()
    }

    private fun angle(a: Quat, b: Quat) = 2 * acos(min(1f, abs(a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w)))
}
