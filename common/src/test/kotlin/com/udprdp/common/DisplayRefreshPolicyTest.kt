package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class DisplayRefreshPolicyTest {
    @Test fun physicalRefreshTolerance() {
        for(hz in listOf(59.94f,60f,60.1f))assertTrue(DisplayRefreshPolicy.is60(hz))
        for(hz in listOf(null,Float.NaN,Float.POSITIVE_INFINITY,0f,30f,90f,120f))assertFalse(DisplayRefreshPolicy.is60(hz))
    }
    @Test fun preservesOriginalUserAndAbsentSetting() {
        val s=DisplayRefreshPolicy.snapshot(10,"null","119.88")!!
        assertArrayEquals(arrayOf("/system/bin/settings","--user","10","delete","system","min_refresh_rate"),DisplayRefreshPolicy.writeArgs(s.user,DisplayRefreshPolicy.MIN,s.min))
        assertArrayEquals(arrayOf("/system/bin/settings","--user","10","put","system","peak_refresh_rate","119.88"),DisplayRefreshPolicy.writeArgs(s.user,DisplayRefreshPolicy.PEAK,s.peak))
        assertEquals("0.0",DisplayRefreshPolicy.snapshot(0,"0.0","120.0")!!.min)
    }
    @Test fun rejectUnreadableSnapshot() {
        for(value in listOf("","NaN","Infinity","-1","Error: denied","Security exception"))assertNull(DisplayRefreshPolicy.snapshot(0,value,"120"))
        assertNull(DisplayRefreshPolicy.snapshot(-1,"60","120"))
    }
}
