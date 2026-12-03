package com.udprdp.common

/** Preserve timestamp order when an immediate picture follows a scheduled one.
 * The 30 FPS mode also reserves at most one picture per fixed presentation
 * slot, within the caller's existing wait budget. No sleeping or extra queue.
 * All values use the receiver clock. */
class SurfaceTimeline {
    private var previous=Long.MIN_VALUE
    private var origin=Long.MIN_VALUE
    private var lastSlot=-1L
    fun reset(){previous=Long.MIN_VALUE;origin=Long.MIN_VALUE;lastSlot=-1L}
    /** A late picture may use the current slot, never a backlog of old slots.
     * Choose the latest affordable slot; skip excess decoded pictures.
     * A late release can jitter around the grid but does not move its phase. */
    fun target30(now:Long,requested:Long,waitNs:Long):Long? {
        val deadline=now+waitNs.coerceIn(0L,17_000_000L)
        if(origin==Long.MIN_VALUE)origin=maxOf(previous,requested.coerceIn(now,deadline))
        if(origin>deadline)return null
        // Integer rational grid: 30 slots per second without cumulative rounding.
        // Permit sub-millisecond early release rather than discard a frame
        // merely because the source PTS was rounded to microseconds.
        val elapsed=deadline-origin+1_000_000L
        val slot=(elapsed/1_000_000_000L)*30L+(elapsed%1_000_000_000L)*30L/1_000_000_000L
        if(slot<=lastSlot)return null
        val due=origin+(slot/30L)*1_000_000_000L+((slot%30L)*1_000_000_000L+29L)/30L
        val next=maxOf(now,minOf(due,deadline),if(previous==Long.MIN_VALUE)now else previous+1L)
        if(next>deadline)return null
        // No nearly simultaneous releases when a late picture precedes the next slot.
        if(previous!=Long.MIN_VALUE && next-previous<16_666_666L)return null
        lastSlot=slot;previous=next
        return next
    }
    fun target(now:Long,requested:Long):Long {
        origin=Long.MIN_VALUE;lastSlot=-1L
        val next=maxOf(now,requested,if(previous==Long.MIN_VALUE)now else previous+1L)
        previous=next
        return next
    }
}
