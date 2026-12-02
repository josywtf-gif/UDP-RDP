package com.udprdp.common

import java.io.*
import org.junit.Test
import org.junit.Assert.*

class UsbTunnelTest {
    @Test fun consecutiveMessagesPreserveDatagramBoundaries() {
        val bytes=ByteArrayOutputStream()
        val out=DataOutputStream(bytes)
        val beacon="UDP-RDP TV".toByteArray()
        val audio=ByteArray(1920) { it.toByte() }
        UsbTunnel.write(out,UsbTunnel.BEACON,beacon)
        UsbTunnel.write(out,UsbTunnel.DATAGRAM,audio)
        UsbTunnel.write(out,UsbTunnel.BUSY,ByteArray(0))
        val input=DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
        val first=UsbTunnel.read(input)
        assertEquals(UsbTunnel.BEACON,first.type);assertArrayEquals(beacon,first.bytes)
        val second=UsbTunnel.read(input)
        assertEquals(UsbTunnel.DATAGRAM,second.type);assertArrayEquals(audio,second.bytes)
        val third=UsbTunnel.read(input)
        assertEquals(UsbTunnel.BUSY,third.type);assertEquals(0,third.bytes.size)
        assertEquals(-1,input.read())
    }
    @Test fun datagramLengthDoesNotLeakPreviousPacket() {
        val bytes=ByteArrayOutputStream()
        UsbTunnel.write(DataOutputStream(bytes),UsbTunnel.DATAGRAM,byteArrayOf(1,2,3,4),2)
        assertArrayEquals(byteArrayOf(1,2),UsbTunnel.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray()))).bytes)
    }
    @Test fun rejectsOversizeAndTruncatedMessages() {
        val out=DataOutputStream(ByteArrayOutputStream())
        assertTrue(runCatching { UsbTunnel.write(out,UsbTunnel.DATAGRAM,ByteArray(UsbTunnel.MAX_DATAGRAM+1)) }.isFailure)
        assertTrue(runCatching { UsbTunnel.read(DataInputStream(ByteArrayInputStream(byteArrayOf(2,0,4,1)))) }.exceptionOrNull() is EOFException)
        assertTrue(runCatching { UsbTunnel.read(DataInputStream(ByteArrayInputStream(byteArrayOf(99,0,0)))) }.isFailure)
    }
    @Test fun usbListenerIsLoopbackOnly() {
        UsbTunnel.tcpListener(0).use { assertTrue(it.inetAddress.isLoopbackAddress) }
        UsbTunnel.udp().use { assertTrue(it.localAddress.isLoopbackAddress) }
    }
}
