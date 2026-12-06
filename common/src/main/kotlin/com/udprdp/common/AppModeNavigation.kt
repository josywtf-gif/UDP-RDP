package com.udprdp.common

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.widget.Toast

enum class AppMode(val stored:String,val component:String,val label:String) {
    SEND("send","com.udprdp.sender.MainActivity","Отправка"),
    RECEIVE("receive","com.udprdp.receiver.MainActivity","Приём");
    companion object {
        fun fromStored(value:String?):AppMode?=entries.firstOrNull { it.stored==value }
    }
}

/** Navigation only: existing activities retain ownership of all streaming resources. */
object AppModeNavigation {
    const val APK_ASSET="UDP-RDP.apk"
    private const val PACKAGE="com.udprdp.sender"
    private const val PREFS="application_role"
    private const val KEY="mode"
    fun isUnified(context:Context)=context.packageName==PACKAGE
    fun current(context:Context):AppMode?=AppMode.fromStored(
        context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString(KEY,null))
    fun open(activity:Activity,mode:AppMode,beforeSwitch:()->Unit={}) {
        // Persist before navigating; never start the other role if saving failed.
        if(!activity.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putString(KEY,mode.stored).commit()) {
            Toast.makeText(activity,"Не удалось сохранить режим",Toast.LENGTH_LONG).show()
            return
        }
        beforeSwitch()
        activity.startActivity(Intent().setClassName(activity.packageName,mode.component)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        activity.finish()
    }
    fun confirmSwitch(activity:Activity,target:AppMode,canSwitch:()->Boolean,beforeSwitch:()->Unit) {
        fun unavailable() {
            Toast.makeText(activity,"Сначала завершите трансляцию и дождитесь освобождения ресурсов",Toast.LENGTH_LONG).show()
        }
        if(!canSwitch()){unavailable();return}
        Ui.showDialog(activity,AlertDialog.Builder(activity)
            .setTitle("Сменить режим работы?")
            .setMessage("Новый режим: "+target.label+". Настройки отправки и приёма сохранятся.")
            .setNegativeButton("Отмена",null)
            .setPositiveButton("Сменить") { _,_->
                if(canSwitch())open(activity,target,beforeSwitch) else unavailable()
            }.create())
    }
}
