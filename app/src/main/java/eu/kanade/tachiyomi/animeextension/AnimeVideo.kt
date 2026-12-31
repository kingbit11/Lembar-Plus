package eu.kanade.tachiyomi.animeextension

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

@Suppress("DEPRECATION")
suspend fun loadVideos(source: AnimeSource, episode: SEpisode): List<VideoOption> = withContext(Dispatchers.IO) {
    if (source !is AnimeHttpSource || !source.usesHosters()) {
        val videos = source.getVideoList(episode)
        val sorted = if (source is AnimeHttpSource) with(source) { videos.sortVideos() } else videos
        return@withContext sorted.map { VideoOption(it.videoTitle, it) }.sortedByDescending { it.video.preferred }
    }

    var failure: Throwable? = null
    val hosters = with(source) { source.getHosterList(episode).sortHosters() }
    val options = hosters.flatMap { hoster ->
        try {
            val videos = hoster.videoList ?: source.getVideoList(hoster)
            val prefix = hoster.hosterName.takeUnless { it == Hoster.NO_HOSTER_LIST }?.let { "$it - " }.orEmpty()
            with(source) { videos.sortVideos() }.map { VideoOption(prefix + it.videoTitle, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failure = e
            emptyList()
        }
    }
    if (options.isEmpty()) failure?.let { throw it }
    options.sortedByDescending { it.video.preferred }
}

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
            putExtra("subs.enable", arrayOf(subs.first()))
        }
    }
    context.startActivity(intent)
}
