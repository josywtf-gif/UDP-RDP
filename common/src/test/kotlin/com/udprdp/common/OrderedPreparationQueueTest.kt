package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class OrderedPreparationQueueTest {
    @Test fun boundedFifoPreservesOrderAndRejectsOverflow(){
        val q=OrderedPreparationQueue<Int>(3){}
        assertTrue(q.offer(1));assertTrue(q.offer(2));assertTrue(q.offer(3))
        assertFalse(q.offer(4));assertEquals(1,q.peek())
        for(i in 1..3)assertEquals(i,q.poll(0,TimeUnit.MILLISECONDS))
        assertTrue(q.isEmpty());assertNull(q.poll(1,TimeUnit.MILLISECONDS))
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
