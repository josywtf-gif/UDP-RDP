package com.udprdp.common

/** Preserve timestamp order when an immediate picture follows a scheduled one.
 * No sleeping, buffering or new future slot: the only extra wait can be a
 * previously submitted future target. All values use the receiver clock. */
class SurfaceTimeline {
    private var previous=Long.MIN_VALUE
    fun reset(){previous=Long.MIN_VALUE}
    fun target(now:Long,requested:Long):Long {
        val next=maxOf(now,requested,if(previous==Long.MIN_VALUE)now else previous+1L)
        previous=next
        return next
    }
}
