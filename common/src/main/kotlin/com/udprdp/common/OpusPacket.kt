package com.udprdp.common

/** Optional negotiated 5 ms Opus transport. Distinct magic and fixed padded
 * size preserve sequence-based reordering and systematic packet FEC. */
object OpusPacket {
    const val VERSION=1
    const val MAGIC=0x554f5031 // UOP1
    const val FEC_MAGIC=0x554f4631 // UOF1
    const val BYTES=100 // 160 kbit/s, 48 kHz stereo, 240 samples/channel
}
