package com.udprdp.common

/** Control-worker pressure detection; bitrate decisions reuse its existing published state. */
class LinkPressure {
    private var pressureAt:Long?=null
    private var pressureVotes=0
    private var pressureUntil=0L
    fun observePressure(now:Long,events:Int) {
        if(events<=0)return
        pressureVotes=if(pressureAt?.let{now-it<=1000}==true) minOf(8,pressureVotes+events.coerceAtMost(8)) else events.coerceAtMost(8)
        pressureAt=now
        if(pressureVotes>=2)pressureUntil=maxOf(pressureUntil,now+1500)
    }
    // Consecutive severe erasure reports are a recovery-load signal, not
    // proof of local socket saturation. Reuse the same bounded pressure hold.
    private var recoveryLossAt:Long?=null
    fun observeRecoveryLoss(now:Long,severe:Boolean) {
        if(severe && recoveryLossAt?.let { now-it in 0L..1500L }==true)observePressure(now,2)
        recoveryLossAt=if(severe)now else null
    }
    fun congested(now:Long)=now<pressureUntil

    /** Encoder-worker only. No new sampling thread or pressure detector.
     * A single 1500ms pressure hold cannot trigger a decrease. No catch-up
     * steps after a stall; require fresh consecutive observations. */
    class Bitrate(private val range:IntRange) {
        private var sampled=-1L
        private var pressureSince=-1L
        private var cleanSince=-1L
        private var changed=-1L
        private var lastLargeAt=-1L
        private var burstAt=-1L
        // Feedback from complete encoded AUs, on the same encoder worker.
        // Use the selected ceiling, not the reduced target, to avoid a
        // self-amplifying threshold. IDRs and ordinary size variation are exempt.
        fun observeFrame(now:Long,bytes:Int,fps:Int,key:Boolean) {
            if(key || bytes<128*1024 || fps<=0)return
            val nominal=(range.last.toLong()+8L*fps-1)/(8L*fps)
            if(bytes<maxOf(128*1024L,nominal*6))return
            if(bytes>=maxOf(256*1024L,nominal*12) ||
                (lastLargeAt>=0 && now-lastLargeAt in 0L..500L)) {
                burstAt=now;lastLargeAt=-1L;cleanSince=-1L
            } else lastLargeAt=now
        }
        // Receiver recovery and stale ACKs must prohibit increases, not
        // discard evidence of sustained congestion on an active generation.
        fun next(now:Long,ready:Boolean,congested:Boolean,smooth:Boolean,current:Int,canIncrease:Boolean=true):Int? {
            if(sampled>=0 && now-sampled in 0L..249L)return null
            if(!ready || sampled<0 || now-sampled !in 0L..750L) {
                pressureSince=-1L;cleanSince=-1L
            }
            sampled=now
            if(!ready){lastLargeAt=-1L;burstAt=-1L;return null}
            val burst=burstAt>=0 && now-burstAt in 0L..1000L
            if(!burst)burstAt=-1L
            if(congested) {
                if(pressureSince<0)pressureSince=now
            } else pressureSince=-1L
            val candidate=if(congested || burst) {
                cleanSince=-1L
                if((!burst && now-pressureSince<2000L) ||
                    (changed>=0 && now-changed<1000L))return null
                // One qualified burst can request at most one bounded step.
                // Further steps require new output evidence or sustained link pressure.
                burstAt=-1L;lastLargeAt=-1L
                maxOf(range.first,current-500_000)
            } else {
                if(smooth || !canIncrease){cleanSince=-1L;return null}
                if(cleanSince<0)cleanSince=now
                if(now-cleanSince<10_000L || (changed>=0 && now-changed<3000L))return null
                minOf(range.last,current+250_000)
            }
            if(candidate==current)return null
            changed=now
            return candidate
        }
    }
}
