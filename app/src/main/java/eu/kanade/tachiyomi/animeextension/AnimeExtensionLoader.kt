package eu.kanade.tachiyomi.animeextension

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.data.dalvik.DelegateLastClassLoaderCompat
import mihon.domain.extension.model.ContentWarning
import tachiyomi.core.common.util.system.logcat

data class AnimeExtension(
    val name: String,
    val pkgName: String,
    val versionName: String,
    val versionCode: Long,
    val signatureHash: String,
    val isTrusted: Boolean,
    // Kosong selama ekstensi belum dipercaya
    val sources: List<AnimeSource>,
    val isNsfw: Boolean,
)

/** Memuat ekstensi anime yang terpasang di perangkat. Kode ekstensi hanya dijalankan jika tepercaya. */
object AnimeExtensionLoader {

    private const val FEATURE = "tachiyomi.animeextension"
    private const val METADATA_CLASS = "tachiyomi.animeextension.class"
    private const val METADATA_NSFW = "tachiyomi.animeextension.nsfw"
    private const val METADATA_LIB = "aniyomix.extensionLib"
    private val SUPPORTED_LIB_VERSIONS = listOf(14, 16, 17)

    @Suppress("DEPRECATION")
    private val FLAGS = PackageManager.GET_CONFIGURATIONS or
        PackageManager.GET_META_DATA or
        PackageManager.GET_SIGNATURES or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    private val lock = Mutex()

    // null selama ekstensi belum pernah dimuat
    private var httpSources: Map<Long, AnimeHttpSource>? = null

    suspend fun load(context: Context): List<AnimeExtension> = lock.withLock { scan(context) }

    /** Memuat ekstensi dulu kalau perlu, karena sampul bisa diminta sebelum layar anime siap. */
    suspend fun httpSource(context: Context, id: Long): AnimeHttpSource? = lock.withLock {
        if (httpSources == null) scan(context)
        httpSources?.get(id)
    }

    private suspend fun scan(context: Context): List<AnimeExtension> = withContext(Dispatchers.IO) {
        val stores = context.appGraph.extensionStoreRepository.getAllAsFlow().first()
        val trustExtension = context.appGraph.trustExtension
        val preferences = context.appGraph.sourcePreferences
        val hideNsfw = preferences.applyContentWarningsToInstalled.get() &&
            ContentWarning.NSFW !in preferences.enabledContentWarnings.get()

        @Suppress("DEPRECATION")
        val packages = context.packageManager.getInstalledPackages(FLAGS)

        packages
            .filter { pkg -> pkg.reqFeatures.orEmpty().any { it.name == FEATURE } }
            .mapNotNull { pkg ->
                val signatures = ExtensionLoader.getSignatures(pkg).orEmpty()
                if (signatures.isEmpty()) return@mapNotNull null
                loadOne(context, pkg, signatures.last(), trustExtension.isTrusted(pkg, signatures, stores), hideNsfw)
            }
    }.also { extensions ->
        httpSources = extensions.flatMap { it.sources }.filterIsInstance<AnimeHttpSource>().associateBy { it.id }
    }

    private fun loadOne(
        context: Context,
        pkg: PackageInfo,
        signatureHash: String,
        isTrusted: Boolean,
        hideNsfw: Boolean,
    ): AnimeExtension? {
        val appInfo = pkg.applicationInfo ?: return null
        val metaData = appInfo.metaData ?: return null
        val versionName = pkg.versionName ?: return null
        val libVersion = metaData.getInt(METADATA_LIB).takeUnless { it == 0 }
            ?: versionName.substringBeforeLast('.').toIntOrNull()
        if (libVersion !in SUPPORTED_LIB_VERSIONS) return null
        if (hideNsfw && metaData.getInt(METADATA_NSFW) == 1) return null

        val sources = if (!isTrusted) {
            emptyList()
        } else {
            try {
                val classLoader = DelegateLastClassLoaderCompat(appInfo.sourceDir, null, context.classLoader)
                metaData.getString(METADATA_CLASS).orEmpty()
                    .split(";")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .flatMap {
                        val className = if (it.startsWith(".")) pkg.packageName + it else it
                        val instance = Class.forName(className, false, classLoader)
                            .getDeclaredConstructor()
                            .newInstance()
                        when (instance) {
                            is AnimeSource -> listOf(instance)
                            is AnimeSourceFactory -> instance.createSources()
                            else -> error("Unknown source class: $className")
                        }
                    }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Anime extension load error: ${pkg.packageName}" }
                return null
            }
        }

        return AnimeExtension(
            name = context.packageManager.getApplicationLabel(appInfo).toString(),
            pkgName = pkg.packageName,
            versionName = versionName,
            versionCode = PackageInfoCompat.getLongVersionCode(pkg),
            signatureHash = signatureHash,
            isTrusted = isTrusted,
            sources = sources,
            isNsfw = metaData.getInt(METADATA_NSFW) == 1,
        )
    }
}
