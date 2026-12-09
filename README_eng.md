# UDP-RDP

<p align="center">
  <a href="README.md"><img src="docs/buttons/ru.svg" alt="Русский" width="48%"></a> <a href="README_eng.md"><img src="docs/buttons/en.svg" alt="English" width="48%"></a>
</p>
<p align="center">
  <a href="https://github.com/josywtf-gif/UDP-RDP/releases/latest"><img src="docs/buttons/stable-en.svg" alt="Stable" width="48%"></a> <a href="https://github.com/josywtf-gif/UDP-RDP/releases/tag/v1.0.252-beta.279"><img src="docs/buttons/beta-en.svg" alt="Beta" width="48%"></a>
</p>
<p align="center">
  <a href="https://t.me/josywtf"><img src="docs/buttons/telegram.svg" alt="Contact on Telegram — @josywtf" width="96%"></a>
</p>

**UDP-RDP** streams your Android phone or tablet screen and audio to Android TV, a TV box or another Android device. Designed for low-latency gaming on a bigger screen. No internet connection is required for streaming.

## Features

- One APK for sending and receiving.
- Wireless Wi-Fi and wired ADB USB connections.
- Video up to 1440p or native resolution, at 30 or 60 FPS.
- Hardware-accelerated H.264 and H.265 encoding.
- Internal audio streaming with an audio toggle.
- Receiver interface navigation using a TV remote.
- Phone display fitting for your TV (Android 15+ and Shizuku).
- On-screen FPS, resolution, bitrate and estimated latency.
- Advanced settings for manual quality and smoothness tuning.

## Quality presets

| Mode | Resolution | FPS | Bitrate |
| --- | --- | ---: | ---: |
| Speed | 720p | 60 | 6 Mbps |
| Balance | 1080p | 60 | 10 Mbps |
| Quality | Native / up to 1440p with display fitting | 30 | 14 Mbps |
| Custom | Selectable | 30/60 | 2–50 Mbps |

Available resolutions and frame rates depend on device capabilities. Balance is a recommended starting point.

## Getting started

1. Download **UDP-RDP.apk** using the Stable button above and install it on both devices.
2. Choose Send on your phone and Receive on your TV or other receiving device.
3. Select the connection method in the sender settings.

**Wi-Fi:** connect both devices to the same network or use your phone's hotspot. Wait for the receiver to appear, start streaming and grant screen capture permission.

**ADB USB:** enable USB debugging on your phone, connect the devices with a data-capable USB cable, grant USB access on the receiver and approve the debugging request on your phone. Start streaming.

You can change the app's role in Settings after stopping the stream.

## Requirements and recommendations

- Android 10 or later on both devices.
- A 5 GHz Wi-Fi network without client isolation is recommended.
- USB requires USB Host support on the receiver; compatibility depends on firmware. Disable USB debugging after use if it is no longer needed.
- If you experience stuttering, disable Miracast on the TV and exempt UDP-RDP from battery restrictions. A 60 Hz phone display is recommended for 60 FPS streaming.
- Use only a trusted local network: streaming is not encrypted. Protected apps may block screen or audio capture.

Smoothness, quality and latency depend on your devices, game and connection. The latency estimate excludes TV panel processing.

## Stable or Beta?

**Stable** — recommended for everyday use.

**Beta** — new features and experimental improvements; bugs and instability are possible. In builds supporting update channels, the Beta build switch is available in About. Turning it off does not automatically downgrade to a previous stable version.

Download APKs only from the official GitHub repository. If migrating from the old separate UDP-RDP Receiver, install the unified app on your TV and do not run the old receiver at the same time. An incompatible signing certificate may require reinstalling the app and losing local settings.

## Feedback

If you experience streaming problems, attach the TXT report from your phone's Download folder to your [issue](https://github.com/josywtf-gif/UDP-RDP/issues).
