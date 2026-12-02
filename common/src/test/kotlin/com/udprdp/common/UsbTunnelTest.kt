package com.udprdp.common

import java.io.*
import org.junit.Assert.*
import org.junit.Test

class UsbTunnelTest {
    @Test fun preservesDatagramBoundariesAndLengths() {
        val raw = ByteArrayOutputStream()
        val out = DataOutputStream(raw)
        val audio = ByteArray(1350) { it.toByte() }
        UsbTunnel.write(out, UsbTunnel.BEACON, "UDP-RDP TV".toByteArray())
        UsbTunnel.write(out, UsbTunnel.DATAGRAM, audio)
        UsbTunnel.write(out, UsbTunnel.BUSY, ByteArray(0))
        val input = DataInputStream(ByteArrayInputStream(raw.toByteArray()))
        assertEquals(UsbTunnel.BEACON, UsbTunnel.read(input).type)
        val packet = UsbTunnel.read(input)
        assertEquals(UsbTunnel.DATAGRAM, packet.type)
        assertArrayEquals(audio, packet.bytes)
        assertEquals(UsbTunnel.BUSY, UsbTunnel.read(input).type)
        assertEquals(-1, input.read())
    }

    @Test fun rejectsOversizedAndUnknownMessages() {
        val invalid = byteArrayOf(UsbTunnel.DATAGRAM.toByte(), 0x7f, 0x7f)
        assertTrue(runCatching { UsbTunnel.read(DataInputStream(ByteArrayInputStream(invalid))) }.isFailure)
        assertTrue(runCatching {
            UsbTunnel.write(DataOutputStream(ByteArrayOutputStream()), 9, ByteArray(0))
        }.isFailure)
    }

    @Test fun rejectsTruncatedDatagrams() {
        val truncated = byteArrayOf(UsbTunnel.DATAGRAM.toByte(), 0, 3, 5)
        assertTrue(runCatching { UsbTunnel.read(DataInputStream(ByteArrayInputStream(truncated))) }.isFailure)
    }
}
