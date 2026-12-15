package com.udprdp.common

/** One remote UDP recovery episode per decoder generation. Confirmation means
 * at least a usable key AU submitted to MediaCodec (older peers); updated
 * receivers wait for matching decoder output, not panel presentation.
 * A later episode is never closed by an older or reordered confirmation. */
class RemoteIdrRequests {
    private var generation=-1
    private var decoderEpoch=-1L
    private var episode=0L
    private var closed=false
    private var pending=false
    private var requested=false
    private var loss=false

    @Synchronized fun offer(generation:Int,decoderEpoch:Long,episode:Long,confirmed:Boolean,request:Boolean,networkLoss:Boolean):Boolean {
        if(generation<0 || decoderEpoch<0 || episode<=0L)return false
        if(generation<this.generation ||
            (generation==this.generation && decoderEpoch<this.decoderEpoch) ||
            (generation==this.generation && decoderEpoch==this.decoderEpoch && episode<this.episode))return false
        if(generation!=this.generation || decoderEpoch!=this.decoderEpoch || episode!=this.episode) {
            this.generation=generation;this.decoderEpoch=decoderEpoch;this.episode=episode
            closed=false;pending=false;requested=false;loss=false
        }
        if(closed)return false
        if(confirmed) {
            closed=true;pending=false;requested=false;loss=false
            return true
        }
        if(request){pending=true;requested=true;loss=loss || networkLoss}
        return request
    }
    @Synchronized fun hasPending(generation:Int,decoderEpoch:Long):Boolean =
        this.generation==generation && this.decoderEpoch==decoderEpoch && pending && !closed

    /** Taking a request is not decoder confirmation. Keep the existing episode
     * eligible for recovery-key pacing until a matching confirmation arrives. */
    @Synchronized fun hasUnconfirmedRequest(generation:Int,decoderEpoch:Long):Boolean =
        this.generation==generation && this.decoderEpoch==decoderEpoch && requested && !closed

    /** Null means no work; false is a decoder/local request, true is network loss. */
    @Synchronized fun take(generation:Int,decoderEpoch:Long):Boolean? {
        if(!hasPending(generation,decoderEpoch))return null
        pending=false
        val result=loss;loss=false
        return result
    }
}
