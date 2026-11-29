package io.github.lyzio.ajnav.feature.navigation

import io.github.lyzio.ajnav.feature.navigation.session.FollowCamera
import io.github.lyzio.ajnav.feature.navigation.session.ManeuverText
import io.github.lyzio.ajnav.feature.navigation.session.RoadKind
import io.github.lyzio.ajnav.feature.navigation.voice.SpokenRoadNumbers
import io.github.lyzio.ajnav.feature.navigation.voice.SwedishNumbers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.3 drive findings T1, T2, T4, T5 (design §4.7 C). */
class DriveFixesTest {

    // ---------------------------------------------------------------- T1 road numbers in speech

    @Test
    fun swedishRoadNumbers() {
        assertEquals("Ta avfarten mot E sex noll ett", SpokenRoadNumbers.rewrite("Ta avfarten mot E6.01", "sv"))
        assertEquals("Fortsätt på E sex mot Malmö", SpokenRoadNumbers.rewrite("Fortsätt på E6 mot Malmö", "sv-SE"))
        assertEquals("Sväng höger in på väg hundraåtta", SpokenRoadNumbers.rewrite("Sväng höger in på väg 108", "sv"))
        assertEquals("E tjugotvå", SpokenRoadNumbers.rewrite("E 22", "sv"))
        assertEquals("riksväg fyrtio", SpokenRoadNumbers.rewrite("rv 40", "sv"))
        assertEquals("länsväg tusenfemtio", SpokenRoadNumbers.rewrite("länsväg 1050", "sv"))
    }

    @Test
    fun englishRoadNumbers() {
        assertEquals("Take the exit towards E six zero one", SpokenRoadNumbers.rewrite("Take the exit towards E6.01", "en-GB"))
        assertEquals("Continue on E twenty-two", SpokenRoadNumbers.rewrite("Continue on E22", "en"))
    }

    @Test
    fun ssmlTagsAndOtherNumbersAreLeftAlone() {
        val ssml = """<speak><amazon:effect name="drc"><prosody rate="1.08">Om 300 meter, ta avfarten mot E6.01</prosody></amazon:effect></speak>"""
        val out = SpokenRoadNumbers.rewrite(ssml, "sv")
        assertTrue(out.contains("""rate="1.08""""))
        assertTrue(out.contains("Om 300 meter, ta avfarten mot E sex noll ett"))
        assertEquals("Kör 2,5 km", SpokenRoadNumbers.rewrite("Kör 2,5 km", "sv"))
        assertEquals("ABE6 och NE4", SpokenRoadNumbers.rewrite("ABE6 och NE4", "sv"))
    }

    @Test
    fun swedishNumberWords() {
        assertEquals("hundraåtta", SwedishNumbers.say(108))
        assertEquals("tjugotre", SwedishNumbers.say(23))
        assertEquals("tvåhundrafemtio", SwedishNumbers.say(250))
        assertEquals("tusen", SwedishNumbers.say(1000))
    }

    // ---------------------------------------------------------------- T2 short banner

    @Test
    fun roundaboutBanner() {
        val text = ManeuverText.short("roundabout", "right", 3, null, null, "Centrum", "Kör in i rondellen och ta den 3:e avfarten mot Centrum", "sv")
        assertEquals("3:e avfarten · mot Centrum", text)
        assertEquals("1:a avfarten · Storgatan", ManeuverText.short("rotary", null, 1, "Storgatan", null, null, null, "sv"))
        assertEquals("2nd exit · Main Street", ManeuverText.short("roundabout", null, 2, "Main Street", null, null, null, "en"))
        assertEquals("21:a", "21:" + ManeuverText.swedishOrdinalEnding(21))
        assertEquals("11:e", "11:" + ManeuverText.swedishOrdinalEnding(11))
    }

    @Test
    fun otherBanners() {
        assertEquals("Inre Ringvägen", ManeuverText.short("turn", "right", null, "Inre Ringvägen", null, null, "Sväng höger in på Inre Ringvägen mot centrum", "sv"))
        assertEquals("mot Lund", ManeuverText.short("off ramp", "slight right", null, "", "E 22", "E 22: Lund, Malmö", null, "sv"))
        assertEquals("Sväng höger", ManeuverText.short("turn", "right", null, null, null, null, "Sväng höger och kör sedan rakt fram länge", "sv"))
        assertEquals("E 6", ManeuverText.short("merge", "slight left", null, null, "E 6;E 20", null, null, "sv"))
        assertTrue(ManeuverText.short("turn", "left", null, "A very very long street name that never ends here", null, null, null, "sv").length <= 32)
    }

    // ---------------------------------------------------------------- T5 road type

    @Test
    fun roadKind() {
        assertEquals(RoadKind.MOTORWAY, ManeuverText.roadKind("motorway_link", null))
        assertEquals(RoadKind.MOTORWAY, ManeuverText.roadKind("trunk", listOf("motorway")))
        assertEquals(RoadKind.PUBLIC, ManeuverText.roadKind("primary", emptyList()))
        assertNull(ManeuverText.roadKind(null, null))
    }

    // ---------------------------------------------------------------- T4 zoom

    @Test
    fun followZoom() {
        val town = FollowCamera.zoom(40.0, 2_000.0)
        val motorway = FollowCamera.zoom(100.0, 5_000.0)
        assertTrue("closer in town", town > motorway)
        assertTrue("never zoomed out to a whole 5 km straight", motorway >= 15.4)
        assertTrue("zooms in before a turn", FollowCamera.zoom(100.0, 100.0) > motorway)
    }
}

class RoundaboutGeometryTest {
    @Test
    fun exitAnglesFollowTheDrivingSide() {
        val g = io.github.lyzio.ajnav.feature.navigation.session.RoundaboutGeometry
        // Right-hand traffic: 90° round = first arm on the right; 180° = straight on; 270° = left.
        org.junit.Assert.assertEquals(90.0, g.arms(90.0, 1, false).exitDeg, 0.01)
        org.junit.Assert.assertEquals(0.0, g.arms(180.0, 2, false).exitDeg, 0.01)
        org.junit.Assert.assertEquals(-90.0, g.arms(270.0, 3, false).exitDeg, 0.01)
        org.junit.Assert.assertEquals(2, g.arms(270.0, 3, false).stubsDeg.size)
        // Left-hand traffic mirrors it.
        org.junit.Assert.assertEquals(-90.0, g.arms(90.0, 1, true).exitDeg, 0.01)
    }
}

class Sweref99Test {
    /** Reference values from PROJ (EPSG:3006 → EPSG:4326). */
    @Test
    fun gridToWgs84() {
        val g = io.github.lyzio.ajnav.feature.navigation.geocoding.Sweref99
        val sthlm = g.toWgs84(6580743.01, 674571.87)
        org.junit.Assert.assertEquals(59.3293, sthlm.latitude, 1e-5)
        org.junit.Assert.assertEquals(18.0686, sthlm.longitude, 1e-5)
        val malmo = g.toWgs84(6167700.22, 377822.76) // E6.01, Malmö (T1)
        org.junit.Assert.assertEquals(55.6398, malmo.latitude, 1e-5)
        org.junit.Assert.assertEquals(13.0589, malmo.longitude, 1e-5)
    }
}
