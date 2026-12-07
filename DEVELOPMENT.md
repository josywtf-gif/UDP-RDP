# UDP-RDP — technical reference / Для разработчиков

User guides: [Русский](README_ru.md) · [English](README_eng.md)

This page preserves the technical details previously included in the user README. Experimental settings depend on device support and build version; see the changelog and current source for implementation status.

## Implementation and transport

- **Wi-Fi:** shared local network or phone hotspot. Automatic receiver discovery, native RTP/UDP with Reed–Solomon FEC, adaptive loss protection and packet pacing.
- **ADB USB:** wired video and audio streaming without Wi-Fi; native TCP without FEC. Compatibility depends on the receiver's USB Host support and firmware.
- **Video:** hardware H.264 (AVC) and H.265 (HEVC), 720p, 1080p, 1440p or native resolution, 30/60 FPS, 2–50 Mbps target bitrate, CBR/VBR. Hardware-compatible mode negotiation, aspect ratio preservation and screen rotation handling.
- **Low latency:** asynchronous encoding with synchronous fallback on failure, real-time priority, B-frame disabling, configurable IDR interval, bounded queues and video stream recovery.
- **TV playback:** hardware decoding, SurfaceView/TextureView, low-latency mode, adaptive frame pacing and remote control (D-pad) navigation.
- **Audio:** internal audio capture, stereo Opus at 48 kHz / 160 kbps with 5 ms packets, PCM16 fallback and adaptive playback. Audio streaming can be toggled during a session.
- **Display fitting:** adjusts phone resolution and DPI to fit the TV, restoring the original settings after a normal stop. Requires Android 15+ and Shizuku.
- **Diagnostics:** overlay with resolution, bitrate, FPS and estimated latency; detailed TXT session reports saved to the phone's Download folder when streaming ends.
- **Updates:** stable builds — [Releases/latest](https://github.com/josywtf-gif/UDP-RTP/releases/latest); experimental builds — [prereleases](https://github.com/josywtf-gif/UDP-RTP/releases), branch `beta`. The `releases` branch is promoted only after explicit approval. Stable patch numbers advance independently of beta builds.

## Advanced settings

Custom settings include codec and quality selection, IDR interval, low-latency encoding and decoding, playback options, TCP testing over Wi-Fi and experimental AF41 traffic priority.

Custom settings → Experimental includes a Wi-Fi High Performance switch (off by default; not applied by standard presets). It is requested only over Wi-Fi on receivers below Android 14; if the request throws an error or the receiver runs Android 14+, the standard Low Latency mode is used. A system mode request does not guarantee hardware activation.

Experimental settings:

- Encoder FPS CAP and Operating Rate (manual tuning for 60 FPS).
- Vendor Low Latency.
- Normal and large P-frame RTP pacing targets (12–120 Mbps or Auto; Wi-Fi only, with congestion safeguards).
- Frame Pacer wait limit and VSync alignment.
- Minimum adaptive audio buffer target.

Experimental settings depend on hardware support. Standard presets use automatic values for these controls.

## Build and signing

JDK 17 · Android SDK 35 · Gradle 8.11.1 · NDK 27.2.12479018 · CMake 3.22.1

```sh
gradle :common:testReleaseUnitTest :sender:assembleRelease
```

- `sender` — unified application and capture.
- `receiver` — playback library in the unified APK.
- `common` — native transport, FEC and shared logic.

After v1.0.229, official APKs use a permanent private release key stored in GitHub Actions Secrets. Local Gradle builds produce unsigned APKs; CI signs them using `signing/sign-apks.sh` and verifies the certificate fingerprint. A public certificate lineage supports upgrades from older versions where Android permits; if an upgrade fails, reinstalling will reset local settings. Older APKs were signed with a public key and do not establish authenticity. Install only from official releases.

Release certificate SHA-256: `40c7e484d880478940eb5e47c75ba4e022b43a7a1d444172d0c6423f5d4d27f1`.

[Changelog](changelog.md) · [Roadmap](roadmap.md) · [Development rules](rule.md)
