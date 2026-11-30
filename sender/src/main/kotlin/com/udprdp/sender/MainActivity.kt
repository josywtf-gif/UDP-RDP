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
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.*
import com.udprdp.common.*

class MainActivity: Activity() {
    private lateinit var discovery: Discovery
    private lateinit var updater: Updater
    private lateinit var ip: EditText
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
    private lateinit var audio: Switch
    private lateinit var adaptive: Switch
    private lateinit var qpGuard: Switch
    private lateinit var encoderHeadroom: Switch
    private lateinit var videoQos: Switch
    private lateinit var probeBaseline: Switch
    private lateinit var status: TextView
    private lateinit var devices: LinearLayout
    private val found = mutableSetOf<String>()
    private val prefs by lazy { getSharedPreferences("settings",MODE_PRIVATE) }
    private val projection by lazy { getSystemService(MediaProjectionManager::class.java) }
    private val supported by lazy {
        listOf("video/avc","video/hevc").filter { mime ->
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { it.isEncoder && it.isHardwareAccelerated && it.supportedTypes.any { t -> t.equals(mime,true) } }
        }
    }
    private val backgroundColor = Color.rgb(16, 21, 29)
    private val panelColor = Color.rgb(25, 34, 45)
    private val borderColor = Color.rgb(46, 60, 73)
    private val mutedColor = Color.rgb(164, 180, 193)
    private val accentColor = Ui.mint
    private val dangerColor = Color.rgb(255, 164, 164)
    private lateinit var screen: LinearLayout
    private lateinit var home: LinearLayout
    private lateinit var settings: LinearLayout
    private lateinit var summary: TextView
    private lateinit var appSettings: LinearLayout
    private lateinit var manualRow: LinearLayout
    private lateinit var manualAction: Button
    private lateinit var manualAddress: TextView
    private lateinit var tvLow: Switch
    private lateinit var tvSurface: Switch
    private lateinit var tvWifi: Switch
    private lateinit var tvBalanced: Switch
    private lateinit var tvMute: Switch
    private lateinit var tvOverlay: Switch
    private lateinit var saveReport: Switch
    private val deviceButtons = linkedMapOf<String, Button>()
    private val presetButtons = mutableListOf<Button>()
    private var pendingAddress: String? = null
    private var captureRequested = false
    private lateinit var manual: LinearLayout
    private lateinit var manualButton: Button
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
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }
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
    private fun setButtonStyle(button: Button, primary: Boolean, danger: Boolean = false) {
        val fill = if (danger) Color.rgb(89, 39, 49) else if (primary) accentColor else Color.rgb(37, 50, 64)
        button.background = RippleDrawable(
            ColorStateList.valueOf(if (primary && !danger) 0x33000000 else 0x33FFFFFF),
            shape(fill, 14), null
        )
        button.setTextColor(if (danger) dangerColor else if (primary) backgroundColor else Color.WHITE)
    }
    private fun spinner(root: LinearLayout, title: String, values: List<String>, id: String, default: Int = 0): Spinner {
        root.full(label(title, 13f, mutedColor))
        val field = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, values).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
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
        root.full(this)
    }
    private fun scrolling(parent: LinearLayout): LinearLayout {
        val body = stack().apply { setPadding(dp(18), dp(4), dp(18), dp(12)) }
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
        val titles = stack().apply {
            full(label(title, 25f, Color.WHITE, true))
            space(3)
            full(label(subtitle, 12f, mutedColor))
        }
        bar.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        val navigation = button(buttonText, callback = callback)
        if (buttonText == "⚙") {
            navigation.contentDescription = "Настройки приложения"
            navigation.textSize = 25f
            bar.addView(navigation, LinearLayout.LayoutParams(dp(48), dp(48)))
        } else bar.addView(navigation, LinearLayout.LayoutParams(-2, -2))
        parent.full(bar)
    }
    private fun footer(parent: LinearLayout, view: View) {
        val bar = stack().apply {
            setPadding(dp(18), dp(8), dp(18), dp(12))
            full(view)
        }
        parent.full(bar)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        updater = Updater(this, "UDP-RDP-sender.apk")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        screen = stack().apply {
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
        connectionTitle = label("Готово к трансляции", 16f, accentColor, true)
        connection.full(connectionTitle)
        connection.space(4)
        status = label("Поиск телевизоров…", 13f, mutedColor)
        connection.full(status)
        connection.space(6)
        connection.space(8)
        devices = stack()
        connection.full(devices)
        manualRow = line()
        manualAddress = label("", 13f, mutedColor)
        manualRow.addView(manualAddress, LinearLayout.LayoutParams(0, -2, 1f))
        manualAction = button("Старт", true) { deviceAction(StreamService.targetAddress ?: pendingAddress ?: ip.text.toString().trim()) }
        manualRow.addView(manualAction, LinearLayout.LayoutParams(dp(80), -2))
        connection.full(manualRow)
        connection.space(8)
        manualButton = button("Указать IP вручную") {
            val opening = manual.visibility != View.VISIBLE
            manual.visibility = if (opening) View.VISIBLE else View.GONE
            manualButton.text = if (opening) "Скрыть ручной ввод" else "Указать IP вручную"
        }
        connection.full(manualButton)
        manual = stack().apply { visibility = View.GONE }
        manual.space(8)
        ip = EditText(this).apply {
            hint = "IP телевизора"
            setSingleLine()
            setText(prefs.getString("ip", ""))
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            textSize = 16f
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    refreshTarget()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        manual.full(ip)
        manual.full(label("Оба устройства должны быть в одной локальной сети.", 12f, mutedColor))
        connection.full(manual)

        val profile = card(main, "Качество трансляции")
        summary = label("", 18f, Color.WHITE, true)
        profile.full(summary)
        profile.space(10)
        val profiles = line()
        listOf("Быстрый", "Стабильный", "Качество").forEachIndexed { index, name ->
            val choice = button(name) {
                when (index) {
                    0 -> preset(2, 3, 10)
                    1 -> preset(1, 1, 12)
                    else -> preset(0, 0, 16)
                }
                refreshSummary()
            }.apply { textSize = 12f; minWidth = 0; minimumWidth = 0; setPadding(dp(3), dp(8), dp(3), dp(8)) }
            presetButtons.add(choice)
            profiles.addView(choice, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index > 0) leftMargin = dp(5)
            })
        }
        profile.full(profiles)
        profile.space(8)
        profile.full(button("Параметры видео и сети") { showPage(1) })
        val sound = card(main, "Звук")
        audio = toggle(sound, "Передавать звук игры", "audio", true)
        audio.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("audio", checked).apply()
            if (StreamService.running) {
                if (checked && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 12)
                else startService(Intent(this, StreamService::class.java).setAction(StreamService.AUDIO).putExtra("audio", checked))
            }
        }
        header(settings, "Видео и сеть", "Параметры трансляции", "Назад") { showPage(0) }
        val options = scrolling(settings)
        settingsNotice = label("", 13f, accentColor)
        options.full(settingsNotice)
        options.space(10)
        val video = card(options, "Видео", "Разрешение и аппаратное кодирование")
        codec = spinner(video, "Аппаратный кодек", supported.map { if (it == "video/avc") "H.264 / AVC" else "H.265 / HEVC" }, "codec")
        resolution = spinner(video, "Разрешение (длинная сторона)", listOf("Оригинал ≤ 1440", "1080", "720"), "resolution", 1)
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
        adaptive = toggle(video, "Автобитрейт при потерях и перегрузке", "adaptive_native_v3", true)

        val network = card(options, "Сеть", "Выбор транспорта и приоритета пакетов")
        transport = spinner(network, "Видеотранспорт", listOf("Native RTP/UDP + RS FEC (игровой)", "TCP (диагностика)", "UDP XOR (прежний)", "RTP Smooth · Wi-Fi (новый)"), "transport_v3")
        videoQos = toggle(network, "Приоритет Wi-Fi AF41 (эксперимент)", "video_qos", false)

        val latency = card(options, "Задержка и кодер", "Расширенные параметры производительности")
        key = spinner(latency, "Интервал ключевых кадров", listOf("0.5 с", "1 с", "2 с", "5 с", "10 с (игровой)", "20 с", "30 с", "60 с"), "key_interval_v4", 4)
        low = toggle(latency, "Режим низкой задержки (Low Latency)", "low", true)
        noB = toggle(latency, "Отключить B-кадры", "noB", true)
        realtime = toggle(latency, "Приоритет реального времени", "realtime", true)
        encoderHeadroom = toggle(latency, "Резерв производительности кодера ×2 (эксперимент)", "encoder_headroom", false)
        qpGuard = toggle(latency, "Ограничивать тяжёлые I-кадры (если поддерживается)", "qp_guard", true)

        val receiver = card(options, "Воспроизведение на ТВ", "Применяется при новом подключении")
        tvLow = toggle(receiver, "Низкая задержка декодера", "tv_low", true)
        tvSurface = toggle(receiver, "SurfaceView (выкл. — TextureView)", "tv_surface", true)
        tvBalanced = toggle(receiver, "Плавность VSync", "tv_balanced", false)
        tvWifi = toggle(receiver, "Wi-Fi High Performance (ТВ с Android до 14)", "tv_wifi_high", false)
        tvMute = toggle(receiver, "Отключить звук на ТВ", "tv_mute", false)
        footer(settings, button("Сохранить", true) { showPage(0) })

        header(appSettings, "Настройки", "Диагностика и приложение", "Назад") { showPage(0) }
        val appOptions = scrolling(appSettings)
        val diagnostic = card(appOptions, "Диагностика", "Настройки следующей сессии")
        tvOverlay = toggle(diagnostic, "Показывать показатели на ТВ", "tv_overlay", true)
        saveReport = toggle(diagnostic, "Сохранять отчёт в Download", "save_report", true)
        probeBaseline = toggle(diagnostic, "Тест сети без видео 8 с (только без звука)", "probe_baseline", false)
        val app = card(appOptions, "Приложение", "Версия " + Ui.version(this))
        app.full(button("Проверить обновления") { updater.check() })
        footer(appSettings, button("Сохранить", true) { showPage(0) })

        setContentView(screen)
        screen.requestApplyInsets()
        screen.requestFocus()
        refreshTarget()
        refreshSummary()
        refreshConnection()
        discovery = Discovery(this, false) { tv -> runOnUiThread {
            if (!isDestroyed && found.add(tv.ip)) {
                val row = line()
                val info = stack().apply {
                    full(label(tv.name, 14f, Color.WHITE, true))
                    full(label(tv.ip, 12f, mutedColor))
                }
                row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
                val connect = button("Старт", true) { deviceAction(tv.ip) }
                row.addView(connect, LinearLayout.LayoutParams(dp(80), -2))
                deviceButtons[tv.ip] = connect
                devices.full(row)
                devices.space(8)
                refreshTarget()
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
    private fun refreshTarget() {
        if (!::manualAddress.isInitialized || !::ip.isInitialized) return
        val address = ip.text.toString().trim()
        val activeAddress = StreamService.targetAddress ?: pendingAddress
        val fallback = activeAddress ?: address
        manualAddress.text = if (fallback.isEmpty()) "" else "Ручной IP\n" + fallback
        manualRow.visibility = if (fallback.isNotEmpty() && fallback !in found) View.VISIBLE else View.GONE
    }
    private fun deviceAction(address: String) {
        if (StreamService.running) {
            if (address != StreamService.targetAddress) return
            stoppingUntil = SystemClock.elapsedRealtime() + 5000L
            startService(Intent(this, StreamService::class.java).setAction(StreamService.STOP))
            refreshConnection()
        } else if (!captureRequested && pendingUntil <= SystemClock.elapsedRealtime()) {
            ip.setText(address)
            begin()
        }
    }
    private fun refreshSummary() {
        if (!::summary.isInitialized || !::codec.isInitialized || !::resolution.isInitialized ||
            !::fps.isInitialized || !::bitrate.isInitialized || !::transport.isInitialized) return
        val res = listOf("До 1440", "1080", "720").getOrElse(resolution.selectedItemPosition) { "—" }
        val rate = fps.selectedItem?.toString() ?: "—"
        val coding = codec.selectedItem?.toString()?.substringBefore(" /") ?: "Нет кодека"
        val network = listOf("RTP / RS FEC", "TCP", "UDP XOR", "RTP Smooth")
            .getOrElse(transport.selectedItemPosition) { "—" }
        summary.text = "$res · $rate FPS · $coding\n${bitrate.progress + 2} Мбит/с · $network"
        val chosen = when {
            resolution.selectedItemPosition == 2 && fps.selectedItemPosition == 3 && bitrate.progress + 2 == 10 -> 0
            resolution.selectedItemPosition == 1 && fps.selectedItemPosition == 1 && bitrate.progress + 2 == 12 -> 1
            resolution.selectedItemPosition == 0 && fps.selectedItemPosition == 0 && bitrate.progress + 2 == 16 -> 2
            else -> -1
        }
        presetButtons.forEachIndexed { index, choice -> setButtonStyle(choice, chosen == index) }
    }
    private fun refreshConnection() {
        if (!::manualAction.isInitialized || !::settingsNotice.isInitialized) return
        val running = StreamService.running
        val now = SystemClock.elapsedRealtime()
        if (running) { pendingUntil = 0L; pendingAddress = null }
        if (!running) stoppingUntil = 0L
        if (!running && !captureRequested && pendingUntil <= now) pendingAddress = null
        val pending = !running && (captureRequested || pendingUntil > now)
        val stopping = running && stoppingUntil > now
        val address = StreamService.targetAddress ?: pendingAddress
        val title = when {
            stopping -> "Остановка…"
            running -> "Трансляция активна"
            pending -> "Подключение…"
            else -> "Готово к трансляции"
        }
        if (connectionTitle.text.toString() != title) connectionTitle.text = title
        val detail = when {
            running || pending -> address ?: ip.text.toString().trim()
            found.isNotEmpty() -> "Найдено устройств: " + found.size
            else -> "Поиск устройств в локальной сети…"
        }
        if (status.text.toString() != detail) status.text = detail
        fun update(button: Button, host: String) {
            val current = address == host
            val caption = if (current && stopping) "…" else if (current && running) "Стоп" else if (current && pending) "…" else "Старт"
            if (button.text.toString() != caption) {
                button.text = caption
                setButtonStyle(button, true, current && running)
            }
            button.isEnabled = !pending && !stopping && (!running || current)
            button.alpha = if (button.isEnabled) 1f else 0.5f
        }
        deviceButtons.forEach { (host, button) -> update(button, host) }
        update(manualAction, address ?: ip.text.toString().trim())
        ip.isEnabled = !running && !pending
        manualButton.isEnabled = !running && !pending
        refreshTarget()
        val notice = if (running) "Изменения применятся при следующем запуске." else "Параметры применяются при запуске трансляции."
        if (settingsNotice.text.toString() != notice) settingsNotice.text = notice
    }

    override fun onStart() { super.onStart(); discovery.start(); handler.post(refreshTask) }
    override fun onStop() { handler.removeCallbacks(refreshTask); discovery.stop(); super.onStop() }
    override fun onPause() { save(); super.onPause() }
    override fun onResume() { super.onResume(); updater.resume(); refreshConnection() }
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (page != 0) showPage(0) else super.onBackPressed()
    }
    private fun preset(res:Int,rate:Int,mbps:Int) {
        resolution.setSelection(res); fps.setSelection(rate); bitrate.progress=mbps-2
        mode.setSelection(0); transport.setSelection(0); adaptive.isChecked=true; key.setSelection(4); low.isChecked=true; noB.isChecked=true; realtime.isChecked=true
        save()
    }
    private fun captureIntent():Intent =
        if(Build.VERSION.SDK_INT>=34) projection.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else projection.createScreenCaptureIntent()
    private fun save() {
        prefs.edit().putString("ip",ip.text.toString().trim()).putInt("codec",codec.selectedItemPosition)
            .putInt("resolution",resolution.selectedItemPosition).putInt("fps",fps.selectedItemPosition)
            .putInt("bitrate_v3",bitrate.progress+2).putInt("transport_v3",transport.selectedItemPosition).putInt("mode",mode.selectedItemPosition).putInt("key_interval_v4",key.selectedItemPosition)
            .putBoolean("encoder_headroom",encoderHeadroom.isChecked).putBoolean("probe_baseline",probeBaseline.isChecked).putBoolean("qp_guard",qpGuard.isChecked).putBoolean("video_qos",videoQos.isChecked).putBoolean("adaptive_native_v3",adaptive.isChecked).putBoolean("low",low.isChecked).putBoolean("noB",noB.isChecked).putBoolean("realtime",realtime.isChecked).putBoolean("audio",audio.isChecked)
            .putBoolean("tv_low",tvLow.isChecked).putBoolean("tv_surface",tvSurface.isChecked)
            .putBoolean("tv_balanced",tvBalanced.isChecked).putBoolean("tv_wifi_high",tvWifi.isChecked)
            .putBoolean("tv_mute",tvMute.isChecked).putBoolean("tv_overlay",tvOverlay.isChecked)
            .putBoolean("save_report",saveReport.isChecked).apply()
    }
    private fun begin() {
        if(StreamService.running || captureRequested || pendingUntil > SystemClock.elapsedRealtime()) { Toast.makeText(this,"Сначала завершите текущее подключение",Toast.LENGTH_SHORT).show(); return }
        if(ip.text.isBlank() || supported.isEmpty()) { Toast.makeText(this,"Укажите IP и проверьте наличие аппаратного кодека",Toast.LENGTH_LONG).show(); return }
        save()
        captureRequested = true
        pendingAddress = ip.text.toString().trim()
        refreshConnection()
        if(audio.isChecked && checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),11)
        else startActivityForResult(captureIntent(),20)
    }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray) {
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==11) { if(results.firstOrNull()!=PackageManager.PERMISSION_GRANTED) audio.isChecked=false; startActivityForResult(captureIntent(),20) }
        if(code==12) {
            if(results.firstOrNull()==PackageManager.PERMISSION_GRANTED) startService(Intent(this,StreamService::class.java).setAction(StreamService.AUDIO).putExtra("audio",true))
            else audio.isChecked=false
        }
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=20) return
        captureRequested = false
        if(resultCode!=RESULT_OK || data==null) { pendingAddress = null; refreshConnection(); return }
        val i=Intent(this,StreamService::class.java).setAction(StreamService.START)
            .putExtra("permission",data).putExtra("result",resultCode).putExtra("ip",ip.text.toString().trim())
            .putExtra("transport",listOf("native","tcp","legacy","native_smooth")[transport.selectedItemPosition]).putExtra("codec",supported[codec.selectedItemPosition]).putExtra("cap",listOf(1440,1080,720)[resolution.selectedItemPosition])
            .putExtra("fps",listOf(30,60,90,120)[fps.selectedItemPosition]).putExtra("bitrate",(bitrate.progress+2)*1000000)
            .putExtra("encoder_headroom",encoderHeadroom.isChecked).putExtra("probeBaseline",probeBaseline.isChecked).putExtra("qpGuard",qpGuard.isChecked).putExtra("videoQos",videoQos.isChecked).putExtra("adaptive",adaptive.isChecked).putExtra("cbr",mode.selectedItemPosition==0).putExtra("key",listOf(.5f,1f,2f,5f,10f,20f,30f,60f)[key.selectedItemPosition])
            .putExtra("low",low.isChecked).putExtra("noB",noB.isChecked).putExtra("realtime",realtime.isChecked).putExtra("audio",audio.isChecked)
        i.putExtra("tvLow",tvLow.isChecked).putExtra("tvSurface",tvSurface.isChecked)
            .putExtra("tvBalanced",tvBalanced.isChecked).putExtra("tvWifiHigh",tvWifi.isChecked)
            .putExtra("tvMute",tvMute.isChecked).putExtra("tvOverlay",tvOverlay.isChecked)
            .putExtra("saveReport",saveReport.isChecked)
        startForegroundService(i); pendingUntil = SystemClock.elapsedRealtime() + 15000L; refreshConnection()
    }
}
