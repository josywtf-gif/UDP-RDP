package com.udprdp.sender

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.udprdp.common.AmbientBackground
import com.udprdp.common.AppMode
import com.udprdp.common.AppModeNavigation
import com.udprdp.common.Ui

/** Shared first-run screen for touch and Android TV remote control. */
class ModeLauncherActivity:Activity() {
    private val ambient=AmbientBackground()
    private var choosing=false
    private var navigating=false
    private fun dp(value:Int)=Ui.dp(this,value)
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        val mode=AppModeNavigation.current(this)
        if(mode!=null){AppModeNavigation.open(this,mode);return}
        choosing=true
        val root=FrameLayout(this).apply { background=ambient }
        val scroll=ScrollView(this).apply {
            isFillViewport=true;isVerticalScrollBarEnabled=false
            setPadding(dp(20),dp(16),dp(20),dp(16))
        }
        val center=FrameLayout(this)
        val page=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_HORIZONTAL
        }
        val width=minOf(resources.displayMetrics.widthPixels-dp(40),dp(560)).coerceAtLeast(dp(180))
        center.addView(page,FrameLayout.LayoutParams(width,-2,Gravity.CENTER))
        fun heading(value:String,size:Float,color:Int,bold:Boolean=false)=Ui.text(this,value,size).apply {
            gravity=Gravity.CENTER;setTextColor(color)
            if(bold)typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        }
        page.addView(heading("UDP-RDP",28f,Color.WHITE,true))
        page.addView(heading("Выберите режим работы",20f,Ui.mint,true))
        page.addView(heading("Как вы хотите использовать это устройство?",13f,Ui.muted))
        val send=modeCard(AppMode.SEND,R.drawable.mode_send,
            "Транслировать экран и звук на другое устройство")
        val receive=modeCard(AppMode.RECEIVE,R.drawable.mode_receive,
            "Смотреть трансляцию с другого устройства")
        for(card in listOf(send,receive))page.addView(card,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(10) })
        page.addView(heading("Режим можно изменить в настройках после завершения трансляции.",12f,Ui.muted),
            LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(10) })
        scroll.addView(center,FrameLayout.LayoutParams(-1,-2))
        root.addView(scroll,FrameLayout.LayoutParams(-1,-1))
        setContentView(root)
        send.requestFocus()
    }
    private fun modeCard(mode:AppMode,icon:Int,description:String)=LinearLayout(this).apply {
        orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
        minimumHeight=dp(88);setPadding(dp(14),dp(10),dp(14),dp(10))
        background=Ui.shape(this@ModeLauncherActivity,Ui.cardFill,20,Ui.outline)
        foreground=Ui.pressOverlay(this@ModeLauncherActivity,20)
        isFocusable=true;isClickable=true
        contentDescription=mode.label+". "+description
        val image=ImageView(this@ModeLauncherActivity).apply {
            setImageResource(icon);setColorFilter(Ui.mint);scaleType=ImageView.ScaleType.FIT_CENTER
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(image,LinearLayout.LayoutParams(dp(48),dp(48)))
        val labels=LinearLayout(this@ModeLauncherActivity).apply {
            orientation=LinearLayout.VERTICAL
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(Ui.text(this@ModeLauncherActivity,mode.label,19f).apply {
                typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL);setPadding(0,0,0,0)
            })
            addView(Ui.text(this@ModeLauncherActivity,description,13f).apply {
                setTextColor(Ui.muted);setPadding(0,dp(4),0,0)
            })
        }
        addView(labels,LinearLayout.LayoutParams(0,-2,1f).apply { leftMargin=dp(14) })
        val arrow=ImageView(this@ModeLauncherActivity).apply {
            setImageResource(com.udprdp.common.R.drawable.ui_chevron);setColorFilter(Ui.mint);rotation=-90f
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(arrow,LinearLayout.LayoutParams(dp(24),dp(24)))
        setOnClickListener {
            if(!navigating){
                navigating=true
                AppModeNavigation.open(this@ModeLauncherActivity,mode)
                navigating=false
            }
        }
    }
    override fun onResume(){super.onResume();ambient.setAnimating(choosing && ValueAnimator.areAnimatorsEnabled())}
    override fun onPause(){ambient.setAnimating(false);super.onPause()}
}
