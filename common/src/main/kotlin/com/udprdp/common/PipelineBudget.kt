package com.udprdp.common

/** Shared queue and playout limits. Unknown cross-device timestamps never
 * force a drop. The target excludes physical panel processing. */
class PipelineBudget(fps:Int,maxPacingNs:Long=17_000_000L,wifiShortEdge:Int?=null) {
    // All values are the historical limits. Separate immutable entries let us
    // tune one negotiated Wi-Fi size/FPS pair without altering another pair.
    // The native-size fallback is keyed by actual geometry, not the UI preset.
    private data class Limits(
        val sendQueueNs:Long,val keyQueueNs:Long,val decodeQueueNs:Long,
        val catchUpNs:Long,val deltaAgeNs:Long,val totalNs:Long,
        val recoveryDeltaAgeNs:Long=120_000_000L,val normalSendExtraNs:Long=32_000_000L,
        val keySendCapNs:Long=120_000_000L,val largeDeltaSendCapNs:Long=90_000_000L,
        val deltaSendCapNs:Long=45_000_000L)
    companion object {
        private fun legacyLimits(fps:Int):Limits {
            val p=1_000_000_000L/fps.coerceIn(1,240)
            return Limits((p*2).coerceIn(20_000_000L,45_000_000L),
                (p*4).coerceIn(40_000_000L,120_000_000L),
                (p*3).coerceIn(25_000_000L,50_000_000L),p*2,
                (p*7).coerceIn(100_000_000L,180_000_000L),
                (p*4).coerceIn(55_000_000L,100_000_000L))
        }
        private val hd30=legacyLimits(30)
        private val fullHd30=legacyLimits(30)
        private val qhd30=legacyLimits(30)
        private val other30=legacyLimits(30)
        private val hd60=legacyLimits(60)
        private val fullHd60=legacyLimits(60)
        private val qhd60=legacyLimits(60)
        private val other60=legacyLimits(60)
        fun forStream(spec:StreamSpec,usb:Boolean,maxPacingNs:Long=17_000_000L):PipelineBudget =
            PipelineBudget(spec.fps,maxPacingNs,
                if(!usb && spec.transport=="native")minOf(spec.width,spec.height) else null)
    }
    private val period=1_000_000_000L/fps.coerceIn(1,240)
    private val limits=when {
        wifiShortEdge==null -> legacyLimits(fps)
        fps==30 -> when(wifiShortEdge){720->hd30;1080->fullHd30;1440->qhd30;else->other30}
        fps==60 -> when(wifiShortEdge){720->hd60;1080->fullHd60;1440->qhd60;else->other60}
        else -> legacyLimits(fps)
    }
    val sendQueueNs=limits.sendQueueNs
    val keyQueueNs=limits.keyQueueNs
    fun sendAgeLimit(key:Boolean):Long=if(key)keyQueueNs else sendQueueNs
    // A large IDR monopolizes the single TX worker. Preserve the reference
    // chain briefly rather than immediately destroying it and requesting
    // another large IDR. Never expand normal steady-state buffering.
    val recoveryQueueCapacity=8
    val recoveryWindowNs=180_000_000L
    fun recoverySendAgeLimit(key:Boolean,recovering:Boolean):Long =
        if(!key && recovering)limits.recoveryDeltaAgeNs else sendAgeLimit(key)
    // UDP admission fixes the per-AU budget; an expiring admission window
    // must not retroactively shrink an already queued reference picture.
    // Reliable TCP retains its existing live-window policy.
    fun queuedRecovery(nativeUdp:Boolean,admittedInRecovery:Boolean,activeWindow:Boolean):Boolean =
        if(nativeUdp)admittedInRecovery else activeWindow
    // A soft RTT hint alone must not prolong a large recovery IDR at 60 FPS.
    // Actual congestion still wins; native socket pressure and slow cadence
    // retain their own unchanged guards.
    fun adaptiveSendSmoothing(congested:Boolean,smooth:Boolean,recoveryKey:Boolean,bytes:Int,bitrate:Int):Boolean =
        congested || (smooth && !(recoveryKey && period==1_000_000_000L/60 && bytes>=64*1024 && bitrate in 1..16_000_000))
    // Queue age consumes the same deadline as native TX; recovery retains its bounded window.
    fun largeDelta(key:Boolean,bytes:Int):Boolean = !key && bytes>=128*1024
    fun opensDeltaWindow(key:Boolean,bytes:Int,recovering:Boolean,queueEmpty:Boolean):Boolean =
        largeDelta(key,bytes) && !recovering && queueEmpty
    // Only an already queued P in the original large-P window may recover
    // scheduler wake overshoot; do not grant any additional admission or age.
    fun deltaWakeDeadline(untilNs:Long,nowNs:Long,ageNs:Long):Long =
        if(period==1_000_000_000L/60 && untilNs>nowNs &&
            untilNs-nowNs<=recoveryWindowNs && ageNs>=period)untilNs else 0L
    // A ready random-access AU can replace an old prefix without breaking its successors.
    // During an existing burst window, reserve the next slot for a large key.
    fun replaceStalePrefix(nativeFast:Boolean,oldestAgeNs:Long,largeKeyInRecovery:Boolean=false):Boolean =
        nativeFast && period==1_000_000_000L/60 && oldestAgeNs>(if(largeKeyInRecovery)period else sendQueueNs)
    fun nativeSendBudgetUs(key:Boolean,recovering:Boolean,ageNs:Long,bytes:Int=0):Int {
        val large=recovering && largeDelta(key,bytes)
        val total=if(large)limits.recoveryDeltaAgeNs else if(key || recovering)recoveryWindowNs else sendQueueNs+limits.normalSendExtraNs
        val native=if(key)limits.keySendCapNs else if(large)limits.largeDeltaSendCapNs else limits.deltaSendCapNs
        return (minOf(native,total-ageNs.coerceAtLeast(0)).coerceAtLeast(0)/1000).toInt()
    }
    // TCP cannot abandon part of an AU and continue the same byte stream.
    // Give keyframes a separate bounded deadline, without enlarging UDP queues.
    fun tcpQueueAgeLimit(key:Boolean,recovering:Boolean):Long =
        if(key || recovering)120_000_000L else sendQueueNs
    fun tcpSendBudgetUs(key:Boolean,recovering:Boolean,ageNs:Long):Int {
        val total=if(key || recovering)180_000_000L else 75_000_000L
        return (minOf(if(key)150_000_000L else 60_000_000L,total-ageNs.coerceAtLeast(0)).coerceAtLeast(0)/1000).toInt()
    }
    // Optional work should not consume the remainder of an already old AU.
    fun canPrepare(key:Boolean,ageNs:Long):Boolean=ageNs in 0..sendAgeLimit(key)/2
    val decodeQueueNs=limits.decodeQueueNs
    val catchUpNs=limits.catchUpNs
    // Network reordering may legitimately consume part of this budget. Do not
    // grant a second full latency window after native assembly completes.
    val deltaAgeNs=limits.deltaAgeNs
    fun decodeDeadline(assembledNs:Long,firstPacketNs:Long):Long =
        minOf(assembledNs+decodeQueueNs,firstPacketNs+deltaAgeNs)
    private val totalNs=limits.totalNs
    private val pacingLimitNs=minOf(FramePacer.waitLimitNs(fps.coerceIn(1,240),maxPacingNs),
        (if(maxPacingNs>FramePacer.DEFAULT_WAIT_MS*1_000_000L)period*2 else period)+333_334L)
    fun pacingBudget(captureAgeUs:Long,localAgeNs:Long):Long {
        val remainingLocal=(decodeQueueNs-localAgeNs).coerceAtLeast(0)
        val remainingTotal=if(captureAgeUs in 0..2_000_000L)(totalNs-captureAgeUs*1000).coerceAtLeast(0) else Long.MAX_VALUE
        return minOf(pacingLimitNs,remainingLocal,remainingTotal)
    }
}
