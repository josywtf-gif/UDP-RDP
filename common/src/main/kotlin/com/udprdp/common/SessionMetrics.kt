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
        "Native: потери в UDP-сокете (пакеты)", "Native: SO_RCVBUF (байт)", "Native: полные пачки RX"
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
