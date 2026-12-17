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
    @Test fun videoRelayWritesOriginalWrteArraysAndDrainsTailAfterPeerClose() {
        val chunks=listOf(byteArrayOf(1),ByteArray(64*1024){it.toByte()},byteArrayOf(2,3,4))
        var sent=0
        val out=object:OutputStream() {
            override fun write(b:Int)=error("bulk write expected")
            override fun write(b:ByteArray,off:Int,len:Int) {
                assertSame(chunks[sent++],b)
                assertEquals(0,off)
                assertEquals(b.size,len)
            }
        }
        // Peer CLSE does not invalidate the final queued WRTE. Only null is EOF.
        var reads=0
        UsbTunnel.relayVideo(chunks.first(),out,UsbTunnel.Timing(),{true}) {
            assertEquals(++reads,sent)
            chunks.getOrNull(reads)
        }
        assertEquals(chunks.size,sent)
        assertEquals(chunks.size,reads)
    }
    @Test fun videoRelayDoesNotWritePrefixAfterLocalCancellation() {
        val out=ByteArrayOutputStream()
        UsbTunnel.relayVideo(byteArrayOf(1,2),out,UsbTunnel.Timing(),{false}) {
            error("cancelled relay must not read")
        }
        assertEquals(0,out.size())
    }
    @Test fun videoRelayDoesNotWriteChunkReadAfterCancellation() {
        var current=true
        val out=ByteArrayOutputStream()
        UsbTunnel.relayVideo(byteArrayOf(1,2),out,UsbTunnel.Timing(),{current}) {
            current=false
            byteArrayOf(9)
        }
        assertArrayEquals(byteArrayOf(1,2),out.toByteArray())
    }
    @Test fun videoRelayStopsBeforeDequeuingAfterCancelledWrite() {
        var current=true
        val out=object:ByteArrayOutputStream() {
            override fun write(b:ByteArray,off:Int,len:Int) {
                super.write(b,off,len)
                current=false
            }
        }
        UsbTunnel.relayVideo(byteArrayOf(3,4),out,UsbTunnel.Timing(),{current}) {
            error("cancelled relay must not acknowledge another WRTE")
        }
        assertArrayEquals(byteArrayOf(3,4),out.toByteArray())
    }
    @Test fun videoRelayPropagatesWriteFailureAndEndsTiming() {
        val timing=UsbTunnel.Timing()
        val out=object:OutputStream() {
            override fun write(b:Int)=throw IOException("closed")
        }
        assertThrows(IOException::class.java) {
            UsbTunnel.relayVideo(byteArrayOf(5),out,timing,{true}) { error("unexpected read") }
        }
        assertEquals(-1L,timing.activeUs())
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
