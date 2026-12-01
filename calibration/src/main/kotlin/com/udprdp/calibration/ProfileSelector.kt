package com.udprdp.calibration

import com.udprdp.common.VideoMode

/** Payload rate tested with the real transport, including maximum UDP parity.
 * The 25% margin and 2 Mbit/s reserve are deliberately conservative defaults;
 * this is a short measurement, not a guarantee of future Wi-Fi capacity. */
data class LockedStreamProfile(val mode: VideoMode, val bitrate: Int)
data class StageResult(val rate: Int, val received: Int, val keys: Int,
    val jitterUs: Long, val rttP95Us: Long, val sendP95Us: Long,
    val failed: Int, val late: Int, val pingCount: Int,
    val receivedBytes: Long = rate.toLong() * CalibrationProtocol.FRAMES / 8 / 60,
    val pingAttempts: Int = pingCount) {
    val deliveredRate: Int get() = (receivedBytes * 8 * 60 / CalibrationProtocol.FRAMES).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    fun stable(baselineUs: Long): Boolean =
        received >= CalibrationProtocol.FRAMES - 1 && keys == 2 &&
            failed == 0 && late <= 1 && jitterUs in 0..30_000 &&
            sendP95Us in 0..16_000 && pingCount >= 3 && pingCount * 4 >= pingAttempts * 3 &&
            deliveredRate >= rate * 95L / 100 &&
            rttP95Us in 1..maxOf(35_000L, baselineUs + 20_000)
}
data class CalibrationResult(val baselineUs: Long, val stages: List<StageResult>) {
    val stablePayloadRate: Int get() = stages.takeWhile { it.stable(baselineUs) }.lastOrNull()?.let { minOf(it.rate, it.deliveredRate) } ?: 0
    val videoBudget: Int get() = (stablePayloadRate * 75L / 100 - 2_000_000).coerceAtLeast(0).toInt()
}
object ProfileSelector {
    private fun pixels(m: VideoMode) = m.width.toLong() * m.height * m.fps
    fun minimum(m: VideoMode): Int =
        maxOf(2_000_000, (pixels(m) * if (m.mime == "video/hevc") 0.10 else 0.13).toInt())
    fun desired(m: VideoMode, ceiling: Int): Int =
        minOf(ceiling, maxOf(2_000_000, (pixels(m) * if (m.mime == "video/hevc") 0.24 else 0.30).toInt()))
    fun select(modes: List<VideoMode>, preferred: VideoMode, ceiling: Int, budget: Int,
               automatic: Boolean): LockedStreamProfile {
        val cap = maxOf(preferred.width, preferred.height)
        val available = minOf(ceiling, budget)
        if (!automatic) {
            require(ceiling <= budget) { "Сеть не выдерживает заданный битрейт с резервом. Выберите Авто или уменьшите битрейт." }
            return LockedStreamProfile(preferred, ceiling)
        }
        val mode = modes.filter { it.fps <= preferred.fps &&
            maxOf(it.width, it.height) <= cap + 32 && minimum(it) <= available }
            .sortedWith(compareByDescending<VideoMode> { it.fps }
                .thenByDescending { maxOf(it.width, it.height) }
                .thenByDescending { it.mime == preferred.mime })
            .firstOrNull() ?: error("Сеть недостаточно стабильна для доступных видеорежимов")
        return LockedStreamProfile(mode, minOf(available, desired(mode, ceiling)))
    }
}
