package com.udprdp.common

/** Main-thread session watchdog. Static screens do not count as stalled video.
 * A video stall needs continued sender/receiver progress without a released picture.
 * Once confirmed, only a new picture clears it. Control loss has its own deadline.
 */
class RecoveryWatch {
    companion object { const val SHOW_MS=1500L;const val TIMEOUT_MS=15000L }
    data class State(val recovering:Boolean,val expired:Boolean,val videoStalled:Boolean)
    private var lastControl=0L
    private var lastRender=0L
    private var lastSequence:Long?=null
    private var demandSince:Long?=null
    private var latestDemand=0L
    private var demandChanges=0
    private var stalledSince:Long?=null
    fun reset(now:Long) {
        lastControl=now;lastRender=0;lastSequence=null;demandSince=null
        latestDemand=0;demandChanges=0;stalledSince=null
    }
    private fun rendered(at:Long) {
        if(at>lastRender) {
            lastRender=at;demandSince=null;demandChanges=0;stalledSince=null
        }
    }
    fun heartbeat(now:Long,sequence:Long?,renderAt:Long,probe:Boolean) {
        lastControl=now;rendered(renderAt)
        if(probe) {
            lastSequence=sequence;demandSince=null;demandChanges=0;stalledSince=null
            return
        }
        if(sequence!=null) {
            val old=lastSequence
            lastSequence=sequence
            if(old!=null && old!=sequence) {
                if(demandSince==null)demandSince=now
                latestDemand=now;demandChanges++
            }
        }
    }
    fun status(now:Long,renderAt:Long):State {
        rendered(renderAt)
        val since=demandSince
        if(stalledSince==null && since!=null && demandChanges>=2 &&
            now-since>=SHOW_MS && now-latestDemand<=1000)stalledSince=since
        val controlAge=now-lastControl
        val videoAge=stalledSince?.let { now-it } ?: 0L
        return State(controlAge>=SHOW_MS||stalledSince!=null,
            controlAge>=TIMEOUT_MS||videoAge>=TIMEOUT_MS,stalledSince!=null)
    }
}
