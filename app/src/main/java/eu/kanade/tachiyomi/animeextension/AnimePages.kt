package eu.kanade.tachiyomi.animeextension

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.library.components.MangaCompactGridItem
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import tachiyomi.domain.manga.model.MangaCover

/** Halaman di atas tab: dibuka dari Jelajahi atau Lainnya. */
sealed interface AnimePage {
    data object Queue : AnimePage
    data object Stats : AnimePage
    data object Categories : AnimePage
    class Search(val state: AnimeSearchState) : AnimePage
    class MigrateList(val sourceId: Long) : AnimePage
}

/** Disimpan di luar composable supaya hasil tidak hilang setelah membuka detail. */
class AnimeSearchState(initial: String = "", val from: SavedAnime? = null) {
    var text by mutableStateOf(initial)
    var submitted by mutableStateOf(initial)
    var results by mutableStateOf(emptyMap<Long, Result<List<SAnime>>>())
    var searched = ""
    var attempt by mutableIntStateOf(0)
        private set

    /** Hasil yang berhasil dipertahankan; hanya sumber yang gagal dicari lagi. */
    fun retryFailed() {
        results = results.filterValues { it.isSuccess }
        attempt++
    }
}

@Composable
fun AnimeGlobalSearch(
    contentPadding: PaddingValues,
    sources: List<AnimeSource>,
    state: AnimeSearchState,
    onSeeAll: ((AnimeSource) -> Unit)? = null,
    onPick: (AnimeSource, SAnime) -> Unit,
) {
    LaunchedEffect(state.submitted, sources.size, state.attempt) {
        val query = state.submitted
        if (query.isBlank() || (query == state.searched && state.results.size == sources.size)) return@LaunchedEffect
        if (query != state.searched) state.results = emptyMap()
        state.searched = query
        coroutineScope {
            sources.filterNot { it.id in state.results }.forEach { source ->
                launch {
                    val result = try {
                        Result.success(
                            withContext(Dispatchers.IO) {
                                withTimeout(20_000) {
                                    source.getSearchAnime(1, query, source.getFilterList()).animes
                                }
                            },
                        )
                    } catch (e: TimeoutCancellationException) {
                        Result.failure(e)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Result.failure(e)
                    }
                    state.results = state.results + (source.id to result)
                }
            }
        }
    }

    LazyColumn(contentPadding = contentPadding) {
        item {
            OutlinedTextField(
                value = state.text,
                onValueChange = { state.text = it },
                label = { Text("Cari di semua sumber anime") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        state.submitted = state.text.trim()
                        state.retryFailed()
                    },
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }
        if (state.submitted.isNotBlank()) {
            sources.forEach { source ->
                item {
                    Text(source.name, Modifier.padding(16.dp), style = MaterialTheme.typography.titleSmall)
                    val result = state.results[source.id]
                    val animes = result?.getOrNull()
                    if (onSeeAll != null && !animes.isNullOrEmpty()) {
                        TextButton(onClick = { onSeeAll(source) }, modifier = Modifier.padding(horizontal = 8.dp)) {
                            Text("Lihat semua")
                        }
                    }
                    when {
                        result == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                        animes == null -> TextButton(
                            onClick = state::retryFailed,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) { Text("Gagal memuat. Coba lagi") }
                        animes.isEmpty() -> Text("Tidak ada hasil", Modifier.padding(horizontal = 16.dp))
                        else -> LazyRow(contentPadding = PaddingValues(horizontal = 12.dp)) {
                            items(animes) { anime ->
                                Box(Modifier.width(112.dp).padding(horizontal = 4.dp)) {
                                    MangaCompactGridItem(
                                        coverData = MangaCover(
                                            anime.url.hashCode().toLong(),
                                            source.id,
                                            false,
                                            anime.thumbnail_url,
                                            null,
                                        ),
                                        onClick = { onPick(source, anime) },
                                        onLongClick = { onPick(source, anime) },
                                        title = anime.title,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Mencari pengganti di sumber lain lalu menukar entri pustaka setelah dikonfirmasi. */
@Composable
fun AnimeMigrateSearch(
    contentPadding: PaddingValues,
    sources: List<AnimeSource>,
    state: AnimeSearchState,
    library: AnimeLibrary,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val from = state.from ?: return
    var target by remember { mutableStateOf<SavedAnime?>(null) }

    AnimeGlobalSearch(contentPadding, sources.filterNot { it.id == from.sourceId }, state) { source, anime ->
        target = SavedAnime(
            sourceId = source.id,
            url = anime.url,
            title = anime.title,
            cover = anime.thumbnail_url,
            seasons = anime.fetch_type == FetchType.Seasons,
            memo = anime.memo,
        )
    }

    target?.let { to ->
        AlertDialog(
            onDismissRequest = { target = null },
            title = { Text("Pindahkan ke sumber ini?") },
            text = { Text("${from.title} diganti dengan ${to.title}") },
            confirmButton = {
                TextButton(
                    onClick = {
                        val category = AnimeCategories.of(context, from)
                        library.replace(from, to)
                        AnimeMigration.move(context, from, to)
                        AnimeCategories.assign(context, to, category)
                        target = null
                        onDone()
                    },
                ) { Text("Pindahkan") }
            },
            dismissButton = { TextButton(onClick = { target = null }) { Text("Batal") } },
        )
    }
}

@Composable
fun AnimeMigrateList(contentPadding: PaddingValues, entries: List<SavedAnime>, onPick: (SavedAnime) -> Unit) {
    LazyColumn(contentPadding = contentPadding) {
        items(entries) { anime ->
            ListItem(
                headlineContent = { Text(anime.title) },
                trailingContent = { TextButton(onClick = { onPick(anime) }) { Text("Pindahkan") } },
            )
        }
    }
}

@Composable
fun AnimeStatsPage(contentPadding: PaddingValues, library: AnimeLibrary, sources: Int) {
    val context = LocalContext.current
    val rows = listOf(
        "Di pustaka" to library.entries.size,
        "Kategori" to AnimeCategories.all(context).size,
        "Riwayat tonton" to WatchHistory.read(context).size,
        "Unduhan" to AnimeDownloads.read(context).size,
        "Sumber terpasang" to sources,
    )
    LazyColumn(contentPadding = contentPadding) {
        items(rows) { (label, value) ->
            ListItem(headlineContent = { Text(label) }, trailingContent = { Text(value.toString()) })
        }
    }
}
