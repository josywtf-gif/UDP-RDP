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
    private enum class UsbVideoRecovery { CONNECTED, NEEDS_REQUEST, REQUESTED }
    companion object {
        const val START="com.udprdp.START"; const val STOP="com.udprdp.STOP"; const val AUDIO="com.udprdp.AUDIO"; const val LOOPBACK_LOSS="com.udprdp.LOOPBACK_LOSS"
        @Volatile var running=false; private set
        @Volatile var cleaningUp=false; private set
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
    // Lifecycle owner only: remember a rejected experimental GOP for this session.
    private var onDemandGopRejected=false
    @Volatile private var activeNativeTx:NativeVideo?=null
    @Volatile private var lastEncoderOutputMs=0L
    @Volatile private var firstSourceOutputGeneration=0
    @Volatile private var codecCallStartedMs=0L
    @Volatile private var codecCallName="idle"
    private inline fun <T> codecCall(name:String,action:()->T):T {
        codecCallName=name;codecCallStartedMs=SystemClock.elapsedRealtime()
        return try { action() } finally {codecCallStartedMs=0L;codecCallName="idle"}
    }
    @Volatile private var usbSession=false
    @Volatile private var loopbackSession=false
    @Volatile private var loopbackReceiver:LoopbackReceiver?=null
    private val loopbackSequence=AtomicLong()
    private var loopbackStartedAt=0L
    private var usbLease=0L
    private var usbConnectionId:String?=null
    @Volatile private var lanRoute:LocalRoute?=null
    private fun mediaRoute()=lanRoute
    private var routeCheckedAt=0L
    private val sourceWatch=object:Runnable {
        override fun run() {
            if(!active.get())return
            if(usbSession && (usbConnectionId==null || UsbSenderBridge.connectionId()!=usbConnectionId)) { fail(IllegalStateException("ADB USB отключён"));return }
            val now=SystemClock.elapsedRealtime()
            if(loopbackSession)loopbackReceiver?.let { local ->
                val current=local.spec
                if(spec?.generation==current.generation){
                    val player=local.playback
                    player.actualBitrate=actualBitrate;player.sourceDrops=sourceDrops.get()
                    val state=local.poll(now,sourceProgress.get(),sourceBlockedSince.get()>0L)
                    if(state.expired){fail(IllegalStateException("Loopback: изображение не восстановилось за 15 секунд"));return}
                    if(player.ready && !acknowledged)handler.post {
                        if(active.get() && loopbackReceiver===local && spec?.generation==current.generation && player.ready && !acknowledged) {
                            acknowledgedGeneration=current.generation
                            startupStatus=""
                            attachCapture(current.generation)
                        }
                    }
                    connected=player.ready && player.lastFrameReleasedMs>0L && !state.recovering
                    reconnecting=state.videoStalled
                }
            }
            if(now-routeCheckedAt>=1000L) {
                routeCheckedAt=now
                val route=mediaRoute()
                if(route!=null && !route.valid(host ?: targetAddress?.let { InetAddress.getByName(it) })) {
                    fail(IllegalStateException("Сетевой интерфейс потерян или конфликт маршрутов"));return
                }
            }
            val call=codecCallStartedMs
            val lifecycleCall=when(codecCallName) {"configure","createInputSurface","start","stop","release" -> true;else -> false}
            if(call>0 && now-call>=(if(lifecycleCall)5000L else 2500L)) {
                sourceBlockedSince.compareAndSet(0,call)
                sessionReport?.noteEncoder("Codec call stuck operation=$codecCallName ms=${now-call}; lastOutputMs=$lastEncoderOutputMs",generation)
                fail(IllegalStateException("Аппаратный кодер не отвечает"));return
            }
            main.postDelayed(this,250)
        }
    }
    private val sourceBlockedSince=AtomicLong()
    private val sourceProgress=AtomicLong()
    private val waitingKeyDrops=AtomicInteger()
    private val queueDrops=AtomicInteger()
    private val callbackDrainWindow=SourceAgeWindow()
    private val preCallbackAgeWindow=SourceAgeWindow()
    private var cpuLock:PowerManager.WakeLock?=null
    // Main-thread only; no work on the encoder or network threads.
    private var displayPower:DisplayPowerController?=null
    @Volatile private var fitProfile:DisplayFitProfile?=null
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
    @Volatile private var remoteAudioOpus=false
    @Volatile private var remoteAudioNegotiated=false
    @Volatile private var lastAck=0L
    private val requestSync=AtomicBoolean(false)
    private val confirmedLossSync=AtomicBoolean(false)
    private val remoteIdrRequests=RemoteIdrRequests()
    private data class RemoteLtrRequest(val generation:Int,val decoderEpoch:Long,val anchor:Long,val receivedMs:Long)
    private val remoteLtrRequest=java.util.concurrent.atomic.AtomicReference<RemoteLtrRequest?>(null)
    private data class RemoteLtrTest(val generation:Int,val sequence:Long)
    private val remoteLtrTest=java.util.concurrent.atomic.AtomicReference<RemoteLtrTest?>(null)
    private val ltrTestSequence=AtomicLong()
    private var peerLtr=false
    private val sentPayloadBytes=AtomicLong()
    @Volatile private var actualBitrate=0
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
    @Volatile private var controlStarted=false
    @Volatile private var attachedGeneration=0
    @Volatile private var attachedAtMs=0L
    private var startupRetried=false
    private var sourceRecoveryCount=0
    private var lastSourceRecoveryMs=0L
    private var virtualWidth=0
    private var virtualHeight=0
    private var virtualDpi=0
    @Volatile private var captureVisible=true
    private var sourceRecoveryNoticeMs=0L
    @Volatile private var smoothPackets=false
    @Volatile private var videoCongested=false
    @Volatile private var remoteDecoderEpoch=0L
    private val localVideoPressure=AtomicInteger()
    private data class EncoderChoice(val info:MediaCodecInfo,val mode:VideoMode)
    private var selectedEncoder:EncoderChoice?=null
    private data class Negotiated(val choices:List<EncoderChoice>,val detail:String,val ltr:Boolean=false)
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
        val fps=StreamQualityPreset.normalizeFps(locked?.mode?.fps ?: i.getIntExtra("fps",60))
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
    private fun connectionKind()=if(usbSession)"usb" else "lan"
    private fun negotiate(w:Int,h:Int):Negotiated {
        val available=offers(w,h)
        check(available.isNotEmpty()) { "Источник: ни один аппаратный AVC/HEVC кодер не поддерживает ${w}×${h} с выбранными FPS и битрейтом, включая совместимые размеры. Попробуйте меньший FPS." }
        if(loopbackSession) {
            val decoders=CodecNegotiation.hardware(false)
            val choices=available.filter { choice -> decoders.any { CodecNegotiation.supports(it,choice.mode) } }
            check(choices.isNotEmpty()) { "Loopback: нет совместимой пары аппаратных кодеков" }
            return Negotiated(choices,"loopback; local hardware encoder/decoder capability match")
        }
        val target=requireNotNull(host)
        val nonce=UUID.randomUUID().toString()
        val modes=org.json.JSONArray()
        available.forEach { modes.put(it.mode.json()) }
        val query=Wire.control("capabilities",session,org.json.JSONObject().put("wire",Wire.VERSION)
            .put("capSchema",CodecNegotiation.SCHEMA).put("nonce",nonce).put("connection",connectionKind()).put("modes",modes).put("ltr",1))
        // Initial LAN capability exchange is the readiness check and uses the START endpoint.
        // During rotation the control worker already owns receive(), so use a
        // temporary socket for renegotiation. USB retains its existing path.
        val shared=if(!usbSession && !controlStarted) requireNotNull(control) else null
        val socket=shared ?: Wire.socket(route=mediaRoute(),peer=target)
        try {
            if(!usbSession)sessionReport?.noteEncoder("Capabilities socket: ${socket.localSocketAddress}; interface=${mediaRoute()?.interfaceName}; shared=${shared!=null}",generation)
            socket.soTimeout=120
            val buffer=ByteArray(4096)
            val deadline=SystemClock.elapsedRealtime()+(if(usbSession)6000L else 4500L)
            var lastSend=0L
            var requests=0;var received=0;var wrongEndpoint=0;var rejected=0;var sendErrors=0;var busyReplies=0
            var receiveErrors=0;var lastReply="none"
            while(active.get() && SystemClock.elapsedRealtime()<deadline) {
                val now=SystemClock.elapsedRealtime()
                if(now-lastSend>=250) { requests++;runCatching { Wire.send(socket,target,Wire.CONTROL,query) }.onFailure { sendErrors++;android.util.Log.w("UDP-RDP","Capabilities request failed",it) };lastSend=now }
                val packet=DatagramPacket(buffer,buffer.size)
                try { socket.receive(packet) } catch(_:SocketTimeoutException) { continue } catch(e:java.io.IOException) { receiveErrors++;if(socket.isClosed)break;continue }
                received++
                if(!usbSession)lastReply="${packet.address}:${packet.port}; bytes=${packet.length}"
                if(packet.address!=target || packet.port!=Wire.CONTROL){wrongEndpoint++;continue}
                val reply=Wire.parse(buffer,packet.length)
                if(reply==null){rejected++;continue}
                if(!usbSession)lastReply+="; type=${reply.optString("type").take(32)}; status=${reply.optString("status").take(32)}; wire=${reply.optInt("wire",-1)}; schema=${reply.optInt("capSchema",-1)}; sessionMatch=${reply.optString("session")==session}; nonceMatch=${reply.optString("nonce")==nonce}"
                if(reply.optString("session")!=session || reply.optString("type")!="capabilitiesAck" ||
                    reply.optString("nonce")!=nonce){rejected++;continue}
                if(reply.optString("connection",connectionKind())!=connectionKind()){wrongEndpoint++;continue}
                when(reply.optString("status")) {
                    "busy"->{busyReplies++;continue}
                    "incompatible"->error("Версии UDP-RDP несовместимы. Обновите оба приложения.")
                    "wrongRoute"->error("Приёмник отклонил запрос: неверный способ подключения")
                }
                if(reply.optInt("wire")!=Wire.VERSION || reply.optInt("capSchema")!=CodecNegotiation.SCHEMA){rejected++;continue}
                val accepted=reply.optJSONArray("accepted") ?: continue
                if(!usbSession)sessionReport?.noteEncoder("Wireless capabilities ACK: match="+reply.optString("match","exact")+"; accepted="+accepted.length()+"; offered="+available.size,generation)
                val indices=(0 until accepted.length()).map { accepted.optInt(it,-1) }.filter { it in available.indices }.toSet()
                val acceptedIndices=available.indices.filter { it in indices }
                // Prefer the requested resolution/codec. All alternatives retain
                // the selected FPS and bitrate ceiling, with no mid-session mode change.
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
                val match=if(usbSession)"" else "; match="+reply.optString("match","exact")
                return Negotiated(choices,"confirmed; offered=${available.size}; accepted=${indices.size}; selected=$choice; requestedCodec=${options?.getStringExtra("codec")}"+match,reply.optInt("ltr",0)==1)
            }
            sessionReport?.noteEncoder("Capabilities timeout: target=$target:${Wire.CONTROL}; requests=$requests; received=$received; wrongEndpoint=$wrongEndpoint; rejected=$rejected; sendErrors=$sendErrors; busy=$busyReplies; connection=${connectionKind()}; bytes=${query.size}; receiveErrors=$receiveErrors; lastReply=$lastReply",generation)
            if(busyReplies>0)error("Телевизор занят предыдущей трансляцией. Завершите её и повторите подключение.")
        } finally {
            if(shared==null)socket.close()
            else if(!socket.isClosed)socket.soTimeout=10
        }
        error(if(usbSession)"ТВ не ответил на запрос видеорежимов. Проверьте подключение и одинаковую версию UDP-RDP на обоих устройствах." else "Wi-Fi: нет подтверждения подключения и видеорежимов. Проверьте сеть и обновите оба приложения.")
    }
    private var pendingResize:Runnable?=null
    private fun debounceResize(w:Int,h:Int) {
        // Fitted sessions use a fixed landscape canvas. Android rotates and
        // fit-centers the captured content within it without resizing the encoder.
        if(fitProfile!=null || w<=0||h<=0)return
        pendingResize?.let { handler.removeCallbacks(it) }
        val task=Runnable { pendingResize=null; if(active.get() && (wantedW!=w || wantedH!=h))scheduleConfiguration(w,h) }
        // Ignore transient orientation changes while a game opens.
        pendingResize=task;handler.postDelayed(task,450)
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
                Pair(negotiated,bitrate)
            }
            handler.post {
                if(!active.get()||serial!=configurationSerial)return@post
                configurationInFlight=false
                // The orientation can change while capability queries are in flight.
                // Ignore both stale successes and stale failures before locking a mode.
                if(wantedW!=w || wantedH!=h) {
                    scheduleConfiguration(wantedW,wantedH);return@post
                }
                result.onSuccess { (negotiated,bitrate) ->
                    val choices=negotiated.choices
                    val detail=negotiated.detail
                    peerLtr=negotiated.ltr
                    val first=choices.first()
                    val previous=lockedProfile
                    if(previous?.mode==first.mode && selectedEncoder?.info?.name==first.info.name && encoder!=null && spec!=null && virtualDpi==(fitProfile?.density ?: resources.displayMetrics.densityDpi)) {
                        sourceW=w;sourceH=h
                        sessionReport?.noteEncoder("Resize retained existing encoder: source=${w}x${h}; mode=${first.mode}",generation)
                        return@onSuccess
                    }
                    startupStatus="Подготовка видео…"
                    runCatching {
                        var started:EncoderChoice?=null
                        var failure:EncoderStartupFailure?=null
                        // Only startup/configure failures can try another agreed mode.
                        // Preserve resolution/FPS and the selected bitrate ceiling.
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
                        if(!loopbackSession) {
                        if(!controlStarted && active.get()) { controlStarted=true;startControl();restartAudio() }
                        }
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
            LOOPBACK_LOSS -> if(active.get())handler.post {
                val current=spec
                if(!loopbackSession){
                    if(active.get() && current?.ltr==true && acknowledged){
                        remoteLtrTest.set(RemoteLtrTest(current.generation,ltrTestSequence.incrementAndGet()))
                        sessionReport?.noteEncoder("Remote single P AU loss requested",current.generation)
                    }
                    return@post
                }
                val local=loopbackReceiver
                if(active.get() && local!=null && spec?.generation==local.spec.generation) {
                    val armed=local.playback.requestLoopbackLoss { id ->
                        sessionReport?.noteEncoder("Loopback forced P AU loss: id=$id; after FEC; reference recovery test",local.spec.generation)
                    }
                    if(armed)sessionReport?.noteEncoder("Loopback single P AU loss armed",local.spec.generation)
                    main.post { android.widget.Toast.makeText(this,if(armed)"Будет пропущен один P-кадр" else "Loopback: дождитесь изображения или предыдущего теста",android.widget.Toast.LENGTH_SHORT).show() }
                }
            }
            AUDIO -> if(active.get() && !loopbackSession) handler.post {
                if(!active.get())return@post
                val enabled=i.getBooleanExtra("audio",false) &&
                    checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED
                if(audioEnabled!=enabled) {
                    audioEnabled=enabled;audioRetryAttempt.set(0)
                    spec=spec?.copy(audio=enabled)
                    sessionReport?.noteAudioEnabled(enabled)
                    sessionReport?.noteEncoder("Audio transmission enabled=$enabled",spec?.generation ?: generation)
                    restartAudio()
                }
            }
            START -> if(!active.get()) {
                if(cleaningUp || running){stopSelf();return START_NOT_STICKY}
                loopbackSession=i.getBooleanExtra("loopback",false)
                if(loopbackSession && (i.getBooleanExtra("adbUsb",false) || i.getStringExtra("ip")!=LoopbackEndpoint.HOST || i.getStringExtra("transport")!="native")){
                    stopSelf();return START_NOT_STICKY
                }
                foreground()
                active.set(true)
                usbSession=i.getBooleanExtra("adbUsb",false)
                if(usbSession) {
                    val connection=i.getStringExtra("usbConnectionId")
                    if(connection!=null)usbLease=UsbSenderBridge.stream(true,connection)
                    if(connection==null || UsbSenderBridge.connectionId()!=connection || i.getStringExtra("ip")!=UsbTunnel.HOST) { endReason="ADB USB недоступен";stopSelf();return START_NOT_STICKY }
                    usbConnectionId=connection
                }
                main.removeCallbacks(sourceWatch);main.post(sourceWatch)
                runCatching { cpuLock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"UDP-RDP:active-stream").apply { setReferenceCounted(false); acquire() } }
                targetAddress=i.getStringExtra("ip")
                running=true
                if(loopbackSession) {
                    host=InetAddress.getByName(LoopbackEndpoint.HOST)
                    session=UUID.randomUUID().toString()
                    loopbackStartedAt=SystemClock.elapsedRealtime()
                    prepareDisplay(i)
                } else if(usbSession)prepareDisplay(i) else {
                    startupStatus="Проверка сетевого подключения…"
                    handler.post {
                        if(!active.get())return@post
                        try {
                            sessionReport=if(i.getBooleanExtra("saveReport",true))runCatching { SessionReport.open(this,i) }.getOrNull() else null
                            host=InetAddress.getByName(i.getStringExtra("ip"))
                            lanRoute=LanRoute.find(this,host)
                                ?: error("Wi-Fi: не найден локальный маршрут к телевизору")
                            val route=requireNotNull(mediaRoute())
                            sessionReport?.noteEncoder("LAN route: "+route.interfaceName+"; local="+route.local+"; target="+host+"; pinned="+route.pinned,0)
                            session=UUID.randomUUID().toString()
                            val socket=Wire.socket(route=route,peer=host)
                            control=socket
                            sessionReport?.noteEncoder("LAN control endpoint: ${socket.localSocketAddress}; session=$session; readiness=capabilities",0)
                            main.post { if(active.get())prepareDisplay(i) }
                        } catch(e:Exception) {
                            sessionReport?.noteEncoder("LAN route/control setup failed: "+e.message,0)
                            fail(e)
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }
    private fun prepareDisplay(i:Intent) {
                val short=if(i.getBooleanExtra("fitDisplayResolution",false))i.getIntExtra("shortEdge",1080) else 0
                if(short==0) {
                    startupStatus="Проверка возможностей устройств…"
                    startCapture(i);return
                }
                startupStatus="Настройка дисплея…"
                val controller=DisplayPowerController(this) { message -> if(active.get())fail(IllegalStateException(message)) }
                displayPower=controller
                controller.prepare(short) { profile ->
                    if(active.get() && displayPower===controller) {
                        fitProfile=profile
                        startupStatus="Проверка возможностей устройств…"
                        startCapture(i)
                    }
                }
    }
    private fun startCapture(i:Intent) {
                handler.post {
                if(!active.get())return@post
                try {
                    options=i
                    onDemandGopRejected=false
                    receiverOptions=ReceiverOptions(i.getBooleanExtra("tvLow",true),i.getBooleanExtra("tvSurface",true),
                        i.getBooleanExtra("tvBalanced",false),i.getBooleanExtra("tvWifiHigh",false),
                        i.getBooleanExtra("tvMute",false),i.getBooleanExtra("tvOverlay",true),
                        FramePacer.normalizeWaitMs(i.getIntExtra("tvPacerWaitMs",FramePacer.AUTO_WAIT_MS)),
                        ManualTuning.switchMode(i.getIntExtra("tvPhaseMode",0)),ManualTuning.audioTarget(i.getIntExtra("audioTargetMs",0)))
                    if(usbSession)session=UUID.randomUUID().toString()
                    remoteAudioFec=false;remoteAudioOpus=false;remoteAudioNegotiated=false
                    endReason="Остановка на смартфоне / завершение сервиса"
                    if(sessionReport==null)sessionReport=if(i.getBooleanExtra("saveReport",true)) runCatching { SessionReport.open(this,i) }.onFailure {
                        android.util.Log.e("UDP-RDP","Could not create session report",it)
                        main.post { if(!destroyed.get())android.widget.Toast.makeText(this,"Не удалось создать отчёт в Download",android.widget.Toast.LENGTH_LONG).show() }
                    }.getOrNull() else null
                    sessionReport?.noteEncoder("Display geometry fit=${fitProfile!=null}; requestedFps=${i.getIntExtra("fps",60)}; actualRefreshHz=${runCatching { getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate }.getOrNull()}; physicalModeHz=${runCatching { getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)?.mode?.refreshRate }.getOrNull()}",0)
                    if(loopbackSession)sessionReport?.noteEncoder("Connection: LOOPBACK / RTP RS-FEC / local control callbacks / video only; no panel or network RTT; combined device load",0)
                    else if(usbSession)sessionReport?.noteEncoder("Connection: ADB USB / TCP video / Opus without FEC",0)
                    else runCatching { wifiLock=getSystemService(android.net.wifi.WifiManager::class.java).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY,"UDP-RDP:stream").apply { setReferenceCounted(false); acquire() } }
                    val permission=if(Build.VERSION.SDK_INT>=33) i.getParcelableExtra("permission",Intent::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra<Intent>("permission")
                    projection=getSystemService(MediaProjectionManager::class.java).getMediaProjection(i.getIntExtra("result",Activity.RESULT_OK),requireNotNull(permission))
                    projection!!.registerCallback(callback,handler)
                    audioEnabled=!loopbackSession && i.getBooleanExtra("audio",false)
                    val metrics=resources.displayMetrics
                    val bounds=if(Build.VERSION.SDK_INT>=30) getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds else android.graphics.Rect(0,0,metrics.widthPixels,metrics.heightPixels)
                    if(usbSession)host=InetAddress.getByName(i.getStringExtra("ip"))
                    if(!usbSession && !loopbackSession) {
                        check(host!=null && mediaRoute()?.valid(host)==true) { "Проверенный сетевой маршрут потерян; подключитесь повторно" }
                        sessionReport?.noteEncoder("LAN interface=${lanRoute?.interfaceName}; local=${lanRoute?.local}; target=$host",generation)
                    }
                    if(usbSession)control=Wire.socket(route=mediaRoute(),peer=host).apply { soTimeout=10 }
                    else if(!loopbackSession)check(control?.isClosed==false && session.isNotBlank()) { "Управляющий канал Wi-Fi не подготовлен" }
                    if(i.getStringExtra("transport")=="legacy") video=Wire.socket(route=mediaRoute(),peer=host).apply { sendBufferSize=512*1024 }
                    if(active.get()) {
                        networkReady=true
                        val fitted=fitProfile
                        if(fitted!=null) {
                            // Lock the preset canvas once. Do not force physical rotation.
                            sessionReport?.noteEncoder("DisplayFit: fixed canvas ${fitted.width}x${fitted.height}; dpi=${fitted.density}",generation)
                            scheduleConfiguration(fitted.width,fitted.height)
                        } else {
                            scheduleConfiguration(if(wantedW>0)wantedW else bounds.width(),if(wantedH>0)wantedH else bounds.height())
                        }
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
    private fun streamNotification():Notification {
        val stop=PendingIntent.getService(this,1,Intent(this,StreamService::class.java).setAction(STOP),PendingIntent.FLAG_IMMUTABLE)
        val open=PendingIntent.getActivity(this,2,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder=Notification.Builder(this,"stream_active_v2").setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("UDP-RDP · Активная трансляция")
            .setContentText(if(loopbackSession)"Локальная проверка видео работает в фоне" else "Передача экрана по Wi-Fi работает в фоне").setContentIntent(open).setOngoing(true)
            .setOnlyAlertOnce(true).setShowWhen(true).setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null,"Остановить трансляцию",stop).build())
        if(loopbackSession || spec?.ltr==true) {
            val loss=PendingIntent.getService(this,3,Intent(this,StreamService::class.java).setAction(LOOPBACK_LOSS),PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(Notification.Action.Builder(null,"Пропустить P-кадр",loss).build())
        }
        if(Build.VERSION.SDK_INT>=31)builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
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
        attachedGeneration=0;attachedAtMs=0L;usbVideoWaitSince=0L
        spec=null;encoderToken++; acknowledgedGeneration=0;remoteAudioReady=false; connected=false; requestSync.set(false); confirmedLossSync.set(false); clockOffsetUs=null; clockRttUs=Long.MAX_VALUE; bestClockRttUs=Long.MAX_VALUE; ageWindow.snapshot()
        display?.surface=null
        activeNativeTx?.cancel()
        val previousLoopback=loopbackReceiver
        previousLoopback?.close()
        encodeThread?.join(2000)
        check(previousLoopback?.awaitClosed(2000)!=false) { "Предыдущий локальный декодер не завершился безопасно" }
        loopbackReceiver=null
        check(encodeThread?.isAlive!=true && !networkStopFailed.get()) { "Предыдущий видеопоток не завершился безопасно" }
        encodeThread=null;codecCallStartedMs=0L;lastEncoderOutputMs=0L;callbackDrainWindow.snapshot();preCallbackAgeWindow.snapshot()
        sentPayloadBytes.set(0)
        if(!active.get())return
        runCatching { codecCall("stop"){encoder?.stop()} }; runCatching { codecCall("release"){encoder?.release()} }; surface?.release()
        encoderOutput?.close();encoderOutput=null
        encoder=null; surface=null
        val targetBitrate=requireNotNull(lockedProfile).bitrate
        require(targetBitrate in vc.bitrateRange.lower..vc.bitrateRange.upper) { "Выбранный битрейт не поддерживается кодером" }
        val initialBitrate=targetBitrate
        smoothPackets=false;videoCongested=false;remoteDecoderEpoch=0L;localVideoPressure.set(0)
        actualBitrate=initialBitrate;sourceDrops.set(0);fecLevel=3;fecPressure.set(false)
        lockedSummary=width.toString()+"×"+height+" · "+fps+" FPS · "+
            String.format(java.util.Locale.US,"%.1f",initialBitrate/1_000_000.0)+" Мбит/с · "+if(mime=="video/hevc")"HEVC" else "AVC"
        sessionReport?.noteEncoder("Preset bitrate=$targetBitrate; fixed target=$initialBitrate",generation+1)
        // Give the hardware a modest operating-rate hint without increasing capture
        // FPS. Optional hints fall back to the negotiated rate on rejection.
        val wantsHeadroom=i.getBooleanExtra("encoder_headroom",false)
        val nativeLow=i.getStringExtra("transport") in listOf("native","native_smooth") &&
            i.getBooleanExtra("low",true) && i.getBooleanExtra("realtime",true)
        val preferredRate=ManualTuning.preferredOperatingRate(fps,wantsHeadroom,nativeLow || (usbSession && i.getBooleanExtra("low",true)))
        val manualCap=ManualTuning.rate(i.getIntExtra("encoderCap",0),fps)
        val manualRate=ManualTuning.rate(i.getIntExtra("encoderRate",0),fps).takeIf { it==fps || (it>fps &&
            runCatching { vc.areSizeAndRateSupported(width,height,it.toDouble()) }.getOrDefault(false)) } ?: 0
        val requestedOperatingRate=if(manualRate!=0)manualRate else if(preferredRate>fps &&
            runCatching { vc.areSizeAndRateSupported(width,height,preferredRate.toDouble()) }.getOrDefault(false)) preferredRate else fps
        var configuredOperatingRate=requestedOperatingRate
        // One startup candidate; all recovery configurations use the proven baseline.
        var trySourceRate=reason=="negotiated_fixed" && !wantsHeadroom && manualRate==0
        val sourceRefreshHz=runCatching { getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate }.getOrNull()
        var requestedEncoderCap=choice.mode.encoderMaxFps
        val requestedKeyInterval=i.getFloatExtra("key",10f)
        var configuredKeyInterval=EncoderFallbackPolicy.keyInterval(requestedKeyInterval,onDemandGopRejected)
        val format=MediaFormat.createVideoFormat(mime,width,height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE,initialBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE,fps); setInteger(MediaFormat.KEY_OPERATING_RATE,requestedOperatingRate)
            // Start with the existing throttle; configureAttempt selects the measured
            // source policy only when the actual codec supports the vendor hint.
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER,choice.mode.encoderMaxFps)
            // Native streaming does not need synthetic repeats of a static screen.
            // Avoid feeding potentially old timestamps back through the source age guard.
            if(i.getStringExtra("transport")=="legacy")
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER,100_000L)
            setFloat(MediaFormat.KEY_I_FRAME_INTERVAL,configuredKeyInterval)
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
        val qpMin=FixedFpsPolicy.forFps(fps)?.codec?.qpMin ?: 24
        if(qpRequested) format.setInteger(MediaFormat.KEY_VIDEO_QP_I_MIN,qpMin)
        var qpConfigured=qpRequested
        // Only use the Qualcomm encoder extension if the actual codec advertises
        // it. No vendor library, per-frame calls or extra processing stages.
        val vendorLatencyKey="vendor.qti-ext-enc-low-latency.enable"
        val tryVendorLatency=Build.VERSION.SDK_INT>=31 && i.getBooleanExtra("low",true) &&
            (usbSession || i.getStringExtra("transport") in listOf("native","native_smooth")) &&
            (info.name.startsWith("c2.qti.") || info.name.startsWith("c2.qcom.") || info.name.startsWith("OMX.qcom.")) &&
            ManualTuning.switchMode(i.getIntExtra("vendorLatencyMode",0))!=ManualTuning.OFF
        var vendorLatencyConfigured=false
        var failedWithVendor=false
        var tryLtr=(loopbackSession || (peerLtr && fps==60 && minOf(width,height)==1080 &&
            i.getStringExtra("transport") in listOf("native","native_smooth","tcp"))) && mime=="video/avc" && Build.VERSION.SDK_INT>=31 &&
            i.getBooleanExtra("noB",true) && info.name.startsWith("c2.qti.")
        var ltrConfigured=false
        var failedWithLtr=false
        val preserveVendor=EncoderFallbackPolicy.preserveVendor(info.canonicalName,mime,minOf(width,height),fps,sourceRefreshHz)
        fun configureAttempt(async:Boolean,allowVendor:Boolean):MediaCodec {
            failedWithVendor=false;failedWithLtr=false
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
                val ltrHint=tryLtr && Build.VERSION.SDK_INT>=31 && runCatching {
                    listOf(LoopbackLtr.COUNT,LoopbackLtr.MARK,LoopbackLtr.USE,LoopbackLtr.RESPONSE).all { key ->
                        key in c.supportedVendorParameters && c.getParameterDescriptor(key)?.type==MediaFormat.TYPE_INTEGER
                    }
                }.getOrDefault(false)
                if(ltrHint){failedWithLtr=true;format.setInteger(LoopbackLtr.COUNT,1)}
                // Reuse the same key; reduced-format retry must never reintroduce it.
                if(format.containsKey(MediaFormat.KEY_MAX_FPS_TO_ENCODER)) {
                    requestedEncoderCap=choice.mode.encoderMaxFpsForSource(c.canonicalName,sourceRefreshHz,vendorHint,async)
                    if(manualCap!=0)requestedEncoderCap=manualCap.toFloat()
                    format.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER,requestedEncoderCap)
                }
                if(trySourceRate && format.containsKey(MediaFormat.KEY_OPERATING_RATE) &&
                    format.containsKey(MediaFormat.KEY_MAX_FPS_TO_ENCODER)) {
                    configuredOperatingRate=choice.mode.encoderOperatingRateForSource(c.canonicalName,sourceRefreshHz,vendorHint,async,configuredOperatingRate)
                    format.setInteger(MediaFormat.KEY_OPERATING_RATE,configuredOperatingRate)
                }
                if(async){callbacks=EncoderOutput();callbacks.install(c)}
                codecCall("configure"){c.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)}
                input=codecCall("createInputSurface"){c.createInputSurface()}
                codecCall("start"){c.start()}
                encoder=c;surface=input;encoderOutput=callbacks
                vendorLatencyConfigured=vendorHint
                ltrConfigured=ltrHint
                return c
            } catch(e:Exception) {
                runCatching { codecCall("release"){c.release()} }
                callbacks?.close();input?.release()
                failedWithVendor=vendorHint
                throw e
            } finally {
                if(vendorHint)format.removeKey(vendorLatencyKey)
                if(format.containsKey(LoopbackLtr.COUNT))format.removeKey(LoopbackLtr.COUNT)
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
                    if(configuredKeyInterval==-1f) {
                        onDemandGopRejected=true
                        configuredKeyInterval=EncoderFallbackPolicy.keyInterval(requestedKeyInterval,true)
                        format.setFloat(MediaFormat.KEY_I_FRAME_INTERVAL,configuredKeyInterval)
                        sessionReport?.noteEncoder("On-demand GOP configure failed; retry periodic IDR 10s: "+e.message,generation+1)
                        continue
                    }
                    if(failedWithLtr){
                        tryLtr=false
                        sessionReport?.noteEncoder("LTR configure rejected; retry same format with IDR: "+e.message,generation+1)
                        continue
                    }
                    sessionReport?.noteEncoder("Encoder configure rejected async=$async vendor=$vendor rate=$configuredOperatingRate: ${e.message}",generation+1)
                    if(trySourceRate && configuredOperatingRate<requestedOperatingRate) {
                        // Reject only the rate candidate before changing vendor/API/quality.
                        trySourceRate=false;configuredOperatingRate=requestedOperatingRate
                        format.setInteger(MediaFormat.KEY_OPERATING_RATE,configuredOperatingRate)
                        sessionReport?.noteEncoder("Source rate candidate rejected; restore operating-rate=$configuredOperatingRate",generation+1)
                        continue
                    }
                    trySourceRate=false
                    val step=EncoderFallbackPolicy.next(preserveVendor,vendor && failedWithVendor,configuredOperatingRate>fps || qpConfigured,async,reduced)
                    sessionReport?.noteEncoder("Encoder fallback: step=$step; preferVendor=$preserveVendor; failedWithVendor=$failedWithVendor",generation+1)
                    when(step) {
                        EncoderFallbackPolicy.Step.WITHOUT_VENDOR -> {vendor=false;vendorLatencyRejected=true}
                        EncoderFallbackPolicy.Step.REDUCE_RATE_QP -> {
                            configuredOperatingRate=fps
                            format.setInteger(MediaFormat.KEY_OPERATING_RATE,fps)
                            if(qpConfigured){format.removeKey(MediaFormat.KEY_VIDEO_QP_I_MIN);qpConfigured=false}
                        }
                        EncoderFallbackPolicy.Step.SYNC -> {async=false;asyncRejected=true}
                        EncoderFallbackPolicy.Step.REDUCE_FORMAT -> {
                            reduced=true;configuredOperatingRate=0
                            format.removeKey(MediaFormat.KEY_LOW_LATENCY);format.removeKey(MediaFormat.KEY_LATENCY)
                            format.removeKey(MediaFormat.KEY_OPERATING_RATE);format.removeKey(MediaFormat.KEY_PRIORITY)
                            format.removeKey(MediaFormat.KEY_MAX_FPS_TO_ENCODER)
                        }
                        EncoderFallbackPolicy.Step.FAIL -> throw e
                    }
                }
            }
            error("Трансляция остановлена")
        }
        val runningCodec=try { configure() } catch(e:Exception) { throw EncoderStartupFailure(e) }
        val callbacks=encoderOutput
        val dpi=fitProfile?.density ?: resources.displayMetrics.densityDpi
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
        spec=StreamSpec(mime,width,height,fps,audioEnabled,++generation,i.getStringExtra("transport") ?: "native",java.util.concurrent.ThreadLocalRandom.current().nextInt(),ltrConfigured && !loopbackSession)
        remoteLtrRequest.set(null);remoteLtrTest.set(null)
        main.post { if(active.get())getSystemService(NotificationManager::class.java).notify(1,streamNotification()) }
        spec?.let { stream ->
            val configuredMode=when(runCatching { format.getInteger(MediaFormat.KEY_BITRATE_MODE) }.getOrNull()) {
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR -> "CBR"
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR -> "VBR"
                else -> "RATE-AUTO"
            }
            sessionReport?.setStream(stream,fitProfile!=null,callbacks!=null,qpConfigured,vendorLatencyConfigured,configuredOperatingRate,configuredMode)
        }
        sessionReport?.noteEncoder("${runningCodec.name}; canonical=${runningCodec.canonicalName}; hardware=${runningCodec.codecInfo.isHardwareAccelerated}; softwareOnly=${runningCodec.codecInfo.isSoftwareOnly}; vendor=${runningCodec.codecInfo.isVendor}; async=${callbacks!=null}; qpBoundsRequested=$qpRequested; qpBoundsConfigured=$qpConfigured; qpMinConfigured=${if(qpConfigured)qpMin else 0}; manualCap=$manualCap; manualRate=$manualRate; reason=$reason; recreateMs=${(System.nanoTime()-reconfigureStart)/1_000_000}; operatingRateRequested=$requestedOperatingRate; operatingRateConfigured=$configuredOperatingRate; sourceRefreshHzAtConfigure=$sourceRefreshHz; maxFpsToEncoderRequested=$requestedEncoderCap; maxFpsToEncoderConfigured=${runCatching { format.getFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER) }.getOrNull()}; vendorLatencyRequested=$tryVendorLatency; vendorLatencyConfigured=$vendorLatencyConfigured; inputFormat=${runCatching { runningCodec.inputFormat }.getOrNull()}", generation)
        val token=encoderToken
        sessionReport?.noteEncoder("GOP: requestedInterval=$requestedKeyInterval; configuredInterval=$configuredKeyInterval; periodicFallback=$onDemandGopRejected",generation)
        sessionReport?.let { report ->
            val referenceKeys=if(Build.VERSION.SDK_INT>=31)runCatching {
                runningCodec.supportedVendorParameters.filter {
                    it.contains("ltr",true) || it.contains("reference",true) || it.contains("invalidate",true)
                }.sorted().joinToString(",") { key ->
                    key+":"+runCatching { runningCodec.getParameterDescriptor(key)?.type }.getOrNull()
                }
            }.getOrDefault("query failed") else "API<31"
            report.noteEncoder("ReferenceRecovery: "+(if(ltrConfigured)if(loopbackSession)"LTR-FIRST-LOCAL (IDR fallback, one slot)" else "LTR-FIRST-REMOTE-EXPERIMENTAL (IDR fallback, one slot)" else "IDR")+"; intraRefreshSupported="+
                info.getCapabilitiesForType(mime).isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_IntraRefresh)+
                "; vendor reference keys="+referenceKeys.ifEmpty{"none"},generation)
        }
        val currentGeneration=generation
        val localLtr=if(ltrConfigured && loopbackSession)LoopbackLtr { msg -> sessionReport?.noteEncoder(msg,currentGeneration) } else null
        if(loopbackSession)startLoopback(requireNotNull(spec),token,localLtr)
        encodeThread=thread(name="video-encode") { drain(runningCodec,token,callbacks,preserveVendor,vendorLatencyConfigured,localLtr,configuredKeyInterval==-1f) }
    }
    /** Direct local feedback, same decoder/recovery gate and native RTP media. */
    private fun startLoopback(current:StreamSpec,token:Int,ltr:LoopbackLtr?) {
        val target=requireNotNull(host)
        LoopbackEndpoint.requireLocal(target,mediaRoute()!=null,current.isNativeUdp)
        remoteDecoderEpoch=1L
        startupStatus="Запуск локального декодера…"
        var lastResources=0L
        val refresh:()->Float={
            getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate ?: 60f
        }
        val local=LoopbackReceiver(current,target,receiverOptions,main,refresh,ltr,
            requestKey={ loss,request,_,_,episode,confirmed ->
                if(active.get() && token==encoderToken && spec?.generation==current.generation) {
                    if(remoteIdrRequests.offer(current.generation,1L,episode,confirmed,request,loss)) {
                        if(request)idrRx.incrementAndGet()
                        if(confirmed)sessionReport?.noteEncoder("Loopback IDR confirmed at decoder output; recoveryId=$episode",current.generation)
                    }
                }
            },report={ _,interval,values ->
                if(active.get() && token==encoderToken && spec?.generation==current.generation) {
                    val now=SystemClock.elapsedRealtime()
                    val stats=takeSenderStats(current,interval)
                    sessionReport?.let { log ->
                        val merged=values.toMutableList()
                        for(index in 0 until 8)merged[19+index]=stats.optDouble(index)
                        val row=org.json.JSONArray().put(loopbackSequence.incrementAndGet())
                            .put((now-loopbackStartedAt).coerceAtLeast(0L)).put(interval).put(current.generation)
                        // The normal report reserves four Wi-Fi and five receiver-only resource columns.
                        // Both are unavailable locally; the regular sender resource report is combined load.
                        (merged.take(54)+List<Double?>(4){null}+merged.drop(54).dropLast(24)+List<Double?>(5){null}+merged.takeLast(24)).forEach { value ->
                            row.put(if(value!=null && value.isFinite())kotlin.math.round(value*100.0)/100.0 else org.json.JSONObject.NULL)
                        }
                        val decoder=loopbackReceiver?.playback?.decoderInfo.orEmpty()
                        log.accept(org.json.JSONObject().put("tvInfo","LOOPBACK · local headless decoder").put("decoderInfo",decoder)
                            .put("telemetry",org.json.JSONArray().put(row)))
                        log.noteSender(current.generation,ageWindow.snapshot(),null,getSystemService(PowerManager::class.java)?.currentThermalStatus)
                        val payloadMbps=sentPayloadBytes.getAndSet(0)*8.0/(interval*1000.0)
                        log.noteNetwork(current.generation,"dtMs=$interval stats=$stats payloadMbps=$payloadMbps waitingKeyDrops=${waitingKeyDrops.getAndSet(0)} queueDrops=${queueDrops.getAndSet(0)} idrRx=${idrRx.getAndSet(0)} idrCodec=${idrCodec.getAndSet(0)} nativeTx=[$nativeTxStats]; loopbackImages=${loopbackReceiver?.consumed}; RTT=NOT_MEASURED")
                        if(now-lastResources>=5000L){log.noteResources(current.generation);lastResources=now}
                    }
                }
            },error={ e -> handler.post { if(active.get() && token==encoderToken)fail(e) } })
        loopbackReceiver=local
        sessionReport?.noteEncoder("Loopback sink: PRIVATE ImageReader; same clock; no physical panel; direct control; fixed FEC policy",current.generation)
        local.start()
    }
    // Do not feed the first picture into an encoder whose receiver is not ready yet.
    // Attach once per generation, on the projection owner thread.
    private var usbVideoWaitSince=0L
    private fun attachCapture(gen:Int) {
        if(!active.get() || spec?.generation!=gen || attachedGeneration==gen)return
        if(usbSession && !UsbSenderBridge.videoListenerReady()) {
            val now=SystemClock.elapsedRealtime()
            if(usbVideoWaitSince==0L)usbVideoWaitSince=now
            if(now-usbVideoWaitSince>5000L)fail(IllegalStateException("ADB USB: видеоканал не готов"))
            return
        }
        usbVideoWaitSince=0L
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
            !captureVisible || videoCongested || !health.needsRecovery()) return
        val now=SystemClock.elapsedRealtime()
        if(attachedAtMs<=0L || now-attachedAtMs<1500L) return
        if(sourceRecoveryCount>=4 || (lastSourceRecoveryMs>0L && now-lastSourceRecoveryMs<6_000L)) {
            if(sourceRecoveryNoticeMs==0L || now-sourceRecoveryNoticeMs>=10_000L) {
                sourceRecoveryNoticeMs=now
                sessionReport?.noteEncoder("SourceRecovery suppressed: budget/cooldown; attempts=$sourceRecoveryCount",gen)
            }
            return
        }
        sourceRecoveryCount++
        lastSourceRecoveryMs=now
        // First retry preserves the negotiated API; recurring stale output
        // is a reason to try the other hardware codec API, not lower quality.
        if(sourceRecoveryCount>=2)asyncRejected=true
        if(sourceRecoveryCount>=3)vendorLatencyRejected=true
        sessionReport?.noteEncoder("SourceRecovery attempt=$sourceRecoveryCount; old=${health.old}/${health.valid}; minAgeUs=${health.minAgeUs}; maxAgeUs=${health.maxAgeUs}; asyncNext=${!asyncRejected && options?.getBooleanExtra("asyncEncoder",true)==true}",gen)
        runCatching { reconfigure(sourceW,sourceH,"source_age_recovery") }.onFailure { fail(it) }
    }
    private data class OutgoingVideo(val payload:VideoBufferPool.Lease,val flags:Int,val queuedNs:Long,val ptsUs:Long,val encodeUs:Int,val epoch:Int,val recoveryAdmission:Boolean=false,val deltaWindowUntilNs:Long=0L):AutoCloseable {
        override fun close(){payload.close()}
    }
    private fun drain(codec:MediaCodec,token:Int,callbacks:EncoderOutput?,preserveVendor:Boolean,vendorLatencyConfigured:Boolean,ltr:LoopbackLtr?,onDemandGop:Boolean) {
        val info=MediaCodec.BufferInfo()
        val currentSpec=spec ?: return
        // Same AVC proof as RX; separate instance observes every encoded AU,
        // including the one a remote receiver did not get.
        val remoteTracker=if(currentSpec.ltr)LoopbackLtr{} else null
        val configCache=CodecConfigCache(currentSpec.codec)
        var config=ByteArray(0)
        val partial=PartialAccessUnit(VideoBufferPool.MAX_FRAME)
        var wasAck=false
        var seenDecoderEpoch=remoteDecoderEpoch
        var lastSync=0L
        var lastKeyOutput=Long.MIN_VALUE
        var needsKey=true
        var queuedKeyEpoch=-1
        var syncOutstanding=false
        val legacy=currentSpec.transport=="legacy"
        val budget=PipelineBudget(currentSpec.fps)
        val idrTiming=(FixedFpsPolicy.forFps(currentSpec.fps) ?: FixedFpsPolicy.FPS60).idr
        val reliableTcp=currentSpec.transport=="tcp"
        val usbTcp=reliableTcp && usbSession
        val guardEnabled=currentSpec.isNativeUdp || reliableTcp
        val sourceHealth=SourceHealthMonitor()
        var startupRecoveryCheckAt=0L
        var healthySourceWindows=0
        val reportEnabled=sessionReport!=null
        // One bounded FIFO; native TX already prepares the AU synchronously.
        // Do not schedule a speculative preparation worker on the capture device.
        val sendQueue=OrderedPreparationQueue<OutgoingVideo>(if(guardEnabled)budget.recoveryQueueCapacity else 3) { it.close() }
        val pool=VideoBufferPool()
        fun clearSendQueue():Int=sendQueue.clear()
        val sendEpoch=AtomicInteger()
        val pendingKey=java.util.concurrent.atomic.AtomicReference<OutgoingVideo?>(null)
        val lastKeySentMs=AtomicLong()
        val keyCatchUpUntilNs=AtomicLong()
        var deltaWindow=false // window kind, producer/reset under sendEpoch
        fun catchUp(nowNs:Long):Boolean=guardEnabled && nowNs<keyCatchUpUntilNs.get()
        fun queuedRecovery(unit:OutgoingVideo,nowNs:Long):Boolean =
            budget.queuedRecovery(currentSpec.isNativeUdp,unit.recoveryAdmission,catchUp(nowNs))
        fun resetQueue(expectedEpoch:Int?=null):Int=synchronized(sendEpoch) {
            if(expectedEpoch!=null && sendEpoch.get()!=expectedEpoch)return@synchronized -1
            sendEpoch.incrementAndGet();pendingKey.set(null);keyCatchUpUntilNs.set(0);deltaWindow=false;clearSendQueue()
        }
        val sendFailed=AtomicBoolean(false)
        // One recovery state replaces the previous reconnect boolean.
        // Only a failed native TCP connect/write arms the one-shot IDR exception.
        // A local queue drop alone never arms it.
        val usbRecovery=java.util.concurrent.atomic.AtomicReference(UsbVideoRecovery.CONNECTED)
        val sending=AtomicBoolean(true)
        val localDrops=AtomicInteger()
        val sendWorker=thread(name="video-network") {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT) }
            var logAt=SystemClock.elapsedRealtime()
            var frames=0; var keys=0; var maxKeyBytes=0; var maxSendMs=0L; var maxQueueMs=0L
            var native:NativeVideo?=null
            var workerEpoch=-1
            var workerNeedsKey=true
            // A queued IDR can heal the broken prefix without throwing away its successors.
            fun recoverSend(epoch:Int):Int=synchronized(sendEpoch) {
                if(sendEpoch.get()!=epoch)return@synchronized 0
                val discarded=sendQueue.discardBefore{it.epoch==epoch && it.flags and Wire.KEY!=0}
                workerNeedsKey=true
                if(sendQueue.peek()!=null)return@synchronized discarded
                val cleared=resetQueue(epoch).coerceAtLeast(0)
                sendFailed.set(true);requestSync.set(true)
                discarded+cleared
            }
            var nativeStatsAt=SystemClock.elapsedRealtime()
            try {
                if(!legacy) native=NativeVideo.open(requireNotNull(host),currentSpec,false,options?.getBooleanExtra("videoQos",false)==true,mediaRoute(),localLoopback=loopbackSession)
                activeNativeTx=native
                while(active.get() && token==encoderToken && sending.get()) {
                    val at=SystemClock.elapsedRealtime()
                    if(currentSpec.isNativeUdp && at-nativeStatsAt>=1000){
                        native?.takeStats(reportEnabled)?.let { s ->
                            if(token==encoderToken && s.size>=34 && (s[30]>=4L || s[29]>=2L))localVideoPressure.incrementAndGet()
                            if(token==encoderToken && s.size>=34) nativeTxStats="gen=${currentSpec.generation},dtMs=${at-nativeStatsAt},datagrams=${s[27]},calls=${s[28]},partial=${s[29]},blocked=${s[30]},maxGapUs=${s[31]},maxPaceUs=${s[32]},trafficClass=${s[33]},smoothFrames=${s.getOrElse(34){0L}},fastFrames=${s.getOrElse(35){0L}},pacingRateMbps=${s.getOrElse(36){0L}},batch=${s.getOrElse(37){0L}},normalDeltaFrames=${s.getOrElse(40){0L}},largeDeltaFrames=${s.getOrElse(41){0L}},normalDeltaMaxMbps=${s.getOrElse(42){0L}},largeDeltaMaxMbps=${s.getOrElse(43){0L}}" + if(reportEnabled) " outqBytes=${s.getOrElse(44){-1L}} txNice=${runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()} txCpuNs=${android.os.Debug.threadCpuTimeNanos()}" else ""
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
                    if(usbTcp && usbRecovery.get()!=UsbVideoRecovery.CONNECTED && !UsbSenderBridge.videoAcceptReady()) {
                        val discarded=1+recoverSend(unit.epoch)
                        sourceDrops.addAndGet(discarded);queueDrops.addAndGet(discarded)
                        if(reportEnabled)sessionReport?.noteEncoder("TcpQueueDrop: stage=usb_wait; key=$key; discarded=$discarded",currentSpec.generation)
                        continue
                    }
                    val recoveryBudget=queuedRecovery(unit,start)
                    if(start-unit.queuedNs>(if(reliableTcp)budget.tcpQueueAgeLimit(key,recoveryBudget) else budget.recoverySendAgeLimit(key,recoveryBudget)) && !legacy) {
                        val discarded=1+recoverSend(unit.epoch)
                        if(reliableTcp && reportEnabled)sessionReport?.noteEncoder("TcpQueueDrop: stage=worker; key=$key; bytes=${unit.payload.size}; ageUs=${(start-unit.queuedNs)/1000L}; discarded=$discarded",currentSpec.generation)
                        if(currentSpec.isNativeUdp && reportEnabled)sessionReport?.noteEncoder("UdpQueueDrop: stage=worker; key=$key; bytes=${unit.payload.size}; ageUs=${(start-unit.queuedNs)/1000L}; recoveryAdmission=$recoveryBudget; windowActive=${catchUp(start)}; discarded=$discarded",currentSpec.generation)
                        sourceDrops.addAndGet(discarded);queueDrops.addAndGet(discarded)
                        continue
                    }
                    maxQueueMs=maxOf(maxQueueMs,(start-unit.queuedNs)/1_000_000L)
                    val queueUs=((start-unit.queuedNs)/1000).toInt()
                    maxCounter(sendQueueMaxUs,queueUs)
                    if(key && guardEnabled) synchronized(sendEpoch) {
                        if(unit.epoch==sendEpoch.get()){
                            // This IDR covers requests already queued, not loss reported during its send.
                            requestSync.set(false);confirmedLossSync.set(false)
                        }
                    }
                    val wireFlags=if(key && workerNeedsKey) unit.flags or Wire.DISCONTINUITY else unit.flags
                    val id=frameId.incrementAndGet() // only attempted network frames consume sequence IDs
                    var remaining=0
                    val sent=try {
                        if(native!=null) {
                            remaining=if(reliableTcp)budget.tcpSendBudgetUs(key,recoveryBudget,start-unit.queuedNs) else if(guardEnabled)budget.nativeSendBudgetUs(key,recoveryBudget,start-unit.queuedNs,unit.payload.size) else 0
                            (!guardEnabled || remaining>0) && native.sendDirect(id,wireFlags,unit.ptsUs,unit.encodeUs,
                                unit.payload.buffer,unit.payload.size,actualBitrate,fecLevel,
                                budget.adaptiveSendSmoothing(videoCongested,smoothPackets,
                                    currentSpec.transport=="native" && key && (wireFlags and Wire.DISCONTINUITY!=0 ||
                                        remoteIdrRequests.hasUnconfirmedRequest(currentSpec.generation,remoteDecoderEpoch)),
                                    unit.payload.size,actualBitrate),remaining,
                                budget.deltaWakeDeadline(unit.deltaWindowUntilNs, start, start-unit.queuedNs))
                        }
                        else {
                            val bytes=ByteArray(unit.payload.size)
                            unit.payload.buffer.duplicate().apply { position(0);limit(bytes.size);get(bytes) }
                            sendFrame(id,bytes,wireFlags,actualBitrate,token);true
                        }
                    } catch(_:java.io.IOException) { false }
                    val end=System.nanoTime()
                    val sendUs=((end-start)/1000).toInt()
                    maxCounter(sendMaxUs,sendUs)
                    if(!sent) {
                        if(guardEnabled)localVideoPressure.incrementAndGet()
                        sendFailures.incrementAndGet()
                        val stats=if(reliableTcp && (usbTcp || reportEnabled) && remaining>0)native?.takeStats() else null
                        val failureCode=stats?.getOrNull(27)?.toInt()
                        // Native stages 2/3/4 leave no connected socket.
                        if(usbTcp && failureCode!=null && failureCode in 2..4)usbRecovery.set(UsbVideoRecovery.NEEDS_REQUEST)
                        val discarded=1+recoverSend(unit.epoch)
                        if(currentSpec.isNativeUdp && reportEnabled)sessionReport?.noteEncoder("UdpSendFailure: id=$id; key=$key; bytes=${unit.payload.size}; ageUs=$queueUs; budgetUs=$remaining; elapsedUs=$sendUs; recoveryAdmission=$recoveryBudget; discarded=$discarded",currentSpec.generation)
                        if(reliableTcp && reportEnabled) {
                            val stage=if(remaining<=0)"budget" else when(failureCode) {
                                1->"deadline";2->"connect";3->"header";4->"body";else->"unknown"
                            }
                            sessionReport?.noteEncoder("TcpSendFailure: stage=$stage; error=${stats?.getOrNull(28) ?: 0L}; id=$id; key=$key; bytes=${unit.payload.size}; ageUs=$queueUs; budgetUs=$remaining; elapsedUs=$sendUs; discarded=$discarded",currentSpec.generation)
                            if(usbTcp) {
                                if(failureCode==3 || failureCode==4)stats?.let { s ->
                                    sessionReport?.noteEncoder("USB TCP socket: failureId=$id; remainingBytes=${s.getOrElse(29){-1L}}; wouldBlock=${s.getOrElse(30){-1L}}; lastPoll=${s.getOrElse(31){-1L}}; outqBytes=${s.getOrElse(32){-1L}}; notSentBytes=${s.getOrElse(33){-1L}}; unacked=${s.getOrElse(34){-1L}}; probes=${s.getOrElse(35){-1L}}; retransmits=${s.getOrElse(36){-1L}}; rtoUs=${s.getOrElse(37){-1L}}",currentSpec.generation)
                                }
                                UsbSenderBridge.videoTiming()?.let {
                                    sessionReport?.noteEncoder("USB sender bridge: failureId=$id; $it",currentSpec.generation)
                                }
                            }
                        }
                        sourceDrops.addAndGet(discarded)
                        continue
                    }
                    if(usbTcp && usbRecovery.getAndSet(UsbVideoRecovery.CONNECTED)!=UsbVideoRecovery.CONNECTED && reportEnabled)
                        sessionReport?.noteEncoder("Tcp USB channel recovered; id=$id; key=$key",currentSpec.generation)
                    if(key) {
                        if(guardEnabled && unit.epoch==sendEpoch.get()) {
                            lastKeySentMs.set(SystemClock.elapsedRealtime())
                            // Leave requests received during transmission intact.
                        }
                        if(currentSpec.isNativeUdp && reportEnabled)sessionReport?.noteEncoder("UdpKeySent: id=$id; epoch=${unit.epoch}; ptsUs=${unit.ptsUs}; bytes=${unit.payload.size}; ageUs=$queueUs; sendUs=$sendUs; discontinuity=$workerNeedsKey",currentSpec.generation)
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
                        android.util.Log.i("UDP-RDP","Send 5s: frames=$frames keys=$keys maxKeyBytes=$maxKeyBytes maxSendMs=$maxSendMs maxQueueMs=$maxQueueMs bitrate=$actualBitrate")
                        sessionReport?.noteEncoder("VideoPipeline 5s: frames=$frames; maxSendMs=$maxSendMs; maxQueueMs=$maxQueueMs",currentSpec.generation)
                        logAt=now; frames=0; keys=0; maxKeyBytes=0; maxSendMs=0; maxQueueMs=0
                    }
                    } finally {
                        if(unit.flags and Wire.KEY!=0)pendingKey.compareAndSet(unit,null)
                        unit.close()
                    }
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
                    seenDecoderEpoch=revision;resetQueue();partial.reset();sourceHealth.reset();healthySourceWindows=0;needsKey=true;syncOutstanding=false;requestSync.set(true)
                }
                if(acknowledged && !wasAck) { sourceHealth.reset();healthySourceWindows=0;needsKey=true;syncOutstanding=false;requestSync.set(true) }
                wasAck=acknowledged
                val now=SystemClock.elapsedRealtime()
                // An isolated old PTS is not a codec failure. Require
                // consecutive coherent stale windows before bounded recovery.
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
                            if(onDemandGop) {
                                onDemandGopRejected=true
                                sessionReport?.noteEncoder("Startup recovery: on-demand GOP produced no picture; retry periodic IDR 10s",currentSpec.generation)
                            } else {
                                // Measured Qualcomm path: change API before removing vendor LL.
                                if(EncoderFallbackPolicy.disableVendorOnNoPicture(preserveVendor,vendorLatencyConfigured,callbacks!=null))vendorLatencyRejected=true
                                if(callbacks!=null)asyncRejected=true
                                sessionReport?.noteEncoder("Startup recovery: no encoder picture after capture attach; asyncFallback=${callbacks!=null}; vendorRejected=$vendorLatencyRejected",currentSpec.generation)
                            }
                            runCatching { reconfigure(sourceW,sourceH,"startup_no_picture") }.onFailure { fail(it) }
                        }
                    }
                }
                // Send the first request promptly, then allow the encoder time to produce
                // a keyframe instead of creating an IDR storm on every repeated UDP request.
                // UDP recovery requests sent before the last IDR arrived may
                // still be in flight. Coalesce them; do not suppress a local reset.
                if(ltr?.takeUse(now)==true) {
                    val ok=acknowledged && !needsKey && !syncOutstanding && queuedKeyEpoch==sendEpoch.get() &&
                        runCatching { codecCall("requestLTR") { codec.setParameters(Bundle().apply { putInt(LoopbackLtr.USE,LoopbackLtr.USE_VALUE) }) } }.isSuccess
                    sessionReport?.noteEncoder("LTR use command: value="+LoopbackLtr.USE_VALUE+"; accepted="+ok,currentSpec.generation)
                    if(!ok)ltr.commandFailed()
                }
                val remotePending=currentSpec.isNativeUdp && remoteIdrRequests.hasPending(currentSpec.generation,revision)
                remoteLtrRequest.getAndSet(null)?.let { request ->
                    if(currentSpec.ltr && request.generation==currentSpec.generation && request.decoderEpoch==revision &&
                        now-request.receivedMs in 0 until LoopbackLtr.WAIT_MS && acknowledged && !needsKey && !syncOutstanding &&
                        !requestSync.get() && !confirmedLossSync.get() && !remotePending && !videoCongested &&
                        pendingKey.get()==null && queuedKeyEpoch==sendEpoch.get() &&
                        remoteTracker?.allowRemoteUse(request.anchor,sendEpoch.get())==true) {
                        val ok=runCatching { codecCall("requestLTR") { codec.setParameters(Bundle().apply { putInt(LoopbackLtr.USE,LoopbackLtr.USE_VALUE) }) } }.isSuccess
                        sessionReport?.noteEncoder("Remote LTR use: anchorPtsUs="+request.anchor+"; accepted="+ok,currentSpec.generation)
                        if(ok && token==encoderToken && spec?.generation==currentSpec.generation) {
                            val socket=control;val target=host
                            if(socket!=null && target!=null)runCatching {
                                Wire.send(socket,target,Wire.CONTROL,Wire.control("ltrAck",session,org.json.JSONObject()
                                    .put("wire",Wire.VERSION).put("generation",currentSpec.generation)
                                    .put("decoderEpoch",revision).put("anchor",request.anchor)))
                            }
                        }
                    } else if(currentSpec.ltr)sessionReport?.noteEncoder("Remote LTR declined: stale/unknown anchor or chain not healthy",currentSpec.generation)
                }
                val keyInFlight=pendingKey.get()?.epoch==sendEpoch.get()
                val localReset=needsKey && !syncOutstanding
                val recovery=if(usbTcp)usbRecovery.get() else UsbVideoRecovery.CONNECTED
                val usbReady=recovery==UsbVideoRecovery.CONNECTED || UsbSenderBridge.videoAcceptReady()
                val freshUsbChannel=usbReady && recovery==UsbVideoRecovery.NEEDS_REQUEST && localReset
                if(acknowledged && (requestSync.get() || confirmedLossSync.get() || needsKey || remotePending) &&
                    usbReady &&
                    (!guardEnabled || firstSourceOutputGeneration==currentSpec.generation ||
                        (attachedAtMs>0 && now-attachedAtMs>=350)) &&
                    (if(currentSpec.isNativeUdp)SyncRequestPolicy.nativeRecoveryReady(now,lastSync,lastKeySentMs.get(),keyInFlight,videoCongested,localReset,idrTiming)
                        else !guardEnabled || SyncRequestPolicy.transportReady(now,lastSync,lastKeySentMs.get(),keyInFlight,videoCongested,localReset)) &&
                    (if(reliableTcp)SyncRequestPolicy.reliableAllowed(now,lastSync,lastKeyOutput,needsKey,syncOutstanding,freshUsbChannel) else SyncRequestPolicy.allowed(now,lastSync,lastKeyOutput,needsKey,syncOutstanding,guardEnabled,confirmedLossSync.get() || remotePending,pressure=videoCongested,timing=idrTiming)) &&
                    (!freshUsbChannel || usbRecovery.compareAndSet(UsbVideoRecovery.NEEDS_REQUEST,UsbVideoRecovery.REQUESTED))) {
                    val localRequest=requestSync.getAndSet(false)
                    val legacyLoss=confirmedLossSync.getAndSet(false)
                    val remote=if(currentSpec.isNativeUdp)remoteIdrRequests.take(currentSpec.generation,revision) else null
                    // A confirmation can arrive between checking and consuming the request.
                    if(!currentSpec.isNativeUdp || localRequest || legacyLoss || needsKey || remote!=null) {
                        val lossRequest=legacyLoss || remote==true
                        syncOutstanding=runCatching { codecCall("requestIDR") { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0) }) } }.isSuccess
                        idrCodec.incrementAndGet();lastSync=now
                        sessionReport?.noteEncoder("IDR request: local=$needsKey; networkLoss=$lossRequest; pressure=$videoCongested; accepted=$syncOutstanding"+if(freshUsbChannel)"; usbFreshChannel=true" else "",currentSpec.generation)
                        if(!syncOutstanding){requestSync.set(true);if(legacyLoss)confirmedLossSync.set(true)}
                    }
                }
                val index=codecCall("dequeueOutput") { if(callbacks!=null)callbacks.next(info) else codec.dequeueOutputBuffer(info,5000) }
                if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f=callbacks?.format ?: codec.outputFormat
                    sessionReport?.noteEncoder("outputFormat=$f",currentSpec.generation)
                    remoteTracker?.invalidate()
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
                            if(b.hasRemaining()){remoteTracker?.invalidate();configCache.offer(ByteArray(b.remaining()).also{b.get(it)});config=configCache.bytes()}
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
                        if(remoteTracker!=null) {
                            if(key)remoteTracker.key(config,b.duplicate(),info.presentationTimeUs,sendEpoch.get())
                            else remoteTracker.healthy(b.duplicate(),info.presentationTimeUs,sendEpoch.get())
                        }
                        val copyStart=System.nanoTime()
                        val acquired=pool.tryAcquire(size.toInt())
                        if(acquired==null){sourceDrops.addAndGet(1+resetQueue());needsKey=true;syncOutstanding=false;requestSync.set(true);continue}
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
                    if(key) {
                        sessionReport?.noteEncoder("IDR output: requested=$syncOutstanding; bytes=${payload.size}; bitrate=$actualBitrate",currentSpec.generation)
                        lastKeyOutput=SystemClock.elapsedRealtime();syncOutstanding=false
                    }
                    val accepted=synchronized(sendEpoch) {
                    if(guardEnabled) {
                        var epoch=sendEpoch.get()
                        // Keep a queued/in-flight IDR intact. If a dependent frame
                        // must be dropped, stop accepting the broken chain until
                        // a fresh IDR can be sent in a new epoch.
                        // UDP: preserve consecutive IDRs in FIFO order. Dropping the newer IDR
                        // invalidates its following P pictures even if the older IDR succeeds.
                        if(!currentSpec.isNativeUdp && key && pendingKey.get()?.epoch==epoch) {
                            needsKey=true;requestSync.set(true)
                            sourceDrops.incrementAndGet();queueDrops.incrementAndGet()
                            return@synchronized false
                        }
                        if(!key && (needsKey || queuedKeyEpoch!=epoch)) {
                            needsKey=true;requestSync.set(true)
                            sourceDrops.incrementAndGet();waitingKeyDrops.incrementAndGet()
                            return@synchronized false
                        }
                        if(key && ((needsKey && queuedKeyEpoch==epoch) ||
                            budget.replaceStalePrefix(currentSpec.transport=="native",sendQueue.peek()?.let { enqueueNs-it.queuedNs } ?: 0L,
                                payload.size>=64*1024 && catchUp(enqueueNs)))) {
                            val discarded=resetQueue(epoch).coerceAtLeast(0)
                            sourceDrops.addAndGet(discarded);queueDrops.addAndGet(discarded)
                            epoch=sendEpoch.get()
                        }
                        val oldest=sendQueue.peek()
                        if(key) {
                            deltaWindow=false
                            if(payload.size>=64*1024)keyCatchUpUntilNs.set(enqueueNs+budget.recoveryWindowNs)
                        }
                        // A single large delta AU can occupy several cadence slots too.
                        // Only open a fresh bounded window from an empty FIFO; never
                        // extend an active one on each dependent picture. TCP unchanged.
                        if(currentSpec.isNativeUdp && budget.opensDeltaWindow(key,payload.size,catchUp(enqueueNs),oldest==null)) {
                            deltaWindow=true
                            keyCatchUpUntilNs.set(enqueueNs+budget.recoveryWindowNs)
                            if(reportEnabled)sessionReport?.noteEncoder("LargeDeltaWindow: bytes=${payload.size}",currentSpec.generation)
                        }
                        val catchingUp=catchUp(enqueueNs)
                        var unit=OutgoingVideo(payload,if(key) Wire.KEY or Wire.CONFIG else 0,queuedNs,ptsUs,encUs,epoch,currentSpec.isNativeUdp && catchingUp,
                            if(currentSpec.transport=="native" && !key && catchingUp && deltaWindow)keyCatchUpUntilNs.get() else 0L)
                        if(key)pendingKey.set(unit)
                        val limit=if(catchingUp)budget.recoveryQueueCapacity else 3
                        if((oldest!=null && enqueueNs-oldest.queuedNs>(if(reliableTcp)budget.tcpQueueAgeLimit(oldest.flags and Wire.KEY!=0,catchingUp) else budget.recoverySendAgeLimit(oldest.flags and Wire.KEY!=0,queuedRecovery(oldest,enqueueNs)))) ||
                            !sendQueue.offerWithin(unit,limit,
                                if(currentSpec.isNativeUdp && !catchingUp) { queued -> queued.recoveryAdmission } else null)) {
                            if(currentSpec.isNativeUdp && reportEnabled)sessionReport?.noteEncoder("LocalQueueReset: key=$key; bytes=${payload.size}; queued=${sendQueue.size()}; oldestUs=${oldest?.let{(enqueueNs-it.queuedNs)/1000L} ?: -1L}; recovery=$catchingUp",currentSpec.generation)
                            if(reliableTcp && reportEnabled)sessionReport?.noteEncoder("TcpQueueDrop: stage=producer; key=$key; bytes=${payload.size}; queued=${sendQueue.size()}; oldestUs=${oldest?.let{(enqueueNs-it.queuedNs)/1000L} ?: -1L}; recovery=$catchingUp",currentSpec.generation)
                            needsKey=true;syncOutstanding=false;requestSync.set(true)
                            if(!key && pendingKey.get()?.epoch==epoch) {
                                sourceDrops.incrementAndGet();queueDrops.incrementAndGet()
                                return@synchronized false
                            }
                            val discarded=resetQueue(epoch).coerceAtLeast(0)+if(key)0 else 1
                            sourceDrops.addAndGet(discarded);queueDrops.addAndGet(discarded)
                            if(!key)return@synchronized false
                            epoch=sendEpoch.get()
                            if(payload.size>=64*1024)keyCatchUpUntilNs.set(enqueueNs+budget.recoveryWindowNs)
                            unit=unit.copy(epoch=epoch,recoveryAdmission=currentSpec.isNativeUdp && catchUp(enqueueNs))
                            pendingKey.set(unit)
                            if(!sendQueue.offer(unit)) {
                                pendingKey.compareAndSet(unit,null);keyCatchUpUntilNs.set(0)
                                sourceDrops.incrementAndGet();queueDrops.incrementAndGet()
                                return@synchronized false
                            }
                        }
                        transferred=true
                        if(key){needsKey=false;queuedKeyEpoch=epoch}
                        return@synchronized true
                    }
                    // Only a random-access picture can cross an invalidated epoch.
                    if(!key && queuedKeyEpoch!=sendEpoch.get()) {
                        needsKey=true;syncOutstanding=false;requestSync.set(true);sourceDrops.incrementAndGet();return@synchronized false
                    }
                    val unit=OutgoingVideo(payload,if(key) Wire.KEY or Wire.CONFIG else 0,queuedNs,ptsUs,encUs,sendEpoch.get())
                    val oldest=sendQueue.peek()
                    var acceptedEpoch=unit.epoch
                    // A queued IDR has a distinct deadline. Do not clear it
                    // merely because a normal P-picture budget elapsed.
                    if((oldest!=null && enqueueNs-oldest.queuedNs>budget.sendAgeLimit(oldest.flags and Wire.KEY!=0)) || !sendQueue.offer(unit)) {
                        val epoch=sendEpoch.incrementAndGet()
                        val discarded=clearSendQueue()+if(key) 0 else 1;sourceDrops.addAndGet(discarded);queueDrops.addAndGet(discarded); 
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
                            // The callback timestamp excludes our drain worker's scheduling delay.
                            // It still includes capture, encoder and platform callback delivery.
                            val preCallbackAgeUs=if(availableNs>0L && info.presentationTimeUs>0L)
                                (availableNs/1000L-info.presentationTimeUs).takeIf{it in 0L..10_000_000L} else null
                            if(reportEnabled) {
                                ageWindow.add(if(validAge)deltaUs else null,false)
                                if(callbackUs>=0)callbackDrainWindow.add(callbackUs,false)
                                if(preCallbackAgeUs!=null)preCallbackAgeWindow.add(preCallbackAgeUs,false)
                            }
                            if(guardEnabled && captureVisible && attachedGeneration==currentSpec.generation && attachedAtMs>0L &&
                                SystemClock.elapsedRealtime()-attachedAtMs>=1500L) {
                                sourceHealth.observe((if(callbackUs>=0)availableNs else drainedNs)/1000L,info.presentationTimeUs,callbackUs)?.let { health ->
                                    if(reportEnabled)sessionReport?.noteEncoder("SourceHealth: frames=${health.frames}; valid=${health.valid}; old=${health.old}; minAgeUs=${health.minAgeUs}; maxAgeUs=${health.maxAgeUs}; outputSpanUs=${health.outputSpanUs}; ptsSpanUs=${health.ptsSpanUs}; maxOutputGapUs=${health.maxOutputGapUs}; maxPtsGapUs=${health.maxPtsGapUs}; backwards=${health.backwards}; callbackMaxUs=${health.callbackMaxUs}; severeWindows=${health.severeWindows}; maxExcessGapUs=${health.maxExcessGapUs}",currentSpec.generation)
                                    healthySourceWindows=if(health.healthy())(healthySourceWindows+1).coerceAtMost(60) else 0
                                    if(healthySourceWindows==60) {
                                        healthySourceWindows=0
                                        handler.post {
                                            if(active.get() && token==encoderToken){sourceRecoveryCount=0;lastSourceRecoveryMs=0L}
                                        }
                                    }
                                    if(health.needsRecovery() && !videoCongested && sendQueue.isEmpty())handler.post { recoverSlowSource(token,currentSpec.generation,health) }
                                }
                            } else {sourceHealth.reset();healthySourceWindows=0}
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
    private fun takeSenderStats(current:StreamSpec,dt:Long)=org.json.JSONArray().put(encodedFrames.getAndSet(0)*1000.0/dt)
        .put(sentFrames.getAndSet(0)*1000.0/dt).put(sentKeys.getAndSet(0))
        .put(sendFailures.getAndSet(0)).put(sendMaxUs.getAndSet(0)/1000.0)
        .put(sendQueueMaxUs.getAndSet(0)/1000.0).put(maxFrameBytes.getAndSet(0)/1024.0)
        .put(if(current.isNativeUdp) fecLevel else 0)
    private fun startControl() {
        val s=control!!; val h=host!!
        lastAck=SystemClock.elapsedRealtime()
        controlThread=thread(name="control") {
            val data=ByteArray(2048)
            try {
                var lastStart=0L
                var startSends=0;var startSendErrors=0;var firstControlRx=false;var firstStartError=""
                var controlGeneration=-1
                var highRttCount=0
                var link=AdaptiveLink()
                var pressure=LinkPressure()
                var fecPolicy=FecPolicy()
                var lastFecTick=0L
                var lastPressureTick=0L
                var receiverPressure=0
                var lastAckT0=-1L
                var feedbackEpoch=-1L;var feedbackSequence=0L
                var remoteRecovering=false
                var remoteHadPicture=false
                var rxLinkMbps=0
                var lastProbe=0L
                var probeId=0L
                var lastAcceptedProbeMs=0L
                var clockBestAt=0L
                val pendingProbes=LinkedHashMap<Long,Long>()
                var probeSent=0;var probeSendErrors=0;var probeMatched=0;var probeInvalid=0;var probeEvicted=0;var probeLate=0
                var probeMaxUs=-1L;var lastProbeRttUs=-1L
                var localVotes=0;var rxVotes=0;var severeReports=0
                var previousControlTick=0L;var controlGapMs=0L
                var lastBssid:String?=null
                var lastStats=SystemClock.elapsedRealtime()
                var lastResourceAt=lastStats
                var stats=org.json.JSONArray()
                val p=DatagramPacket(data,data.size)
                while(active.get()) {
                    val current=spec
                    if(current==null){Thread.sleep(10);continue}
                    val now=SystemClock.elapsedRealtime()
                    if(controlGeneration!=current.generation) {
                        startSends=0;startSendErrors=0;firstControlRx=false;firstStartError=""
                        controlGeneration=current.generation;lastAck=now;lastStart=0L;highRttCount=0;remoteRecovering=false;link=AdaptiveLink();fecPolicy=FecPolicy();lastFecTick=0L;lastPressureTick=0L;receiverPressure=0;lastAckT0=-1L
                        pendingProbes.clear();lastAcceptedProbeMs=0L;clockBestAt=0L
                        probeSent=0;probeSendErrors=0;probeMatched=0;probeInvalid=0;probeEvicted=0;probeLate=0;probeMaxUs=-1;lastProbeRttUs=-1
                        localVotes=0;rxVotes=0;severeReports=0;previousControlTick=now;controlGapMs=0;lastBssid=null
                        feedbackEpoch=-1L;feedbackSequence=0L
                        pressure=LinkPressure();remoteHadPicture=false;rxLinkMbps=0
                        sessionReport?.noteResources(current.generation)
                    }
                    if(current.isNativeUdp && sessionReport!=null) {
                        if(previousControlTick>0)controlGapMs=maxOf(controlGapMs,now-previousControlTick)
                        previousControlTick=now
                    }
                    if(now-lastPressureTick>=250){
                        val local=localVideoPressure.getAndSet(0).coerceAtMost(4)
                        val remote=receiverPressure.coerceAtMost(4)
                        if(current.isNativeUdp && sessionReport!=null){localVotes+=local;rxVotes+=remote}
                        pressure.observePressure(now,local+remote)
                        receiverPressure=0;lastPressureTick=now
                    }
                    val previousCongested=videoCongested;val previousSmooth=smoothPackets
                    videoCongested=current.isNativeUdp && (pressure.congested(now) || link.severe(now))
                    smoothPackets=videoCongested || link.smooth(now)
                    if(current.isNativeUdp && sessionReport!=null && (previousCongested!=videoCongested || previousSmooth!=smoothPackets))
                        sessionReport?.noteEncoder("LinkState: congested=$videoCongested; smooth=$smoothPackets; pressureHold=${pressure.congested(now)}; severeRtt=${link.severe(now)}; rttSmooth=${link.smooth(now)}; localVotes=$localVotes; rxVotes=$rxVotes; severeReports=$severeReports",current.generation)
                    if(current.isNativeUdp && (now-lastFecTick>=250 || fecPressure.get())) {
                        fecLevel=fecPolicy.update(now,fecPressure.getAndSet(false),videoCongested);lastFecTick=now
                    }
                    val silence=now-lastAck
                    val contactSilence=now-maxOf(lastAck,lastAcceptedProbeMs)
                    if(silence>=RecoveryWatch.TIMEOUT_MS) {
                        sessionReport?.noteEncoder("START timeout: sent=$startSends; errors=$startSendErrors; firstError=$firstStartError; anyControlRx=$firstControlRx; local=${s.localSocketAddress}; target=$h:${Wire.CONTROL}",current.generation)
                        handler.post { if(spec?.generation==current.generation)fail(IllegalStateException("Связь с приёмником не восстановлена за 15 секунд")) }
                        if(spec?.generation==current.generation)break else continue
                    }
                    if(contactSilence>=RecoveryWatch.SHOW_MS) {
                        if(!reconnecting)sessionReport?.noteEncoder("Reconnect: control timeout; silenceMs=$silence",current.generation)
                        reconnecting=true;connected=false;acknowledgedGeneration=0;remoteAudioReady=false
                    }
                    if(now-lastStats>=1000) {
                        val dt=(now-lastStats).coerceAtLeast(1)
                        stats=takeSenderStats(current,dt)
                        sessionReport?.noteSender(current.generation,ageWindow.snapshot(),clockRttUs.takeIf { it!=Long.MAX_VALUE },getSystemService(PowerManager::class.java)?.currentThermalStatus)
                        if(sessionReport!=null) {
                        if(usbSession)UsbSenderBridge.videoTiming()?.let { sessionReport?.noteEncoder("USB sender bridge: $it",current.generation) }
                        @Suppress("DEPRECATION")
                        val wifi=runCatching { getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo }.getOrNull()
                        val txMbps=if(!usbSession && Build.VERSION.SDK_INT>=29) wifi?.txLinkSpeedMbps else null
                        val linkFrequency=if(usbSession)null else wifi?.frequency
                        val linkRssi=if(usbSession)null else wifi?.rssi
                        if(current.isNativeUdp) {
                            val bssid=wifi?.bssid?.takeIf{it!="02:00:00:00:00:00" && it!="00:00:00:00:00:00" && it.isNotBlank()}
                            val apChanged=if(bssid!=null && lastBssid!=null)bssid!=lastBssid else null
                            lastBssid=bssid
                            val oldestUs=pendingProbes.values.firstOrNull()?.let{(System.nanoTime()/1000-it).coerceAtLeast(0L)} ?: -1L
                            sessionReport?.noteEncoder("LinkDiag: dtMs=$dt; sent=$probeSent; sendErrors=$probeSendErrors; matched=$probeMatched; invalidRtt=$probeInvalid; evicted=$probeEvicted; delayed200ms=$probeLate; maxRttUs=$probeMaxUs; lastProbeRttUs=$lastProbeRttUs; pending=${pendingProbes.size}; oldestPendingUs=$oldestUs; probeAgeMs=${if(lastAcceptedProbeMs>0)now-lastAcceptedProbeMs else -1}; percentileAgeMs=${link.percentileAgeMs(now)}; ackAgeMs=$silence; controlGapMs=$controlGapMs; controlNice=${runCatching{Process.getThreadPriority(Process.myTid())}.getOrNull()}; controlCpuNs=${android.os.Debug.threadCpuTimeNanos()}; localVotes=$localVotes; rxVotes=$rxVotes; severeReports=$severeReports; apChanged=$apChanged; wifiState=${wifi?.supplicantState}; screenInteractive=${getSystemService(PowerManager::class.java)?.isInteractive}",current.generation)
                            probeSent=0;probeSendErrors=0;probeMatched=0;probeInvalid=0;probeEvicted=0;probeLate=0;probeMaxUs=-1
                            localVotes=0;rxVotes=0;severeReports=0;controlGapMs=0
                        }
                        val payloadMbps=sentPayloadBytes.getAndSet(0)*8.0/(dt*1000.0)
                        val callbackDrain=callbackDrainWindow.snapshot()
                        val preCallbackAge=preCallbackAgeWindow.snapshot()
                        sessionReport?.noteNetwork(current.generation,
                            "dtMs=$dt stats=$stats payloadMbps=$payloadMbps waitingKeyDrops=${waitingKeyDrops.getAndSet(0)} queueDrops=${queueDrops.getAndSet(0)} sourceSeq=${sourceProgress.get()} lastEncoderOutputAgeMs=${lastEncoderOutputMs.takeIf{it>0}?.let{(SystemClock.elapsedRealtime()-it).coerceAtLeast(0L)} ?: -1} sourceBlockedMs=${sourceBlockedSince.get().takeIf{it>0}?.let{now-it} ?: 0} idrRx=${idrRx.getAndSet(0)} idrCodec=${idrCodec.getAndSet(0)} rateChanges=0 targetBitrate=$actualBitrate rxLinkMbps=$rxLinkMbps probeOnly=false wifiLock=${wifiLock?.isHeld==true} rssi=$linkRssi freq=$linkFrequency txLinkMbps=$txMbps clockOffsetUs=$clockOffsetUs bestRttUs=$bestClockRttUs rttP95Us=${link.p95Us} rttP99Us=${link.p99Us} preCallbackN=${preCallbackAge.count} preCallbackP95Us=${preCallbackAge.p95Us ?: -1L} preCallbackP99Us=${preCallbackAge.p99Us ?: -1L} preCallbackMaxUs=${preCallbackAge.maxUs ?: -1L} callbackDrainN=${callbackDrain.count} callbackDrainP95Us=${callbackDrain.p95Us ?: -1L} callbackDrainMaxUs=${callbackDrain.maxUs ?: -1L} copyMaxUs=${copyMaxUs.getAndSet(0)} drainToQueueMaxUs=${drainToQueueMaxUs.getAndSet(0)} nativeTx=[$nativeTxStats]")
                        if(now-lastResourceAt>=5000 || stats.optInt(3)>0 || stats.optDouble(4)>40.0 || stats.optDouble(5)>25.0){
                            sessionReport?.noteResources(current.generation)
                            lastResourceAt=now
                        }
                        }
                        lastStats=now
                    }
                    if(now-lastStart>=250) {
                        val msg=current.json().put("connection",connectionKind()).put("receiverOptions",receiverOptions.json()).put("t0",System.nanoTime()/1000).put("actualBitrate",actualBitrate).put("sourceDrops",sourceDrops.get()).put("senderStats",stats)
                            .put("videoSeq",videoSequence.get()).put("sourceSeq",sourceProgress.get()).put("sourceBlocked",sourceBlockedSince.get()>0).put("probeOnly",false).put("ackSilenceMs",silence).put("audioFec",if(usbSession)0 else AudioPacketFec.VERSION).put("audioOpus",OpusPacket.VERSION)
                        remoteLtrTest.get()?.takeIf { current.ltr && it.generation==current.generation }?.let { msg.put("ltrTest",it.sequence) }
                        clockOffsetUs?.let { msg.put("clockOffsetUs",it).put("clockRttUs",clockRttUs) }
                        val startBytes=Wire.control("start",session,msg)
                        runCatching { Wire.send(s,h,Wire.CONTROL,startBytes) }.onSuccess {
                            if(++startSends==1)sessionReport?.noteEncoder("START sent: bytes=${startBytes.size}; local=${s.localSocketAddress}; target=$h:${Wire.CONTROL}; transport=${current.transport}; ltr=${current.ltr}",current.generation)
                        }.onFailure {
                            if(++startSendErrors==1) {
                                firstStartError=(it.message ?: it.javaClass.simpleName).take(160)
                                sessionReport?.noteEncoder("START send error: $firstStartError",current.generation)
                            }
                        }
                        lastStart=now
                    }
                    if((acknowledged || attachedGeneration==current.generation) && now-lastProbe>=80) {
                        val t0=System.nanoTime()/1000;val id=++probeId
                        val probe=Wire.control("probe",session,org.json.JSONObject().put("wire",Wire.VERSION).put("generation",current.generation).put("id",id).put("t0",t0))
                        if(runCatching { Wire.send(s,h,Wire.CONTROL,probe) }.isSuccess) {
                            pendingProbes[id]=t0
                            if(current.isNativeUdp && sessionReport!=null)probeSent++
                            if(pendingProbes.size>128){
                                pendingProbes.remove(pendingProbes.keys.first())
                                if(current.isNativeUdp && sessionReport!=null)probeEvicted++
                            }
                        } else if(current.isNativeUdp && sessionReport!=null)probeSendErrors++
                        lastProbe=now
                    }
                    p.length=data.size
                    try {
                        s.receive(p)
                        val receivedUs=System.nanoTime()/1000
                        val j=Wire.parse(data,p.length)
                        if(!firstControlRx) {
                            firstControlRx=true
                            sessionReport?.noteEncoder("START first control RX: from=${p.address}:${p.port}; bytes=${p.length}; type=${j?.optString("type")}; sessionMatch=${j?.optString("session")==session}; generation=${j?.optInt("generation",-1)}",current.generation)
                        }
                        if(p.address==h && j?.optString("session")==session) {
                            if(j.optString("type")=="stop") { sessionReport?.accept(j);endReason=j.optString("receiverError").take(360).takeIf { it.isNotBlank() }?.let { "Ошибка приёмника: $it" } ?: "Остановка на телевизоре";main.post { if(!destroyed.get())stopSelf() }; break }
                            if(j.optInt("generation")==current.generation && spec?.generation==current.generation) {
                                if(j.optString("type")=="probeAck" && j.optInt("wire")==Wire.VERSION) {
                                    val id=j.optLong("id",-1);val t0=j.optLong("t0",-1);val t1=j.optLong("t1",-1)
                                    if(id>0&&t0>0&&t1>0&&receivedUs>=t0) {
                                        // Duplicate/late replies must not count twice as congestion evidence.
                                        if(pendingProbes[id]==t0) {
                                            pendingProbes.remove(id)
                                            val rtt=receivedUs-t0
                                            val receivedMs=SystemClock.elapsedRealtime()
                                            if(current.isNativeUdp && sessionReport!=null){
                                                probeMatched++;probeMaxUs=maxOf(probeMaxUs,rtt)
                                                if(rtt !in 1..2_000_000L)probeInvalid++
                                                else lastProbeRttUs=rtt
                                                if(rtt>=200_000L){
                                                    if(probeLate==0)sessionReport?.noteEncoder("LateProbe: id=$id; txMonoUs=$t0; tvRxMonoUs=$t1; rxMonoUs=$receivedUs; offsetUs=$clockOffsetUs; bestRttUs=$bestClockRttUs; rttUs=$rtt",current.generation)
                                                    probeLate++
                                                }
                                            }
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
                                    if(j.has("rxLinkMbps"))rxLinkMbps=j.optInt("rxLinkMbps",0).coerceIn(0,10000)
                                    remoteHadPicture=remoteHadPicture || j.optBoolean("pictureReady",false)
                                    val established=if(j.has("pictureReady"))remoteHadPicture else firstSourceOutputGeneration==current.generation
                                    remoteRecovering=j.optBoolean("recovering",false) && (established || j.optBoolean("videoStalled",false))
                                    if(remoteRecovering && !wasRemoteRecovering)sessionReport?.noteEncoder("Reconnect: receiver reports stall",current.generation)
                                    if(!remoteRecovering && wasRemoteRecovering)sessionReport?.noteEncoder("Reconnect: receiver recovered",current.generation)
                                    if(recovered) {
                                        requestSync.set(true)
                                        sessionReport?.noteEncoder("Reconnect: control restored",current.generation)
                                    }
                                    acknowledgedGeneration=if(decoderReady)current.generation else 0
                                    remoteAudioReady=j.optBoolean("audioReady",false);remoteAudioFec=j.optInt("audioFec")==AudioPacketFec.VERSION;remoteAudioOpus=j.optInt("audioOpus")==OpusPacket.VERSION;remoteAudioNegotiated=true;reconnecting=remoteRecovering;connected=decoderReady && !remoteRecovering;lastAck=SystemClock.elapsedRealtime()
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
                                        val severeLoss=feedback.severeRecoveryLoss()
                                        if(severeLoss && sessionReport!=null)severeReports++
                                        pressure.observeRecoveryLoss(now,severeLoss)
                                        if(feedback.receiverPressure())receiverPressure=(receiverPressure+2).coerceAtMost(4)
                                        else if(feedback.repairPressure())fecPressure.set(true)
                                        sessionReport?.noteEncoder("LinkFeedback epoch=$e seq=$seq; $feedback; tvMonoUs=${j.optLong("diagMonoUs",-1)}; senderMonoUs=$receivedUs; offsetUs=$clockOffsetUs",current.generation)
                                    }
                                }
                                if(j.optString("type")=="videoDiag" && j.optInt("wire")==Wire.VERSION) {
                                    sessionReport?.noteEncoder("TV video: "+j.optString("detail").take(420),current.generation)
                                    if(usbSession && j.optInt("generation",-1)==current.generation)
                                        j.optString("usbTiming").take(320).takeIf { it.isNotBlank() }?.let {
                                            sessionReport?.noteEncoder("USB receiver bridge: $it",current.generation)
                                        }
                                }
                                if(j.optString("type")=="ltrRequest" && j.optInt("wire")==Wire.VERSION && current.ltr && p.port==Wire.CONTROL) {
                                    val epoch=j.optLong("decoderEpoch",-1L);val anchor=j.optLong("anchor",-1L)
                                    if(epoch==remoteDecoderEpoch && epoch>0L && anchor>0L && acknowledged)
                                        remoteLtrRequest.set(RemoteLtrRequest(current.generation,epoch,anchor,now))
                                }
                                if(j.optString("type")=="idr" && j.optInt("wire")==Wire.VERSION) {
                                    val wantsKey=j.optBoolean("requestIdr",true)
                                    val recoveryId=j.optLong("recoveryId",0L)
                                    val decoderEpoch=j.optLong("decoderEpoch",-1L)
                                    if(current.isNativeUdp && recoveryId>0L && decoderEpoch>=0L) {
                                        val confirmed=j.optBoolean("keySubmitted",false)
                                        if((wantsKey || confirmed) && sessionReport!=null)sessionReport?.noteEncoder("RemoteIdr: decoderEpoch=$decoderEpoch; recoveryId=$recoveryId; request=$wantsKey; confirmed=$confirmed; networkLoss=${j.optBoolean("networkLoss")}; tvMonoUs=${j.optLong("diagMonoUs",-1)}; senderMonoUs=$receivedUs; offsetUs=$clockOffsetUs",current.generation)
                                        if(decoderEpoch>=remoteDecoderEpoch &&
                                            remoteIdrRequests.offer(current.generation,decoderEpoch,recoveryId,confirmed,wantsKey,j.optBoolean("networkLoss"))) {
                                            if(confirmed)sessionReport?.noteEncoder("IDR recovery confirmed: decoderEpoch=$decoderEpoch; recoveryId=$recoveryId; stage=decoder_input",current.generation)
                                            else if(wantsKey)idrRx.incrementAndGet()
                                        }
                                    } else if(wantsKey) {
                                        idrRx.incrementAndGet()
                                        if(j.optBoolean("networkLoss"))confirmedLossSync.set(true)
                                        else requestSync.set(true)
                                    }
                                    if(j.optBoolean("networkLoss") && current.isNativeUdp) link.loss(now)
                                    if(j.optBoolean("fecPressure")) fecPressure.set(true)
                                    // Decoder overload is recovered by the decoder/IDR path, not network pressure.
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
            var opus:NativeOpus.Encoder?=null
            var retryable=true
            try {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                val capture=AudioPlaybackCaptureConfiguration.Builder(p).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_MEDIA).build()
                val format=AudioFormat.Builder().setSampleRate(48000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
                // Never allocate beyond the platform minimum plus one capture quantum.
                val min=AudioRecord.getMinBufferSize(48000,AudioFormat.CHANNEL_IN_STEREO,AudioFormat.ENCODING_PCM_16BIT)
                check(min>0) { "AudioRecord buffer unsupported: $min" }
                record=AudioRecord.Builder().setAudioPlaybackCaptureConfig(capture).setAudioFormat(format).setBufferSizeInBytes(max(AudioPacketFec.BYTES,min)).build()
                audioRecord=record
                if(!active.get() || token!=audioToken)return@thread
                record.startRecording()
                check(record.recordingState==AudioRecord.RECORDSTATE_RECORDING)
                sessionReport?.noteEncoder("Audio capture: rate=${record.sampleRate}; channels=${record.channelCount}; bufferFrames=${record.bufferSizeInFrames}; platformMinBytes=$min; PCM16",spec?.generation ?: generation)
                val bytes=ByteArray(16+AudioPacketFec.BYTES)
                val header=ByteBuffer.wrap(bytes)
                val fec=AudioPacketFec.Sender()
                val fecPacket=ByteBuffer.allocate(AudioPacketFec.HEADER+AudioPacketFec.BYTES)
                val opusBytes=ByteArray(16+OpusPacket.BYTES)
                val opusHeader=ByteBuffer.wrap(opusBytes)
                val opusFec=AudioPacketFec.Sender(OpusPacket.BYTES)
                val opusFecPacket=ByteBuffer.allocate(AudioPacketFec.HEADER+OpusPacket.BYTES)
                var audioModeChosen=false
                var reportedAudioMode:String?=null
                var pcmPeak=0
                val fecToken=session.hashCode()
                val target=InetSocketAddress(requireNotNull(host),Wire.AUDIO)
                val tx=java.nio.channels.DatagramChannel.open()
                channel=tx;tx.configureBlocking(false)
                mediaRoute()?.let { route ->
                    route.prepare(tx.socket(),target.address)
                    tx.bind(InetSocketAddress(route.local,0))
                }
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
                    if(sessionReport!=null) {
                        // Sparse diagnostic sampling of both PCM channels, no allocation.
                        for(at in 16 until bytes.size-3 step 32) {
                            val l=((bytes[at].toInt() and 255) or (bytes[at+1].toInt() shl 8)).toShort().toInt()
                            val r=((bytes[at+2].toInt() and 255) or (bytes[at+3].toInt() shl 8)).toShort().toInt()
                            pcmPeak=maxOf(pcmPeak,kotlin.math.abs(l),kotlin.math.abs(r))
                        }
                    }
                    if(!retryReset && capturedFrames>=240_000L){audioRetryAttempt.set(0);retryReset=true}
                    val readAt=SystemClock.elapsedRealtimeNanos()
                    if(lastCaptureNs>0)maxCaptureGapUs=maxOf(maxCaptureGapUs,(readAt-lastCaptureNs)/1000)
                    lastCaptureNs=readAt
                    if(readAt-lastStampQuery>=250_000_000L){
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
                    // Audio is session-scoped. A short video renegotiation or
                    // missed heartbeat must not stop PCM on an established session.
                    val controlAlive=lastAck>0L && now-lastAck<RecoveryWatch.TIMEOUT_MS
                    if(controlAlive && remoteAudioNegotiated) {
                        if(!audioModeChosen) {
                            audioModeChosen=true
                            if(remoteAudioOpus)opus=runCatching { NativeOpus.Encoder.open() }.getOrNull()
                            sessionReport?.noteEncoder("Audio transport: "+(if(opus!=null)"Opus 160 kbit/s, 5 ms, stereo" else "PCM16 fallback"),spec?.generation ?: generation)
                        }
                        if(opus!=null && !remoteAudioOpus){
                            opus?.close();opus=null;opusFec.reset()
                            sessionReport?.noteEncoder("Audio transport: receiver declined Opus, PCM16 fallback",spec?.generation ?: generation)
                        }
                        val compressed=opus?.let { runCatching { it.encode(bytes,16,opusBytes,16) }.getOrDefault(false) }==true
                        if(opus!=null && !compressed) {
                            opus?.close();opus=null;opusFec.reset()
                            sessionReport?.noteEncoder("Audio transport: Opus encode rejected, PCM16 fallback",spec?.generation ?: generation)
                        }
                        val id=audioId.incrementAndGet()
                        val payload=if(compressed)opusBytes else bytes
                        val packetHeader=if(compressed)opusHeader else header
                        packetHeader.clear();packetHeader.putInt(if(compressed)OpusPacket.MAGIC else Wire.MAGIC).putInt(id).putLong(captureAt)
                        packetHeader.position(payload.size);packetHeader.flip()
                        val sent=runCatching { tx.send(packetHeader,target)==payload.size }.getOrDefault(false)
                        // Opus parity is inexpensive and independent of video congestion.
                        // PCM compatibility retains the original bounded pressure policy.
                        val fecState=if(compressed)opusFec else fec
                        val parityPacket=if(compressed)opusFecPacket else fecPacket
                        if(compressed)fec.reset() else opusFec.reset()
                        if(!usbSession && remoteAudioFec && (compressed || !videoCongested)){
                            if(fecState.add(id,payload,16)){
                                parityPacket.clear();parityPacket.putInt(if(compressed)OpusPacket.FEC_MAGIC else AudioPacketFec.MAGIC).putInt(fecState.groupBase).putInt(fecToken).putInt(AudioPacketFec.VERSION).put(fecState.parity);parityPacket.flip()
                                if(runCatching {tx.send(parityPacket,target)==payload.size}.getOrDefault(false))paritySent++ else parityErrors++
                            }
                        }else fecState.reset()
                        if(!sent){failures++;windowErrors++}
                        else {
                            val mode=if(compressed)"OPUS" else "PCM16"
                            if(reportedAudioMode!=mode){reportedAudioMode=mode;sessionReport?.noteAudioMode(mode)}
                            val sentAt=SystemClock.elapsedRealtimeNanos()
                            if(lastSendNs>0)maxGapUs=maxOf(maxGapUs,(sentAt-lastSendNs)/1000)
                            lastSendNs=sentAt;windowPackets++
                            if(sentAt-windowStart>=1_000_000_000L) {
                                val stampOk=stampNs>0L && estimate in readAt-250_000_000L..readAt
                                val captureLagUs=if(stampOk) (sentAt-estimate)/1000 else -1L
                                sessionReport?.noteEncoder("AudioTX dtMs=${(sentAt-windowStart)/1_000_000}; packets=$windowPackets; errors=$windowErrors; maxGapUs=$maxGapUs; maxReadUs=$maxReadUs; maxCaptureGapUs=$maxCaptureGapUs; captureTimestampValid=$stampOk; captureLagUs=$captureLagUs; capturedFrames=$capturedFrames; fecSent=$paritySent; fecErrors=$parityErrors; audioCodec=${if(compressed)"opus" else "pcm"}; pcmPeak=$pcmPeak"+if(!usbSession && sessionReport!=null) " audioNice=${runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()} audioCpuNs=${android.os.Debug.threadCpuTimeNanos()}" else "",spec?.generation ?: generation)
                                windowStart=sentAt;windowPackets=0;windowErrors=0;maxGapUs=0;maxReadUs=0;maxCaptureGapUs=0;paritySent=0;parityErrors=0;pcmPeak=0
                            }
                        }
                    }
                }
                if(failures>0)sessionReport?.noteEncoder("Audio UDP send errors=$failures",spec?.generation ?: generation)
            } catch(e:Exception) { retryable=e !is SecurityException;android.util.Log.w("UDP-RDP","Audio capture unavailable",e) }
            finally {
                audioRecord=null
                runCatching { opus?.close() }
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
        if(Build.VERSION.SDK_INT<34 && active.get() && fitProfile==null) {
            val m=resources.displayMetrics
            val w=m.widthPixels;val h=m.heightPixels
            handler.post { if(active.get() && fitProfile==null && (w!=wantedW || h!=wantedH))scheduleConfiguration(w,h) }
        }
    }
    override fun onDestroy() {
        destroyed.set(true);main.removeCallbacks(sourceWatch)
        if(!active.getAndSet(false)){owner.quitSafely();stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();return}
        cleaningUp=true
        val fittedController=displayPower
        fittedController?.beginRestore()
        displayPower=null
        running=false; connected=false; reconnecting=false; targetAddress=null; startupStatus=""; lockedSummary=""
        handler.post {
        encoderToken++;stopAudioCapture()
        val oldLoopback=loopbackReceiver;loopbackReceiver=null;oldLoopback?.close()
        val oldAudioThread=audioThread
        val oldControlThread=controlThread
        oldControlThread?.join(750);controlThread=null
        runCatching { wifiLock?.release() };wifiLock=null
        val stopSocket=control
        val stopHost=host
        val notification=stopSocket?.let { socket -> thread(name="stop-notify",isDaemon=true) {
            try { if(stopHost!=null) { val msg=Wire.control("stop",session);repeat(3){runCatching { Wire.send(socket,stopHost,Wire.CONTROL,msg) };if(it<2)Thread.sleep(40) } } }
            finally { socket.close() }
        } }
        video?.close()
        pendingResize?.let { handler.removeCallbacks(it) }
        runCatching { display?.surface=null };activeNativeTx?.cancel()
        val oldThread=encodeThread;val oldCodec=encoder;val oldSurface=surface;val oldCallbacks=encoderOutput
        runCatching { oldThread?.join(1500) };runCatching { display?.release() }
        runCatching { projection?.unregisterCallback(callback) }
        runCatching { projection?.stop() }
        fitProfile=null
        // Restore the phone's size/DPI only after the capture has stopped.
        if(fittedController!=null)main.post { fittedController.close() }
        // A new connection must not inherit the previous encoder, audio
        // capture or socket, even if a driver is slow.
        thread(name="stream-final-cleanup",isDaemon=true) {
            oldThread?.join()
            oldLoopback?.awaitClosed()
            oldAudioThread?.join()
            notification?.join()
            oldControlThread?.join()
            runCatching { oldCodec?.stop() };runCatching { oldCodec?.release() }
            runCatching { oldSurface?.release() };runCatching { oldCallbacks?.close() }
            encoderOutput=null;encoder=null;surface=null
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
            main.post {
                if(usbSession)UsbSenderBridge.release(usbLease)
                cleaningUp=false
            }
        }
        owner.quitSafely()
        }
        runCatching { cpuLock?.let { if(it.isHeld)it.release() } };cpuLock=null
        stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy()
    }
}
