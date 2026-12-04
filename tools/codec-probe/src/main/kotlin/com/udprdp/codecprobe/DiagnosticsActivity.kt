package com.udprdp.codecprobe

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.media.*
import android.media.projection.*
import android.os.*
import android.view.*
import android.widget.*
import com.udprdp.common.*
import com.udprdp.sender.StreamService
import com.udprdp.sender.UsbSenderBridge
import java.util.Locale
import kotlin.math.*

class DiagnosticsActivity:com.udprdp.receiver.MainActivity() {
    override val embeddedReceiver=true
    private val ui=Handler(Looper.getMainLooper())
    private val ambient=AmbientBackground()
    private lateinit var root:FrameLayout
    private lateinit var menu:LinearLayout
    private lateinit var status:TextView
    private lateinit var start:Button
    private lateinit var wifi:Button
    private lateinit var usb:Button
    private lateinit var loopback:Button
    private lateinit var receiver:Button
    private lateinit var local:Button
    private lateinit var hzValue:TextView
    private lateinit var durationValue:TextView
    private lateinit var modeLabel:TextView
    private var discovery:Discovery?=null
    private data class Seen(val tv:Tv,val at:Long)
    private val devices=LinkedHashMap<String,Seen>()
    private var useUsb=false
    private var useLoopback=false
    private var foreground=false
    private var awaiting=false
    private var target:String?=null
    private var usbId:String?=null
    private var game:GameStressView?=null
    private var hud:TextView?=null
    private var tone:AudioTrack?=null
    private var launchAt=0L
    private var seenRunning=false
    private var previousOrientation=ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private var tvRole=false
    private fun dp(n:Int)=Ui.dp(this,n)
    private fun button(label:String,primary:Boolean=false,action:()->Unit)=Button(this).apply {
        text=label;Ui.styleButton(this@DiagnosticsActivity,this,primary,false);isFocusable=true
        setOnClickListener{action()}
    }
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        tvRole=getSystemService(UiModeManager::class.java).currentModeType==Configuration.UI_MODE_TYPE_TELEVISION||packageManager.hasSystemFeature("android.software.leanback")
        if(tvRole){openReceiver();return}
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor=Ui.ink;window.navigationBarColor=Ui.ink
        useUsb=false;useLoopback=true
        root=FrameLayout(this).apply{background=ambient}
        menu=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(20),dp(20),dp(20))}
        showMenu();setContentView(root)
        fun add(v:View,space:Int=10){menu.addView(v,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(space)})}
        add(Ui.text(this,"⌁  UDP-RDP Diagnostics",26f).apply{typeface=android.graphics.Typeface.create("sans-serif-medium",0)},0)
        val divider=View(this).apply{setBackgroundColor(0xFF293B30.toInt())}
        menu.addView(divider,LinearLayout.LayoutParams(-1,dp(1)).apply{topMargin=dp(12);bottomMargin=dp(16)})
        val hero=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(26),dp(18),dp(18));background=Ui.shape(this@DiagnosticsActivity,0xF0111713.toInt(),24,0xFF293B30.toInt())}
        add(hero,0)
        fun heroAdd(v:View,space:Int=8){hero.addView(v,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(space)})}
        fun centered(label:String,size:Float,muted:Boolean=false)=Ui.text(this,label,size).apply{gravity=Gravity.CENTER;if(muted)setTextColor(Ui.muted)}
        val emblem=ImageView(this).apply{setImageResource(com.udprdp.codecprobe.R.drawable.diag_pulse);contentDescription=null;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        hero.addView(emblem,LinearLayout.LayoutParams(dp(136),dp(136)).apply{gravity=Gravity.CENTER_HORIZONTAL;bottomMargin=dp(16)})
        heroAdd(centered("Полная диагностика",25f).apply{typeface=android.graphics.Typeface.create("sans-serif-medium",0)})
        modeLabel=centered("Все подсистемы · LOOPBACK",15f,true);heroAdd(modeLabel,0)
        durationValue=centered("60:00",42f).apply{typeface=android.graphics.Typeface.create("sans-serif-medium",0)};heroAdd(durationValue,12)
        heroAdd(centered("Планируемая продолжительность",14f,true),0)
        val hzRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
        hzRow.addView(Ui.text(this,"Физическая частота экрана",14f).apply{setTextColor(Ui.muted)},LinearLayout.LayoutParams(0,-2,1f))
        hzValue=Ui.text(this,"—",18f).apply{setTextColor(Ui.mint)};hzRow.addView(hzValue)
        heroAdd(hzRow,20)
        status=centered("Внешний приёмник не требуется",14f,true);heroAdd(status,4)
        start=button("▷  Запустить полную диагностику",true){begin()}.apply{textSize=16f;minHeight=dp(58);minimumHeight=dp(58)}
        heroAdd(start,18)
        heroAdd(centered("Автоматический отчёт в Downloads",13f,true),6)
        val advanced=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;visibility=View.GONE}
        add(button("Другие режимы и история"){advanced.visibility=if(advanced.visibility==View.VISIBLE)View.GONE else View.VISIBLE},16)
        add(advanced,0)
        fun extra(v:View){advanced.addView(v,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})}
        wifi=button("Wi-Fi · RTP / RS-FEC · 30 мин"){select(false)}
        usb=button("ADB USB · TCP · 30 мин"){select(true)}
        loopback=button("Полная диагностика · LOOPBACK"){select(false,true)}
        receiver=button("Режим приёмника"){openReceiver()}
        local=button("Локальные тесты и история"){startActivity(Intent(this,ProbeActivity::class.java))}
        extra(wifi);extra(usb);extra(loopback);extra(receiver);extra(local)
        updateSelection()
    }
    private fun showMenu(){
        (menu.parent as? ViewGroup)?.removeView(menu)
        root.removeAllViews()
        root.addView(ScrollView(this).apply{isFillViewport=true;addView(menu,FrameLayout.LayoutParams(-1,-2))},FrameLayout.LayoutParams(-1,-1))
    }
    private fun openReceiver(){startActivity(Intent(this,com.udprdp.receiver.MainActivity::class.java));if(tvRole)finish()}
    private fun select(value:Boolean,localMode:Boolean=false){
        if(awaiting||game!=null||StreamService.running||StreamService.cleaningUp)return
        if(useUsb!=value||useLoopback!=localMode){stopBrowse();useUsb=value;useLoopback=localMode;getPreferences(MODE_PRIVATE).edit().putBoolean("usb",value).putBoolean("loopback",localMode).apply();syncBrowse()}
        updateSelection();refresh()
    }
    private fun updateSelection(){Ui.styleButton(this,wifi,!useUsb&&!useLoopback,false);Ui.styleButton(this,usb,useUsb,false);Ui.styleButton(this,loopback,useLoopback,false)}
    private fun syncBrowse(){
        if(!foreground||awaiting||game!=null||StreamService.running||StreamService.cleaningUp)return
        if(useLoopback)return
        if(useUsb){UsbSenderBridge.activity(true)}
        else if(discovery==null){
            discovery=Discovery(this,false){tv->ui.post{if(foreground&&!useUsb&&!useLoopback&&!awaiting&&game==null&&tv.ip.isNotBlank())devices[tv.ip]=Seen(tv,SystemClock.elapsedRealtime())}}.also{it.start()}
        }
    }
    private fun stopBrowse(){discovery?.stop();discovery=null;devices.clear();UsbSenderBridge.activity(false)}
    private fun available():List<Tv>{
        if(useLoopback)return if(embeddedReceiverAvailable())listOf(Tv("Встроенный приёмник","Loopback",LoopbackAddress.HOST)) else emptyList()
        if(useUsb)return listOfNotNull(UsbSenderBridge.availableTv())
        val now=SystemClock.elapsedRealtime();devices.entries.removeAll{now-it.value.at>3000};return devices.values.map{it.tv}
    }
    private val tick=object:Runnable{override fun run(){refresh();if(foreground)ui.postDelayed(this,500)}}
    private fun refresh(){
        if(!::start.isInitialized)return
        val now=SystemClock.elapsedRealtime()
        if(game!=null){
            if(StreamService.running)seenRunning=true
            val left=(DiagnosticSuite.remainingMs+999)/1000
            hud?.text=String.format(Locale.ROOT,"DIAGNOSTICS  %02d:%02d\n%s\n%s",left/60,left%60,DiagnosticSuite.status,StreamService.lockedSummary)
            if(!StreamService.running&&!StreamService.cleaningUp&&(seenRunning||now-launchAt>12000)){closeScene();syncBrowse()}
            return
        }
        syncBrowse()
        val found=available()
        val hz=getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate
        hzValue.text=hz?.let{String.format(Locale.ROOT,"%.0f Гц",it)} ?: "—"
        hzValue.setTextColor(if(hz!=null&&SourceProbeProfile.matchesHz(hz))Ui.mint else Ui.danger)
        durationValue.text=if(useLoopback)"60:00" else "30:00"
        modeLabel.text=if(useLoopback)"Все подсистемы · LOOPBACK" else if(useUsb)"ADB USB · TCP" else "Wi-Fi · RTP / RS-FEC"
        val busy=awaiting||StreamService.running||StreamService.cleaningUp
        wifi.isEnabled=!busy;usb.isEnabled=!busy;loopback.isEnabled=!busy;receiver.isEnabled=!busy;local.isEnabled=!busy
        start.isEnabled=!busy&&found.isNotEmpty()
        status.text=when { awaiting->"Ожидание разрешения Android…";StreamService.cleaningUp->"Сохранение отчёта…";useLoopback->if(found.isEmpty())"Встроенный приёмник освобождает ресурсы…" else "Встроенный приёмник готов · внешняя сеть не требуется";found.isEmpty()->"Поиск приёмника…";else->found.joinToString("\n"){it.name+" · "+if(useUsb)"USB" else it.ip} }
        if(!busy&&DiagnosticSuite.status!="Готов к запуску")status.text=status.text.toString()+"\n"+DiagnosticSuite.status
    }
    private fun begin(){
        if(awaiting||game!=null||StreamService.running||StreamService.cleaningUp)return
        val display=getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        if(display==null||!SourceProbeProfile.matchesHz(display.refreshRate)){Toast.makeText(this,"Установите 60 Гц вручную",Toast.LENGTH_LONG).show();return}
        val found=available();if(found.isEmpty())return
        if(found.size==1)choose(found[0]) else Ui.showDialog(this,AlertDialog.Builder(this).setTitle("Выберите приёмник").setItems(found.map{it.name+" · "+it.ip}.toTypedArray()){_,which->choose(found[which])}.setNegativeButton("Отмена",null).create(),AlertDialog.BUTTON_NEGATIVE)
    }
    private fun choose(tv:Tv){
        target=tv.ip;usbId=if(useUsb)UsbSenderBridge.advertisedConnectionId() else null
        if(useUsb&&usbId==null){target=null;return}
        if(useUsb)UsbSenderBridge.stream(true,usbId)
        awaiting=true;stopBrowse();refresh()
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),40)
        else capture()
    }
    private fun capture(){
        val m=getSystemService(MediaProjectionManager::class.java)
        val consent=if(Build.VERSION.SDK_INT>=34)m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())else m.createScreenCaptureIntent()
        runCatching{startActivityForResult(consent,41)}.onFailure{cancelStart("Захват недоступен: "+it.message)}
    }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray){
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==40&&awaiting){if(results.firstOrNull()==PackageManager.PERMISSION_GRANTED)capture()else cancelStart("Без разрешения нельзя проверить звук")}
    }
    private fun cancelStart(reason:String){
        awaiting=false;target=null;usbId=null;if(useUsb)UsbSenderBridge.stream(false)
        DiagnosticSuite.status=reason;syncBrowse();refresh()
    }
    @Deprecated("Android projection consent")
    override fun onActivityResult(request:Int,result:Int,data:Intent?){
        super.onActivityResult(request,result,data)
        if(request!=41||!awaiting)return
        if(result!=RESULT_OK||data==null){cancelStart("Захват отменён");return}
        val address=target ?: run{cancelStart("Нет приёмника");return}
        if(useUsb&&(usbId==null||UsbSenderBridge.connectionId()!=usbId)){cancelStart("ADB USB отключён");return}
        awaiting=false
        try{
            DiagnosticSuite.reset(useLoopback);openScene();startTone()
            if(useLoopback)startEmbeddedReceiver()
            val intent=DiagnosticSuite.configure(Intent(this,StreamService::class.java).setAction(StreamService.START)
                .putExtra("permission",data).putExtra("result",result).putExtra("ip",address).putExtra("adbUsb",useUsb)
                .putExtra("usbConnectionId",usbId).putExtra("diagnosticLoopback",useLoopback).putExtra("transport",if(useUsb)"tcp" else "native"),0)
            launchAt=SystemClock.elapsedRealtime();seenRunning=false;startForegroundService(intent)
        }catch(e:Exception){closeScene();cancelStart("Ошибка запуска: "+e.message)}
    }
    private fun openScene(){
        previousOrientation=requestedOrientation;requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        ambient.setAnimating(false);root.removeAllViews()
        val scene=GameStressView(this,useLoopback);game=scene;DiagnosticSuite.sceneView=scene;root.addView(scene,FrameLayout.LayoutParams(-1,-1))
        val overlay=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(10),dp(8),dp(10),dp(8));background=Ui.shape(this@DiagnosticsActivity,0xCC101715.toInt(),14,null)}
        hud=Ui.text(this,"Подключение…",13f);overlay.addView(hud)
        overlay.addView(button("Остановить"){stopRun()})
        root.addView(overlay,FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.START).apply{setMargins(dp(10),dp(10),0,0)})
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }
    private fun startTone(){
        val rate=48000;val pcm=ShortArray(rate)
        for(i in 0 until 2880){val ramp=minOf(1.0,i/240.0,(2879-i)/240.0);pcm[i]=(sin(i*2.0*PI*880/rate)*ramp*3000).toInt().toShort()}
        val track=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_ALL).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size*2).build()
        tone=track
        // MODE_STATIC starts in STATE_NO_STATIC_DATA until PCM is written.
        val before=track.state
        check(before==AudioTrack.STATE_NO_STATIC_DATA||before==AudioTrack.STATE_INITIALIZED){"AudioTrack: создание, state=$before"}
        val written=track.write(pcm,0,pcm.size)
        check(written==pcm.size){"AudioTrack: запись PCM $written/${pcm.size}"}
        val after=track.state
        check(after==AudioTrack.STATE_INITIALIZED){"AudioTrack: после записи state=$after"}
        val loop=track.setLoopPoints(0,pcm.size,-1)
        check(loop==AudioTrack.SUCCESS){"AudioTrack: цикл, code=$loop"}
        track.play()
        check(track.playState==AudioTrack.PLAYSTATE_PLAYING){"AudioTrack: воспроизведение state=${track.playState}"}
    }
    private fun stopRun(){if(game!=null){DiagnosticSuite.status="Остановка…";stopService(Intent(this,StreamService::class.java))}}
    private fun closeScene(){
        if(useLoopback)stopEmbeddedReceiver()
        tone?.let{runCatching{it.stop()};it.release()};tone=null
        game?.onPause();game=null;DiagnosticSuite.sceneView=null;hud=null
        showMenu();window.decorView.systemUiVisibility=0;requestedOrientation=previousOrientation
        if(!StreamService.running&&!StreamService.cleaningUp&&useUsb)UsbSenderBridge.stream(false)
        target=null;usbId=null;ambient.setAnimating(foreground)
    }
    override fun onStart(){super.onStart();if(tvRole)return;foreground=true;syncBrowse();ui.post(tick)}
    override fun onResume(){super.onResume();if(!tvRole)ambient.setAnimating(game==null)}
    override fun onPause(){ambient.setAnimating(false);super.onPause()}
    override fun onStop(){foreground=false;ui.removeCallbacks(tick);stopBrowse();if(game!=null)stopRun();super.onStop()}
    override fun onDestroy(){ui.removeCallbacksAndMessages(null);stopBrowse();if(game!=null){stopRun();closeScene()};if(awaiting&&useUsb)UsbSenderBridge.stream(false);super.onDestroy()}
    @Deprecated("Back") override fun onBackPressed(){if(game!=null)stopRun()else super.onBackPressed()}
}
