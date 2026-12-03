package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class ReportFileNameTest {
    @Test fun orientationDoesNotLookLikeResolutionChange() {
        assertEquals("2344x1080",ReportFileName.dimensions(1080,2344))
        assertEquals(ReportFileName.dimensions(1920,1080),ReportFileName.dimensions(1080,1920))
        assertEquals("MIXED",ReportFileName.oneOrMixed(setOf("1920x1080","2344x1080"),"REQ"))
        assertEquals("REQ",ReportFileName.oneOrMixed(emptySet(),"REQ"))
    }
    @Test fun readableNamesHaveSafeLengthAndUniqueTimestamp() {
        val tags=listOf("WIFI","RTP-RS","1080p","2344x1080","60fps","12Mbps","H264","FIT-OFF","CBR","IDR10s","AUD-OPUS","S-LL1-NB1-RT1-HR0-QP0-A1-AF0","E-A1-QP0-V1-R90","TV-LL1-SV1-VS0-WH0-M0-OSD1")
        val name=ReportFileName.build("1.0.156","2026-12-03_07-50-26-526",tags)
        assertTrue(name.contains("1080p_2344x1080_60fps_12Mbps_H264_FIT-OFF"))
        assertTrue(name.contains("AUD-OPUS"))
        assertTrue(name.endsWith("_2026-12-03_07-50-26-526.txt"))
        assertTrue(name.length<=240)
        assertFalse(name.contains("/"))
        assertNotEquals(name,ReportFileName.build("1.0.156","2026-12-03_07-50-26-527",tags))
        assertTrue(ReportFileName.build("version/".repeat(100),"date",listOf("a".repeat(400))).length<=240)
    }
}
