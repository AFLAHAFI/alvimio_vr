package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Small 3D math kit. No Android classes here, so it can be unit tested on a computer. */
class V3(@JvmField var x: Float = 0f, @JvmField var y: Float = 0f, @JvmField var z: Float = 0f) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Float) = V3(x * k, y * k, z * k)
    operator fun unaryMinus() = V3(-x, -y, -z)
    infix fun dot(o: V3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: V3) = V3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    val len: Float get() = sqrt(x * x + y * y + z * z)
    fun norm(): V3 { val l = len; return if (l > 1e-8f) this * (1f / l) else V3(0f, 0f, 0f) }
    fun copy() = V3(x, y, z)
    fun set(o: V3) { x = o.x; y = o.y; z = o.z }
    fun lerp(o: V3, k: Float) = V3(x + (o.x - x) * k, y + (o.y - y) * k, z + (o.z - z) * k)
    fun arr() = floatArrayOf(x, y, z)
    override fun toString() = "(%.3f, %.3f, %.3f)".format(x, y, z)
}

val UP: V3 get() = V3(0f, 1f, 0f)

class Quat(@JvmField val x: Float, @JvmField val y: Float, @JvmField val z: Float, @JvmField val w: Float) {
    operator fun times(o: Quat) = Quat(
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
        w * o.w - x * o.x - y * o.y - z * o.z
    )
    fun inv() = Quat(-x, -y, -z, w)
    fun rot(v: V3): V3 {
        val q = V3(x, y, z)
        val t = (q cross v) * 2f
        return v + t * w + (q cross t)
    }
    fun norm(): Quat { val n = sqrt(x * x + y * y + z * z + w * w); return if (n < 1e-8f) ID else Quat(x / n, y / n, z / n, w / n) }

    companion object {
        val ID = Quat(0f, 0f, 0f, 1f)
        fun axis(a: V3, ang: Float): Quat { val n = a.norm(); val s = sin(ang / 2); return Quat(n.x * s, n.y * s, n.z * s, cos(ang / 2)) }

        /** Rotation whose local axes are the given right, up and back (+z) vectors. */
        fun fromBasis(r: V3, u: V3, b: V3): Quat {
            val m00 = r.x; val m10 = r.y; val m20 = r.z
            val m01 = u.x; val m11 = u.y; val m21 = u.z
            val m02 = b.x; val m12 = b.y; val m22 = b.z
            val tr = m00 + m11 + m22
            return when {
                tr > 0 -> { val s = sqrt(tr + 1f) * 2; Quat((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, s / 4) }
                m00 > m11 && m00 > m22 -> { val s = sqrt(1f + m00 - m11 - m22) * 2; Quat(s / 4, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s) }
                m11 > m22 -> { val s = sqrt(1f + m11 - m00 - m22) * 2; Quat((m01 + m10) / s, s / 4, (m12 + m21) / s, (m02 - m20) / s) }
                else -> { val s = sqrt(1f + m22 - m00 - m11) * 2; Quat((m02 + m20) / s, (m12 + m21) / s, s / 4, (m10 - m01) / s) }
            }.norm()
        }

        fun slerp(a: Quat, b0: Quat, k: Float): Quat {
            var d = a.x * b0.x + a.y * b0.y + a.z * b0.z + a.w * b0.w
            val b = if (d < 0) { d = -d; Quat(-b0.x, -b0.y, -b0.z, -b0.w) } else b0
            if (d > 0.9995f) return Quat(a.x + (b.x - a.x) * k, a.y + (b.y - a.y) * k, a.z + (b.z - a.z) * k, a.w + (b.w - a.w) * k).norm()
            val th = acos(d.coerceIn(-1f, 1f)); val s = sin(th)
            val wa = sin((1 - k) * th) / s; val wb = sin(k * th) / s
            return Quat(a.x * wa + b.x * wb, a.y * wa + b.y * wb, a.z * wa + b.z * wb, a.w * wa + b.w * wb)
        }
    }
}

/** Right, up and normal (pointing at the viewer) of a flat window. */
class Basis(@JvmField val r: V3, @JvmField val u: V3, @JvmField val n: V3) {
    fun off(x: Float, y: Float, z: Float = 0f) = V3(
        r.x * x + u.x * y + n.x * z, r.y * x + u.y * y + n.y * z, r.z * x + u.z * y + n.z * z)

    fun blend(o: Basis, k: Float): Basis {
        val nn = n.lerp(o.n, k).norm()
        val rr = r.lerp(o.r, k)
        val r2 = (rr - nn * (rr dot nn)).norm()
        return Basis(r2, nn cross r2, nn)
    }

    companion object {
        /** A window at [pos] that looks at [eye] and stays level with the floor. */
        fun facing(pos: V3, eye: V3, prev: Basis? = null): Basis {
            var n = (eye - pos).norm()
            if (n.len < 0.5f) n = V3(0f, 0f, 1f)
            var r = UP cross n
            r = if (r.len < 0.05f) (prev?.r ?: V3(1f, 0f, 0f)) else r.norm()
            r = (r - n * (r dot n)).norm()
            return Basis(r, n cross r, n)
        }
    }
}

object M4 {
    fun id(m: FloatArray) { m.fill(0f); m[0] = 1f; m[5] = 1f; m[10] = 1f; m[15] = 1f }

    /** out = a * b, column-major like OpenGL. out must not be a or b. */
    fun mul(out: FloatArray, a: FloatArray, b: FloatArray) {
        for (c in 0..3) for (r in 0..3) {
            out[c * 4 + r] = a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1] + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3]
        }
    }

    fun model(m: FloatArray, b: Basis, p: V3, sx: Float = 1f, sy: Float = 1f, sz: Float = 1f) {
        m[0] = b.r.x * sx; m[1] = b.r.y * sx; m[2] = b.r.z * sx; m[3] = 0f
        m[4] = b.u.x * sy; m[5] = b.u.y * sy; m[6] = b.u.z * sy; m[7] = 0f
        m[8] = b.n.x * sz; m[9] = b.n.y * sz; m[10] = b.n.z * sz; m[11] = 0f
        m[12] = p.x; m[13] = p.y; m[14] = p.z; m[15] = 1f
    }

    fun model(m: FloatArray, q: Quat, p: V3, s: V3) = model(m, Basis(q.rot(V3(1f, 0f, 0f)), q.rot(V3(0f, 1f, 0f)), q.rot(V3(0f, 0f, 1f))), p, s.x, s.y, s.z)

    fun perspective(m: FloatArray, tanX: Float, tanY: Float, near: Float, far: Float) {
        m.fill(0f)
        m[0] = 1f / tanX; m[5] = 1f / tanY
        m[10] = -(far + near) / (far - near); m[11] = -1f
        m[14] = -2f * far * near / (far - near)
    }

    /** View matrix from a camera position and rotation. */
    fun view(m: FloatArray, pos: V3, q: Quat) {
        val r = q.rot(V3(1f, 0f, 0f)); val u = q.rot(V3(0f, 1f, 0f)); val b = q.rot(V3(0f, 0f, 1f))
        m[0] = r.x; m[4] = r.y; m[8] = r.z; m[12] = -(r dot pos)
        m[1] = u.x; m[5] = u.y; m[9] = u.z; m[13] = -(u dot pos)
        m[2] = b.x; m[6] = b.y; m[10] = b.z; m[14] = -(b dot pos)
        m[3] = 0f; m[7] = 0f; m[11] = 0f; m[15] = 1f
    }
}

/** The viewer: where the phone is, where it looks, and its lens. */
class Eye {
    val pos = V3()
    var q = Quat.ID
    var r = V3(1f, 0f, 0f); var u = V3(0f, 1f, 0f); var f = V3(0f, 0f, -1f)
    val view = FloatArray(16).also { M4.id(it) }
    val proj = FloatArray(16).also { M4.perspective(it, 0.62f, 0.35f, NEAR, FAR) }
    val vp = FloatArray(16)
    var aspect = 16f / 9f

    fun update() {
        r = q.rot(V3(1f, 0f, 0f)); u = q.rot(V3(0f, 1f, 0f)); f = q.rot(V3(0f, 0f, -1f))
        M4.view(view, pos, q)
        M4.mul(vp, proj, view)
    }

    /** Direction through a screen point (-1..1). Not unit length: its depth along the view axis is exactly 1. */
    fun ray(nx: Float, ny: Float): V3 {
        val cx = (nx + proj[8]) / proj[0]; val cy = (ny + proj[9]) / proj[5]
        return V3(r.x * cx + u.x * cy + f.x, r.y * cx + u.y * cy + f.y, r.z * cx + u.z * cy + f.z)
    }

    /** World point to screen (-1..1); null when behind you. */
    fun project(p: V3): FloatArray? {
        val d = p - pos; val z = d dot f
        if (z < 0.02f) return null
        val cx = (d dot r) / z; val cy = (d dot u) / z
        return floatArrayOf(cx * proj[0] - proj[8], cy * proj[5] - proj[9], z)
    }

    val yaw: Float get() = kotlin.math.atan2(-f.x, -f.z)

    companion object { const val NEAR = 0.04f; const val FAR = 60f }
}

fun wrapPi(a: Float): Float { var v = a; while (v > Math.PI) v -= (2 * Math.PI).toFloat(); while (v < -Math.PI) v += (2 * Math.PI).toFloat(); return v }
fun approach(k: Float, dt: Float) = 1f - kotlin.math.exp(-k * dt)
fun nearZero(v: Float) = abs(v) < 1e-6f

/** Turns ARCore's world into ours. ARCore can start later than the windows; joining keeps you where you already were. */
class Joint {
    private var q = Quat.ID
    private var p = V3()
    var joined = false
        private set

    fun join(eyePos: V3, eyeYaw: Float, arPos: V3, arQ: Quat) {
        val f = arQ.rot(V3(0f, 0f, -1f))
        q = Quat.axis(V3(0f, 1f, 0f), wrapPi(eyeYaw - kotlin.math.atan2(-f.x, -f.z)))
        p = eyePos - q.rot(arPos)
        joined = true
    }

    /** ARCore moved by [step] in one go although nobody can move that fast: keep our place. */
    fun absorb(step: V3) { p = p - q.rot(step) }

    fun pos(ar: V3) = q.rot(ar) + p
    fun rot(ar: Quat) = (q * ar).norm()
}
