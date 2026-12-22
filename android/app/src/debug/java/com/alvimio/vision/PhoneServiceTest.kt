package com.alvimio.vision

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Looper
import android.view.MotionEvent
import java.io.File
import kotlin.system.exitProcess

/** Debug only. Runs the phone helper from a computer's shell on the test emulator, without Shizuku. */
object PhoneServiceTest {
    @JvmStatic fun main(a: Array<String>) {
        @Suppress("DEPRECATION") Looper.prepareMainLooper()
        val r = ImageReader.newInstance(810, 1440, PixelFormat.RGBA_8888, 3)
        fun shot(n: String) {
            val i = r.acquireLatestImage()
            if (i == null) { println("$n: no picture"); return }
            val p = i.planes[0]; val b = Bitmap.createBitmap(p.rowStride / 4, 1440, Bitmap.Config.ARGB_8888); b.copyPixelsFromBuffer(p.buffer); i.close()
            File("/data/local/tmp/$n.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }; println("$n: ok")
        }
        try {
            val s = PhoneService()
            println("display " + s.open(r.surface, 810, 1440, 320))
            println("launch [" + s.launch(a[0]) + "]")
            Thread.sleep(6000); shot("phone1")
            val y = a.getOrNull(1)?.toFloat() ?: 420f
            s.touch(MotionEvent.ACTION_DOWN, 400f, y); Thread.sleep(60); s.touch(MotionEvent.ACTION_UP, 400f, y)
            Thread.sleep(3500); shot("phone2")
            println("text " + s.text("wifi")); Thread.sleep(2000); shot("phone3")
            s.key(4); Thread.sleep(1500); shot("phone4"); s.close()
        } catch (e: Throwable) { e.printStackTrace(System.out) }
        exitProcess(0)
    }
}
