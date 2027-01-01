package eu.kanade.tachiyomi.animeextension

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimeRelation
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SAnimeEpisodeUpdate
import eu.kanade.tachiyomi.animesource.model.SAnimeSeasonUpdate
import eu.kanade.tachiyomi.animesource.model.SEpisode

/** Pengganti ekstensi yang sudah dihapus, supaya episode unduhannya tetap bisa dibuka. */
class MissingAnimeSource(override val id: Long) : AnimeSource {
    override val name = "Ekstensi tidak terpasang"
    override val supportsLatest = false

    override suspend fun getPopularAnime(page: Int): AnimesPage = missing()

    override suspend fun getLatestUpdates(page: Int): AnimesPage = missing()

    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage = missing()

    override suspend fun getAnimeEpisodeUpdate(
        anime: SAnime,
        episodes: List<SEpisode>,
        fetchDetails: Boolean,
        fetchEpisodes: Boolean,
    ): SAnimeEpisodeUpdate = missing()

    override suspend fun getAnimeSeasonUpdate(
        anime: SAnime,
        seasons: List<SAnime>,
        fetchDetails: Boolean,
        fetchSeasons: Boolean,
    ): SAnimeSeasonUpdate = missing()

    override suspend fun getRelatedAnimeList(anime: SAnime): List<AnimeRelation> = missing()

    private fun missing(): Nothing = error("Ekstensi tidak terpasang")
}
