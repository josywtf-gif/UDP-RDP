package com.udprdp.common

import android.app.*
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.*
import androidx.core.content.FileProvider
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject
import org.json.JSONArray
import android.content.res.ColorStateList
import android.graphics.Color
import kotlin.concurrent.thread

class Updater(private val activity: Activity, private val asset: String) {
    companion object {
        private fun prefs(a:Activity)=a.getSharedPreferences("update_channel",android.content.Context.MODE_PRIVATE)
        private fun betaEnabled(a:Activity)=prefs(a).getBoolean("beta",false)
        fun aboutVersion(a:Activity)=LinearLayout(a).apply {
            orientation=LinearLayout.HORIZONTAL;gravity=android.view.Gravity.CENTER_VERTICAL
            val version=Ui.version(a)
            val beta=UpdateChannel.isBeta(version)
            val shown=if(beta)version.substringBefore("-beta.")+" ("+version.substringAfter("-beta.")+")" else version
            addView(Ui.text(a,"Версия $shown",14f).apply{setTextColor(Ui.muted)},LinearLayout.LayoutParams(0,-2,1f))
            if(beta)addView(Ui.text(a,"beta",14f).apply{
                setTextColor(Color.rgb(255,169,64))
                typeface=android.graphics.Typeface.DEFAULT_BOLD
                contentDescription="Предупреждение: установлена бета-сборка"
                setPadding(Ui.dp(a,8),0,0,0)
            })
        }
        fun channelSwitch(a:Activity)=Switch(a).apply {
            text="Бета сборка";textSize=15f;setTextColor(Color.WHITE)
            minHeight=Ui.dp(a,48);setPadding(Ui.dp(a,12),Ui.dp(a,4),Ui.dp(a,12),Ui.dp(a,4))
            background=Ui.itemBackground(a)
            thumbTintList=ColorStateList.valueOf(Color.WHITE)
            trackTintList=ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(Ui.accent,Ui.outline))
            isChecked=betaEnabled(a);isFocusable=true
            setOnCheckedChangeListener { _,checked -> prefs(a).edit().putBoolean("beta",checked).apply() }
        }
        fun showAbout(a:Activity) {
            val content=LinearLayout(a).apply {
                orientation=LinearLayout.VERTICAL;setPadding(Ui.dp(a,20),Ui.dp(a,8),Ui.dp(a,20),Ui.dp(a,12))
                addView(aboutVersion(a));addView(channelSwitch(a))
                addView(Ui.text(a,"При выключении доступны только стабильные обновления. Установленная бета не понижается.",12f).apply{setTextColor(Ui.muted)})
            }
            Ui.showDialog(a,AlertDialog.Builder(a).setTitle("О программе").setView(content).setNegativeButton("Закрыть",null).create())
        }
    }
    private val repo = "josywtf-gif/UDP-RTP"
    private val target get() = File(File(activity.cacheDir,"updates").apply { mkdirs() },asset)
    private var pending = false
    private fun ui(action:()->Unit) = activity.runOnUiThread { if (!activity.isFinishing && !activity.isDestroyed) action() }
    private fun error(e: Exception) = ui { Ui.showDialog(activity,AlertDialog.Builder(activity).setTitle("Обновление").setMessage(e.message ?: "Ошибка").setPositiveButton("Закрыть",null).create(),AlertDialog.BUTTON_POSITIVE) }
    private fun connection(url:String) = (URL(url).openConnection() as HttpsURLConnection).apply {
        connectTimeout=15000; readTimeout=30000
        setRequestProperty("User-Agent","UDP-RDP")
        setRequestProperty("Accept","application/vnd.github+json")
    }
    fun check() {
        val beta=betaEnabled(activity)
        Toast.makeText(activity,"Проверка обновлений…",Toast.LENGTH_SHORT).show()
        thread {
            try {
                val c=connection("https://api.github.com/repos/$repo/releases"+if(beta)"?per_page=30" else "/latest")
                val releases=try {
                    val raw=c.inputStream.bufferedReader().use { it.readText() }
                    if(beta)JSONArray(raw) else JSONArray().put(JSONObject(raw))
                } finally { c.disconnect() }
                val candidates=(0 until releases.length()).mapNotNull { i ->
                    val j=releases.getJSONObject(i)
                    val release=UpdateChannel.parse(j.optString("tag_name"),j.optBoolean("prerelease"),j.optBoolean("draft"),j.optString("body")) ?: return@mapNotNull null
                    if(!beta && release.beta)return@mapNotNull null
                    val assets=j.optJSONArray("assets") ?: return@mapNotNull null
                    val apk=(0 until assets.length()).map{assets.getJSONObject(it)}.firstOrNull{it.optString("name")==asset && it.optString("state")=="uploaded" && it.optLong("size")>0} ?: return@mapNotNull null
                    release to apk
                }
                val (release,apk)=candidates.maxByOrNull{it.first.code} ?: error("Подходящий релиз не найден")
                val current=activity.packageManager.getPackageInfo(activity.packageName,0)
                if(release.code<=current.longVersionCode) {
                    ui {
                        if(beta!=betaEnabled(activity))return@ui
                        val message=if(!beta && UpdateChannel.isBeta(current.versionName.orEmpty()))
                            "Бета-обновления отключены. Следующая стабильная версия установится поверх текущей."
                            else "Установлена последняя версия выбранного канала"
                        Toast.makeText(activity,message,Toast.LENGTH_LONG).show()
                    }
                    return@thread
                }
                val url=apk.getString("browser_download_url")
                require(url=="https://github.com/$repo/releases/download/${release.tag}/$asset")
                ui {
                    if(beta!=betaEnabled(activity))return@ui
                    Ui.showDialog(activity,AlertDialog.Builder(activity).setTitle("Доступна версия ${release.name}").setMessage(if(release.beta)"Бета-сборка может содержать ошибки. Скачать и установить?" else "Скачать и установить стабильное обновление?")
                        .setNegativeButton("Отмена",null).setPositiveButton("Обновить") { _,_-> if(!release.beta || betaEnabled(activity))download(url,apk.optLong("size"),release) }.create())
                }
            } catch(e:Exception) { error(e) }
        }
    }
    private fun download(url:String,size:Long,release:UpdateChannel.Release) {
        val bar=ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply { max=100; isIndeterminate=size<=0 }
        val cancelled=java.util.concurrent.atomic.AtomicBoolean(false)
        val content=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(Ui.dp(activity,24),Ui.dp(activity,12),Ui.dp(activity,24),Ui.dp(activity,12))
            addView(bar,LinearLayout.LayoutParams(-1,-2))
        }
        val dialog=AlertDialog.Builder(activity).setTitle("Загрузка обновления").setView(content).setCancelable(false)
            .setNegativeButton("Отменить") { _,_-> cancelled.set(true) }.create()
        Ui.showDialog(activity,dialog)
        thread {
            val tmp=File(target.parentFile,asset+".part.apk")
            try {
                val c=connection(url)
                try {
                    c.inputStream.use { input -> tmp.outputStream().use { output ->
                        val buffer=ByteArray(65536); var total=0L
                        while(true) { if(cancelled.get()) throw java.util.concurrent.CancellationException(); val n=input.read(buffer); if(n<0) break; output.write(buffer,0,n); total+=n
                            if(size>0) ui { bar.progress=(total*100/size).toInt().coerceIn(0,100) }
                        }
                        if(size>0) require(total==size) { "Неполная загрузка" }
                    } }
                } finally { c.disconnect() }
                if(cancelled.get()) throw java.util.concurrent.CancellationException()
                val pm=activity.packageManager
                val info=pm.getPackageArchiveInfo(tmp.absolutePath,android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES) ?: error("Некорректный APK")
                val installed=pm.getPackageInfo(activity.packageName,android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
                require(info.packageName==activity.packageName && info.longVersionCode==release.code && info.longVersionCode>installed.longVersionCode && info.versionName==release.name) { "Неверный пакет или версия" }
                require(!release.beta || betaEnabled(activity)) { "Бета-обновления отключены" }
                val signers=info.signingInfo?.apkContentsSigners?.toSet().orEmpty()
                require(signers.isNotEmpty() && signers==installed.signingInfo?.apkContentsSigners?.toSet()) { "Подпись APK не совпадает" }
                target.delete(); check(tmp.renameTo(target))
                ui { dialog.dismiss(); if(!release.beta || betaEnabled(activity))install() }
            } catch(e:Exception) { tmp.delete(); ui { dialog.dismiss() }; if(!cancelled.get()) error(e) }
        }
    }
    private fun install() {
        try {
            if(!activity.packageManager.canRequestPackageInstalls()) {
                pending=true
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.packageName)))
                return
            }
            pending=false
            val archive=activity.packageManager.getPackageArchiveInfo(target.absolutePath,0) ?: error("Некорректный APK")
            require(!UpdateChannel.isBeta(archive.versionName.orEmpty()) || betaEnabled(activity)) { "Бета-обновления отключены" }
            val uri=FileProvider.getUriForFile(activity,activity.packageName+".updates",target)
            activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch(e:Exception) { error(e) }
    }
    fun resume() { if(pending && activity.packageManager.canRequestPackageInstalls()) install() }
}
