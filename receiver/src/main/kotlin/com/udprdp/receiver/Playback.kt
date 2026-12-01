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
import android.os.Process
import kotlin.concurrent.thread
import kotlin.math.abs

class Playback(private val spec:StreamSpec,private val surface:Surface,private val host:InetAddress,
    private val low:Boolean,allowAudio:Boolean,private val balanced:Boolean,private val refreshRate:Float,
    private val requestKey:(Boolean,Boolean,Boolean,Boolean)->Unit,private val report:(String,Long,List<Double?>)->Unit,
    private val compatibility:Boolean=false,private val preferredDecoder:String?=null,
    private val displayRefresh:()->Float={refreshRate},private val error:(Throwable)->Unit) {
    private val active=AtomicBoolean(false)
    private val renderLock=Any()
    @Volatile var ready=false; private set
    @Volatile var decoderInfo=""; private set
    @Volatile private var firstFrameReleased=false
    @Volatile var lastFrameReleasedMs=0L;private set
    @Volatile var receivedSequence=0L;private set
    @Volatile var workingDecoder="";private set
    private var configuredDecoder=""
    private var decoderLowLatency=false
    private var inlineConfig=compatibility
    private val recoveryRequested=AtomicBoolean(false)
    fun requestRecovery() { recoveryRequested.set(true) }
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
    private data class DecoderHints(val name:String,val priority:Boolean,val rate:Boolean,val lowLatency:Boolean,val inputSize:Boolean)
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
        val modes=if(compatibility) listOf(conservative,minimal) else listOf(full,full.copy(name="no-low-latency",lowLatency=false),conservative,minimal)
        val failures=ArrayList<String>()
        var cause:Exception?=null
        for(info in candidates) {
            val preferredParts=preferredDecoder?.split("|").orEmpty()
            val orderedModes=modes.sortedByDescending { info.name==preferredParts.getOrNull(0) && it.name==preferredParts.getOrNull(1) }
            for(hints in orderedModes.distinctBy { listOf(it.priority,it.rate,it.lowLatency,it.inputSize) }) {
                check(active.get() && surface.isValid) { "Поверхность декодера недоступна" }
                val format=MediaFormat.createVideoFormat(spec.codec,spec.width,spec.height).apply {
                    if(hints.priority) setInteger(MediaFormat.KEY_PRIORITY,0)
                    if(hints.rate) {
                        setInteger(MediaFormat.KEY_FRAME_RATE,spec.fps)
                        setInteger(MediaFormat.KEY_OPERATING_RATE,spec.fps)
                    }
                    if(hints.inputSize) setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,maxOf(1024*1024,spec.width*spec.height))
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
                    decoderInfo="${info.name}; mode=${hints.name}; low=${hints.lowLatency}; ${spec.width}x${spec.height}/${spec.fps}; inlineCsd=$inlineConfig; refresh=$refreshRate; pacing=$balanced; fastPtsBudgetMs=12; interactiveMicroPacing=${!balanced && low && spec.isNativeUdp && spec.fps>=50}; advertisedLowLatency=$decoderLowLatency"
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
        set(value) {
            if(field==value)return
            field=value
            lifecycle.execute { if(active.get())syncAudio() }
        }
    private val audioRunning=AtomicBoolean(false)
    @Volatile var clockOffsetUs:Long?=null
    @Volatile var clockRttUs:Long=-1
    @Volatile var actualBitrate=0
    @Volatile var sourceDrops=0
    @Volatile var senderStats:List<Double?> = List(8){null}
    @Volatile private var video:DatagramSocket?=null
    @Volatile private var audio:DatagramSocket?=null
    private val audioMissing=AtomicInteger()
    private val audioPartial=AtomicInteger()
    private val audioDiscard=AtomicInteger()
    private val audioFlushes=AtomicInteger()
    private val audioQueuePeak=AtomicInteger()
    private val audioRate=AtomicInteger(48000)
    private val audioUnderruns=AtomicInteger()
    private val audioReordered=AtomicInteger()
    private val audioLate=AtomicInteger()
    private val audioConcealed=AtomicInteger()
    private val audioTrackPeak=AtomicInteger()
    private val audioTrackBuffer=AtomicInteger()
    private val audioTrackPerformance=AtomicInteger()
    private val audioRateSupported=AtomicInteger()
    private var vt:Thread?=null
    private var at:Thread?=null
    private val vsync=AtomicLong()
    @Volatile private var currentRefreshRate=refreshRate
    private var lastRefreshCheck=0L
    private val main=Handler(Looper.getMainLooper())
    private val frameCallback=object:Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos:Long) {
            if(active.get()) {
                if(frameTimeNanos-lastRefreshCheck>=250_000_000L) {
                    lastRefreshCheck=frameTimeNanos
                    currentRefreshRate=runCatching { displayRefresh() }.getOrDefault(currentRefreshRate)
                }
                vsync.set(frameTimeNanos)
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }
    fun start() {
        active.set(true)
        if(balanced) main.post { if(active.get()) Choreographer.getInstance().postFrameCallback(frameCallback) }
        lifecycle.execute {
            if(!active.get())return@execute
            if(Build.VERSION.SDK_INT>=30)runCatching { surface.setFrameRate(if(balanced)0f else spec.fps.toFloat(),Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE) }
            vt=thread(name="video-decode") { videoLoop() }
            syncAudio()
        }
    }
    private fun syncAudio() {
        if(!active.get() || !audioWanted) {
            audioRunning.set(false);audio?.close()
            at?.join();at=null
        } else if(at?.isAlive!=true) {
            audioRunning.set(true)
            at=thread(name="audio-playback") { audioLoop() }
        }
    }
    // SurfaceHolder requires that no further rendering happen after surfaceDestroyed.
    // Wait only for an in-flight render submission, never for worker shutdown on UI.
    fun detachSurface() { active.set(false);synchronized(renderLock) {} }
    fun close(after:()->Unit={}) {
        active.set(false);ready=false;audioRunning.set(false);video?.close();audio?.close()
        main.post { Choreographer.getInstance().removeFrameCallback(frameCallback) }
        lifecycle.execute {
            // Joining is off the UI thread. The worker releases its own codec
            // only after input/output threads have exited.
            syncAudio();vt?.join();vt=null
            after()
        }
    }
    private data class DecodeUnit(val frame:VideoAccessUnit,val payload:ByteBuffer,val config:ByteArray,val arrivalNs:Long,val epoch:Int,val resync:Boolean=false):AutoCloseable {
        override fun close(){frame.close()}
    }
    private data class Meta(val arrivalNs:Long,val sourcePtsUs:Long,val encodeUs:Int,val epoch:Int)
    private fun videoLoop() {
        var decoder:MediaCodec?=null
        var native:NativeVideo?=null
        var inputThread:Thread?=null
        var outputThread:Thread?=null
        var callbackThread:HandlerThread?=null
        val workers=AtomicBoolean(true)
        val epoch=DecodeRecoveryGate()
        val legacy=spec.transport=="legacy"
        val queue=ArrayBlockingQueue<DecodeUnit>(if(!legacy && spec.fps>=50)6 else 4)
        val rxPool=VideoBufferPool(maxCachedBytes=12*1024*1024,maxCached=10)
        fun clearQueue(){
            val removed=ArrayList<DecodeUnit>(6);queue.drainTo(removed);removed.forEach{it.close()}
        }
        val period=1_000_000_000L/spec.fps
        val budget=PipelineBudget(spec.fps)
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
        val renderTiming=RenderDiagnostics(512)
        val pacingTiming=RenderTiming()
        val alignedFrames=AtomicInteger()
        val slotDrops=AtomicInteger() // legacy diagnostic: no speculative slot drops
        val directFrames=AtomicInteger()
        val timedFrames=AtomicInteger()
        val slotBypasses=AtomicInteger()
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
            val s=if(legacy) Wire.socket(Wire.VIDEO).apply { soTimeout=2; receiveBufferSize=2*1024*1024 } else null
            video=s
            if(!legacy) native=NativeVideo.open(host,spec,true)
            if(!active.get()) return
            val d=openDecoder();decoder=d
            // Keep codec events off the UI thread, and match them to the
            // submitted decoder PTS (not callback arrival order).
            val events=HandlerThread("video-render-events",Process.THREAD_PRIORITY_DISPLAY).apply { start() }
            callbackThread=events
            runCatching {
                d.setOnFrameRenderedListener({ _, ptsUs, nanoTime ->
                    renderTiming.rendered(ptsUs,nanoTime,System.nanoTime())
                },Handler(events.looper))
            }
            val inputTimes=HashMap<Long,Long>()
            outputThread=thread(name="video-render") {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
                val out=MediaCodec.BufferInfo()
                val pacer=FramePacer(spec.fps,refreshRate)
                val slots=RenderSlotGate()
                val interactive=InteractivePacer(spec.fps)
                var pacedEpoch=-1
                var pacedSerial=-1
                var lastHint=0f
                var candidateHint=0f
                var candidateSince=0L
                var lastHintAt=0L
                var previousRefresh=refreshRate
                try {
                    while(active.get() && workers.get()) {
                        var worked=false
                        data class Picture(val index:Int,val pts:Long,val meta:Meta,val inputNs:Long?,val serial:Int)
                        val picture=synchronized(codecLock) {
                            var latest=d.dequeueOutputBuffer(out,0)
                            if(latest>=0) {
                                worked=true
                                var pts=out.presentationTimeUs
                                var meta=metadata.remove(pts)
                                var inputNs=inputTimes.remove(pts)
                                decoded.incrementAndGet()
                                // Drop only already-decoded pictures, never encoded references.
                                var skip=0
                                while(skip++<3 && (meta==null || meta!!.epoch!=epoch.get() || System.nanoTime()-meta!!.arrivalNs>catchUpAgeNs)) {
                                    val next=d.dequeueOutputBuffer(out,0)
                                    if(next<0) break
                                    if(meta?.epoch==epoch.get() && pacedEpoch==epoch.get())renderTiming.ready(System.nanoTime())
                                    d.releaseOutputBuffer(latest,false); dropped.incrementAndGet()
                                    latest=next; pts=out.presentationTimeUs
                                    meta=metadata.remove(pts);inputNs=inputTimes.remove(pts)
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
                        if(picture!=null) {
                                    val latest=picture.index;val pts=picture.pts;val m=picture.meta;val inputNs=picture.inputNs
                                    val now=System.nanoTime()
                                    if(pacedEpoch!=m.epoch || pacedSerial!=picture.serial) {
                                        pacer.reset();slots.reset();interactive.reset();pacingTiming.reset();renderTiming.reset()
                                        candidateHint=0f;candidateSince=now;pacedEpoch=m.epoch;pacedSerial=picture.serial
                                    }
                                    val sourcePts=if(m.sourcePtsUs>0) m.sourcePtsUs else pts
                                    val offsetForPacing=clockOffsetUs
                                    val captureAge=if(offsetForPacing!=null && clockRttUs in 0..50_000L && m.sourcePtsUs>0 && m.encodeUs>=0)
                                        now/1000-(m.sourcePtsUs+offsetForPacing) else -1L
                                    // Only bypass extra pacing when we have a credible old
                                    // capture timestamp or a locally delayed decoder output.
                                    val late=captureAge in 75_000L..2_000_000L || now-m.arrivalNs>=35_000_000L
                                    renderTiming.ready(now)
                                    val hz=currentRefreshRate
                                    if(!previousRefresh.isFinite() || !hz.isFinite() || abs(hz-previousRefresh)>0.5f) {
                                        slots.reset();previousRefresh=hz
                                    }
                                    pacer.updateRefreshRate(hz)
                                    // Fast sources use bounded PTS timing rather than
                                    // always-direct release or a second software VSync slot.
                                    // Film sources may still use the real display phase.
                                    val timing=PlaybackTimingPolicy.choose(spec.fps,pacer.estimatedFps,
                                        decoderLowLatency,vsync.get(),budget.pacingBudget(captureAge,now-m.arrivalNs))
                                    val phase=timing.phaseNs
                                    val remaining=timing.budgetNs
                                    // A negotiated 60 fps is a ceiling, not the actual source cadence.
                                    val slowSource=pacer.estimatedFps in 20f..35f
                                    val usePtsPacing=balanced || (low && spec.isNativeUdp && slowSource)
                                    val proposed=pacer.target(now,sourcePts,phase,usePtsPacing,late,remaining)
                                    val microPacing=!usePtsPacing && low && spec.isNativeUdp && spec.fps>=50
                                    if(!microPacing)interactive.reset()
                                    val target=if(microPacing)interactive.target(now,sourcePts,remaining,late)
                                        else if(pacer.lastDirect || proposed<=now+1_000_000L)now
                                        else slots.resolveOrDirect(now,proposed,phase,hz,remaining)
                                    val timed=target>now+1_000_000L
                                    val conflict=!pacer.lastDirect && proposed>now+1_000_000L && slots.lastConflictBypassed
                                    sourceCadence.set(pacer.estimatedFps.toInt())

                                    if(balanced || (low && spec.isNativeUdp)) {
                                        val hint=pacer.estimatedFps
                                        if(hint!=candidateHint) { candidateHint=hint;candidateSince=now }
                                        // Don't withdraw a stable hint on a transient cadence
                                        // outlier, and don't repeatedly switch refresh modes.
                                        if(Build.VERSION.SDK_INT>=30 && hint>0f && hint!=lastHint &&
                                            now-candidateSince>=1_000_000_000L && now-lastHintAt>=2_000_000_000L) {
                                            lastHint=hint;lastHintAt=now
                                            main.post { if(active.get() && surface.isValid)runCatching {
                                                if(Build.VERSION.SDK_INT>=31)surface.setFrameRate(hint,Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
                                                else surface.setFrameRate(hint,Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                                                android.util.Log.i("UDP-RDP","Source cadence=$hint; display=$currentRefreshRate; adaptive pacing")
                                            } }
                                        }
                                    }
                                    val didRelease=synchronized(codecLock) {
                                        if(picture.serial!=codecSerial)false // flush already reclaimed the index
                                        else if(m.epoch!=epoch.get() || !active.get() || !workers.get()) {
                                            d.releaseOutputBuffer(latest,false);dropped.incrementAndGet();false
                                        } else {
                                            synchronized(renderLock) {
                                                if(!active.get() || !surface.isValid) {
                                                    d.releaseOutputBuffer(latest,false);dropped.incrementAndGet();false
                                                } else {
                                                    renderTiming.schedule(pts,now,target,recordReady=false)
                                                    if(timed)d.releaseOutputBuffer(latest,target) else d.releaseOutputBuffer(latest,true)
                                                    true
                                                }
                                            }
                                        }
                                    }
                                    inputThread?.let { LockSupport.unpark(it) }
                                    if(!didRelease)continue
                                    renderTiming.released(System.nanoTime())
                                    if(timed)timedFrames.incrementAndGet() else directFrames.incrementAndGet()
                                    if(conflict)slotBypasses.incrementAndGet()
                                    pacingTiming.add(if(timed)target else now,if(timed)target-now else 0L,pacer.lastBypassed || conflict)
                                    if(timed && pacer.lastAligned && target==proposed)alignedFrames.incrementAndGet()
                                    firstFrameReleased=true
                                    lastFrameReleasedMs=SystemClock.elapsedRealtime()
                                    workingDecoder=configuredDecoder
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
                        if(!worked) LockSupport.parkNanos(1_000_000L)
                    }
                } catch(e:Exception) { workerError("output",e) }
            }
            inputThread=thread(name="video-input") {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
                var needKey=true
                var currentEpoch=-1
                var installedConfig=ByteArray(0)
                var lastPts=0L
                fun submit(data:ByteBuffer,flags:Int,pts:Long,unit:DecodeUnit,prefix:ByteArray?=null):Boolean {
                    val size=data.remaining()+(prefix?.size ?: 0)
                    val start=System.nanoTime()
                    val key=unit.frame.flags and Wire.KEY!=0
                    val wait=if(!legacy && spec.fps>=50) {
                        if(key)40_000_000L else 25_000_000L
                    } else period.coerceIn(8_000_000L,25_000_000L)
                    val deadline=if(!legacy && !key) minOf(start+wait,unit.arrivalNs+maxQueueAgeNs) else start+wait
                    while(active.get() && workers.get() && unit.epoch==epoch.get() && System.nanoTime()<deadline) {
                        var status=0
                        synchronized(codecLock) {
                            val index=if(unit.epoch==epoch.get())d.dequeueInputBuffer(0) else -1
                            if(index>=0) {
                                val input=d.getInputBuffer(index)
                                if(input==null || input.capacity()<size) {
                                    d.queueInputBuffer(index,0,0,pts,0); status=-1
                                } else {
                                    input.clear();if(prefix!=null)input.put(prefix);input.put(data.duplicate())
                                    if(flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                                        metadata[pts]=Meta(unit.arrivalNs,unit.frame.ptsUs,unit.frame.encodeUs,unit.epoch)
                                        inputTimes[pts]=System.nanoTime()
                                    }
                                    d.queueInputBuffer(index,0,size,pts,flags); status=1
                                    outputThread?.let { LockSupport.unpark(it) }
                                }
                            }
                        }
                        if(status!=0) return status>0
                        LockSupport.parkNanos(500_000L)
                    }
                    return false
                }
                fun recover(failedEpoch:Int) {
                    synchronized(epoch) {
                        if(epoch.fail(failedEpoch)) {
                            needKey=true;overload.incrementAndGet();clearQueue()
                        }
                    }
                }
                try {
                    while(active.get() && workers.get()) {
                        val unit=queue.poll(5,TimeUnit.MILLISECONDS) ?: continue
                        try {
                        if(unit.epoch!=epoch.get()) continue
                        val key=unit.frame.flags and Wire.KEY!=0
                        if(unit.epoch!=currentEpoch || unit.resync) {
                            if(!key) continue
                            synchronized(codecLock) {
                                if(unit.epoch!=epoch.get())return@synchronized
                                if(currentEpoch!=-1) { d.flush();codecSerial++ }
                                metadata.clear();inputTimes.clear()
                            }
                            if(unit.epoch!=epoch.get())continue
                            currentEpoch=unit.epoch; needKey=true;installedConfig=ByteArray(0)
                        }
                        if(needKey && !key) continue
                        if(!key && System.nanoTime()-unit.arrivalNs>maxQueueAgeNs) { recover(unit.epoch); continue }
                        // Metadata is bounded even when a vendor decoder silently swallows frames.
                        if(synchronized(codecLock) { metadata.size>=16 }) { recover(unit.epoch); continue }
                        val pts=maxOf(lastPts+1,if(unit.frame.ptsUs>0) unit.frame.ptsUs else unit.arrivalNs/1000)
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
                        submitted.incrementAndGet()
                        if(key) needKey=false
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
                    waitingKey=true;pendingResync=true;firstRecovery=true;pressure=true
                }
            }
            fun recover() {
                synchronized(epoch) {
                    consumeInputReset()
                    if(!waitingKey || queue.isNotEmpty()) {
                        epoch.advance();clearQueue();firstRecovery=true
                    }
                    waitingKey=true;pendingResync=true
                }
            }
            fun networkGap() {
                synchronized(epoch) {
                    consumeInputReset()
                    if(!waitingKey)firstRecovery=true
                    waitingKey=true;pendingResync=true;networkLoss=true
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
                receivedSequence++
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
                val payload=if(key && frame.flags and Wire.CONFIG!=0) {
                    val split=frame.keyParts()
                    if(split==null) { recover(); return }
                    if(split.config.isNotEmpty()) config=split.config
                    split.picture
                } else frame.data
                if(waitingKey && !key) { waitingDrops.incrementAndGet();return }
                val unit=DecodeUnit(frame,payload,config,now,epoch.get(),key&&pendingResync)
                if(!queue.offer(unit)) {
                    overload.incrementAndGet(); pressure=true; recover()
                    if(!key || !queue.offer(unit.copy(epoch=epoch.get(),resync=true))) return
                }
                transferred=true
                if(key) { waitingKey=false;pendingResync=false;firstRecovery=true }
                }
                } finally {if(!transferred)frame.close()}
            }
            fun consumeLegacy() {
                val a=assembler ?: return
                if(a.consumeLoss()) { losses.incrementAndGet();networkGap() }
                val n=a.repaired-lastRepaired;lastRepaired=a.repaired
                repairs.addAndGet(n);repairedWindow+=n
            }
            while(active.get() && workers.get()) {
                if(recoveryRequested.getAndSet(false))recover()
                synchronized(epoch) { consumeInputReset() }
                val now=SystemClock.elapsedRealtime()
                val ask=waitingKey && (firstRecovery || now-lastRequest>=300)
                if(ask || networkLoss || pressure) {
                    // Recovery and parity feedback are immediate. An isolated lost
                    // frame is not sufficient evidence of sustained congestion.
                    requestKey(networkLoss,ask,pressure,networkLoss)
                    if(ask){firstRecovery=false;lastRequest=now;idrRequests++}
                    networkLoss=false;pressure=false
                }
                if(now-lastLog>=1000) {
                    native?.let { n ->
                        val stat=n.takeStats()
                        if(stat[0]>0){losses.addAndGet(stat[0].toInt());networkGap()}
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
                    if(spec.isNativeUdp && FecPressurePolicy.alert(repairedWindow,packetCount))requestKey(false,false,false,true)
                    repairedWindow=0L
                    // Report repeated loss to bitrate adaptation separately from IDR.
                    // A missing frame can require recovery without saturating the LAN.
                    // Native losses are already reported immediately above. Avoid counting them twice.
                    if(legacy && lost>=2 && lost.toLong()*100 >= 3L*(rx.toLong()+lost)) requestKey(true,false,false,true)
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
                        audioQueuePeak.getAndSet(0)/48.0,slotDrops.getAndSet(0).toDouble(),
                        if(audioWanted)audioRate.get().toDouble() else null,
                        if(legacy)null else (poolStats.allocated-previousPoolStats.allocated).toDouble(),
                        if(legacy)null else (poolStats.reused-previousPoolStats.reused).toDouble(),
                        if(legacy)null else poolStats.cachedBytes/1024.0,
                        directFrames.getAndSet(0).toDouble(),timedFrames.getAndSet(0).toDouble(),
                        slotBypasses.getAndSet(0).toDouble(),sourceCadence.get().takeIf{it>0}?.toDouble())+renderStats.drop(12)+listOf(
                        audioUnderruns.getAndSet(0).toDouble(),audioReordered.getAndSet(0).toDouble(),
                        audioLate.getAndSet(0).toDouble(),audioConcealed.getAndSet(0).toDouble(),
                        audioTrackPeak.getAndSet(0)/48.0,
                        audioTrackBuffer.get().takeIf{it>0}?.toDouble(),
                        audioTrackPerformance.get().takeIf{audioWanted}?.toDouble(),
                        audioRateSupported.get().takeIf{audioWanted}?.toDouble()))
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
                    if(lost>0){losses.addAndGet(lost);networkGap()}
                    if(fixed>0){repairs.addAndGet(fixed.toInt());repairedWindow+=fixed}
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
            ready=false;workers.set(false);video?.close();native?.close();clearQueue()
            inputThread?.join();outputThread?.join()
            clearQueue()
            runCatching { decoder?.stop() };runCatching { decoder?.release() }
            runCatching { callbackThread?.quitSafely();callbackThread?.join() }
        }
    }
    private fun audioLoop() {
        var track:AudioTrack?=null
        try {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            val s=Wire.socket(Wire.AUDIO).apply { soTimeout=2; receiveBufferSize=32*1024 }
            audio=s
            if(!active.get() || !audioRunning.get()) { s.close(); return }
            val min=AudioTrack.getMinBufferSize(48000,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT)
            track=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(min,5760)).setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build()
            val t=track
            check(t.state==AudioTrack.STATE_INITIALIZED)
            runCatching { t.setBufferSizeInFrames(AudioQueuePolicy.TRACK_FRAMES) }
            audioTrackBuffer.set(t.bufferSizeInFrames)
            audioTrackPerformance.set(t.performanceMode)
            audioRateSupported.set(1)
            var written=0L
            var started=false
            var primeAt=0L
            var timeout=2
            val drift=AudioDriftGovernor()
            var rateSupported=true
            var lastDriftAt=0L
            fun setRate(rate:Int) {
                if(!rateSupported || audioRate.get()==rate)return
                val result=runCatching { t.setPlaybackRate(rate) }
                if(result.getOrNull()==AudioTrack.SUCCESS)audioRate.set(t.playbackRate)
                else { rateSupported=false;audioRateSupported.set(0) }
            }
            // One nonblocking owner; receive timeouts are short even with an empty
            // pending queue. Reorder slots and playout slots are preallocated.
            val capacity=8
            val slots=Array(capacity){ByteArray(Wire.MTU-16)}
            val lengths=IntArray(capacity)
            val discontinuities=BooleanArray(capacity)
            var head=0;var count=0;var offset=0;var pendingFrames=0
            var nextDiscontinuity=false;var fadeHead=false
            var lastLeft=0;var lastRight=0
            var reorder:AudioReorderBuffer?=null
            fun queued():Int=AudioQueuePolicy.queuedFrames(written,t.playbackHeadPosition)
            fun updatePeak(counter:AtomicInteger,q:Int) {
                while(true){val old=counter.get();if(q<=old||counter.compareAndSet(old,q))break}
            }
            fun peak() {
                val q=queued()
                updatePeak(audioTrackPeak,q)
                updatePeak(audioQueuePeak,q+pendingFrames+(reorder?.pendingFrames ?: 0))
            }
            fun removeHead() { head=(head+1)%capacity;count--;offset=0 }
            fun discardHead() {
                val frames=(lengths[head]-offset)/4
                pendingFrames-=frames;audioDiscard.addAndGet(frames);removeHead()
                fadeHead=true
            }
            fun enqueue(bytes:ByteArray,from:Int,length:Int) {
                val frames=length/4
                val reserve=reorder?.pendingFrames ?: 0
                while(count>0 && (count==capacity || queued()+pendingFrames+frames+reserve>AudioQueuePolicy.MAX_FRAMES))discardHead()
                if(queued()+pendingFrames+frames+reserve>AudioQueuePolicy.MAX_FRAMES) {
                    audioDiscard.addAndGet(frames);nextDiscontinuity=true;return
                }
                val tail=(head+count)%capacity
                bytes.copyInto(slots[tail],0,from,from+length)
                lengths[tail]=length;discontinuities[tail]=nextDiscontinuity;nextDiscontinuity=false
                count++;pendingFrames+=frames
                if(!started && primeAt==0L)primeAt=SystemClock.elapsedRealtimeNanos()
                peak()
            }
            fun pump() {
                while(count>0 && active.get() && audioRunning.get() && audioWanted) {
                    val remaining=lengths[head]-offset
                    val allowed=minOf(remaining,(AudioQueuePolicy.TRACK_FRAMES-queued()).coerceAtLeast(0)*4)
                    if(allowed==0)break
                    if(fadeHead || discontinuities[head]) {
                        AudioPcmFade.blend(slots[head],offset,remaining,lastLeft,lastRight)
                        fadeHead=false;discontinuities[head]=false
                    }
                    val n=t.write(slots[head],offset,allowed,AudioTrack.WRITE_NON_BLOCKING)
                    if(n<0)throw IllegalStateException("AudioTrack.write: $n")
                    if(n==0)break
                    check(n%4==0)
                    lastLeft=AudioPcmFade.sample(slots[head],offset+n-4)
                    lastRight=AudioPcmFade.sample(slots[head],offset+n-2)
                    offset+=n;written+=n/4;pendingFrames-=n/4
                    if(offset==lengths[head])removeHead()
                    else { audioPartial.incrementAndGet();break }
                }
                if(!started && written>0L &&
                    (queued()>=AudioQueuePolicy.PRIME_FRAMES || SystemClock.elapsedRealtimeNanos()-primeAt>=20_000_000L)) {
                    t.play();started=true
                }
                peak()
            }
            val b=ByteArray(Wire.MTU)
            val silence=ByteArray(960)
            val packet=DatagramPacket(b,b.size)
            val header=ByteBuffer.wrap(b)
            var underruns=t.underrunCount
            val order=AudioReorderBuffer(Wire.MTU-16,
                deliver={bytes,from,length -> pump();enqueue(bytes,from,length)},
                missing={missing ->
                    audioMissing.addAndGet(missing)
                    // Conceal only a bounded 5 ms gap; never accumulate a backlog
                    // or insert seconds of silence after a network interruption.
                    nextDiscontinuity=true
                    if(missing==1 && queued()+pendingFrames<480) {
                        enqueue(silence,0,silence.size)
                        audioConcealed.addAndGet(240)
                        nextDiscontinuity=true
                    }
                })
            reorder=order
            android.util.Log.i("UDP-RDP","AudioTrack rate=${t.sampleRate}; channels=${t.channelCount}; bufferFrames=${t.bufferSizeInFrames}; performance=${t.performanceMode}")
            while(active.get() && audioRunning.get() && audioWanted) {
                val now=SystemClock.elapsedRealtimeNanos()
                order.expire(now)
                pump()
                if(started && now-lastDriftAt>=20_000_000L) {
                    lastDriftAt=now
                    drift.sample(queued()+pendingFrames+order.pendingFrames)?.let{setRate(it)}
                }
                val currentUnderruns=t.underrunCount
                if(currentUnderruns>underruns) {
                    audioUnderruns.addAndGet(currentUnderruns-underruns)
                    nextDiscontinuity=true
                }
                underruns=currentUnderruns
                val nextTimeout=if(started || count>0 || order.pendingFrames>0 || written>0L)2 else 20
                if(timeout!=nextTimeout) { s.soTimeout=nextTimeout;timeout=nextTimeout }
                packet.length=b.size
                try { s.receive(packet) } catch(_:SocketTimeoutException) { continue }
                if(packet.address!=host || packet.length<=16 || (packet.length-16)%4!=0)continue
                header.clear()
                if(header.int!=Wire.MAGIC)continue
                val seq=header.int
                header.long // sender monotonic timestamp; sequence drives reordering
                when(order.offer(seq,b,16,packet.length-16,SystemClock.elapsedRealtimeNanos(),
                    (AudioQueuePolicy.MAX_FRAMES-queued()-pendingFrames).coerceAtLeast(0))) {
                    AudioReorderBuffer.Result.HELD -> audioReordered.incrementAndGet()
                    AudioReorderBuffer.Result.LATE -> audioLate.incrementAndGet()
                    else -> Unit
                }
                pump()
            }
        } catch(e:Exception) { if(active.get() && audioRunning.get() && audioWanted) android.util.Log.w("UDP-RDP","Audio playback",e) }
        finally { audio?.close();audio=null;audioRate.set(48000);audioTrackBuffer.set(0);runCatching { track?.stop() }; runCatching { track?.release() } }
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
