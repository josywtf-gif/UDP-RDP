package com.udprdp.common

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.Choreographer
import kotlin.math.cos
import kotlin.math.sin

/** Shared idle backdrop. Vsync-driven movement, cached soft gradients and static dithering. */
class AmbientBackground:Drawable() {
    private companion object {
        const val PERIOD_NS=40_000_000_000L
        const val TAU=2.0*Math.PI
        const val GRAIN_SIZE=64

        // Fixed, tiny pseudo-random grain breaks up 8-bit gradient bands without flicker.
        // Generate once for the lifetime of the process; never allocate a full-screen bitmap.
        val grainBitmap by lazy {
            val random=java.util.Random(0x55445052L)
            val pixels=IntArray(GRAIN_SIZE*GRAIN_SIZE) {
                when(random.nextInt(5)) {
                    0 -> 0x02FFFFFF
                    1 -> 0x01FFFFFF
                    2 -> 0x10000000
                    3 -> 0x20000000
                    else -> Color.TRANSPARENT
                }
            }
            Bitmap.createBitmap(pixels,GRAIN_SIZE,GRAIN_SIZE,Bitmap.Config.ARGB_8888)
                .apply { density=Bitmap.DENSITY_NONE }
        }
        fun paint()=Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    }
    private val base=paint()
    private val green=paint()
    private val graphite=paint()
    private val grain=paint().apply {
        shader=BitmapShader(grainBitmap,Shader.TileMode.REPEAT,Shader.TileMode.REPEAT)
        isFilterBitmap=false
    }
    private val greenMatrix=Matrix()
    private val graphiteMatrix=Matrix()
    private var running=false
    private var elapsed=0L
    private var started=0L
    private var framePosted=false
    private val frame=Choreographer.FrameCallback {
        framePosted=false
        if(running && isVisible && callback!=null)invalidateSelf()
    }

    private fun cancelFrame() {
        if(framePosted) {
            Choreographer.getInstance().removeFrameCallback(frame)
            framePosted=false
        }
    }

    fun setAnimating(enabled:Boolean) {
        if(enabled==running)return
        val now=System.nanoTime()
        if(running)elapsed=(elapsed+now-started)%PERIOD_NS
        running=enabled
        if(enabled)started=now else cancelFrame()
        invalidateSelf()
    }

    override fun setVisible(visible:Boolean,restart:Boolean):Boolean {
        val changed=super.setVisible(visible,restart)
        if(!visible)cancelFrame()
        else if(running)invalidateSelf()
        return changed
    }

    override fun onBoundsChange(bounds:Rect) {
        super.onBoundsChange(bounds)
        val w=bounds.width().toFloat().coerceAtLeast(1f)
        val h=bounds.height().toFloat().coerceAtLeast(1f)
        base.shader=LinearGradient(0f,0f,w,h,
            intArrayOf(0xFF080B0A.toInt(),0xFF0C0F0E.toInt(),0xFF070908.toInt()),
            null,Shader.TileMode.CLAMP)
        val radius=maxOf(w,h)*0.90f
        val stops=floatArrayOf(0f,0.18f,0.36f,0.55f,0.72f,0.87f,1f)
        // Gentle falloff with transparent endpoints of the same hue, no sharp outer rim.
        green.shader=RadialGradient(0f,0f,radius,
            intArrayOf(0x88103525.toInt(),0x7B123326,0x60162F25,0x401A2B23,
                0x211A2B23,0x091A2B23,0x001A2B23),
            stops,Shader.TileMode.CLAMP)
        graphite.shader=RadialGradient(0f,0f,radius*0.88f,
            intArrayOf(0x66303634,0x5C2F3533,0x482D3331,0x30292F2D,
                0x18272D2B,0x06272D2B,0x00272D2B),
            stops,Shader.TileMode.CLAMP)
    }

    override fun draw(canvas:Canvas) {
        val w=bounds.width().toFloat()
        val h=bounds.height().toFloat()
        if(w<=0f || h<=0f)return
        val time=if(running)elapsed+System.nanoTime()-started else elapsed
        val phase=(time%PERIOD_NS)*TAU/PERIOD_NS
        val wave=sin(phase).toFloat()
        val cross=cos(phase).toFloat()
        val save=canvas.save()
        canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
        canvas.drawRect(0f,0f,w,h,base)
        greenMatrix.setTranslate(w*(0.30f+0.32f*wave),h*(0.38f+0.27f*cross))
        green.shader?.setLocalMatrix(greenMatrix)
        canvas.drawRect(0f,0f,w,h,green)
        graphiteMatrix.setTranslate(w*(0.65f+0.26f*cross),h*(0.60f+0.27f*wave))
        graphite.shader?.setLocalMatrix(graphiteMatrix)
        canvas.drawRect(0f,0f,w,h,graphite)
        canvas.drawRect(0f,0f,w,h,grain)
        canvas.restoreToCount(save)
        // Only one outstanding callback. No timer, polling or updates while streaming.
        if(running && isVisible && callback!=null && !framePosted) {
            framePosted=true
            Choreographer.getInstance().postFrameCallback(frame)
        }
    }

    override fun setAlpha(alpha:Int) {}
    override fun setColorFilter(colorFilter:ColorFilter?) {}
    @Suppress("DEPRECATION")
    override fun getOpacity()=PixelFormat.OPAQUE
}
