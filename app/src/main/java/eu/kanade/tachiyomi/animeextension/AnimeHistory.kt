package eu.kanade.tachiyomi.animeextension

import mihon.app.di.appGraph
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SEpisode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class HistoryEntry(
    val anime: SavedAnime,
    val episodeName: String,
    val watchedAt: Long = 0,
)

/** 100 anime yang terakhir ditonton, terbaru di atas. */
object WatchHistory {
    private var version by mutableIntStateOf(0)

    private fun preferences(context: Context) =
        context.getSharedPreferences("anime_history", Context.MODE_PRIVATE)

    fun refresh() {
        version++
    }

    fun read(context: Context): List<HistoryEntry> {
        version
        return preferences(context).readList("entries")
    }

    fun add(context: Context, entry: HistoryEntry) {
        if (context.appGraph.basePreferences.incognitoMode.get()) return
        val others = read(context).filterNot {
            it.anime.sourceId == entry.anime.sourceId && it.anime.url == entry.anime.url &&
                it.episodeName == entry.episodeName
        }
        write(context, (listOf(entry) + others).take(300))
    }

    fun move(context: Context, from: SavedAnime, to: SavedAnime, names: Map<String, String>) = write(
        context,
        read(context).map {
            if (it.anime.sourceId != from.sourceId || it.anime.url != from.url) return@map it
            it.copy(anime = to, episodeName = names[it.episodeName] ?: it.episodeName)
        },
    )

    fun remove(context: Context, entry: HistoryEntry) = write(context, read(context) - entry)

    fun clear(context: Context) = write(context, emptyList())

    private fun write(context: Context, entries: List<HistoryEntry>) {
        preferences(context).edit().putString("entries", Json.encodeToString(entries)).apply()
        version++
    }
}

/** Episode yang diputar beserta urutan tontonnya (lama ke baru). */
data class PlayQueue(
    // null kalau ekstensinya sudah tidak ada; file unduhan tetap bisa diputar
    val source: AnimeSource?,
    val anime: SavedAnime,
    val episodes: List<SEpisode>,
    var index: Int,
) {
    val episode get() = episodes[index]
    val title get() = "${anime.title} - ${episode.name}"
    val progressKey get() = anime.episodeKey(episode)
    val historyEntry get() = HistoryEntry(anime, episode.name, System.currentTimeMillis())

    fun previousIndex(): Int? {
        val number = episode.episode_number
        return (index - 1 downTo 0).firstOrNull { number < 0 || episodes[it].episode_number < number }
    }

    fun nextIndex(): Int? {
        val number = episode.episode_number
        // Lewati versi lain (sub/dub) dari nomor episode yang sama
        return (index + 1 until episodes.size).firstOrNull { number < 0 || episodes[it].episode_number > number }
    }
}

/** Sumber biasanya memberi episode terbaru lebih dulu. */
fun watchOrder(episodes: List<SEpisode>): List<SEpisode> {
    val oldestFirst = episodes.reversed()
    return if (oldestFirst.all { it.episode_number >= 0 }) oldestFirst.sortedBy { it.episode_number } else oldestFirst
}
