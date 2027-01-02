package eu.kanade.presentation.browse.components

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri

private fun history(context: Context) = context.getSharedPreferences("search_history", Context.MODE_PRIVATE)

fun addSearch(context: Context, kind: String, query: String) {
    val text = query.trim().replace('\n', ' ')
    if (text.isEmpty()) return
    val old = history(context).getString(kind, "").orEmpty().split('\n')
    val new = (listOf(text) + old.filter { it.isNotBlank() && it != text }).take(10)
    history(context).edit().putString(kind, new.joinToString("\n")).apply()
}

@Composable
fun SearchHistoryRow(kind: String, onPick: (String) -> Unit) {
    val context = LocalContext.current
    var items by remember {
        mutableStateOf(history(context).getString(kind, "").orEmpty().split('\n').filter { it.isNotBlank() })
    }
    if (items.isEmpty()) return
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(items) { AssistChip(onClick = { onPick(it) }, label = { Text(it, maxLines = 1) }) }
        item {
            TextButton(
                onClick = {
                    history(context).edit().remove(kind).apply()
                    items = emptyList()
                },
            ) { Text("Hapus riwayat") }
        }
    }
}

/** Pilih beberapa ekstensi; dialog hapus Android dibuka satu per satu. */
@Composable
fun UninstallMany(
    show: Boolean,
    extensions: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    removeDirect: (String) -> Boolean,
) {
    var queue by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var next by remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        queue = ArrayList(queue.drop(1))
        next++
    }
    LaunchedEffect(next) {
        if (next == 0) return@LaunchedEffect
        // Yang tidak butuh dialog Android langsung dihapus
        var rest: List<String> = queue
        while (rest.isNotEmpty() && removeDirect(rest.first())) rest = rest.drop(1)
        queue = ArrayList(rest)
        rest.firstOrNull()?.let {
            launcher.launch(Intent(Intent.ACTION_DELETE, "package:$it".toUri()))
        }
    }
    if (!show) return
    var picked by remember { mutableStateOf(emptySet<String>()) }
    val all = extensions.map { it.first }.toSet()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Hapus ekstensi") },
        text = {
            Column {
                TextButton(onClick = { picked = if (picked == all) emptySet() else all }) { Text("Pilih semua") }
                LazyColumn {
                    items(extensions) { (pkg, name) ->
                        val toggle = { picked = if (pkg in picked) picked - pkg else picked + pkg }
                        Row(
                            Modifier.fillMaxWidth().clickable(onClick = toggle),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = pkg in picked, onCheckedChange = { toggle() })
                            Text(name)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = picked.isNotEmpty(),
                onClick = {
                    queue = ArrayList(picked)
                    next++
                    onDismiss()
                },
            ) { Text("Hapus (${picked.size})") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } },
    )
}
