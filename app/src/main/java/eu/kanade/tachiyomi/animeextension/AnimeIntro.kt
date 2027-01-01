package eu.kanade.tachiyomi.animeextension

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.TimeStamp
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.jsonMime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap

private val introName = Regex("""\b(op|opening|intro)\b""", RegexOption.IGNORE_CASE)

internal fun TimeStamp.isIntro() = when (type) {
    ChapterType.Opening, ChapterType.MixedOp, ChapterType.Recap -> true
    ChapterType.Ending -> false
    ChapterType.Other -> introName.containsMatchIn(name)
}

internal operator fun TimeStamp.contains(position: Long) = position >= start * 1000 && position < end * 1000

private val titleNoise = Regex(
    """\[[^\]]*\]|\((?:tv|sub|subbed|dub|dubbed)\)|\b(?:sub(?:title)?\s*indo(?:nesia)?|batch|nonton|streaming)\b""",
    RegexOption.IGNORE_CASE,
)
private val spaces = Regex("""\s+""")

// Situs sering menambahkan keterangan di judul, yang membuat pencarian AniList meleset
private fun searchTitle(title: String) = title
    .replace(titleNoise, " ")
    .replace(spaces, " ")
    .trim(' ', '-', '|', ':')

private val numberInName = Regex("""\b(?:episode|eps?)\s*\.?\s*(\d+)(?![.,]?\d)""", RegexOption.IGNORE_CASE)

/** Nomor episode bulat, atau null kalau tidak diketahui (termasuk episode sisipan seperti 12.5). */
internal fun SEpisode.wholeNumber(): Int? {
    if (episode_number < 1) return numberInName.find(name)?.groupValues?.get(1)?.toIntOrNull()
    val whole = episode_number.toInt()
    return whole.takeIf { it.toFloat() == episode_number }
}

@Serializable
private class AniListResponse(val data: AniListData)

@Serializable
private class AniListData(@SerialName("Media") val media: AniListMedia?)

@Serializable
private class AniListMedia(val idMal: Int?)

@Serializable
private class AniSkipResponse(val results: List<AniSkipResult>)

@Serializable
private class AniSkipResult(val interval: AniSkipInterval)

@Serializable
private class AniSkipInterval(val startTime: Double, val endTime: Double)

private val introJson = Json { ignoreUnknownKeys = true }
private val malIds = ConcurrentHashMap<String, Int>()

/** AniSkip memakai ID MyAnimeList, jadi judulnya dicocokkan dulu lewat AniList. */
private suspend fun malId(client: OkHttpClient, title: String): Int? {
    malIds[title]?.let { return it }
    val query = buildJsonObject {
        put("query", "query (\$search: String) { Media(search: \$search, type: ANIME) { idMal } }")
        putJsonObject("variables") { put("search", title) }
    }
    val request = POST("https://graphql.anilist.co", body = query.toString().toRequestBody(jsonMime))
    val body = client.newCall(request).awaitSuccess().use { it.body.string() }
    val id = introJson.decodeFromString<AniListResponse>(body).data.media?.idMal
    if (id != null) malIds[title] = id
    return id
}

/**
 * Waktu intro kiriman penonton di AniSkip, untuk video yang ekstensinya tidak memberi waktu.
 * Judul anime dikirim ke AniList, lalu nomor dan durasi episode ke AniSkip.
 */
internal suspend fun communityIntro(
    client: OkHttpClient,
    title: String,
    episode: Int,
    durationMs: Long,
): List<TimeStamp> = withContext(Dispatchers.IO) {
    val id = malId(client, searchTitle(title)) ?: return@withContext emptyList()
    val seconds = durationMs / 1000
    val url = "https://api.aniskip.com/v2/skip-times/$id/$episode?types[]=op&episodeLength=$seconds"
    client.newCall(GET(url)).await().use { response ->
        // 404 berarti belum ada yang mengirim waktu untuk episode ini
        if (!response.isSuccessful) return@use emptyList()
        introJson.decodeFromString<AniSkipResponse>(response.body.string()).results.map {
            TimeStamp(it.interval.startTime, it.interval.endTime, "Intro", ChapterType.Opening)
        }
    }
}
