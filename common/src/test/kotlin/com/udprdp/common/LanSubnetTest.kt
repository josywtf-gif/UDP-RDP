package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class LanSubnetTest {
    @Test fun overlappingPrefixesAreDetectedInBothDirections() {
        fun ip(a:Int,b:Int,c:Int,d:Int)=byteArrayOf(a.toByte(),b.toByte(),c.toByte(),d.toByte())
        val p2p=ip(192,168,49,1)
        assertTrue(P2pRoute.overlappingSubnets(p2p,24,ip(192,168,0,1),16))
        assertTrue(P2pRoute.overlappingSubnets(ip(192,168,0,1),16,p2p,24))
        assertTrue(P2pRoute.overlappingSubnets(p2p,24,ip(192,168,49,129),25))
        assertFalse(P2pRoute.overlappingSubnets(p2p,24,ip(192,168,1,1),24))
        assertFalse(P2pRoute.overlappingSubnets(p2p,24,ip(192,168,49,1),0))
    }
    @Test fun routeCheckUsesTheActualSubnet() {
        val local=byteArrayOf(192.toByte(),168.toByte(),49,1)
        assertTrue(P2pRoute.sameSubnet(local,byteArrayOf(192.toByte(),168.toByte(),49,42),24))
        assertFalse(P2pRoute.sameSubnet(local,byteArrayOf(192.toByte(),168.toByte(),1,42),24))
        assertFalse(P2pRoute.sameSubnet(local,byteArrayOf(192.toByte(),168.toByte(),49,129.toByte()),25))
        assertFalse(P2pRoute.sameSubnet(local,local,0))
        assertFalse(P2pRoute.sameSubnet(local,ByteArray(16),24))
    }
}
