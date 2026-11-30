package com.udprdp.common
import org.junit.Test
import org.junit.Assert.*
class WireTest {
 @Test fun roundTrip() {
   val payload=ByteArray(5000){it.toByte()}
   val a=Assembler()
   var f:Frame?=null
   Wire.packets(1,Wire.KEY,payload).toList().reversed().forEach { packet ->
      assertTrue(packet.size<=1350)
      f=a.push(Wire.part(packet,packet.size)!!)
   }
   assertArrayEquals(payload,f!!.bytes)
 }
 @Test fun dropsIncomplete() {
   val a=Assembler()
   val p=Wire.packets(1,0,ByteArray(5000)).first()
   assertNull(a.push(Wire.part(p,p.size)!!))
   val next=Wire.packets(2,Wire.KEY,byteArrayOf(3)).first()
   assertNotNull(a.push(Wire.part(next,next.size)!!))
   assertTrue(a.consumeLoss())
 }
}
