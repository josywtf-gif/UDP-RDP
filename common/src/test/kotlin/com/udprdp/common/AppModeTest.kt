package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class AppModeTest {
    @Test fun firstLaunchAndUnknownModesRequireChoice() {
        assertNull(AppMode.fromStored(null))
        assertNull(AppMode.fromStored(""))
        assertNull(AppMode.fromStored("unknown"))
    }
    @Test fun bothModesRoundTripAndHaveDistinctActivities() {
        for(mode in AppMode.entries)assertEquals(mode,AppMode.fromStored(mode.stored))
        assertNotEquals(AppMode.SEND.component,AppMode.RECEIVE.component)
    }
}
