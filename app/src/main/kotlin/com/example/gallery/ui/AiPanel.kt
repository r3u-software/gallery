package com.example.gallery.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.gallery.android.AiIndexHub
import com.example.gallery.android.AiPrefs
import com.example.gallery.android.AiScheduler
import com.example.gallery.android.PhotoIndexDb
import com.example.gallery.android.PhotoIndexer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The part of the Features screen under the Ask AI switch: progress, the charger rule, and which albums are analysed. */
@Composable
fun AiSettingsPanel() {
    val context = LocalContext.current
    val prefs = remember { AiPrefs(context) }
    var progress by remember { mutableStateOf(0 to 0) }
    var albums by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var chargingOnly by remember { mutableStateOf(prefs.onlyWhileCharging) }
    var policyTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(policyTick) {
        while (true) {
            val (p, a) = withContext(Dispatchers.IO) { PhotoIndexer.measure(context) }
            progress = p
            albums = a
            delay(4000)
        }
    }

    val (indexed, total) = progress
    val policy = remember(policyTick) { prefs.policy() }
    Spacer(Modifier.height(10.dp))
    Text(
        "Analysed $indexed of $total photos" + when {
            AiIndexHub.running -> " (working now)"
            indexed < total && chargingOnly -> " (continues while charging)"
            else -> ""
        },
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
    )
    Spacer(Modifier.height(6.dp))
    LinearProgressIndicator(progress = { if (total == 0) 0f else indexed.toFloat() / total }, modifier = Modifier.fillMaxWidth())
    Text(
        "Done on this phone with built-in models. Nothing is sent anywhere. This is search by labels and text found in photos, not a chat.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )

    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Only while charging", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = chargingOnly, onCheckedChange = {
            chargingOnly = it
            prefs.onlyWhileCharging = it
            AiScheduler.kick(context, replace = true)
        })
    }

    Text("Albums to analyse", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
    Text(
        "Albums that usually hold payments or scanned documents (GCash, CamScanner and similar) start unticked.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        albums.forEach { (name, count) ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = policy.isIndexed(name), onCheckedChange = {
                    prefs.setAlbum(name, it)
                    policyTick++
                    AiScheduler.kick(context, replace = true)
                })
                Text("$name ($count)", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    TextButton(onClick = {
        PhotoIndexDb(context).clear()
        policyTick++
        AiScheduler.kick(context, replace = true)
    }) { Text("Erase analysis and start again") }
}
