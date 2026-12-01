package com.udprdp.common

/** Fixed-capacity primitive diagnostic window. No boxing on the hot path.
 * Owner provides synchronization if samples cross threads. */
class LongSampleWindow(capacity:Int=1024) {
    private val samples=LongArray(capacity)
    var size=0
        private set
    fun add(value:Long){if(size<samples.size)samples[size++]=value}
    fun clear(){size=0}
    fun sort(){java.util.Arrays.sort(samples,0,size)}
    fun percentile(p:Int):Long? {
        require(p in 1..100)
        return if(size==0)null else samples[(size*p+99)/100-1]
    }
    fun slowestOnePercentMean():Double? {
        if(size<20)return null
        val n=(size+99)/100
        var sum=0.0
        for(i in size-n until size)sum+=samples[i].toDouble()
        return sum/n
    }
}
