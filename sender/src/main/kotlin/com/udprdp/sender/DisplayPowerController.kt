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
import android.view.Display
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

/**
 * All state is main-thread confined. Only the opt-in display commands run on
 * a dedicated worker; no capture, codec, packet or gamepad event processing.
 */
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
    private val worker=Executors.newSingleThreadExecutor { task -> Thread(task,"display-power") }
    private val token=Binder()
    private val args=Shizuku.UserServiceArgs(ComponentName(app,DisplayPowerService::class.java))
        .daemon(true).processNameSuffix("display_power").version(1)
    private var remote:IDisplayPowerService?=null
    private var bound=false
    private var closed=false
    private var wanted=false
    private var applied=false
    private var busy=false
    private var lastState=Display.STATE_UNKNOWN
    private var lastOffMs=0L
    private val timeout=Runnable { if(!closed && remote==null)fail("Shizuku не подключился. Экран не отключён.") }
    private val reapply=Runnable {
        if(!closed && wanted && applied && !busy && manager.getDisplay(Display.DEFAULT_DISPLAY)?.state==Display.STATE_ON) {
            applied=false
            reconcile()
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
            // Reassert only on a real OFF -> ON transition, not every input.
            if(wanted && wasOff && state==Display.STATE_ON) {
                main.removeCallbacks(reapply)
                main.postDelayed(reapply,(1000L-(SystemClock.elapsedRealtime()-lastOffMs)).coerceAtLeast(150L))
            }
        }
    }
    private val connection=object:ServiceConnection {
        override fun onServiceConnected(name:ComponentName,binder:IBinder) {
            if(closed)return
            main.removeCallbacks(timeout)
            remote=IDisplayPowerService.Stub.asInterface(binder)
            reconcile()
        }
        override fun onServiceDisconnected(name:ComponentName) {
            if(!closed)fail("Связь с Shizuku потеряна. При необходимости остановите трансляцию на ТВ.")
        }
    }

    fun setEnabled(enabled:Boolean) {
        if(closed || wanted==enabled)return
        wanted=enabled
        if(enabled && !bound) {
            if(!authorized()) {
                fail("Для отключения экрана запустите Shizuku и предоставьте разрешение.")
                return
            }
            try {
                lastState=manager.getDisplay(Display.DEFAULT_DISPLAY)?.state ?: Display.STATE_UNKNOWN
                manager.registerDisplayListener(displayListener,main)
                bound=true
                Shizuku.bindUserService(args,connection)
                main.postDelayed(timeout,5000L)
            } catch(e:Exception) {
                fail("Не удалось подключить управление экраном через Shizuku.")
            }
        } else {
            if(!enabled)main.removeCallbacks(reapply)
            reconcile()
        }
    }

    private fun reconcile() {
        val service=remote ?: return
        if(closed || busy || applied==wanted)return
        val off=wanted
        busy=true
        worker.execute {
            val ok=runCatching { service.setScreenOff(token,off) }.getOrDefault(false)
            main.post {
                if(!closed) {
                    busy=false
                    if(!ok)fail(if(off)"Устройство отклонило отключение экрана." else "Не удалось восстановить экран. Используйте кнопку питания.")
                    else {
                        applied=off
                        if(off)lastOffMs=SystemClock.elapsedRealtime()
                        onApplied(off)
                        reconcile()
                    }
                }
            }
        }
    }

    private fun fail(message:String) {
        close()
        onError(message)
    }

    fun close() {
        if(closed)return
        closed=true;wanted=false
        main.removeCallbacks(timeout);main.removeCallbacks(reapply)
        runCatching { manager.unregisterDisplayListener(displayListener) }
        val service=remote
        val remove=bound
        remote=null
        // Serialized after any pending OFF command. The UserService also
        // restores on explicit destroy or when the sender process dies.
        worker.execute {
            if(service!=null)runCatching { service.setScreenOff(token,false) }
            if(remove)runCatching { Shizuku.unbindUserService(args,connection,true) }
        }
        worker.shutdown()
    }
}
