package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test
class SourceHealthMonitorTest {
    private fun samples(m:SourceHealthMonitor,n:Int,step:Long,age:(Int)->Long,
                        callback:Long=100,start:Long=2_000_000)=
        (0 until n).mapNotNull { i -> val now=start+i*step;m.observe(now,now-age(i),callback) }
    @Test fun fresh24Fps() {
        val w=samples(SourceHealthMonitor(),150,41_667,{35_000})
        assertTrue(w.size>=4);assertTrue(w.all{it.severeWindows==0 && it.old==0})
    }
    @Test fun sustainedStale() {
        val w=samples(SourceHealthMonitor(),100,48_000,{750_000})
        assertEquals(listOf(1,2,3),w.take(3).map{it.severeWindows})
        assertTrue(w.all{it.old==it.valid && it.maxOutputGapUs==48_000L})
    }
    @Test fun severeAgeCanRecoverAfterOneCoherentWindow() {
        val w=samples(SourceHealthMonitor(),55,20_000,{300_000})
        assertTrue(w.first().needsRecovery())
        assertFalse(w.first().healthy())
        val fresh=samples(SourceHealthMonitor(),55,20_000,{25_000})
        assertFalse(fresh.first().needsRecovery())
        assertTrue(fresh.first().healthy())
        val moderate=samples(SourceHealthMonitor(),110,20_000,{180_000})
        assertFalse(moderate.first().needsRecovery())
        assertTrue(moderate[1].needsRecovery())
    }
    @Test fun transient() {
        val w=samples(SourceHealthMonitor(),140,40_000,{if(it<30)750_000 else 30_000})
        assertEquals(1,w.first().severeWindows);assertEquals(0,w.last().severeWindows)
        assertTrue(w.none{it.severeWindows>=SourceHealthMonitor.RECOVERY_WINDOWS})
    }
    @Test fun sustainedModerateAgeDetectedBeforeHalfSecond() {
        val w=samples(SourceHealthMonitor(),110,20_000,{180_000})
        assertEquals(2,w[1].severeWindows)
        assertTrue(w[1].severeWindows>=SourceHealthMonitor.RECOVERY_WINDOWS)
    }
    @Test fun isolatedSpikeDoesNotTrigger() {
        val w=samples(SourceHealthMonitor(),160,20_000,{if(it%30==0)400_000 else 25_000})
        assertTrue(w.all{it.severeWindows==0})
    }
    @Test fun elevatedAgeRequiresFourCoherentWindows() {
        val w=samples(SourceHealthMonitor(),260,16_667,{90_000})
        assertEquals(listOf(1,2,3,4),w.take(4).map{it.elevatedWindows})
        assertTrue(w.take(3).none{it.needsRecovery()})
        assertTrue(w[3].needsRecovery())
        assertFalse(w[0].healthy())
    }
    @Test fun gameLoadAndIsolatedSpikesDoNotRestartSource() {
        val w=samples(SourceHealthMonitor(),400,16_667,{if(it%60==0)120_000 else 32_000})
        assertTrue(w.none{it.needsRecovery()})
        assertTrue(samples(SourceHealthMonitor(),300,16_667,{90_000},-1).none{it.needsRecovery()})
        assertTrue(samples(SourceHealthMonitor(),300,16_667,{90_000},12_000).none{it.needsRecovery()})
    }
    @Test fun distinguishPtsGapFromExcessOutputGap() {
        val m=SourceHealthMonitor()
        m.observe(2_000_000,1_990_000,100)
        val w=m.observe(3_000_000,2_950_000,100)!!
        assertEquals(1_000_000L,w.maxOutputGapUs)
        assertEquals(960_000L,w.maxPtsGapUs)
        assertEquals(40_000L,w.maxExcessGapUs)
    }
    @Test fun slowCallback() {
        assertTrue(samples(SourceHealthMonitor(),100,48_000,{750_000},30_000).all{it.severeWindows==0})
    }
    @Test fun invalidRepeatedPts() {
        val m=SourceHealthMonitor()
        val invalid=(0..100).mapNotNull{m.observe(2_000_000L+it*48_000L,0,100)}
        assertTrue(invalid.all{it.severeWindows==0 && it.valid==0})
        m.reset()
        val repeated=(0..100).mapNotNull{m.observe(2_000_000L+it*48_000L,1_000_000,100)}
        assertTrue(repeated.all{it.severeWindows==0 && it.backwards>0})
    }
    @Test fun quietGap() {
        val m=SourceHealthMonitor()
        assertEquals(2,samples(m,50,48_000,{750_000}).last().severeWindows)
        assertEquals(1,samples(m,25,48_000,{750_000},start=10_000_000).last().severeWindows)
    }
}
