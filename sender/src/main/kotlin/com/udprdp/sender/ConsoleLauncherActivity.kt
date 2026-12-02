package com.udprdp.sender

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.StateListDrawable
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.*
import com.udprdp.common.Ui
import org.json.JSONArray
import java.util.Locale
import kotlin.math.abs

/** Local game library. No launcher role, overlay, or interception of in-game input. */
class ConsoleLauncherActivity:Activity() {
    companion object {
        fun openIntent(context:Context)=Intent(context,ConsoleLauncherActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
    private data class App(val component:ComponentName,val title:String)
    private val prefs by lazy { getSharedPreferences("console_library",MODE_PRIVATE) }
    private val main=Handler(Looper.getMainLooper())
    private var seenSession=false
    private var startedAt=0L
    private var lastStick=0L
    private var stickDirection=0
    private var status:TextView?=null
    private var headerStatus:TextView?=null
    private var displayButton:Button?=null
    private var addTile:View?=null
    private var focusedApp:App?=null
    private var preferredFocus:View?=null
    private fun ensureFocus():View? {
        val current=currentFocus
        if(current!=null && current.isClickable && current.isEnabled)return current
        val target=preferredFocus?.takeIf { it.isAttachedToWindow && it.isEnabled } ?: addTile
        target?.requestFocus()
        return target
    }
    private fun moveFocus(direction:Int) {
        val from=ensureFocus() ?: return
        from.focusSearch(direction)?.takeIf { it.isEnabled }?.requestFocus()
    }
    private var dialog:AlertDialog?=null
    private val backgroundColor=Color.rgb(18,24,21)
    private val tileColor=Color.rgb(28,42,35)
    private fun dp(value:Int)=Ui.dp(this,value)
    private val refresh=object:Runnable {
        override fun run() {
            if(isFinishing||isDestroyed)return
            if(StreamService.running && StreamService.screenControlEnabled)seenSession=true
            else if(seenSession || SystemClock.elapsedRealtime()-startedAt>8000L) { finish();return }
            val summary=StreamService.lockedSummary
            val caption=when {
                !StreamService.running -> "Запуск режима консоли…"
                StreamService.reconnecting -> "Восстановление соединения…"
                !StreamService.connected -> StreamService.startupStatus.ifBlank { "Подключение к ТВ…" }
                else -> summary.ifBlank { "Трансляция активна" }
            }
            if(status?.text?.toString()!=caption)status?.text=caption
            val pads=InputDevice.getDeviceIds().any { id -> InputDevice.getDevice(id)?.let {
                it.supportsSource(InputDevice.SOURCE_GAMEPAD)||it.supportsSource(InputDevice.SOURCE_JOYSTICK)
            }==true }
            val charge=getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val info=(if(StreamService.connected)"● Wi-Fi" else "○ Wi-Fi")+"    "+(if(pads)"● Геймпад" else "○ Геймпад")+
                (if(charge in 0..100)"    $charge%" else "")
            if(headerStatus?.text?.toString()!=info)headerStatus?.text=info
            displayButton?.let {
                val text=if(StreamService.screenOffWanted)"Включить экран" else "Выключить экран"
                if(it.text.toString()!=text)it.text=text
                it.isEnabled=StreamService.running && StreamService.screenControlEnabled
            }
            main.postDelayed(this,750L)
        }
    }

    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        startedAt=SystemClock.elapsedRealtime()
        seenSession=StreamService.running && StreamService.screenControlEnabled
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        immersive()
        render()
    }
    override fun onResume() {
        super.onResume();immersive()
        if(seenSession && (!StreamService.running||!StreamService.screenControlEnabled)){finish();return}
        main.removeCallbacks(refresh);main.post(refresh)
    }
    override fun onPause() { main.removeCallbacks(refresh);super.onPause() }
    override fun onDestroy() { main.removeCallbacks(refresh);dialog?.dismiss();super.onDestroy() }
    override fun onConfigurationChanged(config:Configuration) {
        super.onConfigurationChanged(config)
        dialog?.dismiss();dialog=null
        render()
        immersive()
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus){immersive();ensureFocus()}
    }
    @Suppress("DEPRECATION")
    private fun immersive() {
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }
    private fun text(value:String,size:Float,color:Int=Color.WHITE,bold:Boolean=false)=TextView(this).apply {
        text=value;textSize=size;setTextColor(color)
        if(bold)typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    }
    private fun line()=View(this).apply { setBackgroundColor(Ui.outline) }
    private fun action(title:String,primary:Boolean=false,onClick:()->Unit)=Button(this).apply {
        text=title;textSize=14f;Ui.styleButton(this@ConsoleLauncherActivity,this,primary)
        isFocusable=true;isFocusableInTouchMode=true;setOnClickListener { onClick() }
    }

    @Suppress("DEPRECATION")
    private fun apps():List<App> = packageManager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
        .mapNotNull { item ->
            val info=item.activityInfo ?: return@mapNotNull null
            if(info.packageName==packageName)return@mapNotNull null
            App(ComponentName(info.packageName,info.name),item.loadLabel(packageManager).toString())
        }.distinctBy { it.component.packageName }.sortedBy { it.title.lowercase(Locale.ROOT) }
    private fun saved():MutableList<String> {
        val raw=prefs.getString("packages_v2",null) ?: prefs.getString("apps","[]")
        val packages=runCatching {
            val array=JSONArray(raw)
            MutableList(array.length()) {
                val value=array.getString(it)
                ComponentName.unflattenFromString(value)?.packageName ?: value
            }.filter { it.isNotBlank() && it!=packageName }.distinct().toMutableList()
        }.getOrDefault(mutableListOf())
        if(!prefs.contains("packages_v2"))store(packages)
        return packages
    }
    private fun store(items:List<String>):Boolean {
        // Persist on selection before rebuilding UI, including abrupt session exit.
        val ok=prefs.edit().putString("packages_v2",JSONArray(items.distinct()).toString()).commit()
        if(!ok)Toast.makeText(this,"Не удалось сохранить библиотеку",Toast.LENGTH_LONG).show()
        return ok
    }
    private fun tileBackground()=StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed),Ui.shape(this@ConsoleLauncherActivity,Ui.accent,16,Ui.mint))
        addState(intArrayOf(android.R.attr.state_focused),Ui.shape(this@ConsoleLauncherActivity,tileColor,16,Ui.mint).apply { setStroke(dp(3),Ui.mint) })
        addState(intArrayOf(),Ui.shape(this@ConsoleLauncherActivity,tileColor,16,Ui.outline))
    }
    private fun tile(app:App?):View = LinearLayout(this).apply {
        orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
        setPadding(dp(12),dp(12),dp(12),dp(12))
        background=tileBackground();isClickable=true;isFocusable=true;isFocusableInTouchMode=true
        descendantFocusability=android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        contentDescription=app?.title ?: "Добавить игру"
        if(app==null) {
            addView(text("+",44f,Ui.mint).apply { gravity=Gravity.CENTER },LinearLayout.LayoutParams(-1,dp(70)))
        } else {
            addView(ImageView(this@ConsoleLauncherActivity).apply {
                scaleType=ImageView.ScaleType.FIT_CENTER
                setImageDrawable(runCatching { packageManager.getActivityIcon(app.component) }.getOrNull())
            },LinearLayout.LayoutParams(dp(82),dp(82)))
        }
        addView(text(app?.title ?: "Добавить игру",17f,Color.WHITE,true).apply {
            gravity=Gravity.CENTER;maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END
            setPadding(0,dp(10),0,0)
        },LinearLayout.LayoutParams(-1,-2))
        setOnFocusChangeListener { view,focused -> if(focused){focusedApp=app;preferredFocus=view} }
        setOnClickListener { if(app==null)pickApp() else launch(app) }
        if(app!=null)setOnLongClickListener { remove(app);true }
    }
    private fun render(focusComponent:ComponentName?=focusedApp?.component) {
        val root=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;setBackgroundColor(backgroundColor)
            setPadding(dp(28),dp(16),dp(28),dp(16))
        }
        val header=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL }
        header.addView(ImageView(this).apply { setImageResource(R.drawable.console_gamepad);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(dp(32),dp(32)).apply { rightMargin=dp(10) })
        header.addView(text("UDP-RDP",24f,Color.WHITE,true),LinearLayout.LayoutParams(0,-2,1f))
        headerStatus=text("○ Wi-Fi",13f,Ui.mint)
        header.addView(headerStatus,LinearLayout.LayoutParams(-2,-2))
        root.addView(header,LinearLayout.LayoutParams(-1,dp(44)))
        root.addView(line(),LinearLayout.LayoutParams(-1,dp(1)).apply { topMargin=dp(8);bottomMargin=dp(14) })
        root.addView(text("РЕЖИМ КОНСОЛИ",14f,Ui.mint))
        root.addView(text("Моя библиотека",28f,Color.WHITE,true),LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(5) })
        val scroll=HorizontalScrollView(this).apply {
            isFillViewport=true;isHorizontalScrollBarEnabled=false
            descendantFocusability=android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        val row=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER }
        val available=apps().associateBy { it.component.packageName }
        val games=saved().mapNotNull { available[it] }
        var focus:View?=null
        for(game in games) {
            val view=tile(game)
            row.addView(view,LinearLayout.LayoutParams(dp(164),dp(162)).apply { rightMargin=dp(12) })
            if(game.component==focusComponent)focus=view
        }
        val plus=tile(null)
        row.addView(plus,LinearLayout.LayoutParams(dp(164),dp(162)))
        addTile=plus
        scroll.addView(row,FrameLayout.LayoutParams(-2,-1))
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        status=text("Подключение…",15f,Ui.muted).apply { gravity=Gravity.CENTER }
        root.addView(status,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(10) })
        root.addView(line(),LinearLayout.LayoutParams(-1,dp(1)).apply { bottomMargin=dp(8) })
        val footer=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL }
        footer.addView(text("A  Выбрать     B  Назад     X  Удалить",13f,Ui.mint),LinearLayout.LayoutParams(0,-2,1f))
        displayButton=action(if(StreamService.screenOffWanted)"Включить экран" else "Выключить экран") {
            if(StreamService.running && StreamService.screenControlEnabled)
                startService(Intent(this,StreamService::class.java).setAction(StreamService.DISPLAY_POWER_SET).putExtra("screenOff",!StreamService.screenOffWanted))
        }
        footer.addView(displayButton,LinearLayout.LayoutParams(-2,dp(48)).apply { rightMargin=dp(8) })
        footer.addView(action("Меню") {
            if(StreamService.running && StreamService.screenControlEnabled)startService(Intent(this,StreamService::class.java).setAction(StreamService.CONSOLE_MENU).putExtra("action","open"))
        },LinearLayout.LayoutParams(-2,dp(48)).apply { rightMargin=dp(8) })
        footer.addView(action("Завершить") { confirmStop() },LinearLayout.LayoutParams(-2,dp(48)))
        root.addView(footer,LinearLayout.LayoutParams(-1,-2))
        setContentView(root)
        preferredFocus=focus ?: plus
        preferredFocus?.requestFocus()
        root.post { if(root.isAttachedToWindow && dialog?.isShowing!=true)ensureFocus() }
    }
    private fun pickApp() {
        if(dialog?.isShowing==true)return
        val current=saved()
        val choices=apps().filter { it.component.packageName !in current }
        if(choices.isEmpty()) { Toast.makeText(this,"Нет других приложений для добавления",Toast.LENGTH_SHORT).show();return }
        val d=AlertDialog.Builder(this).setTitle("Добавить игру или приложение")
            .setItems(choices.map { it.title }.toTypedArray()) { _,which ->
                val app=choices[which]
                current.add(app.component.packageName);if(store(current))render(app.component)
            }.setNegativeButton("Назад",null).create()
        showListDialog(d)
    }
    private fun showListDialog(d:AlertDialog) {
        dialog=d
        d.setOnDismissListener { if(dialog===d)dialog=null }
        Ui.showDialog(this,d)
        d.listView?.let { list ->
            list.isFocusable=true;list.isFocusableInTouchMode=true;list.requestFocus();list.setSelection(0)
            d.setOnKeyListener { _,key,event ->
                if(key==KeyEvent.KEYCODE_BUTTON_B) {
                    if(event.action==KeyEvent.ACTION_UP)d.dismiss()
                    true
                } else if(key==KeyEvent.KEYCODE_BUTTON_A || key==KeyEvent.KEYCODE_BUTTON_X || key==KeyEvent.KEYCODE_DPAD_CENTER || key==KeyEvent.KEYCODE_ENTER) {
                    if(event.action==KeyEvent.ACTION_UP) {
                        val pos=list.selectedItemPosition.takeIf { it>=0 } ?: list.firstVisiblePosition
                        val child=list.getChildAt(pos-list.firstVisiblePosition)
                        if(pos>=0 && child!=null)list.performItemClick(child,pos,list.adapter.getItemId(pos))
                    }
                    true
                } else false
            }
        }
    }
    private fun remove(app:App) {
        if(dialog?.isShowing==true)return
        val d=AlertDialog.Builder(this).setTitle("Убрать из библиотеки?")
            .setMessage(app.title+" останется установленным на смартфоне.")
            .setNegativeButton("Отмена",null).setPositiveButton("Убрать") { _,_ ->
                val items=saved();items.remove(app.component.packageName);if(store(items))render(null)
            }.create()
        dialog=d;d.setOnDismissListener { if(dialog===d)dialog=null };Ui.showDialog(this,d)
    }
    private fun launch(app:App) {
        if(!StreamService.running || !StreamService.consoleReady) {
            Toast.makeText(this,"Дождитесь подготовки режима консоли",Toast.LENGTH_SHORT).show();return
        }
        runCatching { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(app.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)) }
            .onFailure { Toast.makeText(this,"Не удалось открыть приложение",Toast.LENGTH_SHORT).show() }
    }
    private fun confirmStop() {
        if(dialog?.isShowing==true)return
        val d=AlertDialog.Builder(this).setTitle("Завершить режим консоли?")
            .setNegativeButton("Продолжить",null).setPositiveButton("Завершить") { _,_ ->
                if(StreamService.running)startService(Intent(this,StreamService::class.java).setAction(StreamService.STOP))
                finish()
            }.create()
        dialog=d;d.setOnDismissListener { if(dialog===d)dialog=null };Ui.showDialog(this,d)
    }
    override fun dispatchKeyEvent(event:KeyEvent):Boolean {
        val key=event.keyCode
        val direction=when(key) {
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            else -> 0
        }
        if(direction!=0) {
            if(event.action==KeyEvent.ACTION_DOWN)moveFocus(direction)
            return true
        }
        if(key in setOf(KeyEvent.KEYCODE_BUTTON_A,KeyEvent.KEYCODE_BUTTON_B,KeyEvent.KEYCODE_BUTTON_X,KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_BUTTON_START)) {
            if(event.action==KeyEvent.ACTION_UP)when(key) {
                KeyEvent.KEYCODE_BUTTON_A,KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER -> ensureFocus()?.performClick()
                KeyEvent.KEYCODE_BUTTON_START -> if(StreamService.consoleMenuId==0L)startService(Intent(this,StreamService::class.java).setAction(StreamService.CONSOLE_MENU).putExtra("action","open"))
                KeyEvent.KEYCODE_BUTTON_B -> onBackPressed()
                KeyEvent.KEYCODE_BUTTON_X -> focusedApp?.let { remove(it) } ?: pickApp()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }
    override fun dispatchGenericMotionEvent(event:MotionEvent):Boolean {
        if(event.actionMasked==MotionEvent.ACTION_MOVE && (event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.isFromSource(InputDevice.SOURCE_GAMEPAD))) {
            val hx=event.getAxisValue(MotionEvent.AXIS_HAT_X)
            val hy=event.getAxisValue(MotionEvent.AXIS_HAT_Y)
            val x=if(abs(hx)>0.5f)hx else event.getAxisValue(MotionEvent.AXIS_X)
            val y=if(abs(hy)>0.5f)hy else event.getAxisValue(MotionEvent.AXIS_Y)
            val dir=when {
                abs(x)>0.55f && abs(x)>=abs(y) -> if(x>0)View.FOCUS_RIGHT else View.FOCUS_LEFT
                abs(y)>0.55f -> if(y>0)View.FOCUS_DOWN else View.FOCUS_UP
                else -> 0
            }
            val now=SystemClock.elapsedRealtime()
            if(dir!=0 && (dir!=stickDirection || now-lastStick>=220L)) {
                moveFocus(dir);lastStick=now
            }
            stickDirection=dir
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }
    @Deprecated("Gamepad Back")
    override fun onBackPressed() {
        if(StreamService.running && StreamService.screenControlEnabled) {
            GamepadHomeService.leavingLibrary()
            moveTaskToBack(true)
        } else finish()
    }
}
