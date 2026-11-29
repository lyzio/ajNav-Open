package io.github.lyzio.ajnav.feature.navigation.session

/** Road type of the next road, for the banner colour (T5, Swedish signs). */
enum class RoadKind {
    /** Motorway or clearway (motorväg / motortrafikled): green banner. */
    MOTORWAY,
    /** Any other public road: blue banner. */
    PUBLIC,
}

/**
 * Short turn-banner texts (T2, design §4.7 C). The voice keeps Mapbox's full sentence; the banner
 * gets "3:e avfarten · Centrum", a road name ("Inre Ringvägen"), a destination ("mot Lund"), or
 * the short manoeuvre ("Sväng höger") when nothing else is known. Pure Kotlin, unit tested.
 */
object ManeuverText {

    private val ROUNDABOUT = setOf("roundabout", "rotary", "roundabout turn", "exit roundabout", "exit rotary")

    fun isRoundabout(type: String?) = type in ROUNDABOUT

    /**
     * @param exit the roundabout exit number (1 = first exit), if known
     * @param roadName the name of the road after the manoeuvre
     * @param ref road number(s) after the manoeuvre, e.g. "E 6;E 20"
     * @param destinations signposted destinations, e.g. "Lund, Malmö"
     * @param bannerText Mapbox's own banner text, used if it is already short
     */
    fun short(
        type: String?,
        modifier: String?,
        exit: Int?,
        roadName: String?,
        ref: String?,
        destinations: String?,
        bannerText: String?,
        languageTag: String?,
    ): String {
        val sv = languageTag?.lowercase()?.startsWith("sv") != false
        val target = target(roadName, ref, destinations, bannerText, sv)
        if (isRoundabout(type) && exit != null && exit > 0) {
            val exitText = if (sv) "${exit}:${swedishOrdinalEnding(exit)} avfarten" else "${englishOrdinal(exit)} exit"
            return if (target != null) "$exitText · $target" else exitText
        }
        if (type == "arrive") return bannerText?.takeIf { it.length <= MAX } ?: if (sv) "Framme" else "Arrive"
        return target ?: manoeuvre(type, modifier, sv)
    }

    private fun target(roadName: String?, ref: String?, destinations: String?, bannerText: String?, sv: Boolean): String? {
        roadName?.trim()?.takeIf { it.isNotEmpty() }?.let { return clip(it) }
        destinations?.split(',', ';')?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }?.let { d ->
            // Destinations can start with refs ("E 6: Lund"); keep the place name.
            val place = d.substringAfter(':').trim().ifEmpty { d }
            return clip(if (sv) "mot $place" else "towards $place")
        }
        ref?.split(';')?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }?.let { return clip(it) }
        return bannerText?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX && !looksLikeSentence(it) }
    }

    /** Mapbox sometimes puts a whole sentence in the banner ("Kör in i rondellen och …"). */
    private fun looksLikeSentence(s: String) = s.split(' ').size > 4

    private fun clip(s: String) = if (s.length <= MAX) s else s.take(MAX - 1).trimEnd() + "."

    fun manoeuvre(type: String?, modifier: String?, sv: Boolean): String = when {
        isRoundabout(type) -> if (sv) "I rondellen" else "At the roundabout"
        type == "merge" -> if (sv) "Byt fil" else "Merge"
        type == "off ramp" -> if (sv) "Ta avfarten" else "Take the exit"
        type == "on ramp" -> if (sv) "Kör upp på påfarten" else "Take the ramp"
        type == "fork" -> side(modifier, sv, if (sv) "Håll" else "Keep")
        modifier == "uturn" -> if (sv) "Gör en U-sväng" else "Make a U-turn"
        modifier == "straight" || modifier == null -> if (sv) "Kör rakt fram" else "Continue"
        modifier.startsWith("slight") -> side(modifier, sv, if (sv) "Håll" else "Keep")
        modifier.startsWith("sharp") -> (if (sv) "Sväng skarpt " else "Turn sharp ") + dir(modifier, sv)
        else -> (if (sv) "Sväng " else "Turn ") + dir(modifier, sv)
    }

    private fun side(modifier: String?, sv: Boolean, verb: String) = "$verb ${dir(modifier, sv)}"

    private fun dir(modifier: String?, sv: Boolean) = when {
        modifier?.contains("left") == true -> if (sv) "vänster" else "left"
        modifier?.contains("right") == true -> if (sv) "höger" else "right"
        else -> if (sv) "rakt fram" else "straight"
    }

    /** "1:a", "2:a", "3:e" … "21:a", "11:e", "12:e". */
    fun swedishOrdinalEnding(n: Int): String {
        val lastTwo = n % 100
        return if ((n % 10 == 1 || n % 10 == 2) && lastTwo != 11 && lastTwo != 12) "a" else "e"
    }

    fun englishOrdinal(n: Int): String {
        val suffix = when {
            n % 100 in 11..13 -> "th"
            n % 10 == 1 -> "st"
            n % 10 == 2 -> "nd"
            n % 10 == 3 -> "rd"
            else -> "th"
        }
        return "$n$suffix"
    }

    /**
     * T5: road type from Mapbox's data for the road after the manoeuvre ([roadClass] from
     * mapbox_streets_v8, [classes] from the intersection). Null when Mapbox gives nothing.
     */
    fun roadKind(roadClass: String?, classes: List<String>?): RoadKind? {
        if (classes?.contains("motorway") == true) return RoadKind.MOTORWAY
        return when (roadClass) {
            null -> null
            "motorway", "motorway_link" -> RoadKind.MOTORWAY
            "service", "track", "path", "pedestrian", "ferry" -> null
            else -> RoadKind.PUBLIC
        }
    }

    private const val MAX = 32
}

/**
 * T4: closer, speed-based zoom while driving (design §4.7 C). Close in town, a little further out
 * at speed, closer again before a turn. At 80–100 km/h with the 45° tilt this shows roughly the
 * next 1–1.5 km rather than the whole stretch to the next turn.
 */
object FollowCamera {
    const val PITCH = 45.0
    private const val TOWN_ZOOM = 17.0
    private const val MOTORWAY_ZOOM = 15.4

    fun zoom(speedKmh: Double?, distanceToManeuverM: Double?): Double {
        val v = (speedKmh ?: 0.0).coerceIn(0.0, 130.0)
        // 17.0 up to 30 km/h, then linearly down to 15.4 at 110 km/h.
        var z = when {
            v <= 30 -> TOWN_ZOOM
            v >= 110 -> MOTORWAY_ZOOM
            else -> TOWN_ZOOM - (v - 30) / 80 * (TOWN_ZOOM - MOTORWAY_ZOOM)
        }
        // Zoom in before a manoeuvre: from 600 m out, up to 17.2 at the turn.
        val d = distanceToManeuverM
        if (d != null && d < 600) {
            val near = 17.2 - d / 600 * 0.8
            if (near > z) z = near
        }
        return z.coerceIn(MOTORWAY_ZOOM, 17.5)
    }
}

/**
 * T3: where the arms of the roundabout icon go. The car enters from the bottom. Angles are
 * clockwise from "up" (0 = straight ahead, 90 = right, -90 = left). Mapbox's [degrees] is how far
 * round the roundabout the exit is (180 = straight on); traffic goes anticlockwise when driving on
 * the right, clockwise when driving on the left. Exits passed before ours are drawn as short stubs,
 * spread evenly, since Mapbox gives only our exit's angle.
 */
object RoundaboutGeometry {
    data class Arms(val exitDeg: Double, val stubsDeg: List<Double>)

    fun arms(degrees: Double, exit: Int?, leftHand: Boolean): Arms {
        val d = degrees.coerceIn(1.0, 359.0)
        fun at(travel: Double) = normalise(if (leftHand) 180.0 + travel else 180.0 - travel)
        val n = exit?.coerceIn(1, 8) ?: 1
        val stubs = (1 until n).map { i -> at(d * i / n) }
        return Arms(at(d), stubs)
    }

    private fun normalise(a: Double): Double {
        var x = a % 360
        if (x > 180) x -= 360
        if (x <= -180) x += 360
        return x
    }
}
