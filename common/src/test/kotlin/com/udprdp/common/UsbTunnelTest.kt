package com.udprdp.common

import java.io.*
import org.junit.Test
import org.junit.Assert.*

class UsbTunnelTest {
    @Test fun ltrAcknowledgementRequiresEstablishedSenderEndpoint() {
        for(type in listOf("capabilities","start","probe","stop")) {
            assertTrue(type,UsbTunnel.allowsSenderControl(type,false))
            assertTrue(type,UsbTunnel.allowsSenderControl(type,true))
        }
        assertFalse(UsbTunnel.allowsSenderControl("ltrAck",false))
        assertTrue(UsbTunnel.allowsSenderControl("ltrAck",true))
        for(type in listOf("","ltrRequest","ack","heartbeat","videoDiag","unknown")) {
            assertFalse(type,UsbTunnel.allowsSenderControl(type,false))
            assertFalse(type,UsbTunnel.allowsSenderControl(type,true))
        }
    }
    @Test fun permittedLtrAckPreservesControlEnvelope() {
        val payload="""{"type":"ltrAck","generation":1,"decoderEpoch":2,"anchor":123456789}""".toByteArray()
        val out=ByteArrayOutputStream()
        if(UsbTunnel.allowsSenderControl("ltrAck",true))
            UsbTunnel.write(DataOutputStream(out),UsbTunnel.DATAGRAM,payload)
        val message=UsbTunnel.read(DataInputStream(ByteArrayInputStream(out.toByteArray())))
        assertEquals(UsbTunnel.DATAGRAM,message.type)
        assertArrayEquals(payload,message.bytes)
    }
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
    @Test fun videoListenerAcceptsExactlyOneConnectionPerChannel() {
        val listener=UsbTunnel.tcpListener(0)
        val port=listener.localPort
        java.net.Socket(UsbTunnel.loopback,port).use { first ->
            UsbTunnel.acceptSingle(listener).use { accepted ->
                assertTrue(listener.isClosed)
                // The old relay is still alive, but its listener must no
                // longer let a reconnect succeed into an unserviced backlog.
                java.net.Socket().use { stale ->
                    assertTrue(runCatching {
                        stale.connect(java.net.InetSocketAddress(UsbTunnel.loopback,port),500)
                    }.exceptionOrNull() is java.io.IOException)
                }
                first.getOutputStream().write(byteArrayOf(1,2))
                accepted.soTimeout=500
                assertEquals(1,accepted.getInputStream().read())
                // Abandon an incomplete frame on the old connection.
            }
        }
        UsbTunnel.tcpListener(port).use { next ->
            java.net.Socket(UsbTunnel.loopback,port).use { second ->
                UsbTunnel.acceptSingle(next).use { accepted ->
                    second.getOutputStream().write(9)
                    accepted.soTimeout=500
                    assertEquals(9,accepted.getInputStream().read())
                    assertTrue(next.isClosed)
                }
            }
        }
    }
    @Test fun videoIngressInheritsReceiveBufferBeforeConnectAndTransfersLargeAccessUnit() {
        UsbTunnel.tcpListener(0, videoIngress = true).use { listener ->
            val configured = listener.receiveBufferSize
            val payload = ByteArray(524804) { (it * 31).toByte() }
            java.net.Socket(UsbTunnel.loopback, listener.localPort).use { client ->
                val writer = java.util.concurrent.FutureTask<Unit> {
                    client.getOutputStream().write(payload)
                    client.shutdownOutput()
                }
                Thread(writer).apply { isDaemon = true; start() }
                UsbTunnel.acceptSingle(listener).use { accepted ->
                    assertTrue(listener.isClosed)
                    assertEquals(configured, accepted.receiveBufferSize)
                    UsbTunnel.prepare(accepted)
                    assertEquals(configured, accepted.receiveBufferSize)
                    accepted.soTimeout = 3000
                    val input = DataInputStream(accepted.getInputStream())
                    val received = ByteArray(payload.size)
                    input.readFully(received)
                    assertArrayEquals(payload, received)
                    assertEquals(-1, input.read())
                    writer.get(3, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
        }
    }
    @Test fun videoRelayDrainsBufferedTailAfterPeerClose() {
        val scratch=ByteArray(4)
        val data=byteArrayOf(1,2,3,4,5,6,7,8,9)
        val input=ByteArrayInputStream(data)
        val first=input.read(scratch)
        // The channel may be closed at ADB level; its InputStream still
        // exposes unread WRTE bytes. The local session remains current.
        val out=ByteArrayOutputStream()
        UsbTunnel.relayVideo(input,out,scratch,first,UsbTunnel.Timing()){true}
        assertArrayEquals(data,out.toByteArray())
        assertEquals(-1,input.read())
    }
    @Test fun videoRelayDoesNotWritePrefixAfterLocalCancellation() {
        val input=ByteArrayInputStream(byteArrayOf(1,2,3))
        val scratch=ByteArray(2)
        val first=input.read(scratch)
        val out=ByteArrayOutputStream()
        UsbTunnel.relayVideo(input,out,scratch,first,UsbTunnel.Timing()){false}
        assertEquals(0,out.size())
        assertEquals(1,input.available())
    }
    @Test fun videoRelayDoesNotWriteChunkReadAfterCancellation() {
        var current=true
        val input=object:InputStream() {
            override fun read():Int=error("bulk read expected")
            override fun read(b:ByteArray,off:Int,len:Int):Int {
                b[off]=9;current=false;return 1
            }
        }
        val scratch=byteArrayOf(1,2)
        val out=ByteArrayOutputStream()
        UsbTunnel.relayVideo(input,out,scratch,2,UsbTunnel.Timing()){current}
        assertArrayEquals(byteArrayOf(1,2),out.toByteArray())
    }
    @Test fun usbTimingReportsPeakAndResetsWithoutRetainingSamples() {
        val timing=UsbTunnel.Timing()
        assertEquals(-1L,timing.takePeakUs())
        assertEquals(-1L,timing.activeUs())
        timing.recordUs(12);timing.recordUs(62000);timing.recordUs(3)
        assertEquals(62000L,timing.takePeakUs())
        assertEquals(-1L,timing.takePeakUs())
        timing.begin()
        assertTrue(timing.activeUs()>=0L)
        timing.end()
        assertEquals(-1L,timing.activeUs())
        assertTrue(timing.takePeakUs()>=0L)
    }
    @Test fun usbListenerIsLoopbackOnly() {
        UsbTunnel.tcpListener(0).use { assertTrue(it.inetAddress.isLoopbackAddress) }
        UsbTunnel.udp().use { assertTrue(it.localAddress.isLoopbackAddress) }
    }
}
