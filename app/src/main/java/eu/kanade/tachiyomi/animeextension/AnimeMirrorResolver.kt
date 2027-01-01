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
import kotlinx.coroutines.withTimeoutOrNull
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
import org.jsoup.nodes.Element
import java.util.Collections
import java.util.concurrent.TimeUnit

// Regex di Android lebih ketat: kurung kurawal harus selalu di-escape
private val QUALITY = Regex("""(\d{3,4})p""")
private val NONCE_ACTION = Regex("""\{\s*action\s*:\s*["']([0-9a-f]{32})["']\s*\}""")
private val EMBED_ACTION = Regex("""nonce\s*:\s*[^,\{\}]+,\s*action\s*:\s*["']([0-9a-f]{32})["']""")
private val KEYED_URL = Regex(
    """(?:file|videoURL|videoUrl|video_url|play_url|""" +
        """hlsManifestUrl|wurl|hls\d?)["']?\s*[:=]\s*["']((?:https?:)?/[^"'\s<>]+)["']""",
)
private val MEDIA_URL =
    Regex("""["']((?:https?:)?/[^"'\s<>]*?(?:\.mp4(?![a-z])|\.m3u8|videoplayback)[^"'\s<>]*)["']""")
private val HOSTS = Regex(
    """https?://[^"'\s<>\\]*(?:pixeldrain|dood|streamtape|mp4upload|filemoon|streamwish|wishfast|vidhide|filelions|""" +
        """ok\.ru/video|sibnet|blogger\.com/video|desustream|krakenfiles|uqload|mixdrop|yourupload|dailymotion|""" +
        """mediafire\.com/file|drive\.google)[^"'\s<>\\]*""",
)
private val JUNK = Regex(
    """youtube|youtu\.be|facebook|disqus|doubleclick|googlesyndication|googletagmanager|histats|recaptcha|""" +
        """challenges\.cloudflare|/ads?[/.]|banner|\.(?:jpe?g|png|webp|gif|svg|js|css)(?:\?|#|""" + "\$)",
    RegexOption.IGNORE_CASE,
)
private val PLAYER_PATH = Regex("""/(?:embed|player|stream)/|(?:embed|player)\.php""")
private val BASE64 = Regex("""[A-Za-z0-9+/=\s]{16,}""")
private val ATOB = Regex("""atob\(\s*["']([A-Za-z0-9+/=]{16,})["']""")
private val DOOD = Regex("""/pass_md5/[\w\-/]+""")
private val TOKEN = Regex("""[?&]token=(\w+)""")
private val TAPE = Regex(
    """robotlink'\)\.innerHTML\s*=\s*'([^']+)'\s*\+\s*(?:''\s*\+\s*)?\('([^']+)'\)((?:\.substring\(\d+\))+)""",
)
private val CUT = Regex("""\((\d+)\)""")
private val DRIVE = Regex("""drive\.google\.com/(?:file/d/|open\?id=|uc\?(?:[^#]*&)?id=)([\w-]+)""")
private val DAILY = Regex("""dailymotion\.com/(?:embed/video/|video/|player[^?]*\?video=)(\w+)""")
private const val FRAMES = "iframe[src], iframe[data-src], iframe[data-litespeed-src], iframe[data-lazy-src]"
private val FRAME_ATTRS = listOf("data-litespeed-src", "data-lazy-src", "data-src", "src")
private val DATA_ATTRS =
    listOf("value", "data-video", "data-src", "data-embed", "data-url", "data-link", "data-iframe", "data-em")
private val PACKED =
    Regex("""\}\('(.*?)',\s*(\d+),\s*(\d+),\s*'(.*?)'\.split\('\|'\)""", RegexOption.DOT_MATCHES_ALL)
private val WORD = Regex("""\w+""")
private const val DIGITS = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"

/** Server yang videonya terenkripsi, tidak bisa diambil tanpa halaman web mereka. */
private val UNSUPPORTED = listOf("mega", "abyss")

/**
 * Pengambil video umum: mencari semua server di halaman episode situs apa pun.
 * Dipakai hanya kalau ekstensi gagal. Semuanya permintaan HTTP biasa: tanpa WebView, tanpa iklan.
 */
internal class MirrorResolver(private val source: AnimeHttpSource) {

    private val client = source.client.newBuilder()
        .cache(null)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    private class Mirror(val name: String, val quality: Int?, val data: String)

    private class Media(val url: String, val headers: Headers)

    private class Server(val label: String, val quality: Int?, val embed: suspend () -> String)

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
        val others = findServers(page, html, pageUrl)

        val failures = Collections.synchronizedList(mutableListOf<String>())
        val found = mutableListOf<VideoOption>()
        val lock = Mutex()

        suspend fun publish(label: String, quality: Int?, media: Media) {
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
        }

        suspend fun attempt(label: String, quality: Int?, embed: suspend () -> String) {
            try {
                val media = openPlayer(embed(), pageUrl) ?: error("alamat video tidak ada di halaman player")
                publish(label, quality, media)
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

        val servers = usable.map { mirror ->
            Server(label(mirror), mirror.quality) { mirrorEmbed(pageUrl, mirror, nonce, embedAction) }
        } + others

        // Server 720p ke atas (atau tanpa label) dulu; kualitas rendah dan tautan unduhan belakangan
        val (first, later) = servers.partition { (it.quality ?: 720) >= 720 }
        // Batas total, agar satu server yang macet tidak menahan semuanya
        withTimeoutOrNull(90_000) {
            for (batch in listOf(first, later)) {
                coroutineScope {
                    batch.forEach { launch { attempt(it.label, it.quality, it.embed) } }
                }
            }
        } ?: failures.add("batas waktu 90 detik")

        if (found.isEmpty()) {
            try {
                browse(pageUrl)?.let { publish("Otomatis", null, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failures.add("browser: ${e.message}")
            }
        }

        check(found.isNotEmpty()) { "Server tidak memberi alamat video. " + failures.joinToString("; ").take(600) }
        return true
    }

    /** Cadangan terakhir untuk situs yang isinya dibuat JavaScript atau playernya diacak. */
    private suspend fun browse(page: HttpUrl): Media? {
        val queue = ArrayDeque(listOf(page.toString() to source.baseUrl + "/"))
        val seen = mutableSetOf<String>()
        while (queue.isNotEmpty() && seen.size < 3) {
            val (url, referer) = queue.removeFirst()
            if (!seen.add(url)) continue
            val scan = scanPage(url, referer, source.headers["User-Agent"])
            for ((address, from) in scan.media.sortedByDescending { ".m3u8" in it.first }) {
                probe(address, from ?: url)?.let { return it }
            }
            // Server yang baru muncul setelah JavaScript jalan
            val current = url.toHttpUrl()
            for (server in findServers(Jsoup.parse(scan.html, url), scan.html, current)) {
                try {
                    val embed = current.resolve(server.embed()) ?: continue
                    extract(embed, url, 0)?.let { return it }
                    queue.add(embed.toString() to url)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    continue
                }
            }
        }
        return null
    }

    private fun label(mirror: Mirror) = mirror.quality?.let { "${it}p - " }.orEmpty() + mirror.name

    /** Alamat player dari URL, HTML iframe, atau salah satunya dalam base64. */
    private fun embedOf(value: String): String? {
        var text = value.trim()
        if (BASE64.matches(text)) {
            val decoded = runCatching { decode(text).trim() }.getOrDefault("")
            if (decoded.startsWith("<") || decoded.startsWith("http") || decoded.startsWith("//")) text = decoded
        }
        if (text.startsWith("<")) {
            text = Jsoup.parse(text).selectFirst("$FRAMES, source[src], video[src]")?.let(::frameSource).orEmpty()
        }
        return text.takeIf { (it.startsWith("http") || it.startsWith("/")) && !JUNK.containsMatchIn(it) }
    }

    private fun frameSource(element: Element) =
        FRAME_ATTRS.map { element.attr(it) }.firstOrNull { it.isNotEmpty() && it != "about:blank" }.orEmpty()

    private fun findServers(page: Document, html: String, pageUrl: HttpUrl): List<Server> {
        val servers = LinkedHashMap<String, Server>()

        fun add(address: String?, name: String, quality: Int? = QUALITY.find(name)?.groupValues?.get(1)?.toInt()) {
            val url = pageUrl.resolve(address ?: return) ?: return
            if (url == pageUrl || UNSUPPORTED.any { it in url.host }) return
            val title = name.trim().take(40).ifEmpty { url.host }
            val key = url.toString()
            servers.getOrPut(key) { Server(title, quality) { key } }
        }

        page.select("$FRAMES, video[src], video source[src]").forEach { add(embedOf(frameSource(it)), "") }

        // Daftar server berupa tombol atau pilihan (tema AnimeStream dan sejenisnya)
        page.select(DATA_ATTRS.joinToString { "[$it]" }).forEach { element ->
            if (element.tagName() in listOf("img", "input", "iframe", "source", "video", "script")) return@forEach
            DATA_ATTRS.forEach { attribute ->
                val address = embedOf(element.attr(attribute)) ?: return@forEach
                val url = pageUrl.resolve(address) ?: return@forEach
                // Tautan ke situs itu sendiri bisa berarti episode lain, jadi hanya yang berbentuk player
                if (url.host != pageUrl.host || PLAYER_PATH.containsMatchIn(url.encodedPath)) {
                    add(address, element.text())
                }
            }
        }

        // Tema East (Samehadaku dkk.) dan DooPlay: alamat player diminta lewat AJAX
        page.select("[data-post][data-nume]").forEach { element ->
            val post = element.attr("data-post")
            val nume = element.attr("data-nume")
            val type = element.attr("data-type")
            if (nume == "trailer") return@forEach
            val name = element.text().trim().ifEmpty { "Server $nume" }
            val quality = QUALITY.find(name)?.groupValues?.get(1)?.toInt()
            servers["ajax:$post:$nume"] = Server(name, quality) { themeEmbed(pageUrl, post, nume, type) }
        }

        // Alamat host video yang ditulis di dalam skrip atau JSON
        val links = page.select("a[href]").map { it.attr("href") }.toSet()
        HOSTS.findAll(clean(html)).forEach { if (it.value !in links) add(embedOf(it.value), "") }

        // Tautan unduhan dipakai sebagai cadangan terakhir
        page.select("a[href]").forEach { link ->
            val address = link.absUrl("href")
            if (HOSTS.matches(address)) {
                val row = link.parent()?.text().orEmpty()
                val quality = QUALITY.find(row)?.groupValues?.get(1)?.toInt() ?: 0
                val size = if (quality > 0) "${quality}p " else ""
                add(address, "Unduhan $size${link.text()}", minOf(quality, 719))
            }
        }
        return servers.values.take(30)
    }

    private suspend fun themeEmbed(page: HttpUrl, post: String, nume: String, type: String): String {
        for (action in listOf("player_ajax", "doo_player_ajax")) {
            val text = try {
                ajaxText(page, listOf("action" to action, "post" to post, "nume" to nume, "type" to type))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                continue
            }
            val value = if (text.trimStart().startsWith("{")) {
                Json.parseToJsonElement(text).jsonObject["embed_url"]?.jsonPrimitive?.content.orEmpty()
            } else {
                text
            }
            embedOf(value)?.let { return it }
        }
        error("server tidak mengirim player")
    }

    private fun headers(referer: String): Headers.Builder = source.headers.newBuilder().set("Referer", referer)

    private fun decode(text: String) = String(Base64.decode(text, Base64.DEFAULT))

    private suspend fun ajax(page: HttpUrl, fields: List<Pair<String, String>>): String {
        val text = ajaxText(page, fields)
        val data = Json.parseToJsonElement(text).jsonObject["data"] ?: error("jawaban server tidak dikenali")
        return data.jsonPrimitive.content
    }

    private suspend fun ajaxText(page: HttpUrl, fields: List<Pair<String, String>>): String {
        val body = FormBody.Builder().apply { fields.forEach { add(it.first, it.second) } }.build()
        val headers = headers(page.toString())
            .set("Origin", "${page.scheme}://${page.host}")
            .set("X-Requested-With", "XMLHttpRequest")
            .build()
        val url = page.newBuilder().encodedPath("/wp-admin/admin-ajax.php").query(null).build().toString()
        return client.newCall(POST(url, headers, body)).awaitSuccess().use { it.body.string() }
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
        if (UNSUPPORTED.any { it in address.host }) return null
        val url = rewrite(address)

        val request = GET(url, headers(referer).build(), CacheControl.FORCE_NETWORK)
        val (finalUrl, html) = client.newCall(request).awaitSuccess().use { response ->
            val hls = mediaKind(response.request.url, response.header("Content-Type"))
            if (hls != null) return media(url.toString(), hls, referer)
            response.request.url to response.body.string()
        }

        val hidden = ATOB.findAll(html).joinToString("\n") {
            "\"" + runCatching { decode(it.groupValues[1]) }.getOrDefault("") + "\""
        }
        val text = clean(html + "\n" + unpack(html) + "\n" + hidden)
        special(text, finalUrl)?.let { return it }

        val document = Jsoup.parse(html, finalUrl.toString())
        val candidates = (
            document.select("video[src], source[src], a#downloadButton")
                .map { it.attr("src").ifEmpty { it.attr("href") } } +
                MEDIA_URL.findAll(text).map { it.groupValues[1] }.toList() +
                KEYED_URL.findAll(text).map { it.groupValues[1] }.toList()
            )
            .mapNotNull { finalUrl.resolve(it)?.toString() }
            .distinct()
            .take(10)
        for (candidate in candidates) {
            probe(candidate, finalUrl.toString())?.let { return it }
        }

        if (depth < 2) {
            for (frame in document.select(FRAMES)) {
                val next = finalUrl.resolve(embedOf(frameSource(frame)) ?: continue) ?: continue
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
                val file = response.header("Content-Disposition").orEmpty().lowercase()
                if (response.isSuccessful && ".zip" !in file && ".rar" !in file) {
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

    private fun rewrite(url: HttpUrl): HttpUrl {
        val text = url.toString()
        if (url.host == "pixeldrain.com" && url.pathSegments.size == 2 && url.pathSegments[0] == "u") {
            return url.newBuilder().encodedPath("/api/file/${url.pathSegments[1]}").build()
        }
        DRIVE.find(text)?.let {
            return "https://drive.usercontent.google.com/download?id=${it.groupValues[1]}&export=download&confirm=t"
                .toHttpUrl()
        }
        DAILY.find(text)?.let {
            return "https://www.dailymotion.com/player/metadata/video/${it.groupValues[1]}".toHttpUrl()
        }
        if ("dood" in url.host && url.pathSegments.firstOrNull() == "d") {
            return url.newBuilder().setPathSegment(0, "e").build()
        }
        return url
    }

    /** Host yang alamat videonya harus dirakit: keluarga DoodStream dan StreamTape. */
    private suspend fun special(code: String, page: HttpUrl): Media? {
        val referer = page.toString()
        DOOD.find(code)?.let { match ->
            val pass = page.resolve(match.value) ?: return null
            val base = client.newCall(GET(pass, headers(referer).build())).awaitSuccess().use { it.body.string() }
            val token = TOKEN.find(code)?.groupValues?.get(1) ?: match.value.substringAfterLast('/')
            val tail = (1..10).map { DIGITS.random() }.joinToString("")
            return probe("$base$tail?token=$token&expiry=${System.currentTimeMillis()}", referer)
        }
        TAPE.find(code)?.let { match ->
            val (head, rest, cuts) = match.destructured
            val skip = CUT.findAll(cuts).sumOf { it.groupValues[1].toInt() }
            return page.resolve(head + rest.drop(skip))?.let { probe("$it&stream=1", referer) }
        }
        return null
    }

    private fun clean(code: String) = code
        .replace("&quot;", "\"")
        .replace("&amp;", "&")
        .replace(Regex("""\\+u0026"""), "&")
        .replace(Regex("""\\+u003[dD]"""), "=")
        .replace(Regex("""\\+/"""), "/")
        .replace(Regex("""\\+\""""), "\"")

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
