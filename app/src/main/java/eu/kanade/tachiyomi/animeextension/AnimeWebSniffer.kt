package eu.kanade.tachiyomi.animeextension

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayInputStream
import java.util.Collections
import kotlin.coroutines.resume

private val VIDEO_REQUEST = Regex(
    """\.(?:m3u8|mp4|m4v|webm)(?:[?#]|$)|videoplayback\?|/api/file/""",
    RegexOption.IGNORE_CASE,
)
private val AD_REQUEST = Regex(
    """doubleclick|googlesyndication|google-analytics|googletagmanager|histats|adsterra|popads|popcash|""" +
        """exoclick|juicyads|/ads?/|banner""",
    RegexOption.IGNORE_CASE,
)
private const val PRESS_PLAY =
    "document.querySelectorAll('video').forEach(v=>{v.muted=true;v.play()});" +
        "document.querySelectorAll('.jw-icon-display,.vjs-big-play-button,.plyr__control--overlaid," +
        "[class*=play-button],[class*=btn-play],#play,.play').forEach(e=>e.click())"

/** [media] berisi pasangan alamat video dan Referer-nya; [html] isi halaman setelah JavaScript jalan. */
internal class PageScan(val media: List<Pair<String, String?>>, val html: String)

private fun empty() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

/**
 * Menjalankan halaman di browser yang tidak ditampilkan dan mencatat alamat video yang dimintanya.
 * Video dan iklannya sendiri tidak diunduh.
 */
@SuppressLint("SetJavaScriptEnabled")
internal suspend fun scanPage(url: String, referer: String, agent: String?): PageScan = withContext(Dispatchers.Main) {
    val media = Collections.synchronizedMap(LinkedHashMap<String, String?>())
    val host = url.toHttpUrl().host
    val browser = WebView(Injekt.get<Context>())
    try {
        browser.settings.javaScriptEnabled = true
        browser.settings.domStorageEnabled = true
        browser.settings.mediaPlaybackRequiresUserGesture = false
        if (agent != null) browser.settings.userAgentString = agent
        browser.layout(0, 0, 1080, 1920)
        browser.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val address = request.url.toString()
                if (AD_REQUEST.containsMatchIn(address)) return empty()
                if (!VIDEO_REQUEST.containsMatchIn(address)) return null
                media[address] = request.requestHeaders["Referer"]
                return empty()
            }

            // Pengalihan iklan ke situs lain ditolak
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.isForMainFrame && request.url.host != host
        }
        browser.loadUrl(url, mapOf("Referer" to referer))

        var sinceFirst = 0
        for (second in 1..15) {
            delay(1000)
            if (second % 3 == 0) browser.evaluateJavascript(PRESS_PLAY, null)
            if (media.isNotEmpty() && ++sinceFirst > 3) break
        }
        val json = suspendCancellableCoroutine { continuation ->
            browser.evaluateJavascript("document.documentElement.outerHTML") { continuation.resume(it) }
        }
        val html = runCatching { Json.parseToJsonElement(json).jsonPrimitive.content }.getOrDefault("")
        PageScan(synchronized(media) { media.toList() }, html)
    } finally {
        browser.stopLoading()
        browser.destroy()
    }
}
