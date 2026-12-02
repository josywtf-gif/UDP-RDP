package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class WifiDirectLinkTest {
    @Test fun onlyFiveGhzGroupsAreAccepted() {
        assertTrue(WifiDirectLink.isFiveGhz(5180))
        assertTrue(WifiDirectLink.isFiveGhz(5745))
        assertFalse(WifiDirectLink.isFiveGhz(2412))
        assertFalse(WifiDirectLink.isFiveGhz(5955))
        assertFalse(WifiDirectLink.isFiveGhz(0))
    }
    @Test fun routeCheckUsesTheActualSubnet() {
        val local=byteArrayOf(192.toByte(),168.toByte(),49,1)
        assertTrue(WifiDirectLink.sameSubnet(local,byteArrayOf(192.toByte(),168.toByte(),49,42),24))
        assertFalse(WifiDirectLink.sameSubnet(local,byteArrayOf(192.toByte(),168.toByte(),1,42),24))
        assertFalse(WifiDirectLink.sameSubnet(local,byteArrayOf(192.toByte(),168.toByte(),49,129.toByte()),25))
        assertFalse(WifiDirectLink.sameSubnet(local,local,0))
        assertFalse(WifiDirectLink.sameSubnet(local,ByteArray(16),24))
    }
}
