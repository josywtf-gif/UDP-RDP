package com.udprdp.sender

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/** User-enabled console shortcut. Never consumes input, changes the HOME role
 * or requests accessibility node/window contents. */
class GamepadHomeService:AccessibilityService() {
    companion object {
        private var instance:GamepadHomeService?=null
        fun isEnabled(context:android.content.Context):Boolean {
            val expected=android.content.ComponentName(context,GamepadHomeService::class.java)
            val manager=context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
            return manager.isEnabled && manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any {
                val info=it.resolveInfo?.serviceInfo
                info!=null && android.content.ComponentName(info.packageName,info.name)==expected
            }
        }
        fun sessionChanged(active:Boolean) { instance?.configure(active) }
        fun leavingLibrary() { instance?.ignoreHomeUntil=SystemClock.elapsedRealtime()+800L }
    }
    private val main=Handler(Looper.getMainLooper())
    private var homePackage:String?=null
    private var ignoreHomeUntil=0L
    private var lastOpen=0L
    private var heldKey=0
    private var heldDevice=0
    private var heldLong=false
    private val menuKeys=mutableSetOf<Int>()
    private fun menu(action:String) {
        if(consoleActive())runCatching { startService(Intent(this,StreamService::class.java).setAction(StreamService.CONSOLE_MENU).putExtra("action",action)) }
    }
    private val longHome=Runnable {
        if(heldKey!=0 && consoleActive()) {
            heldLong=true;main.removeCallbacks(open);ignoreHomeUntil=SystemClock.elapsedRealtime()+1200L
            menu("open")
        }
    }
    private fun clearHeld() { main.removeCallbacks(longHome);heldKey=0;heldLong=false;menuKeys.clear() }
    private fun consoleActive()=StreamService.running && StreamService.screenControlEnabled
    private val open=Runnable {
        val now=SystemClock.elapsedRealtime()
        if(consoleActive() && now-lastOpen>=600L) {
            lastOpen=now
            runCatching { startActivity(ConsoleLauncherActivity.openIntent(this)) }
                .onFailure { android.util.Log.w("UDP-RDP","Console Home shortcut",it) }
        }
    }
    override fun onServiceConnected() {
        super.onServiceConnected();instance=this
        configure(StreamService.screenControlEnabled)
    }
    private fun configure(active:Boolean) {
        main.removeCallbacks(open);clearHeld()
        ignoreHomeUntil=0L;lastOpen=0L
        homePackage=null
        if(active) {
            // Resolve the existing default home activity; do not make UDP-RDP
            // the default launcher or react to unrelated activities/recents.
            val home=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            @Suppress("DEPRECATION")
            val resolved=runCatching { packageManager.resolveActivity(home,PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo }.getOrNull()
            if(resolved!=null && resolved.packageName!="android" && resolved.packageName!=packageName) {
                homePackage=resolved.packageName
            }
        }
        val info=serviceInfo ?: return
        val flag=AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        info.flags=if(active)info.flags or flag else info.flags and flag.inv()
        val pkg=homePackage
        info.eventTypes=if(active && pkg!=null)AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED else 0
        info.packageNames=if(active && pkg!=null)arrayOf(pkg) else null
        serviceInfo=info
    }
    override fun onKeyEvent(event:KeyEvent):Boolean {
        val key=event.keyCode
        val device=event.device
        val pad=device!=null && (device.supportsSource(InputDevice.SOURCE_GAMEPAD) || device.supportsSource(InputDevice.SOURCE_JOYSTICK))
        if(pad && event.action==KeyEvent.ACTION_UP && menuKeys.remove(key))return true
        if(!consoleActive())return false
        if(pad && StreamService.consoleMenuId>0L) {
            val action=when(key) {
                KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_LEFT -> "up"
                KeyEvent.KEYCODE_DPAD_DOWN,KeyEvent.KEYCODE_DPAD_RIGHT -> "down"
                KeyEvent.KEYCODE_BUTTON_A,KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER -> "select"
                KeyEvent.KEYCODE_BUTTON_B,KeyEvent.KEYCODE_BACK -> "cancel"
                else -> null
            }
            if(action!=null && event.action==KeyEvent.ACTION_DOWN) {
                menuKeys.add(key)
                if(event.repeatCount==0)menu(action)
                return true
            }
        }
        val startFallback=pad && key==KeyEvent.KEYCODE_BUTTON_START
        if(key==KeyEvent.KEYCODE_HOME || (pad && key==KeyEvent.KEYCODE_BUTTON_MODE) || startFallback) {
            if(event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0) {
                heldKey=key;heldDevice=event.deviceId;heldLong=false
                main.removeCallbacks(open);main.removeCallbacks(longHome);main.postDelayed(longHome,if(startFallback)1000L else 700L)
            } else if(event.action==KeyEvent.ACTION_UP) {
                val tracked=heldKey==key && heldDevice==event.deviceId
                val wasLong=tracked && (heldLong || event.eventTime-event.downTime>=(if(startFallback)1000L else 700L))
                val sent=tracked && heldLong
                main.removeCallbacks(longHome);heldKey=0;heldLong=false
                if(!event.isCanceled) {
                    if(wasLong) {
                        main.removeCallbacks(open);ignoreHomeUntil=SystemClock.elapsedRealtime()+1200L
                        if(!sent)menu("open")
                    } else if(!startFallback && (pad || (tracked && key==KeyEvent.KEYCODE_HOME)) && StreamService.consoleMenuId==0L) {
                        main.removeCallbacks(open);main.postDelayed(open,220L)
                    }
                }
            }
        }
        // Never consume the actual Home key.
        return false
    }
    override fun onAccessibilityEvent(event:AccessibilityEvent?) {
        if(event==null || !consoleActive() || event.eventType!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)return
        if(StreamService.consoleMenuId>0L || SystemClock.elapsedRealtime()<ignoreHomeUntil)return
        if(heldKey!=0) {
            // Some Android builds deliver DOWN but consume UP. Do not lose Home navigation.
            if(heldLong)return
            main.removeCallbacks(longHome);heldKey=0;heldLong=false
        }
        val pkg=homePackage ?: return
        if(event.packageName?.toString()!=pkg)return
        val cls=event.className?.toString().orEmpty()
        if(cls.startsWith("android.widget.") || cls.startsWith("android.app."))return
        // A normal Home gesture has already opened the system launcher.
        // Launch our separate activity without intercepting the gesture.
        main.removeCallbacks(open);main.postDelayed(open,300L)
    }
    override fun onInterrupt() { main.removeCallbacks(open);clearHeld() }
    override fun onDestroy() { main.removeCallbacks(open);clearHeld();if(instance===this)instance=null;super.onDestroy() }
}
