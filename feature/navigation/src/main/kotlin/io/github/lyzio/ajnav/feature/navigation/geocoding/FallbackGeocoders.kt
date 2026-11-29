package io.github.lyzio.ajnav.feature.navigation.geocoding

import android.util.Base64
import android.util.Log
import io.github.lyzio.ajnav.core.model.GeoPoint
import io.github.lyzio.ajnav.core.model.Place
import io.github.lyzio.ajnav.core.security.ApiKey
import io.github.lyzio.ajnav.core.security.ApiKeyRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * T7 (design §4.7 C, decision D32): address search order **Photon → Lantmäteriet → Mapbox**.
 * Photon is asked first. If it finds nothing, Lantmäteriet's official addresses are asked, but only
 * when the user has added their own key and the search is in Sweden; then Mapbox's geocoder
 * (the user's existing Mapbox token; also covers Norway and the rest of the world).
 */
@Singleton
class ChainedGeocodingProvider @Inject constructor(
    private val photon: PhotonGeocodingProvider,
    private val lantmateriet: LantmaterietGeocodingProvider,
    private val mapbox: MapboxGeocodingProvider,
) : GeocodingProvider {

    override suspend fun search(query: String, near: GeoPoint?): List<Place> {
        val first = quietly("Photon") { photon.search(query, near) }
        if (!first.isNullOrEmpty()) return first
        if (lantmateriet.isEnabled() && (near == null || inSweden(near))) {
            quietly("Lantmäteriet") { lantmateriet.search(query, near) }?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        val last = quietly("Mapbox") { mapbox.search(query, near) }
        return when {
            last != null -> last
            first != null -> first // Photon answered (with nothing) and Mapbox failed: "no results"
            else -> error("Search failed. Check your connection.")
        }
    }

    private suspend fun quietly(name: String, block: suspend () -> List<Place>): List<Place>? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "$name search failed: ${e.message}")
        null
    }

    private fun inSweden(p: GeoPoint) = p.latitude in 55.0..69.2 && p.longitude in 10.5..24.3

    private companion object {
        const val TAG = "ajNavSearch"
    }
}

/** Mapbox Geocoding v6 with the user's own Mapbox public token (same token as the map). */
@Singleton
class MapboxGeocodingProvider @Inject constructor(
    private val client: HttpClient,
    private val json: Json,
    private val keys: ApiKeyRepository,
) : GeocodingProvider {

    override suspend fun search(query: String, near: GeoPoint?): List<Place> {
        val token = keys.get(ApiKey.MAPBOX_PUBLIC_TOKEN) ?: return emptyList()
        val response = client.get("https://api.mapbox.com/search/geocode/v6/forward") {
            parameter("q", query)
            parameter("access_token", token)
            parameter("limit", 6)
            parameter("language", Locale.getDefault().language)
            near?.let { parameter("proximity", "${it.longitude},${it.latitude}") }
        }
        if (!response.status.isSuccess()) error("Mapbox search failed (${response.status.value})")
        val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
        return root["features"]?.jsonArray.orEmpty().mapNotNull { f ->
            val obj = f as? JsonObject ?: return@mapNotNull null
            val coords = obj["geometry"]?.jsonObject?.get("coordinates")?.jsonArray ?: return@mapNotNull null
            val lon = coords.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val lat = coords.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val p = obj["properties"]?.jsonObject ?: return@mapNotNull null
            val name = p.str("name") ?: p.str("full_address") ?: return@mapNotNull null
            val address = p.str("place_formatted") ?: p.str("full_address")?.takeIf { it != name }.orEmpty()
            Place(name = name, address = address, point = GeoPoint(lat, lon))
        }
    }
}

/**
 * Lantmäteriet *Belägenhetsadress Direkt* v4.2 (Sweden's official addresses), BYOK, optional.
 * Free-text address search, then the address points. The key is the user's own from
 * Lantmäteriet's API portal: either "consumerKey:consumerSecret" (an access token is fetched) or
 * an access token. Not verified against a live key yet; any error falls through to Mapbox.
 */
@Singleton
class LantmaterietGeocodingProvider @Inject constructor(
    private val client: HttpClient,
    private val json: Json,
    private val keys: ApiKeyRepository,
) : GeocodingProvider {

    private var token: String? = null
    private var tokenExpiresAtMs = 0L

    suspend fun isEnabled(): Boolean = !keys.get(ApiKey.LANTMATERIET_API_KEY).isNullOrBlank()

    override suspend fun search(query: String, near: GeoPoint?): List<Place> {
        val bearer = bearer() ?: return emptyList()
        val refs = client.get("$BASE/referens/fritext") {
            header(HttpHeaders.Authorization, "Bearer $bearer")
            parameter("adress", query)
            parameter("maxHits", 6)
        }
        if (!refs.status.isSuccess()) error("Lantmäteriet search failed (${refs.status.value})")
        val refList = json.parseToJsonElement(refs.bodyAsText()).let { it as? JsonArray ?: (it as? JsonObject)?.values?.firstOrNull { v -> v is JsonArray } as? JsonArray }
            .orEmpty()
        val ids = refList.mapNotNull { (it as? JsonObject)?.str("objektidentitet") }.take(6)
        if (ids.isEmpty()) return emptyList()
        val labels = refList.mapNotNull { r -> (r as? JsonObject)?.let { o -> o.str("objektidentitet")?.let { id -> id to o.str("beteckning") } } }.toMap()

        val details = client.post(BASE) {
            header(HttpHeaders.Authorization, "Bearer $bearer")
            parameter("includeData", "total")
            parameter("srid", 4326)
            contentType(ContentType.Application.Json)
            setBody(JsonArray(ids.map { JsonPrimitive(it) }).toString())
        }
        if (!details.status.isSuccess()) error("Lantmäteriet details failed (${details.status.value})")
        val features = json.parseToJsonElement(details.bodyAsText()).jsonObject["features"]?.jsonArray.orEmpty()
        return features.mapNotNull { f ->
            val obj = f as? JsonObject ?: return@mapNotNull null
            val point = firstPoint(obj) ?: return@mapNotNull null
            val id = obj.str("id") ?: obj["properties"]?.jsonObject?.str("objektidentitet")
            val label = id?.let { labels[it] } ?: describe(obj) ?: return@mapNotNull null
            Place(name = label.substringBefore(',').trim(), address = label.substringAfter(',', "").trim(), point = point)
        }
    }

    private suspend fun bearer(): String? {
        val key = keys.get(ApiKey.LANTMATERIET_API_KEY)?.trim().orEmpty()
        if (key.isEmpty()) return null
        if (!key.contains(':')) return key
        val now = System.currentTimeMillis()
        token?.takeIf { now < tokenExpiresAtMs }?.let { return it }
        val basic = Base64.encodeToString(key.toByteArray(), Base64.NO_WRAP)
        val response = client.submitForm(TOKEN_URL, parameters { append("grant_type", "client_credentials") }) {
            header(HttpHeaders.Authorization, "Basic $basic")
        }
        if (!response.status.isSuccess()) error("Lantmäteriet key rejected (${response.status.value})")
        val body = json.parseToJsonElement(response.bodyAsText()).jsonObject
        val t = body.str("access_token") ?: error("Lantmäteriet sent no access token")
        token = t
        tokenExpiresAtMs = now + ((body["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600L) - 60) * 1000
        return t
    }

    /** The address point: GeoJSON geometry, or the first coordinate pair anywhere in the feature. */
    private fun firstPoint(e: JsonElement): GeoPoint? {
        when (e) {
            is JsonObject -> {
                e["coordinates"]?.let { c ->
                    val arr = c as? JsonArray
                    val a = arr?.getOrNull(0)?.jsonPrimitive?.doubleOrNull
                    val b = arr?.getOrNull(1)?.jsonPrimitive?.doubleOrNull
                    if (a != null && b != null) return toPoint(a, b)
                }
                e.values.forEach { v -> firstPoint(v)?.let { return it } }
            }
            is JsonArray -> e.forEach { v -> firstPoint(v)?.let { return it } }
            else -> Unit
        }
        return null
    }

    /** WGS84 (lon, lat) or SWEREF 99 TM (northing, easting) if the numbers are grid metres. */
    private fun toPoint(a: Double, b: Double): GeoPoint? = when {
        a in 10.0..25.0 && b in 55.0..70.0 -> GeoPoint(b, a)
        a in 55.0..70.0 && b in 10.0..25.0 -> GeoPoint(a, b)
        a > 6_000_000 && b in 200_000.0..1_000_000.0 -> Sweref99.toWgs84(a, b)
        b > 6_000_000 && a in 200_000.0..1_000_000.0 -> Sweref99.toWgs84(b, a)
        else -> null
    }

    private fun describe(obj: JsonObject): String? {
        val p = obj["properties"]?.jsonObject ?: return null
        return p.str("beteckning") ?: p.str("adressbeteckning")
    }

    private companion object {
        const val BASE = "https://api.lantmateriet.se/distribution/produkter/belagenhetsadress/v4.2"
        const val TOKEN_URL = "https://apimanager.lantmateriet.se/oauth2/token"
    }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
