package com.alvimio.vision

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.*

/** Walks a camera through a drawn room and checks that a window stays where it is. */
class RoomTest {
    private fun hash(x:Int,y:Int,s:Int):Float{var h=x*374761393+y*668265263+s*1442695041;h=(h xor (h ushr 13))*1274126177;return ((h xor (h ushr 16)) and 0xffff)/65535f}
    private fun noise(x:Float,y:Float,s:Int):Float{val i=floor(x).toInt();val j=floor(y).toInt();val f=x-i;val g=y-j;val a=f*f*(3-2*f);val b=g*g*(3-2*g);return (hash(i,j,s)*(1-a)+hash(i+1,j,s)*a)*(1-b)+(hash(i,j+1,s)*(1-a)+hash(i+1,j+1,s)*a)*b}
    private fun wall(x:Float,y:Float,s:Int,plain:Float):Float{ // plain walls with some furniture-like patches
      val big=noise(x*1.3f,y*1.3f,s); val t=noise(x*9,y*9,s+1)*.6f+noise(x*23,y*23,s+2)*.4f
      val on=if(big>plain)1f else 0.12f; return 110+60*(big-.5f)+on*150*(t-.5f)}
    private fun render(c:V3,q:Quat,tx:Float,ty:Float,out:ByteArray,rnd:Random,plain:Float,hand:FloatArray?){
      for(j in 0 until 240)for(i in 0 until 320){ val d=q.rot(V3((i-160)/160f*tx,-(j-120)/120f*ty,-1f)); var t=1e9f;var s=0;var a=0f;var b=0f
        fun hit(n:Float,o:Float,lo:Float,hi:Float,k:Int){ val l=if(n>0)(hi-o)/n else if(n<0)(lo-o)/n else 1e9f; if(l<t){t=l;s=k*2+(if(n>0)1 else 0)} }
        hit(d.x,c.x,-2f,2f,1);hit(d.y,c.y,-1.4f,1.2f,2);hit(d.z,c.z,-2.5f,2.5f,3)
        val p=c+d*t; when(s/2){1->{a=p.z;b=p.y};2->{a=p.x;b=p.z};else->{a=p.x;b=p.y}}
        var v=wall(a,b,s*10,plain)
        if(hand!=null){val hx=(i-hand[0])/45;val hy=(j-hand[1])/55; if(hx*hx+hy*hy<1)v=150+40*noise(hx*4,hy*4,77)}
        out[j*320+i]=(v+rnd.nextGaussian().toFloat()*2.5f).coerceIn(0f,255f).toInt().toByte()}}

    /** Returns how far (in points of a 2400 wide screen) the window was off: at most, and at the end. */
    private fun walk(sec: Float, gyro: Boolean, p: (Float) -> V3, r: (Float) -> Quat, hand: Boolean = false): Pair<Float, Float> {
        val tx = .62f; val ty = .465f; val win = V3(0f, 0f, -1.25f)
        val rnd = Random(5); val b = ByteArray(320 * 240); val k = RoomTracker(); var most = 0f; var e = 0f; var bias = 0f
        for (f in 0 until (sec * 30).toInt()) {
            val t = f / 30f; bias += 0.0025f / 30
            val h = if (hand && t > 1) floatArrayOf(160 + 90 * sin(t * 2.2f), 130 + 40 * cos(t * 1.7f)) else null
            render(p(t), r(t), tx, ty, b, rnd, .45f, h)
            k.picture(b, 320, 240, 320, false)
            k.ignore(if (h == null) emptyList() else listOf(floatArrayOf((h[0] - 47) / 320, (h[1] - 57) / 240, (h[0] + 47) / 320, (h[1] + 57) / 240)))
            k.track(tx, ty, if (gyro) (Quat.axis(V3(0f, 1f, 0f), bias) * r(t)).norm() else null, (f + 1) * 33_333_333L)
            fun at(c: V3, q: Quat): FloatArray { val y = q.inv().rot(win - c); return floatArrayOf(y.x / -y.z / tx * 1200, y.y / -y.z / tx * 1200) }
            val a = at(p(t), r(t)); val m = at(k.pos, k.q); e = hypot(a[0] - m[0], a[1] - m[1]); if (f > 3) most = max(most, e)
        }
        return most to e
    }

    private fun up(t: Float, a: Float, b: Float): Float { val k = ((t - a) / (b - a)).coerceIn(0f, 1f); return k * k * (3 - 2 * k) }
    private val shake = { t: Float -> Quat.axis(V3(0f, 1f, 0f), .01f * sin(t * 1.3f)) }

    @Test fun standingStillTheWindowStands() {
        for (g in listOf(true, false)) { val (m, _) = walk(5f, g, { t -> V3(.003f * sin(t * 2), 0f, 0f) }, shake, hand = g); assertTrue("gyro=$g off by $m", m < 14f) }
    }

    @Test fun walkingAwayAndBackItIsAtTheSamePlace() {
        val (_, e) = walk(6f, true, { t -> V3(.8f * (up(t, .5f, 2.5f) - up(t, 3f, 5f)), 0f, 0f) }, shake)
        assertTrue("off by $e", e < 25f)
    }

    @Test fun turningWithoutGyro() {
        val (_, e) = walk(6f, false, { V3() }, { t -> Quat.axis(V3(0f, 1f, 0f), .7f * (up(t, .5f, 2.5f) - up(t, 3f, 5f))) })
        assertTrue("off by $e", e < 30f)
    }
}
