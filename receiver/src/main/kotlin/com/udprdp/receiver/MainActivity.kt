package com.udprdp.receiver

import android.app.*
import android.animation.ValueAnimator
import android.content.*
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.os.*
import android.view.*
import android.widget.*
import com.udprdp.common.*
import java.net.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.*

class MainActivity:Activity() {
    companion object { private val drainingSessions=java.util.concurrent.atomic.AtomicInteger() }
    private var closingSession=false
    private var closingUsb=false
    private var routeCheckedAt=0L
    private var discovery:Discovery?=null
    private var sessionUsb=false
    private val usb by lazy { UsbReceiverBridge(this) {
        handler.post {
            if(active.get() && session!=null && sessionUsb) {
                receiverError="ADB USB отключён";stopSession(false)
            }
        }
    } }
    private lateinit var updater:Updater
    private val homeAmbient=AmbientBackground()
    private var homeResumed=false
    private var appearanceChanging=false
    private var beaconGlow:View?=null
    private var beaconPulse:ValueAnimator?=null
    private fun updateBeaconPulse() {
        beaconPulse?.cancel();beaconPulse=null
        val glow=beaconGlow ?: return
        glow.alpha=0f
        if(homeResumed && session==null && ValueAnimator.areAnimatorsEnabled()) {
            beaconPulse=ValueAnimator.ofFloat(0.10f,0.95f).apply {
                duration=950L;repeatCount=ValueAnimator.INFINITE;repeatMode=ValueAnimator.REVERSE
                addUpdateListener { glow.alpha=it.animatedValue as Float }
                start()
            }
        }
    }
    // Rasterize the existing vector once, then blur its alpha mask. Only the
    // separate halo's opacity changes; the foreground icon never fades.
    private fun beaconGlowBitmap(size:Int,iconSize:Int):Bitmap {
        val source=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888)
        val inset=(size-iconSize)/2
        requireNotNull(getDrawable(com.udprdp.receiver.R.drawable.beacon_wifi)).mutate().apply {
            setBounds(inset,inset,inset+iconSize,inset+iconSize)
            draw(Canvas(source))
        }
        val offsets=IntArray(2)
        val mask=source.extractAlpha(Paint(Paint.ANTI_ALIAS_FLAG).apply {
            maskFilter=BlurMaskFilter(Ui.dp(this@MainActivity,7).toFloat().coerceAtLeast(1f),BlurMaskFilter.Blur.NORMAL)
        },offsets)
        val result=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888)
        Canvas(result).drawBitmap(mask,offsets[0].toFloat(),offsets[1].toFloat(),Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color=0xFF35E49D.toInt()
        })
        source.recycle();mask.recycle()
        return result
    }
    private var receiverOptions=ReceiverOptions()
    private enum class ControlKind(val tag:String) { LAN("lan"), USB("usb") }
    private class ControlSlot(val kind:ControlKind) {
        @Volatile var socket:DatagramSocket?=null
        val epoch=java.util.concurrent.atomic.AtomicInteger()
        var requested=false // main thread
        var route:LocalRoute?=null // main thread
    }
    private val lanControl=ControlSlot(ControlKind.LAN)
    private val usbControl=ControlSlot(ControlKind.USB)
    @Volatile private var sessionControl:DatagramSocket?=null
    private val controlLock=Any()
    private var sessionRoute:LocalRoute?=null
    private val controlDecoders by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        runCatching { CodecNegotiation.hardware(false) }.getOrDefault(emptyList())
    }
    private val active=AtomicBoolean(false)
    @Volatile private var session:String?=null
    private var rejected:String?=null
    private var rejectedPeer:InetSocketAddress?=null
    private var rejectedStop:ByteArray?=null
    @Volatile private var peer:InetSocketAddress?=null
    @Volatile private var spec:StreamSpec?=null
    @Volatile private var playback:Playback?=null
    private var sessionAudio:SessionAudio?=null
    private var lastStartUs=0L
    @Volatile private var playbackToken=0L
    private var compatibilityAttempt=false
    private var largeInputRequested=false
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
    private var resourceSampler:ProcessResourceSampler?=null // telemetry worker only
    private var samplerToken=-1L
    private var lastResourceRequest=0L
    private val resourceResult=java.util.concurrent.atomic.AtomicReference<List<Double?>?>(null)
    private var resourceToken=0L
    private fun resourceTelemetry(now:Long):List<Double?> {
        // The independent telemetry worker samples resources. Never
        // call allocator statistics from the network/codec hot path.
        if(now-lastResourceRequest>=5000&&!telemetryWorker.isShutdown){
            lastResourceRequest=now
            val token=resourceToken
            telemetryWorker.execute {
                if(samplerToken!=token||resourceSampler==null){
                    samplerToken=token;resourceSampler=ProcessResourceSampler()
                }else {
                    val sample=checkNotNull(resourceSampler).sample().values()
                    handler.post { if(token==resourceToken&&session!=null)resourceResult.set(sample) }
                }
            }
        }
        return resourceResult.getAndSet(null) ?: List(5){null}
    }
    private fun attachTelemetry(extra:org.json.JSONObject):org.json.JSONObject {
        val batch=org.json.JSONArray()
        telemetry.forEach { batch.put(it) }
        extra.put("telemetry",batch).put("tvInfo",
            "${Build.MANUFACTURER} ${Build.MODEL}; Android ${Build.VERSION.RELEASE}; версия ${Ui.version(this)}; SurfaceView=${receiverOptions.surface}; VSync=${receiverOptions.balanced}; LowLatency=${receiverOptions.low}; DiscoveryBroadcast=paused; WiFiLockMode=$wifiLockMode")
        // Reserve room for the control envelope; avoid IP fragmentation.
        while(batch.length()>1 && extra.toString().toByteArray(Charsets.UTF_8).size>1100)batch.remove(0)
        return extra
    }
    private var wifiLock:android.net.wifi.WifiManager.WifiLock?=null
    private var wifiLockMode=android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
    private var output:Surface?=null
    private var ownsOutput=false
    private val recovery=RecoveryWatch()
    private var loading:LinearLayout?=null
    private var loadingText:TextView?=null
    private var recoveryVisible=false
    private var videoStallVisible=false
    private var rxLinkMbps=0
    private var decoderRestarted=false
    private var runtimeAttempts=0
    private var presentationRetryUsed=false
    private var presentationMismatchSince=0L
    private var sourceBlocked=false
    private var diagnosticAt=0L
    private var healthySince=0L
    private var probeOnly=false
    private var cachedDecoder=""
    private val decoderPrefs by lazy { getSharedPreferences("decoder_compatibility",MODE_PRIVATE) }
    private fun decoderKey(s:StreamSpec) = "stable4|${Build.FINGERPRINT}|${s.codec}|${s.width}x${s.height}|${s.fps}|${receiverOptions.low}|${receiverOptions.surface}"
    private fun updateRecovery() {
        if(session==null)return
        val now=SystemClock.elapsedRealtime()
        val player=playback
        val rendered=player?.lastFrameReleasedMs ?: 0L
        val state=recovery.status(now,rendered)
        // Release completion is not presentation. Sparse vendor callbacks are
        // normal, but a sustained disappearance during active releases merits
        // one bounded, independent compatibility trial per session.
        val callback=player?.lastCallbackMs ?: 0L
        val rx=player?.lastRxMs ?: 0L
        val mismatch=player?.reliableCallbacks==true && VideoPresentationPolicy.callbackSilent(now,callback,rendered,rx) &&
            !sourceBlocked && !probeOnly && !state.recovering && !presentationRetryUsed && runtimeAttempts<2
        if(!mismatch)presentationMismatchSince=0L
        else if(presentationMismatchSince==0L)presentationMismatchSince=now
        else if(now-presentationMismatchSince>=1500L && output?.isValid==true) {
            presentationRetryUsed=true;presentationMismatchSince=0L
            runtimeAttempts++;healthySince=0L;decoderRestarted=true;compatibilityAttempt=runtimeAttempts>=2
            recovery.retryPlayback(now)
            decoderPrefs.edit().remove(decoderKey(requireNotNull(spec))).apply()
            reply("videoDiag",org.json.JSONObject().put("wire",Wire.VERSION).put("generation",spec?.generation)
                .put("detail","presentation callback silence; callbackAgeMs=${now-callback}; fresh surface; fallback attempt=$runtimeAttempts"))
            rebuildPlayerSurface()
            return
        }
        if(state.expired) {
            receiverError="Связь не восстановлена за 15 секунд"
            stopSession(true);return
        }
        if(state.videoStalled && !videoStallVisible) {
            android.util.Log.w("UDP-RDP","Video stall: sequence=${player?.receivedSequence}; lastRender=$rendered")
            player?.requestRecovery()
        }
        videoStallVisible=state.videoStalled
        if(state.recovering || rendered==0L || now-rendered>1000L)healthySince=0L else if(healthySince==0L)healthySince=now
        if(healthySince>0 && now-healthySince>=10_000L)runtimeAttempts=0
        val stallAge=recovery.videoStallAge(now)
        val evidence=player?.let { RecoveryWatch.decoderStallEvidence(now,it.lastRxMs,it.awaitingKey,it.inputRecoveryStreak,it.lastInputFailureMs,it.lastRecoveryInputMs) }==true
        if((state.videoStalled || (state.recovering && rendered==0L)) && !sourceBlocked && evidence && stallAge>=4000L+runtimeAttempts*3000L && runtimeAttempts<2 && output?.isValid==true) {
            runtimeAttempts++;decoderRestarted=true;compatibilityAttempt=runtimeAttempts>=2
            recovery.retryPlayback(now)
            decoderPrefs.edit().remove(decoderKey(requireNotNull(spec))).apply()
            reply("videoDiag",org.json.JSONObject().put("wire",Wire.VERSION).put("generation",spec?.generation).put("detail","decoder fallback attempt=$runtimeAttempts; stallMs=$stallAge"))
            rebuildPlayerSurface()
            return
        }
        // Playback owns keyframe requests; the UI watchdog only monitors the session.
        recoveryVisible=state.recovering
        loading?.visibility=if(state.recovering || rendered==0L) View.VISIBLE else View.GONE
        loadingText?.text=if(probeOnly&&!state.recovering) "Диагностика сети…" else "Попытка подключения"
        val current=spec
        val working=player?.workingDecoder.orEmpty()
        if(!state.recovering && rendered>0 && current!=null && working.isNotBlank() && working!=cachedDecoder) {
            cachedDecoder=working;decoderPrefs.edit().putString(decoderKey(current),working).apply()
        }
        if(current!=null && player!=null && now-diagnosticAt>=2000L) {
            diagnosticAt=now
            val detail=(if(sessionUsb) "" else "stallMs=$stallAge; recovering=${state.recovering}; videoStalled=${state.videoStalled}; awaitingKey=${player.awaitingKey}; inputFailures=${player.inputRecoveryStreak}; sourceBlocked=$sourceBlocked; attempts=$runtimeAttempts; ")+"audioFecRecovered=${sessionAudio?.fecRecovered?.get() ?: 0}; rxAge=${if(player.lastRxMs>0)now-player.lastRxMs else -1}; inAge=${if(player.lastInputMs>0)now-player.lastInputMs else -1}; decodedAge=${if(player.lastDecodedMs>0)now-player.lastDecodedMs else -1}; releaseAge=${if(rendered>0)now-rendered else -1}; callbackAge=${if(player.lastCallbackMs>0)now-player.lastCallbackMs else -1}; flush=${player.flushCount}; surface=${output?.isValid}; format=${player.outputFormatInfo.take(120)}"
            val diag=org.json.JSONObject().put("wire",Wire.VERSION).put("generation",current.generation).put("detail",detail)
            if(sessionUsb)usb.videoTiming()?.let { diag.put("usbTiming",it) }
            reply("videoDiag",diag)
        }
    }
    private var dialog:AlertDialog?=null
    private val handler=Handler(Looper.getMainLooper())
    private val watchdog=object:Runnable {
        override fun run() {
            val now=SystemClock.elapsedRealtime()
            if(now-routeCheckedAt>=1000L) {
                routeCheckedAt=now
                // Peer-route validation runs on the existing LAN control worker.
                syncBeacons()
            }
            updateRecovery()
            handler.postDelayed(this,250)
        }
    }
    override fun onCreate(state:Bundle?) {
        Ui.prepare(this)
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updater=Updater(this,AppModeNavigation.APK_ASSET)
        showHome()
    }
    override fun onStart() {
        super.onStart()
        active.set(true);usb.start();syncBeacons();handler.post(watchdog)
    }
    private fun syncBeacons() {
        val draining=drainingSessions.get()>0
        val idle=active.get() && !draining && session==null
        val lanRoute=when {
            !active.get() -> null
            sessionUsb -> lanControl.route
            session!=null -> sessionRoute
            else -> LanRoute.find(this,previous=lanControl.route)
        }
        syncControl(lanControl,active.get() && lanRoute!=null,lanRoute)
        syncControl(usbControl,active.get())
        usb.update(idle && usbControl.socket?.isClosed==false,active.get() && session!=null && sessionUsb,closingSession && closingUsb)
        val lanSocket=lanControl.socket
        val lanIdle=idle && lanSocket?.isClosed==false
        if(lanIdle && discovery==null)discovery=Discovery(this,true).apply {
            quietWhen={!active.get() || session!=null || drainingSessions.get()>0 || lanControl.socket!==lanSocket || lanSocket?.isClosed!=false}
            start(lanBinding=lanRoute)
        }
        else if(!lanIdle){discovery?.stop();discovery=null}
    }
    private fun stopReceiving() {
        active.set(false);stopSession(true)
        handler.removeCallbacks(watchdog);syncControl(lanControl,false);syncControl(usbControl,false)
        discovery?.stop();discovery=null
        if(!closingSession){usb.stop()}
        replyWorker.queue.clear();telemetryWorker.queue.clear()
    }
    override fun onStop() {
        stopReceiving()
        super.onStop()
    }
    override fun onResume() {
        super.onResume();homeResumed=true
        homeAmbient.setAnimating(session==null && ValueAnimator.areAnimatorsEnabled())
        updateBeaconPulse()
        updater.resume()
    }
    override fun onPause() {
        homeResumed=false;homeAmbient.setAnimating(false);updateBeaconPulse()
        super.onPause()
    }
    private fun fullscreen(on:Boolean) {
        window.decorView.systemUiVisibility=if(on) (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY) else 0
        if(!on)Ui.systemBars(this)
    }
    private var requestedDisplayFps=0
    @Suppress("DEPRECATION")
    private fun requestDisplayCadence(fps:Int) {
        if(requestedDisplayFps==fps)return
        requestedDisplayFps=fps
        val display=windowManager.defaultDisplay
        val current=display.mode
        // Never change panel resolution to match the encoded video size.
        // Prefer the existing mode when it already matches the source cadence.
        val preferred=if(fps>0 && !VideoPresentationPolicy.matchesRefresh(fps,current.refreshRate))
            display.supportedModes.filter {
                it.physicalWidth==current.physicalWidth && it.physicalHeight==current.physicalHeight &&
                    VideoPresentationPolicy.matchesRefresh(fps,it.refreshRate)
            }.minByOrNull { it.refreshRate } else null
        val id=preferred?.modeId ?: 0
        val attrs=window.attributes
        if(attrs.preferredDisplayModeId!=id) {
            attrs.preferredDisplayModeId=id
            window.attributes=attrs
        }
        android.util.Log.i("UDP-RDP","Display cadence: source=$fps; current=${current.refreshRate}; preferred=${preferred?.refreshRate ?: current.refreshRate}; modeId=$id")
    }
    private fun showHome() {
        requestDisplayCadence(0)
        fullscreen(false)
        val root=FrameLayout(this).apply { background=homeAmbient }
        val page=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            gravity=Gravity.CENTER_HORIZONTAL
            setPadding(Ui.dp(this@MainActivity,32),Ui.dp(this@MainActivity,18),Ui.dp(this@MainActivity,32),Ui.dp(this@MainActivity,18))
        }
        val header=LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
        }
        val title=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        title.addView(Ui.text(this,"UDP-RDP",27f).apply {
            typeface=Ui.typography(true)
            setPadding(0,0,0,0)
        })
        title.addView(Ui.text(this,"Локальная трансляция экрана",13f).apply {
            setTextColor(Ui.muted);setPadding(0,Ui.dp(this@MainActivity,3),0,0)
        })
        header.addView(title,LinearLayout.LayoutParams(0,-2,1f))
        val settings=Ui.iconButton(this,com.udprdp.common.R.drawable.ui_settings,"Настройки") {
            if(AppModeNavigation.isUnified(this))showRoleSettings() else updater.showAbout()
        }
        val theme=Ui.themeButton(this) {
            if(appearanceChanging)Unit
            else if(session==null && !closingSession && drainingSessions.get()==0 && updater.canChangeAppearance()) {
                appearanceChanging=true
                Ui.toggleTheme(this)
            }
            else android.widget.Toast.makeText(this,"Сначала завершите трансляцию или обновление",android.widget.Toast.LENGTH_SHORT).show()
        }
        header.addView(theme,LinearLayout.LayoutParams(Ui.dp(this,56),Ui.dp(this,52)).apply { rightMargin=Ui.dp(this@MainActivity,10) })
        header.addView(settings,LinearLayout.LayoutParams(Ui.dp(this,56),Ui.dp(this,52)))
        page.addView(header,LinearLayout.LayoutParams(-1,-2))
        val center=FrameLayout(this)
        val card=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_HORIZONTAL
            background=Ui.shape(this@MainActivity,Ui.cardFill,20,Ui.outline)
            setPadding(Ui.dp(this@MainActivity,26),Ui.dp(this@MainActivity,16),Ui.dp(this@MainActivity,26),Ui.dp(this@MainActivity,16))
        }
        val logo=ImageView(this).apply {
            setImageResource(com.udprdp.receiver.R.drawable.beacon_wifi)
            if(Ui.isLight)setColorFilter(Ui.mint)
            scaleType=ImageView.ScaleType.FIT_CENTER
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val iconSize=Ui.dp(this,96)
        val haloSize=Ui.dp(this,124)
        val glow=ImageView(this).apply {
            setImageBitmap(beaconGlowBitmap(haloSize,iconSize))
            scaleType=ImageView.ScaleType.FIT_CENTER
            alpha=0f
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val iconBox=FrameLayout(this).apply {
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(glow,FrameLayout.LayoutParams(haloSize,haloSize,Gravity.CENTER))
            addView(logo,FrameLayout.LayoutParams(iconSize,iconSize,Gravity.CENTER))
        }
        card.addView(iconBox,LinearLayout.LayoutParams(haloSize,haloSize))
        card.addView(Ui.text(this,"Готов к подключению",24f).apply {
            gravity=Gravity.CENTER;setTextColor(Ui.foreground)
            typeface=Ui.typography(true)
        },LinearLayout.LayoutParams(-1,-2))
        center.addView(card,FrameLayout.LayoutParams(Ui.dp(this,360),-2,Gravity.CENTER))
        beaconGlow=glow
        page.addView(center,LinearLayout.LayoutParams(-1,0,1f))
        root.addView(page,FrameLayout.LayoutParams(-1,-1))
        setContentView(root)
        homeAmbient.setAnimating(homeResumed && session==null && ValueAnimator.areAnimatorsEnabled())
        updateBeaconPulse()
        settings.requestFocus()
    }
    private fun showRoleSettings() {
        val settings=AlertDialog.Builder(this).setTitle("Настройки")
            .setMessage("Режим работы: Приём")
            .setNeutralButton("О программе"){_,_->updater.showAbout()}
            .setNegativeButton("Закрыть",null)
            .setPositiveButton("Сменить режим") { _,_->
                AppModeNavigation.confirmSwitch(this,AppMode.SEND,
                    canSwitch={session==null && !closingSession && drainingSessions.get()==0},
                    beforeSwitch={stopReceiving()})
            }.create()
        Ui.showDialog(this,settings)
    }
    private fun syncControl(slot:ControlSlot,enabled:Boolean,route:LocalRoute?=null) {
        if(enabled==slot.requested && route===slot.route)return
        if(slot.kind==ControlKind.LAN) { discovery?.stop();discovery=null }
        slot.requested=enabled;slot.route=route
        val token=synchronized(controlLock) { slot.socket?.close();slot.socket=null;slot.epoch.incrementAndGet() }
        if(enabled)startControl(slot,token,route)
    }
    private fun startControl(slot:ControlSlot,token:Int,route:LocalRoute?) {
        val epoch=slot.epoch
        val kind=slot.kind.tag
        thread(name="receiver-control-$kind") {
            var local:DatagramSocket?=null
            try {
                val s=Wire.socket(Wire.CONTROL,route,bindLocal=if(slot.kind==ControlKind.USB)UsbTunnel.loopback else null)
                local=s
                synchronized(controlLock) {
                    if(!active.get() || epoch.get()!=token)return@thread
                    slot.socket=s
                }
                val b=ByteArray(4096)
                // USB retains its original negotiation path. Wireless ready
                // must not wait for vendor MediaCodec enumeration.
                val decoders=if(slot.kind==ControlKind.USB)controlDecoders else emptyList()
                var cachedRequest:String?=null
                var cachedAnswer:ByteArray?=null
                var negotiatedPeer:InetSocketAddress?=null
                var negotiatedSession:String?=null
                val startTrace=StartTrace()
                var checkedSession:String?=null
                var lastPeerRouteCheck=0L
                android.util.Log.i("UDP-RDP","Control ready: $kind; ${s.localSocketAddress}; route=${route?.interfaceName ?: kind}")
                handler.post { if(active.get() && slot.socket===s)syncBeacons() }
                while(active.get() && epoch.get()==token && !s.isClosed) {
                    // Same one-second route watchdog, but never perform the
                    // unpinned UDP-connect route probe on Android's UI thread.
                    if(slot.kind==ControlKind.LAN) {
                        val id=session
                        val endpoint=peer
                        if(id!=null && endpoint!=null && sessionControl===s) {
                            val now=SystemClock.elapsedRealtime()
                            if(checkedSession!=id || now-lastPeerRouteCheck>=1000L) {
                                checkedSession=id;lastPeerRouteCheck=now
                                if(route==null || !route.valid(endpoint.address))handler.post {
                                    if(active.get() && session==id && peer==endpoint && sessionControl===s && slot.socket===s) {
                                        receiverError="Wi-Fi: локальный сетевой интерфейс потерян";stopSession(false)
                                    }
                                }
                            }
                        } else checkedSession=null
                    }
                    val p=DatagramPacket(b,b.size)
                    try { s.receive(p) } catch(_:SocketTimeoutException) { continue } catch(e:java.io.IOException) { if(s.isClosed)break;Thread.sleep(50);continue }
                    val j=Wire.parse(b,p.length) ?: continue
                    val from=InetSocketAddress(p.address,p.port)
                    val established=sessionControl===s && peer==from
                    val start=j.optString("type")=="start"
                    val startId=j.optString("session")
                    val startGeneration=j.optInt("generation",-1)
                    // Only report to the endpoint that completed capabilities.
                    // This is observation, never admission or liveness.
                    val traceStart:(String)->Unit=if(start && from==negotiatedPeer && startId==negotiatedSession) { stage ->
                        if(startTrace.first(startId,startGeneration,stage)) {
                            val detail="START $stage; transport=$kind; gen=$startGeneration; receiver=${Build.MODEL}; Android ${Build.VERSION.RELEASE}"
                            android.util.Log.i("UDP-RDP",detail)
                            val bytes=Wire.control("videoDiag",startId,org.json.JSONObject().put("wire",Wire.VERSION)
                                .put("generation",startGeneration).put("detail",detail))
                            if(!replyWorker.isShutdown)replyWorker.execute {
                                if(!s.isClosed && active.get() && slot.socket===s)runCatching { Wire.send(s,from.address,from.port,bytes) }
                            }
                        }
                    } else { _ -> }
                    if(start && (session==null || spec?.generation!=startGeneration))traceStart("received")
                    var lanPeerVerified=false
                    when(slot.kind) {
                        ControlKind.USB -> if(!from.address.isLoopbackAddress || !usb.isPeer(from)){traceStart("rejected: usb peer");continue}
                        ControlKind.LAN -> {
                            val needsProof=LanRoute.requiresPeerValidation(established,start && session!=startId)
                            if(!from.address.isLoopbackAddress && route!=null && needsProof)
                                lanPeerVerified=route.valid(from.address)
                            if(from.address.isLoopbackAddress || route==null || (needsProof && !lanPeerVerified)) {
                                traceStart("rejected: socket LAN route")
                                if(j.optString("type") in listOf("ready","capabilities"))android.util.Log.w("UDP-RDP","LAN handshake rejected by route: peer=$from; local=${s.localSocketAddress}; interface=${route?.interfaceName}; pinned=${route?.pinned}")
                                continue
                            }
                        }
                    }
                    val arrivedUs=System.nanoTime()/1000
                    // Compatibility only: older senders still use the separate READY probe.
                    if(slot.kind!=ControlKind.USB && j.optString("type")=="ready") {
                        val id=j.optString("session")
                        if(id.isBlank() || j.optString("connection")!=kind)continue
                        val status=when {
                            j.optInt("wire")!=Wire.VERSION -> "incompatible"
                            session!=null || drainingSessions.get()!=0 -> "busy"
                            else -> "ok"
                        }
                        val answer=org.json.JSONObject().put("wire",Wire.VERSION).put("connection",kind).put("status",status)
                        runCatching { Wire.send(s,from.address,from.port,Wire.control("readyAck",id,answer)) }
                            .onSuccess { android.util.Log.i("UDP-RDP","Wireless ready $kind $from: $status") }
                            .onFailure { android.util.Log.w("UDP-RDP","Wireless ready reply failed: $from",it) }
                        continue
                    }
                    if(j.optString("type")=="capabilities") {
                        val id=j.optString("session")
                        if(id.isBlank() || j.optString("nonce").isBlank())continue
                        android.util.Log.i("UDP-RDP","Capabilities RX $kind: $from -> ${s.localSocketAddress}")
                        val status=when {
                            j.optString("connection",kind)!=kind->"wrongRoute"
                            j.optInt("wire")!=Wire.VERSION || j.optInt("capSchema")!=CodecNegotiation.SCHEMA->"incompatible"
                            drainingSessions.get()!=0 || (session!=null && (session!=id || sessionControl!==s || peer?.address!=from.address))->"busy"
                            else->"ok"
                        }
                        if(status!="ok"){
                            val answer=org.json.JSONObject().put("nonce",j.optString("nonce")).put("status",status)
                                .put("connection",j.optString("connection",kind)).put("wire",Wire.VERSION).put("capSchema",CodecNegotiation.SCHEMA)
                            runCatching { Wire.send(s,from.address,from.port,Wire.control("capabilitiesAck",id,answer)) }
                                .onFailure { android.util.Log.w("UDP-RDP","Capabilities $status reply failed: $kind $from",it) }
                            continue
                        }
                        if(status=="ok") {
                            val requestKey=if(slot.kind==ControlKind.USB)null else j.toString()
                            val previous=cachedAnswer
                            if(requestKey!=null && requestKey==cachedRequest && previous!=null) {
                                runCatching { Wire.send(s,from.address,from.port,previous) }
                                    .onFailure { android.util.Log.w("UDP-RDP","Cached capabilities reply failed: $from",it) }
                                continue
                            }
                            val answer=(if(slot.kind==ControlKind.USB)CodecNegotiation.answer(j,decoders)
                                else CodecNegotiation.answerWireless(j,controlDecoders)).put("status","ok").put("connection",kind)
                            if(j.optInt("ltr",0)==1){
                                answer.put("ltr",1)
                                if(j.optInt("ltrProfiles",0)==1)answer.put("ltrProfiles",1)
                            }
                            runCatching {
                                @Suppress("DEPRECATION") val mode=windowManager.defaultDisplay.mode
                                answer.put("displayLong",maxOf(mode.physicalWidth,mode.physicalHeight)).put("refreshHz",mode.refreshRate.toDouble())
                            }
                            @Suppress("DEPRECATION") val wifi=runCatching { getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo }.getOrNull()
                            if(slot.kind==ControlKind.LAN && Build.VERSION.SDK_INT>=29 && wifi!=null && wifi.rxLinkSpeedMbps>0)answer.put("rxLinkMbps",wifi.rxLinkSpeedMbps)
                            val response=Wire.control("capabilitiesAck",id,answer)
                            if(requestKey!=null){cachedRequest=requestKey;cachedAnswer=response}
                            runCatching { Wire.send(s,from.address,from.port,response) }
                                .onSuccess {
                                    negotiatedPeer=from;negotiatedSession=id
                                    android.util.Log.i("UDP-RDP","Capabilities ACK $kind: $from; match="+answer.optString("match","exact")+"; accepted="+answer.optJSONArray("accepted")?.length())
                                }
                                .onFailure { android.util.Log.w("UDP-RDP","Capabilities reply failed",it) }
                        }
                        continue
                    }
                    if(j.optString("type")=="probe") {
                        val id=session; val current=spec
                        if(id!=null && sessionControl===s && peer==from && j.optString("session")==id && j.optInt("wire")==Wire.VERSION && current!=null && j.optInt("generation")==current.generation) {
                            val answer=Wire.control("probeAck",id,org.json.JSONObject().put("wire",Wire.VERSION).put("generation",current.generation).put("id",j.optLong("id")).put("t0",j.optLong("t0")).put("t1",arrivedUs))
                            runCatching { Wire.send(s,from.address,from.port,answer) }
                        }
                        continue
                    }
                    // Native Wi-Fi LTR ACK is time-critical and touches only the
                    // synchronized recovery state, not the Activity UI.
                    if(slot.kind==ControlKind.LAN && j.optString("type")=="ltrAck" && spec?.isNativeUdp==true) {
                        val player=playback
                        val binding=player?.ltrControlRoute
                        if(player!=null && binding!=null && j.optInt("wire")==Wire.VERSION &&
                            binding.matches(j.optString("session"),j.optInt("generation",-1),j.optLong("decoderEpoch",-1),s,from) &&
                            currentLtrRoute(binding))
                            player.acknowledgeRemoteLtr(j.optLong("anchor",-1))
                        continue
                    }
                    if(start && j.optString("connection",kind)!=kind){traceStart("rejected: connection kind");continue}
                    val verified=lanPeerVerified
                    handler.post { if(active.get() && slot.socket===s && !s.isClosed) onControl(j,from,arrivedUs,s,route,slot.kind,verified,traceStart) }
                }
            } catch(e:Exception) {
                if(active.get() && epoch.get()==token) android.util.Log.e("UDP-RDP","Control socket: $kind",e)
            } finally {
                local?.close()
                handler.postDelayed({
                    if(active.get() && epoch.get()==token){
                        if(local!=null && sessionControl===local && session!=null) {
                            receiverError="Управляющий канал $kind закрыт";stopSession(false)
                        }
                        slot.requested=false;syncBeacons()
                    }
                },1000)
            }
        }
    }
    // One bounded reply worker instead of creating a thread for every
    // heartbeat/telemetry/IDR. Independent probe replies remain immediate.
    private val replyWorker=ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,ArrayBlockingQueue<Runnable>(32),
        { task -> Thread(task,"receiver-control-reply") },ThreadPoolExecutor.DiscardOldestPolicy())
    private val telemetryWorker=ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,ArrayBlockingQueue<Runnable>(4),
        { task -> Thread(task,"receiver-telemetry") },ThreadPoolExecutor.DiscardOldestPolicy())
    override fun onDestroy(){
        updater.destroy()
        replyWorker.shutdownNow();telemetryWorker.shutdownNow()
        super.onDestroy()
    }
    private fun currentLtrRoute(binding:LtrControlRoute):Boolean {
        val current=spec ?: return false
        return active.get() && drainingSessions.get()==0 && current.ltr && current.isNativeUdp &&
            lanControl.socket===binding.socket && !binding.socket.isClosed &&
            binding.matches(session,current.generation,playbackToken,sessionControl,peer)
    }
    private fun reply(kind:String,extra:org.json.JSONObject=org.json.JSONObject(),ltrRoute:LtrControlRoute?=null) {
        if(ltrRoute!=null && !currentLtrRoute(ltrRoute))return
        val s=ltrRoute?.socket ?: sessionControl ?: return
        val p=ltrRoute?.peer ?: peer ?: return
        val id=ltrRoute?.session ?: session ?: return
        val bytes=Wire.control(kind,id,extra)
        val worker=if(kind=="telemetry"||kind=="videoDiag")telemetryWorker else replyWorker
        if(!worker.isShutdown)worker.execute {
            if(!s.isClosed && session==id && peer==p && (ltrRoute==null || currentLtrRoute(ltrRoute)))
                runCatching { Wire.send(s,p.address,p.port,bytes) }
        }
    }
    private fun onControl(j:org.json.JSONObject,from:InetSocketAddress,arrivedUs:Long,socket:DatagramSocket,route:LocalRoute?,kind:ControlKind,lanPeerVerified:Boolean,traceStart:(String)->Unit) {
        val id=j.optString("session")
        if(id.isBlank()) return
        if(from.address.isLoopbackAddress && !usb.isPeer(from)){traceStart("rejected: UI usb peer");return}
        if(id==rejected) {
            traceStart("rejected: previous session")
            if(from==rejectedPeer && j.optString("type")=="start") rejectedStop?.let { bytes -> thread { runCatching { Wire.send(socket,from.address,from.port,bytes) } } }
            return
        }
        if(drainingSessions.get()>0){traceStart("rejected: draining");return}
        if(session!=null && (session!=id || peer!=from || sessionControl!==socket)){traceStart("rejected: busy");return}
        if(j.optString("type")=="stop") { if(session==id) stopSession(false); return }
        if(j.optString("type")=="ltrAck") {
            val current=spec
            if(session==id && current?.ltr==true && j.optInt("wire")==Wire.VERSION &&
                j.optInt("generation")==current.generation && j.optLong("decoderEpoch",-1)==playbackToken)
                playback?.acknowledgeRemoteLtr(j.optLong("anchor",-1))
            return
        }
        if(j.optString("type")!="start") return
        if(kind==ControlKind.LAN && j.optString("connection",kind.tag)!=kind.tag){traceStart("rejected: UI connection kind");return}
        val next=StreamSpec.from(j) ?: run { traceStart("rejected: invalid StreamSpec");return }
        val startUs=j.optLong("t0",0L)
        if(session==id && spec?.generation==next.generation && startUs>0L && startUs<=lastStartUs)return
        val now=SystemClock.elapsedRealtime()
        if(session==null) {
            // The proof belongs to this received packet and current socket.
            // Do not redo a potentially forbidden UDP connect on the UI thread.
            if(kind==ControlKind.LAN && (route==null || !lanPeerVerified)){traceStart("rejected: missing LAN route proof");return}
            sessionUsb=kind==ControlKind.USB && usb.isPeer(from)
            if(kind==ControlKind.USB && !sessionUsb){traceStart("rejected: USB session peer");return}
            if(sessionUsb && next.transport!="tcp") { sessionUsb=false;traceStart("rejected: USB requires TCP");return }
            traceStart("accepted")
            sessionRoute=route
            receiverOptions=ReceiverOptions.from(j.optJSONObject("receiverOptions"))
            session=id; peer=from; spec=next;sessionControl=socket
            syncBeacons()
            runtimeAttempts=0;healthySince=0;sourceBlocked=false;diagnosticAt=0
            presentationRetryUsed=false;presentationMismatchSince=0L
            sessionAudio=SessionAudio(from.address,id.hashCode(),sessionRoute,receiverOptions.audioTargetMs)
            compatibilityAttempt=false;largeInputRequested=false;decoderHistory="";receiverError="";cachedDecoder="";decoderRestarted=false;recovery.reset(now);recoveryVisible=false;videoStallVisible=false
            telemetry.clear();telemetrySeq=0;telemetryStart=SystemClock.elapsedRealtime();lastTelemetryReply=0;lastTelemetrySeq=0;rxLinkMbps=0
            wifiLockMode=android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            if(!sessionUsb) {
                @Suppress("DEPRECATION")
                val requested=if(Build.VERSION.SDK_INT<34 && receiverOptions.wifiHigh) android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF else wifiLockMode
                fun acquire(mode:Int)=runCatching { getSystemService(android.net.wifi.WifiManager::class.java).createWifiLock(mode,"UDP-RDP:playback").apply { setReferenceCounted(false); acquire() } }
                wifiLock=acquire(requested).getOrNull()
                if(wifiLock!=null)wifiLockMode=requested
                else if(requested!=wifiLockMode)wifiLock=acquire(wifiLockMode).getOrNull()
            }
            showPlayer()
        } else {
            val current=spec ?: return
            if(next.generation<current.generation) return
            if(next.generation!=current.generation) {
                spec=next
                healthySince=0
                compatibilityAttempt=runtimeAttempts>=2;largeInputRequested=false;decoderHistory="";receiverError="";cachedDecoder="";decoderRestarted=false;recovery.nextGeneration(now);recoveryVisible=false;videoStallVisible=false;rxLinkMbps=0
                // Every decoder generation receives a clean BufferQueue, even
                // when a sender recovery keeps exactly the same geometry.
                presentationMismatchSince=0L
                android.util.Log.i("UDP-RDP","Surface rebuild: gen ${current.generation}->${next.generation}; ${current.width}x${current.height}->${next.width}x${next.height}")
                rebuildPlayerSurface()
            } else {
                spec=next
                playback?.audioWanted=next.audio && !receiverOptions.mute
            }
        }
        if(startUs>0L)lastStartUs=startUs
        sessionAudio?.fecEnabled=!sessionUsb && j.optInt("audioFec")==AudioPacketFec.VERSION
        sessionAudio?.let { it.opusEnabled=j.optInt("audioOpus")==OpusPacket.VERSION && it.opusSupported }
        sessionAudio?.setEnabled(next.audio && !receiverOptions.mute)
        probeOnly=j.optBoolean("probeOnly",false)
        sourceBlocked=j.optBoolean("sourceBlocked",false)
        val player=playback
        recovery.heartbeat(now,if(j.has("sourceSeq"))j.optLong("sourceSeq") else if(j.has("videoSeq"))j.optLong("videoSeq") else player?.receivedSequence,player?.lastFrameReleasedMs ?: 0L,probeOnly,j.optLong("ackSilenceMs",0),j.optBoolean("sourceBlocked",false))
        updateRecovery()
        if(session!=id)return
        playback?.let { p ->
            p.actualBitrate=j.optInt("actualBitrate",0);p.sourceDrops=j.optInt("sourceDrops",0)
            p.senderStats=List(8){ index -> j.optJSONArray("senderStats")?.optDouble(index,Double.NaN)?.takeIf { it.isFinite()&&it>=0 } }
            if(j.has("clockOffsetUs")) { p.clockOffsetUs=j.optLong("clockOffsetUs");p.clockRttUs=j.optLong("clockRttUs",-1) }
        }
        // Control liveness is independent of codec/Surface initialization. The
        // sender attaches capture only once the current decoder actually is ready.
        val currentPlayer=playback
        // Older senders ignore heartbeat and still wait for a ready ACK.
        reply(if(currentPlayer?.ready==true)"ack" else "heartbeat",org.json.JSONObject().put("generation",next.generation).put("wire",Wire.VERSION)
            .put("decoderInfo",(decoderHistory+" "+currentPlayer?.decoderInfo.orEmpty()).trim().takeLast(480))
            .put("decoderReady",currentPlayer?.ready==true).put("decoderEpoch",playbackToken)
            .put("pictureReady",(currentPlayer?.lastFrameReleasedMs ?: 0L)>0L).put("videoStalled",videoStallVisible).put("rxLinkMbps",rxLinkMbps)
            .put("recovering",recoveryVisible || currentPlayer?.ready!=true).put("audioReady",sessionAudio?.playing==true).put("audioFec",if(sessionAudio?.fecEnabled==true)AudioPacketFec.VERSION else 0).put("audioOpus",if(sessionAudio?.opusEnabled==true)OpusPacket.VERSION else 0)
            .put("t0",j.optLong("t0",-1)).put("t1",arrivedUs).put("t2",System.nanoTime()/1000))
        if(telemetry.isNotEmpty() && (telemetrySeq!=lastTelemetrySeq || now-lastTelemetryReply>=750)){
            lastTelemetrySeq=telemetrySeq;lastTelemetryReply=now
            reply("telemetry",attachTelemetry(org.json.JSONObject().put("wire",Wire.VERSION)))
        }
    }
    /** Invalidate old callbacks before replacing the output. TextureView
     * Surfaces are ours; SurfaceView Surfaces belong to their holders. */
    private fun rebuildPlayerSurface() {
        val oldOutput=output
        val oldOwned=ownsOutput
        val oldPlayer=playback
        fit=null
        val token=++playbackToken
        playback=null;output=null;ownsOutput=false
        val done={
            if(oldOwned)oldOutput?.release()
            handler.post { if(active.get() && session!=null && playbackToken==token)showPlayer() }
            Unit
        }
        if(oldPlayer!=null)oldPlayer.close(done) else Playback.afterLifecycle(done)
    }
    private fun showPlayer() {
        beaconPulse?.cancel();beaconPulse=null;beaconGlow=null
        homeAmbient.setAnimating(false)
        spec?.let { requestDisplayCadence(it.fps) }
        fullscreen(true)
        val frame=FitFrame(this); fit=frame
        spec?.let { frame.setSize(it.width,it.height) }
        if(receiverOptions.surface) {
            val view=SurfaceView(this)
            view.holder.addCallback(object:SurfaceHolder.Callback {
                override fun surfaceCreated(h:SurfaceHolder) {
                    if(fit!==frame || session==null)return
                    output=h.surface; ownsOutput=false
                    reply("videoDiag",org.json.JSONObject().put("wire",Wire.VERSION).put("generation",spec?.generation).put("detail","SurfaceView created"));restartPlayback()
                }
                override fun surfaceChanged(h:SurfaceHolder,format:Int,w:Int,hgt:Int) {}
                override fun surfaceDestroyed(h:SurfaceHolder) {
                    if(fit!==frame)return
                    reply("videoDiag",org.json.JSONObject().put("wire",Wire.VERSION).put("generation",spec?.generation).put("detail","SurfaceView destroyed"))
                    playbackToken++;playback?.detachSurface();playback?.close();playback=null;output=null;ownsOutput=false
                }
            })
            frame.addView(view)
        } else {
            val view=TextureView(this)
            view.surfaceTextureListener=object:TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(t:SurfaceTexture,w:Int,h:Int) {
                    if(fit!==frame || session==null)return
                    output=Surface(t);ownsOutput=true;restartPlayback()
                }
                override fun onSurfaceTextureSizeChanged(t:SurfaceTexture,w:Int,h:Int) {}
                override fun onSurfaceTextureUpdated(t:SurfaceTexture) {}
                override fun onSurfaceTextureDestroyed(t:SurfaceTexture):Boolean {
                    if(fit===frame) {
                        playbackToken++
                        val oldPlayer=playback;val oldOutput=output;val oldOwned=ownsOutput
                        playback=null;output=null;ownsOutput=false
                        if(oldPlayer!=null) {
                            oldPlayer.close { if(oldOwned)oldOutput?.release();t.release() }
                            return false // keep SurfaceTexture alive until decoder is closed
                        }
                        if(oldOwned)oldOutput?.release()
                    }
                    return true
                }
            }
            frame.addView(view)
        }
        val container=FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        container.addView(frame,FrameLayout.LayoutParams(-1,-1))
        diagnostic=null
        if(receiverOptions.overlay) {
            diagnostic=TextView(this).apply {
                text=spec?.let { StreamOverlay.format(it.width,it.height,emptyList()) } ?: "— × — · — Мбит/с · — FPS · — мс";textSize=13f;setTextColor(Color.WHITE)
                background=Ui.shape(this@MainActivity,0xB0000000.toInt(),10,0x30FFFFFF)
                setPadding(Ui.dp(this@MainActivity,12),Ui.dp(this@MainActivity,6),Ui.dp(this@MainActivity,12),Ui.dp(this@MainActivity,6))
            }
            val lp=FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.LEFT).apply {
                leftMargin=Ui.dp(this@MainActivity,18);topMargin=Ui.dp(this@MainActivity,18)
            }
            container.addView(diagnostic!!,lp)
        }
        val indicator=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
            background=Ui.shape(this@MainActivity,if(Ui.isLight)Ui.cardFill else 0xE61B201E.toInt(),20,Ui.outline)
            setPadding(Ui.dp(this@MainActivity,28),Ui.dp(this@MainActivity,20),Ui.dp(this@MainActivity,28),Ui.dp(this@MainActivity,20))
        }
        val progress=ProgressBar(this).apply { isIndeterminate=true;indeterminateTintList=ColorStateList.valueOf(Ui.mint) }
        indicator.addView(progress,LinearLayout.LayoutParams(Ui.dp(this,44),Ui.dp(this,44)))
        loadingText=Ui.text(this,"Попытка подключения",18f).apply { gravity=Gravity.CENTER }
        indicator.addView(loadingText,LinearLayout.LayoutParams(-2,-2).apply { topMargin=Ui.dp(this@MainActivity,10) })
        loading=indicator
        container.addView(indicator,FrameLayout.LayoutParams(-2,-2,Gravity.CENTER))
        setContentView(container)
    }
    private fun restartPlayback() {
        presentationMismatchSince=0L
        val token=++playbackToken
        playback?.close(); playback=null
        val s=spec ?: return; val out=output ?: return; val address=peer?.address ?: return
        requestDisplayCadence(s.fps)
        if(receiverOptions.surface && Build.VERSION.SDK_INT>=30)runCatching {
            if(Build.VERSION.SDK_INT>=31)
                out.setFrameRate(s.fps.toFloat(),Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
            else out.setFrameRate(s.fps.toFloat(),Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
        }.onFailure { android.util.Log.w("UDP-RDP","Surface frame rate hint unavailable",it) }
        diagnostic?.text=StreamOverlay.format(s.width,s.height,emptyList())
        val id=session
        val endpoint=peer
        val controlSocket=sessionControl
        val ltrRoute=if(!sessionUsb && s.isNativeUdp && s.ltr && id!=null && endpoint!=null && controlSocket!=null)
            LtrControlRoute(id,s.generation,token,controlSocket,endpoint) else null
        val audioEngine=sessionAudio ?: return
        @Suppress("DEPRECATION") val refresh=windowManager.defaultDisplay.refreshRate
        val player=Playback(s,out,address,receiverOptions.low,!receiverOptions.mute,receiverOptions.balanced,refresh,{ networkLoss, requestIdr, overload, fecPressure, recoveryId, keySubmitted ->
            val eventMonoUs=if(s.isNativeUdp)System.nanoTime()/1000 else -1L
            handler.post {
                if(session==id && spec?.generation==s.generation && playbackToken==token) {
                    val message=org.json.JSONObject().put("generation",s.generation).put("wire",Wire.VERSION).put("networkLoss",networkLoss).put("requestIdr",requestIdr).put("overload",overload).put("fecPressure",fecPressure)
                    if(s.isNativeUdp && recoveryId>0L)message.put("decoderEpoch",token).put("recoveryId",recoveryId).put("keySubmitted",keySubmitted).put("diagMonoUs",eventMonoUs)
                    reply("idr",message)
                }
            }
        },{ interval, values ->
            val stamp=SystemClock.elapsedRealtime()
            handler.post {
                if(session==id && spec?.generation==s.generation && playbackToken==token) {
                    diagnostic?.let { view -> val next=StreamOverlay.format(s.width,s.height,values);if(view.text.toString()!=next)view.text=next }
                    val sample=org.json.JSONArray().put(++telemetrySeq).put((stamp-telemetryStart).coerceAtLeast(0))
                        .put(interval).put(s.generation)
                    @Suppress("DEPRECATION")
                    val wifi=runCatching { getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo }.getOrNull()
                    rxLinkMbps=if(!sessionUsb && Build.VERSION.SDK_INT>=29) wifi?.rxLinkSpeedMbps?.coerceAtLeast(0) ?: 0 else 0
                    val wifiValues=listOf(
                        if(wifiLock?.isHeld==true)1.0 else 0.0,
                        if(sessionUsb)null else wifi?.rssi?.takeIf { it in -126..-1 }?.let { -it.toDouble() },
                        if(sessionUsb)null else wifi?.frequency?.takeIf { it>0 }?.toDouble(),
                        rxLinkMbps.takeIf { it>0 }?.toDouble()
                    )
                    (values.take(54)+wifiValues+values.drop(54).dropLast(24)+resourceTelemetry(stamp)+values.takeLast(24)).forEach { value -> sample.put(if(value!=null && value.isFinite()) kotlin.math.round(value*100.0)/100.0 else org.json.JSONObject.NULL) }
                    telemetry.addLast(sample)
                    while(telemetry.size>3) telemetry.removeFirst()
                }
            }
        },compatibilityAttempt,decoderPrefs.getString(decoderKey(s),null),
            displayRefresh={ @Suppress("DEPRECATION") val hz=windowManager.defaultDisplay.refreshRate;hz },sessionAudio=audioEngine,runtimeFallback=runtimeAttempts>0,largeInputRequested=largeInputRequested,route=sessionRoute,
            requestedPacerWaitMs=receiverOptions.pacerWaitMs,phaseMode=receiverOptions.phaseMode,usbSession=sessionUsb,
            ltrControlRoute=ltrRoute,
            requestRemoteLtr={ anchor ->
                val request=org.json.JSONObject().put("wire",Wire.VERSION).put("generation",s.generation)
                    .put("decoderEpoch",token).put("anchor",anchor)
                if(ltrRoute!=null)reply("ltrRequest",request,ltrRoute)
                else handler.post {
                    if(session==id && spec?.generation==s.generation && playbackToken==token)
                        reply("ltrRequest",request)
                }
            },reportRemoteLtr={ detail ->
                handler.post {
                    if(session==id && spec?.generation==s.generation && playbackToken==token)
                        reply("videoDiag",org.json.JSONObject().put("wire",Wire.VERSION).put("generation",s.generation).put("detail",detail))
                }
            },
            reportLink={ f ->
                val eventMonoUs=System.nanoTime()/1000
                handler.post {
                if(session==id && spec?.generation==s.generation && playbackToken==token)reply("linkFeedback",org.json.JSONObject().put("wire",Wire.VERSION).put("generation",s.generation).put("decoderEpoch",token).put("sequence",f.sequence).put("packets",f.packets).put("repaired",f.repaired).put("missingShards",f.missingShards).put("expired",f.expired).put("socketDrops",f.socketDrops).put("fullBatches",f.fullBatches).put("pendingPeak",f.pendingPeak).put("lateFrames",f.lateFrames).put("decoderOverload",f.decoderOverload).put("diagMonoUs",eventMonoUs))
            } }) { e ->
            handler.post {
                if(session==id && spec?.generation==s.generation && playbackToken==token) {
                    val info=playback?.decoderInfo.orEmpty()
                    val reason=e.message ?: e.javaClass.simpleName
                    android.util.Log.e("UDP-RDP","Decoder failure: $info; $reason",e)
                    if(e is Playback.DecoderFailure && e.cause is Playback.InputCapacityFailure && !largeInputRequested && output?.isValid==true) {
                        largeInputRequested=true;decoderRestarted=true;healthySince=0L
                        decoderPrefs.edit().remove(decoderKey(s)).apply()
                        decoderHistory=("$info; input capacity retry: $reason;").take(260)
                        recovery.retryPlayback(SystemClock.elapsedRealtime())
                        loading?.visibility=View.VISIBLE
                        rebuildPlayerSurface()
                    } else if(e is Playback.DecoderFailure && !e.rendered && !compatibilityAttempt && output?.isValid==true) {
                        decoderHistory=("$info; retry: $reason;").take(260)
                        compatibilityAttempt=true
                        recovery.retryPlayback(SystemClock.elapsedRealtime())
                        restartPlayback()
                    } else if(e is Playback.DecoderFailure && e.rendered && runtimeAttempts<2 && output?.isValid==true) {
                        runtimeAttempts++;decoderRestarted=true;compatibilityAttempt=runtimeAttempts>=2
                        decoderPrefs.edit().remove(decoderKey(s)).apply()
                        decoderHistory=("$info; runtime retry: $reason;").take(260)
                        recovery.retryPlayback(SystemClock.elapsedRealtime())
                        loading?.visibility=View.VISIBLE
                        rebuildPlayerSurface()
                    } else {
                        receiverError=reason
                        Toast.makeText(this,"Декодер: "+reason.take(220),Toast.LENGTH_LONG).show()
                        stopSession(true)
                    }
                }
            }
        }
        // Publish the exact player/route before its worker can issue LTR requests.
        playback=player
        player.start()
    }
    private fun stopSession(notify:Boolean) {
        if(session==null || closingSession) return
        closingSession=true;closingUsb=sessionUsb;drainingSessions.incrementAndGet()
        resourceToken++;resourceResult.set(null);lastResourceRequest=SystemClock.elapsedRealtime()
        val address=peer;val id=session;val oldRoute=sessionRoute
        rejected=session;rejectedPeer=address
        val extra=attachTelemetry(org.json.JSONObject().put("wire",Wire.VERSION))
        val info=(decoderHistory+" "+playback?.decoderInfo.orEmpty()).trim()
        if(info.isNotBlank()) extra.put("decoderInfo",info.takeLast(480))
        if(receiverError.isNotBlank()) extra.put("receiverError",receiverError.take(360))
        val batch=extra.optJSONArray("telemetry")
        while(batch!=null && batch.length()>0 && extra.toString().toByteArray(Charsets.UTF_8).size>1100) batch.remove(0)
        rejectedStop=if(id!=null) Wire.control("stop",id,extra) else null
        playbackToken++
        val notification=if(notify && address!=null) rejectedStop?.let { bytes ->
            thread(name="stop-notify",isDaemon=true) {
                runCatching { Wire.socket(route=oldRoute,peer=address.address).use { socket ->
                    repeat(3) { Wire.send(socket,address.address,address.port,bytes);if(it<2)Thread.sleep(40) }
                } }
            }
        } else null
        telemetry.clear()
        replyWorker.queue.clear();telemetryWorker.queue.clear()
        requestDisplayCadence(0)
        val oldAudio=sessionAudio;sessionAudio=null
        runCatching { wifiLock?.release() };wifiLock=null
        dialog?.dismiss(); dialog=null
        val oldPlayer=playback;val oldOutput=output;val oldOwned=ownsOutput;val token=playbackToken
        playback=null;output=null;ownsOutput=false;fit=null;diagnostic=null;loading=null;loadingText=null;recoveryVisible=false;videoStallVisible=false;probeOnly=false;session=null;peer=null;spec=null;sessionControl=null
        sessionUsb=false;sessionRoute=null;lastStartUs=0L
        syncBeacons()
        val pending=java.util.concurrent.atomic.AtomicInteger(3)
        val done={
            if(pending.decrementAndGet()==0)handler.post { finishSessionDrain(token) }
            Unit
        }
        val videoDone={ try { if(oldOwned)oldOutput?.release() } finally { done() } }
        if(oldPlayer!=null)oldPlayer.close(videoDone) else Playback.afterLifecycle(videoDone)
        if(oldAudio!=null)oldAudio.close(done) else done()
        if(notification!=null)thread(name="stop-notify-join",isDaemon=true){notification.join();done()} else done()
    }
    private fun finishSessionDrain(token:Long,started:Long=SystemClock.elapsedRealtime()) {
        if(closingUsb && !usb.mediaIdle()) {
            if(SystemClock.elapsedRealtime()-started>=3000L)usb.abortMedia()
            handler.postDelayed({finishSessionDrain(token,started)},50);return
        }
        closingUsb=false;usb.update(false,false)
        if(!active.get())usb.stop()
        closingSession=false;drainingSessions.decrementAndGet()
        if(active.get() && !isDestroyed) {
            syncBeacons()
            if(session==null && playbackToken==token)showHome()
        }
    }
    @Deprecated("Legacy Back callback for TV remotes")
    override fun onBackPressed() {
        if(session!=null) {
            if(dialog?.isShowing==true) return
            val builder=AlertDialog.Builder(this).setTitle("Завершить трансляцию?")
                .setNegativeButton("Продолжить просмотр") { _,_-> dialog=null }
                .setPositiveButton("Да, выйти") { _,_-> stopSession(true) }
            dialog=builder.create()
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
