package com.udprdp.sender

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import kotlin.math.sin

internal enum class ConsoleTheme(
    val id:String,val label:String,val dynamic:Boolean,
    val baseColor:Int,val shadeColor:Int,val ribbonColor:Int,val lightColor:Int,
    val tileColor:Int,val focusColor:Int
) {
    GRAY_STATIC("gray_static","Тёмно-серые · статичные",false,0xFF131719.toInt(),0xFF262C2F.toInt(),0xFF343D40.toInt(),0xFF565F62.toInt(),0xFF303638.toInt(),0xFF435452.toInt()),
    GREEN_STATIC("green_static","Тёмно-зелёные · статичные",false,0xFF071A13.toInt(),0xFF102C20.toInt(),0xFF1E4633.toInt(),0xFF31654A.toInt(),0xFF203D30.toInt(),0xFF356449.toInt()),
    GRAY_DYNAMIC("gray_dynamic","Тёмно-серые · динамичные",true,0xFF131719.toInt(),0xFF262C2F.toInt(),0xFF343D40.toInt(),0xFF565F62.toInt(),0xFF303638.toInt(),0xFF435452.toInt()),
    GREEN_DYNAMIC("green_dynamic","Тёмно-зелёные · динамичные",true,0xFF071A13.toInt(),0xFF102C20.toInt(),0xFF1E4633.toInt(),0xFF31654A.toInt(),0xFF203D30.toInt(),0xFF356449.toInt());
    companion object {
        fun fromId(id:String?)=entries.firstOrNull { it.id==id } ?: GREEN_STATIC
    }
}

/** Cached gradients and paths. No bitmaps, timer thread or per-frame allocations.
 * Dynamic themes update at most 12.5 times/s, only while the UI is visible. */
internal class ConsoleWallpaper(private val theme:ConsoleTheme):Drawable() {
    private val base=Paint()
    private val ribbon=Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim=Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow=Paint()
    private val top=Path()
    private val bottom=Path()
    private val transform=Matrix()
    private var running=false
    private var started=0L
    private var elapsed=0L
    private val tick=Runnable { if(running)invalidateSelf() }
    fun setAnimating(enabled:Boolean) {
        val animate=enabled && theme.dynamic
        if(animate==running)return
        val now=SystemClock.uptimeMillis()
        if(running)elapsed=(elapsed+now-started)%30000L
        running=animate
        if(running)started=now else unscheduleSelf(tick)
        invalidateSelf()
    }
    override fun onBoundsChange(bounds:Rect) {
        super.onBoundsChange(bounds)
        val w=bounds.width().toFloat().coerceAtLeast(1f)
        val h=bounds.height().toFloat().coerceAtLeast(1f)
        base.shader=LinearGradient(0f,0f,w,h,intArrayOf(theme.baseColor,theme.shadeColor,theme.baseColor),null,Shader.TileMode.CLAMP)
        ribbon.shader=LinearGradient(0f,0f,w,h,intArrayOf(theme.ribbonColor,theme.shadeColor,theme.baseColor),null,Shader.TileMode.CLAMP)
        rim.shader=LinearGradient(0f,h,w,0f,intArrayOf(theme.lightColor,theme.ribbonColor,theme.shadeColor),null,Shader.TileMode.CLAMP)
        glow.shader=RadialGradient(0f,0f,maxOf(w,h)*0.7f,intArrayOf((theme.lightColor and 0x00FFFFFF) or 0x50000000,0x00000000),null,Shader.TileMode.CLAMP)
        top.reset();top.moveTo(w*0.25f,-h*0.16f)
        top.cubicTo(w*0.37f,h*0.39f,w*0.81f,-h*0.08f,w*1.14f,h*0.31f)
        top.lineTo(w*1.14f,-h*0.16f);top.close()
        bottom.reset();bottom.moveTo(-w*0.14f,h*0.36f)
        bottom.cubicTo(w*0.04f,h*0.98f,w*0.61f,h*0.61f,w*0.98f,h*1.16f)
        bottom.lineTo(-w*0.14f,h*1.16f);bottom.close()
    }
    override fun draw(canvas:Canvas) {
        val now=SystemClock.uptimeMillis()
        val time=if(running)elapsed+now-started else elapsed
        val phase=(time%30000L)*2.0*Math.PI/30000.0
        val w=bounds.width().toFloat();val h=bounds.height().toFloat()
        val saved=canvas.save()
        canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
        canvas.drawRect(0f,0f,w,h,base)
        val drift=if(theme.dynamic)sin(phase).toFloat() else 0f
        val s=canvas.save()
        canvas.translate(w*0.022f*drift,h*0.035f*drift)
        canvas.drawPath(top,ribbon)
        canvas.translate(w*0.018f,-h*0.05f)
        canvas.drawPath(top,rim)
        canvas.restoreToCount(s)
        val b=canvas.save()
        canvas.translate(-w*0.018f*drift,h*0.025f*drift)
        canvas.drawPath(bottom,ribbon)
        canvas.translate(-w*0.018f,h*0.06f)
        canvas.drawPath(bottom,rim)
        canvas.restoreToCount(b)
        transform.setTranslate(w*(0.15f+0.12f*drift),h*0.85f)
        glow.shader?.setLocalMatrix(transform)
        canvas.drawRect(0f,0f,w,h,glow)
        canvas.restoreToCount(saved)
        if(running){unscheduleSelf(tick);scheduleSelf(tick,now+80L)}
    }
    override fun setAlpha(alpha:Int) {}
    override fun setColorFilter(colorFilter:ColorFilter?) {}
    @Suppress("DEPRECATION")
    override fun getOpacity()=PixelFormat.OPAQUE
}
