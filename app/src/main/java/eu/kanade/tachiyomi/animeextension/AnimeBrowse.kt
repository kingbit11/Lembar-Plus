package eu.kanade.tachiyomi.animeextension

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import eu.kanade.presentation.browse.components.BaseBrowseItem
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.util.system.LocaleHelper
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.Keep
import mihon.icons.materialsymbols.rounded.VerifiedUser
import mihon.icons.materialsymbols.roundedfilled.Keep
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.SECONDARY_ALPHA
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.theme.header
import tachiyomi.presentation.core.util.secondaryItemAlpha

/** Ikon aplikasi ekstensi, sama seperti di daftar ekstensi komik. */
@Composable
fun AnimeExtensionIcon(pkgName: String?) {
    val context = LocalContext.current
    val icon = remember(pkgName) {
        pkgName?.let {
            runCatching { context.packageManager.getApplicationIcon(it).toBitmap().asImageBitmap() }.getOrNull()
        }
    }
    if (icon != null) {
        Image(bitmap = icon, contentDescription = null, modifier = Modifier.size(48.dp))
    } else {
        Image(
            painter = painterResource(R.mipmap.ic_default_source),
            contentDescription = null,
            modifier = Modifier.size(48.dp),
        )
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        style = MaterialTheme.typography.header,
    )
}

@Composable
private fun SourceRow(
    source: AnimeSource,
    pkgName: String?,
    pinned: Boolean,
    onOpen: (AnimeListing) -> Unit,
    onPin: () -> Unit,
) {
    val context = LocalContext.current
    BaseBrowseItem(
        modifier = Modifier
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        onClickItem = { onOpen(AnimeListing.Popular) },
        onLongClickItem = onPin,
        icon = { AnimeExtensionIcon(pkgName) },
        action = {
            if (source.supportsLatest) {
                TextButton(onClick = { onOpen(AnimeListing.Latest) }) {
                    Text(stringResource(MR.strings.latest))
                }
            }
            IconButton(onClick = onPin) {
                Icon(
                    imageVector = if (pinned) MaterialSymbols.RoundedFilled.Keep else MaterialSymbols.Rounded.Keep,
                    tint = if (pinned) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onBackground.copy(alpha = SECONDARY_ALPHA)
                    },
                    contentDescription = stringResource(
                        if (pinned) MR.strings.action_unpin else MR.strings.action_pin,
                    ),
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = MaterialTheme.padding.medium)
                .weight(1f),
        ) {
            Text(
                text = source.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = LocaleHelper.getSourceDisplayName(source.lang, context),
                modifier = Modifier.secondaryItemAlpha(),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ExtensionRow(extension: AnimeExtension, onTrust: () -> Unit) {
    val context = LocalContext.current
    val language = extension.sources.map { it.lang }.distinct().singleOrNull()
    val facts = listOfNotNull(
        language?.let { LocaleHelper.getSourceDisplayName(it, context) },
        extension.versionName,
    )
    BaseBrowseItem(
        modifier = Modifier
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer),
        onClickItem = { if (!extension.isTrusted) onTrust() },
        icon = { AnimeExtensionIcon(extension.pkgName) },
        action = {
            if (!extension.isTrusted) {
                IconButton(onClick = onTrust) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.VerifiedUser,
                        contentDescription = stringResource(MR.strings.ext_trust),
                    )
                }
            }
            IconButton(
                onClick = {
                    val uri = "package:${extension.pkgName}".toUri()
                    context.startActivity(Intent(Intent.ACTION_DELETE, uri))
                },
            ) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Delete,
                    contentDescription = stringResource(MR.strings.ext_uninstall),
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .padding(start = MaterialTheme.padding.medium)
                .weight(1f),
        ) {
            Text(
                text = extension.name.removePrefix("Aniyomi: "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = facts.joinToString(" \u2022 "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!extension.isTrusted) {
                Text(
                    text = stringResource(MR.strings.ext_untrusted),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
fun AnimeBrowseTab(
    contentPadding: PaddingValues,
    extensions: List<AnimeExtension>,
    onOpen: (AnimeSource, AnimeListing) -> Unit,
    onTrust: (AnimeExtension) -> Unit,
    onStore: () -> Unit,
) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("anime_browse", Context.MODE_PRIVATE) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var pinned by remember { mutableStateOf(preferences.getStringSet("pinned", null).orEmpty().toSet()) }
    val lastUsed = preferences.getString("last", null)

    fun open(source: AnimeSource, listing: AnimeListing) {
        preferences.edit().putString("last", source.id.toString()).apply()
        onOpen(source, listing)
    }

    fun togglePin(source: AnimeSource) {
        val id = source.id.toString()
        pinned = if (id in pinned) pinned - id else pinned + id
        preferences.edit().putStringSet("pinned", pinned).apply()
    }

    val packages = extensions.flatMap { extension -> extension.sources.map { it.id to extension.pkgName } }.toMap()
    val sources = extensions.flatMap { it.sources }
    val lastTitle = stringResource(MR.strings.last_used_source)
    val pinnedTitle = stringResource(MR.strings.pinned_sources)
    val groups = buildList<Pair<String, List<AnimeSource>>> {
        val last = sources.filter { it.id.toString() == lastUsed }
        if (last.isNotEmpty()) add(lastTitle to last)
        val pins = sources.filter { it.id.toString() in pinned }
        if (pins.isNotEmpty()) add(pinnedTitle to pins)
        sources.filter { it.id.toString() !in pinned }
            .groupBy { LocaleHelper.getSourceDisplayName(it.lang, context) }
            .forEach { (language, list) -> add(language to list) }
    }

    Column(Modifier.padding(top = contentPadding.calculateTopPadding())) {
        PrimaryTabRow(selectedTabIndex = page) {
            listOf("Sumber", "Ekstensi").forEachIndexed { index, title ->
                Tab(selected = page == index, onClick = { page = index }, text = { Text(title) })
            }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding())) {
            if (page == 0) {
                if (sources.isEmpty()) item { Text("Belum ada sumber anime", Modifier.padding(16.dp)) }
                groups.forEach { (title, list) ->
                    item { GroupTitle(title) }
                    items(list) { source ->
                        SourceRow(
                            source = source,
                            pkgName = packages[source.id],
                            pinned = source.id.toString() in pinned,
                            onOpen = { open(source, it) },
                            onPin = { togglePin(source) },
                        )
                    }
                }
            } else {
                item { TextButton(onClick = onStore) { Text("Buka toko ekstensi") } }
                items(extensions) { extension ->
                    ExtensionRow(extension, onTrust = { onTrust(extension) })
                }
            }
        }
    }
}
