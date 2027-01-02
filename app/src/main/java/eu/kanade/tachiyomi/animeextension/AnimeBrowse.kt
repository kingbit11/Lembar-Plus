package eu.kanade.tachiyomi.animeextension

import eu.kanade.presentation.browse.components.UninstallMany
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ListItem
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import coil3.compose.AsyncImage
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.presentation.components.TabbedScreen
import kotlinx.coroutines.CancellationException
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.Storage
import mihon.icons.materialsymbols.rounded.TravelExplore
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
    // Plugin CloudStream bukan aplikasi terpasang; ikonnya dari alamat di toko
    if (pkgName != null && pkgName.startsWith("cs:")) {
        val fallback = painterResource(R.mipmap.ic_default_source)
        AsyncImage(
            model = CloudStreamPlugins.iconUrl(pkgName.removePrefix("cs:")),
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            placeholder = fallback,
            error = fallback,
            fallback = fallback,
        )
        return
    }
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
private fun ExtensionRow(
    extension: AnimeExtension,
    onTrust: () -> Unit,
    onChanged: () -> Unit,
    onUpdate: (() -> Unit)? = null,
) {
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
            if (onUpdate != null) {
                InstallButton(extension.pkgName, "Perbarui", onUpdate)
            }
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
                    if (extension.pkgName.startsWith("cs:")) {
                        CloudStreamPlugins.remove(context, extension.pkgName.removePrefix("cs:"))
                        onChanged()
                    } else {
                        val uri = "package:${extension.pkgName}".toUri()
                        context.startActivity(Intent(Intent.ACTION_DELETE, uri))
                    }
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
            CloudStreamPlugins.errors[extension.pkgName.removePrefix("cs:")]
                ?.takeIf { extension.pkgName.startsWith("cs:") }
                ?.let {
                    Text(
                        text = "Gagal dimuat: $it",
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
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

/** Sumber yang dimatikan lewat tombol saring. */
object AnimeSourceFilter {
    private var version by mutableIntStateOf(0)

    private fun preferences(context: Context) =
        context.getSharedPreferences("anime_browse", Context.MODE_PRIVATE)

    fun refresh() {
        version++
    }

    fun disabled(context: Context): Set<String> {
        version
        return preferences(context).getStringSet("disabled", null).orEmpty().toSet()
    }

    fun toggle(context: Context, id: String) {
        val current = disabled(context)
        val next = if (id in current) current - id else current + id
        preferences(context).edit().putStringSet("disabled", next).apply()
        version++
    }
}

@Composable
private fun StoreRow(extension: StoreExtension, onInstall: () -> Unit) {
    BaseBrowseItem(
        modifier = Modifier
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer),
        onClickItem = onInstall,
        icon = {
            AsyncImage(model = extension.iconUrl, contentDescription = null, modifier = Modifier.size(48.dp))
        },
        action = { InstallButton(extension.pkgName, "Pasang", onInstall) },
    ) {
        Column(Modifier.padding(start = MaterialTheme.padding.medium).weight(1f)) {
            Text(
                text = extension.name.removePrefix("Aniyomi: "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "${extension.lang} \u2022 ${extension.versionName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Kerangkanya sama persis dengan Jelajahi komik: Sumber, Ekstensi, Migrasi. */
@Composable
fun AnimeBrowseTab(
    extensions: List<AnimeExtension>,
    library: List<SavedAnime>,
    initialPage: Int,
    onPageChange: (Int) -> Unit,
    onOpen: (AnimeSource, AnimeListing) -> Unit,
    onTrust: (AnimeExtension) -> Unit,
    onStore: () -> Unit,
    onGlobalSearch: () -> Unit,
    onMigrate: (Long) -> Unit,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("anime_browse", Context.MODE_PRIVATE) }
    var pinned by remember { mutableStateOf(preferences.getStringSet("pinned", null).orEmpty().toSet()) }
    val lastUsed = preferences.getString("last", null)
    var showFilter by remember { mutableStateOf(false) }
    var store by remember { mutableStateOf(emptyList<StoreExtension>()) }
    val savedStores = remember { storeUrls(context) }
    var removeMany by remember { mutableStateOf(false) }

    LaunchedEffect(savedStores) {
        var failed = false
        val found = savedStores.flatMap {
            try {
                fetchStore(context, it)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failed = true
                emptyList()
            }
        }
        // Ekstensi yang ada di beberapa toko: pakai versi terbaru
        store = found.sortedByDescending { it.versionCode }.distinctBy { it.pkgName }.sortedBy { it.name.lowercase() }
        if (failed) Toast.makeText(context, "Sebagian toko gagal dimuat", Toast.LENGTH_SHORT).show()
    }

    fun open(source: AnimeSource, listing: AnimeListing) {
        preferences.edit().putString("last", source.id.toString()).apply()
        onOpen(source, listing)
    }

    fun togglePin(source: AnimeSource) {
        val id = source.id.toString()
        pinned = if (id in pinned) pinned - id else pinned + id
        preferences.edit().putStringSet("pinned", pinned).apply()
    }

    val disabled = AnimeSourceFilter.disabled(context)
    val packages = extensions.flatMap { extension -> extension.sources.map { it.id to extension.pkgName } }.toMap()
    val allSources = extensions.flatMap { it.sources }
    val sources = allSources.filterNot { it.id.toString() in disabled }
    val byPackage = store.associateBy { it.pkgName }
    val updates = extensions.filter { (byPackage[it.pkgName]?.versionCode ?: 0L) > it.versionCode }
    val installed = extensions - updates.toSet()
    val available = store.filter { item -> extensions.none { it.pkgName == item.pkgName } }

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

    val tabs = listOf(
        TabContent(
            titleRes = MR.strings.label_sources,
            actions = listOf(
                AppBar.Action(
                    title = stringResource(MR.strings.action_global_search),
                    icon = MaterialSymbols.Rounded.TravelExplore,
                    onClick = onGlobalSearch,
                ),
                AppBar.Action(
                    title = stringResource(MR.strings.action_filter),
                    icon = MaterialSymbols.Rounded.FilterList,
                    onClick = { showFilter = true },
                ),
            ),
            content = { padding, _ ->
                LazyColumn(contentPadding = padding) {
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
                }
            },
        ),
        TabContent(
            titleRes = MR.strings.label_extensions,
            badgeNumber = updates.size.takeIf { it > 0 },
            actions = listOf(
                AppBar.Action(
                    title = stringResource(MR.strings.extensionStores),
                    icon = MaterialSymbols.Rounded.Storage,
                    onClick = onStore,
                ),
            ),
            content = { padding, _ ->
                UninstallMany(
                    show = removeMany,
                    extensions = installed.map { it.pkgName to it.name },
                    onDismiss = { removeMany = false },
                ) { pkg ->
                    if (pkg.startsWith("cs:")) {
                        CloudStreamPlugins.remove(context, pkg.removePrefix("cs:"))
                        onChanged()
                        true
                    } else {
                        false
                    }
                }
                LazyColumn(contentPadding = padding) {
                    if (extensions.isEmpty() && store.isEmpty()) {
                        item { TextButton(onClick = onStore) { Text("Buka toko ekstensi") } }
                    }
                    if (updates.isNotEmpty()) {
                        item {
                            GroupTitle("Pembaruan tersedia")
                            TextButton(
                                onClick = {
                                    updates.forEach { e -> byPackage[e.pkgName]?.let { install(context, it, onChanged) } }
                                },
                                modifier = Modifier.padding(horizontal = 8.dp),
                            ) { Text("Perbarui semua") }
                        }
                    }
                    items(updates) { extension ->
                        ExtensionRow(
                            extension = extension,
                            onTrust = { onTrust(extension) },
                            onChanged = onChanged,
                            onUpdate = { byPackage[extension.pkgName]?.let { install(context, it, onChanged) } },
                        )
                    }
                    if (installed.isNotEmpty()) {
                        item {
                            GroupTitle("Terpasang")
                            TextButton(onClick = { removeMany = true }, modifier = Modifier.padding(horizontal = 8.dp)) {
                                Text("Pilih & hapus")
                            }
                        }
                    }
                    items(installed) { extension ->
                        ExtensionRow(extension, onTrust = { onTrust(extension) }, onChanged = onChanged)
                    }
                    if (available.isNotEmpty()) item { GroupTitle("Tersedia") }
                    items(available) { extension ->
                        StoreRow(extension) { install(context, extension, onChanged) }
                    }
                }
            },
        ),
        TabContent(
            titleRes = MR.strings.label_migration,
            content = { padding, _ ->
                val counts = library.groupingBy { it.sourceId }.eachCount().toList()
                LazyColumn(contentPadding = padding) {
                    if (counts.isEmpty()) item { Text("Pustaka anime masih kosong", Modifier.padding(16.dp)) }
                    items(counts) { (id, count) ->
                        ListItem(
                            headlineContent = {
                                Text(allSources.firstOrNull { it.id == id }?.name ?: "Ekstensi tidak terpasang")
                            },
                            supportingContent = { Text("$count anime") },
                            leadingContent = { AnimeExtensionIcon(packages[id]) },
                            modifier = Modifier.clickable { onMigrate(id) },
                        )
                    }
                }
            },
        ),
    )

    val state = rememberPagerState(initialPage = initialPage) { tabs.size }
    LaunchedEffect(state.currentPage) { onPageChange(state.currentPage) }
    TabbedScreen(titleRes = MR.strings.browse, tabs = tabs, state = state)

    if (showFilter) {
        AlertDialog(
            onDismissRequest = { showFilter = false },
            title = { Text(stringResource(MR.strings.action_filter)) },
            text = {
                LazyColumn {
                    items(allSources) { source ->
                        val id = source.id.toString()
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { AnimeSourceFilter.toggle(context, id) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = id !in disabled, onCheckedChange = null)
                            Text("${source.name} (${source.lang})", Modifier.padding(12.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showFilter = false }) { Text("Selesai") } },
        )
    }
}
