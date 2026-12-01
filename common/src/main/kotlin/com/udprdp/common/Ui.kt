package com.udprdp.common

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.*

/** Shared visual language for the phone, TV and application dialogs. */
object Ui {
    val ink = Color.rgb(8,11,10)
    val panel = Color.rgb(27,32,30)
    val field = Color.rgb(35,42,39)
    val outline = Color.rgb(53,63,58)
    val muted = Color.rgb(174,183,178)
    val accent = Color.rgb(39,145,98)
    val mint = Color.rgb(121,215,174)
    val danger = Color.rgb(255,164,164)
    fun dp(a: Activity,n:Int) = (n*a.resources.displayMetrics.density+0.5f).toInt()
    fun shape(a:Activity,color:Int,radius:Int=16,stroke:Int?=null) = GradientDrawable().apply {
        setColor(color);cornerRadius=dp(a,radius).toFloat()
        if(stroke!=null)setStroke(dp(a,1),stroke)
    }
    fun pressOverlay(a:Activity,radius:Int=16)=StateListDrawable().apply {
        addState(intArrayOf(-android.R.attr.state_enabled),shape(a,Color.TRANSPARENT,radius))
        addState(intArrayOf(android.R.attr.state_pressed),shape(a,0x6047C58C,radius))
        addState(intArrayOf(android.R.attr.state_focused),shape(a,0x2447C58C,radius,mint))
        addState(intArrayOf(),shape(a,Color.TRANSPARENT,radius))
        setExitFadeDuration(140)
    }
    fun itemBackground(a:Activity,selected:Boolean=false)=StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed),shape(a,Color.rgb(51,87,68),12))
        addState(intArrayOf(android.R.attr.state_focused),shape(a,field,12,mint))
        addState(intArrayOf(),shape(a,if(selected)field else Color.TRANSPARENT,12))
        setExitFadeDuration(120)
    }
    fun controlBackground(a:Activity,primary:Boolean=false,destructive:Boolean=false):StateListDrawable {
        val fill=if(destructive) Color.rgb(77,36,39) else if(primary) accent else field
        val focus=if(destructive) danger else mint
        val pressed=if(destructive)Color.rgb(122,57,62) else if(primary)Color.rgb(53,177,122) else Color.rgb(51,87,68)
        return StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled),shape(a,field,16,outline))
            addState(intArrayOf(android.R.attr.state_pressed),shape(a,pressed,16,focus))
            addState(intArrayOf(android.R.attr.state_focused),shape(a,fill,16,focus).apply { setStroke(dp(a,3),focus) })
            addState(intArrayOf(),shape(a,fill,16,if(primary||destructive)null else outline))
            setExitFadeDuration(120)
        }
    }
    fun styleButton(a:Activity,b:Button,primary:Boolean=false,destructive:Boolean=false) {
        b.background=controlBackground(a,primary,destructive)
        b.setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),intArrayOf(muted,if(destructive) danger else Color.WHITE)))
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
