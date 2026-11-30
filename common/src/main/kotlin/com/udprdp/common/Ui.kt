package com.udprdp.common

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.widget.*

object Ui {
    val ink = Color.rgb(16,21,29)
    val mint = Color.rgb(114,217,193)
    fun dp(a: Activity,n:Int) = (n*a.resources.displayMetrics.density).toInt()
    fun column(a:Activity): LinearLayout = LinearLayout(a).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(a,24),dp(a,24),dp(a,24),dp(a,24)); setBackgroundColor(ink) }
    fun text(a:Activity,s:String,size:Float=16f) = TextView(a).apply { text=s; textSize=size; setTextColor(Color.WHITE); setPadding(0,dp(a,6),0,dp(a,6)) }
    fun button(a:Activity,s:String,action:()->Unit) = Button(a).apply {
        text=s; isAllCaps=false; textSize=16f; isFocusable=true
        background=StateListDrawable().apply {
            fun shape(c:Int) = GradientDrawable().apply { setColor(c); cornerRadius=dp(a,12).toFloat() }
            addState(intArrayOf(android.R.attr.state_focused),shape(mint))
            addState(intArrayOf(android.R.attr.state_pressed),shape(mint))
            addState(intArrayOf(),shape(Color.rgb(38,49,62)))
        }
        setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused),intArrayOf()),intArrayOf(ink,Color.WHITE)))
        minHeight=dp(a,52); setOnClickListener { action() }
    }
    fun version(a:Activity):String = a.packageManager.getPackageInfo(a.packageName,0).versionName ?: "?"
    fun scroll(a:Activity,body:LinearLayout)=ScrollView(a).apply { isFillViewport=true; addView(body) }
}
