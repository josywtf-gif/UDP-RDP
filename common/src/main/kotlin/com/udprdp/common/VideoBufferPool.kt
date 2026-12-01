package com.udprdp.common

import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** Bounded direct storage, owned by exactly one encoder or network worker.
 * JNI may borrow it only synchronously; never recycle until send returns.
 * Size classes avoid allocating one native buffer per variable-sized AU. */
class VideoBufferPool(private val maxCachedBytes:Int=8*1024*1024,private val maxCached:Int=8,
                      private val maxLiveBytes:Int=24*1024*1024) {
    companion object { const val MAX_FRAME=4*1024*1024 }
    private val free=ArrayList<ByteBuffer>()
    private var cachedBytes=0
    private var inUseBytes=0
    private var created=0L
    private var reused=0L
    data class Stats(val allocated:Long,val reused:Long,val cachedBytes:Int,val inUseBytes:Int=0)
    class Lease internal constructor(private val owner:VideoBufferPool,val buffer:ByteBuffer,val size:Int):AutoCloseable {
        private val closed=AtomicBoolean()
        override fun close(){if(closed.compareAndSet(false,true))owner.recycle(buffer)}
    }
    fun acquire(size:Int):Lease=checkNotNull(tryAcquire(size)){"Video buffer budget exhausted"}
    @Synchronized fun tryAcquire(size:Int):Lease? {
        require(size in 1..MAX_FRAME)
        var capacity=4096
        while(capacity<size)capacity*=2
        var index=-1
        var best=Int.MAX_VALUE
        for(i in free.indices){
            val available=free[i].capacity()
            if(available>=capacity && available<=capacity*2 && available<=maxLiveBytes-inUseBytes && available<best){index=i;best=available}
        }
        val b=if(index>=0){reused++;free.removeAt(index).also{cachedBytes-=it.capacity()}}
            else {
                if(capacity>maxLiveBytes-inUseBytes)return null
                while(free.isNotEmpty() && inUseBytes+cachedBytes+capacity>maxLiveBytes)
                    cachedBytes-=free.removeAt(0).capacity()
                val allocated=try{ByteBuffer.allocateDirect(capacity)}catch(_:OutOfMemoryError){return null}
                created++;allocated
            }
        inUseBytes+=b.capacity()
        b.clear();b.limit(size)
        return Lease(this,b,size)
    }
    @Synchronized private fun recycle(b:ByteBuffer){
        inUseBytes-=b.capacity()
        if(maxCached<=0||b.capacity()>maxCachedBytes)return
        // Evict the oldest idle size class instead of repeatedly allocating
        // larger AUs when a cache full of small frames cannot satisfy them.
        while(free.isNotEmpty()&&(free.size>=maxCached||cachedBytes+b.capacity()>maxCachedBytes)){
            cachedBytes-=free.removeAt(0).capacity()
        }
        b.clear();free.add(b);cachedBytes+=b.capacity()
    }
    @Synchronized fun stats()=Stats(created,reused,cachedBytes,inUseBytes)
}
