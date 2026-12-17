package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class DecoderFreshSessionPolicyTest {
    @Test fun freshNativeWifiRetriesLowLatencyWithoutChangingRuntimeFallback() {
        val p=DecoderRecoveryPolicy
        for(wifi in listOf(false,true))for(low in listOf(false,true))for(compat in listOf(false,true))for(runtime in listOf(false,true)) {
            for(mode in listOf(null,"low-latency","no-low-latency","compatible","minimal","large-input")) {
                assertEquals(!(wifi && low && !compat && !runtime && mode=="no-low-latency"),p.preferCachedMode(wifi,low,compat,runtime,mode))
            }
        }
    }
}
