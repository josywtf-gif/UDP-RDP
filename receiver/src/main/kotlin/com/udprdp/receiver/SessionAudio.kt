package com.udprdp.receiver

import android.media.*
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.udprdp.common.*
import java.net.*
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread

/** Audio is session-scoped, not decoder-scoped. The RX worker only receives
 * and copies PCM; the renderer is the sole owner of AudioTrack. */
class SessionAudio(private val host:InetAddress,private val fecToken:Int=0,private val route:LocalRoute?=null,private val requestedAudioTargetMs:Int=ManualTuning.AUTO) {
    @Volatile var fecEnabled=false
    @Volatile var opusEnabled=false
    @Volatile private var opusFailed=false
    val opusSupported:Boolean get()=!opusFailed && runCatching { NativeOpus.decoderAvailable }.getOrDefault(false)
    val fecRecovered=AtomicInteger()
    companion object { private val lifecycle=Executors.newSingleThreadExecutor() }
    val audioMissing=AtomicInteger()
    val audioPartial=AtomicInteger()
    val audioDiscard=AtomicInteger()
    val audioFlushes=AtomicInteger()
    val audioQueuePeak=AtomicInteger()
    val audioRate=AtomicInteger(48000)
    val audioUnderruns=AtomicInteger()
    val audioReordered=AtomicInteger()
    val audioLate=AtomicInteger()
    val audioConcealed=AtomicInteger()
    val audioTrackPeak=AtomicInteger()
    val audioTrackBuffer=AtomicInteger()
    val audioTrackPerformance=AtomicInteger()
    val audioRateSupported=AtomicInteger()
    val audioMinTrack=AtomicInteger(Int.MAX_VALUE)
    val audioRxGapUs=AtomicInteger()
    val audioRenderGapUs=AtomicInteger()
    val audioTargetFrames=AtomicInteger()
    val audioSoftRate=AtomicInteger(48000)
    val audioStarveFrames=AtomicInteger()
    val audioBudgetFrames=AtomicInteger()
    val audioStartCount=AtomicInteger()
    @Volatile var playing=false;private set
    @Volatile private var wanted=false
    @Volatile private var closed=false
    @Volatile private var socket:DatagramSocket?=null
    @Volatile private var worker:Thread?=null
    @Volatile private var retryAt=0L
    fun setEnabled(enabled:Boolean) {
        if(closed)return
        if(wanted==enabled && (!enabled || worker?.isAlive==true || SystemClock.elapsedRealtime()<retryAt))return
        wanted=enabled
        if(!enabled){retryAt=0L;socket?.close()}
        lifecycle.execute {
            if(!wanted || closed || socket?.isClosed==true) {
                socket?.close();worker?.join(750);if(worker?.isAlive==true)return@execute;worker=null
            }
            if(wanted && !closed && worker?.isAlive!=true)worker=thread(name="audio-render"){run()}
        }
    }
    fun close(after:()->Unit={}) {
        closed=true;wanted=false;socket?.close()
        lifecycle.execute { worker?.join();worker=null;after() }
    }
    private fun updatePeak(counter:AtomicInteger,q:Int) {
        while(true){val old=counter.get();if(q<=old||counter.compareAndSet(old,q))return}
    }
    private fun run() {
        var track:AudioTrack?=null
        var opus:NativeOpus.Decoder?=null
        var receiver:Thread?=null
        var local:DatagramSocket?=null
        try {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            val s=Wire.socket(Wire.AUDIO,route,host).apply { soTimeout=20;receiveBufferSize=32*1024 }
            local=s;socket=s
            if(!wanted || closed)return
            val queue=AudioJitterBuffer(AudioPlayoutBudget.MAX_FRAMES)
            val renderer=Thread.currentThread()
            receiver=thread(name="audio-rx") {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
                val bytes=ByteArray(Wire.MTU)
                val packet=DatagramPacket(bytes,bytes.size)
                val header=ByteBuffer.wrap(bytes)
                var lastRx=0L
                val fec=AudioPacketFec.Receiver()
                val opusFec=AudioPacketFec.Receiver(OpusPacket.BYTES)
                fun offerRepair(repair:AudioPacketFec.Repair?,now:Long,payloadBytes:Int){
                    if(repair!=null && queue.offer(repair.id,repair.pcm,0,0L,now,payloadBytes)!=AudioJitterBuffer.Offer.LATE)fecRecovered.incrementAndGet()
                }
                try {
                    while(wanted && !closed && !s.isClosed) {
                        packet.length=bytes.size
                        try{s.receive(packet)}catch(_:SocketTimeoutException){continue}
                        if(packet.address!=host || packet.length<16)continue
                        header.clear();val magic=header.int
                        val now=SystemClock.elapsedRealtimeNanos()
                        val compressed=magic==OpusPacket.MAGIC || magic==OpusPacket.FEC_MAGIC
                        val payloadBytes=if(compressed)OpusPacket.BYTES else AudioJitterBuffer.BYTES
                        if(packet.length!=16+payloadBytes || (compressed && !opusEnabled))continue
                        val fecState=if(compressed)opusFec else fec
                        if(magic==AudioPacketFec.MAGIC || magic==OpusPacket.FEC_MAGIC){
                            val base=header.int;val token=header.int;val version=header.int
                            if(fecEnabled && token==fecToken && version==AudioPacketFec.VERSION){
                                offerRepair(fecState.parity(base,bytes,16,now),now,payloadBytes);LockSupport.unpark(renderer)
                            }
                            continue
                        }
                        if(magic!=Wire.MAGIC && magic!=OpusPacket.MAGIC)continue
                        val id=header.int;val stamp=header.long
                        if(lastRx>0)updatePeak(audioRxGapUs,((now-lastRx)/1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                        lastRx=now
                        when(queue.offer(id,bytes,16,stamp,now,payloadBytes)) {
                            AudioJitterBuffer.Offer.REORDERED -> audioReordered.incrementAndGet()
                            AudioJitterBuffer.Offer.LATE -> audioLate.incrementAndGet()
                            else -> Unit
                        }
                        if(fecEnabled)offerRepair(fecState.data(id,bytes,16,now),now,payloadBytes)
                        LockSupport.unpark(renderer)
                    }
                }catch(e:Exception){if(wanted && !closed && !s.isClosed)Log.w("UDP-RDP","Audio RX",e)}
                finally{s.close();LockSupport.unpark(renderer)}
            }
            val min=AudioTrack.getMinBufferSize(48000,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT)
            fun makeTrack(low:Boolean):AudioTrack {
                val candidate=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(min,AudioPlayoutBudget.TRACK_FRAMES*4))
                    .setPerformanceMode(if(low)AudioTrack.PERFORMANCE_MODE_LOW_LATENCY else AudioTrack.PERFORMANCE_MODE_NONE).build()
                if(candidate.state!=AudioTrack.STATE_INITIALIZED){candidate.release();error("AudioTrack initialization failed")}
                return candidate
            }
            val t=try{makeTrack(true)}catch(e:Exception){Log.w("UDP-RDP","Low latency AudioTrack rejected; compatible output",e);makeTrack(false)}
            track=t
            runCatching { t.setBufferSizeInFrames(AudioPlayoutBudget.TRACK_FRAMES) }
            audioTrackBuffer.set(t.bufferSizeInFrames);audioTrackPerformance.set(t.performanceMode)
            audioRateSupported.set(1)
            // Report the actual HAL capacity; do not assume the requested low-latency buffer was applied.
            if(t.performanceMode!=AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)Log.w("UDP-RDP","AudioTrack low-latency mode unavailable")
            val budget=AudioPlayoutBudget(requestedAudioTargetMs)
            val maximumTarget=t.bufferSizeInFrames.coerceAtLeast(1)
            val requestedThreshold=minOf(budget.minimumTargetFrames,maximumTarget)
            val threshold=if(Build.VERSION.SDK_INT>=31) {
                runCatching { t.setStartThresholdInFrames(requestedThreshold);t.startThresholdInFrames }
                    .getOrElse { runCatching { t.startThresholdInFrames }.getOrDefault(maximumTarget) }
            } else maximumTarget
            fun targetFor(requested:Int)=AudioPlayoutBudget.effectiveTarget(requested,threshold,maximumTarget)
            fun totalFor(target:Int)=AudioPlayoutBudget.totalFor(target)
            var target=targetFor(budget.targetFrames)
            audioTargetFrames.set(target);audioBudgetFrames.set(totalFor(target))
            Log.i("UDP-RDP","AudioTrack start threshold=$threshold; capacity=${t.bufferCapacityInFrames}; buffer=$maximumTarget; target=$target; performance=${t.performanceMode}")
            val pcm=ByteArray(AudioJitterBuffer.BYTES)
            val output=ByteArray(AudioJitterBuffer.BYTES+16)
            var writeBuffer=pcm
            val adapter=PcmRateAdapter()
            var softRate=48000
            var remaining=0;var offset=0;var written=0L
            var started=false;var fade=false
            var lastWasOpus=false
            var head=t.playbackHeadPosition
            var headProgressAt=0L
            var lastLeft=0;var lastRight=0;var underruns=t.underrunCount
            var lastDrift=0L;var reportAt=SystemClock.elapsedRealtimeNanos()
            var minimum=Int.MAX_VALUE;var maxGap=0L;var lastLoop=reportAt
            val drift=AudioDriftGovernor(1440,AudioPlayoutBudget.MAX_FRAMES)
            fun queued()=AudioQueuePolicy.queuedFrames(written,t.playbackHeadPosition)
            while(wanted && !closed && !s.isClosed) {
                val now=SystemClock.elapsedRealtimeNanos()
                val loopGap=now-lastLoop
                maxGap=maxOf(maxGap,loopGap);lastLoop=now
                updatePeak(audioRenderGapUs,(loopGap/1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                var q=queued()
                val current=t.underrunCount
                if(started) {
                    val played=t.playbackHeadPosition
                    if(played!=head) { head=played;headProgressAt=now;playing=true }
                    if(q>0 && now-headProgressAt>=2_000_000_000L)
                        error("AudioTrack playback head stalled: queued=$q; target=$target; threshold=$threshold")
                }
                val starved=playing && current>underruns
                if(current>underruns) {
                    audioUnderruns.addAndGet(current-underruns);fade=true
                }
                underruns=current
                // Keep AudioTrack running through short and long holes. Only
                // synthesize one 5 ms packet when real PCM cannot meet the deadline.
                val oldTarget=target
                target=targetFor(budget.update(now/1_000_000L,starved))
                if(target!=oldTarget)drift.resetWindow()
                audioTargetFrames.set(target)
                audioBudgetFrames.set(totalFor(target))
                // Reserve room for capture bursts beside hardware-owned PCM.
                queue.trim((totalFor(target)-q-remaining/4).coerceAtLeast(0),now)
                if(remaining==0 && q<target) {
                    val n=queue.take(pcm,now,if(started)q else target,priming=!started)
                    val starvation=n==AudioJitterBuffer.WAIT && AudioPlayoutBudget.needsConcealment(playing,q)
                    if(n!=AudioJitterBuffer.WAIT || starvation) {
                        fade=queue.takeDiscontinuity() || fade
                        if(n==AudioJitterBuffer.GAP || starvation) {
                            if(!lastWasOpus || opus?.decode(null,pcm)!=true) {
                                pcm.fill(0);AudioPcmFade.blend(pcm,0,pcm.size,lastLeft,lastRight)
                            }
                            audioConcealed.addAndGet(AudioJitterBuffer.FRAMES)
                            if(starvation) {
                                queue.noteStarvation()
                                audioStarveFrames.addAndGet(AudioJitterBuffer.FRAMES)
                                val before=target
                                target=targetFor(budget.update(now/1_000_000L,true))
                                if(target!=before)drift.resetWindow()
                                audioBudgetFrames.set(totalFor(target))
                                audioTargetFrames.set(target)
                            }
                            fade=true
                        } else {
                            // Decode only AFTER reordering/FEC, on the playout owner.
                            if(n==OpusPacket.BYTES) {
                                if(opus==null && !opusFailed) {
                                    opus=runCatching { NativeOpus.Decoder.open() }.getOrNull()
                                    if(opus==null) {
                                        opusFailed=true;opusEnabled=false
                                        Log.w("UDP-RDP","Opus decoder unavailable; requesting PCM fallback")
                                    }
                                }
                                val d=opus
                                if(!lastWasOpus)d?.reset()
                                if(d?.decode(pcm,pcm)!=true) {
                                    if(d?.decode(null,pcm)!=true)pcm.fill(0)
                                    audioConcealed.addAndGet(AudioJitterBuffer.FRAMES);fade=true
                                }
                                lastWasOpus=d!=null
                            } else lastWasOpus=false
                            if(fade){AudioPcmFade.blend(pcm,0,pcm.size,lastLeft,lastRight);fade=false}
                        }
                        remaining=if(softRate==48000){writeBuffer=pcm;pcm.size} else {writeBuffer=output;adapter.convert(pcm,output,softRate)}
                        offset=0
                    }
                }
                val discarded=queue.takeDiscarded()
                if(discarded>0)drift.resetWindow()
                audioDiscard.addAndGet(discarded);audioMissing.addAndGet(queue.takeMissing())
                var progress=false
                if(remaining>0 && q<target) {
                    val allowed=minOf(remaining,(target-q)*4)
                    val n=t.write(writeBuffer,offset,allowed,AudioTrack.WRITE_NON_BLOCKING)
                    if(n<0)throw IllegalStateException("AudioTrack.write: $n")
                    if(n>0) {
                        check(n%4==0)
                        lastLeft=AudioPcmFade.sample(writeBuffer,offset+n-4);lastRight=AudioPcmFade.sample(writeBuffer,offset+n-2)
                        offset+=n;remaining-=n;written+=n/4;q=queued();progress=true
                        if(n<allowed)audioPartial.incrementAndGet()
                    }
                }
                if(!started && q>=target) {
                    head=t.playbackHeadPosition
                    t.play();started=true;headProgressAt=now;audioStartCount.incrementAndGet()
                }
                val total=q+remaining/4+queue.frames
                updatePeak(audioTrackPeak,q);updatePeak(audioQueuePeak,total)
                if(started){
                    minimum=minOf(minimum,q)
                    while(true){val old=audioMinTrack.get();if(q>=old||audioMinTrack.compareAndSet(old,q))break}
                }
                if(playing && now-lastDrift>=20_000_000L) {
                    lastDrift=now
                    if(starved)drift.resetWindow()
                    // Center on the current target, not a fixed extra 360-frame deficit.
                    drift.sample((total-target+1440).coerceAtLeast(0))?.let { rate ->
                        if(audioRateSupported.get()==1 && rate!=audioRate.get()) {
                            if(runCatching{t.setPlaybackRate(rate)}.getOrNull()==AudioTrack.SUCCESS)audioRate.set(t.playbackRate)
                            else audioRateSupported.set(0)
                        }
                        if(audioRateSupported.get()==0) {
                            // If an earlier hardware adjustment succeeded, compensate only
                            // the remaining difference instead of applying it twice.
                            softRate=(rate*48000L/audioRate.get().coerceAtLeast(1)).toInt().coerceIn(47760,48240)
                            audioSoftRate.set(softRate)
                        }
                    }
                }
                if(now-reportAt>=5_000_000_000L) {
                    Log.i("UDP-RDP","Audio renderer minTrackFrames=${if(minimum==Int.MAX_VALUE)-1 else minimum}; maxLoopUs=${maxGap/1000}; targetFrames=$target; rate=${audioRate.get()}; fecRecovered=${fecRecovered.get()}")
                    minimum=Int.MAX_VALUE;maxGap=0;reportAt=now
                }
                if(!progress)LockSupport.parkNanos(if(!started || q>480)2_000_000L else 500_000L)
            }
        } catch(e:Exception) { if(wanted && !closed){retryAt=SystemClock.elapsedRealtime()+1000L;Log.w("UDP-RDP","Audio playback",e)} }
        finally {
            playing=false;local?.close();receiver?.join()
            if(socket===local)socket=null
            audioRate.set(48000);audioTrackBuffer.set(0);audioTargetFrames.set(0);audioSoftRate.set(48000);audioBudgetFrames.set(0)
            runCatching{opus?.close()}
            runCatching{track?.stop()};runCatching{track?.release()}
        }
    }
}
