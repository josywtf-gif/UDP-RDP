# UDP-RDP

[Русский](#русский) · [English](#english) · [Скачать / Download APK](https://github.com/josywtf-gif/UDP-RTP/releases/latest)

**Android 8–9 (ниже Android 10 / below Android 10): [Receiver Legacy — последняя версия / latest APK](https://github.com/josywtf-gif/UDP-RTP/releases/latest/download/UDP-RDP-receiver-legacy.apk).** Android 7 и ниже / Android 7 and earlier: not supported.

## Русский

**UDP-RDP** — локальная трансляция экрана и игрового звука с Android-смартфона на Android TV, ТВ-приставку или другое Android-устройство. Основной сценарий — игры на большом экране с минимальной задержкой. Интернет для самой трансляции не требуется.

### Возможности

- **Wi-Fi:** общая локальная сеть или точка доступа смартфона. Автоматический поиск приёмников, нативный RTP/UDP с Reed–Solomon FEC, адаптивная защита от потерь и равномерная отправка пакетов.
- **ADB USB:** проводная передача видео и звука через USB без Wi-Fi; нативный TCP, без FEC. Совместимость зависит от USB Host и прошивки приёмника.
- **Видео:** аппаратные H.264 (AVC) и H.265 (HEVC), 720p, 1080p, 1440p или родное разрешение, 30/60 FPS, целевой битрейт 2–50 Мбит/с, CBR/VBR. Согласование поддерживаемых параметров, сохранение пропорций и обработка поворота экрана.
- **Низкая задержка:** асинхронный кодер с автоматическим возвратом к синхронному режиму при отказе, приоритет реального времени, отключение B-кадров, настраиваемый интервал IDR, ограниченные очереди и восстановление видеопотока.
- **Вывод на ТВ:** аппаратное декодирование, SurfaceView/TextureView, режим низкой задержки, адаптивное выравнивание кадров и управление через пульт (D-pad).
- **Звук:** захват внутреннего аудио, стерео Opus 48 кГц / 160 кбит/с с пакетами 5 мс, резервный PCM16, адаптивное воспроизведение. Передачу звука можно включать и выключать во время трансляции.
- **Подгонка разрешения:** изменение разрешения и DPI смартфона под экран ТВ с восстановлением исходных параметров после штатной остановки. Требуются Android 15+ и Shizuku.
- **Диагностика:** оверлей с разрешением, битрейтом, FPS и оценкой задержки; подробный TXT-отчёт в папке Download смартфона после завершения сеанса.
- **Обновления:** встроенная проверка новых версий в GitHub Releases.

### Пресеты качества

| Пресет | Разрешение | FPS | Битрейт |
| --- | --- | ---: | ---: |
| Скорость | 720p | 60 | 6 Мбит/с |
| Баланс | 1080p | 60 | 10 Мбит/с |
| Качество | Родное / до 1440p при подгонке | 30 | 14 Мбит/с |
| Свои параметры | На выбор | 30/60 | 2–50 Мбит/с |

Разрешение зависит от пропорций исходного экрана и возможностей аппаратных кодеков. Родное разрешение не масштабируется вверх. Программа не снижает целевой битрейт и разрешение динамически для компенсации сетевых потерь.

### Дополнительные настройки

В разделе «Свои параметры» доступны выбор кодека и качества, интервал IDR, настройки низкой задержки, кодера, декодера, вывода, тестовый TCP по Wi-Fi и экспериментальный приоритет AF41.

Раздел «Экспериментально»:

- Encoder FPS CAP и Operating Rate (ручная настройка для 60 FPS).
- Vendor Low Latency.
- Скорость отправки обычных и крупных P-кадров по RTP (12–120 Мбит/с или авто; только Wi-Fi, с защитой при перегрузке сети).
- Лимит ожидания Frame Pacer и синхронизация VSync.
- Минимальная цель адаптивного аудиобуфера.

Экспериментальные параметры зависят от аппаратной поддержки. Стандартные пресеты используют автоматические значения этих параметров.

### Установка и подключение

1. На смартфон (Android 10+) установите [UDP-RDP Sender](https://github.com/josywtf-gif/UDP-RTP/releases/latest/download/UDP-RDP-sender.apk).
2. На ТВ или приставку установите подходящий ресивер: [Receiver для Android 10+](https://github.com/josywtf-gif/UDP-RTP/releases/latest/download/UDP-RDP-receiver.apk) или [Receiver Legacy для Android 8–9 (ниже Android 10)](https://github.com/josywtf-gif/UDP-RTP/releases/latest/download/UDP-RDP-receiver-legacy.apk). Android 7 и ниже не поддерживается.
3. Откройте приёмник и отправитель. Все ссылки ведут на APK последнего релиза; Legacy выпускается и обновляется одновременно с обычными APK.

**Wi-Fi:** подключите устройства к одной сети или подключите ТВ к точке доступа смартфона. Выберите Wi-Fi в настройках отправителя, дождитесь обнаружения приёмника, нажмите «Старт» и разрешите захват экрана.

**ADB USB:** включите отладку по USB на смартфоне, соедините устройства кабелем с передачей данных, разрешите USB-доступ на ТВ и подтвердите RSA-авторизацию на смартфоне. Выберите ADB USB в настройках отправителя и запустите трансляцию.

### Требования и рекомендации

- Sender: Android 10+. Receiver: Android 10+ (обычный APK), Android 8–9 (отдельный `UDP-RDP-receiver-legacy.apk` из тех же исходников). Требуются аппаратные кодеки, поддерживающие выбранный режим. Совместимость старых прошивок зависит от устройства и требует практической проверки. Shizuku не требуется для обычной трансляции без подгонки разрешения.
- Для USB необходим доступный USB Host на приёмнике и доверенная ADB-авторизация. После использования отладку можно отключить.
- Для 60 FPS рекомендуется заранее установить 60 Гц на смартфоне. На ТВ при необходимости отключите Miracast / беспроводной дисплей, а на обоих устройствах — ограничения энергосбережения для приложения.
- Используйте доверенную локальную сеть без изоляции клиентов: протокол не шифруется и не аутентифицируется. Защищённое видео и аудио могут быть недоступны для захвата.
- Фактические FPS, плавность и задержка зависят от устройств, игры и соединения. Оверлей оценивает задержку до Surface, без обработки и отображения изображения панелью ТВ.

---

## English

**UDP-RDP** streams an Android phone's screen and internal game audio locally to an Android TV, TV box or another Android device. It is designed primarily for low-latency gaming on a larger screen. Internet access is not required for streaming itself.

### Features

- **Wi-Fi:** shared local network or phone hotspot. Automatic receiver discovery, native RTP/UDP with Reed–Solomon FEC, adaptive loss protection and packet pacing.
- **ADB USB:** wired video and audio streaming without Wi-Fi; native TCP without FEC. Compatibility depends on the receiver's USB Host support and firmware.
- **Video:** hardware H.264 (AVC) and H.265 (HEVC), 720p, 1080p, 1440p or native resolution, 30/60 FPS, 2–50 Mbps target bitrate, CBR/VBR. Hardware-compatible mode negotiation, aspect ratio preservation and screen rotation handling.
- **Low latency:** asynchronous encoding with synchronous fallback on failure, real-time priority, B-frame disabling, configurable IDR interval, bounded queues and video stream recovery.
- **TV playback:** hardware decoding, SurfaceView/TextureView, low-latency mode, adaptive frame pacing and remote control (D-pad) navigation.
- **Audio:** internal audio capture, stereo Opus at 48 kHz / 160 kbps with 5 ms packets, PCM16 fallback and adaptive playback. Audio streaming can be toggled during a session.
- **Display fitting:** adjusts phone resolution and DPI to fit the TV, restoring the original settings after a normal stop. Requires Android 15+ and Shizuku.
- **Diagnostics:** overlay with resolution, bitrate, FPS and estimated latency; detailed TXT session reports saved to the phone's Download folder when streaming ends.
- **Updates:** built-in update checks through GitHub Releases.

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

Experimental settings:

- Encoder FPS CAP and Operating Rate (manual tuning for 60 FPS).
- Vendor Low Latency.
- Normal and large P-frame RTP pacing targets (12–120 Mbps or Auto; Wi-Fi only, with congestion safeguards).
- Frame Pacer wait limit and VSync alignment.
- Minimum adaptive audio buffer target.

Experimental settings depend on hardware support. Standard presets use automatic values for these controls.

### Installation and connection

1. On the phone (Android 10+), install [UDP-RDP Sender](https://github.com/josywtf-gif/UDP-RTP/releases/latest/download/UDP-RDP-sender.apk).
2. On the TV or TV box, install [Receiver for Android 10+](https://github.com/josywtf-gif/UDP-RTP/releases/latest/download/UDP-RDP-receiver.apk) or [Receiver Legacy for Android 8–9 (below Android 10)](https://github.com/josywtf-gif/UDP-RTP/releases/latest/download/UDP-RDP-receiver-legacy.apk). Android 7 and earlier are not supported.
3. Open both applications. These permanent links point to the latest release; Legacy is released and updated alongside both standard APKs.

**Wi-Fi:** connect both devices to the same network or connect the TV to the phone's hotspot. Select Wi-Fi in the sender settings, wait for the receiver to appear, start streaming and grant screen capture permission.

**ADB USB:** enable USB debugging on the phone, connect the devices using a data-capable USB cable, grant USB access on the TV and approve RSA authorization on the phone. Select ADB USB in the sender settings and start streaming.

### Requirements and recommendations

- Sender: Android 10+. Receiver: Android 10+ (standard APK), Android 8–9 (separate `UDP-RDP-receiver-legacy.apk` built from the same sources). Hardware codecs must support the selected mode. Older firmware compatibility requires device testing. Shizuku is not required for ordinary streaming without display fitting.
- USB requires accessible USB Host support on the receiver and trusted ADB authorization. USB debugging can be disabled afterwards.
- For 60 FPS, set the phone display to 60 Hz before streaming. If necessary, disable Miracast / wireless display on the TV and exempt the app from battery restrictions on both devices.
- Use a trusted local network without client isolation: the protocol is unencrypted and unauthenticated. Protected video and audio may not be capturable.
- Actual FPS, smoothness and latency depend on the devices, game and connection. The overlay estimates latency up to Surface submission, excluding TV panel processing and display.

---

## Сборка / Build

JDK 17 · Android SDK 35 · Gradle 8.11.1 · NDK 27.2.12479018 · CMake 3.22.1

```sh
gradle :common:testReleaseUnitTest :sender:assembleRelease :receiver:assembleRelease
```

- `sender` — Android screen and audio capture / отправитель.
- `receiver` — Android/TV playback / приёмник.
- `common` — native transport, FEC and shared logic / транспорт и общая логика.

Начиная с перехода после v1.0.229 обычные APK (Sender и Receiver) подписываются постоянным закрытым Release-ключом из GitHub Actions Secrets. Локальная Gradle-сборка создаёт неподписанные APK; CI подписывает их через `signing/sign-apks.sh` и проверяет отпечаток сертификата. Публичная цепочка сертификатов сохраняет совместимость обновления со старыми версиями, где это поддерживается Android; при отказе установки потребуется переустановка с потерей локальных настроек. Старые APK подписаны опубликованным ключом и не подтверждают подлинность. Устанавливайте APK только из официальных релизов.

After v1.0.229, standard Sender and Receiver APKs use a permanent private release key stored in GitHub Actions Secrets. Local Gradle builds produce unsigned APKs; CI signs them using `signing/sign-apks.sh` and verifies the certificate fingerprint. A public certificate lineage supports upgrades from older versions where Android permits; if an upgrade fails, reinstalling will reset local settings. Older APKs were signed with a public key and do not establish authenticity. Install only from official releases.

The Android 8–9 receiver has a separate package ID (`com.udprdp.receiver.legacy`) and a permanent **public debug key** in `signing/legacy-debug.jks` (v2/v3). It is released with the same version as both regular APKs and checks for its own legacy asset. The public key allows third parties to sign updates: install only official GitHub assets. Use the standard receiver on Android 10+; do not run both receivers at once. / Ресивер Android 8–9 имеет отдельный пакет `com.udprdp.receiver.legacy`, постоянный открытый debug-ключ v2/v3, общую версию релиза и обновление своего APK. Открытая подпись не подтверждает подлинность: скачивайте только официальные релизы. На Android 10+ используйте обычный ресивер; не запускайте два ресивера одновременно.

Release certificate SHA-256: `40c7e484d880478940eb5e47c75ba4e022b43a7a1d444172d0c6423f5d4d27f1`.

[Changelog](changelog.md) · [Roadmap](roadmap.md) · [Development rules](rule.md)
