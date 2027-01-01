package eu.kanade.tachiyomi.animeextension

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.widget.Toast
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

    private val posterClients = ConcurrentHashMap<String, OkHttpClient>()
    private val reported = ConcurrentHashMap<String, Boolean>()

    /** Klien sampul: dicoba lagi dengan Referer situsnya, dan alasannya ditampilkan kalau tetap gagal. */
    fun posterClient(site: String): OkHttpClient = posterClients.getOrPut(site) {
        mediaClient.newBuilder()
            // Paling luar, supaya header dari plugin tetap menimpa Referer di sini
            .apply { interceptors().add(0, Interceptor { chain -> loadPoster(chain, site) }) }
            .build()
    }

    /** Satu pesan per masalah, supaya penyebab sampul kosong bisa difoto. */
    fun reportPoster(where: String, reason: String) {
        if (reported.putIfAbsent("$where|$reason", true) != null) return
        Handler(Looper.getMainLooper()).post {
            val app = Injekt.get<Application>()
            Toast.makeText(app, "Sampul gagal: $reason ($where)", Toast.LENGTH_LONG).show()
        }
    }

    private fun loadPoster(chain: Interceptor.Chain, site: String): Response {
        val request = chain.request()
        val host = request.url.host
        try {
            var response = chain.proceed(request)
            if (!isImage(response)) {
                response.close()
                val referer = "${site.trimEnd('/')}/"
                response = chain.proceed(request.newBuilder().header("Referer", referer).build())
            }
            if (!isImage(response)) {
                // Halaman penolakan kadang dikirim dengan kode 200
                val reason = if (response.isSuccessful) "bukan gambar" else "HTTP ${response.code}"
                reportPoster(host, reason)
            }
            return response
        } catch (e: IOException) {
            if (!chain.call().isCanceled()) reportPoster(host, e.message ?: e.javaClass.simpleName)
            throw e
        }
    }

    private fun isImage(response: Response): Boolean =
        response.code == 304 ||
            (response.isSuccessful && response.header("Content-Type")?.startsWith("text/") != true)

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
