package com.example.gallery.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gallery.android.PairedBrowser
import com.example.gallery.android.PairingHub
import com.example.gallery.android.PinResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Activate pairing: shows a PIN to type on the laptop's ATD Link page, and lists the browsers already paired,
 * each with an Unpair button.
 */
@Composable
fun PairingFlow(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onClose)

    var pin by remember { mutableStateOf<PinResult?>(null) }
    var loading by remember { mutableStateOf(true) }
    var browsers by remember { mutableStateOf<List<PairedBrowser>>(PairingHub.browsers) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var busyHash by remember { mutableStateOf<String?>(null) }

    fun requestPin() {
        scope.launch {
            loading = true
            pin = withContext(Dispatchers.IO) {
                val result = PairingHub.requestPin(context)
                if (result is PinResult.Ok) PairingHub.refresh(context)
                result
            }
            browsers = PairingHub.browsers
            loading = false
        }
    }

    LaunchedEffect(Unit) {
        if (PairingHub.configured()) requestPin() else loading = false
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    // While a PIN is showing, keep checking for the browser that uses it.
    LaunchedEffect(pin) {
        if (pin !is PinResult.Ok) return@LaunchedEffect
        while (true) {
            delay(5000)
            withContext(Dispatchers.IO) { PairingHub.refresh(context) }
            browsers = PairingHub.browsers
        }
    }

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Activate pairing",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onClose) { Text("Close") }
            }
            Text(
                "On your computer, open the ATD Link pairing page below and type this PIN. You only do this once per browser.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
            )
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        PAIRING_PAGE_URL,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm.setPrimaryClip(ClipData.newPlainText("ATD Link pairing page", PAIRING_PAGE_URL))
                            Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
                        },
                    ) { Text("Copy") }
                }
            }
            Spacer(Modifier.height(14.dp))

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    when {
                        !PairingHub.configured() -> Text(
                            "This version was built without the pairing script address. Add the two pairing secrets on GitHub and install a new release.",
                            textAlign = TextAlign.Center,
                        )
                        loading -> CircularProgressIndicator()
                        else -> PinCard(pin, now)
                    }
                    if (PairingHub.configured() && !loading) {
                        Spacer(Modifier.height(14.dp))
                        OutlinedButton(onClick = { requestPin() }) { Text("New PIN") }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            Text("Paired browsers", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            if (browsers.isEmpty()) {
                Text("None yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    browsers.forEach { b ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 1.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(b.label.ifBlank { "Browser" }, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "Paired ${shortDate(b.pairedAt)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(
                                    enabled = busyHash != b.keyHash,
                                    onClick = {
                                        scope.launch {
                                            busyHash = b.keyHash
                                            withContext(Dispatchers.IO) { PairingHub.unpair(context, b.keyHash) }
                                            browsers = PairingHub.browsers
                                            busyHash = null
                                        }
                                    },
                                ) { Text("Unpair", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Done") }
        }
    }
}

@Composable
private fun PinCard(pin: PinResult?, now: Long) {
    when (pin) {
        is PinResult.Ok -> {
            val left = ((pin.expiresAtMs - now) / 1000).coerceAtLeast(0)
            Text(
                pin.pin.chunked(3).joinToString(" "),
                fontSize = 44.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 4.sp,
            )
            Text(
                if (left > 0) "Expires in ${left / 60}:${(left % 60).toString().padStart(2, '0')}" else "Expired. Tap New PIN.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        is PinResult.Failed -> Text(
            when (pin.reason) {
                "offline" -> "Could not reach the pairing service. Check your internet connection."
                "not_registered" -> "The phone has not registered with the pairing service yet. Wait a moment and tap New PIN."
                else -> "Could not get a PIN (${pin.reason})."
            },
            textAlign = TextAlign.Center,
        )
        null -> Unit
    }
}

private fun shortDate(iso: String): String = iso.take(10).ifBlank { "recently" }

/** Where the laptop types the PIN. It is a page on the project's GitHub Pages site, not on the phone. */
private const val PAIRING_PAGE_URL = "https://r3u-software.github.io/gallery/pair.html"
