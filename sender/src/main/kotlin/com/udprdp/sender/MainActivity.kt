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
    private lateinit var target: TextView
    private lateinit var action: Button
    private lateinit var manual: LinearLayout
    private lateinit var manualButton: Button
    private lateinit var connectionTitle: TextView
    private lateinit var settingsNotice: TextView
    private var settingsOpen = false
    private var wasRunning = false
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
        bar.addView(button(buttonText, callback = callback), LinearLayout.LayoutParams(-2, -2))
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

        header(home, "UDP-RDP", "Локальная трансляция экрана", "Настройки") { showSettings(true) }
        val main = scrolling(home)
        val connection = card(main, "Подключение")
        connectionTitle = label("Готово к трансляции", 16f, accentColor, true)
        connection.full(connectionTitle)
        connection.space(4)
        status = label("Поиск телевизоров…", 13f, mutedColor)
        connection.full(status)
        connection.space(6)
        target = label("", 13f, mutedColor)
        connection.full(target)
        connection.space(8)
        devices = stack()
        connection.full(devices)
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
        profile.full(button("Выбрать пресет") { showPresets() })
        profile.space(8)
        profile.full(button("Параметры видео и сети") { showSettings(true) })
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
        action = button("Начать трансляцию", true) {
            if (StreamService.running) {
                stoppingUntil = SystemClock.elapsedRealtime() + 5000L
                stopService(Intent(this, StreamService::class.java))
                refreshConnection()
            } else begin()
        }
        footer(home, action)

        header(settings, "Настройки", "Видео, сеть и приложение", "Назад") { showSettings(false) }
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

        val diagnostic = card(options, "Диагностика")
        probeBaseline = toggle(diagnostic, "Тест сети без видео 8 с (только без звука)", "probe_baseline", false)
        val app = card(options, "Приложение", "Версия " + Ui.version(this))
        app.full(button("Проверить обновления") { updater.check() })
        footer(settings, button("Сохранить и вернуться", true) { showSettings(false) })

        setContentView(screen)
        screen.requestApplyInsets()
        screen.requestFocus()
        refreshTarget()
        refreshSummary()
        refreshConnection()
        discovery = Discovery(this, false) { tv -> runOnUiThread {
            if (!isDestroyed && found.add(tv.ip)) {
                devices.full(button("${tv.name} · ${tv.ip}") {
                    ip.setText(tv.ip)
                    refreshTarget()
                    begin()
                })
                devices.space(8)
                refreshConnection()
            }
        } }
        discovery.quietWhen = { StreamService.running }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
    }

    private fun showSettings(open: Boolean) {
        if (!open) save()
        settingsOpen = open
        home.visibility = if (open) View.GONE else View.VISIBLE
        settings.visibility = if (open) View.VISIBLE else View.GONE
        refreshSummary()
        refreshConnection()
    }
    private fun refreshTarget() {
        if (!::target.isInitialized || !::ip.isInitialized) return
        val address = ip.text.toString().trim()
        target.text = if (address.isEmpty()) "Устройство не выбрано" else "Выбранный IP: " + address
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
    }
    private fun refreshConnection() {
        if (!::action.isInitialized || !::settingsNotice.isInitialized) return
        val running = StreamService.running
        val now = SystemClock.elapsedRealtime()
        if (running) pendingUntil = 0L
        if (!running) stoppingUntil = 0L
        val pending = !running && pendingUntil > now
        val stopping = running && stoppingUntil > now
        if (wasRunning && !running) pendingUntil = 0L
        wasRunning = running
        val title = when {
            stopping -> "Остановка…"
            running -> "Трансляция активна"
            pending -> "Подключение…"
            else -> "Готово к трансляции"
        }
        if (connectionTitle.text.toString() != title) connectionTitle.text = title
        val detail = when {
            running || pending -> "Подключение к " + ip.text.toString().trim()
            found.isNotEmpty() -> "Найдено устройств: " + found.size
            else -> "Поиск устройств в локальной сети…"
        }
        if (status.text.toString() != detail) status.text = detail
        val actionText = when {
            stopping -> "Остановка…"
            running -> "Остановить трансляцию"
            pending -> "Подключение…"
            else -> "Начать трансляцию"
        }
        if (action.text.toString() != actionText) {
            action.text = actionText
            setButtonStyle(action, true, running)
        }
        action.isEnabled = !pending && !stopping
        action.alpha = if (action.isEnabled) 1f else 0.6f
        settingsNotice.text = if (running) "Трансляция активна. Параметры видео применятся при следующем запуске."
            else "Параметры сохраняются и применяются при запуске трансляции."
    }
    private fun showPresets() {
        val entries = mutableListOf("Стабильный · 720 / 60 FPS", "Игровой · 1080 / 60 FPS")
        val actions = mutableListOf<() -> Unit>({ preset(2, 1, 8) }, { preset(1, 1, 12) })
        if ("video/hevc" in supported) {
            entries.add("HEVC · 1080 / 60 FPS / 8 Мбит/с")
            actions.add { codec.setSelection(supported.indexOf("video/hevc")); preset(1, 1, 8) }
        }
        entries.add("RTP Smooth · 1080 / 60 FPS / 8 Мбит/с")
        actions.add { preset(1, 1, 8); transport.setSelection(3); videoQos.isChecked = false; save() }
        entries.add("Максимум · 1440 / 120 FPS")
        actions.add { preset(0, 3, 32) }
        AlertDialog.Builder(this).setTitle("Пресеты качества")
            .setItems(entries.toTypedArray()) { _, index ->
                actions[index]()
                refreshSummary()
                Toast.makeText(this, "Пресет сохранён", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("Отмена", null).show()
    }

    override fun onStart() { super.onStart(); discovery.start(); handler.post(refreshTask) }
    override fun onStop() { handler.removeCallbacks(refreshTask); discovery.stop(); super.onStop() }
    override fun onPause() { save(); super.onPause() }
    override fun onResume() { super.onResume(); updater.resume(); refreshConnection() }
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (settingsOpen) showSettings(false) else super.onBackPressed()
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
            .putBoolean("encoder_headroom",encoderHeadroom.isChecked).putBoolean("probe_baseline",probeBaseline.isChecked).putBoolean("qp_guard",qpGuard.isChecked).putBoolean("video_qos",videoQos.isChecked).putBoolean("adaptive_native_v3",adaptive.isChecked).putBoolean("low",low.isChecked).putBoolean("noB",noB.isChecked).putBoolean("realtime",realtime.isChecked).putBoolean("audio",audio.isChecked).apply()
    }
    private fun begin() {
        if(StreamService.running || pendingUntil > SystemClock.elapsedRealtime()) { Toast.makeText(this,"Сначала завершите текущее подключение",Toast.LENGTH_SHORT).show(); return }
        if(ip.text.isBlank() || supported.isEmpty()) { Toast.makeText(this,"Укажите IP и проверьте наличие аппаратного кодека",Toast.LENGTH_LONG).show(); return }
        save()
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
        if(requestCode!=20 || resultCode!=RESULT_OK || data==null) return
        val i=Intent(this,StreamService::class.java).setAction(StreamService.START)
            .putExtra("permission",data).putExtra("result",resultCode).putExtra("ip",ip.text.toString().trim())
            .putExtra("transport",listOf("native","tcp","legacy","native_smooth")[transport.selectedItemPosition]).putExtra("codec",supported[codec.selectedItemPosition]).putExtra("cap",listOf(1440,1080,720)[resolution.selectedItemPosition])
            .putExtra("fps",listOf(30,60,90,120)[fps.selectedItemPosition]).putExtra("bitrate",(bitrate.progress+2)*1000000)
            .putExtra("encoder_headroom",encoderHeadroom.isChecked).putExtra("probeBaseline",probeBaseline.isChecked).putExtra("qpGuard",qpGuard.isChecked).putExtra("videoQos",videoQos.isChecked).putExtra("adaptive",adaptive.isChecked).putExtra("cbr",mode.selectedItemPosition==0).putExtra("key",listOf(.5f,1f,2f,5f,10f,20f,30f,60f)[key.selectedItemPosition])
            .putExtra("low",low.isChecked).putExtra("noB",noB.isChecked).putExtra("realtime",realtime.isChecked).putExtra("audio",audio.isChecked)
        startForegroundService(i); pendingUntil = SystemClock.elapsedRealtime() + 15000L; refreshConnection()
    }
}
