package com.alvimio.vision

import java.nio.ByteBuffer

/** Camera picture (YUV) to RGBA in one pass, already turned upright. Buffers are reused, so there is no garbage. */
class Yuv {
    private var y = ByteArray(0); private var u = ByteArray(0); private var v = ByteArray(0)
    var out = IntArray(0)
        private set
    var w = 0
        private set
    var h = 0
        private set

    /** Average brightness of the last picture, 0..255. */
    var luma = 0f
        private set

    private fun grab(b: ByteBuffer, old: ByteArray): ByteArray {
        val d = b.duplicate(); d.rewind()
        val a = if (old.size == d.remaining()) old else ByteArray(d.remaining())
        d.get(a); return a
    }

    fun read(sw: Int, sh: Int, yb: ByteBuffer, ys: Int, ub: ByteBuffer, vb: ByteBuffer, uvs: Int, uvp: Int, rot: Int) {
        y = grab(yb, y); u = grab(ub, u); v = grab(vb, v)
        var sum = 0L; var cnt = 0; var at = 0
        while (at < y.size) { sum += y[at].toInt() and 255; cnt++; at += 211 }
        luma = if (cnt > 0) sum.toFloat() / cnt else 0f
        val turn = rot == 90 || rot == 270
        w = if (turn) sh else sw; h = if (turn) sw else sh
        if (out.size != sw * sh) out = IntArray(sw * sh)
        val o = out; val yy = y; val uu = u; val vv = v; val dw = w
        for (r in 0 until sh) {
            var p: Int; val step: Int
            when (rot) {
                90 -> { p = sh - 1 - r; step = dw }
                180 -> { p = (sh - 1 - r) * dw + sw - 1; step = -1 }
                270 -> { p = (sw - 1) * dw + r; step = -dw }
                else -> { p = r * dw; step = 1 }
            }
            var yi = r * ys; var ci = (r shr 1) * uvs
            var c = 0
            while (c < sw) {
                val cu = (uu[ci].toInt() and 255) - 128; val cv = (vv[ci].toInt() and 255) - 128
                val rr = 359 * cv; val gg = -88 * cu - 183 * cv; val bb = 454 * cu
                var k = 0
                while (k < 2 && c < sw) {
                    val l = (yy[yi].toInt() and 255) shl 8
                    var a = (l + rr) shr 8; var g = (l + gg) shr 8; var b = (l + bb) shr 8
                    if (a < 0) a = 0 else if (a > 255) a = 255
                    if (g < 0) g = 0 else if (g > 255) g = 255
                    if (b < 0) b = 0 else if (b > 255) b = 255
                    o[p] = -0x1000000 or (b shl 16) or (g shl 8) or a
                    p += step; yi++; c++; k++
                }
                ci += uvp
            }
        }
    }

    companion object {
        /** Point in the upright picture back to the camera's own picture (both 0..1). */
        fun back(x: Float, y: Float, rot: Int, o: FloatArray, at: Int) {
            when (rot) {
                90 -> { o[at] = y; o[at + 1] = 1 - x }
                180 -> { o[at] = 1 - x; o[at + 1] = 1 - y }
                270 -> { o[at] = 1 - y; o[at + 1] = x }
                else -> { o[at] = x; o[at + 1] = y }
            }
        }
    }
}
