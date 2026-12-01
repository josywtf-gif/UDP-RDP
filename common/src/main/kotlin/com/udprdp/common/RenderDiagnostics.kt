package com.udprdp.common

/**
 * Correlate scheduled output and codec render callbacks using the exact
 * decoder PTS. Bounded and thread-safe; no claim about physical panel scanout.
 * Windows preserve the last timestamp across snapshots, but never across flush.
 */
class RenderDiagnostics(private val maxPending:Int=128) {
    init { require(maxPending in 1..1024) }
    private val pending=LinkedHashMap<Long,Long>()
    private var previousReady=0L
    private var previousRender=0L
    private var previousRelease=0L
    private val releaseGaps=LongSampleWindow()
    private var scheduled=0
    private val readyGaps=LongSampleWindow()
    private val renderGaps=LongSampleWindow()
    private val late=LongSampleWindow()
    private val dispatch=LongSampleWindow()
    private var matched=0
    private var unmatched=0
    private var reordered=0
    private var evicted=0

    @Synchronized fun reset() {
        pending.clear();previousReady=0;previousRender=0;previousRelease=0
        releaseGaps.clear();scheduled=0
        readyGaps.clear();renderGaps.clear();late.clear();dispatch.clear()
        matched=0;unmatched=0;reordered=0;evicted=0
    }

    @Synchronized fun ready(readyNs:Long) {
        if(previousReady>0 && readyNs>previousReady && readyGaps.size<1024)
            readyGaps.add(readyNs-previousReady)
        previousReady=readyNs
    }

    @Synchronized fun schedule(ptsUs:Long,readyNs:Long,targetNs:Long,recordReady:Boolean=true) {
        if(recordReady)ready(readyNs)
        scheduled++
        pending[ptsUs]=targetNs
        if(pending.size>maxPending) { pending.remove(pending.keys.first());evicted++ }
    }

    /** Actual release call completion, not panel presentation. */
    @Synchronized fun released(atNs:Long) {
        if(previousRelease>0 && atNs>previousRelease)releaseGaps.add(atNs-previousRelease)
        previousRelease=atNs
    }

    @Synchronized fun rendered(ptsUs:Long,renderNs:Long,deliveryNs:Long):Boolean {
        val target=pending.remove(ptsUs)
        if(target==null || renderNs<=0) { unmatched++;return false }
        matched++
        if(previousRender>0 && renderNs<=previousRender)reordered++
        else {
            if(previousRender>0 && renderGaps.size<1024)renderGaps.add(renderNs-previousRender)
            previousRender=renderNs
        }
        if(late.size<1024)late.add((renderNs-target).coerceAtLeast(0))
        if(dispatch.size<1024 && deliveryNs>=renderNs)dispatch.add(deliveryNs-renderNs)
        return true
    }

    /** First three columns preserve the previous telemetry schema. 1% low
     * uses the mean of the slowest ceil(1%) of callback intervals in this window. */
    @Synchronized fun snapshot():List<Double?> {
        readyGaps.sort()
        fun percentile(values:LongSampleWindow,p:Int):Double?=values.percentile(p)?.div(1_000_000.0)
        val coverage=if(scheduled>0)minOf(100.0,matched*100.0/scheduled) else null
        // Sparse or batched vendor callbacks cannot describe every picture's cadence.
        val candidate=matched>=20 && scheduled>=20 && matched.toLong()*100>=scheduled.toLong()*98 &&
            reordered==0 && evicted==0 && unmatched==0
        // Sparse vendor callbacks are useful as coverage counts, not cadence.
        // Avoid sorting callback windows that cannot produce valid statistics.
        if(candidate)dispatch.sort()
        val reliable=candidate && (dispatch.percentile(95) ?: Long.MAX_VALUE)<=100_000_000L
        if(reliable){renderGaps.sort();late.sort()}
        fun renderPercentile(p:Int)=if(reliable)percentile(renderGaps,p) else null
        val low=if(reliable && matched>=scheduled)renderGaps.slowestOnePercentMean()?.takeIf{it>0}?.let{1_000_000_000.0/it} else null
        releaseGaps.sort()
        val result=listOf(renderPercentile(50),renderPercentile(95),renderPercentile(99),
            percentile(readyGaps,95),percentile(readyGaps,99),if(reliable)percentile(late,95) else null,
            if(reliable)percentile(dispatch,95) else null,low,matched.toDouble(),unmatched.toDouble(),
            reordered.toDouble(),evicted.toDouble(),coverage,percentile(releaseGaps,95),percentile(releaseGaps,99),
            releaseGaps.slowestOnePercentMean()?.takeIf{it>0}?.let{1_000_000_000.0/it})
        if(!reliable)previousRender=0L
        readyGaps.clear();renderGaps.clear();late.clear();dispatch.clear()
        matched=0;unmatched=0;reordered=0;evicted=0;scheduled=0;releaseGaps.clear()
        return result
    }
}
