package eu.kanade.tachiyomi.animeextension

import android.content.SharedPreferences
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.serializer
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

internal val animeJson = Json { ignoreUnknownKeys = true }

/**
 * Daftar JSON di [key]. Kalau rusak, teks aslinya disalin dulu karena penyimpanan berikutnya menimpanya,
 * lalu entri yang masih terbaca tetap dipakai.
 */
internal inline fun <reified T> SharedPreferences.readList(key: String): List<T> = readList(key, serializer<T>())

internal fun <T> SharedPreferences.readList(key: String, item: KSerializer<T>): List<T> {
    val raw = getString(key, null) ?: return emptyList()
    return try {
        animeJson.decodeFromString(ListSerializer(item), raw)
    } catch (e: IllegalArgumentException) {
        logcat(LogPriority.ERROR, e) { "Data anime rusak: $key" }
        edit().putString("rusak|$key|${raw.hashCode()}", raw).apply()
        salvageList(raw, item)
    }
}

private fun <T> SharedPreferences.salvageList(raw: String, item: KSerializer<T>): List<T> {
    val elements = try {
        animeJson.parseToJsonElement(raw).jsonArray
    } catch (e: IllegalArgumentException) {
        logcat(LogPriority.ERROR, e) { "Data anime tidak bisa diurai sama sekali" }
        return emptyList()
    }
    return elements.mapNotNull { element ->
        try {
            animeJson.decodeFromJsonElement(item, element)
        } catch (e: IllegalArgumentException) {
            logcat(LogPriority.WARN, e) { "Satu entri anime dilewati" }
            null
        }
    }
}
