package io.github.lyzio.ajnav.feature.charging.nobil

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.lyzio.ajnav.feature.charging.cache.ChargingDatabase
import io.github.lyzio.ajnav.feature.charging.cache.NobilStationEntity
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val Context.nobilStore by preferencesDataStore(name = "nobil")

/**
 * NOBIL station data for Sweden and Norway (design §4.4 C). The app never calls NOBIL and needs no
 * NOBIL key: it downloads the monthly file the GitHub job publishes on the `data` branch. It checks
 * at most once a day (a small meta file) and downloads the stations only when they changed. The
 * stations live in Room, so they work offline. Nothing about the user is sent.
 */
@Singleton
class NobilCacheRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: HttpClient,
    private val json: Json,
    private val db: ChargingDatabase,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var refreshJob: Job? = null

    /** Date of the NOBIL data on the phone (e.g. "2026-12-02"), or null before the first download. */
    val dataDate: Flow<String?> = context.nobilStore.data.map { it[DATA_DATE] }

    /** Starts a background check if one is due (app start). */
    fun refreshInBackground() {
        if (refreshJob?.isActive == true) return
        refreshJob = scope.launch { refreshIfDue() }
    }

    /** Waits for a running or due check, at most [timeoutMs] (route planning). */
    suspend fun awaitFresh(timeoutMs: Long = 20_000) {
        refreshInBackground()
        withTimeoutOrNull(timeoutMs) { refreshJob?.join() }
    }

    suspend fun inBox(minLat: Double, maxLat: Double, minLon: Double, maxLon: Double): List<NobilStation> =
        db.nobil().inBox(minLat, maxLat, minLon, maxLon).map { it.toStation() }

    private suspend fun refreshIfDue() = mutex.withLock {
        val prefs = context.nobilStore.data.first()
        val now = System.currentTimeMillis()
        val last = prefs[LAST_CHECK] ?: 0L
        val haveData = prefs[SHA] != null && db.nobil().count() > 0
        if (haveData && now - last < CHECK_EVERY_MS) return@withLock
        try {
            val metaResponse = client.get(META_URL) { header(HttpHeaders.UserAgent, USER_AGENT) }
            if (!metaResponse.status.isSuccess()) error("meta HTTP ${metaResponse.status.value}")
            val meta = json.parseToJsonElement(metaResponse.bodyAsText()).jsonObject
            val sha = meta["sha256"]?.jsonPrimitive?.contentOrNull ?: error("meta without sha256")
            if (haveData && sha == prefs[SHA]) {
                context.nobilStore.edit { it[LAST_CHECK] = now }
                return@withLock
            }
            val response = client.get(STATIONS_URL) { header(HttpHeaders.UserAgent, USER_AGENT) }
            if (!response.status.isSuccess()) error("stations HTTP ${response.status.value}")
            val gz = response.readRawBytes()
            if (sha256(gz) != sha) error("checksum mismatch")
            val parsed = withContext(Dispatchers.Default) {
                val text = GZIPInputStream(gz.inputStream()).bufferedReader(Charsets.UTF_8).use { it.readText() }
                NobilFileParser.parse(json, text)
            }
            if (parsed.stations.isEmpty()) error("empty file")
            db.withTransaction {
                db.nobil().clear()
                parsed.stations.chunked(500).forEach { chunk -> db.nobil().insert(chunk.map(NobilStationEntity::from)) }
            }
            context.nobilStore.edit {
                it[SHA] = sha
                it[DATA_DATE] = parsed.generated
                it[LAST_CHECK] = now
            }
            Log.i(TAG, "NOBIL data ${parsed.generated}: ${parsed.stations.size} stations")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Keep whatever is on the phone; try again at the next route or app start.
            Log.w(TAG, "NOBIL update skipped: ${e.message}")
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "ajNavNobil"
        const val BASE = "https://raw.githubusercontent.com/lyzio/ajNav-Open/data/nobil"
        const val META_URL = "$BASE/meta.json"
        const val STATIONS_URL = "$BASE/stations.json.gz"
        const val USER_AGENT = "ajNav/0.4 (+https://github.com/lyzio/ajNav-Open)"
        const val CHECK_EVERY_MS = 24L * 3600 * 1000
        val SHA = stringPreferencesKey("sha256")
        val DATA_DATE = stringPreferencesKey("data_date")
        val LAST_CHECK = longPreferencesKey("last_check_ms")
    }
}
