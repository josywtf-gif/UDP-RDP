# UDP-RDP
Screen and internal game audio from Android to Android TV over local Wi-Fi.

## Installation
Download both APKs from [Releases](https://github.com/josywtf-gif/UDP-RTP/releases).
Install UDP-RDP-sender.apk on the phone and UDP-RDP-receiver.apk on the television.
Open the receiver first, then choose its IP on the sender and grant screen capture permission.
Use a trusted LAN with client isolation disabled. Manual IP does not bypass true client isolation.

## Modules
- sender: MediaProjection foreground service, hardware AVC/HEVC, PCM capture, adjustable resolution, FPS, bitrate, keyframe interval.
- receiver: hardware decoder, fit-center SurfaceView/TextureView, D-pad settings and exit dialog, AudioTrack.
- common: UDP framing, discovery (broadcast + DNS-SD), control messages, GitHub updater.

## Protocol
50000 discovery / 50001 video / 50002 audio / 50003 control.
Video datagrams max 1350 bytes: big endian magic (4), frameId (4), index (2), count (2), flags (1), reserved (1), payload length (2). Incomplete frames are dropped; decoder waits for keyframes after loss.
Audio header: magic (4), sequence (4), monotonic timestamp nanoseconds (8), PCM stereo 48 kHz 16-bit. No retransmission.
Control JSON includes magic, session, generation and stream settings. Heartbeat acknowledgements and stop command.
Protocol is unencrypted and unauthenticated; only use trusted Wi-Fi. Android may prohibit capture of protected video or audio. Actual frame rate and latency depend on codec/display/network hardware.

## Build
JDK 17, Android SDK 35, Gradle 8.11.1:
```sh
gradle :common:testReleaseUnitTest :sender:assembleRelease :receiver:assembleRelease
```
CI builds and publishes both signed APKs on main. The development signing key is committed intentionally for upgrade continuity, not for authenticity. Anyone with the public key file can sign a compatible APK; install only trusted releases. Never regenerate or replace it for this application ID.

## Validation
Protocol unit tests run in CI. On-device POCO / TCL compatibility, audio policies, high FPS, rotation and measured glass-to-glass latency require hardware testing.


### Video transport v2
Update both apps together. The 16-byte header now uses its reserved byte as a protocol version. Video uses XOR FEC (one repair shard per four IDR data shards or eight delta shards), a bounded 6 ms reordering window, atomic codec-config/IDR units and burst pacing. No ARQ. Receiver logs `fecRepaired`, `networkLoss`, `overload`, `renderDrops`, `receiveToRenderMs` every five seconds. Unrecoverable network gaps trigger IDR and adaptive bitrate reduction; the selected bitrate remains the upper limit. FEC is not Reed–Solomon: it cannot recover two losses in the same group.
