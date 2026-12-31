package eu.kanade.tachiyomi.animeextension

import android.content.Context
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.presentation.library.components.MangaCompactGridItem
import eu.kanade.presentation.util.rememberAnimatedVectorPainter
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SEpisode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.Eyeglasses2
import mihon.icons.materialsymbols.rounded.QueryStats
import mihon.icons.materialsymbols.rounded.Settings
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun animeTabTitles(): List<String> = listOf(
    stringResource(MR.strings.label_library),
    stringResource(MR.strings.label_recent_updates),
    stringResource(MR.strings.label_recent_manga),
    stringResource(MR.strings.browse),
    stringResource(MR.strings.label_more),
)

/** Bilah bawah dengan ikon beranimasi yang sama seperti bagian komik. */
@Composable
fun AnimeNavigationBar(selected: Int, onSelect: (Int) -> Unit) {
    val titles = animeTabTitles()
    val icons = listOf(
        R.drawable.animated_library to null,
        R.drawable.animated_updates to null,
        R.drawable.animated_history to null,
        R.drawable.animated_browse_enter to R.drawable.animated_browse_exit,
        R.drawable.animated_more_enter to R.drawable.animated_more_exit,
    )
    NavigationBar {
        icons.forEachIndexed { index, (enter, exit) ->
            val active = index == selected
            val start = AnimatedImageVector.animatedVectorResource(enter)
            val painter = if (exit == null) {
                rememberAnimatedVectorPainter(start, active)
            } else {
                rememberAnimatedVectorPainter(start, AnimatedImageVector.animatedVectorResource(exit), active)
            }
            NavigationBarItem(
                selected = active,
                onClick = { onSelect(index) },
                icon = { Icon(painter = painter, contentDescription = null) },
                label = { Text(titles[index], maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

@Composable
private fun AnimeRow(anime: SavedAnime, info: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        ListItem(
            headlineContent = { Text(anime.title) },
            supportingContent = { Text(info) },
            leadingContent = {
                AsyncImage(
                    model = anime.cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.width(48.dp).aspectRatio(2f / 3f),
                )
            },
        )
    }
}

@Composable
fun AnimeLibraryTab(contentPadding: PaddingValues, entries: List<SavedAnime>, onOpen: (SavedAnime) -> Unit) {
    if (entries.isEmpty()) {
        Text("Pustaka kosong. Simpan anime dari tab Jelajahi.", Modifier.padding(contentPadding).padding(16.dp))
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(110.dp),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(horizontal = 12.dp),
    ) {
        items(entries) { anime ->
            MangaCompactGridItem(
                coverData = MangaCover(anime.url.hashCode().toLong(), anime.sourceId, false, anime.cover, null),
                onClick = { onOpen(anime) },
                onLongClick = { onOpen(anime) },
                title = anime.title,
            )
        }
    }
}

@Composable
fun AnimeHistoryTab(contentPadding: PaddingValues, onOpen: (SavedAnime) -> Unit) {
    val history = WatchHistory.read(LocalContext.current)
    LazyColumn(contentPadding = contentPadding) {
        if (history.isEmpty()) item { Text("Belum ada riwayat tonton", Modifier.padding(16.dp)) }
        items(history) { entry -> AnimeRow(entry.anime, entry.episodeName) { onOpen(entry.anime) } }
    }
}

@Serializable
data class AnimeUpdate(val anime: SavedAnime, val episodes: List<String>)

object AnimeUpdates {
    private var version by mutableIntStateOf(0)

    private fun preferences(context: Context) =
        context.getSharedPreferences("anime_updates", Context.MODE_PRIVATE)

    fun read(context: Context): List<AnimeUpdate> {
        version
        return runCatching {
            Json.decodeFromString<List<AnimeUpdate>>(preferences(context).getString("entries", null) ?: "[]")
        }.getOrDefault(emptyList())
    }

    /** Mencatat episode yang ada sekarang; yang belum pernah tercatat masuk ke Pembaruan. */
    fun record(context: Context, anime: SavedAnime, episodes: List<SEpisode>) {
        if (episodes.isEmpty()) return
        val key = "known|${anime.sourceId}|${anime.url}"
        val known = preferences(context).getStringSet(key, null)
        val fresh = if (known == null) emptyList() else episodes.filter { it.url !in known }.map { it.name }
        preferences(context).edit().putStringSet(key, episodes.map { it.url }.toSet()).apply()
        if (fresh.isEmpty()) return

        val (same, others) = read(context).partition {
            it.anime.sourceId == anime.sourceId && it.anime.url == anime.url
        }
        val entry = AnimeUpdate(anime, (fresh + same.flatMap { it.episodes }).take(20))
        val all = (listOf(entry) + others).take(30)
        preferences(context).edit().putString("entries", Json.encodeToString(all)).apply()
        version++
    }
}

@Composable
fun AnimeUpdatesTab(
    contentPadding: PaddingValues,
    library: List<SavedAnime>,
    sources: List<AnimeSource>,
    onOpen: (SavedAnime) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val updates = AnimeUpdates.read(context)

    LazyColumn(contentPadding = contentPadding) {
        item {
            Button(
                enabled = !busy && library.isNotEmpty(),
                modifier = Modifier.padding(horizontal = 12.dp),
                onClick = {
                    busy = true
                    message = null
                    scope.launch {
                        var failed = 0
                        library.filterNot { it.seasons }.forEach { saved ->
                            try {
                                val source = checkNotNull(sources.firstOrNull { it.id == saved.sourceId })
                                val episodes = withContext(Dispatchers.IO) {
                                    source.getAnimeEpisodeUpdate(saved.toSAnime(), emptyList(), false, true).episodes
                                }
                                AnimeUpdates.record(context, saved, episodes)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                failed++
                            }
                        }
                        message = if (failed > 0) "$failed anime gagal diperiksa" else "Selesai diperiksa"
                        busy = false
                    }
                },
            ) { Text(if (busy) "Memeriksa…" else "Periksa pembaruan") }
        }
        message?.let { item { Text(it, Modifier.padding(16.dp)) } }
        if (updates.isEmpty()) item { Text("Belum ada episode baru", Modifier.padding(16.dp)) }
        items(updates) { update ->
            val info = "${update.episodes.size} episode baru • ${update.episodes.first()}"
            AnimeRow(update.anime, info) { onOpen(update.anime) }
        }
    }
}

@Composable
private fun AnimeTile(title: String, icon: ImageVector, subtitle: String? = null, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun AnimeMoreTab(
    contentPadding: PaddingValues,
    saved: Int,
    onStore: () -> Unit,
    onSettings: () -> Unit,
    onComics: () -> Unit,
    onQueue: () -> Unit,
) {
    val watched = WatchHistory.read(LocalContext.current).size
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(horizontal = 12.dp),
    ) {
        item { AnimeTile("Antrean unduhan", MaterialSymbols.Rounded.Download, onClick = onQueue) }
        item { AnimeTile("Toko ekstensi", MaterialSymbols.Rounded.Download, onClick = onStore) }
        item { AnimeTile("Statistik", MaterialSymbols.Rounded.QueryStats, "$saved di pustaka, $watched di riwayat") {} }
        item { AnimeTile("Pengaturan", MaterialSymbols.Rounded.Settings, onClick = onSettings) }
        item { AnimeTile("Kembali ke komik", MaterialSymbols.Rounded.Eyeglasses2, onClick = onComics) }
    }
}
