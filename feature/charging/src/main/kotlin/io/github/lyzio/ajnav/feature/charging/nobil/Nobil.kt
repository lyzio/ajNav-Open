package io.github.lyzio.ajnav.feature.charging.nobil

import io.github.lyzio.ajnav.core.model.ChargerStation
import io.github.lyzio.ajnav.core.model.GeoPoint
import io.github.lyzio.ajnav.feature.charging.planner.GeoMath
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One charging station from the NOBIL file (Sweden or Norway, CCS fast chargers). */
data class NobilStation(
    val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val operator: String,
    val address: String,
    val points: Int,
    val maxKw: Float,
    val open24h: Boolean,
) {
    val point: GeoPoint get() = GeoPoint(latitude, longitude)
}

/** Reads the file written by `tools/nobil-export/export.py` (format version 1). */
object NobilFileParser {
    const val SUPPORTED_VERSION = 1

    data class Parsed(val generated: String, val attribution: String, val stations: List<NobilStation>)

    fun parse(json: Json, text: String): Parsed {
        val root = json.parseToJsonElement(text).jsonObject
        val version = root["version"]?.jsonPrimitive?.intOrNull
        require(version == SUPPORTED_VERSION) { "Unsupported NOBIL file version $version" }
        val stations = root["stations"]?.jsonArray.orEmpty().mapNotNull { row -> (row as? JsonArray)?.let(::station) }
        return Parsed(
            generated = root["generated"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            attribution = root["attribution"]?.jsonPrimitive?.contentOrNull ?: ATTRIBUTION,
            stations = stations,
        )
    }

    private fun station(r: JsonArray): NobilStation? {
        if (r.size < 9) return null
        fun s(i: Int) = (r[i] as? JsonPrimitive)?.contentOrNull.orEmpty()
        fun d(i: Int) = (r[i] as? JsonPrimitive)?.doubleOrNull
        val lat = d(2) ?: return null
        val lon = d(3) ?: return null
        val id = s(0).ifBlank { return null }
        return NobilStation(
            id = id,
            name = s(1).ifBlank { id },
            latitude = lat,
            longitude = lon,
            operator = s(4),
            address = s(5),
            points = d(6)?.toInt() ?: 0,
            maxKw = d(7)?.toFloat() ?: 0f,
            open24h = d(8) == 1.0,
        )
    }

    const val ATTRIBUTION = "Data: NOBIL.no (CC BY 4.0)"
}

/**
 * Merges NOBIL and Open Charge Map stations (design §4.4 C): in Sweden and Norway NOBIL wins.
 * An OCM station and a NOBIL station are the same if they are within [SAME_SITE_M] and have a
 * similar operator; the merged station keeps OCM's operator id (for your preferred operators and
 * prices) and OCM's price text. OCM stations without a NOBIL twin stay; outside SE/NO only OCM.
 */
object NobilMerge {
    const val SAME_SITE_M = 50.0
    /** Chargers without a listed power count as 50 kW (decision D27, as for OCM). */
    const val UNKNOWN_POWER_KW = 50f
    const val ID_PREFIX = "nobil:"

    fun merge(
        ocm: List<ChargerStation>,
        nobil: List<NobilStation>,
        ocmOperators: Map<Int, String>,
    ): List<ChargerStation> {
        val used = HashSet<String>()
        val merged = ArrayList<ChargerStation>(ocm.size + nobil.size)
        for (n in nobil) {
            val twin = ocm
                .filter { it.id !in used }
                .map { it to GeoMath.distanceM(it.point, n.point) }
                .filter { (o, d) -> d <= SAME_SITE_M && similarOperator(o.operatorName, n.operator) }
                .minByOrNull { it.second }
                ?.first
            if (twin != null) used += twin.id
            merged += toStation(n, twin, ocmOperators)
        }
        merged += ocm.filter { it.id !in used }
        return merged
    }

    fun toStation(n: NobilStation, twin: ChargerStation?, ocmOperators: Map<Int, String>): ChargerStation {
        val operatorId = twin?.operatorId ?: operatorIdFor(n.operator, ocmOperators)
        return ChargerStation(
            id = ID_PREFIX + n.id,
            name = n.name,
            operatorId = operatorId,
            operatorName = n.operator.ifBlank { twin?.operatorName ?: operatorId?.let { ocmOperators[it] }.orEmpty() },
            latitude = n.latitude,
            longitude = n.longitude,
            maxPowerKw = n.maxKw.takeIf { it > 0f } ?: twin?.maxPowerKw ?: UNKNOWN_POWER_KW,
            totalPoints = n.points.takeIf { it > 0 } ?: twin?.totalPoints,
            usageCostRaw = twin?.usageCostRaw,
            address = n.address.ifBlank { twin?.address.orEmpty() },
        )
    }

    /** Finds the Open Charge Map operator with the same name, so preferred operators and prices apply. */
    fun operatorIdFor(name: String, ocmOperators: Map<Int, String>): Int? {
        val n = normalise(name)
        if (n.isEmpty()) return null
        ocmOperators.entries.firstOrNull { normalise(it.value) == n }?.let { return it.key }
        return ocmOperators.entries
            .filter { val o = normalise(it.value); o.length >= 4 && n.length >= 4 && (o.startsWith(n) || n.startsWith(o)) }
            .minByOrNull { it.value.length }?.key
    }

    fun similarOperator(a: String, b: String): Boolean {
        val x = normalise(a)
        val y = normalise(b)
        if (x.isEmpty() || y.isEmpty()) return true
        if (x.contains(y) || y.contains(x)) return true
        val tx = tokens(a)
        val ty = tokens(b)
        return tx.any { it.length >= 3 && it in ty }
    }

    private val noise = setOf("ab", "as", "asa", "oy", "gmbh", "sverige", "sweden", "norge", "norway", "the", "charging", "laddning", "lading", "ev")

    private fun tokens(s: String): Set<String> =
        s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && it !in noise }.toSet()

    private fun normalise(s: String): String = tokens(s).joinToString("")
}
