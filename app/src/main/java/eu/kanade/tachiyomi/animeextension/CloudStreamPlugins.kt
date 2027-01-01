package eu.kanade.tachiyomi.animeextension

import android.app.Application
import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import com.lagradost.api.setContext
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.extractorApis
import dalvik.system.PathClassLoader
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

data class CsPlugin(
    val name: String,
    val internalName: String,
    val url: String,
    val version: Int,
    val hash: String,
    val lang: String,
    val description: String,
    val nsfw: Boolean,
    val iconUrl: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("internalName", internalName).put("url", url).put("version", version)
        .put("fileHash", hash).put("language", lang).put("description", description)
        .put("tvTypes", JSONArray(if (nsfw) listOf("NSFW") else emptyList<String>()))
        .put("iconUrl", iconUrl)

    companion object {
        fun from(json: JSONObject) = CsPlugin(
            name = json.getString("name"),
            internalName = json.getString("internalName"),
            url = json.getString("url"),
            version = json.optInt("version"),
            hash = json.optString("fileHash"),
            lang = json.optString("language"),
            description = json.optString("description"),
            nsfw = json.optJSONArray("tvTypes")?.toString()?.contains("\"NSFW\"") == true,
            iconUrl = json.optString("iconUrl").replace("%size%", "96").replace("%exact_size%", "96"),
        )
    }
}

/** Memasang dan memuat plugin .cs3 CloudStream. */
object CloudStreamPlugins {

    private class Loaded(val plugin: BasePlugin, val sources: List<CloudStreamSource>)

    private val loaded = mutableMapOf<String, Loaded>()
    val errors = ConcurrentHashMap<String, String>()

    private val client get() = Injekt.get<NetworkHelper>().client

    // Bisa diamati layar, supaya ikon muncul begitu toko selesai dimuat
    private val icons = mutableStateMapOf<String, String>()

    private fun iconPrefs() = Injekt.get<Application>().getSharedPreferences("cloudstream_icons", Context.MODE_PRIVATE)

    /** Alamat ikon plugin dari toko yang terakhir dimuat. */
    fun iconUrl(internalName: String): String? = icons[internalName] ?: iconPrefs().getString(internalName, null)

    private fun rememberIcon(plugin: CsPlugin) {
        if (!plugin.iconUrl.startsWith("http")) return
        icons[plugin.internalName] = plugin.iconUrl
        iconPrefs().edit().putString(plugin.internalName, plugin.iconUrl).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences("cloudstream_plugins", Context.MODE_PRIVATE)

    private fun file(context: Context, plugin: CsPlugin): File {
        val safeName = plugin.internalName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(context.filesDir, "cloudstream/$safeName-${plugin.version}.cs3")
    }

    fun installed(context: Context): List<CsPlugin> = prefs(context).all.values
        .mapNotNull { value -> runCatching { CsPlugin.from(JSONObject(value as String)) }.getOrNull() }
        .filter { file(context, it).exists() }

    private suspend fun download(url: String): ByteArray = withContext(Dispatchers.IO) {
        client.newCall(GET(url)).awaitSuccess().use { it.body.bytes() }
    }

    /** null kalau alamatnya bukan repo.json CloudStream. */
    suspend fun fetchRepo(url: String): List<CsPlugin>? = withContext(Dispatchers.IO) {
        val text = download(url).decodeToString().trim()
        val lists = runCatching { JSONObject(text).getJSONArray("pluginLists") }.getOrNull()
            ?: return@withContext null
        (0 until lists.length()).flatMap { index ->
            val plugins = JSONArray(download(lists.getString(index)).decodeToString())
            (0 until plugins.length())
                .map { plugins.getJSONObject(it) }
                // Status 0 berarti pembuatnya menandai plugin sedang mati
                .filter { it.optInt("status", 1) != 0 }
                .map { CsPlugin.from(it) }
                .onEach { rememberIcon(it) }
        }
    }

    suspend fun install(context: Context, plugin: CsPlugin) = withContext(Dispatchers.IO) {
        val bytes = download(plugin.url)
        if (plugin.hash.startsWith("sha256-")) {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val actual = "sha256-" + digest.joinToString("") { "%02x".format(it) }
            check(actual == plugin.hash) { "Berkas plugin rusak atau berubah (hash tidak cocok)" }
        }
        remove(context, plugin.internalName)
        val target = file(context, plugin)
        target.parentFile?.mkdirs()
        target.writeBytes(bytes)
        // Android 14 menolak memuat kode dari berkas yang masih bisa ditulisi
        target.setReadOnly()
        prefs(context).edit().putString(plugin.internalName, plugin.toJson().toString()).apply()
    }

    @Synchronized
    fun remove(context: Context, internalName: String) {
        val plugin = installed(context).firstOrNull { it.internalName == internalName } ?: return
        val target = file(context, plugin)
        val path = target.absolutePath
        loaded.remove(path)?.let { entry ->
            runCatching { entry.plugin.beforeUnload() }
            val providers = APIHolder.allProviders.filter { it.sourcePlugin == path }
            providers.forEach { APIHolder.removePluginMapping(it) }
            APIHolder.allProviders.removeAll(providers)
            extractorApis.removeAll(extractorApis.filter { it.sourcePlugin == path })
        }
        target.delete()
        errors.remove(internalName)
        prefs(context).edit().remove(internalName).apply()
    }

    @Synchronized
    fun load(context: Context, hideNsfw: Boolean): List<AnimeExtension> {
        val plugins = installed(context).filterNot { hideNsfw && it.nsfw }
        if (plugins.isEmpty()) return emptyList()
        setContext(context.applicationContext)
        app.baseClient = CloudStreamNetwork.client
        return plugins.map { info ->
            val sources = try {
                loadPlugin(context, file(context, info)).sources.also { errors.remove(info.internalName) }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "CloudStream plugin load error: ${info.internalName}" }
                errors[info.internalName] = e.toString()
                emptyList()
            }
            AnimeExtension(
                name = info.name,
                pkgName = "cs:${info.internalName}",
                versionName = info.version.toString(),
                versionCode = info.version.toLong(),
                signatureHash = "",
                isTrusted = true,
                sources = sources,
                isNsfw = info.nsfw,
            )
        }
    }

    private fun loadPlugin(context: Context, file: File): Loaded {
        val path = file.absolutePath
        loaded[path]?.let { return it }
        val manifest = ZipFile(file).use { zip ->
            val entry = checkNotNull(zip.getEntry("manifest.json")) { "manifest.json tidak ada" }
            JSONObject(zip.getInputStream(entry).readBytes().decodeToString())
        }
        val loader = PathClassLoader(path, context.classLoader)
        val plugin = loader.loadClass(manifest.getString("pluginClassName"))
            .getDeclaredConstructor()
            .newInstance() as BasePlugin
        plugin.filename = path
        if (plugin is Plugin) plugin.load(context.applicationContext) else plugin.load()
        val sources = APIHolder.allProviders
            .filter { it.sourcePlugin == path }
            .map { CloudStreamSource(it) }
        return Loaded(plugin, sources).also { loaded[path] = it }
    }
}
