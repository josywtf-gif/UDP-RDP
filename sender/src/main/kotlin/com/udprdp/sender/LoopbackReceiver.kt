package com.udprdp.sender

import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Handler
import android.os.SystemClock
import com.udprdp.common.*
import com.udprdp.receiver.Playback
import com.udprdp.receiver.SessionAudio
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Owns only the local consumer; capture, codec, RTP, recovery and pacing are
 * the ordinary sender and receiver paths. No visible Surface or audio echo. */
internal class LoopbackReceiver(
    val spec:StreamSpec,host:InetAddress,options:ReceiverOptions,main:Handler,
    refresh:()->Float,ltr:LoopbackLtr?,requestKey:(Boolean,Boolean,Boolean,Boolean,Long,Boolean)->Unit,
    report:(String,Long,List<Double?>)->Unit,error:(Throwable)->Unit
) {
    private val closing=AtomicBoolean(false)
    private val stopped=CountDownLatch(1)
    private val images=AtomicLong()
    private val reader=ImageReader.newInstance(spec.width,spec.height,ImageFormat.PRIVATE,2,HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
    private val watch=RecoveryWatch().apply { reset(SystemClock.elapsedRealtime()) }
    private var stalled=false
    val consumed:Long get()=images.get()
    val playback:Playback
    init {
        try {
            reader.setOnImageAvailableListener({ source ->
                // Keep draining until the codec releases its surface. No pixel readback.
                runCatching { source.acquireLatestImage()?.use { images.incrementAndGet() } }
            },main)
            playback=Playback(spec,reader.surface,host,options.low,false,options.balanced,refresh(),
                requestKey,report,displayRefresh=refresh,sessionAudio=SessionAudio(host),
                requestedPacerWaitMs=options.pacerWaitMs,phaseMode=options.phaseMode,localLoopback=true,loopbackLtr=ltr,error=error)
            playback.clockOffsetUs=0L // shared monotonic clock, RTT is not measured
        } catch(t:Throwable) { reader.close();throw t }
    }
    fun start(){playback.start()}
    /** Called by the service's existing main-thread watchdog. */
    fun poll(now:Long,sequence:Long,blocked:Boolean):RecoveryWatch.State {
        watch.heartbeat(now,sequence,playback.lastFrameReleasedMs,false,sourceBlocked=blocked)
        val state=watch.status(now,playback.lastFrameReleasedMs)
        if(state.videoStalled && !stalled)playback.requestRecovery()
        stalled=state.videoStalled
        return state
    }
    fun close(){
        if(closing.compareAndSet(false,true))playback.close {
            try { reader.setOnImageAvailableListener(null,null);reader.close() }
            finally { stopped.countDown() }
        }
    }
    fun awaitClosed(ms:Long)=stopped.await(ms,TimeUnit.MILLISECONDS)
    fun awaitClosed(){stopped.await()}
}
