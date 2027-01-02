package eu.kanade.tachiyomi.animeextension

import tachiyomi.presentation.core.util.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import eu.kanade.presentation.library.components.BannerItem
import eu.kanade.presentation.library.components.BannerPager
import eu.kanade.tachiyomi.animesource.model.FetchType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import mihon.app.di.appGraph
import tachiyomi.domain.manga.model.MangaCover

private const val SIZE = 5
private const val RETRY_MILLIS = 60_000L

private var cache by mutableStateOf<List<Pair<SavedAnime, String>>>(emptyList())
private var cacheKey = emptySet<Long>()
private var lastAttempt = 0L

/** Rekomendasi dari beberapa ekstensi anime yang terpasang, tampilannya sama dengan komik. */
@Composable
internal fun AnimeRecommendationBanner(extensions: List<AnimeExtension>?, onOpen: (SavedAnime) -> Unit) {
    val context = LocalContext.current
    val show by remember { context.appGraph.uiPreferences.showAnimeBanner }.collectAsState()
    if (!show) return
    var loading by remember { mutableStateOf(cache.isEmpty()) }
    LaunchedEffect(extensions) {
        if (extensions == null) return@LaunchedEffect
        val disabled = AnimeSourceFilter.disabled(context)
        val usable = extensions.filterNot { it.isNsfw }
            .flatMap { it.sources }
            .filterNot { it.id.toString() in disabled }
        val key = usable.map { it.id }.toSet()
        val retry = cache.isEmpty() && System.currentTimeMillis() - lastAttempt >= RETRY_MILLIS
        if (key != cacheKey || retry) {
            val langs = context.appGraph.sourcePreferences.enabledLanguages.get()
            val sources = usable.filter { it.lang in langs || it.lang == "all" }
                .ifEmpty { usable }
                .shuffled()
                .take(SIZE)
            val found = coroutineScope {
                sources.map { source ->
                    async(Dispatchers.IO) {
                        try {
                            withTimeout(15_000) { source.getPopularAnime(1).animes }
                                .shuffled()
                                .take(SIZE)
                                .map {
                                    SavedAnime(
                                        sourceId = source.id,
                                        url = it.url,
                                        title = it.title,
                                        cover = it.thumbnail_url,
                                        seasons = it.fetch_type == FetchType.Seasons,
                                        memo = it.memo,
                                    ) to source.name
                                }
                        } catch (e: TimeoutCancellationException) {
                            emptyList()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            emptyList()
                        }
                    }
                }.awaitAll()
            }
            // Bergiliran supaya tiap ekstensi kebagian tempat
            cache = (0 until SIZE).flatMap { index -> found.mapNotNull { it.getOrNull(index) } }.take(SIZE)
            cacheKey = key
            lastAttempt = System.currentTimeMillis()
        }
        loading = false
    }

    BannerPager(
        cache.map { (anime, source) ->
            val cover = MangaCover(anime.url.hashCode().toLong(), anime.sourceId, false, anime.cover, null)
            BannerItem(anime.title, source, cover) { onOpen(anime) }
        },
        loading,
    )
}
