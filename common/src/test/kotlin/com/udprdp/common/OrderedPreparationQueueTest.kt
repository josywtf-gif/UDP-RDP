package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class OrderedPreparationQueueTest {
    @Test fun queuedRecoveryKeyAndItsSuccessorsAreNotDiscarded(){
        val removed=mutableListOf<Int>()
        val q=OrderedPreparationQueue<Int>(8){removed.add(it)}
        for(i in 1..5)assertTrue(q.offer(i))
        assertEquals(2,q.discardBefore{it==3})
        assertEquals(listOf(1,2),removed)
        assertEquals(3,q.peek())
        assertEquals(3,q.clear())
        assertEquals(listOf(1,2,3,4,5),removed)
    }
    @Test fun boundedFifoPreservesOrderAndRejectsOverflow(){
        val q=OrderedPreparationQueue<Int>(3){}
        assertTrue(q.offer(1));assertTrue(q.offer(2));assertTrue(q.offer(3))
        assertFalse(q.offer(4));assertEquals(1,q.peek())
        for(i in 1..3)assertEquals(i,q.poll(0,TimeUnit.MILLISECONDS))
        assertTrue(q.isEmpty());assertNull(q.poll(1,TimeUnit.MILLISECONDS))
    }
    @Test fun recoveryExpiryPreservesAdmittedPrefixButLimitsNewNormalFrames(){
        data class Au(val id:Int,val recovery:Boolean)
        val disposed=mutableListOf<Int>()
        val q=OrderedPreparationQueue<Au>(8){disposed.add(it.id)}
        val exempt:(Au)->Boolean={it.recovery}
        // v247: six admitted recovery frames remained when the 180ms
        // admission window expired; do not reset solely due to the limit change.
        for(i in 1..6)assertTrue(q.offerWithin(Au(i,true),8))
        assertTrue(q.offerWithin(Au(7,false),3,exempt))
        assertTrue(q.offerWithin(Au(8,false),3,exempt))
        assertFalse(q.offerWithin(Au(9,false),3,exempt)) // physical cap
        assertEquals(1,q.poll(0,TimeUnit.MILLISECONDS)?.id)
        assertTrue(q.offerWithin(Au(9,false),3,exempt))
        assertEquals(2,q.poll(0,TimeUnit.MILLISECONDS)?.id)
        assertFalse(q.offerWithin(Au(10,false),3,exempt)) // three normal slots
        for(i in 3..6)assertEquals(i,q.poll(0,TimeUnit.MILLISECONDS)?.id)
        assertFalse(q.offerWithin(Au(10,false),3,exempt)) // steady state
        assertEquals(7,q.poll(0,TimeUnit.MILLISECONDS)?.id)
        assertTrue(q.offerWithin(Au(10,false),3,exempt))
        for(i in 8..10)assertEquals(i,q.poll(0,TimeUnit.MILLISECONDS)?.id)
        assertTrue(q.isEmpty());assertTrue(disposed.isEmpty())
        // No exemption on TCP: same old live-limit behavior.
        for(i in 1..6)assertTrue(q.offerWithin(Au(i,true),8))
        assertFalse(q.offerWithin(Au(7,false),3))
        assertEquals(6,q.clear())
        assertEquals((1..6).toList(),disposed)
    }
    @Test fun clearNeverDisposesInFlightPayload(){
        val disposed=mutableListOf<Int>()
        val q=OrderedPreparationQueue<Int>(3){disposed.add(it)}
        q.offer(1);q.offer(2);q.offer(3)
        val inFlight=q.poll(0,TimeUnit.MILLISECONDS)
        assertEquals(2,q.clear());assertEquals(listOf(2,3),disposed)
        assertEquals(1,inFlight);assertEquals(0,q.clear())
        assertTrue(q.offer(4));assertEquals(4,q.poll(0,TimeUnit.MILLISECONDS))
    }
    @Test fun keyframeAndDeltaHaveDifferentQueueDeadlines(){
        val b=PipelineBudget(60)
        assertTrue(b.sendAgeLimit(true)>b.sendAgeLimit(false))
    }
}
