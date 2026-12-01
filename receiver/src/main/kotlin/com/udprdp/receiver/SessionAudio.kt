package com.udprdp.receiver

import android.media.*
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
class SessionAudio(private val host:InetAddress) {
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
                socket?.close();worker?.join();worker=null
            }
            if(wanted && !closed && worker?.isAlive!=true)worker=thread(name="audio-render"){run()}
        }
    }
    fun close(){closed=true;wanted=false;socket?.close();lifecycle.execute{worker?.join();worker=null}}
    private fun updatePeak(counter:AtomicInteger,q:Int) {
        while(true){val old=counter.get();if(q<=old||counter.compareAndSet(old,q))return}
    }
    private fun run() {
        var track:AudioTrack?=null
        var receiver:Thread?=null
        var local:DatagramSocket?=null
        try {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            val s=Wire.socket(Wire.AUDIO).apply { soTimeout=20;receiveBufferSize=32*1024 }
            local=s;socket=s
            if(!wanted || closed)return
            val queue=AudioJitterBuffer()
            val renderer=Thread.currentThread()
            receiver=thread(name="audio-rx") {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                val bytes=ByteArray(Wire.MTU)
                val packet=DatagramPacket(bytes,bytes.size)
                val header=ByteBuffer.wrap(bytes)
                var lastRx=0L
                try {
                    while(wanted && !closed && !s.isClosed) {
                        packet.length=bytes.size
                        try{s.receive(packet)}catch(_:SocketTimeoutException){continue}
                        if(packet.address!=host || packet.length!=16+AudioJitterBuffer.BYTES)continue
                        header.clear();if(header.int!=Wire.MAGIC)continue
                        val id=header.int;val stamp=header.long
                        val now=SystemClock.elapsedRealtimeNanos()
                        if(lastRx>0)updatePeak(audioRxGapUs,((now-lastRx)/1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                        lastRx=now
                        when(queue.offer(id,bytes,16,stamp,now)) {
                            AudioJitterBuffer.Offer.REORDERED -> audioReordered.incrementAndGet()
                            AudioJitterBuffer.Offer.LATE -> audioLate.incrementAndGet()
                            else -> Unit
                        }
                        LockSupport.unpark(renderer)
                    }
                }catch(e:Exception){if(wanted && !closed && !s.isClosed)Log.w("UDP-RDP","Audio RX",e)}
                finally{s.close();LockSupport.unpark(renderer)}
            }
            val min=AudioTrack.getMinBufferSize(48000,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT)
            track=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(min,5760)).setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build()
            val t=track
            check(t.state==AudioTrack.STATE_INITIALIZED)
            runCatching { t.setBufferSizeInFrames(AudioQueuePolicy.TRACK_FRAMES) }
            audioTrackBuffer.set(t.bufferSizeInFrames);audioTrackPerformance.set(t.performanceMode)
            audioRateSupported.set(1)
            // Reserve at least 10 ms for jitter before the AudioTrack queue.
            val maximumTarget=minOf(AudioQueuePolicy.TRACK_FRAMES,t.bufferSizeInFrames.coerceAtLeast(240))
            var target=minOf(960,maximumTarget)
            audioTargetFrames.set(target)
            val pcm=ByteArray(AudioJitterBuffer.BYTES)
            var remaining=0;var offset=0;var written=0L
            var started=false;var primeAt=0L;var fade=false
            var lastLeft=0;var lastRight=0;var underruns=t.underrunCount
            var lastDrift=0L;var reportAt=SystemClock.elapsedRealtimeNanos()
            var minimum=Int.MAX_VALUE;var maxGap=0L;var lastLoop=reportAt
            val drift=AudioDriftGovernor()
            fun queued()=AudioQueuePolicy.queuedFrames(written,t.playbackHeadPosition)
            while(wanted && !closed && !s.isClosed) {
                val now=SystemClock.elapsedRealtimeNanos()
                val loopGap=now-lastLoop
                maxGap=maxOf(maxGap,loopGap);lastLoop=now
                updatePeak(audioRenderGapUs,(loopGap/1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                var q=queued()
                val current=t.underrunCount
                if(current>underruns) {
                    audioUnderruns.addAndGet(current-underruns);fade=true
                    // Realtek/vendor mixers may consume larger bursts. Raise only the
                    // hardware share after starvation, never the combined 30 ms cap.
                    if(started && q<=AudioJitterBuffer.FRAMES) {
                        target=maximumTarget;audioTargetFrames.set(target)
                        if(queue.frames==0 && remaining==0) {
                            t.pause();started=false;primeAt=0;drift.reset();audioFlushes.incrementAndGet()
                            if(audioRateSupported.get()==1 && audioRate.get()!=48000) {
                                if(runCatching{t.setPlaybackRate(48000)}.getOrNull()==AudioTrack.SUCCESS)audioRate.set(t.playbackRate)
                            }
                        }
                    }
                }
                underruns=current
                queue.trim((AudioQueuePolicy.MAX_FRAMES-q-remaining/4).coerceAtLeast(0),now)
                if(remaining==0 && q+AudioJitterBuffer.FRAMES<=target) {
                    val n=queue.take(pcm,now,if(started)q else target)
                    if(n!=AudioJitterBuffer.WAIT) {
                        fade=queue.takeDiscontinuity() || fade
                        if(n==AudioJitterBuffer.GAP) {
                            pcm.fill(0);AudioPcmFade.blend(pcm,0,pcm.size,lastLeft,lastRight)
                            audioConcealed.addAndGet(AudioJitterBuffer.FRAMES);fade=true
                        } else if(fade) { AudioPcmFade.blend(pcm,0,n,lastLeft,lastRight);fade=false }
                        remaining=pcm.size;offset=0
                        if(primeAt==0L)primeAt=now
                    }
                }
                audioDiscard.addAndGet(queue.takeDiscarded());audioMissing.addAndGet(queue.takeMissing())
                var progress=false
                if(remaining>0 && q<target) {
                    val allowed=minOf(remaining,(target-q)*4)
                    val n=t.write(pcm,offset,allowed,AudioTrack.WRITE_NON_BLOCKING)
                    if(n<0)throw IllegalStateException("AudioTrack.write: $n")
                    if(n>0) {
                        check(n%4==0)
                        lastLeft=AudioPcmFade.sample(pcm,offset+n-4);lastRight=AudioPcmFade.sample(pcm,offset+n-2)
                        offset+=n;remaining-=n;written+=n/4;q=queued();progress=true
                        if(remaining>0)audioPartial.incrementAndGet()
                    }
                }
                if(!started && q>0 && (q>=target && (q+queue.frames>=1200 || now-primeAt>=25_000_000L) || now-primeAt>=30_000_000L)) {
                    t.play();started=true;primeAt=0L
                }
                val total=q+remaining/4+queue.frames
                updatePeak(audioTrackPeak,q);updatePeak(audioQueuePeak,total)
                if(started){
                    minimum=minOf(minimum,q)
                    while(true){val old=audioMinTrack.get();if(q>=old||audioMinTrack.compareAndSet(old,q))break}
                }
                if(started && now-lastDrift>=20_000_000L) {
                    lastDrift=now
                    drift.sample(total)?.let { rate ->
                        if(audioRateSupported.get()==1 && rate!=audioRate.get()) {
                            if(runCatching{t.setPlaybackRate(rate)}.getOrNull()==AudioTrack.SUCCESS)audioRate.set(t.playbackRate)
                            else audioRateSupported.set(0)
                        }
                    }
                }
                if(now-reportAt>=5_000_000_000L) {
                    Log.i("UDP-RDP","Audio renderer minTrackFrames=${if(minimum==Int.MAX_VALUE)-1 else minimum}; maxLoopUs=${maxGap/1000}; targetFrames=$target; rate=${audioRate.get()}")
                    minimum=Int.MAX_VALUE;maxGap=0;reportAt=now
                }
                if(!progress)LockSupport.parkNanos(1_000_000L)
            }
        } catch(e:Exception) { if(wanted && !closed){retryAt=SystemClock.elapsedRealtime()+1000L;Log.w("UDP-RDP","Audio playback",e)} }
        finally {
            local?.close();receiver?.join()
            if(socket===local)socket=null
            audioRate.set(48000);audioTrackBuffer.set(0);audioTargetFrames.set(0)
            runCatching{track?.stop()};runCatching{track?.release()}
        }
    }
}
