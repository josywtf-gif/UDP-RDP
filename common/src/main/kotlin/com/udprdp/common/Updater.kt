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
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import java.util.concurrent.atomic.AtomicBoolean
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
        fun channelSwitch(a:Activity,onChange:()->Unit)=Switch(a).apply {
            text="Бета сборка";textSize=15f;setTextColor(Color.WHITE)
            minHeight=Ui.dp(a,48);setPadding(Ui.dp(a,12),Ui.dp(a,4),Ui.dp(a,12),Ui.dp(a,4))
            background=Ui.itemBackground(a)
            thumbTintList=ColorStateList.valueOf(Color.WHITE)
            trackTintList=ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(Ui.accent,Ui.outline))
            isChecked=betaEnabled(a);isFocusable=true
            setOnCheckedChangeListener { _,checked -> prefs(a).edit().putBoolean("beta",checked).apply();onChange() }
        }
    }
    private val repo = UpdateChannel.REPOSITORY
    private val target get() = File(File(activity.cacheDir,"updates").apply { mkdirs() },asset)
    private var pending = false
    private enum class Phase { IDLE, CHECKING, AVAILABLE, DOWNLOADING, READY }
    private data class Candidate(val release:UpdateChannel.Release,val url:String,val size:Long)
    private var phase=Phase.IDLE
    private var candidate:Candidate?=null
    private var percent=0
    private var cancelDownload:AtomicBoolean?=null
    private var aboutDialog:Dialog?=null
    private var capsule:FrameLayout?=null
    private var updateText:TextView?=null
    private var progress:ProgressBar?=null
    private var channel:Switch?=null
    private var cancelButton:Button?=null
    private var displayedPhase:Phase?=null
    private fun dp(n:Int)=Ui.dp(activity,n)
    private fun refresh() {
        val box=capsule ?: return
        val label=when(phase) {
            Phase.IDLE -> "Проверить обновления"
            Phase.CHECKING -> "Проверка…"
            Phase.AVAILABLE -> "Скачать "+candidate?.release?.name.orEmpty()
            Phase.DOWNLOADING -> if(percent>=100)"Проверка APK…" else "Загрузка • $percent%"
            Phase.READY -> "Установить"
        }
        val loading=phase==Phase.DOWNLOADING
        progress?.apply {
            visibility=if(loading)View.VISIBLE else View.INVISIBLE
            setProgress(if(loading)percent else 0,true)
        }
        updateText?.apply {
            if(displayedPhase!=null && displayedPhase!=phase && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                animate().cancel();alpha=.35f
                animate().alpha(1f).setDuration(170).setInterpolator(DecelerateInterpolator()).start()
            }
            text=label
        }
        displayedPhase=phase
        box.contentDescription=label
        // Keep focus on the capsule for TV users; busy presses are ignored.
        box.alpha=if(phase==Phase.CHECKING).8f else 1f
        channel?.isEnabled=phase!=Phase.CHECKING && !loading
        cancelButton?.visibility=if(loading)View.VISIBLE else View.GONE
        cancelButton?.isEnabled=cancelDownload?.get()!=true
    }
    private fun reset() {
        phase=Phase.IDLE;candidate=null;percent=0;pending=false;refresh()
    }
    private fun openLink(url:String) {
        try { activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }
        catch(_:android.content.ActivityNotFoundException) {
            Toast.makeText(activity,"Не найдено приложение для открытия ссылки",Toast.LENGTH_SHORT).show()
        }
    }
    fun showAbout() {
        if(activity.isFinishing || activity.isDestroyed || aboutDialog?.isShowing==true)return
        val dialog=Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val panel=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL
            background=Ui.shape(activity,Ui.cardFill,24,Ui.outline)
            setPadding(dp(18),dp(18),dp(18),dp(16))
        }
        fun gap(parent:LinearLayout,n:Int) { parent.addView(View(activity),LinearLayout.LayoutParams(1,dp(n))) }
        fun button(label:String,primary:Boolean=false,action:()->Unit)=Button(activity).apply {
            text=label;Ui.styleButton(activity,this,primary);isFocusable=true
            setOnClickListener { action() }
        }
        fun centered(label:String,size:Float,bold:Boolean=false)=Ui.text(activity,label,size).apply {
            gravity=Gravity.CENTER
            if(bold)typeface=android.graphics.Typeface.DEFAULT_BOLD
        }
        panel.addView(Ui.text(activity,"О программе",22f).apply { typeface=android.graphics.Typeface.DEFAULT_BOLD })
        gap(panel,10)
        val content=LinearLayout(activity).apply { orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_HORIZONTAL }
        val scroll=ScrollView(activity).apply {
            isVerticalScrollBarEnabled=false
            addView(content,FrameLayout.LayoutParams(-1,-2))
        }
        panel.addView(scroll,LinearLayout.LayoutParams(-1,-2))
        content.addView(ImageView(activity).apply {
            setImageDrawable(activity.applicationInfo.loadIcon(activity.packageManager))
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        },LinearLayout.LayoutParams(dp(76),dp(76)))
        content.addView(centered("UDP-RDP",28f,true))
        val version=aboutVersion(activity).apply {
            background=Ui.shape(activity,Ui.field,18,Ui.outline)
            setPadding(dp(12),dp(4),dp(12),dp(4))
        }
        content.addView(version,LinearLayout.LayoutParams(-1,-2))
        gap(content,8)
        content.addView(centered("Разработал josywtf",16f,true))
        content.addView(centered("Локальная трансляция экрана",13f).apply { setTextColor(Ui.muted) })
        gap(content,8)
        channel=channelSwitch(activity) { reset() }
        content.addView(channel!!,LinearLayout.LayoutParams(-1,-2))
        content.addView(Ui.text(activity,"При выключении — только стабильные обновления. Установленная бета не понижается.",12f).apply { setTextColor(Ui.muted) })
        gap(content,10)
        val box=FrameLayout(activity).apply {
            background=Ui.shape(activity,Ui.accent,24)
            foreground=Ui.pressOverlay(activity,24)
            clipToOutline=true;isFocusable=true;isClickable=true
        }
        val bar=ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply {
            max=100
            val fill=ClipDrawable(Ui.shape(activity,Ui.mint,24).apply { alpha=100 },Gravity.LEFT,ClipDrawable.HORIZONTAL)
            progressDrawable=LayerDrawable(arrayOf(ColorDrawable(Color.TRANSPARENT),fill)).apply {
                setId(0,android.R.id.background);setId(1,android.R.id.progress)
            }
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        box.addView(bar,FrameLayout.LayoutParams(-1,-1))
        val title=centered("",15f,true).apply {
            setSingleLine(true);ellipsize=android.text.TextUtils.TruncateAt.END
            setPadding(dp(8),0,dp(8),0)
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        box.addView(title,FrameLayout.LayoutParams(-1,-1))
        box.setOnClickListener {
            when(phase) {
                Phase.IDLE -> check()
                Phase.AVAILABLE -> candidate?.let { download(it.url,it.size,it.release) }
                Phase.READY -> install()
                else -> Unit
            }
        }
        content.addView(box,LinearLayout.LayoutParams(-1,dp(50)))
        capsule=box;progress=bar;updateText=title
        cancelButton=button("Отменить загрузку") { cancelDownload?.set(true);refresh() }
        content.addView(cancelButton!!,LinearLayout.LayoutParams(-1,-2))
        gap(content,8)
        content.addView(LinearLayout(activity).apply {
            orientation=LinearLayout.HORIZONTAL
            addView(button("4PDA") { openLink("https://4pda.to/forum/index.php?showuser=11268484") },
                LinearLayout.LayoutParams(0,-2,1f).apply { rightMargin=dp(4) })
            addView(button("GitHub") { openLink("https://github.com/"+UpdateChannel.REPOSITORY) },
                LinearLayout.LayoutParams(0,-2,1f).apply { leftMargin=dp(4) })
        },LinearLayout.LayoutParams(-1,-2))
        gap(content,8)
        content.addView(button("Telegram") { openLink("http://t.me/josywtf") },LinearLayout.LayoutParams(-1,-2))
        gap(panel,12)
        val close=button("Закрыть") { dialog.dismiss() }
        panel.addView(close,LinearLayout.LayoutParams(-1,-2))
        dialog.setContentView(panel)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener {
            if(aboutDialog===dialog) {
                aboutDialog=null;capsule=null;updateText=null;progress=null
                channel=null;cancelButton=null;displayedPhase=null
            }
        }
        aboutDialog=dialog;refresh()
        val config=activity.resources.configuration
        val width=dp(minOf(440,maxOf(240,config.screenWidthDp-32)))
        panel.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
        val height=minOf(dp(maxOf(180,config.screenHeightDp-24)),panel.measuredHeight)
        scroll.layoutParams=LinearLayout.LayoutParams(-1,0,1f)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.42f)
            setWindowAnimations(R.style.UdpAboutAnimation)
            if(Build.VERSION.SDK_INT>=31) {
                addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                attributes=attributes.apply { setBlurBehindRadius(dp(22)) }
            }
        }
        dialog.show()
        dialog.window?.setLayout(width,height)
        close.requestFocus()
    }
    fun destroy() {
        cancelDownload?.set(true)
        aboutDialog?.dismiss()
    }
    private fun ui(action:()->Unit) = activity.runOnUiThread { if (!activity.isFinishing && !activity.isDestroyed) action() }
    private fun error(e: Exception) = ui { Ui.showDialog(activity,AlertDialog.Builder(activity).setTitle("Обновление").setMessage(e.message ?: "Ошибка").setPositiveButton("Закрыть",null).create(),AlertDialog.BUTTON_POSITIVE) }
    private fun connection(url:String) = (URL(url).openConnection() as HttpsURLConnection).apply {
        connectTimeout=15000; readTimeout=30000
        setRequestProperty("User-Agent","UDP-RDP")
        setRequestProperty("Accept","application/vnd.github+json")
    }
    private fun check() {
        if(phase!=Phase.IDLE)return
        val beta=betaEnabled(activity)
        phase=Phase.CHECKING;refresh()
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
                        reset()
                        if(beta!=betaEnabled(activity))return@ui
                        val message=if(!beta && UpdateChannel.isBeta(current.versionName.orEmpty()))
                            "Бета-обновления отключены. Следующая стабильная версия установится поверх текущей."
                            else "Установлена последняя версия выбранного канала"
                        Toast.makeText(activity,message,Toast.LENGTH_LONG).show()
                    }
                    return@thread
                }
                val url=apk.getString("browser_download_url")
                require(url==UpdateChannel.assetUrl(release.tag,asset))
                ui {
                    if(beta!=betaEnabled(activity)){reset();return@ui}
                    candidate=Candidate(release,url,apk.optLong("size"))
                    phase=Phase.AVAILABLE;refresh()
                }
            } catch(e:Exception) { ui { reset() };error(e) }
        }
    }
    private fun download(url:String,size:Long,release:UpdateChannel.Release) {
        if(phase!=Phase.AVAILABLE || (release.beta && !betaEnabled(activity)))return
        val cancelled=AtomicBoolean(false)
        cancelDownload=cancelled;percent=0;phase=Phase.DOWNLOADING;refresh()
        thread {
            var partial:File?=null
            try {
                val tmp=File.createTempFile("update-",".part.apk",target.parentFile).also { partial=it }
                val c=connection(url)
                try {
                    c.inputStream.use { input -> tmp.outputStream().use { output ->
                        val buffer=ByteArray(65536); var total=0L;var last=-1
                        while(true) { if(cancelled.get()) throw java.util.concurrent.CancellationException(); val n=input.read(buffer); if(n<0) break; output.write(buffer,0,n); total+=n
                            if(size>0) {
                                require(total<=size) { "Неверный размер APK" }
                                val next=(total*100/size).toInt().coerceIn(0,100)
                                if(next!=last){last=next;ui { percent=next;refresh() }}
                            }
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
                if(cancelled.get()) throw java.util.concurrent.CancellationException()
                target.delete(); check(tmp.renameTo(target))
                ui {
                    cancelDownload=null
                    if(cancelled.get() || (release.beta && !betaEnabled(activity)))reset()
                    else { phase=Phase.READY;refresh() }
                }
            } catch(e:Exception) {
                ui { cancelDownload=null;phase=Phase.AVAILABLE;percent=0;refresh() }
                if(!cancelled.get())error(e)
            } finally { partial?.delete() }
        }
    }
    private fun install() {
        if(phase!=Phase.READY)return
        try {
            if(!activity.packageManager.canRequestPackageInstalls()) {
                pending=true
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.packageName)))
                return
            }
            pending=false
            val archive=activity.packageManager.getPackageArchiveInfo(target.absolutePath,0) ?: error("Некорректный APK")
            val release=candidate?.release ?: error("Релиз не выбран")
            val installed=activity.packageManager.getPackageInfo(activity.packageName,0)
            require(archive.packageName==activity.packageName && archive.longVersionCode==release.code &&
                archive.versionName==release.name && archive.longVersionCode>installed.longVersionCode) { "Неверный пакет или версия" }
            require(!UpdateChannel.isBeta(archive.versionName.orEmpty()) || betaEnabled(activity)) { "Бета-обновления отключены" }
            val uri=FileProvider.getUriForFile(activity,activity.packageName+".updates",target)
            activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch(e:Exception) { error(e) }
    }
    fun resume() { if(pending && activity.packageManager.canRequestPackageInstalls()) install() }
}
