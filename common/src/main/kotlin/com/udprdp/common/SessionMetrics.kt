package com.udprdp.common

/** Fixed order shared by the TV control telemetry and the phone's report. */
object SessionMetrics {
    val labels = listOf(
        "RX FPS", "IN FPS", "Surface FPS", "Кодер (мс)", "Декодер (мс)",
        "RX → Surface (мс)", "Захват → Surface, оценка (мс)", "RTT (мс)",
        "Потери кадров", "FEC, восстановлено пакетов", "Пропуск вывода", "Переполнение очереди",
        "Джиттер (мс)", "Битрейт (Мбит/с)", "Sender drop", "Ожидание IDR",
        "Декодировано FPS", "Пакеты RX", "Некорректные пакеты",
        "Кодер FPS (sender)", "Отправлено FPS", "Отправлено IDR", "Ошибки отправки",
        "Макс. отправка кадра (мс)", "Макс. очередь sender (мс)", "Макс. кадр (КиБ)", "FEC parity на блок (delta)",
        "Native: срок сборки", "Native: отсутствующие ID", "Native: окно переупорядочивания", "Native: CRC",
        "Native: потери в UDP-сокете (пакеты)", "Native: SO_RCVBUF (байт)", "Native: полные пачки RX",
        "Native: макс. пауза пакетов userspace (мс)", "Native: макс. пауза пакетов kernel (мс)", "Native: макс. kernel→userspace (мс)",
        "Native: разрывы RTP seq (до переупорядочивания)", "Native: RTP seq назад/дубликаты",
        "Native: поздние пакеты пропущенных ID", "Native: пропущенные ID с поздними пакетами",
        "Native: макс. pending кадров", "Native: макс. сборка/ожидание кадра (мс)", "Native: недостающие data shards при пропуске",
        "Native: макс. непрерывный пропуск ID", "Native: первый пропущенный ID", "Native: последний пропущенный ID",
        "Native: первый собранный ID", "Native: последний собранный ID", "Native: UDP payload RX (Мбит/с)",
        "Макс. интервал RX кадров (мс)", "Макс. интервал PTS (мс)", "RX ключевые кадры", "Запросы IDR ТВ",
        "TV Wi-Fi lock held", "TV Wi-Fi RSSI (-дБм)", "TV Wi-Fi frequency (МГц)", "TV Wi-Fi RX link (Мбит/с)",
        "Pacer target interval P50 (мс)", "Pacer target interval P95 (мс)", "Pacer target interval P99 (мс)",
        "Pacer wait P95 (мс)", "Pacer late bypass", "Codec render interval P50 (мс)", "Codec render interval P95 (мс)", "Codec render interval P99 (мс)",
        "Decoder ready interval P95 (мс)", "Decoder ready interval P99 (мс)",
        "Codec render lateness P95 (мс)", "Codec callback delivery P95 (мс)",
        "Codec callback 1% low FPS, оценка", "Codec callbacks matched", "Codec callbacks unmatched",
        "Codec callback timestamp reordered", "Codec callback pending evicted",
        "Pacer VSync aligned frames", "Display refresh (Гц)",
        "Native: быстрый переход к IDR", "Native: отброшенные зависимые кадры",
        "Audio: пропущенные пакеты", "Audio: частичные записи",
        "Audio: отброшенные PCM sample frames", "Audio: сбросы очереди", "Audio: макс. очередь (мс)",
        "Pacer: конфликт слота (пропуск декодированного кадра)", "Audio: playback rate (Гц)",
        "RX Pool: выделено буферов", "RX Pool: повторно использовано", "RX Pool: кеш (КиБ)",
        "TV CPU (% одного ядра)", "TV Java heap (МиБ)", "TV native heap (МиБ)", "TV GC count (5с)", "TV GC time (мс/5с)",
        "Pacer: прямой вывод", "Pacer: вывод по времени", "Pacer: конфликт слота (прямой вывод)", "Source cadence (FPS)",
        "Codec callback coverage (%)", "Surface release call interval P95 (мс)",
        "Surface release call interval P99 (мс)", "Surface release call 1% low FPS, оценка",
        "Audio: underruns", "Audio: пакеты в окне переупорядочивания", "Audio: поздние/дубли",
        "Audio: замещено PCM sample frames", "Audio: макс. очередь AudioTrack (мс)",
        "Audio: фактический буфер AudioTrack (frames)", "Audio: performance mode", "Audio: rate correction supported",
        "Audio: мин. очередь AudioTrack (мс)", "Audio: макс. интервал RX пакетов (мс)",
        "Audio: макс. пауза renderer (мс)", "Audio: целевое заполнение AudioTrack (мс)",
        "Audio: software rate (Гц)", "Audio: PCM замещение при пустой очереди (frames)",
        "Audio: лимит общей очереди (мс)", "Audio: старты AudioTrack"
    )

    class Range {
        var count = 0L; private set
        var min = Double.POSITIVE_INFINITY; private set
        var max = Double.NEGATIVE_INFINITY; private set
        private var sum = 0.0
        val mean: Double? get() = if(count == 0L) null else sum / count
        fun add(value: Double?) {
            if(value == null || !value.isFinite() || value < 0.0 || value > 1e12) return
            min = minOf(min, value); max = maxOf(max, value); sum += value; count++
        }
    }

    class Accumulator {
        val ranges = List(labels.size) { Range() }
        var lastSequence = 0L; private set
        var samples = 0L; private set
        var missing = 0L; private set

        /** The TV repeats an ordered rolling window; repeated UDP samples count once. */
        fun add(sequence: Long, values: List<Double?>): Boolean {
            if(sequence <= lastSequence || values.size != labels.size) return false
            missing += sequence - lastSequence - 1
            lastSequence = sequence
            samples++
            ranges.zip(values).forEach { (range, value) -> range.add(value) }
            return true
        }
    }
}
