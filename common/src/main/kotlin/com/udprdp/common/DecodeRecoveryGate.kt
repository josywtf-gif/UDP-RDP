package com.udprdp.common

import java.util.concurrent.atomic.AtomicInteger

/** Serialize invalidation and queue changes on this monitor. An input failure
 * invalidates its generation once; RX consumes the notice without clearing a
 * newly accepted keyframe a second time. */
class DecodeRecoveryGate {
    private val current=AtomicInteger()
    private var pending=false
    private var pendingRecoveryKeyId:Int?=null
    private var recoveryKeySubmitted=false
    companion object {
        // Preserve UDP and legacy/30 FPS policy; extend input confirmation only to USB60.
        fun requiresInputConfirmation(nativeUdp:Boolean,usbTcp:Boolean,fps:Int):Boolean =
            nativeUdp || (usbTcp && fps==60)
    }
    fun get()=current.get()
    /** Queue admission does not confirm decoder input. Keep the first recovery key. */
    @Synchronized fun queueRecoveryKey(frameId:Int) {
        if(pendingRecoveryKeyId==null){pendingRecoveryKeyId=frameId;recoveryKeySubmitted=false}
    }
    /** A gap can invalidate a pending key even without changing the epoch. */
    @Synchronized fun invalidateRecoveryKey():Boolean {
        val hadPending=pendingRecoveryKeyId!=null
        pendingRecoveryKeyId=null
        recoveryKeySubmitted=false
        return hadPending
    }
    /** Keep input progress separate from decoded-reference confirmation. */
    @Synchronized fun markRecoveryKeySubmitted(expected:Int,frameId:Int):Boolean {
        if(current.get()!=expected || pendingRecoveryKeyId!=frameId || recoveryKeySubmitted)return false
        recoveryKeySubmitted=true
        return true
    }
    /** The matching submitted picture reached decoder output. This is not a
     * guarantee of correct pixels or physical panel presentation. */
    @Synchronized fun confirmRecoveryKey(expected:Int,frameId:Int):Boolean {
        if(current.get()!=expected || pendingRecoveryKeyId!=frameId || !recoveryKeySubmitted)return false
        pendingRecoveryKeyId=null
        recoveryKeySubmitted=false
        return true
    }
    @Synchronized fun fail(expected:Int):Boolean {
        if(current.get()!=expected)return false
        current.incrementAndGet()
        pending=true
        return true
    }
    @Synchronized fun consume():Boolean {
        val result=pending
        pending=false
        return result
    }
    @Synchronized fun advance():Int {
        pending=false
        return current.incrementAndGet()
    }
}
