package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.min

/**
 * Guards the direction sensor. When a phone stalls or wakes up, Android's sensor maths can turn the direction by
 * itself, in one jump or in a slow slide, although nobody moved. The raw gyro knows the truth. As long as both agree
 * the sensor is used as it is. When they disagree, the direction follows the gyro for a while and the error is undone.
 */
class Steady {
    private var prev: Quat? = null
    private var yaw = 0f       // added to the sensor's direction
    private var felt = 0f      // turn around the vertical that the gyro measured since the last call
    private var owed = 0f      // recent disagreement that has not been corrected
    private var gT = 0L
    private var lastT = 0L
    private var until = 0L
    /** Set after a pause: the next direction continues where the last one ended. */
    var resume = false
    var fixes = 0
        private set

    /** Turning speed around the phone's own axes. */
    fun gyro(x: Float, y: Float, z: Float, tNs: Long) {
        val p = prev
        if (gT != 0L && p != null) felt += p.rot(V3(x, y, z)).z * min((tNs - gT) / 1e9f, 0.5f)
        gT = tNs
    }

    /** Takes the sensor's rotation (world z = up) and gives the one to use. */
    fun turn(raw: Quat, tNs: Long): Quat {
        val p = prev
        if (p != null) {
            val d = raw * p.inv()
            val told = wrapPi(2 * atan2(d.z, d.w))
            if (resume) { yaw -= told; owed = 0f }
            else if (gT != 0L) {
                val err = felt - told
                val dt = ((tNs - lastT) / 1e9f).coerceIn(0f, 0.5f)
                if (abs(owed + err) > 0.1f) { if (tNs > until) fixes++; until = tNs + 3_000_000_000L }
                if (tNs < until) {
                    val back = owed * min(1f, dt * 12f)
                    yaw += err + back; owed -= back
                } else owed = (owed + err) * exp(-dt / 2.5f)
            }
            yaw = wrapPi(yaw)
        }
        resume = false
        felt = 0f; prev = raw; lastT = tNs
        return (Quat.axis(Z, yaw) * raw).norm()
    }

    private companion object { val Z = V3(0f, 0f, 1f) }
}
