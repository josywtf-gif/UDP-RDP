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
import java.util.concurrent.ArrayBlockingQueue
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
    @Volatile private var activeNativeTx:NativeVideo?=null
    @Volatile private var sourceRecoveryAttempts=0
    private var sourceHealthySince=0L
    @Volatile private var lastEncoderOutputMs=0L
    @Volatile private var codecCallStartedMs=0L
    private val sourceWatch=object:Runnable {
        override fun run() {
            if(!active.get())return
            val now=SystemClock.elapsedRealtime()
            val call=codecCallStartedMs
            if(call>0 && now-call>=2500 && attachedGeneration!=0) {
                sourceBlockedSince.compareAndSet(0,call)
                sessionReport?.noteEncoder("Codec call stuck ms=${now-call}; lastOutputMs=$lastEncoderOutputMs",generation)
                fail(IllegalStateException("Аппаратный кодер не отвечает"));return
            }
            handler.postDelayed(this,250)
        }
    }
    private val sourceBlockedSince=AtomicLong()
    private val sourceProgress=AtomicLong()
    private val staleDrops=AtomicInteger()
    private val waitingKeyDrops=AtomicInteger()
    private val queueDrops=AtomicInteger()
    private val lastSourceAgeUs=AtomicLong()
    private var cpuLock:PowerManager.WakeLock?=null
    private var audioThread:Thread?=null
    @Volatile private var audioRecord:AudioRecord?=null
    private var control:DatagramSocket?=null
    private var controlThread:Thread?=null
    private var video:DatagramSocket?=null
    private var audioSocket:DatagramSocket?=null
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
    @Volatile private var acknowledged=false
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
    private val maxFrameBytes=AtomicInteger()
    private data class TxTrace(val gen:Int,val id:Int,val ptsUs:Long,val queuedUs:Long,val startUs:Long,val endUs:Long,val bytes:Int,val key:Boolean,val ok:Boolean,val outputUs:Long,val dequeueWaitUs:Long){
        fun line()="$gen;${id.toUInt()};$ptsUs;$queuedUs;$startUs;$endUs;$bytes;${if(key)1 else 0};${if(ok)1 else 0};$outputUs;$dequeueWaitUs"
    }
    // Never block codec/network workers on storage. Overflow is explicitly logged.
    private val txTrace=ArrayBlockingQueue<TxTrace>(256)
    private val txTraceLost=AtomicInteger()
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
    @Volatile private var lastSourceRecoveryMs:Long?=null
    private var sourceW=0; private var sourceH=0
    private var wantedW=0; private var wantedH=0
    private var configurationSerial=0
    private var networkReady=false
    private var controlStarted=false
    @Volatile private var attachedGeneration=0
    @Volatile private var attachedAtMs=0L
    private var startupRetried=false
    @Volatile private var smoothPackets=false
    private data class EncoderChoice(val info:MediaCodecInfo,val mode:VideoMode)
    private var selectedEncoder:EncoderChoice?=null
    private data class Negotiated(val choice:EncoderChoice,val detail:String)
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
                return Negotiated(available[choice],"confirmed; offered=${available.size}; accepted=${indices.size}; selected=$choice; requestedCodec=${options?.getStringExtra("codec")}")
            }
        }
        error("Нет подтверждения совместимых видеорежимов от приёмника")
    }
    private var pendingResize:Runnable?=null
    private fun debounceResize(w:Int,h:Int) {
        if(w<=0||h<=0)return
        pendingResize?.let { handler.removeCallbacks(it) }
        val task=Runnable { pendingResize=null; if(active.get() && (wantedW!=w || wantedH!=h))scheduleConfiguration(w,h) }
        pendingResize=task;handler.postDelayed(task,180)
    }
    private fun scheduleConfiguration(w:Int,h:Int) {
        if(!active.get() || w<=0 || h<=0)return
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
                val profile=LockedStreamProfile(negotiated.choice.mode,bitrate)
                Triple(negotiated.choice,profile,negotiated.detail)
            }
            handler.post {
                configurationInFlight=false
                if(!active.get()||serial!=configurationSerial)return@post
                // The orientation can change while capability queries are in flight.
                // Ignore both stale successes and stale failures before locking a mode.
                if(wantedW!=w || wantedH!=h) {
                    scheduleConfiguration(wantedW,wantedH);return@post
                }
                result.onSuccess { (choice,profile,detail) ->
                    val previous=lockedProfile
                    lockedProfile=profile
                    if(previous==null || previous.mode.mime!=choice.mode.mime ||
                        minOf(previous.mode.width,previous.mode.height)!=minOf(choice.mode.width,choice.mode.height)) {
                        val opts=requireNotNull(options)
                        val desired=StreamResolution.fromShortEdge(opts.getIntExtra("shortEdge",1080)).dimensions(w,h)
                        val wantedShort=minOf(desired.width,desired.height)
                        val actualShort=minOf(choice.mode.width,choice.mode.height)
                        if(actualShort.toLong()*100<wantedShort.toLong()*98 || choice.mode.mime!=(opts.getStringExtra("codec") ?: "video/avc")) {
                            val codecLabel=if(choice.mode.mime=="video/hevc")"HEVC" else "AVC"
                            val notice="Совместимый режим: ${choice.mode.width}×${choice.mode.height} · ${choice.mode.fps} FPS · $codecLabel"
                            main.post { if(active.get())android.widget.Toast.makeText(this,notice,android.widget.Toast.LENGTH_LONG).show() }
                        }
                    }
                    if(previous?.mode==choice.mode && selectedEncoder?.info?.name==choice.info.name && encoder!=null && spec!=null) {
                        sourceW=w;sourceH=h
                        sessionReport?.noteEncoder("Resize retained existing encoder: source=${w}x${h}; mode=${choice.mode}",generation)
                        return@onSuccess
                    }
                    selectedEncoder=choice
                    startupStatus="Подготовка видео…"
                    sessionReport?.noteEncoder("Negotiation "+detail+"; mode="+choice.mode+
                        "; source=${w}x${h}; resolution="+StreamResolution.fromShortEdge(requireNotNull(options).getIntExtra("shortEdge",1080)).label+
                        "; lockedBitrate="+profile.bitrate+"; negotiationMs="+(SystemClock.elapsedRealtime()-requestedAt),generation+1)
                    runCatching {
                        reconfigure(w,h,"negotiated_fixed")
                        if(!controlStarted) { controlStarted=true;startControl();restartAudio() }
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
            if(active.get())sessionReport?.noteEncoder("CapturedContentVisibility visible=$isVisible",generation)
        }
    }
    override fun onBind(i:Intent?)=null
    override fun onStartCommand(i:Intent?,flags:Int,startId:Int):Int {
        when(i?.action) {
            STOP -> { endReason="Остановка на смартфоне";stopSelf() }
            AUDIO -> if(active.get()) handler.post {
                if(!active.get())return@post
                val enabled=i.getBooleanExtra("audio",false) &&
                    checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED
                if(audioEnabled!=enabled) {
                    audioEnabled=enabled
                    spec=spec?.copy(audio=enabled)
                    sessionReport?.noteEncoder("Audio transmission enabled=$enabled",spec?.generation ?: generation)
                    restartAudio()
                }
            }
            START -> if(!active.get()) {
                foreground()
                active.set(true)
                runCatching { cpuLock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"UDP-RDP:active-stream").apply { setReferenceCounted(false); acquire() } }
                targetAddress=i.getStringExtra("ip")
                startupStatus="Проверка возможностей устройств…"
                running=true
                handler.post {
                if(!active.get())return@post
                try {
                    options=i
                    receiverOptions=ReceiverOptions(i.getBooleanExtra("tvLow",true),i.getBooleanExtra("tvSurface",true),
                        i.getBooleanExtra("tvBalanced",false),i.getBooleanExtra("tvWifiHigh",false),
                        i.getBooleanExtra("tvMute",false),i.getBooleanExtra("tvOverlay",true))
                    session=UUID.randomUUID().toString()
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
                    audioSocket=Wire.socket().apply {
                        // EF is a best-effort hint; AP/driver may ignore or remap it.
                        runCatching { trafficClass=0xb8 }
                        runCatching { sendBufferSize=16*1024 }
                    }
                    if(active.get()) {
                        networkReady=true
                        scheduleConfiguration(if(wantedW>0)wantedW else bounds.width(),if(wantedH>0)wantedH else bounds.height())
                    }
                } catch(e:Exception) { fail(e) }
                }
            }
        }
        return START_NOT_STICKY
    }
    private fun foreground() {
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("stream_active_v2","Активная трансляция UDP-RDP",NotificationManager.IMPORTANCE_LOW).apply {
            description="Постоянное уведомление во время передачи экрана и звука"
            setShowBadge(false)
        })
        val stop=PendingIntent.getService(this,1,Intent(this,StreamService::class.java).setAction(STOP),PendingIntent.FLAG_IMMUTABLE)
        val open=PendingIntent.getActivity(this,2,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val builder=Notification.Builder(this,"stream_active_v2").setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("UDP-RDP · Активная трансляция")
            .setContentText("Передача экрана по Wi-Fi работает в фоне").setContentIntent(open).setOngoing(true)
            .setOnlyAlertOnce(true).setShowWhen(true).setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null,"Остановить трансляцию",stop).build())
        if(Build.VERSION.SDK_INT>=31)builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        val n=builder.build().apply { flags=flags or Notification.FLAG_NO_CLEAR }
        startForeground(1,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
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
        if(reason!="persistent_source_age" && reason!="startup_no_picture" && reason!="async_fallback")sourceBlockedSince.set(0)
        val i=options!!
        val choice=requireNotNull(selectedEncoder) { "Не согласована конфигурация кодера" }
        val info=choice.info
        val (mime,width,height,fps)=choice.mode
        val vc=info.getCapabilitiesForType(mime).videoCapabilities
        nativeTxStats="—"
        videoSequence.set(0)
        attachedGeneration=0;attachedAtMs=0L
        encoderToken++; acknowledged=false; connected=false; requestSync.set(false); confirmedLossSync.set(false); clockOffsetUs=null; clockRttUs=Long.MAX_VALUE; bestClockRttUs=Long.MAX_VALUE; ageWindow.snapshot()
        display?.surface=null
        activeNativeTx?.cancel()
        encodeThread?.join(1500)
        check(encodeThread?.isAlive!=true) { "Предыдущий кодер не завершился безопасно" }
        encodeThread=null;codecCallStartedMs=0L;lastEncoderOutputMs=0L
        sentPayloadBytes.set(0)
        if(!active.get())return
        runCatching { encoder?.stop() }; runCatching { encoder?.release() }; surface?.release()
        encoderOutput?.close();encoderOutput=null
        encoder=null; surface=null
        val targetBitrate=requireNotNull(lockedProfile).bitrate
        require(targetBitrate in vc.bitrateRange.lower..vc.bitrateRange.upper) { "Зафиксированный битрейт не поддерживается кодером" }
        val initialBitrate=emergencyBitrate.takeIf{it>0}?.coerceIn(vc.bitrateRange.lower,targetBitrate) ?: targetBitrate
        smoothPackets=false
        actualBitrate=initialBitrate;sourceDrops.set(0);fecLevel=3;fecPressure.set(false)
        lockedSummary=width.toString()+"×"+height+" · "+fps+" FPS · "+
            String.format(java.util.Locale.US,"%.1f",initialBitrate/1_000_000.0)+" Мбит/с · "+if(mime=="video/hevc")"HEVC" else "AVC"
        sessionReport?.noteEncoder("Preset bitrate=$targetBitrate; initialBitrate=$initialBitrate; emergency adaptation=${i.getStringExtra("transport") in listOf("native","native_smooth")}",generation+1)
        // Operating rate is a resource/performance hint, not the capture frame rate.
        // Opt-in only: some codecs advertise high-rate support but reject the hint.
        val requestedOperatingRate=if(i.getBooleanExtra("encoder_headroom",false) &&
            runCatching { vc.areSizeAndRateSupported(width,height,(fps*2).toDouble()) }.getOrDefault(false)) fps*2 else fps
        var configuredOperatingRate=requestedOperatingRate
        val format=MediaFormat.createVideoFormat(mime,width,height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE,initialBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE,fps); setInteger(MediaFormat.KEY_OPERATING_RATE,requestedOperatingRate)
            // Allow small timestamp jitter around the negotiated cadence; an exact
            // vendor throttle at 60 can reject alternate slightly-early 60 Hz frames.
            setFloat("max-fps-to-encoder",fps.toFloat()+1f)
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
        fun configureAttempt(async:Boolean):MediaCodec {
            val c=MediaCodec.createByCodecName(info.name)
            var callbacks:EncoderOutput?=null
            try {
                check(c.codecInfo.isHardwareAccelerated && !c.codecInfo.isSoftwareOnly) { "Выбран программный кодер ${c.name}" }
                if(async){callbacks=EncoderOutput();callbacks.install(c)}
                c.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
                encoderOutput=callbacks
                return c
            } catch(e:Exception) { runCatching { c.release() };callbacks?.close();throw e }
        }
        fun configure():MediaCodec {
            if(i.getBooleanExtra("asyncEncoder",false)&&!asyncRejected){
                try{return configureAttempt(true)}catch(e:Exception){
                    asyncRejected=true
                    sessionReport?.noteEncoder("Async configure rejected; synchronous fallback: ${e.message}",generation+1)
                }
            }
            return configureAttempt(false)
        }
        // Retry rejected optional performance hints without changing the user FPS or bitrate.
        val codec=try { configure() } catch(first:Exception) {
            configuredOperatingRate=fps
            format.setInteger(MediaFormat.KEY_OPERATING_RATE,fps)
            if(qpConfigured) { format.removeKey(MediaFormat.KEY_VIDEO_QP_I_MIN);qpConfigured=false }
            try { configure() } catch(second:Exception) {
                // Optional hints are rejected by some vendor encoders. Keep hardware, size, rate and no B frames.
                format.removeKey(MediaFormat.KEY_LOW_LATENCY);format.removeKey(MediaFormat.KEY_LATENCY)
                format.removeKey(MediaFormat.KEY_OPERATING_RATE);format.removeKey(MediaFormat.KEY_PRIORITY)
                configuredOperatingRate=0
                sessionReport?.noteEncoder("Encoder optional hints rejected: ${second.message}",generation+1)
                configure()
            }
        }
        var runningCodec=codec
        encoder=runningCodec
        try {
            surface=runningCodec.createInputSurface();runningCodec.start()
        } catch(e:Exception) {
            if(encoderOutput==null)throw e
            asyncRejected=true
            sessionReport?.noteEncoder("Async start rejected; synchronous fallback: ${e.message}",generation+1)
            runCatching{runningCodec.release()};encoderOutput?.close();encoderOutput=null;surface?.release();surface=null
            runningCodec=configure();encoder=runningCodec
            surface=runningCodec.createInputSurface();runningCodec.start()
        }
        val callbacks=encoderOutput
        val dpi=resources.displayMetrics.densityDpi
        if(display==null) display=projection!!.createVirtualDisplay("UDP-RDP",width,height,dpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,null,object:VirtualDisplay.Callback(){
            override fun onPaused(){sessionReport?.noteEncoder("VirtualDisplay paused",generation)}
            override fun onResumed(){sessionReport?.noteEncoder("VirtualDisplay resumed",generation)}
            override fun onStopped(){sessionReport?.noteEncoder("VirtualDisplay stopped",generation)}
        },handler)
        else { display!!.resize(width,height,dpi) }
        spec=StreamSpec(mime,width,height,fps,audioEnabled,++generation,i.getStringExtra("transport") ?: "native",java.util.concurrent.ThreadLocalRandom.current().nextInt())
        spec?.let { sessionReport?.setStream(it) }
        sessionReport?.noteEncoder("${runningCodec.name}; canonical=${runningCodec.canonicalName}; hardware=${runningCodec.codecInfo.isHardwareAccelerated}; softwareOnly=${runningCodec.codecInfo.isSoftwareOnly}; vendor=${runningCodec.codecInfo.isVendor}; async=${callbacks!=null}; qpBoundsRequested=$qpRequested; qpBoundsConfigured=$qpConfigured; reason=$reason; recreateMs=${(System.nanoTime()-reconfigureStart)/1_000_000}; operatingRateRequested=$requestedOperatingRate; operatingRateConfigured=$configuredOperatingRate; inputFormat=${runCatching { runningCodec.inputFormat }.getOrNull()}", generation)
        val token=encoderToken
        encodeThread=thread(name="video-encode") { drain(runningCodec,token,initialBitrate,callbacks) }
    }
    // Do not feed the first picture into an encoder whose receiver is not ready yet.
    // Attach once per generation, on the projection owner thread.
    private fun attachCapture(gen:Int) {
        if(!active.get() || spec?.generation!=gen || attachedGeneration==gen)return
        runCatching {
            val d=requireNotNull(display);val input=requireNotNull(surface)
            d.surface=input
            attachedGeneration=gen;attachedAtMs=SystemClock.elapsedRealtime()
            handler.removeCallbacks(sourceWatch);handler.post(sourceWatch)
            requestSync.set(true)
            sessionReport?.noteEncoder("Capture surface attached after decoder ACK; physicalRefresh="+
                runCatching { getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate }.getOrNull()+
                "; virtualRefresh="+runCatching { d.display.refreshRate }.getOrNull()+
                "; requestedFps="+spec?.fps,gen)
        }.onFailure { fail(it) }
    }
    private data class OutgoingVideo(val payload:VideoBufferPool.Lease,val flags:Int,val bitrate:Int,val queuedNs:Long,val ptsUs:Long,val encodeUs:Int,val epoch:Int,val outputNs:Long,val dequeueWaitUs:Long)
    private fun drain(codec:MediaCodec,token:Int,initialBitrate:Int,callbacks:EncoderOutput?) {
        val info=MediaCodec.BufferInfo()
        var config=ByteArray(0)
        var wasAck=false
        var lastSync=0L
        var lastKeyOutput=Long.MIN_VALUE
        var bitrate=initialBitrate
        var retryRateAt=0L
        var needsKey=true
        var queuedKeyEpoch=-1
        var syncOutstanding=false
        val currentSpec=spec ?: return
        val legacy=currentSpec.transport=="legacy"
        val budget=PipelineBudget(currentSpec.fps)
        val ageGuard=SourceAgeGuard(currentSpec.fps)
        val guardEnabled=currentSpec.isNativeUdp
        val minCodecRate=codec.codecInfo.getCapabilitiesForType(currentSpec.codec).videoCapabilities.bitrateRange.lower
        val presetRate=lockedProfile?.bitrate ?: initialBitrate
        val recoveryPolicy=SourceRecoveryPolicy()
        var lastRecoveryRequestMs:Long?=null
        val traceEnabled=sessionReport!=null
        val sendQueue=ArrayBlockingQueue<OutgoingVideo>(3)
        val pool=VideoBufferPool()
        fun clearSendQueue():Int {
            val removed=ArrayList<OutgoingVideo>(3)
            sendQueue.drainTo(removed)
            removed.forEach { it.payload.close() }
            return removed.size
        }
        val sendEpoch=AtomicInteger()
        val sendFailed=AtomicBoolean(false)
        val sending=AtomicBoolean(true)
        val localDrops=AtomicInteger()
        val sendWorker=thread(name="video-network") {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
            var logAt=SystemClock.elapsedRealtime()
            var frames=0; var keys=0; var maxKeyBytes=0; var maxSendMs=0L; var maxQueueMs=0L
            var native:NativeVideo?=null
            var workerEpoch=-1
            var workerNeedsKey=true
            val frameBudget=FrameBudgetPressure(currentSpec.fps)
            var localPressureUntil=0L
            var nativeStatsAt=SystemClock.elapsedRealtime()
            try {
                if(!legacy) native=NativeVideo.open(requireNotNull(host),currentSpec,false,options?.getBooleanExtra("videoQos",false)==true)
                activeNativeTx=native
                while(active.get() && token==encoderToken && sending.get()) {
                    val at=SystemClock.elapsedRealtime()
                    if(currentSpec.isNativeUdp && at-nativeStatsAt>=1000){
                        native?.takeStats()?.let { s ->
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
                    if(start-unit.queuedNs>(if(key)budget.keyQueueNs else budget.sendQueueNs) && !legacy) {
                        sendEpoch.incrementAndGet();val discarded=1+clearSendQueue();sourceDrops.addAndGet(discarded);queueDrops.addAndGet(discarded);sendFailed.set(true);requestSync.set(true)
                        continue
                    }
                    maxQueueMs=maxOf(maxQueueMs,(start-unit.queuedNs)/1_000_000L)
                    maxCounter(sendQueueMaxUs,((start-unit.queuedNs)/1000).toInt())
                    val wireFlags=if(key && workerNeedsKey) unit.flags or Wire.DISCONTINUITY else unit.flags
                    val id=frameId.incrementAndGet() // only attempted network frames consume sequence IDs
                    val sent=try {
                        if(native!=null) native.sendDirect(id,wireFlags,unit.ptsUs,unit.encodeUs,unit.payload.buffer,unit.payload.size,unit.bitrate,fecLevel,(smoothPackets || SystemClock.elapsedRealtime()<localPressureUntil) && start-unit.queuedNs<8_000_000L && sendQueue.isEmpty())
                        else {
                            val bytes=ByteArray(unit.payload.size)
                            unit.payload.buffer.duplicate().apply { position(0);limit(bytes.size);get(bytes) }
                            sendFrame(id,bytes,wireFlags,unit.bitrate,token);true
                        }
                    } catch(_:java.io.IOException) { false }
                    val end=System.nanoTime()
                    if(sent && currentSpec.isNativeUdp && frameBudget.observe(SystemClock.elapsedRealtime(),
                        unit.ptsUs,(end-start)/1000,(start-unit.queuedNs)/1000,key)) {
                        localPressureUntil=SystemClock.elapsedRealtime()+500L
                        android.util.Log.i("UDP-RDP","Sustained high-FPS send budget pressure")
                    }
                    maxCounter(sendMaxUs,((end-start)/1000).toInt())
                    if(traceEnabled&&!txTrace.offer(TxTrace(currentSpec.generation,id,unit.ptsUs,unit.queuedNs/1000,start/1000,end/1000,unit.payload.size,key,sent,unit.outputNs/1000,unit.dequeueWaitUs)))txTraceLost.incrementAndGet()
                    if(!sent) {
                        sendFailures.incrementAndGet()
                        sendEpoch.incrementAndGet();sourceDrops.addAndGet(1+clearSendQueue()); sendFailed.set(true);  requestSync.set(true)
                        continue
                    }
                    if(key) {
                        if(workerNeedsKey)sessionReport?.noteEncoder("First/resync IDR sent; afterAttachMs=${if(attachedAtMs>0)SystemClock.elapsedRealtime()-attachedAtMs else -1}",currentSpec.generation)
                        workerNeedsKey=false;sentKeys.incrementAndGet()
                        if(token==encoderToken && unit.epoch==sendEpoch.get() && !ageGuard.waitingFresh)sourceBlockedSince.set(0)
                    }
                    if(token==encoderToken)videoSequence.incrementAndGet()
                    sentFrames.incrementAndGet()
                    if(traceEnabled)sentPayloadBytes.addAndGet(unit.payload.size.toLong())
                    maxSendMs=maxOf(maxSendMs,(System.nanoTime()-start)/1_000_000L)
                    frames++
                    if(unit.flags and Wire.KEY!=0) { keys++; maxKeyBytes=maxOf(maxKeyBytes,unit.payload.size) }
                    val now=SystemClock.elapsedRealtime()
                    if(now-logAt>=5000) {
                        android.util.Log.i("UDP-RDP","Send 5s: frames=$frames keys=$keys maxKeyBytes=$maxKeyBytes maxSendMs=$maxSendMs maxQueueMs=$maxQueueMs bitrate=${unit.bitrate}")
                        logAt=now; frames=0; keys=0; maxKeyBytes=0; maxSendMs=0; maxQueueMs=0
                    }
                    } finally { unit.payload.close() }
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
                if(!acknowledged && wasAck) {
                    sendEpoch.incrementAndGet();clearSendQueue();needsKey=true;syncOutstanding=false
                }
                if(acknowledged && !wasAck) { needsKey=true;syncOutstanding=false;requestSync.set(true) }
                wasAck=acknowledged
                val now=SystemClock.elapsedRealtime()
                val blockedAt=sourceBlockedSince.get()
                if(blockedAt!=0L)sourceHealthySince=0L
                else if(sourceHealthySince==0L)sourceHealthySince=now
                else if(now-sourceHealthySince>=10_000L)sourceRecoveryAttempts=0
                if(guardEnabled && sourceRecoveryAttempts<1 && acknowledged && attachedGeneration==currentSpec.generation &&
                    recoveryPolicy.shouldRestart(now,blockedAt,lastSourceAgeUs.get(),lastSourceRecoveryMs,attachedAtMs) &&
                    lastRecoveryRequestMs?.let{now-it<1000}!=true) {
                    lastRecoveryRequestMs=now
                    handler.post {
                        val at=SystemClock.elapsedRealtime()
                        if(active.get() && token==encoderToken && wantedW==sourceW && wantedH==sourceH &&
                            sourceBlockedSince.get()==blockedAt &&
                            recoveryPolicy.shouldRestart(at,blockedAt,lastSourceAgeUs.get(),lastSourceRecoveryMs,attachedAtMs)) {
                            if(sourceRecoveryAttempts>=1)return@post
                            lastSourceRecoveryMs=at;sourceRecoveryAttempts++
                            sessionReport?.noteEncoder("SourceRecovery ageMs=${lastSourceAgeUs.get()/1000}; blockedMs=${at-blockedAt}; sameEncoderMode=true; attempt=$sourceRecoveryAttempts",currentSpec.generation)
                            runCatching { reconfigure(sourceW,sourceH,"persistent_source_age") }.onFailure { fail(it) }
                        }
                    }
                }
                val wantedRate=(emergencyBitrate.takeIf{it>0} ?: presetRate).coerceIn(minCodecRate,presetRate)
                if(guardEnabled && now>=retryRateAt && wantedRate!=bitrate) {
                    val legalRate=wantedRate
                    if(legalRate!=bitrate) {
                        val changed=runCatching {codec.setParameters(Bundle().apply{putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE,legalRate)})}.isSuccess
                        if(changed){bitrate=legalRate;actualBitrate=legalRate;rateChanges.incrementAndGet();sessionReport?.noteEncoder("EmergencyRate applied=$legalRate; preset=${lockedProfile?.bitrate}",currentSpec.generation)}
                        else {retryRateAt=now+5000;sessionReport?.noteEncoder("EmergencyRate rejected; retain=$bitrate; retryMs=5000",currentSpec.generation)}
                    }
                }
                if(acknowledged && attachedGeneration==currentSpec.generation &&
                    attachedAtMs>0 && now-attachedAtMs>=2200 && videoSequence.get()==0L) {
                    handler.post {
                        if(active.get() && token==encoderToken && !startupRetried && wantedW==sourceW && wantedH==sourceH && videoSequence.get()==0L) {
                            startupRetried=true
                            if(callbacks!=null)asyncRejected=true
                            sessionReport?.noteEncoder("Startup recovery: no picture after capture attach; asyncFallback=${callbacks!=null}",currentSpec.generation)
                            runCatching { reconfigure(sourceW,sourceH,"startup_no_picture") }.onFailure { fail(it) }
                        }
                    }
                    // Do not flood the main queue during a failed startup.
                    attachedAtMs=0L
                }
                // Send the first request promptly, then allow the encoder time to produce
                // a keyframe instead of creating an IDR storm on every repeated UDP request.
                // UDP recovery requests sent before the last IDR arrived may
                // still be in flight. Coalesce them; do not suppress a local reset.
                if(acknowledged && (requestSync.get() || confirmedLossSync.get() || needsKey) &&
                    SyncRequestPolicy.allowed(now,lastSync,lastKeyOutput,needsKey,syncOutstanding,guardEnabled,confirmedLossSync.get(),emergencyBitrate>0 && emergencyBitrate<(lockedProfile?.bitrate ?: initialBitrate))) {
                    requestSync.set(false)
                    val lossRequest=confirmedLossSync.getAndSet(false)
                    syncOutstanding=runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0) }) }.isSuccess
                    idrCodec.incrementAndGet();lastSync=now
                    if(!syncOutstanding){requestSync.set(true);if(lossRequest)confirmedLossSync.set(true)}
                }
                val dequeueStartNs=System.nanoTime()
                codecCallStartedMs=SystemClock.elapsedRealtime()
                val index=try { if(callbacks!=null)callbacks.next(info) else codec.dequeueOutputBuffer(info,5000) } finally { codecCallStartedMs=0L }
                if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f=callbacks?.format ?: codec.outputFormat
                    sessionReport?.noteEncoder("outputFormat=$f",currentSpec.generation)
                    config=(0..2).mapNotNull { n-> f.getByteBuffer("csd-$n")?.duplicate()?.let { b->ByteArray(b.remaining()).also{b.get(it)} } }.fold(ByteArray(0)){a,b->a+b}
                } else if(index>=0) {
                    val flags=info.flags
                    val drainedNs=System.nanoTime()
                    val outputNs=callbacks?.lastAvailableNs?.takeIf{it>0L && it<=drainedNs} ?: drainedNs
                    val key=flags and MediaCodec.BUFFER_FLAG_KEY_FRAME!=0
                    val deltaUs=drainedNs/1000-info.presentationTimeUs
                    val validAge=info.presentationTimeUs>0 && deltaUs in 0..10_000_000L
                    val encUs=if(validAge && deltaUs<=1_000_000L) deltaUs.toInt() else -1
                    var lease:VideoBufferPool.Lease?=null
                    var transferred=false
                    try {
                    try {
                        val b=codec.getOutputBuffer(index) ?: continue
                        b.position(info.offset);b.limit(info.offset+info.size)
                        if(flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG!=0){
                            if(b.hasRemaining())config=ByteArray(b.remaining()).also{b.get(it)}
                            continue
                        }
                        if(!acknowledged || !b.hasRemaining() || token!=encoderToken)continue
                        encodedFrames.incrementAndGet();maxCounter(maxFrameBytes,info.size)
                        sourceProgress.incrementAndGet();lastEncoderOutputMs=SystemClock.elapsedRealtime()
                        if(validAge)lastSourceAgeUs.set(deltaUs)
                        val action=if(guardEnabled) ageGuard.observe(if(validAge) deltaUs else null,key) else SourceAgeGuard.Action.PASS
                        if(traceEnabled)ageWindow.add(if(validAge) deltaUs else null,action==SourceAgeGuard.Action.RESET || action==SourceAgeGuard.Action.DROP)
                        if(action==SourceAgeGuard.Action.RESET) {
                            // Never skip an encoded reference and forward its dependent P frames.
                            sourceBlockedSince.compareAndSet(0,SystemClock.elapsedRealtime())
                            staleDrops.incrementAndGet()
                            sendEpoch.incrementAndGet()
                            sourceDrops.addAndGet(1+clearSendQueue())
                            needsKey=true;syncOutstanding=false;requestSync.set(true)
                            sessionReport?.noteEncoder("SourceAge RESET ageMs=${deltaUs/1000}",currentSpec.generation)
                            android.util.Log.w("UDP-RDP","Stale source frame: ${deltaUs/1000} ms; waiting for fresh output")
                            continue
                        }
                        if(action==SourceAgeGuard.Action.DROP) { staleDrops.incrementAndGet();sourceDrops.incrementAndGet();continue }
                        if(action==SourceAgeGuard.Action.RESUME) {
                            sessionReport?.noteEncoder("SourceAge RESUME ageMs=${deltaUs/1000}",currentSpec.generation)
                            if(!key) requestSync.set(true)
                        }
                        if(needsKey && !key) { waitingKeyDrops.incrementAndGet();sourceDrops.incrementAndGet();continue }
                        val size=info.size.toLong()+(if(key)4L+config.size else 0L)
                        if(size>VideoBufferPool.MAX_FRAME){
                            sendEpoch.incrementAndGet();sourceDrops.addAndGet(1+clearSendQueue())
                            needsKey=true;syncOutstanding=false;requestSync.set(true);continue
                        }
                        val acquired=pool.acquire(size.toInt());lease=acquired
                        if(key)acquired.buffer.putInt(config.size).put(config)
                        acquired.buffer.put(b);acquired.buffer.flip()
                    } finally { codec.releaseOutputBuffer(index,false) }
                    val payload=checkNotNull(lease)
                    val queuedNs=System.nanoTime()
                    val ptsUs=if(info.presentationTimeUs>0) info.presentationTimeUs else queuedNs/1000
                    if(key) { lastKeyOutput=SystemClock.elapsedRealtime();syncOutstanding=false;requestSync.set(false) }
                    val unit=OutgoingVideo(payload,if(key) Wire.KEY or Wire.CONFIG else 0,bitrate,queuedNs,ptsUs,encUs,sendEpoch.get(),outputNs,(drainedNs-dequeueStartNs)/1000)
                    val maxAge=budget.sendQueueNs
                    val oldest=sendQueue.peek()
                    var acceptedEpoch=unit.epoch
                    if((oldest!=null && queuedNs-oldest.queuedNs>maxAge) || !sendQueue.offer(unit)) {
                        val epoch=sendEpoch.incrementAndGet()
                        val discarded=clearSendQueue()+if(key) 0 else 1;sourceDrops.addAndGet(discarded);queueDrops.addAndGet(discarded); 
                        val drops=localDrops.incrementAndGet()
                        android.util.Log.w("UDP-RDP","Video send backlog reset: $drops")
                        needsKey=true;syncOutstanding=false
                        if(!key) { requestSync.set(true); continue }
                        if(!sendQueue.offer(unit.copy(epoch=epoch))) { requestSync.set(true); continue }
                        acceptedEpoch=epoch
                    }
                    transferred=true
                    if(key) { needsKey=false;queuedKeyEpoch=acceptedEpoch;confirmedLossSync.set(false) }
                    } finally { if(!transferred)lease?.close() }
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
            sending.set(false); clearSendQueue(); sendWorker.interrupt()
            // JNI send owns the lease until it returns. Do not outlive this generation.
            activeNativeTx?.cancel();sendWorker.join(1500)
            if(sendWorker.isAlive) { android.util.Log.e("UDP-RDP","Native TX worker did not stop in time");sendWorker.join() }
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
                var remoteRecovering=false
                var lastProbe=0L
                var probeId=0L
                var lastAcceptedProbeMs=0L
                var clockBestAt=0L
                val pendingProbes=LinkedHashMap<Long,Long>()
                val probeSent=ArrayList<String>()
                val probeReplies=ArrayList<String>()
                var lastStats=SystemClock.elapsedRealtime()
                var lastResourceAt=lastStats
                var stats=org.json.JSONArray()
                val p=DatagramPacket(data,data.size)
                while(active.get()) {
                    val current=spec ?: break
                    val now=SystemClock.elapsedRealtime()
                    if(controlGeneration!=current.generation) {
                        controlGeneration=current.generation;lastAck=now;lastStart=0L;highRttCount=0;remoteRecovering=false;link=AdaptiveLink();fecPolicy=FecPolicy();lastFecTick=0L
                        pendingProbes.clear();lastAcceptedProbeMs=0L;clockBestAt=0L
                        if(emergency==null) {
                            val ceiling=lockedProfile?.bitrate ?: actualBitrate
                            emergency=EmergencyRateGovernor(ceiling,maxOf(2_000_000,ceiling/3).coerceAtMost(ceiling))
                        }
                    }
                    smoothPackets=link.smooth(now)
                    if(current.isNativeUdp && (now-lastFecTick>=250 || fecPressure.get())) {
                        fecLevel=fecPolicy.update(now,fecPressure.getAndSet(false));lastFecTick=now
                    }
                    val silence=now-lastAck
                    if(current.isNativeUdp && (attachedGeneration==current.generation || emergencyBitrate>0)) {
                        val ceiling=lockedProfile?.bitrate ?: actualBitrate
                        val requested=emergency?.update(now,link.severe(now),silence,lastAcceptedProbeMs>0 && now-lastAcceptedProbeMs<250 && !link.smooth(now)) ?: ceiling
                        emergencyBitrate=if(requested<ceiling)requested else 0
                        if(requested!=previousRequest){sessionReport?.noteEncoder("EmergencyRate requested=$requested; preset=$ceiling; ackSilenceMs=$silence; severe=${link.severe(now)}",current.generation);previousRequest=requested}
                    }
                    if(silence>=RecoveryWatch.TIMEOUT_MS) {
                        handler.post { fail(IllegalStateException("Связь с приёмником не восстановлена за 15 секунд")) };break
                    }
                    if(silence>=RecoveryWatch.SHOW_MS) {
                        if(!reconnecting)sessionReport?.noteEncoder("Reconnect: control timeout; silenceMs=$silence",current.generation)
                        reconnecting=true;connected=false;acknowledged=false
                    }
                    if(now-lastStats>=1000) {
                        val dt=(now-lastStats).coerceAtLeast(1)
                        stats=org.json.JSONArray().put(encodedFrames.getAndSet(0)*1000.0/dt)
                            .put(sentFrames.getAndSet(0)*1000.0/dt).put(sentKeys.getAndSet(0))
                            .put(sendFailures.getAndSet(0)).put(sendMaxUs.getAndSet(0)/1000.0)
                            .put(sendQueueMaxUs.getAndSet(0)/1000.0).put(maxFrameBytes.getAndSet(0)/1024.0)
                            .put(if(current.isNativeUdp) fecLevel else 0)
                        sessionReport?.noteSender(current.generation,ageWindow.snapshot(),clockRttUs.takeIf { it!=Long.MAX_VALUE },getSystemService(PowerManager::class.java)?.currentThermalStatus)
                        val trace=ArrayList<TxTrace>();txTrace.drainTo(trace)
                        if(sessionReport!=null) {
                        @Suppress("DEPRECATION")
                        val wifi=runCatching { getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo }.getOrNull()
                        val txMbps=if(Build.VERSION.SDK_INT>=29) wifi?.txLinkSpeedMbps else null
                        val payloadMbps=sentPayloadBytes.getAndSet(0)*8.0/(dt*1000.0)
                        sessionReport?.noteNetwork(current.generation,
                            "dtMs=$dt stats=$stats payloadMbps=$payloadMbps traceLost=${txTraceLost.getAndSet(0)} staleDrops=${staleDrops.getAndSet(0)} waitingKeyDrops=${waitingKeyDrops.getAndSet(0)} queueDrops=${queueDrops.getAndSet(0)} sourceSeq=${sourceProgress.get()} lastEncoderOutputAgeMs=${lastEncoderOutputMs.takeIf{it>0}?.let{now-it} ?: -1} sourceBlockedMs=${sourceBlockedSince.get().takeIf{it>0}?.let{now-it} ?: 0} idrRx=${idrRx.getAndSet(0)} idrCodec=${idrCodec.getAndSet(0)} rateChanges=${rateChanges.getAndSet(0)} probeOnly=false wifiLock=${wifiLock?.isHeld==true} rssi=${wifi?.rssi} freq=${wifi?.frequency} txLinkMbps=$txMbps clockOffsetUs=$clockOffsetUs bestRttUs=$bestClockRttUs rttP95Us=${link.p95Us} rttP99Us=${link.p99Us} nativeTx=[$nativeTxStats]",
                            trace.map { it.line() })
                        if(now-lastResourceAt>=5000){
                            sessionReport?.noteResources(current.generation)
                            lastResourceAt=now
                        }
                        sessionReport?.noteProbe(current.generation,probeSent.joinToString(","),probeReplies.joinToString(","))
                        }
                        probeSent.clear();probeReplies.clear()
                        lastStats=now
                    }
                    if(now-lastStart>=250) {
                        val msg=current.json().put("receiverOptions",receiverOptions.json()).put("t0",System.nanoTime()/1000).put("actualBitrate",actualBitrate).put("sourceDrops",sourceDrops.get()).put("senderStats",stats)
                            .put("videoSeq",videoSequence.get()).put("sourceSeq",sourceProgress.get()).put("sourceBlocked",sourceBlockedSince.get()>0).put("probeOnly",false).put("ackSilenceMs",silence)
                        clockOffsetUs?.let { msg.put("clockOffsetUs",it).put("clockRttUs",clockRttUs) }
                        runCatching { Wire.send(s,h,Wire.CONTROL,Wire.control("start",session,msg)) }
                        lastStart=now
                    }
                    if((acknowledged || attachedGeneration==current.generation) && now-lastProbe>=80) {
                        val t0=System.nanoTime()/1000;val id=++probeId
                        val probe=Wire.control("probe",session,org.json.JSONObject().put("wire",Wire.VERSION).put("generation",current.generation).put("id",id).put("t0",t0))
                        if(runCatching { Wire.send(s,h,Wire.CONTROL,probe) }.isSuccess) {
                            if(sessionReport!=null)probeSent.add("$id:$t0")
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
                            if(j.optInt("generation")==spec?.generation) {
                                if(j.optString("type")=="probeAck" && j.optInt("wire")==Wire.VERSION) {
                                    val id=j.optLong("id",-1);val t0=j.optLong("t0",-1);val t1=j.optLong("t1",-1)
                                    if(id>0&&t0>0&&t1>0&&receivedUs>=t0) {
                                        if(sessionReport!=null)probeReplies.add("$id:$t0:$t1:$receivedUs")
                                        // Preserve duplicate/late replies in the trace, but never
                                        // let them count twice as congestion evidence.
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
                                if(j.optString("type")=="ack" && j.optInt("wire")==Wire.VERSION) {
                                    sessionReport?.accept(j)
                                    val recovered=!acknowledged && reconnecting
                                    val wasRemoteRecovering=remoteRecovering
                                    remoteRecovering=j.optBoolean("recovering",false)
                                    if(remoteRecovering && !wasRemoteRecovering)sessionReport?.noteEncoder("Reconnect: receiver reports stall",current.generation)
                                    if(!remoteRecovering && wasRemoteRecovering)sessionReport?.noteEncoder("Reconnect: receiver recovered",current.generation)
                                    if(recovered) {
                                        requestSync.set(true)
                                        sessionReport?.noteEncoder("Reconnect: control restored",current.generation)
                                    }
                                    acknowledged=true;reconnecting=remoteRecovering;connected=!remoteRecovering;lastAck=SystemClock.elapsedRealtime();startupStatus=""
                                    val ackGeneration=j.optInt("generation")
                                    if(attachedGeneration!=ackGeneration)handler.post { attachCapture(ackGeneration) }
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
                                    // Separate receiver decode pressure from network rate signals.
                                    // Decoder overload is diagnostic; never changes the locked profile.
                                }
                            }
                            if(j.optString("type")=="telemetry" && j.optInt("wire")==Wire.VERSION) sessionReport?.accept(j)
                        }
                    } catch(_:SocketTimeoutException) {} catch(e:java.io.IOException) { if(s.isClosed)break;Thread.sleep(50) }
                }
            } catch(e:Exception) { if(active.get()) handler.post { fail(e) } }
        }
    }
    private fun stopAudioCapture() {
        audioToken++
        // stop() wakes a blocking AudioRecord.read; release is capture-worker owned.
        runCatching { audioRecord?.stop() }
        audioThread?.join();audioThread=null
    }
    private fun restartAudio() {
        stopAudioCapture()
        if(!audioEnabled || !active.get()) return
        val token=audioToken
        val p=projection ?: return
        audioThread=thread(name="audio-capture") {
            var record:AudioRecord?=null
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
                record=AudioRecord.Builder().setAudioPlaybackCaptureConfig(capture).setAudioFormat(format).setBufferSizeInBytes(max(3840,min)).build()
                audioRecord=record
                if(!active.get() || token!=audioToken)return@thread
                record.startRecording()
                check(record.recordingState==AudioRecord.RECORDSTATE_RECORDING)
                sessionReport?.noteEncoder("Audio capture: rate=${record.sampleRate}; channels=${record.channelCount}; bufferFrames=${record.bufferSizeInFrames}; PCM16",spec?.generation ?: generation)
                val pcm=ByteArray(960)
                val bytes=ByteArray(16+pcm.size)
                val header=ByteBuffer.wrap(bytes)
                val packet=DatagramPacket(bytes,0,requireNotNull(host),Wire.AUDIO)
                var filled=0
                var failures=0
                var windowPackets=0;var windowErrors=0;var maxGapUs=0L;var lastSendNs=0L
                var maxReadUs=0L;var maxCaptureGapUs=0L;var lastCaptureNs=0L
                var windowStart=SystemClock.elapsedRealtimeNanos()
                val audioTimestamp=AudioTimestamp()
                var capturedFrames=0L
                sessionReport?.noteEncoder("Audio UDP trafficClass="+runCatching { audioSocket?.trafficClass }.getOrNull()+
                    "; sendBuffer="+runCatching { audioSocket?.sendBufferSize }.getOrNull(),spec?.generation ?: generation)
                while(active.get() && token==audioToken) {
                    val readStart=SystemClock.elapsedRealtimeNanos()
                    val n=record.read(pcm,filled,pcm.size-filled,AudioRecord.READ_BLOCKING)
                    maxReadUs=maxOf(maxReadUs,(SystemClock.elapsedRealtimeNanos()-readStart)/1000)
                    if(n<0)break
                    if(n==0)continue
                    if(n%4!=0){filled=0;continue}
                    filled+=n
                    if(filled<pcm.size)continue
                    filled=0
                    capturedFrames+=240
                    val captureAt=SystemClock.elapsedRealtimeNanos()
                    if(lastCaptureNs>0)maxCaptureGapUs=maxOf(maxCaptureGapUs,(captureAt-lastCaptureNs)/1000)
                    lastCaptureNs=captureAt
                    if(!active.get() || token!=audioToken || !audioEnabled)break
                    val now=SystemClock.elapsedRealtime()
                    if(acknowledged && connected){disconnectedAt=0L;audioEstablished=true}
                    else {
                        if(disconnectedAt==0L)disconnectedAt=now
                        // A short decoder renegotiation should not toggle media volume.
                        if(now-disconnectedAt>=1500 && muteAttempted)restoreLocalVolume()
                    }
                    if(acknowledged || (audioEstablished && disconnectedAt>0L && now-disconnectedAt<1500)) {
                        header.clear();header.putInt(Wire.MAGIC).putInt(audioId.incrementAndGet()).putLong(captureAt).put(pcm)
                        packet.length=bytes.size
                        val sent=runCatching { requireNotNull(audioSocket).send(packet) }.isSuccess
                        if(sent && connected)muteLocalVolume()
                        if(!sent){failures++;windowErrors++}
                        else {
                            val sentAt=SystemClock.elapsedRealtimeNanos()
                            if(lastSendNs>0)maxGapUs=maxOf(maxGapUs,(sentAt-lastSendNs)/1000)
                            lastSendNs=sentAt;windowPackets++
                            if(sentAt-windowStart>=1_000_000_000L) {
                                val stampOk=runCatching {record.getTimestamp(audioTimestamp,AudioTimestamp.TIMEBASE_BOOTTIME)==AudioRecord.SUCCESS}.getOrDefault(false)
                                val captureLagUs=if(stampOk) (sentAt-audioTimestamp.nanoTime)/1000+(audioTimestamp.framePosition-capturedFrames)*1_000_000L/48000 else -1L
                                sessionReport?.noteEncoder("AudioTX dtMs=${(sentAt-windowStart)/1_000_000}; packets=$windowPackets; errors=$windowErrors; maxGapUs=$maxGapUs; maxReadUs=$maxReadUs; maxCaptureGapUs=$maxCaptureGapUs; captureTimestampValid=$stampOk; captureLagUs=$captureLagUs; capturedFrames=$capturedFrames",spec?.generation ?: generation)
                                windowStart=sentAt;windowPackets=0;windowErrors=0;maxGapUs=0;maxReadUs=0;maxCaptureGapUs=0
                            }
                        }
                    }
                }
                if(failures>0)sessionReport?.noteEncoder("Audio UDP send errors=$failures",spec?.generation ?: generation)
            } catch(e:Exception) { android.util.Log.w("UDP-RDP","Audio capture unavailable",e) }
            finally {
                restoreLocalVolume()
                audioRecord=null
                runCatching { record?.stop() };runCatching { record?.release() }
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
        destroyed.set(true);active.set(false); running=false; connected=false; reconnecting=false; targetAddress=null; startupStatus=""; lockedSummary=""
        handler.post {
        encoderToken++;stopAudioCapture()
        controlThread?.join();controlThread=null
        runCatching { wifiLock?.release() };wifiLock=null
        runCatching { val s=control; val h=host; if(s!=null) { val id=session;thread(name="stop-notify") { try { if(h!=null) { val msg=Wire.control("stop",id);repeat(3){runCatching { Wire.send(s,h,Wire.CONTROL,msg) };if(it<2)Thread.sleep(40) } } } finally { s.close() } } } }
        video?.close(); audioSocket?.close()
        handler.removeCallbacks(sourceWatch);pendingResize?.let { handler.removeCallbacks(it) }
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
