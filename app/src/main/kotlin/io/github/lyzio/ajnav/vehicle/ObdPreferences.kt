package io.github.lyzio.ajnav.vehicle

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.lyzio.ajnav.core.obd.Measurement
import io.github.lyzio.ajnav.core.obd.SavedSetup
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.obdStore by preferencesDataStore(name = "obd")

/** The paired adapter. */
data class SavedAdapter(val address: String, val name: String)

/**
 * Car-link settings, on the phone only: the chosen adapter and, per adapter + car profile, the
 * codes that passed the first-connection check (lock 3). No car data is stored.
 */
@Singleton
class ObdPreferences @Inject constructor(@ApplicationContext private val context: Context) {

    val adapter: Flow<SavedAdapter?> = context.obdStore.data.map { p ->
        val address = p[ADDRESS] ?: return@map null
        SavedAdapter(address, p[NAME] ?: address)
    }

    /** Setups that passed the first check, keyed by "adapter|profile". */
    val setups: Flow<Map<String, SavedSetup>> = context.obdStore.data.map { p ->
        p[SETUPS].orEmpty().mapNotNull(::decode).toMap()
    }

    val batteryPromptDone: Flow<Boolean> = context.obdStore.data.map { it[BATTERY_PROMPT] ?: false }

    suspend fun setAdapter(adapter: SavedAdapter) {
        context.obdStore.edit {
            it[ADDRESS] = adapter.address
            it[NAME] = adapter.name
        }
    }

    /** Forgets the adapter and every check made with it. */
    suspend fun forgetAdapter() {
        context.obdStore.edit { p ->
            val address = p[ADDRESS]
            p.remove(ADDRESS)
            p.remove(NAME)
            if (address != null) p[SETUPS] = p[SETUPS].orEmpty().filterNot { it.startsWith("$address|") }.toSet()
        }
    }

    suspend fun setup(key: String): SavedSetup? = setups.first()[key]

    suspend fun saveSetup(key: String, setup: SavedSetup) {
        context.obdStore.edit { p ->
            p[SETUPS] = p[SETUPS].orEmpty().filterNot { it.startsWith("$key#") }.toSet() + encode(key, setup)
        }
    }

    suspend fun clearSetup(key: String) {
        context.obdStore.edit { p -> p[SETUPS] = p[SETUPS].orEmpty().filterNot { it.startsWith("$key#") }.toSet() }
    }

    suspend fun setBatteryPromptDone() {
        context.obdStore.edit { it[BATTERY_PROMPT] = true }
    }

    // "key#profile#variant#SOC=a_soc,BATTERY_TEMP=a_temp"
    private fun encode(key: String, s: SavedSetup): String =
        "$key#${s.profileId}#${s.variantId}#" + s.commandIds.entries.joinToString(",") { "${it.key.name}=${it.value}" }

    private fun decode(raw: String): Pair<String, SavedSetup>? {
        val parts = raw.split('#')
        if (parts.size != 4) return null
        val ids = parts[3].split(',').mapNotNull { pair ->
            val (m, id) = pair.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
            runCatching { Measurement.valueOf(m) }.getOrNull()?.let { it to id }
        }.toMap()
        return parts[0] to SavedSetup(parts[1], parts[2], ids)
    }

    private companion object {
        val ADDRESS = stringPreferencesKey("adapter_address")
        val NAME = stringPreferencesKey("adapter_name")
        val SETUPS = stringSetPreferencesKey("verified_setups")
        val BATTERY_PROMPT = booleanPreferencesKey("battery_prompt_done")
    }
}
