package eu.kanade.tachiyomi.animeextension

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import mihon.core.navigation.LocalBackButtonVisibility
import mihon.core.navigation.LocalNavigator
import tachiyomi.presentation.core.components.material.Scaffold

@Composable
fun AnimeExtensionsScreen() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val showBack = LocalBackButtonVisibility.current
    var extensions by remember { mutableStateOf<List<AnimeExtension>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var toTrust by remember { mutableStateOf<AnimeExtension?>(null) }
    var source by remember { mutableStateOf<AnimeSource?>(null) }

    LaunchedEffect(reload) { extensions = AnimeExtensionLoader.load(context) }
    BackHandler(enabled = source != null) { source = null }

    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = source?.name ?: "Ekstensi anime",
                navigateUp = {
                    if (source != null) source = null else navigator.pop()
                    Unit
                }.takeIf { source != null || showBack },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        val current = source
        val list = extensions
        when {
            current != null -> AnimeGrid(current, contentPadding)
            list == null -> LinearProgressIndicator(Modifier.padding(contentPadding).fillMaxWidth())
            list.isEmpty() -> Text(
                "Belum ada ekstensi anime. Pasang APK ekstensi anime (lib 14, 16, atau 17), lalu buka layar ini lagi.",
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
                            modifier = Modifier.clickable { source = entry }.padding(start = 24.dp),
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
private fun AnimeGrid(source: AnimeSource, contentPadding: PaddingValues) {
    var animes by remember(source) { mutableStateOf(emptyList<SAnime>()) }
    var page by remember(source) { mutableIntStateOf(1) }
    var retry by remember(source) { mutableIntStateOf(0) }
    var hasNext by remember(source) { mutableStateOf(false) }
    var loading by remember(source) { mutableStateOf(true) }
    var error by remember(source) { mutableStateOf<String?>(null) }

    LaunchedEffect(source, page, retry) {
        loading = true
        error = null
        try {
            val result = withContext(Dispatchers.IO) { source.getPopularAnime(page) }
            animes = (animes + result.animes).distinctBy { it.url }
            hasNext = result.hasNextPage
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = e.message ?: e.javaClass.simpleName
        }
        loading = false
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(110.dp),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(horizontal = 12.dp),
    ) {
        items(animes, key = { it.url }) { anime ->
            Column {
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
                hasNext -> TextButton(onClick = { page++ }) { Text("Muat lagi") }
                animes.isEmpty() -> Text("Tidak ada anime")
            }
        }
    }
}
