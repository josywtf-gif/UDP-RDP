package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class LegacyCodecNameTest {
    @Test fun vendorCodecsRemainCandidates() {
        for(name in listOf("OMX.amlogic.avc.decoder","OMX.MTK.VIDEO.DECODER.AVC","OMX.qcom.video.decoder.avc","c2.qti.hevc.decoder"))
            assertTrue(name,CodecNegotiation.legacyHardwareName(name))
    }
    @Test fun softwareCodecsAreExcluded() {
        for(name in listOf("OMX.google.h264.decoder","OMX.ffmpeg.avc.decoder","OMX.SEC.avc.sw.dec","OMX.qcom.video.decoder.hevcswvdec","c2.android.avc.decoder","c2.google.avc.decoder","c2.ffmpeg.avc.decoder","OMX.PV.avcdec","avcodec"))
            assertFalse(name,CodecNegotiation.legacyHardwareName(name))
    }
}
