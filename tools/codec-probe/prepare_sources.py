#!/usr/bin/env python3
"""Generate diagnostic-only adapters from the actual production source files.
Every replacement is checked against the exact upstream anchor. A changed
production source fails this build rather than silently testing a divergent core.
No production source is modified. Only the Gradle generated source directory is written.
"""
import json
import pathlib
import shutil
import sys

PATCHES = json.loads(r'''[
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "import com.udprdp.common.*",
    "b": "import com.udprdp.common.*\nimport com.udprdp.codecprobe.DiagnosticSuite",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": ".put(\"capSchema\",CodecNegotiation.SCHEMA).put(\"nonce\",nonce).put(\"connection\",connectionKind()).put(\"modes\",modes).put(\"ltr\",1))",
    "b": ".put(\"capSchema\",CodecNegotiation.SCHEMA).put(\"nonce\",nonce).put(\"connection\",connectionKind()).put(\"modes\",modes).put(\"ltr\",1).put(\"diagnostic\",DiagnosticSuite.MARKER))",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "if(reply.optString(\"connection\",connectionKind())!=connectionKind()){wrongEndpoint++;continue}",
    "b": "if(reply.optString(\"connection\",connectionKind())!=connectionKind()){wrongEndpoint++;continue}\n                if(reply.optString(\"diagnostic\")!=DiagnosticSuite.MARKER)error(\"Подключите UDP-RDP Diagnostics, не обычный приёмник\")",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "val msg=current.json().put(\"connection\",connectionKind())",
    "b": "val msg=current.json().put(\"diagnostic\",DiagnosticSuite.MARKER).put(\"connection\",connectionKind())",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "remoteHadPicture=remoteHadPicture || j.optBoolean(\"pictureReady\",false)",
    "b": "remoteHadPicture=remoteHadPicture || j.optBoolean(\"pictureReady\",false)\n                                    if(j.optBoolean(\"pictureReady\",false))diagnosticPictureGeneration=current.generation",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                        if(!controlStarted && active.get()) { controlStarted=true;startControl();restartAudio() }",
    "b": "                        if(!controlStarted && active.get()) { controlStarted=true;startControl();restartAudio() }\n                        else if(diagnosticAudioChanged && active.get()){diagnosticAudioChanged=false;restartAudio()}",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "    private fun foreground() {",
    "b": "    // Diagnostic-only stage controller. The real service retains projection,\n    // route, control socket, session id, and existing generation/decoder handshake.\n    private var diagnosticIsolation:com.udprdp.codecprobe.DiagnosticIsolation?=null\n    @Volatile private var diagnosticIndex=0\n    @Volatile private var diagnosticOrigin=0L\n    private var diagnosticRequestedAt=0L\n    @Volatile private var diagnosticReadyAt=0L\n    private var diagnosticMeasuredGeneration=0\n    private var diagnosticPreviousGeneration=0\n    private var diagnosticLastSample=0L\n    private var diagnosticAudioChanged=false\n    @Volatile private var diagnosticPictureGeneration=0\n    private val diagnosticReleaseMaxUs=AtomicInteger()\n    private val diagnosticTick=object:Runnable {\n        override fun run(){\n            if(!active.get())return\n            val now=SystemClock.elapsedRealtime()\n            try {\n                val physical=getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate\n                val thermal=getSystemService(PowerManager::class.java).currentThermalStatus\n                val battery=registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))\n                val temp=battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Int.MIN_VALUE) ?: Int.MIN_VALUE\n                val level=battery?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1\n                val scale=battery?.getIntExtra(BatteryManager.EXTRA_SCALE,-1) ?: -1\n                val pct=if(level>=0&&scale>0)100*level/scale else -1\n                check(physical!=null && kotlin.math.abs(physical-60f)<=1f){\"DIAG_HZ_STOP actual=$physical\"}\n                check(thermal<PowerManager.THERMAL_STATUS_SEVERE && temp<450 && (pct<0||pct>15)){\"DIAG_THERMAL_OR_BATTERY_STOP thermal=$thermal temp=$temp pct=$pct\"}\n                check(DiagnosticSuite.sceneFailure()==null){\"DIAG_3D_FAILED \"+DiagnosticSuite.sceneFailure()}\n                val ready=generation>diagnosticPreviousGeneration && diagnosticPictureGeneration==generation && connected && !configurationInFlight && spec!=null\n                if(diagnosticReadyAt==0L && ready){\n                    diagnosticReadyAt=now\n                    if(diagnosticOrigin==0L){diagnosticOrigin=now;DiagnosticSuite.sceneBegin(now);DiagnosticSuite.applyPframe(0)}\n                    if(DiagnosticSuite.orAb){diagnosticMeasuredGeneration=generation;DiagnosticSuite.sceneBegin(now);DiagnosticSuite.applyPframe(diagnosticIndex)}\n                    sessionReport?.noteEncoder(\"DIAG_READY stage=\"+(diagnosticIndex+1)+\" session=$session transitionMs=\"+(now-diagnosticRequestedAt)+\" actual=\"+lockedSummary,generation)\n                }\n                check(diagnosticReadyAt!=0L || now-diagnosticRequestedAt<30000L){\"DIAG_TRANSITION_TIMEOUT stage=\"+(diagnosticIndex+1)}\n                val readyElapsed=if(diagnosticReadyAt==0L)0L else now-diagnosticReadyAt\n                if(DiagnosticSuite.orAb && diagnosticReadyAt!=0L)check(ready && generation==diagnosticMeasuredGeneration){\"LTRSERIES_UNPLANNED_TRANSITION stage=\"+(diagnosticIndex+1)}\n                val elapsed=if(DiagnosticSuite.orAb)DiagnosticSuite.orElapsed(diagnosticIndex,readyElapsed) else if(diagnosticOrigin==0L)0L else now-diagnosticOrigin\n                val desired=if(DiagnosticSuite.orAb)DiagnosticSuite.orNext(diagnosticIndex,readyElapsed) else DiagnosticSuite.indexAt(elapsed)\n                DiagnosticSuite.remainingMs=(DiagnosticSuite.TOTAL_MS-elapsed).coerceAtLeast(0)\n                if(DiagnosticSuite.pframe && !DiagnosticSuite.orAb && diagnosticOrigin!=0L){\n                    // Fixed encoder/session; mode changes only on the next large AU.\n                    val stream=spec\n                    if(stream!=null)check(stream.codec==\"video/avc\" && stream.width==1920 && stream.height==1080 && stream.fps==60 && stream.ltr && stream.transport==\"native\" && actualBitrate==10_000_000){\"PFRAME_CONFIG_MISMATCH actual=\"+lockedSummary+\" ltr=\"+stream.ltr}\n                    if(desired>diagnosticIndex){\n                        check(desired==diagnosticIndex+1){\"PFRAME_STAGE_MISSED\"}\n                        sessionReport?.noteEncoder(\"DIAG_STAGE_END stage=\"+(diagnosticIndex+1)+\" mode=\"+DiagnosticSuite.stageName(diagnosticIndex)+\" elapsedMs=$elapsed pictureReady=$ready\",generation)\n                        if(desired==DiagnosticSuite.COUNT){\n                            DiagnosticSuite.clearPframe()\n                            endReason=\"DIAG_COMPLETE PFRAME stages=\"+DiagnosticSuite.COUNT+\" elapsedMs=$elapsed; completed schedule, not quality PASS\"\n                            sessionReport?.noteEncoder(endReason,generation)\n                            DiagnosticSuite.status=\"Прогон завершён; отчёт в Downloads\"\n                            main.post{if(active.get())stopSelf()}\n                            return\n                        }\n                        diagnosticIndex=desired\n                        DiagnosticSuite.applyPframe(desired)\n                        sessionReport?.noteEncoder(\"DIAG_STAGE_BEGIN stage=\"+(desired+1)+\" elapsedMs=$elapsed \"+DiagnosticSuite.describe(desired),generation)\n                    }\n                    val phase=DiagnosticSuite.pframePhase(elapsed)\n                    DiagnosticSuite.status=\"Этап \"+(diagnosticIndex+1)+\"/\"+DiagnosticSuite.COUNT+\" · \"+DiagnosticSuite.stageName(diagnosticIndex)+\" · \"+phase\n                    val dt=if(diagnosticLastSample==0L)1000L else (now-diagnosticLastSample).coerceAtLeast(1)\n                    diagnosticLastSample=now\n                    sessionReport?.noteEncoder(\"DIAG_WINDOW stage=\"+(diagnosticIndex+1)+\" mode=\"+DiagnosticSuite.stageName(diagnosticIndex)+\" phase=$phase suiteMs=$elapsed connected=$connected reconnecting=$reconnecting pictureReady=$ready physicalHz=$physical thermal=$thermal batteryTempDeciC=$temp batteryPct=$pct releaseMaxUs=\"+diagnosticReleaseMaxUs.getAndSet(0)+\" \"+DiagnosticSuite.sample(dt),generation)\n                    handler.postDelayed(this, minOf(1000L, (60000L-elapsed%60000L).coerceAtLeast(1L)))\n                    return\n                }\n                val phase=if(diagnosticReadyAt==0L)\"TRANSITION\" else if(now-diagnosticReadyAt<DiagnosticSuite.WARMUP_MS)\"WARMUP\" else \"MEASURE\"\n                val offset=if(localLoopback&&!DiagnosticSuite.orAb)4 else 0\n                DiagnosticSuite.status=\"Этап \"+(diagnosticIndex+1+offset)+\"/\"+(DiagnosticSuite.COUNT+offset)+\" · \"+DiagnosticSuite.stageName(diagnosticIndex)+\" · \"+phase\n                DiagnosticSuite.impairment(diagnosticIndex,phase==\"MEASURE\" && desired==diagnosticIndex && ready)\n                val dt=if(diagnosticLastSample==0L)1000L else (now-diagnosticLastSample).coerceAtLeast(1)\n                diagnosticLastSample=now\n                sessionReport?.noteEncoder(\"DIAG_WINDOW stage=\"+(diagnosticIndex+1)+\" phase=$phase suiteMs=$elapsed session=$session connected=$connected reconnecting=$reconnecting pictureReady=$ready controlSilenceMs=\"+(if(lastAck>0)now-lastAck else -1)+\" physicalHz=$physical thermal=$thermal batteryTempDeciC=$temp batteryPct=$pct releaseMaxUs=\"+diagnosticReleaseMaxUs.getAndSet(0)+\" \"+DiagnosticSuite.sample(dt),generation)\n                if(desired>diagnosticIndex){\n                    check(desired==diagnosticIndex+1 && diagnosticReadyAt>0L && !configurationInFlight && spec!=null){\"DIAG_STAGE_INCOMPLETE stage=\"+(diagnosticIndex+1)}\n                    sessionReport?.noteEncoder(\"DIAG_STAGE_END stage=\"+(diagnosticIndex+1)+\" session=$session elapsedMs=$elapsed pictureReady=$ready\",generation)\n                    DiagnosticSuite.clearImpairment()\n                    if(desired==DiagnosticSuite.COUNT){\n                        DiagnosticSuite.clearPframe()\n                        endReason=(if(DiagnosticSuite.orAb)\"DIAG_COMPLETE LTRFASTCAM stages=\" else \"DIAG_COMPLETE stages=\")+DiagnosticSuite.COUNT+\" elapsedMs=$elapsed; completed schedule, not quality PASS\"\n                        sessionReport?.noteEncoder(endReason,generation)\n                        DiagnosticSuite.status=\"Прогон завершён; отчёт в Downloads\"\n                        main.post{if(active.get())stopSelf()}\n                        return\n                    }\n                    diagnosticIndex=desired;diagnosticReadyAt=0L;diagnosticRequestedAt=now;diagnosticPreviousGeneration=generation\n                    val next=DiagnosticSuite.configure(requireNotNull(options),diagnosticIndex)\n                    diagnosticAudioChanged=audioEnabled!=next.getBooleanExtra(\"audio\",true)\n                    audioEnabled=next.getBooleanExtra(\"audio\",true)\n                    receiverOptions=DiagnosticSuite.receiverOptions(diagnosticIndex)\n                    options=next\n                    lockedProfile=null\n                    asyncRejected=false;vendorLatencyRejected=false\n                    sourceRecoveryCount=0;lastSourceRecoveryMs=0L;sourceRecoveryNoticeMs=0L\n                    DiagnosticSuite.sceneBegin(now)\n                    sessionReport?.noteEncoder(\"DIAG_STAGE_BEGIN stage=\"+(diagnosticIndex+1)+\" session=$session \"+DiagnosticSuite.describe(diagnosticIndex),generation)\n                    scheduleConfiguration(sourceW,sourceH)\n                }\n                handler.postDelayed(this,if(DiagnosticSuite.orAb&&diagnosticReadyAt>0L)minOf(1000L,(60000L-(now-diagnosticReadyAt)).coerceAtLeast(1L)) else 1000L)\n            }catch(e:Exception){fail(e)}\n        }\n    }\n    private fun foreground() {",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                        codecCall(\"releaseOutputBuffer\") { codec.releaseOutputBuffer(index,false) }",
    "b": "                        val diagnosticReleaseStart=System.nanoTime()\n                        codecCall(\"releaseOutputBuffer\") { codec.releaseOutputBuffer(index,false) }\n                        maxCounter(diagnosticReleaseMaxUs,((System.nanoTime()-diagnosticReleaseStart)/1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "        destroyed.set(true);main.removeCallbacks(sourceWatch)",
    "b": "        destroyed.set(true);main.removeCallbacks(sourceWatch);handler.removeCallbacks(diagnosticTick);DiagnosticSuite.clearImpairment();DiagnosticSuite.clearPframe()\n        if(!endReason.startsWith(\"DIAG_COMPLETE\"))DiagnosticSuite.status=\"Прогон остановлен: \"+endReason",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "setContentTitle(\"UDP-RDP · Активная трансляция\")",
    "b": "setContentTitle(\"UDP-RDP Diagnostics · Прогон\")",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "import com.udprdp.common.*",
    "b": "import com.udprdp.common.*\nimport com.udprdp.codecprobe.DiagnosticSuite",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "    private lateinit var updater:Updater\n",
    "b": "",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        updater=Updater(this,AppModeNavigation.APK_ASSET)\n",
    "b": "",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        updater.resume()\n",
    "b": "",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        val settings=Ui.iconButton(this,com.udprdp.common.R.drawable.ui_settings,\"Настройки\") {\n            if(AppModeNavigation.isUnified(this))showRoleSettings() else updater.showAbout()\n        }\n        val theme=Ui.themeButton(this) {\n            if(appearanceChanging)Unit\n            else if(session==null && !closingSession && drainingSessions.get()==0 && updater.canChangeAppearance()) {\n                appearanceChanging=true\n                Ui.toggleTheme(this)\n            }\n            else android.widget.Toast.makeText(this,\"Сначала завершите трансляцию или обновление\",android.widget.Toast.LENGTH_SHORT).show()\n        }\n        header.addView(theme,LinearLayout.LayoutParams(Ui.dp(this,56),Ui.dp(this,52)).apply { rightMargin=Ui.dp(this@MainActivity,10) })\n        header.addView(settings,LinearLayout.LayoutParams(Ui.dp(this,56),Ui.dp(this,52)))\n",
    "b": "",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "            .setNeutralButton(\"О программе\"){_,_->updater.showAbout()}\n",
    "b": "",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        updater.destroy()\n",
    "b": "",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        settings.requestFocus()",
    "b": "        root.isFocusable=true;root.requestFocus()",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "Ui.text(this,\"UDP-RDP\",27f)",
    "b": "Ui.text(this,\"UDP-RDP Diagnostics\",27f)",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "Ui.text(this,\"Локальная трансляция экрана\",13f)",
    "b": "Ui.text(this,\"Приёмник · автоматическая диагностика\",13f)",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "com.udprdp.receiver.R.drawable.beacon_wifi",
    "b": "com.udprdp.codecprobe.R.drawable.beacon_wifi",
    "count": 2
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "                        if(id.isBlank() || j.optString(\"nonce\").isBlank())continue",
    "b": "                        if(id.isBlank() || j.optString(\"nonce\").isBlank())continue\n                        if(j.optString(\"diagnostic\")!=DiagnosticSuite.MARKER)continue",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": ".put(\"connection\",j.optString(\"connection\",kind)).put(\"wire\",Wire.VERSION).put(\"capSchema\",CodecNegotiation.SCHEMA)",
    "b": ".put(\"connection\",j.optString(\"connection\",kind)).put(\"wire\",Wire.VERSION).put(\"capSchema\",CodecNegotiation.SCHEMA).put(\"diagnostic\",DiagnosticSuite.MARKER)",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": ".put(\"status\",\"ok\").put(\"connection\",kind)",
    "b": ".put(\"status\",\"ok\").put(\"connection\",kind).put(\"diagnostic\",DiagnosticSuite.MARKER)",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        if(j.optString(\"type\")!=\"start\") return",
    "b": "        if(j.optString(\"type\")!=\"start\") return\n        if(j.optString(\"diagnostic\")!=DiagnosticSuite.MARKER)return",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "            if(next.generation!=current.generation) {\n                spec=next",
    "b": "            if(next.generation!=current.generation) {\n                receiverOptions=ReceiverOptions.from(j.optJSONObject(\"receiverOptions\"))\n                spec=next",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)",
    "b": "Intent(this,com.udprdp.codecprobe.DiagnosticsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "    @Volatile private var lanRoute:LocalRoute?=null",
    "b": "    @Volatile private var lanRoute:LocalRoute?=null\n    @Volatile private var localLoopback=false",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                usbSession=i.getBooleanExtra(\"adbUsb\",false)",
    "b": "                usbSession=i.getBooleanExtra(\"adbUsb\",false)\n                localLoopback=i.getBooleanExtra(\"diagnosticLoopback\",false)\n                if(localLoopback && (usbSession || i.getStringExtra(\"ip\")!=com.udprdp.codecprobe.LoopbackAddress.HOST)){endReason=\"Invalid diagnostic loopback target\";stopSelf();return START_NOT_STICKY}",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                            lanRoute=LanRoute.find(this,host)\n                                ?: error(\"Wi-Fi: не найден локальный маршрут к телевизору\")\n                            val route=requireNotNull(mediaRoute())\n                            sessionReport?.noteEncoder(\"LAN route: \"+route.interfaceName+\"; local=\"+route.local+\"; target=\"+host+\"; pinned=\"+route.pinned,0)\n                            session=UUID.randomUUID().toString()\n                            val socket=Wire.socket(route=route,peer=host)",
    "b": "                            lanRoute=if(localLoopback)null else LanRoute.find(this,host)\n                                ?: error(\"Wi-Fi: не найден локальный маршрут к телевизору\")\n                            val route=mediaRoute()\n                            if(localLoopback)sessionReport?.noteEncoder(\"LOOPBACK: same device; UDP/RTP/RS; no physical Wi-Fi; headless sink; combined load; \"+(if(DiagnosticSuite.orAb)\"LTRSERIES: linked UDP AUTO, each slot after decoder ready; exact local gap proof via same-process metadata\" else if(DiagnosticSuite.pframe)\"PFRAME30: linked UDP only, no isolation preflight\" else \"DIAG_FULL: isolated preflight then linked UDP/TCP\")+\"; NOT_MEASURED: physical USB, radio, panel, exact GPU completion, physical A/V offset\",0)\n                            else sessionReport?.noteEncoder(\"LAN route: \"+requireNotNull(route).interfaceName+\"; local=\"+route.local+\"; target=\"+host+\"; pinned=\"+route.pinned,0)\n                            session=UUID.randomUUID().toString()\n                            val socket=Wire.socket(route=route,peer=host,bindLocal=if(localLoopback)host else null)",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "val socket=shared ?: Wire.socket(route=mediaRoute(),peer=target)",
    "b": "val socket=shared ?: Wire.socket(route=mediaRoute(),peer=target,bindLocal=if(localLoopback)target else null)",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "else runCatching { wifiLock=getSystemService",
    "b": "else if(!localLoopback)runCatching { wifiLock=getSystemService",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "check(host!=null && mediaRoute()?.valid(host)==true)",
    "b": "check(host!=null && (if(localLoopback)com.udprdp.codecprobe.LoopbackAddress.matches(host) else mediaRoute()?.valid(host)==true))",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "val txMbps=if(!usbSession && Build.VERSION.SDK_INT>=29)",
    "b": "val txMbps=if(!usbSession && !localLoopback && Build.VERSION.SDK_INT>=29)",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "val linkFrequency=if(usbSession)null",
    "b": "val linkFrequency=if(usbSession||localLoopback)null",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "val linkRssi=if(usbSession)null",
    "b": "val linkRssi=if(usbSession||localLoopback)null",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "AudioPlaybackCaptureConfiguration.Builder(p).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_MEDIA).build()",
    "b": "AudioPlaybackCaptureConfiguration.Builder(p).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_MEDIA).apply { if(localLoopback)addMatchingUid(android.os.Process.myUid()) }.build()",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                mediaRoute()?.let { route ->\n                    route.prepare(tx.socket(),target.address)",
    "b": "                if(localLoopback)tx.bind(InetSocketAddress(target.address,0))\n                mediaRoute()?.let { route ->\n                    route.prepare(tx.socket(),target.address)",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/SessionReport.kt",
    "a": "private val connection=if(options.getBooleanExtra(\"adbUsb\",false))\"ADB-USB\" else \"WIFI\"",
    "b": "private val connection=if(options.getBooleanExtra(\"diagnosticLoopback\",false))\"LOOPBACK\" else if(options.getBooleanExtra(\"adbUsb\",false))\"ADB-USB\" else \"WIFI\"",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "class MainActivity:Activity() {",
    "b": "open class MainActivity:Activity() {\n    protected open val embeddedReceiver:Boolean=false\n    private var localReader:android.media.ImageReader?=null\n    private var localFrames=0L\n    protected fun embeddedReceiverAvailable()=embeddedReceiver && !active.get() && !closingSession && drainingSessions.get()==0\n    protected fun startEmbeddedReceiver(){\n        check(embeddedReceiverAvailable()){\"Встроенный приёмник ещё освобождает ресурсы\"}\n        active.set(true);syncBeacons();handler.removeCallbacks(watchdog);handler.post(watchdog)\n    }\n    protected fun stopEmbeddedReceiver(){\n        if(!embeddedReceiver||!active.getAndSet(false))return\n        stopSession(false);handler.removeCallbacks(watchdog);syncControl(lanControl,false)\n        replyWorker.queue.clear();telemetryWorker.queue.clear()\n    }",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "if(route==null || !route.valid(endpoint.address))handler.post {",
    "b": "if(!embeddedReceiver && (route==null || !route.valid(endpoint.address)))handler.post {",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        showHome()\n    }\n    override fun onStart()",
    "b": "        if(!embeddedReceiver)showHome()\n    }\n    override fun onStart()",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        active.set(true);usb.start();syncBeacons();handler.post(watchdog)",
    "b": "        if(!embeddedReceiver){active.set(true);usb.start();syncBeacons();handler.post(watchdog)}",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        val draining=drainingSessions.get()>0\n        val idle=",
    "b": "        val draining=drainingSessions.get()>0\n        if(embeddedReceiver){syncControl(lanControl,active.get()&&!draining);return}\n        val idle=",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "    override fun onStop() {\n        stopReceiving()\n",
    "b": "    override fun onStop() {\n        if(embeddedReceiver){stopEmbeddedReceiver();super.onStop();return}\n        stopReceiving()\n",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        super.onResume();homeResumed=true",
    "b": "        super.onResume();if(embeddedReceiver)return;homeResumed=true",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "    private fun requestDisplayCadence(fps:Int) {\n",
    "b": "    private fun requestDisplayCadence(fps:Int) {\n        if(embeddedReceiver)return\n",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "bindLocal=if(slot.kind==ControlKind.USB)UsbTunnel.loopback else null",
    "b": "bindLocal=if(embeddedReceiver)java.net.InetAddress.getByName(com.udprdp.codecprobe.LoopbackAddress.HOST) else if(slot.kind==ControlKind.USB)UsbTunnel.loopback else null",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "                            if(!from.address.isLoopbackAddress && route!=null && needsProof)\n                                lanPeerVerified=route.valid(from.address)\n                            if(from.address.isLoopbackAddress || route==null || (needsProof && !lanPeerVerified)) {",
    "b": "                            if(embeddedReceiver)lanPeerVerified=com.udprdp.codecprobe.LoopbackAddress.matches(from.address)\n                            else if(!from.address.isLoopbackAddress && route!=null && needsProof)\n                                lanPeerVerified=route.valid(from.address)\n                            if(if(embeddedReceiver)!lanPeerVerified else (from.address.isLoopbackAddress || route==null || (needsProof && !lanPeerVerified))) {",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "if(slot.kind==ControlKind.LAN && Build.VERSION.SDK_INT>=29",
    "b": "if(!embeddedReceiver && slot.kind==ControlKind.LAN && Build.VERSION.SDK_INT>=29",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        if(from.address.isLoopbackAddress && !usb.isPeer(from)){traceStart(\"rejected: UI usb peer\");return}",
    "b": "        if(embeddedReceiver){if(!com.udprdp.codecprobe.LoopbackAddress.matches(from.address)||kind!=ControlKind.LAN)return}\n        else if(from.address.isLoopbackAddress && !usb.isPeer(from)){traceStart(\"rejected: UI usb peer\");return}",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        val next=StreamSpec.from(j) ?: run { traceStart(\"rejected: invalid StreamSpec\");return }",
    "b": "        val next=StreamSpec.from(j) ?: run { traceStart(\"rejected: invalid StreamSpec\");return }\n        if(embeddedReceiver && !next.isNativeUdp)return",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "if(kind==ControlKind.LAN && (route==null || !lanPeerVerified)){traceStart(\"rejected: missing LAN route proof\");return}",
    "b": "if(kind==ControlKind.LAN && (!lanPeerVerified || (!embeddedReceiver && route==null))){traceStart(\"rejected: missing LAN route proof\");return}",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "SessionAudio(from.address,id.hashCode(),sessionRoute,receiverOptions.audioTargetMs)",
    "b": "SessionAudio(from.address,id.hashCode(),sessionRoute,receiverOptions.audioTargetMs,embeddedReceiver)",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "if(!sessionUsb) {\n                @Suppress(\"DEPRECATION\")\n                val requested=",
    "b": "if(!sessionUsb && !embeddedReceiver) {\n                @Suppress(\"DEPRECATION\")\n                val requested=",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": ".put(\"pictureReady\",(currentPlayer?.lastFrameReleasedMs ?: 0L)>0L)",
    "b": ".put(\"pictureReady\",(currentPlayer?.lastFrameReleasedMs ?: 0L)>0L && (!embeddedReceiver || localFrames>0L))",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "val diag=org.json.JSONObject().put(\"wire\",Wire.VERSION).put(\"generation\",current.generation).put(\"detail\",detail)",
    "b": "val diag=org.json.JSONObject().put(\"wire\",Wire.VERSION).put(\"generation\",current.generation).put(\"detail\",detail+if(embeddedReceiver)\"; sink=PRIVATE_ImageReader; consumed=$localFrames; no panel\" else \"\")",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        val oldOutput=output\n        val oldOwned=ownsOutput\n        val oldPlayer=playback",
    "b": "        val oldOutput=output\n        val oldOwned=ownsOutput\n        val oldReader=localReader;localReader=null;localFrames=0L\n        val oldPlayer=playback",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "            if(oldOwned)oldOutput?.release()\n            handler.post { if(active.get() && session!=null && playbackToken==token)showPlayer() }",
    "b": "            if(oldOwned)oldOutput?.release()\n            oldReader?.close()\n            handler.post { if(active.get() && session!=null && playbackToken==token)showPlayer() }",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "    private fun showPlayer() {\n",
    "b": "    private fun showPlayer() {\n        if(embeddedReceiver){\n            val current=spec ?: return\n            try {\n                check(localReader==null)\n                val reader=android.media.ImageReader.newInstance(current.width,current.height,android.graphics.ImageFormat.PRIVATE,2,android.hardware.HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)\n                localReader=reader;localFrames=0L\n                reader.setOnImageAvailableListener({ source ->\n                    if(localReader===source)runCatching { source.acquireLatestImage()?.use { localFrames++ } }\n                },handler)\n                output=reader.surface;ownsOutput=false\n                reply(\"videoDiag\",org.json.JSONObject().put(\"wire\",Wire.VERSION).put(\"generation\",current.generation).put(\"detail\",\"LOOPBACK headless PRIVATE ImageReader; requestedSurface=\"+receiverOptions.surface+\"; no panel\"))\n                restartPlayback()\n            }catch(e:Exception){receiverError=\"Loopback output: \"+e.message;stopSession(true)}\n            return\n        }\n",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "if(receiverOptions.surface && Build.VERSION.SDK_INT>=30)",
    "b": "if(!embeddedReceiver && receiverOptions.surface && Build.VERSION.SDK_INT>=30)",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "rxLinkMbps=if(!sessionUsb && Build.VERSION.SDK_INT>=29)",
    "b": "rxLinkMbps=if(!embeddedReceiver && !sessionUsb && Build.VERSION.SDK_INT>=29)",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "if(sessionUsb)null else wifi?.rssi",
    "b": "if(sessionUsb||embeddedReceiver)null else wifi?.rssi",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "if(sessionUsb)null else wifi?.frequency",
    "b": "if(sessionUsb||embeddedReceiver)null else wifi?.frequency",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        val oldPlayer=playback;val oldOutput=output;val oldOwned=ownsOutput;val token=playbackToken",
    "b": "        val oldPlayer=playback;val oldOutput=output;val oldOwned=ownsOutput;val token=playbackToken\n        val oldReader=localReader;localReader=null;localFrames=0L",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "val videoDone={ try { if(oldOwned)oldOutput?.release() } finally { done() } }",
    "b": "val videoDone:()->Unit={ try { if(oldOwned)oldOutput?.release();oldReader?.close() } finally { done() }; Unit }",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        closingUsb=false;usb.update(false,false)\n        if(!active.get())usb.stop()",
    "b": "        closingUsb=false;if(!embeddedReceiver){usb.update(false,false);if(!active.get())usb.stop()}",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "if(session==null && playbackToken==token)showHome()",
    "b": "if(!embeddedReceiver && session==null && playbackToken==token)showHome()",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/SessionAudio.kt",
    "a": "private val route:LocalRoute?=null,private val requestedAudioTargetMs:Int=ManualTuning.AUTO) {",
    "b": "private val route:LocalRoute?=null,private val requestedAudioTargetMs:Int=ManualTuning.AUTO,private val localLoopback:Boolean=false) {",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/SessionAudio.kt",
    "a": "Wire.socket(Wire.AUDIO,route,host)",
    "b": "Wire.socket(Wire.AUDIO,route,host,bindLocal=if(localLoopback)host else null)",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/SessionAudio.kt",
    "a": "setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())",
    "b": "setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).apply { if(localLoopback)setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE) }.build())",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/SessionAudio.kt",
    "a": "            val t=try{makeTrack(true)}catch(e:Exception){Log.w(\"UDP-RDP\",\"Low latency AudioTrack rejected; compatible output\",e);makeTrack(false)}",
    "b": "            val t=try{makeTrack(true)}catch(e:Exception){Log.w(\"UDP-RDP\",\"Low latency AudioTrack rejected; compatible output\",e);makeTrack(false)}\n            if(localLoopback)t.setVolume(0f)",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "val preferredRate=ManualTuning.preferredOperatingRate(fps,wantsHeadroom,nativeLow || (usbSession && i.getBooleanExtra(\"low\",true)))",
    "b": "val preferredRate=i.getIntExtra(\"diagRate\",0).takeIf{it>0} ?: ManualTuning.preferredOperatingRate(fps,wantsHeadroom,nativeLow || (usbSession && i.getBooleanExtra(\"low\",true)))",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "setInteger(MediaFormat.KEY_LATENCY,0)\n                if(Build.VERSION.SDK_INT>=30) setInteger(MediaFormat.KEY_LOW_LATENCY,1)",
    "b": "if(i.getBooleanExtra(\"diagLatency\",true))setInteger(MediaFormat.KEY_LATENCY,0)\n                if(Build.VERSION.SDK_INT>=30 && i.getBooleanExtra(\"diagStdLL\",true)) setInteger(MediaFormat.KEY_LOW_LATENCY,1)",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "if(i.getBooleanExtra(\"realtime\",true)) setInteger(MediaFormat.KEY_PRIORITY,0)",
    "b": "if(i.getBooleanExtra(\"realtime\",true) && i.getBooleanExtra(\"diagPriority\",true)) setInteger(MediaFormat.KEY_PRIORITY,0)",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "val tryVendorLatency=Build.VERSION.SDK_INT>=31 && i.getBooleanExtra(\"low\",true) &&",
    "b": "val tryVendorLatency=i.getBooleanExtra(\"diagVendor\",true) && Build.VERSION.SDK_INT>=31 && i.getBooleanExtra(\"low\",true) &&",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "requestedEncoderCap=choice.mode.encoderMaxFpsForSource(c.canonicalName,sourceRefreshHz,vendorHint,async)",
    "b": "requestedEncoderCap=i.getIntExtra(\"diagCap\",0).takeIf{it>=fps}?.toFloat() ?: choice.mode.encoderMaxFpsForSource(c.canonicalName,sourceRefreshHz,vendorHint,async)",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "configuredOperatingRate=choice.mode.encoderOperatingRateForSource(c.canonicalName,sourceRefreshHz,vendorHint,async,configuredOperatingRate)",
    "b": "configuredOperatingRate=if(i.getIntExtra(\"diagRate\",0)>0 || i.getIntExtra(\"diagCap\",0)>0) configuredOperatingRate else choice.mode.encoderOperatingRateForSource(c.canonicalName,sourceRefreshHz,vendorHint,async,configuredOperatingRate)",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "val sourceHealth=SourceHealthMonitor()",
    "b": "val sourceHealth=SourceHealthMonitor()\n        var diagPreviousOutputUs=0L\n        var diagPreviousPtsUs=0L\n        var diagLastSpikeUs=0L",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "ageWindow.add(if(validAge)deltaUs else null,false)",
    "b": "ageWindow.add(if(validAge)deltaUs else null,false)\n                                // Bounded anomaly samples, not a per-frame report queue.\n                                val eventUs=(if(availableNs>0L)availableNs else drainedNs)/1000L\n                                val pts=info.presentationTimeUs\n                                if(DiagnosticSuite.pframe && !key && completeFrameBytes>=128*1024)\n                                    sessionReport?.noteEncoder(\"PFRAME_ENCODED stage=\"+(diagnosticIndex+1)+\" suiteMs=\"+(if(DiagnosticSuite.orAb){val readyAt=diagnosticReadyAt;if(readyAt>0L)DiagnosticSuite.orElapsed(diagnosticIndex,SystemClock.elapsedRealtime()-readyAt) else -1L}else if(diagnosticOrigin>0L)SystemClock.elapsedRealtime()-diagnosticOrigin else -1L)+\" ptsUs=$pts bytes=$completeFrameBytes ageUs=${if(validAge)deltaUs else -1L}\",currentSpec.generation)\n                                val outputGap=if(diagPreviousOutputUs>0L)eventUs-diagPreviousOutputUs else -1L\n                                val ptsGap=if(diagPreviousPtsUs>0L && pts>0L)pts-diagPreviousPtsUs else -1L\n                                diagPreviousOutputUs=eventUs;diagPreviousPtsUs=pts\n                                val gapLimit=1_500_000L/currentSpec.fps.coerceAtLeast(1)\n                                if((outputGap>gapLimit || ptsGap>gapLimit || (validAge && deltaUs>40_000L) || callbackUs>5_000L) && eventUs-diagLastSpikeUs>=250_000L){\n                                    diagLastSpikeUs=eventUs\n                                    sessionReport?.noteEncoder(\"DIAG_SPIKE monoUs=$eventUs ptsUs=$pts outputGapUs=$outputGap ptsGapUs=$ptsGap ageUs=${if(validAge)deltaUs else -1L} preCallbackAgeUs=${preCallbackAgeUs ?: -1L} callbackDrainUs=$callbackUs key=$key bytes=$completeFrameBytes; sampled max 4/s\",currentSpec.generation)\n                                }",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "        if(display==null) display=projection!!.createVirtualDisplay(\"UDP-RDP\",width,height,dpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,null,object:VirtualDisplay.Callback(){\n            override fun onPaused(){if(attachedGeneration!=0)sourceBlockedSince.compareAndSet(0,SystemClock.elapsedRealtime());sessionReport?.noteEncoder(\"VirtualDisplay paused\",generation)}\n            override fun onResumed(){if(attachedGeneration!=0)sourceBlockedSince.set(0);sessionReport?.noteEncoder(\"VirtualDisplay resumed\",generation)}\n            override fun onStopped(){sessionReport?.noteEncoder(\"VirtualDisplay stopped\",generation)}\n        },handler)",
    "b": "        if(display==null) diagnosticCreateDisplay(width,height,dpi)",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "    private fun fail(t:Throwable) {",
    "b": "    private fun diagnosticCreateDisplay(width:Int,height:Int,dpi:Int) {\n        display=projection!!.createVirtualDisplay(\"UDP-RDP\",width,height,dpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,null,object:VirtualDisplay.Callback(){\n            override fun onPaused(){if(attachedGeneration!=0)sourceBlockedSince.compareAndSet(0,SystemClock.elapsedRealtime());sessionReport?.noteEncoder(\"VirtualDisplay paused\",generation)}\n            override fun onResumed(){if(attachedGeneration!=0)sourceBlockedSince.set(0);sessionReport?.noteEncoder(\"VirtualDisplay resumed\",generation)}\n            override fun onStopped(){sessionReport?.noteEncoder(\"VirtualDisplay stopped\",generation)}\n        },handler)\n    }\n    private fun fail(t:Throwable) {",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                    if(active.get()) {\n                        networkReady=true\n                        val fitted=fitProfile\n                        if(fitted!=null) {\n                            // Lock the preset canvas once. Do not force physical rotation.\n                            sessionReport?.noteEncoder(\"DisplayFit: fixed canvas ${fitted.width}x${fitted.height}; dpi=${fitted.density}\",generation)\n                            scheduleConfiguration(fitted.width,fitted.height)\n                        } else {\n                            scheduleConfiguration(if(wantedW>0)wantedW else bounds.width(),if(wantedH>0)wantedH else bounds.height())\n                        }\n                    }",
    "b": "                    if(active.get()) {\n                        val startLinked:()->Unit={\n                            try { if(active.get()){\n                                diagnosticIsolation=null\n                                diagnosticRequestedAt=SystemClock.elapsedRealtime()\n                                sessionReport?.noteEncoder(\"DIAG_BEGIN session=$session stage=1/\"+DiagnosticSuite.COUNT+\" \"+DiagnosticSuite.describe(0),0)\n                                handler.post(diagnosticTick)\n                        networkReady=true\n                        val fitted=fitProfile\n                        if(fitted!=null) {\n                            // Lock the preset canvas once. Do not force physical rotation.\n                            sessionReport?.noteEncoder(\"DisplayFit: fixed canvas ${fitted.width}x${fitted.height}; dpi=${fitted.density}\",generation)\n                            scheduleConfiguration(fitted.width,fitted.height)\n                        } else {\n                            scheduleConfiguration(if(wantedW>0)wantedW else bounds.width(),if(wantedH>0)wantedH else bounds.height())\n                        }\n                            } } catch(e:Exception){fail(e)}\n                        }\n                        if(DiagnosticSuite.pframe)check(sessionReport!=null){\"Diagnostic report unavailable\"}\n                        if(localLoopback&&!DiagnosticSuite.pframe){\n                            check(sessionReport!=null){\"Diagnostic report unavailable\"}\n                            val wide=maxOf(bounds.width(),bounds.height())\n                            val short=minOf(bounds.width(),bounds.height())\n                            val w=(wide.toLong()*1080/short.coerceAtLeast(1)/2*2).toInt().coerceAtLeast(16)\n                            val h=1080\n                            diagnosticCreateDisplay(w,h,metrics.densityDpi)\n                            virtualWidth=w;virtualHeight=h;virtualDpi=metrics.densityDpi\n                            diagnosticIsolation=com.udprdp.codecprobe.DiagnosticIsolation(this,handler,requireNotNull(display),w,h,\n                                {line->sessionReport?.noteEncoder(line,0)},{error->fail(error)},startLinked)\n                            diagnosticIsolation!!.start()\n                        }else startLinked()\n                    }",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "        encoderToken++;stopAudioCapture()",
    "b": "        DiagnosticSuite.clearImpairment();diagnosticIsolation?.close();diagnosticIsolation=null\n        encoderToken++;stopAudioCapture()",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "private fun offers(w:Int,h:Int):List<EncoderChoice> {",
    "b": "private fun offers(sourceWidth:Int,sourceHeight:Int):List<EncoderChoice> {\n        val w=if(DiagnosticSuite.pframe)1920 else sourceWidth\n        val h=if(DiagnosticSuite.pframe)1080 else sourceHeight",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "if(size.width in 16..4096 && size.height in 16..4096 && CodecNegotiation.supports(info,mode))",
    "b": "if(size.width in 16..4096 && size.height in 16..4096 && CodecNegotiation.supports(info,mode) && (!DiagnosticSuite.pframe || (size.width==1920 && size.height==1080 && mime==\"video/avc\" && info.canonicalName==\"c2.qti.avc.encoder\")))",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "var initialBitrate=rateRange.last",
    "b": "if(DiagnosticSuite.pframe)rateRange=targetBitrate..targetBitrate\n        var initialBitrate=rateRange.last",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "val runningCodec=try { configure() } catch(e:Exception) { throw EncoderStartupFailure(e) }",
    "b": "val runningCodec=try { configure() } catch(e:Exception) { throw EncoderStartupFailure(e) }\n        if(DiagnosticSuite.pframe)check(width==1920 && height==1080 && fps==60 && mime==\"video/avc\" && runningCodec.canonicalName==\"c2.qti.avc.encoder\" && ltrConfigured && configuredKeyInterval==-1f && configuredOperatingRate==DiagnosticSuite.operatingRate(diagnosticIndex) && requestedEncoderCap==70f && initialBitrate==10_000_000 && format.getInteger(MediaFormat.KEY_BITRATE_MODE)==MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR){\"PFRAME_FIXED_ENCODER_REQUIRED; no silent substitution\"}",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                    maxCounter(sendMaxUs,sendUs)\n                    if(!sent) {",
    "b": "                    maxCounter(sendMaxUs,sendUs)\n                    if(diagLargeP){\n                        val a=com.udprdp.codecprobe.DiagnosticImpairment.takePframeTrace()\n                        sessionReport?.noteEncoder(\"PFRAME_TX stage=$diagPStage suiteMs=$diagPAt id=$id ptsUs=\"+unit.ptsUs+\" bytes=\"+unit.payload.size+\" queueUs=$queueUs budgetUs=$remaining sendUs=$sendUs sent=$sent queueAfter=\"+sendQueue.size()+\" fecRequested=$fecLevel congested=$videoCongested smooth=$smoothPackets traceMode=\"+a[0]+\" traceBytes=\"+a[1]+\" wireBits=\"+a[2]+\" rateBps=\"+a[3]+\" remainingUs=\"+a[4]+\" debtUs=\"+a[5]+\" setupUs=\"+a[6]+\" pacingWaitUs=\"+a[7]+\" syscallUs=\"+a[8]+\" fecComputeUs=\"+a[9]+\" crcUs=\"+a[10]+\" calls=\"+a[11]+\" blocked=\"+a[12]+\" partial=\"+a[13]+\" submittedBytes=\"+a[14]+\" actualFec=\"+a[15]+\" batch=\"+a[16]+\" result=\"+a[17]+\" nativeUs=\"+a[18]+\" eligible=\"+a[19]+\" datagrams=\"+a[20],currentSpec.generation)\n                    }\n                    if(!sent) {",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                        val oldest=sendQueue.peek()\n                        if(key) {",
    "b": "                        val oldest=sendQueue.peek()\n                        if(DiagnosticSuite.pframe && !key && payload.size>=128*1024)\n                            sessionReport?.noteEncoder(\"PFRAME_SOURCE stage=\"+(diagnosticIndex+1)+\" ptsUs=$ptsUs bytes=\"+payload.size+\" ageUs=\"+((enqueueNs-queuedNs)/1000L)+\" queue=\"+sendQueue.size()+\" oldestUs=\"+(oldest?.let{(enqueueNs-it.queuedNs)/1000L} ?: -1L),currentSpec.generation)\n                        if(key) {",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                    var remaining=0\n                    val sent=try {",
    "b": "                    val diagLargeP=DiagnosticSuite.pframe && currentSpec.isNativeUdp && !key && unit.payload.size>=128*1024\n                    val diagPStage=if(diagLargeP)diagnosticIndex+1 else 0\n                    val diagPAt=if(diagLargeP && diagnosticOrigin>0L) { val at=SystemClock.elapsedRealtime(); val readyAt=diagnosticReadyAt; if(DiagnosticSuite.orAb) { if(readyAt>0L) DiagnosticSuite.orElapsed(diagnosticIndex,at-readyAt) else -1L } else at-diagnosticOrigin } else -1L\n                    var remaining=0\n                    val sent=try {",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/SessionReport.kt",
    "a": "val version=app.packageManager.getPackageInfo(app.packageName,0).versionName ?: \"unknown\"",
    "b": "val version=(app.packageManager.getPackageInfo(app.packageName,0).versionName ?: \"unknown\") + if(com.udprdp.codecprobe.DiagnosticSuite.orAb) \"-LTRFASTCAM\" else if(com.udprdp.codecprobe.DiagnosticSuite.pframe) \"-PFRAME30\" else \"\"",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "        val sendEpoch=AtomicInteger()\n        val pendingKey=",
    "b": "        val sendEpoch=AtomicInteger()\n        val diagSeriesEnabled=localLoopback && DiagnosticSuite.multiLtr(diagnosticIndex) && renewLtr && currentSpec.transport==\"native\"\n        // Only the TX worker assigns wire IDs. A polled/in-flight older AU keeps\n        // its original order; the first fresh successor consumes the hole.\n        var diagGapCount=0\n        var diagGapCutoff=Long.MIN_VALUE\n        var diagGapAt=0L\n        val pendingKey=",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "            sendEpoch.incrementAndGet();pendingKey.set(null);keyCatchUpUntilNs.set(0);deltaWindow=false;clearSendQueue()",
    "b": "            if(diagSeriesEnabled){diagGapCount=0;diagGapCutoff=Long.MIN_VALUE;diagGapAt=0;DiagnosticSuite.clearSeries()}\n            sendEpoch.incrementAndGet();pendingKey.set(null);keyCatchUpUntilNs.set(0);deltaWindow=false;clearSendQueue()",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                    val id=frameId.incrementAndGet() // only attempted network frames consume sequence IDs",
    "b": "                    val id=if(diagSeriesEnabled) synchronized(sendEpoch) {\n                        if(unit.epoch!=sendEpoch.get())null\n                        else {\n                            if(diagGapCount>0 && unit.ptsUs>diagGapCutoff){\n                                if(key){diagGapCount=0;DiagnosticSuite.clearSeries()}\n                                else {\n                                    val before=frameId.getAndAdd(diagGapCount)\n                                    DiagnosticSuite.publishSeries(diagnosticIndex,currentSpec.streamToken,currentSpec.generation,before,before+diagGapCount+1,diagGapCount,diagGapAt)\n                                    sessionReport?.noteEncoder(\"LTRSERIES_WIRE_GAP before=$before successor=\"+(before+diagGapCount+1)+\" lost=$diagGapCount resetAt=$diagGapAt\",currentSpec.generation)\n                                    diagGapCount=0\n                                }\n                            }\n                            frameId.incrementAndGet()\n                        }\n                    } else frameId.incrementAndGet()\n                    if(id==null)continue",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                val now=SystemClock.elapsedRealtime()\n                val nextRate=ratePolicy?.next",
    "b": "                val now=SystemClock.elapsedRealtime()\n                if(diagSeriesEnabled) synchronized(sendEpoch) {\n                    if(diagGapCount>0 && now-diagGapAt>=LtrRecovery.WAIT_MS){\n                        val dropped=resetQueue().coerceAtLeast(0)\n                        sourceDrops.addAndGet(dropped);queueDrops.addAndGet(dropped)\n                        needsKey=true;syncOutstanding=false;requestSync.set(true)\n                        sessionReport?.noteEncoder(\"LTRSERIES fallback: no fresh successor before deadline\",currentSpec.generation)\n                    }\n                }\n                val nextRate=ratePolicy?.next",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                            needsKey=true;syncOutstanding=false;requestSync.set(true)\n                            if(!key && pendingKey.get()?.epoch==epoch) {",
    "b": "                            // Test-only admission of a naturally overflowing P series.\n                            // No queue enlargement; do not pretend queued AUs were sent.\n                            if(diagSeriesEnabled && !key && catchingUp && deltaWindow &&\n                                oldest!=null && oldest.flags and Wire.KEY==0 && sendQueue.size()>=2 &&\n                                diagGapCount==0 && !needsKey && !syncOutstanding && !requestSync.get() &&\n                                !confirmedLossSync.get() && acknowledged && !videoCongested &&\n                                pendingKey.get()==null && !remoteIdrRequests.hasPending(currentSpec.generation,remoteDecoderEpoch) &&\n                                remoteTracker?.reserveLocalGap(ptsUs,epoch)==true) {\n                                val dropped=clearSendQueue()+1\n                                sourceDrops.addAndGet(dropped);queueDrops.addAndGet(dropped)\n                                deltaWindow=false;keyCatchUpUntilNs.set(0)\n                                if(dropped in 2..9){\n                                    diagGapCount=dropped;diagGapCutoff=ptsUs;diagGapAt=SystemClock.elapsedRealtime()\n                                    sessionReport?.noteEncoder(\"LTRSERIES_LOCAL_DROP count=$dropped cutoffPtsUs=$ptsUs epoch=$epoch; waiting for exact RX proof\",currentSpec.generation)\n                                    return@synchronized false\n                                }\n                                // A concurrent poll can remove the last queued item. Fall back.\n                                resetQueue(epoch);needsKey=true;syncOutstanding=false;requestSync.set(true)\n                                return@synchronized false\n                            }\n                            needsKey=true;syncOutstanding=false;requestSync.set(true)\n                            if(!key && pendingKey.get()?.epoch==epoch) {",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/Playback.kt",
    "a": "                            val action=if(spec.isNativeUdp && !usbSession && spec.ltr)\n                                LtrRecovery.nativeGap(lost,frame!=null,eligible,gapNow,pendingGapAt)",
    "b": "                            val localSeriesAt=if(eligible && spec.isNativeUdp && !usbSession &&\n                                lost in 2..9 && pendingGapAt<0L && frame!=null && previous!=null &&\n                                frame.flags and (Wire.KEY or Wire.DISCONTINUITY)==0)\n                                com.udprdp.codecprobe.DiagnosticSuite.consumeSeries(spec.generation,previous,frame.id,lost,gapNow)\n                                else null\n                            val action=if(localSeriesAt!=null)LtrRecovery.GapAction.TRY\n                            else if(spec.isNativeUdp && !usbSession && spec.ltr)\n                                LtrRecovery.nativeGap(lost,frame!=null,eligible,gapNow,pendingGapAt)",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/Playback.kt",
    "a": "                                val lossAt=if(pendingGapAt>=0L)pendingGapAt else gapNow",
    "b": "                                val lossAt=localSeriesAt ?: if(pendingGapAt>=0L)pendingGapAt else gapNow",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/Playback.kt",
    "a": "                                    frame.id-previous==2 && frame.flags and (Wire.KEY or Wire.DISCONTINUITY)==0 &&\n                                    ltr?.beginGap(frame.data,epoch.get(),gapNow,lossAt)==true",
    "b": "                                    frame.id-previous==(if(localSeriesAt!=null)totalLost+1 else 2) && frame.flags and (Wire.KEY or Wire.DISCONTINUITY)==0 &&\n                                    ltr?.beginGap(frame.data,epoch.get(),gapNow,lossAt,if(localSeriesAt!=null)totalLost else 1)==true\n                                if(localSeriesAt!=null)reportRemoteLtr(\"LTRSERIES_RX_PROOF lost=$totalLost started=$started ageMs=\"+(gapNow-lossAt))",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/Playback.kt",
    "a": "                                    val confirmed=keyId!=null && epoch.confirmRecoveryKey(m.epoch,keyId)",
    "b": "                                    if(m.ltrRecovery && com.udprdp.codecprobe.DiagnosticSuite.orAb &&\n                                        ltr?.expired(SystemClock.elapsedRealtime())==true){\n                                        recoveryRequested.set(true)\n                                        inputTimes.remove(pts)\n                                        return null\n                                    }\n                                    val confirmed=keyId!=null && epoch.confirmRecoveryKey(m.epoch,keyId)",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/Playback.kt",
    "a": "                val ltrRecovery=waitingKey && !key && ltr?.candidate(payload,frame.ptsUs,epoch.get())==true",
    "b": "                if(waitingKey && !key && com.udprdp.codecprobe.DiagnosticSuite.orAb &&\n                    ltr?.expired(SystemClock.elapsedRealtime())==true){recover();return}\n                val ltrRecovery=waitingKey && !key && ltr?.candidate(payload,frame.ptsUs,epoch.get())==true",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "        var failedWithLtr=false\n        val preserveVendor=",
    "b": "        var failedWithLtr=false\n        val diagCam=DiagnosticSuite.camValue(diagnosticIndex)\n        val diagCamKey=\"vendor.qti-ext-enc-content-adaptive-mode.value\"\n        var diagCamRejected=false\n        var diagCamRetry=false\n        val preserveVendor=",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                if(ltrHint){failedWithLtr=true;format.setInteger(LtrRecovery.COUNT,1)}",
    "b": "                if(ltrHint){failedWithLtr=true;format.setInteger(LtrRecovery.COUNT,1)}\n                if(diagCam>=0 && !diagCamRejected){\n                    val supported=runCatching { diagCamKey in c.supportedVendorParameters && c.getParameterDescriptor(diagCamKey)?.type==MediaFormat.TYPE_INTEGER }.getOrDefault(false)\n                    if(supported)format.setInteger(diagCamKey,diagCam)\n                    else {diagCamRejected=true;sessionReport?.noteEncoder(\"PFRAME_CAM stage=\"+(diagnosticIndex+1)+\" value=$diagCam status=UNSUPPORTED; stage not scored\",generation+1)}\n                }",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                codecCall(\"start\"){c.start()}\n                encoder=c;surface=input;encoderOutput=callbacks",
    "b": "                codecCall(\"start\"){c.start()}\n                if(diagCam>=0 && format.containsKey(diagCamKey)){\n                    val echoed=runCatching { c.inputFormat.getInteger(diagCamKey) }.getOrNull()\n                    sessionReport?.noteEncoder(\"PFRAME_CAM stage=\"+(diagnosticIndex+1)+\" value=$diagCam echoed=$echoed status=\"+(if(echoed==diagCam)\"ECHOED\" else \"NOT_ECHOED; stage not scored\")+\"; firmware effect unverified\",generation+1)\n                }\n                encoder=c;surface=input;encoderOutput=callbacks",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                failedWithVendor=vendorHint\n                throw e",
    "b": "                failedWithVendor=vendorHint\n                if(format.containsKey(diagCamKey)){\n                    diagCamRejected=true;diagCamRetry=true\n                    sessionReport?.noteEncoder(\"PFRAME_CAM stage=\"+(diagnosticIndex+1)+\" value=$diagCam status=REJECTED; baseline retry; stage not scored: \"+e.message,generation+1)\n                }\n                throw e",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                if(format.containsKey(LtrRecovery.COUNT))format.removeKey(LtrRecovery.COUNT)",
    "b": "                if(format.containsKey(LtrRecovery.COUNT))format.removeKey(LtrRecovery.COUNT)\n                if(format.containsKey(diagCamKey))format.removeKey(diagCamKey)",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "                catch(e:Exception) {\n                    // A codec can advertise",
    "b": "                catch(e:Exception) {\n                    if(diagCamRetry){diagCamRetry=false;continue}\n                    // A codec can advertise",
    "count": 1
  }
]''')

def main():
    root = pathlib.Path(sys.argv[1]).resolve()
    out = pathlib.Path(sys.argv[2]).resolve()
    expected = root / "tools/codec-probe/build/generated/diagnosticSources"
    if out != expected.resolve():
        raise ValueError(f"Refusing unexpected output directory: {out}")
    files = {}
    for module in ("sender", "receiver"):
        src = root / module / "src/main/kotlin"
        for path in sorted(src.rglob("*.kt")):
            relative = path.relative_to(src)
            if module == "sender" and path.name in ("MainActivity.kt", "AccordionMotion.kt", "SettingArt.kt", "ModeLauncherActivity.kt"):
                continue
            files[str(path.relative_to(root))] = (relative, path.read_text(encoding="utf-8"))
    for p in PATCHES:
        relative, code = files[p["path"]]
        count = code.count(p["a"])
        if count != p["count"]:
            raise ValueError(f"Diagnostic adapter out of date: {p['path']} ({count} matches, expected {p['count']}) for {p['a'][:90]}")
        files[p["path"]] = (relative, code.replace(p["a"], p["b"]))
    if out.exists():
        shutil.rmtree(out)
    for relative, code in files.values():
        dest = out / relative
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_text(code, encoding="utf-8")
    print(f"Diagnostics: reused {len(files)} Kotlin sources; validated {len(PATCHES)} adapter anchors")

if __name__ == "__main__":
    main()
