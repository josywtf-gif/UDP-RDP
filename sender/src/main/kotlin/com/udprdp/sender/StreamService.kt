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
    }
    private val active=AtomicBoolean(false)
    private val handler=Handler(Looper.getMainLooper())
    private var projection:MediaProjection?=null
    private var display:VirtualDisplay?=null
    private var encoder:MediaCodec?=null
    private var surface:Surface?=null
    private var encodeThread:Thread?=null
    private var audioThread:Thread?=null
    private var control:DatagramSocket?=null
    private var video:DatagramSocket?=null
    private var audioSocket:DatagramSocket?=null
    private var host:InetAddress?=null
    private var options:Intent?=null
    private var session=""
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
    private val networkPressure=AtomicBoolean(false)
    private var sourceW=0; private var sourceH=0
    private val callback=object:MediaProjection.Callback() {
        override fun onStop() { stopSelf() }
        override fun onCapturedContentResize(width:Int,height:Int) {
            if(active.get() && (sourceW!=width || sourceH!=height)) {
                runCatching { reconfigure(width,height) }.onFailure { fail(it) }
            }
        }
    }
    override fun onBind(i:Intent?)=null
    override fun onStartCommand(i:Intent?,flags:Int,startId:Int):Int {
        when(i?.action) {
            STOP -> stopSelf()
            AUDIO -> if(active.get()) { audioEnabled=i.getBooleanExtra("audio",false); spec=spec?.copy(audio=audioEnabled); restartAudio() }
            START -> if(!active.get()) {
                foreground()
                try {
                    options=i
                    session=UUID.randomUUID().toString()
                    active.set(true); running=true
                    val permission=if(Build.VERSION.SDK_INT>=33) i.getParcelableExtra("permission",Intent::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra<Intent>("permission")
                    projection=getSystemService(MediaProjectionManager::class.java).getMediaProjection(i.getIntExtra("result",Activity.RESULT_OK),requireNotNull(permission))
                    projection!!.registerCallback(callback,handler)
                    audioEnabled=i.getBooleanExtra("audio",false)
                    val metrics=resources.displayMetrics
                    val bounds=if(Build.VERSION.SDK_INT>=30) getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds else android.graphics.Rect(0,0,metrics.widthPixels,metrics.heightPixels)
                    thread(name="network-setup") {
                        try {
                            host=InetAddress.getByName(i.getStringExtra("ip"))
                            control=Wire.socket().apply { soTimeout=50 }; video=Wire.socket().apply { sendBufferSize=256*1024 }; audioSocket=Wire.socket()
                            handler.post {
                                if(!active.get()) { control?.close(); video?.close(); audioSocket?.close(); return@post }
                                try { reconfigure(bounds.width(),bounds.height()); startControl(); restartAudio() } catch(e:Exception) { fail(e) }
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
        android.util.Log.e("UDP-RDP","Stream error",t)
        android.widget.Toast.makeText(this,"UDP-RDP: "+(t.message ?: "ошибка трансляции"),android.widget.Toast.LENGTH_LONG).show()
        stopSelf()
    }
    @Synchronized private fun reconfigure(w:Int,h:Int) {
        if(!active.get() || w<=0 || h<=0) return
        sourceW=w; sourceH=h
        val i=options!!; val mime=i.getStringExtra("codec")!!
        val cap=i.getIntExtra("cap",1080)
        val scale=min(1.0,cap.toDouble()/max(w,h))
        fun align(v:Double,a:Int)=max(a,(v.toInt()/a)*a)
        val fps=i.getIntExtra("fps",60)
        val candidate=MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.asSequence()
            .filter { it.isEncoder && it.isHardwareAccelerated && it.supportedTypes.any { t->t.equals(mime,true) } }
            .mapNotNull { info -> runCatching {
                val caps=info.getCapabilitiesForType(mime).videoCapabilities
                val width=align(w*scale,caps.widthAlignment); val height=align(h*scale,caps.heightAlignment)
                Triple(info,width,height).takeIf { caps.areSizeAndRateSupported(width,height,fps.toDouble()) }
            }.getOrNull() }
            .firstOrNull() ?: error("Нет аппаратного энкодера для выбранного разрешения / $fps FPS")
        val (info,width,height)=candidate
        val vc=info.getCapabilitiesForType(mime).videoCapabilities
        encoderToken++; acknowledged=false; requestSync.set(false); networkPressure.set(false)
        display?.surface=null
        encodeThread?.join(500)
        runCatching { encoder?.stop() }; runCatching { encoder?.release() }; surface?.release()
        encoder=null; surface=null
        val targetBitrate=i.getIntExtra("bitrate",8000000).coerceIn(vc.bitrateRange.lower,vc.bitrateRange.upper)
        val format=MediaFormat.createVideoFormat(mime,width,height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE,targetBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE,fps); setInteger(MediaFormat.KEY_OPERATING_RATE,fps)
            setFloat("max-fps-to-encoder",fps.toFloat())
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER,100_000L)
            if(i.getBooleanExtra("low",true)) setInteger(MediaFormat.KEY_LATENCY,1)
            setFloat(MediaFormat.KEY_I_FRAME_INTERVAL,i.getFloatExtra("key",10f))
            val mode=if(i.getBooleanExtra("cbr",true)) MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR else MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            if(info.getCapabilitiesForType(mime).encoderCapabilities.isBitrateModeSupported(mode)) setInteger(MediaFormat.KEY_BITRATE_MODE,mode)
            if(Build.VERSION.SDK_INT>=30 && i.getBooleanExtra("low",true)) setInteger(MediaFormat.KEY_LOW_LATENCY,1)
            if(i.getBooleanExtra("noB",true)) setInteger(MediaFormat.KEY_MAX_B_FRAMES,0)
            if(i.getBooleanExtra("realtime",true)) setInteger(MediaFormat.KEY_PRIORITY,0)
        }
        val codec=MediaCodec.createByCodecName(info.name)
        encoder=codec
        codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input=codec.createInputSurface(); surface=input; codec.start()
        val dpi=resources.displayMetrics.densityDpi
        if(display==null) display=projection!!.createVirtualDisplay("UDP-RDP",width,height,dpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,input,null,handler)
        else { display!!.resize(width,height,dpi); display!!.surface=input }
        spec=StreamSpec(mime,width,height,fps,audioEnabled,++generation)
        val token=encoderToken
        encodeThread=thread(name="video-encode") { drain(codec,token,targetBitrate,vc.bitrateRange.lower) }
    }
    private data class OutgoingVideo(val id:Int,val bytes:ByteArray,val flags:Int,val bitrate:Int,val queuedNs:Long)
    private fun drain(codec:MediaCodec,token:Int,targetBitrate:Int,codecMin:Int) {
        val info=MediaCodec.BufferInfo()
        var config=ByteArray(0)
        var wasAck=false
        var lastSync=0L
        var bitrate=targetBitrate
        var lastPressure=0L
        var lastRateChange=SystemClock.elapsedRealtime()
        var needsKey=true
        val minBitrate=minOf(targetBitrate,maxOf(codecMin,750_000,targetBitrate/5))
        val sendQueue=ArrayBlockingQueue<OutgoingVideo>(2)
        val sending=AtomicBoolean(true)
        val localDrops=AtomicInteger()
        val sendWorker=thread(name="video-network") {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
            var logAt=SystemClock.elapsedRealtime()
            var frames=0; var keys=0; var maxKeyBytes=0; var maxSendMs=0L; var maxQueueMs=0L
            try {
                while(active.get() && token==encoderToken && sending.get()) {
                    val unit=sendQueue.poll(5,TimeUnit.MILLISECONDS) ?: continue
                    if(token!=encoderToken || !acknowledged || !sending.get()) continue
                    val start=System.nanoTime()
                    maxQueueMs=maxOf(maxQueueMs,(start-unit.queuedNs)/1_000_000L)
                    sendFrame(unit.id,unit.bytes,unit.flags,unit.bitrate,token)
                    maxSendMs=maxOf(maxSendMs,(System.nanoTime()-start)/1_000_000L)
                    frames++
                    if(unit.flags and Wire.KEY!=0) { keys++; maxKeyBytes=maxOf(maxKeyBytes,unit.bytes.size) }
                    val now=SystemClock.elapsedRealtime()
                    if(now-logAt>=5000) {
                        android.util.Log.i("UDP-RDP","Send 5s: frames=$frames keys=$keys maxKeyBytes=$maxKeyBytes maxSendMs=$maxSendMs maxQueueMs=$maxQueueMs bitrate=${unit.bitrate}")
                        logAt=now; frames=0; keys=0; maxKeyBytes=0; maxSendMs=0; maxQueueMs=0
                    }
                }
            } catch(e:InterruptedException) {
                Thread.currentThread().interrupt()
            } catch(e:Exception) {
                sending.set(false)
                if(active.get() && token==encoderToken) handler.post { fail(e) }
            }
        }
        fun changeRate(next:Int,now:Long) {
            if(next==bitrate) return
            if(runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE,next) }) }.isSuccess) {
                bitrate=next
                android.util.Log.i("UDP-RDP","Adaptive video bitrate: $bitrate")
            }
            lastRateChange=now
        }
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
        try {
            while(active.get() && token==encoderToken) {
                if(acknowledged && !wasAck) { needsKey=true; requestSync.set(true) }
                wasAck=acknowledged
                val now=SystemClock.elapsedRealtime()
                if(acknowledged && networkPressure.get()) {
                    lastPressure=now
                    if(now-lastRateChange>=500 && networkPressure.getAndSet(false)) {
                        changeRate(maxOf(minBitrate,(bitrate*80L/100).toInt()),now)
                        lastRateChange=now
                    }
                } else if(acknowledged && bitrate<targetBitrate && now-lastPressure>=20_000 && now-lastRateChange>=10_000) {
                    changeRate(minOf(targetBitrate,bitrate+maxOf(50_000,bitrate/50)),now)
                }
                if(acknowledged && now-lastSync>=150 && requestSync.getAndSet(false)) {
                    runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0) }) }
                    lastSync=now
                }
                val index=codec.dequeueOutputBuffer(info,5000)
                if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f=codec.outputFormat
                    config=(0..2).mapNotNull { n-> f.getByteBuffer("csd-$n")?.duplicate()?.let { b->ByteArray(b.remaining()).also{b.get(it)} } }.fold(ByteArray(0)){a,b->a+b}
                } else if(index>=0) {
                    val flags=info.flags
                    val bytes=try {
                        val b=codec.getOutputBuffer(index) ?: continue
                        b.position(info.offset); b.limit(info.offset+info.size)
                        ByteArray(info.size).also { b.get(it) }
                    } finally { codec.releaseOutputBuffer(index,false) }
                    if(flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG!=0) { if(bytes.isNotEmpty()) config=bytes; continue }
                    if(!acknowledged || bytes.isEmpty() || token!=encoderToken) continue
                    val key=flags and MediaCodec.BUFFER_FLAG_KEY_FRAME!=0
                    if(needsKey && !key) continue
                    val id=frameId.incrementAndGet()
                    val queuedNs=System.nanoTime()
                    val unit=if(key) OutgoingVideo(id,Wire.keyUnit(config,bytes),Wire.KEY or Wire.CONFIG,bitrate,queuedNs)
                        else OutgoingVideo(id,bytes,0,bitrate,queuedNs)
                    if(!sendQueue.offer(unit)) {
                        // Do not discard just one reference picture and keep its dependents.
                        // Clear the backlog and resume only at a fresh random-access picture.
                        sendQueue.clear()
                        networkPressure.set(true)
                        val drops=localDrops.incrementAndGet()
                        android.util.Log.w("UDP-RDP","Video send backlog reset: $drops")
                        needsKey=true
                        if(!key) { requestSync.set(true); continue }
                        if(!sendQueue.offer(unit)) { requestSync.set(true); continue }
                    }
                    if(key) needsKey=false
                }
            }
        } catch(e:Exception) { if(active.get() && token==encoderToken) handler.post { fail(e) } }
        finally {
            sending.set(false); sendQueue.clear(); sendWorker.interrupt()
            runCatching { sendWorker.join(250) }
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
                val p=DatagramPacket(data,data.size)
                while(active.get()) {
                    val current=spec ?: break
                    val now=SystemClock.elapsedRealtime()
                    if(now-lastStart>=250) {
                        Wire.send(s,h,Wire.CONTROL,Wire.control("start",session,current.json()))
                        lastStart=now
                    }
                    p.length=data.size
                    try {
                        s.receive(p)
                        val j=Wire.parse(data,p.length)
                        if(p.address==h && j?.optString("session")==session) {
                            if(j.optString("type")=="stop") { handler.post { stopSelf() }; break }
                            if(j.optInt("generation")==spec?.generation) {
                                if(j.optString("type")=="ack" && j.optInt("wire")==Wire.VERSION) { acknowledged=true; lastAck=SystemClock.elapsedRealtime() }
                                if(j.optString("type")=="idr" && j.optInt("wire")==Wire.VERSION) {
                                    if(j.optBoolean("requestIdr",true)) requestSync.set(true)
                                    if(j.optBoolean("networkLoss")) networkPressure.set(true)
                                }
                            }
                        }
                    } catch(_:SocketTimeoutException) {}
                    if(SystemClock.elapsedRealtime()-lastAck>10000) { handler.post { fail(IllegalStateException("Нет ответа от телевизора")) }; break }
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
                while(active.get() && token==audioToken) {
                    val n=record.read(pcm,0,pcm.size,AudioRecord.READ_BLOCKING)
                    if(n<=0) continue
                    if(acknowledged && n%4==0) {
                        val bytes=ByteBuffer.allocate(16+n).putInt(Wire.MAGIC).putInt(audioId.incrementAndGet()).putLong(SystemClock.elapsedRealtimeNanos()).put(pcm,0,n).array()
                        Wire.send(audioSocket!!,host!!,Wire.AUDIO,bytes)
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
            if(m.widthPixels!=sourceW || m.heightPixels!=sourceH) runCatching { reconfigure(m.widthPixels,m.heightPixels) }.onFailure { fail(it) }
        }
    }
    override fun onDestroy() {
        active.set(false); running=false; encoderToken++; audioToken++
        runCatching { val s=control; val h=host; if(s!=null && h!=null) thread { runCatching { Wire.send(s,h,Wire.CONTROL,Wire.control("stop",session)) }; s.close() } }
        video?.close(); audioSocket?.close()
        runCatching { display?.release() }; runCatching { encodeThread?.join(500) }; runCatching { encoder?.stop() }; runCatching { encoder?.release() }; surface?.release()
        runCatching { projection?.unregisterCallback(callback); projection?.stop() }
        stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy()
    }
}
