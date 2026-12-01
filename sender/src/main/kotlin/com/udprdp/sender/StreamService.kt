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
    }
    private val active=AtomicBoolean(false)
    private val handler=Handler(Looper.getMainLooper())
    private var projection:MediaProjection?=null
    private var display:VirtualDisplay?=null
    private var encoder:MediaCodec?=null
    private var surface:Surface?=null
    private var encodeThread:Thread?=null
    private var encoderOutput:EncoderOutput?=null
    private var asyncRejected=false
    private var audioThread:Thread?=null
    private var control:DatagramSocket?=null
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
    @Volatile private var probeOnlyUntil=0L
    @Volatile private var probeBaselineStarted=false
    @Volatile private var lastAck=0L
    private val requestSync=AtomicBoolean(false)
    @Volatile private var actualBitrate=0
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
    private val rateChanges=AtomicInteger()
    private val fecPressure=AtomicBoolean(false)
    @Volatile private var fecLevel=3
    private fun maxCounter(counter:AtomicInteger,value:Int) {
        while(true){val old=counter.get();if(value<=old||counter.compareAndSet(old,value))return}
    }
    @Volatile private var wifiLock:android.net.wifi.WifiManager.WifiLock?=null
    private val networkPressure=AtomicBoolean(false)
    private val confirmedLoss=AtomicBoolean(false)
    private val severeNetworkPressure=AtomicBoolean(false)
    private val localPressure=AtomicBoolean(false)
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
    @Volatile private var peerRxMbps:Int?=null
    @Volatile private var handshakeRttMs:Long?=null
    @Volatile private var smoothPackets=false
    private data class EncoderChoice(val info:MediaCodecInfo,val mode:VideoMode)
    private var selectedEncoder:EncoderChoice?=null
    private data class Negotiated(val choice:EncoderChoice,val detail:String,val accepted:List<EncoderChoice>)
    private var resolutionLadder=emptyList<EncoderChoice>() // main thread only
    private val receiverPressure=AtomicInteger()
    private val resolutionPending=AtomicBoolean()
    private var lastResolutionChange=0L
    private val videoSequence=java.util.concurrent.atomic.AtomicLong()
    private fun offers(w:Int,h:Int):List<EncoderChoice> {
        val i=requireNotNull(options)
        val requested=i.getStringExtra("codec") ?: "video/avc"
        val cap=i.getIntExtra("cap",1080)
        val fps=i.getIntExtra("fps",60)
        val codecs=listOf(requested,if(requested=="video/avc") "video/hevc" else "video/avc")
        val resolutions=listOf(cap,1080,720,480).filter { it<=cap }.distinct()
        val rates=listOf(fps,90,60,30).filter { it<=fps }.distinct().sortedDescending()
        val encoders=CodecNegotiation.hardware(true)
        val result=ArrayList<EncoderChoice>()
        for(limit in resolutions) for(rate in rates) for(mime in codecs) {
            val scale=min(1.0,limit.toDouble()/max(w,h))
            for(info in encoders.sortedByDescending {
                CodecNegotiation.performanceScore(it,VideoMode(mime,(w*scale).toInt(),(h*scale).toInt(),rate))
            }) {
                if(!info.supportedTypes.any { it.equals(mime,true) })continue
                val choice=runCatching {
                    val vc=info.getCapabilitiesForType(mime).videoCapabilities
                    fun align(value:Double,a:Int)=max(a,(value.toInt()/a)*a)
                    val mode=VideoMode(mime,align(w*scale,vc.widthAlignment),align(h*scale,vc.heightAlignment),rate)
                    EncoderChoice(info,mode).takeIf { CodecNegotiation.supports(info,mode) }
                }.getOrNull() ?: continue
                if(result.none { it.mode==choice.mode })result.add(choice)
                // Include other aligned dimensions, but avoid duplicate codec aliases.
                if(result.size>=48)return result
            }
        }
        return result
    }
    private fun negotiate(w:Int,h:Int):Negotiated {
        val available=offers(w,h)
        check(available.isNotEmpty()) { "Нет совместимого аппаратного кодера" }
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
                peerRxMbps=reply.optInt("rxLinkMbps",-1).takeIf { it>0 }
                handshakeRttMs=(SystemClock.elapsedRealtime()-lastSend).takeIf { it in 0..250 }
                val indices=(0 until accepted.length()).map { accepted.optInt(it,-1) }.filter { it in available.indices }.toSet()
                val acceptedIndices=available.indices.filter { it in indices }
                val choice=if(options?.getBooleanExtra("autoProfile",false)==true && acceptedIndices.isNotEmpty()) {
                    val refresh=reply.optDouble("refreshHz",60.0).coerceIn(24.0,240.0)
                    val panel=reply.optInt("displayLong",1080).coerceIn(480,4096)
                    val targetFps=if(refresh>=50)60 else 30
                    val targetLong=if(panel>=1440 && refresh>=50 && max(w,h)>=1440)1440 else minOf(1080,panel)
                    acceptedIndices.maxByOrNull { index ->
                        val m=available[index].mode
                        val size=max(m.width,m.height)
                        val sizePenalty=kotlin.math.abs(size-targetLong)/8 + if(size>targetLong+32)100 else 0
                        -kotlin.math.abs(m.fps-targetFps)*12-sizePenalty+if(m.mime=="video/avc")1 else 0
                    } ?: error("Нет общего аппаратного режима")
                } else acceptedIndices.firstOrNull() ?: error("Устройства не имеют общего аппаратного режима видео")
                return Negotiated(available[choice],"confirmed; offered=${available.size}; accepted=${indices.size}; selected=$choice",acceptedIndices.map{available[it]})
            }
        }
        // A missing capability reply may be transient; START still requires
        // the matching wire version, so incompatible older peers cannot mix packets.
        peerRxMbps=null;handshakeRttMs=null
        return Negotiated(available.first(),"no capability reply; local hardware fallback",listOf(available.first()))
    }
    private fun scheduleConfiguration(w:Int,h:Int) {
        if(!active.get() || w<=0 || h<=0)return
        wantedW=w;wantedH=h
        startupRetried=false
        val requestedAt=SystemClock.elapsedRealtime()
        if(!networkReady)return
        val serial=++configurationSerial
        thread(name="codec-negotiation") {
            val result=runCatching { negotiate(w,h) }
            handler.post {
                if(!active.get()||serial!=configurationSerial)return@post
                result.onSuccess { (choice,detail,accepted) ->
                    selectedEncoder=choice
                    val ceiling=maxOf(choice.mode.width,choice.mode.height)
                    resolutionLadder=(listOf(choice)+accepted.filter { it.mode.mime==choice.mode.mime&&it.mode.fps==choice.mode.fps&&
                        maxOf(it.mode.width,it.mode.height)<=ceiling })
                        .distinctBy { maxOf(it.mode.width,it.mode.height)/32 }
                        .sortedByDescending { maxOf(it.mode.width,it.mode.height) }
                    lastResolutionChange=SystemClock.elapsedRealtime()
                    resolutionPending.set(false)
                    sessionReport?.noteEncoder("Negotiation $detail; ${choice.mode}; requested=${options?.getStringExtra("codec")}/${options?.getIntExtra("cap",1080)}/${options?.getIntExtra("fps",60)}",generation+1)
                    runCatching {
                        sessionReport?.noteEncoder("Resize negotiationMs=${SystemClock.elapsedRealtime()-requestedAt}; target=${w}x$h",generation+1)
                        reconfigure(w,h,"negotiated")
                        if(!controlStarted) { controlStarted=true;startControl();restartAudio() }
                    }.onFailure { fail(it) }
                }.onFailure { fail(it) }
            }
        }
    }
    private fun adaptResolution(token:Int,action:ResolutionGovernor.Action) {
        if(action==ResolutionGovernor.Action.KEEP||!resolutionPending.compareAndSet(false,true))return
        handler.post {
            try {
                val now=SystemClock.elapsedRealtime()
                if(!active.get()||token!=encoderToken||wantedW!=sourceW||wantedH!=sourceH||
                    now-lastResolutionChange<10_000)return@post
                val old=selectedEncoder ?: return@post
                val index=resolutionLadder.indexOfFirst{it.mode==old.mode}
                if(index<0)return@post
                val next=resolutionLadder.getOrNull(index+if(action==ResolutionGovernor.Action.LOWER)1 else -1) ?: return@post
                lastResolutionChange=now;selectedEncoder=next
                sessionReport?.noteEncoder("ResolutionGovernor $action ${old.mode} -> ${next.mode}; same FPS",generation+1)
                runCatching { reconfigure(sourceW,sourceH,"adaptive_resolution") }.onFailure { failure ->
                    selectedEncoder=old
                    sessionReport?.noteEncoder("Resolution rollback: ${failure.message}",generation+1)
                    runCatching { reconfigure(sourceW,sourceH,"adaptive_resolution_rollback") }.onFailure{fail(it)}
                }
            } finally {resolutionPending.set(false)}
        }
    }
    private val callback=object:MediaProjection.Callback() {
        override fun onStop() { endReason="Захват экрана остановлен системой или пользователем";stopSelf() }
        override fun onCapturedContentResize(width:Int,height:Int) {
            if(active.get() && (wantedW!=width || wantedH!=height)) scheduleConfiguration(width,height)
        }
    }
    override fun onBind(i:Intent?)=null
    override fun onStartCommand(i:Intent?,flags:Int,startId:Int):Int {
        when(i?.action) {
            STOP -> { endReason="Остановка на смартфоне";stopSelf() }
            AUDIO -> if(active.get()) {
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
                try {
                    options=i
                    targetAddress=i.getStringExtra("ip")
                    receiverOptions=ReceiverOptions(i.getBooleanExtra("tvLow",true),i.getBooleanExtra("tvSurface",true),
                        i.getBooleanExtra("tvBalanced",false),i.getBooleanExtra("tvWifiHigh",false),
                        i.getBooleanExtra("tvMute",false),i.getBooleanExtra("tvOverlay",true))
                    session=UUID.randomUUID().toString()
                    probeOnlyUntil=0L;probeBaselineStarted=false
                    endReason="Остановка на смартфоне / завершение сервиса"
                    sessionReport=if(i.getBooleanExtra("saveReport",true)) runCatching { SessionReport.open(this,i) }.onFailure {
                        android.util.Log.e("UDP-RDP","Could not create session report",it)
                        android.widget.Toast.makeText(this,"Не удалось создать отчёт в Download",android.widget.Toast.LENGTH_LONG).show()
                    }.getOrNull() else null
                    active.set(true); running=true
                    runCatching { wifiLock=getSystemService(android.net.wifi.WifiManager::class.java).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY,"UDP-RDP:stream").apply { setReferenceCounted(false); acquire() } }
                    val permission=if(Build.VERSION.SDK_INT>=33) i.getParcelableExtra("permission",Intent::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra<Intent>("permission")
                    projection=getSystemService(MediaProjectionManager::class.java).getMediaProjection(i.getIntExtra("result",Activity.RESULT_OK),requireNotNull(permission))
                    projection!!.registerCallback(callback,handler)
                    audioEnabled=i.getBooleanExtra("audio",false)
                    val metrics=resources.displayMetrics
                    val bounds=if(Build.VERSION.SDK_INT>=30) getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds else android.graphics.Rect(0,0,metrics.widthPixels,metrics.heightPixels)
                    thread(name="network-setup") {
                        try {
                            host=InetAddress.getByName(i.getStringExtra("ip"))
                            control=Wire.socket().apply { soTimeout=10 }; video=Wire.socket().apply { sendBufferSize=512*1024 }; audioSocket=Wire.socket()
                            handler.post {
                                if(!active.get()) { control?.close(); video?.close(); audioSocket?.close(); return@post }
                                networkReady=true
                                scheduleConfiguration(if(wantedW>0)wantedW else bounds.width(),if(wantedH>0)wantedH else bounds.height())
                            }
                        } catch(e:Exception) { handler.post { fail(e) } }
                    }
                } catch(e:Exception) { fail(e) }
            }
        }
        return START_NOT_STICKY
    }
    private fun foreground() {
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("stream","Трансляция",NotificationManager.IMPORTANCE_LOW))
        val stop=PendingIntent.getService(this,1,Intent(this,StreamService::class.java).setAction(STOP),PendingIntent.FLAG_IMMUTABLE)
        val open=PendingIntent.getActivity(this,2,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val n=Notification.Builder(this,"stream").setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("UDP-RDP")
            .setContentText("Трансляция экрана по Wi-Fi").setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null,"Остановить трансляцию",stop).build()).build()
        startForeground(1,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }
    private fun fail(t:Throwable) {
        endReason="Ошибка: "+(t.message ?: t.javaClass.simpleName)
        android.util.Log.e("UDP-RDP","Stream error",t)
        android.widget.Toast.makeText(this,"UDP-RDP: "+(t.message ?: "ошибка трансляции"),android.widget.Toast.LENGTH_LONG).show()
        stopSelf()
    }
    @Synchronized private fun reconfigure(w:Int,h:Int,reason:String="resize_or_start") {
        if(!active.get() || w<=0 || h<=0) return
        val reconfigureStart=System.nanoTime()
        sourceW=w; sourceH=h
        val i=options!!
        val choice=requireNotNull(selectedEncoder) { "Не согласована конфигурация кодера" }
        val info=choice.info
        val (mime,width,height,fps)=choice.mode
        val vc=info.getCapabilitiesForType(mime).videoCapabilities
        nativeTxStats="—"
        receiverPressure.set(0)
        videoSequence.set(0)
        attachedGeneration=0;attachedAtMs=0L
        encoderToken++; acknowledged=false; connected=false; requestSync.set(false); networkPressure.set(false); confirmedLoss.set(false); severeNetworkPressure.set(false); localPressure.set(false); clockOffsetUs=null; clockRttUs=Long.MAX_VALUE; bestClockRttUs=Long.MAX_VALUE; ageWindow.snapshot()
        display?.surface=null
        encodeThread?.join(500)
        runCatching { encoder?.stop() }; runCatching { encoder?.release() }; surface?.release()
        encoderOutput?.close();encoderOutput=null
        encoder=null; surface=null
        val requestedBitrate=if(i.getBooleanExtra("autoProfile",false)) {
            val pixels=width.toLong()*height*fps
            val ceiling=i.getIntExtra("bitrate",14_000_000).coerceIn(4_000_000,20_000_000)
            val avc=(pixels*0.30).toInt().coerceIn(4_000_000,ceiling)
            if(mime=="video/hevc") (avc*0.8).toInt() else avc
        } else i.getIntExtra("bitrate",12000000)
        val requestedCap=i.getIntExtra("cap",1080).coerceAtLeast(1)
        val requestedFps=i.getIntExtra("fps",60).coerceAtLeast(1)
        val requestedLong=minOf(requestedCap,max(w,h)).coerceAtLeast(1)
        val ratio=if(max(width,height)>=requestedLong-32) 1.0 else max(width,height).toDouble()/requestedLong
        val fpsRatio=min(1.0,fps.toDouble()/requestedFps)
        val targetBitrate=(if(i.getBooleanExtra("autoProfile",false)) requestedBitrate else (requestedBitrate*ratio*ratio*fpsRatio).toInt()).coerceAtLeast(minOf(2_000_000,requestedBitrate))
            .coerceIn(vc.bitrateRange.lower,vc.bitrateRange.upper)
        @Suppress("DEPRECATION") val wifi=runCatching { getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo }.getOrNull()
        val txMbps=if(Build.VERSION.SDK_INT>=29)wifi?.txLinkSpeedMbps?.takeIf { it>0 } else null
        val initialBitrate=if(i.getBooleanExtra("adaptive",true) && i.getStringExtra("transport") in listOf("native","native_smooth"))
            LinkBudget.initial(targetBitrate,vc.bitrateRange.lower,txMbps,peerRxMbps,handshakeRttMs) else targetBitrate
        smoothPackets=false
        actualBitrate=initialBitrate;sourceDrops.set(0);fecLevel=3;fecPressure.set(false)
        sessionReport?.noteEncoder("LinkBudget txPhyMbps=$txMbps; rxPhyMbps=$peerRxMbps; handshakeMs=$handshakeRttMs; initial=$initialBitrate; ceiling=$targetBitrate",generation+1)
        // Operating rate is a resource/performance hint, not the capture frame rate.
        // Opt-in only: some codecs advertise high-rate support but reject the hint.
        val requestedOperatingRate=if(i.getBooleanExtra("encoder_headroom",false) &&
            runCatching { vc.areSizeAndRateSupported(width,height,(fps*2).toDouble()) }.getOrDefault(false)) fps*2 else fps
        var configuredOperatingRate=requestedOperatingRate
        val format=MediaFormat.createVideoFormat(mime,width,height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE,initialBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE,fps); setInteger(MediaFormat.KEY_OPERATING_RATE,requestedOperatingRate)
            setFloat("max-fps-to-encoder",fps.toFloat())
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
        val qpRequested=Build.VERSION.SDK_INT>=31 && i.getStringExtra("transport") in listOf("native","native_smooth") && i.getBooleanExtra("qpGuard",true) &&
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
        if(display==null) display=projection!!.createVirtualDisplay("UDP-RDP",width,height,dpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,null,null,handler)
        else { display!!.resize(width,height,dpi) }
        spec=StreamSpec(mime,width,height,fps,audioEnabled,++generation,i.getStringExtra("transport") ?: "native",java.util.concurrent.ThreadLocalRandom.current().nextInt())
        spec?.let { sessionReport?.setStream(it) }
        sessionReport?.noteEncoder("${runningCodec.name}; canonical=${runningCodec.canonicalName}; hardware=${runningCodec.codecInfo.isHardwareAccelerated}; softwareOnly=${runningCodec.codecInfo.isSoftwareOnly}; vendor=${runningCodec.codecInfo.isVendor}; async=${callbacks!=null}; qpBoundsRequested=$qpRequested; qpBoundsConfigured=$qpConfigured; reason=$reason; recreateMs=${(System.nanoTime()-reconfigureStart)/1_000_000}; operatingRateRequested=$requestedOperatingRate; operatingRateConfigured=$configuredOperatingRate; inputFormat=${runCatching { runningCodec.inputFormat }.getOrNull()}", generation)
        val token=encoderToken
        encodeThread=thread(name="video-encode") { drain(runningCodec,token,targetBitrate,vc.bitrateRange.lower,initialBitrate,callbacks) }
    }
    // Do not feed the first picture into an encoder whose receiver is not ready yet.
    // Attach once per generation, on the projection owner thread.
    private fun attachCapture(gen:Int) {
        if(!active.get() || spec?.generation!=gen || attachedGeneration==gen || SystemClock.elapsedRealtime()<probeOnlyUntil)return
        runCatching {
            val d=requireNotNull(display);val input=requireNotNull(surface)
            d.surface=input
            attachedGeneration=gen;attachedAtMs=SystemClock.elapsedRealtime()
            requestSync.set(true)
            sessionReport?.noteEncoder("Capture surface attached after decoder ACK",gen)
        }.onFailure { fail(it) }
    }
    private data class OutgoingVideo(val payload:VideoBufferPool.Lease,val flags:Int,val bitrate:Int,val queuedNs:Long,val ptsUs:Long,val encodeUs:Int,val epoch:Int,val outputNs:Long,val dequeueWaitUs:Long)
    private fun drain(codec:MediaCodec,token:Int,targetBitrate:Int,codecMin:Int,initialBitrate:Int,callbacks:EncoderOutput?) {
        val info=MediaCodec.BufferInfo()
        var config=ByteArray(0)
        var wasAck=false
        var lastSync=0L
        var lastKeyOutput=Long.MIN_VALUE
        var bitrate=initialBitrate
        var trafficStart=SystemClock.elapsedRealtime()
        var trafficFrames=0
        var trafficBytes=0L
        var activeTraffic=false
        var lastPictureMs=0L
        var ageSamples=0
        var slowSamples=0
        val governor=ResolutionGovernor(SystemClock.elapsedRealtime())
        var needsKey=true
        var syncOutstanding=false
        val currentSpec=spec ?: return
        val legacy=currentSpec.transport=="legacy"
        val budget=PipelineBudget(currentSpec.fps)
        val ageGuard=SourceAgeGuard(currentSpec.fps)
        val guardEnabled=currentSpec.isNativeUdp
        val recoveryPolicy=SourceRecoveryPolicy()
        var lastRecoveryRequestMs:Long?=null
        val adaptiveEnabled=options?.getBooleanExtra("adaptive",true)==true
        val autoResolution=guardEnabled&&currentSpec.fps>=50&&options?.getBooleanExtra("autoProfile",false)==true&&adaptiveEnabled
        val traceEnabled=sessionReport!=null
        val ratePolicy=AdaptiveStreamPolicy(targetBitrate,codecMin,adaptiveEnabled,initialBitrate)
        var lastPolicyTick=0L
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
            var nativeStatsAt=SystemClock.elapsedRealtime()
            try {
                if(!legacy) native=NativeVideo.open(requireNotNull(host),currentSpec,false,options?.getBooleanExtra("videoQos",false)==true)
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
                    if(workerNeedsKey && !key) { sourceDrops.incrementAndGet();continue }
                    if(start-unit.queuedNs>(if(key)budget.keyQueueNs else budget.sendQueueNs) && !legacy) {
                        sendEpoch.incrementAndGet();sourceDrops.addAndGet(1+clearSendQueue());sendFailed.set(true);localPressure.set(true);requestSync.set(true)
                        continue
                    }
                    maxQueueMs=maxOf(maxQueueMs,(start-unit.queuedNs)/1_000_000L)
                    maxCounter(sendQueueMaxUs,((start-unit.queuedNs)/1000).toInt())
                    val id=frameId.incrementAndGet() // only attempted network frames consume sequence IDs
                    if(token==encoderToken)videoSequence.incrementAndGet()
                    val sent=try {
                        if(native!=null) native.sendDirect(id,unit.flags,unit.ptsUs,unit.encodeUs,unit.payload.buffer,unit.payload.size,unit.bitrate,fecLevel,smoothPackets && start-unit.queuedNs<8_000_000L && sendQueue.isEmpty())
                        else {
                            val bytes=ByteArray(unit.payload.size)
                            unit.payload.buffer.duplicate().apply { position(0);limit(bytes.size);get(bytes) }
                            sendFrame(id,bytes,unit.flags,unit.bitrate,token);true
                        }
                    } catch(_:java.io.IOException) { false }
                    val end=System.nanoTime()
                    if(sent && currentSpec.isNativeUdp && frameBudget.observe(SystemClock.elapsedRealtime(),
                        unit.ptsUs,(end-start)/1000,(start-unit.queuedNs)/1000,key)) {
                        localPressure.set(true)
                        android.util.Log.i("UDP-RDP","Sustained high-FPS send budget pressure")
                    }
                    maxCounter(sendMaxUs,((end-start)/1000).toInt())
                    if(traceEnabled&&!txTrace.offer(TxTrace(currentSpec.generation,id,unit.ptsUs,unit.queuedNs/1000,start/1000,end/1000,unit.payload.size,key,sent,unit.outputNs/1000,unit.dequeueWaitUs)))txTraceLost.incrementAndGet()
                    if(!sent) {
                        sendFailures.incrementAndGet()
                        sendEpoch.incrementAndGet();sourceDrops.addAndGet(1+clearSendQueue()); sendFailed.set(true); localPressure.set(true); requestSync.set(true)
                        continue
                    }
                    if(key) {
                        if(workerNeedsKey)sessionReport?.noteEncoder("First/resync IDR sent; afterAttachMs=${if(attachedAtMs>0)SystemClock.elapsedRealtime()-attachedAtMs else -1}",currentSpec.generation)
                        workerNeedsKey=false;sentKeys.incrementAndGet()
                    }
                    sentFrames.incrementAndGet()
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
            } finally { native?.close() }
        }
        var rateApplyFailed=false
        fun changeRate(next:Int):Boolean {
            if(next==bitrate)return true
            val result=runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE,next) }) }
            if(result.isSuccess) {
                bitrate=next;actualBitrate=next;rateChanges.incrementAndGet()
                android.util.Log.i("UDP-RDP","Adaptive video bitrate: $bitrate")
                return true
            }
            // Do not hammer a vendor encoder that rejects live rate changes.
            rateApplyFailed=true
            sessionReport?.noteEncoder("Live bitrate change rejected; keeping $bitrate: ${result.exceptionOrNull()?.message}",currentSpec.generation)
            return false
        }
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
        try {
            while(active.get() && token==encoderToken) {
                if(sendFailed.getAndSet(false)) { needsKey=true; syncOutstanding=false;sourceDrops.addAndGet(clearSendQueue()); requestSync.set(true) }
                val probeOnly=SystemClock.elapsedRealtime()<probeOnlyUntil
                if(!acknowledged && wasAck) {
                    sendEpoch.incrementAndGet();clearSendQueue();needsKey=true;syncOutstanding=false
                }
                if(acknowledged && !wasAck) { needsKey=true;syncOutstanding=false;requestSync.set(true) }
                wasAck=acknowledged
                val now=SystemClock.elapsedRealtime()
                if(acknowledged && !probeOnly && attachedGeneration==currentSpec.generation &&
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
                if(now-trafficStart>=1000) {
                    val dt=now-trafficStart
                    activeTraffic=trafficFrames*1000L>=8*dt && trafficBytes*8000L>=bitrate.toLong()*dt*40/100
                    val remote=receiverPressure.getAndSet(0)
                    if(autoResolution&&acknowledged&&!probeOnly){
                        val high=trafficFrames*1000L>=currentSpec.fps*dt*7/10
                        val action=governor.observe(now,high,ageSamples>=12&&slowSamples*4>=ageSamples,
                            remote>0,activeTraffic&&bitrate<targetBitrate*45L/100)
                        adaptResolution(token,action)
                    }
                    ageSamples=0;slowSamples=0
                    trafficStart=now;trafficFrames=0;trafficBytes=0
                }
                // Run the adaptation decision at 20 Hz instead of every
                // dequeue iteration; severe/loss feedback bypasses the tick.
                if(acknowledged && !probeOnly &&
                    (now-lastPolicyTick>=50||severeNetworkPressure.get()||confirmedLoss.get())) {
                    lastPolicyTick=now
                    val network=networkPressure.getAndSet(false)
                    val severe=severeNetworkPressure.getAndSet(false)
                    val local=localPressure.getAndSet(false)
                    val lost=confirmedLoss.getAndSet(false)
                    val decision=ratePolicy.update(now,network,local,severe,lost,
                        fecPressure.getAndSet(false),activeTraffic && now-lastPictureMs<=250,
                        !guardEnabled || !ageGuard.waitingFresh)
                    fecLevel=decision.parity
                    if(!rateApplyFailed) {
                        val next=decision.bitrate
                        val previous=bitrate
                        if(next!=previous && changeRate(next)) {
                            sessionReport?.noteEncoder("RatePolicy $previous->$next; network=$network local=$local severe=$severe loss=$lost activeTraffic=$activeTraffic parity=$fecLevel",currentSpec.generation)
                        }
                    }
                }
                // Send the first request promptly, then allow the encoder time to produce
                // a keyframe instead of creating an IDR storm on every repeated UDP request.
                // UDP recovery requests sent before the last IDR arrived may
                // still be in flight. Coalesce them; do not suppress a local reset.
                if(acknowledged && !probeOnly && !(guardEnabled && ageGuard.waitingFresh) && (requestSync.get() || needsKey) &&
                    SyncRequestPolicy.allowed(now,lastSync,lastKeyOutput,needsKey,syncOutstanding,guardEnabled)) {
                    requestSync.set(false)
                    syncOutstanding=runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0) }) }.isSuccess
                    idrCodec.incrementAndGet();lastSync=now
                    if(!syncOutstanding)requestSync.set(true)
                }
                val dequeueStartNs=System.nanoTime()
                val index=if(callbacks!=null)callbacks.next(info) else codec.dequeueOutputBuffer(info,5000)
                if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f=callbacks?.format ?: codec.outputFormat
                    sessionReport?.noteEncoder("outputFormat=$f",currentSpec.generation)
                    config=(0..2).mapNotNull { n-> f.getByteBuffer("csd-$n")?.duplicate()?.let { b->ByteArray(b.remaining()).also{b.get(it)} } }.fold(ByteArray(0)){a,b->a+b}
                } else if(index>=0) {
                    val flags=info.flags
                    val drainedNs=System.nanoTime()
                    val outputNs=callbacks?.lastAvailableNs?.takeIf{it>0L && it<=drainedNs} ?: drainedNs
                    val key=flags and MediaCodec.BUFFER_FLAG_KEY_FRAME!=0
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
                        if(!acknowledged || SystemClock.elapsedRealtime()<probeOnlyUntil || !b.hasRemaining() || token!=encoderToken)continue
                        val size=info.size.toLong()+(if(key)4L+config.size else 0L)
                        if(size>VideoBufferPool.MAX_FRAME){
                            sendEpoch.incrementAndGet();sourceDrops.addAndGet(1+clearSendQueue())
                            needsKey=true;syncOutstanding=false;requestSync.set(true);localPressure.set(true);continue
                        }
                        val acquired=pool.acquire(size.toInt());lease=acquired
                        if(key)acquired.buffer.putInt(config.size).put(config)
                        acquired.buffer.put(b);acquired.buffer.flip()
                    } finally { codec.releaseOutputBuffer(index,false) }
                    val payload=checkNotNull(lease)
                    lastPictureMs=SystemClock.elapsedRealtime();trafficFrames++;trafficBytes+=info.size
                    encodedFrames.incrementAndGet();maxCounter(maxFrameBytes,info.size)
                    val queuedNs=System.nanoTime()
                    val deltaUs=drainedNs/1000-info.presentationTimeUs
                    val validAge=info.presentationTimeUs>0 && deltaUs in 0..10_000_000L
                    if(validAge){ageSamples++;if(deltaUs>maxOf(40_000L,2_000_000L/currentSpec.fps))slowSamples++}
                    val encUs=if(validAge && deltaUs<=1_000_000L) deltaUs.toInt() else -1
                    val action=if(guardEnabled) ageGuard.observe(if(validAge) deltaUs else null) else SourceAgeGuard.Action.PASS
                    if(traceEnabled)ageWindow.add(if(validAge) deltaUs else null,action==SourceAgeGuard.Action.RESET || action==SourceAgeGuard.Action.DROP)
                    val observed=SystemClock.elapsedRealtime()
                    if(guardEnabled && recoveryPolicy.observe(observed,ageGuard.waitingFresh,if(validAge) deltaUs else null,lastSourceRecoveryMs) &&
                        lastRecoveryRequestMs?.let { observed-it<1000 }!=true) {
                        lastRecoveryRequestMs=observed
                        val ageMs=deltaUs/1000
                        handler.post {
                            val at=SystemClock.elapsedRealtime()
                            val cooldown=if(ageMs>=250) 8000L else 12000L
                            if(active.get() && token==encoderToken && wantedW==sourceW && wantedH==sourceH && lastSourceRecoveryMs?.let { at-it<cooldown }!=true) {
                                lastSourceRecoveryMs=at
                                sessionReport?.noteEncoder("SourceRecovery ageMs=$ageMs; cooldownMs=$cooldown",currentSpec.generation)
                                android.util.Log.w("UDP-RDP","Persistent stale source ($ageMs ms): recreate encoder")
                                runCatching { reconfigure(sourceW,sourceH,"persistent_source_age") }.onFailure { fail(it) }
                            }
                        }
                    }
                    if(action==SourceAgeGuard.Action.RESET) {
                        // Never skip an encoded reference and forward its dependent P frames.
                        sendEpoch.incrementAndGet()
                        sourceDrops.addAndGet(1+clearSendQueue())
                        needsKey=true;syncOutstanding=false
                        sessionReport?.noteEncoder("SourceAge RESET ageMs=${deltaUs/1000}",currentSpec.generation)
                        android.util.Log.w("UDP-RDP","Stale source frame: ${deltaUs/1000} ms; waiting for fresh output")
                        continue
                    }
                    if(action==SourceAgeGuard.Action.DROP) { sourceDrops.incrementAndGet();continue }
                    if(action==SourceAgeGuard.Action.RESUME) {
                        sessionReport?.noteEncoder("SourceAge RESUME ageMs=${deltaUs/1000}",currentSpec.generation)
                        if(!key) requestSync.set(true)
                    }
                    if(needsKey && !key) { sourceDrops.incrementAndGet();continue }
                    val ptsUs=if(info.presentationTimeUs>0) info.presentationTimeUs else queuedNs/1000
                    if(key) { lastKeyOutput=SystemClock.elapsedRealtime();syncOutstanding=false;requestSync.set(false) }
                    val unit=OutgoingVideo(payload,if(key) Wire.KEY or Wire.CONFIG else 0,bitrate,queuedNs,ptsUs,encUs,sendEpoch.get(),outputNs,(drainedNs-dequeueStartNs)/1000)
                    val maxAge=budget.sendQueueNs
                    val oldest=sendQueue.peek()
                    if((oldest!=null && queuedNs-oldest.queuedNs>maxAge) || !sendQueue.offer(unit)) {
                        val epoch=sendEpoch.incrementAndGet()
                        sourceDrops.addAndGet(clearSendQueue()+if(key) 0 else 1); localPressure.set(true)
                        val drops=localDrops.incrementAndGet()
                        android.util.Log.w("UDP-RDP","Video send backlog reset: $drops")
                        needsKey=true;syncOutstanding=false
                        if(!key) { requestSync.set(true); continue }
                        if(!sendQueue.offer(unit.copy(epoch=epoch))) { requestSync.set(true); continue }
                    }
                    transferred=true
                    if(key) needsKey=false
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
            runCatching { sendWorker.join(250) }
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
        thread(name="control") {
            val data=ByteArray(2048)
            try {
                var lastStart=0L
                var controlGeneration=-1
                var highRttCount=0
                var link=AdaptiveLink()
                var remoteRecovering=false
                var lastProbe=0L
                var probeId=0L
                var lastAcceptedProbeMs=0L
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
                        controlGeneration=current.generation;lastAck=now;lastStart=0L;highRttCount=0;remoteRecovering=false;link=AdaptiveLink()
                        pendingProbes.clear();lastAcceptedProbeMs=0L
                    }
                    smoothPackets=link.smooth(now)
                    val silence=now-lastAck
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
                        @Suppress("DEPRECATION")
                        val wifi=runCatching { getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo }.getOrNull()
                        val txMbps=if(Build.VERSION.SDK_INT>=29) wifi?.txLinkSpeedMbps else null
                        val payloadMbps=trace.filter { it.ok }.sumOf { it.bytes.toLong() }*8.0/(dt*1000.0)
                        sessionReport?.noteNetwork(current.generation,
                            "dtMs=$dt stats=$stats payloadMbps=$payloadMbps traceLost=${txTraceLost.getAndSet(0)} idrRx=${idrRx.getAndSet(0)} idrCodec=${idrCodec.getAndSet(0)} rateChanges=${rateChanges.getAndSet(0)} probeOnly=${now<probeOnlyUntil} wifiLock=${wifiLock?.isHeld==true} rssi=${wifi?.rssi} freq=${wifi?.frequency} txLinkMbps=$txMbps clockOffsetUs=$clockOffsetUs bestRttUs=$bestClockRttUs rttP95Us=${link.p95Us} rttP99Us=${link.p99Us} nativeTx=[$nativeTxStats]",
                            trace.map { it.line() })
                        if(now-lastResourceAt>=5000){
                            sessionReport?.noteResources(current.generation)
                            lastResourceAt=now
                        }
                        sessionReport?.noteProbe(current.generation,probeSent.joinToString(","),probeReplies.joinToString(","))
                        probeSent.clear();probeReplies.clear()
                        lastStats=now
                    }
                    if(probeOnlyUntil!=0L && now>=probeOnlyUntil) {
                        probeOnlyUntil=0L;requestSync.set(true)
                        handler.post { attachCapture(current.generation) }
                        sessionReport?.noteEncoder("Probe-only endUs=${System.nanoTime()/1000}",current.generation)
                    }
                    if(now-lastStart>=250) {
                        val msg=current.json().put("receiverOptions",receiverOptions.json()).put("t0",System.nanoTime()/1000).put("actualBitrate",actualBitrate).put("sourceDrops",sourceDrops.get()).put("senderStats",stats)
                            .put("videoSeq",videoSequence.get()).put("probeOnly",now<probeOnlyUntil).put("ackSilenceMs",silence)
                        clockOffsetUs?.let { msg.put("clockOffsetUs",it).put("clockRttUs",clockRttUs) }
                        runCatching { Wire.send(s,h,Wire.CONTROL,Wire.control("start",session,msg)) }
                        lastStart=now
                    }
                    if(acknowledged && now-lastProbe>=40) {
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
                            if(j.optString("type")=="stop") { sessionReport?.accept(j);endReason=j.optString("receiverError").take(360).takeIf { it.isNotBlank() }?.let { "Ошибка приёмника: $it" } ?: "Остановка на телевизоре";handler.post { stopSelf() }; break }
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
                                                if(current.isNativeUdp && link.observe(receivedMs,rtt)) {
                                                    networkPressure.set(true)
                                                    if(link.severe(receivedMs))severeNetworkPressure.set(true)
                                                }
                                            }
                                        }
                                    }
                                }
                                if(j.optString("type")=="ack" && j.optInt("wire")==Wire.VERSION) {
                                    if(!probeBaselineStarted && options?.getBooleanExtra("probeBaseline",false)==true && !audioEnabled) {
                                        probeOnlyUntil=SystemClock.elapsedRealtime()+8000
                                        probeBaselineStarted=true
                                        sessionReport?.noteEncoder("Probe-only startUs=${System.nanoTime()/1000}; durationMs=8000; no video/audio",current.generation)
                                    }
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
                                    acknowledged=true;reconnecting=remoteRecovering;connected=!remoteRecovering;lastAck=SystemClock.elapsedRealtime()
                                    val ackGeneration=j.optInt("generation")
                                    if(attachedGeneration!=ackGeneration && SystemClock.elapsedRealtime()>=probeOnlyUntil)handler.post { attachCapture(ackGeneration) }
                                    val t0=j.optLong("t0",-1); val t1=j.optLong("t1",-1); val t2=j.optLong("t2",-1); val t3=receivedUs
                                    val rtt=(t3-t0)-(t2-t1)
                                    // Native has an independent 40ms probe path. ACKs are
                                    // a fallback, not a second vote for the same Wi-Fi burst.
                                    if(t0>0 && t1>0 && t2>=t1 && rtt>=0 &&
                                        (!current.isNativeUdp || now-lastAcceptedProbeMs>=1000)) {
                                        val baseline=bestClockRttUs
                                        if(rtt>=maxOf(35_000L,if(baseline==Long.MAX_VALUE)35_000L else baseline*3)) {
                                            highRttCount++
                                            if(highRttCount>=3) {
                                                networkPressure.set(true)
                                                if(rtt>=100_000L)severeNetworkPressure.set(true)
                                            }
                                        } else highRttCount=0
                                    }
                                    if(t0>0 && t1>0 && t2>=t1 && rtt in 0..250_000L) {
                                        clockRttUs=rtt
                                        if(rtt<bestClockRttUs) {
                                            bestClockRttUs=rtt;clockOffsetUs=((t1-t0)+(t2-t3))/2
                                        }
                                    }
                                }
                                if(j.optString("type")=="idr" && j.optInt("wire")==Wire.VERSION) {
                                    if(j.optBoolean("requestIdr",true)) { idrRx.incrementAndGet();requestSync.set(true) }
                                    if(j.optBoolean("networkLoss")) { confirmedLoss.set(true);fecPressure.set(true);link.loss(now) }
                                    if(j.optBoolean("fecPressure")) fecPressure.set(true)
                                    // Separate receiver decode pressure from network rate signals.
                                    if(j.optBoolean("overload"))receiverPressure.incrementAndGet()
                                }
                            }
                            if(j.optString("type")=="telemetry" && j.optInt("wire")==Wire.VERSION) sessionReport?.accept(j)
                        }
                    } catch(_:SocketTimeoutException) {} catch(e:java.io.IOException) { if(s.isClosed)break;Thread.sleep(50) }
                }
            } catch(e:Exception) { if(active.get()) handler.post { fail(e) } }
        }
    }
    private fun restartAudio() {
        audioToken++; audioThread?.join(150)
        if(!audioEnabled || !active.get()) return
        val token=audioToken
        val p=projection ?: return
        audioThread=thread(name="audio-capture") {
            var record:AudioRecord?=null
            try {
                val capture=AudioPlaybackCaptureConfiguration.Builder(p).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_MEDIA).build()
                val format=AudioFormat.Builder().setSampleRate(48000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
                val min=AudioRecord.getMinBufferSize(48000,AudioFormat.CHANNEL_IN_STEREO,AudioFormat.ENCODING_PCM_16BIT)
                record=AudioRecord.Builder().setAudioPlaybackCaptureConfig(capture).setAudioFormat(format).setBufferSizeInBytes(max(3840,min)).build()
                record.startRecording()
                val pcm=ByteArray(960)
                val bytes=ByteArray(16+pcm.size)
                val header=ByteBuffer.wrap(bytes)
                val packet=DatagramPacket(bytes,0,requireNotNull(host),Wire.AUDIO)
                while(active.get() && token==audioToken) {
                    val n=record.read(pcm,0,pcm.size,AudioRecord.READ_BLOCKING)
                    if(n<=0) continue
                    if(active.get() && token==audioToken && audioEnabled && acknowledged && SystemClock.elapsedRealtime()>=probeOnlyUntil && n%4==0) {
                        header.clear();header.putInt(Wire.MAGIC).putInt(audioId.incrementAndGet()).putLong(SystemClock.elapsedRealtimeNanos()).put(pcm,0,n)
                        packet.length=16+n
                        runCatching { audioSocket?.send(packet) }
                    }
                }
            } catch(e:Exception) { android.util.Log.w("UDP-RDP","Audio capture unavailable",e) }
            finally { runCatching { record?.stop() }; runCatching { record?.release() } }
        }
    }
    override fun onConfigurationChanged(c:android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        if(Build.VERSION.SDK_INT<34 && active.get()) {
            val m=resources.displayMetrics
            if(m.widthPixels!=wantedW || m.heightPixels!=wantedH) scheduleConfiguration(m.widthPixels,m.heightPixels)
        }
    }
    override fun onDestroy() {
        active.set(false); running=false; connected=false; reconnecting=false; targetAddress=null; encoderToken++; audioToken++
        runCatching { wifiLock?.release() };wifiLock=null
        runCatching { val s=control; val h=host; if(s!=null) { val id=session;thread(name="stop-notify") { try { if(h!=null) { val msg=Wire.control("stop",id);repeat(3){runCatching { Wire.send(s,h,Wire.CONTROL,msg) };if(it<2)Thread.sleep(40) } } } finally { s.close() } } } }
        video?.close(); audioSocket?.close()
        runCatching { display?.release() }; runCatching { encodeThread?.join(500) }; runCatching { encoder?.stop() }; runCatching { encoder?.release() }; surface?.release()
        encoderOutput?.close();encoderOutput=null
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
        stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy()
    }
}
