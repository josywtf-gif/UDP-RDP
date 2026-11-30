package com.udprdp.receiver

import android.media.*
import android.os.*
import android.view.Surface
import com.udprdp.common.*
import java.net.*
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class Playback(private val spec:StreamSpec,private val surface:Surface,private val host:InetAddress,private val low:Boolean,allowAudio:Boolean,private val error:(Throwable)->Unit) {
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
    private fun videoLoop() {
        var decoder:MediaCodec?=null
        try {
            val s=Wire.socket(Wire.VIDEO).apply { soTimeout=5; receiveBufferSize=1024*1024 }
            video=s
            if(!active.get()) { s.close(); return }
            val info=MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                !it.isEncoder && it.isHardwareAccelerated && it.supportedTypes.any { t-> t.equals(spec.codec,true) } &&
                    runCatching { it.getCapabilitiesForType(spec.codec).videoCapabilities.isSizeSupported(spec.width,spec.height) }.getOrDefault(false)
            } ?: error("Нет аппаратного декодера для ${spec.codec} ${spec.width}×${spec.height}")
            val f=MediaFormat.createVideoFormat(spec.codec,spec.width,spec.height).apply {
                setInteger(MediaFormat.KEY_PRIORITY,0)
                setInteger(MediaFormat.KEY_FRAME_RATE,spec.fps)
                if(Build.VERSION.SDK_INT>=30 && low) setInteger(MediaFormat.KEY_LOW_LATENCY,1)
            }
            val d=MediaCodec.createByCodecName(info.name); decoder=d
            d.configure(f,surface,null,0); d.start()
            ready=true
            val assembler=Assembler()
            val buffer=ByteArray(Wire.MTU)
            val output=MediaCodec.BufferInfo()
            var waitingKey=true
            var config=ByteArray(0)
            var pendingConfig=true
            var pts=0L
            fun drain() {
                while(active.get()) {
                    val index=d.dequeueOutputBuffer(output,0)
                    if(index<0) {
                        if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED || index==MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) continue
                        break
                    }
                    d.releaseOutputBuffer(index,true)
                }
            }
            fun queue(data:ByteArray,flags:Int):Boolean {
                val index=d.dequeueInputBuffer(0)
                if(index<0) return false
                val input=d.getInputBuffer(index) ?: return false
                input.clear()
                if(input.remaining()<data.size) { d.queueInputBuffer(index,0,0,pts,0); return false }
                input.put(data)
                d.queueInputBuffer(index,0,data.size,pts,flags)
                return true
            }
            while(active.get()) {
                drain()
                val packet=DatagramPacket(buffer,buffer.size)
                try { s.receive(packet) } catch(_:SocketTimeoutException) { continue }
                if(packet.address!=host) continue
                val part=Wire.part(buffer,packet.length) ?: continue
                val frame=assembler.push(part)
                if(assembler.consumeLoss()) { waitingKey=true; pendingConfig=true }
                if(frame==null) continue
                if(frame.flags and Wire.CONFIG!=0) { config=frame.bytes; pendingConfig=true; continue }
                val key=frame.flags and Wire.KEY!=0
                if(waitingKey && !key) continue
                pts+=1000000L/spec.fps
                if(key && pendingConfig && config.isNotEmpty()) {
                    if(!queue(config,MediaCodec.BUFFER_FLAG_CODEC_CONFIG)) { waitingKey=true; continue }
                    pendingConfig=false
                }
                if(!queue(frame.bytes,if(key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)) { waitingKey=true; pendingConfig=true }
                else if(key) waitingKey=false
            }
        } catch(e:Exception) { if(active.get()) error(e) }
        finally { ready=false; video?.close(); runCatching { decoder?.stop() }; runCatching { decoder?.release() } }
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
