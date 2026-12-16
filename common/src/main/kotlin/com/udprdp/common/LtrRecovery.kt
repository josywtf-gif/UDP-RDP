package com.udprdp.common

import java.nio.ByteBuffer

/** Generation-local, one-slot negotiated recovery experiment. Called by the existing RX/decoder
 * workers and encoder drain. No new transport flag, queue or worker. */
class LtrRecovery(private val renewable:Boolean=false,private val log:(String)->Unit) {
    companion object {
        const val COUNT="vendor.qti-ext-enc-ltr-count.num-ltr-frames"
        const val MARK="vendor.qti-ext-enc-ltr.mark-frame"
        const val USE="vendor.qti-ext-enc-ltr.use-frame"
        const val RESPONSE="vendor.qti-ext-enc-info-ltr.ltr-use-mark"
        // Prior slot-index 0 command did not restore pixels. Test the alternate
        // mask representation for slot 0; never infer success from setParameters.
        const val USE_VALUE=1
        const val WAIT_MS=120L
        // The same anchor lifecycle is valid for both primary transports.
        // TCP over LAN and legacy UDP are not part of this migration.
        fun supportsRenewal(transport:String,usbSession:Boolean):Boolean =
            if(usbSession)transport=="tcp" else transport=="native" || transport=="native_smooth"
        // Older receivers silently ignored LTR outside 1080p60.
        fun peerProfile(extended:Boolean,width:Int,height:Int,fps:Int):Boolean =
            extended || (fps==60 && minOf(width,height)==1080)
        // Admission is profile-independent for extended peers; actual hardware/vendor-key checks
        // remain at MediaCodec configuration. The parser proves AVC only.
        fun eligible(peer:Boolean,mime:String,noB:Boolean,transport:String):Boolean =
            peer && mime=="video/avc" && noB &&
                (transport=="native" || transport=="native_smooth" || transport=="tcp")
        /** Only the negotiated native sender-declared missing range may use multi-AU recovery.
         * The exact transport ID count is independent of the AVC frame_num proof. */
        fun exactLocalSeries(enabled:Boolean,lost:Int,previous:Int,successor:Int,flags:Int):Boolean =
            enabled && lost in 2..9 && successor-previous==lost+1 &&
                Wire.localSeriesCount(flags)==lost
        // At most a short successor wait within the existing recovery budget.
        const val SUCCESSOR_WAIT_MS=25L
        fun canWaitForSuccessor(waitedMs:Long)=waitedMs in 0 until SUCCESSOR_WAIT_MS
        fun nativeGap(lost:Int,hasFrame:Boolean,eligible:Boolean,now:Long,pendingSince:Long):GapAction {
            if(pendingSince>=0L) {
                if(!eligible || lost!=0 || !canWaitForSuccessor(now-pendingSince))return GapAction.IDR
                return if(hasFrame)GapAction.TRY else GapAction.WAIT
            }
            if(lost!=1 || !eligible)return GapAction.IDR
            return if(hasFrame)GapAction.TRY else GapAction.WAIT
        }
        const val MARK_VALUE=0
        // Let the existing recovery deadline and decoder pipeline settle before
        // replacing the only reference. This is not a periodic mark timer.
        const val RENEW_AFTER_MS=500L
    }
    enum class GapAction { WAIT, TRY, IDR }
    private var headers:AvcLtrHeaders?=null
    private var candidatePts=Long.MIN_VALUE
    private var anchorPts=Long.MIN_VALUE
    private var generation=-1
    private var lastNum=-1
    private var deadline=0L
    private var requested=false
    private var sent=false
    private var failed=false
    private var recoveryPts=Long.MIN_VALUE
    private var recovered=false
    private var attempted=false
    private var renewNotBefore=0L
    private var useObserved=false
    private var markRequested=false
    // TX only: at most one locally failed transmitted AU per parsed anchor.
    // The receiver must still prove its decoded anchor through the existing request.
    private var localGapReserved=false
    private fun resetRenewal(){renewNotBefore=0L;useObserved=false;markRequested=false}
    @Synchronized fun invalidate() {
        headers=null;candidatePts=Long.MIN_VALUE;anchorPts=Long.MIN_VALUE
        generation=-1;lastNum=-1;deadline=0;requested=false;sent=false;failed=false
        recoveryPts=Long.MIN_VALUE;recovered=false;attempted=false;localGapReserved=false;resetRenewal()
    }
    @Synchronized fun key(config:ByteArray,data:ByteBuffer,pts:Long,epoch:Int) {
        if(deadline!=0L)log("LTR cancelled by IDR")
        invalidate()
        val h=AvcLtrHeaders.from(config) ?: return
        val p=h.picture(data) ?: return
        if(!p.idr)return
        headers=h;generation=epoch;lastNum=p.num
        if(p.marksZero){candidatePts=pts;log("LTR slot=0 marked by IDR ptsUs="+pts)}
        else log("LTR unavailable for GOP: IDR did not mark slot 0")
    }
    private fun next(data:ByteBuffer):AvcLtrHeaders.Picture? {
        val p=headers?.picture(data) ?: return null
        if(p.idr || p.num!=(lastNum+1)%p.modulus)return null
        lastNum=p.num
        return p
    }
    @Synchronized fun healthy(data:ByteBuffer,pts:Long,epoch:Int):Boolean {
        if(headers==null)return true
        val p=next(data)
        if(epoch!=generation || p==null || p.changesReference ||
            (p.marksZero && (deadline!=0L || (recovered && !renewable)))){
            val unsafe=recovered || recoveryPts!=Long.MIN_VALUE
            invalidate()
            return !unsafe
        }
        if(p.marksZero){
            // RX must have completed recovery, TX must have requested renewal.
            // A new mark retires the old identity immediately; RX still needs
            // matching decoder output before authorizing a new recovery.
            val renewed=renewable && attempted && (recovered || markRequested)
            if(renewed)attempted=false
            anchorPts=Long.MIN_VALUE;candidatePts=pts;localGapReserved=false
            resetRenewal()
            log("LTR slot=0 marked ptsUs="+pts+if(renewed)"; renewed P anchor" else "")
        } else if(renewNotBefore>0L && p.usesZero)useObserved=true
        return true
    }
    private fun start(now:Long):Boolean {
        attempted=true;deadline=now+WAIT_MS;requested=true;sent=false;failed=false
        log("LTR recovery requested; slot=0; anchorPtsUs="+anchorPts+"; timeoutMs="+WAIT_MS)
        return true
    }
    /** Only an unconsumed output-confirmed reference can authorize recovery. */
    @Synchronized fun canRecover()= !attempted && deadline==0L && anchorPts!=Long.MIN_VALUE
    /** A real one-AU hole: the next complete P must prove exactly one skipped
     * frame_num. Sender must independently verify the same decoded anchor. */
    @Synchronized fun beginGap(successor:ByteBuffer,epoch:Int,now:Long,lossAt:Long=now,lost:Int=1):Boolean {
        // More than one AU requires an explicitly verified local series count.
        // Ordinary transport callers retain the default one-picture proof.
        if(lost !in 1..9 || (lost>1 && !renewable) || !canRecover() || epoch!=generation || now-lossAt !in 0 until WAIT_MS)return false
        val p=headers?.picture(successor) ?: return false
        if(lost>=p.modulus-1 || p.idr || p.marksZero || p.changesReference || p.num!=(lastNum+lost+1)%p.modulus)return false
        lastNum=(lastNum+lost)%p.modulus
        return start(lossAt)
    }
    @Synchronized fun remoteAnchor():Long? = anchorPts.takeIf { requested && deadline!=0L && !failed && it!=Long.MIN_VALUE }
    /** An ACK only authorizes inspection; never confirms decoded recovery. */
    @Synchronized fun authorizeRemote(anchor:Long,now:Long):Boolean {
        if(anchor!=anchorPts || !requested || failed || deadline==0L || now>=deadline)return false
        requested=false;sent=true;return true
    }
    /** Allow an already numbered UDP P-picture loss to reach the normal RX
     * gap detector. Never issue USE based on the sender's candidate alone.
     * A failed anchor, stale epoch or second local failure needs normal IDR. */
    @Synchronized fun reserveLocalGap(failedPts:Long,epoch:Int):Boolean {
        if(!renewable || attempted || localGapReserved || epoch!=generation ||
            candidatePts==Long.MIN_VALUE || failedPts<=candidatePts)return false
        localGapReserved=true
        return true
    }
    /** Sender instance sees all encoded pictures, including missing receiver AUs.
     * A receiver's exact output-confirmed PTS is the proof for its current slot.
     * Never accept a stale/overwritten anchor or more than one use per anchor. */
    @Synchronized fun allowRemoteUse(anchor:Long,epoch:Int):Boolean {
        if(attempted || epoch!=generation || anchor==Long.MIN_VALUE || anchor!=candidatePts)return false
        attempted=true
        return true
    }
    /** TX only: an accepted USE is not evidence that the bitstream used it.
     * A later parsed explicit slot-zero reference is required before MARK. */
    @Synchronized fun remoteUseIssued(now:Long,epoch:Int) {
        if(renewable && attempted && generation==epoch && candidatePts!=Long.MIN_VALUE){
            renewNotBefore=now+RENEW_AFTER_MS;useObserved=false;markRequested=false
        }
    }
    /** One MARK request per consumed anchor. If the driver ignores it, never
     * rearm from the command alone; the next loss falls back to IDR. */
    @Synchronized fun takeRenewal(now:Long,epoch:Int):Boolean {
        if(!renewable || !attempted || generation!=epoch || !useObserved ||
            renewNotBefore==0L || now<renewNotBefore || markRequested)return false
        markRequested=true
        return true
    }
    @Synchronized fun waiting()=deadline!=0L
    @Synchronized fun expired(now:Long):Boolean {
        val expire=deadline!=0L && (failed || now>=deadline)
        if(expire)log("LTR fallback to IDR; reason="+(if(failed)"unsupported/failed command or reference" else "deadline"))
        return expire
    }
    /** AUs before the repair remain unsubmitted; a verified explicit reference
     * is the only candidate. Unsupported reference changes abort the attempt. */
    @Synchronized fun candidate(data:ByteBuffer,pts:Long,epoch:Int):Boolean {
        if(deadline==0L || failed || epoch!=generation || recoveryPts!=Long.MIN_VALUE)return false
        val p=next(data)
        if(p==null || p.marksZero || p.changesReference){failed=true;return false}
        if(!sent || !p.usesZero)return false
        recoveryPts=pts
        log("LTR recovery AU: explicit sole L0=slot0; ptsUs="+pts)
        return true
    }
    /** Decoder output evidence only, not a pixel match. */
    @Synchronized fun decoded(pts:Long,epoch:Int):Boolean {
        if(epoch!=generation)return false
        if(pts==candidatePts && candidatePts!=Long.MIN_VALUE){
            anchorPts=pts;candidatePts=Long.MIN_VALUE
            log("LTR slot=0 confirmed at decoder output; ptsUs="+pts)
        }
        if(pts!=recoveryPts || recoveryPts==Long.MIN_VALUE || failed || deadline==0L)return false
        recoveryPts=Long.MIN_VALUE;deadline=0;requested=false;sent=false;recovered=true
        log("LTR recovery confirmed at decoder output; ptsUs="+pts+"; pixelIntegrity=NOT_MEASURED")
        return true
    }
}

