package eu.kanade.tachiyomi.animeextension

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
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
data class DownloadItem(val id: Long, val key: String, val title: String)

/** Unduhan memakai pengunduh Android; hanya untuk file video langsung, bukan HLS/DASH. */
object AnimeDownloads {
    private var version by mutableIntStateOf(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = mutableMapOf<String, Job>()

    /** Unduhan yang videonya masih dicari: kunci ke judul. */
    var pending by mutableStateOf(emptyMap<String, String>())
        private set

    /** Langsung masuk antrean seperti chapter. */
    fun queue(context: Context, source: AnimeSource, episode: SEpisode, key: String, title: String) {
        if (key in pending) return
        val app = context.applicationContext
        pending = pending + (key to title)
        jobs[key] = scope.launch {
            try {
                val video = fastVideo(source, episode) { it.isDirectFile() }?.first
                    ?: error("hanya ada video streaming (HLS/DASH), belum bisa diunduh")
                enqueue(app, source, video, key, title)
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

    fun enqueue(context: Context, source: AnimeSource, video: Video, key: String, title: String) {
        val url = video.videoUrl
        require(video.isDirectFile()) { "Video streaming (HLS/DASH) belum bisa diunduh, pilih pilihan lain" }
        val request = DownloadManager.Request(url.toUri())
            .setTitle(title)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(
                context,
                Environment.DIRECTORY_MOVIES,
                "anime_${System.currentTimeMillis()}.mp4",
            )
        val headers = video.headers ?: (source as? AnimeHttpSource)?.headers
        headers?.forEach { request.addRequestHeader(it.first, it.second) }
        delete(context, key)
        write(context, read(context) + DownloadItem(manager(context).enqueue(request), key, title))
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

    fun localUri(context: Context, key: String): Uri? =
        find(context, key)?.let { manager(context).getUriForDownloadedFile(it.id) }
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
fun AnimeQueue(contentPadding: PaddingValues) {
    val context = LocalContext.current
    val tick = rememberDownloadTick()
    val downloads = AnimeDownloads.read(context)
    val pending = AnimeDownloads.pending.toList()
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
            ListItem(
                headlineContent = { Text(item.title) },
                supportingContent = { Text(text) },
                trailingContent = {
                    TextButton(onClick = { AnimeDownloads.remove(context, item.key) }) { Text("Hapus") }
                },
            )
        }
    }
}
