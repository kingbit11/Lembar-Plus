package eu.kanade.tachiyomi.animeextension

import android.content.Context
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
    fun episodeKey(episode: SEpisode) = episodeKey(episode.url)

    fun episodeKey(episodeUrl: String) = "$sourceId|$url|$episodeUrl"
}

/** Pustaka anime sederhana, disimpan di SharedPreferences. */
class AnimeLibrary(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("anime_library", Context.MODE_PRIVATE)

    // Diturunkan dari penyimpanan supaya ikut berubah setelah Backup dipulihkan
    val entries: List<SavedAnime> by derivedStateOf {
        version
        preferences.readList<SavedAnime>("entries")
    }

    fun contains(sourceId: Long, url: String) = entries.any { it.sourceId == sourceId && it.url == url }

    /** [episodes] diisi kalau daftar episodenya sudah dimuat, supaya tidak diambil dua kali. */
    fun toggle(entry: SavedAnime, episodes: List<SEpisode>? = null) {
        if (contains(entry.sourceId, entry.url)) {
            save(entries.filterNot { it.sourceId == entry.sourceId && it.url == entry.url })
        } else {
            save(entries + entry)
            AnimeUpdates.setBaseline(app, entry, episodes)
        }
    }

    /** Dipakai saat migrasi sumber; posisi di pustaka tetap. */
    fun replace(from: SavedAnime, to: SavedAnime) {
        save(
            entries
                .map { if (it.sourceId == from.sourceId && it.url == from.url) to else it }
                .distinctBy { it.sourceId to it.url },
        )
        AnimeUpdates.setBaseline(app, to, episodes = null)
    }

    private fun save(updated: List<SavedAnime>) {
        preferences.edit().putString("entries", Json.encodeToString(updated)).apply()
        refresh()
    }

    companion object {
        private var version by mutableIntStateOf(0)

        fun refresh() {
            version++
        }
    }
}
