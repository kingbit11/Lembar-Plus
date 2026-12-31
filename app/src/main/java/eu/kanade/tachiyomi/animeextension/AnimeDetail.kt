package eu.kanade.tachiyomi.animeextension

import android.content.ActivityNotFoundException
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private class Detail(val info: SAnime, val episodes: List<SEpisode>, val seasons: List<SAnime>)

private fun Throwable.readable() = message ?: javaClass.simpleName

private fun progressKey(source: AnimeSource, anime: SAnime, episode: SEpisode) =
    "${source.id}|${anime.url}|${episode.url}"

@Composable
fun AnimeDetail(
    source: AnimeSource,
    anime: SAnime,
    library: AnimeLibrary,
    contentPadding: PaddingValues,
    onOpenSeason: (SAnime) -> Unit,
) {
    var detail by remember { mutableStateOf<Detail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf<SEpisode?>(null) }
    val context = LocalContext.current

    LaunchedEffect(retry) {
        error = null
        try {
            detail = withContext(Dispatchers.IO) {
                if (anime.fetch_type == FetchType.Seasons) {
                    val update = source.getAnimeSeasonUpdate(anime, emptyList(), true, true)
                    Detail(update.anime, emptyList(), update.seasons)
                } else {
                    val update = source.getAnimeEpisodeUpdate(anime, emptyList(), true, true)
                    Detail(update.anime, update.episodes, emptyList())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = e.readable()
        }
    }

    LazyColumn(contentPadding = contentPadding) {
        item {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                AsyncImage(
                    model = detail?.info?.thumbnail_url ?: anime.thumbnail_url,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.width(110.dp).aspectRatio(2f / 3f),
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(anime.title, style = MaterialTheme.typography.titleMedium)
                    detail?.info?.author?.let { Text(it) }
                    detail?.info?.genre?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    TextButton(
                        onClick = {
                            library.toggle(
                                SavedAnime(
                                    sourceId = source.id,
                                    url = anime.url,
                                    title = anime.title,
                                    cover = detail?.info?.thumbnail_url ?: anime.thumbnail_url,
                                    seasons = anime.fetch_type == FetchType.Seasons,
                                    memo = anime.memo,
                                ),
                            )
                        },
                    ) {
                        Text(if (library.contains(source.id, anime.url)) "Hapus dari pustaka" else "Simpan ke pustaka")
                    }
                }
            }
        }
        val current = detail
        if (current == null) {
            item {
                if (error == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    TextButton(onClick = { retry++ }) { Text("Gagal: $error. Coba lagi") }
                }
            }
        } else {
            current.info.description?.let { item { Text(it, Modifier.padding(horizontal = 16.dp)) } }
            if (current.episodes.isEmpty() && current.seasons.isEmpty()) {
                item { Text("Belum ada episode", Modifier.padding(16.dp)) }
            }
            items(current.seasons) { season ->
                ListItem(
                    headlineContent = { Text(season.title) },
                    modifier = Modifier.clickable { onOpenSeason(season) },
                )
            }
            items(current.episodes) { episode ->
                val position = WatchProgress.read(context, progressKey(source, anime, episode))
                val info = listOfNotNull(
                    episode.date_upload.takeIf { it > 0 }?.let { DateFormat.getDateInstance().format(Date(it)) },
                    when {
                        position < 0 -> "Sudah ditonton"
                        position > 0 -> "Lanjut dari ${DateUtils.formatElapsedTime(position / 1000)}"
                        else -> null
                    },
                ).joinToString(" • ")
                ListItem(
                    headlineContent = { Text(episode.name) },
                    supportingContent = if (info.isNotEmpty()) {
                        { Text(info) }
                    } else {
                        null
                    },
                    modifier = Modifier.clickable { playing = episode },
                )
            }
        }
    }

    playing?.let { episode ->
        VideoDialog(
            source = source,
            title = "${anime.title} - ${episode.name}",
            progressKey = progressKey(source, anime, episode),
            episode = episode,
            onDismiss = { playing = null },
        )
    }
}

@Composable
private fun VideoDialog(
    source: AnimeSource,
    title: String,
    progressKey: String,
    episode: SEpisode,
    onDismiss: () -> Unit,
) {
    var external by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var videos by remember { mutableStateOf<List<VideoOption>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(episode) {
        try {
            videos = loadVideos(source, episode)
            if (videos.isNullOrEmpty()) message = "Tidak ada video"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            message = "Gagal: ${e.readable()}"
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(episode.name) },
        text = {
            Column {
                message?.let { Text(it) }
                if (busy || (videos == null && message == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(videos.orEmpty()) { option ->
                        TextButton(
                            enabled = !busy,
                            onClick = {
                                busy = true
                                message = null
                                scope.launch {
                                    try {
                                        val video = resolveVideo(source, option.video)
                                        if (external) {
                                            playExternal(context, source, video, title)
                                        } else {
                                            AnimePlayerActivity.start(context, source, video, title, progressKey)
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: ActivityNotFoundException) {
                                        message = "Pasang pemutar video dulu, misalnya MX Player"
                                    } catch (e: Throwable) {
                                        message = "Gagal: ${e.readable()}"
                                    }
                                    busy = false
                                }
                            },
                        ) { Text(option.label.ifBlank { "Video" }) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Tutup") } },
        dismissButton = {
            TextButton(onClick = { external = !external }) {
                Text(if (external) "Pemutar: luar" else "Pemutar: bawaan")
            }
        },
    )
}
