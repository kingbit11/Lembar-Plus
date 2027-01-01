package eu.kanade.tachiyomi.animeextension

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.library.components.MangaCompactGridItem
import eu.kanade.tachiyomi.data.download.model.Download
import mihon.app.di.appGraph
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.presentation.core.components.Badge
import tachiyomi.presentation.core.util.collectAsState

@Composable
fun AnimeLibraryTab(
    contentPadding: PaddingValues,
    library: AnimeLibrary,
    extensions: List<AnimeExtension>?,
    onOpen: (SavedAnime) -> Unit,
    onOpenRecommendation: (SavedAnime) -> Unit,
) {
    val context = LocalContext.current
    val downloadedOnly by remember { context.appGraph.basePreferences.downloadedOnly }.collectAsState()
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<SavedAnime?>(null) }
    val categories = AnimeCategories.all(context)
    var query by rememberSaveable { mutableStateOf("") }
    var byTitle by rememberSaveable { mutableStateOf(false) }
    val updates = AnimeUpdates.read(context)
    val downloads = AnimeDownloads.read(context)
    val statuses by rememberDownloadStatuses(downloads)
    // Unduhan gagal atau belum selesai tidak dihitung
    val finished = downloads.filter { statuses[it.id]?.first == Download.State.DOWNLOADED }
    val shown = library.entries.filter { anime ->
        anime.title.contains(query.trim(), ignoreCase = true) &&
            (category !in categories || AnimeCategories.of(context, anime) == category) &&
            (!downloadedOnly || finished.any { it.key.startsWith("${anime.sourceId}|${anime.url}|") })
    }.let { list -> if (byTitle) list.sortedBy { it.title.lowercase() } else list }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(110.dp),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(horizontal = 12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            AnimeRecommendationBanner(extensions, onOpenRecommendation)
        }
        if (library.entries.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Cari di pustaka") },
                    singleLine = true,
                    trailingIcon = {
                        TextButton(onClick = { byTitle = !byTitle }) {
                            Text(if (byTitle) "Urut: A–Z" else "Urut: bawaan")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (categories.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(category !in categories, { category = null }, { Text("Semua") })
                    categories.forEach { name ->
                        FilterChip(category == name, { category = name }, { Text(name) })
                    }
                }
            }
        }
        if (shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    if (library.entries.isEmpty()) {
                        "Pustaka kosong. Simpan anime dari tab Jelajahi."
                    } else {
                        "Tidak ada anime yang cocok dengan saringan"
                    },
                    Modifier.padding(16.dp),
                )
            }
        }
        items(shown) { anime ->
            MangaCompactGridItem(
                coverData = MangaCover(anime.url.hashCode().toLong(), anime.sourceId, false, anime.cover, null),
                onClick = { onOpen(anime) },
                onLongClick = { selected = anime },
                title = anime.title,
                // Jumlah episode baru yang belum ditonton
                coverBadgeStart = {
                    val count = updates
                        .filter { it.anime.sourceId == anime.sourceId && it.anime.url == anime.url }
                        .flatMap { it.urls }
                        .distinct()
                        .count { WatchProgress.read(context, anime.episodeKey(it)) >= 0 }
                    if (count > 0) Badge(text = count.toString())
                },
            )
        }
    }

    selected?.let { anime ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(anime.title) },
            text = {
                Column {
                    (listOf<String?>(null) + categories).forEach { name ->
                        FilterChip(
                            selected = AnimeCategories.of(context, anime) == name,
                            onClick = { AnimeCategories.assign(context, anime, name) },
                            label = { Text(name ?: "Tanpa kategori") },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { selected = null }) { Text("Selesai") } },
            dismissButton = {
                TextButton(
                    onClick = {
                        library.toggle(anime)
                        selected = null
                    },
                ) { Text("Hapus dari pustaka") }
            },
        )
    }
}
