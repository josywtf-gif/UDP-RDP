package com.udprdp.common

import android.app.*
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.*
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject
import kotlin.concurrent.thread

class Updater(private val activity: Activity, private val asset: String) {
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
    @Suppress("DEPRECATION")
    private fun signatureFlags():Int = if(Build.VERSION.SDK_INT>=28)PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    @Suppress("DEPRECATION")
    private fun currentSigners(info:PackageInfo):Set<Signature> =
        if(Build.VERSION.SDK_INT>=28)info.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        else info.signatures?.toSet().orEmpty()
    fun check() {
        Toast.makeText(activity,"Проверка обновлений…",Toast.LENGTH_SHORT).show()
        thread {
            try {
                val c=connection("https://api.github.com/repos/$repo/releases/latest")
                val j=try { JSONObject(c.inputStream.bufferedReader().use { it.readText() }) } finally { c.disconnect() }
                val tag=j.getString("tag_name")
                val next=tag.substringAfterLast('.').toLongOrNull() ?: error("Неверная версия релиза")
                val current=PackageInfoCompat.getLongVersionCode(activity.packageManager.getPackageInfo(activity.packageName,0))
                if(next<=current) { ui { Toast.makeText(activity,"Установлена последняя версия",Toast.LENGTH_LONG).show() }; return@thread }
                val assets=j.getJSONArray("assets")
                val a=(0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name")==asset } ?: error("APK не найден")
                val url=a.getString("browser_download_url")
                require(url.startsWith("https://github.com/$repo/releases/download/"))
                ui { Ui.showDialog(activity,AlertDialog.Builder(activity).setTitle("Доступна версия $tag").setMessage("Скачать и установить обновление?")
                    .setNegativeButton("Отмена",null).setPositiveButton("Обновить") { _,_-> download(url,a.optLong("size")) }.create()) }
            } catch(e:Exception) { error(e) }
        }
    }
    private fun download(url:String,size:Long) {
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
                val info=pm.getPackageArchiveInfo(tmp.absolutePath,signatureFlags()) ?: error("Некорректный APK")
                val installed=pm.getPackageInfo(activity.packageName,signatureFlags())
                require(info.packageName==activity.packageName && PackageInfoCompat.getLongVersionCode(info)>PackageInfoCompat.getLongVersionCode(installed)) { "Неверный пакет или версия" }
                val signers=currentSigners(info)
                require(signers.isNotEmpty() && signers==currentSigners(installed)) { "Подпись APK не совпадает" }
                target.delete(); check(tmp.renameTo(target))
                ui { dialog.dismiss(); install() }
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
            val uri=FileProvider.getUriForFile(activity,activity.packageName+".updates",target)
            activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch(e:Exception) { error(e) }
    }
    fun resume() { if(pending && activity.packageManager.canRequestPackageInstalls()) install() }
}
