package com.udprdp.common

import java.net.DatagramSocket
import java.net.InetSocketAddress

/** Immutable identity of a native Wi-Fi LTR control route.
 * Bind it to one playback instance; never retarget an old queued request. */
class LtrControlRoute(
    val session:String,val generation:Int,val decoderEpoch:Long,
    val socket:DatagramSocket,val peer:InetSocketAddress
) {
    fun matches(session:String?,generation:Int,decoderEpoch:Long,
        socket:DatagramSocket?,peer:InetSocketAddress?):Boolean =
        this.session==session && this.generation==generation && this.decoderEpoch==decoderEpoch &&
            this.socket===socket && this.peer==peer
}
