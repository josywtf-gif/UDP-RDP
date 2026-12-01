package com.udprdp.common

/**
 * Correlate scheduled output and codec render callbacks using the exact
 * decoder PTS. Bounded and thread-safe; no claim about physical panel scanout.
 * Windows preserve the last timestamp across snapshots, but never across flush.
 */
class RenderDiagnostics {
    private val pending=LinkedHashMap<Long,Long>()
    private var previousReady=0L
    private var previousRender=0L
    private val readyGaps=ArrayList<Long>(120)
    private val renderGaps=ArrayList<Long>(120)
    private val late=ArrayList<Long>(120)
    private val dispatch=ArrayList<Long>(120)
    private var matched=0
    private var unmatched=0
    private var reordered=0
    private var evicted=0

    @Synchronized fun reset() {
        pending.clear();previousReady=0;previousRender=0
        readyGaps.clear();renderGaps.clear();late.clear();dispatch.clear()
        matched=0;unmatched=0;reordered=0;evicted=0
    }

    @Synchronized fun schedule(ptsUs:Long,readyNs:Long,targetNs:Long) {
        if(previousReady>0 && readyNs>previousReady && readyGaps.size<1024)
            readyGaps.add(readyNs-previousReady)
        previousReady=readyNs
        pending[ptsUs]=targetNs
        if(pending.size>128) { pending.remove(pending.keys.first());evicted++ }
    }

    @Synchronized fun rendered(ptsUs:Long,renderNs:Long,deliveryNs:Long) {
        val target=pending.remove(ptsUs)
        if(target==null || renderNs<=0) { unmatched++;return }
        matched++
        if(previousRender>0 && renderNs<=previousRender)reordered++
        else {
            if(previousRender>0 && renderGaps.size<1024)renderGaps.add(renderNs-previousRender)
            previousRender=renderNs
        }
        if(late.size<1024)late.add((renderNs-target).coerceAtLeast(0))
        if(dispatch.size<1024 && deliveryNs>=renderNs)dispatch.add(deliveryNs-renderNs)
    }

    /** First three columns preserve the previous telemetry schema. 1% low
     * uses the mean of the slowest ceil(1%) of callback intervals in this window. */
    @Synchronized fun snapshot():List<Double?> {
        val ordered=renderGaps.sorted()
        fun percentile(values:List<Long>,p:Int):Double? {
            if(values.isEmpty())return null
            return values.sorted()[(values.size*p+99)/100-1]/1_000_000.0
        }
        val low=if(ordered.size>=20)
            ordered.takeLast((ordered.size+99)/100).average().takeIf { it>0 }?.let { 1_000_000_000.0/it } else null
        val result=listOf(percentile(ordered,50),percentile(ordered,95),percentile(ordered,99),
            percentile(readyGaps,95),percentile(readyGaps,99),percentile(late,95),
            percentile(dispatch,95),low,matched.toDouble(),unmatched.toDouble(),
            reordered.toDouble(),evicted.toDouble())
        readyGaps.clear();renderGaps.clear();late.clear();dispatch.clear()
        matched=0;unmatched=0;reordered=0;evicted=0
        return result
    }
}
