package com.udprdp.common

/** Per-window repair pressure; repairs include packets recovered before a late original.
 * Sustained unrecovered loss is considered separately by VideoLinkFeedback. */
object FecPressurePolicy {
    fun alert(repaired:Long,packets:Int):Boolean =
        repaired>=8 && packets>0 && repaired*100>=packets.toLong()
}
