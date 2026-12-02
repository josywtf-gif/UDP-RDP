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
        fun sessionChanged(active:Boolean) { instance?.configure(active) }
        fun leavingLibrary() { instance?.ignoreHomeUntil=SystemClock.elapsedRealtime()+800L }
    }
    private val main=Handler(Looper.getMainLooper())
    private var homePackage:String?=null
    private var homeClasses=emptySet<String>()
    private var ignoreHomeUntil=0L
    private var lastOpen=0L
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
        main.removeCallbacks(open)
        ignoreHomeUntil=0L;lastOpen=0L
        homePackage=null;homeClasses=emptySet()
        if(active) {
            // Resolve the existing default home activity; do not make UDP-RDP
            // the default launcher or react to unrelated activities/recents.
            val home=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            @Suppress("DEPRECATION")
            val resolved=runCatching { packageManager.resolveActivity(home,PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo }.getOrNull()
            if(resolved!=null && resolved.packageName!="android" && resolved.packageName!=packageName) {
                homePackage=resolved.packageName
                homeClasses=listOfNotNull(resolved.name,resolved.targetActivity).toSet()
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
        if(consoleActive() && event.action==KeyEvent.ACTION_UP &&
            (event.keyCode==KeyEvent.KEYCODE_BUTTON_MODE || event.keyCode==KeyEvent.KEYCODE_HOME)) {
            val device=event.device
            if(device!=null && (device.supportsSource(InputDevice.SOURCE_GAMEPAD) || device.supportsSource(InputDevice.SOURCE_JOYSTICK))) {
                main.removeCallbacks(open);main.postDelayed(open,220)
            }
        }
        // Android and games still receive their original key event.
        return false
    }
    override fun onAccessibilityEvent(event:AccessibilityEvent?) {
        if(event==null || !consoleActive() || event.eventType!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)return
        if(SystemClock.elapsedRealtime()<ignoreHomeUntil)return
        val pkg=homePackage ?: return
        if(event.packageName?.toString()!=pkg || event.className?.toString() !in homeClasses)return
        // A normal Home gesture has already opened the system launcher.
        // Launch our separate activity without intercepting the gesture.
        main.removeCallbacks(open);main.postDelayed(open,150L)
    }
    override fun onInterrupt() { main.removeCallbacks(open) }
    override fun onDestroy() { main.removeCallbacks(open);if(instance===this)instance=null;super.onDestroy() }
}
