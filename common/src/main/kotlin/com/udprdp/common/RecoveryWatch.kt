package com.udprdp.common

/** Main-thread session watchdog. Static screens do not count as stalled video.
 * A video stall needs continued sender/receiver progress without a released picture.
 * Once confirmed, only a new picture clears it. Control loss has its own deadline.
 */
class RecoveryWatch {
    companion object {
        const val SHOW_MS=1500L;const val TIMEOUT_MS=15000L
        /** Packet loss alone does not justify restarting hardware. A freshly
         * submitted Wi-Fi recovery picture needs one watchdog interval to
         * produce output before the old stall can justify a decoder restart.
         * Repeated real input failures and the session deadline stay intact. */
        fun decoderStallEvidence(now:Long,lastRx:Long,awaitingKey:Boolean,inputFailures:Int,lastFailure:Long,
                                 lastRecoveryInput:Long=0L):Boolean {
            if(lastRx<=0L || now-lastRx !in 0L..1000L)return false
            if(inputFailures>=3 && lastFailure>0L && now-lastFailure in 0L..2000L)return true
            return !awaitingKey && (lastRecoveryInput<=0L || now-lastRecoveryInput>=250L)
        }
    }
    data class State(val recovering:Boolean,val expired:Boolean,val videoStalled:Boolean)
    private var lastControl=0L
    private var remoteLostSince:Long?=null
    private var initialPictureSince=0L
    private var lastRender=0L
    private var lastSequence:Long?=null
    private var demandSince:Long?=null
    private var latestDemand=0L
    private var demandChanges=0
    private var stalledSince:Long?=null
    private var explicitBlockedSince:Long?=null
    fun reset(now:Long) {
        lastControl=now;initialPictureSince=now;remoteLostSince=null;lastRender=0;lastSequence=null;demandSince=null
        latestDemand=0;demandChanges=0;stalledSince=null;explicitBlockedSince=null
    }
    /** A retry before the first picture must not extend the 15 second deadline. */
    fun nextGeneration(now:Long) {
        val recentDemand=demandSince?.takeIf { now-latestDemand in 0L..1000L }
        val since=stalledSince ?: explicitBlockedSince ?: recentDemand ?: now
        val previous=if(lastRender==0L)minOf(initialPictureSince,since) else since
        val blocked=explicitBlockedSince
        val remote=remoteLostSince;val control=lastControl
        reset(now)
        lastControl=control;initialPictureSince=previous
        explicitBlockedSince=blocked;remoteLostSince=remote
    }
    /** Restarting the decoder cannot buy a new timeout for an existing stall. */
    fun retryPlayback(now:Long) {
        val since=stalledSince ?: explicitBlockedSince ?: now
        val started=if(lastRender==0L)minOf(initialPictureSince,since) else since
        val control=lastControl;val remote=remoteLostSince;val blocked=explicitBlockedSince
        reset(now)
        lastControl=control;remoteLostSince=remote;explicitBlockedSince=blocked
        initialPictureSince=started
    }
    fun videoStallAge(now:Long):Long = (stalledSince ?: if(lastRender==0L)initialPictureSince else null)?.let { (now-it).coerceAtLeast(0) } ?: 0L
    private fun rendered(at:Long) {
        if(at>lastRender) {
            lastRender=at;demandSince=null;demandChanges=0;stalledSince=null
        }
    }
    fun heartbeat(now:Long,sequence:Long?,renderAt:Long,probe:Boolean,ackSilenceMs:Long=0,sourceBlocked:Boolean=false) {
        lastControl=now;rendered(renderAt)
        if(sourceBlocked && !probe) { if(explicitBlockedSince==null)explicitBlockedSince=now }
        else explicitBlockedSince=null
        remoteLostSince=if(ackSilenceMs>=SHOW_MS) minOf(remoteLostSince ?: now,now-ackSilenceMs.coerceAtMost(TIMEOUT_MS)) else null
        if(probe) {
            initialPictureSince=now
            lastSequence=sequence;demandSince=null;demandChanges=0;stalledSince=null
            return
        }
        if(sequence!=null) {
            val old=lastSequence
            lastSequence=sequence
            if(old!=null && old!=sequence) {
                if(demandSince==null || now-latestDemand>1000L){demandSince=now;demandChanges=0}
                latestDemand=now;demandChanges++
            }
        }
    }
    fun status(now:Long,renderAt:Long):State {
        rendered(renderAt)
        val blocked=explicitBlockedSince
        if(stalledSince==null && blocked!=null && now-blocked>=SHOW_MS && (lastRender==0L || now-lastRender>=SHOW_MS))stalledSince=blocked
        val since=demandSince
        if(stalledSince==null && since!=null && demandChanges>=2 &&
            now-since>=SHOW_MS && now-latestDemand<=1000)stalledSince=since
        val controlAge=now-lastControl
        val videoAge=stalledSince?.let { now-it } ?: 0L
        val remoteAge=remoteLostSince?.let { now-it } ?: 0L
        val initialExpired=lastRender==0L && now-initialPictureSince>=TIMEOUT_MS
        val initialStall=lastRender==0L && now-initialPictureSince>=SHOW_MS
        return State(controlAge>=SHOW_MS||remoteLostSince!=null||stalledSince!=null||initialStall,
            controlAge>=TIMEOUT_MS||remoteAge>=TIMEOUT_MS||videoAge>=TIMEOUT_MS||initialExpired,stalledSince!=null)
    }
}
