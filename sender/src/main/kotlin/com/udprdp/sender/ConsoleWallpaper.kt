package com.udprdp.sender

import android.graphics.Canvas
import android.graphics.ColorFilter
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

internal enum class ConsoleTheme(
    val id:String,val label:String,val dynamic:Boolean,
    val baseColor:Int,val glowColor:Int,val secondaryColor:Int,
    val tileColor:Int,val focusColor:Int
) {
    GRAY_STATIC("gray_static","Тёмно-серые · статичные",false,0xFF171A1B.toInt(),0xFF414648.toInt(),0xFF2C3133.toInt(),0xFF303638.toInt(),0xFF435452.toInt()),
    GREEN_STATIC("green_static","Тёмно-зелёные · статичные",false,0xFF0A2018.toInt(),0xFF245A40.toInt(),0xFF173B2B.toInt(),0xFF203D30.toInt(),0xFF356449.toInt()),
    GRAY_DYNAMIC("gray_dynamic","Тёмно-серые · динамичные",true,0xFF171A1B.toInt(),0xFF414648.toInt(),0xFF2C3133.toInt(),0xFF303638.toInt(),0xFF435452.toInt()),
    GREEN_DYNAMIC("green_dynamic","Тёмно-зелёные · динамичные",true,0xFF0A2018.toInt(),0xFF245A40.toInt(),0xFF173B2B.toInt(),0xFF203D30.toInt(),0xFF356449.toInt());
    companion object {
        fun fromId(id:String?)=entries.firstOrNull { it.id==id } ?: GREEN_STATIC
    }
}

/** Full-size solid fill or soft ambient lighting, without paths, bitmaps or sharp stripes.
 * Cached radial shaders; no scheduled work for static themes or hidden launcher. */
internal class ConsoleWallpaper(private val theme:ConsoleTheme):Drawable() {
    private val base=Paint().apply { color=theme.baseColor }
    private val glow=Paint(Paint.DITHER_FLAG)
    private val secondary=Paint(Paint.DITHER_FLAG)
    private val glowMatrix=Matrix()
    private val secondaryMatrix=Matrix()
    private var running=false
    private var started=0L
    private var elapsed=0L
    private val tick=Runnable { if(running)invalidateSelf() }

    fun setAnimating(enabled:Boolean) {
        val animate=enabled && theme.dynamic
        if(animate==running)return
        val now=SystemClock.uptimeMillis()
        if(running)elapsed=(elapsed+now-started)%24000L
        running=animate
        if(running)started=now else unscheduleSelf(tick)
        invalidateSelf()
    }
    private fun light(color:Int,radius:Float)=RadialGradient(0f,0f,radius,
        intArrayOf((color and 0x00FFFFFF) or 0x78000000,(color and 0x00FFFFFF) or 0x30000000,color and 0x00FFFFFF),
        floatArrayOf(0f,0.48f,1f),Shader.TileMode.CLAMP)
    override fun onBoundsChange(bounds:Rect) {
        super.onBoundsChange(bounds)
        if(!theme.dynamic)return
        val radius=maxOf(bounds.width(),bounds.height()).coerceAtLeast(1).toFloat()
        glow.shader=light(theme.glowColor,radius*0.8f)
        secondary.shader=light(theme.secondaryColor,radius*0.95f)
    }
    override fun draw(canvas:Canvas) {
        canvas.drawRect(bounds.left.toFloat(),bounds.top.toFloat(),bounds.right.toFloat(),bounds.bottom.toFloat(),base)
        if(!theme.dynamic)return
        val now=SystemClock.uptimeMillis()
        val time=if(running)elapsed+now-started else elapsed
        val phase=(time%24000L)*2.0*Math.PI/24000.0
        val w=bounds.width().toFloat();val h=bounds.height().toFloat()
        val saved=canvas.save()
        canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
        glowMatrix.setTranslate(w*(0.30f+0.38f*sin(phase).toFloat()),h*(0.38f+0.32f*cos(phase).toFloat()))
        glow.shader?.setLocalMatrix(glowMatrix)
        canvas.drawRect(0f,0f,w,h,glow)
        secondaryMatrix.setTranslate(w*(0.65f+0.30f*cos(phase).toFloat()),h*(0.60f+0.32f*sin(phase).toFloat()))
        secondary.shader?.setLocalMatrix(secondaryMatrix)
        canvas.drawRect(0f,0f,w,h,secondary)
        canvas.restoreToCount(saved)
        if(running){unscheduleSelf(tick);scheduleSelf(tick,now+80L)}
    }
    override fun setAlpha(alpha:Int) {}
    override fun setColorFilter(colorFilter:ColorFilter?) {}
    @Suppress("DEPRECATION")
    override fun getOpacity()=PixelFormat.OPAQUE
}
