package com.alvimio.vision

import android.graphics.Canvas
import android.graphics.PorterDuff
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicInteger

fun floats(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
fun floats(a: FloatArray): FloatBuffer = floats(a.size).apply { put(a); position(0) }

class Prog(vs: String, fs: String) {
    val id: Int
    private val loc = HashMap<String, Int>()

    init {
        val v = sh(GLES30.GL_VERTEX_SHADER, vs); val f = sh(GLES30.GL_FRAGMENT_SHADER, fs)
        id = GLES30.glCreateProgram()
        GLES30.glAttachShader(id, v); GLES30.glAttachShader(id, f)
        GLES30.glLinkProgram(id)
        val ok = IntArray(1); GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("link: " + GLES30.glGetProgramInfoLog(id))
        GLES30.glDeleteShader(v); GLES30.glDeleteShader(f)
    }

    private fun sh(t: Int, src: String): Int {
        val s = GLES30.glCreateShader(t)
        GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
        val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) { val l = GLES30.glGetShaderInfoLog(s); Log.e("Gl", l + "\n" + src); throw RuntimeException("shader: $l") }
        return s
    }

    fun use() = GLES30.glUseProgram(id)
    fun u(n: String): Int = loc.getOrPut(n) { GLES30.glGetUniformLocation(id, n) }
    fun m4(n: String, m: FloatArray) = GLES30.glUniformMatrix4fv(u(n), 1, false, m, 0)
    fun f(n: String, x: Float) = GLES30.glUniform1f(u(n), x)
    fun f(n: String, x: Float, y: Float) = GLES30.glUniform2f(u(n), x, y)
    fun f(n: String, x: Float, y: Float, z: Float) = GLES30.glUniform3f(u(n), x, y, z)
    fun f(n: String, x: Float, y: Float, z: Float, w: Float) = GLES30.glUniform4f(u(n), x, y, z, w)
    fun i(n: String, x: Int) = GLES30.glUniform1i(u(n), x)
    fun color(n: String, c: Int, a: Float = 1f) = f(n, (c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f, a)
}

fun newOes(): Int {
    val t = IntArray(1)
    GLES30.glGenTextures(1, t, 0)
    GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, t[0])
    for (k in intArrayOf(GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_TEXTURE_MAG_FILTER)) GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, k, GLES30.GL_LINEAR)
    for (k in intArrayOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T)) GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, k, GLES30.GL_CLAMP_TO_EDGE)
    return t[0]
}

/**
 * A texture that something else draws into: a web page, the camera, a phone app or our own Canvas.
 * Frames go straight to the GPU, nothing is copied. Create, update and free it on the GL thread.
 */
class ExtTex(w: Int, h: Int, handler: Handler) {
    val id = newOes()
    val st = SurfaceTexture(id)
    val surface: Surface
    val m = FloatArray(16).also { M4.id(it) }
    private val pending = AtomicInteger(0)
    var ready = false
        private set

    init {
        st.setDefaultBufferSize(w, h)
        st.setOnFrameAvailableListener({ pending.incrementAndGet() }, handler)
        surface = Surface(st)
    }

    /** True when there was a new frame. */
    fun update(): Boolean {
        var n = pending.getAndSet(0)
        if (n == 0) return false
        while (n-- > 0) try { st.updateTexImage() } catch (e: Exception) { Log.w("ExtTex", "update: ${e.message}"); return false }
        st.getTransformMatrix(m)
        ready = true
        return true
    }

    fun bind(unit: Int = 0) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
    }

    fun free() {
        try { surface.release(); st.release() } catch (_: Exception) {}
        GLES30.glDeleteTextures(1, intArrayOf(id), 0)
    }
}

/** Our own drawing (buttons, keyboard, messages) on a texture. Redrawn only when something changes. */
class CanvasTex(val w: Int, val h: Int, handler: Handler, private val gpu: Boolean = true) {
    val tex = ExtTex(w, h, handler)

    fun draw(f: (Canvas) -> Unit) {
        val c = try { if (gpu) tex.surface.lockHardwareCanvas() else tex.surface.lockCanvas(null) } catch (e: Exception) { Log.w("CanvasTex", "lock: ${e.message}"); return }
        try { c.drawColor(0, PorterDuff.Mode.CLEAR); f(c) } finally { tex.surface.unlockCanvasAndPost(c) }
    }
}

/** A mesh on the GPU. */
class GlMesh(m: Mesh) {
    private val b = IntArray(3)
    private val n = m.i.size
    private val paint = m.c != null

    init {
        GLES30.glGenBuffers(3, b, 0)
        m.c?.let { c ->
            val d = ByteBuffer.allocateDirect(c.size * 4).order(ByteOrder.nativeOrder())
            for (x in c) { d.put((x shr 16).toByte()); d.put((x shr 8).toByte()); d.put(x.toByte()); d.put((x ushr 24).toByte()) }
            d.position(0); GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[2]); GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, c.size * 4, d, GLES30.GL_STATIC_DRAW)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, m.v.size * 4, floats(m.v), GLES30.GL_STATIC_DRAW)
        val ib = ByteBuffer.allocateDirect(n * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply { put(m.i); position(0) }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, b[1])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, n * 2, ib, GLES30.GL_STATIC_DRAW)
        unbind()
    }

    fun draw() {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, b[1])
        GLES30.glEnableVertexAttribArray(0); GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 24, 0)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 24, 12)
        if (paint) { GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[2]); GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 4, GLES30.GL_UNSIGNED_BYTE, true, 4, 0) } else GLES30.glVertexAttrib4f(2, 0f, 0f, 0f, 0f)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, n, GLES30.GL_UNSIGNED_SHORT, 0)
        GLES30.glDisableVertexAttribArray(1); GLES30.glDisableVertexAttribArray(2)
        unbind()
    }

    private fun unbind() { GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0); GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0) }
    fun free() = GLES30.glDeleteBuffers(3, b, 0)
}

/** The picture of one hand on the GPU. */
class HandPic {
    private val t = IntArray(2)
    private var last: Cut? = null
    private var lastNs = 0L
    val corner = FloatArray(8)
    var kx = 0f; var ky = 0f; var gx = 0f; var gy = 0f

    init {
        GLES30.glGenTextures(2, t, 0)
        for (i in 0..1) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[i])
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, if (i == 0) GLES30.GL_RGBA8 else GLES30.GL_RGBA16F, if (i == 0) Cut.MAX_W else Cut.GRID, if (i == 0) Cut.MAX_H else Cut.GRID)
            for (k in intArrayOf(GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_TEXTURE_MAG_FILTER)) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, k, GLES30.GL_LINEAR)
            for (k in intArrayOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T)) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, k, GLES30.GL_CLAMP_TO_EDGE)
        }
    }

    /** [ns] tells one use of the same buffer from the next. */
    fun load(c: Cut, ns: Long) {
        if (c === last && ns == lastNs) return
        last = c; lastNs = ns
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        c.color.position(0); GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, c.w, c.h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, c.color)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[1])
        c.edge.position(0); GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, c.gw, c.gh, GLES30.GL_RGBA, GLES30.GL_FLOAT, c.edge)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        kx = c.w.toFloat() / Cut.MAX_W; ky = c.h.toFloat() / Cut.MAX_H; gx = c.gw.toFloat() / Cut.GRID; gy = c.gh.toFloat() / Cut.GRID
    }

    fun bind() {
        for (i in 0..1) { GLES30.glActiveTexture(GLES30.GL_TEXTURE1 + i); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[i]) }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }
}

object Shaders {
    /** Camera picture. uA maps screen (-1..1) to the camera texture. uS shrinks the picture for the VR box view. */
    const val BG_V = """#version 300 es
layout(location=0) in vec2 p; uniform mat4 uT; uniform vec3 uA0; uniform vec3 uA1; uniform vec2 uS; out vec2 uv; out vec2 raw;
void main(){ vec3 n=vec3(p*uS,1.0); raw=vec2(dot(uA0,n),dot(uA1,n)); uv=(uT*vec4(raw,0.0,1.0)).xy; gl_Position=vec4(p,0.9999,1.0); }"""
    const val BG_F = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float; uniform samplerExternalOES t; uniform float uDim; in highp vec2 uv; in highp vec2 raw; out vec4 o;
void main(){ float e=step(0.0,raw.x)*step(raw.x,1.0)*step(0.0,raw.y)*step(raw.y,1.0); o=vec4(texture(t,uv).rgb*uDim*e,1.0); }"""

    /** A window picture. The round corners belong to the whole window: uSize is all of it, uPart this part, uOff where it is, in metres. */
    const val WIN_V = """#version 300 es
layout(location=0) in vec2 p; uniform mat4 uMVP; uniform mat4 uT; uniform vec2 uPart; uniform vec2 uOff; out vec2 uv; out vec2 l;
void main(){ l=p*0.5*uPart+uOff; uv=(uT*vec4(p*0.5+0.5,0.0,1.0)).xy; gl_Position=uMVP*vec4(p*0.5,0.0,1.0); }"""
    const val WIN_F = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float; uniform samplerExternalOES t; uniform highp vec2 uSize; uniform highp float uR; uniform float uA; uniform float uMix; uniform vec4 uC; uniform float uOwn; uniform float uAA;
in highp vec2 uv; in highp vec2 l; out vec4 o;
void main(){ highp vec2 q=abs(l)-uSize*0.5+uR; highp float d=length(max(q,0.0))+min(max(q.x,q.y),0.0)-uR; highp float w=fwidth(d); float m=1.0-smoothstep(-w,w,d);
 vec4 c; if(uAA>0.5){ highp vec2 dx=dFdx(uv); highp vec2 dy=dFdy(uv); c=0.25*(texture(t,uv+dx*0.125+dy*0.375)+texture(t,uv-dx*0.375+dy*0.125)+texture(t,uv-dx*0.125-dy*0.375)+texture(t,uv+dx*0.375-dy*0.125)); } else c=texture(t,uv);
 float ca=mix(1.0,c.a,uOwn); vec3 k=uOwn>0.5&&c.a>0.001?c.rgb/c.a:c.rgb; k=mix(k,uC.rgb,uMix); float a=mix(ca,uC.a,uMix)*m*uA; if(a<0.004) discard; o=vec4(k,a); }"""

    /** Border, glow and corner handles around a window. */
    const val FRAME_V = """#version 300 es
layout(location=0) in vec2 p; uniform mat4 uMVP; uniform vec2 uSize; uniform float uM; out vec2 l;
void main(){ l=p*(uSize*0.5+uM); gl_Position=uMVP*vec4(l,0.0,1.0); }"""
    const val FRAME_F = """#version 300 es
precision highp float; uniform vec2 uSize; uniform float uR; uniform float uM; uniform vec4 uC; uniform float uGlow; uniform vec3 uHot; uniform float uGrip; in vec2 l; out vec4 o;
float box(vec2 p, vec2 h, float r){ vec2 q=abs(p)-h+r; return length(max(q,0.0))+min(max(q.x,q.y),0.0)-r; }
void main(){ float d=box(l,uSize*0.5,uR); float w=fwidth(d);
 float line=(1.0-smoothstep(uM*0.03,uM*0.03+w,abs(d)));
 float g=d>0.0?exp(-d/uM*4.5)*uGlow:0.0;
 float arc=0.0; float off=uM*0.28;
 if(uHot.z>0.5){ float dd=abs(d-off); float th=uM*0.075; vec2 a=l/(uSize*0.5);
  float zone= uHot.x==0.0&&uHot.y==0.0 ? smoothstep(0.62,0.8,abs(a.x))*smoothstep(0.62,0.8,abs(a.y)) : uHot.y==0.0 ? step(0.0,a.x*uHot.x)*(1.0-smoothstep(0.35,0.45,abs(a.y))) : smoothstep(0.55,0.7,a.x*uHot.x)*smoothstep(0.5,0.65,a.y*uHot.y);
  arc=(1.0-smoothstep(th,th+w,dd))*zone; }
 vec2 gp=l-vec2(0.0,-uSize.y*0.5-uM*0.42); float grip=(1.0-smoothstep(0.0,w*1.5,box(gp,vec2(clamp(uSize.x*0.1,uM*0.5,uM*1.4),uM*0.07),uM*0.07)))*uGrip;
 float a=max(max(line*0.4,g*0.5),max(arc,grip*0.95)); vec3 c=mix(uC.rgb,vec3(1.0),max(arc*0.6,grip)); if(a<0.004) discard; o=vec4(c,a*uC.a); }"""

    /**
     * Your real hand in front of the windows. The colours come from the same picture that the hand AI saw, so the edge always fits.
     * A resting hand takes them from the live camera picture, which is sharper. e holds the edge, see Cutout.
     */
    const val HAND_V = """#version 300 es
uniform vec4 uP[2]; uniform vec2 uS; uniform float uZ; uniform vec4 uK; uniform vec3 uA0; uniform vec3 uA1; uniform mat4 uT; out vec2 uv; out vec2 ug; out vec2 ul;
void main(){ vec2 q=vec2(float(gl_VertexID&1),float(gl_VertexID>>1)); vec4 r=q.y<0.5?uP[0]:uP[1]; vec2 p=q.x<0.5?r.xy:r.zw; uv=q*uK.xy; ug=q*uK.zw;
 vec3 n=vec3(p,1.0); ul=(uT*vec4(dot(uA0,n),dot(uA1,n),0.0,1.0)).xy; gl_Position=vec4(p/uS,uZ,1.0); }"""
    const val HAND_F = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float; uniform samplerExternalOES t; uniform sampler2D c; uniform sampler2D e; uniform float uLive; uniform float uDim; uniform float uA; uniform vec2 uPx; in vec2 uv; in vec2 ug; in vec2 ul; out vec4 o;
void main(){ vec3 k=texture(c,uv).rgb; vec4 g=texture(e,ug); float a=smoothstep(0.32,0.72,dot(g.rgb,k)+g.a)*uA; if(a<0.01) discard;
 vec3 s=k*1.8-0.2*(texture(c,uv+vec2(uPx.x,0.0)).rgb+texture(c,uv-vec2(uPx.x,0.0)).rgb+texture(c,uv+vec2(0.0,uPx.y)).rgb+texture(c,uv-vec2(0.0,uPx.y)).rgb);
 if(uLive>0.01) s=mix(s,texture(t,ul).rgb,uLive); o=vec4(clamp(s,0.0,1.0)*uDim,a); }"""

    /** Rounded sticks: the glowing hand lines, and the made-up hand of the tests. */
    const val CAP_V = """#version 300 es
layout(location=0) in vec4 p; layout(location=1) in vec3 q; uniform vec2 uS; uniform vec3 uA0; uniform vec3 uA1; uniform mat4 uT; out vec3 c; out vec2 uv; out float r;
void main(){ c=q; r=p.w; vec3 n=vec3(p.xy,1.0); uv=(uT*vec4(dot(uA0,n),dot(uA1,n),0.0,1.0)).xy; gl_Position=vec4(p.xy/uS,p.z,1.0); }"""
    const val CAP_F = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float; uniform samplerExternalOES t; uniform vec4 uC; uniform float uCam; uniform float uSoft; uniform float uDim; in vec3 c; in vec2 uv; in float r; out vec4 o;
void main(){ float x=c.x<0.0?c.x:max(0.0,c.x-c.z); float d=length(vec2(x,c.y)); float a=1.0-smoothstep(1.0-uSoft,1.0,d); if(a<0.01) discard;
 vec3 k=uCam>0.5?texture(t,uv).rgb*uDim:uC.rgb; o=vec4(k,a*uC.a); }"""

    /** Cursor and progress ring that always faces you. */
    const val CUR_V = """#version 300 es
layout(location=0) in vec2 p; uniform mat4 uVP; uniform vec3 uP; uniform vec3 uR; uniform vec3 uU; uniform float uK; out vec2 l;
void main(){ l=p; gl_Position=uVP*vec4(uP+(uR*p.x+uU*p.y)*uK,1.0); }"""
    const val CUR_F = """#version 300 es
precision mediump float; uniform vec4 uC; uniform float uRad; uniform float uFill; uniform float uProg; in vec2 l; out vec4 o;
void main(){ float d=length(l); float w=fwidth(d); float ring=1.0-smoothstep(0.06,0.06+w,abs(d-uRad)); float in_=(1.0-smoothstep(uRad-w,uRad,d))*uFill;
 float sh=(1.0-smoothstep(0.05,0.2,abs(d-uRad)))*0.35; float an=atan(l.x,l.y)/6.28318; if(an<0.0) an+=1.0; float pr=(1.0-smoothstep(0.07,0.07+w,abs(d-0.86)))*step(an,uProg)*step(0.001,uProg);
 float a=max(max(ring,in_),pr); vec3 c=mix(vec3(0.0),uC.rgb,min(1.0,a*1.4)); a=max(a,sh); if(a<0.01) discard; o=vec4(c,a*uC.a); }"""

    /** Studio shapes: light from the upper right, a little sky in the edges, and a shine. Parts can have their own colour. */
    const val OBJ_V = """#version 300 es
layout(location=0) in vec3 p; layout(location=1) in vec3 n; layout(location=2) in vec4 k; uniform mat4 uVP; uniform mat4 uM; uniform vec3 uInv; out vec3 vn; out vec3 wp; out vec4 vk;
void main(){ vk=k; vec4 w=uM*vec4(p,1.0); wp=w.xyz; vn=mat3(uM)*(n*uInv); gl_Position=uVP*w; }"""
    const val OBJ_F = """#version 300 es
precision mediump float; uniform vec4 uC; uniform highp vec3 uE; uniform float uHi; in vec3 vn; in highp vec3 wp; in vec4 vk; out vec4 o;
void main(){ vec3 n=normalize(vn); vec3 v=normalize(uE-wp); if(dot(n,v)<0.0) n=-n; vec3 L=normalize(vec3(0.45,0.8,0.55)); vec3 c=mix(uC.rgb,vk.rgb,vk.a); c*=c;
 float d=max(dot(n,L),0.0); float s=0.5+0.5*n.y; vec3 e=mix(vec3(0.16,0.14,0.13),vec3(0.42,0.47,0.55),s); float f=pow(1.0-max(dot(n,v),0.0),4.0);
 vec3 r=reflect(-v,n); float sky=smoothstep(-0.1,0.7,r.y); float sp=pow(max(dot(n,normalize(L+v)),0.0),70.0);
 vec3 x=c*(e+d*vec3(1.05,1.0,0.92))+vec3(0.9,0.96,1.0)*sky*(0.025+0.3*f)+vec3(0.55*sp)+uHi*vec3(0.05,0.09,0.11); o=vec4(sqrt(x/(x*0.35+0.72)),uC.a); }"""

    /** Night sky room and floor grid. */
    const val STAR_V = """#version 300 es
layout(location=0) in vec4 p; uniform mat4 uVP; uniform vec3 uE; uniform float uPx; out float b;
void main(){ gl_Position=uVP*vec4(uE+p.xyz*30.0,1.0); gl_PointSize=p.w*uPx; b=p.w; }"""
    const val STAR_F = """#version 300 es
precision mediump float; uniform float uA; in float b; out vec4 o; void main(){ float d=length(gl_PointCoord-0.5); o=vec4(0.82,0.92,1.0,(1.0-smoothstep(0.1,0.5,d))*uA); }"""
    /** Glowing dots on what the app remembers of the room. */
    const val DOT_V = """#version 300 es
layout(location=0) in vec3 p; uniform mat4 uVP; uniform vec3 uO; uniform float uPx; out float b;
void main(){ gl_Position=uVP*vec4(p+uO,1.0); float s=uPx*13.0/max(gl_Position.w,0.6); gl_PointSize=clamp(s,uPx*2.2,uPx*13.0); b=clamp(1.25-gl_Position.w*0.12,0.35,1.0); }"""
    const val DOT_F = """#version 300 es
precision mediump float; uniform float uA; in float b; out vec4 o; void main(){ float d=length(gl_PointCoord-0.5)*2.0; float k=(1.0-smoothstep(0.25,0.5,d))+(1.0-smoothstep(0.2,1.0,d))*0.45; o=vec4(mix(vec3(0.25,0.85,1.0),vec3(1.0),1.0-smoothstep(0.0,0.35,d)),min(1.0,k)*uA*b); }"""
    const val SKY_V = """#version 300 es
layout(location=0) in vec2 p; uniform vec3 uF; uniform vec3 uR; uniform vec3 uU; out vec3 d; void main(){ d=uF+uR*p.x+uU*p.y; gl_Position=vec4(p,0.9998,1.0); }"""
    const val SKY_F = """#version 300 es
precision highp float; uniform float uA; uniform float uH; in vec3 d; out vec4 o;
void main(){ vec3 n=normalize(d); vec3 c=mix(vec3(0.015,0.02,0.07),vec3(0.05,0.03,0.13),smoothstep(-0.2,0.9,n.y)); c+=vec3(0.05,0.22,0.32)*exp(-abs(n.y)*9.0);
 if(n.y<-0.02){ vec2 g=n.xz/(-n.y)*uH; vec2 w=fwidth(g); vec2 a=abs(fract(g)-0.5); vec2 k=smoothstep(0.5-w*1.5,vec2(0.5),a); float fade=exp(-length(g)*0.16); c+=vec3(0.1,0.45,0.6)*max(k.x,k.y)*fade; }
 o=vec4(c,uA); }"""
}
