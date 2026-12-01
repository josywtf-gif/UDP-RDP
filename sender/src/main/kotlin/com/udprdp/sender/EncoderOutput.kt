package com.udprdp.sender

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Optional callback-driven output for a surface-input encoder.
 * MediaCodec indices stay owned until the drain worker releases them.
 * Overflow is fatal for this generation: never silently lose references. */
internal class EncoderOutput:MediaCodec.Callback(),AutoCloseable {
    private data class Event(val index:Int,val info:MediaCodec.BufferInfo?=null,val format:MediaFormat?=null,val availableNs:Long=0L)
    private val worker=HandlerThread("encoder-callback",Process.THREAD_PRIORITY_DISPLAY).apply{start()}
    private val queue=ArrayBlockingQueue<Event>(32)
    private val closed=AtomicBoolean()
    private val failure=AtomicReference<Throwable?>()
    @Volatile var format:MediaFormat?=null
        private set
    var lastAvailableNs=0L
        private set
    fun install(codec:MediaCodec){codec.setCallback(this,Handler(worker.looper))}
    private fun offer(event:Event){
        if(!closed.get()&&!queue.offer(event))failure.compareAndSet(null,IllegalStateException("MediaCodec callback queue overflow"))
    }
    override fun onInputBufferAvailable(codec:MediaCodec,index:Int) {
        // Surface-input encoding must not request ordinary input buffers.
        if(!closed.get())failure.compareAndSet(null,IllegalStateException("Unexpected encoder input callback"))
    }
    override fun onOutputBufferAvailable(codec:MediaCodec,index:Int,info:MediaCodec.BufferInfo){
        val available=System.nanoTime()
        val copy=MediaCodec.BufferInfo().apply{set(info.offset,info.size,info.presentationTimeUs,info.flags)}
        offer(Event(index,copy,availableNs=available))
    }
    override fun onOutputFormatChanged(codec:MediaCodec,format:MediaFormat){offer(Event(MediaCodec.INFO_OUTPUT_FORMAT_CHANGED,format=format))}
    override fun onError(codec:MediaCodec,e:MediaCodec.CodecException){if(!closed.get())failure.compareAndSet(null,e)}
    fun next(info:MediaCodec.BufferInfo):Int {
        lastAvailableNs=0L
        failure.get()?.let{throw IllegalStateException("Async encoder failed",it)}
        val event=queue.poll(5,TimeUnit.MILLISECONDS) ?: return MediaCodec.INFO_TRY_AGAIN_LATER
        failure.get()?.let{throw IllegalStateException("Async encoder failed",it)}
        event.info?.let{info.set(it.offset,it.size,it.presentationTimeUs,it.flags)}
        event.format?.let{format=it}
        lastAvailableNs=event.availableNs
        return event.index
    }
    override fun close(){if(closed.compareAndSet(false,true)){queue.clear();worker.quitSafely()}}
}
