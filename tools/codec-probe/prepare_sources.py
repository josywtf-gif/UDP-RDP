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
    "a": ".put(\"capSchema\",CodecNegotiation.SCHEMA).put(\"nonce\",nonce).put(\"connection\",connectionKind()).put(\"modes\",modes))",
    "b": ".put(\"capSchema\",CodecNegotiation.SCHEMA).put(\"nonce\",nonce).put(\"connection\",connectionKind()).put(\"modes\",modes).put(\"diagnostic\",DiagnosticSuite.MARKER))",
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
    "a": "                    audioEnabled=i.getBooleanExtra(\"audio\",false)\n                    val metrics=resources.displayMetrics",
    "b": "                    audioEnabled=i.getBooleanExtra(\"audio\",false)\n                    diagnosticRequestedAt=SystemClock.elapsedRealtime()\n                    sessionReport?.noteEncoder(\"DIAG_BEGIN session=$session stage=1/\"+DiagnosticSuite.COUNT+\" \"+DiagnosticSuite.describe(0),0)\n                    handler.post(diagnosticTick)\n                    val metrics=resources.displayMetrics",
    "count": 1
  },
  {
    "path": "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt",
    "a": "    private fun foreground() {",
    "b": "    // Diagnostic-only stage controller. The real service retains projection,\n    // route, control socket, session id, and existing generation/decoder handshake.\n    private var diagnosticIndex=0\n    private var diagnosticOrigin=0L\n    private var diagnosticRequestedAt=0L\n    private var diagnosticReadyAt=0L\n    private var diagnosticPreviousGeneration=0\n    private var diagnosticLastSample=0L\n    private var diagnosticAudioChanged=false\n    @Volatile private var diagnosticPictureGeneration=0\n    private val diagnosticReleaseMaxUs=AtomicInteger()\n    private val diagnosticTick=object:Runnable {\n        override fun run(){\n            if(!active.get())return\n            val now=SystemClock.elapsedRealtime()\n            try {\n                val physical=getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate\n                val thermal=getSystemService(PowerManager::class.java).currentThermalStatus\n                val battery=registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))\n                val temp=battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Int.MIN_VALUE) ?: Int.MIN_VALUE\n                val level=battery?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1\n                val scale=battery?.getIntExtra(BatteryManager.EXTRA_SCALE,-1) ?: -1\n                val pct=if(level>=0&&scale>0)100*level/scale else -1\n                check(physical!=null && kotlin.math.abs(physical-60f)<=1f){\"DIAG_HZ_STOP actual=$physical\"}\n                check(thermal<PowerManager.THERMAL_STATUS_SEVERE && temp<450 && (pct<0||pct>15)){\"DIAG_THERMAL_OR_BATTERY_STOP thermal=$thermal temp=$temp pct=$pct\"}\n                check(DiagnosticSuite.sceneFailure()==null){\"DIAG_3D_FAILED \"+DiagnosticSuite.sceneFailure()}\n                val ready=generation>diagnosticPreviousGeneration && diagnosticPictureGeneration==generation && connected && !configurationInFlight && spec!=null\n                if(diagnosticReadyAt==0L && ready){\n                    diagnosticReadyAt=now\n                    if(diagnosticOrigin==0L){diagnosticOrigin=now;DiagnosticSuite.sceneBegin(now)}\n                    sessionReport?.noteEncoder(\"DIAG_READY stage=\"+(diagnosticIndex+1)+\" session=$session transitionMs=\"+(now-diagnosticRequestedAt)+\" actual=\"+lockedSummary,generation)\n                }\n                check(diagnosticReadyAt!=0L || now-diagnosticRequestedAt<30000L){\"DIAG_TRANSITION_TIMEOUT stage=\"+(diagnosticIndex+1)}\n                val elapsed=if(diagnosticOrigin==0L)0L else now-diagnosticOrigin\n                val desired=DiagnosticSuite.indexAt(elapsed)\n                DiagnosticSuite.remainingMs=(DiagnosticSuite.TOTAL_MS-elapsed).coerceAtLeast(0)\n                val phase=if(diagnosticReadyAt==0L)\"TRANSITION\" else if(now-diagnosticReadyAt<DiagnosticSuite.WARMUP_MS)\"WARMUP\" else \"MEASURE\"\n                DiagnosticSuite.status=\"Этап \"+(diagnosticIndex+1)+\"/\"+DiagnosticSuite.COUNT+\" · \"+DiagnosticSuite.stageName(diagnosticIndex)+\" · \"+phase\n                val dt=if(diagnosticLastSample==0L)1000L else (now-diagnosticLastSample).coerceAtLeast(1)\n                diagnosticLastSample=now\n                sessionReport?.noteEncoder(\"DIAG_WINDOW stage=\"+(diagnosticIndex+1)+\" phase=$phase suiteMs=$elapsed session=$session connected=$connected reconnecting=$reconnecting pictureReady=$ready controlSilenceMs=\"+(if(lastAck>0)now-lastAck else -1)+\" physicalHz=$physical thermal=$thermal batteryTempDeciC=$temp batteryPct=$pct releaseMaxUs=\"+diagnosticReleaseMaxUs.getAndSet(0)+\" \"+DiagnosticSuite.sample(dt),generation)\n                if(desired>diagnosticIndex){\n                    check(desired==diagnosticIndex+1 && diagnosticReadyAt>0L && !configurationInFlight && spec!=null){\"DIAG_STAGE_INCOMPLETE stage=\"+(diagnosticIndex+1)}\n                    sessionReport?.noteEncoder(\"DIAG_STAGE_END stage=\"+(diagnosticIndex+1)+\" session=$session elapsedMs=$elapsed pictureReady=$ready\",generation)\n                    if(desired==DiagnosticSuite.COUNT){\n                        endReason=\"DIAG_COMPLETE stages=\"+DiagnosticSuite.COUNT+\" elapsedMs=$elapsed; completed schedule, not quality PASS\"\n                        sessionReport?.noteEncoder(endReason,generation)\n                        DiagnosticSuite.status=\"Прогон завершён; отчёт в Downloads\"\n                        main.post{if(active.get())stopSelf()}\n                        return\n                    }\n                    diagnosticIndex=desired;diagnosticReadyAt=0L;diagnosticRequestedAt=now;diagnosticPreviousGeneration=generation\n                    val next=DiagnosticSuite.configure(requireNotNull(options),diagnosticIndex)\n                    diagnosticAudioChanged=audioEnabled!=next.getBooleanExtra(\"audio\",true)\n                    audioEnabled=next.getBooleanExtra(\"audio\",true)\n                    receiverOptions=DiagnosticSuite.receiverOptions(diagnosticIndex)\n                    options=next\n                    lockedProfile=null\n                    asyncRejected=false;vendorLatencyRejected=false\n                    sourceRecoveryCount=0;lastSourceRecoveryMs=0L;sourceRecoveryNoticeMs=0L\n                    DiagnosticSuite.sceneBegin(now)\n                    sessionReport?.noteEncoder(\"DIAG_STAGE_BEGIN stage=\"+(diagnosticIndex+1)+\" session=$session \"+DiagnosticSuite.describe(diagnosticIndex),generation)\n                    scheduleConfiguration(sourceW,sourceH)\n                }\n                handler.postDelayed(this,1000L)\n            }catch(e:Exception){fail(e)}\n        }\n    }\n    private fun foreground() {",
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
    "b": "        destroyed.set(true);main.removeCallbacks(sourceWatch);handler.removeCallbacks(diagnosticTick)\n        if(!endReason.startsWith(\"DIAG_COMPLETE\"))DiagnosticSuite.status=\"Прогон остановлен: \"+endReason",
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
    "a": "        updater=Updater(this,\"UDP-RDP-receiver.apk\")\n",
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
    "a": "        val update=Ui.iconButton(this,com.udprdp.common.R.drawable.ui_refresh,\"Проверить обновления\") { updater.check() }\n        header.addView(update,LinearLayout.LayoutParams(Ui.dp(this,56),Ui.dp(this,52)))\n",
    "b": "",
    "count": 1
  },
  {
    "path": "receiver/src/main/kotlin/com/udprdp/receiver/MainActivity.kt",
    "a": "        update.requestFocus()",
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
            if module == "sender" and path.name in ("MainActivity.kt", "AccordionMotion.kt", "SettingArt.kt"):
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
