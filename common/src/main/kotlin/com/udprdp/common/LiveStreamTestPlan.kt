package com.udprdp.common

/** Fixed real-link comparison; not an automatic tuner and no preference writes. */
object LiveStreamTestPlan {
    const val STAGES=6
    const val SHORT_SLOT_MS=180_000L
    const val LONG_SLOT_MS=240_000L
    const val TOTAL_MS=4*SHORT_SLOT_MS+2*LONG_SLOT_MS
    data class Profile(val name:String,val normalMbps:Int,val largeMbps:Int,val idrRequestMs:Long=0)
    fun stageStartMs(stage:Int):Long {
        require(stage in 0..STAGES)
        return minOf(stage,4)*SHORT_SLOT_MS+maxOf(0,stage-4)*LONG_SLOT_MS
    }
    fun stageAt(elapsedMs:Long):Int {
        val elapsed=elapsedMs.coerceIn(0L,TOTAL_MS)
        return if(elapsed<4*SHORT_SLOT_MS)(elapsed/SHORT_SLOT_MS).toInt()
            else 4+((elapsed-4*SHORT_SLOT_MS)/LONG_SLOT_MS).toInt()
    }
    fun profile(stage:Int,bitrate:Int,rtp:Boolean):Profile {
        require(stage in 0 until STAGES)
        if(stage==4)return Profile("IDR_PROBE",0,0,5000L)
        if(!rtp)return Profile("TCP_BASELINE_"+(stage+1),0,0)
        val mbps=(bitrate/1_000_000).coerceAtLeast(1)
        val normal=maxOf(40,ManualTuning.deltaPacingReference(mbps,false))
        val large=maxOf(80,ManualTuning.deltaPacingReference(mbps,true))
        return when(stage) {
            0 -> Profile("AUTO_REFERENCE",0,0)
            1 -> Profile("NORMAL_MANUAL",normal,0)
            2 -> Profile("LARGE_MANUAL",0,large)
            3 -> Profile("BOTH_MANUAL",normal,large)
            else -> Profile("AUTO_REPEAT",0,0)
        }
    }
}

/** TX-owner only. Three bounded categories, no frame samples or extra queue. */
class LiveTestFrameStats {
    private val fields=Array(3){LongArray(6)}
    fun record(key:Boolean,large:Boolean,bytes:Int,queueUs:Int,sendUs:Int,sent:Boolean) {
        val a=fields[if(key)0 else if(large)2 else 1]
        a[0]++;if(!sent)a[1]++
        a[2]+=bytes.toLong()
        a[3]=maxOf(a[3],queueUs.toLong())
        a[4]=maxOf(a[4],sendUs.toLong())
        a[5]=maxOf(a[5],bytes.toLong())
    }
    fun drain():String {
        val value="IDR="+fields[0].joinToString("/")+"; normal="+fields[1].joinToString("/")+"; large="+fields[2].joinToString("/")
        fields.forEach { it.fill(0L) }
        return value
    }
}

// Report-worker only; no extra samples, media thread or live tuning.
class LiveTestQuality {
    private var started=false
    private var samples=0
    private var resets=0
    private var failures=0
    private var localIdr=0
    private var severe=0
    private var drops=0L
    fun event(name:String) {
        if(name.startsWith("LIVE_TEST_BEGIN"))started=true
        if(!started)return
        when {
            name.startsWith("LocalQueueReset:") -> resets++
            name.startsWith("UdpSendFailure:") || name.startsWith("TcpSendFailure:") -> failures++
            name.startsWith("IDR request: local=true;") -> localIdr++
        }
    }
    fun sample(surface:Double?,source:Double?,senderDrop:Double?,fps:Int) {
        if(!started || fps<=0 || surface==null || source==null || senderDrop==null)return
        samples++
        drops+=senderDrop.toLong()
        if(source>=fps*0.95 && surface<fps*0.9)severe++
    }
    fun summary(completed:Boolean,missing:Long,droppedEvents:Int):String? {
        if(!started)return null
        val status=when {
            !completed || missing!=0L || droppedEvents!=0 || samples<1100 -> "INCOMPLETE"
            resets>0 || failures>0 || severe>0 -> "FAIL"
            else -> "NO_FLAGS"
        }
        return "LIVE_TEST_QUALITY status=$status; samples=$samples; queueResets=$resets; sendFailures=$failures; localIdrRequests=$localIdr; senderDrops=$drops; severeSurfaceWindows=$severe; not hardware acceptance"
    }
}
