package eu.kanade.tachiyomi.animeextension

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.joinAll
import java.util.concurrent.atomic.AtomicInteger
import androidx.compose.ui.res.painterResource
import android.content.Context
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.util.rememberAnimatedVectorPainter
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SEpisode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import mihon.app.di.appGraph
import tachiyomi.core.common.util.system.logcat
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
fun AnimeNavigationBar(selected: Int, onSelect: (Int) -> Unit, onSwitch: () -> Unit) {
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
            // Tombol tukar komik/anime berada di antara Jelajahi dan Lainnya
            if (index == 4) {
                NavigationBarItem(
                    selected = false,
                    onClick = onSwitch,
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_swap_horiz_24dp),
                            contentDescription = "Pindah ke komik",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    },
                    label = {
                        Text(
                            "Anime",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                    },
                )
            }
            NavigationBarItem(
                selected = active,
                onClick = { onSelect(index) },
                icon = { Icon(painter = painter, contentDescription = null) },
                label = {
                    Text(
                        titles[index],
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}

@Serializable
data class AnimeUpdate(
    val anime: SavedAnime,
    val episodes: List<String>,
    val foundAt: Long = 0,
    // Alamat tiap episode, sejajar dengan [episodes]; kosong pada catatan lama
    val urls: List<String> = emptyList(),
)

object AnimeUpdates {
    private var version by mutableIntStateOf(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun knownKey(anime: SavedAnime) = "known|${anime.sourceId}|${anime.url}"

    private fun preferences(context: Context) =
        context.getSharedPreferences("anime_updates", Context.MODE_PRIVATE)

    var checking by mutableStateOf(false)
        private set
    var result by mutableStateOf<String?>(null)
        private set

    /** Jalan di luar layar, jadi tidak batal saat pindah tab. */
    fun checkAll(context: Context, library: List<SavedAnime>, sources: List<AnimeSource>) {
        if (checking) return
        checking = true
        result = null
        val app = context.applicationContext
        scope.launch {
            val limit = Semaphore(4)
            val lock = Mutex()
            val failed = AtomicInteger()
            library.map { saved ->
                launch {
                    limit.withPermit {
                        try {
                            val source = checkNotNull(sources.firstOrNull { it.id == saved.sourceId })
                            val episodes =
                                fetch(source, saved)
                            lock.withLock { record(app, saved, episodes) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            failed.incrementAndGet()
                        }
                    }
                }
            }.joinAll()
            result = if (failed.get() > 0) "${failed.get()} anime gagal diperiksa" else "Selesai diperiksa"
            checking = false
        }
    }

    /** Anime bermusim: gabungan episode semua musim. */
    suspend fun fetch(source: AnimeSource, anime: SavedAnime): List<SEpisode> {
        val entries = if (anime.seasons) {
            source.getAnimeSeasonUpdate(anime.toSAnime(), emptyList(), false, true).seasons
        } else {
            listOf(anime.toSAnime())
        }
        return entries.flatMap { source.getAnimeEpisodeUpdate(it, emptyList(), false, true).episodes }
    }

    /** Dipakai pemeriksaan otomatis; mengembalikan judul yang punya episode baru. */
    suspend fun checkInBackground(context: Context, library: List<SavedAnime>): List<String> {
        val limit = Semaphore(4)
        val lock = Mutex()
        val found = mutableListOf<String>()
        coroutineScope {
            library.forEach { saved ->
                launch {
                    limit.withPermit {
                        try {
                            val source = AnimeExtensionLoader.httpSource(context, saved.sourceId) ?: return@withPermit
                            val episodes = fetch(source, saved)
                            lock.withLock { if (record(context, saved, episodes)) found.add(saved.title) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            logcat(LogPriority.WARN, e) { "Gagal memeriksa: ${saved.title}" }
                        }
                    }
                }
            }
        }
        return found
    }

    fun move(context: Context, from: SavedAnime, to: SavedAnime) {
        val all = read(context).map {
            if (it.anime.sourceId != from.sourceId || it.anime.url != from.url) return@map it
            it.copy(anime = to, urls = emptyList())
        }
        preferences(context).edit().putString("entries", Json.encodeToString(all)).apply()
        version++
    }

    fun refresh() {
        version++
    }

    fun read(context: Context): List<AnimeUpdate> {
        version
        return preferences(context).readList("entries")
    }

    /**
     * Mencatat episode yang sudah ada saat anime disimpan, supaya rilis sesudahnya terhitung baru.
     * [episodes] null berarti daftarnya belum dimuat, jadi diambil dari sumber.
     */
    fun setBaseline(context: Context, anime: SavedAnime, episodes: List<SEpisode>?) {
        scope.launch {
            try {
                val current = episodes
                    ?.takeUnless { anime.seasons }
                    ?: AnimeExtensionLoader.httpSource(context, anime.sourceId)?.let { fetch(it, anime) }
                    ?: return@launch
                val urls = current.map { it.url }.toSet()
                preferences(context).edit().putStringSet(knownKey(anime), urls).apply()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "Daftar episode awal gagal dicatat: ${anime.title}" }
            }
        }
    }

    /** Mencatat episode yang ada sekarang; yang belum pernah tercatat masuk ke Pembaruan. */
    fun record(context: Context, anime: SavedAnime, episodes: List<SEpisode>): Boolean {
        if (episodes.isEmpty()) return false
        val key = knownKey(anime)
        val known = preferences(context).getStringSet(key, null)
        val fresh = if (known == null) emptyList() else episodes.filter { it.url !in known }
        preferences(context).edit().putStringSet(key, episodes.map { it.url }.toSet()).apply()
        if (fresh.isEmpty()) return false

        // Satu catatan per pemeriksaan, supaya tanggalnya tidak ikut bergeser
        val update = AnimeUpdate(anime, fresh.map { it.name }, System.currentTimeMillis(), fresh.map { it.url })
        val all = (listOf(update) + read(context)).take(100)
        preferences(context).edit().putString("entries", Json.encodeToString(all)).apply()
        version++
        return true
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
    val busy = AnimeUpdates.checking
    val message = AnimeUpdates.result
    val updates = AnimeUpdates.read(context)
    val timeZone = context.appGraph.timeZoneContext.currentTimeZone()

    LazyColumn(contentPadding = contentPadding) {
        item {
            Button(
                enabled = !busy && library.isNotEmpty(),
                modifier = Modifier.padding(horizontal = 12.dp),
                onClick = { AnimeUpdates.checkAll(context, library, sources) },
            ) { Text(if (busy) "Memeriksa…" else "Periksa pembaruan") }
        }
        message?.let { text -> item { Text(text, Modifier.padding(16.dp)) } }
        if (updates.isEmpty()) item { Text("Belum ada episode baru", Modifier.padding(16.dp)) }
        updates.groupBy { localDateOf(it.foundAt, timeZone) }.forEach { (date, group) ->
            item { DateHeader(date) }
            group.forEach { update ->
                items(update.episodes.withIndex().toList()) { (index, episode) ->
                    // Catatan lama tidak menyimpan alamat, jadi titiknya tetap ditampilkan
                    val url = update.urls.getOrNull(index)
                    val watched = url != null && WatchProgress.read(context, update.anime.episodeKey(url)) < 0
                    AnimeUpdateRow(update.anime, episode, unread = !watched) { onOpen(update.anime) }
                }
            }
        }
    }
}
