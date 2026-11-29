package io.github.lyzio.ajnav.feature.charging

import io.github.lyzio.ajnav.core.model.ChargerStation
import io.github.lyzio.ajnav.feature.charging.nobil.NobilFileParser
import io.github.lyzio.ajnav.feature.charging.nobil.NobilMerge
import io.github.lyzio.ajnav.feature.charging.nobil.NobilStation
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NobilMergeTest {

    private val operators = mapOf(1 to "IONITY", 2 to "Mer Sverige AB", 3 to "Circle K")

    private fun ocm(id: String, lat: Double, lon: Double, op: String, opId: Int?, cost: String? = null, kw: Float = 150f) =
        ChargerStation(id, "OCM $id", opId, op, lat, lon, kw, usageCostRaw = cost)

    private fun nobil(id: String, lat: Double, lon: Double, op: String, kw: Float = 300f) =
        NobilStation(id, "NOBIL $id", lat, lon, op, "Vägen 1, Ort", 6, kw, true)

    @Test
    fun duplicateWithin50mIsShownOnceAndKeepsOcmPriceAndOperator() {
        val o = ocm("ocm1", 57.78260, 14.16180, "IONITY", 1, cost = "5,95 kr/kWh")
        val n = nobil("SWE_1", 57.78290, 14.16190, "Ionity GmbH") // about 34 m away
        val merged = NobilMerge.merge(listOf(o), listOf(n), operators)
        assertEquals(1, merged.size)
        val m = merged.single()
        assertEquals("nobil:SWE_1", m.id)
        assertEquals(1, m.operatorId)
        assertEquals("5,95 kr/kWh", m.usageCostRaw)
        assertEquals(300f, m.maxPowerKw)
        assertEquals(6, m.totalPoints)
    }

    @Test
    fun farApartOrDifferentOperatorStaysSeparate() {
        val o = ocm("ocm1", 57.7826, 14.1618, "IONITY", 1)
        val far = nobil("SWE_far", 57.7840, 14.1618, "Ionity") // about 155 m away
        val other = nobil("SWE_other", 57.7826, 14.1619, "Circle K") // same spot, other operator
        val merged = NobilMerge.merge(listOf(o), listOf(far, other), operators)
        assertEquals(3, merged.size)
        assertTrue(merged.any { it.id == "ocm1" })
    }

    @Test
    fun nobilOnlyStationGetsTheOcmOperatorByName() {
        val merged = NobilMerge.merge(emptyList(), listOf(nobil("NOR_1", 59.9, 10.7, "Mer")), operators)
        assertEquals(2, merged.single().operatorId)
        assertNull(NobilMerge.operatorIdFor("Unknown Charging Co", operators))
    }

    @Test
    fun unknownPowerCountsAs50kW() {
        val merged = NobilMerge.merge(emptyList(), listOf(nobil("SWE_2", 59.3, 18.0, "X", kw = 0f)), operators)
        assertEquals(50f, merged.single().maxPowerKw)
    }

    @Test
    fun parsesTheExportFile() {
        val text = """{"version":1,"generated":"2026-12-02","attribution":"Data: NOBIL.no (CC BY 4.0)",
            "fields":["id","name","lat","lon","operator","address","points","maxKw","open24h"],
            "stations":[["SWE_1","Jönköping",57.78,14.16,"IONITY","Storgatan 1, Jönköping",6,350.0,1],["bad"]]}"""
        val parsed = NobilFileParser.parse(Json { ignoreUnknownKeys = true }, text)
        assertEquals("2026-12-02", parsed.generated)
        assertEquals(1, parsed.stations.size)
        assertEquals(350f, parsed.stations[0].maxKw)
        assertTrue(parsed.stations[0].open24h)
    }
}
