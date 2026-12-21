package com.udprdp.common

/** Fixed 5 ms PCM or Opus packets. RX and playout share only this short monitor;
 * no socket, AudioTrack, or sleeping operation runs while holding it.
 * Signed sequence differences support Int wrap within the small window. */
class AudioJitterBuffer(private val maxFrames:Int=AudioQueuePolicy.MAX_FRAMES) {
    // Power of two prevents slot aliasing across signed Int sequence wrap.
    private val capacity=16
    companion object { const val BYTES=960; const val FRAMES=240; const val WAIT=0; const val GAP=-1 }
    enum class Offer { ACCEPTED, REORDERED, LATE }
    private val data=Array(capacity){ByteArray(BYTES)}
    private val lengths=IntArray(capacity)
    private val seq=IntArray(capacity)
    private val arrival=LongArray(capacity)
    private val used=BooleanArray(capacity)
    private var expected=0
    private var initialized=false
    private var newestStamp=0L
    private var discarded=0
    private var missing=0
    private var discontinuity=false
    private var count=0
    private var starvationCredit=0
    @get:Synchronized val frames:Int get()=count*FRAMES
    /** A synthesized block during an empty queue may already cover a later
     * discovered sequence hole. Never advance the sequence on speculation. */
    @Synchronized fun noteStarvation(){starvationCredit=(starvationCredit+1).coerceAtMost(3)}
    @Synchronized fun takeDiscarded():Int=discarded.also{discarded=0}
    @Synchronized fun takeMissing():Int=missing.also{missing=0}
    @Synchronized fun takeDiscontinuity():Boolean=discontinuity.also{discontinuity=false}
    private fun skipOne() {
        val i=Math.floorMod(expected,capacity)
        if(used[i] && seq[i]==expected){used[i]=false;count--;discarded+=FRAMES}
        else missing++
        expected++;discontinuity=true
    }
    @Synchronized fun offer(id:Int,bytes:ByteArray,offset:Int,senderNs:Long,now:Long,payloadBytes:Int=BYTES):Offer {
        require(payloadBytes==BYTES || payloadBytes==OpusPacket.BYTES)
        require(offset>=0 && offset<=bytes.size-payloadBytes)
        if(!initialized){expected=id;initialized=true}
        val delta=id-expected
        if(delta<0 || (senderNs>0 && newestStamp>senderNs && newestStamp-senderNs>maxFrames*1_000_000_000L/48000))return Offer.LATE
        if(delta>=capacity*2) {
            discarded+=count*FRAMES
            missing+=(delta-count).coerceIn(0,10000)
            used.fill(false);count=0;starvationCredit=0;expected=id;discontinuity=true
        } else while(id-expected>=capacity)skipOne()
        val i=Math.floorMod(id,capacity)
        if(used[i] && seq[i]==id)return Offer.LATE
        val reordered=id!=expected && !used[Math.floorMod(expected,capacity)]
        bytes.copyInto(data[i],0,offset,offset+payloadBytes)
        lengths[i]=payloadBytes
        if(!used[i])count++
        used[i]=true;seq[i]=id;arrival[i]=now
        newestStamp=maxOf(newestStamp,senderNs)
        // Physical slot count accommodates reordering; PCM backlog uses the selected hard cap.
        trim(maxFrames,now)
        return if(reordered)Offer.REORDERED else Offer.ACCEPTED
    }
    /** Keep total software + hardware PCM within the latency budget.
     * Drop only queued packets, never an AudioTrack-owned buffer. */
    @Synchronized fun trim(maxFrames:Int,now:Long) {
        while(count>0) {
            val i=nearest() 
            if(i<0)break
            if(count*FRAMES<=maxFrames && now-arrival[i]<=maxOf(30_000_000L,this.maxFrames*1_000_000_000L/48000))break
            val delta=seq[i]-expected
            if(delta>0){missing+=delta;expected=seq[i];starvationCredit=0}
            skipOne()
        }
    }
    private fun nearest():Int {
        if(count==0)return -1
        val slot=Math.floorMod(expected,capacity)
        if(used[slot] && seq[slot]==expected)return slot
        var index=-1;var delta=Int.MAX_VALUE
        for(i in used.indices)if(used[i]){
            val d=seq[i]-expected
            if(d in 0 until delta){index=i;delta=d}
        }
        return index
    }
    /** Wait only while actual hardware headroom permits it. A missing packet
     * is declared at the playout deadline, not immediately on UDP reordering. */
    @Synchronized fun take(out:ByteArray,now:Long,headroomFrames:Int,priming:Boolean=false):Int {
        if(!initialized)return WAIT
        val i=Math.floorMod(expected,capacity)
        if(used[i] && seq[i]==expected){
            val size=lengths[i]
            data[i].copyInto(out,0,0,size);used[i]=false;count--;expected++;starvationCredit=0;return size
        }
        val next=nearest()
        if(next<0)return WAIT
        // Reordering age alone is not a playout deadline: real PCM may still arrive.
        if(headroomFrames>AudioPlayoutBudget.DEADLINE_FRAMES && (!priming || now-arrival[next]<10_000_000L))return WAIT
        val gap=(seq[next]-expected).coerceIn(1,10000)
        val covered=minOf(gap,starvationCredit)
        if(covered>0){
            missing+=covered;expected+=covered;starvationCredit=0;discontinuity=true
            if(covered==gap)return take(out,now,headroomFrames,priming)
        }
        val left=gap-covered
        // Preserve the duration of short holes. For larger outages skip
        // stale time rather than accumulate a long concealment queue.
        val skip=if(left<=2)1 else left
        missing+=skip;expected+=skip;discontinuity=true
        return GAP
    }
}
