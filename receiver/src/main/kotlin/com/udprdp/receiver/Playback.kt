package com.udprdp.receiver

import android.media.*
import android.os.*
import android.view.Surface
import com.udprdp.common.*
import java.net.*
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import android.os.Process
import kotlin.concurrent.thread

class Playback(private val spec:StreamSpec,private val surface:Surface,private val host:InetAddress,private val low:Boolean,allowAudio:Boolean,private val requestKey:(Boolean,Boolean)->Unit,private val error:(Throwable)->Unit) {
    private val active=AtomicBoolean(false)
    @Volatile var ready=false; private set
    @Volatile var audioWanted=spec.audio && allowAudio
    private var video:DatagramSocket?=null
    private var audio:DatagramSocket?=null
    private var vt:Thread?=null
    private var at:Thread?=null
    fun start() {
        active.set(true)
        vt=thread(name="video-decode") { videoLoop() }
        at=thread(name="audio-playback") { audioLoop() }
    }
    fun close() {
        active.set(false); ready=false; video?.close(); audio?.close()
        runCatching { vt?.join(500) }; runCatching { at?.join(500) }
    }
    private data class DecodeUnit(val frame:Frame,val config:ByteArray,val arrivalNs:Long,val epoch:Int)
    private fun videoLoop() {
        var decoder:MediaCodec?=null
        var inputThread:Thread?=null
        var outputThread:Thread?=null
        val workers=AtomicBoolean(true)
        val reset=AtomicBoolean(false)
        val epoch=AtomicInteger()
        val queue=ArrayBlockingQueue<DecodeUnit>(4)
        val maxQueueAgeNs=(3_000_000_000L/spec.fps).coerceIn(30_000_000L,65_000_000L)
        val catchUpAgeUs=(2_000_000L/spec.fps).coerceIn(25_000L,45_000L)
        val losses=AtomicInteger()
        val repairs=AtomicInteger()
        val overload=AtomicInteger()
        val submitted=AtomicInteger()
        val decoded=AtomicInteger()
        val rendered=AtomicInteger()
        val dropped=AtomicInteger()
        val decodeMs=java.util.concurrent.atomic.AtomicLong()
        fun workerError(e:Exception) {
            if(workers.getAndSet(false) && active.get()) {
                video?.close()
                error(e)
            }
        }
        try {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
            val s=Wire.socket(Wire.VIDEO).apply { soTimeout=2; receiveBufferSize=2*1024*1024 }
            video=s
            if(!active.get()) { s.close(); return }
            val info=MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                !it.isEncoder && it.isHardwareAccelerated && it.supportedTypes.any { t-> t.equals(spec.codec,true) } &&
                    runCatching { it.getCapabilitiesForType(spec.codec).videoCapabilities.isSizeSupported(spec.width,spec.height) }.getOrDefault(false)
            } ?: error("Нет аппаратного декодера для ${spec.codec} ${spec.width}×${spec.height}")
            val f=MediaFormat.createVideoFormat(spec.codec,spec.width,spec.height).apply {
                setInteger(MediaFormat.KEY_PRIORITY,0)
                setInteger(MediaFormat.KEY_FRAME_RATE,spec.fps)
                setInteger(MediaFormat.KEY_OPERATING_RATE,spec.fps)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,maxOf(1024*1024,spec.width*spec.height))
                if(Build.VERSION.SDK_INT>=30 && low) setInteger(MediaFormat.KEY_LOW_LATENCY,1)
            }
            val d=MediaCodec.createByCodecName(info.name); decoder=d
            d.configure(f,surface,null,0); d.start()
            outputThread=thread(name="video-render") {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
                val out=MediaCodec.BufferInfo()
                try {
                    while(active.get() && workers.get()) {
                        var latest=d.dequeueOutputBuffer(out,5000)
                        if(latest<0) continue
                        var pts=out.presentationTimeUs
                        decoded.incrementAndGet()
                        // Low-latency decoder mode is not permission to discard timely frames.
                        while(active.get() && workers.get() && System.nanoTime()/1000-pts>catchUpAgeUs) {
                            val next=d.dequeueOutputBuffer(out,0)
                            if(next==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED || next==MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) continue
                            if(next<0) break
                            d.releaseOutputBuffer(latest,false)
                            dropped.incrementAndGet()
                            latest=next; pts=out.presentationTimeUs
                            decoded.incrementAndGet()
                        }
                        if(active.get() && workers.get()) {
                            d.releaseOutputBuffer(latest,System.nanoTime())
                            rendered.incrementAndGet()
                            decodeMs.addAndGet(((System.nanoTime()/1000-pts)/1000).coerceAtLeast(0))
                        } else d.releaseOutputBuffer(latest,false)
                    }
                } catch(e:Exception) { workerError(e) }
            }
            inputThread=thread(name="video-input") {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
                var needKey=true
                var currentEpoch=-1
                var installedConfig=ByteArray(0)
                fun submit(data:ByteArray,flags:Int,pts:Long):Boolean {
                    val deadline=System.nanoTime()+24_000_000L
                    while(active.get() && workers.get() && System.nanoTime()<deadline) {
                        val index=d.dequeueInputBuffer(2000)
                        if(index<0) continue
                        val input=d.getInputBuffer(index)
                        if(input==null || input.capacity()<data.size) {
                            d.queueInputBuffer(index,0,0,pts,0)
                            return false
                        }
                        input.clear(); input.put(data)
                        d.queueInputBuffer(index,0,data.size,pts,flags)
                        return true
                    }
                    return false
                }
                fun recover() {
                    needKey=true; epoch.incrementAndGet(); overload.incrementAndGet(); queue.clear(); reset.set(true)
                }
                try {
                    while(active.get() && workers.get()) {
                        val unit=queue.poll(10,TimeUnit.MILLISECONDS) ?: continue
                        if(unit.epoch!=epoch.get()) continue
                        if(unit.epoch!=currentEpoch) { currentEpoch=unit.epoch; needKey=true }
                        val key=unit.frame.flags and Wire.KEY!=0
                        if(needKey && !key) continue
                        if(System.nanoTime()-unit.arrivalNs>maxQueueAgeNs) { recover(); continue }
                        val pts=unit.arrivalNs/1000
                        if(key && unit.config.isNotEmpty() && !installedConfig.contentEquals(unit.config)) {
                            if(!submit(unit.config,MediaCodec.BUFFER_FLAG_CODEC_CONFIG,pts)) { recover(); continue }
                            installedConfig=unit.config
                        }
                        if(unit.epoch!=epoch.get()) continue
                        if(!submit(unit.frame.bytes,if(key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0,pts)) { recover(); continue }
                        submitted.incrementAndGet()
                        if(key) needKey=false
                    }
                } catch(e:Exception) { workerError(e) }
            }
            ready=true
            val assembler=Assembler(12_000_000L)
            val buffer=ByteArray(Wire.MTU)
            val packet=DatagramPacket(buffer,buffer.size)
            var waitingKey=true
            var config=ByteArray(0)
            var lastRequest=0L
            var lastLog=SystemClock.elapsedRealtime()
            var networkLoss=false
            var lastRepaired=0
            fun recover() { waitingKey=true; epoch.incrementAndGet(); queue.clear() }
            fun accept(frame:Frame?) {
                if(assembler.consumeLoss()) {
                    losses.incrementAndGet(); networkLoss=true; recover()
                }
                val repaired=assembler.repaired
                repairs.addAndGet(repaired-lastRepaired); lastRepaired=repaired
                if(frame==null) return
                val key=frame.flags and Wire.KEY!=0
                val payload=if(key && frame.flags and Wire.CONFIG!=0) {
                    val split=Wire.splitKeyUnit(frame.bytes)
                    if(split==null) { recover(); return }
                    if(split.first.isNotEmpty()) config=split.first
                    split.second
                } else frame.bytes
                if(waitingKey && !key) return
                val unit=DecodeUnit(Frame(frame.id,frame.flags,payload),config,System.nanoTime(),epoch.get())
                if(!queue.offer(unit)) {
                    overload.incrementAndGet(); recover()
                    if(!key || !queue.offer(unit.copy(epoch=epoch.get()))) return
                }
                if(key) waitingKey=false
            }
            while(active.get() && workers.get()) {
                if(reset.getAndSet(false)) recover()
                val now=SystemClock.elapsedRealtime()
                if((waitingKey || networkLoss) && now-lastRequest>=250) {
                    requestKey(networkLoss,waitingKey); networkLoss=false; lastRequest=now
                }
                if(now-lastLog>=5000) {
                    val r=rendered.getAndSet(0)
                    val ms=decodeMs.getAndSet(0)
                    android.util.Log.i("UDP-RDP","Video 5s: submitted=${submitted.getAndSet(0)} decoded=${decoded.getAndSet(0)} rendered=$r renderDrops=${dropped.getAndSet(0)} networkLoss=${losses.getAndSet(0)} fecRepaired=${repairs.getAndSet(0)} overload=${overload.getAndSet(0)} receiveToRenderMs=${if(r>0) ms/r else 0}")
                    lastLog=now
                }
                packet.length=buffer.size
                var frame:Frame?=null
                try {
                    s.receive(packet)
                    if(packet.address==host) Wire.part(buffer,packet.length)?.let { frame=assembler.push(it) }
                } catch(_:SocketTimeoutException) {}
                accept(frame)
                while(true) {
                    val next=assembler.poll()
                    accept(next)
                    if(next==null) break
                }
            }
        } catch(e:Exception) { if(active.get() && workers.get()) error(e) }
        finally {
            ready=false; workers.set(false); video?.close()
            runCatching { inputThread?.join(500) }; runCatching { outputThread?.join(500) }
            runCatching { decoder?.stop() }; runCatching { decoder?.release() }
        }
    }
    private fun audioLoop() {
        var track:AudioTrack?=null
        try {
            val s=Wire.socket(Wire.AUDIO).apply { soTimeout=20; receiveBufferSize=16384 }
            audio=s
            if(!active.get()) { s.close(); return }
            val min=AudioTrack.getMinBufferSize(48000,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT)
            track=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(min,5760)).setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build()
            val t=track
            t.play()
            var written=0L; var lastSeq:Int?=null; var baseTime=0L; var baseRemote=0L
            fun flush() { t.pause(); t.flush(); t.play(); written=0L }
            val b=ByteArray(Wire.MTU)
            while(active.get()) {
                val p=DatagramPacket(b,b.size)
                try { s.receive(p) } catch(_:SocketTimeoutException) { continue }
                if(p.address!=host || p.length<=16 || (p.length-16)%4!=0) continue
                val bb=ByteBuffer.wrap(b,0,p.length)
                if(bb.int!=Wire.MAGIC) continue
                val seq=bb.int; val stamp=bb.long
                if(lastSeq?.let { seq-it<=0 }==true) continue
                lastSeq=seq
                if(!audioWanted) { if(written!=0L) flush(); baseTime=0L; continue }
                val now=SystemClock.elapsedRealtimeNanos()
                if(baseTime==0L || now-baseTime-(stamp-baseRemote)<0) { baseTime=now; baseRemote=stamp }
                if(now-baseTime-(stamp-baseRemote)>30_000_000L) { flush(); baseTime=now; baseRemote=stamp; continue }
                val played=t.playbackHeadPosition.toLong() and 0xffffffffL
                if(written-played>1440) flush()
                val n=t.write(b,16,p.length-16,AudioTrack.WRITE_NON_BLOCKING)
                if(n>0) written+=n/4
            }
        } catch(e:Exception) { if(active.get()) android.util.Log.w("UDP-RDP","Audio playback",e) }
        finally { audio?.close(); runCatching { track?.stop() }; runCatching { track?.release() } }
    }
}
