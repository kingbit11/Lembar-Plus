package eu.kanade.tachiyomi.animeextension

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeRelation
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import tachiyomi.domain.manga.model.MangaCover

/** Relasi dari ekstensi; kalau tidak ada, cari judul yang mirip di sumber yang sama. */
private suspend fun findRelated(source: AnimeSource, anime: SAnime): List<AnimeRelation> =
    withContext(Dispatchers.IO) {
        withTimeout(20_000) {
            val provided = try {
                if (source.supportsRelatedAnime) source.getRelatedAnimeList(anime) else emptyList()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                emptyList()
            }
            provided.filter { it.animes.isNotEmpty() }.ifEmpty {
                val query = anime.title.replace(Regex("[\\[(].*?[\\])]"), " ")
                    .split(Regex("[^\\p{L}\\p{N}']+"))
                    .filter { it.isNotEmpty() }
                    .take(2)
                    .joinToString(" ")
                val found = source.getSearchAnime(1, query, source.getFilterList()).animes
                    .filterNot { it.url == anime.url }
                    .take(20)
                listOf(AnimeRelation("Judul terkait", found)).filter { it.animes.isNotEmpty() }
            }
        }
    }

@Composable
internal fun RelatedAnime(source: AnimeSource, anime: SAnime, onOpen: (SAnime) -> Unit) {
    var show by rememberSaveable { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<Result<List<AnimeRelation>>?>(null) }
    LaunchedEffect(show, attempt) {
        if (!show || result?.isSuccess == true) return@LaunchedEffect
        result = null
        result = try {
            Result.success(findRelated(source, anime))
        } catch (e: TimeoutCancellationException) {
            Result.failure(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }
    Column {
        TextButton(onClick = { show = !show }, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(if (show) "Sembunyikan anime serupa" else "Lihat anime serupa")
        }
        val groups = result?.getOrNull()
        when {
            !show -> Unit
            result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            groups == null -> TextButton(onClick = { attempt++ }) { Text("Gagal memuat. Coba lagi") }
            groups.isEmpty() -> Text("Tidak ada yang mirip", Modifier.padding(horizontal = 16.dp))
            else -> groups.forEach { group ->
                Text(group.name, Modifier.padding(16.dp, 4.dp), style = MaterialTheme.typography.titleSmall)
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(group.animes) { item ->
                        Column(Modifier.width(104.dp).clickable { onOpen(item) }) {
                            AsyncImage(
                                model = MangaCover(
                                    item.url.hashCode().toLong(), source.id, false, item.thumbnail_url, null,
                                ),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(104.dp, 148.dp).clip(MaterialTheme.shapes.small),
                            )
                            Text(
                                item.title,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}
