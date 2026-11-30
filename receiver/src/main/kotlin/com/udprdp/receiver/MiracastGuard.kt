package com.udprdp.receiver

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.provider.Settings
import android.widget.Toast
import rikka.shizuku.Shizuku
import kotlin.concurrent.thread

/** Main-thread session state. No persistent package or Wi-Fi changes. */
internal class MiracastGuard(private val activity:Activity,private val handler:Handler) {
    companion object {
        const val PERMISSION_REQUEST=731
        const val WIFI_REQUEST=732
        const val TCL_PACKAGE="com.tcl.miracast"
    }
    private val args=Shizuku.UserServiceArgs(ComponentName(activity,MiracastStopService::class.java))
        .processNameSuffix("miracast_stop").daemon(false).version(1)
    private var token=0
    @Volatile private var activeToken=0
    private var callback:((String)->Unit)?=null
    private var connection:ServiceConnection?=null
    private var channel:WifiP2pManager.Channel?=null
    private var timeout:Runnable?=null

    @Suppress("DEPRECATION")
    fun hasTclPackage():Boolean=runCatching {
        activity.packageManager.getApplicationInfo(TCL_PACKAGE,0)
        true
    }.getOrDefault(false)
    private fun shellReady()=runCatching {
        Shizuku.pingBinder() && !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
    private fun nearbyReady()=Build.VERSION.SDK_INT>=33 &&
        activity.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES)==PackageManager.PERMISSION_GRANTED

    fun description():String=when {
        hasTclPackage() && shellReady() -> "TCL Miracast найден. Shizuku готов. Приложение не отключается и не удаляется."
        Build.VERSION.SDK_INT>=33 && nearbyReady() -> "Wi-Fi Direct: доступна штатная остановка прослушивания. Miracast можно открыть снова."
        hasTclPackage() -> "TCL Miracast найден. Для принудительной остановки запустите Shizuku на ТВ и предоставьте разрешение."
        Build.VERSION.SDK_INT>=33 -> "Для остановки Wi-Fi Direct разрешите доступ к ближайшим устройствам."
        else -> "Пакет com.tcl.miracast не найден. На Android 12 требуется ручная остановка приложения производителя."
    }

    fun authorize() {
        try {
            if(hasTclPackage() && Shizuku.pingBinder() && !Shizuku.isPreV11()) {
                if(shellReady()) toast("Shizuku уже разрешён")
                else if(Shizuku.shouldShowRequestPermissionRationale()) toast("Разрешите UDP-RDP Receiver в Shizuku")
                else Shizuku.requestPermission(PERMISSION_REQUEST)
            } else if(Build.VERSION.SDK_INT>=33) {
                if(nearbyReady()) toast("Разрешение Wi-Fi Direct уже получено")
                else activity.requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES),WIFI_REQUEST)
            } else toast("Установите и запустите Shizuku на телевизоре через ADB, затем нажмите снова")
        } catch(e:Exception) { toast("Разрешение недоступно: "+e.javaClass.simpleName) }
    }
    fun openAppInfo() {
        runCatching {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+TCL_PACKAGE)))
        }.onFailure { toast("Системные сведения недоступны") }
    }
    private fun toast(text:String) { Toast.makeText(activity,text,Toast.LENGTH_LONG).show() }

    fun start(done:(String)->Unit) {
        cancel()
        val attempt=++token
        activeToken=attempt
        callback=done
        timeout=Runnable { finish(attempt,"timeout") }.also { handler.postDelayed(it,3500) }
        if(hasTclPackage() && shellReady()) {
            val conn=object:ServiceConnection {
                override fun onServiceConnected(name:ComponentName,binder:IBinder) {
                    if(activeToken!=attempt) return
                    val remote=IMiracastStop.Stub.asInterface(binder)
                    thread(name="miracast-stop") {
                        if(activeToken!=attempt) return@thread
                        val result=runCatching { remote.stopTclMiracast() }.getOrElse { "shell:"+it.javaClass.simpleName }
                        handler.post { finish(attempt,result) }
                    }
                }
                override fun onServiceDisconnected(name:ComponentName) { finish(attempt,"shizuku_disconnected") }
            }
            connection=conn
            runCatching { Shizuku.bindUserService(args,conn) }.onFailure { finish(attempt,"bind:"+it.javaClass.simpleName) }
        } else if(Build.VERSION.SDK_INT>=33 && nearbyReady()) {
            try {
                val manager=activity.getSystemService(WifiP2pManager::class.java)
                if(manager==null) { finish(attempt,"p2p_unavailable");return }
                val c=manager.initialize(activity,activity.mainLooper) { finish(attempt,"p2p_disconnected") }
                if(c==null) { finish(attempt,"p2p_no_channel");return }
                channel=c
                manager.stopListening(c,object:WifiP2pManager.ActionListener {
                    override fun onSuccess() { finish(attempt,"ok:p2p_stop_listen") }
                    override fun onFailure(reason:Int) { finish(attempt,"p2p_error:"+reason) }
                })
            } catch(e:Exception) { finish(attempt,"p2p:"+e.javaClass.simpleName) }
        } else finish(attempt,if(hasTclPackage()) "shizuku_required" else "unsupported_or_permission_required")
    }
    private fun finish(attempt:Int,result:String) {
        if(activeToken!=attempt) return
        val done=callback
        cancel()
        done?.invoke(result)
    }
    fun cancel() {
        activeToken=0
        callback=null
        timeout?.let { handler.removeCallbacks(it) };timeout=null
        val old=connection;connection=null
        if(old!=null) runCatching { if(Shizuku.pingBinder()) Shizuku.unbindUserService(args,old,true) }
        val c=channel;channel=null
        runCatching { c?.close() }
    }
}
