package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class FecPressurePolicyTest {
    @Test fun fecPressureIsNormalizedWithinWindow(){
        assertFalse(FecPressurePolicy.alert(7,100))
        assertFalse(FecPressurePolicy.alert(8,1500))
        assertTrue(FecPressurePolicy.alert(12,1000))
        assertFalse(FecPressurePolicy.alert(100,0))
    }
}
