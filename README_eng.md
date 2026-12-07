# UDP-RDP

<p align="center">
  <a href="README_ru.md"><img src="docs/buttons/ru.svg" alt="Русский" width="48%"></a> <a href="README_eng.md"><img src="docs/buttons/en.svg" alt="English" width="48%"></a>
</p>
<p align="center">
  <a href="https://github.com/josywtf-gif/UDP-RTP/releases/latest"><img src="docs/buttons/stable-en.svg" alt="Stable" width="48%"></a> <a href="https://github.com/josywtf-gif/UDP-RTP/releases/tag/v1.0.250-beta.250"><img src="docs/buttons/beta-en.svg" alt="Beta" width="48%"></a>
</p>

**UDP-RDP** is a single application for local screen and game audio streaming between Android devices over Wi-Fi or ADB USB. It supports phones, tablets, Android TV and TV boxes, and is designed primarily for low-latency gaming on a larger screen. Internet access is not required for streaming itself.

### Two roles in one application

- **Send** — capture the screen and audio, discover a receiving device, select quality and start streaming.
- **Receive** — wait for a connection, play video and audio, and navigate using a remote or touchscreen.

Choose a role on first launch. The app remembers your choice and opens the corresponding interface on subsequent launches. To change roles, open Settings and select the role-switch option after ending the stream. Settings are retained independently of the selected role. Separate Sender and Receiver installations are no longer required.

| Application | APK | Package ID | System |
| --- | --- | --- | --- |
| UDP-RDP | `UDP-RDP.apk` | `com.udprdp.sender` | Android 10+ (API 29) |

### Features

- **Wi-Fi:** shared local network or phone hotspot. Automatic receiver discovery, native RTP/UDP with Reed–Solomon FEC, adaptive loss protection and packet pacing.
- **ADB USB:** wired video and audio streaming without Wi-Fi; native TCP without FEC. Compatibility depends on the receiver's USB Host support and firmware.
- **Video:** hardware H.264 (AVC) and H.265 (HEVC), 720p, 1080p, 1440p or native resolution, 30/60 FPS, 2–50 Mbps target bitrate, CBR/VBR. Hardware-compatible mode negotiation, aspect ratio preservation and screen rotation handling.
- **Low latency:** asynchronous encoding with synchronous fallback on failure, real-time priority, B-frame disabling, configurable IDR interval, bounded queues and video stream recovery.
- **TV playback:** hardware decoding, SurfaceView/TextureView, low-latency mode, adaptive frame pacing and remote control (D-pad) navigation.
- **Audio:** internal audio capture, stereo Opus at 48 kHz / 160 kbps with 5 ms packets, PCM16 fallback and adaptive playback. Audio streaming can be toggled during a session.
- **Display fitting:** adjusts phone resolution and DPI to fit the TV, restoring the original settings after a normal stop. Requires Android 15+ and Shizuku.
- **Diagnostics:** overlay with resolution, bitrate, FPS and estimated latency; detailed TXT session reports saved to the phone's Download folder when streaming ends.
- **Updates:** stable builds — [Releases/latest](https://github.com/josywtf-gif/UDP-RTP/releases/latest); experimental builds — [prereleases](https://github.com/josywtf-gif/UDP-RTP/releases), branch `beta`. The `releases` branch is promoted only after explicit approval. Stable patch numbers advance independently of beta builds.

### Quality presets

| Preset | Resolution | FPS | Bitrate |
| --- | --- | ---: | ---: |
| Speed | 720p | 60 | 6 Mbps |
| Balance | 1080p | 60 | 10 Mbps |
| Quality | Native / up to 1440p with display fitting | 30 | 14 Mbps |
| Custom | Selectable | 30/60 | 2–50 Mbps |

Resolution depends on the source aspect ratio and hardware codec capabilities. Native resolution is never upscaled. The application does not dynamically lower the target bitrate or resolution to compensate for network loss.

### Advanced settings

Custom settings include codec and quality selection, IDR interval, low-latency encoding and decoding, playback options, TCP testing over Wi-Fi and experimental AF41 traffic priority.

Custom settings → Experimental includes a Wi-Fi High Performance switch (off by default; not applied by standard presets). It is requested only over Wi-Fi on receivers below Android 14; if the request throws an error or the receiver runs Android 14+, the standard Low Latency mode is used. A system mode request does not guarantee hardware activation.

Experimental settings:

- Encoder FPS CAP and Operating Rate (manual tuning for 60 FPS).
- Vendor Low Latency.
- Normal and large P-frame RTP pacing targets (12–120 Mbps or Auto; Wi-Fi only, with congestion safeguards).
- Frame Pacer wait limit and VSync alignment.
- Minimum adaptive audio buffer target.

Experimental settings depend on hardware support. Standard presets use automatic values for these controls.

### Installation and connection

1. Download the single **UDP-RDP.apk** from [Releases](https://github.com/josywtf-gif/UDP-RTP/releases/latest).
2. Install the same APK on both devices. Choose Send on the source and Receive on the destination.
3. Open the app in the selected roles and use one of the connection methods below.

Migration: download the new APK manually once. It upgrades the old sender package if the signing certificate is compatible. The old receiver has a different package ID; install the unified APK separately on the TV and do not run the old receiver simultaneously. You can uninstall it manually after testing.

**Wi-Fi:** connect both devices to the same network or connect the TV to the phone's hotspot. Select Wi-Fi in the sender settings, wait for the receiver to appear, start streaming and grant screen capture permission.

**ADB USB:** enable USB debugging on the phone, connect the devices using a data-capable USB cable, grant USB access on the TV and approve RSA authorization on the phone. Select ADB USB in the sender settings and start streaming.

### Requirements and recommendations

- On-device validation of the unified application is ongoing.
- Android 10+ on both devices; hardware codecs supporting the selected mode. Shizuku is not required for ordinary streaming without display fitting.
- USB requires accessible USB Host support on the receiver and trusted ADB authorization. USB debugging can be disabled afterwards.
- For 60 FPS, set the phone display to 60 Hz before streaming. If necessary, disable Miracast / wireless display on the TV and exempt the app from battery restrictions on both devices.
- Use a trusted local network without client isolation: the protocol is unencrypted and unauthenticated. Protected video and audio may not be capturable.
- Actual FPS, smoothness and latency depend on the devices, game and connection. The overlay estimates latency up to Surface submission, excluding TV panel processing and display.

---

## Build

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
