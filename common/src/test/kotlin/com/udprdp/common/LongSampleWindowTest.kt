package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class LongSampleWindowTest {
    @Test fun exactPercentilesMatchOldSortedWindow(){
        val w=LongSampleWindow(120)
        val values=List(120){(it*7919L)%997}
        values.forEach(w::add);w.sort()
        for(p in listOf(50,90,95,99,100))assertEquals(values.sorted()[(values.size*p+99)/100-1],w.percentile(p)!!)
        assertEquals(values.sorted().takeLast(2).average(),w.slowestOnePercentMean()!!,0.0)
    }
    @Test fun boundedAndResetDoesNotIncludeOldValues(){
        val w=LongSampleWindow(3);listOf(9L,1L,4L,100L).forEach(w::add)
        w.sort();assertEquals(3,w.size);assertEquals(9L,w.percentile(100)!!)
        w.clear();assertNull(w.percentile(95));w.add(2);w.sort();assertEquals(2L,w.percentile(100)!!)
    }
}
