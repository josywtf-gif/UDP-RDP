package com.udprdp.common

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** Bounded FIFO. Poll transfers ownership; clear disposes only queued items. */
class OrderedPreparationQueue<T:Any>(capacity:Int,private val dispose:(T)->Unit) {
    private val queue=ArrayBlockingQueue<T>(capacity)
    fun offer(item:T):Boolean=queue.offer(item)
    fun peek():T?=queue.peek()
    fun isEmpty():Boolean=queue.isEmpty()
    fun size():Int=queue.size
    @Throws(InterruptedException::class)
    fun poll(timeout:Long,unit:TimeUnit):T?=queue.poll(timeout,unit)
    /** Consumer only, with producers excluded by the caller's epoch lock. */
    fun discardBefore(keep:(T)->Boolean):Int {
        var count=0
        while(true){
            val head=queue.peek() ?: break
            if(keep(head))break
            val item=queue.poll() ?: break
            dispose(item);count++
        }
        return count
    }
    fun clear():Int {
        var count=0
        while(true){
            val item=queue.poll() ?: return count
            dispose(item);count++
        }
    }
}
