package com.udprdp.sender

import android.os.IBinder
import android.util.Log
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku UserService, running as shell/root, not an Android component.
 * Exposes only power control of the physical default display, never arbitrary commands.
 */
class DisplayPowerService : IDisplayPowerService.Stub() {
    private var owner:IBinder?=null
    private var needsRestore=false
    private val death=IBinder.DeathRecipient {
        synchronized(this) { restore(); clearOwner() }
        exitProcess(0)
    }

    private fun command(action:String):Boolean {
        return try {
            val p=ProcessBuilder("/system/bin/cmd","display",action,"0").redirectErrorStream(true).start()
            if(!p.waitFor(3,TimeUnit.SECONDS)) {
                p.destroyForcibly()
                false
            } else {
                val detail=p.inputStream.bufferedReader().use { it.readText() }
                if(p.exitValue()!=0)Log.w("UDP-RDP","Display power "+action+": "+detail.take(256))
                p.exitValue()==0
            }
        } catch(e:Exception) {
            Log.w("UDP-RDP","Display power "+action,e);false
        }
    }

    private fun restore():Boolean {
        if(!needsRestore)return true
        // Android's power-reset clears the temporary override. Some builds
        // expose power-on instead; try it only if reset fails.
        val ok=command("power-reset") || command("power-on")
        if(ok)needsRestore=false
        return ok
    }

    private fun clearOwner() {
        owner?.let { runCatching { it.unlinkToDeath(death,0) } }
        owner=null
    }

    @Synchronized override fun setScreenOff(token:IBinder,off:Boolean):Boolean {
        if(owner!=null && owner!=token)return false
        if(!off) {
            val ok=restore()
            if(ok)clearOwner()
            return ok
        }
        if(owner==null) {
            try { token.linkToDeath(death,0);owner=token }
            catch(e:Exception) { return false }
        }
        needsRestore=true
        val ok=command("power-off")
        if(!ok) {
            if(restore())clearOwner()
        }
        return ok
    }

    @Synchronized override fun destroy() {
        restore();clearOwner()
        exitProcess(0)
    }
}
