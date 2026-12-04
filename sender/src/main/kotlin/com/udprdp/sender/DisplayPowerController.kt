package com.udprdp.sender

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import com.udprdp.common.DisplayFitProfile
import com.udprdp.common.DisplayRefreshPolicy
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

/** Apply display geometry once, before capture, and restore it on every exit. */
internal class DisplayPowerController(context:Context, private val onError:(String)->Unit) {
    companion object {
        @Volatile var restoring=false; private set
        fun authorized():Boolean = runCatching {
            Shizuku.pingBinder() && !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }
    private val app=context.applicationContext
    private val main=Handler(Looper.getMainLooper())
    private val manager=app.getSystemService(DisplayManager::class.java)
    private val worker=Executors.newSingleThreadExecutor { task -> Thread(task,"display-fit") }
    private val token=Binder()
    private val args=Shizuku.UserServiceArgs(ComponentName(app,DisplayPowerService::class.java))
        .daemon(true).processNameSuffix("display_power").version(11)
    private var remote:IDisplayPowerService?=null
    private var bound=false
    private var closed=false
    private var failed=false
    private var requestedShort=0
    private var requestedRefresh=false
    private var profile:DisplayFitProfile?=null
    private var prepared:((DisplayFitProfile?)->Unit)?=null
    private var stableSamples=0
    private var verifyUntil=0L
    private val timeout=Runnable { if(!closed && remote==null)fail("Shizuku не подключился. Настройка дисплея отменена.") }
    private val verify=object:Runnable {
        override fun run() {
            if(closed || failed)return
            val p=profile
            val display=manager.getDisplay(Display.DEFAULT_DISPLAY)
            val metrics=DisplayMetrics()
            @Suppress("DEPRECATION")
            display?.getRealMetrics(metrics)
            val geometryOk=p==null || p.matches(metrics.widthPixels,metrics.heightPixels,metrics.densityDpi)
            val refreshOk=!requestedRefresh || (DisplayRefreshPolicy.is60(display?.refreshRate) && DisplayRefreshPolicy.is60(display?.mode?.refreshRate))
            if(geometryOk && refreshOk)stableSamples++ else stableSamples=0
            if(stableSamples>=2) {
                val callback=prepared;prepared=null
                callback?.invoke(p)
            } else if(SystemClock.elapsedRealtime()<verifyUntil)main.postDelayed(this,150L)
            else fail(if(!refreshOk)"Прошивка не установила 60 Гц. Настройки будут восстановлены." else "Смартфон не применил выбранные разрешение или DPI.")
        }
    }
    private val connection=object:ServiceConnection {
        override fun onServiceConnected(name:ComponentName,binder:IBinder) {
            if(closed || failed || remote!=null)return
            main.removeCallbacks(timeout)
            val service=IDisplayPowerService.Stub.asInterface(binder)
            remote=service
            val short=requestedShort
            val limit=requestedRefresh
            worker.execute {
                val applied=IntArray(3)
                val error=runCatching { service.prepareDisplay(token,short,limit,applied) }.getOrElse { "Не удалось настроить дисплей через Shizuku" }
                main.post {
                    if(!closed && !failed) {
                        if(error.isNotEmpty())fail(error)
                        else if(short!=0 && applied.any { it<=0 })fail("Shizuku не вернул применённый профиль дисплея")
                        else {
                            profile=if(short!=0)DisplayFitProfile(applied[0],applied[1],applied[2]) else null
                            stableSamples=0;verifyUntil=SystemClock.elapsedRealtime()+5000L;main.post(verify)
                        }
                    }
                }
            }
        }
        override fun onServiceDisconnected(name:ComponentName) {
            if(!closed)fail("Связь с Shizuku потеряна.")
        }
    }
    fun prepare(shortEdge:Int,limitRefresh:Boolean,onReady:(DisplayFitProfile?)->Unit) {
        if(closed || bound)return
        if(restoring){fail("Дождитесь восстановления исходных настроек дисплея");return}
        if(!authorized()){fail("Для трансляции запустите Shizuku и предоставьте доступ.");return}
        if(limitRefresh && (android.os.Build.VERSION.SDK_INT<30 ||
            manager.getDisplay(Display.DEFAULT_DISPLAY)?.supportedModes?.none { DisplayRefreshPolicy.is60(it.refreshRate) }!=false)) {
            fail("Дисплей не сообщает поддержку 60 Гц");return
        }
        requestedShort=shortEdge;requestedRefresh=limitRefresh;prepared=onReady
        try {
            bound=true
            Shizuku.bindUserService(args,connection)
            main.postDelayed(timeout,5000L)
        } catch(_:Exception) { fail("Не удалось подключить управление дисплеем через Shizuku.") }
    }
    private fun fail(message:String) {
        if(closed || failed)return
        failed=true;prepared=null
        main.removeCallbacks(timeout);main.removeCallbacks(verify)
        // The stream owns restoration, including failure paths.
        onError(message)
    }
    fun beginRestore() {
        if(closed)return
        prepared=null;failed=true
        main.removeCallbacks(timeout);main.removeCallbacks(verify)
        if(bound)restoring=true
    }
    fun close() {
        if(closed)return
        closed=true;prepared=null
        main.removeCallbacks(timeout);main.removeCallbacks(verify)
        val service=remote
        val remove=bound
        remote=null
        if(remove)restoring=true
        worker.execute {
            try {
                val restored=if(service!=null) {
                    val first=runCatching { service.restoreDisplay(token) }.getOrDefault(false)
                    first || runCatching { service.restoreDisplay(token) }.getOrDefault(false)
                } else !remove
                if(!restored)android.util.Log.e("UDP-RDP","Display restore failed; retry on UserService destroy")
                if(remove)runCatching { Shizuku.unbindUserService(args,connection,true) }
            } finally {
                if(remove)restoring=false
            }
        }
        worker.shutdown()
    }
}
