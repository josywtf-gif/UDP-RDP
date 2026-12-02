package com.udprdp.sender

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager

/** Session-scoped home activity automation. No HOME key interception or launcher role change.
 * Keep the existing service component so users retain their accessibility permission. */
class GamepadHomeService:AccessibilityService() {
    companion object {
        private var instance:GamepadHomeService?=null
        fun isEnabled(context:Context):Boolean {
            val expected=ComponentName(context,GamepadHomeService::class.java)
            val manager=context.getSystemService(AccessibilityManager::class.java)
            return manager.isEnabled && manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any {
                val info=it.resolveInfo?.serviceInfo
                info!=null && ComponentName(info.packageName,info.name)==expected
            }
        }
        fun sessionChanged(active:Boolean) {
            val service=instance ?: return
            if(Looper.myLooper()==Looper.getMainLooper())service.configure(active)
            else service.main.post { if(instance===service)service.configure(active) }
        }
    }

    private val main=Handler(Looper.getMainLooper())
    private var monitoring=false
    private var homes=emptySet<ComponentName>()
    private var lastOpen=-1000L
    private var startDevice:Int?=null
    private val menuKeys=mutableSetOf<Pair<Int,Int>>()
    private fun consoleActive()=monitoring && StreamService.running && StreamService.screenControlEnabled
    private fun menu(action:String) {
        if(consoleActive())runCatching {
            startService(Intent(this,StreamService::class.java).setAction(StreamService.CONSOLE_MENU).putExtra("action",action))
        }
    }
    private val longStart=Runnable {
        if(startDevice!=null && consoleActive() && !ConsoleLauncherActivity.foreground)menu("open")
    }
    private fun clearStart() { main.removeCallbacks(longStart);startDevice=null }

    @Suppress("DEPRECATION")
    private fun resolveHomes():Set<ComponentName> {
        val intent=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val preferred=packageManager.resolveActivity(intent,PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        val pkg=preferred?.packageName?.takeUnless { it=="android" || it==packageName }
        val candidates=packageManager.queryIntentActivities(intent,PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.activityInfo }
            .filter { it.packageName!="android" && it.packageName!=packageName && (pkg==null || it.packageName==pkg) }
            .toMutableList()
        if(pkg!=null && preferred!=null)candidates.add(preferred)
        return buildSet {
            candidates.forEach {
                add(ComponentName(it.packageName,it.name))
                it.targetActivity?.let { target -> add(ComponentName(it.packageName,target)) }
            }
        }
    }
    override fun onServiceConnected() {
        super.onServiceConnected();instance=this
        configure(StreamService.running && StreamService.screenControlEnabled)
    }
    private fun configure(active:Boolean) {
        monitoring=active
        clearStart();menuKeys.clear();lastOpen=-1000L
        homes=if(active)runCatching { resolveHomes() }.getOrDefault(emptySet()) else emptySet()
        val info=serviceInfo ?: return
        val flag=AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        // Key filtering remains solely for the separate TV menu and its Start shortcut.
        info.flags=if(active)info.flags or flag else info.flags and flag.inv()
        info.eventTypes=if(active && homes.isNotEmpty())AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED else 0
        info.packageNames=homes.map { it.packageName }.distinct().toTypedArray().takeIf { it.isNotEmpty() }
        serviceInfo=info
    }
    override fun onAccessibilityEvent(event:AccessibilityEvent?) {
        if(event==null || !consoleActive() || event.eventType!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)return
        val pkg=event.packageName?.toString() ?: return
        val raw=event.className?.toString() ?: return
        val cls=if(raw.startsWith("."))pkg+raw else raw
        // Match a real HOME activity, not Recents or a system dialog in the same package.
        if(ComponentName(pkg,cls) !in homes)return
        val now=SystemClock.elapsedRealtime()
        if(now-lastOpen<400L)return
        lastOpen=now
        clearStart()
        if(StreamService.consoleMenuId>0L)menu("cancel")
        runCatching { startActivity(ConsoleLauncherActivity.openIntent(this)) }
            .onFailure { android.util.Log.w("UDP-RDP","Return from system home",it) }
    }
    override fun onKeyEvent(event:KeyEvent):Boolean {
        val token=event.deviceId to event.keyCode
        if(event.action==KeyEvent.ACTION_UP && menuKeys.remove(token))return true
        if(!consoleActive())return false
        val device=event.device ?: return false
        if(!device.supportsSource(InputDevice.SOURCE_GAMEPAD) && !device.supportsSource(InputDevice.SOURCE_JOYSTICK))return false
        // The local launcher owns its input, including its confirmation dialogs.
        if(ConsoleLauncherActivity.foreground){clearStart();return false}
        if(StreamService.consoleMenuId>0L) {
            val action=when(event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_LEFT -> "up"
                KeyEvent.KEYCODE_DPAD_DOWN,KeyEvent.KEYCODE_DPAD_RIGHT -> "down"
                KeyEvent.KEYCODE_BUTTON_A,KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER -> "select"
                KeyEvent.KEYCODE_BUTTON_B,KeyEvent.KEYCODE_BACK -> "cancel"
                else -> null
            }
            if(action!=null && event.action==KeyEvent.ACTION_DOWN) {
                menuKeys.add(token)
                if(event.repeatCount==0)menu(action)
                return true
            }
        }
        // Preserve the existing optional long-Start shortcut in games. Never consume Start.
        if(event.keyCode==KeyEvent.KEYCODE_BUTTON_START) {
            if(event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0) {
                clearStart();startDevice=event.deviceId;main.postDelayed(longStart,1000L)
            } else if(event.action==KeyEvent.ACTION_UP && startDevice==event.deviceId)clearStart()
        }
        return false
    }
    override fun onInterrupt() { clearStart();menuKeys.clear() }
    override fun onDestroy() {
        configure(false)
        if(instance===this)instance=null
        super.onDestroy()
    }
}
