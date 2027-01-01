package eu.kanade.tachiyomi.animeextension

import android.util.Base64
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.CacheControl
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.Collections
import java.util.concurrent.TimeUnit

// Regex di Android lebih ketat: kurung kurawal harus selalu di-escape
private val QUALITY = Regex("""(\d{3,4})p""")
private val NONCE_ACTION = Regex("""\{\s*action\s*:\s*["']([0-9a-f]{32})["']\s*\}""")
private val EMBED_ACTION = Regex("""nonce\s*:\s*[^,\{\}]+,\s*action\s*:\s*["']([0-9a-f]{32})["']""")
private val KEYED_URL =
    Regex("""(?:file|videoURL|videoUrl|video_url|play_url|hls\d?)["']?\s*[:=]\s*["'](https?://[^"'\s<>]+)["']""")
private val MEDIA_URL = Regex("""["'](https?://[^"'\s<>]*(?:\.mp4|\.m3u8|videoplayback)[^"'\s<>]*)["']""")
private val PACKED =
    Regex("""\}\('(.*?)',\s*(\d+),\s*(\d+),\s*'(.*?)'\.split\('\|'\)""", RegexOption.DOT_MATCHES_ALL)
private val WORD = Regex("""\w+""")
private const val DIGITS = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"

/** Server yang videonya terenkripsi, tidak bisa diambil tanpa halaman web mereka. */
private val UNSUPPORTED = listOf("mega", "abyss")

/**
 * Pengambil video bawaan untuk halaman episode dengan daftar `.mirrorstream` (OtakuDesu).
 * Dipakai hanya kalau ekstensi gagal. Semuanya permintaan HTTP biasa: tanpa WebView, tanpa iklan.
 */
internal class MirrorResolver(private val source: AnimeHttpSource) {

    private val client = source.client.newBuilder()
        .cache(null)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    private class Mirror(val name: String, val quality: Int?, val data: String)

    private class Media(val url: String, val headers: Headers)

    /** false kalau halaman episodenya bukan jenis yang dikenali. */
    suspend fun load(episode: SEpisode, emit: suspend (List<VideoOption>) -> Unit): Boolean {
        val (pageUrl, html) = try {
            val raw = source.getEpisodeUrl(episode)
            val address = if (raw.startsWith("http")) raw else source.baseUrl.trimEnd('/') + "/" + raw.trimStart('/')
            val request = GET(address.toHttpUrl(), headers(source.baseUrl + "/").build(), CacheControl.FORCE_NETWORK)
            client.newCall(request).awaitSuccess().use { it.request.url to it.body.string() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error("Halaman episode tidak bisa dibuka: ${e.message}")
        }

        val page = Jsoup.parse(html, pageUrl.toString())
        val mirrors = page.select(".mirrorstream a[data-content]").map { link ->
            val list = link.parents().firstOrNull { it.tagName() == "ul" }?.className().orEmpty()
            Mirror(link.text().trim(), QUALITY.find(list)?.groupValues?.get(1)?.toInt(), link.attr("data-content"))
        }
        val main = page.selectFirst("#pembed iframe[src], .responsive-embed-stream iframe[src]")?.attr("src")
        if (mirrors.isEmpty() && main == null) return false

        val failures = Collections.synchronizedList(mutableListOf<String>())
        val found = mutableListOf<VideoOption>()
        val lock = Mutex()

        suspend fun attempt(label: String, quality: Int?, embed: suspend () -> String) {
            try {
                val media = openPlayer(embed(), pageUrl) ?: error("alamat video tidak ada di halaman player")
                val video = Video(
                    videoUrl = media.url,
                    videoTitle = label,
                    resolution = quality,
                    headers = media.headers,
                    initialized = true,
                )
                lock.withLock {
                    found.add(VideoOption(label, video))
                    emit(found.sortedByDescending { it.video.resolution ?: 0 })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failures.add("$label: ${e.message}")
            }
        }

        var nonce = ""
        var embedAction = ""
        if (mirrors.isNotEmpty()) {
            try {
                val (nonceAction, action) = findActions(page, pageUrl)
                nonce = ajax(pageUrl, listOf("action" to nonceAction))
                embedAction = action
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failures.add("daftar mirror: ${e.message}")
            }
        }
        val usable = if (nonce.isEmpty()) {
            emptyList()
        } else {
            mirrors.filter { mirror -> UNSUPPORTED.none { mirror.name.contains(it, ignoreCase = true) } }
        }

        // 720p dicoba dulu supaya yang pertama diputar bukan kualitas rendah
        val (high, low) = usable.partition { (it.quality ?: 0) >= 720 }
        coroutineScope {
            high.forEach { mirror ->
                launch {
                    attempt(label(mirror), mirror.quality) { mirrorEmbed(pageUrl, mirror, nonce, embedAction) }
                }
            }
        }
        coroutineScope {
            if (main != null) {
                launch { attempt("Utama", null) { main } }
            }
            low.forEach { mirror ->
                launch {
                    attempt(label(mirror), mirror.quality) { mirrorEmbed(pageUrl, mirror, nonce, embedAction) }
                }
            }
        }

        check(found.isNotEmpty()) { "Server tidak memberi alamat video. " + failures.joinToString("; ").take(600) }
        return true
    }

    private fun label(mirror: Mirror) = mirror.quality?.let { "${it}p - " }.orEmpty() + mirror.name

    private fun headers(referer: String): Headers.Builder = source.headers.newBuilder().set("Referer", referer)

    private fun decode(text: String) = String(Base64.decode(text, Base64.DEFAULT))

    private suspend fun ajax(page: HttpUrl, fields: List<Pair<String, String>>): String {
        val body = FormBody.Builder().apply { fields.forEach { add(it.first, it.second) } }.build()
        val headers = headers(page.toString())
            .set("Origin", "${page.scheme}://${page.host}")
            .set("X-Requested-With", "XMLHttpRequest")
            .build()
        val url = page.newBuilder().encodedPath("/wp-admin/admin-ajax.php").query(null).build().toString()
        val text = client.newCall(POST(url, headers, body)).awaitSuccess().use { it.body.string() }
        val data = Json.parseToJsonElement(text).jsonObject["data"] ?: error("jawaban server tidak dikenali")
        return data.jsonPrimitive.content
    }

    /** Nama aksi AJAX situs: sekarang di elemen #axcfg, dulu ditulis di dalam skrip. */
    private suspend fun findActions(page: Document, url: HttpUrl): Pair<String, String> {
        page.selectFirst("#axcfg")?.let {
            val nonce = it.attr("data-n")
            val embed = it.attr("data-e")
            if (nonce.isNotEmpty() && embed.isNotEmpty()) return nonce to embed
        }

        fun search(code: String): Pair<String, String>? {
            val nonce = NONCE_ACTION.find(code)?.groupValues?.get(1) ?: return null
            val embed = EMBED_ACTION.find(code)?.groupValues?.get(1) ?: return null
            return nonce to embed
        }
        search(page.select("script:not([src])").joinToString("\n") { it.data() })?.let { return it }

        val scripts = page.select("script[src]")
            .map { it.absUrl("src") }
            .filter { it.toHttpUrlOrNull()?.host == url.host && "jquery" !in it }
            .take(8)
        for (script in scripts) {
            val code = try {
                client.newCall(GET(script, headers(url.toString()).build())).awaitSuccess().use { it.body.string() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                continue
            }
            search(code)?.let { return it }
        }
        error("kode mirror tidak ditemukan di halaman")
    }

    private suspend fun mirrorEmbed(page: HttpUrl, mirror: Mirror, nonce: String, action: String): String {
        val fields = Json.parseToJsonElement(decode(mirror.data)).jsonObject
            .map { it.key to it.value.jsonPrimitive.content }
        val html = decode(ajax(page, fields + ("nonce" to nonce) + ("action" to action)))
        val element = Jsoup.parse(html, page.toString())
            .selectFirst("iframe[src], iframe[data-src], source[src], video[src]")
            ?: error("server tidak mengirim player")
        return element.attr("src").ifEmpty { element.attr("data-src") }
    }

    private suspend fun openPlayer(embed: String, page: HttpUrl): Media? {
        val url = page.resolve(embed) ?: return null
        var failure: Throwable? = null
        for (candidate in listOfNotNull(url, alternate(url, page))) {
            try {
                extract(candidate, page.toString(), 0)?.let { return it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failure = e
            }
        }
        failure?.let { throw it }
        return null
    }

    /** Player desustream bisa dibuka langsung atau lewat /embed/ di domain situs; dicoba keduanya. */
    private fun alternate(url: HttpUrl, page: HttpUrl): HttpUrl? {
        val segments = url.encodedPathSegments
        if (url.host == page.host && segments.size > 2 && segments[0] == "embed" && "." in segments[1]) {
            val path = segments.drop(2).joinToString("/")
            return "https://${segments[1]}/$path".toHttpUrlOrNull()
                ?.newBuilder()?.encodedQuery(url.encodedQuery)?.build()
        }
        if ("desustream" in url.host) {
            return page.newBuilder()
                .encodedPath("/embed/${url.host}${url.encodedPath}")
                .encodedQuery(url.encodedQuery)
                .build()
        }
        return null
    }

    /** Membaca halaman player sampai ketemu alamat file videonya. */
    private suspend fun extract(address: HttpUrl, referer: String, depth: Int): Media? {
        val url = if (address.host == "pixeldrain.com" && address.pathSegments.size == 2 &&
            address.pathSegments[0] == "u"
        ) {
            address.newBuilder().encodedPath("/api/file/${address.pathSegments[1]}").build()
        } else {
            address
        }

        val request = GET(url, headers(referer).build(), CacheControl.FORCE_NETWORK)
        val (finalUrl, html) = client.newCall(request).awaitSuccess().use { response ->
            val hls = mediaKind(response.request.url, response.header("Content-Type"))
            if (hls != null) return media(url.toString(), hls, referer)
            response.request.url to response.body.string()
        }

        val text = clean(html + "\n" + unpack(html))
        val document = Jsoup.parse(html, finalUrl.toString())
        val candidates = (
            document.select("video[src], source[src]").map { it.absUrl("src") } +
                KEYED_URL.findAll(text).map { it.groupValues[1] }.toList() +
                MEDIA_URL.findAll(text).map { it.groupValues[1] }.toList()
            )
            .filter { it.startsWith("http") }
            .distinct()
            .take(8)
        for (candidate in candidates) {
            probe(candidate, finalUrl.toString())?.let { return it }
        }

        if (depth < 2) {
            for (frame in document.select("iframe[src], iframe[data-src]")) {
                val next = finalUrl.resolve(frame.attr("src").ifEmpty { frame.attr("data-src") }) ?: continue
                try {
                    extract(next, finalUrl.toString(), depth + 1)?.let { return it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    continue
                }
            }
        }
        return null
    }

    /** Hanya alamat yang benar-benar menjawab dengan video yang dipakai. */
    private suspend fun probe(address: String, referer: String): Media? {
        val url = address.toHttpUrlOrNull() ?: return null
        return try {
            val request = GET(url, headers(referer).set("Range", "bytes=0-1").build(), CacheControl.FORCE_NETWORK)
            client.newCall(request).await().use { response ->
                if (response.isSuccessful) {
                    mediaKind(response.request.url, response.header("Content-Type"))
                        ?.let { media(address, it, referer) }
                } else {
                    null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }
    }

    /** true = HLS, false = file video, null = bukan video. */
    private fun mediaKind(url: HttpUrl, contentType: String?): Boolean? {
        val type = contentType.orEmpty().lowercase()
        return when {
            "mpegurl" in type -> true
            url.encodedPath.endsWith(".m3u8") && "text/html" !in type -> true
            type.startsWith("video/") || "octet-stream" in type -> false
            else -> null
        }
    }

    // Pemutar mengenali HLS dari ".m3u8" di alamat; bagian setelah # tidak ikut dikirim ke server
    private fun media(url: String, hls: Boolean, referer: String) =
        Media(if (hls && ".m3u8" !in url) "$url#.m3u8" else url, headers(referer).build())

    private fun clean(code: String) = code
        .replace("\\/", "/")
        .replace("\\u0026", "&")
        .replace("\\u003d", "=")
        .replace("&amp;", "&")

    /** Membuka skrip yang dikemas dengan eval(function(p,a,c,k,e,d)...). */
    private fun unpack(html: String): String = PACKED.findAll(html).joinToString("\n") { match ->
        val (payload, radix, _, dictionary) = match.destructured
        val words = dictionary.split('|')
        val base = radix.toInt()
        WORD.replace(payload.replace("\\'", "'")) { word ->
            var index = 0L
            for (char in word.value) {
                val digit = DIGITS.indexOf(char)
                if (digit < 0 || digit >= base || index > words.size) {
                    index = -1L
                    break
                }
                index = index * base + digit
            }
            words.getOrNull(index.toInt())?.takeIf { it.isNotEmpty() } ?: word.value
        }
    }
}
