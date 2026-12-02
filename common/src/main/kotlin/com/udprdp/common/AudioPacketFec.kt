package com.udprdp.common

/**
 * Optional systematic XOR FEC for four equal-sized 5 ms audio packets. Data packets keep
 * their old layout. Parity is one distinct 16+960 byte datagram, negotiated
 * through START/ACK. Only recover before the ordinary playout deadline.
 * All instances are confined to their audio network worker.
 */
object AudioPacketFec {
    const val VERSION=1
    const val MAGIC=0x55414631 // UAF1
    const val COUNT=4
    const val BYTES=AudioJitterBuffer.BYTES
    const val HEADER=16
    private const val ALL=15
    private fun base(id:Int)=id and -COUNT
    private fun xor(dst:ByteArray,src:ByteArray,offset:Int){
        for(i in dst.indices)dst[i]=(dst[i].toInt() xor src[offset+i].toInt()).toByte()
    }
    class Sender(payloadBytes:Int=BYTES) {
        init { require(payloadBytes in 1..BYTES) }
        private var valid=false
        private var current=0
        private var mask=0
        val parity=ByteArray(payloadBytes)
        var groupBase=0;private set
        fun reset(){valid=false;mask=0}
        fun add(id:Int,pcm:ByteArray,offset:Int=0):Boolean {
            val b=base(id)
            if(!valid || current!=b){valid=true;current=b;mask=0;parity.fill(0)}
            val bit=1 shl (id and (COUNT-1))
            if(mask and bit!=0)return false
            xor(parity,pcm,offset);mask=mask or bit
            if(mask!=ALL)return false
            groupBase=current
            return true
        }
    }
    data class Repair(val id:Int,val pcm:ByteArray)
    class Receiver(payloadBytes:Int=BYTES) {
        init { require(payloadBytes in 1..BYTES) }
        private class Block(payloadBytes:Int) {
            var valid=false;var base=0;var first=0L;var mask=0;var parity=false
            val xor=ByteArray(payloadBytes)
            fun reset(id:Int,now:Long){valid=true;base=id;first=now;mask=0;parity=false;xor.fill(0)}
        }
        // 4 blocks (80 ms), no unbounded history or dynamic packet buffers.
        private val blocks=Array(4){Block(payloadBytes)}
        private var newest=0
        private var initialized=false
        private fun block(id:Int,now:Long):Block? {
            val b=base(id)
            if(!initialized){newest=b;initialized=true}
            val delta=b-newest
            if(delta>0)newest=b
            else if(delta<=-COUNT*blocks.size)return null
            val slot=blocks[(b ushr 2) and (blocks.size-1)]
            if(!slot.valid || slot.base!=b)slot.reset(b,now)
            if(now-slot.first>80_000_000L)return null
            return slot
        }
        private fun repair(b:Block):Repair? {
            if(!b.parity || Integer.bitCount(b.mask)!=COUNT-1)return null
            val missing=Integer.numberOfTrailingZeros((b.mask xor ALL) and ALL)
            b.mask=ALL
            // Borrowed only for immediate queue.offer(), which copies it.
            return Repair(b.base+missing,b.xor)
        }
        fun data(id:Int,pcm:ByteArray,offset:Int,now:Long):Repair? {
            val b=block(id,now) ?: return null
            val bit=1 shl (id and (COUNT-1))
            if(b.mask and bit!=0)return null
            xor(b.xor,pcm,offset);b.mask=b.mask or bit
            return repair(b)
        }
        fun parity(id:Int,pcm:ByteArray,offset:Int,now:Long):Repair? {
            if(id!=base(id))return null
            val b=block(id,now) ?: return null
            if(b.parity)return null
            b.parity=true;xor(b.xor,pcm,offset)
            return repair(b)
        }
    }
}
