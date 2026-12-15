package com.udprdp.common
import org.junit.Test
import org.junit.Assert.*

class WireTest {
    @Test fun startupTraceDeduplicatesStagesAndResetsForNewGeneration() {
        val trace=StartTrace()
        assertFalse(trace.first("",1,"received"))
        assertFalse(trace.first("a",0,"received"))
        assertTrue(trace.first("a",1,"received"))
        assertFalse(trace.first("a",1,"received"))
        assertTrue(trace.first("a",1,"accepted"))
        assertFalse(trace.first("a",1,"accepted"))
        assertTrue(trace.first("a",2,"received"))
        assertTrue(trace.first("b",1,"received"))
        repeat(11){ assertTrue(trace.first("b",1,"stage-$it")) }
        assertFalse(trace.first("b",1,"overflow"))
    }
    @Test fun independentControlBindingsAndStableSenderEndpoint() {
        val usb=java.net.InetAddress.getByName("127.0.0.1")
        val lan=java.net.InetAddress.getByName("127.0.0.2")
        Wire.socket(bindLocal=usb).use { usbControl ->
            Wire.socket(usbControl.localPort,bindLocal=lan).use { lanControl ->
                Wire.socket(bindLocal=lan).use { sender ->
                    val endpoint=sender.localPort
                    repeat(2) { n ->
                        Wire.send(sender,lan,lanControl.localPort,byteArrayOf(n.toByte()))
                        val request=java.net.DatagramPacket(ByteArray(16),16)
                        lanControl.receive(request)
                        assertEquals(lan,request.address);assertEquals(endpoint,request.port)
                        assertEquals(n.toByte(),request.data[0])
                        Wire.send(lanControl,request.address,request.port,byteArrayOf(n.toByte()))
                        val reply=java.net.DatagramPacket(ByteArray(16),16)
                        sender.receive(reply)
                        assertEquals(lan,reply.address);assertEquals(lanControl.localPort,reply.port)
                        assertEquals(n.toByte(),reply.data[0])
                    }
                    usbControl.soTimeout=50
                    assertTrue(runCatching { usbControl.receive(java.net.DatagramPacket(ByteArray(16),16)) }.exceptionOrNull() is java.net.SocketTimeoutException)
                }
            }
        }
    }
    private fun parts(id:Int,flags:Int,data:ByteArray,fec:Boolean=false) =
        Wire.packets(id,flags,data,fec).map { assertTrue(it.size<=Wire.MTU); Wire.part(it,it.size)!! }.toList()

    @Test fun roundTrip() {
        val data=ByteArray(5000){it.toByte()}
        val a=Assembler()
        var frame:Frame?=null
        for(p in parts(1,Wire.KEY,data).reversed()) frame=a.push(p,0) ?: frame
        assertArrayEquals(data,frame!!.bytes)
    }
    @Test fun repairsMissingMiddleAndShortTail() {
        val data=ByteArray(Wire.PAYLOAD*5+17){(it*31).toByte()}
        val packets=parts(1,Wire.KEY,data,true)
        val a=Assembler()
        var frame:Frame?=null
        for(p in packets.filterNot { it.flags and Wire.FEC==0 && it.index in listOf(1,5) }.reversed()) {
            frame=a.push(p,0) ?: frame
        }
        assertArrayEquals(data,frame!!.bytes)
        assertEquals(2,a.repaired)
        assertFalse(a.consumeLoss())
    }
    @Test fun repairsFourConsecutiveDatagramsInDynamicFrame() {
        for(flags in listOf(0,Wire.KEY)) {
            val data=ByteArray(Wire.PAYLOAD*35+17){(it*31+it/7).toByte()}
            val packets=parts(1,flags,data,true)
            val a=Assembler()
            var frame:Frame?=null
            for(p in packets.drop(4)) frame=a.push(p,0) ?: frame
            assertArrayEquals(data,frame!!.bytes)
            assertTrue(a.repaired>=4)
            assertFalse(a.consumeLoss())
        }
    }
    @Test fun repairsSinglePacketFrame() {
        val a=Assembler()
        val p=parts(1,0,byteArrayOf(7),true).last()
        assertArrayEquals(byteArrayOf(7),a.push(p,0)!!.bytes)
    }
    @Test fun reordersAcrossFrames() {
        val a=Assembler()
        val p=parts(1,0,ByteArray(2000))
        assertNull(a.push(p[0],0))
        assertNull(a.push(parts(2,0,byteArrayOf(3)).first(),1))
        assertEquals(1,a.push(p[1],2)!!.id)
        assertEquals(2,a.poll(2)!!.id)
        assertFalse(a.consumeLoss())
    }
    @Test fun dropsIncompleteAfterDeadline() {
        val a=Assembler()
        val p=parts(1,0,ByteArray(5000),true)
        assertNull(a.push(p.first(),0))
        assertNull(a.push(parts(2,0,byteArrayOf(3)).first(),1))
        assertNull(a.poll(6_000_000))
        assertEquals(2,a.poll(6_000_001)!!.id)
        assertTrue(a.consumeLoss())
        assertNull(a.push(p.last(),6_000_002))
    }
    @Test fun completeKeySkipsDamagedReferenceWithoutWaiting() {
        val a=Assembler(12_000_000L)
        val old=parts(1,0,ByteArray(5000))
        assertNull(a.push(old.first(),0))
        val key=parts(2,Wire.KEY,byteArrayOf(7))
        assertEquals(2,a.push(key.first(),1)!!.id)
        assertTrue(a.consumeLoss())
        assertNull(a.push(old.last(),2))
        assertEquals(3,a.push(parts(3,0,byteArrayOf(8)).first(),3)!!.id)
        assertFalse(a.consumeLoss())
    }
    @Test fun handlesFrameIdWrapAndGap() {
        val a=Assembler()
        assertNotNull(a.push(parts(Int.MAX_VALUE,0,byteArrayOf(1)).first(),0))
        assertNotNull(a.push(parts(Int.MIN_VALUE,0,byteArrayOf(2)).first(),1))
        assertNull(a.push(parts(Int.MIN_VALUE+2,0,byteArrayOf(3)).first(),2))
        assertNotNull(a.poll(6_000_002))
        assertTrue(a.consumeLoss())
    }
    @Test fun discontinuitySurvivesAssembly() {
        val flags=Wire.KEY or Wire.CONFIG or Wire.DISCONTINUITY
        val a=Assembler();var frame:Frame?=null
        for(part in parts(1,flags,ByteArray(5000),true))frame=a.push(part,0) ?: frame
        assertEquals(flags or Wire.END,frame!!.flags)
    }
    @Test fun atomicKeyUnit() {
        val c=byteArrayOf(1,2); val d=byteArrayOf(3,4,5)
        val result=Wire.splitKeyUnit(Wire.keyUnit(c,d))!!
        assertArrayEquals(c,result.first); assertArrayEquals(d,result.second)
        assertNull(Wire.splitKeyUnit(byteArrayOf(0,0,0,8,1)))
    }
}
