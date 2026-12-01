package com.udprdp.common

import android.os.Debug
import android.os.Process
import android.os.SystemClock

/** Low-frequency process measurements. CPU is percentage of one logical CPU,
 * so multi-threaded use can exceed 100%. Heap excludes native/direct storage. */
class ProcessResourceSampler {
    private var lastTime=SystemClock.elapsedRealtime()
    private var lastCpu=Process.getElapsedCpuTime()
    private var lastGc=gcCount()
    private var lastGcTime=gcTime()
    private fun gcCount()=runCatching{Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull()}.getOrNull()
    private fun gcTime()=runCatching{Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull()}.getOrNull()
    data class Sample(val cpu:Double?,val heapMiB:Double,val nativeMiB:Double,val gc:Long?,val gcMs:Long?) {
        fun values():List<Double?> = listOf(cpu,heapMiB,nativeMiB,gc?.toDouble(),gcMs?.toDouble())
    }
    fun sample():Sample {
        val now=SystemClock.elapsedRealtime();val cpu=Process.getElapsedCpuTime()
        val dt=now-lastTime
        val percent=if(dt>0)(cpu-lastCpu).coerceAtLeast(0)*100.0/dt else null
        val runtime=Runtime.getRuntime()
        val gc=gcCount();val gcMs=gcTime()
        val result=Sample(percent,(runtime.totalMemory()-runtime.freeMemory())/1048576.0,
            Debug.getNativeHeapAllocatedSize()/1048576.0,
            if(gc!=null&&lastGc!=null)(gc-lastGc!!).coerceAtLeast(0) else null,
            if(gcMs!=null&&lastGcTime!=null)(gcMs-lastGcTime!!).coerceAtLeast(0) else null)
        lastTime=now;lastCpu=cpu;lastGc=gc;lastGcTime=gcMs
        return result
    }
}
