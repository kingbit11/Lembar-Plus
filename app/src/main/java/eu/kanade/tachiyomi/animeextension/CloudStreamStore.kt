package eu.kanade.tachiyomi.animeextension

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import mihon.domain.extension.model.ContentWarning

@Composable
fun CloudStreamStore(plugins: List<CsPlugin>, onChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(CloudStreamPlugins.installed(context).associateBy { it.internalName }) }
    var busy by remember { mutableStateOf<String?>(null) }
    val showNsfw = ContentWarning.NSFW in context.appGraph.sourcePreferences.enabledContentWarnings.get()
    val refresh = {
        installed = CloudStreamPlugins.installed(context).associateBy { it.internalName }
        onChanged()
    }

    LazyColumn {
        items(plugins.filter { showNsfw || !it.nsfw }, key = { it.internalName }) { plugin ->
            val current = installed[plugin.internalName]
            val outdated = current != null && plugin.version > current.version
            ListItem(
                headlineContent = { Text(plugin.name) },
                leadingContent = { AnimeExtensionIcon("cs:${plugin.internalName}") },
                supportingContent = {
                    val error = CloudStreamPlugins.errors[plugin.internalName]
                    Text(error ?: "${plugin.lang.uppercase()} · v${plugin.version} · ${plugin.description}")
                },
                trailingContent = {
                    TextButton(
                        enabled = busy == null,
                        onClick = {
                            if (current != null && !outdated) {
                                CloudStreamPlugins.remove(context, plugin.internalName)
                                refresh()
                            } else {
                                busy = plugin.internalName
                                scope.launch {
                                    try {
                                        CloudStreamPlugins.install(context, plugin)
                                        refresh()
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Throwable) {
                                        context.toast("Gagal memasang: ${e.message}")
                                    }
                                    busy = null
                                }
                            }
                        },
                    ) {
                        Text(
                            when {
                                busy == plugin.internalName -> "Memasang…"
                                outdated -> "Perbarui"
                                current != null -> "Hapus"
                                else -> "Pasang"
                            },
                        )
                    }
                },
            )
        }
    }
}
