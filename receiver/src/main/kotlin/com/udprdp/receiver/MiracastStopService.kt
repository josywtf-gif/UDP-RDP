package com.udprdp.receiver

import android.os.Process
import java.util.concurrent.TimeUnit

/** Shizuku user service: deliberately exposes only this fixed TCL operation.
 * Never accepts shell text, arbitrary package names, or network requests. */
class MiracastStopService:IMiracastStop.Stub() {
    override fun stopTclMiracast():String {
        if(Process.myUid()!=2000 && Process.myUid()!=0) return "shell_uid_required"
        return try {
            val p=ProcessBuilder("/system/bin/am","force-stop","--user","current","com.tcl.miracast")
                .redirectErrorStream(true).start()
            try {
                if(!p.waitFor(1500,TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly()
                    "shell_timeout"
                } else {
                    val message=p.inputStream.bufferedReader().use { it.readText() }.trim()
                    if(p.exitValue()==0 && message.isEmpty()) "ok:force_stop_tcl"
                    else "shell_exit:"+p.exitValue()
                }
            } finally { p.destroy() }
        } catch(e:Exception) { "shell:"+e.javaClass.simpleName }
    }
    override fun destroy() { System.exit(0) }
}
