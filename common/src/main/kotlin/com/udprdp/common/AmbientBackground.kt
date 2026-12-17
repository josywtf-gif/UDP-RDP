package com.udprdp.common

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
import android.os.SystemClock
import kotlin.math.cos
import kotlin.math.sin

/** Subtle ambient backdrop: cached shaders, at most 20 updates/s, no work while streaming. */
class AmbientBackground:Drawable() {
    private val base=Paint()
    private val green=Paint()
    private val graphite=Paint()
    private val greenMatrix=Matrix()
    private val graphiteMatrix=Matrix()
    private var running=false
    private var elapsed=0L
    private var started=0L
    private val tick=Runnable { if(running)invalidateSelf() }

    fun setAnimating(enabled:Boolean) {
        if(enabled==running)return
        val now=SystemClock.uptimeMillis()
        if(running)elapsed=(elapsed+now-started)%24000L
        running=enabled
        if(enabled)started=now
        else unscheduleSelf(tick)
        invalidateSelf()
    }

    override fun onBoundsChange(bounds:Rect) {
        super.onBoundsChange(bounds)
        val w=bounds.width().toFloat().coerceAtLeast(1f)
        val h=bounds.height().toFloat().coerceAtLeast(1f)
        base.shader=LinearGradient(0f,0f,w,h,
            if(Ui.isLight)intArrayOf(0xFFF2F6F3.toInt(),0xFFE8F0EB.toInt(),0xFFFAFCFA.toInt())
            else intArrayOf(0xFF080B0A.toInt(),0xFF0C0F0E.toInt(),0xFF070908.toInt()),
            null,Shader.TileMode.CLAMP)
        val radius=maxOf(w,h)*0.82f
        green.shader=RadialGradient(0f,0f,radius,
            if(Ui.isLight)intArrayOf(0x665DAE83,0x2264B48D,Color.TRANSPARENT)
            else intArrayOf(0x88103525.toInt(),0x441A2B23,Color.TRANSPARENT),
            floatArrayOf(0f,0.42f,1f),Shader.TileMode.CLAMP)
        graphite.shader=RadialGradient(0f,0f,radius*0.85f,
            if(Ui.isLight)intArrayOf(0x66C7D9D0,0x22B7C9BF,Color.TRANSPARENT)
            else intArrayOf(0x66303634,0x28272D2B,Color.TRANSPARENT),
            null,Shader.TileMode.CLAMP)
    }

    override fun draw(canvas:Canvas) {
        val now=SystemClock.uptimeMillis()
        val time=if(running)elapsed+now-started else elapsed
        val phase=(time%24000L)*2.0*Math.PI/24000.0
        val w=bounds.width().toFloat()
        val h=bounds.height().toFloat()
        val save=canvas.save()
        canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
        canvas.drawRect(0f,0f,w,h,base)
        greenMatrix.setTranslate(w*(0.30f+0.38f*sin(phase).toFloat()),h*(0.38f+0.32f*cos(phase).toFloat()))
        green.shader?.setLocalMatrix(greenMatrix)
        canvas.drawRect(0f,0f,w,h,green)
        graphiteMatrix.setTranslate(w*(0.65f+0.30f*cos(phase).toFloat()),h*(0.60f+0.32f*sin(phase).toFloat()))
        graphite.shader?.setLocalMatrix(graphiteMatrix)
        canvas.drawRect(0f,0f,w,h,graphite)
        canvas.restoreToCount(save)
        if(running) {
            unscheduleSelf(tick)
            scheduleSelf(tick,now+50L)
        }
    }

    override fun setAlpha(alpha:Int) {}
    override fun setColorFilter(colorFilter:ColorFilter?) {}
    @Suppress("DEPRECATION")
    override fun getOpacity()=PixelFormat.OPAQUE
}
