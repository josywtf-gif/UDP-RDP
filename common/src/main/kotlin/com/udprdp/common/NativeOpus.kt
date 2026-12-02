package com.udprdp.common

/** One encoder belongs to the capture worker; one decoder to the playout worker. */
object NativeOpus {
    init { System.loadLibrary("udprdp_native") }
    @JvmStatic private external fun openEncoderNative():Long
    @JvmStatic private external fun openDecoderNative():Long
    @JvmStatic private external fun encodeNative(handle:Long,pcm:ByteArray,pcmOffset:Int,packet:ByteArray,packetOffset:Int):Boolean
    @JvmStatic private external fun decodeNative(handle:Long,packet:ByteArray?,pcm:ByteArray):Boolean
    @JvmStatic private external fun resetDecoderNative(handle:Long)
    @JvmStatic private external fun closeEncoderNative(handle:Long)
    @JvmStatic private external fun closeDecoderNative(handle:Long)
    val decoderAvailable:Boolean by lazy {
        runCatching { Decoder.open().close();true }.getOrDefault(false)
    }
    class Encoder private constructor(private var handle:Long):AutoCloseable {
        companion object {
            fun open():Encoder {
                val h=openEncoderNative();check(h!=0L){"Opus encoder unavailable"}
                return Encoder(h)
            }
        }
        fun encode(pcm:ByteArray,pcmOffset:Int,packet:ByteArray,packetOffset:Int):Boolean =
            handle!=0L && encodeNative(handle,pcm,pcmOffset,packet,packetOffset)
        override fun close(){if(handle!=0L){closeEncoderNative(handle);handle=0L}}
    }
    class Decoder private constructor(private var handle:Long):AutoCloseable {
        companion object {
            fun open():Decoder {
                val h=openDecoderNative();check(h!=0L){"Opus decoder unavailable"}
                return Decoder(h)
            }
        }
        /** Null packet invokes native packet-loss concealment (PLC). */
        fun decode(packet:ByteArray?,pcm:ByteArray):Boolean =
            handle!=0L && decodeNative(handle,packet,pcm)
        fun reset(){if(handle!=0L)resetDecoderNative(handle)}
        override fun close(){if(handle!=0L){closeDecoderNative(handle);handle=0L}}
    }
}
