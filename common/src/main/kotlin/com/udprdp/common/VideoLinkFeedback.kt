package com.udprdp.common

/** Distinguish packet repair from congestion inside the receiver. Counters
 * are interval deltas; the control owner deduplicates by generation/epoch. */
data class VideoLinkFeedback(val sequence:Long,val packets:Int,val repaired:Long,
    val missingShards:Long,val expired:Long,val socketDrops:Long,val fullBatches:Long,
    val pendingPeak:Long,val lateFrames:Long,val decoderOverload:Int) {
    fun receiverPressure():Boolean=socketDrops>=2 ||
        (fullBatches>=4 && pendingPeak>=4 && lateFrames>=2) ||
        (packets>=32 && expired>=3 && missingShards*5>=packets.toLong())
    fun repairPressure():Boolean=!receiverPressure() &&
        (FecPressurePolicy.alert(repaired,packets) || (expired>=2 && missingShards>=4))
}
