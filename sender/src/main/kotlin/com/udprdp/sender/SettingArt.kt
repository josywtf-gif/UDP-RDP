package com.udprdp.sender

import android.content.Context
import com.udprdp.common.Ui
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.min

/** Lightweight, local vector illustrations. No bitmaps, network or animation loop. */
internal class SettingArt(context:Context, private val kind:String):View(context) {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    private val dark=if(Ui.isLight)Color.rgb(209,222,215) else Color.rgb(29,30,31)
    private val grey=if(Ui.isLight)Color.rgb(136,157,145) else Color.rgb(74,76,80)
    private val outline=if(Ui.isLight)Ui.controlOutline else Color.rgb(140,145,147)
    private val green=Color.rgb(43,150,108)
    private val mint=if(Ui.isLight)Ui.mint else Color.rgb(122,208,166)
    private val blue=Color.rgb(25,57,79)
    private val white=Color.rgb(229,233,231)
    private val gold=Color.rgb(232,187,115)
    private val rect=RectF()
    private val path=Path()
    init { importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }

    private fun round(c:Canvas,x:Float,y:Float,w:Float,h:Float,r:Float,color:Int,stroke:Boolean=false) {
        p.color=color;p.style=if(stroke)Paint.Style.STROKE else Paint.Style.FILL;p.strokeWidth=1.6f
        rect.set(x,y,x+w,y+h);c.drawRoundRect(rect,r,r,p)
    }
    private fun line(c:Canvas,x:Float,y:Float,X:Float,Y:Float,color:Int,width:Float=2f) {
        p.color=color;p.style=Paint.Style.STROKE;p.strokeWidth=width;p.strokeCap=Paint.Cap.ROUND
        c.drawLine(x,y,X,Y,p)
    }
    private fun dot(c:Canvas,x:Float,y:Float,r:Float,color:Int) {
        p.color=color;p.style=Paint.Style.FILL;c.drawCircle(x,y,r,p)
    }
    private fun poly(c:Canvas,color:Int,vararg points:Float) {
        path.reset();path.moveTo(points[0],points[1])
        for(i in 2 until points.size step 2)path.lineTo(points[i],points[i+1])
        path.close();p.color=color;p.style=Paint.Style.FILL;c.drawPath(path,p)
    }
    private fun phone(c:Canvas,x:Float,y:Float,off:Boolean) {
        round(c,x,y,30f,62f,7f,grey);round(c,x,y,30f,62f,7f,outline,true)
        round(c,x+3f,y+4f,24f,53f,4f,if(off)Color.BLACK else blue)
        if(!off)poly(c,green,x+3,y+42,x+15,y+17,x+27,y+37,x+27,y+57,x+3,y+57)
        dot(c,x+15,y+59,1.3f,outline)
    }
    private fun tv(c:Canvas,x:Float,y:Float,stats:Boolean=false) {
        round(c,x,y,102f,59f,5f,grey);round(c,x,y,102f,59f,5f,outline,true)
        round(c,x+4,y+4,94f,51f,2f,blue)
        dot(c,x+82,y+16,7f,gold)
        poly(c,Color.rgb(55,108,99),x+4,y+45,x+26,y+16,x+53,y+47,x+69,y+23,x+98,y+46,x+98,y+55,x+4,y+55)
        poly(c,Color.rgb(168,185,173),x+44,y+55,x+52,y+34,x+58,y+34,x+69,y+55)
        line(c,x+43,y+59,x+43,y+66,outline);line(c,x+59,y+59,x+59,y+66,outline)
        line(c,x+35,y+66,x+67,y+66,white,2.4f)
        if(stats) {
            round(c,x+9,y+8,43f,16f,3f,dark)
            line(c,x+13,y+20,x+20,y+14,mint);line(c,x+20,y+14,x+26,y+17,mint);line(c,x+26,y+17,x+33,y+12,mint)
            line(c,x+37,y+13,x+47,y+13,white);line(c,x+37,y+18,x+47,y+18,outline)
        }
    }
    private fun arrow(c:Canvas,x:Float,y:Float,end:Float) {
        var i=x
        while(i<end-5){line(c,i,y,min(i+4,end-5),y,green);i+=7}
        line(c,end-6,y-5,end,y,mint);line(c,end,y,end-6,y+5,mint)
    }
    private fun gamepad(c:Canvas,x:Float,y:Float) {
        round(c,x,y,40f,22f,9f,grey);round(c,x,y,40f,22f,9f,outline,true)
        line(c,x+7,y+11,x+17,y+11,white);line(c,x+12,y+6,x+12,y+16,white)
        dot(c,x+29,y+7,2.2f,mint);dot(c,x+34,y+12,2.2f,gold);dot(c,x+25,y+12,2.2f,Color.rgb(116,172,211))
    }
    private fun chip(c:Canvas,x:Float,y:Float) {
        round(c,x,y,38f,38f,7f,grey);round(c,x+8,y+8,22f,22f,4f,green)
        for(i in 0..3){val d=7f+i*8;line(c,x+d,y-5,x+d,y,outline);line(c,x+d,y+38,x+d,y+43,outline);line(c,x-5,y+d,x,y+d,outline);line(c,x+38,y+d,x+43,y+d,outline)}
    }
    private fun document(c:Canvas,x:Float,y:Float) {
        round(c,x,y,42f,57f,5f,grey);round(c,x,y,42f,57f,5f,outline,true)
        for(i in 0..2)line(c,x+8,y+10+i*7,x+32,y+10+i*7,white)
        for(i in 0..3)round(c,x+8+i*7,y+47-i*4,4f,4f+i*4,1f,mint)
    }
    private fun speaker(c:Canvas,x:Float,y:Float) {
        poly(c,mint,x,y+12,x+9,y+12,x+21,y+2,x+21,y+36,x+9,y+26,x,y+26)
        p.color=white;p.style=Paint.Style.STROKE;p.strokeWidth=2f
        rect.set(x+12,y+5,x+40,y+33);c.drawArc(rect,-60f,120f,false,p)
        rect.set(x+8,y-1,x+49,y+39);c.drawArc(rect,-60f,120f,false,p)
    }
    private fun wifi(c:Canvas,x:Float,y:Float,scale:Float=1f) {
        c.save();c.translate(x,y);c.scale(scale,scale)
        dot(c,0f,0f,4f,mint)
        p.style=Paint.Style.STROKE;p.strokeWidth=3f;p.strokeCap=Paint.Cap.ROUND;p.color=mint
        for(i in 0..2) {
            val r=14f+11*i
            rect.set(-r,-r,r,r);c.drawArc(rect,225f,90f,false,p)
        }
        c.restore()
    }
    private fun usb(c:Canvas,x:Float,y:Float) {
        line(c,x,y+21,x+33,y-12,mint,3f)
        line(c,x+12,y+9,x+5,y+2,mint,2.4f)
        line(c,x+5,y+2,x+5,y-9,mint,2.4f)
        round(c,x+1,y-13,8f,8f,1f,mint)
        line(c,x+22,y-1,x+32,y-1,mint,2.4f)
        line(c,x+32,y-1,x+40,y-9,mint,2.4f)
        dot(c,x+40,y-9,3.8f,mint);dot(c,x,y+21,4.2f,mint)
        poly(c,mint,x+33,y-20,x+43,y-22,x+41,y-12)
    }
    override fun onDraw(c:Canvas) {
        super.onDraw(c)
        val compact=width<=height*1.25f
        val w=if(compact)80f else 220f
        val scale=min(width/w,height/84f)
        c.save();c.translate((width-w*scale)/2,(height-84f*scale)/2);c.scale(scale,scale)
        if(compact) {
            when(kind) {
                "audio" -> speaker(c,18f,23f)
                "report" -> document(c,19f,13f)
                "screen" -> phone(c,25f,11f,true)
                "network","lan" -> wifi(c,40f,61f)
                "usb" -> usb(c,19f,41f)
                "loopback" -> {phone(c,15f,11f,false);c.save();c.translate(49f,28f);c.scale(.65f,.65f);chip(c,0f,0f);c.restore()}
                "speed" -> {poly(c,mint,44f,9f,19f,46f,35f,46f,29f,75f,62f,34f,45f,34f)}
                "frames","quality","stats" -> {c.save();c.translate(7f,22f);c.scale(.65f,.65f);tv(c,0f,0f,kind=="stats");c.restore()}
                else -> chip(c,21f,23f)
            }
        } else {
            when(kind) {
                "screen" -> { phone(c,18f,10f,true);gamepad(c,52f,53f);arrow(c,53f,37f,105f);tv(c,111f,8f) }
                "audio" -> {phone(c,18f,10f,false);speaker(c,60f,21f);tv(c,111f,8f)}
                "lan" -> {phone(c,12f,10f,false);tv(c,111f,8f);round(c,57f,46f,39f,13f,4f,grey);wifi(c,77f,42f,.64f);for(i in 0..2)dot(c,66f+i*8,53f,1.8f,mint)}
                "usb" -> {phone(c,18f,10f,false);tv(c,111f,8f);line(c,48f,48f,60f,48f,mint,3f);line(c,60f,48f,60f,64f,mint,3f);line(c,60f,64f,103f,64f,mint,3f);line(c,103f,64f,103f,48f,mint,3f);line(c,103f,48f,111f,48f,mint,3f);c.save();c.translate(66f,28f);c.scale(.65f,.65f);usb(c,0f,0f);c.restore()}
                "loopback" -> {phone(c,18f,10f,false);arrow(c,55f,30f,102f);chip(c,110f,20f);line(c,129f,59f,129f,70f,mint);line(c,129f,70f,54f,70f,mint);line(c,54f,70f,60f,65f,mint)}
                "report" -> {tv(c,10f,8f,true);arrow(c,119f,39f,158f);document(c,168f,12f)}
                "stats" -> {phone(c,18f,10f,false);arrow(c,56f,38f,105f);tv(c,111f,8f,true)}
                "speed" -> {phone(c,18f,10f,false);arrow(c,56f,38f,105f);tv(c,111f,8f);poly(c,gold,87f,7f,70f,29f,81f,29f,76f,46f,98f,20f,87f,20f)}
                "balance" -> {phone(c,18f,10f,false);arrow(c,56f,38f,105f);tv(c,111f,8f);gamepad(c,59f,54f)}
                "quality" -> {phone(c,18f,10f,false);arrow(c,56f,38f,105f);tv(c,111f,8f);dot(c,198f,18f,8f,gold);line(c,194f,18f,197f,21f,dark);line(c,197f,21f,202f,15f,dark)}
                else -> {chip(c,15f,23f);for(i in 0..2){val y=23f+i*19;line(c,79f,y,203f,y,outline,3f);dot(c,101f+i*33,y,6f,mint)}}
            }
        }
        c.restore()
    }
}
