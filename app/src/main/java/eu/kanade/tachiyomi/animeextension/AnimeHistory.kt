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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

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

internal const val SEASON_KEY = "lembar.season"
internal const val VERSION_KEY = "lembar.version"

// Episode CloudStream yang tersimpan sebelum memo diisi hanya punya musim dan versi di namanya
private val seasonInName = Regex("""^S(\d+) """)
private val versionInName = Regex("""\[(Subbed|Dubbed|None)]$""")

/** Musim episode; yang tanpa keterangan dianggap musim 1, dan musim 0 (spesial) ditaruh paling akhir. */
private val SEpisode.season: Int
    get() {
        val number = (memo[SEASON_KEY] as? JsonPrimitive)?.intOrNull
            ?: seasonInName.find(name)?.groupValues?.get(1)?.toIntOrNull()
            ?: 1
        return if (number == 0) Int.MAX_VALUE else number
    }

/** Sub atau dub, atau null kalau sumbernya tidak membedakan. */
private val SEpisode.version: String?
    get() = (memo[VERSION_KEY] as? JsonPrimitive)?.contentOrNull
        ?: versionInName.find(name)?.groupValues?.get(1)

private fun SEpisode.sameVersionAs(other: SEpisode): Boolean {
    val mine = version
    val theirs = other.version
    return mine == null || theirs == null || mine == theirs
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

    fun previousIndex(): Int? = (index - 1 downTo 0).firstOrNull { comesAfter(episode, episodes[it]) }

    fun nextIndex(): Int? = (index + 1 until episodes.size).firstOrNull { comesAfter(episodes[it], episode) }

    // Tidak pindah antara sub dan dub, dan nomor yang berulang dibedakan lewat musimnya
    private fun comesAfter(later: SEpisode, earlier: SEpisode): Boolean = when {
        !later.sameVersionAs(earlier) -> false
        later.season != earlier.season -> later.season > earlier.season
        else -> episode.episode_number < 0 || later.episode_number > earlier.episode_number
    }
}

/** Sumber biasanya memberi episode terbaru lebih dulu. */
fun watchOrder(episodes: List<SEpisode>): List<SEpisode> {
    val oldestFirst = episodes.reversed()
    if (oldestFirst.any { it.episode_number < 0 }) return oldestFirst
    return oldestFirst.sortedWith(compareBy<SEpisode> { it.season }.thenBy { it.episode_number })
}
