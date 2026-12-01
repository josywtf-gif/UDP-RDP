package com.udprdp.common

/** PCM stereo 48 kHz, 4 bytes per sample frame. Unsigned playback-head
 * arithmetic tolerates wrap, and a transient head ahead of writes is empty. */
object AudioQueuePolicy {
    const val MAX_FRAMES=1440
    const val TRACK_FRAMES=1200
    const val PRIME_FRAMES=720
    fun queuedFrames(written:Long,played:Int):Int {
        val delta=(written-(played.toLong() and 0xffffffffL)) and 0xffffffffL
        return if(delta>=0x80000000L)0 else delta.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    fun allowedBytes(queued:Int,remaining:Int):Int =
        minOf((MAX_FRAMES-queued.coerceIn(0,MAX_FRAMES))*4,remaining.coerceAtLeast(0))/4*4
}
