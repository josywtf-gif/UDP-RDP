package com.udprdp.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanRouteTest {
    @Test fun newSessionRequiresRouteProofEvenOnReusedControlEndpoint() {
        assertTrue(LanRoute.requiresPeerValidation(false,false))
        assertTrue(LanRoute.requiresPeerValidation(false,true))
        assertTrue(LanRoute.requiresPeerValidation(true,true))
        assertFalse(LanRoute.requiresPeerValidation(true,false))
    }

    @Test fun permitsCommonWifiEthernetAndHotspotInterfaces() {
        listOf("wlan0","wlan1","swlan0","ap0","softap0","sap0","wifi0","eth0","enp1s0")
            .forEach { assertTrue(it,LanRoute.isLanInterface(it)) }
    }

    @Test fun excludesP2pLoopbackCellularAndVpnInterfaces() {
        listOf("p2p0","p2p-wlan0-0","wlan0-p2p","lo","rmnet_data0","tun0","wg0","usb0")
            .forEach { assertFalse(it,LanRoute.isLanInterface(it)) }
    }
}
