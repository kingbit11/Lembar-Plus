package eu.kanade.tachiyomi.animeextension

import android.content.ActivityNotFoundException
import android.content.Intent
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.ExpandableMangaDescription
import eu.kanade.presentation.manga.components.MangaActionRow
import eu.kanade.presentation.manga.components.MangaChapterListItem
import eu.kanade.presentation.manga.components.MangaInfoBox
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.copyToClipboard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.source.model.StubSource
import tachiyomi.presentation.core.util.collectAsState
import java.io.File
import java.text.DateFormat
import java.util.Date

private class Detail(
    val info: SAnime,
    val episodes: List<SEpisode>,
    val seasons: List<SAnime>,
    // Hanya berisi episode unduhan, karena daftar dari sumber gagal dimuat
    val offline: Boolean = false,
)

private fun Throwable.readable() = message ?: javaClass.simpleName

@Composable
fun AnimeDetail(
    source: AnimeSource,
    anime: SAnime,
    library: AnimeLibrary,
    contentPadding: PaddingValues,
    onOpenSeason: (SAnime) -> Unit,
    onBack: () -> Unit,
    onSearch: (String) -> Unit,
    autoPlay: String? = null,
    onAutoPlayed: () -> Unit = {},
) {
    var detail by remember { mutableStateOf<Detail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf<SEpisode?>(null) }
    var opening by remember { mutableStateOf<SEpisode?>(null) }
    var failed by remember { mutableStateOf<Pair<SEpisode, String>?>(null) }
    val context = LocalContext.current
    val downloadedOnly by remember { context.appGraph.basePreferences.downloadedOnly }.collectAsState()
    val entry = SavedAnime(
        sourceId = source.id,
        url = anime.url,
        title = anime.title,
        cover = detail?.info?.thumbnail_url ?: anime.thumbnail_url,
        seasons = anime.fetch_type == FetchType.Seasons,
        memo = anime.memo,
    )
    val allDownloads = AnimeDownloads.read(context)
    val downloads = remember(allDownloads) {
        allDownloads.filter { it.key.startsWith("${source.id}|${anime.url}|") }.associateBy { it.key }
    }
    // Dibaca di dalam baris episode saja, agar perubahan progres tidak menggambar ulang seluruh layar
    val statuses = rememberDownloadStatuses(downloads.values.toList())
    // Diturunkan, supaya persen unduhan yang berubah tidak menggambar ulang seluruh layar
    val finished by remember(downloads) {
        derivedStateOf {
            downloads.values
                .filter { statuses.value[it.id]?.first == Download.State.DOWNLOADED }
                .map { it.key }
                .toSet()
        }
    }
    val listed = detail?.episodes.orEmpty()
    val visible = if (downloadedOnly) listed.filter { entry.episodeKey(it) in finished } else listed
    val order = remember(visible) { watchOrder(visible) }
    var oldestFirst by rememberSaveable { mutableStateOf(false) }
    // null = tidak sedang memilih
    var chosen by remember { mutableStateOf<Set<String>?>(null) }
    var hideWatched by rememberSaveable { mutableStateOf(false) }
    val rows = (if (oldestFirst) order else visible)
        .filter { !hideWatched || WatchProgress.read(context, entry.episodeKey(it)) >= 0 }
    // Daftar episode terakhir, untuk dibuka tanpa internet
    val saved = File(context.cacheDir, "anime_episodes_${source.id}_${anime.url.hashCode()}.json")

    LaunchedEffect(retry) {
        error = null
        try {
            detail = withContext(Dispatchers.IO) {
                if (anime.fetch_type == FetchType.Seasons) {
                    val update = source.getAnimeSeasonUpdate(anime, emptyList(), true, true)
                    Detail(update.anime, emptyList(), update.seasons)
                } else {
                    val update = source.getAnimeEpisodeUpdate(anime, emptyList(), true, true)
                    if (update.episodes.isNotEmpty()) {
                        runCatching { saved.writeText(Json.encodeToString(update.episodes.map { it.toSaved() })) }
                    }
                    Detail(update.anime, update.episodes, emptyList())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = e.readable()
            // Tanpa internet, episode yang sudah diunduh tetap bisa dibuka
            val cached = if (source is MissingAnimeSource) {
                emptyList()
            } else {
                runCatching {
                    Json.decodeFromString<List<SavedEpisode>>(saved.readText()).map { it.toSEpisode() }
                }.getOrDefault(emptyList())
            }
            val fallback = cached.ifEmpty { AnimeDownloads.episodes(context, entry) }
            if (fallback.isNotEmpty()) detail = Detail(anime, fallback, emptyList(), offline = true)
        }
    }

    val listState = rememberLazyListState()
    val scrolled by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    val info = detail?.info ?: anime
    val favorite = library.contains(source.id, anime.url)
    // Perkiraan episode berikutnya dari jarak rilis episode terakhir
    val nextUpdate = detail?.episodes.orEmpty().map { it.date_upload }.filter { it > 0 }
        .sortedDescending().take(5)
        .takeIf { it.size >= 2 }
        ?.let { LocalDate.fromEpochDays(((it.first() + (it.first() - it.last()) / (it.size - 1)) / 86_400_000)) }
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    // Episode yang sudah diunduh diputar dari file, bukan streaming
    fun watch(episode: SEpisode) {
        val local = AnimeDownloads.localVideo(context, entry.episodeKey(episode))
        when {
            local != null -> {
                val queue = PlayQueue(source, entry, order, order.indexOf(episode))
                AnimePlayerActivity.start(context, queue, local, local.videoTitle)
            }
            downloadedOnly -> toast("Episode ini belum diunduh")
            else -> opening = episode
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 96.dp),
        ) {
            item {
                MangaInfoBox(
                    isTabletUi = false,
                    appBarPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp,
                    manga = Manga.create().copy(
                        source = source.id,
                        url = anime.url,
                        title = anime.title,
                        author = runCatching { info.author }.getOrNull(),
                        status = MangaStatus.fromCode(runCatching { info.status }.getOrDefault(0)),
                        thumbnailUrl = info.thumbnail_url ?: anime.thumbnail_url,
                    ),
                    source = StubSource(source.id, source.lang, source.name),
                    sourceName = source.name,
                    isStubSource = false,
                    onCoverClick = {},
                    // Nama sumber diketuk: buka halaman ekstensinya, bukan mencari teks "src:..."
                    doSearch = { query, _ ->
                        onSearch(if (query.startsWith("src:") || query.startsWith("srcid:")) "" else query)
                    },
                )
            }
            item {
                MangaActionRow(
                    favorite = favorite,
                    trackingCount = 0,
                    nextUpdate = nextUpdate,
                    isUserIntervalMode = false,
                    onAddToLibraryClicked = {
                        library.toggle(entry, detail?.takeUnless { it.offline }?.episodes)
                    },
                    onWebViewClicked = (source as? AnimeHttpSource)?.let { http ->
                        {
                            runCatching {
                                context.startActivity(
                                    WebViewActivity.newIntent(context, http.getAnimeUrl(anime), title = anime.title),
                                )
                            }.onFailure { toast("Halaman web tidak tersedia") }
                            Unit
                        }
                    },
                    onWebViewLongClicked = null,
                    onTrackingClicked = { toast("Pelacakan anime belum tersedia") },
                    onEditIntervalClicked = null,
                    onEditCategory = null,
                )
            }
            item {
                ExpandableMangaDescription(
                    defaultExpandState = false,
                    description = info.description,
                    tagsProvider = { info.genre?.split(",")?.map { it.trim() } },
                    notes = "",
                    onTagSearch = onSearch,
                    onCopyTagToClipboard = { context.copyToClipboard(it, it) },
                    onEditNotes = {},
                )
            }
            if (source !is MissingAnimeSource && !downloadedOnly) {
                item { RelatedAnime(source, anime, onOpenSeason) }
            }
            val current = detail
            if (source is MissingAnimeSource) {
                item {
                    Text("Ekstensi tidak terpasang. Hanya unduhan yang bisa diputar.", Modifier.padding(16.dp))
                }
            } else if (error != null) {
                item {
                    TextButton(onClick = { retry++ }) { Text("Gagal: $error. Coba lagi") }
                }
            } else if (current == null || current.offline) {
                item {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            if (current != null) {
                item {
                    Text(
                        when {
                            current.seasons.isNotEmpty() -> "${current.seasons.size} musim"
                            downloadedOnly -> "${visible.size} episode diunduh"
                            else -> "${visible.size} episode"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                if (!current.offline && current.episodes.isNotEmpty()) {
                    item {
                        TextButton(
                            onClick = {
                                order.map { it to entry.episodeKey(it) }
                                    .filter { (_, key) -> key !in downloads && WatchProgress.read(context, key) >= 0 }
                                    .take(10)
                                    .forEach { AnimeDownloads.queue(context, source, entry, it.first) }
                            },
                        ) { Text("Unduh 10 episode berikutnya") }
                    }
                }
                if (current.episodes.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(oldestFirst, { oldestFirst = !oldestFirst }, { Text("Terlama dulu") })
                            FilterChip(hideWatched, { hideWatched = !hideWatched }, { Text("Belum ditonton") })
                            FilterChip(chosen != null, { chosen = if (chosen == null) emptySet() else null }, { Text("Pilih") })
                            (source as? AnimeHttpSource)?.let { http ->
                                TextButton(
                                    onClick = {
                                        runCatching {
                                            val send = Intent(Intent.ACTION_SEND)
                                                .setType("text/plain")
                                                .putExtra(Intent.EXTRA_TEXT, http.getAnimeUrl(anime))
                                            context.startActivity(Intent.createChooser(send, anime.title))
                                        }.onFailure { toast("Tidak bisa dibagikan") }
                                    },
                                ) { Text("Bagikan") }
                            }
                        }
                    }
                }
                items(current.seasons) { season ->
                    ListItem(
                        headlineContent = { Text(season.title) },
                        modifier = Modifier.clickable { onOpenSeason(season) },
                    )
                }
                items(rows) { episode ->
                    val key = entry.episodeKey(episode)
                    val position = WatchProgress.read(context, key)
                    val download = if (key in AnimeDownloads.pending) {
                        Download.State.QUEUE to 0
                    } else {
                        downloads[key]?.let { statuses.value[it.id] }
                    }
                    MangaChapterListItem(
                        title = episode.name,
                        date = episode.date_upload.takeIf { it > 0 }?.let { DateFormat.getDateInstance().format(Date(it)) },
                        readProgress = if (position > 0) "Lanjut dari ${DateUtils.formatElapsedTime(position / 1000)}" else null,
                        scanlator = episode.scanlator,
                        thumbnail = null,
                        thumbnailRatio = 1f,
                        read = position < 0,
                        bookmark = false,
                        selected = chosen?.contains(key) == true,
                        downloadIndicatorEnabled = true,
                        downloadStateProvider = { download?.first ?: Download.State.NOT_DOWNLOADED },
                        downloadProgressProvider = { download?.second ?: 0 },
                        chapterSwipeStartAction = LibraryPreferences.ChapterSwipeAction.ToggleRead,
                        chapterSwipeEndAction = LibraryPreferences.ChapterSwipeAction.ToggleRead,
                        // Tekan lama untuk memilih server, kualitas, atau pemutar luar
                        onLongClick = {
                            val picked = chosen
                            if (picked != null) {
                                chosen = if (key in picked) picked - key else picked + key
                            } else if (!downloadedOnly && source !is MissingAnimeSource) {
                                playing = episode
                            }
                        },
                        onClick = {
                            val picked = chosen
                            if (picked == null) {
                                watch(episode)
                            } else {
                                chosen = if (key in picked) picked - key else picked + key
                            }
                        },
                        onDownloadClick = { action ->
                            if (action == ChapterDownloadAction.START || action == ChapterDownloadAction.START_NOW) {
                                AnimeDownloads.queue(context, source, entry, episode)
                            } else {
                                AnimeDownloads.remove(context, key)
                            }
                        },
                        onChapterSwipe = { WatchProgress.mark(context, listOf(key), WatchProgress.read(context, key) >= 0) },
                    )
                }
            }
        }
        AppBar(
            title = anime.title.takeIf { scrolled },
            backgroundColor = MaterialTheme.colorScheme.surface.copy(alpha = if (scrolled) 1f else 0f),
            navigateUp = onBack,
        )
        // Lanjutkan episode pertama yang belum selesai
        val next = order
            .firstOrNull { WatchProgress.read(context, entry.episodeKey(it)) >= 0 }
        chosen?.let { picked ->
            BackHandler { chosen = null }
            fun mark(watched: Boolean) {
                WatchProgress.mark(context, picked.toList(), watched)
                chosen = null
            }
            Surface(
                tonalElevation = 3.dp,
                modifier = Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = contentPadding.calculateBottomPadding()),
            ) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp)) {
                    TextButton(onClick = { chosen = rows.map { entry.episodeKey(it) }.toSet() }) { Text("Semua") }
                    TextButton(enabled = picked.isNotEmpty(), onClick = { mark(true) }) { Text("Sudah ditonton") }
                    TextButton(enabled = picked.isNotEmpty(), onClick = { mark(false) }) { Text("Belum ditonton") }
                    TextButton(onClick = { chosen = null }) { Text("Batal") }
                }
            }
        }
        if (next != null && chosen == null) {
            ExtendedFloatingActionButton(
                text = { Text("Mulai") },
                icon = { Icon(MaterialSymbols.RoundedFilled.PlayArrow, contentDescription = null) },
                onClick = { watch(next) },
                modifier = Modifier.align(Alignment.BottomEnd)
                    .padding(16.dp)
                    .padding(bottom = contentPadding.calculateBottomPadding()),
            )
        }
    }

    LaunchedEffect(detail, autoPlay) {
        if (detail == null || autoPlay == null) return@LaunchedEffect
        onAutoPlayed()
        order.firstOrNull { it.name == autoPlay }?.let { watch(it) }
    }

    opening?.let { episode ->
        LaunchedEffect(episode) {
            try {
                val (video, label) = fastVideo(source, episode) { !it.usesHttpServer() }
                    ?: throw IllegalStateException("Video ini butuh server lokal, belum didukung")
                AnimePlayerActivity.start(context, PlayQueue(source, entry, order, order.indexOf(episode)), video, label)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failed = episode to "${e.javaClass.simpleName}: ${e.message.orEmpty()}"
            }
            opening = null
        }
        AlertDialog(
            onDismissRequest = { opening = null },
            title = { Text(episode.name) },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = { opening = null }) { Text("Batal") } },
        )
    }

    // Dialog, bukan toast, supaya penyebabnya bisa dibaca penuh dan di-screenshot
    failed?.let { (episode, reason) ->
        AlertDialog(
            onDismissRequest = { failed = null },
            title = { Text("Video gagal dimuat") },
            text = { Text(reason) },
            confirmButton = { TextButton(onClick = { failed = null }) { Text("Tutup") } },
            dismissButton = {
                TextButton(
                    onClick = {
                        failed = null
                        playing = episode
                    },
                ) { Text("Pilih server") }
            },
        )
    }

    playing?.let { episode ->
        val queue = PlayQueue(source, entry, order, order.indexOf(episode))
        VideoDialog(source, queue, onDismiss = { playing = null })
    }
}

@Composable
private fun VideoDialog(source: AnimeSource, queue: PlayQueue, onDismiss: () -> Unit) {
    val episode = queue.episode
    val title = queue.title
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
                TextButton(
                    onClick = {
                        val keys = queue.episodes.take(queue.index + 1).map { queue.anime.episodeKey(it) }
                        WatchProgress.mark(context, keys, true)
                        onDismiss()
                    },
                ) { Text("Tandai ditonton sampai sini") }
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
                                            WatchHistory.add(context, queue.historyEntry)
                                            // Pemutar luar tidak melapor kalau gagal
                                            forgetVideos(source, episode)
                                        } else {
                                            AnimePlayerActivity.start(context, queue, video, option.label)
                                            onDismiss()
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: ActivityNotFoundException) {
                                        message = "Pasang pemutar video dulu, misalnya MX Player"
                                    } catch (e: Throwable) {
                                        message = "Gagal: ${e.readable()}"
                                        forgetVideos(source, episode)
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
