package com.alvimio.vision

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Writes the 3D Studio scene as GLB (for viewers, Blender, Godot) or STL (for 3D printing, in millimetres). */
object StudioExport {

    private class Baked(val v: FloatArray, val i: ShortArray, val color: Int)

    private fun bake(objs: List<Obj>): List<Baked> {
        val out = objs.flatMap { o ->
            val m = o.mesh ?: Shapes.of(o.shape)
            val v = FloatArray(m.v.size)
            for (k in 0 until m.v.size / 6) {
                val p = o.q.rot(V3(m.v[k * 6] * o.s.x, m.v[k * 6 + 1] * o.s.y, m.v[k * 6 + 2] * o.s.z)) + o.pos
                val n = o.q.rot(V3(m.v[k * 6 + 3] / o.s.x, m.v[k * 6 + 4] / o.s.y, m.v[k * 6 + 5] / o.s.z)).norm()
                v[k * 6] = p.x; v[k * 6 + 1] = p.y; v[k * 6 + 2] = p.z; v[k * 6 + 3] = n.x; v[k * 6 + 4] = n.y; v[k * 6 + 5] = n.z
            }
            val c = m.c
            if (c == null) listOf(Baked(v, m.i, o.color)) else { // one piece per colour
                val at = HashMap<Int, ArrayList<Int>>()
                for (t in m.i.indices step 3) { val q = c[m.i[t].toInt() and 0xFFFF]; at.getOrPut(if (q == 0) o.color else q) { ArrayList() }.add(t) }
                at.map { (col, l) ->
                    val no = HashMap<Int, Int>(); val w = ArrayList<Float>(); val idx = ShortArray(l.size * 3)
                    for ((k, t) in l.withIndex()) for (e in 0..2) { val x = m.i[t + e].toInt() and 0xFFFF
                        idx[3 * k + e] = no.getOrPut(x) { for (j in 0..5) w.add(v[6 * x + j]); no.size }.toShort() }
                    Baked(w.toFloatArray(), idx, col)
                }
            }
        }
        // centre the model and stand it on the floor
        var x0 = 1e9f; var x1 = -1e9f; var y0 = 1e9f; var z0 = 1e9f; var z1 = -1e9f
        for (b in out) for (k in 0 until b.v.size / 6) { val x = b.v[k * 6]; val y = b.v[k * 6 + 1]; val z = b.v[k * 6 + 2]
            x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); z0 = minOf(z0, z); z1 = maxOf(z1, z) }
        for (b in out) for (k in 0 until b.v.size / 6) { b.v[k * 6] -= (x0 + x1) / 2; b.v[k * 6 + 1] -= y0; b.v[k * 6 + 2] -= (z0 + z1) / 2 }
        return out
    }

    fun stl(objs: List<Obj>): ByteArray {
        val l = bake(objs)
        val n = l.sumOf { it.i.size / 3 }
        val b = ByteBuffer.allocate(84 + n * 50).order(ByteOrder.LITTLE_ENDIAN)
        b.put("ALVIMIO Vision 3D Studio, millimetres".toByteArray().copyOf(80)); b.putInt(n)
        for (m in l) for (t in 0 until m.i.size / 3) {
            // y-up metres to z-up millimetres
            val p = Array(3) { c -> val k = (m.i[t * 3 + c].toInt() and 0xFFFF) * 6; V3(m.v[k] * 1000, -m.v[k + 2] * 1000, m.v[k + 1] * 1000) }
            val f = ((p[1] - p[0]) cross (p[2] - p[0])).norm()
            b.putFloat(f.x); b.putFloat(f.y); b.putFloat(f.z)
            for (q in p) { b.putFloat(q.x); b.putFloat(q.y); b.putFloat(q.z) }
            b.putShort(0)
        }
        return b.array()
    }

    fun glb(objs: List<Obj>): ByteArray {
        val l = bake(objs)
        val bin = ByteArrayOutputStream()
        val views = StringBuilder(); val acc = StringBuilder(); val meshes = StringBuilder(); val nodes = StringBuilder(); val mats = StringBuilder(); val roots = StringBuilder()
        var a = 0
        fun view(d: ByteBuffer, target: Int): Int {
            while (bin.size() % 4 != 0) bin.write(0)
            if (views.isNotEmpty()) views.append(',')
            views.append("""{"buffer":0,"byteOffset":${bin.size()},"byteLength":${d.capacity()},"target":$target}""")
            bin.write(d.array())
            return views.count { it == '{' } - 1
        }
        l.forEachIndexed { k, m ->
            val n = m.v.size / 6
            val pb = ByteBuffer.allocate(n * 12).order(ByteOrder.LITTLE_ENDIAN); val nb = ByteBuffer.allocate(n * 12).order(ByteOrder.LITTLE_ENDIAN)
            val lo = floatArrayOf(1e9f, 1e9f, 1e9f); val hi = floatArrayOf(-1e9f, -1e9f, -1e9f)
            for (j in 0 until n) for (c in 0..2) { val x = m.v[j * 6 + c]; pb.putFloat(x); nb.putFloat(m.v[j * 6 + 3 + c]); lo[c] = minOf(lo[c], x); hi[c] = maxOf(hi[c], x) }
            val ib = ByteBuffer.allocate(m.i.size * 2).order(ByteOrder.LITTLE_ENDIAN); for (x in m.i) ib.putShort(x)
            val vp = view(pb, 34962); val vn = view(nb, 34962); val vi = view(ib, 34963)
            if (k > 0) { acc.append(','); meshes.append(','); nodes.append(','); mats.append(','); roots.append(',') }
            acc.append("""{"bufferView":$vp,"componentType":5126,"count":$n,"type":"VEC3","min":[${lo.joinToString(",")}],"max":[${hi.joinToString(",")}]},""")
            acc.append("""{"bufferView":$vn,"componentType":5126,"count":$n,"type":"VEC3"},""")
            acc.append("""{"bufferView":$vi,"componentType":5123,"count":${m.i.size},"type":"SCALAR"}""")
            fun lin(c: Int): Float { val s = c / 255f; return if (s <= 0.04045f) s / 12.92f else Math.pow((s + 0.055) / 1.055, 2.4).toFloat() }
            mats.append("""{"pbrMetallicRoughness":{"baseColorFactor":[${lin(m.color shr 16 and 255)},${lin(m.color shr 8 and 255)},${lin(m.color and 255)},1],"metallicFactor":0,"roughnessFactor":0.55}}""")
            meshes.append("""{"primitives":[{"attributes":{"POSITION":$a,"NORMAL":${a + 1}},"indices":${a + 2},"material":$k}]}""")
            nodes.append("""{"mesh":$k}"""); roots.append(k)
            a += 3
        }
        while (bin.size() % 4 != 0) bin.write(0)
        var js = """{"asset":{"version":"2.0","generator":"ALVIMIO Vision"},"scene":0,"scenes":[{"nodes":[$roots]}],"nodes":[$nodes],"meshes":[$meshes],"materials":[$mats],"accessors":[$acc],"bufferViews":[$views],"buffers":[{"byteLength":${bin.size()}}]}"""
        while (js.length % 4 != 0) js += " "
        val jb = js.toByteArray()
        val o = ByteBuffer.allocate(12 + 8 + jb.size + 8 + bin.size()).order(ByteOrder.LITTLE_ENDIAN)
        o.putInt(0x46546C67); o.putInt(2); o.putInt(o.capacity())
        o.putInt(jb.size); o.putInt(0x4E4F534A); o.put(jb)
        o.putInt(bin.size()); o.putInt(0x004E4942); o.put(bin.toByteArray())
        return o.array()
    }
}
