package com.udprdp.common

import java.util.concurrent.atomic.AtomicInteger

/** Serialize invalidation and queue changes on this monitor. An input failure
 * invalidates its generation once; RX consumes the notice without clearing a
 * newly accepted keyframe a second time. */
class DecodeRecoveryGate {
    private val current=AtomicInteger()
    private var pending=false
    fun get()=current.get()
    @Synchronized fun fail(expected:Int):Boolean {
        if(current.get()!=expected)return false
        current.incrementAndGet()
        pending=true
        return true
    }
    @Synchronized fun consume():Boolean {
        val result=pending
        pending=false
        return result
    }
    @Synchronized fun advance():Int {
        pending=false
        return current.incrementAndGet()
    }
}
