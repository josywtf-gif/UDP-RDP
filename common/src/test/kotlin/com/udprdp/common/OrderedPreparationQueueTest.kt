package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class OrderedPreparationQueueTest {
    private data class UnitFrame(val id:Int,val heavy:Boolean,var prepared:Boolean=false)
    private fun take(q:OrderedPreparationQueue<UnitFrame>):UnitFrame? {
        val frame=q.poll(0,TimeUnit.MILLISECONDS)
        if(frame!=null)q.finishSend()
        return frame
    }
    private fun beginSend(q:OrderedPreparationQueue<UnitFrame>){
        assertTrue(q.offer(UnitFrame(0,false)))
        assertEquals(0,requireNotNull(q.poll(0,TimeUnit.MILLISECONDS)).id)
    }
    @Test fun idleNetworkClaimsOriginalWithoutWaiting() {
        val disposed=AtomicInteger()
        val q=OrderedPreparationQueue<UnitFrame>(3,{it.heavy},{disposed.incrementAndGet()})
        val f=UnitFrame(1,true)
        val ready=CountDownLatch(1)
        val entered=CountDownLatch(1)
        val worker=thread(isDaemon=true){
            try{ready.countDown();q.prepareNext{entered.countDown();it.prepared=true}}
            catch(_:InterruptedException){Thread.currentThread().interrupt()}
        }
        try {
            assertTrue(ready.await(2,TimeUnit.SECONDS))
            assertTrue(q.offer(f))
            assertFalse(entered.await(50,TimeUnit.MILLISECONDS))
            assertSame(f,take(q))
            assertFalse(f.prepared)
            assertEquals(0,disposed.get())
        }finally{worker.interrupt();worker.join(2000)}
        assertFalse(worker.isAlive)
    }
    @Test fun oneFifoPreservesCapacityAndOrderWhilePreparing() {
        val q=OrderedPreparationQueue<UnitFrame>(3,{it.heavy},{})
        beginSend(q)
        val first=UnitFrame(1,true);val second=UnitFrame(2,false);val third=UnitFrame(3,true)
        assertTrue(q.offer(first))
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val worker=thread(isDaemon=true){
            q.prepareNext { entered.countDown();release.await();it.prepared=true }
        }
        try {
            assertTrue(entered.await(2,TimeUnit.SECONDS))
            assertTrue(q.offer(second));assertTrue(q.offer(third))
            assertFalse(q.offer(UnitFrame(4,false)))
            assertSame(first,q.peek())
            q.finishSend()
            assertNull(q.poll(5,TimeUnit.MILLISECONDS))
        }finally{release.countDown();worker.join(2000)}
        assertFalse(worker.isAlive)
        assertSame(first,take(q));assertTrue(first.prepared)
        assertSame(second,take(q));assertSame(third,take(q))
        assertTrue(q.isEmpty())
    }
    @Test fun resetDoesNotFreeInFlightNativePayload() {
        val disposed=mutableListOf<Int>()
        val q=OrderedPreparationQueue<UnitFrame>(3,{it.heavy},{synchronized(disposed){disposed.add(it.id)}})
        beginSend(q)
        val first=UnitFrame(1,true)
        assertTrue(q.offer(first));assertTrue(q.offer(UnitFrame(2,false)))
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val worker=thread(isDaemon=true){
            q.prepareNext { entered.countDown();release.await();it.prepared=true }
        }
        try {
            assertTrue(entered.await(2,TimeUnit.SECONDS))
            assertEquals(2,q.clear())
            assertEquals(listOf(2),synchronized(disposed){disposed.toList()})
            q.finishSend()
            val newKey=UnitFrame(3,false)
            assertTrue(q.offer(newKey))
            assertSame(newKey,take(q))
        }finally{release.countDown();worker.join(2000)}
        assertFalse(worker.isAlive)
        assertEquals(listOf(2,1),synchronized(disposed){disposed.toList()})
        assertEquals(0,q.clear())
    }
    @Test fun optionalPreparationFailureStillReleasesHeadToNetwork() {
        val q=OrderedPreparationQueue<UnitFrame>(1,{true},{})
        beginSend(q)
        val f=UnitFrame(1,true);assertTrue(q.offer(f))
        try{q.prepareNext { throw IllegalStateException("test failure") };fail("expected failure")}
        catch(_:IllegalStateException){}
        q.finishSend()
        assertSame(f,take(q))
    }
    @Test fun keyframeAndDeltaHaveDifferentQueueDeadlines() {
        val b=PipelineBudget(60)
        assertEquals(b.keyQueueNs,b.sendAgeLimit(true))
        assertEquals(b.sendQueueNs,b.sendAgeLimit(false))
        assertTrue(b.sendAgeLimit(true)>b.sendAgeLimit(false))
        assertFalse(b.canPrepare(false,b.sendQueueNs))
        assertTrue(b.canPrepare(true,b.sendQueueNs))
        assertFalse(b.canPrepare(true,-1))
    }
}
