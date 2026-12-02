# UDP-RDP
Screen and internal game audio from Android to Android TV over local Wi-Fi.

## Installation
Download both APKs from [Releases](https://github.com/josywtf-gif/UDP-RTP/releases).
Install UDP-RDP-sender.apk on the phone and UDP-RDP-receiver.apk on the television.
Update both apps together: Wire v5 changes native short-block FEC and is not compatible with older wire versions.
Open the receiver first, then choose its IP on the sender and grant screen capture permission.
Use a trusted LAN with client isolation disabled. Manual IP does not bypass true client isolation.

## Fixed quality presets (current)
The sender starts without a bandwidth preflight or dynamic video bitrate/resolution adaptation. It negotiates only hardware-compatible dimensions for the selected codec, short-edge cap and target FPS. Presets: Speed (720p / 60 FPS / 8 Mbps), Balance (1080p / 60 FPS / 12 Mbps), Quality (native capture resolution / 30 FPS / 16 Mbps). The shorter source dimension determines 720p and 1080p; the other dimension follows the source aspect ratio. Native never scales up, and all modes round down only for required hardware alignment. Unsupported modes are reported rather than silently downgraded. Custom video settings remain available. Rotation preserves the chosen bitrate and FPS while respecting source aspect ratio and hardware alignment. FEC, packet pacing, IDR recovery, bounded queues and optional receiver pacing remain active. Ordinary lightweight RTT probes remain active; no startup network test is needed.

## Native streaming engine (v3) — historical notes
Historical transports (current UI exposes native RTP/UDP and TCP diagnostics only):
- Native RTP/UDP + RS FEC (default): custom RTP payload, 90 kHz timestamp, full source PTS, generation token, 1280-byte data shards, two GF(256) parity shards per 10 data shards (per six for IDR). Four interleaved blocks; recovery of up to two lost data shards per block when both parity shards arrive, no ARQ. Native nonblocking sockets, bounded assembly window and send deadlines.
- TCP diagnostic: native nonblocking TCP_NODELAY, framed access units, disconnect/reconnect on an incomplete timed-out write; TCP retransmissions may increase latency. Audio/control remain UDP.
- UDP XOR: prior Kotlin transport and XOR FEC, adapted to the v3 handshake. Intended for A/B comparison, not old-version interoperability.
This is a custom RTP payload, not a GameStream, WebRTC or generic RTP decoder-compatible implementation.

The sender and receiver have bounded video queues, dependency-aware resets and prompt IDR requests. Sender timestamps are carried through the native transport. TV supports optional VSync pacing (bounded to one frame) and immediate output (default), with on-screen diagnostics including decoder input FPS, current encoder bitrate, sender-side drops and frames withheld awaiting IDR. Network gaps preserve valid frames received before the gap; local overload alone clears the decoder epoch. Native sends use smaller paced bursts, bounded socket-pressure retry and a 12 ms gap grace period. Both apps request a Wi-Fi low-latency lock where supported. Default keyframe interval is 10 seconds, with on-demand recovery. Earlier versions used adaptive bitrate; the current version uses fixed settings. Start with H.264, 1080p / 60 FPS / 12 Mbps / CBR and SurfaceView.
The overlay reports actual frame arrival and Surface submission rates, not physical panel refresh. Capture-to-Surface is an estimate based on encoder PTS and a minimum-RTT control-clock sample; it excludes panel processing and may be unavailable on some codecs. For actual glass-to-glass latency use high-speed camera footage of both screens.

## Modules
- sender: MediaProjection foreground service, hardware AVC/HEVC, PCM capture, adjustable resolution, FPS, bitrate, keyframe interval.
- receiver: hardware decoder, fit-center SurfaceView/TextureView, D-pad settings and exit dialog, AudioTrack.
- common: Android NDK native transport, GF(256) FEC, legacy UDP framing, discovery (broadcast + DNS-SD), control messages, GitHub updater.

## Protocol
50000 UDP discovery / 50001 UDP or TCP video / 50002 UDP audio / 50003 UDP control.
Native RTP header (12 bytes), then custom big endian frame ID (4), frame byte length (4), source PTS in microseconds (8), approximate encoder latency in microseconds (4; -1 if unavailable), shard index (2), flags (1), parity index (1); total header 36 bytes, max datagram 1316 bytes. RTP SSRC identifies the stream generation. No UDP retransmission. Audio header: magic (4), sequence (4), monotonic timestamp nanoseconds (8), PCM stereo 48 kHz 16-bit. No retransmission.
Control JSON includes magic, session, generation, stream settings, clock samples and pressure feedback. Heartbeat acknowledgements and stop command.
Protocol is unencrypted and unauthenticated; only use trusted Wi-Fi. Android may prohibit capture of protected video or audio. Actual frame rate and latency depend on codec/display/network hardware.

## Build
JDK 17, Android SDK 35, Gradle 8.11.1, NDK 27.2.12479018 and CMake 3.22.1:
```sh
gradle :common:testReleaseUnitTest :sender:assembleRelease :receiver:assembleRelease
```
CI runs native FEC, UDP and TCP loopback tests and Kotlin protocol/pacing/network-policy tests before publishing both signed APKs on main. The development signing key is committed intentionally for upgrade continuity, not for authenticity. Anyone with the public key file can sign a compatible APK; install only trusted releases. Never regenerate or replace it for this application ID.

## Validation
Compare 60 FPS game and scrolling with Native RTP/UDP and TCP using identical codec/resolution/bitrate; repeat with VSync on/off and audio on/off. Save the TV overlay and `adb logcat -s UDP-RDP` from both devices. A TCP improvement indicates UDP transport/loss may be a bottleneck; unchanged high RX→Surface suggests decoder/display pipeline. On-device POCO / TCL compatibility, audio policies, high FPS, rotation and measured glass-to-glass latency require hardware testing.

## Session reports
The phone automatically records the TV's diagnostic samples to `Download/UDP-RDP_<transport>_YYYY-MM-DD_HH-mm-ss-SSS.txt` (UTF-8, Android MediaStore Downloads). Reports contain requested settings, actual stream generations, receiver settings, approximately one-second samples, minimum/maximum/mean/count for every metric, and missing sample count. They are published when the stream stops normally, including remote stop and handled connection errors. No broad storage permission is required. The TV repeats the last six telemetry rows in control acknowledgements; the sender deduplicates them. A lost final UDP message, a partial last second or abrupt process termination can omit data. Reports do not depend on the overlay setting. Update both apps to enable telemetry. This update changes diagnostics only, not video/audio encoding or transport.

## Native transport v4
Both apps must be updated together. The native RTP header is now 40 bytes (adds a frame CRC-32); TCP framing is 36 bytes. UDP sends up to three parity shards per block, uses six-way interleaving and an 18 ms reorder grace period. Delta protection adapts between two and three parity shards; keyframes always use three. CRC failure is discarded and triggers safe recovery. No retransmissions in UDP. Android MediaCodec does not expose a portable reference-picture invalidation API; recovery remains at a keyframe, now with explicit decoder resync and throttled repeat IDR requests. Sender congestion and receiver decode overload are treated separately; repaired shards affect FEC rather than bitrate alone. Reports include sender FPS, IDRs, send failures, peak send/queue time and frame size. Small heartbeat ACKs are separate from telemetry. Stop messages are retried, including on rejected-session heartbeats. Legacy metrics without timestamps are marked unavailable.

Report filenames identify the selected video transport: `Native-RTP-UDP-RS-FEC`, `TCP`, or `UDP-XOR`. The timestamp keeps separate sessions distinguishable.

## Native transport v5 / pipeline update
Both APKs must be updated together. RS parity for a short final group is transmitted at the longest data-shard length in that group (zero padding is implicit); parity count and CRC validation are retained. The native receiver may recover at a complete CRC-verified IDR after a bounded gap grace and uses a shorter backlog deadline only for measured high cadence with multiple complete successors. The previous long recovery windows remain for sparse or progressing frames. JNI reuses sender scratch storage and a worker-owned statistics array; RX payload no longer needs a second Kotlin copy. Session reports use a bounded independent I/O worker; dropped report events are counted. PCM writes are bounded to 30 ms of queued sample frames, partial writes get a short retry budget, and one short missing packet may be concealed with silence. These changes do not guarantee physical panel latency; hardware tests remain necessary.

## Pipeline modernization (Wire v5 retained)
Native UDP/TCP sender now uses a bounded direct-buffer pool with exclusive leases and synchronous JNI access, avoiding the Java-to-C++ access-unit copy. RX still uses one Java payload allocation per assembled frame. ARM64 Reed–Solomon uses NEON nibble lookup multiplication; all other targets use scalar GF arithmetic. Auto mode may step down to a previously negotiated smaller resolution at the same FPS/codec after sustained source, decoder or severe bandwidth pressure, and cautiously step up after 45 clean high-cadence seconds. Manual profiles are unchanged. Shared queue budgets constrain pacing using credible source age and local decoder age; duplicate scheduled display slots are dropped only after decoding. PCM queue feedback adjusts playback rate by at most ±0.5% where supported. Logs record resolution transitions, pool reuse, slot drops and audio playback rate. Hardware behavior, including NEON performance, decoder flush behavior and audio rate support, still requires device testing.

## Receive pool and optional async encoder
Native UDP/TCP receive workers now stage a completed frame and copy into a reusable direct lease; decoder input owns the lease until MediaCodec has consumed the bytes. Key pictures use a sliced buffer and copy only CSD; queue invalidation drains and releases all leases. Legacy XOR uses the same ownership interface with heap-backed input. Optional experimental asynchronous surface encoder uses bounded callback events, retains codec output indices until drain, and reverts to synchronous mode on configuration/start/runtime failure. The default remains synchronous for compatibility. Wire v5 is unchanged. RX pool reuse/allocation telemetry is appended to schema 9; neither full native assembly zero-copy nor Opus is implemented here.
Display slot conflicts try the next free VSync only inside the remaining budget; immediate submissions are not treated as exact display reservations. Control replies use a single bounded worker rather than a new thread for each message.

## Performance cleanup (Wire v5)
Pacing retains its existing percentile semantics using fixed primitive scratch arrays; frame diagnostics use bounded primitive sample windows and sort each window once. Fast native loss/repair feedback remains immediate before decoder acceptance, but full statistics are retrieved only once per second. Verified recovery IDRs are reused instead of assembled and CRC-checked twice. Rate decisions run at 20 Hz with immediate severe/loss bypass. Full frame traces are skipped when report recording is disabled. Schema 10 adds five-second process CPU, Java/native heap and ART GC sampling, not total process RSS or hardware codec utilization. No new transport or codec modes are added.
Resource sampling is performed on the existing sender report writer and receiver reply worker, not on codec or packet-processing threads. A baseline is established before publishing interval CPU/GC measurements.


## Performance & stability update (Wire v5 retained)
Fixed presets and transport compatibility are unchanged. QP minimum is opt-in (previous defaults are reset); the old eight-second probe-only experiment was removed, normal lightweight RTT probes remain. Projection/codec and playback shutdown run off the main thread; decoder input/output share short codec operations, and generation/flush checks protect outstanding output indices. SurfaceHolder destruction synchronizes only an in-flight render submission; owned SurfaceTexture is retained until decoder shutdown. AudioTrack and audio socket are opened only while audio is requested. Native UDP uses scatter/gather for source shards, bounded reusable assembly storage and reusable completed-frame memory; CRC and RS parity remain unchanged. Pacing percentiles are refreshed less frequently while timestamps are sampled on every frame. More aggressive gap recovery requires four complete successors and measured high cadence. No device performance gains are claimed without hardware measurements.

Unused automatic bitrate/resolution policy classes and their obsolete tests were removed; adaptive link pacing and FEC protection retain regression tests. Legacy XOR and forced-smooth compatibility handlers remain isolated because the Wire v5 receiver still accepts those transports from older peers. The current UI does not expose them.


### Engine simplification (next release)

- Source age is now observational: late complete encoded pictures are not discarded solely because their PTS is old. Restart the same encoder mode at most once until ten seconds of healthy operation, only after 2.5 seconds of continuously observed age at or above 250 ms. A quiet source is not stale evidence. Actual reference loss, bounded TX/RX queues and discontinuity IDRs remain protected.
- Remove the sender's duplicate frame-budget smoothing trigger; native socket pressure and independent link feedback remain. Receiver playback alone requests recovery IDRs; the UI watchdog retains the 15-second deadline. Remove PixelCopy polling, which returned black on the tested TV and was diagnostic only.
- Schema 16 keeps per-second sender/receiver counters, age percentiles, RTT, FEC, audio and resource metrics but removes individual TX/probe traces. Keep the existing transports, hardware codecs, presets, audio continuity, permanent signing and updater. Device validation remains required; temporary source age can be visible until recovery instead of blanking the picture.


### Core latency corrections

- Use the receiver monotonic clock for immediate and timed Native UDP Surface submissions; preserve previously submitted timestamp order and keep the existing compatibility fallback. The `direct` diagnostic still means no planned delay, not the boolean overload. Source PTS remains unchanged for cadence and wire compatibility.
- Recover once per unhealthy epoch after 900 ms of continuous age >=400 ms (or the existing 2.5 s at >=250 ms), with startup grace and cooldown unchanged. Ten seconds of real healthy pictures, not idle time, re-arms recovery. During a persistent-age restart only, request hardware operating-rate headroom if the codec advertises support; fall back to nominal hints if rejected. Preset FPS, size and bitrate stay fixed.
- Retry outstanding sync requests after 350 ms and receiver key requests after 250 ms on Native UDP; retain emergency and normal unsolicited IDR throttles. Fast native feedback owns network recovery.
- Add aggregate async callback-to-drain measurements to schema 17. Keep synchronous/async preference, the encoder FPS limiter, FEC, audio, Wire version and signing unchanged. Physical device validation is still required.

## ADB USB (экспериментальный проводной транспорт)

1. Установите одинаковую актуальную версию отправителя и приёмника. Откройте обе программы.
2. На смартфоне включите «Отладка по USB» в параметрах разработчика. Соедините смартфон и телевизор USB-кабелем с поддержкой передачи данных.
3. Разрешите приложению приёмника доступ к USB на телевизоре, если Android запросит его. На смартфоне подтвердите системный запрос RSA-авторизации ADB только для доверенного телевизора.
4. На смартфоне откройте «Настройки → Способ подключения → ADB USB». После появления телевизора нажмите «Старт» и подтвердите захват экрана.
5. Для возврата к Wi-Fi или Wi-Fi Direct остановите поток и выберите нужный способ. Кабель можно оставить подключённым.

ТВ работает как USB-хост. На смартфоне adbd подключается только к трём TCP-службам приложения на loopback (50004–50006). Видео использует существующий нативный TCP-транспорт, управление и Opus сохраняют форматы приложения, FEC для USB не используется. При активной трансляции объявления о доступности приёмника приостанавливаются. Никакие команды ADB shell не исполняются; доступ к экрану остаётся под контролем системного MediaProjection.

ADB USB требует доступного приложению интерфейса USB Host на ТВ и отладки USB на смартфоне; совместимость зависит от прошивки, кабеля и модели. Если проводной режим недоступен, обычные беспроводные режимы остаются доступны. На практике задержка и стабильность USB требуют замеров на реальных устройствах. После использования можно отозвать авторизацию USB и отключить отладку.
