package eu.kanade.tachiyomi.animeextension

import eu.kanade.presentation.components.ContinueCard
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.util.rememberIs24HourSystem
import eu.kanade.tachiyomi.util.lang.toLocalDate
import eu.kanade.tachiyomi.util.lang.toTimestampString
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.Favorite
import mihon.icons.materialsymbols.roundedfilled.Circle
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import kotlin.time.Instant
import tachiyomi.domain.manga.model.MangaCover as MangaCoverData

/** null untuk catatan lama yang belum menyimpan waktu. */
fun localDateOf(millis: Long, timeZone: TimeZone): LocalDate? = millis.takeIf { it > 0 }?.toLocalDate(timeZone)

@Composable
fun DateHeader(date: LocalDate?) {
    ListGroupHeader(text = if (date == null) "Sebelumnya" else relativeDateText(date))
}

private fun coverOf(anime: SavedAnime) =
    MangaCoverData(anime.url.hashCode().toLong(), anime.sourceId, false, anime.cover, null)

@Composable
fun AnimeHistoryTab(
    contentPadding: PaddingValues,
    library: AnimeLibrary,
    onOpen: (SavedAnime) -> Unit,
    onResume: (HistoryEntry) -> Unit,
) {
    val context = LocalContext.current
    val locale = LocalLocale.current
    val is24HourSystem = rememberIs24HourSystem()
    val timeFormat by remember { context.appGraph.uiPreferences.timeFormat }.collectAsState()
    val timeFormatter = remember(timeFormat, locale, is24HourSystem) {
        UiPreferences.timeFormat(timeFormat, locale.platformLocale, is24HourSystem)
    }
    val timeZone = context.appGraph.timeZoneContext.currentTimeZone()
    val history = WatchHistory.read(context)

    LazyColumn(contentPadding = contentPadding) {
        if (history.isEmpty()) item { Text("Belum ada riwayat tonton", Modifier.padding(16.dp)) }
        history.firstOrNull()?.let { latest ->
            item {
                ContinueCard(
                    label = "Lanjut tonton",
                    title = latest.anime.title,
                    subtitle = latest.episodeName,
                    cover = coverOf(latest.anime),
                    onClick = { onResume(latest) },
                )
            }
        }
        history.groupBy { localDateOf(it.watchedAt, timeZone) }.forEach { (date, group) ->
            item { DateHeader(date) }
            items(group) { entry ->
                val time = if (entry.watchedAt > 0) {
                    Instant.fromEpochMilliseconds(entry.watchedAt).toTimestampString(timeFormatter, timeZone)
                } else {
                    ""
                }
                AnimeHistoryRow(
                    entry = entry,
                    time = time,
                    saved = library.contains(entry.anime.sourceId, entry.anime.url),
                    onOpen = { onOpen(entry.anime) },
                    onFavorite = { library.toggle(entry.anime) },
                    onDelete = { WatchHistory.remove(context, entry) },
                )
            }
        }
    }
}

/** Susunannya sama dengan baris riwayat komik. */
@Composable
private fun AnimeHistoryRow(
    entry: HistoryEntry,
    time: String,
    saved: Boolean,
    onOpen: () -> Unit,
    onFavorite: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onOpen)
            .height(112.dp)
            .padding(MaterialTheme.padding.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MangaCover.Book(
            modifier = Modifier.fillMaxHeight(),
            data = coverOf(entry.anime),
            onClick = onOpen,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = MaterialTheme.padding.medium, end = MaterialTheme.padding.small),
        ) {
            val textStyle = MaterialTheme.typography.bodyMedium
            Text(
                text = entry.anime.title,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = textStyle,
            )
            Text(
                text = listOf(entry.episodeName, time).filter { it.isNotEmpty() }.joinToString(" - "),
                modifier = Modifier.padding(top = 4.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = textStyle,
            )
            Text(
                text = stringResource(MR.strings.action_resume),
                modifier = Modifier.padding(top = 4.dp),
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
                style = textStyle,
            )
        }
        if (!saved) {
            IconButton(onClick = onFavorite) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Favorite,
                    contentDescription = stringResource(MR.strings.add_to_library),
                )
            }
        }
        IconButton(onClick = onDelete) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Delete,
                contentDescription = stringResource(MR.strings.action_delete),
            )
        }
    }
}

/** Susunannya sama dengan baris pembaruan komik. */
@Composable
fun AnimeUpdateRow(anime: SavedAnime, episode: String, unread: Boolean, onOpen: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onOpen)
            .height(56.dp)
            .padding(horizontal = MaterialTheme.padding.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MangaCover.Square(
            modifier = Modifier
                .padding(vertical = 6.dp)
                .fillMaxHeight(),
            data = coverOf(anime),
            onClick = onOpen,
        )
        Column(
            modifier = Modifier
                .padding(horizontal = MaterialTheme.padding.medium)
                .weight(1f),
        ) {
            Text(
                text = anime.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (unread) {
                    Icon(
                        imageVector = MaterialSymbols.RoundedFilled.Circle,
                        contentDescription = stringResource(MR.strings.unread),
                        modifier = Modifier
                            .height(8.dp)
                            .padding(end = 4.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    text = episode,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
