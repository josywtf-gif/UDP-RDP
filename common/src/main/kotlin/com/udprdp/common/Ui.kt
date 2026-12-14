package com.udprdp.common

import android.app.Activity
import android.content.Context
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.widget.*

/** Shared visual language for the phone, TV and application dialogs. */
object Ui {
    private var light=false
    val isLight get()=light
    private fun palette(dark:Int,day:Int)=if(light)day else dark
    val ink get()=palette(0xFF080B0A.toInt(),0xFFF0F4F1.toInt())
    val panel get()=palette(0xFF1B201E.toInt(),0xFFFFFFFF.toInt())
    val cardFill get()=palette(0xD91B201E.toInt(),0xEFFFFFFF.toInt())
    val field get()=palette(0xFF232A27.toInt(),0xFFE5EDE8.toInt())
    val outline get()=palette(0xFF353F3A.toInt(),0xFFB7C7BE.toInt())
    val muted get()=palette(0xFFAEB7B2.toInt(),0xFF4F6359.toInt())
    val accent get()=palette(0xFF279162.toInt(),0xFF176B47.toInt())
    val mint get()=palette(0xFF79D7AE.toInt(),0xFF176B47.toInt())
    val danger get()=palette(0xFFFFA4A4.toInt(),0xFF922D36.toInt())
    val foreground get()=palette(Color.WHITE,0xFF17251E.toInt())
    val onAccent=Color.WHITE
    val controlOutline get()=palette(0xFF505954.toInt(),0xFF758A7D.toInt())
    val resetFill get()=palette(0xFF2A3830.toInt(),0xFFD8E9DF.toInt())
    val track get()=palette(0xFF343F39.toInt(),0xFFB7C7BE.toInt())
    val sliderFill get()=palette(0xFFEFF3F0.toInt(),accent)
    val sliderThumb get()=palette(Color.BLACK,Color.WHITE)
    val switchOff get()=palette(0xFF444C48.toInt(),0xFF8A9B91.toInt())
    val betaText get()=palette(0xFFFFA940.toInt(),0xFF925100.toInt())
    private val pressed get()=palette(0xFF335744.toInt(),0xFFC9E2D3.toInt())
    private fun prefs(a:Activity)=a.getSharedPreferences("appearance",Context.MODE_PRIVATE)
    fun prepare(a:Activity) {
        light=prefs(a).getBoolean("light",false)
        a.setTheme(if(light) R.style.AppThemeLight else R.style.AppTheme)
    }
    fun toggleTheme(a:Activity) {
        prefs(a).edit().putBoolean("light",!light).apply()
        a.recreate()
    }
    fun themeButton(a:Activity,action:()->Unit)=iconButton(a,
        if(light) R.drawable.ui_moon else R.drawable.ui_sun,
        if(light) "Включить тёмную тему" else "Включить светлую тему",action)
    @Suppress("DEPRECATION")
    fun systemBars(a:Activity) {
        val mask=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val old=a.window.decorView.systemUiVisibility
        a.window.decorView.systemUiVisibility=if(light)old or mask else old and mask.inv()
        a.window.navigationBarColor=ink
    }
    fun typography(bold:Boolean=false)=Typeface.create(if(bold)"sans-serif-medium" else "sans-serif",Typeface.NORMAL)
    fun reveal(view:View) {
        if(!ValueAnimator.areAnimatorsEnabled())return
        view.alpha=0f
        view.animate().alpha(1f).setDuration(180L).setInterpolator(DecelerateInterpolator()).start()
    }
    fun dp(a: Activity,n:Int) = (n*a.resources.displayMetrics.density+0.5f).toInt()
    fun shape(a:Activity,color:Int,radius:Int=16,stroke:Int?=null) = GradientDrawable().apply {
        setColor(color);cornerRadius=dp(a,radius).toFloat()
        if(stroke!=null)setStroke(dp(a,1),stroke)
    }
    fun pressOverlay(a:Activity,radius:Int=16)=StateListDrawable().apply {
        addState(intArrayOf(-android.R.attr.state_enabled),shape(a,Color.TRANSPARENT,radius))
        addState(intArrayOf(android.R.attr.state_pressed),shape(a,palette(0x6047C58C,0x30176B47),radius))
        addState(intArrayOf(android.R.attr.state_focused),shape(a,palette(0x2447C58C,0x16176B47),radius,mint))
        addState(intArrayOf(),shape(a,Color.TRANSPARENT,radius))
        setExitFadeDuration(140)
    }
    fun itemBackground(a:Activity,selected:Boolean=false)=StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed),shape(a,pressed,12))
        addState(intArrayOf(android.R.attr.state_focused),shape(a,field,12,mint))
        addState(intArrayOf(),shape(a,if(selected)field else Color.TRANSPARENT,12))
        setExitFadeDuration(120)
    }
    private fun controlBackground(a:Activity,primary:Boolean=false,destructive:Boolean=false):StateListDrawable {
        val fill=if(destructive) palette(0xFF4D2427.toInt(),0xFFFCE4E5.toInt()) else if(primary) accent else field
        val focus=if(destructive) danger else mint
        val pressed=if(destructive)palette(0xFF7A393E.toInt(),0xFFF5C9CD.toInt()) else if(primary)palette(0xFF35B17A.toInt(),0xFF105437.toInt()) else this.pressed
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
        b.foreground=null
        b.setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),intArrayOf(muted,if(destructive) danger else if(primary) onAccent else foreground)))
        b.isAllCaps=false;b.elevation=0f;b.stateListAnimator=null
        b.minHeight=dp(a,48);b.minimumHeight=dp(a,48)
        b.typeface=typography(true)
    }
    fun text(a:Activity,s:String,size:Float=16f)=TextView(a).apply { text=s;textSize=size;setTextColor(Ui.foreground);typeface=typography();setPadding(0,dp(a,6),0,dp(a,6)) }
    fun iconButton(a:Activity,icon:Int,description:String,action:()->Unit)=ImageButton(a).apply {
        setImageResource(icon);setColorFilter(Ui.foreground);contentDescription=description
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
}
