# W01.1 — isolated hardware codec experiment

This optional APK is not a new receiver, not part of the production apps, and has no network or media projection permission. The normal Gradle invocation does not include it. Stop both UDP-RDP apps before using it. The app ID is `com.udprdp.codecprobe`.

## Build and run

- GitHub Actions → **W01.1 isolated codec probe** → successful run → Artifacts → UDP-RDP-CodecProbe (unzip the APK).
- Install the same diagnostic APK on smartphone and TV. Open it separately from UDP-RDP.
- On smartphone, press 1; after completion press 3 and save the ZIP. Transfer the ZIP to the TV using your existing file transfer method.
- On TV, press 1 to test local encoder availability and decode local samples; then press 2 and select the smartphone ZIP; press 3 to export the TV report. Send both ZIPs to the chat. A system document picker is required for archive exchange; on TVs lacking it, the screen/logcat report is a partial fallback, not proof of cross-device decode.
- Manual build: `gradle -PcodecProbe=true :tools:codec-probe:assembleDebug`.

## Method and limitations

Exact landscape mode of W00: 2344×1080, 60 FPS, 12 Mbps target, no B frames, 10 s GOP; synthetic EGL Surface, 180 pictures per sample. CBR requested when advertised. AVC and HEVC each get baseline, two temporal layers (`android.generic.2`), and intra refresh (30 frames), never combined. No silent fallback to software or a different size. All regular advertised candidates are listed; one exact hardware codec per MIME/role is tested, preferring the known Qualcomm encoder / Realtek decoder when present. This does not exhaust every codec/profile or prove real-time MediaProjection performance. Optional vendor low-latency hints from the live path are not applied. The production ReferenceRecovery logs remain the source of existing capability evidence.

Reports record requested/actual formats, profile list, selected codec, sample count, per-buffer temporal metadata and recognized NAL headers, decoder output count, and imported sample SHA-256. MP4 samples retain coded payload and codec configuration. Surface releases are not panel presentations. If exact hardware is not advertised, the result is limited to this selection policy, not proof that no fallback can work. A driver stuck inside a platform call cannot be hard-timed-out by the app; close the separate app if necessary. No data are collected during live streaming. No auto-start or background service.

Interpretation: COMPLETE means the isolated trial produced the expected number of samples; BITSTREAM_LAYER_EVIDENCE is evidence of layers 0 and 1 in recognized NALs, not proof of disposable dependencies. Intra refresh needs bitstream-level intra-region analysis against the baseline. A returned key, accepted configure, or missing NAL metadata alone does not establish support or ignored behavior. Final SUPPORTED/IGNORED/FAILED/UNSUPPORTED/UNVERIFIED classification is recorded after inspecting evidence and cross-device decode. If synthetic content is insufficient, leave UNVERIFIED. Android API reference: https://developer.android.com/reference/android/media/MediaFormat and https://developer.android.com/reference/android/media/MediaCodec.
