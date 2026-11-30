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
    private fun spinner(root:LinearLayout,label:String,values:List<String>,id:String,default:Int=0):Spinner {
        root.addView(Ui.text(this,label))
        return Spinner(this).apply {
            adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,values)
            setSelection(prefs.getInt(id,default).coerceIn(0,(values.size-1).coerceAtLeast(0)))
            root.addView(this)
        }
    }
    private fun toggle(root:LinearLayout,label:String,id:String,default:Boolean)=Switch(this).apply {
        text=label; isChecked=prefs.getBoolean(id,default); root.addView(this)
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        updater=Updater(this,"UDP-RDP-sender.apk")
        val root=Ui.column(this)
        root.addView(Ui.text(this,"UDP-RDP",32f))
        root.addView(Ui.text(this,"Трансляция экрана • локальная сеть",16f))
        status=Ui.text(this,"Поиск телевизоров…"); root.addView(status)
        devices=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }; root.addView(devices)
        ip=EditText(this).apply { hint="IP телевизора"; setSingleLine(); setText(prefs.getString("ip","")); inputType=android.text.InputType.TYPE_CLASS_TEXT }
        root.addView(ip)
        transport=spinner(root,"Видеотранспорт",listOf("Native RTP/UDP + RS FEC (игровой)","TCP (диагностика)","UDP XOR (прежний)","RTP Smooth · Wi-Fi (новый)"),"transport_v3")
        codec=spinner(root,"Аппаратный кодек",supported.map { if(it=="video/avc") "H.264 / AVC" else "H.265 / HEVC" },"codec")
        resolution=spinner(root,"Разрешение (длинная сторона)",listOf("Оригинал ≤ 1440","1080","720"),"resolution",1)
        fps=spinner(root,"Частота кадров",listOf("30","60","90","120"),"fps",1)
        val rate=Ui.text(this,""); root.addView(rate)
        bitrate=SeekBar(this).apply {
            max=48; progress=prefs.getInt("bitrate_v3",12).coerceIn(2,50)-2
            rate.text="Битрейт: "+(progress+2)+" Мбит/с"
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s:SeekBar,p:Int,fromUser:Boolean) { rate.text="Битрейт: "+(p+2)+" Мбит/с" }
                override fun onStartTrackingTouch(s:SeekBar){}
                override fun onStopTrackingTouch(s:SeekBar){}
            })
        }; root.addView(bitrate)
        mode=spinner(root,"Режим битрейта",listOf("CBR","VBR"),"mode")
        adaptive=toggle(root,"Автобитрейт (потери и перегрузка)","adaptive_native_v3",true)
        key=spinner(root,"Интервал ключевых кадров",listOf("0.5 с","1 с","2 с","5 с","10 с (игровой)","20 с","30 с","60 с"),"key_interval_v4",4)
        encoderHeadroom=toggle(root,"Резерв производительности кодера ×2 (эксперимент)","encoder_headroom",false)
        qpGuard=toggle(root,"Ограничивать тяжёлые I-кадры (если поддерживается)","qp_guard",true)
        videoQos=toggle(root,"Приоритет Wi-Fi AF41 (эксперимент)","video_qos",false)
        probeBaseline=toggle(root,"Тест сети без видео 8 с (только без звука)","probe_baseline",false)
        low=toggle(root,"Low Latency Mode","low",true)
        noB=toggle(root,"Отключить B-кадры","noB",true)
        realtime=toggle(root,"Realtime priority","realtime",true)
        audio=toggle(root,"Передавать звук игры","audio",true)
        audio.setOnCheckedChangeListener { _,checked ->
            prefs.edit().putBoolean("audio",checked).apply()
            if(StreamService.running) {
                if(checked && checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),12)
                else startService(Intent(this,StreamService::class.java).setAction(StreamService.AUDIO).putExtra("audio",checked))
            }
        }
        root.addView(Ui.text(this,"Быстрые пресеты",20f))
        root.addView(Ui.button(this,"Стабильный · 720 / 60 FPS") { preset(2,1,8) })
        root.addView(Ui.button(this,"Игровой · 1080 / 60 FPS") { preset(1,1,12) })
        if("video/hevc" in supported) root.addView(Ui.button(this,"HEVC · 1080 / 60 FPS / 8 Мбит/с") { codec.setSelection(supported.indexOf("video/hevc")); preset(1,1,8) })
        root.addView(Ui.button(this,"RTP Smooth · 1080 / 60 FPS / 8 Мбит/с") {
            preset(1,1,8);transport.setSelection(3);videoQos.isChecked=false;save()
        })
        root.addView(Ui.button(this,"Максимум · 1440 / 120 FPS") { preset(0,3,32) })
        root.addView(Ui.button(this,"Подключиться / начать") { begin() })
        root.addView(Ui.button(this,"Остановить трансляцию") { stopService(Intent(this,StreamService::class.java)); status.text="Трансляция остановлена" })
        root.addView(Ui.text(this,"Версия "+Ui.version(this)))
        root.addView(Ui.button(this,"Проверить обновления") { updater.check() })
        setContentView(Ui.scroll(this,root))
        discovery=Discovery(this,false) { tv -> runOnUiThread {
            if(!isDestroyed && found.add(tv.ip)) {
                devices.addView(Ui.button(this,"${tv.name} • ${tv.ip}") { ip.setText(tv.ip); begin() })
                status.text="Найдены телевизоры: "+found.size
            }
        } }
        discovery.quietWhen={ StreamService.running }
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),10)
    }
    override fun onStart() { super.onStart(); discovery.start() }
    override fun onStop() { discovery.stop(); super.onStop() }
    override fun onResume() { super.onResume(); updater.resume(); if(StreamService.running) status.text="Трансляция активна" }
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
        if(StreamService.running) { Toast.makeText(this,"Сначала остановите текущую трансляцию",Toast.LENGTH_SHORT).show(); return }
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
        startForegroundService(i); status.text="Подключение к "+ip.text
    }
}
