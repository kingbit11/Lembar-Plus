package eu.kanade.tachiyomi.animeextension

import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.EpisodeResponse
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ShowStatus
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.utils.ExtractorLink
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SAnimeEpisodeUpdate
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Headers
import java.util.concurrent.CopyOnWriteArrayList

/** Satu penyedia CloudStream yang tampil sebagai sumber anime biasa. */
class CloudStreamSource(private val api: MainAPI) : AnimeHttpSource() {

    override val name: String get() = api.name
    override val lang: String get() = api.lang
    override val baseUrl: String get() = api.mainUrl

    // Supaya ID tidak bentrok dengan ekstensi Aniyomi yang namanya sama
    override val versionId = 1000
    override val supportsLatest: Boolean get() = api.hasMainPage && api.mainPage.size > 1

    override fun getAnimeUrl(anime: SAnime): String = anime.url
    override fun getEpisodeUrl(episode: SEpisode): String = episode.url

    override suspend fun getPopularAnime(page: Int): AnimesPage = mainPage(page, api.mainPage)

    override suspend fun getLatestUpdates(page: Int): AnimesPage = mainPage(page, api.mainPage.take(1))

    private suspend fun mainPage(page: Int, sections: List<MainPageData>): AnimesPage = withContext(Dispatchers.IO) {
        if (!api.hasMainPage) return@withContext AnimesPage(emptyList(), false)
        val results = coroutineScope {
            sections.map { section ->
                async {
                    val request = MainPageRequest(section.name, section.data, section.horizontalImages)
                    runCatching { api.getMainPage(page, request) }
                }
            }.awaitAll()
        }
        // Satu bagian yang gagal tidak boleh mengosongkan seluruh halaman
        if (results.all { it.isFailure }) results.firstOrNull()?.getOrThrow()
        val responses = results.mapNotNull { it.getOrNull() }
        val items = responses.flatMap { response -> response.items.flatMap { it.list } }
        AnimesPage(items.distinctBy { it.url }.map { it.toAnime() }, responses.any { it.hasNext })
    }

    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage =
        withContext(Dispatchers.IO) {
            if (query.isBlank()) return@withContext getPopularAnime(page)
            val response = api.search(query, page)
            AnimesPage(response?.items.orEmpty().map { it.toAnime() }, response?.hasNext == true)
        }

    private fun SearchResponse.toAnime(): SAnime = SAnime.create().also {
        it.url = url
        it.title = name
        it.thumbnail_url = posterUrl
    }

    override suspend fun getAnimeEpisodeUpdate(
        anime: SAnime,
        episodes: List<SEpisode>,
        fetchDetails: Boolean,
        fetchEpisodes: Boolean,
    ): SAnimeEpisodeUpdate = withContext(Dispatchers.IO) {
        val response = checkNotNull(api.load(anime.url)) { "Anime tidak bisa dibuka" }
        SAnimeEpisodeUpdate(
            if (fetchDetails) response.toDetails(anime) else anime,
            if (fetchEpisodes) response.toEpisodes() else episodes,
        )
    }

    private fun LoadResponse.toDetails(old: SAnime): SAnime = SAnime.create().also {
        it.url = old.url
        it.title = name
        it.thumbnail_url = posterUrl ?: old.thumbnail_url
        it.description = plot
        it.genre = tags?.joinToString()
        it.status = when ((this as? EpisodeResponse)?.showStatus) {
            ShowStatus.Ongoing -> SAnime.ONGOING
            ShowStatus.Completed -> SAnime.COMPLETED
            else -> SAnime.UNKNOWN
        }
        it.initialized = true
    }

    // Daftar aplikasi dimulai dari episode terbaru, kebalikan dari CloudStream
    private fun LoadResponse.toEpisodes(): List<SEpisode> = when (this) {
        is AnimeLoadResponse -> episodes.entries.flatMap { (dub, list) ->
            val suffix = if (episodes.size > 1) " [${dub.name}]" else ""
            list.toEpisodes(suffix)
        }
        is TvSeriesLoadResponse -> episodes.toEpisodes("")
        is MovieLoadResponse -> listOf(single(dataUrl, "Film"))
        is LiveStreamLoadResponse -> listOf(single(dataUrl, "Siaran langsung"))
        else -> emptyList()
    }

    private fun List<Episode>.toEpisodes(suffix: String): List<SEpisode> = mapIndexed { index, episode ->
        val number = episode.episode ?: (index + 1)
        val season = episode.season?.takeIf { it > 1 }?.let { "S$it " }.orEmpty()
        val title = episode.name?.takeIf { it.isNotBlank() } ?: "Episode $number"
        SEpisode.create().also {
            it.url = episode.data
            it.name = season + title + suffix
            it.episode_number = number.toFloat()
            it.date_upload = episode.date ?: 0L
        }
    }.asReversed()

    private fun single(data: String, title: String) = SEpisode.create().also {
        it.url = data
        it.name = title
        it.episode_number = 1f
    }

    @Deprecated("Use the hoster version instead")
    override suspend fun getVideoList(episode: SEpisode): List<Video> = withContext(Dispatchers.IO) {
        val links = CopyOnWriteArrayList<ExtractorLink>()
        val subtitles = CopyOnWriteArrayList<SubtitleFile>()
        try {
            api.loadLinks(episode.url, false, { subtitles.add(it) }, { links.add(it) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Sebagian server gagal itu biasa; pakai yang sudah terkumpul
            if (links.isEmpty()) throw e
        }
        val tracks = subtitles.map { Track(it.url, it.lang) }
        links.sortedByDescending { it.quality }.map { it.toVideo(tracks) }
    }

    private fun ExtractorLink.toVideo(subtitles: List<Track>): Video {
        val requestHeaders = Headers.Builder()
        getAllHeaders().forEach { (key, value) -> runCatching { requestHeaders.set(key, value) } }
        if (requestHeaders["User-Agent"] == null) requestHeaders.set("User-Agent", USER_AGENT)
        // Pemutar mengenali HLS/DASH dari alamatnya; bagian setelah # tidak dikirim ke server
        val address = when {
            isM3u8 && ".m3u8" !in url -> "$url#.m3u8"
            isDash && ".mpd" !in url -> "$url#.mpd"
            else -> url
        }
        val resolution = quality.takeIf { it in 144..4320 && it != 400 }
        return Video(
            videoUrl = address,
            videoTitle = if (resolution == null) name else "$name ${resolution}p",
            resolution = resolution,
            headers = requestHeaders.build(),
            subtitleTracks = subtitles,
            audioTracks = audioTracks.map { Track(it.url, "Audio") },
            initialized = true,
        )
    }
}
