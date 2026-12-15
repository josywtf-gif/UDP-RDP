package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class LoopbackEndpointTest {
    @Test fun explicitLocalEndpointCannotUseLanOrUsbTransport(){
        val host=InetAddress.getByName(LoopbackEndpoint.HOST)
        LoopbackEndpoint.requireLocal(host,false,true)
        assertFalse(LoopbackEndpoint.matches(InetAddress.getByName("127.0.0.2")))
        assertFalse(LoopbackEndpoint.matches(InetAddress.getByName("192.168.1.1")))
        assertFalse(LoopbackEndpoint.matches(InetAddress.getByName("::1")))
        for((ip,route,udp) in listOf(Triple("127.0.0.1",true,true),Triple("127.0.0.1",false,false),Triple("192.168.1.1",false,true))){
            assertTrue(runCatching { LoopbackEndpoint.requireLocal(InetAddress.getByName(ip),route,udp) }.isFailure)
        }
        assertFalse(LoopbackEndpoint.VIDEO in listOf(Wire.DISCOVERY,Wire.VIDEO,Wire.AUDIO,Wire.CONTROL,UsbTunnel.CONTROL,UsbTunnel.AUDIO,UsbTunnel.VIDEO))
    }
    @Test fun lossIsOneShotAndPreservesKeyAndWaitingChain(){
        val gate=LoopbackEndpoint.OneShotLoss()
        var id=-1
        assertTrue(gate.arm { id=it })
        assertFalse(gate.arm { error("must not replace pending") })
        assertNull(gate.take(true,false))
        assertNull(gate.take(false,true))
        gate.take(false,false)!!(42)
        assertEquals(42,id)
        assertNull(gate.take(false,false))
        assertTrue(gate.arm { id=it })
        gate.take(false,false)!!(43)
        assertEquals(43,id)
    }
}
