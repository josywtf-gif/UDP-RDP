package com.udprdp.sender

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/** Optional, user-enabled shortcut. Never consumes input or reads window contents. */
class GamepadHomeService:AccessibilityService() {
    companion object {
        private var instance:GamepadHomeService?=null
        fun sessionChanged(active:Boolean) { instance?.configure(active) }
    }
    private val main=Handler(Looper.getMainLooper())
    private val open=Runnable {
        if(StreamService.running && StreamService.screenControlEnabled)
            runCatching { startActivity(ConsoleLauncherActivity.openIntent(this)) }
    }
    override fun onServiceConnected() {
        super.onServiceConnected();instance=this
        configure(StreamService.screenControlEnabled)
    }
    private fun configure(active:Boolean) {
        main.removeCallbacks(open)
        val info=serviceInfo ?: return
        val flag=AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        info.flags=if(active)info.flags or flag else info.flags and flag.inv()
        serviceInfo=info
    }
    override fun onKeyEvent(event:KeyEvent):Boolean {
        if(StreamService.running && StreamService.screenControlEnabled && event.action==KeyEvent.ACTION_UP &&
            (event.keyCode==KeyEvent.KEYCODE_BUTTON_MODE || event.keyCode==KeyEvent.KEYCODE_HOME)) {
            val device=event.device
            if(device!=null && (device.supportsSource(InputDevice.SOURCE_GAMEPAD) || device.supportsSource(InputDevice.SOURCE_JOYSTICK))) {
                main.removeCallbacks(open);main.postDelayed(open,220)
            }
        }
        return false
    }
    override fun onAccessibilityEvent(event:AccessibilityEvent?)=Unit
    override fun onInterrupt() { main.removeCallbacks(open) }
    override fun onDestroy() { main.removeCallbacks(open);if(instance===this)instance=null;super.onDestroy() }
}
