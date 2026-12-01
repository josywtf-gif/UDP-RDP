package com.udprdp.common

import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * One FIFO and one capacity limit for encode -> optional preparation -> send.
 * Only the head can be prepared. If the network is idle it may claim an
 * unprepared head and use the original synchronous path. A reset detaches a
 * preparing entry, but its owner disposes it only after preparation returns.
 */
class OrderedPreparationQueue<T:Any>(
    private val capacity:Int,
    private val needsPreparation:(T)->Boolean,
    private val dispose:(T)->Unit
) {
    init { require(capacity>0) }
    private class Entry<T>(val item:T,var ready:Boolean) {
        var preparing=false
        var cancelled=false
    }
    private val lock=ReentrantLock()
    private val changed=lock.newCondition()
    private val entries=ArrayDeque<Entry<T>>(capacity)
    // Only the single consumer changes this state. Look-ahead must not
    // win the first-frame race against an otherwise idle network owner.
    private var networkBusy=false

    fun offer(item:T):Boolean=lock.withLock {
        if(entries.size>=capacity)return@withLock false
        entries.addLast(Entry(item,!needsPreparation(item)))
        changed.signalAll()
        true
    }
    fun peek():T?=lock.withLock { entries.peekFirst()?.item }
    fun isEmpty():Boolean=lock.withLock { entries.isEmpty() }

    /** The caller becomes sole owner of the returned item. No extra wait if
     * preparation has not started yet; preserve the fast path on idle links.
     * Each successful poll must be paired with finishSend(), even on drops. */
    @Throws(InterruptedException::class)
    fun poll(timeout:Long,unit:TimeUnit):T? {
        var left=unit.toNanos(timeout)
        lock.lockInterruptibly()
        try {
            check(!networkBusy){"Previous network item is still owned"}
            while(true){
                val head=entries.peekFirst()
                if(head!=null&&!head.preparing){
                    entries.removeFirst();networkBusy=true;changed.signalAll();return head.item
                }
                if(left<=0L)return null
                left=changed.awaitNanos(left)
            }
        }finally{lock.unlock()}
    }

    fun finishSend()=lock.withLock {
        check(networkBusy){"No network item to complete"}
        networkBusy=false
        changed.signalAll()
    }

    private fun claim():Entry<T> {
        lock.lockInterruptibly()
        try {
            while(true){
                val head=entries.peekFirst()
                if(networkBusy&&head!=null&&!head.ready&&!head.preparing){
                    head.preparing=true
                    return head
                }
                changed.await()
            }
        }finally{lock.unlock()}
    }

    /** Single preparation worker. A successful preparation or fallback is
     * published by the same lock used by poll(), ensuring buffer visibility. */
    @Throws(InterruptedException::class)
    fun prepareNext(prepare:(T)->Unit) {
        val entry=claim()
        try { prepare(entry.item) }
        finally {
            val discarded=lock.withLock {
                entry.preparing=false;entry.ready=true
                changed.signalAll()
                entry.cancelled
            }
            if(discarded)dispose(entry.item)
        }
    }

    /** In-flight preparation cannot be freed or reused until its JNI call
     * returns. Count it once as dropped but leave disposal to that worker. */
    fun clear():Int {
        val discarded=ArrayList<T>(capacity)
        val count=lock.withLock {
            val n=entries.size
            while(entries.isNotEmpty()){
                val entry=entries.removeFirst()
                if(entry.preparing)entry.cancelled=true else discarded.add(entry.item)
            }
            changed.signalAll()
            n
        }
        discarded.forEach(dispose)
        return count
    }
}
