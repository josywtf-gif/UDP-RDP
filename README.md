# UDP-RDP

[Русский](#русский) · [English](#english) · [Скачать / Download APK](https://github.com/josywtf-gif/UDP-RDP/releases/latest)

## Русский

**UDP-RDP** — единое приложение для локальной трансляции экрана и игрового звука между Android-устройствами по Wi-Fi или ADB USB. Подходит для смартфонов, планшетов, Android TV и ТВ-приставок. Основной сценарий — игры на большом экране с минимальной задержкой. Интернет для самой трансляции не требуется.

**Приоритетная платформа — Qualcomm Snapdragon.** Разработка, оптимизация и тестирование UDP-RDP в первую очередь ориентированы на аппаратные возможности Qualcomm для плавной игровой трансляции с минимальной задержкой. Устройства на MediaTek, Exynos, Tensor и других платформах также поддерживаются в пределах возможностей их аппаратных кодеков; доступность отдельных оптимизаций может отличаться.

### Два режима в одном приложении

- **Отправка** — захват экрана и звука, поиск принимающего устройства, выбор качества и запуск трансляции.
- **Приём** — ожидание подключения, воспроизведение видео и звука, управление с пульта или сенсорного экрана.

При первом запуске выберите режим. Приложение запомнит его и откроет соответствующий интерфейс при следующем запуске. Для смены роли откройте «Настройки» → «Сменить режим» после завершения трансляции. Настройки сохраняются отдельно от выбранной роли. Устанавливать отдельные Sender и Receiver больше не нужно.

| Приложение | APK | Имя пакета | Система |
| --- | --- | --- | --- |
| UDP-RDP | `UDP-RDP.apk` | `com.udprdp.sender` | Android 10+ (API 29) |

### Возможности

- **Wi-Fi:** общая локальная сеть или точка доступа смартфона. Автоматический поиск приёмников, нативный RTP/UDP с Reed–Solomon FEC, адаптивная защита от потерь и равномерная отправка пакетов.
- **ADB USB:** проводная передача видео и звука через USB без Wi-Fi; нативный TCP, без FEC. Совместимость зависит от USB Host и прошивки приёмника.
- **Видео:** аппаратные H.264 (AVC) и H.265 (HEVC), 720p, 1080p, 1440p или родное разрешение, 30/60 FPS, целевой битрейт 2–50 Мбит/с, CBR/VBR. Согласование поддерживаемых параметров, сохранение пропорций и обработка поворота экрана.
- **Низкая задержка:** асинхронный кодер с автоматическим возвратом к синхронному режиму при отказе, приоритет реального времени, отключение B-кадров, настраиваемый интервал IDR, ограниченные очереди и восстановление видеопотока.
- **Вывод на ТВ:** аппаратное декодирование, SurfaceView/TextureView, режим низкой задержки, адаптивное выравнивание кадров и управление через пульт (D-pad).
- **Звук:** захват внутреннего аудио, стерео Opus 48 кГц / 160 кбит/с с пакетами 5 мс, резервный PCM16, адаптивное воспроизведение. Передачу звука можно включать и выключать во время трансляции.
- **Подгонка разрешения:** изменение разрешения и DPI смартфона под экран ТВ с восстановлением исходных параметров после штатной остановки. Требуются Android 15+ и Shizuku.
- **Диагностика:** оверлей с разрешением, битрейтом, FPS и оценкой задержки; подробный TXT-отчёт в папке Download смартфона после завершения сеанса.
- **Обновления:** стабильные версии — [Releases/latest](https://github.com/josywtf-gif/UDP-RDP/releases/latest); экспериментальные — [предрелизы](https://github.com/josywtf-gif/UDP-RDP/releases), ветка `beta`. Ветка `releases` обновляется только после явного одобрения. Стабильный номер повышается на один независимо от числа бета-сборок. В «О программе» включите «Бета сборка» для экспериментальных обновлений (первый APK беты установите вручную). Оранжевая метка beta показывает установленную сборку; выключение тумблера не понижает версию Android, следующая стабильная версия установится поверх беты.

### Пресеты качества

| Пресет | Разрешение | FPS | Битрейт |
| --- | --- | ---: | ---: |
| Скорость | 720p | 60 | Wi-Fi 5–7 / USB 6 Мбит/с |
| Баланс | 1080p | 60 | Wi-Fi 8–10 / USB 10 Мбит/с |
| Качество | Родное / до 1440p при подгонке | 30 | Wi-Fi 12–14 / USB 12 Мбит/с |
| Свои параметры | На выбор | 30/60 | 2–50 Мбит/с |

Целевой битрейт новых и сброшенных профилей (Мбит/с): 720p — 4/6, 1080p — 7/10, 1440p и родное — 12/18 для 30/60 FPS соответственно. Сохранённые ручные значения не меняются.

Разрешение зависит от пропорций исходного экрана и возможностей аппаратных кодеков. Родное разрешение не масштабируется вверх. В Wi-Fi RTP выбранный целевой битрейт — верхняя граница, нижняя на 2 Мбит/с меньше (не ниже 2 Мбит/с и минимума кодера). При устойчивой перегрузке цель плавно снижается, при стабильной связи восстанавливается. Возможности кодера могут сузить диапазон. USB/TCP сохраняют фиксированный битрейт. Разрешение и FPS не меняются динамически.

### Дополнительные настройки

В разделе «Свои параметры» доступны выбор кодека и качества, интервал IDR, настройки низкой задержки, кодера, декодера, вывода, тестовый TCP по Wi-Fi и экспериментальный приоритет AF41.

В разделе «Свои параметры → Экспериментально» доступен Wi-Fi High Performance (по умолчанию выключен; в стандартных пресетах не применяется). Он запрашивается только при подключении по Wi-Fi к приёмнику с Android до 14; если запрос отклонён с ошибкой или Android 14+, используется штатный Low Latency. Запрос системного режима не гарантирует его аппаратную активацию.

Раздел «Экспериментально»:

- Encoder FPS CAP и Operating Rate (ручная настройка для 60 FPS).
- Vendor Low Latency.
- Скорость отправки обычных и крупных P-кадров по RTP (12–120 Мбит/с или авто; только Wi-Fi, с защитой при перегрузке сети).
- Лимит ожидания Frame Pacer и синхронизация VSync.
- Минимальная цель адаптивного аудиобуфера.

Экспериментальные параметры зависят от аппаратной поддержки. Стандартные пресеты используют автоматические значения этих параметров.

### Установка и подключение

1. Скачайте единый **UDP-RDP.apk** из [Releases](https://github.com/josywtf-gif/UDP-RDP/releases/latest).
2. Установите один и тот же APK на оба устройства. На источнике выберите «Отправка», на принимающем устройстве — «Приём».
3. Откройте приложение в выбранных режимах и используйте один из способов подключения ниже.

Переход со старых версий: скачайте новый APK вручную один раз. Он обновляет прежний пакет отправителя при совместимой подписи. Старый UDP-RDP Receiver имеет другой идентификатор пакета: установите новый APK на ТВ отдельно и не запускайте старый приёмник одновременно. После проверки его можно удалить вручную.

**Wi-Fi:** подключите устройства к одной сети или подключите ТВ к точке доступа смартфона. Выберите Wi-Fi в настройках отправителя, дождитесь обнаружения приёмника, нажмите «Старт» и разрешите захват экрана.

**ADB USB:** включите отладку по USB на смартфоне, соедините устройства кабелем с передачей данных, разрешите USB-доступ на ТВ и подтвердите RSA-авторизацию на смартфоне. Выберите ADB USB в настройках отправителя и запустите трансляцию.

### Требования и рекомендации

- Аппаратная проверка объединённого приложения продолжается.
- Android 10+ на обоих устройствах; аппаратные кодеки, поддерживающие выбранный режим. Shizuku не требуется для обычной трансляции без подгонки разрешения.
- Для USB необходим доступный USB Host на приёмнике и доверенная ADB-авторизация. После использования отладку можно отключить.
- Для 60 FPS рекомендуется заранее установить 60 Гц на смартфоне. На ТВ при необходимости отключите Miracast / беспроводной дисплей, а на обоих устройствах — ограничения энергосбережения для приложения.
- Используйте доверенную локальную сеть без изоляции клиентов: протокол не шифруется и не аутентифицируется. Защищённое видео и аудио могут быть недоступны для захвата.
- Фактические FPS, плавность и задержка зависят от устройств, игры и соединения. Оверлей оценивает задержку до Surface, без обработки и отображения изображения панелью ТВ.

---

## English

**UDP-RDP** is a single application for local screen and game audio streaming between Android devices over Wi-Fi or ADB USB. It supports phones, tablets, Android TV and TV boxes, and is designed primarily for low-latency gaming on a larger screen. Internet access is not required for streaming itself.

**Qualcomm Snapdragon is the primary target platform.** UDP-RDP development, optimization and testing prioritize Qualcomm hardware capabilities for smooth, low-latency game streaming. MediaTek, Exynos, Tensor and other platforms remain supported within their hardware codec capabilities; availability of individual optimizations may vary.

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
- **Updates:** stable builds — [Releases/latest](https://github.com/josywtf-gif/UDP-RDP/releases/latest); experimental builds — [prereleases](https://github.com/josywtf-gif/UDP-RDP/releases), branch `beta`. The `releases` branch is promoted only after explicit approval. Stable patch numbers advance independently of beta builds. Enable the beta switch in About for experimental updates (install the first beta APK manually). The orange beta label identifies the installed build; disabling beta updates does not downgrade Android, and the next newer stable build upgrades the beta.

### Quality presets

| Preset | Resolution | FPS | Bitrate |
| --- | --- | ---: | ---: |
| Speed | 720p | 60 | Wi-Fi 5–7 / USB 6 Mbps |
| Balance | 1080p | 60 | Wi-Fi 8–10 / USB 10 Mbps |
| Quality | Native / up to 1440p with display fitting | 30 | Wi-Fi 12–14 / USB 12 Mbps |
| Custom | Selectable | 30/60 | 2–50 Mbps |

Default target bitrates for new and reset profiles (Mbps): 720p — 4/6, 1080p — 7/10, 1440p and native — 12/18 for 30/60 FPS respectively. Saved manual values are preserved.

Resolution depends on the source aspect ratio and hardware codec capabilities. Native resolution is never upscaled. For Wi-Fi RTP the selected target is the ceiling, with a floor 2 Mbps below it (not below 2 Mbps or the encoder minimum). Sustained pressure reduces the target gradually; stable feedback restores it. Codec limits may narrow the range. USB/TCP retain a fixed target. Resolution and FPS are not dynamically changed.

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

1. Download the single **UDP-RDP.apk** from [Releases](https://github.com/josywtf-gif/UDP-RDP/releases/latest).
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

## Сборка / Build

JDK 17 · Android SDK 35 · Gradle 8.11.1 · NDK 27.2.12479018 · CMake 3.22.1

```sh
gradle :common:testReleaseUnitTest :sender:assembleRelease
```

- `sender` — единое приложение, выбор режима, захват экрана и звука / unified application and capture.
- `receiver` — библиотека воспроизведения Android/TV внутри единого APK / playback library in the unified APK.
- `common` — native transport, FEC and shared logic / транспорт и общая логика.

Начиная с перехода после v1.0.229 официальные APK подписываются постоянным закрытым Release-ключом из GitHub Actions Secrets. Локальная Gradle-сборка создаёт неподписанные APK; CI подписывает их через `signing/sign-apks.sh` и проверяет отпечаток сертификата. Публичная цепочка сертификатов сохраняет совместимость обновления со старыми версиями, где это поддерживается Android; при отказе установки потребуется переустановка с потерей локальных настроек. Старые APK подписаны опубликованным ключом и не подтверждают подлинность. Устанавливайте APK только из официальных релизов.

After v1.0.229, official APKs use a permanent private release key stored in GitHub Actions Secrets. Local Gradle builds produce unsigned APKs; CI signs them using `signing/sign-apks.sh` and verifies the certificate fingerprint. A public certificate lineage supports upgrades from older versions where Android permits; if an upgrade fails, reinstalling will reset local settings. Older APKs were signed with a public key and do not establish authenticity. Install only from official releases.

Release certificate SHA-256: `40c7e484d880478940eb5e47c75ba4e022b43a7a1d444172d0c6423f5d4d27f1`.

[Changelog](changelog.md) · [Roadmap](roadmap.md) · [Development rules](rule.md)
