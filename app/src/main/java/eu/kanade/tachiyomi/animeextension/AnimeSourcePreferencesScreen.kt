package eu.kanade.tachiyomi.animeextension

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.sourcePreferences
import eu.kanade.tachiyomi.ui.browse.extension.details.ExtensionPreferences
import eu.kanade.tachiyomi.ui.browse.extension.details.ExtensionPreferencesScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AnimeSourcePreferencesScreen(sourceId: Long) {
    val context = LocalContext.current
    ExtensionPreferencesScreen {
        val source = AnimeExtensionLoader.load(context)
            .flatMap { it.sources }
            .firstOrNull { it.id == sourceId }
        val configurable = source as? ConfigurableAnimeSource
        val sharedPreferences = configurable?.let {
            withContext(Dispatchers.IO) { it.sourcePreferences().apply { all } }
        }
        val title = source?.let { "${it.name} (${it.lang.uppercase()})" }.orEmpty()
        ExtensionPreferences(title, sharedPreferences) { configurable?.setupPreferenceScreen(it) }
    }
}
