#!/usr/bin/env python3
"""Perbaiki ikon ekstensi dan sampul CloudStream. Jalankan di folder utama repo, branch cloudstream."""
import pathlib
import sys

APP = pathlib.Path("app/src/main/java/eu/kanade/tachiyomi")
ANIME = APP / "animeextension"

BARU = r'''package eu.kanade.tachiyomi.animeextension

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.lagradost.cloudstream3.USER_AGENT
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import org.json.JSONObject
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Ikon plugin dan sampul anime untuk sumber CloudStream. */
object CloudStreamImages {

    private val posterHeaders = ConcurrentHashMap<String, Map<String, String>>()
    private val reported = ConcurrentHashMap<String, Boolean>()

    private val app: Application get() = Injekt.get<Application>()
    private val icons get() = app.getSharedPreferences("cloudstream_icons", Context.MODE_PRIVATE)

    fun rememberIcon(plugin: JSONObject) {
        val name = plugin.optString("internalName")
        // CloudStream mengganti %size% dengan ukuran gambar; tanpa ini alamatnya ditolak
        val url = plugin.optString("iconUrl").replace("%size%", "128").replace("%exact_size%", "128")
        if (name.isNotEmpty() && url.startsWith("http")) icons.edit().putString(name, url).apply()
    }

    fun icon(internalName: String): String? = icons.getString(internalName, null)

    /** Melengkapi alamat sampul dan menyimpan header dari plugin untuk dipakai saat mengunduh. */
    fun poster(url: String?, site: String, headers: Map<String, String>?): String? {
        if (url.isNullOrBlank()) {
            report(site, "plugin tidak memberi alamat sampul")
            return null
        }
        val full = when {
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> site.trimEnd('/') + url
            else -> url
        }
        if (!full.startsWith("http", true)) report(site, "alamat sampul tidak dikenal: ${full.take(40)}")
        if (!headers.isNullOrEmpty()) posterHeaders[key(full)] = headers
        return full
    }

    fun client(source: AnimeHttpSource): OkHttpClient {
        if (source !is CloudStreamSource) return source.client
        val site = source.baseUrl.trimEnd('/') + "/"
        return source.client.newBuilder().addInterceptor { chain -> load(chain, site) }.build()
    }

    // Dicoba apa adanya, lalu seperti CloudStream, lalu dengan Referer situsnya
    private fun load(chain: Interceptor.Chain, site: String): Response {
        val original = chain.request()
        val host = original.url.host
        val plugin = posterHeaders[original.url.toString()].orEmpty()
        val attempts = listOf(
            emptyMap<String, String>(),
            mapOf("User-Agent" to USER_AGENT),
            mapOf("User-Agent" to USER_AGENT, "Referer" to site),
        )
        for ((index, attempt) in attempts.withIndex()) {
            val request = original.newBuilder()
            (attempt + plugin).forEach { (name, value) -> runCatching { request.header(name, value) } }
            val response = try {
                chain.proceed(request.build())
            } catch (e: IOException) {
                if (!chain.call().isCanceled()) report(host, e.message ?: e.javaClass.simpleName)
                throw e
            }
            // Halaman penolakan kadang dikirim dengan kode 200
            val isPage = response.header("Content-Type")?.startsWith("text/") == true
            if (response.code == 304 || (response.isSuccessful && !isPage)) return response
            if (index == attempts.lastIndex) {
                report(host, if (isPage) "dapat halaman ${response.code}, bukan gambar" else "HTTP ${response.code}")
                return response
            }
            response.close()
        }
        error("tidak tercapai")
    }

    private fun key(url: String): String = url.toHttpUrlOrNull()?.toString() ?: url

    // Satu pesan per masalah, supaya penyebab sampul kosong bisa difoto
    private fun report(where: String, reason: String) {
        if (reported.putIfAbsent("$where|$reason", true) != null) return
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(app, "Sampul gagal: $reason ($where)", Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
fun CloudStreamIcon(internalName: String, sizeDp: Int = 48) {
    val url = remember(internalName) { CloudStreamImages.icon(internalName) }
    val fallback = painterResource(R.mipmap.ic_default_source)
    AsyncImage(
        model = url,
        contentDescription = null,
        modifier = Modifier.size(sizeDp.dp),
        placeholder = fallback,
        error = fallback,
        fallback = fallback,
    )
}
'''

# (file, teks lama, teks baru, tanda sudah diterapkan)
UBAH = [
    (
        ANIME / "CloudStreamPlugins.kt",
        ".map { CsPlugin.from(it) }",
        ".map {\n                    CloudStreamImages.rememberIcon(it)\n"
        "                    CsPlugin.from(it)\n                }",
        "CloudStreamImages.rememberIcon",
    ),
    (
        ANIME / "CloudStreamSource.kt",
        "it.thumbnail_url = posterUrl\n",
        "it.thumbnail_url = CloudStreamImages.poster(posterUrl, baseUrl, posterHeaders)\n",
        "= CloudStreamImages.poster(posterUrl, baseUrl, posterHeaders)\n",
    ),
    (
        ANIME / "CloudStreamSource.kt",
        "it.thumbnail_url = posterUrl ?: old.thumbnail_url",
        "it.thumbnail_url =\n            CloudStreamImages.poster(posterUrl, baseUrl, posterHeaders) ?: old.thumbnail_url",
        "posterHeaders) ?: old.thumbnail_url",
    ),
    (
        ANIME / "CloudStreamStore.kt",
        "headlineContent = { Text(plugin.name) },\n",
        "headlineContent = { Text(plugin.name) },\n"
        "                leadingContent = { CloudStreamIcon(plugin.internalName, 40) },\n",
        "CloudStreamIcon(",
    ),
    (
        ANIME / "AnimeBrowse.kt",
        "fun AnimeExtensionIcon(pkgName: String?) {\n",
        "fun AnimeExtensionIcon(pkgName: String?) {\n"
        "    // Plugin CloudStream bukan aplikasi terpasang; ikonnya dari alamat di toko\n"
        "    if (pkgName != null && pkgName.startsWith(\"cs:\")) {\n"
        "        CloudStreamIcon(pkgName.removePrefix(\"cs:\"))\n"
        "        return\n"
        "    }\n",
        "CloudStreamIcon(",
    ),
    (
        APP / "data/coil/MangaCoverFetcher.kt",
        "import eu.kanade.tachiyomi.animeextension.AnimeExtensionLoader\n",
        "import eu.kanade.tachiyomi.animeextension.AnimeExtensionLoader\n"
        "import eu.kanade.tachiyomi.animeextension.CloudStreamImages\n",
        "import eu.kanade.tachiyomi.animeextension.CloudStreamImages\n",
    ),
    (
        APP / "data/coil/MangaCoverFetcher.kt",
        "CoverSource(it.client,",
        "CoverSource(CloudStreamImages.client(it),",
        "CloudStreamImages.client(it)",
    ),
]


def main():
    if not (ANIME / "CloudStreamSource.kt").exists():
        sys.exit("GAGAL: file CloudStream tidak ada. Kamu harus di folder repo, branch cloudstream.")
    hasil, masalah = {}, []
    for path, lama, baru, tanda in UBAH:
        teks = hasil.get(path) or path.read_text(encoding="utf-8")
        if tanda in teks:
            continue
        if teks.count(lama) != 1:
            masalah.append(f"  {path.name}: tidak ketemu -> {lama.strip()}")
            continue
        hasil[path] = teks.replace(lama, baru)
    if masalah:
        sys.exit("GAGAL, tidak ada file yang diubah. Kirim pesan ini ke Claude:\n" + "\n".join(masalah))
    for path, teks in hasil.items():
        path.write_text(teks, encoding="utf-8")
    (ANIME / "CloudStreamImages.kt").write_text(BARU, encoding="utf-8")
    print("BERHASIL: ikon dan sampul sudah diperbaiki.")


main()
