package eu.kanade.tachiyomi.animeextension

import android.app.DownloadManager
import android.content.Context
import androidx.media3.common.MimeTypes
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.workDataOf
import eu.kanade.tachiyomi.util.system.connectivityManager
import eu.kanade.tachiyomi.util.system.isOnline
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonObject
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Semaphore
import java.io.File
import mihon.app.di.appGraph
import eu.kanade.tachiyomi.animesource.model.Track
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class OfflineSubtitle(val id: Long, val file: String, val lang: String)

@Serializable
data class DownloadItem(
    val id: Long,
    val key: String,
    val title: String,
    // Kosong pada unduhan yang dibuat versi sebelumnya
    val anime: SavedAnime? = null,
    val episodeName: String = "",
    val episodeNumber: Float = -1f,
    val subtitles: List<OfflineSubtitle> = emptyList(),
    // Diisi untuk HLS/DASH, yang disimpan di cache dan bukan lewat pengunduh Android
    val stream: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val done: Boolean = false,
    val memo: JsonObject = JsonObject(emptyMap()),
    // Audio yang terpisah dari videonya; ikut disimpan di cache
    val audio: List<String> = emptyList(),
    // Diisi kalau unduhan di cache gagal
    val error: String? = null,
)

// Semua alamat yang disimpan di cache
private val DownloadItem.parts get() = listOfNotNull(stream) + audio

private fun DownloadItem.toEpisode(owner: SavedAnime) = SEpisode.create().also {
    it.url = key.removePrefix("${owner.sourceId}|${owner.url}|")
    it.name = episodeName.ifEmpty { title.removePrefix("${owner.title} - ") }
    it.episode_number = episodeNumber
    it.memo = memo
}

/** Unduhan versi sebelumnya hanya menyimpan kunci dan judul, jadi animenya dicari dari [known]. */
private fun DownloadItem.animeFrom(known: List<SavedAnime>): SavedAnime {
    anime?.let { return it }
    val sourceId = key.substringBefore('|').toLong()
    val url = key.substringAfter('|').substringBeforeLast('|')
    return known.firstOrNull { it.sourceId == sourceId && it.url == url }
        ?: SavedAnime(sourceId, url, title.substringBefore(" - "))
}

/** Judul video yang diputar dari hasil unduhan. */
internal const val LOCAL_VIDEO_TITLE = "Unduhan"

/** Unduhan memakai pengunduh Android; hanya untuk file video langsung, bukan HLS/DASH. */
object AnimeDownloads {
    private var version by mutableIntStateOf(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = mutableMapOf<String, Job>()

    // Paling banyak dua pencarian video sekaligus, agar server tidak dibanjiri saat unduh banyak
    private val gate = Semaphore(2)

    /** Unduhan yang videonya masih dicari: kunci ke judul. */
    var pending by mutableStateOf(emptyMap<String, String>())
        private set

    /** Langsung masuk antrean seperti chapter. */
    fun queue(context: Context, source: AnimeSource, anime: SavedAnime, episode: SEpisode) {
        val key = anime.episodeKey(episode)
        if (key in pending) return
        val title = "${anime.title} - ${episode.name}"
        val item = DownloadItem(0, key, title, anime, episode.name, episode.episode_number, memo = episode.memo)
        val app = context.applicationContext
        pending = pending + (key to title)
        savePending(app, key, item)
        jobs[key] = scope.launch {
            try {
                // File langsung yang sudah bersuara didahulukan; kalau tidak ada baru yang lain
                val video = gate.withPermit {
                    val found = fastVideo(source, episode) { it.isDirectFile() && it.audioTracks.isEmpty() }
                        ?: fastVideo(source, episode) { it.videoUrl.startsWith("http") && !it.usesHttpServer() }
                    found?.let { (video, label) -> completeSubtitles(source, episode, video, label) }
                } ?: error("tidak ada video yang bisa diunduh")
                val headers = video.headers ?: (source as? AnimeHttpSource)?.headers
                val client = (source as? AnimeHttpSource)?.client ?: OkHttpClient()
                // Pengunduh Android hanya mengambil satu file, jadi audio terpisah masuk jalur cache
                val singleFile = video.isDirectFile() && video.audioTracks.isEmpty()
                val stream = if (singleFile) null else bestVariant(video.videoUrl, headers, client)
                jobs.remove(key)
                enqueue(app, source, video, item.copy(stream = stream, audio = video.audioTracks.map { it.url }))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                jobs.remove(key)
                Toast.makeText(app, "Gagal mengunduh $title: ${e.message}", Toast.LENGTH_LONG).show()
            }
            pending = pending - key
            savePending(app, key, null)
        }
    }

    private fun savePending(context: Context, key: String, item: DownloadItem?) {
        val rest = preferences(context).readList<DownloadItem>("pending").filter { it.key != key }
        val all = if (item == null) rest else rest + item
        preferences(context).edit().putString("pending", Json.encodeToString(all)).apply()
    }

    /** Melanjutkan antrean yang terputus karena aplikasi dimatikan. */
    fun resume(context: Context, sources: List<AnimeSource>) {
        val app = context.applicationContext
        preferences(app).readList<DownloadItem>("pending").forEach { item ->
            val anime = item.anime ?: return@forEach
            val source = sources.firstOrNull { it.id == anime.sourceId } ?: return@forEach
            queue(app, source, anime, item.toEpisode(anime))
        }
        read(app).filter { it.stream != null && !it.done && it.error == null }.forEach { schedule(app, it) }
    }

    /** Videonya dicari ulang, karena link lama sering sudah kedaluwarsa. */
    fun retry(context: Context, source: AnimeSource?, anime: SavedAnime, item: DownloadItem) {
        if (source == null) {
            Toast.makeText(context, "Ekstensi tidak terpasang", Toast.LENGTH_SHORT).show()
            return
        }
        val episode = item.toEpisode(anime)
        scope.launch {
            forgetVideos(source, episode)
            queue(context.applicationContext, source, anime, episode)
        }
    }

    private var cache: SimpleCache? = null

    // Hanya boleh ada satu SimpleCache per folder
    @Synchronized
    fun cache(context: Context): SimpleCache = cache ?: SimpleCache(
        File(context.getExternalFilesDir(null), "anime_stream"),
        NoOpCacheEvictor(),
        StandaloneDatabaseProvider(context.applicationContext),
    ).also { cache = it }

    // Kualitas tertinggi saja; kalau audionya terpisah, playlist induk dipakai utuh
    private suspend fun bestVariant(url: String, headers: Headers?, client: OkHttpClient): String =
        withContext(Dispatchers.IO) {
            if (".m3u8" !in url) return@withContext url
            runCatching {
                val request = Request.Builder().url(url).headers(headers ?: Headers.headersOf()).build()
                client.newCall(request).execute().use { response ->
                    val lines = response.peekBody(1_000_000).string().lines()
                    val separate = lines.any { it.startsWith("#EXT-X-MEDIA:") && "TYPE=AUDIO" in it && "URI=" in it }
                    val best = lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") }
                        .maxByOrNull {
                            Regex("[:,]BANDWIDTH=(\\d+)").find(lines[it])?.groupValues?.get(1)?.toLong() ?: 0L
                        }
                    val next = best?.let { lines.getOrNull(it + 1) }?.trim()
                    if (separate || next == null) url else response.request.url.resolve(next)?.toString() ?: url
                }
            }.getOrDefault(url)
        }

    private fun downloader(context: Context, item: DownloadItem, url: String, client: OkHttpClient): Downloader {
        val http = OkHttpDataSource.Factory(client.newBuilder().callTimeout(0, TimeUnit.SECONDS).build())
            .setDefaultRequestProperties(item.headers)
        val data = CacheDataSource.Factory().setCache(cache(context)).setUpstreamDataSourceFactory(http)
        // Video tanpa audio terpisah yang masuk jalur cache pasti HLS/DASH, walau alamatnya tanpa akhiran
        val onlyStream = url == item.stream && item.audio.isEmpty()
        val request = DownloadRequest.Builder(url, url.toUri())
            .setMimeType(streamMime(url) ?: MimeTypes.APPLICATION_M3U8.takeIf { onlyStream })
            .build()
        return DefaultDownloaderFactory(data, Executor { it.run() }).createDownloader(request)
    }

    // Persentase unduhan di cache yang sedang berjalan
    private val progress = ConcurrentHashMap<Long, Int>()

    // Supaya segmen baru dihapus setelah penulisnya benar-benar berhenti
    private val running = ConcurrentHashMap<Long, Job>()

    private fun workName(key: String) = "anime_stream:$key"

    private fun schedule(context: Context, item: DownloadItem) {
        val wifiOnly = context.appGraph.downloadPreferences.downloadOnlyOverWifi.get()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<AnimeStreamWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(AnimeStreamWorker.KEY to item.key))
            .build()
        // Yang berjalan dibiarkan; yang menunggu diganti supaya mengikuti setelan Wi-Fi terbaru
        val policy = if (running.containsKey(item.id)) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
        context.workManager.enqueueUniqueWork(workName(item.key), policy, request)
    }

    /** Dijalankan [AnimeStreamWorker]. Kalau dihentikan, lanjutannya memakai segmen yang sudah ada. */
    suspend fun downloadStream(context: Context, item: DownloadItem): ListenableWorker.Result {
        val job = currentCoroutineContext().job
        running[item.id] = job
        progress[item.id] = 0
        return try {
            val source = item.anime?.let { AnimeExtensionLoader.httpSource(context, it.sourceId) }
            val client = source?.client ?: OkHttpClient()
            runInterruptible(Dispatchers.IO) {
                val parts = item.parts
                parts.forEachIndexed { index, url ->
                    downloader(context, item, url, client).download { _, _, percent ->
                        job.ensureActive()
                        val total = index * 100 + percent.coerceIn(0f, 100f)
                        progress[item.id] = (total / parts.size).toInt()
                    }
                }
            }
            update(context, item.id) { it.copy(done = true) }
            ListenableWorker.Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            job.ensureActive()
            // Jaringan yang putus atau pindah ke data seluler ditunggu, bukan dianggap gagal
            if (networkWait(context) != null) {
                ListenableWorker.Result.retry()
            } else {
                val reason = e.message ?: e.javaClass.simpleName
                update(context, item.id) { it.copy(error = reason) }
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Gagal mengunduh ${item.title}: $reason", Toast.LENGTH_LONG).show()
                }
                ListenableWorker.Result.failure()
            }
        } finally {
            if (running.remove(item.id, job)) progress.remove(item.id)
        }
    }

    private suspend fun update(context: Context, id: Long, change: (DownloadItem) -> DownloadItem) =
        withContext(Dispatchers.Main) {
            write(context, read(context).map { if (it.id == id) change(it) else it })
        }

    /** Apa yang ditunggu unduhan; null kalau jaringannya sudah cocok. */
    fun networkWait(context: Context): String? {
        val wifiOnly = context.appGraph.downloadPreferences.downloadOnlyOverWifi.get()
        return when {
            !context.isOnline() -> "Menunggu jaringan"
            wifiOnly && context.connectivityManager.isActiveNetworkMetered -> "Menunggu Wi-Fi"
            else -> null
        }
    }

    fun autoDelete(context: Context) = preferences(context).getBoolean("auto_delete", false)

    fun setAutoDelete(context: Context, value: Boolean) =
        preferences(context).edit().putBoolean("auto_delete", value).apply()

    fun removeIfWatched(context: Context, key: String) {
        if (autoDelete(context) && WatchProgress.read(context, key) < 0) remove(context, key)
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences("anime_downloads", Context.MODE_PRIVATE)

    private fun manager(context: Context) = context.getSystemService(DownloadManager::class.java)

    // Daftar hanya diurai ulang setelah berubah
    private var decoded: Pair<Int, List<DownloadItem>>? = null

    fun read(context: Context): List<DownloadItem> {
        val current = version
        decoded?.takeIf { it.first == current }?.let { return it.second }
        return preferences(context).readList<DownloadItem>("items").also { decoded = current to it }
    }

    private fun write(context: Context, items: List<DownloadItem>) {
        preferences(context).edit().putString("items", Json.encodeToString(items)).apply()
        version++
    }

    /** Memindahkan catatan unduhan ke anime pengganti; filenya tetap. */
    fun move(context: Context, from: SavedAnime, to: SavedAnime, match: (String, Float) -> SEpisode?) {
        val prefix = from.episodeKey("")
        val items = read(context)
        val taken = items.map { it.key }.toMutableSet()
        val moved = items.map { item ->
            // HLS/DASH yang belum selesai dibiarkan karena pekerjaannya terikat kunci lama
            if (!item.key.startsWith(prefix) || (item.stream != null && !item.done)) return@map item
            val episode = match(item.key.removePrefix(prefix), item.episodeNumber) ?: return@map item
            val key = to.episodeKey(episode)
            if (!taken.add(key)) return@map item
            item.copy(
                key = key,
                anime = to,
                title = "${to.title} - ${episode.name}",
                episodeName = episode.name,
                episodeNumber = episode.episode_number,
                memo = episode.memo,
            )
        }
        write(context, moved)
    }

    fun find(context: Context, key: String) = read(context).firstOrNull { it.key == key }

    private fun enqueue(context: Context, source: AnimeSource, video: Video, item: DownloadItem) {
        val url = video.videoUrl
        val headers = video.headers ?: (source as? AnimeHttpSource)?.headers
        val wifiOnly = context.appGraph.downloadPreferences.downloadOnlyOverWifi.get()
        val stamp = System.currentTimeMillis()

        fun start(address: String, title: String, file: String): Long {
            val request = DownloadManager.Request(address.toUri())
                .setTitle(title)
                .setAllowedOverMetered(!wifiOnly)
                .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_MOVIES, file)
            headers?.forEach { request.addRequestHeader(it.first, it.second) }
            if (file.endsWith(".mp4")) {
                request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            }
            return manager(context).enqueue(request)
        }

        delete(context, item.key, keep = item.parts)
        val id = if (item.stream == null) start(url, item.title, "anime_$stamp.mp4") else -stamp
        // Subtitle yang gagal tidak membatalkan unduhan videonya
        val subtitles = video.subtitleTracks.mapIndexedNotNull { index, track ->
            runCatching {
                val extension = track.url.substringBefore('?').substringAfterLast('.').lowercase()
                    .takeIf { it in listOf("srt", "ass", "ssa", "vtt") } ?: "vtt"
                val file = "anime_${stamp}_$index.$extension"
                OfflineSubtitle(start(track.url, "${item.title} (${track.lang})", file), file, track.lang)
            }.getOrNull()
        }
        val saved = item.copy(id = id, subtitles = subtitles, headers = headers?.toMap().orEmpty())
        write(context, read(context) + saved)
        if (saved.stream != null) schedule(context, saved)
    }

    /** Membatalkan unduhan sekaligus menghapus filenya. */
    fun remove(context: Context, key: String) {
        jobs.remove(key)?.cancel()
        pending = pending - key
        savePending(context, key, null)
        delete(context, key)
    }

    private fun delete(context: Context, key: String, keep: List<String> = emptyList()) {
        val item = find(context, key) ?: return
        manager(context).remove(item.id, *item.subtitles.map { it.id }.toLongArray())
        write(context, read(context) - item)
        if (item.stream == null) return
        val app = context.applicationContext
        app.workManager.cancelUniqueWork(workName(key))
        val job = running[item.id]
        job?.cancel()
        // Saat diantrekan ulang dengan alamat sama, segmen yang sudah ada dipakai lagi
        val stale = item.parts - keep.toSet()
        scope.launch(Dispatchers.IO) {
            job?.join()
            stale.forEach { runCatching { downloader(app, item, it, OkHttpClient()).remove() } }
        }
    }

    /** Status banyak unduhan dalam satu kueri; id yang sudah tidak dikenal Android tidak ikut. */
    fun statuses(context: Context, ids: List<Long>): Map<Long, Pair<Download.State, Int>> {
        if (ids.isEmpty()) return emptyMap()
        val query = DownloadManager.Query().setFilterById(*ids.toLongArray())
        return manager(context).query(query).use { cursor ->
            fun number(column: String) = cursor.getLong(cursor.getColumnIndexOrThrow(column))
            buildMap {
                while (cursor.moveToNext()) {
                    val total = number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    val done = number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    val state = when (number(DownloadManager.COLUMN_STATUS).toInt()) {
                        DownloadManager.STATUS_SUCCESSFUL -> Download.State.DOWNLOADED
                        DownloadManager.STATUS_FAILED -> Download.State.ERROR
                        DownloadManager.STATUS_RUNNING -> Download.State.DOWNLOADING
                        else -> Download.State.QUEUE
                    }
                    val progress = if (total > 0) (done * 100 / total).toInt() else 0
                    put(number(DownloadManager.COLUMN_ID), state to progress)
                }
                read(context).filter { it.id in ids && it.stream != null }.forEach { item ->
                    val percent = this@AnimeDownloads.progress[item.id]
                    val state = when {
                        item.done -> Download.State.DOWNLOADED to 100
                        percent != null -> Download.State.DOWNLOADING to percent
                        item.error != null -> Download.State.ERROR to 0
                        else -> Download.State.QUEUE to 0
                    }
                    put(item.id, state)
                }
            }
        }
    }

    /** Video hasil unduhan; null kalau unduhannya belum selesai. */
    fun localVideo(context: Context, key: String): Video? =
        find(context, key)?.let { item ->
            val uri = if (item.stream != null) {
                item.stream.takeIf { item.done }
            } else {
                manager(context).getUriForDownloadedFile(item.id)?.toString()
            } ?: return@let null
            val folder = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
            val subtitles = item.subtitles.mapNotNull { subtitle ->
                File(folder, subtitle.file)
                    .takeIf { it.length() > 0 }
                    ?.let { Track(Uri.fromFile(it).toString(), subtitle.lang) }
            }
            Video(
                videoUrl = uri,
                videoTitle = LOCAL_VIDEO_TITLE,
                subtitleTracks = subtitles,
                audioTracks = item.audio.map { Track(it, "Audio") },
            )
        }

    /** Episode yang sudah selesai diunduh, terbaru di atas seperti daftar dari sumber. */
    fun episodes(context: Context, anime: SavedAnime): List<SEpisode> {
        val prefix = "${anime.sourceId}|${anime.url}|"
        return read(context)
            .filter { it.key.startsWith(prefix) }
            .filter { if (it.stream != null) it.done else manager(context).getUriForDownloadedFile(it.id) != null }
            .map { it.toEpisode(anime) }
            .sortedWith(
                compareByDescending<SEpisode> { it.episode_number }
                    .thenComparator { first, second -> second.name.compareToCaseInsensitiveNaturalOrder(first.name) },
            )
    }
}

/**
 * Status per id unduhan, diperbarui di latar selama masih ada yang berjalan.
 * Id yang belum terbaca tidak ada di peta; nilai null berarti Android sudah tidak mengenalnya.
 */
@Composable
fun rememberDownloadStatuses(items: List<DownloadItem>): State<Map<Long, Pair<Download.State, Int>?>> {
    val context = LocalContext.current.applicationContext
    val statuses = remember { mutableStateOf(emptyMap<Long, Pair<Download.State, Int>?>()) }
    LaunchedEffect(items) {
        val ids = items.map { it.id }
        do {
            val found = withContext(Dispatchers.IO) { AnimeDownloads.statuses(context, ids) }
            statuses.value = ids.associateWith { found[it] }
            delay(1500)
        } while (found.values.any { it.first == Download.State.QUEUE || it.first == Download.State.DOWNLOADING })
    }
    return statuses
}

@Composable
fun AnimeQueue(contentPadding: PaddingValues, library: AnimeLibrary, sources: List<AnimeSource>) {
    val context = LocalContext.current
    val downloads = AnimeDownloads.read(context)
    val statuses by rememberDownloadStatuses(downloads)
    val pending = AnimeDownloads.pending.toList()

    fun animeOf(item: DownloadItem) =
        item.animeFrom(library.entries + WatchHistory.read(context).map { it.anime })

    fun retry(item: DownloadItem) {
        val anime = animeOf(item)
        val source = sources.firstOrNull { it.id == anime.sourceId }
        AnimeDownloads.retry(context, source, anime, item)
    }

    fun watch(item: DownloadItem) {
        val anime = animeOf(item)
        val episodes = watchOrder(AnimeDownloads.episodes(context, anime))
        val index = episodes.indexOfFirst { anime.episodeKey(it) == item.key }
        val video = AnimeDownloads.localVideo(context, item.key)
        if (index < 0 || video == null) {
            Toast.makeText(context, "File tidak ditemukan", Toast.LENGTH_SHORT).show()
            return
        }
        val source = sources.firstOrNull { it.id == anime.sourceId }
        AnimePlayerActivity.start(context, PlayQueue(source, anime, episodes, index), video, video.videoTitle)
    }

    LaunchedEffect(sources) { AnimeDownloads.resume(context, sources) }

    LazyColumn(contentPadding = contentPadding) {
        item {
            var auto by remember { mutableStateOf(AnimeDownloads.autoDelete(context)) }
            ListItem(
                headlineContent = { Text("Hapus setelah ditonton") },
                trailingContent = {
                    Switch(
                        checked = auto,
                        onCheckedChange = {
                            auto = it
                            AnimeDownloads.setAutoDelete(context, it)
                        },
                    )
                },
            )
        }
        if (downloads.isEmpty() && pending.isEmpty()) {
            item { Text("Antrean unduhan kosong", Modifier.padding(16.dp)) }
        }
        items(pending) { (key, title) ->
            ListItem(
                headlineContent = { Text(title) },
                supportingContent = { Text("Mencari video…") },
                trailingContent = {
                    TextButton(onClick = { AnimeDownloads.remove(context, key) }) { Text("Batal") }
                },
            )
        }
        // Yang sedang dicari ulang sudah tampil di atas
        items(downloads.filter { it.key !in AnimeDownloads.pending }) { item ->
            val status = statuses[item.id]
            val text = when (status?.first) {
                Download.State.DOWNLOADED -> "Selesai"
                Download.State.ERROR -> listOfNotNull("Gagal", item.error).joinToString(": ")
                Download.State.DOWNLOADING -> "Mengunduh ${status?.second ?: 0}%"
                null -> if (item.id in statuses) "File tidak ditemukan" else "Memuat…"
                else -> AnimeDownloads.networkWait(context) ?: "Menunggu"
            }
            val finished = status?.first == Download.State.DOWNLOADED
            val missing = status == null && item.id in statuses
            val failed = status?.first == Download.State.ERROR || missing
            ListItem(
                modifier = Modifier.clickable(enabled = finished) { watch(item) },
                headlineContent = { Text(item.title) },
                supportingContent = { Text(text) },
                trailingContent = {
                    Row {
                        if (finished) TextButton(onClick = { watch(item) }) { Text("Putar") }
                        if (failed) TextButton(onClick = { retry(item) }) { Text("Coba lagi") }
                        TextButton(onClick = { AnimeDownloads.remove(context, item.key) }) { Text("Hapus") }
                    }
                },
            )
        }
    }
}
