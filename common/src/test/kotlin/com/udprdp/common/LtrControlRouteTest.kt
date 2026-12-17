package com.udprdp.common

import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import org.junit.Assert.*
import org.junit.Test

class LtrControlRouteTest {
    @Test fun exactRouteRejectsOldSessionGenerationDecoderSocketAndPeer() {
        DatagramSocket(null).use { socket ->
            DatagramSocket(null).use { otherSocket ->
                val peer=InetSocketAddress(InetAddress.getLoopbackAddress(),50003)
                val otherPeer=InetSocketAddress(InetAddress.getLoopbackAddress(),50004)
                val binding=LtrControlRoute("session",1,7,socket,peer)
                assertTrue(binding.matches("session",1,7,socket,peer))
                assertFalse(binding.matches("old",1,7,socket,peer))
                assertFalse(binding.matches("session",2,7,socket,peer))
                assertFalse(binding.matches("session",1,8,socket,peer))
                assertFalse(binding.matches("session",1,7,otherSocket,peer))
                assertFalse(binding.matches("session",1,7,socket,otherPeer))
                assertFalse(binding.matches(null,1,7,socket,peer))
                assertFalse(binding.matches("session",1,7,null,peer))
                assertFalse(binding.matches("session",1,7,socket,null))
            }
        }
    }
    @Test fun capturedRequestCannotFollowRecreatedDecoder() {
        DatagramSocket(null).use { socket ->
            val peer=InetSocketAddress(InetAddress.getLoopbackAddress(),50003)
            val old=LtrControlRoute("session",1,7,socket,peer)
            val current=LtrControlRoute("session",1,8,socket,peer)
            assertFalse(old.matches(current.session,current.generation,current.decoderEpoch,current.socket,current.peer))
            assertFalse(current.matches(old.session,old.generation,old.decoderEpoch,old.socket,old.peer))
            assertTrue(current.matches("session",1,8,socket,peer))
        }
    }
}
