package com.udprdp.common

/** Reject duplicate *scheduled* display slots. Decoder references are already
 * decoded before this gate. With stale phase or immediate mode do not guess. */
class RenderSlotGate {
    private var lastSlot=Long.MIN_VALUE
    private var period=0L
    var lastConflictBypassed=false
        private set
    fun reset(){lastSlot=Long.MIN_VALUE;period=0;lastConflictBypassed=false}

    /** A speculative display reservation is never a reason to discard a decoded
     * picture. If the next free slot is outside the budget, submit immediately. */
    fun resolveOrDirect(now:Long,target:Long,vsync:Long,hz:Float,remainingNs:Long):Long {
        val resolved=resolve(now,target,vsync,hz,remainingNs)
        lastConflictBypassed=resolved==null
        return resolved ?: now
    }
    /** Prefer the next free slot if it fits the remaining frame budget.
     * Immediate submissions are not reliable display reservations. */
    fun resolve(now:Long,target:Long,vsync:Long,hz:Float,remainingNs:Long):Long? {
        if(target<=now+1_000_000L)return target
        if(accept(now,target,vsync,hz))return target
        if(period<=0)return target
        val next=vsync+Math.floorDiv(lastSlot-vsync+period/2,period)*period+period
        if(next>now&&next<=now+remainingNs.coerceAtLeast(0)){
            lastSlot=next
            return next
        }
        return null
    }
    fun accept(now:Long,target:Long,vsync:Long,hz:Float):Boolean {
        if(!hz.isFinite()||hz !in 20f..240f||vsync<=0)return true
        val p=(1_000_000_000.0/hz).toLong()
        if(now-vsync !in -1_000_000L..p*3)return true
        if(period==0L||kotlin.math.abs(p-period)>period/100){reset();period=p}
        // Map a submission to the next display boundary, tolerating slight
        // phase jitter. Only compare with a still-pending prior slot.
        val slot=vsync+Math.floorDiv(target-vsync+p-1,p)*p
        if(lastSlot!=Long.MIN_VALUE&&lastSlot>=now-p/4&&slot<=lastSlot+p/4)return false
        lastSlot=slot
        return true
    }
}
