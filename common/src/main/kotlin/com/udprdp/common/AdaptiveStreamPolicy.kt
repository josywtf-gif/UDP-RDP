package com.udprdp.common

/** Single decision point for protection and video rate. Corrected shards
 * strengthen parity, not bitrate cuts. Source stalls are not clean-link
 * evidence; genuine network loss may still be handled during a stall. */
class AdaptiveStreamPolicy(target:Int,codecMin:Int,enabled:Boolean,initial:Int) {
    private val rate=GameRatePolicy(target,codecMin,enabled,initial)
    private val fec=FecPolicy()
    data class Decision(val bitrate:Int,val parity:Int)
    fun update(now:Long,network:Boolean,local:Boolean,severe:Boolean,loss:Boolean,
               repairPressure:Boolean,activeTraffic:Boolean,sourceFresh:Boolean):Decision {
        val parity=fec.update(now,loss||repairPressure)
        val bitrate=rate.update(now,network,local&&sourceFresh,severe,loss,activeTraffic&&sourceFresh)
        return Decision(bitrate,parity)
    }
}
