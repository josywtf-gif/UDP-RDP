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
    private var receiverOptions=ReceiverOptions()
    private var control:DatagramSocket?=null
    private val active=AtomicBoolean(false)
    @Volatile private var session:String?=null
    private var rejected:String?=null
    private var rejectedPeer:InetSocketAddress?=null
    private var rejectedStop:ByteArray?=null
    @Volatile private var peer:InetSocketAddress?=null
    @Volatile private var spec:StreamSpec?=null
    private var playback:Playback?=null
    private var playbackToken=0L
    private var compatibilityAttempt=false
    private var decoderHistory=""
    private var receiverError=""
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
            "${Build.MANUFACTURER} ${Build.MODEL}; Android ${Build.VERSION.RELEASE}; версия ${Ui.version(this)}; SurfaceView=${receiverOptions.surface}; VSync=${receiverOptions.balanced}; LowLatency=${receiverOptions.low}; DiscoveryBroadcast=paused; WiFiLockMode=${wifiLockMode()}")
        // Reserve room for the control envelope; avoid IP fragmentation.
        while(batch.length()>1 && extra.toString().toByteArray(Charsets.UTF_8).size>1100)batch.remove(0)
        return extra
    }
    private var wifiLock:android.net.wifi.WifiManager.WifiLock?=null
    @Suppress("DEPRECATION") private fun wifiLockMode():Int = if(Build.VERSION.SDK_INT<34 && receiverOptions.wifiHigh) android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF else android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
    private var output:Surface?=null
    private var ownsOutput=false
    private var lastPacket=0L
    private var dialog:AlertDialog?=null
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
    override fun onResume() { super.onResume(); updater.resume() }
    private fun fullscreen(on:Boolean) {
        window.decorView.systemUiVisibility=if(on) (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY) else 0
    }
    private fun showHome() {
        fullscreen(false)
        val root=FrameLayout(this).apply { setBackgroundColor(Ui.ink) }
        val center=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            gravity=Gravity.CENTER
            setPadding(Ui.dp(this@MainActivity,48),Ui.dp(this@MainActivity,24),Ui.dp(this@MainActivity,48),Ui.dp(this@MainActivity,24))
        }
        center.addView(Ui.text(this,"UDP-RDP",34f).apply { gravity=Gravity.CENTER })
        center.addView(Ui.text(this,"●  Готово к подключению",28f).apply { gravity=Gravity.CENTER;setTextColor(Ui.mint) })
        center.addView(Ui.text(this,Build.MODEL+"  ·  "+Discovery.ip(),18f).apply { gravity=Gravity.CENTER;setTextColor(Ui.muted) })
        center.addView(Ui.text(this,"Маяк обнаружения активен",16f).apply { gravity=Gravity.CENTER;setTextColor(Ui.muted) })
        root.addView(center,FrameLayout.LayoutParams(-1,-1))
        val update=Ui.iconButton(this,com.udprdp.common.R.drawable.ui_refresh,"Проверить обновления") { updater.check() }
        root.addView(update,FrameLayout.LayoutParams(Ui.dp(this,60),Ui.dp(this,56),Gravity.TOP or Gravity.RIGHT).apply {
            topMargin=Ui.dp(this@MainActivity,24);rightMargin=Ui.dp(this@MainActivity,32)
        })
        setContentView(root);update.requestFocus()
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
            receiverOptions=ReceiverOptions.from(j.optJSONObject("receiverOptions"))
            session=id; peer=from; spec=next
            compatibilityAttempt=false;decoderHistory="";receiverError=""
            telemetry.clear();telemetrySeq=0;telemetryStart=SystemClock.elapsedRealtime();lastTelemetryReply=0;lastTelemetrySeq=0
            runCatching { wifiLock=getSystemService(android.net.wifi.WifiManager::class.java).createWifiLock(wifiLockMode(),"UDP-RDP:playback").apply { setReferenceCounted(false); acquire() } }
            showPlayer()
        } else {
            val current=spec ?: return
            if(next.generation<current.generation) return
            if(next.generation!=current.generation) {
                spec=next; fit?.setSize(next.width,next.height)
                compatibilityAttempt=false;decoderHistory="";receiverError=""
                restartPlayback()
            } else {
                spec=next
                playback?.audioWanted=next.audio && !receiverOptions.mute
            }
        }
        playback?.let { p ->
            p.actualBitrate=j.optInt("actualBitrate",0);p.sourceDrops=j.optInt("sourceDrops",0)
            p.senderStats=List(8){ index -> j.optJSONArray("senderStats")?.optDouble(index,Double.NaN)?.takeIf { it.isFinite()&&it>=0 } }
            if(j.has("clockOffsetUs")) { p.clockOffsetUs=j.optLong("clockOffsetUs");p.clockRttUs=j.optLong("clockRttUs",-1) }
            if(p.ready) {
                reply("ack",org.json.JSONObject().put("generation",next.generation).put("wire",Wire.VERSION)
                    .put("decoderInfo",(decoderHistory+" "+p.decoderInfo).trim().takeLast(480))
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
        fullscreen(true)
        val frame=FitFrame(this); fit=frame
        spec?.let { frame.setSize(it.width,it.height) }
        if(receiverOptions.surface) {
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
        if(receiverOptions.overlay) {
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
        val token=++playbackToken
        playback?.close(); playback=null
        val s=spec ?: return; val out=output ?: return; val address=peer?.address ?: return
        val id=session
        @Suppress("DEPRECATION") val refresh=windowManager.defaultDisplay.refreshRate
        playback=Playback(s,out,address,receiverOptions.low,!receiverOptions.mute,receiverOptions.balanced,refresh,{ networkLoss, requestIdr, overload, fecPressure ->
            handler.post {
                if(session==id && spec?.generation==s.generation && playbackToken==token) reply("idr",org.json.JSONObject().put("generation",s.generation).put("wire",Wire.VERSION).put("networkLoss",networkLoss).put("requestIdr",requestIdr).put("overload",overload).put("fecPressure",fecPressure))
            }
        },{ line, interval, values ->
            val stamp=SystemClock.elapsedRealtime()
            handler.post {
                if(session==id && spec?.generation==s.generation && playbackToken==token) {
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
        },compatibilityAttempt) { e ->
            handler.post {
                if(session==id && spec?.generation==s.generation && playbackToken==token) {
                    val info=playback?.decoderInfo.orEmpty()
                    val reason=e.message ?: e.javaClass.simpleName
                    android.util.Log.e("UDP-RDP","Decoder failure: $info; $reason",e)
                    if(e is Playback.DecoderFailure && !e.rendered && !compatibilityAttempt && output?.isValid==true) {
                        decoderHistory=("$info; retry: $reason;").take(260)
                        compatibilityAttempt=true
                        diagnostic?.text="UDP-RDP · совместимый режим декодера…"
                        restartPlayback()
                    } else {
                        receiverError=reason
                        Toast.makeText(this,"Декодер: "+reason.take(220),Toast.LENGTH_LONG).show()
                        stopSession(true)
                    }
                }
            }
        }.also { it.start() }
    }
    private fun stopSession(notify:Boolean) {
        if(session==null) return
        val address=peer;val id=session
        rejected=session;rejectedPeer=address
        val extra=attachTelemetry(org.json.JSONObject().put("wire",Wire.VERSION))
        val info=(decoderHistory+" "+playback?.decoderInfo.orEmpty()).trim()
        if(info.isNotBlank()) extra.put("decoderInfo",info.takeLast(480))
        if(receiverError.isNotBlank()) extra.put("receiverError",receiverError.take(360))
        val batch=extra.optJSONArray("telemetry")
        while(batch!=null && batch.length()>0 && extra.toString().toByteArray(Charsets.UTF_8).size>1100) batch.remove(0)
        rejectedStop=if(id!=null) Wire.control("stop",id,extra) else null
        playbackToken++
        if(notify && address!=null) rejectedStop?.let { bytes ->
            // Use an independent socket: Activity.onStop may close the control
            // socket before the asynchronous stop message is transmitted.
            thread(name="stop-notify") {
                runCatching { DatagramSocket().use { socket ->
                    repeat(3) { Wire.send(socket,address.address,address.port,bytes);if(it<2)Thread.sleep(40) }
                } }
            }
        }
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
            Ui.showDialog(this,dialog!!)
        } else super.onBackPressed()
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
