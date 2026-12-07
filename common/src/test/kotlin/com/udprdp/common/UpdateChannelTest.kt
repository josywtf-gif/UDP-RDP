package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class UpdateChannelTest {
    @Test fun stableVersionIsIndependentOfInstallCode(){
        assertEquals(249L,UpdateChannel.parse("v1.0.249",false,false,"")?.code)
        val beta=UpdateChannel.parse("v1.0.250-beta.252",true,false,"<!-- udp-rdp-versionCode: 252 -->")!!
        val stable=UpdateChannel.parse("v1.0.250",false,false,"<!-- udp-rdp-versionCode: 253 -->")!!
        assertTrue(beta.beta);assertFalse(stable.beta);assertTrue(stable.code>beta.code)
        assertEquals("1.0.250",stable.name)
    }
    @Test fun invalidMetadataAndChannelAreRejected(){
        assertNull(UpdateChannel.parse("v1.0.250-beta.252",false,false,"<!-- udp-rdp-versionCode: 252 -->"))
        assertNull(UpdateChannel.parse("v1.0.250-beta.252",true,false,""))
        assertNull(UpdateChannel.parse("v1.0.250-beta.252",true,false,"<!-- udp-rdp-versionCode: 253 -->"))
        assertNull(UpdateChannel.parse("v1.0.250",false,true,""))
        assertNull(UpdateChannel.parse("v1.0.250",false,false,"<!-- udp-rdp-versionCode: 0 -->"))
        assertNull(UpdateChannel.parse("v1.0.250",false,false,"<!-- udp-rdp-versionCode: 251 --><!-- udp-rdp-versionCode: 252 -->"))
    }
    @Test fun betaBadgeDependsOnInstalledName(){
        assertTrue(UpdateChannel.isBeta("1.0.250-beta.252"))
        assertFalse(UpdateChannel.isBeta("1.0.249"))
        assertFalse(UpdateChannel.isBeta("1.0.250"))
    }
}
