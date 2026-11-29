package io.github.lyzio.ajnav.feature.vehicles

import io.github.lyzio.ajnav.core.obd.CarResponder
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A simulated Fiat 500e behind a simulated OBDLink adapter (Mock mode). It drives a repeating
 * 5-minute cycle (town, motorway, braking, standing), uses energy accordingly, warms the battery
 * slowly and answers the variant A codes encoded exactly as the Fiat formulas expect.
 *
 * [injectErrorReply] makes the next read answer with a refusal (`7F 22 10`), to test lock 4.
 */
class MockCar(
    private val clock: () -> Long = System::currentTimeMillis,
    startSocPercent: Double = 80.0,
    startTempC: Double = 12.0,
) : CarResponder {

    @Volatile var injectErrorReply: Boolean = false

    /**
     * Passive listening (D44): false = nothing reaches the OBD socket (what we expect on the Fiat,
     * behind its security gateway); true = some broadcast frames are heard, to test that path.
     */
    @Volatile var broadcasts: Boolean = false

    private var socPercent = startSocPercent
    private var tempC = startTempC
    private var lastMs: Long? = null
    private val startMs = clock()

    /** Simulated driving speed, used for the consumption figure in Mock mode. */
    @Volatile var speedKmh: Double = 0.0
        private set
    @Volatile var powerKw: Double = 0.0
        private set

    val voltage: Double get() = 300.0 + 0.9 * socPercent - 0.05 * currentA
    val currentA: Double get() = powerKw * 1000 / (300.0 + 0.9 * socPercent)

    @Synchronized
    override fun reply(command: String): String {
        advance()
        return when {
            command == "ATZ" -> "\r\rELM327 v1.4b"
            command.startsWith("AT") -> "OK"
            injectErrorReply -> {
                injectErrorReply = false
                "7F2210"
            }
            command == "22A010" -> single("62A010", byteArrayOf(0x00, 0x00, byte((socPercent / 100 * 255).roundToInt()), 0x00))
            command == "22A009" -> multi("62A009", ByteArray(12).also { it[9] = byte(tempC.roundToInt()) })
            command == "22A011" -> multi("62A011", ByteArray(8).also { putU16(it, 4, (voltage * 10).roundToInt()) })
            command == "22A00A" -> single("62A00A", ByteArray(2).also { putU16(it, 0, (currentA * 20).roundToInt() + 32768) })
            else -> "NO DATA"
        }
    }

    override fun monitor(): String {
        if (!broadcasts) return ""
        return listOf(
            "18FF10AA0102030405060708",
            "18FF10AA0102030405060709",
            "18FEF1220A0B0C0D",
            "0CF00400FF7DFF",
        ).joinToString("\r")
    }

    private fun advance() {
        val now = clock()
        val prev = lastMs
        lastMs = now
        val tSec = ((now - startMs) / 1000.0) % CYCLE_S
        val newSpeed = speedAt(tSec)
        if (prev == null) {
            speedKmh = newSpeed
            return
        }
        val dt = ((now - prev) / 1000.0).coerceIn(0.0, 10.0)
        if (dt <= 0) return
        val accel = (newSpeed - speedKmh) / dt // km/h per second
        speedKmh = newSpeed
        val cruise = if (newSpeed < 1) 0.4 else 0.5 + 0.04 * newSpeed + 0.0011 * newSpeed * newSpeed
        powerKw = cruise + 0.45 * accel * newSpeed / 10
        socPercent = (socPercent - powerKw * dt / 3600 / CAPACITY_KWH * 100).coerceIn(1.0, 100.0)
        // Warms towards 24 °C over about half an hour, a little faster under load.
        val target = 24.0 + max(0.0, powerKw) * 0.1
        tempC += (target - tempC) * (1 - exp(-dt / 1800))
    }

    /** Speed over the 5-minute cycle (km/h). */
    private fun speedAt(t: Double): Double = when {
        t < 20 -> t / 20 * 50
        t < 80 -> 50.0
        t < 100 -> 50 + (t - 80) / 20 * 50
        t < 220 -> 100.0
        t < 250 -> 100 - (t - 220) / 30 * 70
        t < 280 -> 30 - (t - 250) / 30 * 30
        else -> 0.0
    }

    private fun single(head: String, data: ByteArray) = head + hex(data)

    /** ELM327 multi-frame reply with headers off: byte count, then "0:" (6 bytes), "1:" (7 bytes)… */
    private fun multi(head: String, data: ByteArray): String {
        val all = head + hex(data)
        val bytes = all.chunked(2)
        val lines = ArrayList<String>()
        lines += bytes.size.toString(16).uppercase().padStart(3, '0')
        lines += "0:" + bytes.take(6).joinToString("")
        bytes.drop(6).chunked(7).forEachIndexed { i, chunk -> lines += ((i + 1) % 16).toString(16).uppercase() + ":" + chunk.joinToString("") }
        return lines.joinToString("\r")
    }

    private fun putU16(a: ByteArray, i: Int, v: Int) {
        val c = v.coerceIn(0, 0xFFFF)
        a[i] = byte(c shr 8)
        a[i + 1] = byte(c and 0xFF)
    }

    private fun byte(v: Int): Byte = (v and 0xFF).toByte()

    private fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0') }

    private companion object {
        const val CYCLE_S = 300.0
        const val CAPACITY_KWH = 37.3
    }
}
