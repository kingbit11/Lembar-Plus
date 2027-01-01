package eu.kanade.tachiyomi.animeextension

import android.content.Context
import eu.kanade.tachiyomi.animesource.model.SEpisode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Memindahkan riwayat, pembaruan, dan progres tonton; episode dicocokkan lewat nomornya. */
object AnimeMigration {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun move(context: Context, from: SavedAnime, to: SavedAnime) {
        val app = context.applicationContext
        scope.launch {
            val old = episodes(app, from)
            val new = episodes(app, to).filter { it.episode_number >= 0 }.associateBy { it.episode_number }
            val names = mutableMapOf<String, String>()
            old.forEach { episode ->
                val match = new[episode.episode_number] ?: return@forEach
                names[episode.name] = match.name
                WatchProgress.copy(app, from.episodeKey(episode), to.episodeKey(match))
            }
            WatchHistory.move(app, from, to, names)
            AnimeUpdates.move(app, from, to)
        }
    }

    // Sumber lama bisa sudah mati; riwayat tetap dipindahkan tanpa progres
    private suspend fun episodes(context: Context, anime: SavedAnime): List<SEpisode> = try {
        AnimeExtensionLoader.httpSource(context, anime.sourceId)
            ?.let { AnimeUpdates.fetch(it, anime) }
            .orEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        emptyList()
    }
}
