package com.udprdp.sender

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ActivityInfo
import android.view.animation.DecelerateInterpolator
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.StateListDrawable
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import com.udprdp.common.Ui
import org.json.JSONArray
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Local console UI. Game input and the capture/transport pipeline stay independent. */
class ConsoleLauncherActivity:Activity() {
    companion object {
        fun openIntent(context:Context)=Intent(context,ConsoleLauncherActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
    private enum class Page { HOME, LIBRARY, WALLPAPERS, AVATARS }
    private enum class Drawer { PROFILE, APPEARANCE }
    private data class Avatar(val id:String,val label:String,val icon:Int,val color:Int)
    private val avatars=listOf(
        Avatar("profile","Профиль",R.drawable.console_profile,0xFF79D7AE.toInt()),
        Avatar("gamepad","Геймпад",R.drawable.console_gamepad,0xFF79D7AE.toInt()),
        Avatar("bolt","Молния",R.drawable.console_avatar_bolt,0xFFE9C47A.toInt()),
        Avatar("star","Звезда",R.drawable.console_avatar_star,0xFFA8BDF0.toInt()),
        Avatar("shield","Щит",R.drawable.console_avatar_shield,0xFFB4A3E5.toInt())
    )
    private var avatarId="profile"
    private var shell:FrameLayout?=null
    private var content:LinearLayout?=null
    private var drawer:Drawer?=null
    private var drawerLayer:FrameLayout?=null
    private var drawerPanel:LinearLayout?=null
    private val drawerControls=mutableListOf<View>()
    private var drawerReturnFocus:View?=null
    private data class App(val component:ComponentName,val title:String) {
        val pkg:String get()=component.packageName
    }
    private val prefs by lazy { getSharedPreferences("console_library",MODE_PRIVATE) }
    private val main=Handler(Looper.getMainLooper())
    private var page=Page.HOME
    private var seenSession=false
    private var inactiveSince=0L
    private var resumed=false
    private var waitingForLandscape=false
    private var lastStick=0L
    private var stickDirection=0
    private var lastDirection=0
    private var lastDirectionAt=0L
    private var lastDirectionFromStick=false
    private data class Press(val event:KeyEvent,val focus:View?,val page:Page,val drawer:Drawer?,val menu:Long)
    private var pendingPress:Press?=null
    private var headerStatus:TextView?=null
    private var wallpaper:ConsoleWallpaper?=null
    private var preferredFocus:View?=null
    private var profileButton:View?=null
    private var dialog:AlertDialog?=null
    private var installed:List<App> = emptyList()
    private var pinned=mutableListOf<String>()
    private var theme=ConsoleTheme.GREEN_STATIC
    private var libraryScroll:ScrollView?=null
    private var libraryOffset=0
    private val appTag=mutableMapOf<View,App>()
    private val controls=mutableListOf<View>()
    // Use logical viewport dimensions rather than stream resolution or raw pixels.
    private val layoutScale:Float get() {
        val c=resources.configuration
        val w=c.screenWidthDp.takeIf { it>0 } ?: 640
        val h=c.screenHeightDp.takeIf { it>0 } ?: 360
        return minOf(w/640f,h/360f).coerceIn(0.65f,1.15f)
    }
    private fun dp(value:Int)=Ui.dp(this,(value*layoutScale).roundToInt())
    private fun sp(value:Float)=value*layoutScale
    private fun sessionActive()=StreamService.running && StreamService.screenControlEnabled
    private val refresh=object:Runnable {
        override fun run() {
            if(isFinishing||isDestroyed||!resumed)return
            if(sessionActive()){seenSession=true;inactiveSince=0L}
            else {
                val now=SystemClock.elapsedRealtime()
                if(inactiveSince==0L)inactiveSince=now
                // Give the Shizuku cleanup a chance to restore HOME before opening Settings.
                if(seenSession && !holdsHome() || now-inactiveSince>=8000L) {
                    leaveInactiveHome();return
                }
            }
            if(waitingForLandscape && (resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE || StreamService.consoleReady))render(prefs.getString("last_tile_v1",null))
            updateStatus()
            main.postDelayed(this,1500L)
        }
    }

    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        seenSession=sessionActive()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        theme=ConsoleTheme.fromId(prefs.getString("wallpaper_v1",null))
        avatarId=prefs.getString("avatar_v1","profile") ?: "profile"
        pinned=readPinned()
        installed=apps()
        immersive();render(prefs.getString("last_tile_v1",null))
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent);setIntent(intent)
        requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        dialog?.dismiss();dialog=null
        installed=apps();pinned=readPinned()
        page=Page.HOME;render(prefs.getString("last_tile_v1",null))
    }
    override fun onResume() {
        super.onResume();resumed=true;immersive()
        if(requestedOrientation!=ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        if(seenSession && !sessionActive() && !holdsHome()){finish();return}
        main.removeCallbacks(refresh);main.post(refresh)
        updateAnimation()
    }
    override fun onPause() {
        resumed=false;resetInput()
        main.removeCallbacks(refresh);updateAnimation()
        super.onPause()
    }
    override fun onDestroy() {
        resumed=false;wallpaper?.setAnimating(false);wallpaper=null
        main.removeCallbacks(refresh);dialog?.dismiss();super.onDestroy()
    }
    override fun onConfigurationChanged(config:Configuration) {
        super.onConfigurationChanged(config)
        val oldDrawer=drawer
        val focus=if(oldDrawer==null)currentFocus?.tag as? String else drawerReturnFocus?.tag as? String
        libraryOffset=libraryScroll?.scrollY ?: libraryOffset
        dialog?.dismiss();dialog=null
        render(focus);immersive()
        if(oldDrawer!=null && !waitingForLandscape)showDrawer(oldDrawer,false)
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus){immersive();ensureFocus()}
        else resetInput()
        updateAnimation()
    }
    private fun holdsHome()=runCatching {
        getSystemService(android.app.role.RoleManager::class.java).isRoleHeld(android.app.role.RoleManager.ROLE_HOME)
    }.getOrDefault(false)
    private fun leaveInactiveHome() {
        // A reboot or loss of the privileged service can leave the HOME role assigned.
        // Never keep the user trapped in an inactive console.
        if(holdsHome()) {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_HOME_SETTINGS)) }
                .onFailure { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
        }
        finish()
    }
    private fun updateAnimation() {
        wallpaper?.setAnimating(resumed && hasWindowFocus() && theme.dynamic && ValueAnimator.areAnimatorsEnabled())
    }
    @Suppress("DEPRECATION")
    private fun immersive() {
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }
    private fun updateStatus() {
        val pads=InputDevice.getDeviceIds().any { id -> InputDevice.getDevice(id)?.let {
            it.supportsSource(InputDevice.SOURCE_GAMEPAD)||it.supportsSource(InputDevice.SOURCE_JOYSTICK)
        }==true }
        val charge=getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val info=(if(StreamService.connected)"● Wi-Fi" else "○ Wi-Fi")+"    "+(if(pads)"● Геймпад" else "○ Геймпад")+
            (if(charge in 0..100)"    $charge%" else "")
        if(headerStatus?.text?.toString()!=info)headerStatus?.text=info
    }
    private fun text(value:String,size:Float,color:Int=Color.WHITE,bold:Boolean=false)=TextView(this).apply {
        text=value;textSize=sp(size);setTextColor(color);includeFontPadding=false
        if(bold)typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    }
    @Suppress("DEPRECATION")
    private fun apps():List<App> {
        val intent=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(intent,0).mapNotNull { item ->
            val info=item.activityInfo ?: return@mapNotNull null
            if(info.packageName==packageName || !info.enabled || !info.exported)return@mapNotNull null
            App(ComponentName(info.packageName,info.name),item.loadLabel(packageManager).toString())
        }.distinctBy { it.pkg }.sortedBy { it.title.lowercase(Locale.ROOT) }
    }
    private fun readPinned():MutableList<String> {
        val raw=prefs.getString("packages_v2",null) ?: prefs.getString("apps","[]")
        val packages=runCatching {
            val array=JSONArray(raw)
            MutableList(array.length()) {
                val value=array.getString(it)
                ComponentName.unflattenFromString(value)?.packageName ?: value
            }.filter { it.isNotBlank() && it!=packageName }.distinct().toMutableList()
        }.getOrDefault(mutableListOf())
        if(!prefs.contains("packages_v2"))prefs.edit().putString("packages_v2",JSONArray(packages).toString()).apply()
        return packages
    }
    private fun savePinned(items:List<String>):Boolean {
        val clean=items.distinct()
        if(!prefs.edit().putString("packages_v2",JSONArray(clean).toString()).commit()) {
            Toast.makeText(this,"Не удалось сохранить библиотеку",Toast.LENGTH_LONG).show();return false
        }
        pinned=clean.toMutableList()
        return true
    }
    private fun togglePinned(app:App) {
        val items=pinned.toMutableList()
        if(!items.remove(app.pkg))items.add(app.pkg)
        val offset=libraryScroll?.scrollY ?: 0
        if(savePinned(items)){libraryOffset=offset;render(app.pkg)}
    }
    private fun tileBackground(fill:Int=theme.tileColor,selected:Boolean=false)=StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed),Ui.shape(this@ConsoleLauncherActivity,theme.focusColor,12,Ui.mint))
        addState(intArrayOf(android.R.attr.state_focused),Ui.shape(this@ConsoleLauncherActivity,fill,12,Ui.mint).apply { setStroke(dp(2),Ui.mint) })
        addState(intArrayOf(),Ui.shape(this@ConsoleLauncherActivity,fill,12,if(selected)Ui.mint else Ui.outline))
        setExitFadeDuration(120)
    }
    private fun register(view:View,key:String,inDrawer:Boolean=false,onClick:()->Unit) {
        view.id=View.generateViewId();view.tag=key
        view.isClickable=true;view.isFocusable=true;view.isFocusableInTouchMode=true
        view.setOnClickListener { onClick() }
        view.setOnFocusChangeListener { v,focused ->
            if(focused) {
                preferredFocus=v
                if(!inDrawer && page==Page.HOME && appTag.containsKey(v))prefs.edit().putString("last_tile_v1",key).apply()
            }
        }
        (if(inDrawer)drawerControls else controls).add(view)
    }
    private fun activeControls()=if(drawer!=null)drawerControls else controls
    private fun ensureFocus():View? {
        val active=activeControls()
        currentFocus?.takeIf { it.isEnabled && it in active }?.let { return it }
        val target=preferredFocus?.takeIf { it in active && it.isAttachedToWindow && it.isEnabled && it.isShown }
            ?: active.firstOrNull { it.isAttachedToWindow && it.isEnabled && it.isShown }
        return target?.takeIf { it.requestFocus() }
    }
    private fun moveFocus(direction:Int) {
        val from=ensureFocus() ?: return
        val explicit=when(direction) {
            View.FOCUS_LEFT -> from.nextFocusLeftId
            View.FOCUS_RIGHT -> from.nextFocusRightId
            View.FOCUS_UP -> from.nextFocusUpId
            View.FOCUS_DOWN -> from.nextFocusDownId
            else -> View.NO_ID
        }
        val target=if(explicit!=View.NO_ID)findViewById<View>(explicit) else from.focusSearch(direction)
        target?.takeIf { it in activeControls() && it.isEnabled && it.isShown }?.let {
            if(it.requestFocus())it.requestRectangleOnScreen(Rect(0,0,it.width,it.height),false)
        }
    }
    private fun avatar()=avatars.firstOrNull { it.id==avatarId } ?: avatars.first()
    private fun avatarView(option:Avatar,size:Int)=ImageView(this).apply {
        setImageResource(option.icon);scaleType=ImageView.ScaleType.FIT_CENTER
        if(option.id!="profile" && option.id!="gamepad")setColorFilter(option.color)
        background=Ui.shape(this@ConsoleLauncherActivity,Ui.field,100,Ui.outline)
        setPadding(dp(size/5),dp(size/5),dp(size/5),dp(size/5))
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private fun profile():View=FrameLayout(this).apply {
        setPadding(dp(4),dp(4),dp(4),dp(4))
        descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS
        background=tileBackground()
        addView(avatarView(avatar(),32),FrameLayout.LayoutParams(dp(32),dp(32),Gravity.CENTER))
        contentDescription="Профиль пользователя"
        register(this,"profile") { showDrawer(Drawer.PROFILE) }
    }
    private fun drawerItem(key:String,label:String,action:()->Unit):View=TextView(this).apply {
        text=label;textSize=sp(14f);setTextColor(Color.WHITE)
        gravity=Gravity.CENTER_VERTICAL;setPadding(dp(12),0,dp(10),0)
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        background=tileBackground()
        register(this,key,true,action)
    }
    private fun showDrawer(next:Drawer,animate:Boolean=true) {
        val host=shell ?: return
        val wasOpen=drawer!=null
        if(!wasOpen)drawerReturnFocus=currentFocus?.takeIf { it in controls } ?: profileButton
        drawerPanel?.animate()?.cancel()
        drawerLayer?.let { it.animate().cancel();host.removeView(it) }
        drawerControls.clear();drawer=next;stickDirection=0
        content?.descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val layer=FrameLayout(this)
        drawerLayer=layer
        val scrim=View(this).apply {
            setBackgroundColor(0x70000000);setOnClickListener { closeDrawer() }
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        layer.addView(scrim,FrameLayout.LayoutParams(-1,-1))
        val panel=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(12),dp(12),dp(12),dp(10))
            background=Ui.shape(this@ConsoleLauncherActivity,Ui.panel,22,Ui.outline)
            isClickable=true
            descendantFocusability=ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        drawerPanel=panel
        val header=LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            addView(avatarView(avatar(),34),LinearLayout.LayoutParams(dp(34),dp(34)))
            addView(text(if(next==Drawer.PROFILE)"Профиль" else "Оформление",18f,Color.WHITE,true),
                LinearLayout.LayoutParams(0,-2,1f).apply { leftMargin=dp(12) })
        }
        panel.addView(header,LinearLayout.LayoutParams(-1,dp(42)))
        val items=if(next==Drawer.PROFILE)listOf(
            drawerItem("library","Библиотека") { navigate(Page.LIBRARY) },
            drawerItem("appearance","Оформление") { showDrawer(Drawer.APPEARANCE) },
            drawerItem("stop","Завершить трансляцию") { confirmStop() }
        ) else listOf(
            drawerItem("wallpapers","Обои") { navigate(Page.WALLPAPERS) },
            drawerItem("avatars","Иконка пользователя") { navigate(Page.AVATARS) },
            drawerItem("back","Назад") { showDrawer(Drawer.PROFILE) }
        )
        val list=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        items.forEachIndexed { index,item ->
            list.addView(item,LinearLayout.LayoutParams(-1,dp(42)).apply { topMargin=dp(6) })
            item.nextFocusUpId=items.getOrNull(index-1)?.id ?: item.id
            item.nextFocusDownId=items.getOrNull(index+1)?.id ?: item.id
            item.nextFocusLeftId=item.id;item.nextFocusRightId=item.id
        }
        val scroll=ScrollView(this).apply {
            isVerticalScrollBarEnabled=false;isFillViewport=false
            descendantFocusability=ViewGroup.FOCUS_AFTER_DESCENDANTS
            addView(list,FrameLayout.LayoutParams(-1,-2))
        }
        panel.addView(scroll,LinearLayout.LayoutParams(-1,0,1f).apply { topMargin=dp(8) })
        hints(panel,"A" to "Выбрать","B" to "Назад")
        val width=minOf(dp(268),(host.width.takeIf { it>0 } ?: resources.displayMetrics.widthPixels)*3/4)
        layer.addView(panel,FrameLayout.LayoutParams(width,-1,Gravity.START).apply {
            topMargin=dp(10);bottomMargin=dp(10);leftMargin=dp(10)
        })
        host.addView(layer,FrameLayout.LayoutParams(-1,-1))
        preferredFocus=items.firstOrNull()
        preferredFocus?.requestFocus()
        panel.post { if(drawerPanel===panel)ensureFocus() }
        if(animate && ValueAnimator.areAnimatorsEnabled()) {
            scrim.alpha=0f
            scrim.animate().alpha(1f).setDuration(200).start()
            panel.alpha=0f
            panel.translationX=if(wasOpen)-dp(12).toFloat() else -width.toFloat()
            panel.animate().translationX(0f).alpha(1f).setDuration(240)
                .setInterpolator(DecelerateInterpolator()).start()
        }
    }
    private fun closeDrawer(animate:Boolean=true) {
        val host=shell ?: return
        val layer=drawerLayer ?: return
        val panel=drawerPanel
        val restore=drawerReturnFocus
        drawer=null;drawerLayer=null;drawerPanel=null;drawerReturnFocus=null
        drawerControls.clear();stickDirection=0
        content?.descendantFocusability=ViewGroup.FOCUS_AFTER_DESCENDANTS
        preferredFocus=restore?.takeIf { it in controls } ?: profileButton
        preferredFocus?.requestFocus()
        if(animate && ValueAnimator.areAnimatorsEnabled() && panel!=null) {
            layer.getChildAt(0)?.setOnClickListener(null)
            panel.animate().cancel()
            panel.animate().translationX(-panel.width.toFloat()).setDuration(180).start()
            layer.animate().alpha(0f).setDuration(180).withEndAction { host.removeView(layer) }.start()
        } else host.removeView(layer)
    }
    private fun glyphTile(key:String,title:String,glyph:String,action:()->Unit):View=LinearLayout(this).apply {
        orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
        setPadding(dp(8),dp(6),dp(8),dp(6))
        descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS
        background=tileBackground()
        addView(text(glyph,30f,Ui.mint).apply { gravity=Gravity.CENTER },LinearLayout.LayoutParams(-1,0,1f))
        addView(text(title,13f,Color.WHITE,true).apply { gravity=Gravity.CENTER;maxLines=2 },LinearLayout.LayoutParams(-1,dp(32)))
        contentDescription=title
        register(this,key,onClick=action)
    }
    private fun appTile(app:App,library:Boolean):View=LinearLayout(this).apply {
        orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
        setPadding(dp(6),dp(6),dp(6),dp(6))
        descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val selected=app.pkg in pinned
        background=tileBackground(selected=library && selected)
        val icon=ImageView(this@ConsoleLauncherActivity).apply {
            scaleType=ImageView.ScaleType.FIT_CENTER
            setImageDrawable(runCatching { packageManager.getActivityIcon(app.component) }.getOrNull())
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val image=FrameLayout(this@ConsoleLauncherActivity)
        image.addView(icon,FrameLayout.LayoutParams(dp(if(library)42 else 48),dp(if(library)42 else 48),Gravity.CENTER))
        if(library) {
            image.addView(text(if(selected)"✓" else "+",15f,Ui.mint,true).apply { gravity=Gravity.CENTER },
                FrameLayout.LayoutParams(dp(20),dp(20),Gravity.TOP or Gravity.END))
        }
        addView(image,LinearLayout.LayoutParams(-1,0,1f))
        addView(text(app.title,13f,Color.WHITE,true).apply {
            gravity=Gravity.CENTER;maxLines=2;ellipsize=TextUtils.TruncateAt.END
        },LinearLayout.LayoutParams(-1,dp(32)))
        contentDescription=app.title+if(library)if(selected)", на главном экране" else ", добавить на главный экран" else ""
        appTag[this]=app
        register(this,app.pkg) { if(library)togglePinned(app) else launch(app) }
    }
    private fun linkRow(row:List<View>,above:View?) {
        row.forEachIndexed { index,v ->
            v.nextFocusLeftId=row.getOrNull(index-1)?.id ?: v.id
            v.nextFocusRightId=row.getOrNull(index+1)?.id ?: v.id
            if(above!=null)v.nextFocusUpId=above.id
        }
        if(above!=null && row.isNotEmpty())above.nextFocusDownId=row.first().id
    }
    private fun horizontalTiles(parent:LinearLayout,tiles:List<View>,size:Int,height:Int) {
        val scroll=HorizontalScrollView(this).apply {
            isFillViewport=true;isHorizontalScrollBarEnabled=false
            descendantFocusability=ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        val row=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL }
        tiles.forEachIndexed { index,tile ->
            row.addView(tile,LinearLayout.LayoutParams(dp(size),dp(height)).apply { if(index<tiles.lastIndex)rightMargin=dp(8) })
        }
        scroll.addView(row,FrameLayout.LayoutParams(-2,-1))
        parent.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        linkRow(tiles,profileButton)
    }
    private fun title(parent:LinearLayout,value:String) {
        parent.addView(text(value,19f,Color.WHITE,true),LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(8);bottomMargin=dp(8) })
    }
    private fun hints(parent:LinearLayout,vararg items:Pair<String,String>) {
        val row=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL }
        items.forEachIndexed { index,(key,label) ->
            val tile=LinearLayout(this).apply {
                orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
                background=Ui.shape(this@ConsoleLauncherActivity,theme.tileColor,10,Ui.outline)
                setPadding(dp(6),dp(4),dp(8),dp(4))
                addView(text(key,11f,Ui.mint,true).apply {
                    gravity=Gravity.CENTER
                    background=Ui.shape(this@ConsoleLauncherActivity,Ui.field,6,Ui.outline)
                },LinearLayout.LayoutParams(dp(20),dp(20)))
                addView(text(label,11f,Ui.muted),LinearLayout.LayoutParams(-2,-2).apply { leftMargin=dp(5) })
            }
            row.addView(tile,LinearLayout.LayoutParams(-2,-2).apply { if(index>0)leftMargin=dp(6) })
        }
        val scroll=HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled=false;isFocusable=false
            descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS
            addView(row,FrameLayout.LayoutParams(-2,-2))
        }
        parent.addView(scroll,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(6) })
    }
    private fun navigate(next:Page) {
        if(next==Page.LIBRARY && page!=Page.LIBRARY){installed=apps();libraryOffset=0}
        closeDrawer(false)
        page=next
        render(if(next==Page.HOME)prefs.getString("last_tile_v1",null) else null,true)
    }
    private fun render(focusKey:String?=null,animate:Boolean=false) {
        resetInput()
        closeDrawer(false)
        wallpaper?.setAnimating(false)
        controls.clear();appTag.clear();preferredFocus=null;profileButton=null;libraryScroll=null
        waitingForLandscape=resources.configuration.orientation!=Configuration.ORIENTATION_LANDSCAPE && !StreamService.consoleReady
        if(waitingForLandscape) {
            headerStatus=null;content=null;wallpaper=null
            val loading=FrameLayout(this).apply {
                setBackgroundColor(Ui.ink)
                addView(text("Подготовка консоли…",18f,Ui.muted),FrameLayout.LayoutParams(-2,-2,Gravity.CENTER))
            }
            shell=loading;setContentView(loading);return
        }
        val root=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(16),dp(10),dp(16),dp(10))
            descendantFocusability=ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        wallpaper=ConsoleWallpaper(theme)
        val host=FrameLayout(this).apply { background=wallpaper }
        shell=host;content=root
        host.addView(root,FrameLayout.LayoutParams(-1,-1))
        val header=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL }
        val profile=profile()
        profileButton=profile
        header.addView(profile,LinearLayout.LayoutParams(dp(42),dp(42)))
        header.addView(View(this),LinearLayout.LayoutParams(0,1,1f))
        headerStatus=text("",11f,0xFFC9D2CD.toInt()).apply {
            background=Ui.shape(this@ConsoleLauncherActivity,theme.tileColor,12,Ui.outline)
            setPadding(dp(10),dp(7),dp(10),dp(7))
        }
        header.addView(headerStatus,LinearLayout.LayoutParams(-2,-2))
        root.addView(header,LinearLayout.LayoutParams(-1,dp(42)))
        when(page) {
            Page.HOME -> {
                title(root,"Мои игры и приложения")
                val available=installed.associateBy { it.pkg }
                val tiles=pinned.mapNotNull { available[it] }.map { appTile(it,false) }.toMutableList()
                tiles.add(glyphTile("add","Добавить","+") { navigate(Page.LIBRARY) })
                tileGrid(root,tiles,false)
                hints(root,"A" to "Открыть","X" to "Убрать","↑" to "Профиль")
            }
            Page.LIBRARY -> renderLibrary(root)
            Page.WALLPAPERS -> renderWallpapers(root)
            Page.AVATARS -> renderAvatars(root)
        }
        setContentView(host)
        if(animate && ValueAnimator.areAnimatorsEnabled()) {
            root.alpha=0.25f;root.translationX=dp(12).toFloat()
            root.animate().alpha(1f).translationX(0f).setDuration(190).setInterpolator(DecelerateInterpolator()).start()
        }
        val desired=controls.firstOrNull { it.tag==focusKey }
            ?: when(page) {
                Page.HOME -> controls.firstOrNull { it!=profile }
                Page.WALLPAPERS -> controls.firstOrNull { it.tag==theme.id }
                Page.AVATARS -> controls.firstOrNull { it.tag==avatarId }
                else -> controls.firstOrNull { it!=profile }
            } ?: profile
        preferredFocus=desired
        desired.requestFocus()
        root.post {
            if(root.isAttachedToWindow && !isFinishing) {
                if(page==Page.LIBRARY && focusKey==null && libraryOffset>0)libraryScroll?.scrollTo(0,libraryOffset)
                ensureFocus()
            }
        }
        updateStatus();updateAnimation()
    }
    private fun renderLibrary(root:LinearLayout) {
        title(root,"Библиотека")
        tileGrid(root,installed.map { appTile(it,true) },true)
        hints(root,"A" to "Добавить / убрать","B" to "Назад")
    }
    private fun tileGrid(root:LinearLayout,tiles:List<View>,library:Boolean) {
        val scroll=ScrollView(this).apply {
            isFillViewport=true;isVerticalScrollBarEnabled=false
            descendantFocusability=ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        if(library)libraryScroll=scroll
        val grid=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        val available=(resources.configuration.screenWidthDp-32*layoutScale).coerceAtLeast(1f)
        val cols=(available/(116*layoutScale)).toInt().coerceIn(3,10)
        val rows=tiles.chunked(cols)
        if(rows.isEmpty())grid.addView(text("Нет доступных приложений",14f,Ui.muted))
        rows.forEachIndexed { index,group ->
            val row=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
            group.forEachIndexed { col,tile ->
                row.addView(tile,LinearLayout.LayoutParams(0,dp(if(library)92 else 100),1f).apply { if(col>0)leftMargin=dp(8) })
                tile.nextFocusLeftId=group.getOrNull(col-1)?.id ?: tile.id
                tile.nextFocusRightId=group.getOrNull(col+1)?.id ?: tile.id
                tile.nextFocusUpId=rows.getOrNull(index-1)?.let { it[minOf(col,it.lastIndex)].id } ?: profileButton?.id ?: View.NO_ID
                tile.nextFocusDownId=rows.getOrNull(index+1)?.let { it[minOf(col,it.lastIndex)].id } ?: tile.id
            }
            repeat(cols-group.size){ row.addView(View(this),LinearLayout.LayoutParams(0,1,1f).apply { leftMargin=dp(8) }) }
            grid.addView(row,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(8) })
        }
        profileButton?.nextFocusDownId=rows.firstOrNull()?.firstOrNull()?.id ?: View.NO_ID
        scroll.addView(grid,FrameLayout.LayoutParams(-1,-2))
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
    }
    private fun renderWallpapers(root:LinearLayout) {
        title(root,"Обои")
        val tiles=ConsoleTheme.entries.map { option ->
            LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
                setPadding(dp(6),dp(6),dp(6),dp(6))
                descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS
                background=tileBackground(selected=theme==option)
                val preview=FrameLayout(this@ConsoleLauncherActivity).apply {
                    background=ConsoleWallpaper(option)
                    if(option.dynamic)addView(text("≈",30f,Ui.mint,true).apply { gravity=Gravity.CENTER },
                        FrameLayout.LayoutParams(dp(38),dp(38),Gravity.END or Gravity.TOP))
                }
                addView(preview,LinearLayout.LayoutParams(-1,0,1f))
                addView(text(option.label,15f,Color.WHITE,true).apply { gravity=Gravity.CENTER;maxLines=2 },
                    LinearLayout.LayoutParams(-1,dp(48)))
                contentDescription=option.label+if(theme==option)", выбрано" else ""
                register(this,option.id) {
                    if(prefs.edit().putString("wallpaper_v1",option.id).commit()) {
                        theme=option;render(option.id)
                    } else Toast.makeText(this@ConsoleLauncherActivity,"Не удалось сохранить обои",Toast.LENGTH_LONG).show()
                }
            }
        }
        horizontalTiles(root,tiles,144,122)
        hints(root,"A" to "Применить","B" to "Назад")
    }
    private fun renderAvatars(root:LinearLayout) {
        title(root,"Иконка пользователя")
        val tiles=avatars.map { option ->
            LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
                setPadding(dp(8),dp(8),dp(8),dp(8))
                descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS
                background=tileBackground(selected=avatarId==option.id)
                addView(avatarView(option,52),LinearLayout.LayoutParams(dp(52),dp(52)))
                addView(text(option.label,15f,Color.WHITE,true).apply { gravity=Gravity.CENTER },
                    LinearLayout.LayoutParams(-1,dp(42)))
                contentDescription=option.label+if(avatarId==option.id)", выбрано" else ""
                register(this,option.id) {
                    if(prefs.edit().putString("avatar_v1",option.id).commit()) {
                        avatarId=option.id;render(option.id)
                    } else Toast.makeText(this@ConsoleLauncherActivity,"Не удалось сохранить иконку",Toast.LENGTH_LONG).show()
                }
            }
        }
        horizontalTiles(root,tiles,110,110)
        hints(root,"A" to "Применить","B" to "Назад")
    }
    private fun showConfirmation(title:String,message:String,positive:String,action:()->Unit) {
        if(dialog?.isShowing==true)return
        pendingPress=null
        var dialogDirection=0
        var dialogPress:KeyEvent?=null
        val d=object:AlertDialog(this) {
            override fun dispatchGenericMotionEvent(event:MotionEvent):Boolean {
                if(!isPadMotion(event))return super.dispatchGenericMotionEvent(event)
                val direction=motionDirection(event,dialogDirection)
                if(direction!=0 && direction!=dialogDirection) {
                    val which=if(direction==View.FOCUS_LEFT || direction==View.FOCUS_UP)BUTTON_NEGATIVE else BUTTON_POSITIVE
                    getButton(which)?.requestFocus()
                }
                dialogDirection=direction
                return true
            }
        }.apply {
            setTitle(title);setMessage(message)
            setButton(AlertDialog.BUTTON_NEGATIVE,"Отмена",null as android.content.DialogInterface.OnClickListener?)
            setButton(AlertDialog.BUTTON_POSITIVE,positive,android.content.DialogInterface.OnClickListener { _,_ -> action() })
        }
        dialog=d
        d.setOnDismissListener { if(dialog===d)dialog=null;ensureFocus() }
        Ui.showDialog(this,d)
        listOf(AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_POSITIVE).forEach {
            d.getButton(it)?.isFocusableInTouchMode=true
        }
        d.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
        d.setOnKeyListener { _,key,event ->
            when(key) {
                KeyEvent.KEYCODE_BUTTON_B,KeyEvent.KEYCODE_BACK,
                KeyEvent.KEYCODE_BUTTON_A,KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if(event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0 && !event.isCanceled) {
                        dialogPress=KeyEvent(event)
                    } else if(event.action==KeyEvent.ACTION_UP) {
                        val down=dialogPress
                        dialogPress=null
                        if(down!=null && matches(down,event) && !event.isCanceled) {
                            if(key==KeyEvent.KEYCODE_BUTTON_B || key==KeyEvent.KEYCODE_BACK)d.dismiss()
                            else ((d.currentFocus as? Button) ?: d.getButton(AlertDialog.BUTTON_NEGATIVE))?.performClick()
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT,KeyEvent.KEYCODE_DPAD_UP,KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if(event.action==KeyEvent.ACTION_DOWN) {
                        val target=if(key==KeyEvent.KEYCODE_DPAD_LEFT || key==KeyEvent.KEYCODE_DPAD_UP)AlertDialog.BUTTON_NEGATIVE else AlertDialog.BUTTON_POSITIVE
                        d.getButton(target)?.requestFocus()
                    }
                    true
                }
                else -> false
            }
        }
    }
    private fun remove(app:App) {
        showConfirmation("Убрать с главного экрана?",app.title+" останется установленным на смартфоне.","Убрать") {
            if(savePinned(pinned.filter { it!=app.pkg }))render()
        }
    }
    private fun launch(app:App) {
        if(!sessionActive() || !StreamService.consoleReady) {
            Toast.makeText(this,"Дождитесь подключения к телевизору",Toast.LENGTH_SHORT).show();return
        }
        prefs.edit().putString("last_tile_v1",app.pkg).apply()
        runCatching { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(app.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)) }
            .onFailure { Toast.makeText(this,"Не удалось открыть приложение",Toast.LENGTH_SHORT).show() }
    }
    private fun confirmStop() {
        showConfirmation("Завершить трансляцию?","Экран и исходные настройки смартфона будут восстановлены.","Завершить") {
            if(StreamService.running)startService(Intent(this,StreamService::class.java).setAction(StreamService.STOP))
            finish()
        }
    }
    private fun sendMenu(action:String) {
        if(sessionActive())startService(Intent(this,StreamService::class.java).setAction(StreamService.CONSOLE_MENU).putExtra("action",action))
    }
    private fun navigateDirection(direction:Int) {
        if(StreamService.consoleMenuId>0L)
            sendMenu(if(direction==View.FOCUS_UP || direction==View.FOCUS_LEFT)"up" else "down")
        else moveFocus(direction)
    }
    private fun resetInput() {
        pendingPress=null;stickDirection=0;lastStick=0L;lastDirection=0;lastDirectionAt=0L
    }
    private fun matches(down:KeyEvent,up:KeyEvent)=down.keyCode==up.keyCode &&
        down.deviceId==up.deviceId && down.downTime==up.downTime
    private fun inputDirection(direction:Int,fromStick:Boolean) {
        val now=SystemClock.elapsedRealtime()
        if(direction==lastDirection && fromStick!=lastDirectionFromStick && now-lastDirectionAt<160L)return
        pendingPress=null
        lastDirection=direction;lastDirectionAt=now;lastDirectionFromStick=fromStick
        navigateDirection(direction)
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
            if(event.action==KeyEvent.ACTION_DOWN && !event.isCanceled)inputDirection(direction,false)
            return true
        }
        when(key) {
            KeyEvent.KEYCODE_MENU -> return true
            KeyEvent.KEYCODE_BUTTON_A,KeyEvent.KEYCODE_BUTTON_B,KeyEvent.KEYCODE_BUTTON_X,
            KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BACK,KeyEvent.KEYCODE_BUTTON_START -> {
                if(event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0 && !event.isCanceled) {
                    // Ignore overlapping key aliases until the original press is released.
                    if(pendingPress==null)pendingPress=Press(KeyEvent(event),ensureFocus(),page,drawer,StreamService.consoleMenuId)
                } else if(event.action==KeyEvent.ACTION_UP) {
                    val press=pendingPress ?: return true
                    if(!matches(press.event,event))return true
                    pendingPress=null
                    if(event.isCanceled || press.page!=page || press.drawer!=drawer || press.menu!=StreamService.consoleMenuId)return true
                    if(press.menu>0L) {
                        when(key) {
                            KeyEvent.KEYCODE_BUTTON_A,KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER -> sendMenu("select")
                            KeyEvent.KEYCODE_BUTTON_B,KeyEvent.KEYCODE_BACK,KeyEvent.KEYCODE_BUTTON_START -> sendMenu("cancel")
                        }
                    } else when(key) {
                        KeyEvent.KEYCODE_BUTTON_A,KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER ->
                            press.focus?.takeIf { it===currentFocus && it in activeControls() && it.isEnabled && it.isShown }?.performClick()
                        KeyEvent.KEYCODE_BUTTON_B,KeyEvent.KEYCODE_BACK -> onBackPressed()
                        KeyEvent.KEYCODE_BUTTON_X -> {
                            val app=press.focus?.takeIf { it===currentFocus && it in activeControls() }?.let { appTag[it] }
                            if(app!=null){if(page==Page.LIBRARY)togglePinned(app) else if(page==Page.HOME)remove(app)}
                        }
                    }
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
    private fun isPadMotion(event:MotionEvent)=event.actionMasked==MotionEvent.ACTION_MOVE &&
        (event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.isFromSource(InputDevice.SOURCE_GAMEPAD))
    private fun motionDirection(event:MotionEvent,previous:Int):Int {
        val hx=event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hy=event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val hat=abs(hx)>0.5f || abs(hy)>0.5f
        val x=if(hat)hx else event.getAxisValue(MotionEvent.AXIS_X)
        val y=if(hat)hy else event.getAxisValue(MotionEvent.AXIS_Y)
        val threshold=if(previous==0)0.55f else 0.35f
        return when {
            abs(x)>threshold && abs(x)>=abs(y) -> if(x>0)View.FOCUS_RIGHT else View.FOCUS_LEFT
            abs(y)>threshold -> if(y>0)View.FOCUS_DOWN else View.FOCUS_UP
            else -> 0
        }
    }
    override fun dispatchGenericMotionEvent(event:MotionEvent):Boolean {
        if(isPadMotion(event)) {
            val dir=motionDirection(event,stickDirection)
            val now=SystemClock.elapsedRealtime()
            if(dir!=0 && (dir!=stickDirection || now-lastStick>=220L)){inputDirection(dir,true);lastStick=now}
            stickDirection=dir
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }
    @Deprecated("Gamepad Back")
    override fun onBackPressed() {
        if(drawer!=null) {
            if(drawer==Drawer.APPEARANCE)showDrawer(Drawer.PROFILE) else closeDrawer()
            return
        }
        when(page) {
            Page.LIBRARY -> { navigate(Page.HOME);showDrawer(Drawer.PROFILE,false) }
            Page.WALLPAPERS,Page.AVATARS -> { navigate(Page.HOME);showDrawer(Drawer.APPEARANCE,false) }
            Page.HOME -> if(!sessionActive())leaveInactiveHome()
        }
    }
}
