package com.udprdp.common

/** Per-window repair pressure; repairs include packets recovered before a late original.
 * Actual frame loss bypasses this policy and immediately restores full parity. */
object FecPressurePolicy {
    fun alert(repaired:Long,packets:Int):Boolean =
        repaired>=8 && packets>0 && repaired*100>=packets.toLong()
}
