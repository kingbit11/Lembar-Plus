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
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SAnimeEpisodeUpdate
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.CopyOnWriteArrayList

private const val LOAD_LINKS_TIMEOUT_MS = 120_000L
private const val UPDATE_BATCH_MS = 1_000L

/** Satu penyedia CloudStream yang tampil sebagai sumber anime biasa. */
class CloudStreamSource(private val api: MainAPI) : AnimeHttpSource() {

    override val name: String get() = api.name
    override val lang: String get() = api.lang
    override val baseUrl: String get() = api.mainUrl

    // Supaya ID tidak bentrok dengan ekstensi Aniyomi yang namanya sama
    override val versionId = 1000
    override val supportsLatest: Boolean get() = api.hasMainPage && api.mainPage.size > 1

    override val client: OkHttpClient get() = CloudStreamNetwork.mediaClient

    // Sama dengan CloudStream; banyak server gambar menolak User-Agent lain
    override fun headersBuilder(): Headers.Builder = Headers.Builder().add("User-Agent", USER_AGENT)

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
        it.thumbnail_url = poster(posterUrl, posterHeaders)
        if (it.thumbnail_url == null) {
            CloudStreamNetwork.reportPoster(api.name, "plugin tidak memberi alamat sampul")
        }
    }

    private fun poster(url: String?, headers: Map<String, String>?): String? {
        if (url.isNullOrBlank()) return null
        // Alamat tanpa domain akan dikira berkas di perangkat
        val absolute = when {
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> api.mainUrl.trimEnd('/') + url
            else -> url
        }
        absolute.toHttpUrlOrNull()?.let { CloudStreamNetwork.rememberPoster(it.toString(), headers) }
        return absolute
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
        it.thumbnail_url = poster(posterUrl, posterHeaders) ?: old.thumbnail_url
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
            list.toEpisodes(suffix, dub.name)
        }
        is TvSeriesLoadResponse -> episodes.toEpisodes("", version = null)
        is MovieLoadResponse -> listOf(single(dataUrl, "Film"))
        is LiveStreamLoadResponse -> listOf(single(dataUrl, "Siaran langsung"))
        else -> emptyList()
    }

    private fun List<Episode>.toEpisodes(
        suffix: String,
        version: String?,
    ): List<SEpisode> = mapIndexed { index, episode ->
        val number = episode.episode ?: (index + 1)
        val season = episode.season?.takeIf { it > 1 }?.let { "S$it " }.orEmpty()
        // Sebagian plugin memberi judul seri sebagai nama semua episode, tanpa nomornya
        val numbered = Regex("(?i)\\b(episode|eps?)\\.?\\s*0*$number(?!\\d)")
        val title = episode.name?.takeIf { it.isNotBlank() }
            ?.let { if (numbered.containsMatchIn(it)) it else "Ep $number · $it" }
            ?: "Episode $number"
        SEpisode.create().also {
            it.url = episode.data
            it.name = season + title + suffix
            it.episode_number = number.toFloat()
            it.date_upload = episode.date ?: 0L
            it.memo = buildJsonObject {
                episode.season?.let { value -> put(SEASON_KEY, value) }
                version?.let { value -> put(VERSION_KEY, value) }
            }
        }
    }.asReversed()

    private fun single(data: String, title: String) = SEpisode.create().also {
        it.url = data
        it.name = title
        it.episode_number = 1f
    }

    @Deprecated("Use the hoster version instead")
    override suspend fun getVideoList(episode: SEpisode): List<Video> = watchVideoList(episode).lastOrNull().orEmpty()

    /** Daftar video yang bertambah setiap kali plugin menemukan server baru. */
    fun watchVideoList(episode: SEpisode): Flow<List<Video>> = channelFlow {
        val links = CopyOnWriteArrayList<ExtractorLink>()
        val subtitles = CopyOnWriteArrayList<SubtitleFile>()
        fun videos(): List<Video> {
            val tracks = subtitles.map { Track(it.url, it.lang) }
            return links
                // Torrent, DRM, dan daftar potongan belum bisa diputar
                .filter { it !is DrmExtractorLink && it.url.startsWith("http") }
                .sortedByDescending { it.quality }
                .map { it.toVideo(tracks) }
        }

        val updates = Channel<Unit>(Channel.CONFLATED)
        // Dikumpulkan sebentar, supaya subtitle sempat masuk sebelum video pertama diputar
        val sender = launch {
            for (update in updates) {
                delay(UPDATE_BATCH_MS)
                send(videos())
            }
        }
        val started = System.currentTimeMillis()
        var failure: Throwable? = null
        try {
            withTimeoutOrNull(LOAD_LINKS_TIMEOUT_MS) {
                api.loadLinks(episode.url, false, { subtitles.add(it) }) {
                    links.add(it)
                    updates.trySend(Unit)
                }
            }
        } catch (e: Throwable) {
            // Dilempar ulang hanya kalau pencariannya memang dibatalkan, bukan batas waktu plugin sendiri
            ensureActive()
            // Sebagian server gagal itu biasa; pakai yang sudah terkumpul
            failure = e
        }
        sender.cancelAndJoin()

        val found = videos()
        if (found.isEmpty()) {
            val reasons = listOfNotNull(failure?.let { it.message ?: it.javaClass.simpleName }) +
                CloudStreamNetwork.failuresSince(started)
            error(
                "Plugin ${api.name} tidak menemukan video" +
                    if (reasons.isEmpty()) "" else ". Gagal: ${reasons.joinToString("; ")}",
            )
        }
        send(found)
    }.flowOn(Dispatchers.IO)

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
        val host = url.toHttpUrlOrNull()?.host
        val interceptor = runCatching { api.getVideoInterceptor(this) }.getOrNull()
        if (host != null && interceptor != null) CloudStreamNetwork.rememberVideoInterceptor(host, interceptor)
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
