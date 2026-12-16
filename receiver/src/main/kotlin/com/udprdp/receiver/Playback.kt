package com.udprdp.receiver

import android.media.*
import android.os.*
import android.view.Surface
import android.view.Choreographer
import com.udprdp.common.*
import java.net.*
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import android.os.Process
import kotlin.concurrent.thread
import kotlin.math.abs

class Playback(private val spec:StreamSpec,private val surface:Surface,private val host:InetAddress,
    private val low:Boolean,allowAudio:Boolean,private val balanced:Boolean,private val refreshRate:Float,
    private val requestKey:(Boolean,Boolean,Boolean,Boolean,Long,Boolean)->Unit,private val report:(String,Long,List<Double?>)->Unit,
    private val compatibility:Boolean=false,private val preferredDecoder:String?=null,
    private val displayRefresh:()->Float={refreshRate},private val sessionAudio:SessionAudio,private val runtimeFallback:Boolean=false,private val largeInputRequested:Boolean=false,private val route:LocalRoute?=null,private val reportLink:(VideoLinkFeedback)->Unit={},requestedPacerWaitMs:Int=FramePacer.AUTO_WAIT_MS,phaseMode:Int=ManualTuning.AUTO,private val usbSession:Boolean=false,private val requestRemoteLtr:(Long)->Unit={},private val reportRemoteLtr:(String)->Unit={},private val error:(Throwable)->Unit) {
    private val ltr=if(spec.ltr)LtrRecovery(renewable=LtrRecovery.supportsRenewal(spec.transport,usbSession),log=reportRemoteLtr) else null
    fun acknowledgeRemoteLtr(anchor:Long) {
        if(active.get())ltr?.authorizeRemote(anchor,SystemClock.elapsedRealtime())
    }
    private val fpsTuning=FixedFpsPolicy.forFps(spec.fps)?.presentation
    private val confirmRecoveryAtDecoder=DecodeRecoveryGate.requiresInputConfirmation(spec.isNativeUdp,usbSession && spec.transport=="tcp",spec.fps) || spec.ltr
    private val gamingPace=(spec.isNativeUdp || spec.transport=="tcp") && low && !balanced
    private val pacerWaitMs=FramePacer.resolveWaitMs(requestedPacerWaitMs,spec.fps,gamingPace,usbSession)
    private val allowPhase=ManualTuning.switchMode(phaseMode)!=ManualTuning.OFF
    private val active=AtomicBoolean(false)
    private val renderLock=ReentrantLock()
    @Volatile var ready=false; private set
    @Volatile var decoderInfo=""; private set
    @Volatile private var firstFrameReleased=false
    @Volatile var lastFrameReleasedMs=0L;private set
    @Volatile var receivedSequence=0L;private set
    @Volatile var lastRxMs=0L;private set
    @Volatile var lastInputMs=0L;private set
    @Volatile var lastDecodedMs=0L;private set
    @Volatile var awaitingKey=true;private set
    @Volatile var inputRecoveryStreak=0;private set
    @Volatile var lastInputFailureMs=0L;private set
    @Volatile var flushCount=0;private set
    @Volatile var lastCallbackMs=0L;private set
    @Volatile var reliableCallbacks=false;private set
    @Volatile private var nativeHandle:NativeVideo?=null
    @Volatile var outputFormatInfo="";private set
    @Volatile private var firstReleaseAt=0L
    private var stableReleases=0
    @Volatile var workingDecoder="";private set
    private var configuredDecoder=""
    private var decoderLowLatency=false
    private var inlineConfig=compatibility
    private val recoveryRequested=AtomicBoolean(false)
    fun requestRecovery() { recoveryRequested.set(true) }
    class InputCapacityFailure(required:Int,capacity:Int):IllegalStateException("Decoder input too small: required=$required; capacity=$capacity")
    class DecoderFailure(val stage:String,val rendered:Boolean,cause:Throwable):
        IllegalStateException("$stage: "+describe(cause),cause)
    companion object {
        // One owner serializes decoder generations, including Activity recreation.
        private val lifecycle=java.util.concurrent.Executors.newSingleThreadExecutor { task -> Thread(task,"playback-lifecycle") }
        fun afterLifecycle(action:()->Unit){lifecycle.execute { action() }}
        private fun describe(e:Throwable):String =
            if(e is MediaCodec.CodecException) "${e.message}; diagnostic=${e.diagnosticInfo}; code=${e.errorCode}; recoverable=${e.isRecoverable}; transient=${e.isTransient}"
            else "${e.javaClass.simpleName}: ${e.message ?: "ошибка"}"
        private fun annexB(data:ByteBuffer):Boolean {
            val p=data.position()
            return data.remaining()>=4&&data.get(p)==0.toByte()&&data.get(p+1)==0.toByte()&&
                (data.get(p+2)==1.toByte()||(data.get(p+2)==0.toByte()&&data.get(p+3)==1.toByte()))
        }
        private fun annexB(data:ByteArray):Boolean =
            data.size>=4 && data[0]==0.toByte() && data[1]==0.toByte() &&
                (data[2]==1.toByte() || (data[2]==0.toByte() && data[3]==1.toByte()))
    }
    private data class DecoderHints(val name:String,val priority:Boolean,val rate:Boolean,val lowLatency:Boolean,val inputSize:Boolean,val largeInput:Boolean=false)
    private fun openDecoder():MediaCodec {
        val supported=MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
            !info.isEncoder && info.isHardwareAccelerated && !info.isSoftwareOnly &&
                info.supportedTypes.any { it.equals(spec.codec,true) } &&
                runCatching { info.getCapabilitiesForType(spec.codec).videoCapabilities.isSizeSupported(spec.width,spec.height) }.getOrDefault(false)
        }.distinctBy { it.canonicalName }
        val mode=VideoMode(spec.codec,spec.width,spec.height,spec.fps)
        val ordered=supported.sortedByDescending { info ->
            (if(CodecNegotiation.supports(info,mode))10 else 0)+CodecNegotiation.performanceScore(info,mode)
        }
        val candidates=ordered.sortedByDescending { it.name==preferredDecoder?.substringBefore("|") }
        check(candidates.isNotEmpty()) { "Нет аппаратного декодера ${spec.codec} ${spec.width}×${spec.height}" }
        val full=DecoderHints("low-latency",true,true,Build.VERSION.SDK_INT>=30&&low,true)
        val conservative=DecoderHints("compatible",false,false,false,true)
        val minimal=DecoderHints("minimal",false,false,false,false)
        val noLow=full.copy(name="no-low-latency",lowLatency=false)
        val standard=if(compatibility) listOf(conservative,minimal) else if(runtimeFallback)listOf(noLow,conservative,minimal) else listOf(full,noLow,conservative,minimal)
        val large=(if(compatibility)conservative else if(runtimeFallback)noLow else full).copy(name="large-input",largeInput=true)
        // Request more memory only when an actual AU exceeded the driver's
        // input capacity, or this device previously succeeded with that hint.
        val modes=if(largeInputRequested || preferredDecoder?.substringAfter("|")?.substringBefore("|")=="large-input")listOf(large)+standard else standard
        val failures=ArrayList<String>()
        var cause:Exception?=null
        for(info in candidates) {
            val preferredParts=preferredDecoder?.split("|").orEmpty()
            val orderedModes=modes.sortedByDescending { info.name==preferredParts.getOrNull(0) && it.name==preferredParts.getOrNull(1) }
            for(hints in orderedModes.distinctBy { listOf(it.priority,it.rate,it.lowLatency,it.inputSize,it.largeInput) }) {
                check(active.get() && surface.isValid) { "Поверхность декодера недоступна" }
                val format=MediaFormat.createVideoFormat(spec.codec,spec.width,spec.height).apply {
                    if(hints.priority) setInteger(MediaFormat.KEY_PRIORITY,0)
                    if(hints.rate) {
                        setInteger(MediaFormat.KEY_FRAME_RATE,spec.fps)
                        setInteger(MediaFormat.KEY_OPERATING_RATE,spec.fps)
                    }
                    if(hints.inputSize) setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,DecoderRecoveryPolicy.inputHint(spec.width,spec.height,hints.largeInput))
                    if(hints.lowLatency) setInteger(MediaFormat.KEY_LOW_LATENCY,1)
                }
                var codec:MediaCodec?=null
                var stage="create"
                try {
                    val instance=MediaCodec.createByCodecName(info.name)
                    codec=instance
                    stage="configure";instance.configure(format,surface,null,0)
                    stage="start";instance.start()
                    inlineConfig=compatibility || (info.name==preferredParts.getOrNull(0) && hints.name==preferredParts.getOrNull(1) && preferredParts.getOrNull(2)=="inline")
                    configuredDecoder="${info.name}|${hints.name}|${if(inlineConfig) "inline" else "separate"}"
                    decoderLowLatency=hints.lowLatency && runCatching { info.getCapabilitiesForType(spec.codec).isFeatureSupported("low-latency") }.getOrDefault(false)
                    decoderInfo="${info.name}; mode=${hints.name}; low=${hints.lowLatency}; ${spec.width}x${spec.height}/${spec.fps}; inlineCsd=$inlineConfig; refresh=$refreshRate; pacing=$balanced; singlePacer=true; localSurfaceClock=true; localDecoderPts=${spec.transport!="legacy"}; advertisedLowLatency=$decoderLowLatency; pacerCapMs=$pacerWaitMs; pacerPhase=$allowPhase"
                    android.util.Log.i("UDP-RDP","Decoder $decoderInfo; transport=${spec.transport}; refresh=$refreshRate")
                    return instance
                } catch(e:Exception) {
                    cause=e
                    val failure="${info.name}/${hints.name}/$stage: "+describe(e)
                    failures.add(failure)
                    android.util.Log.w("UDP-RDP",failure,e)
                    runCatching { codec?.release() }
                }
            }
        }
        decoderInfo=failures.joinToString(" | ").takeLast(850)
        throw IllegalStateException("Не удалось запустить аппаратный декодер ${spec.codec} ${spec.width}×${spec.height}/${spec.fps}: "+failures.lastOrNull(),cause)
    }
    @Volatile var audioWanted=spec.audio && allowAudio
    @Volatile var clockOffsetUs:Long?=null
    @Volatile var clockRttUs:Long=-1
    @Volatile var actualBitrate=0
    @Volatile var sourceDrops=0
    @Volatile var senderStats:List<Double?> = List(8){null}
    @Volatile private var video:DatagramSocket?=null
    private val audioMissing get()=sessionAudio.audioMissing
    private val audioPartial get()=sessionAudio.audioPartial
    private val audioDiscard get()=sessionAudio.audioDiscard
    private val audioFlushes get()=sessionAudio.audioFlushes
    private val audioQueuePeak get()=sessionAudio.audioQueuePeak
    private val audioRate get()=sessionAudio.audioRate
    private val audioUnderruns get()=sessionAudio.audioUnderruns
    private val audioReordered get()=sessionAudio.audioReordered
    private val audioLate get()=sessionAudio.audioLate
    private val audioConcealed get()=sessionAudio.audioConcealed
    private val audioTrackPeak get()=sessionAudio.audioTrackPeak
    private val audioTrackBuffer get()=sessionAudio.audioTrackBuffer
    private val audioTrackPerformance get()=sessionAudio.audioTrackPerformance
    private val audioRateSupported get()=sessionAudio.audioRateSupported
    private var vt:Thread?=null
    @Volatile private var currentRefreshRate=refreshRate
    private val main=Handler(Looper.getMainLooper())
    @Volatile private var displayVsyncNs=0L
    @Volatile private var wantsDisplayPhase=false
    private var vsyncRegistered=false
    private fun displayPhaseActive()=active.get() && wantsDisplayPhase && lastFrameReleasedMs>0L && SystemClock.elapsedRealtime()-lastFrameReleasedMs<1000L
    private val displayVsync=object:Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos:Long){
            vsyncRegistered=false
            if(displayPhaseActive()){
                displayVsyncNs=frameTimeNanos
                vsyncRegistered=true;Choreographer.getInstance().postFrameCallback(this)
            }else displayVsyncNs=0L
        }
    }
    private val refreshTask=object:Runnable {
        override fun run() {
            if(!active.get())return
            currentRefreshRate=runCatching { displayRefresh() }.getOrDefault(currentRefreshRate)
            if(displayPhaseActive() && !vsyncRegistered){vsyncRegistered=true;Choreographer.getInstance().postFrameCallback(displayVsync)}
            else if(!displayPhaseActive() && vsyncRegistered){Choreographer.getInstance().removeFrameCallback(displayVsync);vsyncRegistered=false;displayVsyncNs=0L}
            main.postDelayed(this,500)
        }
    }
    fun start() {
        active.set(true)
        main.post(refreshTask)
        lifecycle.execute {
            if(!active.get())return@execute
            vt=thread(name="video-decode") { videoLoop() }
        }
    }
    // SurfaceHolder requires that no further rendering happen after surfaceDestroyed.
    // Wait only for an in-flight render submission, never for worker shutdown on UI.
    fun detachSurface() {
        active.set(false);nativeHandle?.cancel()
        if(runCatching { renderLock.tryLock(100,TimeUnit.MILLISECONDS) }.getOrDefault(false))renderLock.unlock()
        else android.util.Log.w("UDP-RDP","Surface destroyed while driver release is still in flight")
    }
    fun close(after:()->Unit={}) {
        active.set(false);ready=false;nativeHandle?.cancel();video?.close()
        main.removeCallbacks(refreshTask)
        main.post {Choreographer.getInstance().removeFrameCallback(displayVsync);vsyncRegistered=false;displayVsyncNs=0L}
        lifecycle.execute {
            // Joining is off the UI thread. The worker releases its own codec
            // only after input/output threads have exited.
            val old=vt
            old?.join(1800)
            if(old?.isAlive==true) {
                android.util.Log.w("UDP-RDP","Waiting for previous decoder to release")
                old.join()
            }
            vt=null;after()
        }
    }
    private data class DecodeUnit(val frame:VideoAccessUnit,val payload:ByteBuffer,val config:ByteArray,val arrivalNs:Long,val epoch:Int,val resync:Boolean=false,val firstPacketNs:Long=arrivalNs,val ltrRecovery:Boolean=false):AutoCloseable {
        override fun close(){frame.close()}
    }
    private data class Meta(val arrivalNs:Long,val sourcePtsUs:Long,val encodeUs:Int,val epoch:Int,val firstPacketNs:Long,val recoveryKeyId:Int?,val ltrRecovery:Boolean)
    private fun videoLoop() {
        var decoder:MediaCodec?=null
        var native:NativeVideo?=null
        var inputThread:Thread?=null
        
        var callbackThread:HandlerThread?=null
        val workers=AtomicBoolean(true)
        val epoch=DecodeRecoveryGate()
        // Guarded by epoch: a gap can invalidate a queued key without flushing
        // earlier valid references. Its eventual decoder output must not
        // confirm a newer recovery episode.
        var recoveryId=1L
        fun invalidateKeyRecovery(keepLtr:Boolean=false) {
            if(!keepLtr)ltr?.invalidate()
            if(confirmRecoveryAtDecoder) {
                val hadPending=epoch.invalidateRecoveryKey()
                if(spec.isNativeUdp && (!awaitingKey || hadPending))recoveryId++
            }
            awaitingKey=true
        }
        val legacy=spec.transport=="legacy"
        val queue=ArrayBlockingQueue<DecodeUnit>(if(legacy)4 else (fpsTuning?.queueCapacity ?: if(spec.fps>=50)6 else 4))
        val rxPool=VideoBufferPool(maxCachedBytes=12*1024*1024,maxCached=10,maxLiveBytes=32*1024*1024)
        fun clearQueue(){
            val removed=ArrayList<DecodeUnit>(6);queue.drainTo(removed);removed.forEach{it.close()}
        }
        val period=1_000_000_000L/spec.fps
        val budget=PipelineBudget(spec.fps,pacerWaitMs*1_000_000L)
        val maxQueueAgeNs=if(legacy)period*3 else budget.decodeQueueNs
        val catchUpAgeNs=budget.catchUpNs
        val losses=AtomicInteger()
        val repairs=AtomicInteger()
        val packets=AtomicInteger()
        val invalid=AtomicInteger()
        val overload=AtomicInteger()
        val received=AtomicInteger()
        val waitingDrops=AtomicInteger()
        val submitted=AtomicInteger()
        val decoded=AtomicInteger()
        val released=AtomicInteger()
        val dropped=AtomicInteger()
        val receiveToReleaseUs=AtomicLong()
        val decodeTimeUs=AtomicLong()
        val encodeTimeUs=AtomicLong()
        val encodeSamples=AtomicInteger()
        val e2eUs=AtomicLong()
        val e2eSamples=AtomicInteger()
        val codecLock=Any()
        val metadata=HashMap<Long,Meta>()
        var codecSerial=0 // guarded by codecLock; flush invalidates dequeued indices
        // Some vendor decoders batch callbacks long after release. Bounded
        // capacity is independent of the decoder/output queue and never blocks it.
        val renderTiming=RenderDiagnostics(128)
        val pacingTiming=RenderTiming()
        val directFrames=AtomicInteger()
        val timedFrames=AtomicInteger()
        val alignedFrames=AtomicInteger()
        @Suppress("NAME_SHADOWING") val sourceCadence=AtomicInteger()
        fun workerError(stage:String,e:Throwable) {
            if(workers.getAndSet(false) && active.get()) {
                ready=false
                video?.close()
                val failure=DecoderFailure(stage,firstFrameReleased,e)
                android.util.Log.e("UDP-RDP","$decoderInfo; "+failure.message,e)
                error(failure)
            }
        }
        try {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
            val s=if(legacy) Wire.socket(Wire.VIDEO,route,host).apply { soTimeout=2; receiveBufferSize=2*1024*1024 } else null
            video=s
            if(!legacy) native=NativeVideo.open(host,spec,true,route=route)
            nativeHandle=native
            if(!active.get()) return
            val d=openDecoder();decoder=d
            // Keep codec events off the UI thread, and match them to the
            // submitted decoder PTS (not callback arrival order).
            val events=HandlerThread("video-render-events",Process.THREAD_PRIORITY_DEFAULT).apply { start() }
            callbackThread=events
            runCatching {
                d.setOnFrameRenderedListener({ _, ptsUs, nanoTime ->
                    if(renderTiming.rendered(ptsUs,nanoTime,System.nanoTime()))lastCallbackMs=SystemClock.elapsedRealtime()
                },Handler(events.looper))
            }
            val inputTimes=HashMap<Long,Long>()
            // The codec worker drains output as well as submitting input.
            val out=MediaCodec.BufferInfo()
                val pacer=FramePacer(spec.fps,refreshRate,maxPacingNs=pacerWaitMs*1_000_000L)

                 val surfaceTimeline=SurfaceTimeline()
                var pacedEpoch=-1
                var pacedSerial=-1
                fun drainPicture():Boolean {
                        if(!active.get() || !workers.get())return false
                        var worked=false
                        data class Picture(val index:Int,val pts:Long,val meta:Meta,val inputNs:Long?,val serial:Int)
                        var confirmedEpisode:Long?=null
                        // Only decoder output with the matching metadata can close
                        // the episode. A decoded picture discarded for pacing is
                        // still decoded; codec-config/empty EOS output is not.
                        fun outputMeta(pts:Long):Meta? {
                            if(out.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG!=0 ||
                                (out.size==0 && out.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0))return null
                            val m=metadata.remove(pts) ?: return null
                            val keyId=m.recoveryKeyId
                            if((keyId!=null || ltr!=null) && active.get() && workers.get())synchronized(epoch) {
                                if(m.epoch==epoch.get()) {
                                    if(m.ltrRecovery && spec.ltrExtended && ltr?.expired(SystemClock.elapsedRealtime())==true){
                                        recoveryRequested.set(true)
                                        inputTimes.remove(pts)
                                        return null
                                    }
                                    val confirmed=keyId!=null && epoch.confirmRecoveryKey(m.epoch,keyId)
                                    if(m.ltrRecovery) {
                                        if(confirmed)ltr?.decoded(m.sourcePtsUs,m.epoch)
                                    } else {
                                        ltr?.decoded(m.sourcePtsUs,m.epoch)
                                        if(confirmed && spec.isNativeUdp)confirmedEpisode=recoveryId
                                    }
                                }
                            }
                            return m
                        }
                        val picture=synchronized(codecLock) {
                            var latest=d.dequeueOutputBuffer(out,0)
                            if(latest==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){outputFormatInfo=runCatching{d.outputFormat.toString().take(240)}.getOrDefault("");worked=true}
                            if(latest>=0) {
                                worked=true
                                var pts=out.presentationTimeUs
                                var meta=outputMeta(pts)
                                var inputNs=if(meta!=null)inputTimes.remove(pts) else null
                                decoded.incrementAndGet();lastDecodedMs=SystemClock.elapsedRealtime()
                                // Drop only already-decoded pictures, never encoded references.
                                var skip=0
                                while(skip++<3 && (meta==null || meta!!.epoch!=epoch.get() || System.nanoTime()-meta!!.arrivalNs>catchUpAgeNs)) {
                                    val next=d.dequeueOutputBuffer(out,0)
                                    if(next<0) break
                                    if(meta?.epoch==epoch.get() && pacedEpoch==epoch.get())renderTiming.ready(System.nanoTime())
                                    d.releaseOutputBuffer(latest,false); dropped.incrementAndGet()
                                    latest=next; pts=out.presentationTimeUs
                                    meta=outputMeta(pts);inputNs=if(meta!=null)inputTimes.remove(pts) else null
                                    decoded.incrementAndGet()
                                }
                                val m=meta
                                if(m!=null && m.epoch==epoch.get() && active.get() && workers.get()) {
                                    Picture(latest,pts,m,inputNs,codecSerial)
                                } else {
                                    d.releaseOutputBuffer(latest,false);dropped.incrementAndGet();null
                                }
                            } else null
                        }
                        // Send outside codecLock; the sender rejects older episode IDs.
                        confirmedEpisode?.let { id ->
                            if(active.get() && workers.get())requestKey(false,false,false,false,id,true)
                        }
                        if(picture!=null) {
                                    val latest=picture.index;val pts=picture.pts;val m=picture.meta;val inputNs=picture.inputNs
                                    val now=System.nanoTime()
                                    if(pacedEpoch!=m.epoch || pacedSerial!=picture.serial) {
                                        pacer.reset();surfaceTimeline.reset();pacingTiming.reset();renderTiming.reset()
                                        pacedEpoch=m.epoch;pacedSerial=picture.serial
                                    }
                                    val sourcePts=if(m.sourcePtsUs>0) m.sourcePtsUs else pts
                                    val offsetForPacing=clockOffsetUs
                                    val captureAge=if(offsetForPacing!=null && clockRttUs in 0..50_000L && m.sourcePtsUs>0 && m.encodeUs>=0)
                                        now/1000-(m.sourcePtsUs+offsetForPacing) else -1L
                                    // Only bypass extra pacing when we have a credible old
                                    // capture timestamp or a locally delayed decoder output.
                                    val late=captureAge in (fpsTuning?.lateUs ?: 75_000L)..2_000_000L || now-m.firstPacketNs>=budget.decodeQueueNs
                                    renderTiming.ready(now)
                                    pacer.updateRefreshRate(currentRefreshRate)
                                    // Existing PTS/phase pacer inside shared age budget.
                                    // Explicit >17 ms permits up to two source periods.
                                    val paced=(balanced || gamingPace) && !compatibility && !runtimeFallback
                                    val available=budget.pacingBudget(captureAge,now-m.firstPacketNs)
                                    val gamePhase=(spec.isNativeUdp || spec.transport=="tcp") && spec.fps>=50 &&
                                        (pacer.estimatedFps==0f || pacer.estimatedFps>=50f) &&
                                        VideoPresentationPolicy.matchesRefresh(spec.fps,currentRefreshRate)
                                    wantsDisplayPhase=allowPhase && paced && (gamePhase || (balanced && pacer.estimatedFps in 23f..31f))
                                    val phase=if(!wantsDisplayPhase)0L else if(gamePhase)displayVsyncNs
                                        else DecoderRecoveryPolicy.filmPhase(pacer.estimatedFps,currentRefreshRate,displayVsyncNs)
                                    val proposed=pacer.target(now,sourcePts,phase,paced,late,available)
                                    if(pacer.lastAligned)alignedFrames.incrementAndGet()
                                    val target=surfaceTimeline.target(now,if(paced)proposed else now)
                                    val timed=target>now+1_000_000L
                                    sourceCadence.set(pacer.estimatedFps.toInt())
                                    val didRelease=synchronized(codecLock) {
                                        if(picture.serial!=codecSerial)false // flush already reclaimed the index
                                        else if(m.epoch!=epoch.get() || !active.get() || !workers.get()) {
                                            d.releaseOutputBuffer(latest,false);dropped.incrementAndGet();false
                                        } else {
                                            renderLock.withLock {
                                                if(!active.get() || !surface.isValid) {
                                                    d.releaseOutputBuffer(latest,false);dropped.incrementAndGet();false
                                                } else {
                                                    renderTiming.schedule(pts,now,target,recordReady=false)
                                                    d.releaseOutputBuffer(latest,target)
                                                    true
                                                }
                                            }
                                        }
                                    }
                                    
                                    if(!didRelease)return true
                                    renderTiming.released(System.nanoTime())
                                    if(timed)timedFrames.incrementAndGet() else directFrames.incrementAndGet()
                                    pacingTiming.add(target,(target-now).coerceAtLeast(0),pacer.lastBypassed)
                                    firstFrameReleased=true;inputRecoveryStreak=0
                                    val releaseMs=SystemClock.elapsedRealtime()
                                    if(firstReleaseAt==0L || releaseMs-lastFrameReleasedMs>1000){firstReleaseAt=releaseMs;stableReleases=0}
                                    lastFrameReleasedMs=releaseMs;stableReleases++
                                    if(stableReleases>=60 && releaseMs-firstReleaseAt>=5000 &&
                                        lastCallbackMs>0 && releaseMs-lastCallbackMs<=2000L)workingDecoder=configuredDecoder
                                    released.incrementAndGet()
                                    receiveToReleaseUs.addAndGet(((target-m.arrivalNs)/1000).coerceAtLeast(0))
                                    inputNs?.let { decodeTimeUs.addAndGet(((now-it)/1000).coerceAtLeast(0)) }
                                    if(m.encodeUs>=0) { encodeTimeUs.addAndGet(m.encodeUs.toLong());encodeSamples.incrementAndGet() }
                                    val offset=clockOffsetUs
                                    if(offset!=null && clockRttUs in 0..50_000L && m.encodeUs>=0) {
                                        val age=target/1000-(m.sourcePtsUs+offset)
                                        if(age in 0..2_000_000L) { e2eUs.addAndGet(age);e2eSamples.incrementAndGet() }
                                    }
                        }
                        return worked
                }
            inputThread=thread(name="video-codec-owner") {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
                var needKey=true
                var currentEpoch=-1
                var installedConfig=ByteArray(0)
                var lastPts=0L
                var oversizedKeys=0
                fun submit(data:ByteBuffer,flags:Int,pts:Long,unit:DecodeUnit,prefix:ByteArray?=null):Boolean {
                    val size=data.remaining()+(prefix?.size ?: 0)
                    val start=System.nanoTime()
                    val key=unit.frame.flags and Wire.KEY!=0
                    val wait=if(!legacy && fpsTuning!=null) {
                        if(key)fpsTuning.keyInputWaitNs else fpsTuning.deltaInputWaitNs
                    } else if(!legacy && spec.fps>=50) {
                        if(key)40_000_000L else 25_000_000L
                    } else period.coerceIn(8_000_000L,25_000_000L)
                    val deadline=if(!legacy && !key) minOf(start+wait,budget.decodeDeadline(unit.arrivalNs,unit.firstPacketNs)) else start+wait
                    while(active.get() && workers.get() && unit.epoch==epoch.get() && System.nanoTime()<deadline) {
                        var status=0
                        synchronized(codecLock) {
                            val index=if(unit.epoch==epoch.get())d.dequeueInputBuffer(0) else -1
                            if(index>=0) {
                                val input=d.getInputBuffer(index)
                                if(input==null || input.capacity()<size) {
                                    d.queueInputBuffer(index,0,0,pts,0); status=-1
                                    if(key && input!=null && input.capacity()<size){
                                        oversizedKeys++
                                        if(oversizedKeys>=2)throw InputCapacityFailure(size,input.capacity())
                                    }
                                } else {
                                    input.clear();if(prefix!=null)input.put(prefix);input.put(data.duplicate())
                                    if(flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                                        metadata[pts]=Meta(unit.arrivalNs,unit.frame.ptsUs,unit.frame.encodeUs,unit.epoch,unit.firstPacketNs,if(confirmRecoveryAtDecoder && (key || unit.ltrRecovery))unit.frame.id else null,unit.ltrRecovery)
                                        inputTimes[pts]=System.nanoTime()
                                    }
                                    d.queueInputBuffer(index,0,size,pts,flags); status=1
                                    
                                }
                            }
                        }
                        if(status!=0) return status>0
                        if(!drainPicture())LockSupport.parkNanos(500_000L)
                    }
                    return false
                }
                fun recover(failedEpoch:Int) {
                    synchronized(epoch) {
                        if(epoch.fail(failedEpoch)) {
                            needKey=true;invalidateKeyRecovery();inputRecoveryStreak=(inputRecoveryStreak+1).coerceAtMost(16);lastInputFailureMs=SystemClock.elapsedRealtime();overload.incrementAndGet();clearQueue()
                        }
                    }
                }
                try {
                    while(active.get() && workers.get()) {
                        for(i in 0 until 4){if(!drainPicture())break}
                        val unit=queue.poll(2,TimeUnit.MILLISECONDS) ?: continue
                        try {
                        if(unit.epoch!=epoch.get()) continue
                        val key=unit.frame.flags and Wire.KEY!=0
                        if(unit.epoch!=currentEpoch || unit.resync) {
                            if(!key) continue
                            val mustFlush=DecoderRecoveryPolicy.needsFlush(unit.epoch!=currentEpoch,unit.resync,
                                unit.epoch==currentEpoch && NalContinuity.closedIdr(spec.codec,unit.payload),unit.config,installedConfig,compatibility || runtimeFallback)
                            if(mustFlush){
                                synchronized(codecLock) {
                                    if(unit.epoch!=epoch.get())return@synchronized
                                    if(currentEpoch!=-1) { d.flush();codecSerial++;flushCount++;firstReleaseAt=0L;stableReleases=0;workingDecoder="";reliableCallbacks=false;lastCallbackMs=0L }
                                    metadata.clear();inputTimes.clear()
                                }
                                installedConfig=ByteArray(0)
                            }
                            if(unit.epoch!=epoch.get())continue
                            currentEpoch=unit.epoch; needKey=true
                        }
                        if(needKey && !key) continue
                        if(!key && (if(legacy)System.nanoTime()-unit.arrivalNs>maxQueueAgeNs else System.nanoTime()>budget.decodeDeadline(unit.arrivalNs,unit.firstPacketNs))) { recover(unit.epoch); continue }
                        // Metadata is bounded even when a vendor decoder silently swallows frames.
                        if(synchronized(codecLock) { metadata.size>=16 }) { recover(unit.epoch); continue }
                        val pts=VideoPresentationPolicy.decoderPts(lastPts,unit.frame.ptsUs,unit.arrivalNs,!legacy)
                        lastPts=pts
                        val payload=unit.payload
                        var prefix:ByteArray?=null
                        if(key && unit.config.isNotEmpty() && !installedConfig.contentEquals(unit.config)) {
                            // In-band CSD is copied directly into MediaCodec, not
                            // concatenated into another full-size access unit.
                            if(inlineConfig && annexB(unit.config) && annexB(payload))prefix=unit.config
                            else if(!submit(ByteBuffer.wrap(unit.config),MediaCodec.BUFFER_FLAG_CODEC_CONFIG,pts,unit)) { recover(unit.epoch); continue }
                            installedConfig=unit.config
                        }
                        if(unit.epoch!=epoch.get()) continue
                        if(!submit(payload,if(key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0,pts,unit,prefix)) { recover(unit.epoch); continue }
                        submitted.incrementAndGet();lastInputMs=SystemClock.elapsedRealtime()
                        if(key || unit.ltrRecovery){
                            needKey=false;oversizedKeys=0
                            if(confirmRecoveryAtDecoder)synchronized(epoch) {
                                // awaitingKey describes input progress for the existing
                                // watchdog. Remote confirmation is sent on output.
                                if(epoch.markRecoveryKeySubmitted(unit.epoch,unit.frame.id))awaitingKey=false
                            }
                        }
                        } finally {unit.close()}
                    }
                } catch(e:Exception) { workerError("input",e) }
            }
            ready=true
            val assembler=if(legacy) Assembler(12_000_000L) else null
            val buffer=ByteArray(Wire.MTU)
            val packet=DatagramPacket(buffer,buffer.size)
            var waitingKey=true
            var config=ByteArray(0)
            var lastRequest=0L
            var firstRecovery=true
            var pendingResync=true
            var lastLog=SystemClock.elapsedRealtime()
            var networkLoss=false
            var pressure=false
            var repairedWindow=0L
            var feedbackSequence=0L
            val nativeLossReasons=LongArray(4)
            var socketDrops:Long?=null
            var socketBuffer:Long?=null
            var fullBatches=0L
            var fastRecovery=0L
            var dependencyDiscard=0L
            val nativeTiming=LongArray(16){-1L}
            var maxArrivalGapUs=0L;var maxPtsGapUs=0L;var rxKeys=0;var idrRequests=0
            var lastRepaired=0
            var previousPoolStats=rxPool.stats()
            var previousArrivalUs=0L
            var previousSourceUs=-1L
            var jitterUs=0.0
            // A network gap only invalidates frames AFTER the gap. Already assembled references
            // are still valid; keep them, then resume at the next random access unit.
            fun consumeInputReset() {
                if(epoch.consume()) {
                    waitingKey=true;invalidateKeyRecovery();pendingResync=true;firstRecovery=true;pressure=true
                }
            }
            fun recover() {
                synchronized(epoch) {
                    consumeInputReset()
                    if(!waitingKey || queue.isNotEmpty()) {
                        epoch.advance();clearQueue();firstRecovery=true
                    }
                    waitingKey=true;invalidateKeyRecovery();pendingResync=true
                }
            }
            fun networkGap(keepLtr:Boolean=false) {
                synchronized(epoch) {
                    consumeInputReset()
                    if(!waitingKey)firstRecovery=true
                    waitingKey=true;invalidateKeyRecovery(keepLtr);pendingResync=true;networkLoss=spec.transport!="tcp"
                }
            }
            var lastSourceDrops=sourceDrops
            fun accept(frame:VideoAccessUnit?) {
                if(frame==null) return
                var transferred=false
                try {
                synchronized(epoch) {
                consumeInputReset()
                received.incrementAndGet()
                receivedSequence++;lastRxMs=SystemClock.elapsedRealtime()
                val now=System.nanoTime()
                if(frame.ptsUs>previousSourceUs && previousSourceUs>0) {
                    maxArrivalGapUs=maxOf(maxArrivalGapUs,now/1000-previousArrivalUs)
                    maxPtsGapUs=maxOf(maxPtsGapUs,frame.ptsUs-previousSourceUs)
                    val d=abs((now/1000-previousArrivalUs)-(frame.ptsUs-previousSourceUs)).coerceAtMost(1_000_000L)
                    jitterUs+=(d-jitterUs)/16.0
                }
                previousArrivalUs=now/1000;previousSourceUs=frame.ptsUs
                val key=frame.flags and Wire.KEY!=0
                if(key)rxKeys++
                if(frame.flags and Wire.DISCONTINUITY!=0){if(!key){recover();return};if(!waitingKey)recover() else pendingResync=true}
                val payload=if(key && frame.flags and Wire.CONFIG!=0) {
                    val split=frame.keyParts()
                    if(split==null) { recover(); return }
                    if(split.config.isNotEmpty()) config=split.config
                    split.picture
                } else frame.data
                if(key && (waitingKey || pendingResync) && !NalContinuity.usable(spec.codec,payload,config)){recover();return}
                if(waitingKey && !key && spec.ltrExtended && ltr?.expired(SystemClock.elapsedRealtime())==true){recover();return}
                val ltrRecovery=waitingKey && !key && ltr?.candidate(payload,frame.ptsUs,epoch.get())==true
                if(waitingKey && !key && !ltrRecovery) { waitingDrops.incrementAndGet();return }
                if(!key && !ltrRecovery && ltr?.healthy(payload,frame.ptsUs,epoch.get())==false){recover();return}
                val unit=DecodeUnit(frame,payload,config,now,epoch.get(),key&&pendingResync,now-frame.assemblyAgeUs*1000L,ltrRecovery)
                if(!queue.offer(unit)) {
                    overload.incrementAndGet(); pressure=true; recover()
                    if(!key || !queue.offer(unit.copy(epoch=epoch.get(),resync=true))) return
                }
                transferred=true
                if(key)ltr?.key(config,payload,frame.ptsUs,epoch.get())
                if(key || ltrRecovery) {
                    waitingKey=false;pendingResync=false;firstRecovery=true
                    if(confirmRecoveryAtDecoder) {
                        if(awaitingKey)epoch.queueRecoveryKey(frame.id)
                    } else awaitingKey=false
                }
                }
                } finally {if(!transferred)frame.close()}
            }
            fun consumeLegacy() {
                val a=assembler ?: return
                if(a.consumeLoss()) { losses.incrementAndGet();networkGap() }
                val n=a.repaired-lastRepaired;lastRepaired=a.repaired
                repairs.addAndGet(n);repairedWindow+=n
            }
            var lastNativeId:Int?=null
            // A native expiry may be reported before a complete successor is available.
            var pendingGapAt=-1L
            while(active.get() && workers.get()) {
                if(recoveryRequested.getAndSet(false))recover()
                synchronized(epoch) { consumeInputReset() }
                val now=SystemClock.elapsedRealtime()
                val retryMs=when { spec.transport=="tcp"->750L;spec.isNativeUdp->600L;else->300L }
                synchronized(epoch) {
                    consumeInputReset()
                    if(ltr?.expired(now)==true){
                        recover();lastRequest=0L;networkLoss=true
                    }
                    val ask=waitingKey && ltr?.waiting()!=true && (lastRequest==0L || now-lastRequest>=retryMs ||
                        (!spec.isNativeUdp && firstRecovery && (spec.transport=="legacy" || now-lastRequest>=250L)))
                    if(ask || networkLoss || pressure) {
                        // UDP retries are bounded; parity/pressure feedback remains immediate.
                        requestKey(networkLoss,ask,pressure,false,if(spec.isNativeUdp)recoveryId else 0L,false)
                        if(ask){firstRecovery=false;lastRequest=now;idrRequests++}
                        networkLoss=false;pressure=false
                    }
                }
                if(now-lastLog>=1000) {
                    native?.let { n ->
                        val stat=n.takeStats()
                        // Fast native feedback owns recovery; telemetry must not trigger resync.
                         if(stat[0]>0)losses.addAndGet(stat[0].toInt())
                        repairs.addAndGet(stat[1].toInt());repairedWindow+=stat[1]
                        packets.addAndGet(stat[2].toInt());invalid.addAndGet(stat[3].toInt())
                    for(i in nativeLossReasons.indices) nativeLossReasons[i]+=stat.getOrElse(i+4){0L}
                    stat.getOrNull(8)?.takeIf { it>=0 }?.let { socketDrops=(socketDrops ?: 0L)+it }
                    stat.getOrNull(9)?.takeIf { it>0 }?.let { socketBuffer=it }
                    fullBatches+=stat.getOrElse(10){0L}
                    fastRecovery+=stat.getOrElse(38){0L}
                    dependencyDiscard+=stat.getOrElse(39){0L}
                    for(i in nativeTiming.indices){
                        val v=stat.getOrNull(i+11)?.takeIf { it>=0 } ?: continue
                        nativeTiming[i]=when(i){
                            3,4,5,6,9,15 -> maxOf(0L,nativeTiming[i])+v
                            11,13 -> if(nativeTiming[i]<0)v else nativeTiming[i]
                            12,14 -> v
                            else -> maxOf(nativeTiming[i],v)
                        }
                    }
                    }
                    val elapsed=(now-lastLog).coerceAtLeast(1)
                    val rx=received.getAndSet(0);val sub=submitted.getAndSet(0);val dec=decoded.getAndSet(0);val r=released.getAndSet(0)
                    val ms=receiveToReleaseUs.getAndSet(0);val d=decodeTimeUs.getAndSet(0)
                    val enc=encodeTimeUs.getAndSet(0);val en=encodeSamples.getAndSet(0)
                    val end=e2eUs.getAndSet(0);val endN=e2eSamples.getAndSet(0)
                    val senderDrop=(sourceDrops-lastSourceDrops).coerceAtLeast(0);lastSourceDrops=sourceDrops
                    val waitDrop=waitingDrops.getAndSet(0)
                    val lost=losses.getAndSet(0);val fix=repairs.getAndSet(0);val drop=dropped.getAndSet(0);val over=overload.getAndSet(0)
                    fun avg(sum:Long,n:Int)=if(n>0) "${sum/n/1000} мс" else "—"
                    val mode=when(spec.transport){"native"->"Adaptive RTP/RS";"native_smooth"->"RTP Smooth";"tcp"->"TCP";else->"UDP XOR"}
                    val text="$mode | RX ${rx*1000/elapsed} / IN ${sub*1000/elapsed} / Surface ${r*1000/elapsed} FPS\n"+
                        "Кодер ${avg(enc,en)} · декодер ${avg(d,r)} · RX→Surface ${avg(ms,r)}\n"+
                        "Оценка захват→Surface ${avg(end,endN)} · RTT ${if(clockRttUs>=0) "${clockRttUs/1000} мс" else "—"}\n"+
                        "Потери $lost · FEC $fix · пропуск $drop · очередь $over · джиттер ${(jitterUs/1000).toInt()} мс\n"+
                        "Битрейт ${actualBitrate/1000000.0} Мбит/с · sender drop $senderDrop · ожидание IDR $waitDrop"
                    val packetCount=packets.getAndSet(0);val invalidCount=invalid.getAndSet(0)
                    // A count accumulated across quiet periods is not congestion. Keep hard loss immediate.
                    if(spec.isNativeUdp){
                        val feedback=VideoLinkFeedback(++feedbackSequence,packetCount,repairedWindow,nativeTiming[9].coerceAtLeast(0),nativeLossReasons[0],socketDrops ?: 0L,fullBatches,nativeTiming[7].coerceAtLeast(0),nativeTiming[6].coerceAtLeast(0),over)
                        reportLink(feedback)
                    }
                    repairedWindow=0L
                    // Report repeated loss to bitrate adaptation separately from IDR.
                    // A missing frame can require recovery without saturating the LAN.
                    // Native losses are already reported immediately above. Avoid counting them twice.
                    if(legacy && lost>=2 && lost.toLong()*100 >= 3L*(rx.toLong()+lost)) requestKey(true,false,false,true,0L,false)
                    val reasons=List<Double?>(4){ i -> if(spec.isNativeUdp) nativeLossReasons[i].toDouble() else null } +
                        (if(spec.isNativeUdp) listOf(socketDrops?.toDouble(),socketBuffer?.toDouble(),fullBatches.toDouble()) else listOf(null,null,null))
                    socketDrops=socketDrops?.let { 0L };fullBatches=0L
                    nativeLossReasons.fill(0)
                    val timing=List<Double?>(nativeTiming.size){ i ->
                        nativeTiming[i].takeIf { spec.isNativeUdp&&it>=0 }?.let {
                            when(i){0,1,2,8 -> it/1000.0;15 -> it*8.0/(elapsed*1000.0);else -> it.toDouble()}
                        }
                    }
                    val frameTiming=listOf(maxArrivalGapUs/1000.0,if(legacy)null else maxPtsGapUs/1000.0,rxKeys.toDouble(),idrRequests.toDouble())
                    nativeTiming.fill(-1);maxArrivalGapUs=0;maxPtsGapUs=0;rxKeys=0;idrRequests=0
                    android.util.Log.i("UDP-RDP",text.replace('\n',' ')+" submitted=$sub decoded=$dec packets=$packetCount invalid=$invalidCount")
                    fun value(sum:Long,n:Int):Double?=if(n>0) sum.toDouble()/n/1000.0 else null
                    val poolStats=rxPool.stats()
                    val renderStats=renderTiming.snapshot()
                    if((renderStats.getOrNull(12) ?: 0.0)>=98.0 && (renderStats.getOrNull(8) ?: 0.0)>=20.0)reliableCallbacks=true
                    report(text,elapsed,listOf(
                        rx*1000.0/elapsed,sub*1000.0/elapsed,r*1000.0/elapsed,
                        value(enc,en),value(d,r),value(ms,r),value(end,endN),
                        clockRttUs.takeIf { it>=0 }?.let { it/1000.0 },
                        lost.toDouble(),fix.toDouble(),drop.toDouble(),over.toDouble(),if(legacy) null else jitterUs/1000.0,
                        actualBitrate.takeIf { it>0 }?.let { it/1000000.0 },senderDrop.toDouble(),waitDrop.toDouble(),
                        dec*1000.0/elapsed,if(legacy) null else packetCount.toDouble(),if(legacy) null else invalidCount.toDouble()
                    )+senderStats+reasons+timing+frameTiming+pacingTiming.snapshot()+renderStats.take(12)+listOf(
                        alignedFrames.getAndSet(0).toDouble(),currentRefreshRate.toDouble().takeIf { it.isFinite() && it>0 },
                        if(spec.isNativeUdp)fastRecovery.toDouble() else null,
                        if(spec.isNativeUdp)dependencyDiscard.toDouble() else null,
                        audioMissing.getAndSet(0).toDouble(),audioPartial.getAndSet(0).toDouble(),
                        audioDiscard.getAndSet(0).toDouble(),audioFlushes.getAndSet(0).toDouble(),
                        audioQueuePeak.getAndSet(0)/48.0,0.0,
                        if(audioWanted)audioRate.get().toDouble() else null,
                        if(legacy)null else (poolStats.allocated-previousPoolStats.allocated).toDouble(),
                        if(legacy)null else (poolStats.reused-previousPoolStats.reused).toDouble(),
                        if(legacy)null else poolStats.cachedBytes/1024.0,
                        directFrames.getAndSet(0).toDouble(),timedFrames.getAndSet(0).toDouble(),
                        0.0,sourceCadence.get().takeIf{it>0}?.toDouble())+renderStats.drop(12)+listOf(
                        audioUnderruns.getAndSet(0).toDouble(),audioReordered.getAndSet(0).toDouble(),
                        audioLate.getAndSet(0).toDouble(),audioConcealed.getAndSet(0).toDouble(),
                        audioTrackPeak.getAndSet(0)/48.0,
                        audioTrackBuffer.get().takeIf{it>0}?.toDouble(),
                        audioTrackPerformance.get().takeIf{audioWanted}?.toDouble(),
                        audioRateSupported.get().takeIf{audioWanted}?.toDouble(),
                        sessionAudio.audioMinTrack.getAndSet(Int.MAX_VALUE).takeIf{it!=Int.MAX_VALUE && audioWanted}?.div(48.0),
                        sessionAudio.audioRxGapUs.getAndSet(0).takeIf{audioWanted && it>0}?.div(1000.0),
                        sessionAudio.audioRenderGapUs.getAndSet(0).takeIf{audioWanted && it>0}?.div(1000.0),
                        sessionAudio.audioTargetFrames.get().takeIf{audioWanted && it>0}?.div(48.0),
                        sessionAudio.audioSoftRate.get().takeIf{audioWanted}?.toDouble(),
                        sessionAudio.audioStarveFrames.getAndSet(0).toDouble(),
                        sessionAudio.audioBudgetFrames.get().takeIf{audioWanted && it>0}?.div(48.0),
                        sessionAudio.audioStartCount.getAndSet(0).toDouble()))
                    previousPoolStats=poolStats
                    fastRecovery=0;dependencyDiscard=0
                    lastLog=now
                }
                val n=native
                if(n!=null) {
                    val frame=n.receivePooled(rxPool)
                    val feedback=n.takeFeedback()
                    val lost=(feedback ushr 32).toInt()
                    val fixed=feedback and 0xffffffffL
                    if(fixed>0){repairs.addAndGet(fixed.toInt());repairedWindow+=fixed}
                    if(lost>0)losses.addAndGet(lost)
                    if(lost>0 || pendingGapAt>=0L){
                        synchronized(epoch) {
                            consumeInputReset()
                            val previous=lastNativeId
                            val gapNow=SystemClock.elapsedRealtime()
                            // Count native tail recovery once, even when no AU was returned.
                            // A ready successor can still prove the gap within the original LTR deadline.
                            val tailMs=if(lost==1 && pendingGapAt<0L)n.tailWaitMs else 0L
                            val gapStart=if(pendingGapAt>=0L)pendingGapAt else gapNow-tailMs
                            val eligible=spec.ltr && !waitingKey && previous!=null && ltr?.canRecover()==true &&
                                (frame!=null || LtrRecovery.canWaitForSuccessor(tailMs))
                            // Ordinary real loss keeps the isolated-gap policy.
                            // Only a negotiated exact local series may skip several IDs.
                            val localSeriesAt=if(eligible && spec.isNativeUdp && !usbSession &&
                                pendingGapAt<0L && frame!=null && previous!=null &&
                                LtrRecovery.exactLocalSeries(spec.ltrExtended,lost,previous,frame.id,frame.flags)) gapNow else null
                            val action=if(localSeriesAt!=null)LtrRecovery.GapAction.TRY
                            else if(spec.isNativeUdp && !usbSession && spec.ltr)
                                LtrRecovery.nativeGap(lost,frame!=null,eligible,gapNow,pendingGapAt)
                            else if(lost>0 && frame!=null && eligible && lost==1)
                                LtrRecovery.GapAction.TRY
                            else LtrRecovery.GapAction.IDR
                            if(action==LtrRecovery.GapAction.WAIT) {
                                pendingGapAt=gapStart
                            } else {
                                val lossAt=localSeriesAt ?: gapStart
                                val totalLost=lost+if(pendingGapAt>=0L)1 else 0
                                pendingGapAt=-1L
                                val started=action==LtrRecovery.GapAction.TRY && frame!=null && previous!=null &&
                                    frame.id-previous==(if(localSeriesAt!=null)totalLost+1 else 2) && frame.flags and (Wire.KEY or Wire.CONFIG or Wire.DISCONTINUITY)==0 &&
                                    ltr?.beginGap(frame.data,epoch.get(),gapNow,lossAt,if(localSeriesAt!=null)totalLost else 1)==true
                                networkGap(started)
                                if(started)ltr?.remoteAnchor()?.let(requestRemoteLtr)
                                if(spec.ltr)reportRemoteLtr("LTR real gap: lost=$totalLost; successor=${frame?.id}; previous=$previous; action=$action; attempted=$started; waitMs=${gapNow-lossAt}")
                                if(frame==null)lastNativeId=null
                            }
                        }
                    }
                    if(frame!=null)lastNativeId=frame.id
                    accept(frame)
                } else {
                    val a=assembler ?: break
                    val socket=s ?: break
                    packet.length=buffer.size
                    var frame:Frame?=null
                    try {
                        socket.receive(packet)
                        if(packet.address==host) Wire.part(buffer,packet.length)?.let { frame=a.push(it) }
                    } catch(_:SocketTimeoutException) {}
                    consumeLegacy();accept(frame?.let{VideoAccessUnit.legacy(it)})
                    while(true) {
                        val next=a.poll();consumeLegacy();accept(next?.let{VideoAccessUnit.legacy(it)})
                        if(next==null) break
                    }
                }
            }
        } catch(e:Exception) { if(active.get() && workers.get()) { android.util.Log.e("UDP-RDP","Video setup/receive: $decoderInfo",e);error(e) } }
        catch(e:LinkageError) { if(active.get() && workers.get()) error(e) }
        finally {
            ready=false;workers.set(false);video?.close();nativeHandle=null;native?.close();clearQueue()
            inputThread?.join(1500)
            clearQueue()
            // A stuck driver retains ownership until the codec call actually returns.
            // close() bounds the lifecycle executor's wait independently.
            if(inputThread?.isAlive==true)inputThread?.join()
            runCatching { decoder?.stop() };runCatching { decoder?.release() }
            runCatching { callbackThread?.quitSafely();callbackThread?.join(500) }
        }
    }

}

/** Thread-safe one-second diagnostic windows; callback time is not a panel timestamp. */
private class RenderTiming {
    private var previous=0L
    private val gaps=LongSampleWindow()
    private val waits=LongSampleWindow()
    private var lateCount=0
    @Synchronized fun reset(){previous=0;gaps.clear();waits.clear();lateCount=0}
    @Synchronized fun add(ns:Long,wait:Long?=null,late:Boolean=false) {
        if(ns<=0)return
        if(previous>0 && ns>previous && gaps.size<1024)gaps.add(ns-previous)
        if(ns>previous)previous=ns
        if(wait!=null && waits.size<1024)waits.add(wait)
        if(late)lateCount++
    }
    @Synchronized fun snapshot():List<Double?> {
        gaps.sort();waits.sort()
        fun percentile(values:LongSampleWindow,p:Int):Double?=values.percentile(p)?.div(1_000_000.0)
        val result=listOf(percentile(gaps,50),percentile(gaps,95),percentile(gaps,99),percentile(waits,95),lateCount.toDouble())
        gaps.clear();waits.clear();lateCount=0
        return result
    }
}
