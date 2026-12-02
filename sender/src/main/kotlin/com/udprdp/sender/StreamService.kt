package com.udprdp.sender

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.*
import android.media.projection.*
import android.os.*
import android.view.Surface
import com.udprdp.common.*
import java.net.*
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import android.os.Process
import kotlin.concurrent.thread
import kotlin.math.*

class StreamService:Service() {
    companion object {
        const val START="com.udprdp.START"; const val STOP="com.udprdp.STOP"; const val AUDIO="com.udprdp.AUDIO"
        const val DISPLAY_POWER_SET="com.udprdp.DISPLAY_POWER_SET"
        const val CONSOLE_MENU="com.udprdp.CONSOLE_MENU"
        @Volatile var consoleMenuId=0L; private set
        @Volatile private var consoleMenuChoice=0
        @Volatile var screenControlEnabled=false; private set
        @Volatile var consoleReady=false; private set
        @Volatile var screenOffWanted=false; private set
        @Volatile var running=false; private set
        @Volatile var targetAddress: String? = null; private set
        @Volatile var connected=false; private set
        @Volatile var reconnecting=false; private set
        @Volatile var startupStatus=""; private set
        @Volatile var lockedSummary=""; private set
    }
    private val active=AtomicBoolean(false)
    private val main=Handler(Looper.getMainLooper())
    // Projection and codec lifecycle are serialized off the UI thread.
    private val owner=HandlerThread("stream-lifecycle").apply { start() }
    private val handler=Handler(owner.looper)
    private val destroyed=AtomicBoolean(false)
    private var projection:MediaProjection?=null
    private var display:VirtualDisplay?=null
    private var encoder:MediaCodec?=null
    private var surface:Surface?=null
    private var encodeThread:Thread?=null
    private var encoderOutput:EncoderOutput?=null
    private var asyncRejected=false
    private var fallbackCodecName:String?=null
    private val networkStopFailed=AtomicBoolean(false)
    private var vendorLatencyRejected=false
    @Volatile private var activeNativeTx:NativeVideo?=null
    @Volatile private var lastEncoderOutputMs=0L
    @Volatile private var firstSourceOutputGeneration=0
    @Volatile private var codecCallStartedMs=0L
    @Volatile private var codecCallName="idle"
    private inline fun <T> codecCall(name:String,action:()->T):T {
        codecCallName=name;codecCallStartedMs=SystemClock.elapsedRealtime()
        return try { action() } finally {codecCallStartedMs=0L;codecCallName="idle"}
    }
    private val sourceWatch=object:Runnable {
        override fun run() {
            if(!active.get())return
            val now=SystemClock.elapsedRealtime()
            val call=codecCallStartedMs
            val lifecycleCall=when(codecCallName) {"configure","createInputSurface","start","stop","release" -> true;else -> false}
            if(call>0 && now-call>=(if(lifecycleCall)5000L else 2500L)) {
                sourceBlockedSince.compareAndSet(0,call)
                sessionReport?.noteEncoder("Codec call stuck operation=$codecCallName ms=${now-call}; lastOutputMs=$lastEncoderOutputMs",generation)
                fail(IllegalStateException("Аппаратный кодер не отвечает"));return
            }
            if(screenControlEnabled && consoleReady && screenOffWanted)updateDisplayPower()
            main.postDelayed(this,250)
        }
    }
    private val sourceBlockedSince=AtomicLong()
    private val sourceProgress=AtomicLong()
    private val waitingKeyDrops=AtomicInteger()
    private val queueDrops=AtomicInteger()
    private val callbackDrainWindow=SourceAgeWindow()
    private var cpuLock:PowerManager.WakeLock?=null
    // Main-thread only; no work on the encoder or network threads.
    private var displayPower:DisplayPowerController?=null
    @Volatile private var consoleProfile:ConsoleDisplayProfile?=null
    @Volatile private var restoringConsole=false
    private var originalShortEdge=0
    private val menuTimeout=Runnable { closeConsoleMenu() }
    private fun closeConsoleMenu() {
        main.removeCallbacks(menuTimeout);consoleMenuId=0L;consoleMenuChoice=0
    }
    private fun openConsoleMenu() {
        if(!active.get() || !screenControlEnabled || !consoleReady || restoringConsole || !connected)return
        if(consoleMenuId==0L) {
            consoleMenuChoice=0
            consoleMenuId=SystemClock.elapsedRealtime().coerceAtLeast(1L)
        }
        main.removeCallbacks(menuTimeout);main.postDelayed(menuTimeout,30000L)
    }
    private fun handleConsoleMenu(action:String) {
        if(action=="open"){openConsoleMenu();return}
        if(consoleMenuId==0L)return
        when(action) {
            "up","down" -> {
                consoleMenuChoice=1-consoleMenuChoice
                main.removeCallbacks(menuTimeout);main.postDelayed(menuTimeout,30000L)
            }
            "select" -> if(consoleMenuChoice==0)exitConsoleMode() else stopFromConsoleMenu()
            "disable" -> exitConsoleMode()
            "stop" -> stopFromConsoleMenu()
            "cancel" -> closeConsoleMenu()
        }
    }
    private fun stopFromConsoleMenu() {
        closeConsoleMenu()
        endReason="Остановка из меню консоли";stopSelf()
    }
    private fun exitConsoleMode() {
        if(!active.get() || !screenControlEnabled || !consoleReady || restoringConsole)return
        val controller=displayPower ?: return
        restoringConsole=true
        closeConsoleMenu()
        screenOffWanted=false
        GamepadHomeService.sessionChanged(false)
        startupStatus="Восстановление дисплея…"
        handler.post {
            pendingResize?.let { handler.removeCallbacks(it) };pendingResize=null
        }
        controller.close { restored ->
            if(!active.get())return@close
            if(!restored) {
                fail(IllegalStateException("Не удалось восстановить исходные параметры дисплея"))
                return@close
            }
            displayPower=null
            screenControlEnabled=false;consoleReady=false
            getSharedPreferences("settings",MODE_PRIVATE).edit().putBoolean("console_mode_v1",false).apply()
            refreshDisplayNotification()
            // The same MediaProjection and VirtualDisplay survive the change.
            // Wait briefly for WindowManager to publish its restored metrics.
            main.postDelayed({
                if(active.get()) {
                    val metrics=android.util.DisplayMetrics()
                    @Suppress("DEPRECATION")
                    getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)?.getRealMetrics(metrics)
                    handler.post {
                        if(!active.get())return@post
                        options?.putExtra("shortEdge",originalShortEdge)
                        consoleProfile=null
                        restoringConsole=false
                        if(metrics.widthPixels>0 && metrics.heightPixels>0) {
                            startupStatus="Возврат к обычной трансляции…"
                            // Invalidate any result negotiated for the console profile.
                            if(configurationInFlight)configurationSerial++
                            configurationInFlight=false
                            scheduleConfiguration(metrics.widthPixels,metrics.heightPixels)
                        } else fail(IllegalStateException("Не удалось определить восстановленный размер дисплея"))
                    }
                }
            },500L)
        }
    }
    private fun setDisplayPowerWanted(off:Boolean) {
        if(!active.get() || !screenControlEnabled || restoringConsole || screenOffWanted==off)return
        screenOffWanted=off
        updateDisplayPower()
        refreshDisplayNotification()
    }
    private fun updateDisplayPower() {
        if(!active.get() || !screenOffWanted) {
            displayPower?.setEnabled(false)
            return
        }
        if(!consoleReady || !connected || lastEncoderOutputMs<=0L)return
        displayPower?.setEnabled(true)
    }
    private var audioThread:Thread?=null
    private var audioStopRequested:Thread?=null
    @Volatile private var audioRecord:AudioRecord?=null
    private var control:DatagramSocket?=null
    private var controlThread:Thread?=null
    private var video:DatagramSocket?=null
    // PCM uses a worker-owned nonblocking DatagramChannel, never a shared blocking socket.
    private var host:InetAddress?=null
    private var options:Intent?=null
    private var receiverOptions = ReceiverOptions()
    private var session=""
    @Volatile private var sessionReport:SessionReport?=null
    @Volatile private var endReason="Остановка на смартфоне / завершение сервиса"
    private var generation=0
    private val frameId=AtomicInteger(0)
    private val audioId=AtomicInteger(0)
    @Volatile private var spec:StreamSpec?=null
    @Volatile private var audioEnabled=false
    @Volatile private var encoderToken=0
    @Volatile private var audioToken=0
    private val audioRetryAttempt=AtomicInteger()
    @Volatile private var acknowledgedGeneration=0
    private val acknowledged:Boolean get()=spec?.generation?.let { it==acknowledgedGeneration }==true
    @Volatile private var remoteAudioReady=false
    @Volatile private var remoteAudioFec=false
    @Volatile private var lastAck=0L
    private val requestSync=AtomicBoolean(false)
    private val confirmedLossSync=AtomicBoolean(false)
    private val sentPayloadBytes=AtomicLong()
    @Volatile private var actualBitrate=0
    @Volatile private var emergencyBitrate=0
    private val rateChanges=AtomicInteger()
    private val sourceDrops=AtomicInteger()
    private val encodedFrames=AtomicInteger()
    private val sentFrames=AtomicInteger()
    private val sentKeys=AtomicInteger()
    private val sendFailures=AtomicInteger()
    private val sendMaxUs=AtomicInteger()
    private val sendQueueMaxUs=AtomicInteger()
    private val copyMaxUs=AtomicInteger()
    private val drainToQueueMaxUs=AtomicInteger()
    private val maxFrameBytes=AtomicInteger()
    @Volatile private var nativeTxStats="—"
    private val idrRx=AtomicInteger()
    private val idrCodec=AtomicInteger()
    private val fecPressure=AtomicBoolean(false)
    @Volatile private var fecLevel=3
    private fun maxCounter(counter:AtomicInteger,value:Int) {
        while(true){val old=counter.get();if(value<=old||counter.compareAndSet(old,value))return}
    }
    @Volatile private var wifiLock:android.net.wifi.WifiManager.WifiLock?=null
    @Volatile private var clockOffsetUs:Long?=null
    @Volatile private var clockRttUs=Long.MAX_VALUE
    @Volatile private var bestClockRttUs=Long.MAX_VALUE
    private val ageWindow=SourceAgeWindow()
    private var sourceW=0; private var sourceH=0
    private var wantedW=0; private var wantedH=0
    private var configurationSerial=0
    private var networkReady=false
    private var controlStarted=false
    @Volatile private var attachedGeneration=0
    @Volatile private var attachedAtMs=0L
    private var startupRetried=false
    private var sourceRecoveryCount=0
    private var lastSourceRecoveryMs=0L
    private var virtualWidth=0
    private var virtualHeight=0
    private var virtualDpi=0
    private var captureVisible=true
    private var sourceRecoveryNoticeMs=0L
    @Volatile private var smoothPackets=false
    @Volatile private var videoCongested=false
    @Volatile private var remoteDecoderEpoch=0L
    private val localVideoPressure=AtomicInteger()
    private data class EncoderChoice(val info:MediaCodecInfo,val mode:VideoMode)
    private var selectedEncoder:EncoderChoice?=null
    private data class Negotiated(val choices:List<EncoderChoice>,val detail:String)
    private class EncoderStartupFailure(cause:Throwable):IllegalStateException("Аппаратный кодер не запустился: ${cause.message}",cause)
    private data class LockedStreamProfile(val mode:VideoMode,val bitrate:Int)
    @Volatile private var lockedProfile:LockedStreamProfile?=null
    private var configurationInFlight=false
    private val videoSequence=java.util.concurrent.atomic.AtomicLong()
    private fun offers(w:Int,h:Int):List<EncoderChoice> {
        val i=requireNotNull(options)
        val locked=lockedProfile
        val requested=i.getStringExtra("codec") ?: "video/avc"
        val resolution=StreamResolution.fromShortEdge(i.getIntExtra("shortEdge",1080))
        val fps=locked?.mode?.fps ?: i.getIntExtra("fps",60)
        val bitrate=locked?.bitrate ?: i.getIntExtra("bitrate",12_000_000).coerceIn(2_000_000,50_000_000)
        val ideal=resolution.dimensions(w,h)
        // Rotation already creates a new generation. Recheck the requested
        // size/codec for the new orientation; a portrait-only limitation must
        // not force an unnecessary downgrade in a landscape game.
        val requestedShort=minOf(ideal.width,ideal.height)
        val tiers=CompatibleVideoSizes.shortEdges(w,h,requestedShort)
        val mimes=CompatibleVideoSizes.codecOrder(requested)
        val encoders=CodecNegotiation.hardware(true)
        val result=ArrayList<EncoderChoice>()
        // Gather at most two distinct aligned sizes per codec per tier.
        // Ranking is resolution first, then the requested codec, then hardware
        // performance points. Every offered tuple has passed the real size/rate
        // and bitrate checks on this sender; the receiver independently agrees.
        for(short in tiers) for(mime in mimes) {
            val candidates=ArrayList<EncoderChoice>()
            for(info in encoders) {
                if(!info.supportedTypes.any { it.equals(mime,true) })continue
                runCatching {
                    val vc=info.getCapabilitiesForType(mime).videoCapabilities
                    if(bitrate !in vc.bitrateRange.lower..vc.bitrateRange.upper)return@runCatching
                    for(size in CompatibleVideoSizes.aligned(w,h,short,vc.widthAlignment,vc.heightAlignment)) {
                        val mode=VideoMode(mime,size.width,size.height,fps)
                        if(size.width in 16..4096 && size.height in 16..4096 && CodecNegotiation.supports(info,mode))
                            candidates.add(EncoderChoice(info,mode))
                    }
                }
            }
            val ranked=candidates.sortedWith(compareByDescending<EncoderChoice> {
                it.mode.width.toLong()*it.mode.height
            }.thenByDescending { CodecNegotiation.performanceScore(it.info,it.mode) })
            var added=0
            for(choice in ranked) {
                if(result.any{it.mode==choice.mode})continue
                result.add(choice)
                if(result.size>=CodecNegotiation.MAX_MODES)return result
                if(++added>=2)break
            }
        }
        return result
    }
    private fun negotiate(w:Int,h:Int):Negotiated {
        val available=offers(w,h)
        check(available.isNotEmpty()) { "Источник: ни один аппаратный AVC/HEVC кодер не поддерживает ${w}×${h} с выбранными FPS и битрейтом, включая совместимые размеры. Попробуйте меньший FPS." }
        val target=requireNotNull(host)
        val nonce=UUID.randomUUID().toString()
        val modes=org.json.JSONArray()
        available.forEach { modes.put(it.mode.json()) }
        val query=Wire.control("capabilities",session,org.json.JSONObject().put("wire",Wire.VERSION)
            .put("capSchema",CodecNegotiation.SCHEMA).put("nonce",nonce).put("modes",modes))
        Wire.socket().use { socket ->
            socket.soTimeout=120
            val buffer=ByteArray(2048)
            val deadline=SystemClock.elapsedRealtime()+1200
            var lastSend=0L
            while(active.get() && SystemClock.elapsedRealtime()<deadline) {
                val now=SystemClock.elapsedRealtime()
                if(now-lastSend>=250) { runCatching { Wire.send(socket,target,Wire.CONTROL,query) };lastSend=now }
                val packet=DatagramPacket(buffer,buffer.size)
                try { socket.receive(packet) } catch(_:SocketTimeoutException) { continue } catch(_:java.io.IOException) { continue }
                if(packet.address!=target || packet.port!=Wire.CONTROL)continue
                val reply=Wire.parse(buffer,packet.length) ?: continue
                if(reply.optString("session")!=session || reply.optString("type")!="capabilitiesAck" ||
                    reply.optString("nonce")!=nonce || reply.optInt("wire")!=Wire.VERSION ||
                    reply.optInt("capSchema")!=CodecNegotiation.SCHEMA)continue
                val accepted=reply.optJSONArray("accepted") ?: continue
                val indices=(0 until accepted.length()).map { accepted.optInt(it,-1) }.filter { it in available.indices }.toSet()
                val acceptedIndices=available.indices.filter { it in indices }
                // Prefer the requested resolution/codec. All alternatives retain
                // the selected FPS and bitrate, with no mid-session adaptation.
                val choice=acceptedIndices.firstOrNull()
                    ?: error("Приёмник не поддерживает ни один из ${available.size} совместимых режимов источника с выбранными FPS. Попробуйте меньший FPS.")
                val hardware=CodecNegotiation.hardware(true)
                val rate=lockedProfile?.bitrate ?: requireNotNull(options).getIntExtra("bitrate",12_000_000).coerceIn(2_000_000,50_000_000)
                val choices=acceptedIndices.flatMap { index ->
                    val primary=available[index]
                    val alternate=hardware.filter { it.name!=primary.info.name && CodecNegotiation.supports(it,primary.mode) &&
                        runCatching { rate in it.getCapabilitiesForType(primary.mode.mime).videoCapabilities.bitrateRange }.getOrDefault(false) }
                        .maxByOrNull { CodecNegotiation.performanceScore(it,primary.mode) }
                    listOf(primary)+listOfNotNull(alternate?.let{EncoderChoice(it,primary.mode)})
                }
                return Negotiated(choices,"confirmed; offered=${available.size}; accepted=${indices.size}; selected=$choice; requestedCodec=${options?.getStringExtra("codec")}")
            }
        }
        error("Нет подтверждения совместимых видеорежимов от приёмника")
    }
    private var pendingResize:Runnable?=null
    private fun debounceResize(w:Int,h:Int) {
        if(restoringConsole || w<=0||h<=0)return
        pendingResize?.let { handler.removeCallbacks(it) }
        val task=Runnable { pendingResize=null; if(active.get() && !restoringConsole && (wantedW!=w || wantedH!=h))scheduleConfiguration(w,h) }
        // Ignore transient orientation changes while a game opens.
        pendingResize=task;handler.postDelayed(task,450)
    }
    private fun scheduleConfiguration(w:Int,h:Int) {
        if(!active.get() || restoringConsole || w<=0 || h<=0)return
        wantedW=w;wantedH=h
        if(!networkReady || configurationInFlight)return
        startupRetried=false
        configurationInFlight=true
        val serial=++configurationSerial
        val requestedAt=SystemClock.elapsedRealtime()
        thread(name="codec-negotiation") {
            val result=runCatching {
                val negotiated=negotiate(w,h)
                val bitrate=lockedProfile?.bitrate ?: requireNotNull(options).getIntExtra("bitrate",12_000_000).coerceIn(2_000_000,50_000_000)
                Triple(negotiated.choices,bitrate,negotiated.detail)
            }
            handler.post {
                if(!active.get()||serial!=configurationSerial)return@post
                configurationInFlight=false
                if(restoringConsole)return@post
                // The orientation can change while capability queries are in flight.
                // Ignore both stale successes and stale failures before locking a mode.
                if(wantedW!=w || wantedH!=h) {
                    scheduleConfiguration(wantedW,wantedH);return@post
                }
                result.onSuccess { (choices,bitrate,detail) ->
                    val first=choices.first()
                    val previous=lockedProfile
                    if(previous?.mode==first.mode && selectedEncoder?.info?.name==first.info.name && encoder!=null && spec!=null && virtualDpi==(consoleProfile?.density ?: resources.displayMetrics.densityDpi)) {
                        sourceW=w;sourceH=h
                        sessionReport?.noteEncoder("Resize retained existing encoder: source=${w}x${h}; mode=${first.mode}",generation)
                        return@onSuccess
                    }
                    startupStatus="Подготовка видео…"
                    runCatching {
                        var started:EncoderChoice?=null
                        var failure:EncoderStartupFailure?=null
                        // Only startup/configure failures can try another agreed mode.
                        // Preserve FPS and bitrate, with no automatic quality change during play.
                        for((index,choice) in choices.take(6).withIndex()) {
                            if(!active.get())return@runCatching
                            selectedEncoder=choice
                            lockedProfile=LockedStreamProfile(choice.mode,bitrate)
                            sessionReport?.noteEncoder("Negotiation "+detail+"; mode="+choice.mode+
                                "; source=${w}x${h}; lockedBitrate=$bitrate; attempt=${index+1}; negotiationMs="+
                                (SystemClock.elapsedRealtime()-requestedAt),generation+1)
                            try {
                                reconfigure(w,h,"negotiated_fixed")
                                started=choice;break
                            } catch(e:EncoderStartupFailure) {
                                failure=e
                                sessionReport?.noteEncoder("Encoder candidate rejected: ${choice.mode}; ${e.message}",generation+1)
                            }
                        }
                        val choice=started ?: throw (failure ?: IllegalStateException("Нет запущенного видеорежима"))
                        val opts=requireNotNull(options)
                        val desired=StreamResolution.fromShortEdge(opts.getIntExtra("shortEdge",1080)).dimensions(w,h)
                        val wantedShort=minOf(desired.width,desired.height)
                        val actualShort=minOf(choice.mode.width,choice.mode.height)
                        if(actualShort.toLong()*100<wantedShort.toLong()*98 || choice.mode.mime!=(opts.getStringExtra("codec") ?: "video/avc")) {
                            val codecLabel=if(choice.mode.mime=="video/hevc")"HEVC" else "AVC"
                            val notice="Совместимый режим: ${choice.mode.width}×${choice.mode.height} · ${choice.mode.fps} FPS · $codecLabel"
                            main.post { if(active.get())android.widget.Toast.makeText(this,notice,android.widget.Toast.LENGTH_LONG).show() }
                        }
                        if(!controlStarted && active.get()) { controlStarted=true;startControl();restartAudio() }
                    }.onFailure { fail(it) }
                }.onFailure { fail(it) }
            }
        }
    }
    private val callback=object:MediaProjection.Callback() {
        override fun onStop() { if(active.get()){ endReason="Захват экрана остановлен системой или пользователем";main.post { if(!destroyed.get())stopSelf() } } }
        override fun onCapturedContentResize(width:Int,height:Int) {
            if(active.get()) {
                sessionReport?.noteEncoder("CapturedContentResize ${width}x${height}",generation)
                debounceResize(width,height)
            }
        }
        override fun onCapturedContentVisibilityChanged(isVisible:Boolean) {
            captureVisible=isVisible
            if(active.get())sessionReport?.noteEncoder("CapturedContentVisibility visible=$isVisible",generation)
        }
    }
    override fun onBind(i:Intent?)=null
    override fun onStartCommand(i:Intent?,flags:Int,startId:Int):Int {
        when(i?.action) {
            STOP -> { endReason="Остановка на смартфоне";stopSelf() }
            DISPLAY_POWER_SET -> if(i.hasExtra("screenOff"))setDisplayPowerWanted(i.getBooleanExtra("screenOff",false))
            CONSOLE_MENU -> handleConsoleMenu(i.getStringExtra("action").orEmpty())
            AUDIO -> if(active.get()) handler.post {
                if(!active.get())return@post
                val enabled=i.getBooleanExtra("audio",false) &&
                    checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED
                if(audioEnabled!=enabled) {
                    audioEnabled=enabled;audioRetryAttempt.set(0)
                    spec=spec?.copy(audio=enabled)
                    sessionReport?.noteEncoder("Audio transmission enabled=$enabled",spec?.generation ?: generation)
                    restartAudio()
                }
            }
            START -> if(!active.get()) {
                screenControlEnabled=i.getBooleanExtra("consoleMode",false)
                originalShortEdge=i.getIntExtra("normalShortEdge",i.getIntExtra("shortEdge",1080))
                restoringConsole=false;closeConsoleMenu()
                consoleReady=false
                screenOffWanted=screenControlEnabled
                foreground()
                active.set(true)
                main.removeCallbacks(sourceWatch);main.post(sourceWatch)
                runCatching { cpuLock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"UDP-RDP:active-stream").apply { setReferenceCounted(false); acquire() } }
                targetAddress=i.getStringExtra("ip")
                startupStatus="Проверка возможностей устройств…"
                running=true
                if(screenControlEnabled) {
                    startupStatus="Подготовка режима консоли…"
                    GamepadHomeService.sessionChanged(true)
                    val controller=DisplayPowerController(this, onApplied={ off ->
                        sessionReport?.noteEncoder("DisplayPower physical display off=$off",generation)
                    }, onError={ message -> if(active.get())fail(IllegalStateException(message)) })
                    displayPower=controller
                    controller.prepare(i.getIntExtra("shortEdge",1080)) { profile ->
                        if(active.get() && displayPower===controller) {
                            consoleProfile=profile
                            consoleReady=true
                            startupStatus="Проверка возможностей устройств…"
                            startCapture(i)
                        }
                    }
                } else startCapture(i)
            }
        }
        return START_NOT_STICKY
    }
    private fun startCapture(i:Intent) {
                handler.post {
                if(!active.get())return@post
                try {
                    options=i
                    receiverOptions=ReceiverOptions(i.getBooleanExtra("tvLow",true),i.getBooleanExtra("tvSurface",true),
                        i.getBooleanExtra("tvBalanced",false),i.getBooleanExtra("tvWifiHigh",false),
                        i.getBooleanExtra("tvMute",false),i.getBooleanExtra("tvOverlay",true))
                    session=UUID.randomUUID().toString();remoteAudioFec=false
                    endReason="Остановка на смартфоне / завершение сервиса"
                    sessionReport=if(i.getBooleanExtra("saveReport",true)) runCatching { SessionReport.open(this,i) }.onFailure {
                        android.util.Log.e("UDP-RDP","Could not create session report",it)
                        main.post { if(!destroyed.get())android.widget.Toast.makeText(this,"Не удалось создать отчёт в Download",android.widget.Toast.LENGTH_LONG).show() }
                    }.getOrNull() else null
                    runCatching { wifiLock=getSystemService(android.net.wifi.WifiManager::class.java).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY,"UDP-RDP:stream").apply { setReferenceCounted(false); acquire() } }
                    val permission=if(Build.VERSION.SDK_INT>=33) i.getParcelableExtra("permission",Intent::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra<Intent>("permission")
                    projection=getSystemService(MediaProjectionManager::class.java).getMediaProjection(i.getIntExtra("result",Activity.RESULT_OK),requireNotNull(permission))
                    projection!!.registerCallback(callback,handler)
                    audioEnabled=i.getBooleanExtra("audio",false)
                    val metrics=resources.displayMetrics
                    val bounds=if(Build.VERSION.SDK_INT>=30) getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds else android.graphics.Rect(0,0,metrics.widthPixels,metrics.heightPixels)
                    host=InetAddress.getByName(i.getStringExtra("ip"))
                    control=Wire.socket().apply { soTimeout=10 }
                    if(i.getStringExtra("transport")=="legacy") video=Wire.socket().apply { sendBufferSize=512*1024 }
                    if(active.get()) {
                        networkReady=true
                        scheduleConfiguration(consoleProfile?.width ?: if(wantedW>0)wantedW else bounds.width(),consoleProfile?.height ?: if(wantedH>0)wantedH else bounds.height())
                    }
                } catch(e:Exception) { fail(e) }
                }
    }
    private fun foreground() {
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("stream_active_v2","Активная трансляция UDP-RDP",NotificationManager.IMPORTANCE_LOW).apply {
            description="Постоянное уведомление во время передачи экрана и звука"
            setShowBadge(false)
        })
        startForeground(1,streamNotification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }
    private fun refreshDisplayNotification() {
        if(active.get() && !destroyed.get())runCatching { getSystemService(NotificationManager::class.java).notify(1,streamNotification()) }
    }
    private fun streamNotification():Notification {
        val stop=PendingIntent.getService(this,1,Intent(this,StreamService::class.java).setAction(STOP),PendingIntent.FLAG_IMMUTABLE)
        val open=PendingIntent.getActivity(this,2,if(screenControlEnabled)ConsoleLauncherActivity.openIntent(this) else Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder=Notification.Builder(this,"stream_active_v2").setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("UDP-RDP · Активная трансляция")
            .setContentText("Передача экрана по Wi-Fi работает в фоне").setContentIntent(open).setOngoing(true)
            .setOnlyAlertOnce(true).setShowWhen(true).setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null,"Остановить трансляцию",stop).build())
        if(Build.VERSION.SDK_INT>=31)builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if(screenControlEnabled) {
            val off=!screenOffWanted
            val display=PendingIntent.getService(this,if(off)3 else 4,Intent(this,StreamService::class.java)
                .setAction(DISPLAY_POWER_SET).putExtra("screenOff",off),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            builder.addAction(Notification.Action.Builder(null,if(off)"Выключить экран" else "Включить экран",display).build())
            builder.addAction(Notification.Action.Builder(null,"Библиотека игр",open).build())
        }
        return builder.build().apply { flags=flags or Notification.FLAG_NO_CLEAR }
    }
    private fun fail(t:Throwable) {
        if(destroyed.get())return
        endReason="Ошибка: "+(t.message ?: t.javaClass.simpleName)
        android.util.Log.e("UDP-RDP","Stream error",t)
        main.post {
            if(!destroyed.get()) {
                android.widget.Toast.makeText(this,"UDP-RDP: "+(t.message ?: "ошибка трансляции"),android.widget.Toast.LENGTH_LONG).show()
                stopSelf()
            }
        }
    }
    @Synchronized private fun reconfigure(w:Int,h:Int,reason:String="resize_or_start") {
        if(!active.get() || w<=0 || h<=0) return
        val reconfigureStart=System.nanoTime()
        sourceW=w; sourceH=h
        if(reason!="startup_no_picture" && reason!="async_fallback")sourceBlockedSince.set(0)
        val i=options!!
        val choice=requireNotNull(selectedEncoder) { "Не согласована конфигурация кодера" }
        val info=choice.info
        if(fallbackCodecName!=info.name){fallbackCodecName=info.name;asyncRejected=false;vendorLatencyRejected=false}
        val (mime,width,height,fps)=choice.mode
        val vc=info.getCapabilitiesForType(mime).videoCapabilities
        nativeTxStats="—"
        copyMaxUs.set(0);drainToQueueMaxUs.set(0)
        videoSequence.set(0)
        firstSourceOutputGeneration=0
        attachedGeneration=0;attachedAtMs=0L
        spec=null;encoderToken++; acknowledgedGeneration=0;remoteAudioReady=false; connected=false; requestSync.set(false); confirmedLossSync.set(false); clockOffsetUs=null; clockRttUs=Long.MAX_VALUE; bestClockRttUs=Long.MAX_VALUE; ageWindow.snapshot()
        display?.surface=null
        activeNativeTx?.cancel()
        encodeThread?.join(2000)
        check(encodeThread?.isAlive!=true && !networkStopFailed.get()) { "Предыдущий видеопоток не завершился безопасно" }
        encodeThread=null;codecCallStartedMs=0L;lastEncoderOutputMs=0L;callbackDrainWindow.snapshot()
        sentPayloadBytes.set(0)
        if(!active.get())return
        runCatching { codecCall("stop"){encoder?.stop()} }; runCatching { codecCall("release"){encoder?.release()} }; surface?.release()
        encoderOutput?.close();encoderOutput=null
        encoder=null; surface=null
        val targetBitrate=requireNotNull(lockedProfile).bitrate
        require(targetBitrate in vc.bitrateRange.lower..vc.bitrateRange.upper) { "Зафиксированный битрейт не поддерживается кодером" }
        val initialBitrate=emergencyBitrate.takeIf{it>0}?.coerceIn(vc.bitrateRange.lower,targetBitrate) ?: targetBitrate
        smoothPackets=false;videoCongested=false;remoteDecoderEpoch=0L;localVideoPressure.set(0)
        actualBitrate=initialBitrate;sourceDrops.set(0);fecLevel=3;fecPressure.set(false)
        lockedSummary=width.toString()+"×"+height+" · "+fps+" FPS · "+
            String.format(java.util.Locale.US,"%.1f",initialBitrate/1_000_000.0)+" Мбит/с · "+if(mime=="video/hevc")"HEVC" else "AVC"
        sessionReport?.noteEncoder("Preset bitrate=$targetBitrate; initialBitrate=$initialBitrate; emergency adaptation=${i.getStringExtra("transport") in listOf("native","native_smooth")}",generation+1)
        // Default to the negotiated FPS on every transport. Only the explicit
        // experimental setting requests extra encoder operating-rate headroom.
        val wantsHeadroom=i.getBooleanExtra("encoder_headroom",false)
        val requestedOperatingRate=if(wantsHeadroom &&
            runCatching { vc.areSizeAndRateSupported(width,height,(fps*2).toDouble()) }.getOrDefault(false)) fps*2 else fps
        var configuredOperatingRate=requestedOperatingRate
        val format=MediaFormat.createVideoFormat(mime,width,height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE,initialBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE,fps); setInteger(MediaFormat.KEY_OPERATING_RATE,requestedOperatingRate)
            // Allow small timestamp jitter around the negotiated cadence; an exact
            // vendor throttle at 60 can reject alternate slightly-early 60 Hz frames.
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER,fps.toFloat()+1f)
            // Native streaming does not need synthetic repeats of a static screen.
            // Avoid feeding potentially old timestamps back through the source age guard.
            if(i.getStringExtra("transport") in listOf("tcp","legacy"))
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER,100_000L)
            setFloat(MediaFormat.KEY_I_FRAME_INTERVAL,i.getFloatExtra("key",10f))
            val mode=if(i.getBooleanExtra("cbr",true)) MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR else MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            if(info.getCapabilitiesForType(mime).encoderCapabilities.isBitrateModeSupported(mode)) setInteger(MediaFormat.KEY_BITRATE_MODE,mode)
            if(i.getBooleanExtra("low",true)) {
                setInteger(MediaFormat.KEY_LATENCY,0)
                if(Build.VERSION.SDK_INT>=30) setInteger(MediaFormat.KEY_LOW_LATENCY,1)
            }
            if(i.getBooleanExtra("noB",true)) setInteger(MediaFormat.KEY_MAX_B_FRAMES,0)
            if(i.getBooleanExtra("realtime",true)) setInteger(MediaFormat.KEY_PRIORITY,0)
        }
        val qpRequested=Build.VERSION.SDK_INT>=31 && i.getStringExtra("transport") in listOf("native","native_smooth") && i.getBooleanExtra("qpGuard",false) &&
            info.getCapabilitiesForType(mime).isFeatureSupported("qp-bounds")
        if(qpRequested) format.setInteger(MediaFormat.KEY_VIDEO_QP_I_MIN,24)
        var qpConfigured=qpRequested
        // Only use the Qualcomm encoder extension if the actual codec advertises
        // it. No vendor library, per-frame calls or extra processing stages.
        val vendorLatencyKey="vendor.qti-ext-enc-low-latency.enable"
        val tryVendorLatency=Build.VERSION.SDK_INT>=31 && i.getBooleanExtra("low",true) &&
            i.getStringExtra("transport") in listOf("native","native_smooth") &&
            (info.name.startsWith("c2.qti.") || info.name.startsWith("c2.qcom.") || info.name.startsWith("OMX.qcom."))
        var vendorLatencyConfigured=false
        fun configureAttempt(async:Boolean,allowVendor:Boolean):MediaCodec {
            val c=MediaCodec.createByCodecName(info.name)
            var callbacks:EncoderOutput?=null
            var input:Surface?=null
            var vendorHint=false
            try {
                check(c.codecInfo.isHardwareAccelerated && !c.codecInfo.isSoftwareOnly) { "Выбран программный кодер ${c.name}" }
                if(allowVendor && Build.VERSION.SDK_INT>=31) {
                    vendorHint=runCatching {
                        vendorLatencyKey in c.supportedVendorParameters &&
                            c.getParameterDescriptor(vendorLatencyKey)?.type==MediaFormat.TYPE_INTEGER
                    }.getOrDefault(false)
                }
                if(vendorHint)format.setInteger(vendorLatencyKey,1)
                if(async){callbacks=EncoderOutput();callbacks.install(c)}
                codecCall("configure"){c.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)}
                input=codecCall("createInputSurface"){c.createInputSurface()}
                codecCall("start"){c.start()}
                encoder=c;surface=input;encoderOutput=callbacks
                vendorLatencyConfigured=vendorHint
                return c
            } catch(e:Exception) {
                runCatching { codecCall("release"){c.release()} }
                callbacks?.close();input?.release()
                if(vendorHint)vendorLatencyRejected=true
                throw e
            } finally {
                if(vendorHint)format.removeKey(vendorLatencyKey)
            }
        }
        // Each candidate is attempted at most once for each distinct format/API.
        // Prefer normal async operation; optional hints never change size/FPS/bitrate.
        fun configure():MediaCodec {
            var async=i.getBooleanExtra("asyncEncoder",true)&&!asyncRejected
            var vendor=tryVendorLatency&&!vendorLatencyRejected
            var reduced=false
            while(active.get()) {
                try { return configureAttempt(async,vendor) }
                catch(e:Exception) {
                    sessionReport?.noteEncoder("Encoder configure rejected async=$async vendor=$vendor rate=$configuredOperatingRate: ${e.message}",generation+1)
                    when {
                        vendor && vendorLatencyRejected -> vendor=false
                        configuredOperatingRate>fps || qpConfigured -> {
                            configuredOperatingRate=fps
                            format.setInteger(MediaFormat.KEY_OPERATING_RATE,fps)
                            if(qpConfigured){format.removeKey(MediaFormat.KEY_VIDEO_QP_I_MIN);qpConfigured=false}
                        }
                        async -> {async=false;asyncRejected=true}
                        !reduced -> {
                            reduced=true;configuredOperatingRate=0
                            format.removeKey(MediaFormat.KEY_LOW_LATENCY);format.removeKey(MediaFormat.KEY_LATENCY)
                            format.removeKey(MediaFormat.KEY_OPERATING_RATE);format.removeKey(MediaFormat.KEY_PRIORITY)
                            format.removeKey(MediaFormat.KEY_MAX_FPS_TO_ENCODER)
                        }
                        else -> throw e
                    }
                }
            }
            error("Трансляция остановлена")
        }
        val runningCodec=try { configure() } catch(e:Exception) { throw EncoderStartupFailure(e) }
        val callbacks=encoderOutput
        val dpi=consoleProfile?.density ?: resources.displayMetrics.densityDpi
        if(display==null) display=projection!!.createVirtualDisplay("UDP-RDP",width,height,dpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,null,object:VirtualDisplay.Callback(){
            override fun onPaused(){if(attachedGeneration!=0)sourceBlockedSince.compareAndSet(0,SystemClock.elapsedRealtime());sessionReport?.noteEncoder("VirtualDisplay paused",generation)}
            override fun onResumed(){if(attachedGeneration!=0)sourceBlockedSince.set(0);sessionReport?.noteEncoder("VirtualDisplay resumed",generation)}
            override fun onStopped(){sessionReport?.noteEncoder("VirtualDisplay stopped",generation)}
        },handler)
        else if(virtualWidth!=width || virtualHeight!=height || virtualDpi!=dpi) {
            display!!.resize(width,height,dpi)
        }
        // Keep one VirtualDisplay per consent; a same-size Surface replacement
        // does not need another DisplayManager resize transaction.
        virtualWidth=width;virtualHeight=height;virtualDpi=dpi
        spec=StreamSpec(mime,width,height,fps,audioEnabled,++generation,i.getStringExtra("transport") ?: "native",java.util.concurrent.ThreadLocalRandom.current().nextInt())
        spec?.let { sessionReport?.setStream(it) }
        sessionReport?.noteEncoder("${runningCodec.name}; canonical=${runningCodec.canonicalName}; hardware=${runningCodec.codecInfo.isHardwareAccelerated}; softwareOnly=${runningCodec.codecInfo.isSoftwareOnly}; vendor=${runningCodec.codecInfo.isVendor}; async=${callbacks!=null}; qpBoundsRequested=$qpRequested; qpBoundsConfigured=$qpConfigured; reason=$reason; recreateMs=${(System.nanoTime()-reconfigureStart)/1_000_000}; operatingRateRequested=$requestedOperatingRate; operatingRateConfigured=$configuredOperatingRate; vendorLatencyRequested=$tryVendorLatency; vendorLatencyConfigured=$vendorLatencyConfigured; inputFormat=${runCatching { runningCodec.inputFormat }.getOrNull()}", generation)
        val token=encoderToken
        encodeThread=thread(name="video-encode") { drain(runningCodec,token,initialBitrate,callbacks) }
    }
    // Do not feed the first picture into an encoder whose receiver is not ready yet.
    // Attach once per generation, on the projection owner thread.
    private fun attachCapture(gen:Int) {
        if(!active.get() || spec?.generation!=gen || attachedGeneration==gen)return
        runCatching {
            val d=requireNotNull(display);val input=requireNotNull(surface)
            check(input.isValid) { "Недействительная Surface кодера" }
            val attachStart=SystemClock.elapsedRealtime()
            d.surface=input
            sessionReport?.noteEncoder("CaptureAttach: surfaceValid=${input.isValid}; size=${virtualWidth}x${virtualHeight}; dpi=$virtualDpi; attachCallMs=${SystemClock.elapsedRealtime()-attachStart}",gen)
            attachedGeneration=gen;attachedAtMs=SystemClock.elapsedRealtime()
            requestSync.set(true)
            sessionReport?.noteEncoder("Capture surface attached after decoder ACK; physicalRefresh="+
                runCatching { getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate }.getOrNull()+
                "; virtualRefresh="+runCatching { d.display.refreshRate }.getOrNull()+
                "; requestedFps="+spec?.fps,gen)
        }.onFailure { fail(it) }
    }
    // Projection owner only. Reuse the generation/ACK/IDR handshake rather
    // than flushing a live encoder or discarding individual reference frames.
    private fun recoverSlowSource(token:Int,gen:Int,health:SourceHealthMonitor.Sample) {
        if(!active.get() || token!=encoderToken || spec?.generation!=gen ||
            !acknowledged || attachedGeneration!=gen || configurationInFlight ||
            pendingResize!=null || wantedW!=sourceW || wantedH!=sourceH ||
            !captureVisible || videoCongested || health.severeWindows<SourceHealthMonitor.RECOVERY_WINDOWS) return
        val now=SystemClock.elapsedRealtime()
        if(attachedAtMs<=0L || now-attachedAtMs<3000L) return
        if(sourceRecoveryCount>=2 || (lastSourceRecoveryMs>0L && now-lastSourceRecoveryMs<30_000L)) {
            if(sourceRecoveryNoticeMs==0L || now-sourceRecoveryNoticeMs>=10_000L) {
                sourceRecoveryNoticeMs=now
                sessionReport?.noteEncoder("SourceRecovery suppressed: budget/cooldown; attempts=$sourceRecoveryCount",gen)
            }
            return
        }
        sourceRecoveryCount++
        lastSourceRecoveryMs=now
        // The log shows negligible callback delay during source degradation.
        // Do not change the codec API based on timestamp age alone.
        sessionReport?.noteEncoder("SourceRecovery attempt=$sourceRecoveryCount; old=${health.old}/${health.valid}; minAgeUs=${health.minAgeUs}; maxAgeUs=${health.maxAgeUs}; asyncNext=${!asyncRejected && options?.getBooleanExtra("asyncEncoder",true)==true}",gen)
        runCatching { reconfigure(sourceW,sourceH,"source_age_recovery") }.onFailure { fail(it) }
    }
    private data class OutgoingVideo(val payload:VideoBufferPool.Lease,val flags:Int,val bitrate:Int,val queuedNs:Long,val ptsUs:Long,val encodeUs:Int,val epoch:Int):AutoCloseable {
        override fun close(){payload.close()}
    }
    private fun drain(codec:MediaCodec,token:Int,initialBitrate:Int,callbacks:EncoderOutput?) {
        val info=MediaCodec.BufferInfo()
        val currentSpec=spec ?: return
        val configCache=CodecConfigCache(currentSpec.codec)
        var config=ByteArray(0)
        val partial=PartialAccessUnit(VideoBufferPool.MAX_FRAME)
        var wasAck=false
        var seenDecoderEpoch=remoteDecoderEpoch
        var lastSync=0L
        var lastKeyOutput=Long.MIN_VALUE
        var bitrate=initialBitrate
        var retryRateAt=0L
        var needsKey=true
        var queuedKeyEpoch=-1
        var syncOutstanding=false
        val legacy=currentSpec.transport=="legacy"
        val budget=PipelineBudget(currentSpec.fps)
        val guardEnabled=currentSpec.isNativeUdp
        val sourceHealth=SourceHealthMonitor()
        var startupRecoveryCheckAt=0L
        val minCodecRate=codec.codecInfo.getCapabilitiesForType(currentSpec.codec).videoCapabilities.bitrateRange.lower
        val presetRate=lockedProfile?.bitrate ?: initialBitrate
        val reportEnabled=sessionReport!=null
        // One bounded FIFO; native TX already prepares the AU synchronously.
        // Do not schedule a speculative preparation worker on the capture device.
        val sendQueue=OrderedPreparationQueue<OutgoingVideo>(3) { it.close() }
        val pool=VideoBufferPool()
        fun clearSendQueue():Int=sendQueue.clear()
        val sendEpoch=AtomicInteger()
        fun resetQueue(expectedEpoch:Int?=null):Int=synchronized(sendEpoch) {
            if(expectedEpoch!=null && sendEpoch.get()!=expectedEpoch)return@synchronized -1
            sendEpoch.incrementAndGet();clearSendQueue()
        }
        val sendFailed=AtomicBoolean(false)
        val sending=AtomicBoolean(true)
        val localDrops=AtomicInteger()
        val sendWorker=thread(name="video-network") {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT) }
            var logAt=SystemClock.elapsedRealtime()
            var frames=0; var keys=0; var maxKeyBytes=0; var maxSendMs=0L; var maxQueueMs=0L
            var native:NativeVideo?=null
            var workerEpoch=-1
            var workerNeedsKey=true
            var nativeStatsAt=SystemClock.elapsedRealtime()
            try {
                if(!legacy) native=NativeVideo.open(requireNotNull(host),currentSpec,false,options?.getBooleanExtra("videoQos",false)==true)
                activeNativeTx=native
                while(active.get() && token==encoderToken && sending.get()) {
                    val at=SystemClock.elapsedRealtime()
                    if(currentSpec.isNativeUdp && at-nativeStatsAt>=1000){
                        native?.takeStats()?.let { s ->
                            if(token==encoderToken && s.size>=34 && (s[30]>=4L || s[29]>=2L))localVideoPressure.incrementAndGet()
                            if(token==encoderToken && s.size>=34) nativeTxStats="gen=${currentSpec.generation},dtMs=${at-nativeStatsAt},datagrams=${s[27]},calls=${s[28]},partial=${s[29]},blocked=${s[30]},maxGapUs=${s[31]},maxPaceUs=${s[32]},trafficClass=${s[33]},smoothFrames=${s.getOrElse(34){0L}},fastFrames=${s.getOrElse(35){0L}},pacingRateMbps=${s.getOrElse(36){0L}},batch=${s.getOrElse(37){0L}}"
                        }
                        nativeStatsAt=at
                    }
                    val unit=sendQueue.poll(5,TimeUnit.MILLISECONDS) ?: continue
                    try {
                    if(token!=encoderToken || !acknowledged || !sending.get() || unit.epoch!=sendEpoch.get()) continue
                    val start=System.nanoTime()
                    if(unit.epoch!=workerEpoch) { workerEpoch=unit.epoch; workerNeedsKey=true }
                    val key=unit.flags and Wire.KEY!=0
                    if(workerNeedsKey && !key) { sourceDrops.incrementAndGet();waitingKeyDrops.incrementAndGet();continue }
                    if(start-unit.queuedNs>budget.sendAgeLimit(key) && !legacy) {
                        val reset=resetQueue(unit.epoch)
                        val discarded=1+reset.coerceAtLeast(0);sourceDrops.addAndGet(discarded);queueDrops.addAndGet(discarded)
                        if(reset>=0){localVideoPressure.incrementAndGet();sendFailed.set(true);requestSync.set(true)}
                        continue
                    }
                    maxQueueMs=maxOf(maxQueueMs,(start-unit.queuedNs)/1_000_000L)
                    maxCounter(sendQueueMaxUs,((start-unit.queuedNs)/1000).toInt())
                    val wireFlags=if(key && workerNeedsKey) unit.flags or Wire.DISCONTINUITY else unit.flags
                    val id=frameId.incrementAndGet() // only attempted network frames consume sequence IDs
                    val sent=try {
                        if(native!=null) native.sendDirect(id,wireFlags,unit.ptsUs,unit.encodeUs,unit.payload.buffer,unit.payload.size,unit.bitrate,fecLevel,smoothPackets && start-unit.queuedNs<8_000_000L && sendQueue.isEmpty())
                        else {
                            val bytes=ByteArray(unit.payload.size)
                            unit.payload.buffer.duplicate().apply { position(0);limit(bytes.size);get(bytes) }
                            sendFrame(id,bytes,wireFlags,unit.bitrate,token);true
                        }
                    } catch(_:java.io.IOException) { false }
                    val end=System.nanoTime()
                    maxCounter(sendMaxUs,((end-start)/1000).toInt())
                    if(!key && end-start>budget.sendQueueNs)localVideoPressure.incrementAndGet()
                    if(!sent) {
                        sendFailures.incrementAndGet()
                        val reset=resetQueue(unit.epoch)
                        sourceDrops.addAndGet(1+reset.coerceAtLeast(0))
                        if(reset>=0){localVideoPressure.incrementAndGet();sendFailed.set(true);requestSync.set(true)}
                        continue
                    }
                    if(key) {
                        if(workerNeedsKey)sessionReport?.noteEncoder("First/resync IDR sent; afterAttachMs=${if(attachedAtMs>0)SystemClock.elapsedRealtime()-attachedAtMs else -1}",currentSpec.generation)
                        workerNeedsKey=false;sentKeys.incrementAndGet()
                        if(token==encoderToken && unit.epoch==sendEpoch.get())sourceBlockedSince.set(0)
                    }
                    if(token==encoderToken)videoSequence.incrementAndGet()
                    sentFrames.incrementAndGet()
                    if(reportEnabled)sentPayloadBytes.addAndGet(unit.payload.size.toLong())
                    maxSendMs=maxOf(maxSendMs,(System.nanoTime()-start)/1_000_000L)
                    frames++
                    if(unit.flags and Wire.KEY!=0) { keys++; maxKeyBytes=maxOf(maxKeyBytes,unit.payload.size) }
                    val now=SystemClock.elapsedRealtime()
                    if(now-logAt>=5000) {
                        android.util.Log.i("UDP-RDP","Send 5s: frames=$frames keys=$keys maxKeyBytes=$maxKeyBytes maxSendMs=$maxSendMs maxQueueMs=$maxQueueMs bitrate=${unit.bitrate}")
                        sessionReport?.noteEncoder("VideoPipeline 5s: frames=$frames; maxSendMs=$maxSendMs; maxQueueMs=$maxQueueMs",currentSpec.generation)
                        logAt=now; frames=0; keys=0; maxKeyBytes=0; maxSendMs=0; maxQueueMs=0
                    }
                    } finally { unit.close() }
                }
            } catch(e:InterruptedException) {
                Thread.currentThread().interrupt()
            } catch(e:Exception) {
                sending.set(false)
                if(active.get() && token==encoderToken) handler.post { fail(e) }
            } catch(e:LinkageError) {
                sending.set(false)
                if(active.get() && token==encoderToken) handler.post { fail(e) }
            } finally { if(activeNativeTx===native)activeNativeTx=null;native?.close() }
        }
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
        try {
            while(active.get() && token==encoderToken) {
                if(sendFailed.getAndSet(false) && queuedKeyEpoch!=sendEpoch.get()) { needsKey=true; syncOutstanding=false; requestSync.set(true) }
                val revision=remoteDecoderEpoch
                if(revision!=seenDecoderEpoch || (!acknowledged && wasAck)) {
                    seenDecoderEpoch=revision;resetQueue();partial.reset();sourceHealth.reset();needsKey=true;syncOutstanding=false;requestSync.set(true)
                }
                if(acknowledged && !wasAck) { sourceHealth.reset();needsKey=true;syncOutstanding=false;requestSync.set(true) }
                wasAck=acknowledged
                val now=SystemClock.elapsedRealtime()
                // An isolated old PTS is not a codec failure. Require
                // consecutive coherent stale windows before bounded recovery.
                val wantedRate=(emergencyBitrate.takeIf{it>0} ?: presetRate).coerceIn(minCodecRate,presetRate)
                if(guardEnabled && now>=retryRateAt && wantedRate!=bitrate) {
                    val legalRate=wantedRate
                    if(legalRate!=bitrate) {
                        val changed=runCatching {codecCall("setBitrate") { codec.setParameters(Bundle().apply{putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE,legalRate)}) }}.isSuccess
                        if(changed){bitrate=legalRate;actualBitrate=legalRate;rateChanges.incrementAndGet();sessionReport?.noteEncoder("EmergencyRate applied=$legalRate; preset=${lockedProfile?.bitrate}",currentSpec.generation)}
                        else {retryRateAt=now+5000;sessionReport?.noteEncoder("EmergencyRate rejected; retain=$bitrate; retryMs=5000",currentSpec.generation)}
                    }
                }
                // The first complete encoder output, not the first successful
                // network send, determines whether the source has started.
                if(now>=startupRecoveryCheckAt && acknowledged && attachedGeneration==currentSpec.generation &&
                    attachedAtMs>0 && now-attachedAtMs>=2200 && firstSourceOutputGeneration!=currentSpec.generation) {
                    startupRecoveryCheckAt=now+1000L
                    handler.post {
                        if(active.get() && token==encoderToken && !startupRetried &&
                            acknowledged && attachedGeneration==currentSpec.generation &&
                            !configurationInFlight && pendingResize==null && captureVisible &&
                            wantedW==sourceW && wantedH==sourceH &&
                            firstSourceOutputGeneration!=currentSpec.generation) {
                            startupRetried=true
                            // A vendor hint must not be re-applied on no-picture recovery.
                            vendorLatencyRejected=true
                            if(callbacks!=null)asyncRejected=true
                            sessionReport?.noteEncoder("Startup recovery: no encoder picture after capture attach; asyncFallback=${callbacks!=null}",currentSpec.generation)
                            runCatching { reconfigure(sourceW,sourceH,"startup_no_picture") }.onFailure { fail(it) }
                        }
                    }
                }
                // Send the first request promptly, then allow the encoder time to produce
                // a keyframe instead of creating an IDR storm on every repeated UDP request.
                // UDP recovery requests sent before the last IDR arrived may
                // still be in flight. Coalesce them; do not suppress a local reset.
                if(acknowledged && (requestSync.get() || confirmedLossSync.get() || needsKey) &&
                    SyncRequestPolicy.allowed(now,lastSync,lastKeyOutput,needsKey,syncOutstanding,guardEnabled,confirmedLossSync.get(),emergencyBitrate>0 && emergencyBitrate<(lockedProfile?.bitrate ?: initialBitrate),videoCongested)) {
                    requestSync.getAndSet(false)
                    val lossRequest=confirmedLossSync.getAndSet(false)
                    syncOutstanding=runCatching { codecCall("requestIDR") { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0) }) } }.isSuccess
                    idrCodec.incrementAndGet();lastSync=now
                    if(!syncOutstanding){requestSync.set(true);if(lossRequest)confirmedLossSync.set(true)}
                }
                val index=codecCall("dequeueOutput") { if(callbacks!=null)callbacks.next(info) else codec.dequeueOutputBuffer(info,5000) }
                if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f=callbacks?.format ?: codec.outputFormat
                    sessionReport?.noteEncoder("outputFormat=$f",currentSpec.generation)
                    configCache.reset()
                    (0..2).forEach { n-> f.getByteBuffer("csd-$n")?.duplicate()?.let { b->configCache.offer(ByteArray(b.remaining()).also{b.get(it)}) } }
                    config=configCache.bytes()
                } else if(index>=0) {
                    var flags=info.flags
                    val drainedNs=System.nanoTime()
                    var key=false
                    val availableNs=callbacks?.lastAvailableNs ?: 0L
                    val deltaUs=drainedNs/1000-info.presentationTimeUs
                    val validAge=info.presentationTimeUs>0 && deltaUs in 0..10_000_000L
                    val encUs=if(validAge && deltaUs<=1_000_000L) deltaUs.toInt() else -1
                    var lease:VideoBufferPool.Lease?=null
                    var transferred=false
                    var completeFrameBytes=0
                    var outputRecorded=false
                    var firstOutputMs:Long?=null
                    try {
                    try {
                        var b=codecCall("getOutputBuffer") { codec.getOutputBuffer(index) } ?: continue
                        b.position(info.offset);b.limit(info.offset+info.size)
                        if(flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG!=0 && flags and MediaCodec.BUFFER_FLAG_KEY_FRAME==0){
                            if(b.hasRemaining()){configCache.offer(ByteArray(b.remaining()).also{b.get(it)});config=configCache.bytes()}
                            continue
                        }
                        if(!acknowledged || token!=encoderToken){partial.reset();continue}
                        if(partial.active || flags and MediaCodec.BUFFER_FLAG_PARTIAL_FRAME!=0) {
                            when(val result=partial.accept(b,info.presentationTimeUs,flags,MediaCodec.BUFFER_FLAG_PARTIAL_FRAME)){
                                PartialAccessUnit.Result.Pending -> continue
                                PartialAccessUnit.Result.Rejected -> {sourceDrops.addAndGet(1+resetQueue());needsKey=true;syncOutstanding=false;requestSync.set(true);continue}
                                is PartialAccessUnit.Result.Complete -> {b=result.data;flags=result.flags}
                            }
                        }
                        if(!b.hasRemaining())continue
                        completeFrameBytes=b.remaining()
                        key=flags and MediaCodec.BUFFER_FLAG_KEY_FRAME!=0
                        if(!key && needsKey && NalContinuity.randomAccess(currentSpec.codec,b)==NalContinuity.Result.VALID)key=true
                        // A failed send can invalidate the chain while this
                        // output buffer is being drained. Avoid copying a
                        // reference that the queue will reject anyway.
                        if(!key && (needsKey || queuedKeyEpoch!=sendEpoch.get())) {
                            needsKey=true;requestSync.set(true)
                            waitingKeyDrops.incrementAndGet();sourceDrops.incrementAndGet();continue
                        }
                        val size=b.remaining().toLong()+(if(key)4L+config.size else 0L)
                        if(size>VideoBufferPool.MAX_FRAME){
                            sourceDrops.addAndGet(1+resetQueue())
                            needsKey=true;syncOutstanding=false;requestSync.set(true);continue
                        }
                        val copyStart=System.nanoTime()
                        val acquired=pool.tryAcquire(size.toInt())
                        if(acquired==null){sourceDrops.addAndGet(1+resetQueue());localVideoPressure.incrementAndGet();needsKey=true;syncOutstanding=false;requestSync.set(true);continue}
                        lease=acquired
                        if(key)acquired.buffer.putInt(config.size).put(config)
                        acquired.buffer.put(b);acquired.buffer.flip()
                        if(reportEnabled)maxCounter(copyMaxUs,((System.nanoTime()-copyStart)/1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    } finally {
                        codecCall("releaseOutputBuffer") { codec.releaseOutputBuffer(index,false) }
                        // Publish source progress immediately after returning the hardware buffer.
                        // Report/health bookkeeping must not delay handing the AU to the TX FIFO.
                        if(completeFrameBytes>0) {
                            val outputAtMs=SystemClock.elapsedRealtime()
                            if(firstSourceOutputGeneration!=currentSpec.generation) {
                                firstSourceOutputGeneration=currentSpec.generation
                                firstOutputMs=outputAtMs-attachedAtMs
                            }
                            encodedFrames.incrementAndGet();maxCounter(maxFrameBytes,completeFrameBytes)
                            sourceProgress.incrementAndGet();lastEncoderOutputMs=outputAtMs
                            outputRecorded=true
                        }
                    }
                    val payload=checkNotNull(lease)
                    val enqueueNs=System.nanoTime()
                    // Include copying and releaseOutputBuffer in the local
                    // sender budget, not only time spent in the FIFO.
                    val queuedNs=drainedNs
                    if(reportEnabled)maxCounter(drainToQueueMaxUs,((enqueueNs-drainedNs)/1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    val ptsUs=if(info.presentationTimeUs>0) info.presentationTimeUs else queuedNs/1000
                    if(key) { lastKeyOutput=SystemClock.elapsedRealtime();syncOutstanding=false }
                    val accepted=synchronized(sendEpoch) {
                    // Only a random-access picture can cross an invalidated epoch.
                    if(!key && queuedKeyEpoch!=sendEpoch.get()) {
                        needsKey=true;syncOutstanding=false;requestSync.set(true);sourceDrops.incrementAndGet();return@synchronized false
                    }
                    val unit=OutgoingVideo(payload,if(key) Wire.KEY or Wire.CONFIG else 0,bitrate,queuedNs,ptsUs,encUs,sendEpoch.get())
                    val oldest=sendQueue.peek()
                    var acceptedEpoch=unit.epoch
                    // A queued IDR has a distinct deadline. Do not clear it
                    // merely because a normal P-picture budget elapsed.
                    if((oldest!=null && enqueueNs-oldest.queuedNs>budget.sendAgeLimit(oldest.flags and Wire.KEY!=0)) || !sendQueue.offer(unit)) {
                        val epoch=sendEpoch.incrementAndGet()
                        val discarded=clearSendQueue()+if(key) 0 else 1;sourceDrops.addAndGet(discarded);queueDrops.addAndGet(discarded); 
                        localVideoPressure.incrementAndGet()
                        val drops=localDrops.incrementAndGet()
                        android.util.Log.w("UDP-RDP","Video send backlog reset: $drops")
                        needsKey=true;syncOutstanding=false
                        if(!key) { requestSync.set(true); return@synchronized false }
                        if(!sendQueue.offer(unit.copy(epoch=epoch))) { requestSync.set(true); return@synchronized false }
                        acceptedEpoch=epoch
                    }
                    transferred=true
                    if(key) { needsKey=false;queuedKeyEpoch=acceptedEpoch }
                    true
                    }
                    if(!accepted)continue
                    } finally {
                        if(!transferred)lease?.close()
                        // The AU has been handed off (or rejected) and the codec buffer
                        // released. Keep measuring rejected complete frames as before.
                        if(outputRecorded) {
                            firstOutputMs?.let { ms ->
                                sessionReport?.noteEncoder("FirstSourceOutput: attachToOutputMs=${ms}; ptsAgeUs=${if(validAge)deltaUs else -1L}",currentSpec.generation)
                            }
                            val callbackUs=if(availableNs>0L && drainedNs>=availableNs) (drainedNs-availableNs)/1000L else -1L
                            if(reportEnabled) {
                                ageWindow.add(if(validAge)deltaUs else null,false)
                                if(callbackUs>=0)callbackDrainWindow.add(callbackUs,false)
                            }
                            if(guardEnabled && attachedGeneration==currentSpec.generation && attachedAtMs>0L &&
                                SystemClock.elapsedRealtime()-attachedAtMs>=3000L) {
                                sourceHealth.observe(drainedNs/1000L,info.presentationTimeUs,callbackUs)?.let { health ->
                                    if(reportEnabled)sessionReport?.noteEncoder("SourceHealth: frames=${health.frames}; valid=${health.valid}; old=${health.old}; minAgeUs=${health.minAgeUs}; maxAgeUs=${health.maxAgeUs}; outputSpanUs=${health.outputSpanUs}; ptsSpanUs=${health.ptsSpanUs}; maxOutputGapUs=${health.maxOutputGapUs}; maxPtsGapUs=${health.maxPtsGapUs}; backwards=${health.backwards}; callbackMaxUs=${health.callbackMaxUs}; severeWindows=${health.severeWindows}",currentSpec.generation)
                                    if(health.severeWindows>=SourceHealthMonitor.RECOVERY_WINDOWS && !videoCongested && sendQueue.isEmpty())handler.post { recoverSlowSource(token,currentSpec.generation,health) }
                                }
                            } else sourceHealth.reset()
                        }
                    }
                }
            }
        } catch(e:Exception) {
            if(active.get()&&token==encoderToken)handler.post {
                if(active.get()&&token==encoderToken){
                    if(callbacks!=null&&!asyncRejected){
                        asyncRejected=true
                        sessionReport?.noteEncoder("Async runtime fallback: ${e.message}",currentSpec.generation)
                        runCatching{reconfigure(sourceW,sourceH,"async_fallback")}.onFailure{fail(it)}
                    }else fail(e)
                }
            }
        }
        finally {
            sending.set(false); clearSendQueue();sendWorker.interrupt()
            // Native TX borrows a payload synchronously; wait for its owner.
            activeNativeTx?.cancel();sendWorker.join(1500)
            if(sendWorker.isAlive) {
                // The worker still owns its native handle and in-flight lease.
                // Never start a second generation over a transport that did not stop.
                networkStopFailed.set(true)
                if(active.get())handler.post { fail(IllegalStateException("Видеотранспорт не завершился безопасно")) }
            }
            val stats=pool.stats()
            sessionReport?.noteEncoder("DirectPool allocated=${stats.allocated}; reused=${stats.reused}; cachedBytes=${stats.cachedBytes}",currentSpec.generation)
        }
    }
    private fun sendFrame(id:Int,bytes:ByteArray,flags:Int,bitrate:Int,token:Int) {
        val s=video ?: return; val h=host ?: return
        Wire.sendVideoFrame(s,h,id,flags,bytes,bitrate) {
            active.get() && acknowledged && token==encoderToken
        }
    }
    private fun startControl() {
        val s=control!!; val h=host!!
        lastAck=SystemClock.elapsedRealtime()
        controlThread=thread(name="control") {
            val data=ByteArray(2048)
            try {
                var lastStart=0L
                var controlGeneration=-1
                var highRttCount=0
                var link=AdaptiveLink()
                var emergency:EmergencyRateGovernor?=null
                var previousRequest=0
                var fecPolicy=FecPolicy()
                var lastFecTick=0L
                var lastPressureTick=0L
                var receiverPressure=0
                var lastAckT0=-1L
                var feedbackEpoch=-1L;var feedbackSequence=0L
                var remoteRecovering=false
                var lastProbe=0L
                var probeId=0L
                var lastAcceptedProbeMs=0L
                var clockBestAt=0L
                val pendingProbes=LinkedHashMap<Long,Long>()
                var lastStats=SystemClock.elapsedRealtime()
                var lastResourceAt=lastStats
                var stats=org.json.JSONArray()
                val p=DatagramPacket(data,data.size)
                while(active.get()) {
                    val current=spec
                    if(current==null){Thread.sleep(10);continue}
                    val now=SystemClock.elapsedRealtime()
                    if(controlGeneration!=current.generation) {
                        controlGeneration=current.generation;lastAck=now;lastStart=0L;highRttCount=0;remoteRecovering=false;link=AdaptiveLink();fecPolicy=FecPolicy();lastFecTick=0L;lastPressureTick=0L;receiverPressure=0;lastAckT0=-1L
                        pendingProbes.clear();lastAcceptedProbeMs=0L;clockBestAt=0L
                        feedbackEpoch=-1L;feedbackSequence=0L
                        if(emergency==null) {
                            val ceiling=lockedProfile?.bitrate ?: actualBitrate
                            emergency=EmergencyRateGovernor(ceiling,maxOf(2_000_000,ceiling/3).coerceAtMost(ceiling))
                        }
                    }
                    if(now-lastPressureTick>=250){
                        emergency?.observePressure(now,localVideoPressure.getAndSet(0).coerceAtMost(4)+receiverPressure.coerceAtMost(4))
                        receiverPressure=0;lastPressureTick=now
                    }
                    videoCongested=current.isNativeUdp && (emergency?.congested(now)==true || link.severe(now))
                    smoothPackets=link.smooth(now)
                    if(current.isNativeUdp && (now-lastFecTick>=250 || fecPressure.get())) {
                        fecLevel=fecPolicy.update(now,fecPressure.getAndSet(false),videoCongested);lastFecTick=now
                    }
                    val silence=now-lastAck
                    if(current.isNativeUdp && (attachedGeneration==current.generation || emergencyBitrate>0)) {
                        val ceiling=lockedProfile?.bitrate ?: actualBitrate
                        val requested=emergency?.update(now,link.severe(now),silence,lastAcceptedProbeMs>0 && now-lastAcceptedProbeMs<250 && !link.smooth(now)) ?: ceiling
                        emergencyBitrate=if(requested<ceiling)requested else 0
                        if(requested!=previousRequest){sessionReport?.noteEncoder("EmergencyRate requested=$requested; preset=$ceiling; ackSilenceMs=$silence; severe=${link.severe(now)}; localPressure=$videoCongested",current.generation);previousRequest=requested}
                    }
                    if(silence>=RecoveryWatch.TIMEOUT_MS) {
                        handler.post { if(spec?.generation==current.generation)fail(IllegalStateException("Связь с приёмником не восстановлена за 15 секунд")) }
                        if(spec?.generation==current.generation)break else continue
                    }
                    if(silence>=RecoveryWatch.SHOW_MS) {
                        if(!reconnecting)sessionReport?.noteEncoder("Reconnect: control timeout; silenceMs=$silence",current.generation)
                        reconnecting=true;connected=false;acknowledgedGeneration=0;remoteAudioReady=false
                    }
                    if(now-lastStats>=1000) {
                        val dt=(now-lastStats).coerceAtLeast(1)
                        stats=org.json.JSONArray().put(encodedFrames.getAndSet(0)*1000.0/dt)
                            .put(sentFrames.getAndSet(0)*1000.0/dt).put(sentKeys.getAndSet(0))
                            .put(sendFailures.getAndSet(0)).put(sendMaxUs.getAndSet(0)/1000.0)
                            .put(sendQueueMaxUs.getAndSet(0)/1000.0).put(maxFrameBytes.getAndSet(0)/1024.0)
                            .put(if(current.isNativeUdp) fecLevel else 0)
                        sessionReport?.noteSender(current.generation,ageWindow.snapshot(),clockRttUs.takeIf { it!=Long.MAX_VALUE },getSystemService(PowerManager::class.java)?.currentThermalStatus)
                        if(sessionReport!=null) {
                        @Suppress("DEPRECATION")
                        val wifi=runCatching { getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo }.getOrNull()
                        val txMbps=if(Build.VERSION.SDK_INT>=29) wifi?.txLinkSpeedMbps else null
                        val payloadMbps=sentPayloadBytes.getAndSet(0)*8.0/(dt*1000.0)
                        val callbackDrain=callbackDrainWindow.snapshot()
                        sessionReport?.noteNetwork(current.generation,
                            "dtMs=$dt stats=$stats payloadMbps=$payloadMbps waitingKeyDrops=${waitingKeyDrops.getAndSet(0)} queueDrops=${queueDrops.getAndSet(0)} sourceSeq=${sourceProgress.get()} lastEncoderOutputAgeMs=${lastEncoderOutputMs.takeIf{it>0}?.let{(SystemClock.elapsedRealtime()-it).coerceAtLeast(0L)} ?: -1} sourceBlockedMs=${sourceBlockedSince.get().takeIf{it>0}?.let{now-it} ?: 0} idrRx=${idrRx.getAndSet(0)} idrCodec=${idrCodec.getAndSet(0)} rateChanges=${rateChanges.getAndSet(0)} probeOnly=false wifiLock=${wifiLock?.isHeld==true} rssi=${wifi?.rssi} freq=${wifi?.frequency} txLinkMbps=$txMbps clockOffsetUs=$clockOffsetUs bestRttUs=$bestClockRttUs rttP95Us=${link.p95Us} rttP99Us=${link.p99Us} callbackDrainN=${callbackDrain.count} callbackDrainP95Us=${callbackDrain.p95Us ?: -1L} callbackDrainMaxUs=${callbackDrain.maxUs ?: -1L} copyMaxUs=${copyMaxUs.getAndSet(0)} drainToQueueMaxUs=${drainToQueueMaxUs.getAndSet(0)} nativeTx=[$nativeTxStats]")
                        if(now-lastResourceAt>=5000){
                            sessionReport?.noteResources(current.generation)
                            lastResourceAt=now
                        }
                        }
                        lastStats=now
                    }
                    if(now-lastStart>=250) {
                        val msg=current.json().put("receiverOptions",receiverOptions.json()).put("t0",System.nanoTime()/1000).put("actualBitrate",actualBitrate).put("sourceDrops",sourceDrops.get()).put("senderStats",stats)
                            .put("videoSeq",videoSequence.get()).put("sourceSeq",sourceProgress.get()).put("sourceBlocked",sourceBlockedSince.get()>0).put("probeOnly",false).put("ackSilenceMs",silence).put("audioFec",AudioPacketFec.VERSION)
                        if(screenControlEnabled && !restoringConsole)msg.put("consoleMode",true).put("consoleMenu",consoleMenuId).put("consoleChoice",consoleMenuChoice)
                        clockOffsetUs?.let { msg.put("clockOffsetUs",it).put("clockRttUs",clockRttUs) }
                        runCatching { Wire.send(s,h,Wire.CONTROL,Wire.control("start",session,msg)) }
                        lastStart=now
                    }
                    if((acknowledged || attachedGeneration==current.generation) && now-lastProbe>=80) {
                        val t0=System.nanoTime()/1000;val id=++probeId
                        val probe=Wire.control("probe",session,org.json.JSONObject().put("wire",Wire.VERSION).put("generation",current.generation).put("id",id).put("t0",t0))
                        if(runCatching { Wire.send(s,h,Wire.CONTROL,probe) }.isSuccess) {
                            pendingProbes[id]=t0
                            if(pendingProbes.size>128)pendingProbes.remove(pendingProbes.keys.first())
                        }
                        lastProbe=now
                    }
                    p.length=data.size
                    try {
                        s.receive(p)
                        val receivedUs=System.nanoTime()/1000
                        val j=Wire.parse(data,p.length)
                        if(p.address==h && j?.optString("session")==session) {
                            if(j.optString("type")=="stop") { sessionReport?.accept(j);endReason=j.optString("receiverError").take(360).takeIf { it.isNotBlank() }?.let { "Ошибка приёмника: $it" } ?: "Остановка на телевизоре";main.post { if(!destroyed.get())stopSelf() }; break }
                            if(j.optString("type")=="consoleMenu" && j.optInt("wire")==Wire.VERSION && p.port==Wire.CONTROL && j.optInt("generation")==current.generation && spec?.generation==current.generation) {
                                val menu=j.optLong("menu",-1L);val action=j.optString("action")
                                main.post {
                                    if(active.get() && screenControlEnabled && ((action=="open" && menu==0L) || (menu>0 && menu==consoleMenuId && action in setOf("disable","stop","cancel"))))handleConsoleMenu(action)
                                }
                            }
                            if(j.optInt("generation")==current.generation && spec?.generation==current.generation) {
                                if(j.optString("type")=="probeAck" && j.optInt("wire")==Wire.VERSION) {
                                    val id=j.optLong("id",-1);val t0=j.optLong("t0",-1);val t1=j.optLong("t1",-1)
                                    if(id>0&&t0>0&&t1>0&&receivedUs>=t0) {
                                        // Duplicate/late replies must not count twice as congestion evidence.
                                        if(pendingProbes[id]==t0) {
                                            pendingProbes.remove(id)
                                            val rtt=receivedUs-t0
                                            val receivedMs=SystemClock.elapsedRealtime()
                                            if(rtt in 1..2_000_000L) {
                                                lastAcceptedProbeMs=receivedMs
                                                if(current.isNativeUdp)link.observe(receivedMs,rtt)
                                            }
                                        }
                                    }
                                }
                                if((j.optString("type")=="ack" || j.optString("type")=="heartbeat") && j.optInt("wire")==Wire.VERSION) {
                                    val ackT0=j.optLong("t0",-1)
                                    if(ackT0>0 && ackT0<=lastAckT0)continue
                                    if(ackT0>0)lastAckT0=ackT0
                                    sessionReport?.accept(j)
                                    val decoderReady=j.optString("type")=="ack" && j.optBoolean("decoderReady",true)
                                    remoteDecoderEpoch=j.optLong("decoderEpoch",remoteDecoderEpoch)
                                    val recovered=decoderReady && !acknowledged && reconnecting
                                    val wasRemoteRecovering=remoteRecovering
                                    remoteRecovering=j.optBoolean("recovering",false)
                                    if(remoteRecovering && !wasRemoteRecovering)sessionReport?.noteEncoder("Reconnect: receiver reports stall",current.generation)
                                    if(!remoteRecovering && wasRemoteRecovering)sessionReport?.noteEncoder("Reconnect: receiver recovered",current.generation)
                                    if(recovered) {
                                        requestSync.set(true)
                                        sessionReport?.noteEncoder("Reconnect: control restored",current.generation)
                                    }
                                    acknowledgedGeneration=if(decoderReady)current.generation else 0
                                    remoteAudioReady=j.optBoolean("audioReady",false);remoteAudioFec=j.optInt("audioFec")==AudioPacketFec.VERSION;reconnecting=remoteRecovering;connected=decoderReady && !remoteRecovering;lastAck=SystemClock.elapsedRealtime()
                                    if(decoderReady)startupStatus=""
                                    val ackGeneration=j.optInt("generation")
                                    if(decoderReady && attachedGeneration!=ackGeneration)handler.post { if(acknowledged)attachCapture(ackGeneration) }
                                    val t0=j.optLong("t0",-1); val t1=j.optLong("t1",-1); val t2=j.optLong("t2",-1); val t3=receivedUs
                                    val rtt=(t3-t0)-(t2-t1)
                                    // Native has an independent 80ms probe path. ACKs are
                                    // a fallback, not a second vote for the same Wi-Fi burst.
                                    if(t0>0 && t1>0 && t2>=t1 && rtt>=0 &&
                                        (!current.isNativeUdp || now-lastAcceptedProbeMs>=1000)) {
                                        val baseline=bestClockRttUs
                                        if(rtt>=maxOf(35_000L,if(baseline==Long.MAX_VALUE)35_000L else baseline*3)) {
                                            highRttCount++
                                            if(highRttCount>=3 && current.isNativeUdp)link.observe(now,rtt)
                                        } else highRttCount=0
                                    }
                                    if(t0>0 && t1>0 && t2>=t1 && rtt in 0..250_000L) {
                                        clockRttUs=rtt
                                        if(rtt<bestClockRttUs || (now-clockBestAt>=10_000 && rtt<=20_000L && rtt<=bestClockRttUs.coerceAtMost(20_000L)*2)) {
                                            bestClockRttUs=rtt;clockBestAt=now;clockOffsetUs=((t1-t0)+(t2-t3))/2
                                        }
                                    }
                                }
                                if(j.optString("type")=="linkFeedback" && j.optInt("wire")==Wire.VERSION && current.isNativeUdp){
                                    val e=j.optLong("decoderEpoch",-1);val seq=j.optLong("sequence",0)
                                    if(e>=0 && seq>0 && (e>feedbackEpoch || (e==feedbackEpoch && seq>feedbackSequence))){
                                        feedbackEpoch=e;feedbackSequence=seq
                                        fun count(name:String)=j.optLong(name,0).coerceIn(0,1_000_000L)
                                        val feedback=VideoLinkFeedback(seq,count("packets").toInt(),count("repaired"),count("missingShards"),count("expired"),count("socketDrops"),count("fullBatches"),count("pendingPeak"),count("lateFrames"),count("decoderOverload").toInt())
                                        if(feedback.receiverPressure())receiverPressure=(receiverPressure+2).coerceAtMost(4)
                                        else if(feedback.repairPressure())fecPressure.set(true)
                                        sessionReport?.noteEncoder("LinkFeedback epoch=$e seq=$seq; $feedback",current.generation)
                                    }
                                }
                                if(j.optString("type")=="videoDiag" && j.optInt("wire")==Wire.VERSION) {
                                    sessionReport?.noteEncoder("TV video: "+j.optString("detail").take(420),current.generation)
                                }
                                if(j.optString("type")=="idr" && j.optInt("wire")==Wire.VERSION) {
                                    if(j.optBoolean("requestIdr",true)) {
                                        idrRx.incrementAndGet()
                                        if(j.optBoolean("networkLoss"))confirmedLossSync.set(true)
                                        else requestSync.set(true)
                                    }
                                    if(j.optBoolean("networkLoss")) { fecPressure.set(true);link.loss(now);emergency?.loss(now) }
                                    if(j.optBoolean("fecPressure")) fecPressure.set(true)
                                    // A single decoder overload is not enough to reduce bitrate.
                                    // Repeated reports contribute to the existing temporary rate governor.
                                    if(j.optBoolean("overload"))receiverPressure=(receiverPressure+1).coerceAtMost(4)
                                }
                            }
                            if(j.optString("type")=="telemetry" && j.optInt("wire")==Wire.VERSION) sessionReport?.accept(j)
                        }
                    } catch(_:SocketTimeoutException) {} catch(e:java.io.IOException) { if(s.isClosed)break;Thread.sleep(50) }
                }
            } catch(e:Exception) { if(active.get()) handler.post { fail(e) } }
        }
    }
    private fun stopAudioCapture():Boolean {
        audioToken++
        val old=audioThread ?: return true
        // Never block the video lifecycle indefinitely on the audio driver.
        if(old.isAlive && audioStopRequested!==old) {
            val record=audioRecord
            if(record!=null){
                audioStopRequested=old
                thread(name="audio-stop",isDaemon=true) { runCatching { record.stop() } }
            }
        }
        // Do not wait on the projection/codec owner. The audio worker owns
        // release and volume restoration; restartAudio retries after it exits.
        if(old.isAlive)return false
        audioThread=null;audioStopRequested=null
        return true
    }
    private fun restartAudio() {
        val stopped=stopAudioCapture()
        if(!audioEnabled || !active.get()) return
        if(!stopped) {
            val retryToken=audioToken
            handler.postDelayed({ if(active.get() && audioEnabled && audioToken==retryToken)restartAudio() },500)
            return
        }
        val token=audioToken
        val p=projection ?: return
        audioThread=thread(name="audio-capture") {
            var record:AudioRecord?=null
            var channel:java.nio.channels.DatagramChannel?=null
            var retryable=true
            val manager=getSystemService(AudioManager::class.java)
            var savedVolume:Int?=null
            var muteAttempted=false
            var disconnectedAt=0L
            var audioEstablished=false
            fun restoreLocalVolume() {
                val previous=savedVolume
                savedVolume=null;muteAttempted=false
                if(previous!=null && manager!=null)runCatching {
                    // Do not overwrite a volume adjustment explicitly made by the user.
                    if(manager.getStreamVolume(AudioManager.STREAM_MUSIC)==0)
                        manager.setStreamVolume(AudioManager.STREAM_MUSIC,previous,0)
                }.onFailure { android.util.Log.w("UDP-RDP","Local media volume restore",it) }
            }
            fun muteLocalVolume() {
                if(muteAttempted || manager==null)return
                muteAttempted=true
                runCatching {
                    if(!manager.isVolumeFixed) {
                        val volume=manager.getStreamVolume(AudioManager.STREAM_MUSIC)
                        if(volume>0) {
                            savedVolume=volume
                            manager.setStreamVolume(AudioManager.STREAM_MUSIC,0,0)
                            if(manager.getStreamVolume(AudioManager.STREAM_MUSIC)!=0)savedVolume=null
                        }
                    }
                }.onFailure {
                    restoreLocalVolume();muteAttempted=true
                    android.util.Log.w("UDP-RDP","Local media mute not supported",it)
                }
                sessionReport?.noteEncoder("Audio local media volume muted="+(manager.getStreamVolume(AudioManager.STREAM_MUSIC)==0),spec?.generation ?: generation)
            }
            try {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                val capture=AudioPlaybackCaptureConfiguration.Builder(p).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_MEDIA).build()
                val format=AudioFormat.Builder().setSampleRate(48000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
                val min=AudioRecord.getMinBufferSize(48000,AudioFormat.CHANNEL_IN_STEREO,AudioFormat.ENCODING_PCM_16BIT)
                check(min>0) { "AudioRecord buffer unsupported: $min" }
                record=AudioRecord.Builder().setAudioPlaybackCaptureConfig(capture).setAudioFormat(format).setBufferSizeInBytes(max(3840,min)).build()
                audioRecord=record
                if(!active.get() || token!=audioToken)return@thread
                record.startRecording()
                check(record.recordingState==AudioRecord.RECORDSTATE_RECORDING)
                sessionReport?.noteEncoder("Audio capture: rate=${record.sampleRate}; channels=${record.channelCount}; bufferFrames=${record.bufferSizeInFrames}; PCM16",spec?.generation ?: generation)
                val bytes=ByteArray(16+AudioPacketFec.BYTES)
                val header=ByteBuffer.wrap(bytes)
                val fec=AudioPacketFec.Sender()
                val fecPacket=ByteBuffer.allocate(AudioPacketFec.HEADER+AudioPacketFec.BYTES)
                val fecToken=session.hashCode()
                val target=InetSocketAddress(requireNotNull(host),Wire.AUDIO)
                val tx=java.nio.channels.DatagramChannel.open()
                channel=tx;tx.configureBlocking(false)
                runCatching { tx.setOption(java.net.StandardSocketOptions.IP_TOS,0xb8) }
                runCatching { tx.setOption(java.net.StandardSocketOptions.SO_SNDBUF,16*1024) }
                var filled=0
                var failures=0
                var windowPackets=0;var windowErrors=0;var maxGapUs=0L;var lastSendNs=0L
                var maxReadUs=0L;var maxCaptureGapUs=0L;var lastCaptureNs=0L
                var windowStart=SystemClock.elapsedRealtimeNanos()
                val audioTimestamp=AudioTimestamp()
                var capturedFrames=0L
                var stampFrames=0L;var stampNs=0L;var previousSampleStamp=0L
                var lastStampQuery=0L;var paritySent=0;var parityErrors=0
                var retryReset=false
                sessionReport?.noteEncoder("Audio UDP nonblocking; trafficClass="+runCatching { tx.getOption(java.net.StandardSocketOptions.IP_TOS) }.getOrNull()+
                    "; sendBuffer="+runCatching { tx.getOption(java.net.StandardSocketOptions.SO_SNDBUF) }.getOrNull(),spec?.generation ?: generation)
                while(active.get() && token==audioToken) {
                    val readStart=SystemClock.elapsedRealtimeNanos()
                    val n=record.read(bytes,16+filled,AudioPacketFec.BYTES-filled,AudioRecord.READ_BLOCKING)
                    maxReadUs=maxOf(maxReadUs,(SystemClock.elapsedRealtimeNanos()-readStart)/1000)
                    if(n<0){sessionReport?.noteEncoder("AudioRecord.read failed: $n",spec?.generation ?: generation);break}
                    if(n==0)continue
                    if(n%4!=0){filled=0;continue}
                    filled+=n
                    if(filled<AudioPacketFec.BYTES)continue
                    filled=0
                    capturedFrames+=240
                    if(!retryReset && capturedFrames>=240_000L){audioRetryAttempt.set(0);retryReset=true}
                    val readAt=SystemClock.elapsedRealtimeNanos()
                    if(lastCaptureNs>0)maxCaptureGapUs=maxOf(maxCaptureGapUs,(readAt-lastCaptureNs)/1000)
                    lastCaptureNs=readAt
                    if(readAt-lastStampQuery>=1_000_000_000L){
                        lastStampQuery=readAt
                        if(runCatching {record.getTimestamp(audioTimestamp,AudioTimestamp.TIMEBASE_BOOTTIME)==AudioRecord.SUCCESS}.getOrDefault(false)){
                            stampFrames=audioTimestamp.framePosition;stampNs=audioTimestamp.nanoTime
                        }else stampNs=0L
                    }
                    val estimate=if(stampNs>0)stampNs+(capturedFrames-stampFrames)*1_000_000_000L/48000 else readAt
                    val captureAt=maxOf(previousSampleStamp+1,if(estimate in readAt-250_000_000L..readAt)estimate else readAt)
                    previousSampleStamp=captureAt
                    if(!active.get() || token!=audioToken || !audioEnabled)break
                    val now=SystemClock.elapsedRealtime()
                    val controlAlive=spec!=null && lastAck>0L && now-lastAck<RecoveryWatch.SHOW_MS
                    val audioReady=controlAlive && remoteAudioReady
                    if(audioReady){disconnectedAt=0L;audioEstablished=true}
                    else {
                        if(disconnectedAt==0L)disconnectedAt=now
                        // A short decoder renegotiation should not toggle media volume.
                        if(now-disconnectedAt>=1500 && muteAttempted)restoreLocalVolume()
                    }
                    if(controlAlive || (audioEstablished && disconnectedAt>0L && now-disconnectedAt<1500)) {
                        val id=audioId.incrementAndGet()
                        // AudioRecord already filled the payload area. No extra PCM copy.
                        header.clear();header.putInt(Wire.MAGIC).putInt(id).putLong(captureAt)
                        header.position(bytes.size);header.flip()
                        val sent=runCatching { tx.send(header,target)==bytes.size }.getOrDefault(false)
                        // Include failed original sends: parity can repair one missing
                        // packet without ever retrying the original datagram.
                        if(remoteAudioFec && !videoCongested){
                            if(fec.add(id,bytes,16)){
                                fecPacket.clear();fecPacket.putInt(AudioPacketFec.MAGIC).putInt(fec.groupBase).putInt(fecToken).putInt(AudioPacketFec.VERSION).put(fec.parity);fecPacket.flip()
                                if(runCatching {tx.send(fecPacket,target)==bytes.size}.getOrDefault(false))paritySent++ else parityErrors++
                            }
                        }else fec.reset()
                        if(sent && audioReady)muteLocalVolume()
                        if(!sent){failures++;windowErrors++}
                        else {
                            val sentAt=SystemClock.elapsedRealtimeNanos()
                            if(lastSendNs>0)maxGapUs=maxOf(maxGapUs,(sentAt-lastSendNs)/1000)
                            lastSendNs=sentAt;windowPackets++
                            if(sentAt-windowStart>=1_000_000_000L) {
                                val stampOk=stampNs>0L
                                val captureLagUs=if(stampOk) (sentAt-stampNs)/1000+(stampFrames-capturedFrames)*1_000_000L/48000 else -1L
                                sessionReport?.noteEncoder("AudioTX dtMs=${(sentAt-windowStart)/1_000_000}; packets=$windowPackets; errors=$windowErrors; maxGapUs=$maxGapUs; maxReadUs=$maxReadUs; maxCaptureGapUs=$maxCaptureGapUs; captureTimestampValid=$stampOk; captureLagUs=$captureLagUs; capturedFrames=$capturedFrames; fecSent=$paritySent; fecErrors=$parityErrors",spec?.generation ?: generation)
                                windowStart=sentAt;windowPackets=0;windowErrors=0;maxGapUs=0;maxReadUs=0;maxCaptureGapUs=0;paritySent=0;parityErrors=0
                            }
                        }
                    }
                }
                if(failures>0)sessionReport?.noteEncoder("Audio UDP send errors=$failures",spec?.generation ?: generation)
            } catch(e:Exception) { retryable=e !is SecurityException;android.util.Log.w("UDP-RDP","Audio capture unavailable",e) }
            finally {
                restoreLocalVolume()
                audioRecord=null
                runCatching { channel?.close() };runCatching { record?.stop() };runCatching { record?.release() }
                if(retryable && active.get() && audioEnabled && audioToken==token){
                    val delay=1500L*(1L shl audioRetryAttempt.getAndIncrement().coerceIn(0,3))
                    sessionReport?.noteEncoder("Audio capture interrupted; retry in $delay ms",spec?.generation ?: generation)
                    handler.postDelayed({if(active.get() && audioEnabled && audioToken==token)restartAudio()},delay)
                }
            }
        }
    }
    override fun onConfigurationChanged(c:android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        if(Build.VERSION.SDK_INT<34 && active.get()) {
            val m=resources.displayMetrics
            val w=m.widthPixels;val h=m.heightPixels
            handler.post { if(active.get() && (w!=wantedW || h!=wantedH))scheduleConfiguration(w,h) }
        }
    }
    override fun onDestroy() {
        destroyed.set(true);active.set(false);main.removeCallbacks(sourceWatch); running=false; connected=false; reconnecting=false; targetAddress=null; startupStatus=""; lockedSummary=""
        closeConsoleMenu();restoringConsole=false
        screenControlEnabled=false;screenOffWanted=false;consoleReady=false;consoleProfile=null
        GamepadHomeService.sessionChanged(false)
        displayPower?.close();displayPower=null
        handler.post {
        encoderToken++;stopAudioCapture()
        controlThread?.join(750);controlThread=null
        runCatching { wifiLock?.release() };wifiLock=null
        runCatching { val s=control; val h=host; if(s!=null) { val id=session;thread(name="stop-notify") { try { if(h!=null) { val msg=Wire.control("stop",id);repeat(3){runCatching { Wire.send(s,h,Wire.CONTROL,msg) };if(it<2)Thread.sleep(40) } } } finally { s.close() } } } }
        video?.close()
        pendingResize?.let { handler.removeCallbacks(it) }
        runCatching { display?.surface=null };activeNativeTx?.cancel()
        val oldThread=encodeThread;val oldCodec=encoder;val oldSurface=surface;val oldCallbacks=encoderOutput
        runCatching { oldThread?.join(1500) };runCatching { display?.release() }
        val releaseOld={ runCatching { oldCodec?.stop() };runCatching { oldCodec?.release() };runCatching { oldSurface?.release() };oldCallbacks?.close();Unit }
        if(oldThread?.isAlive==true) thread(name="deferred-encoder-cleanup",isDaemon=true) { oldThread.join();releaseOld() } else releaseOld()
        encoderOutput=null;encoder=null;surface=null
        runCatching { projection?.unregisterCallback(callback); projection?.stop() }
        val report=sessionReport;sessionReport=null
        if(report!=null) {
            val app=applicationContext
            report.finish(endReason) { saved ->
                Handler(Looper.getMainLooper()).post {
                    val message=if(saved!=null) "Отчёт сохранён: Download/$saved" else "Не удалось сохранить отчёт в Download"
                    android.widget.Toast.makeText(app,message,android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
        owner.quitSafely()
        }
        runCatching { cpuLock?.let { if(it.isHeld)it.release() } };cpuLock=null
        stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy()
    }
}
