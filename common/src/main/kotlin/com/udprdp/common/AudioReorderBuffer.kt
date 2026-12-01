package com.udprdp.common

/** Two-packet reorder window, maximum 5 ms. No retransmission, allocations
 * in offer(), or artificial gap wait when the queue has no headroom. */
class AudioReorderBuffer(maxBytes:Int,
    private val deliver:(ByteArray,Int,Int)->Unit,private val missing:(Int)->Unit) {
    enum class Result { DELIVERED, HELD, LATE }
    private val slots=Array(2){ByteArray(maxBytes)}
    private val seqs=IntArray(2)
    private val sizes=IntArray(2)
    private var expected:Int?=null
    private var deadline=0L
    val pendingFrames:Int get()=(sizes[0]+sizes[1])/4
    private fun drain() {
        while(true) {
            val next=expected ?: return
            val i=sizes.indices.firstOrNull{sizes[it]>0 && seqs[it]==next} ?: break
            val length=sizes[i];sizes[i]=0;expected=next+1
            deliver(slots[i],0,length)
        }
        if(pendingFrames==0)deadline=0L
    }
    fun expire(now:Long) {
        if(deadline==0L || now<deadline)return
        while(pendingFrames>0) {
            val next=expected ?: break
            val i=sizes.indices.filter{sizes[it]>0}.minByOrNull{seqs[it]-next} ?: break
            val delta=seqs[i]-next
            if(delta>0)missing(delta.coerceAtMost(10000))
            expected=seqs[i];drain()
        }
        deadline=0L
    }
    fun offer(seq:Int,bytes:ByteArray,from:Int,length:Int,now:Long,freeFrames:Int):Result {
        require(length>0 && length%4==0 && length<=slots[0].size)
        expire(now)
        if(expected==null)expected=seq
        val delta=seq-expected!!
        if(delta<0 || sizes.indices.any{sizes[it]>0 && seqs[it]==seq})return Result.LATE
        if(delta==0) {
            expected=seq+1;deliver(bytes,from,length);drain();return Result.DELIVERED
        }
        val slot=sizes.indices.firstOrNull{sizes[it]==0}
        if(delta<=2 && slot!=null && pendingFrames+length/4<=freeFrames) {
            bytes.copyInto(slots[slot],0,from,from+length)
            sizes[slot]=length;seqs[slot]=seq
            if(deadline==0L)deadline=now+5_000_000L
            return Result.HELD
        }
        // Flush older held packets before jumping forward. Never play stale data.
        if(pendingFrames>0)expire(Long.MAX_VALUE)
        val skip=seq-expected!!
        if(skip<0)return Result.LATE
        if(skip>0)missing(skip.coerceAtMost(10000))
        expected=seq+1;deliver(bytes,from,length);return Result.DELIVERED
    }
}
