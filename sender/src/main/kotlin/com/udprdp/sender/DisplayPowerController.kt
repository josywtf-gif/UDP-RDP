package com.udprdp.sender

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import com.udprdp.common.ConsoleDisplayProfile
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

/** Main-thread state with a serialized worker for privileged display operations.
 * Display geometry is applied once, before MediaProjection starts. */
internal class DisplayPowerController(context:Context, private val onApplied:(Boolean)->Unit, private val onError:(String)->Unit) {
    companion object {
        fun authorized():Boolean = Build.VERSION.SDK_INT>=35 && runCatching {
            Shizuku.pingBinder() && !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }
    private val app=context.applicationContext
    private val main=Handler(Looper.getMainLooper())
    private val manager=app.getSystemService(DisplayManager::class.java)
    private val worker=Executors.newSingleThreadExecutor { task -> Thread(task,"console-display") }
    private val token=Binder()
    private val args=Shizuku.UserServiceArgs(ComponentName(app,DisplayPowerService::class.java))
        .daemon(true).processNameSuffix("display_power").version(2)
    private var remote:IDisplayPowerService?=null
    private var bound=false
    private var closed=false
    private var ready=false
    private var wanted=false
    private var applied=false
    private var busy=false
    private var lastState=Display.STATE_UNKNOWN
    private var lastOffMs=0L
    private var requestedShort=0
    private var profile:ConsoleDisplayProfile?=null
    private var prepared:((ConsoleDisplayProfile)->Unit)?=null
    private var stableSamples=0
    private var verifyUntil=0L
    private val timeout=Runnable { if(!closed && remote==null)fail("Shizuku не подключился. Режим консоли отменён.") }
    private val verify=object:Runnable {
        override fun run() {
            if(closed)return
            val p=profile ?: return
            val metrics=DisplayMetrics()
            @Suppress("DEPRECATION")
            manager.getDisplay(Display.DEFAULT_DISPLAY)?.getRealMetrics(metrics)
            if(metrics.widthPixels==p.width && metrics.heightPixels==p.height && metrics.densityDpi==p.density)stableSamples++ else stableSamples=0
            if(stableSamples>=2) {
                ready=true
                val callback=prepared;prepared=null
                callback?.invoke(p)
                reconcile()
            } else if(SystemClock.elapsedRealtime()<verifyUntil)main.postDelayed(this,150L)
            else fail("Смартфон не применил выбранные разрешение, DPI или ориентацию. Режим консоли отменён.")
        }
    }
    private val reapply=Runnable {
        if(!closed && ready && wanted && applied && !busy && manager.getDisplay(Display.DEFAULT_DISPLAY)?.state==Display.STATE_ON) {
            applied=false;reconcile()
        }
    }
    private val displayListener=object:DisplayManager.DisplayListener {
        override fun onDisplayAdded(id:Int)=Unit
        override fun onDisplayRemoved(id:Int)=Unit
        override fun onDisplayChanged(id:Int) {
            if(id!=Display.DEFAULT_DISPLAY || closed)return
            val state=manager.getDisplay(id)?.state ?: Display.STATE_UNKNOWN
            val wasOff=lastState==Display.STATE_OFF || lastState==Display.STATE_DOZE || lastState==Display.STATE_DOZE_SUSPEND
            lastState=state
            if(ready && wanted && wasOff && state==Display.STATE_ON) {
                main.removeCallbacks(reapply)
                main.postDelayed(reapply,(1000L-(SystemClock.elapsedRealtime()-lastOffMs)).coerceAtLeast(150L))
            }
        }
    }
    private val connection=object:ServiceConnection {
        override fun onServiceConnected(name:ComponentName,binder:IBinder) {
            if(closed || remote!=null)return
            main.removeCallbacks(timeout)
            val service=IDisplayPowerService.Stub.asInterface(binder)
            remote=service
            val short=requestedShort
            worker.execute {
                val error=runCatching { service.prepareConsole(token,short) }.getOrElse { "Не удалось применить режим консоли через Shizuku" }
                main.post {
                    if(!closed) {
                        if(error.isNotEmpty())fail(error)
                        else { stableSamples=0;verifyUntil=SystemClock.elapsedRealtime()+5000L;main.post(verify) }
                    }
                }
            }
        }
        override fun onServiceDisconnected(name:ComponentName) {
            if(!closed)fail("Связь с Shizuku потеряна. Режим консоли завершён.")
        }
    }
    fun prepare(shortEdge:Int,onReady:(ConsoleDisplayProfile)->Unit) {
        if(closed || bound)return
        if(!authorized()){fail("Для режима консоли запустите Shizuku и предоставьте разрешение.");return}
        profile=runCatching { ConsoleDisplayProfile.fromShortEdge(shortEdge) }.getOrNull()
        if(profile==null){fail("Неизвестное разрешение режима консоли");return}
        requestedShort=shortEdge;prepared=onReady
        try {
            lastState=manager.getDisplay(Display.DEFAULT_DISPLAY)?.state ?: Display.STATE_UNKNOWN
            manager.registerDisplayListener(displayListener,main)
            bound=true
            Shizuku.bindUserService(args,connection)
            main.postDelayed(timeout,5000L)
        } catch(_:Exception) { fail("Не удалось подключить управление дисплеем через Shizuku.") }
    }
    fun setEnabled(enabled:Boolean) {
        if(closed || wanted==enabled)return
        wanted=enabled
        if(!enabled)main.removeCallbacks(reapply)
        reconcile()
    }
    private fun reconcile() {
        val service=remote ?: return
        if(closed || !ready || busy || applied==wanted)return
        val off=wanted
        busy=true
        worker.execute {
            val ok=runCatching { service.setScreenOff(token,off) }.getOrDefault(false)
            main.post {
                if(!closed) {
                    busy=false
                    if(!ok)fail(if(off)"Устройство отклонило отключение экрана." else "Не удалось восстановить экран.")
                    else {
                        applied=off
                        if(off)lastOffMs=SystemClock.elapsedRealtime()
                        onApplied(off);reconcile()
                    }
                }
            }
        }
    }
    private fun fail(message:String) {
        close();onError(message)
    }
    fun close(onRestored:((Boolean)->Unit)?=null) {
        if(closed){onRestored?.invoke(false);return}
        closed=true;wanted=false;ready=false;prepared=null
        main.removeCallbacks(timeout);main.removeCallbacks(reapply);main.removeCallbacks(verify)
        runCatching { manager.unregisterDisplayListener(displayListener) }
        val service=remote
        val remove=bound
        remote=null
        worker.execute {
            val restored=if(service!=null) {
                val first=runCatching { service.restoreConsole(token) }.getOrDefault(false)
                first || runCatching { service.restoreConsole(token) }.getOrDefault(false)
            } else !remove
            if(!restored)android.util.Log.e("UDP-RDP","Console restore failed; retry on UserService destroy")
            if(remove)runCatching { Shizuku.unbindUserService(args,connection,true) }
            if(onRestored!=null)main.post { onRestored(restored) }
        }
        worker.shutdown()
    }
}
