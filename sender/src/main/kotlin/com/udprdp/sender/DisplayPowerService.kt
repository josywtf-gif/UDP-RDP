package com.udprdp.sender

import android.os.IBinder
import android.util.Log
import com.udprdp.common.ConsoleDisplayProfile
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** Privileged Shizuku service. Only fixed display commands are exposed.
 * Original overrides (including rotation mode) are retained until cleanup. */
class DisplayPowerService : IDisplayPowerService.Stub() {
    private data class Snapshot(val size:String,val density:String,val rotation:List<String>,val fixed:String)
    private var owner:IBinder?=null
    private var original:Snapshot?=null
    private var needsRestore=false
    private val death=IBinder.DeathRecipient {
        synchronized(this) {
            if(!restoreAll())restoreAll()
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
    private fun power(action:String):Boolean=command("/system/bin/cmd","display",action,"0")!=null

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

    @Synchronized override fun prepareConsole(token:IBinder,shortEdge:Int):String {
        if(original!=null || owner!=null)return "Уже существует активный режим консоли"
        val profile=runCatching { ConsoleDisplayProfile.fromShortEdge(shortEdge) }.getOrNull()
            ?:return "Неизвестный профиль консоли"
        // Validate every snapshot before making any system changes.
        val sizes=wm("size") ?: return "Не удалось прочитать разрешение"
        val densities=wm("density") ?: return "Не удалось прочитать DPI"
        val rotation=wm("user-rotation") ?: return "Не удалось прочитать поворот"
        val fixed=wm("fixed-to-user-rotation") ?: return "Не удалось прочитать режим ориентации"
        val sizePattern=Regex("[0-9]+x[0-9]+")
        val physical=value(sizes,"Physical size:")?.takeIf { sizePattern.matches(it) }
            ?:return "Неподдерживаемый формат разрешения"
        val overrideSize=value(sizes,"Override size:")
        if(overrideSize!=null && !sizePattern.matches(overrideSize))return "Неподдерживаемое исходное разрешение"
        val physicalDpi=value(densities,"Physical density:")?.toIntOrNull()
        if(physicalDpi==null || physicalDpi<=0)return "Неподдерживаемый DPI"
        val overrideDpi=value(densities,"Override density:")
        if(overrideDpi!=null && (overrideDpi.toIntOrNull() ?: 0)<=0)return "Неподдерживаемый исходный DPI"
        val rotationArgs=rotation.split(Regex("\\s+"))
        if(rotation!="free" && !(rotationArgs.size==2 && rotationArgs[0]=="lock" && (rotationArgs[1].toIntOrNull() ?: -1) in 0..3))return "Неподдерживаемый режим поворота"
        if(fixed !in setOf("default","disabled","enabled","enabled_if_no_auto_rotation"))return "Неподдерживаемая настройка ориентации"
        if(!acquire(token))return "Не удалось связать режим консоли с трансляцией"
        original=Snapshot(overrideSize ?: "reset",overrideDpi ?: "reset",rotationArgs,fixed)
        val native=physical.split('x').map { it.toInt() }
        val portrait=native[0]<native[1]
        val size=if(portrait)"${profile.height}x${profile.width}" else "${profile.width}x${profile.height}"
        val angle=if(portrait)"1" else "0"
        val ok=wm("size",size)!=null && wm("density",profile.density.toString())!=null &&
            wm("user-rotation","lock",angle)!=null && wm("fixed-to-user-rotation","enabled")!=null
        if(!ok) {
            if(restoreAll())clearOwner()
            return "Прошивка отклонила параметры консольного дисплея"
        }
        return ""
    }

    private fun restorePower():Boolean {
        if(!needsRestore)return true
        val ok=power("power-reset") || power("power-on")
        if(ok)needsRestore=false
        return ok
    }
    private fun restoreAll():Boolean {
        val displayOk=restorePower()
        val snapshot=original ?: return displayOk
        // Do not short circuit: attempt each independent restoration.
        val sizeOk=wm("size",snapshot.size)!=null
        val dpiOk=wm("density",snapshot.density)!=null
        val fixedOk=wm("fixed-to-user-rotation",snapshot.fixed)!=null
        val rotationOk=wm("user-rotation",*snapshot.rotation.toTypedArray())!=null
        val sizeRestored=wm("size")?.let { value(it,"Override size:") ?: "reset" }==snapshot.size
        val densityRestored=wm("density")?.let { value(it,"Override density:") ?: "reset" }==snapshot.density
        if(sizeOk && dpiOk && fixedOk && rotationOk && sizeRestored && densityRestored)original=null
        else Log.e("UDP-RDP","Console display restoration incomplete")
        return displayOk && original==null
    }

    @Synchronized override fun setScreenOff(token:IBinder,off:Boolean):Boolean {
        if(owner!=token || original==null)return false
        if(!off)return restorePower()
        needsRestore=true
        val ok=power("power-off")
        if(!ok)restorePower()
        return ok
    }
    @Synchronized override fun restoreConsole(token:IBinder):Boolean {
        if(owner!=null && owner!=token)return false
        val ok=restoreAll()
        if(ok)clearOwner()
        return ok
    }
    @Synchronized override fun destroy() {
        if(!restoreAll())restoreAll()
        clearOwner();exitProcess(0)
    }
}
