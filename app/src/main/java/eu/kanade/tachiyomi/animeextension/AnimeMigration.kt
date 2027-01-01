package eu.kanade.tachiyomi.animeextension

import android.content.Context
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SEpisode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Memindahkan riwayat, pembaruan, progres, dan unduhan; episode dicocokkan lewat nomornya. */
object AnimeMigration {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Bergantian, supaya migrasi massal tidak saling menimpa atau membanjiri server
    private val lock = Mutex()

    fun move(context: Context, from: SavedAnime, to: SavedAnime) {
        val app = context.applicationContext
        scope.launch {
            lock.withLock {
                transfer(app, from, to)
                if (from.seasons && to.seasons) {
                    val new = seasons(app, to)
                    seasons(app, from).forEach { (number, old) ->
                        new[number]?.let { transfer(app, old, it) }
                    }
                }
            }
        }
    }

    private suspend fun transfer(context: Context, from: SavedAnime, to: SavedAnime) {
        val old = episodes(context, from)
        val new = episodes(context, to).filter { it.episode_number >= 0 }.associateBy { it.episode_number }
        val names = mutableMapOf<String, String>()
        old.forEach { episode ->
            val match = new[episode.episode_number] ?: return@forEach
            names[episode.name] = match.name
            WatchProgress.copy(context, from.episodeKey(episode), to.episodeKey(match))
        }
        WatchHistory.move(context, from, to, names)
        AnimeUpdates.move(context, from, to)
        val numbers = old.associate { it.url to it.episode_number }
        withContext(Dispatchers.Main) {
            AnimeDownloads.move(context, from, to) { url, saved ->
                val number = if (saved >= 0) saved else numbers[url]
                number?.let { new[it] }
            }
        }
    }

    // Sumber lama bisa sudah mati; riwayat tetap dipindahkan tanpa progres.
    // Anime bermusim ditangani per musim, karena nomor episodenya berulang.
    private suspend fun episodes(context: Context, anime: SavedAnime): List<SEpisode> {
        if (anime.seasons) return emptyList()
        return try {
            AnimeExtensionLoader.httpSource(context, anime.sourceId)
                ?.let { AnimeUpdates.fetch(it, anime) }
                .orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            emptyList()
        }
    }

    // Hanya musim bernomor, supaya progres tidak tertukar
    private suspend fun seasons(context: Context, anime: SavedAnime): Map<Double, SavedAnime> = try {
        AnimeExtensionLoader.httpSource(context, anime.sourceId)
            ?.getAnimeSeasonUpdate(anime.toSAnime(), emptyList(), false, true)
            ?.seasons
            .orEmpty()
            .filter { it.season_number >= 0 }
            .associate {
                it.season_number to SavedAnime(
                    anime.sourceId,
                    it.url,
                    it.title,
                    it.thumbnail_url,
                    it.fetch_type == FetchType.Seasons,
                    it.memo,
                )
            }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        emptyMap()
    }
}
