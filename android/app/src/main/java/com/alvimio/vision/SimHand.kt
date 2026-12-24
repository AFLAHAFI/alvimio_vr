package com.alvimio.vision

import kotlin.random.Random

/**
 * A made-up hand for tests: builds the 21 points for a pose at a given place in front of the camera.
 * Used by the computer tests and by the debug demo, never in normal use.
 */
class SimHand(seed: Int = 1) {
    enum class Pose { OPEN, PINCH, POINT, FIST, RELAX, HALF, BEND }

    private val rnd = Random(seed)
    var noise = 0f
    private val cur = base(Pose.RELAX)

    /** Moves the pose a step towards [pose] (k = 1 jumps there). */
    fun pose(pose: Pose, k: Float = 1f) { val t = base(pose); for (i in cur.indices) cur[i] += (t[i] - cur[i]) * k }

    /** Hand whose point [anchor] is at screen ([nx], [ny]) and [z] metres away. */
    fun raw(nx: Float, ny: Float, z: Float, eye: Eye, anchor: Int = 9): RawHand {
        val p = eye.proj
        val ox = nx / p[0] * z - cur[3 * anchor]; val oy = -ny / p[5] * z - cur[3 * anchor + 1]
        val x = FloatArray(21); val y = FloatArray(21); val w = FloatArray(63)
        var cx = 0f; var cy = 0f; var cz = 0f
        for (i in 0..20) { cx += cur[3 * i]; cy += cur[3 * i + 1]; cz += cur[3 * i + 2] }
        cx /= 21; cy /= 21; cz /= 21
        for (i in 0..20) {
            val zz = z + cur[3 * i + 2]
            x[i] = (cur[3 * i] + ox) / zz * p[0] + (rnd.nextFloat() - 0.5f) * noise / eye.aspect
            y[i] = -(cur[3 * i + 1] + oy) / zz * p[5] + (rnd.nextFloat() - 0.5f) * noise
            w[3 * i] = cur[3 * i] - cx + (rnd.nextFloat() - 0.5f) * noise * 0.1f
            w[3 * i + 1] = cur[3 * i + 1] - cy + (rnd.nextFloat() - 0.5f) * noise * 0.1f
            w[3 * i + 2] = cur[3 * i + 2] - cz + (rnd.nextFloat() - 0.5f) * noise * 0.1f
        }
        return RawHand(x, y, w)
    }

    private fun base(p: Pose): FloatArray {
        // x right, y down, z away from the camera, metres
        val a = floatArrayOf(
            0f, 0f, 0f, -.03f, -.02f, 0f, -.05f, -.045f, 0f, -.066f, -.07f, 0f, -.08f, -.09f, 0f,
            -.025f, -.09f, 0f, -.028f, -.13f, 0f, -.03f, -.155f, 0f, -.031f, -.178f, 0f,
            0f, -.093f, 0f, 0f, -.138f, 0f, 0f, -.166f, 0f, 0f, -.19f, 0f,
            .02f, -.088f, 0f, .022f, -.128f, 0f, .023f, -.154f, 0f, .024f, -.176f, 0f,
            .038f, -.078f, 0f, .042f, -.108f, 0f, .044f, -.127f, 0f, .046f, -.145f, 0f)
        fun set(i: Int, x: Float, y: Float, z: Float) { a[3 * i] = x; a[3 * i + 1] = y; a[3 * i + 2] = z }
        fun curl(m: Int) {
            val x = a[3 * m]; val y = a[3 * m + 1]
            set(m + 1, x, y - .03f, -.02f); set(m + 2, x, y - .012f, -.04f); set(m + 3, x, y + .014f, -.03f)
        }
        when (p) {
            Pose.OPEN -> {}
            Pose.PINCH -> {
                set(6, -.032f, -.126f, -.02f); set(7, -.043f, -.122f, -.036f); set(8, -.05f, -.104f, -.036f)
                set(3, -.056f, -.076f, -.018f); set(4, -.052f, -.1f, -.034f)
            }
            Pose.POINT -> { curl(9); curl(13); curl(17); set(3, -.045f, -.06f, -.02f); set(4, -.03f, -.075f, -.03f) }
            // fingers only a little apart, as between two quick pinches
            Pose.HALF -> { set(6, -.032f, -.128f, -.02f); set(7, -.044f, -.132f, -.036f); set(8, -.056f, -.126f, -.038f); set(3, -.056f, -.076f, -.018f); set(4, -.056f, -.09f, -.03f) }
            // the pointing finger bent forward, away from the camera
            Pose.BEND -> { curl(9); curl(13); curl(17); set(3, -.045f, -.06f, -.02f); set(4, -.03f, -.075f, -.03f); set(6, -.027f, -.1f, .03f); set(7, -.028f, -.1f, .055f); set(8, -.028f, -.095f, .075f) }
            Pose.FIST -> { curl(5); curl(9); curl(13); curl(17); set(3, -.04f, -.06f, -.03f); set(4, .015f, -.055f, -.045f) }
            Pose.RELAX -> { curl(17); set(8, -.05f, -.15f, -.03f); set(4, -.075f, -.085f, -.02f); set(16, .022f, -.12f, -.04f) }
        }
        return a
    }
}
