package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class OrderedPreparationQueueTest {
    private data class UnitFrame(val id:Int,val heavy:Boolean,var prepared:Boolean=false)
    @Test fun idleNetworkClaimsOriginalWithoutWaiting() {
        val disposed=AtomicInteger()
        val q=OrderedPreparationQueue<UnitFrame>(3,{it.heavy},{disposed.incrementAndGet()})
        val f=UnitFrame(1,true)
        assertTrue(q.offer(f))
        assertSame(f,q.poll(0,TimeUnit.MILLISECONDS))
        assertFalse(f.prepared)
        assertEquals(0,disposed.get())
    }
    @Test fun oneFifoPreservesCapacityAndOrderWhilePreparing() {
        val q=OrderedPreparationQueue<UnitFrame>(3,{it.heavy},{})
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
            assertNull(q.poll(5,TimeUnit.MILLISECONDS))
        }finally{release.countDown();worker.join(2000)}
        assertFalse(worker.isAlive)
        assertSame(first,q.poll(0,TimeUnit.MILLISECONDS));assertTrue(first.prepared)
        assertSame(second,q.poll(0,TimeUnit.MILLISECONDS))
        assertSame(third,q.poll(0,TimeUnit.MILLISECONDS))
        assertTrue(q.isEmpty())
    }
    @Test fun resetDoesNotFreeInFlightNativePayload() {
        val disposed=mutableListOf<Int>()
        val q=OrderedPreparationQueue<UnitFrame>(3,{it.heavy},{synchronized(disposed){disposed.add(it.id)}})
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
            val newKey=UnitFrame(3,false)
            assertTrue(q.offer(newKey))
            assertSame(newKey,q.poll(0,TimeUnit.MILLISECONDS))
        }finally{release.countDown();worker.join(2000)}
        assertFalse(worker.isAlive)
        assertEquals(listOf(2,1),synchronized(disposed){disposed.toList()})
        assertEquals(0,q.clear())
    }
    @Test fun optionalPreparationFailureStillReleasesHeadToNetwork() {
        val q=OrderedPreparationQueue<UnitFrame>(1,{true},{})
        val f=UnitFrame(1,true);assertTrue(q.offer(f))
        try{q.prepareNext { throw IllegalStateException("test failure") };fail("expected failure")}
        catch(_:IllegalStateException){}
        assertSame(f,q.poll(0,TimeUnit.MILLISECONDS))
    }
}
