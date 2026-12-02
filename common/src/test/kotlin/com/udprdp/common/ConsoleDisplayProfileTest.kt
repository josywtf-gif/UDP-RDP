package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class ConsoleDisplayProfileTest {
    @Test fun profilesUseExactSixteenByNine() {
        assertEquals(ConsoleDisplayProfile(1280,720,240),ConsoleDisplayProfile.fromShortEdge(720))
        assertEquals(ConsoleDisplayProfile(1920,1080,360),ConsoleDisplayProfile.fromShortEdge(1080))
        assertEquals(ConsoleDisplayProfile(2560,1440,480),ConsoleDisplayProfile.fromShortEdge(1440))
        assertEquals(ConsoleDisplayProfile.fromShortEdge(1440),ConsoleDisplayProfile.fromShortEdge(StreamResolution.NATIVE.shortEdge))
    }
    @Test fun qualityPresetRemainsNativeOutsideConsole() {
        assertEquals(StreamResolution.NATIVE,StreamQualityPreset.QUALITY.resolution)
        assertEquals(ConsoleDisplayProfile(2560,1440,480),ConsoleDisplayProfile.fromShortEdge(StreamQualityPreset.QUALITY.resolution.shortEdge))
        assertEquals(3,StreamResolution.QHD.ordinal)
    }
}
