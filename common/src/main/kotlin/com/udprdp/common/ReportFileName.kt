package com.udprdp.common

/** ASCII names fit MediaStore and common file systems, including when a
 * session rotates or falls back to another codec. Detailed history stays in the report. */
object ReportFileName {
    fun dimensions(width:Int,height:Int):String = "${maxOf(width,height)}x${minOf(width,height)}"
    fun codec(mime:String):String = when(mime.lowercase()) {
        "video/avc" -> "H264"
        "video/hevc" -> "H265"
        else -> "OTHER"
    }
    fun transport(value:String):String = when(value) {
        "native" -> "RTP-RS"
        "native_smooth" -> "RTP-RS-SMOOTH"
        "tcp" -> "TCP"
        "legacy" -> "UDP-XOR"
        else -> "OTHER"
    }
    fun oneOrMixed(values:Set<String>,fallback:String):String =
        when(values.size) {0->fallback;1->values.first();else->"MIXED"}
    fun flag(value:Boolean):String=if(value)"1" else "0"
    fun build(version:String,date:String,tags:List<String>):String {
        fun safe(value:String)=value.replace(Regex("[^A-Za-z0-9._-]"),"-")
        val prefix="UDP-RDP_v"+safe(version).take(24)+"_"
        val suffix="_"+safe(date).take(32)+".txt"
        val budget=240-prefix.length-suffix.length
        val body=tags.map { safe(it) }.joinToString("_")
        return prefix+body.take(budget).trimEnd('_','-')+suffix
    }
}
