// Adapted from https://github.com/recloudstream/cloudstream
// Copyright CloudStream contributors, GPL-3.0
package com.lagradost.cloudstream3.network

import android.util.Log
import android.webkit.CookieManager
import androidx.annotation.AnyThread
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.debugWarning
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.nicehttp.cookies
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

@AnyThread
class CloudflareKiller : Interceptor {
    companion object {
        const val TAG = "CloudflareKiller"
        private val ERROR_CODES = listOf(403, 503)
        private val CLOUDFLARE_SERVERS = listOf("cloudflare-nginx", "cloudflare")
        private const val RETRY_AFTER_MS = 60_000L

        // Shared, so any number of requests and plugins open one WebView per host
        private val locks = ConcurrentHashMap<String, Mutex>()
        private val failedAt = ConcurrentHashMap<String, Long>()

        fun parseCookieMap(cookie: String): Map<String, String> {
            return cookie.split(";").associate {
                val split = it.split("=")
                (split.getOrNull(0)?.trim() ?: "") to (split.getOrNull(1)?.trim() ?: "")
            }.filter { it.key.isNotBlank() && it.value.isNotBlank() }
        }
    }

    // Upstream deletes every cookie here. This app shares the cookie store with its other
    // sources, so only a rejected cf_clearance is expired, when it is rejected.
    val savedCookies: MutableMap<String, Map<String, String>> = ConcurrentHashMap()

    /**
     * Gets the headers with cookies, webview user agent included!
     * */
    fun getCookieHeaders(url: String): Headers {
        val userAgentHeaders = WebViewResolver.webViewUserAgent?.let {
            mapOf("user-agent" to it)
        } ?: emptyMap()

        return getHeaders(userAgentHeaders, savedCookies[URI(url).host] ?: emptyMap())
    }

    override fun intercept(chain: Interceptor.Chain): Response = runBlocking {
        val request = chain.request()
        val host = request.url.host
        val used = savedCookies[host]
        val response = if (used == null) chain.proceed(request) else proceed(request, used)
        if (!isBlocked(response)) return@runBlocking response
        response.close()

        val solved = locks.computeIfAbsent(host) { Mutex() }.withLock { bypassCloudflare(request, used) }
        if (solved != null) {
            Log.d(TAG, "Succeeded bypassing cloudflare: ${request.url}")
            return@runBlocking solved
        }

        debugWarning({ true }) { "Failed cloudflare at: ${request.url}" }
        return@runBlocking chain.proceed(request)
    }

    private fun isBlocked(response: Response): Boolean =
        response.header("Server") in CLOUDFLARE_SERVERS && response.code in ERROR_CODES

    private fun getWebViewCookie(url: String): String? {
        return safe {
            CookieManager.getInstance()?.getCookie(url)
        }
    }

    private fun clearance(url: HttpUrl): String? =
        getWebViewCookie(url.toString())?.let { parseCookieMap(it)["cf_clearance"] }

    /**
     * Returns true if the cf cookies were successfully fetched from the CookieManager
     * Also saves the cookies.
     * */
    private fun trySolveWithSavedCookies(request: Request, rejected: String? = null): Boolean {
        // Not sure if this takes expiration into account
        val cookies = getWebViewCookie(request.url.toString())?.let { parseCookieMap(it) } ?: return false
        val clearance = cookies["cf_clearance"] ?: return false
        if (clearance == rejected) return false
        savedCookies[request.url.host] = cookies
        return true
    }

    private fun expireClearance(url: HttpUrl) {
        savedCookies.remove(url.host)
        safe {
            val manager = CookieManager.getInstance()
            val expired = "cf_clearance=; Max-Age=0; Path=/; Secure"
            manager.setCookie(url.toString(), expired)
            // Cloudflare sets it for the parent domain, so try every level
            val labels = url.host.split('.')
            for (start in 0..labels.size - 2) {
                manager.setCookie(url.toString(), "$expired; Domain=.${labels.drop(start).joinToString(".")}")
            }
        }
    }

    private suspend fun proceed(request: Request, cookies: Map<String, String>): Response {
        val userAgentMap = WebViewResolver.getWebViewUserAgent()?.let {
            mapOf("user-agent" to it)
        } ?: emptyMap()
        // Header names differ in case, which would send two User-Agent headers
        val original = request.headers.toMap()
            .filterKeys { userAgentMap.isEmpty() || !it.equals("user-agent", ignoreCase = true) }

        val headers = getHeaders(original + userAgentMap, cookies + request.cookies)
        // Not await(): that queues the call on the dispatcher this request already has a place
        // on, and with 5 requests to the host waiting here none of the queued calls can ever start.
        return app.baseClient.newCall(
            request.newBuilder()
                .headers(headers)
                .build()
        ).execute()
    }

    private suspend fun bypassCloudflare(request: Request, used: Map<String, String>?): Response? {
        val host = request.url.host
        // Another request may have solved it while this one waited
        val current = savedCookies[host]
        if (current != null && current != used) return proceed(request, current)

        val failed = failedAt[host]
        if (failed != null && System.currentTimeMillis() - failed < RETRY_AFTER_MS) return null

        // A cookie the WebView still holds from earlier may be enough
        if (used == null && trySolveWithSavedCookies(request)) {
            val response = proceed(request, savedCookies.getValue(host))
            if (!isBlocked(response)) return response
            response.close()
        }

        val rejected = clearance(request.url)
        expireClearance(request.url)
        Log.d(TAG, "Loading webview to solve cloudflare for ${request.url}")
        WebViewResolver(
            // Never exit based on url
            Regex(".^"),
            // Cloudflare needs default user agent
            userAgent = null,
            // Cannot use okhttp (i think intercepting cookies fails which causes the issues)
            useOkhttp = false,
            // Match every url for the requestCallBack
            additionalUrls = listOf(Regex("."))
        ).resolveUsingWebView(
            request.url.toString()
        ) {
            trySolveWithSavedCookies(request, rejected)
        }

        val cookies = savedCookies[host]
        if (cookies == null) {
            failedAt[host] = System.currentTimeMillis()
            return null
        }
        return proceed(request, cookies)
    }
}
