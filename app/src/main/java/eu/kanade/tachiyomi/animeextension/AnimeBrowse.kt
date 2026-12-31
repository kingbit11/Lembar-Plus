package eu.kanade.tachiyomi.animeextension

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import eu.kanade.tachiyomi.animesource.AnimeSource
import java.util.Locale

@Composable
private fun BrowseCard(title: String, info: String, onClick: () -> Unit, trailing: @Composable () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        ListItem(headlineContent = { Text(title) }, supportingContent = { Text(info) }, trailingContent = trailing)
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleSmall)
}

private fun languageName(code: String) =
    if (code == "all") "Semua" else Locale.forLanguageTag(code).getDisplayLanguage(Locale("id"))

@Composable
fun AnimeBrowseTab(
    contentPadding: PaddingValues,
    extensions: List<AnimeExtension>,
    onOpen: (AnimeSource) -> Unit,
    onTrust: (AnimeExtension) -> Unit,
    onStore: () -> Unit,
) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("anime_browse", Context.MODE_PRIVATE) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var pinned by remember { mutableStateOf(preferences.getStringSet("pinned", null).orEmpty().toSet()) }
    val sources = extensions.flatMap { it.sources }
    val lastUsed = preferences.getString("last", null)

    fun open(source: AnimeSource) {
        preferences.edit().putString("last", source.id.toString()).apply()
        onOpen(source)
    }

    fun togglePin(id: String) {
        pinned = if (id in pinned) pinned - id else pinned + id
        preferences.edit().putStringSet("pinned", pinned).apply()
    }

    val groups = buildList {
        sources.filter { it.id.toString() == lastUsed }.let { if (it.isNotEmpty()) add("Terakhir digunakan" to it) }
        sources.filter { it.id.toString() in pinned }.let { if (it.isNotEmpty()) add("Disematkan" to it) }
        sources.filter { it.id.toString() !in pinned }.groupBy { languageName(it.lang) }.toSortedMap()
            .forEach { add(it.key to it.value) }
    }

    Column(Modifier.padding(top = contentPadding.calculateTopPadding())) {
        PrimaryTabRow(selectedTabIndex = page) {
            listOf("Sumber", "Ekstensi").forEachIndexed { index, title ->
                Tab(selected = page == index, onClick = { page = index }, text = { Text(title) })
            }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding())) {
            if (page == 0) {
                if (sources.isEmpty()) item { GroupTitle("Belum ada sumber. Pasang dari tab Ekstensi.") }
                groups.forEach { (title, list) ->
                    item { GroupTitle(title) }
                    items(list) { source ->
                        val id = source.id.toString()
                        BrowseCard(source.name, languageName(source.lang), { open(source) }) {
                            TextButton(onClick = { togglePin(id) }) { Text(if (id in pinned) "Lepas" else "Sematkan") }
                        }
                    }
                }
            } else {
                item { TextButton(onClick = onStore, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Buka toko ekstensi") } }
                items(extensions) { extension ->
                    BrowseCard(extension.name.removePrefix("Aniyomi: "), extension.versionName, onStore) {
                        Row {
                            if (!extension.isTrusted) {
                                TextButton(onClick = { onTrust(extension) }) { Text("Percaya") }
                            }
                            TextButton(
                                onClick = {
                                    val uri = "package:${extension.pkgName}".toUri()
                                    context.startActivity(Intent(Intent.ACTION_DELETE, uri))
                                },
                            ) { Text("Copot") }
                        }
                    }
                }
            }
        }
    }
}
