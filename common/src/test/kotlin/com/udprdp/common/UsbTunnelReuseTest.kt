package com.udprdp.common

import java.io.*
import org.junit.Assert.*
import org.junit.Test

class UsbTunnelReuseTest {
    @Test fun scratchDatagramsPreserveFramingAndLength() {
        val bytes=ByteArrayOutputStream()
        val output=DataOutputStream(bytes)
        val scratch=ByteArray(UsbTunnel.MAX_DATAGRAM+3)
        val first=ByteArray(116){it.toByte()}
        val second=ByteArray(976){(it*3).toByte()}
        UsbTunnel.write(output,UsbTunnel.DATAGRAM,first,first.size,scratch)
        UsbTunnel.write(output,UsbTunnel.DATAGRAM,second,second.size,scratch)
        val input=DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
        val receive=ByteArray(UsbTunnel.MAX_DATAGRAM)
        val n=UsbTunnel.readDatagram(input,receive)
        assertEquals(first.size,n)
        assertArrayEquals(first,receive.copyOf(n))
        val m=UsbTunnel.readDatagram(input,receive)
        assertEquals(second.size,m)
        assertArrayEquals(second,receive.copyOf(m))
        assertEquals(0,input.available())
    }
}
