package com.udprdp.common

/** Sample once per second. No resolution changes for isolated network jitter,
 * static screens or film cadence. A generation restart resets evidence. */
class ResolutionGovernor(private val started:Long) {
    enum class Action { KEEP, LOWER, RAISE }
    private var bad=0
    private var good=0
    private var last:Long?=null
    fun observe(now:Long,highCadence:Boolean,sourceSlow:Boolean,decoderOverload:Boolean,bandwidthStarved:Boolean):Action {
        if(last?.let{now-it !in 700..1700}==true){bad=0;good=0}
        last=now
        if(!highCadence){bad=0;good=0;return Action.KEEP}
        val pressure=sourceSlow||decoderOverload||bandwidthStarved
        if(pressure){bad++;good=0}else{good++;bad=0}
        if(now-started<10_000)return Action.KEEP
        if(bad>=5){bad=0;return Action.LOWER}
        if(good>=45&&now-started>=45_000){good=0;return Action.RAISE}
        return Action.KEEP
    }
}
