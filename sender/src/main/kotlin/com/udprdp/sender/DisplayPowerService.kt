package com.udprdp.sender

import android.os.IBinder
import android.content.ComponentName
import android.util.Log
import com.udprdp.common.ConsoleDisplayProfile
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** Privileged Shizuku service. Only fixed display commands are exposed.
 * Original overrides (including rotation mode) are retained until cleanup. */
class DisplayPowerService : IDisplayPowerService.Stub() {
    private data class Snapshot(val size:String,val density:String,val rotation:List<String>,val fixed:String,val ignoreOrientation:String?)
    private var owner:IBinder?=null
    private var original:Snapshot?=null
    private data class Brightness(val level:String,val mode:String,val timeout:String)
    private var brightness:Brightness?=null
    private var dimmed=false
    private data class Home(val user:Int,val previous:String,val console:String)
    private var home:Home?=null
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
    private fun readSetting(key:String)=command("/system/bin/settings","--user","current","get","system",key)
    private fun writeSetting(key:String,value:String):Boolean =
        if(value=="null")command("/system/bin/settings","--user","current","delete","system",key)!=null
        else command("/system/bin/settings","--user","current","put","system",key,value)!=null
    private fun snapshotBrightness():Brightness? {
        val level=readSetting("screen_brightness") ?: return null
        val mode=readSetting("screen_brightness_mode") ?: return null
        val timeout=readSetting("screen_off_timeout") ?: return null
        if(level!="null" && (level.toIntOrNull() ?: -1)<0)return null
        if(mode!="null" && mode !in setOf("0","1"))return null
        if(timeout!="null" && (timeout.toLongOrNull() ?: -1L)<0L)return null
        return Brightness(level,mode,timeout)
    }

    private fun currentHome(user:Int):String? {
        val result=command("/system/bin/cmd","package","resolve-activity","--brief","--user",user.toString(),
            "-a","android.intent.action.MAIN","-c","android.intent.category.HOME") ?: return null
        return result.lineSequence().mapNotNull { ComponentName.unflattenFromString(it.trim()) }
            .lastOrNull()?.packageName?.takeUnless { it=="android" }
    }
    private fun setHome(user:Int,pkg:String):Boolean {
        // Flag 1 keeps the affected app alive while changing the HOME role.
        command("/system/bin/cmd","role","add-role-holder","--user",user.toString(),"android.app.role.HOME",pkg,"1")
        return currentHome(user)==pkg
    }
    private fun restoreHome():Boolean {
        val saved=home ?: return true
        val current=currentHome(saved.user)
        val restored=when {
            current==saved.previous -> true
            current!=null && current!=saved.console -> true // user chose another launcher
            else -> setHome(saved.user,saved.previous)
        }
        if(restored)home=null else Log.e("UDP-RDP","Unable to restore previous home launcher")
        return restored
    }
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

    @Synchronized override fun prepareConsole(token:IBinder,shortEdge:Int,user:Int,consolePackage:String):String {
        if(original!=null || owner!=null || home!=null)return "Уже существует активный режим консоли"
        val previousHome=currentHome(user) ?: return "Сначала выберите обычный домашний экран Android"
        if(previousHome==consolePackage)return "Сначала восстановите обычный лаунчер в настройках Android"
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
        val ignoreOrientation=wm("get-ignore-orientation-request")?.let { Regex("ignoreOrientationRequest (true|false)").find(it)?.groupValues?.get(1) }
        val originalBrightness=snapshotBrightness() ?: return "Не удалось прочитать настройки яркости"
        if(!acquire(token))return "Не удалось связать режим консоли с трансляцией"
        brightness=originalBrightness
        original=Snapshot(overrideSize ?: "reset",overrideDpi ?: "reset",rotationArgs,fixed,ignoreOrientation)
        val native=physical.split('x').map { it.toInt() }
        val portrait=native[0]<native[1]
        val size=if(portrait)"${profile.height}x${profile.width}" else "${profile.width}x${profile.height}"
        val angle=if(portrait)"1" else "0"
        // Fix display rotation before geometry and HOME are changed, not afterwards.
        val ok=(ignoreOrientation!="true" || wm("set-ignore-orientation-request","false")!=null) &&
            wm("fixed-to-user-rotation","enabled")!=null && wm("user-rotation","lock",angle)!=null &&
            wm("size",size)!=null && wm("density",profile.density.toString())!=null
        if(!ok) {
            if(restoreAll())clearOwner()
            return "Прошивка отклонила параметры консольного дисплея"
        }
        home=Home(user,previousHome,consolePackage)
        if(!setHome(user,consolePackage) || wm("user-rotation","lock",angle)==null) {
            if(restoreAll())clearOwner()
            return "Android не разрешил назначить UDP-RDP домашним экраном"
        }
        return ""
    }

    private fun restoreBrightness():Boolean {
        val saved=brightness ?: return true
        if(!dimmed)return true
        val level=writeSetting("screen_brightness",saved.level)
        val mode=writeSetting("screen_brightness_mode",saved.mode)
        val timeout=writeSetting("screen_off_timeout",saved.timeout)
        val ok=level && mode && timeout
        if(ok)dimmed=false
        return ok
    }
    private fun restoreAll():Boolean {
        val homeOk=restoreHome()
        val displayOk=restoreBrightness()
        val snapshot=original ?: return homeOk && displayOk
        // Do not short circuit: attempt each independent restoration.
        val sizeOk=wm("size",snapshot.size)!=null
        val dpiOk=wm("density",snapshot.density)!=null
        val ignoreOk=snapshot.ignoreOrientation==null || wm("set-ignore-orientation-request",snapshot.ignoreOrientation)!=null
        val fixedOk=wm("fixed-to-user-rotation",snapshot.fixed)!=null
        val rotationOk=wm("user-rotation",*snapshot.rotation.toTypedArray())!=null
        val sizeRestored=wm("size")?.let { value(it,"Override size:") ?: "reset" }==snapshot.size
        val densityRestored=wm("density")?.let { value(it,"Override density:") ?: "reset" }==snapshot.density
        if(sizeOk && dpiOk && ignoreOk && fixedOk && rotationOk && sizeRestored && densityRestored)original=null
        else Log.e("UDP-RDP","Console display restoration incomplete")
        return homeOk && displayOk && original==null
    }

    @Synchronized override fun setDimmed(token:IBinder,enabled:Boolean):Boolean {
        if(owner!=token || original==null || brightness==null)return false
        if(!enabled)return restoreBrightness()
        if(dimmed)return true
        dimmed=true
        // Keep the display interactive; avoid automatic sleep during game sessions.
        val ok=writeSetting("screen_brightness_mode","0") &&
            writeSetting("screen_brightness","5") &&
            writeSetting("screen_off_timeout","2147483647")
        if(!ok)restoreBrightness()
        return ok
    }
    @Synchronized override fun restoreConsole(token:IBinder):Boolean {
        if(owner!=null && owner!=token)return false
        val ok=restoreAll()
        if(ok){brightness=null;clearOwner()}
        return ok
    }
    @Synchronized override fun destroy() {
        if(!restoreAll())restoreAll()
        clearOwner();exitProcess(0)
    }
}
