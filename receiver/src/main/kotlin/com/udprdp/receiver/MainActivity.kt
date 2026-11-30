package com.udprdp.receiver

import android.app.*
import android.content.*
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.os.*
import android.view.*
import android.widget.*
import com.udprdp.common.*
import java.net.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.*

class MainActivity:Activity() {
    private lateinit var discovery:Discovery
    private lateinit var updater:Updater
    private val prefs by lazy { getSharedPreferences("receiver",MODE_PRIVATE) }
    private var control:DatagramSocket?=null
    private val active=AtomicBoolean(false)
    @Volatile private var session:String?=null
    private var rejected:String?=null
    private var rejectedPeer:InetSocketAddress?=null
    private var rejectedStop:ByteArray?=null
    @Volatile private var peer:InetSocketAddress?=null
    @Volatile private var spec:StreamSpec?=null
    private var playback:Playback?=null
    private var fit:FitFrame?=null
    private var diagnostic:TextView?=null
    // Main-thread-owned replay window. Repeated heartbeat replies avoid
    // losing a sample to a single dropped control datagram.
    private val telemetry=ArrayDeque<org.json.JSONArray>()
    private var telemetrySeq=0L
    private var telemetryStart=0L
    private var lastTelemetryReply=0L
    private var lastTelemetrySeq=0L
    private fun attachTelemetry(extra:org.json.JSONObject):org.json.JSONObject {
        val batch=org.json.JSONArray()
        telemetry.forEach { batch.put(it) }
        extra.put("telemetry",batch).put("tvInfo",
            "${Build.MANUFACTURER} ${Build.MODEL}; Android ${Build.VERSION.RELEASE}; версия ${Ui.version(this)}; SurfaceView=${prefs.getBoolean("surface",true)}; VSync=${prefs.getBoolean("balanced_v4",false)}; LowLatency=${prefs.getBoolean("low",true)}; DiscoveryBroadcast=paused; WiFiLockMode=${wifiLockMode()}; Miracast=$miracastStatus")
        // Reserve room for the control envelope; avoid IP fragmentation.
        while(batch.length()>1 && extra.toString().toByteArray(Charsets.UTF_8).size>1100)batch.remove(0)
        return extra
    }
    private lateinit var miracast:MiracastGuard
    private var miracastReady=true
    private var miracastStatus="idle"
    private val shizukuPermissionListener=rikka.shizuku.Shizuku.OnRequestPermissionResultListener { request, grant ->
        if(request==MiracastGuard.PERMISSION_REQUEST) handler.post {
            if(settings && session==null && !isFinishing && !isDestroyed) showSettings()
            Toast.makeText(this,if(grant==android.content.pm.PackageManager.PERMISSION_GRANTED) "Разрешение Shizuku получено" else "Разрешение Shizuku не получено",Toast.LENGTH_SHORT).show()
        }
    }
    private var wifiLock:android.net.wifi.WifiManager.WifiLock?=null
    @Suppress("DEPRECATION") private fun wifiLockMode():Int = if(Build.VERSION.SDK_INT<34 && prefs.getBoolean("wifi_high_perf",false)) android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF else android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
    private var output:Surface?=null
    private var ownsOutput=false
    private var lastPacket=0L
    private var dialog:AlertDialog?=null
    private var settings=false
    private val handler=Handler(Looper.getMainLooper())
    private val watchdog=object:Runnable {
        override fun run() {
            if(session!=null && SystemClock.elapsedRealtime()-lastPacket>8000) stopSession(false)
            handler.postDelayed(this,1000)
        }
    }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        miracast=MiracastGuard(this,handler)
        rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        updater=Updater(this,"UDP-RDP-receiver.apk")
        discovery=Discovery(this,true).apply { quietWhen={ session!=null } }
        showHome()
    }
    override fun onStart() {
        super.onStart()
        active.set(true); discovery.start(); startControl(); handler.post(watchdog)
    }
    override fun onStop() {
        stopSession(true)
        handler.removeCallbacks(watchdog); active.set(false); control?.close(); discovery.stop()
        super.onStop()
    }
    override fun onResume() { super.onResume(); updater.resume(); if(settings && session==null) showSettings() }
    override fun onDestroy() {
        miracast.cancel()
        rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        super.onDestroy()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==MiracastGuard.WIFI_REQUEST && settings && session==null) showSettings()
    }
    private fun fullscreen(on:Boolean) {
        window.decorView.systemUiVisibility=if(on) (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY) else 0
    }
    private fun showHome() {
        settings=false; fullscreen(false)
        val root=Ui.column(this).apply { gravity=Gravity.CENTER_VERTICAL; setPadding(Ui.dp(this@MainActivity,56),Ui.dp(this@MainActivity,32),Ui.dp(this@MainActivity,56),Ui.dp(this@MainActivity,32)) }
        root.addView(Ui.text(this,"UDP-RDP Receiver",32f))
        root.addView(Ui.text(this,"Готов к подключению",28f).apply { setTextColor(Ui.mint) })
        root.addView(Ui.text(this,"Телевизор: "+Build.MODEL,20f))
        root.addView(Ui.text(this,"IP: "+Discovery.ip()+"   •   Автообнаружение включено",20f))
        root.addView(Ui.text(this,"Откройте UDP-RDP на смартфоне и выберите этот телевизор."))
        val button=Ui.button(this,"Настройки") { showSettings() }; root.addView(button)
        root.addView(Ui.text(this,"Версия "+Ui.version(this)))
        setContentView(Ui.scroll(this,root)); button.requestFocus()
    }
    private fun showSettings() {
        settings=true
        val root=Ui.column(this)
        root.addView(Ui.text(this,"Настройки ресивера",28f))
        fun toggle(label:String,key:String,initial:Boolean):Switch {
            return Switch(this).apply {
                text=label; textSize=20f; isFocusable=true; isChecked=prefs.getBoolean(key,initial)
                setOnCheckedChangeListener { _,v -> prefs.edit().putBoolean(key,v).apply() }
                setPadding(12,12,12,12); root.addView(this)
            }
        }
        val first=toggle("Принудительный Low Latency","low",true)
        toggle("SurfaceView (выкл. — TextureView)","surface",true)
        if(Build.VERSION.SDK_INT<34) toggle("Wi-Fi High Performance вместо Low Latency","wifi_high_perf",false)
        toggle("Останавливать Miracast при подключении","miracast_guard",false)
        root.addView(Ui.text(this,miracast.description(),16f))
        root.addView(Ui.button(this,"Разрешение для остановки Miracast") { miracast.authorize() })
        if(miracast.hasTclPackage()) root.addView(Ui.button(this,"Miracast: системные сведения") { miracast.openAppInfo() })
        toggle("Плавность VSync (выкл. — минимальная задержка)","balanced_v4",false)
        toggle("Диагностика трансляции","diagnostics_v3",true)
        toggle("Отключить звук","mute",false)
        root.addView(Ui.text(this,"Версия "+Ui.version(this)))
        root.addView(Ui.button(this,"Проверить обновления") { updater.check() })
        root.addView(Ui.button(this,"Назад") { showHome() })
        setContentView(Ui.scroll(this,root)); first.requestFocus()
    }
    private fun startControl() {
        thread(name="receiver-control") {
            try {
                val s=Wire.socket(Wire.CONTROL)
                control=s
                val b=ByteArray(2048)
                while(active.get() && !s.isClosed) {
                    val p=DatagramPacket(b,b.size)
                    try { s.receive(p) } catch(_:SocketTimeoutException) { continue }
                    val j=Wire.parse(b,p.length) ?: continue
                    val from=InetSocketAddress(p.address,p.port)
                    val arrivedUs=System.nanoTime()/1000
                    if(j.optString("type")=="probe") {
                        val id=session; val current=spec
                        if(id!=null && peer==from && j.optString("session")==id && j.optInt("wire")==Wire.VERSION && current!=null && j.optInt("generation")==current.generation) {
                            val answer=Wire.control("probeAck",id,org.json.JSONObject().put("wire",Wire.VERSION).put("generation",current.generation).put("id",j.optLong("id")).put("t0",j.optLong("t0")).put("t1",arrivedUs))
                            runCatching { Wire.send(s,from.address,from.port,answer) }
                        }
                        continue
                    }
                    handler.post { if(active.get() && control===s) onControl(j,from,arrivedUs) }
                }
            } catch(e:Exception) {
                if(active.get()) android.util.Log.e("UDP-RDP","Control socket",e)
            }
        }
    }
    private fun reply(kind:String,extra:org.json.JSONObject=org.json.JSONObject()) {
        val s=control ?: return; val p=peer ?: return; val id=session ?: return
        val bytes=Wire.control(kind,id,extra)
        thread { runCatching { Wire.send(s,p.address,p.port,bytes) } }
    }
    private fun onControl(j:org.json.JSONObject,from:InetSocketAddress,arrivedUs:Long) {
        val id=j.optString("session")
        if(id.isBlank()) return
        if(id==rejected) {
            if(from==rejectedPeer && j.optString("type")=="start") rejectedStop?.let { bytes -> control?.let { socket -> thread { runCatching { Wire.send(socket,from.address,from.port,bytes) } } } }
            return
        }
        if(session!=null && (session!=id || peer!=from)) return
        if(j.optString("type")=="stop") { if(session==id) stopSession(false); return }
        if(j.optString("type")!="start") return
        val next=StreamSpec.from(j) ?: return
        lastPacket=SystemClock.elapsedRealtime()
        if(session==null) {
            session=id; peer=from; spec=next
            telemetry.clear();telemetrySeq=0;telemetryStart=SystemClock.elapsedRealtime();lastTelemetryReply=0;lastTelemetrySeq=0
            runCatching { wifiLock=getSystemService(android.net.wifi.WifiManager::class.java).createWifiLock(wifiLockMode(),"UDP-RDP:playback").apply { setReferenceCounted(false); acquire() } }
            miracastReady=!prefs.getBoolean("miracast_guard",false)
            miracastStatus=if(miracastReady) "off" else "pending"
            showPlayer()
            if(!miracastReady) miracast.start { result ->
                if(session==id) {
                    miracastStatus=result
                    miracastReady=true
                    android.util.Log.i("UDP-RDP","Miracast: "+result)
                    if(!result.startsWith("ok:")) Toast.makeText(this,"Miracast: "+result,Toast.LENGTH_LONG).show()
                }
            }
        } else {
            val current=spec ?: return
            if(next.generation<current.generation) return
            if(next.generation!=current.generation) {
                spec=next; fit?.setSize(next.width,next.height)
                restartPlayback()
            } else {
                spec=next
                playback?.audioWanted=next.audio && !prefs.getBoolean("mute",false)
            }
        }
        playback?.let { p ->
            p.actualBitrate=j.optInt("actualBitrate",0);p.sourceDrops=j.optInt("sourceDrops",0)
            p.senderStats=List(8){ index -> j.optJSONArray("senderStats")?.optDouble(index,Double.NaN)?.takeIf { it.isFinite()&&it>=0 } }
            if(j.has("clockOffsetUs")) { p.clockOffsetUs=j.optLong("clockOffsetUs");p.clockRttUs=j.optLong("clockRttUs",-1) }
            if(p.ready && miracastReady) {
                reply("ack",org.json.JSONObject().put("generation",next.generation).put("wire",Wire.VERSION)
                    .put("t0",j.optLong("t0",-1)).put("t1",arrivedUs).put("t2",System.nanoTime()/1000))
                val now=SystemClock.elapsedRealtime()
                if(telemetry.isNotEmpty() && (telemetrySeq!=lastTelemetrySeq || now-lastTelemetryReply>=750)){
                    lastTelemetrySeq=telemetrySeq;lastTelemetryReply=now
                    reply("telemetry",attachTelemetry(org.json.JSONObject().put("wire",Wire.VERSION)))
                }
            }
        }
    }
    private fun showPlayer() {
        fullscreen(true); settings=false
        val frame=FitFrame(this); fit=frame
        spec?.let { frame.setSize(it.width,it.height) }
        if(prefs.getBoolean("surface",true)) {
            val view=SurfaceView(this)
            view.holder.addCallback(object:SurfaceHolder.Callback {
                override fun surfaceCreated(h:SurfaceHolder) { output=h.surface; ownsOutput=false; restartPlayback() }
                override fun surfaceChanged(h:SurfaceHolder,format:Int,w:Int,hgt:Int) {}
                override fun surfaceDestroyed(h:SurfaceHolder) { playback?.close(); playback=null; output=null }
            })
            frame.addView(view)
        } else {
            val view=TextureView(this)
            view.surfaceTextureListener=object:TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(t:SurfaceTexture,w:Int,h:Int) { output=Surface(t); ownsOutput=true; restartPlayback() }
                override fun onSurfaceTextureSizeChanged(t:SurfaceTexture,w:Int,h:Int) {}
                override fun onSurfaceTextureUpdated(t:SurfaceTexture) {}
                override fun onSurfaceTextureDestroyed(t:SurfaceTexture):Boolean { playback?.close(); playback=null; output?.release(); output=null; ownsOutput=false; return true }
            }
            frame.addView(view)
        }
        val container=FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        container.addView(frame,FrameLayout.LayoutParams(-1,-1))
        diagnostic=null
        if(prefs.getBoolean("diagnostics_v3",true)) {
            diagnostic=TextView(this).apply {
                text="UDP-RDP · подключение…";textSize=13f;setTextColor(Color.WHITE)
                setBackgroundColor(0xB0000000.toInt());setPadding(Ui.dp(this@MainActivity,12),Ui.dp(this@MainActivity,8),Ui.dp(this@MainActivity,12),Ui.dp(this@MainActivity,8))
            }
            val lp=FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.LEFT).apply {
                leftMargin=Ui.dp(this@MainActivity,18);topMargin=Ui.dp(this@MainActivity,18)
            }
            container.addView(diagnostic!!,lp)
        }
        setContentView(container)
    }
    private fun restartPlayback() {
        playback?.close(); playback=null
        val s=spec ?: return; val out=output ?: return; val address=peer?.address ?: return
        val id=session
        @Suppress("DEPRECATION") val refresh=windowManager.defaultDisplay.refreshRate
        playback=Playback(s,out,address,prefs.getBoolean("low",true),!prefs.getBoolean("mute",false),prefs.getBoolean("balanced_v4",false),refresh,{ networkLoss, requestIdr, overload, fecPressure ->
            handler.post {
                if(session==id && spec?.generation==s.generation) reply("idr",org.json.JSONObject().put("generation",s.generation).put("wire",Wire.VERSION).put("networkLoss",networkLoss).put("requestIdr",requestIdr).put("overload",overload).put("fecPressure",fecPressure))
            }
        },{ line, interval, values ->
            val stamp=SystemClock.elapsedRealtime()
            handler.post {
                if(session==id && spec?.generation==s.generation) {
                    diagnostic?.text=line
                    val sample=org.json.JSONArray().put(++telemetrySeq).put((stamp-telemetryStart).coerceAtLeast(0))
                        .put(interval).put(s.generation)
                    @Suppress("DEPRECATION")
                    val wifi=runCatching { getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo }.getOrNull()
                    val wifiValues=listOf(
                        if(wifiLock?.isHeld==true)1.0 else 0.0,
                        wifi?.rssi?.takeIf { it in -126..-1 }?.let { -it.toDouble() },
                        wifi?.frequency?.takeIf { it>0 }?.toDouble(),
                        if(Build.VERSION.SDK_INT>=29) wifi?.rxLinkSpeedMbps?.takeIf { it>0 }?.toDouble() else null
                    )
                    (values+wifiValues).forEach { value -> sample.put(if(value!=null && value.isFinite()) kotlin.math.round(value*100.0)/100.0 else org.json.JSONObject.NULL) }
                    telemetry.addLast(sample)
                    while(telemetry.size>3) telemetry.removeFirst()
                }
            }
        }) { e ->
            handler.post {
                if(session==id && spec?.generation==s.generation) {
                    Toast.makeText(this,"Декодер: "+(e.message ?: "ошибка"),Toast.LENGTH_LONG).show()
                    stopSession(true)
                }
            }
        }.also { it.start() }
    }
    private fun stopSession(notify:Boolean) {
        if(session==null) return
        val address=peer;val id=session
        rejected=session;rejectedPeer=address
        rejectedStop=if(id!=null) Wire.control("stop",id,attachTelemetry(org.json.JSONObject().put("wire",Wire.VERSION))) else null
        if(notify && address!=null) rejectedStop?.let { bytes ->
            // Use an independent socket: Activity.onStop may close the control
            // socket before the asynchronous stop message is transmitted.
            thread(name="stop-notify") {
                runCatching { DatagramSocket().use { socket ->
                    repeat(3) { Wire.send(socket,address.address,address.port,bytes);if(it<2)Thread.sleep(40) }
                } }
            }
        }
        miracast.cancel(); miracastReady=true
        telemetry.clear()
        runCatching { wifiLock?.release() };wifiLock=null
        dialog?.dismiss(); dialog=null
        playback?.close(); playback=null
        if(ownsOutput) output?.release()
        output=null; ownsOutput=false; fit=null; diagnostic=null; session=null; peer=null; spec=null
        showHome()
    }
    @Deprecated("Legacy Back callback for TV remotes")
    override fun onBackPressed() {
        if(session!=null) {
            if(dialog?.isShowing==true) return
            dialog=AlertDialog.Builder(this).setTitle("Завершить трансляцию?")
                .setNegativeButton("Продолжить просмотр") { _,_-> dialog=null }
                .setPositiveButton("Да, выйти") { _,_-> stopSession(true) }.create()
            dialog!!.show()
            dialog!!.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
        } else if(settings) showHome() else super.onBackPressed()
    }
}

class FitFrame(context:Context):FrameLayout(context) {
    private var videoW=16; private var videoH=9
    init { setBackgroundColor(Color.BLACK) }
    fun setSize(w:Int,h:Int) { videoW=w; videoH=h; requestLayout() }
    override fun onMeasure(wSpec:Int,hSpec:Int) {
        val w=MeasureSpec.getSize(wSpec); val h=MeasureSpec.getSize(hSpec)
        setMeasuredDimension(w,h)
        val scale=min(w.toDouble()/videoW,h.toDouble()/videoH)
        val cw=(videoW*scale).roundToInt(); val ch=(videoH*scale).roundToInt()
        for(i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(cw,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(ch,MeasureSpec.EXACTLY))
    }
    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
        for(i in 0 until childCount) {
            val child=getChildAt(i); val x=(width-child.measuredWidth)/2; val y=(height-child.measuredHeight)/2
            child.layout(x,y,x+child.measuredWidth,y+child.measuredHeight)
        }
    }
}
