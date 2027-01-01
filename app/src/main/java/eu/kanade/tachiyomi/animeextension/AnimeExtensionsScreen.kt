package eu.kanade.tachiyomi.animeextension

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.more.MoreScreen
import eu.kanade.presentation.more.settings.screen.SettingsDataScreen
import eu.kanade.presentation.more.settings.screen.openSettings
import eu.kanade.tachiyomi.ui.home.SectionSwitch
import eu.kanade.tachiyomi.ui.more.DownloadQueueState
import eu.kanade.tachiyomi.ui.more.MoreViewModel
import mihon.core.navigation.AboutRoute
import mihon.presentation.core.util.isTabletUi
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import mihon.app.di.appGraph
import mihon.core.navigation.LocalNavigator
import tachiyomi.presentation.core.components.material.Scaffold

/** Posisi jelajah disimpan di sini agar tidak hilang saat kembali dari pemutar. */
class AnimeBrowseViewModel : ViewModel() {
    var source by mutableStateOf<AnimeSource?>(null)
        private set
    var grid by mutableStateOf(AnimeGridState())
        private set
    private var fromLibrary = false
    var filters by mutableStateOf(AnimeFilterList())
        private set
    var showStore by mutableStateOf(false)
    var tab by mutableIntStateOf(SectionSwitch.animeTab ?: 0)
    var overlay by mutableStateOf<AnimePage?>(null)
    var browsePage = 0

    // Anime yang diketuk sebelum ekstensinya selesai dimuat
    var waiting: SavedAnime? = null

    // Alamat anime dan nama episode yang langsung diputar dari "Lanjut tonton"
    var resume by mutableStateOf<Pair<String, String>?>(null)

    // Ekstensi baru membaca pengaturannya setelah dibuat ulang
    var sourceOutdated = false
        private set

    fun expectNewSettings() {
        sourceOutdated = true
    }

    fun refreshSource(loaded: List<AnimeSource>) {
        if (!sourceOutdated) return
        sourceOutdated = false
        clearVideoCache()
        val fresh = loaded.firstOrNull { it.id == source?.id } ?: return
        source = fresh
        filters = filtersOf(fresh)
        grid = AnimeGridState(grid.listing, grid.query)
    }

    fun showTab(index: Int) {
        waiting = null
        showStore = false
        overlay = null
        source = null
        stack.clear()
        tab = index
    }

    // Anime yang sedang dibuka; musim ditumpuk di atas anime induknya
    val stack = mutableStateListOf<SAnime>()

    fun open(entry: AnimeSource, listing: AnimeListing = AnimeListing.Popular) {
        waiting = null
        fromLibrary = false
        stack.clear()
        filters = filtersOf(entry)
        grid = AnimeGridState(listing)
        source = entry
    }

    private fun filtersOf(entry: AnimeSource): AnimeFilterList =
        runCatching { entry.getFilterList() }.getOrDefault(AnimeFilterList())

    fun showListing(listing: AnimeListing) {
        resetFilters()
        grid = AnimeGridState(listing)
    }

    fun resetFilters() {
        source?.let { filters = filtersOf(it) }
    }

    fun applyFilters() {
        grid = AnimeGridState(AnimeListing.Search, grid.query, filters)
    }

    fun openSaved(entry: AnimeSource, anime: SAnime) {
        open(entry)
        fromLibrary = true
        stack.add(anime)
    }

    fun search(query: String) {
        grid = AnimeGridState(if (query.isEmpty()) AnimeListing.Popular else AnimeListing.Search, query, filters)
    }

    fun back() {
        if (showStore) {
            showStore = false
        } else if (source == null) {
            val current = overlay
            if (current == null) {
                tab = 0
            } else {
                // Dari pencarian migrasi, mundur ke daftar anime yang dipindahkan
                overlay = (current as? AnimePage.Search)?.state?.from?.let { AnimePage.MigrateList(it.sourceId) }
            }
        } else if (stack.isNotEmpty()) {
            stack.removeAt(stack.lastIndex)
            if (stack.isEmpty() && fromLibrary) source = null
        } else if (grid.listing == AnimeListing.Search) {
            showListing(AnimeListing.Popular)
        } else {
            source = null
        }
    }
}

enum class AnimeListing { Popular, Latest, Search }

class AnimeGridState(
    val listing: AnimeListing = AnimeListing.Popular,
    val query: String = "",
    val filters: AnimeFilterList? = null,
) {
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
    val isTabletUi = isTabletUi()
    var extensions by remember { mutableStateOf(AnimeExtensionLoader.cached) }
    var reload by remember { mutableIntStateOf(0) }
    var toTrust by remember { mutableStateOf<AnimeExtension?>(null) }
    val browse = viewModel { AnimeBrowseViewModel() }
    val more = metroViewModel<MoreViewModel>()
    val library = remember { AnimeLibrary(context) }
    val source = browse.source
    val anime = browse.stack.lastOrNull()
    val overlay = browse.overlay

    var confirmClearHistory by remember { mutableStateOf(false) }

    LaunchedEffect(reload) {
        // reload masih 0 berarti layar ini baru diintip lewat gestur kembali, belum benar-benar dibuka
        val loaded = AnimeExtensionLoader.load(context, force = reload > 0 && browse.sourceOutdated)
        if (reload > 0) browse.refreshSource(loaded.flatMap { it.sources })
        extensions = loaded
    }
    LaunchedEffect(SectionSwitch.animeTab) {
        SectionSwitch.animeTab?.let {
            browse.showTab(it)
            SectionSwitch.animeTab = null
        }
    }
    BackHandler(enabled = source != null || browse.showStore || overlay != null || browse.tab != 0) { browse.back() }
    // Pindai ulang setelah kembali dari pemasang Android
    LifecycleResumeEffect(Unit) {
        reload++
        onPauseOrDispose {}
    }

    Scaffold(
        topBar = { scrollBehavior ->
            // Jelajahi dan Lainnya punya bilah atas sendiri, sama seperti komik
            if (browse.showStore || (source == null && (overlay != null || browse.tab < 3))) {
                val title = when {
                    browse.showStore -> "Toko ekstensi anime"
                    overlay == AnimePage.Queue -> "Antrean unduhan"
                    overlay == AnimePage.Stats -> "Statistik"
                    overlay == AnimePage.Categories -> "Kategori"
                    overlay is AnimePage.MigrateList -> "Migrasi"
                    overlay is AnimePage.Search -> if (overlay.state.from != null) "Migrasi" else "Pencarian Global"
                    else -> "${animeTabTitles()[browse.tab]} Anime"
                }
                val up: () -> Unit = { browse.back() }
                AppBar(
                    title = title,
                    navigateUp = up.takeIf { browse.showStore || overlay != null },
                    actions = {
                        if (!browse.showStore && overlay == null && browse.tab == 2) {
                            TextButton(onClick = { confirmClearHistory = true }) { Text("Hapus") }
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
            }
        },
        bottomBar = {
            if (source == null && !browse.showStore && overlay == null) {
                AnimeNavigationBar(
                    selected = browse.tab,
                    onSelect = {
                        browse.waiting = null
                        browse.tab = it
                    },
                    onSwitch = {
                        SectionSwitch.comicTab = browse.tab
                        navigator.pop()
                    },
                )
            }
        },
    ) { contentPadding ->
        val list = extensions
        val sources = list.orEmpty().flatMap { it.sources }
        val disabled = AnimeSourceFilter.disabled(context)
        val enabled = sources.filterNot { it.id.toString() in disabled }
        val openSaved: (SavedAnime) -> Unit = { saved ->
            val owner = sources.firstOrNull { it.id == saved.sourceId }
            when {
                owner != null -> browse.openSaved(owner, saved.toSAnime())
                // Dibuka sendiri begitu ekstensinya siap
                list == null -> {
                    browse.waiting = saved
                    Toast.makeText(context, "Memuat ekstensi…", Toast.LENGTH_SHORT).show()
                }
                AnimeDownloads.episodes(context, saved).isNotEmpty() ->
                    browse.openSaved(MissingAnimeSource(saved.sourceId), saved.toSAnime())
                else -> {
                    browse.resume = null
                    Toast.makeText(context, "Ekstensi tidak terpasang", Toast.LENGTH_SHORT).show()
                }
            }
        }
        LaunchedEffect(list) {
            val waiting = browse.waiting
            if (list != null && waiting != null) {
                browse.waiting = null
                openSaved(waiting)
            }
        }
        val bottom = PaddingValues(bottom = contentPadding.calculateBottomPadding())
        val inner = Modifier.padding(bottom).consumeWindowInsets(bottom)
        when {
            browse.showStore -> AnimeStore(contentPadding, reload) { reload++ }
            source != null && anime != null -> key(anime) {
                AnimeDetail(
                    source,
                    anime,
                    library,
                    contentPadding,
                    autoPlay = browse.resume?.takeIf { it.first == anime.url }?.second,
                    onAutoPlayed = { browse.resume = null },
                    onOpenSeason = { browse.stack.add(it) },
                    onBack = browse::back,
                    onSearch = {
                        if (source is MissingAnimeSource) {
                            Toast.makeText(context, source.name, Toast.LENGTH_SHORT).show()
                        } else {
                            browse.stack.clear()
                            browse.search(it)
                        }
                    },
                )
            }
            // Punya bilah atas sendiri, sama seperti jelajah sumber komik
            source != null -> AnimeSourceBrowse(source, browse, library)
            overlay == AnimePage.Queue -> AnimeQueue(contentPadding, library, sources)
            overlay == AnimePage.Stats -> AnimeStatsPage(contentPadding, library, sources.size)
            overlay == AnimePage.Categories -> AnimeCategoriesPage(contentPadding)
            overlay is AnimePage.MigrateList -> AnimeMigrateList(
                contentPadding,
                library.entries.filter { it.sourceId == overlay.sourceId },
                enabled.filterNot { it.id == overlay.sourceId },
                library,
            ) { browse.overlay = AnimePage.Search(AnimeSearchState(it.title, from = it)) }
            overlay is AnimePage.Search && overlay.state.from != null -> AnimeMigrateSearch(
                contentPadding,
                enabled,
                overlay.state,
                library,
                onDone = { browse.overlay = null },
            )
            overlay is AnimePage.Search -> AnimeGlobalSearch(
                contentPadding,
                enabled,
                overlay.state,
                onSeeAll = { owner ->
                    browse.open(owner)
                    browse.search(overlay.state.submitted)
                },
            ) { owner, picked ->
                browse.openSaved(owner, picked)
            }
            browse.tab == 0 -> AnimeLibraryTab(contentPadding, library, list, openSaved, openSaved)
            browse.tab == 1 -> AnimeUpdatesTab(contentPadding, library.entries, sources, openSaved)
            browse.tab == 2 -> AnimeHistoryTab(contentPadding, library, openSaved) {
                browse.resume = it.anime.url to it.episodeName
                openSaved(it.anime)
            }
            browse.tab == 3 -> Box(inner) {
                AnimeBrowseTab(
                    extensions = list.orEmpty(),
                    library = library.entries,
                    initialPage = browse.browsePage,
                    onPageChange = { browse.browsePage = it },
                    onOpen = { entry, listing -> browse.open(entry, listing) },
                    onTrust = { toTrust = it },
                    onStore = { browse.showStore = true },
                    onGlobalSearch = { browse.overlay = AnimePage.Search(AnimeSearchState()) },
                    onMigrate = { browse.overlay = AnimePage.MigrateList(it) },
                    onChanged = { reload++ },
                )
            }
            else -> Box(inner) {
                // Layar yang sama dengan Lainnya komik, hanya tujuan kotaknya yang berbeda
                val pending = AnimeDownloads.pending.size
                MoreScreen(
                    downloadQueueStateProvider = {
                        if (pending > 0) DownloadQueueState.Downloading(pending) else DownloadQueueState.Stopped
                    },
                    downloadedOnly = more.downloadedOnly,
                    onDownloadedOnlyChange = { more.downloadedOnly = it },
                    incognitoMode = more.incognitoMode,
                    onIncognitoModeChange = { more.incognitoMode = it },
                    onClickDownloadQueue = { browse.overlay = AnimePage.Queue },
                    onClickCategories = { browse.overlay = AnimePage.Categories },
                    onClickStats = { browse.overlay = AnimePage.Stats },
                    onClickDataAndStorage = { navigator.openSettings(SettingsDataScreen, isTabletUi) },
                    onClickSettings = { navigator.openSettings(twoPane = isTabletUi) },
                    onClickSupport = {},
                    onClickAbout = { navigator.openSettings(AboutRoute, isTabletUi) },
                )
            }
        }
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text("Hapus semua riwayat tonton?") },
            text = { Text("Posisi tonton tiap episode tidak ikut terhapus.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        WatchHistory.clear(context)
                        confirmClearHistory = false
                    },
                ) { Text("Hapus semua") }
            },
            dismissButton = { TextButton(onClick = { confirmClearHistory = false }) { Text("Batal") } },
        )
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
