package com.udprdp.common

/** System settings snapshot; "null" is settings CLI's absent-key sentinel. */
object DisplayRefreshPolicy {
    const val MIN="min_refresh_rate"
    const val PEAK="peak_refresh_rate"
    data class Snapshot(val user:Int,val min:String,val peak:String)
    fun is60(hz:Float?):Boolean=hz!=null && hz.isFinite() && kotlin.math.abs(hz-60f)<=0.5f
    private fun valid(value:String):Boolean=value=="null" ||
        value.toFloatOrNull()?.let { it.isFinite() && it>=0f }==true
    fun snapshot(user:Int,min:String,peak:String):Snapshot?=
        if(user>=0 && valid(min) && valid(peak))Snapshot(user,min,peak) else null
    fun writeArgs(user:Int,key:String,value:String):Array<String> {
        require(user>=0 && key in listOf(MIN,PEAK) && valid(value))
        val prefix=arrayOf("/system/bin/settings","--user",user.toString())
        return if(value=="null")prefix+arrayOf("delete","system",key)
        else prefix+arrayOf("put","system",key,value)
    }
}
