package eu.kanade.presentation.library.components

import tachiyomi.presentation.core.util.collectAsState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mihon.app.di.appGraph
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.domain.extension.model.ContentWarning
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.legacyLang

private const val BANNER_SIZE = 5
private const val RETRY_MILLIS = 60_000L

private var cache by mutableStateOf<List<Pair<Manga, String>>>(emptyList())
private var lastAttempt = 0L
private val lock = Mutex()

@Composable
internal fun RecommendationBanner() {
    val graph = LocalContext.current.appGraph
    val show by remember { graph.uiPreferences.showMangaBanner }.collectAsState()
    if (!show) return
    val navigator = LocalNavigator.current
    var loading by remember { mutableStateOf(cache.isEmpty()) }
    LaunchedEffect(Unit) {
        lock.withLock {
            // The banner re-enters composition on every scroll to the top, so a failed fetch must not repeat at once
            if (cache.isNotEmpty() || System.currentTimeMillis() - lastAttempt < RETRY_MILLIS) return@withLock
            val langs = graph.sourcePreferences.enabledLanguages.get()
            val disabled = graph.sourcePreferences.disabledSources.get()
            val sources = graph.extensionManager.loadedExtensionsFlow.first()
                .filter { it.contentWarning != ContentWarning.NSFW }
                .flatMap { it.sources }
                .filter { it.legacyLang in langs && it.id.toString() !in disabled }
                .shuffled()
                .take(BANNER_SIZE)
            if (sources.isEmpty()) return@withLock
            val found = coroutineScope {
                sources.map { source ->
                    async(Dispatchers.IO) {
                        try {
                            withTimeoutOrNull(15_000) {
                                source.getPopularManga(1).mangas.shuffled().take(BANNER_SIZE)
                                    .map { it.toDomainManga(source.id) }
                            }.orEmpty()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            emptyList()
                        }
                    }
                }.awaitAll().flatten()
            }
            val names = sources.associate { it.id to it.name }
            cache = graph.networkToLocalManga(found.shuffled().take(BANNER_SIZE))
                .map { it to names[it.source].orEmpty() }
            lastAttempt = System.currentTimeMillis()
        }
        loading = false
    }

    BannerPager(
        cache.map { (manga, source) -> BannerItem(manga.title, source, manga) { navigator.push(MangaRoute(manga.id)) } },
        loading,
    )
}

internal class BannerItem(val title: String, val source: String, val cover: Any, val onClick: () -> Unit)

@Composable
internal fun BannerPager(items: List<BannerItem>, loading: Boolean) {
    val pager = rememberPagerState { items.size }
    LaunchedEffect(items.size) {
        while (items.size > 1) {
            delay(4_000)
            // Banner bisa sudah tersusun tetapi belum digambar (mis. sesudah pustaka terisi dari cadangan).
            // Menggeser pager tanpa halaman terlihat membuat aplikasi crash "List is empty"
            if (pager.isScrollInProgress || pager.layoutInfo.visiblePagesInfo.isEmpty()) continue
            pager.animateScrollToPage((pager.currentPage + 1) % items.size)
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Brush.horizontalGradient(listOf(Color(0xFF4A3DA8), Color(0xFF1C1940)))),
            contentAlignment = Alignment.Center,
        ) {
            if (items.isEmpty()) {
                Text(
                    text = if (loading) "Mencari rekomendasi…" else "Rekomendasi belum tersedia. Periksa ekstensi dan internet.",
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(16.dp),
                )
            }
            HorizontalPager(state = pager) { page ->
                val item = items[page]
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(onClick = item.onClick)
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                    ) {
                        Text("Rekomendasi", color = Color(0xFFFFB629), style = MaterialTheme.typography.labelMedium)
                        Text(
                            text = item.title,
                            color = Color.White,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(item.source, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                    }
                    AsyncImage(
                        model = item.cover,
                        contentDescription = null,
                        modifier = Modifier
                            .width(112.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
        }
        if (items.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                repeat(items.size) { index ->
                    val selected = index == pager.currentPage
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 3.dp)
                            .size(width = if (selected) 22.dp else 7.dp, height = 7.dp)
                            .clip(CircleShape)
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            ),
                    )
                }
            }
        }
    }
}
