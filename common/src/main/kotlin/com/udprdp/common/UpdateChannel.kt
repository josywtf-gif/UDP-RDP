package com.udprdp.common

/** The displayed patch and Android's monotonic install code are independent. */
internal object UpdateChannel {
    const val REPOSITORY="josywtf-gif/UDP-RDP"
    fun assetUrl(tag:String,asset:String)="https://github.com/$REPOSITORY/releases/download/$tag/$asset"
    private val version=Regex("1\\.0\\.(\\d+)(?:-beta\\.(\\d+))?")
    private val marker=Regex("<!-- udp-rdp-versionCode: (\\d+) -->")
    data class Release(val tag:String,val name:String,val code:Long,val beta:Boolean)
    fun isBeta(name:String)=version.matchEntire(name)?.groupValues?.get(2)?.isNotEmpty()==true
    fun parse(tag:String,prerelease:Boolean,draft:Boolean,body:String):Release? {
        if(draft || !tag.startsWith("v"))return null
        val name=tag.substring(1)
        val match=version.matchEntire(name) ?: return null
        val beta=match.groupValues[2].isNotEmpty()
        if(beta!=prerelease)return null
        val metadata=marker.findAll(body).toList()
        if(metadata.size>1)return null
        val code=if(metadata.isEmpty()){
            if(beta)return null
            match.groupValues[1].toLongOrNull()
        }else metadata.single().groupValues[1].toLongOrNull()
        if(code==null || code !in 1L..2_100_000_000L)return null
        if(beta && match.groupValues[2].toLongOrNull()!=code)return null
        return Release(tag,name,code,beta)
    }
}
