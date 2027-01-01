package eu.kanade.tachiyomi.animeextension

import android.content.Context
import android.content.SharedPreferences
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.LongPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue

/**
 * Data anime untuk Backup, satu kelompok per berkas SharedPreferences. Unduhan tidak ikut karena file dan
 * id-nya hanya berlaku di perangkat ini.
 */
object AnimeBackup {
    private val FILES = listOf(
        "anime_library",
        "anime_history",
        "anime_progress",
        "anime_categories",
        "anime_updates",
        "anime_store",
        "anime_browse",
    )

    fun create(context: Context): List<BackupSourcePreferences> = FILES.mapNotNull { file ->
        val values = context.getSharedPreferences(file, Context.MODE_PRIVATE).all.mapNotNull { (key, value) ->
            when (value) {
                is String -> BackupPreference(key, StringPreferenceValue(value))
                is Long -> BackupPreference(key, LongPreferenceValue(value))
                is Set<*> -> BackupPreference(key, StringSetPreferenceValue(value.filterIsInstance<String>().toSet()))
                else -> null
            }
        }
        values.takeIf { it.isNotEmpty() }?.let { BackupSourcePreferences(file, it) }
    }

    /** Digabung dengan data yang sudah ada; tidak ada yang dihapus. */
    fun restore(context: Context, backup: List<BackupSourcePreferences>) {
        backup.filter { it.sourceKey in FILES }.forEach { group ->
            val preferences = context.getSharedPreferences(group.sourceKey, Context.MODE_PRIVATE)
            val editor = preferences.edit()
            group.prefs.forEach { (key, value) ->
                when (value) {
                    is StringPreferenceValue -> {
                        val merged = mergeText(preferences, group.sourceKey, key, value.value)
                        editor.putString(key, merged)
                    }
                    is LongPreferenceValue -> {
                        val current = preferences.getLong(key, 0L)
                        // -1 berarti sudah selesai ditonton, jadi selalu menang
                        val merged = if (current < 0 || value.value < 0) -1L else maxOf(current, value.value)
                        editor.putLong(key, merged)
                    }
                    is StringSetPreferenceValue -> {
                        val current = preferences.getStringSet(key, null).orEmpty()
                        editor.putStringSet(key, current + value.value)
                    }
                    else -> Unit
                }
            }
            editor.apply()
        }

        AnimeLibrary.refresh()
        WatchHistory.refresh()
        WatchProgress.refresh()
        AnimeCategories.refresh()
        AnimeUpdates.refresh()
        AnimeSourceFilter.refresh()
    }

    private fun mergeText(preferences: SharedPreferences, file: String, key: String, backup: String): String {
        val current = preferences.getString(key, null) ?: return backup
        return when {
            file == "anime_library" && key == "entries" ->
                mergeLists<SavedAnime>(preferences, key, backup) { all ->
                    all.distinctBy { it.sourceId to it.url }
                }
            file == "anime_history" && key == "entries" ->
                mergeLists<HistoryEntry>(preferences, key, backup) { all ->
                    all.sortedByDescending { it.watchedAt }
                        .distinctBy { Triple(it.anime.sourceId, it.anime.url, it.episodeName) }
                        .take(300)
                }
            file == "anime_updates" && key == "entries" ->
                mergeLists<AnimeUpdate>(preferences, key, backup) { all ->
                    all.sortedByDescending { it.foundAt }
                        .distinctBy { Triple(it.anime.sourceId, it.anime.url, it.foundAt) }
                        .take(100)
                }
            file == "anime_categories" && key == "names" ->
                mergeLists<String>(preferences, key, backup) { it.distinct() }
            // Nilai tunggal (kategori satu anime, URL toko): pilihan di perangkat ini dipertahankan
            else -> current
        }
    }

    private inline fun <reified T> mergeLists(
        preferences: SharedPreferences,
        key: String,
        backup: String,
        combine: (List<T>) -> List<T>,
    ): String {
        val restored = try {
            animeJson.decodeFromString<List<T>>(backup)
        } catch (e: IllegalArgumentException) {
            emptyList()
        }
        return animeJson.encodeToString(combine(preferences.readList<T>(key) + restored))
    }
}
