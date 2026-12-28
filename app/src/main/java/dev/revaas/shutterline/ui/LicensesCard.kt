package dev.revaas.shutterline.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Notices for the libraries that open HEIC photos, as their licence requires. */
@Composable
fun LicensesCard() {
    var shown by remember { mutableStateOf<String?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Open-source licences", style = MaterialTheme.typography.titleMedium)
            Text(
                "HEIC photos are opened with libheif 1.23.7 (© Dirk Farin and contributors) and libde265 1.1.3 " +
                    "(© struktur AG, Dirk Farin), used under the GNU Lesser General Public License, version 3. " +
                    "Source code: github.com/strukturag. Build instructions: github.com/ReVaas/shutterline.",
                style = MaterialTheme.typography.bodySmall,
            )
            for (library in listOf("libheif", "libde265")) TextButton(onClick = { shown = library }) { Text("$library licence") }
        }
    }
    shown?.let { library ->
        val context = LocalContext.current
        val lines = remember(library) { context.assets.open("licenses/$library.txt").bufferedReader().use { it.readLines() } }
        AlertDialog(
            onDismissRequest = { shown = null },
            confirmButton = { TextButton(onClick = { shown = null }) { Text("Close") } },
            title = { Text(library) },
            text = { LazyColumn(Modifier.heightIn(max = 480.dp)) { items(lines) { Text(it, style = MaterialTheme.typography.bodySmall) } } },
        )
    }
}
