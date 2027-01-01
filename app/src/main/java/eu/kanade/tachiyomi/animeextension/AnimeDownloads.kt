package eu.kanade.tachiyomi.animeextension

import android.app.DownloadManager
import android.content.Context
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class DownloadItem(
    val id: Long,
    val key: String,
    val title: String,
    // Kosong pada unduhan yang dibuat versi sebelumnya
    val anime: SavedAnime? = null,
    val episodeName: String = "",
    val episodeNumber: Float = -1f,
)

/** Unduhan versi sebelumnya hanya menyimpan kunci dan judul, jadi animenya dicari dari [known]. */
private fun DownloadItem.animeFrom(known: List<SavedAnime>): SavedAnime {
    anime?.let { return it }
    val sourceId = key.substringBefore('|').toLong()
    val url = key.substringAfter('|').substringBeforeLast('|')
    return known.firstOrNull { it.sourceId == sourceId && it.url == url }
        ?: SavedAnime(sourceId, url, title.substringBefore(" - "))
}

/** Unduhan memakai pengunduh Android; hanya untuk file video langsung, bukan HLS/DASH. */
object AnimeDownloads {
    private var version by mutableIntStateOf(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = mutableMapOf<String, Job>()

    /** Unduhan yang videonya masih dicari: kunci ke judul. */
    var pending by mutableStateOf(emptyMap<String, String>())
        private set

    /** Langsung masuk antrean seperti chapter. */
    fun queue(context: Context, source: AnimeSource, anime: SavedAnime, episode: SEpisode) {
        val key = anime.episodeKey(episode)
        if (key in pending) return
        val title = "${anime.title} - ${episode.name}"
        val item = DownloadItem(0, key, title, anime, episode.name, episode.episode_number)
        val app = context.applicationContext
        pending = pending + (key to title)
        jobs[key] = scope.launch {
            try {
                val video = fastVideo(source, episode) { it.isDirectFile() }?.first
                    ?: error("hanya ada video streaming (HLS/DASH), belum bisa diunduh")
                enqueue(app, source, video, item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Toast.makeText(app, "Gagal mengunduh $title: ${e.message}", Toast.LENGTH_LONG).show()
            }
            jobs.remove(key)
            pending = pending - key
        }
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences("anime_downloads", Context.MODE_PRIVATE)

    private fun manager(context: Context) = context.getSystemService(DownloadManager::class.java)

    fun read(context: Context): List<DownloadItem> {
        version
        return runCatching {
            Json.decodeFromString<List<DownloadItem>>(preferences(context).getString("items", null) ?: "[]")
        }.getOrDefault(emptyList())
    }

    private fun write(context: Context, items: List<DownloadItem>) {
        preferences(context).edit().putString("items", Json.encodeToString(items)).apply()
        version++
    }

    fun find(context: Context, key: String) = read(context).firstOrNull { it.key == key }

    private fun enqueue(context: Context, source: AnimeSource, video: Video, item: DownloadItem) {
        val url = video.videoUrl
        require(video.isDirectFile()) { "Video streaming (HLS/DASH) belum bisa diunduh, pilih pilihan lain" }
        val request = DownloadManager.Request(url.toUri())
            .setTitle(item.title)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(
                context,
                Environment.DIRECTORY_MOVIES,
                "anime_${System.currentTimeMillis()}.mp4",
            )
        val headers = video.headers ?: (source as? AnimeHttpSource)?.headers
        headers?.forEach { request.addRequestHeader(it.first, it.second) }
        delete(context, item.key)
        write(context, read(context) + item.copy(id = manager(context).enqueue(request)))
    }

    /** Membatalkan unduhan sekaligus menghapus filenya. */
    fun remove(context: Context, key: String) {
        jobs.remove(key)?.cancel()
        pending = pending - key
        delete(context, key)
    }

    private fun delete(context: Context, key: String) {
        val item = find(context, key) ?: return
        manager(context).remove(item.id)
        write(context, read(context) - item)
    }

    fun status(context: Context, id: Long): Pair<Download.State, Int>? =
        manager(context).query(DownloadManager.Query().setFilterById(id)).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            fun number(column: String) = cursor.getLong(cursor.getColumnIndexOrThrow(column))
            val total = number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            val done = number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val state = when (number(DownloadManager.COLUMN_STATUS).toInt()) {
                DownloadManager.STATUS_SUCCESSFUL -> Download.State.DOWNLOADED
                DownloadManager.STATUS_FAILED -> Download.State.ERROR
                DownloadManager.STATUS_RUNNING -> Download.State.DOWNLOADING
                else -> Download.State.QUEUE
            }
            state to if (total > 0) (done * 100 / total).toInt() else 0
        }

    /** Video hasil unduhan; null kalau unduhannya belum selesai. */
    fun localVideo(context: Context, key: String): Video? =
        find(context, key)
            ?.let { manager(context).getUriForDownloadedFile(it.id) }
            ?.let { Video(videoUrl = it.toString(), videoTitle = "Unduhan") }

    /** Episode yang sudah selesai diunduh, terbaru di atas seperti daftar dari sumber. */
    fun episodes(context: Context, anime: SavedAnime): List<SEpisode> {
        val prefix = "${anime.sourceId}|${anime.url}|"
        return read(context)
            .filter { it.key.startsWith(prefix) && manager(context).getUriForDownloadedFile(it.id) != null }
            .map { item ->
                SEpisode.create().also {
                    it.url = item.key.removePrefix(prefix)
                    it.name = item.episodeName.ifEmpty { item.title.removePrefix("${anime.title} - ") }
                    it.episode_number = item.episodeNumber
                }
            }
            .sortedWith(
                compareByDescending<SEpisode> { it.episode_number }
                    .thenComparator { first, second -> second.name.compareToCaseInsensitiveNaturalOrder(first.name) },
            )
    }
}

/** Berubah berkala supaya progres unduhan diperbarui. */
@Composable
fun rememberDownloadTick(): Int {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1500)
            tick++
        }
    }
    return tick
}

@Composable
fun AnimeQueue(contentPadding: PaddingValues, library: AnimeLibrary, sources: List<AnimeSource>) {
    val context = LocalContext.current
    val tick = rememberDownloadTick()
    val downloads = AnimeDownloads.read(context)
    val pending = AnimeDownloads.pending.toList()

    fun watch(item: DownloadItem) {
        val anime = item.animeFrom(library.entries + WatchHistory.read(context).map { it.anime })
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

    LazyColumn(contentPadding = contentPadding) {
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
        items(downloads) { item ->
            tick
            val status = AnimeDownloads.status(context, item.id)
            val text = when (status?.first) {
                Download.State.DOWNLOADED -> "Selesai"
                Download.State.ERROR -> "Gagal"
                Download.State.DOWNLOADING -> "Mengunduh ${status?.second ?: 0}%"
                null -> "File tidak ditemukan"
                else -> "Menunggu"
            }
            val finished = status?.first == Download.State.DOWNLOADED
            ListItem(
                modifier = Modifier.clickable(enabled = finished) { watch(item) },
                headlineContent = { Text(item.title) },
                supportingContent = { Text(text) },
                trailingContent = {
                    Row {
                        if (finished) TextButton(onClick = { watch(item) }) { Text("Putar") }
                        TextButton(onClick = { AnimeDownloads.remove(context, item.key) }) { Text("Hapus") }
                    }
                },
            )
        }
    }
}
