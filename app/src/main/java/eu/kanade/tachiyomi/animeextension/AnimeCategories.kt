package eu.kanade.tachiyomi.animeextension

import androidx.compose.material3.AlertDialog
import android.content.Context
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.Json

/** Kategori pustaka anime; satu anime paling banyak punya satu kategori. */
object AnimeCategories {
    private var version by mutableIntStateOf(0)

    private fun preferences(context: Context) =
        context.getSharedPreferences("anime_categories", Context.MODE_PRIVATE)

    fun refresh() {
        version++
    }

    private fun key(anime: SavedAnime) = "of|${anime.sourceId}|${anime.url}"

    fun all(context: Context): List<String> {
        version
        return preferences(context).readList("names")
    }

    fun of(context: Context, anime: SavedAnime): String? {
        version
        return preferences(context).getString(key(anime), null)?.takeIf { it in all(context) }
    }

    private fun write(context: Context, names: List<String>) {
        preferences(context).edit().putString("names", Json.encodeToString(names)).apply()
        version++
    }

    fun add(context: Context, name: String) = write(context, (all(context) + name.trim()).distinct())

    fun delete(context: Context, name: String) {
        val editor = preferences(context).edit()
        preferences(context).all.filter { it.key.startsWith("of|") && it.value == name }
            .forEach { editor.remove(it.key) }
        editor.apply()
        write(context, all(context) - name)
    }

    fun rename(context: Context, old: String, new: String) {
        val name = new.trim()
        if (name.isEmpty() || name in all(context)) return
        val editor = preferences(context).edit()
        preferences(context).all.filter { it.key.startsWith("of|") && it.value == old }
            .forEach { editor.putString(it.key, name) }
        editor.apply()
        write(context, all(context).map { if (it == old) name else it })
    }

    fun assign(context: Context, anime: SavedAnime, name: String?) {
        preferences(context).edit().putString(key(anime), name).apply()
        version++
    }
}

@Composable
fun AnimeCategoriesPage(contentPadding: PaddingValues) {
    val context = LocalContext.current
    var input by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var newName by remember { mutableStateOf("") }
    LazyColumn(contentPadding = contentPadding) {
        item {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Nama kategori") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    enabled = input.isNotBlank(),
                    onClick = {
                        AnimeCategories.add(context, input)
                        input = ""
                    },
                ) { Text("Tambah") }
            }
        }
        items(AnimeCategories.all(context)) { name ->
            ListItem(
                modifier = Modifier.fillMaxWidth(),
                headlineContent = { Text(name) },
                trailingContent = {
                    Row {
                        TextButton(
                            onClick = {
                                newName = name
                                renaming = name
                            },
                        ) { Text("Ubah") }
                        TextButton(onClick = { deleting = name }) { Text("Hapus") }
                    }
                },
            )
        }
    }

    renaming?.let { old ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Ubah nama kategori") },
            text = { OutlinedTextField(value = newName, onValueChange = { newName = it }, singleLine = true) },
            confirmButton = {
                TextButton(
                    onClick = {
                        AnimeCategories.rename(context, old, newName)
                        renaming = null
                    },
                ) { Text("Simpan") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Batal") } },
        )
    }
    deleting?.let { name ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Hapus kategori $name?") },
            text = { Text("Animenya tetap ada di pustaka.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        AnimeCategories.delete(context, name)
                        deleting = null
                    },
                ) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Batal") } },
        )
    }
}
