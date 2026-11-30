package com.udprdp.common

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.*

/** Shared visual language for the phone, TV and application dialogs. */
object Ui {
    val ink = Color.rgb(16,21,29)
    val panel = Color.rgb(25,34,45)
    val field = Color.rgb(37,50,64)
    val outline = Color.rgb(46,60,73)
    val muted = Color.rgb(164,180,193)
    val mint = Color.rgb(114,217,193)
    val danger = Color.rgb(255,164,164)
    fun dp(a: Activity,n:Int) = (n*a.resources.displayMetrics.density+0.5f).toInt()
    fun shape(a:Activity,color:Int,radius:Int=16,stroke:Int?=null) = GradientDrawable().apply {
        setColor(color);cornerRadius=dp(a,radius).toFloat()
        if(stroke!=null)setStroke(dp(a,1),stroke)
    }
    fun controlBackground(a:Activity,primary:Boolean=false,destructive:Boolean=false):RippleDrawable {
        val fill=if(destructive) Color.rgb(89,39,49) else if(primary) mint else field
        val focus=if(destructive) danger else mint
        val states=StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled),shape(a,field,14))
            addState(intArrayOf(android.R.attr.state_focused),shape(a,fill,14,focus).apply { setStroke(dp(a,3),if(primary&&!destructive) ink else focus) })
            addState(intArrayOf(),shape(a,fill,14))
        }
        return RippleDrawable(ColorStateList.valueOf(if(primary&&!destructive) 0x33000000 else 0x33FFFFFF),states,null)
    }
    fun styleButton(a:Activity,b:Button,primary:Boolean=false,destructive:Boolean=false) {
        b.background=controlBackground(a,primary,destructive)
        b.setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),intArrayOf(muted,if(destructive) danger else if(primary) ink else Color.WHITE)))
        b.isAllCaps=false;b.elevation=0f;b.stateListAnimator=null
        b.minHeight=dp(a,48);b.minimumHeight=dp(a,48)
        b.typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    }
    fun column(a:Activity):LinearLayout=LinearLayout(a).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(a,24),dp(a,24),dp(a,24),dp(a,24));setBackgroundColor(ink) }
    fun text(a:Activity,s:String,size:Float=16f)=TextView(a).apply { text=s;textSize=size;setTextColor(Color.WHITE);setPadding(0,dp(a,6),0,dp(a,6)) }
    fun button(a:Activity,s:String,action:()->Unit)=Button(a).apply {
        text=s;textSize=14f;isFocusable=true;styleButton(a,this)
        setPadding(dp(a,12),dp(a,8),dp(a,12),dp(a,8));setOnClickListener { action() }
    }
    fun iconButton(a:Activity,icon:Int,description:String,action:()->Unit)=ImageButton(a).apply {
        setImageResource(icon);setColorFilter(Color.WHITE);contentDescription=description
        background=controlBackground(a);elevation=0f;stateListAnimator=null
        scaleType=ImageView.ScaleType.CENTER_INSIDE;setPadding(dp(a,12),dp(a,12),dp(a,12),dp(a,12))
        isFocusable=true;setOnClickListener { action() }
    }
    fun showDialog(a:Activity,dialog:AlertDialog,focus:Int=AlertDialog.BUTTON_NEGATIVE):AlertDialog {
        dialog.show()
        dialog.window?.setBackgroundDrawable(InsetDrawable(shape(a,panel,22,outline),dp(a,12)))
        listOf(AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_POSITIVE).forEach { which ->
            dialog.getButton(which)?.let { b ->
                styleButton(a,b,which==AlertDialog.BUTTON_POSITIVE)
                b.setPadding(dp(a,12),dp(a,8),dp(a,12),dp(a,8))
            }
        }
        val preferred=dialog.getButton(focus) ?: dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        preferred?.requestFocus()
        return dialog
    }
    fun version(a:Activity):String=a.packageManager.getPackageInfo(a.packageName,0).versionName ?: "?"
    fun scroll(a:Activity,body:LinearLayout)=ScrollView(a).apply { isFillViewport=true;addView(body) }
}
