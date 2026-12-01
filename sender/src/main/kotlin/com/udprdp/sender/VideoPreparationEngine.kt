package com.udprdp.sender

import com.udprdp.common.NativeVideo
import com.udprdp.common.VideoBufferPool
import com.udprdp.common.Wire
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Only large UDP access units benefit from separate CRC/RS preparation.
 * Two reusable native slots: at most one network-owned and one look-ahead.
 * No payload copy, no extra queue and no reference to the socket owner.
 */
internal class VideoPreparationEngine:AutoCloseable {
    private val free=ArrayDeque<NativeVideo.Preparation>(2)
    private val slots=ArrayList<NativeVideo.Preparation>(2)
    private var disabled=false
    companion object {
        fun worthPreparing(size:Int,flags:Int):Boolean =
            size>=64*1024 || (flags and Wire.KEY!=0 && size>=32*1024)
    }
    class Lease internal constructor(private val owner:VideoPreparationEngine,val slot:NativeVideo.Preparation):AutoCloseable {
        private val closed=AtomicBoolean()
        override fun close(){if(closed.compareAndSet(false,true))owner.recycle(slot)}
    }
    @Synchronized private fun acquire():NativeVideo.Preparation? {
        if(disabled)return null
        free.pollFirst()?.let{return it}
        if(slots.size>=2)return null
        return NativeVideo.allocatePreparation()?.also{slots.add(it)}
    }
    @Synchronized private fun recycle(slot:NativeVideo.Preparation){free.addLast(slot)}

    /** Failure is optional: network still has the complete original AU. */
    fun prepare(payload:VideoBufferPool.Lease,flags:Int,fec:Int):Lease? {
        var slot:NativeVideo.Preparation?=null
        var transferred=false
        try {
            val acquired=acquire() ?: return null
            slot=acquired
            if(!acquired.prepare(payload.buffer,payload.size,flags,fec))return null
            val result=Lease(this,acquired)
            transferred=true
            return result
        } catch(_:LinkageError) {
            synchronized(this){disabled=true}
            return null
        } catch(_:Exception){return null}
        finally{if(!transferred)slot?.let{recycle(it)}}
    }
    /** Called only after both preparation and network workers have joined. */
    @Synchronized override fun close(){
        disabled=true
        slots.forEach{it.close()}
        slots.clear();free.clear()
    }
}
