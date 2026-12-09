package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class PipelineModernizationTest {
    @Test fun directLeaseReuseAndNoDoubleReturn(){
        val p=VideoBufferPool()
        val a=p.acquire(5000);val b=p.acquire(5000)
        assertTrue(a.buffer.isDirect);assertNotSame(a.buffer,b.buffer)
        val old=a.buffer;a.close();a.close()
        val c=p.acquire(6000);assertSame(old,c.buffer);assertEquals(6000,c.buffer.limit())
        val d=p.acquire(6000);assertNotSame(c.buffer,d.buffer)
        b.close();c.close();d.close();assertEquals(1L,p.stats().reused)
    }
    @Test fun mixedBufferClassesStayWithinBudget(){
        val p=VideoBufferPool(maxCachedBytes=8192,maxCached=2,maxLiveBytes=12288)
        val large=p.acquire(8192);val small=p.acquire(4096)
        assertNull(p.tryAcquire(4096))
        large.close()
        val reused=p.acquire(4096)
        assertSame(large.buffer,reused.buffer)
        assertEquals(12288,p.stats().inUseBytes)
        assertNull(p.tryAcquire(4096))
        small.close();reused.close()
        assertEquals(0,p.stats().inUseBytes)
        assertTrue(p.stats().cachedBytes<=8192)
    }
    @Test fun budgetCapsPacingAndUnknownClock(){
        val b=PipelineBudget(60)
        assertEquals(0L,b.pacingBudget(100000,10000000))
        assertTrue(b.pacingBudget(-1,5000000)>0)
        assertEquals(0L,b.pacingBudget(-1,60000000))
        val p=FramePacer(60,60f)
        assertEquals(1000000000L,p.target(1000000000,990000,990000000,true,remainingNs=0))
    }
    @Test fun queueAgeConsumesNativeSendDeadline(){
        val b=PipelineBudget(60)
        assertEquals(45000,b.nativeSendBudgetUs(false,false,0))
        assertEquals(32000,b.nativeSendBudgetUs(false,false,b.sendQueueNs))
        assertEquals(0,b.nativeSendBudgetUs(false,false,100_000_000L))
        assertEquals(45000,b.nativeSendBudgetUs(false,true,120_000_000L))
        assertEquals(120000,b.nativeSendBudgetUs(true,false,0))
        assertEquals(80000,b.nativeSendBudgetUs(true,true,100_000_000L))
    }
    @Test fun isolatedLargeDeltaUsesBoundedRecoveryWithoutChangingNormalFrames(){
        val b=PipelineBudget(60)
        assertFalse(b.opensDeltaWindow(false,128*1024-1,false,true))
        assertTrue(b.opensDeltaWindow(false,128*1024,false,true))
        assertFalse(b.opensDeltaWindow(false,128*1024,true,true))
        assertFalse(b.opensDeltaWindow(false,128*1024,false,false))
        assertFalse(b.opensDeltaWindow(true,128*1024,false,true))
        assertEquals(45000,b.nativeSendBudgetUs(false,false,0,500000))
        assertEquals(90000,b.nativeSendBudgetUs(false,true,0,500000))
        assertEquals(20000,b.nativeSendBudgetUs(false,true,100_000_000L,500000))
        assertEquals(0,b.nativeSendBudgetUs(false,true,120_000_000L,500000))
        assertEquals(45000,b.nativeSendBudgetUs(false,true,0,10000))
    }
    @Test fun queuedUdpRecoveryDoesNotChangeWhenAdmissionWindowExpires(){
        for(fps in listOf(30,60)) {
            val b=PipelineBudget(fps)
            // AU admitted 100ms into a recovery window, TX starts after the
            // 180ms window closes. The previously granted age budget still holds.
            val age=90_000_000L
            val admitted=b.queuedRecovery(true,true,false)
            assertTrue(admitted)
            assertTrue(age<=b.recoverySendAgeLimit(false,admitted))
            assertEquals(30000,b.nativeSendBudgetUs(false,admitted,age,128*1024))
            assertEquals(0,b.nativeSendBudgetUs(false,admitted,120_000_000L,128*1024))
            // No new recovery admission after expiry; opening a later window
            // does not promote an ordinary AU already waiting in the FIFO.
            assertFalse(b.queuedRecovery(true,false,false))
            assertFalse(b.queuedRecovery(true,false,true))
            assertEquals(b.sendQueueNs,b.recoverySendAgeLimit(false,b.queuedRecovery(true,false,true)))
            // TCP continues to use the live state, not the UDP admission bit.
            assertFalse(b.queuedRecovery(false,true,false))
            assertTrue(b.queuedRecovery(false,false,true))
            assertEquals(8,b.recoveryQueueCapacity)
            assertEquals(180_000_000L,b.recoveryWindowNs)
        }
    }
    @Test fun expiredLargeDeltaWindowDrainsOnlyOriginalHealthyPrefix(){
        val b=PipelineBudget(60)
        val until=1_180_000_000L
        val now=1_230_000_000L
        val originalHead=now-96_479_000L // beta.269 reset at 398.056s
        assertTrue(b.continuesDeltaDrain(true,until,now,originalHead,true))
        assertTrue(b.continuesDeltaDrain(true,until,now,now-120_000_000L,true))
        assertFalse(b.continuesDeltaDrain(true,until,now,now-120_000_001L,true))
        assertFalse(b.continuesDeltaDrain(true,until,now,until,true))
        assertFalse(b.continuesDeltaDrain(true,until,now,until+1,true))
        assertFalse(b.continuesDeltaDrain(true,until,now,null,true))
        assertFalse(b.continuesDeltaDrain(true,until,now,originalHead,false))
        assertFalse(b.continuesDeltaDrain(false,until,now,originalHead,true))
        assertFalse(b.continuesDeltaDrain(true,until,until-1,originalHead,true))
        assertFalse(PipelineBudget(30).continuesDeltaDrain(true,until,now,originalHead,true))
        data class Au(val queuedNs:Long,val recovery:Boolean)
        val q=OrderedPreparationQueue<Au>(b.recoveryQueueCapacity){}
        for(i in 0..5)assertTrue(q.offer(Au(originalHead+i*1_000_000L,true)))
        for(i in 0..1) {
            val head=q.peek()!!
            assertTrue(b.continuesDeltaDrain(true,until,now,head.queuedNs,head.recovery))
            assertTrue(q.offerWithin(Au(now+i,true),b.recoveryQueueCapacity))
        }
        assertFalse(q.offerWithin(Au(now+2,true),b.recoveryQueueCapacity))
        repeat(6){q.poll(0,java.util.concurrent.TimeUnit.MILLISECONDS)}
        val tail=q.peek()!!
        assertFalse(b.continuesDeltaDrain(true,until,now+1,tail.queuedNs,tail.recovery))
        assertEquals(120_000_000L,b.recoverySendAgeLimit(false,true))
        assertEquals(90000,b.nativeSendBudgetUs(false,true,0,128*1024))
        assertEquals(0,b.nativeSendBudgetUs(false,true,120_000_000L,128*1024))
        assertEquals(180_000_000L,b.recoveryWindowNs)
        assertEquals(8,b.recoveryQueueCapacity)
    }
    @Test fun softRttHintDoesNotDelayLargeRecoveryKeyButCongestionStillWins(){
        for(fps in listOf(30,60)) for(congested in listOf(false,true))
            for(smooth in listOf(false,true)) for(recovery in listOf(false,true))
                for(bytes in listOf(65535,65536,182971)) for(bitrate in listOf(0,10000000,16000000,16000001)){
                    val expected=if(fps==60 && !congested && recovery && bytes>=65536 && bitrate in 1..16000000)
                        false else congested || smooth
                    assertEquals(expected,PipelineBudget(fps).adaptiveSendSmoothing(congested,smooth,recovery,bytes,bitrate))
                }
    }
    @Test fun freshKeyReplacesOnlyStaleFastUdpPrefix(){
        val b=PipelineBudget(60)
        assertFalse(b.replaceStalePrefix(true,0L))
        assertFalse(b.replaceStalePrefix(true,b.sendQueueNs))
        assertTrue(b.replaceStalePrefix(true,b.sendQueueNs+1))
        assertTrue(b.replaceStalePrefix(true,59_440_000L))
        assertFalse(b.replaceStalePrefix(false,120_000_000L))
        assertFalse(PipelineBudget(30).replaceStalePrefix(true,120_000_000L))
        val slot=1_000_000_000L/60
        assertFalse(b.replaceStalePrefix(true,slot,true))
        assertTrue(b.replaceStalePrefix(true,slot+1,true))
        assertFalse(b.replaceStalePrefix(true,slot+1,false))
        assertFalse(b.replaceStalePrefix(false,slot+1,true))
        assertFalse(PipelineBudget(30).replaceStalePrefix(true,120_000_000L,true))
        val disposed=mutableListOf<Int>()
        val queue=OrderedPreparationQueue<Int>(b.recoveryQueueCapacity){disposed.add(it)}
        assertTrue(queue.offer(1));assertTrue(queue.offer(2))
        assertEquals(2,queue.clear())
        assertEquals(listOf(1,2),disposed)
        assertTrue(queue.offer(3));assertTrue(queue.offer(4))
        assertEquals(3,queue.poll(0,java.util.concurrent.TimeUnit.MILLISECONDS))
        assertEquals(4,queue.poll(0,java.util.concurrent.TimeUnit.MILLISECONDS))
    }
    @Test fun largeKeyRecoveryHasFixedBudget(){
        val b=PipelineBudget(60)
        assertEquals(8,b.recoveryQueueCapacity)
        assertEquals(180_000_000L,b.recoveryWindowNs)
        assertEquals(b.sendQueueNs,b.recoverySendAgeLimit(false,false))
        assertEquals(120_000_000L,b.recoverySendAgeLimit(false,true))
        assertEquals(b.keyQueueNs,b.recoverySendAgeLimit(true,true))
    }
    @Test fun audioDriftIsBoundedAndResets(){
        val g=AudioDriftGovernor()
        var rate=48000
        repeat(2000){g.sample(1100)?.let{rate=it}}
        assertEquals(48240,rate)
        g.reset()
        repeat(2000){g.sample(100)?.let{rate=it}}
        assertEquals(47760,rate)
    }
}
