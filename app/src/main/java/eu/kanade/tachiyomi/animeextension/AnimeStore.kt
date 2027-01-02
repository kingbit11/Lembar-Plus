package eu.kanade.tachiyomi.animeextension

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.FilterChip
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import coil3.compose.AsyncImage
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import mihon.app.di.appGraph
import mihon.domain.extension.model.ContentWarning
import java.io.File

internal class StoreExtension(
    val name: String,
    val pkgName: String,
    val apkUrl: String,
    val iconUrl: String,
    val lang: String,
    val versionCode: Long,
    val versionName: String,
    // Terisi untuk plugin CloudStream, yang dipasang di dalam aplikasi, bukan lewat APK
    val plugin: CsPlugin? = null,
)

@Serializable
private data class IndexEntry(
    val name: String,
    val pkg: String,
    val apk: String,
    val lang: String = "all",
    val code: Long,
    val version: String,
    val nsfw: Int = 0,
)

private val indexJson = Json { ignoreUnknownKeys = true }

/**
 * Membaca index.min.json langsung. repo.json sengaja tidak diikuti, karena bisa menunjuk
 * ke format baru yang tidak cocok dengan pembaca toko komik.
 */
internal suspend fun fetchExtensions(context: Context, url: String): List<StoreExtension> = withContext(Dispatchers.IO) {
    require(url.startsWith("https://") && url.endsWith("/index.min.json")) {
        "URL harus diawali https dan berakhiran /index.min.json"
    }
    val graph = context.appGraph
    val allowed = graph.sourcePreferences.enabledContentWarnings.get()
    val base = url.removeSuffix("/index.min.json")
    val body = graph.networkHelper.client.newCall(GET(url)).awaitSuccess().use { it.body.string() }
    indexJson.decodeFromString<List<IndexEntry>>(body)
        .filter { (it.version.substringBefore('.').toIntOrNull() ?: 0) in listOf(14, 16, 17) }
        .filter { it.nsfw != 1 || ContentWarning.NSFW in allowed }
        .map {
            StoreExtension(
                name = it.name,
                pkgName = it.pkg,
                apkUrl = "$base/apk/${it.apk}",
                iconUrl = "$base/icon/${it.pkg}.png",
                lang = it.lang,
                versionCode = it.code,
                versionName = it.version,
            )
        }
        .sortedBy { it.name.removePrefix("Aniyomi: ").lowercase() }
}

/** Isi toko untuk tab Ekstensi, baik repo.json CloudStream maupun index.min.json. */
internal suspend fun fetchStore(context: Context, url: String): List<StoreExtension> {
    val plugins = if (url.endsWith("/index.min.json")) null else CloudStreamPlugins.fetchRepo(url)
    if (plugins == null) return fetchExtensions(context, url)
    val showNsfw = ContentWarning.NSFW in context.appGraph.sourcePreferences.enabledContentWarnings.get()
    return plugins
        .filter { showNsfw || !it.nsfw }
        .map {
            StoreExtension(
                name = it.name,
                pkgName = "cs:${it.internalName}",
                apkUrl = it.url,
                iconUrl = it.iconUrl,
                lang = it.lang,
                versionCode = it.version.toLong(),
                versionName = it.version.toString(),
                plugin = it,
            )
        }
        .sortedBy { it.name.lowercase() }
}

/** Persen unduhan APK per paket (-1 kalau ukurannya tidak diketahui), dipakai semua tombol Pasang/Perbarui. */
private val installing = mutableStateMapOf<String, Int>()

// Tidak ikut umur layar, supaya pindah halaman tidak membatalkan pemasangan
private val installScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** Mengunduh APK lalu menyerahkannya ke pemasang Android; plugin CloudStream langsung dipasang. */
internal fun install(context: Context, extension: StoreExtension, onInstalled: () -> Unit = {}) {
    if (extension.pkgName in installing) return
    installing[extension.pkgName] = -1
    val app = context.applicationContext
    installScope.launch {
        try {
            extension.plugin?.let {
                CloudStreamPlugins.install(app, it)
                onInstalled()
                return@launch
            }
            val file = downloadApk(app, extension)
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.provider", file)
            app.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val reason = e.message ?: e.javaClass.simpleName
            Toast.makeText(app, "Gagal memasang ${extension.name}: $reason", Toast.LENGTH_LONG).show()
        } finally {
            installing.remove(extension.pkgName)
        }
    }
}

private suspend fun downloadApk(context: Context, extension: StoreExtension): File = withContext(Dispatchers.IO) {
    require(extension.apkUrl.startsWith("https://")) { "Alamat APK harus https" }
    val directory = File(context.cacheDir, "anime_extensions").apply { mkdirs() }
    // Nama paket dari toko tidak dipakai langsung sebagai nama file
    val target = File(directory, "extension-${extension.pkgName.hashCode()}.apk")
    // Lewat file sementara, agar pemasang yang masih terbuka tidak membaca APK setengah jadi
    val partial = File(directory, "${target.name}.part")
    context.appGraph.networkHelper.client.newCall(GET(extension.apkUrl)).awaitSuccess().use { response ->
        val total = response.body.contentLength()
        response.body.byteStream().use { input ->
            partial.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var done = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    done += count
                    if (total > 0) installing[extension.pkgName] = (done * 100 / total).toInt()
                }
            }
        }
    }
    check(partial.renameTo(target)) { "APK tidak bisa disimpan" }
    target
}

/** Tombol Pasang/Perbarui yang berganti jadi proses unduhan selama APK diunduh. */
@Composable
internal fun InstallButton(pkgName: String, label: String, onClick: () -> Unit, enabled: Boolean = true) {
    val percent = installing[pkgName]
    when {
        percent == null -> TextButton(onClick = onClick, enabled = enabled) { Text(label) }
        percent < 0 -> CircularProgressIndicator(Modifier.padding(horizontal = 12.dp).size(24.dp), strokeWidth = 2.dp)
        else -> Text("$percent%", Modifier.padding(horizontal = 12.dp))
    }
}

internal fun storeUrls(context: Context): List<String> {
    val p = context.getSharedPreferences("anime_store", Context.MODE_PRIVATE)
    return (p.getStringSet("urls", null).orEmpty() + p.getString("url", null).orEmpty())
        .filter { it.isNotBlank() }.sorted()
}

@Composable
fun AnimeStore(contentPadding: PaddingValues, refresh: Int, onChanged: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("anime_store", Context.MODE_PRIVATE) }
    var url by remember { mutableStateOf(preferences.getString("url", null).orEmpty()) }
    var input by remember { mutableStateOf(url) }
    var query by remember { mutableStateOf("") }
    var request by remember { mutableIntStateOf(0) }
    var extensions by remember { mutableStateOf(emptyList<StoreExtension>()) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var cloudStream by remember { mutableStateOf<List<CsPlugin>?>(null) }
    val installed = remember(refresh, extensions) {
        context.packageManager.getInstalledPackages(0)
            .associate { it.packageName to PackageInfoCompat.getLongVersionCode(it) }
    }

    LaunchedEffect(url, request) {
        if (url.isEmpty()) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        message = null
        try {
            val plugins = CloudStreamPlugins.fetchRepo(url)
            cloudStream = plugins
            if (plugins == null) {
                extensions = fetchExtensions(context, url)
                if (extensions.isEmpty()) message = "Tidak ada ekstensi anime yang cocok di toko ini"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            message = "Gagal memuat toko: ${e.message ?: e.javaClass.simpleName}"
        }
        loading = false
    }

    var stores by remember { mutableStateOf(storeUrls(context)) }
    fun show(next: String) {
        url = next
        input = next
        preferences.edit().putString("url", next).putStringSet("urls", stores.toSet()).apply()
        extensions = emptyList()
        cloudStream = null
        message = null
        request++
    }

    Column(Modifier.padding(contentPadding)) {
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(stores) { saved ->
                FilterChip(
                    selected = saved == url,
                    onClick = { show(saved) },
                    label = { Text(saved.removePrefix("https://").removePrefix("raw.githubusercontent.com/").take(28)) },
                )
            }
        }
        val field = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text("URL toko (index.min.json atau repo.json)") },
            singleLine = true,
            modifier = field,
        )
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton(
                onClick = {
                    val next = input.trim()
                    if (next.isNotEmpty()) {
                        stores = (stores + next).distinct()
                        show(next)
                    }
                },
            ) { Text("Tambah / muat toko") }
            if (url in stores) {
                TextButton(
                    onClick = {
                        stores = stores - url
                        show(stores.firstOrNull().orEmpty())
                    },
                ) { Text("Hapus toko") }
            }
        }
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
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        cloudStream?.let { CloudStreamStore(it, onChanged) }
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
                        InstallButton(
                            pkgName = extension.pkgName,
                            label = if (version == null) "Pasang" else if (outdated) "Perbarui" else "Terpasang",
                            enabled = outdated,
                            onClick = { install(context, extension) },
                        )
                    },
                )
            }
        }
    }
}
