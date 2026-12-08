package com.udprdp.sender

import android.app.Activity
import android.content.Intent
import android.media.AudioTrack
import android.os.*
import android.view.*
import android.widget.*
import com.udprdp.codecprobe.GameStressView
import com.udprdp.codecprobe.SourceGameClock
import com.udprdp.codecprobe.GameStressAudio
import com.udprdp.common.LiveStreamTestPlan
import com.udprdp.common.Ui
import java.util.Locale

/** Visible, opt-in scene. The real StreamService owns capture, transport and report. */
class StreamTestActivity:Activity() {
    private val ui=Handler(Looper.getMainLooper())
    private var scene:GameStressView?=null
    private var tone:AudioTrack?=null
    private var start:Intent?=null
    private var runId:String?=null
    private var launched=false
    private var seenRunning=false
    private var launchAt=0L
    private lateinit var hud:TextView
    private val tick=object:Runnable {
        override fun run() {
            if(isFinishing||isDestroyed)return
            val own=StreamService.testRunId==runId && runId!=null
            if(own)seenRunning=true
            if(!own && (seenRunning||SystemClock.elapsedRealtime()-launchAt>15000L)){
                finish();return
            }
            val elapsed=if(own)StreamService.testElapsedMs else 0L
            val left=(LiveStreamTestPlan.TOTAL_MS-elapsed).coerceAtLeast(0L)/1000L
            val stage=LiveStreamTestPlan.stageAt(elapsed).coerceAtMost(LiveStreamTestPlan.STAGES-1)
            val rtp=start?.getStringExtra("transport")=="native"
            val label=when {
                stage==4 -> "Проверка IDR"
                !rtp -> "TCP · базовый режим"
                stage==0 -> "AUTO · база"
                stage==1 -> "Обычные P-кадры"
                stage==2 -> "Крупные P-кадры"
                stage==3 -> "Оба типа P-кадров"
                else -> "AUTO · повтор"
            }
            hud.text=String.format(Locale.ROOT,"ТЕСТ · %02d:%02d\nЭтап %d/%d · %s\n%s",left/60,left%60,stage+1,LiveStreamTestPlan.STAGES,label,StreamService.lockedSummary.ifBlank{"Подключение…"})
            ui.postDelayed(this,1000L)
        }
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        start=if(Build.VERSION.SDK_INT>=33)intent.getParcelableExtra("streamIntent",Intent::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra<Intent>("streamIntent")
        runId=start?.getStringExtra("liveTestId")
        if(runId==null||savedInstanceState!=null){
            stopOwn();finish();return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        try {
            SourceGameClock.reset();SourceGameClock.beginLinked(SystemClock.elapsedRealtime(),LiveStreamTestPlan.TOTAL_MS)
            val root=FrameLayout(this)
            val game=GameStressView(this);game.setDynamic(true);scene=game
            root.addView(game,FrameLayout.LayoutParams(-1,-1))
            val overlay=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                setPadding(Ui.dp(this@StreamTestActivity,12),Ui.dp(this@StreamTestActivity,8),Ui.dp(this@StreamTestActivity,12),Ui.dp(this@StreamTestActivity,8))
                background=Ui.shape(this@StreamTestActivity,0xCC101715.toInt(),14,null)
            }
            hud=Ui.text(this,"Подключение…",13f);overlay.addView(hud)
            overlay.addView(Button(this).apply { text="Остановить тест";Ui.styleButton(this@StreamTestActivity,this,false,false);setOnClickListener{stopOwn();finish()} })
            root.addView(overlay,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.START).apply {setMargins(Ui.dp(this@StreamTestActivity,10),Ui.dp(this@StreamTestActivity,10),0,0)})
            setContentView(root)
        }catch(e:Exception){abort(e)}
    }
    override fun onResume() {
        super.onResume()
        if(isFinishing)return
        scene?.onResume()
        if(!launched)try {
            if(start?.getBooleanExtra("audio",false)==true)tone=GameStressAudio.start()
            launchAt=SystemClock.elapsedRealtime();launched=true
            startForegroundService(requireNotNull(start))
            ui.post(tick)
        }catch(e:Exception){abort(e)}
    }
    private fun abort(e:Exception) {
        stopOwn()
        if(start?.getBooleanExtra("adbUsb",false)==true && !StreamService.running && !StreamService.cleaningUp)UsbSenderBridge.stream(false)
        Toast.makeText(this,"Ошибка теста: "+e.message,Toast.LENGTH_LONG).show();finish()
    }
    private fun stopOwn() {
        if(runId!=null && StreamService.testRunId==runId)stopService(Intent(this,StreamService::class.java))
        else if(launched&&!seenRunning&&!StreamService.running&&!StreamService.cleaningUp) {
            stopService(Intent(this,StreamService::class.java))
            if(start?.getBooleanExtra("adbUsb",false)==true)UsbSenderBridge.stream(false)
        }
    }
    override fun onPause(){scene?.onPause();super.onPause()}
    override fun onStop(){ui.removeCallbacks(tick);stopOwn();if(!isFinishing)finish();super.onStop()}
    override fun onDestroy(){ui.removeCallbacksAndMessages(null);tone?.let{runCatching{it.stop()};it.release()};tone=null;super.onDestroy()}
    @Deprecated("Back") override fun onBackPressed(){stopOwn();finish()}
}
