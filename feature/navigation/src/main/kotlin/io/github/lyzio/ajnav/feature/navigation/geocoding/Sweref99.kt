package io.github.lyzio.ajnav.feature.navigation.geocoding

import io.github.lyzio.ajnav.core.model.GeoPoint
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.sin
import kotlin.math.sinh

/**
 * SWEREF 99 TM (EPSG:3006, Lantmäteriet's default grid) to WGS84, with Lantmäteriet's published
 * Gauss–Krüger formulas. Used when the Lantmäteriet address service answers in grid coordinates.
 */
object Sweref99 {
    private const val AXIS = 6378137.0
    private const val FLATTENING = 1.0 / 298.257222101
    private const val CENTRAL_MERIDIAN = 15.0
    private const val SCALE = 0.9996
    private const val FALSE_EASTING = 500000.0

    fun toWgs84(northing: Double, easting: Double): GeoPoint {
        val e2 = FLATTENING * (2.0 - FLATTENING)
        val n = FLATTENING / (2.0 - FLATTENING)
        val aRoof = AXIS / (1.0 + n) * (1.0 + n * n / 4.0 + n * n * n * n / 64.0)
        val d1 = n / 2.0 - 2.0 * n * n / 3.0 + 37.0 * n * n * n / 96.0 - n * n * n * n / 360.0
        val d2 = n * n / 48.0 + n * n * n / 15.0 - 437.0 * n * n * n * n / 1440.0
        val d3 = 17.0 * n * n * n / 480.0 - 37.0 * n * n * n * n / 840.0
        val d4 = 4397.0 * n * n * n * n / 161280.0
        val aStar = e2 + e2 * e2 + e2 * e2 * e2 + e2 * e2 * e2 * e2
        val bStar = -(7.0 * e2 * e2 + 17.0 * e2 * e2 * e2 + 30.0 * e2 * e2 * e2 * e2) / 6.0
        val cStar = (224.0 * e2 * e2 * e2 + 889.0 * e2 * e2 * e2 * e2) / 120.0
        val dStar = -(4279.0 * e2 * e2 * e2 * e2) / 1260.0

        val xi = northing / (SCALE * aRoof)
        val eta = (easting - FALSE_EASTING) / (SCALE * aRoof)
        val xiPrim = xi -
            d1 * sin(2 * xi) * cosh(2 * eta) - d2 * sin(4 * xi) * cosh(4 * eta) -
            d3 * sin(6 * xi) * cosh(6 * eta) - d4 * sin(8 * xi) * cosh(8 * eta)
        val etaPrim = eta -
            d1 * cos(2 * xi) * sinh(2 * eta) - d2 * cos(4 * xi) * sinh(4 * eta) -
            d3 * cos(6 * xi) * sinh(6 * eta) - d4 * cos(8 * xi) * sinh(8 * eta)
        val phiStar = asin(sin(xiPrim) / cosh(etaPrim))
        val deltaLambda = atan(sinh(etaPrim) / cos(xiPrim))
        val s = sin(phiStar)
        val lat = phiStar + s * cos(phiStar) * (aStar + bStar * s * s + cStar * s * s * s * s + dStar * s * s * s * s * s * s)
        return GeoPoint(Math.toDegrees(lat), CENTRAL_MERIDIAN + Math.toDegrees(deltaLambda))
    }
}
