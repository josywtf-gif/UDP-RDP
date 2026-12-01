package com.udprdp.sender

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.media.MediaCodecList
import android.media.projection.MediaProjectionManager
import android.media.projection.MediaProjectionConfig
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.*
import com.udprdp.common.*
import rikka.shizuku.Shizuku

class MainActivity: Activity() {
    private lateinit var discovery: Discovery
    private lateinit var updater: Updater
    private lateinit var codec: Spinner
    private lateinit var transport: Spinner
    private lateinit var resolution: Spinner
    private lateinit var fps: Spinner
    private lateinit var bitrate: SeekBar
    private lateinit var mode: Spinner
    private lateinit var key: Spinner
    private lateinit var low: Switch
    private lateinit var noB: Switch
    private lateinit var realtime: Switch
    private lateinit var qpGuard: Switch
    private lateinit var encoderHeadroom: Switch
    private lateinit var asyncEncoder: Switch
    private lateinit var videoQos: Switch
    private lateinit var status: TextView
    private lateinit var devices: LinearLayout
    private data class Seen(val tv: Tv, var seenAt: Long)
    private val found = linkedMapOf<String, Seen>()
    private val deviceRows = linkedMapOf<String, LinearLayout>()
    private val deviceNames = linkedMapOf<String, TextView>()
    private val deviceDetails = linkedMapOf<String, TextView>()
    private lateinit var searchProgress: ProgressBar
    private var wasRunning = false
    private val availableForMs = 4500L
    private val prefs by lazy { getSharedPreferences("settings",MODE_PRIVATE) }
    private val projection by lazy { getSystemService(MediaProjectionManager::class.java) }
    private val supported by lazy {
        listOf("video/avc","video/hevc").filter { mime ->
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { it.isEncoder && it.isHardwareAccelerated && it.supportedTypes.any { t -> t.equals(mime,true) } }
        }
    }
    private val backgroundColor = Ui.ink
    private val panelColor = Ui.panel
    private val borderColor = Ui.outline
    private val mutedColor = Ui.muted
    private val accentColor = Ui.mint
    private lateinit var screen: LinearLayout
    private lateinit var home: LinearLayout
    private lateinit var settings: LinearLayout
    private lateinit var summary: TextView
    private lateinit var appSettings: LinearLayout
    private lateinit var tvLow: Switch
    private lateinit var tvSurface: Switch
    private lateinit var tvWifi: Switch
    private lateinit var tvBalanced: Switch
    private lateinit var transmitAudio: Switch
    private lateinit var tvOverlay: Switch
    private lateinit var saveReport: Switch
    private lateinit var screenOff: Switch
    private var changingScreenOff=false
    private val screenPermissionListener=Shizuku.OnRequestPermissionResultListener { code, result ->
        if(code==41) handler.post {
            if(!isDestroyed && ::screenOff.isInitialized) {
                if(result==PackageManager.PERMISSION_GRANTED) screenOff.isChecked=true
                else Toast.makeText(this,"Нет разрешения Shizuku",Toast.LENGTH_LONG).show()
            }
        }
    }
    private val deviceButtons = linkedMapOf<String, Button>()
    private val presetButtons = mutableListOf<Button>()
    private var pendingAddress: String? = null
    private var captureRequested = false
    private lateinit var connectionTitle: TextView
    private lateinit var settingsNotice: TextView
    private var page = 0
    private var pendingUntil = 0L
    private var stoppingUntil = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val refreshTask = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            refreshConnection()
            handler.postDelayed(this, 350L)
        }
    }

    private fun dp(value: Int) = Ui.dp(this, value)
    private fun stack() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun line() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun shape(color: Int, radius: Int = 18, stroke: Int? = null) =
        Ui.shape(this,color,radius,stroke)
    private fun label(value: String, size: Float = 14f, color: Int = Color.WHITE, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    private fun LinearLayout.space(height: Int) {
        addView(View(this@MainActivity), LinearLayout.LayoutParams(1, dp(height)))
    }
    private fun LinearLayout.full(view: View) {
        addView(view, LinearLayout.LayoutParams(-1, -2))
    }
    private fun card(parent: LinearLayout, title: String, description: String? = null): LinearLayout {
        val body = stack().apply {
            background = shape(panelColor, 20, borderColor)
            setPadding(dp(16), dp(15), dp(16), dp(16))
            full(label(title, 17f, Color.WHITE, true))
            if (description != null) {
                space(4)
                full(label(description, 13f, mutedColor))
            }
            space(12)
        }
        parent.full(body)
        parent.space(12)
        return body
    }
    private fun button(value: String, primary: Boolean = false, callback: () -> Unit) =
        Button(this).apply {
            text = value
            textSize = 14f
            isAllCaps = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = 0f
            stateListAnimator = null
            setButtonStyle(this, primary)
            setOnClickListener { callback() }
        }
    private fun setButtonStyle(button: Button, primary: Boolean, danger: Boolean = false) =
        Ui.styleButton(this,button,primary,danger)
    private fun section(parent: LinearLayout, title: String, description: String, expanded: Boolean = false): LinearLayout {
        val outer = stack().apply {
            background = shape(panelColor,20,borderColor)
            setPadding(dp(16),dp(8),dp(16),dp(10))
        }
        val heading = line()
        val words = stack().apply {
            full(label(title,17f,Color.WHITE,true))
            space(3);full(label(description,12f,mutedColor))
        }
        heading.addView(words,LinearLayout.LayoutParams(0,-2,1f))
        val body = stack().apply { visibility=if(expanded) View.VISIBLE else View.GONE }
        val arrow = Ui.iconButton(this,com.udprdp.common.R.drawable.ui_chevron,"Раскрыть раздел $title") {
            body.visibility=if(body.visibility==View.VISIBLE) View.GONE else View.VISIBLE
        }
        fun syncArrow() {
            arrow.rotation=if(body.visibility==View.VISIBLE) 180f else 0f
            arrow.contentDescription=if(body.visibility==View.VISIBLE) "Свернуть раздел $title" else "Раскрыть раздел $title"
        }
        heading.addView(arrow,LinearLayout.LayoutParams(dp(48),dp(48)))
        heading.setOnClickListener { arrow.performClick();syncArrow() }
        arrow.setOnClickListener {
            body.visibility=if(body.visibility==View.VISIBLE) View.GONE else View.VISIBLE
            syncArrow()
        }
        outer.full(heading)
        body.space(10)
        outer.full(body)
        syncArrow()
        parent.full(outer);parent.space(12)
        return body
    }
    private fun spinner(root: LinearLayout, title: String, values: List<String>, id: String, default: Int = 0): Spinner {
        root.full(label(title, 13f, mutedColor))
        val field = Spinner(this).apply spinnerField@{
            adapter = object : ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_spinner_item, values) {
                override fun getView(position:Int,convertView:View?,parent:android.view.ViewGroup):View =
                    label(getItem(position).orEmpty(),15f).apply {
                        gravity=Gravity.CENTER_VERTICAL;minHeight=dp(48)
                    }
                override fun getDropDownView(position:Int,convertView:View?,parent:android.view.ViewGroup):View =
                    label(getItem(position).orEmpty(),15f,if(position==this@spinnerField.selectedItemPosition) accentColor else Color.WHITE).apply {
                        gravity=Gravity.CENTER_VERTICAL;minHeight=dp(52)
                        setPadding(dp(16),dp(9),dp(16),dp(9))
                        if(position==this@spinnerField.selectedItemPosition) background=shape(Ui.field,12)
                    }
            }
            backgroundTintList=ColorStateList.valueOf(mutedColor)
            setPopupBackgroundDrawable(shape(panelColor,16,borderColor))
            setPadding(dp(10),0,dp(8),0)
            if (values.isNotEmpty()) setSelection(prefs.getInt(id, default).coerceIn(0, values.lastIndex))
            minimumHeight = dp(48)
            contentDescription = title
        }
        root.full(field)
        root.space(7)
        field.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                refreshSummary()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { refreshSummary() }
        }
        return field
    }
    private fun toggle(root: LinearLayout, title: String, id: String, default: Boolean) = Switch(this).apply {
        text = title
        textSize = 14f
        setTextColor(Color.WHITE)
        minHeight = dp(52)
        setPadding(0, dp(7), 0, dp(7))
        isChecked = prefs.getBoolean(id, default)
        switchMinWidth=dp(44)
        thumbTintList=ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(accentColor,mutedColor))
        trackTintList=ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(Color.rgb(44,100,92),Ui.field))
        root.full(this)
    }
    private fun scrolling(parent: LinearLayout): LinearLayout {
        val body = stack().apply {
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(body, android.widget.FrameLayout.LayoutParams(-1, -2))
        }
        parent.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return body
    }
    private fun header(parent: LinearLayout, title: String, subtitle: String, buttonText: String, callback: () -> Unit) {
        val bar = line().apply { setPadding(dp(18), dp(12), dp(18), dp(12)) }
        if(buttonText!="⚙") {
            val back=Ui.iconButton(this,com.udprdp.common.R.drawable.ui_back,"Назад",callback)
            bar.addView(back,LinearLayout.LayoutParams(dp(48),dp(48)).apply { rightMargin=dp(12) })
        }
        val titles = stack().apply {
            full(label(title,25f,Color.WHITE,true))
            space(3);full(label(subtitle,12f,mutedColor))
        }
        bar.addView(titles,LinearLayout.LayoutParams(0,-2,1f))
        if(buttonText=="⚙") bar.addView(
            Ui.iconButton(this,com.udprdp.common.R.drawable.ui_settings,"Настройки приложения",callback),
            LinearLayout.LayoutParams(dp(48),dp(48)))
        parent.full(bar)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        updater = Updater(this, "UDP-RDP-sender.apk")
        migrateQualitySettings()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // Center the entire page on wider phone/tablet windows without stretching cards.
        screen = object : LinearLayout(this) {
            override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
                val available=(View.MeasureSpec.getSize(widthMeasureSpec)-paddingLeft-paddingRight).coerceAtLeast(0)
                val pageWidth=minOf(available,dp(600))
                for(index in 0 until childCount) getChildAt(index).layoutParams.width=pageWidth
                super.onMeasure(widthMeasureSpec,heightMeasureSpec)
            }
        }.apply {
            orientation=LinearLayout.VERTICAL
            gravity=Gravity.CENTER_HORIZONTAL
            setBackgroundColor(backgroundColor)
            isFocusableInTouchMode = true
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            screen.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
                insets
            }
        }
        home = stack()
        settings = stack().apply { visibility = View.GONE }
        screen.addView(home, LinearLayout.LayoutParams(-1, -1))
        screen.addView(settings, LinearLayout.LayoutParams(-1, -1))
        appSettings = stack().apply { visibility = View.GONE }
        screen.addView(appSettings, LinearLayout.LayoutParams(-1, -1))

        header(home, "UDP-RDP", "Локальная трансляция экрана", "⚙") { showPage(2) }
        val main = scrolling(home)
        val connection = card(main, "Подключение")
        connectionTitle = label("Поиск телевизоров…",16f,accentColor,true)
        val stateRow=line()
        searchProgress=ProgressBar(this).apply { isIndeterminate=true;indeterminateTintList=ColorStateList.valueOf(accentColor) }
        stateRow.addView(searchProgress,LinearLayout.LayoutParams(dp(22),dp(22)).apply { rightMargin=dp(10) })
        stateRow.addView(connectionTitle,LinearLayout.LayoutParams(0,-2,1f))
        connection.full(stateRow);connection.space(5)
        status=label("Откройте UDP-RDP на телевизоре в той же сети.",13f,mutedColor)
        connection.full(status)
        devices=stack()
        connection.full(devices)

        val profile = card(main, "Качество трансляции")
        summary = label("", 18f, Color.WHITE, true)
        profile.full(summary)
        profile.space(10)
        val profiles = line()
        StreamQualityPreset.entries.forEachIndexed { index, preset ->
            val choice = button(preset.label) {
                applyPreset(preset)
                refreshSummary()
            }.apply { textSize = 12f; minWidth = 0; minimumWidth = 0; setPadding(dp(3), dp(8), dp(3), dp(8)) }
            presetButtons.add(choice)
            profiles.addView(choice, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index > 0) leftMargin = dp(5)
            })
        }
        profile.full(profiles)
        profile.space(8)
        profile.full(button("Параметры видео и сети") { showPage(1) }.apply {
            gravity=Gravity.CENTER_VERTICAL or Gravity.START
            setCompoundDrawablesWithIntrinsicBounds(0,0,com.udprdp.common.R.drawable.ui_next,0)
        })
        header(settings, "Видео и сеть", "Параметры трансляции", "Назад") { showPage(0) }
        val options = scrolling(settings)
        settingsNotice = label("", 13f, accentColor)
        options.full(settingsNotice)
        options.space(10)
        val video = section(options, "Видео", "Кодек, разрешение, FPS и битрейт", true)
        codec = spinner(video, "Аппаратный кодек", supported.map { if (it == "video/avc") "H.264 / AVC" else "H.265 / HEVC" }, "codec")
        resolution = spinner(video, "Разрешение", StreamResolution.entries.map{it.label}, "resolution", 1)
        fps = spinner(video, "Частота кадров", listOf("30", "60", "90", "120"), "fps", 1)
        val rate = label("", 16f, Color.WHITE, true)
        video.full(rate)
        bitrate = SeekBar(this).apply {
            max = 48
            progress = prefs.getInt("bitrate_v3", 12).coerceIn(2, 50) - 2
            rate.text = "Битрейт: " + (progress + 2) + " Мбит/с"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    rate.text = "Битрейт: " + (p + 2) + " Мбит/с"
                    refreshSummary()
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        video.full(bitrate)
        mode = spinner(video, "Режим битрейта", listOf("CBR", "VBR"), "mode")

        val latency = section(options, "Задержка и кодер", "Производительность и ключевые кадры")
        key = spinner(latency, "Интервал ключевых кадров", listOf("0.5 с", "1 с", "2 с", "5 с", "10 с (игровой)", "20 с", "30 с", "60 с"), "key_interval_v4", 4)
        low = toggle(latency, "Режим низкой задержки (Low Latency)", "low", true)
        noB = toggle(latency, "Отключить B-кадры", "noB", true)
        realtime = toggle(latency, "Приоритет реального времени", "realtime", true)
        encoderHeadroom = toggle(latency, "Резерв производительности кодера ×2 (эксперимент)", "encoder_headroom_v71", false)
        asyncEncoder = toggle(latency, "Асинхронный кодер (с автоматическим откатом)", "async_encoder_v70", true)
        qpGuard = toggle(latency, "Ограничивать тяжёлые I-кадры (эксперимент)", "qp_guard_v2", false)

        val receiver = section(options, "Воспроизведение на ТВ", "Декодер, вывод, Wi-Fi и звук")
        tvLow = toggle(receiver, "Низкая задержка декодера", "tv_low", true)
        tvSurface = toggle(receiver, "SurfaceView (выкл. — TextureView)", "tv_surface", true)
        tvBalanced = toggle(receiver, "Адаптивная плавность кадров", "tv_balanced", true)
        tvWifi = toggle(receiver, "Wi-Fi High Performance (ТВ с Android до 14)", "tv_wifi_high", false)
        // Preserve the effective old preference: either old switch could disable audio.
        if(!prefs.contains("transmit_audio")) {
            prefs.edit().putBoolean("transmit_audio",prefs.getBoolean("audio",true) && !prefs.getBoolean("tv_mute",false))
                .remove("audio").remove("tv_mute").apply()
        }
        transmitAudio=toggle(receiver,"Передача звука","transmit_audio",true)
        transmitAudio.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("transmit_audio",checked).apply()
            if(StreamService.running) {
                if(checked && checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),12)
                else startService(Intent(this,StreamService::class.java).setAction(StreamService.AUDIO).putExtra("audio",checked))
            }
        }

        header(appSettings, "Настройки", "Диагностика и приложение", "Назад") { showPage(0) }
        val appOptions = scrolling(appSettings)
        val diagnostic = section(appOptions, "Диагностика", "Показ, отчёт и транспорт", true)
        // Do not carry an old XOR or forced Smooth preference into the new engine.
        transport = spinner(diagnostic, "Транспорт для диагностики", listOf("Адаптивный RTP / UDP (обычный режим)", "TCP (тест)"), "transport_v4")
        videoQos = toggle(diagnostic, "Приоритет Wi-Fi AF41 (эксперимент)", "video_qos", false)
        tvOverlay = toggle(diagnostic, "Показывать показатели на ТВ", "tv_overlay", true)
        saveReport = toggle(diagnostic, "Сохранять отчёт в Download", "save_report", true)
        val power = section(appOptions, "Экран смартфона", "Экспериментально · Android 15+ и Shizuku", true)
        screenOff = toggle(power, "Выключать экран", "screen_off_stream", false)
        screenOff.isEnabled=Build.VERSION.SDK_INT>=35
        power.full(label("Отключает физический дисплей при трансляции. Для восстановления остановите трансляцию на ТВ. Требуется запущенный Shizuku.",13f,mutedColor))
        Shizuku.addRequestPermissionResultListener(screenPermissionListener)
        screenOff.setOnCheckedChangeListener { _, checked ->
            if(!changingScreenOff) {
                if(checked && !DisplayPowerController.authorized()) {
                    changingScreenOff=true
                    screenOff.isChecked=false
                    changingScreenOff=false
                    prefs.edit().putBoolean("screen_off_stream",false).apply()
                    val requested=runCatching {
                        if(Build.VERSION.SDK_INT>=35 && Shizuku.pingBinder() && !Shizuku.isPreV11() && !Shizuku.shouldShowRequestPermissionRationale()) {
                            Shizuku.requestPermission(41);true
                        } else false
                    }.getOrDefault(false)
                    if(!requested)Toast.makeText(this,"Запустите Shizuku и разрешите доступ UDP-RDP",Toast.LENGTH_LONG).show()
                } else {
                    prefs.edit().putBoolean("screen_off_stream",checked).apply()
                    if(StreamService.running)startService(Intent(this,StreamService::class.java).setAction(StreamService.DISPLAY_POWER).putExtra("screenOff",checked))
                }
            }
        }
        val app = section(appOptions, "Приложение", "Версия " + Ui.version(this), true)
        app.full(button("Проверить обновления") { updater.check() })

        setContentView(screen)
        screen.requestApplyInsets()
        screen.requestFocus()
        pendingAddress=savedInstanceState?.getString("pendingAddress")
        captureRequested=savedInstanceState?.getBoolean("captureRequested") ?: false
        refreshSummary()
        refreshConnection()
        discovery = Discovery(this, false) { tv -> runOnUiThread {
            if (!isDestroyed && tv.ip.isNotBlank()) {
                found[tv.ip]=Seen(tv,SystemClock.elapsedRealtime())
                refreshConnection()
            }
        } }
        discovery.quietWhen = { StreamService.running }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
    }

    private fun showPage(next: Int) {
        if (page != 0) save()
        page = next
        home.visibility = if (next == 0) View.VISIBLE else View.GONE
        settings.visibility = if (next == 1) View.VISIBLE else View.GONE
        appSettings.visibility = if (next == 2) View.VISIBLE else View.GONE
        refreshSummary()
        refreshConnection()
    }
    private fun ensureDeviceRow(address:String,name:String) {
        if(address in deviceRows)return
        val row=line().apply {
            background=shape(Ui.field,14)
            setPadding(dp(12),dp(8),dp(8),dp(8))
        }
        val nameView=label(name,14f,Color.WHITE,true)
        val detail=label("Доступен",12f,mutedColor)
        val info=stack().apply { full(nameView);space(3);full(detail) }
        row.addView(info,LinearLayout.LayoutParams(0,-2,1f))
        val connect=button("Старт",true) { deviceAction(address) }.apply {
            minWidth=0;minimumWidth=0;setPadding(dp(8),dp(8),dp(8),dp(8))
        }
        row.addView(connect,LinearLayout.LayoutParams(dp(82),-2).apply { leftMargin=dp(8) })
        deviceRows[address]=row;deviceButtons[address]=connect
        deviceNames[address]=nameView;deviceDetails[address]=detail
        devices.addView(row,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(10) })
    }
    private fun removeDeviceRow(address:String) {
        deviceRows.remove(address)?.let { devices.removeView(it) }
        deviceButtons.remove(address);deviceNames.remove(address);deviceDetails.remove(address)
    }
    private fun deviceAction(address: String) {
        if (StreamService.running) {
            if (address != StreamService.targetAddress || stoppingUntil>SystemClock.elapsedRealtime()) return
            stoppingUntil = SystemClock.elapsedRealtime() + 5000L
            startService(Intent(this, StreamService::class.java).setAction(StreamService.STOP))
            refreshConnection()
        } else if (!captureRequested && pendingUntil <= SystemClock.elapsedRealtime()) {
            begin(address)
        }
    }
    private fun refreshSummary() {
        if (!::summary.isInitialized || !::codec.isInitialized || !::resolution.isInitialized ||
            !::fps.isInitialized || !::bitrate.isInitialized || !::transport.isInitialized) return
        val res = StreamResolution.entries.getOrNull(resolution.selectedItemPosition)?.label ?: "—"
        val rate = fps.selectedItem?.toString() ?: "—"
        val coding = codec.selectedItem?.toString()?.substringBefore(" /") ?: "Нет кодека"
        val network = listOf("Adaptive RTP / RS FEC", "TCP · тест")
            .getOrElse(transport.selectedItemPosition) { "—" }
        summary.text = "$res · $rate FPS · $coding\n${bitrate.progress + 2} Мбит/с · $network"
        val chosen = selectedProfile()
        // A custom combination is displayed normally, with no preset highlighted.
        presetButtons.forEachIndexed { index, choice -> setButtonStyle(choice, chosen == index) }
    }
    private fun refreshConnection() {
        if (!::devices.isInitialized || !::settingsNotice.isInitialized) return
        val running=StreamService.running
        val now=SystemClock.elapsedRealtime()
        if(running) { pendingUntil=0L;pendingAddress=null }
        if(!running) stoppingUntil=0L
        if(!running&&!captureRequested&&pendingUntil<=now) pendingAddress=null
        val pending=!running&&(captureRequested||pendingUntil>now)
        val stopping=running&&stoppingUntil>now
        val address=if(running) StreamService.targetAddress else pendingAddress
        if(wasRunning&&!running) found.clear()
        wasRunning=running
        found.entries.removeAll { now-it.value.seenAt>availableForMs }
        deviceRows.keys.toList().filter { it !in found && it!=address }.forEach { removeDeviceRow(it) }
        found.forEach { (host,seen) -> ensureDeviceRow(host,seen.tv.name.ifBlank { "UDP-RDP · "+seen.tv.model }) }
        if(address!=null) ensureDeviceRow(address,prefs.getString("last_tv_name","Телевизор") ?: "Телевизор")
        val title=when {
            stopping -> "Остановка…"
            running&&StreamService.reconnecting -> "Попытка подключения"
            running&&StreamService.connected -> "Трансляция активна"
            running&&StreamService.startupStatus.isNotBlank() -> StreamService.startupStatus
            running||pending -> "Подключение…"
            found.isEmpty() -> "Поиск телевизоров…"
            else -> "Выберите телевизор"
        }
        if(connectionTitle.text.toString()!=title) connectionTitle.text=title
        searchProgress.visibility=if((found.isEmpty()&&!running&&!pending)||(running&&!StreamService.connected&&StreamService.startupStatus.isNotBlank())) View.VISIBLE else View.GONE
        val detail=when {
            running&&StreamService.lockedSummary.isNotBlank() -> StreamService.lockedSummary
            running||pending -> "Управление трансляцией"
            found.isEmpty() -> "Откройте UDP-RDP на телевизоре в той же сети."
            else -> "Доступно устройств: "+found.size
        }
        if(status.text.toString()!=detail) status.text=detail
        deviceButtons.forEach { (host,button) ->
            val current=address==host
            val caption=when {
                current&&stopping -> "…"
                current&&running -> "Стоп"
                current&&pending -> "…"
                else -> "Старт"
            }
            if(button.text.toString()!=caption) {
                button.text=caption;setButtonStyle(button,true,current&&running)
            }
            button.isEnabled=if(running) current&&!stopping else !pending&&host in found
            button.alpha=if(button.isEnabled) 1f else 0.5f
            val name=found[host]?.tv?.name?.takeIf { it.isNotBlank() }
            if(name!=null&&deviceNames[host]?.text?.toString()!=name)deviceNames[host]?.text=name
            val duplicate=name!=null&&found.values.count { it.tv.name==name }>1
            val secondary=when {
                current&&stopping -> "Остановка…"
                current&&running&&StreamService.reconnecting -> "Попытка подключения"
                current&&running&&StreamService.connected -> "Трансляция активна"
                current&&running&&StreamService.startupStatus.isNotBlank() -> StreamService.startupStatus
                current&&(running||pending) -> "Подключение…"
                duplicate -> host
                else -> "Доступен"
            }
            if(deviceDetails[host]?.text?.toString()!=secondary)deviceDetails[host]?.text=secondary
        }
        val notice=if(running) "Звук меняется сразу. Остальные параметры — при следующем запуске." else "Настройки сохраняются автоматически."
        if(settingsNotice.text.toString()!=notice)settingsNotice.text=notice
    }

    override fun onSaveInstanceState(outState:Bundle) {
        outState.putString("pendingAddress",pendingAddress)
        outState.putBoolean("captureRequested",captureRequested)
        super.onSaveInstanceState(outState)
    }
    override fun onStart() { super.onStart(); discovery.start(); handler.post(refreshTask) }
    override fun onStop() { handler.removeCallbacks(refreshTask); discovery.stop(); found.clear(); super.onStop() }
    override fun onPause() { save(); super.onPause() }
    override fun onDestroy() { Shizuku.removeRequestPermissionResultListener(screenPermissionListener);super.onDestroy() }
    override fun onResume() { super.onResume(); updater.resume(); refreshConnection() }
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (page != 0) showPage(0) else super.onBackPressed()
    }
    private fun selectedProfile():Int = StreamQualityPreset.entries.indexOfFirst {
        it.resolutionIndex==resolution.selectedItemPosition && it.fpsIndex==fps.selectedItemPosition && it.mbps==bitrate.progress+2
    }
    private fun applyPreset(preset:StreamQualityPreset) {
        // Presets only set quality. Keep codec, transport, sound and latency
        // preferences chosen independently by the user.
        resolution.setSelection(preset.resolutionIndex)
        fps.setSelection(preset.fpsIndex)
        bitrate.progress=preset.mbps-2
        save()
    }
    private fun migrateQualitySettings() {
        if(prefs.getBoolean("fixed_presets_v1",false))return
        val res=prefs.getInt("resolution",0)
        val rate=prefs.getInt("fps",1)
        val mbps=prefs.getInt("bitrate_v3",14)
        val oldDefault=res==0 && rate==1 && mbps==14
        val oldQuality=res==0 && rate==0 && mbps==18
        val edit=prefs.edit().remove("preflight_auto_v1").remove("adaptive_native_v3")
        val next=when {
            !prefs.contains("resolution") || oldDefault -> StreamQualityPreset.BALANCE
            oldQuality -> StreamQualityPreset.QUALITY
            else -> null
        }
        if(next!=null)edit.putInt("resolution",next.resolutionIndex).putInt("fps",next.fpsIndex).putInt("bitrate_v3",next.mbps)
        edit.putBoolean("fixed_presets_v1",true).apply()
    }
    private fun captureIntent():Intent =
        if(Build.VERSION.SDK_INT>=34) projection.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else projection.createScreenCaptureIntent()
    private fun save() {
        prefs.edit().remove("ip").putInt("codec",codec.selectedItemPosition)
            .putInt("resolution",resolution.selectedItemPosition).putInt("fps",fps.selectedItemPosition)
            .putInt("bitrate_v3",bitrate.progress+2).remove("transport_v3").putInt("transport_v4",transport.selectedItemPosition).putInt("mode",mode.selectedItemPosition).putInt("key_interval_v4",key.selectedItemPosition)
            .putBoolean("encoder_headroom_v71",encoderHeadroom.isChecked).putBoolean("async_encoder_v70",asyncEncoder.isChecked).remove("probe_baseline").remove("qp_guard").putBoolean("qp_guard_v2",qpGuard.isChecked).putBoolean("video_qos",videoQos.isChecked).putBoolean("low",low.isChecked).putBoolean("noB",noB.isChecked).putBoolean("realtime",realtime.isChecked)
            .putBoolean("tv_low",tvLow.isChecked).putBoolean("tv_surface",tvSurface.isChecked)
            .putBoolean("tv_balanced",tvBalanced.isChecked).putBoolean("tv_wifi_high",tvWifi.isChecked)
            .putBoolean("transmit_audio",transmitAudio.isChecked).putBoolean("tv_overlay",tvOverlay.isChecked)
            .putBoolean("save_report",saveReport.isChecked).apply()
    }
    private fun begin(address:String) {
        if(StreamService.running || captureRequested || pendingUntil > SystemClock.elapsedRealtime()) { Toast.makeText(this,"Сначала завершите текущее подключение",Toast.LENGTH_SHORT).show(); return }
        val seen=found[address]
        if(seen==null||SystemClock.elapsedRealtime()-seen.seenAt>availableForMs) {
            refreshConnection()
            Toast.makeText(this,"Телевизор больше недоступен",Toast.LENGTH_SHORT).show();return
        }
        if(supported.isEmpty()) { Toast.makeText(this,"Аппаратный кодер не найден",Toast.LENGTH_LONG).show();return }
        prefs.edit().putString("last_tv_name",seen.tv.name.ifBlank { "Телевизор" }).apply()
        save()
        captureRequested = true
        pendingAddress = address
        refreshConnection()
        if(transmitAudio.isChecked && checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),11)
        else startActivityForResult(captureIntent(),20)
    }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray) {
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==11) { if(results.firstOrNull()!=PackageManager.PERMISSION_GRANTED) transmitAudio.isChecked=false; startActivityForResult(captureIntent(),20) }
        if(code==12) {
            if(results.firstOrNull()==PackageManager.PERMISSION_GRANTED) {
                if(StreamService.running && transmitAudio.isChecked) startService(Intent(this,StreamService::class.java).setAction(StreamService.AUDIO).putExtra("audio",true))
            } else transmitAudio.isChecked=false
        }
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=20) return
        captureRequested = false
        if(resultCode!=RESULT_OK || data==null) { pendingAddress = null; refreshConnection(); return }
        val address=pendingAddress ?: return
        if(supported.isEmpty()) { pendingAddress=null;refreshConnection();return }
        val i=Intent(this,StreamService::class.java).setAction(StreamService.START)
            .putExtra("permission",data).putExtra("result",resultCode).putExtra("ip",address)
            .putExtra("transport",listOf("native","tcp")[transport.selectedItemPosition]).putExtra("codec",supported[codec.selectedItemPosition]).putExtra("shortEdge",StreamResolution.entries[resolution.selectedItemPosition].shortEdge)
            .putExtra("fps",listOf(30,60,90,120)[fps.selectedItemPosition]).putExtra("bitrate",(bitrate.progress+2)*1000000)
            .putExtra("encoder_headroom",encoderHeadroom.isChecked).putExtra("asyncEncoder",asyncEncoder.isChecked).putExtra("qpGuard",qpGuard.isChecked).putExtra("videoQos",videoQos.isChecked).putExtra("cbr",mode.selectedItemPosition==0).putExtra("key",listOf(.5f,1f,2f,5f,10f,20f,30f,60f)[key.selectedItemPosition])
            .putExtra("low",low.isChecked).putExtra("noB",noB.isChecked).putExtra("realtime",realtime.isChecked).putExtra("audio",transmitAudio.isChecked && checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)
        i.putExtra("tvLow",tvLow.isChecked).putExtra("tvSurface",tvSurface.isChecked)
            .putExtra("tvBalanced",tvBalanced.isChecked).putExtra("tvWifiHigh",tvWifi.isChecked)
            .putExtra("tvMute",false).putExtra("tvOverlay",tvOverlay.isChecked)
            .putExtra("saveReport",saveReport.isChecked).putExtra("screenOff",screenOff.isChecked)
        pendingUntil = SystemClock.elapsedRealtime() + 15000L
        startForegroundService(i); refreshConnection()
    }
}
