package io.github.lyzio.ajnav.core.obd

/**
 * Energy use from live battery power and driving speed: kWh/100 km over the last
 * [windowMs] (15 minutes, design §4.6 C "rolling 15-minute average").
 * Shown on the Dashboard only in v0.4; the planner keeps the typed values until v0.5.
 */
class ConsumptionMeter(private val windowMs: Long = 15 * 60_000L) {

    private class Slice(val timeMs: Long, val kwh: Double, val km: Double)

    private val slices = ArrayDeque<Slice>()
    private var lastTimeMs: Long? = null

    /** Adds one sample: battery power (kW, positive = using) and speed (km/h). */
    fun add(timeMs: Long, powerKw: Float?, speedKmh: Float?) {
        val prev = lastTimeMs
        lastTimeMs = timeMs
        if (prev == null || powerKw == null || speedKmh == null) return
        val dtH = (timeMs - prev) / 3_600_000.0
        if (dtH <= 0 || dtH > MAX_GAP_H) return
        slices.addLast(Slice(timeMs, powerKw * dtH, speedKmh * dtH))
        while (slices.isNotEmpty() && slices.first().timeMs < timeMs - windowMs) slices.removeFirst()
    }

    /** Average over the window, or null until at least 0.5 km has been driven in it. */
    fun averageKwhPer100Km(): Float? {
        val km = slices.sumOf { it.km }
        if (km < 0.5) return null
        return (slices.sumOf { it.kwh } / km * 100).toFloat()
    }

    fun reset() {
        slices.clear()
        lastTimeMs = null
    }

    private companion object {
        /** Gaps longer than this (e.g. a pause in polling) aren't counted. */
        const val MAX_GAP_H = 10.0 / 3600
    }
}
