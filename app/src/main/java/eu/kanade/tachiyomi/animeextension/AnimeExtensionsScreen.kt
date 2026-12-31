package eu.kanade.tachiyomi.animeextension

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.screen.SettingsMainScreen
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import mihon.core.navigation.LocalBackButtonVisibility
import mihon.core.navigation.LocalNavigator
import tachiyomi.presentation.core.components.material.Scaffold

/** Posisi jelajah disimpan di sini agar tidak hilang saat kembali dari pemutar. */
class AnimeBrowseViewModel : ViewModel() {
    var source by mutableStateOf<AnimeSource?>(null)
        private set
    var grid by mutableStateOf(AnimeGridState())
        private set
    private var fromLibrary = false
    var showStore by mutableStateOf(false)
    var tab by mutableIntStateOf(0)

    // Anime yang sedang dibuka; musim ditumpuk di atas anime induknya
    val stack = mutableStateListOf<SAnime>()

    fun open(entry: AnimeSource) {
        fromLibrary = false
        stack.clear()
        grid = AnimeGridState()
        source = entry
    }

    fun openSaved(entry: AnimeSource, anime: SAnime) {
        open(entry)
        fromLibrary = true
        stack.add(anime)
    }

    fun search(query: String) {
        grid = AnimeGridState(query)
    }

    fun back() {
        if (showStore) {
            showStore = false
        } else if (source == null) {
            tab = 0
        } else if (stack.isNotEmpty()) {
            stack.removeAt(stack.lastIndex)
            if (stack.isEmpty() && fromLibrary) source = null
        } else if (grid.query.isNotEmpty()) {
            search("")
        } else {
            source = null
        }
    }
}

class AnimeGridState(val query: String = "") {
    var animes by mutableStateOf(emptyList<SAnime>())
    var page by mutableIntStateOf(1)
    var loadedPage = 0
    var hasNext by mutableStateOf(false)
    val scroll = LazyGridState()
}

@Composable
fun AnimeExtensionsScreen() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val showBack = LocalBackButtonVisibility.current
    var extensions by remember { mutableStateOf<List<AnimeExtension>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var toTrust by remember { mutableStateOf<AnimeExtension?>(null) }
    val browse = viewModel { AnimeBrowseViewModel() }
    val library = remember { AnimeLibrary(context) }
    val source = browse.source
    val anime = browse.stack.lastOrNull()
    val up: () -> Unit = { if (browse.source != null || browse.showStore || browse.tab == 5) browse.back() else navigator.pop() }

    LaunchedEffect(reload) { extensions = AnimeExtensionLoader.load(context) }
    BackHandler(enabled = source != null || browse.showStore || browse.tab != 0) { browse.back() }
    // Pindai ulang setelah kembali dari pemasang Android
    LifecycleResumeEffect(Unit) {
        reload++
        onPauseOrDispose {}
    }

    Scaffold(
        topBar = { scrollBehavior ->
            if (anime == null || browse.showStore) AppBar(
                title = if (browse.showStore) "Toko ekstensi anime" else anime?.title ?: source?.name ?: animeTabTitles().getOrNull(browse.tab)?.let { "$it Anime" } ?: "Antrean unduhan",
                navigateUp = up.takeIf { source != null || browse.showStore || showBack },
                actions = {
                    if (source == null && !browse.showStore && browse.tab == 2) {
                        TextButton(onClick = { WatchHistory.clear(context) }) { Text("Hapus") }
                    }
                    if (source == null && !browse.showStore && browse.tab == 3) {
                        TextButton(onClick = { browse.showStore = true }) { Text("Toko") }
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            if (source == null && !browse.showStore && browse.tab < 5) AnimeNavigationBar(browse.tab) { browse.tab = it }
        },
    ) { contentPadding ->
        val list = extensions
        val sources = list.orEmpty().flatMap { it.sources }
        val openSaved: (SavedAnime) -> Unit = { saved ->
            val owner = sources.firstOrNull { it.id == saved.sourceId }
            if (owner == null) {
                Toast.makeText(context, "Ekstensi tidak terpasang", Toast.LENGTH_SHORT).show()
            } else {
                browse.openSaved(owner, saved.toSAnime())
            }
        }
        when {
            browse.showStore -> AnimeStore(contentPadding, reload)
            source != null && anime != null -> key(anime) {
                AnimeDetail(
                    source,
                    anime,
                    library,
                    contentPadding,
                    onOpenSeason = { browse.stack.add(it) },
                    onBack = browse::back,
                    onSearch = {
                        browse.stack.clear()
                        browse.search(it)
                    },
                )
            }
            source != null -> AnimeGrid(
                source,
                browse.grid,
                contentPadding,
                onOpen = { browse.stack.add(it) },
                onSearch = browse::search,
            )
            browse.tab == 0 -> AnimeLibraryTab(contentPadding, library.entries, openSaved)
            browse.tab == 1 -> AnimeUpdatesTab(contentPadding, library.entries, sources, openSaved)
            browse.tab == 2 -> AnimeHistoryTab(contentPadding, openSaved)
            browse.tab == 4 -> AnimeMoreTab(
                contentPadding,
                saved = library.entries.size,
                onStore = { browse.showStore = true },
                onSettings = { navigator.push(SettingsMainScreen) },
                onComics = { navigator.pop() },
                onQueue = { browse.tab = 5 },
            )
            browse.tab == 5 -> AnimeQueue(contentPadding)
            browse.tab == 3 -> AnimeBrowseTab(
                contentPadding,
                list.orEmpty(),
                onOpen = browse::open,
                onTrust = { toTrust = it },
                onStore = { browse.showStore = true },
            )
            list == null -> LinearProgressIndicator(Modifier.padding(contentPadding).fillMaxWidth())
            list.isEmpty() -> Text(
                "Belum ada ekstensi anime. Ketuk Toko untuk memasangnya.",
                Modifier.padding(contentPadding).padding(16.dp),
            )
            else -> LazyColumn(contentPadding = contentPadding) {
                list.forEach { extension ->
                    item(key = extension.pkgName) {
                        ListItem(
                            headlineContent = { Text(extension.name) },
                            supportingContent = { Text(extension.versionName) },
                            trailingContent = if (extension.isTrusted) {
                                null
                            } else {
                                { Button(onClick = { toTrust = extension }) { Text("Percaya") } }
                            },
                        )
                    }
                    items(extension.sources) { entry ->
                        ListItem(
                            headlineContent = { Text(entry.name) },
                            supportingContent = { Text(entry.lang) },
                            modifier = Modifier.clickable { browse.open(entry) }.padding(start = 24.dp),
                        )
                    }
                }
            }
        }
    }

    toTrust?.let { extension ->
        AlertDialog(
            onDismissRequest = { toTrust = null },
            title = { Text("Percaya ${extension.name}?") },
            text = { Text("Ekstensi menjalankan kodenya di dalam aplikasi. Percaya hanya jika yakin dengan pembuatnya.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        context.appGraph.trustExtension
                            .trust(extension.pkgName, extension.versionCode, extension.signatureHash)
                        toTrust = null
                        reload++
                    },
                ) { Text("Percaya") }
            },
            dismissButton = { TextButton(onClick = { toTrust = null }) { Text("Batal") } },
        )
    }
}

@Composable
private fun SavedRow(anime: SavedAnime, info: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(anime.title) },
        supportingContent = { Text(info) },
        leadingContent = {
            AsyncImage(
                model = anime.cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.width(40.dp).aspectRatio(2f / 3f),
            )
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun AnimeGrid(
    source: AnimeSource,
    state: AnimeGridState,
    contentPadding: PaddingValues,
    onOpen: (SAnime) -> Unit,
    onSearch: (String) -> Unit,
) {
    var text by remember(state) { mutableStateOf(state.query) }
    val focus = LocalFocusManager.current
    var retry by remember(state) { mutableIntStateOf(0) }
    var loading by remember(state) { mutableStateOf(state.loadedPage < state.page) }
    var error by remember(state) { mutableStateOf<String?>(null) }

    LaunchedEffect(state, state.page, retry) {
        val page = state.page
        if (state.loadedPage >= page) return@LaunchedEffect
        loading = true
        error = null
        try {
            val result = withContext(Dispatchers.IO) {
                if (state.query.isEmpty()) {
                    source.getPopularAnime(page)
                } else {
                    source.getSearchAnime(page, state.query, source.getFilterList())
                }
            }
            state.animes = (state.animes + result.animes).distinctBy { it.url }
            state.hasNext = result.hasNextPage
            state.loadedPage = page
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = e.message ?: e.javaClass.simpleName
        }
        loading = false
    }

    Column(Modifier.padding(contentPadding).padding(horizontal = 12.dp)) {
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        placeholder = { Text("Cari anime") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(
            onSearch = {
                focus.clearFocus()
                onSearch(text.trim())
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    LazyVerticalGrid(
        columns = GridCells.Adaptive(110.dp),
        state = state.scroll,
        contentPadding = PaddingValues(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.weight(1f),
    ) {
        items(state.animes, key = { it.url }) { anime ->
            Column(Modifier.clickable { onOpen(anime) }) {
                AsyncImage(
                    model = anime.thumbnail_url,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f),
                )
                Text(
                    anime.title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                error != null -> TextButton(onClick = { retry++ }) { Text("Gagal: $error. Coba lagi") }
                state.hasNext -> TextButton(onClick = { state.page++ }) { Text("Muat lagi") }
                state.animes.isEmpty() -> Text("Tidak ada anime")
            }
        }
    }
    }
}
