package eu.kanade.tachiyomi.animeextension

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import mihon.data.extension.service.ExtensionStoreService
import mihon.domain.extension.model.ContentWarning
import java.io.File

private suspend fun fetchExtensions(context: Context, url: String): List<Extension.Available> {
    val graph = context.appGraph
    val service = ExtensionStoreService(graph.networkHelper, graph.json, graph.protoBuf)
    val store = service.fetch(url).getOrThrow()
    val allowed = graph.sourcePreferences.enabledContentWarnings.get()
    return service.getExtensions(store).getOrThrow()
        .filter { it.libVersion.toInt() in listOf(14, 16, 17) }
        .filter { it.contentWarning != ContentWarning.NSFW || ContentWarning.NSFW in allowed }
        .sortedBy { it.name.removePrefix("Aniyomi: ").lowercase() }
}

/** Mengunduh APK lalu menyerahkannya ke pemasang Android. */
private suspend fun install(context: Context, extension: Extension.Available) {
    require(extension.apkUrl.startsWith("https://")) { "Alamat APK harus https" }
    val file = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "anime_extensions").apply { mkdirs() }
        // Nama tetap: nama paket dari toko tidak dipakai sebagai nama file
        val target = File(directory, "extension.apk")
        context.appGraph.networkHelper.client.newCall(GET(extension.apkUrl)).awaitSuccess().use { response ->
            response.body.byteStream().use { input -> target.outputStream().use { input.copyTo(it) } }
        }
        target
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
    context.startActivity(
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
    )
}

@Composable
fun AnimeStore(contentPadding: PaddingValues, refresh: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val preferences = remember { context.getSharedPreferences("anime_store", Context.MODE_PRIVATE) }
    var url by remember { mutableStateOf(preferences.getString("url", null).orEmpty()) }
    var input by remember { mutableStateOf(url) }
    var query by remember { mutableStateOf("") }
    var request by remember { mutableIntStateOf(0) }
    var extensions by remember { mutableStateOf(emptyList<Extension.Available>()) }
    var loading by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val installed = remember(refresh, extensions) {
        context.packageManager.getInstalledPackages(0)
            .associate { it.packageName to PackageInfoCompat.getLongVersionCode(it) }
    }

    LaunchedEffect(url, request) {
        if (url.isEmpty()) return@LaunchedEffect
        loading = true
        message = null
        try {
            extensions = fetchExtensions(context, url)
            if (extensions.isEmpty()) message = "Tidak ada ekstensi anime yang cocok di toko ini"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            message = "Gagal memuat toko: ${e.message ?: e.javaClass.simpleName}"
        }
        loading = false
    }

    Column(Modifier.padding(contentPadding)) {
        val field = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text("URL toko (…/index.min.json)") },
            singleLine = true,
            modifier = field,
        )
        TextButton(
            onClick = {
                url = input.trim()
                preferences.edit().putString("url", url).apply()
                extensions = emptyList()
                request++
            },
            modifier = Modifier.padding(horizontal = 8.dp),
        ) { Text("Muat toko") }
        if (extensions.isNotEmpty()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Saring nama atau bahasa (mis. id)") },
                singleLine = true,
                modifier = field,
            )
        }
        message?.let { Text(it, Modifier.padding(16.dp)) }
        if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val shown = extensions.filter {
            query.isBlank() || it.name.contains(query.trim(), true) || it.lang.equals(query.trim(), true)
        }
        LazyColumn(Modifier.weight(1f)) {
            items(shown) { extension ->
                val version = installed[extension.pkgName]
                val outdated = version == null || version < extension.versionCode
                ListItem(
                    headlineContent = { Text(extension.name.removePrefix("Aniyomi: ")) },
                    supportingContent = { Text("${extension.lang} • ${extension.versionName}") },
                    leadingContent = {
                        AsyncImage(model = extension.iconUrl, contentDescription = null, modifier = Modifier.size(40.dp))
                    },
                    trailingContent = {
                        TextButton(
                            enabled = outdated && !busy,
                            onClick = {
                                busy = true
                                message = null
                                scope.launch {
                                    try {
                                        install(context, extension)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Throwable) {
                                        message = "Gagal memasang: ${e.message ?: e.javaClass.simpleName}"
                                    }
                                    busy = false
                                }
                            },
                        ) {
                            Text(if (version == null) "Pasang" else if (outdated) "Perbarui" else "Terpasang")
                        }
                    },
                )
            }
        }
    }
}
