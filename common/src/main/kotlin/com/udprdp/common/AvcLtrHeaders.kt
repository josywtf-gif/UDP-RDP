package com.udprdp.common

import java.nio.ByteBuffer

/** Deliberately narrow AVC reference proof for negotiated LTR recovery.
 * Only progressive, POC type 2, two DPB references, single active L0 and
 * single-slice IDR/P pictures. Unknown syntax never authorizes recovery.
 * Reads bounded headers; does not copy the coded picture or inspect pixels. */
internal class AvcLtrHeaders private constructor(private val sps:Sps,private val pps:Pps) {
    private data class Sps(val id:Int,val bits:Int)
    private data class Pps(val id:Int,val sps:Int)
    data class Picture(val idr:Boolean,val num:Int,val modulus:Int,val marksZero:Boolean,val usesZero:Boolean,val changesReference:Boolean)
    private class Bits(private val b:ByteBuffer,private var pos:Int,private val end:Int) {
        private var byte=0;private var left=0;private var zeros=0;private var read=0
        fun bit():Int {
            if(left==0) {
                require(pos<end && read++<256)
                var v=b.get(pos++).toInt() and 255
                if(zeros>=2 && v==3){require(pos<end);v=b.get(pos++).toInt() and 255;zeros=0}
                zeros=if(v==0)zeros+1 else 0
                byte=v;left=8
            }
            return (byte shr --left) and 1
        }
        fun n(count:Int):Int {var v=0;repeat(count){v=(v shl 1) or bit()};return v}
        fun ue():Int {var z=0;while(bit()==0){require(++z<=20)};return (1 shl z)-1+n(z)}
        fun se():Int {val u=ue();return if(u and 1==1)(u+1)/2 else -u/2}
    }
    companion object {
        private fun nals(data:ByteBuffer,read:(Int,Int,Int)->Unit) {
            val end=data.limit();val start=data.position()
            fun prefix(i:Int):Int=when {
                i+4<=end && data.getInt(i)==1 ->4
                i+3<=end && data.get(i)==0.toByte() && data.get(i+1)==0.toByte() && data.get(i+2)==1.toByte()->3
                else->0
            }
            var i=start;var count=0
            fun emit(from:Int,to:Int) {require(from<to && ++count<=32);val h=data.get(from).toInt() and 255;require(h and 128==0);read(h,from+1,to)}
            if(prefix(i)>0)while(i<end) {
                val k=prefix(i);require(k>0);val from=i+k;i=from
                while(i<end) {
                    // A start code must begin with zero. Skip four bytes only
                    // if none is zero; keep exact checks at every boundary.
                    if(i+4<=end) {
                        val word=data.getInt(i)
                        if(((word-0x01010101) and word.inv() and 0x80808080.toInt())==0){i+=4;continue}
                    }
                    if(prefix(i)>0)break
                    i++
                }
                emit(from,i)
            } else while(i<end) {
                require(end-i>=4)
                val n=data.getInt(i);require(n>0 && n<=end-i-4)
                emit(i+4,i+4+n);i+=4+n
            }
            require(count>0)
        }
        private fun sps(b:Bits):Sps {
            val profile=b.n(8);b.n(8);b.n(8);val id=b.ue()
            require(profile in listOf(66,77,88,100))
            if(profile==100){require(b.ue()==1 && b.ue()==0 && b.ue()==0);b.bit();require(b.bit()==0)}
            val bits=b.ue()+4;require(bits in 4..16)
            require(b.ue()==2 && b.ue()==2 && b.bit()==1) // POC, DPB, allowed gaps
            b.ue();b.ue();require(b.bit()==1)
            return Sps(id,bits)
        }
        private fun pps(b:Bits):Pps {
            val id=b.ue();val sps=b.ue();b.bit()
            require(b.bit()==0 && b.ue()==0 && b.ue()==0) // no field POC/FMO; one L0
            b.ue();require(b.bit()==0);b.n(2)
            b.se();b.se();b.se();b.bit();b.bit();require(b.bit()==0)
            return Pps(id,sps)
        }
        fun from(config:ByteArray):AvcLtrHeaders?=runCatching {
            val data=ByteBuffer.wrap(config);var s:Sps?=null;var p:Pps?=null
            nals(data){h,a,z->when(h and 31){
                7->{require(s==null);s=sps(Bits(data,a,z))}
                8->{require(p==null);p=pps(Bits(data,a,z))}
                else->error("unexpected config NAL")
            }}
            val ss=checkNotNull(s);val pp=checkNotNull(p);require(pp.sps==ss.id)
            AvcLtrHeaders(ss,pp)
        }.getOrNull()
    }
    fun picture(data:ByteBuffer):Picture?=runCatching {
        var result:Picture?=null
        nals(data){h,a,z->
            when(val type=h and 31){
                6,9,12->Unit
                7->require(sps(Bits(data,a,z))==sps)
                8->require(pps(Bits(data,a,z))==pps)
                1,5->{
                    require(result==null && h and 96!=0)
                    val b=Bits(data,a,z);require(b.ue()==0)
                    val kind=b.ue();require(kind<=9 && (kind%5==if(type==5)2 else 0))
                    require(b.ue()==pps.id);val num=b.n(sps.bits)
                    if(type==5){
                        require(num==0);b.ue();b.bit()
                        result=Picture(true,num,1 shl sps.bits,b.bit()==1,false,false)
                    }else{
                        if(b.bit()==1)require(b.ue()==0)
                        val uses=b.bit()==1
                        if(uses)require(b.ue()==2 && b.ue()==0 && b.ue()==3)
                        var mark=false;var changes=false
                        if(b.bit()==1){
                            var end=false
                            repeat(8){
                                if(!end)when(b.ue()){
                                    0->end=true
                                    1->{b.ue();changes=true}
                                    2->{b.ue();changes=true}
                                    3->{b.ue();b.ue();changes=true}
                                    4->{if(b.ue()!=1)changes=true}
                                    5->changes=true
                                    6->{require(!mark && b.ue()==0);mark=true}
                                    else->error("unsupported MMCO")
                                }
                            }
                            require(end)
                        }
                        result=Picture(false,num,1 shl sps.bits,mark,uses,changes)
                    }
                }
                else->error("unsupported NAL "+type)
            }
        }
        checkNotNull(result)
    }.getOrNull()
}
