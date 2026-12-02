package com.udprdp.sender

import android.os.IBinder
import android.util.Log
import com.udprdp.common.DisplayFitProfile
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** Privileged service: session-scoped geometry and refresh-rate overrides. */
class DisplayPowerService : IDisplayPowerService.Stub() {
    private data class Snapshot(val size:String?,val density:String?,val min:String,val peak:String)
    private var owner:IBinder?=null
    private var original:Snapshot?=null
    private val death=IBinder.DeathRecipient {
        synchronized(this) {
            if(!restore())restore()
            clearOwner()
        }
        exitProcess(0)
    }
    private fun command(vararg args:String):String? = try {
        val p=ProcessBuilder(*args).redirectErrorStream(true).start()
        if(!p.waitFor(3,TimeUnit.SECONDS)) {
            p.destroyForcibly();null
        } else {
            val result=p.inputStream.bufferedReader().use { it.readText().trim() }
            if(p.exitValue()!=0 || result.startsWith("Error",true) || result.startsWith("Exception",true)) {
                Log.w("UDP-RDP","Display command: "+args.joinToString(" ")+": "+result.take(256));null
            } else result
        }
    } catch(e:Exception) {
        Log.w("UDP-RDP","Display command failed",e);null
    }
    private fun wm(vararg args:String):String?=command("/system/bin/wm",*args)
    private fun setting(vararg args:String):String?=command("/system/bin/settings","--user","current",*args)
    private fun readRate(key:String)=setting("get","system",key)
    private fun writeRate(key:String,value:String)=if(value=="null")setting("delete","system",key)!=null else setting("put","system",key,value)!=null
    private fun acquire(token:IBinder):Boolean {
        if(owner!=null)return owner==token
        return try { token.linkToDeath(death,0);owner=token;true } catch(_:Exception){false}
    }
    private fun clearOwner() {
        owner?.let { runCatching { it.unlinkToDeath(death,0) } }
        owner=null
    }
    private fun value(output:String,prefix:String):String? =
        output.lineSequence().firstOrNull { it.trim().startsWith(prefix) }?.substringAfter(':')?.trim()

    @Synchronized override fun prepareDisplay(token:IBinder,shortEdge:Int,refreshRate:Float):String {
        if(original!=null || owner!=null)return "Уже существует активная настройка дисплея"
        if(!refreshRate.isFinite() || refreshRate !in 20f..240f)return "Недопустимая частота дисплея"
        val min=readRate("min_refresh_rate") ?: return "Не удалось прочитать минимальную частоту"
        val peak=readRate("peak_refresh_rate") ?: return "Не удалось прочитать максимальную частоту"
        var size:String?=null
        var density:String?=null
        var targetSize:String?=null
        var targetDpi:String?=null
        if(shortEdge!=0) {
            val profile=runCatching { DisplayFitProfile.fromShortEdge(shortEdge) }.getOrNull()
                ?:return "Неизвестный профиль разрешения"
            val sizes=wm("size") ?: return "Не удалось прочитать разрешение"
            val densities=wm("density") ?: return "Не удалось прочитать DPI"
            val sizePattern=Regex("[0-9]+x[0-9]+")
            val physical=value(sizes,"Physical size:")?.takeIf { sizePattern.matches(it) }
                ?:return "Неподдерживаемый формат разрешения"
            val overrideSize=value(sizes,"Override size:")
            if(overrideSize!=null && !sizePattern.matches(overrideSize))return "Неподдерживаемое исходное разрешение"
            val physicalDpi=value(densities,"Physical density:")?.toIntOrNull()
            if(physicalDpi==null || physicalDpi<=0)return "Неподдерживаемый DPI"
            val overrideDpi=value(densities,"Override density:")
            if(overrideDpi!=null && (overrideDpi.toIntOrNull() ?: 0)<=0)return "Неподдерживаемый исходный DPI"
            val native=physical.split('x').map { it.toIntOrNull() ?: 0 }
            if(native.size!=2 || native.any { it<=0 })return "Неподдерживаемое физическое разрешение"
            size=overrideSize ?: "reset";density=overrideDpi ?: "reset"
            targetSize=profile.naturalSize(native[0],native[1]).takeIf { it!=(overrideSize ?: physical) }
            targetDpi=profile.density.toString().takeIf { it!=(overrideDpi ?: physicalDpi.toString()) }
        }
        if(!acquire(token))return "Не удалось связать настройки дисплея с трансляцией"
        original=Snapshot(size,density,min,peak)
        val geometryOk=(targetSize==null || wm("size",targetSize)!=null) &&
            (targetDpi==null || wm("density",targetDpi)!=null)
        val rate=refreshRate.toString()
        val rateOk=geometryOk && writeRate("min_refresh_rate",rate) && writeRate("peak_refresh_rate",rate)
        if(!rateOk) {
            if(restore())clearOwner()
            return "Прошивка отклонила параметры дисплея"
        }
        return ""
    }
    private fun restore():Boolean {
        val snapshot=original ?: return true
        val sizeOk=snapshot.size?.let { wm("size",it)!=null } ?: true
        val dpiOk=snapshot.density?.let { wm("density",it)!=null } ?: true
        val minOk=writeRate("min_refresh_rate",snapshot.min)
        val peakOk=writeRate("peak_refresh_rate",snapshot.peak)
        val sizeRestored=snapshot.size==null || wm("size")?.let { value(it,"Override size:") ?: "reset" }==snapshot.size
        val densityRestored=snapshot.density==null || wm("density")?.let { value(it,"Override density:") ?: "reset" }==snapshot.density
        if(sizeOk && dpiOk && minOk && peakOk && sizeRestored && densityRestored &&
            readRate("min_refresh_rate")==snapshot.min && readRate("peak_refresh_rate")==snapshot.peak)original=null
        else Log.e("UDP-RDP","Display restoration incomplete")
        return original==null
    }
    @Synchronized override fun restoreDisplay(token:IBinder):Boolean {
        if(owner!=null && owner!=token)return false
        val ok=restore()
        if(ok)clearOwner()
        return ok
    }
    @Synchronized override fun destroy() {
        if(!restore())restore()
        clearOwner();exitProcess(0)
    }
}
