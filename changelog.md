# UDP-RDP — журнал изменений и проверок

Ведётся с 03.12.2026. Правила: [rule.md](rule.md). План: [roadmap.md](roadmap.md).

Журнал дополняется после каждого логического изменения и каждой последующей проверки/отката. Не переписывать предыдущие результаты. Указывать точный SHA изменения после его получения, SHA базовой версии и ссылку на проверку. Если запись создаётся в одном коммите с изменением, использовать уникальный ID в сообщении коммита, а SHA записать последующей проверкой. Не выдавать предположения за результаты.

## Формат записи (копировать для нового события)

- Дата / ID шага / ID события:
- Тип: изменение / проверка / исправление / откат / документация.
- Статус: IN_PROGRESS / WAITING_FOR_TEST / PASS / FAIL / BLOCKED / ROLLED_BACK.
- Исходный HEAD (SHA) и известная проверенная база (если есть):
- Коммит изменения (SHA или уникальный ID в сообщении коммита до его получения):
- Файлы и конкретные механизмы:
- Причина / ожидаемый эффект:
- Что намеренно не изменено:
- Сборка и CI (SHA, результат, ссылка):
- Автоматические тесты (команды, результат):
- Физические тесты (устройства, настройки, сценарии, имена логов):
- Метрики до → после и регрессии:
- Ограничения / что ещё не проверено:
- Откат: какой коммит revert, зависимости, результат проверки после отката:
- Следующий шаг или причина блокировки:

## 2026-12-03 — DOC-001 — создание правил, плана и журнала

- Тип: документация.
- Исходный HEAD: [bafb3e2d28dcfcb0a2ad16e72909878b2883b5a5](https://github.com/josywtf-gif/UDP-RTP/commit/bafb3e2d28dcfcb0a2ad16e72909878b2883b5a5).
- Сообщение исходного коммита: Remove inactive bitrate and frame pacing branches without changing active pipeline. Это точка отсчёта истории, а не подтверждённая стабильная версия: её физическая приёмка здесь не выполнялась.
- Коммит документации: уникальный ID DOC-001 в сообщении коммита.
- Файлы: rule.md, roadmap.md, changelog.md.
- Изменение: зафиксированы обязательный порядок чтения документов, два последовательных плана (Wi-Fi → ADB USB), шлюз приёмки одного шага, журнал проверок и точечный откат.
- Не изменены: исходный код приложения, зависимости, параметры сборки, UI, транспорт и настройки.
- Статус: проверка документации фиксируется отдельно после публикации. APK, автоматические тесты приложения и физические замеры для этого документационного изменения не требуются; новая стабильность приложения не заявляется.
- Откат: точечный revert коммита DOC-001, если потребуется и после проверки зависимых записей. Не откатывать историю приложения.
- Далее: W01 — анализ актуальной реализации Wi-Fi и базовых логов, прежде чем менять код. ADB USB не изменять.


## 2026-12-03 — DOC-001-V — проверка публикации документации

- Тип: проверка документации.
- Статус: PASS (только документация; не приёмка приложения).
- Проверенный коммит: [5dfb01cab95605f747d12aed6edc79a8385c5c2a](https://github.com/josywtf-gif/UDP-RTP/commit/5dfb01cab95605f747d12aed6edc79a8385c5c2a).
- Результат: HEAD main после публикации совпал с указанным SHA; сравнение деревьев подтвердило ровно три новых Markdown-файла, отсутствие удалений и изменений существующих путей; все три файла повторно прочитаны из GitHub, относительные ссылки ведут к существующим документам.
- Сборка APK, автоматические тесты приложения и физические замеры не выполнялись: исходники, зависимости и конфигурация сборки не изменялись. Результат автоматического CI не заявляется.
- Статус W01–W09/U01–U08 не меняется. Следующий шаг — W01.
- Эта запись опубликована отдельным коммитом DOC-001-V; он меняет только changelog.md.
- При необходимости отката всей документации сначала проверить зависимые записи и согласовать revert DOC-001-V и DOC-001; историю не переписывать.

## 2026-12-03 — DOC-002 — уточнение плана и фиксация кандидата W00

- Тип: документация.
- Статус: W00 WAITING_FOR_TEST; проверка документации отдельно.
- Исходный HEAD: [f5f3eb73573cb16d729cdf20f4aa2e06e52f8149](https://github.com/josywtf-gif/UDP-RTP/commit/f5f3eb73573cb16d729cdf20f4aa2e06e52f8149); релиз [v1.0.164](https://github.com/josywtf-gif/UDP-RTP/releases/tag/v1.0.164) содержит sender/receiver APK, target_commitish совпадает с SHA.
- CI: [Build and release](https://github.com/josywtf-gif/UDP-RTP/actions/runs/47107808028) completed/success для исходного SHA; индивидуальные результаты тестовых шагов не подтверждены здесь.
- Коммит документации: DOC-002 в сообщении коммита.
- Файлы: rule.md, roadmap.md, changelog.md. Добавлены W00, W01.1, W03.1, W05.1/W05.2, ограничения NACK и условная параллельная разработка W06/W07 с последовательной приёмкой, A/V sync в W08. Проверено, что текущий Wire.VERSION уже равен 6; несовместимый переход только после разрешения.
- Не изменены: исходники, протокол, кодеки, сборка, зависимости, настройки, UI, USB. APK и автотесты заново не запускались: документационная правка.
- Физические тесты и метрики: отсутствуют подтверждённые логи/видеозамеры текущей пары APK, capability смартфона и ТВ не проверены. W00 не PASS. Предложенные 100 мс / 5% — параметры эксперимента, не измеренные или принятые пределы.
- Откат: точечный revert DOC-002 с учётом зависимых записей и правил согласования.
- Далее: установить/проверить оба APK v1.0.164, собрать W00; только затем W01.

## 2026-12-03 — DOC-002-V — проверка публикации документации

- Тип: проверка документации; PASS только документации.
- Проверенный коммит: [c5b9bcceafb4e85179ed3a90494fbd164d125936](https://github.com/josywtf-gif/UDP-RTP/commit/c5b9bcceafb4e85179ed3a90494fbd164d125936). HEAD прочитан из main; сравнение с f5f3eb73573cb16d729cdf20f4aa2e06e52f8149 показало только три изменённых Markdown-файла. W00 WAITING_FOR_TEST, приёмка приложения не выполнялась.

## 2026-12-03 — DOC-003 — уточнение диагностических и протокольных шлюзов

- Тип: документация. Коммит: DOC-003 в сообщении коммита. Исходный HEAD: c5b9bcceafb4e85179ed3a90494fbd164d125936.
- W01.1: только отдельная диагностика обоих устройств с кодированием при наличии энкодера и проверкой декодирования; классификация результатов в журнале. Обнаружен существующий ReferenceRecovery/intraRefreshSupported в StreamService.kt, использовать его вместо параллельного механизма.
- W04: заранее фиксируем критерии, сравнимые тесты и разброс. W05.1/W05.2: тестировать раздельно, не включать вместе, второй принимается только при дополнительном выигрыше относительно лучшего режима. Минимум три повтора — предложенная методика, не физический результат.
- W03.1: проверены Wire.kt, MainActivity.kt и StreamService.kt — Wire.VERSION=6, ready/capabilities уже проверяют версию и обрабатывают incompatible. Расширять существующий handshake; для несовместимого формата явный отказ и согласованный переход версии. Совместимость с историческими APK не проверялась.
- Файлы: roadmap.md, changelog.md. Исходный код, зависимости, APK, настройки и wire не изменены; сборка/автотесты/физические испытания не выполнялись для этой правки. W00 WAITING_FOR_TEST, последующие шаги TODO. Откат — точечный revert DOC-003 по правилам.

## 2026-12-03 — DOC-003-V — проверка публикации документации

- Тип: проверка документации; PASS только документации. Проверенный коммит: [f8b5dea99fc6ad87b4f3cdd58438502c5d407985](https://github.com/josywtf-gif/UDP-RTP/commit/f8b5dea99fc6ad87b4f3cdd58438502c5d407985). HEAD и содержимое сверены; изменены только roadmap.md и changelog.md, исходники не затронуты.

## 2026-12-03 — DOC-004 — базовая линия без скоростной камеры

- Тип: документация. Исходный HEAD: f8b5dea99fc6ad87b4f3cdd58438502c5d407985; коммит DOC-004 в сообщении коммита.
- Пользователь сообщил об отсутствии возможности физического glass-to-glass замера. По согласованному уточнению W00 остаётся обязательным, камера — нет. Glass-to-glass: NOT_MEASURED; выводы о физической задержке не подтверждены. W04 и W08 используют сопоставимые программные метрики и обязательные практические тесты; физическое сравнение только при наличии сопоставимой базы.
- Файлы: rule.md, roadmap.md, changelog.md. Исходники, зависимости, настройки, протокол и сборка не изменены. APK и автотесты заново не запускались для документационной правки.
- W00 WAITING_FOR_TEST: нужны полные логи, практические проверки текущих APK и проверка применимых тестов CI. Следующие шаги TODO. Откат — точечный revert DOC-004 по правилам.

## 2026-12-03 — DOC-004-V — проверка публикации

- PASS только документации: HEAD cf6f8543f96e1665dcc6ddb3be61d418dbcca26c, сравнение с f8b5dea99fc6ad87b4f3cdd58438502c5d407985 и повторное чтение подтвердили изменения только rule.md, roadmap.md, changelog.md.

## 2026-12-03 — W00-001 — ограниченная базовая линия

- Тип: проверка/документация. Статус W00: PASS только для согласованного ограниченного набора, не приёмка стабильности. Пользователь отказался от остальных исходных логов. W01 разрешён, остальные шаги TODO. Коммит записи: W00-001 в сообщении коммита.
- Исходные версии по заголовкам логов: sender v1.0.162 (релиз SHA bafb3e2d28dcfcb0a2ad16e72909878b2883b5a5), receiver v1.0.167 (релиз SHA cf6f8543f96e1665dcc6ddb3be61d418dbcca26c). [Сравнение тегов](https://github.com/josywtf-gif/UDP-RTP/compare/v1.0.162...v1.0.167) показывает только три Markdown-файла, исходники/конфигурация сборки не изменены; идентичность APK побайтно не проверялась. CI v1.0.167: [run 47135537359](https://github.com/josywtf-gif/UDP-RTP/actions/runs/47135537359) success, включая native FEC/transport, Opus, protocol and both APKs.
- Устройства: Xiaomi 2510DPC44G Android 17, TCL Smart TV Android 12. H.264 c2.qti.avc.encoder hardware=true, OMX.realtek.video.decoder, Opus, CBR target 12 Мбит/с, IDR10s, FIT-OFF, 60 FPS requested. В каждом логе сначала портрет 994x2158, затем landscape 2344x1080. Wi-Fi 5200 МГц. Физический glass-to-glass NOT_MEASURED. IntraRefresh capability заявлена, фактическое включение не тестировалось.
- Исходные логи (у пользователя/в чате; не публикуем полные логи с сетевыми идентификаторами в репозитории): видео Wi-Fi 20-18-12-394 SHA256 d301ca4182599929d96ffb9c27e854f65a7d46fed714e7e74176be7853a4543a; Wi-Fi второй тест 20-23-18-189 SHA256 a125daa05fa0f83a85f57741f9bb11085209fcc2851798bddfd90dedb0799f9d; ADB USB 20-26-05-255 SHA256 e442951a5f45ad472ff94294968428adc71599aaab77de9f01882326ab4e9e9a. Дата всех 2026-12-03, Schema 18. Второй Wi-Fi и USB контент точно не подтверждён пользователем.
- Метод: только поколение 2, арифметическое среднее интервальных FPS, медиана и линейный percentile 95 секундных значений задержки (не покадровый P95); счётчики суммируются по строкам отчёта, максимумы по строкам. Независимые окна sender/receiver могут смещаться.

| Сценарий | Интервалов | RX FPS | Surface FPS | Capture→Surface p50/p95/max мс (оценка) | RTT p50 мс | Потери кадров | FEC repairs | Sender drop | RX queue overflow | Audio underruns |
| --- | ---: | ---: | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Wi-Fi видео | 167 | 31.61 | 31.54 | 54.94 / 60.32 / 65.99 | 7.02 | 4 | 255 | 11 | 0 | 29 |
| Wi-Fi второй | 140 | 58.44 | 58.43 | 52.29 / 59.30 / 79.63 | 6.28 | 1 | 352 | 15 | 0 | 1 |
| ADB USB | 137 | 57.10 | 57.10 | 45.21 / 96.96 / 173.70 | 2.78 | 0 | н/п | 0 | 0 | 0 |

- W01: оба Wi-Fi landscape имеют pending максимум 2, UDP socket drops 0; максимумы сборки 81.89/47.28 мс, недостающие shards при пропусках 69/8, sender queue max 67.79/38.39 мс. Не увеличивать буферы без доказательства. USB source age до 157.48 мс по интервальной метрике при send max 5.16 мс; исследовать общее ядро на соответствующем этапе, не менять USB транспорт. Низкий FPS видео не доказывает фриз без cadence источника.
- Не проверены FIT-ON, 720p, резкое переподключение, субъективная A/V sync, одинаковая версия установленной пары, управляемые потери и физическая задержка. Эти проверки перенесены на соответствующие этапы и W08; отсутствующие данные не считаются PASS. Не требуется повторная отправка исходных логов сейчас. Сохранять правила сравнительной приёмки следующих шагов.
- Изменены только roadmap.md/changelog.md; новых сборок/автотестов для документационной правки не запускали. Далее W01: аудит действующей сборки кадров, дедлайнов и обратной связи, затем решение о необходимости изменения. Откат — точечный revert W00-001 по правилам.

## 2026-12-03 — W01-001 — аудит и корректировка возраста пропуска RTP

- Тип: локальная правка native UDP RX и регрессионные тесты. Статус WAITING_FOR_TEST. Исходный HEAD f0542a59f940a03ef28a6a23127656419f14b872; ограниченная база W00-001. Коммит: W01-001 в сообщении коммита.
- Аудит: transport.cpp, NativeVideo.kt, Playback.kt, transport_test.cpp, release.yml. Native RTP собирает AU и выполняет RS/CRC; Kotlin Assembler используется только legacy. Декодерная очередь имеет другую функцию, её не расширяли. Чистые кадры идут сразу. Существующие границы missing 50 мс, delta 65 мс, key 120 мс до адаптации; после адаптации caps missing 85, delta 85–105, key 140 мс; отдельный queued grace 8 мс. Сохраняются быстрый verified IDR recovery, high-cadence caps и memory pressure.
- По исходным Wi-Fi логам generation 2: потери 4/1, все partialExpired, missingSkipped=0, windowSkipped=0, CRC=0, pending max=2/2; видео: 102 lateSkippedPackets, 3 lateSkippedFrames; второй тест: 0/0. Эти данные не доказывают, что обнаруженный дефект вызвал пользовательские фризы. Не увеличивать сроки/буферы/FEC ради пяти потерь.
- Дефект: после сброса gap при продвижении expected, время нового пропуска выбиралось от ближайшего по ID successor, хотя более дальний ID мог быть принят раньше. Это повторно тратит часть recovery window. В прежнем проходе pending сохраняем ближайший ID для порядка выдачи, но новый gap отсчитываем от самого раннего first всех successor; активный gap не перезапускаем. Не меняем политику пропуска partial, пороги, grace, размеры, потоки, протокол, TX/pacing, codec, UI или USB.
- Тесты: изолированный C++17 стенд с исходным/новым блоком выбора gap, старый вариант exit=1 (неверный timestamp), новый exit=0, проверены сохранение ближайшего ID, существующего gap и wrap. Это не полный transport test. В существующий transport_test.cpp добавлены missingDeadlineUsesOldestSuccessor и gapAgeAcrossIdWrap: drain не истекает, ближайшие целые кадры выдаются по ID, после дедлайна с grace потери считаются точно, wrap сохраняется. Полный native/Kotlin тест и обе APK ожидают CI; локальная загрузка полного исходника через raw GitHub недоступна (DNS).
- Приёмка: CI всех тестов и сборок для W01-001; на одинаковой паре APK повторить Wi-Fi 1080p60 AVC 12 Mbps FIT-OFF видео и динамичный сценарий, сравнить W00-001 по RX/Surface FPS, capture→Surface p50/p95, partialExpired/missingSkipped/windowSkipped, lateSkippedFrames, pending, CRC, IDR, субъективным фризам. Не требовать уменьшения именно partial expiry от исправления whole-ID gap; ожидаемый эффект — отсутствие повторного ожидания уже старого пропуска в контролируемом reorder. Нет регрессий, не увеличивать очереди. USB transport не изменён; контрольный USB smoke-test общего native модуля. Glass-to-glass NOT_MEASURED.
- Откат: точечный revert W01-001 по правилам; W01.1 только после PASS.

## 2026-12-03 — W01-001-V — проверка CI и логов v1.0.169

- Проверенный коммит [ccb40ad61a7bee7c94c1621a575020529bb888eb](https://github.com/josywtf-gif/UDP-RTP/commit/ccb40ad61a7bee7c94c1621a575020529bb888eb), релиз [v1.0.169](https://github.com/josywtf-gif/UDP-RTP/releases/tag/v1.0.169), [CI 47166354349](https://github.com/josywtf-gif/UDP-RTP/actions/runs/47166354349): success; native FEC/transport (включая новые регрессионные тесты), Opus, Kotlin protocol/unit tests, сборка/проверка подписи обеих APK и публикация — success. Сравнение v1.0.162...v1.0.169: только документация, UDP RX-блок nextFrame и native transport tests; TCP-путь не менялся.
- Оба APK по логам v1.0.169. Устройства и параметры W00: 1080p60 AVC CBR 12 Mbps FIT-OFF Opus, landscape 2344x1080. Логи в чате, без публикации raw: Wi-Fi 21-45-10-719 SHA256 3baa9b1effec353a2df08a42418c1776d900f44e5bbcb90ef341d74a3d68ed39; USB 21-51-07-777 SHA256 1182e9ffd3a17e9990f4c388b04d1cb6ef21de1db57b3c7aa1fe666ed461c7d2. Средние интервальных FPS, p50/p95/max секундных оценок capture→Surface (исключая отсутствующие значения, не физический glass-to-glass); суммы счётчиков. Все landscape generations (Wi-Fi 2/4/5, USB 2/3), включая нестабильные интервалы; время и контент сессий различаются, причинный эффект не установлен.

| Сценарий | Интервалов | RX FPS | Surface FPS | Capture→Surface p50/p95/max мс | RTT p50 мс | Потери кадров | FEC repairs | Sender drop | Ошибки отправки | RX queue overflow | Audio underruns |
| --- | ---: | ---: | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Wi-Fi W00 второй | 140 | 58.44 | 58.43 | 52.29 / 59.30 / 79.63 | 6.28 | 1 | 352 | 15 | 1 | 0 | 1 |
| Wi-Fi W01 | 331 | 57.79 | 57.78 | 52.87 / 58.02 / 221.44 | 6.57 | 0 | 918 | 25 | 3 | 0 | 3 |
| USB W00 | 137 | 57.10 | 57.10 | 45.21 / 96.96 / 173.70 | 2.78 | 0 | н/п | 0 | 2 | 0 | 0 |
| USB W01 | 312 | 56.21 | 56.21 | 47.50 / 53.84 / 135.61 | 3.15 | 19 | н/п | 257 | 27 | 0 | 1 |

- Wi-Fi native RX: partialExpired/missingSkipped/windowSkipped/CRC/socketDrops/lateSkippedFrames = 0, pending max=2, assembly max=51.81 ms; в W00 втором тесте 1 partial expiry и 0 whole-ID gap. Измерения не упражняют исправленный whole-ID gap на устройствах. В конце t=331.91–335.91s источник деградирует до 37–39 Surface FPS, capture→Surface до 221.44 ms, source PTS→callback max 211653 us (SourceHealth), четыре severe windows, SourceRecovery attempt=1, после recreation gen5 ещё 29–39 FPS и 161.91–168.15 ms до конца лога. UDP не теряет кадры; это не доказательство конкретной причины накопления в источнике. Sender queue max=85 ms; W02/W05 учитывать отдельно.
- USB smoke-test не пройден: t=6.37/7.37s два интервала 0 Surface FPS, две записи receiver reports stall, source recovery gen2→3, source age P99 до 182.71 ms в начале. После t>=20s: 297 интервалов, 57.45 Surface FPS, p50/p95/max 47.51/53.02/57.55 ms, 10 потерь, 142 sender drops, 14 ошибок отправки, max send 151.59 ms, max RX gap 1056.50 ms. TCP write cap в коде 60/150 ms для delta/key при явном бюджете, фактические пики около этих границ, но причина непрохождения записи (USB backpressure, peer, scheduling и др.) не установлена. Низкая медиана RTT не исключает блокировки видеоканала. Потери TCP в отчёте — события транспортного/видео recovery, не потери IP пакетов. W00 USB был короче, но и после первых 20s имел 0 потерь и 0 sender drops. Сопоставимое контрольное A/B требуется, не приписывать дефект UDP RX.
- Решение: W01 BLOCKED для полной приёмки; CI PASS, практическая Wi-Fi RX проверка положительная, общий smoke-test USB FAIL. Нет доказанной причинной связи с W01. Не откатывать и не изменять транспорт/очереди/источник без локализации. Следующий шаг: короткий сопоставимый USB A/B на обеих APK 1.0.168 (до W01, после проверки тега) и 1.0.169, одинаковый контент, настройки, кабель и ориентация; сравнить ошибки/IDR/age/время отправки. Отдельная Wi-Fi video проверка и субъективные фризы не подтверждены. Glass-to-glass NOT_MEASURED. W01.1 TODO до решения шлюза.
- Изменены только roadmap.md/changelog.md; новой кодовой правки нет. CI для документации отдельно не проверялся. Откат кодовой правки только согласованным точечным revert, если подтверждена регрессия.

## 2026-12-03 — W01-001-V2 — уточнение истории USB-сбоев

- Пользователь сообщил, что проблемы USB присутствовали также на v1.0.168 (до W01). Это пользовательское наблюдение, не новый сравнительный лог и не доказательство одинаковой частоты сбоев.
- Повторно проверено сравнение [v1.0.168...v1.0.169](https://github.com/josywtf-gif/UDP-RTP/compare/v1.0.168...v1.0.169): рабочая правка только в Engine::nextFrame native UDP RX, выбор receiveTcp/receiveUdp раздельный; TCP и кодеки не изменены. CI PASS, Wi-Fi RX PASS по имеющемуся логу и регрессионным тестам. Общая приёмка WAITING_FOR_TEST; USB smoke-test FAIL остаётся в журнале, количественная регрессия не исключена. Не откатываем W01 без причинной связи.
- Дополнительные USB логи сейчас не требуем; подготовка W01.1 допустима только как изолированная диагностика без изменений боевого пути. Следующую оптимизацию не принимать до выполнения шлюза. Накопление source age учитывать в W05, ошибки отправки — в USB-диагностике U01–U05; не менять параметры наугад. Сопоставимые проверки сохраняются для последующей приёмки.
- Только roadmap.md/changelog.md; код и настройки не изменены; отдельные сборки/тесты для документационной правки не запускались. Исходный HEAD 9348853eb1411fabc06a0d44af02b50c19c9eaca; запись W01-001-V2 в сообщении коммита.

## 2026-12-03 — W01.1-001 — отдельный диагностический APK

- Исходный HEAD 93e3ad30cdd2b2d95aae68038612c7192da78a87; W01 Wi-Fi RX PASS, общий USB smoke-test FAIL/WAITING_FOR_TEST сохраняется. По согласованию реализована только подготовка отдельной диагностики W01.1, без оптимизации боевого ядра. Коммит: W01.1-001 в сообщении.
- Проверены CodecNegotiation.kt (hardware/size/rate), StreamService.kt (Surface encoder, ReferenceRecovery/intraRefreshSupported, параметры CBR/60/IDR10), NalContinuity.kt (NAL type, без temporal IDs), Gradle/CI и три корневых документа. Android MediaFormat/MediaCodec API: android.generic.2, KEY_INTRA_REFRESH_PERIOD, аппаратная Surface через EGL. Не дублируем диагностику в штатном конвейере.
- Новый tools/codec-probe — отдельный applicationId, без зависимости от common/sender/receiver, сети, MediaProjection и служб. Включение только с -PcodecProbe=true, отдельный GitHub Actions workflow и артефакт APK; release workflow и рабочий код не изменены. 2344x1080@60, 12 Mbps, 180 synthetic EGL frames, baseline/2 layers/IR period 30 раздельно AVC/HEVC; выбранные параметры — тестовые, не рабочие. Список hardware capabilities/profile, реальные форматы, per-buffer temporal metadata/NAL evidence, MP4 samples, локальный и cross-device MediaCodec decode; экспорт/импорт ZIP через системный picker с ограниченными именами/размером. Не изменяются настройки и wire. На ТВ отсутствие точного рекламируемого энкодера фиксируется без software fallback. Один кодек на роль/MIME, не все профили; vendor hints/MediaProjection не воспроизводятся. Если TV picker отсутствует — только частичный отчёт на экране/logcat, кросс-декодирование не PASS.
- Классификация пока UNVERIFIED: в логах до шага Qualcomm заявил intraRefreshSupported=true, actual intra-refresh-period=0, temporal-layer-id=0; факт работы новых режимов неизвестен. COMPLETE — успешный изолированный запуск и ожидаемое количество кадров, не доказательство intra refresh/безопасного drop. Экспортированные образцы нужны для независимой проверки битстрима; Intra Refresh не считается SUPPORTED по ключу формата. LayerEvidenceTest проверяет Annex B HEVC, length-prefixed AVC SVC, неизвестный формат и обычный AVC без выдуманного layer 0. Полный Android SDK/Gradle локально отсутствует; тесты и отдельная сборка ожидают CI. Физических результатов нет. W01.1 WAITING_FOR_TEST. W02 не начинать до шлюза. Откат — точечный revert W01.1-001, диагностический APK можно удалить независимо.

## 2026-12-03 — W01.1-001-CI — корректировка SDK discovery

- Первый [CI run 47181799658](https://github.com/josywtf-gif/UDP-RTP/actions/runs/47181799658): host LayerEvidenceTest PASS; сборка остановлена до Gradle (sdkmanager command not found, exit 127), APK не опубликован. Код диагностики не компилировался в этом запуске. Исправлен только отдельный workflow: переиспользован проверенный способ поиска sdkmanager из release.yml и три попытки установки необходимых platform/build-tools, без NDK/CMake. Основной workflow не изменён. Повторный запуск и device test ожидаются. Исходный HEAD 636437d05ff2c2d5213966a4c1ccfe524861bf15; W01.1 WAITING_FOR_TEST, W02 не начинать.

## 2026-12-03 — W01.1-001-PHONE — проверка смартфона и независимый анализ битстрима

- Исходный HEAD 0101c64e37e6eb130bb1d45dd9cfa704c1e9a639; [CI 47182018665](https://github.com/josywtf-gif/UDP-RTP/actions/runs/47182018665) success: LayerEvidenceTest, сборка/проверка подписи отдельного APK и upload artifact. Архив пользователя UDP-RDP-W01.1-2510DPC44G-1796325569411.zip, SHA256 818b2ae18a099b81d7b39f4af8b42c7714ced5c227beb6747ae0ec97efc33b41; исходные видео/отчёт не публикуются в репозитории. Xiaomi 2510DPC44G API37; c2.qti.avc.encoder/decoder, c2.qti.hevc.encoder/decoder; 2344x1080@60, 12 Mbps CBR target, 180 synthetic Surface frames, IDR10, no B frames. AVC High (profile 8), HEVC Main (profile 1). Live low-latency/vendor hints не использованы. Все 6 encode/decode COMPLETE 180/180; один IDR в каждом, 179 non-IDR. Проба локальная, не MediaProjection.
- Temporal Layering android.generic.2: AVC/HEVC по 90 NAL layer 0 и 90 layer 1 (AVC SVC prefix type14; HEVC VCL temporal ID). При этом per-buffer MediaCodec temporal-layer-id = 0 для всех 180 в обоих кодеках: полагаться на это поле нельзя. Независимый FFmpeg 7.1.5: MP4→Annex B, удалить layer1 вместе с соответствующими VCL/prefix (сохранить CSD), декодировать framemd5: 90/90 базовых кадров совпадают побитово с каждым вторым кадром полного потока (180); ошибок декодирования нет. AVC layer1 slices nal_ref_idc=0, layer0 reference; HEVC layer1 type2, layer0 type1/20. SUPPORTED для генерации и выборочного удаления слоя в этих образцах; совместимость ТВ, надёжное определение зависимостей боевого потока и потери целого неизвестного AU остаются UNVERIFIED. Не менять Wire, не внедрять дроп до W05.1.
- Intra Refresh period30: оба кодека объявили capability и отразили значение в input/output format, 180/180 decode. AVC: FFmpeg debug mb_type, первые 30 P кадров, 147x68 coded MB; intra coverage union 1873/9996 (baseline) vs 9996/9996 (refresh), что подтверждает изменение intra-покрытия. HEVC: по трём отдельным испытаниям удаления одного VCL AU (нулевые индексы 30,60,90), 179 декодированных кадров, сравнение framemd5 со своим полным образцом с поправкой на удалённый индекс: baseline ни одного совпадающего последующего кадра; refresh первый совпадающий кадр 92/112/130 соответственно (62/52/40 кадров после потери), все дальнейшие совпали. AVC refresh при удалении 30 совпали только кадры 177–179, при удалении 60/90 ни одного; AVC baseline ни одного. Это SUPPORTED для наблюдаемого изменения режима на синтетических образцах, не гарантия восстановления за 30 кадров, не доказательство точного периода HEVC или полезности для игры. FFmpeg concealment и аппаратное декодирование ТВ могут отличаться. IDR сохраняется.
- Объём coded bytes за 3 с (Mbps): AVC A 1749889 (4.67), TL 1064560 (2.84), IR 2854459 (7.61); HEVC A 3200757 (8.54), TL 1803563 (4.81), IR 3700989 (9.87). Не оценивать качество, задержку или экономию в игре по этим коротким синтетическим тестам. TL и IR не совмещать.
- SHA256 образцов для сверки TV import: avc-baseline 3cb123701f56321e45768c55b9469d4f636862d05de84fb7814b2f594e6b0da0; avc-layers b7a176b0c9cead2f25c28ded74cfe36e1ffdb1ddb1bb73fa7ca5e3ea7aebd4c6; avc-refresh 54550fcba3befe98617e64839872998e67b382d53333593e176f5277ad3907cd; hevc-baseline f0d649617be08e3c0a27097bf429562745a01eb74a6d7f1fa2f3017773aeb7ab; hevc-layers 82e473f562dd07722f062bb431c11b5d2aeda2e1f99858dd4f04fcf9a1e46d33; hevc-refresh c492ab2cf3b5a1075110bfad9576e7a78b83360f8559d16f72bd711c5b88ddf6.
- W01.1 WAITING_FOR_TEST: смартфон проверен, ТВ local capability/encode (если есть) и import этих 6 образцов ещё нужны. W01 общий шлюз остаётся незакрытым из-за USB, W02 не начинать. Только roadmap.md/changelog.md; рабочий код не изменён. Новая сборка для записи результатов не требуется. Запись W01.1-001-PHONE в сообщении коммита.

## 2026-12-03 — W05-DIAG-001 — локальная диагностика задержки источника

- Исходный HEAD f304dce59d34e11514c8bbb3e1be508cb0ef58bc; по запросу пользователя расширен только существующий opt-in Codec Probe, versionCode 2, targetSdk34. Рабочие sender/receiver/common, протокол, release workflow, параметры устройства не изменены. W01/W01.1 остаются открытыми, W05 не внедряется. Мотивация: W01-001-V, рост PTS→callback до 211653 us без потерь UDP. Проверены StreamService.kt, SourceHealthMonitor.kt, SourceAgeWindow.kt, EncoderOutput.kt, документы и текущий ProbeActivity. Использована аналогичная методика bounded timestamp-age, отдельный диагностический модуль не связывается с native common.
- 6 min/90 s, AVC Surface 2344x1080 60fps CBR12 IDR10, 90 operating rate if supported, max FPS61, no B, optional Qualcomm hint. Отдельные варианты sync, rate60, noFpsCap, noVendor, 720p, ImageReader. Никаких новых TL/IR. Тестовая база приближённая: прямой release в callback, без производственного handoff, audio, recovery, QP guard, negotiation; фиксированный canvas без resize. Capture-only другой потребитель с acquireLatestImage, не точное разложение capture/encode. Android KEY_LOW_LATENCY документирован для decoder, оставлен как в боевом формате для сравнимости. Отчёт PTS age, validity, cadence/empty windows, size, key age, thermal/refresh. Фактический результат зависит от устройства. Только статистика TXT в private storage и явный экспорт; видео/звук не сохраняются. Согласие на каждый запуск, foreground service, registerCallback, таймер/остановка, освобождение ресурсов; Android документация https://developer.android.com/media/grow/media-projection и https://developer.android.com/reference/android/media/MediaFormat. При зависании драйвера внутри platform call гарантировать прерывание нельзя.
- Добавлен SourceProbeWindowTest (percentiles, invalid clock, empty windows, cross-window gaps, backwards, bounded samples, partial counter), вызов в отдельном workflow. Сборка и тесты CI ещё не проверены. Устройство не тестировалось. W05-DIAG WAITING_FOR_TEST; откат точечный revert W05-DIAG-001. Результат оценивать по отчётам, не менять рабочие параметры без последующей проверки.

## 2026-12-03 — W05-DIAG-001-BASE — базовый тест источника на смартфоне

- Исходный HEAD 14ee0ee766cf057e709c4ce1b60aac7880df4b22; [CI 47186715468](https://github.com/josywtf-gif/UDP-RTP/actions/runs/47186715468) success: LayerEvidenceTest/SourceProbeWindowTest, сборка/проверка подписи отдельного APK и upload artifact. Пользователь предоставил source-baseline-1796326707995.txt, SHA256 dac0e2da863baa59458b3b82bfa4e95f3a7c918af7a4c5c71e1eaa63ce0a2db7. Xiaomi 2510DPC44G API37, c2.qti.avc.encoder, async=true, 2344x1080 dpi480, 60 FPS, CBR12, IDR10, max-fps-to-encoder61, operating-rate90 requested, Qualcomm vendor low-latency=1 actual input. Actual operating rate not confirmed by returned format. VD60, physical120 Hz, thermal status0 throughout; not a measurement of chip temperature. Captured content resize 1156x2510→2510x1156 at ~6–7s; canvas fixed. END COMPLETE timed run 360.409s.
- 360 full reporting windows, 21013 frames, all timestamps valid, 0 age>=150ms, 0 backwards, 0 partialBuffers; 36 key-frame outputs, max key age42.301ms and size301639 bytes. Landscape analysis excludes first seven windows (rotation/startup), 353 windows/353.395s, 20863 frames, 59.036 FPS (sum frames/sum dt), 11.433 Mbps (sum bytes*8/sum elapsed); median of per-window P50/P95/P99 16.049/31.419/34.052ms, maximum age96.020ms. These are not session-wide per-frame percentiles. 3 landscape windows under 50 FPS; 276 windows >=58 FPS. No physical glass-to-glass measurement.
- At 32.041s P95=85.744ms, max96.020ms, gap93.406ms, PTS gap46.042ms. At 321.362–322.363s 24/47 frames, output gap848.994ms, PTS gap808.066ms, max age57.439ms; no evidence of a continuously aged frame backlog in this event, cannot distinguish quiet/game rendering/capture interruption without further evidence. At 326.368s P95=77.098ms, max77.654ms; last 31 windows >=330s 58.994 FPS, typical P95=31.908ms, max50.559ms. The prolonged 150–200ms age issue from full streaming did not reproduce; this is not proof of no source defect, nor that network causes it. Baseline uses direct callback release, no production handoff, audio, packetization, recovery or QP guard; workload/content not verified identical. Thermal0 does not exclude resource contention. No parameter change justified by one run.
- Next: six-minute sync comparison in same problematic game/scene with same display refresh and thermal conditions; compare cadence, median interval P95/P99, maximum age, gaps, count old frames, actual format/bitrate and quality. Capture-only and other variants conditional on findings. W05-DIAG remains WAITING_FOR_TEST, W01/W01.1 and production optimization gates unchanged. Only roadmap.md/changelog.md changed; no new tests/build requested for documentation. Commit ID in message W05-DIAG-001-BASE.

## 2026-12-03 — W05-DIAG-002 — подбор ограничения FPS в отдельном Codec Probe

- Исходный HEAD b6b40378368f69fa3a86d04d7ff44a8fc9a3f648; CI основного HEAD 47188774625 success. Коммит: W05-DIAG-002 в сообщении. Статус WAITING_FOR_TEST, производственные этапы не закрываются.
- Логи видео пользователя: source-baseline-1796328153262.txt, source-sync-1796327791636.txt, source-rate60-1796328643510.txt, source-noFpsCap-1796328751969.txt, source-noVendor-1796328862571.txt, source-720p-1796328970902.txt, source-captureOnly-1796329076262.txt. Пять коротких тестов COMPLETE, длинные baseline/sync остановлены пользователем. Одинаковое окно tMs>=20000 и <85000 (65 окон каждого), FPS=sum(frames)/sum(dt), медианы секундных P50/P95, не покадровые процентили. Baseline 58.982 FPS, P50/P95 12.823/16.493 ms, max age34.051ms, max output gap41.034ms; noFpsCap 60.850 FPS, 12.903/16.246ms, max age22.595ms, gap31.280ms; окон gap>33.333ms 30→0, но max count121 за окно в полном тесте. NoVendor P50/P95 16.853/20.034ms; rate60 12.726/16.228ms; sync 12.569/15.972ms; 720p 10.641/12.951ms (другое разрешение); captureOnly 2.286/2.684ms (другой consumer, не вычитать из encoder age). Единственный прогон каждого, совпадение контента/нагрузки не доказано. Безусловно снимать cap нельзя. Не публикуем raw логи.
- Добавлены только cap63/cap65/cap70 в существующее меню; типизированная таблица SourceProbeProfile заменяет две параллельные таблицы и числовые ветвления, сохраняет старые индексы/имена/поведение. UI выбирает существующим способом, формат запрашивает float cap, при noFpsCap ключ отсутствует. Остальные параметры, 90/360s, логирование, очереди, потоки и разрешения не меняются. versionCode 3, та же подпись. SourceProbeProfileTest проверяет прежние индексы, новые caps, menu mapping и неверные индексы; отдельный CI запускает его вместе с существующими тестами. README/roadmap обновлены. Проверка Android сборки/подписи, CI и физические тесты ещё не завершены. Откат — точечный revert W05-DIAG-002 по правилам. W01/W01.1 остаются открытыми.


## 2026-12-03 — W05-DIAG-003 / W01.1-TV-UI — автотест и управление пультом

- База fab72503cd59b2844209e53109cb8c165f340c77; предыдущий CI codec-probe 47195750048 success, production 47195749878 success. Статус WAITING_FOR_TEST. По двум запросам пользователя обновлён только отдельный CodecProbe: автоматическая серия 720 с, 8 × 90 с с прогревом 10 с, baseline/cap63/cap65/cap70/noFpsCap/noRate/noLowLatency/baseline. Один VirtualDisplay, текущий HandlerThread, последовательное освобождение кодека и смена Surface, фильтрация устаревших callback, раздельные окна и сводки в одном TXT; ошибка прерывает прогон. Ручные профили сохранены. TV: потенциальный перехват фокуса fullScroll(FOCUS_DOWN) устранён, отчёт/Surface не фокусируются на ТВ, видимый зелёный фокус, явная цепочка доступных кнопок, восстановление после picker/теста. Не подтверждена причина на конкретном ТВ; нужен физический тест. Системный picker не заменён. Версия 4, подпись прежняя. Расширены существующие тесты профилей и окон. Android сборка/новый CI и аппаратные проверки ещё не подтверждены. Не изменены sender/receiver/common, рабочие подключения, релизный workflow, разрешения, настройки устройства. Откат — точечный revert W05-DIAG-003. Следующее: один TXT и TV ZIP, повтор кандидата на одинаковом видео/игре; W01/W01.1 остаются открытыми.
