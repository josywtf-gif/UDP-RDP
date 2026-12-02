# ADB USB — experimental transport

The television is the USB host and the phone exposes the ADB USB interface.
Enable USB debugging on the phone, use a data-capable USB cable, open both
applications, grant the TV application access to the USB device if prompted,
then accept the phone's standard RSA authorization dialog. The TV stores its
own RSA key in private no-backup storage. No root, shell commands, input
injection, APK installation, AOA or Wi-Fi routing changes are used.

Settings > Способ подключения selects WI-FI, WI-FI Direct or ADB USB.
The receiver scans for ADB independently of the phone's selected mode.
An attached USB cable does not select USB automatically. USB discovery uses an
application beacon over an ADB TCP stream (not a third UDP broadcast).
Only one streaming session may run. Discovery is suspended for all modes during
playback and resumes after disconnect; the authorized USB link can remain open.

USB reuses the native TCP frame path, existing control negotiation and Opus
audio. Only loopback TCP services 50004-50006 are exposed on the phone;
the relay hands off to the existing ports on both devices. UDP modes and the
native RTP/FEC path retain their existing formats. USB disables audio FEC and
Wi-Fi locks/metrics. ADB has reliable flow control and may add latency;
performance and 60 FPS are not guaranteed without hardware testing.

## Validation checklist

1. Build signed sender and receiver APKs; run common unit tests.
2. On TCL 65P6K and POCO F8 Pro, connect a data cable and confirm the USB
   permission and ADB RSA prompt. Ensure the TV can enumerate ADB class
   FF/42/01 and claim both bulk endpoints.
3. With the cable attached, select each of the three connection methods.
   Verify discovery and one-tap start, no duplicate device rows, no forced USB.
4. Disable Wi-Fi on both devices; select ADB USB and test 720p60 and 1080p60
   with Opus, then test rotation, display fit, back/stop and replug.
5. Check packet pacing, actual bitrate, audio/video latency, frame cadence,
   and CPU load. Compare with the baseline Wi-Fi and Wi-Fi Direct modes.
6. Deny authorization, revoke the phone RSA key, unplug during startup and
   playback, and verify that the other modes continue to work.

USB host feature support and USB interface access are OEM dependent.
A first connection can require two operating-system dialogs; app code cannot
enable USB debugging or bypass authorization. Do not publish this experimental
transport as a verified release until the hardware checks pass.
