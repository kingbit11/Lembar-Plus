package eu.kanade.tachiyomi.animeextension

import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineScope
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.media3.common.MimeTypes
import androidx.core.net.toUri
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class VideoOption(val label: String, val video: Video)

/** Ekstensi lib 16+ membagi video per hoster; ekstensi lama langsung memberi daftar video. */
private fun AnimeHttpSource.usesHosters(): Boolean {
    var type: Class<*>? = javaClass
    while (type != null && type != AnimeHttpSource::class.java && type != ParsedAnimeHttpSource::class.java) {
        if (type.declaredMethods.any { it.name in listOf("getHosterList", "hosterListRequest", "hosterListParse") }) {
            return true
        }
        type = type.superclass
    }
    return false
}

private const val CACHE_MS = 5 * 60_000L
private val videoCache = ConcurrentHashMap<String, Pair<Long, List<VideoOption>>>()

private fun cacheKey(source: AnimeSource, episode: SEpisode) = "${source.id}|${episode.url}"

private fun cached(source: AnimeSource, episode: SEpisode): List<VideoOption>? =
    videoCache[cacheKey(source, episode)]
        ?.takeIf { System.currentTimeMillis() - it.first < CACHE_MS }
        ?.second

fun clearVideoCache() {
    videoCache.clear()
    loading.clear()
}

private data class Progress(
    val videos: List<VideoOption> = emptyList(),
    val done: Boolean = false,
    val error: Throwable? = null,
)

private val loadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val loading = ConcurrentHashMap<String, StateFlow<Progress>>()

/** Membuang link yang gagal, termasuk salinan halamannya di cache HTTP, agar percobaan berikutnya mengambil baru. */
suspend fun forgetVideos(source: AnimeSource, episode: SEpisode) {
    videoCache.remove(cacheKey(source, episode))
    loading.remove(cacheKey(source, episode))
    withContext(Dispatchers.IO) {
        runCatching { (source as? AnimeHttpSource)?.client?.cache?.evictAll() }
    }
}

/**
 * Daftar video, dikirim bertahap setiap kali satu server selesai menjawab.
 * Kalau ekstensinya kosong atau error, aplikasi mencari sendiri lewat [MirrorResolver].
 */
private fun videoFlow(source: AnimeSource, episode: SEpisode): Flow<List<VideoOption>> = channelFlow {
    var found = false
    var failure: Throwable? = null
    try {
        extensionVideos(source, episode) {
            if (it.isNotEmpty()) {
                found = true
                send(it)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        failure = e
    }
    if (found) return@channelFlow

    if (source is AnimeHttpSource && source !is CloudStreamSource && MirrorResolver(source).load(episode) { send(it) }) return@channelFlow
    failure?.let { throw it }
}.flowOn(Dispatchers.IO)

/** Video menurut ekstensinya sendiri. */
@Suppress("DEPRECATION")
private suspend fun extensionVideos(
    source: AnimeSource,
    episode: SEpisode,
    emit: suspend (List<VideoOption>) -> Unit,
) {
    if (source is CloudStreamSource) {
        source.watchVideoList(episode).collect { videos -> emit(videos.map { VideoOption(it.videoTitle, it) }) }
        return
    }
    if (source !is AnimeHttpSource || !source.usesHosters()) {
        val videos = source.getVideoList(episode)
        val sorted = if (source is AnimeHttpSource) with(source) { videos.sortVideos() } else videos
        emit(sorted.map { VideoOption(it.videoTitle, it) }.sortedByDescending { it.video.preferred })
        return
    }

    val hosters = with(source) { source.getHosterList(episode).sortHosters() }
    val done = arrayOfNulls<List<VideoOption>>(hosters.size)
    var failure: Throwable? = null
    // Semua server ditanya bersamaan, bukan satu per satu
    coroutineScope {
        hosters.forEachIndexed { index, hoster ->
            launch {
                try {
                    val videos = hoster.videoList ?: source.getVideoList(hoster)
                    val prefix = hoster.hosterName.takeUnless { it == Hoster.NO_HOSTER_LIST }?.let { "$it - " }.orEmpty()
                    done[index] = with(source) { videos.sortVideos() }.map { VideoOption(prefix + it.videoTitle, it) }
                    emit(done.filterNotNull().flatten().sortedByDescending { it.video.preferred })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    failure = e
                }
            }
        }
    }
    if (done.all { it.isNullOrEmpty() }) failure?.let { throw it }
}

/** Satu pencarian per episode, dipakai bersama, dan tetap jalan walau pemanggilnya sudah selesai. */
private fun progress(source: AnimeSource, episode: SEpisode): StateFlow<Progress> {
    cached(source, episode)?.let { return MutableStateFlow(Progress(it, done = true)) }
    val key = cacheKey(source, episode)
    return loading.computeIfAbsent(key) {
        val state = MutableStateFlow(Progress())
        loadScope.launch {
            try {
                videoFlow(source, episode).collect { state.value = Progress(it) }
                val videos = state.value.videos
                if (videos.isNotEmpty() && loading[key] === state) {
                    videoCache[key] = System.currentTimeMillis() to videos
                }
                state.value = Progress(videos, done = true)
            } catch (e: Throwable) {
                val error = if (e is CancellationException) IllegalStateException(e.message) else e
                state.value = Progress(state.value.videos, done = true, error = error)
            } finally {
                loading.remove(key, state)
            }
        }
        state
    }
}

/** Daftar video yang terus bertambah; nilai terakhir adalah daftar lengkap. */
@OptIn(ExperimentalCoroutinesApi::class)
fun watchVideos(source: AnimeSource, episode: SEpisode): Flow<List<VideoOption>> =
    progress(source, episode).transformWhile {
        if (it.videos.isNotEmpty()) emit(it.videos)
        if (it.done && it.videos.isEmpty()) it.error?.let { error -> throw error }
        !it.done
    }

/** Daftar lengkap dari semua server. */
suspend fun loadVideos(source: AnimeSource, episode: SEpisode): List<VideoOption> =
    watchVideos(source, episode).lastOrNull().orEmpty()

private suspend fun tryResolve(
    source: AnimeSource,
    options: List<VideoOption>,
    accept: (Video) -> Boolean,
): Pair<Pair<Video, String>?, Throwable?> {
    var failure: Throwable? = null
    for (option in options) {
        val video = try {
            resolveVideo(source, option.video)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failure = e
            continue
        }
        if (accept(video)) return (video to option.label) to null
    }
    return null to failure
}

/**
 * Pakai server yang menjawab paling dulu; semua server baru ditunggu kalau itu gagal.
 * null berarti videonya ada tetapi semuanya ditolak [accept]. Kegagalan lain dilempar apa adanya.
 */
suspend fun fastVideo(source: AnimeSource, episode: SEpisode, accept: (Video) -> Boolean): Pair<Video, String>? {
    cached(source, episode)?.let { saved ->
        val (found, failure) = tryResolve(source, saved, accept)
        if (found != null) return found
        if (failure == null) return null
        // Link tersimpan sudah tidak berlaku, cari ulang
        forgetVideos(source, episode)
    }
    val first = watchVideos(source, episode).firstOrNull().orEmpty()
    check(first.isNotEmpty()) { "Sumber tidak memberikan video untuk episode ini" }
    tryResolve(source, first, accept).first?.let { return it }

    val (found, failure) = tryResolve(source, loadVideos(source, episode), accept)
    if (found != null) return found
    failure?.let {
        forgetVideos(source, episode)
        throw it
    }
    return null
}

/**
 * Subtitle sering baru ditemukan setelah video pertama, jadi pencarian ditunggu sampai selesai.
 * Mengembalikan [video] itu sendiri kalau tidak ada tambahan.
 */
suspend fun completeSubtitles(source: AnimeSource, episode: SEpisode, video: Video, label: String): Video {
    val options = try {
        loadVideos(source, episode)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        return video
    }
    val match = options.firstOrNull { it.video.videoUrl == video.videoUrl }
        ?: options.firstOrNull { it.label == label }
        ?: return video
    val subtitles = (video.subtitleTracks + match.video.subtitleTracks).distinctBy { it.url }
    if (subtitles.size == video.subtitleTracks.size) return video
    return video.copy(subtitleTracks = subtitles)
}

private val indonesianName = Regex("""\b(id|ind|indo|indonesia|indonesian)\b""", RegexOption.IGNORE_CASE)
private val englishName = Regex("""\b(en|eng|english|inggris)\b""", RegexOption.IGNORE_CASE)

/** Kode bahasa dari nama subtitle yang bebas bentuk, misalnya "Bahasa Indonesia". */
fun subtitleLanguage(name: String): String? = when {
    indonesianName.containsMatchIn(name) -> "id"
    englishName.containsMatchIn(name) -> "en"
    else -> null
}

/** Subtitle yang dinyalakan sendiri: Indonesia, lalu Inggris, lalu yang pertama. */
fun List<Track>.defaultSubtitle(): Track? =
    firstOrNull { subtitleLanguage(it.lang) == "id" }
        ?: firstOrNull { subtitleLanguage(it.lang) == "en" }
        ?: firstOrNull()

/** Jenis HLS/DASH menurut alamatnya; null untuk file biasa. */
internal fun streamMime(url: String): String? = when {
    ".m3u8" in url -> MimeTypes.APPLICATION_M3U8
    ".mpd" in url -> MimeTypes.APPLICATION_MPD
    else -> null
}

fun Video.isDirectFile(): Boolean =
    videoUrl.startsWith("http") && ".m3u8" !in videoUrl && ".mpd" !in videoUrl && !usesHttpServer()

/** Melengkapi alamat video tepat sebelum diputar. */
@Suppress("DEPRECATION")
suspend fun resolveVideo(source: AnimeSource, video: Video): Video = withContext(Dispatchers.IO) {
    if (source !is AnimeHttpSource) return@withContext video
    if (video.videoUrl == "null") video.videoUrl = source.getVideoUrl(video)
    val resolved = if (video.initialized) video else source.resolveVideo(video)
    checkNotNull(resolved?.takeIf { it.videoUrl.isNotEmpty() }) { "Alamat video kosong" }
}

fun playExternal(context: Context, source: AnimeSource, video: Video, title: String) {
    check(!video.usesHttpServer()) { "Video ini butuh server lokal, belum didukung" }
    val headers = video.headers ?: (source as? AnimeHttpSource)?.headers
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(video.videoUrl.toUri(), "video/*")
        putExtra("title", title)
        putExtra("secure_uri", true)
        if (headers != null) {
            putExtra("headers", headers.flatMap { listOf(it.first, it.second) }.toTypedArray())
        }
        if (video.subtitleTracks.isNotEmpty()) {
            val subs = video.subtitleTracks.map { it.url.toUri() }.toTypedArray()
            putExtra("subs", subs)
            putExtra("subs.name", video.subtitleTracks.map { it.lang }.toTypedArray())
            video.subtitleTracks.defaultSubtitle()?.let { putExtra("subs.enable", arrayOf(it.url.toUri())) }
        }
    }
    context.startActivity(intent)
    // Tidak ada cara baku mengirim audio terpisah ke pemutar luar
    if (video.audioTracks.isNotEmpty()) {
        Toast.makeText(context, "Audio video ini terpisah, pemutar luar bisa tanpa suara", Toast.LENGTH_LONG).show()
    }
}
