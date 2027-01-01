package eu.kanade.tachiyomi.animeextension

import com.lagradost.cloudstream3.network.CloudflareKiller
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import okhttp3.CookieJar
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque

/** Koneksi internet untuk plugin, dibuat berperilaku seperti aplikasi CloudStream. */
object CloudStreamNetwork {

    private const val MAX_FAILURES = 30

    private class Failure(val time: Long, val text: String)

    private val failures = ConcurrentLinkedDeque<Failure>()

    private val baseClient: OkHttpClient by lazy {
        Injekt.get<NetworkHelper>().client.newBuilder()
            // Plugin mengatur cookie-nya sendiri. Dengan cookie jar aplikasi, header Cookie dari
            // plugin tertimpa dan cf_clearance terkirim dengan User-Agent yang salah.
            .cookieJar(CookieJar.NO_COOKIES)
            .apply {
                // Tantangan Cloudflare ditangani plugin lewat CloudflareKiller
                interceptors().removeAll { it is CloudflareInterceptor }
            }
            .build()
    }

    /** Dipakai plugin untuk membuka halaman web. */
    val client: OkHttpClient by lazy {
        baseClient.newBuilder()
            .addInterceptor { chain -> recordFailures(chain) }
            .build()
    }

    private val killer by lazy { CloudflareKiller() }

    private val posterHeaders = ConcurrentHashMap<String, Map<String, String>>()
    private val videoInterceptors = ConcurrentHashMap<String, Interceptor>()

    /** Dipakai aplikasi untuk sampul, video, dan unduhan dari sumber CloudStream. */
    val mediaClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                val extra = posterHeaders[request.url.toString()] ?: return@addInterceptor chain.proceed(request)
                val builder = request.newBuilder()
                // Header yang tidak sah dari plugin dilewati saja
                extra.forEach { (name, value) -> runCatching { builder.header(name, value) } }
                chain.proceed(builder.build())
            }
            .addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (response.header("cf-mitigated") != "challenge") return@addInterceptor response
                response.close()
                killer.intercept(chain)
            }
            .addInterceptor { chain ->
                val interceptor = videoInterceptors[chain.request().url.host]
                interceptor?.intercept(chain) ?: chain.proceed(chain.request())
            }
            .build()
    }

    fun rememberPoster(url: String, headers: Map<String, String>?) {
        if (!headers.isNullOrEmpty()) posterHeaders[url] = headers
    }

    fun rememberVideoInterceptor(host: String, interceptor: Interceptor) {
        videoInterceptors[host] = interceptor
    }

    /** Permintaan yang gagal sejak [time], untuk menjelaskan kenapa video tidak ditemukan. */
    fun failuresSince(time: Long): List<String> =
        failures.filter { it.time >= time }.map { it.text }.distinct().takeLast(4)

    private fun recordFailures(chain: Interceptor.Chain): Response {
        val request = chain.request()
        try {
            val response = chain.proceed(request)
            if (response.code >= 400) record("${request.url.host} HTTP ${response.code}")
            return response
        } catch (e: IOException) {
            if (!chain.call().isCanceled()) record("${request.url.host}: ${e.message ?: e.javaClass.simpleName}")
            throw e
        }
    }

    private fun record(text: String) {
        failures.add(Failure(System.currentTimeMillis(), text))
        while (failures.size > MAX_FAILURES) failures.pollFirst()
    }
}
