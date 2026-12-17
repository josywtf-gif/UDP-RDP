package com.udprdp.common

/** Independent negotiated-FPS tuning; baseline beta.279 with the USB default wait reduced to 12 ms.
 * Resolution, measured source cadence and hard safety bounds remain independent. */
object FixedFpsPolicy {
    data class Budget(val sendNs:Long,val keyNs:Long,val decodeNs:Long,
        val deltaNs:Long,val totalNs:Long,val fastRecovery:Boolean)
    data class Codec(val cap:Float,val headroomRate:Int,val lowLatencyRate:Int,val qpMin:Int)
    data class Presentation(val defaultWaitMs:Int,val gamingWaitMs:Int,val usbWaitMs:Int,
        val minBudgetNs:Long,val jitterMarginNs:Long,val riseNs:Long,val fallNs:Long,
        val phaseBackNs:Long,val phaseForwardNs:Long,val lateUs:Long,
        val queueCapacity:Int,val keyInputWaitNs:Long,val deltaInputWaitNs:Long)
    data class Idr(val localMs:Long,val pressureLocalMs:Long,val remoteMs:Long,
        val pressureRemoteMs:Long,val sentMs:Long,val cascadeMs:Long,
        val pressureCascadeMs:Long,val retryMs:Long,val pressureRetryMs:Long,
        val confirmMs:Long,val pressureConfirmMs:Long,val pressureNeedsKeyMs:Long)
    data class Mode(val budget:Budget,val codec:Codec,val presentation:Presentation,val idr:Idr)

    val FPS30=Mode(
        Budget(45_000_000L,120_000_000L,50_000_000L,180_000_000L,100_000_000L,false),
        Codec(31f,60,45,24),
        Presentation(17,17,12,8_000_000L,4_000_000L,1_000_000L,250_000L,
            500_000L,1_000_000L,75_000L,4,25_000_000L,25_000_000L),
        Idr(160L,450L,450L,750L,250L,600L,750L,350L,1000L,350L,600L,450L))
    val FPS60=Mode(
        Budget(33_333_332L,66_666_664L,49_999_998L,116_666_662L,66_666_664L,true),
        Codec(70f,120,90,24),
        Presentation(17,14,12,8_000_000L,4_000_000L,1_000_000L,250_000L,
            500_000L,1_000_000L,75_000L,6,40_000_000L,25_000_000L),
        Idr(160L,450L,450L,750L,250L,600L,750L,350L,1000L,350L,600L,450L))

    fun forFps(fps:Int):Mode?=when(fps){30->FPS30;60->FPS60;else->null}
}
