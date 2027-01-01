package eu.kanade.tachiyomi.animeextension

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.browse.components.BrowseSourceLoadingItem
import eu.kanade.presentation.browse.components.InLibraryBadge
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.presentation.library.components.CommonMangaItemDefaults
import eu.kanade.presentation.library.components.MangaCompactGridItem
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mihon.core.navigation.AnimeSourcePreferencesRoute
import mihon.core.navigation.LocalNavigator
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.Verified
import mihon.icons.materialsymbols.roundedfilled.Favorite
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.CheckboxItem
import tachiyomi.presentation.core.components.CollapsibleBox
import tachiyomi.presentation.core.components.HeadingItem
import tachiyomi.presentation.core.components.SelectItem
import tachiyomi.presentation.core.components.SortItem
import tachiyomi.presentation.core.components.TextItem
import tachiyomi.presentation.core.components.TriStateItem
import tachiyomi.presentation.core.components.material.Button
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.plus

/** Jelajah satu sumber: Populer, Terbaru, Filter, dan pencarian, seperti komik. */
@Composable
fun AnimeSourceBrowse(source: AnimeSource, browse: AnimeBrowseViewModel, library: AnimeLibrary) {
    val context = LocalContext.current
    val state = browse.grid
    var text by remember(state) { mutableStateOf(state.query.takeIf { it.isNotEmpty() }) }
    var showFilters by remember { mutableStateOf(false) }
    var retry by remember(state) { mutableIntStateOf(0) }
    var loading by remember(state) { mutableStateOf(state.loadedPage < state.page) }
    var error by remember(state) { mutableStateOf<String?>(null) }
    val http = source as? AnimeHttpSource
    val navigator = LocalNavigator.current

    LaunchedEffect(state, state.page, retry) {
        val page = state.page
        if (state.loadedPage >= page) return@LaunchedEffect
        loading = true
        error = null
        try {
            val result = withContext(Dispatchers.IO) {
                when (state.listing) {
                    AnimeListing.Popular -> source.getPopularAnime(page)
                    AnimeListing.Latest -> source.getLatestUpdates(page)
                    AnimeListing.Search ->
                        source.getSearchAnime(page, state.query, state.filters ?: source.getFilterList())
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

    fun toggleLibrary(anime: SAnime) {
        val added = !library.contains(source.id, anime.url)
        library.toggle(
            SavedAnime(
                sourceId = source.id,
                url = anime.url,
                title = anime.title,
                cover = anime.thumbnail_url,
                seasons = anime.fetch_type == FetchType.Seasons,
                memo = anime.memo,
            ),
        )
        val message = if (added) "Ditambahkan ke pustaka" else "Dihapus dari pustaka"
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    Scaffold(
        topBar = {
            Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
                SearchToolbar(
                    searchQuery = text,
                    onChangeSearchQuery = { text = it },
                    navigateUp = { browse.back() },
                    titleContent = { AppBarTitle(source.name) },
                    onSearch = { browse.search(it.trim()) },
                    onClickCloseSearch = {
                        text = null
                        if (state.query.isNotEmpty()) browse.showListing(AnimeListing.Popular)
                    },
                    actions = {
                        val webViewTitle = stringResource(MR.strings.action_open_in_web_view)
                        val settingsTitle = stringResource(MR.strings.action_settings)
                        AppBarActions(
                            buildList<AppBar.AppBarAction> {
                                if (http != null) {
                                    add(
                                        AppBar.OverflowAction(
                                            title = webViewTitle,
                                            onClick = {
                                                runCatching {
                                                    context.startActivity(
                                                        WebViewActivity.newIntent(
                                                            context,
                                                            http.getHomeUrl(),
                                                            title = source.name,
                                                        ),
                                                    )
                                                }
                                            },
                                        ),
                                    )
                                }
                                if (source is ConfigurableAnimeSource) {
                                    add(
                                        AppBar.OverflowAction(
                                            title = settingsTitle,
                                            onClick = {
                                                browse.expectNewSettings()
                                                navigator.push(AnimeSourcePreferencesRoute(source.id))
                                            },
                                        ),
                                    )
                                }
                            },
                        )
                    },
                )
                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = MaterialTheme.padding.small),
                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                ) {
                    ListingChip(
                        selected = state.listing == AnimeListing.Popular,
                        icon = MaterialSymbols.RoundedFilled.Favorite,
                        label = stringResource(MR.strings.popular),
                        onClick = { browse.showListing(AnimeListing.Popular) },
                    )
                    if (source.supportsLatest) {
                        ListingChip(
                            selected = state.listing == AnimeListing.Latest,
                            icon = MaterialSymbols.Rounded.Verified,
                            label = stringResource(MR.strings.latest),
                            onClick = { browse.showListing(AnimeListing.Latest) },
                        )
                    }
                    if (browse.filters.isNotEmpty()) {
                        ListingChip(
                            selected = state.listing == AnimeListing.Search,
                            icon = MaterialSymbols.Rounded.FilterList,
                            label = stringResource(MR.strings.action_filter),
                            onClick = { showFilters = true },
                        )
                    }
                }
                HorizontalDivider()
            }
        },
    ) { contentPadding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(110.dp),
            state = state.scroll,
            contentPadding = contentPadding + PaddingValues(8.dp),
            verticalArrangement = Arrangement.spacedBy(CommonMangaItemDefaults.GridVerticalSpacer),
            horizontalArrangement = Arrangement.spacedBy(CommonMangaItemDefaults.GridHorizontalSpacer),
        ) {
            items(state.animes, key = { it.url }) { anime ->
                val favorite = library.contains(source.id, anime.url)
                MangaCompactGridItem(
                    coverData = MangaCover(anime.url.hashCode().toLong(), source.id, false, anime.thumbnail_url, null),
                    onClick = { browse.stack.add(anime) },
                    onLongClick = { toggleLibrary(anime) },
                    title = anime.title,
                    coverAlpha = if (favorite) CommonMangaItemDefaults.BrowseFavoriteCoverAlpha else 1f,
                    coverBadgeStart = { InLibraryBadge(enabled = favorite) },
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                when {
                    loading -> BrowseSourceLoadingItem()
                    error != null -> TextButton(onClick = { retry++ }) { Text("Gagal: $error. Coba lagi") }
                    // Halaman berikutnya dimuat sendiri saat sampai bawah
                    state.hasNext -> LaunchedEffect(state.loadedPage) {
                        if (state.loadedPage == state.page) state.page++
                    }
                    state.animes.isEmpty() ->
                        Text(stringResource(MR.strings.no_results_found), Modifier.padding(16.dp))
                }
            }
        }
    }

    if (showFilters) {
        AnimeFilterSheet(browse, onDismiss = { showFilters = false })
    }
}

@Composable
private fun ListingChip(selected: Boolean, icon: ImageVector, label: String, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(FilterChipDefaults.IconSize),
            )
        },
        label = { Text(label) },
    )
}

@Composable
private fun AnimeFilterSheet(browse: AnimeBrowseViewModel, onDismiss: () -> Unit) {
    // Isi filter bukan state Compose, jadi angka ini dinaikkan supaya barisnya digambar ulang
    val revision = remember { mutableIntStateOf(0) }
    AdaptiveSheet(onDismissRequest = onDismiss) {
        LazyColumn {
            stickyHeader {
                Row(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.background)
                        .padding(8.dp),
                ) {
                    TextButton(
                        onClick = {
                            browse.resetFilters()
                            revision.intValue++
                        },
                    ) {
                        Text(stringResource(MR.strings.action_reset))
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    Button(
                        onClick = {
                            browse.applyFilters()
                            onDismiss()
                        },
                    ) {
                        Text(stringResource(MR.strings.action_filter))
                    }
                }
                HorizontalDivider()
            }
            items(browse.filters) { FilterRow(it, revision) }
        }
    }
}

@Composable
private fun FilterRow(filter: AnimeFilter<*>, revision: MutableIntState) {
    revision.intValue
    val update: () -> Unit = { revision.intValue++ }
    when (filter) {
        is AnimeFilter.Header -> HeadingItem(filter.name)
        is AnimeFilter.Separator -> HorizontalDivider()
        is AnimeFilter.CheckBox -> CheckboxItem(label = filter.name, checked = filter.state) {
            filter.state = !filter.state
            update()
        }
        is AnimeFilter.TriState -> {
            val current = when (filter.state) {
                AnimeFilter.TriState.STATE_INCLUDE -> TriState.ENABLED_IS
                AnimeFilter.TriState.STATE_EXCLUDE -> TriState.ENABLED_NOT
                else -> TriState.DISABLED
            }
            TriStateItem(label = filter.name, state = current) {
                filter.state = when (current.next()) {
                    TriState.DISABLED -> AnimeFilter.TriState.STATE_IGNORE
                    TriState.ENABLED_IS -> AnimeFilter.TriState.STATE_INCLUDE
                    TriState.ENABLED_NOT -> AnimeFilter.TriState.STATE_EXCLUDE
                }
                update()
            }
        }
        is AnimeFilter.Text -> key(filter) {
            TextItem(label = filter.name, initialValue = filter.state) {
                filter.state = it
                update()
            }
        }
        is AnimeFilter.Select<*> -> SelectItem(
            label = filter.name,
            options = filter.values,
            selectedIndex = filter.state,
        ) {
            filter.state = it
            update()
        }
        is AnimeFilter.Sort -> CollapsibleBox(heading = filter.name) {
            revision.intValue
            Column {
                filter.values.forEachIndexed { index, item ->
                    val selection = filter.state
                    val selected = selection?.takeIf { it.index == index }
                    SortItem(
                        label = item,
                        sortDescending = selected?.let { !it.ascending },
                        onClick = {
                            val ascending = if (selected != null) {
                                !selected.ascending
                            } else {
                                selection?.ascending ?: true
                            }
                            filter.state = AnimeFilter.Sort.Selection(index, ascending)
                            update()
                        },
                    )
                }
            }
        }
        is AnimeFilter.Group<*> -> CollapsibleBox(heading = filter.name) {
            Column {
                filter.state.filterIsInstance<AnimeFilter<*>>().forEach { FilterRow(it, revision) }
            }
        }
    }
}
