package eu.kanade.tachiyomi.animeextension

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@Serializable
data class SavedAnime(
    val sourceId: Long,
    val url: String,
    val title: String,
    val cover: String? = null,
    val seasons: Boolean = false,
    val memo: JsonObject = JsonObject(emptyMap()),
) {
    fun toSAnime(): SAnime = SAnime.create().also {
        it.url = url
        it.title = title
        it.thumbnail_url = cover
        it.fetch_type = if (seasons) FetchType.Seasons else FetchType.Episodes
        it.memo = memo
    }

    /** Kunci progres tonton dan unduhan satu episode. */
    fun episodeKey(episode: SEpisode) = "$sourceId|$url|${episode.url}"
}

/** Pustaka anime sederhana, disimpan di SharedPreferences. */
class AnimeLibrary(context: Context) {
    private val preferences = context.getSharedPreferences("anime_library", Context.MODE_PRIVATE)

    var entries by mutableStateOf(load())
        private set

    private fun load(): List<SavedAnime> = runCatching {
        Json.decodeFromString<List<SavedAnime>>(preferences.getString("entries", null) ?: "[]")
    }.getOrDefault(emptyList())

    fun contains(sourceId: Long, url: String) = entries.any { it.sourceId == sourceId && it.url == url }

    fun toggle(entry: SavedAnime) {
        entries = if (contains(entry.sourceId, entry.url)) {
            entries.filterNot { it.sourceId == entry.sourceId && it.url == entry.url }
        } else {
            entries + entry
        }
        save()
    }

    /** Dipakai saat migrasi sumber; posisi di pustaka tetap. */
    fun replace(from: SavedAnime, to: SavedAnime) {
        entries = entries
            .map { if (it.sourceId == from.sourceId && it.url == from.url) to else it }
            .distinctBy { it.sourceId to it.url }
        save()
    }

    private fun save() {
        preferences.edit().putString("entries", Json.encodeToString(entries)).apply()
    }
}
