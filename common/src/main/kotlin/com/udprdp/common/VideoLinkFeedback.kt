package com.udprdp.common

/** Distinguish packet repair from congestion inside the receiver. Counters
 * are interval deltas; the control owner deduplicates by generation/epoch. */
data class VideoLinkFeedback(val sequence:Long,val packets:Int,val repaired:Long,
    val missingShards:Long,val expired:Long,val socketDrops:Long,val fullBatches:Long,
    val pendingPeak:Long,val lateFrames:Long,val decoderOverload:Int) {
    companion object {
        // Old peers may omit decoderEpoch in ACK. Keep sequence filtering in that case.
        fun accepts(epoch:Long,sequence:Long,activeEpoch:Long,lastEpoch:Long,lastSequence:Long):Boolean =
            epoch>=0 && (activeEpoch==0L || epoch==activeEpoch) && sequence>0 &&
                (epoch>lastEpoch || (epoch==lastEpoch && sequence>lastSequence))
    }
    // Packet erasures alone do not prove socket saturation or decoder overload.
    fun receiverPressure():Boolean=socketDrops>=2 ||
        (fullBatches>=4 && pendingPeak>=4 && lateFrames>=2)
    // A single report is only evidence; LinkPressure requires a second
    // consecutive loss report before changing recovery traffic.
    fun severeRecoveryLoss():Boolean=expired>=1 && missingShards>=6
    fun repairPressure(protectSingleExpiry:Boolean=false):Boolean=!receiverPressure() &&
        (FecPressurePolicy.alert(repaired,packets) ||
            (expired>=2 && missingShards>=4 && lateFrames<expired) ||
            (protectSingleExpiry && expired>=1 && missingShards>0))
}
