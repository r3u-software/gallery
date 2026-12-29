package com.example.gallery.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.gallery.android.ServerState

@Composable
private fun ScreenFrame(content: @Composable ColumnScope.() -> Unit) {
    val bg = MaterialTheme.colorScheme.background
    val glow = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
    // Each screen eases in: it fades up from a little below. Android's "remove animations" setting turns it off.
    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
    Surface(modifier = Modifier.fillMaxSize(), color = bg) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(glow, bg), endY = 900f))) {
            AnimatedVisibility(
                visibleState = shown,
                enter = fadeIn(tween(380, easing = FastOutSlowInEasing)) +
                    slideInVertically(tween(420, easing = FastOutSlowInEasing)) { it / 18 },
            ) {
                Column(
                    modifier = Modifier
                        .systemBarsPadding()
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    content = content,
                )
            }
        }
    }
}

/** Primary button: roomy, fully rounded, and it dips a little while pressed. */
@Composable
private fun AppButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, spring(dampingRatio = 0.6f, stiffness = 500f), label = "press")
    Button(
        onClick = onClick,
        interactionSource = source,
        modifier = modifier.heightIn(min = 52.dp).graphicsLayer { scaleX = scale; scaleY = scale },
        content = content,
    )
}

/** Secondary button, same feel as [AppButton]. */
@Composable
private fun AppOutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, spring(dampingRatio = 0.6f, stiffness = 500f), label = "press")
    OutlinedButton(
        onClick = onClick,
        interactionSource = source,
        modifier = modifier.heightIn(min = 52.dp).graphicsLayer { scaleX = scale; scaleY = scale },
        content = content,
    )
}

@Composable
private fun Title(text: String) = Text(
    text,
    style = MaterialTheme.typography.headlineSmall,
    fontWeight = FontWeight.SemiBold,
    textAlign = TextAlign.Center,
)

@Composable
private fun Body(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodyLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign = TextAlign.Center,
    modifier = Modifier.padding(top = 10.dp, bottom = 24.dp),
)

@Composable
private fun StatusPill(text: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        val pulse = rememberInfiniteTransition(label = "pulse")
        val ring by pulse.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart),
            label = "ring",
        )
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(18.dp)) {
            Box(
                Modifier
                    .size(9.dp)
                    .graphicsLayer { scaleX = 1f + ring * 1.1f; scaleY = 1f + ring * 1.1f }
                    .alpha((1f - ring) * 0.55f)
                    .clip(CircleShape)
                    .background(color),
            )
            Box(Modifier.size(9.dp).clip(CircleShape).background(color))
        }
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
fun PermissionScreen(onGrant: () -> Unit, onSettings: () -> Unit) = ScreenFrame {
    Title("Allow access to your photos")
    Body("ATD Link needs access to all your photos to show them on your computer. Choose “Allow all” when Android asks.")
    AppButton(onClick = onGrant, modifier = Modifier.fillMaxWidth()) { Text("Allow photo access") }
    Spacer(Modifier.height(10.dp))
    AppOutlinedButton(onClick = onSettings, modifier = Modifier.fillMaxWidth()) { Text("Open app settings") }
}

@Composable
fun PartialAccessScreen(onSettings: () -> Unit) = ScreenFrame {
    Title("Full photo access is required")
    Body("You allowed only some photos. ATD Link can’t show your whole library that way. Open settings, tap Photos and videos, and choose “Allow all”.")
    AppButton(onClick = onSettings, modifier = Modifier.fillMaxWidth()) { Text("Fix in settings") }
}

@Composable
fun NoScreenLockScreen(onSettings: () -> Unit) = ScreenFrame {
    Title("Set a screen lock first")
    Body("ATD Link shares your phone over Wi-Fi, so it only runs on phones protected by a PIN, pattern, password, or fingerprint. Set one up, then come back.")
    AppButton(onClick = onSettings, modifier = Modifier.fillMaxWidth()) { Text("Open security settings") }
}

@Composable
fun UnlockScreen(message: String?, onUnlock: () -> Unit) = ScreenFrame {
    Title("Unlock to continue")
    Body(message ?: "Confirm it’s you with your fingerprint, face, or passcode to start sharing.")
    AppButton(onClick = onUnlock, modifier = Modifier.fillMaxWidth()) { Text("Unlock") }
}

@Composable
fun StartingScreen() = ScreenFrame {
    CircularProgressIndicator()
    Spacer(Modifier.height(20.dp))
    Title("Starting server…")
}

@Composable
fun NoWifiScreen() = ScreenFrame {
    StatusPill("Not sharing", MaterialTheme.colorScheme.error)
    Spacer(Modifier.height(20.dp))
    Title("Connect to Wi-Fi")
    Body("Your computer and this phone must be on the same network: join your home Wi-Fi, or turn on this phone’s personal hotspot and connect your computer to it. ATD Link starts sharing as soon as it finds the network.")
}

@Composable
fun StoppedScreen(onRestart: () -> Unit) = ScreenFrame {
    StatusPill("Stopped", MaterialTheme.colorScheme.outline)
    Spacer(Modifier.height(20.dp))
    Title("Server stopped")
    Body("Nothing is shared while the server is stopped.")
    AppButton(onClick = onRestart, modifier = Modifier.fillMaxWidth()) { Text("Restart server") }
}

@Composable
fun FailedScreen(message: String) = ScreenFrame {
    StatusPill("Problem", MaterialTheme.colorScheme.error)
    Spacer(Modifier.height(20.dp))
    Title("Couldn’t start")
    Body(message)
}

@Composable
fun RunningScreen(
    state: ServerState.Running,
    onCopy: () -> Unit,
    onSettings: () -> Unit,
    onStop: () -> Unit,
    onReview: () -> Unit = {},
    onPair: () -> Unit = {},
    mirrorEnabled: Boolean = false,
    mirrorActive: Boolean = false,
    onMirror: () -> Unit = {},
    mirrorQuality: String? = null,
    onMirrorQuality: (String) -> Unit = {},
) = ScreenFrame {
    var showBackup by remember { mutableStateOf(false) }
    StatusPill("Running", Color(0xFF2E9E5B))
    Spacer(Modifier.height(20.dp))
    Title("ATD Link")
    Body("Pair your computer once, then it finds this phone by itself.")
    Body("Use it on your home Wi-Fi or your phone’s personal hotspot only. The connection is not encrypted, so avoid public or shared Wi-Fi.")

    Spacer(Modifier.height(18.dp))
    AppButton(onClick = onPair, modifier = Modifier.fillMaxWidth()) { Text("Activate pairing") }
    Spacer(Modifier.height(10.dp))
    AppOutlinedButton(onClick = onReview, modifier = Modifier.fillMaxWidth()) { Text("Swipe review") }
    Spacer(Modifier.height(10.dp))
    if (mirrorEnabled) {
        AppOutlinedButton(onClick = onMirror, modifier = Modifier.fillMaxWidth()) {
            Text(if (mirrorActive) "Stop screen mirror" else "Start screen mirror")
        }
        if (mirrorActive && mirrorQuality != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Quality", style = MaterialTheme.typography.bodySmall)
                listOf("low", "balanced", "high").forEach { level ->
                    TextButton(onClick = { onMirrorQuality(level) }) {
                        Text(
                            level.replaceFirstChar { it.uppercase() },
                            fontWeight = if (level == mirrorQuality) FontWeight.Bold else FontWeight.Normal,
                            color = if (level == mirrorQuality) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
    AppOutlinedButton(onClick = onSettings, modifier = Modifier.fillMaxWidth()) { Text("Features") }
    Spacer(Modifier.height(6.dp))
    TextButton(onClick = { showBackup = !showBackup }) {
        Text(if (showBackup) "Hide backup link" else "Backup: show link and QR code")
    }

    if (showBackup) {
        Body("On your computer, scan this code or type the link into your browser.")
        val qr = remember(state.url) { qrBitmap(state.url) }
        Image(
            bitmap = qr.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier
                .size(240.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color.White)
                .padding(10.dp)
                .semantics { contentDescription = "QR code for the gallery link" },
        )
        Spacer(Modifier.height(16.dp))
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                state.url,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        AppOutlinedButton(onClick = onCopy, modifier = Modifier.fillMaxWidth()) { Text("Copy link") }
    }

    Spacer(Modifier.height(10.dp))
    AppOutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) { Text("Stop server") }

    Text(
        "Starts automatically when you open the app.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 18.dp),
    )
}

// ---------------------------------------------------------------- Phase 1: settings

data class FeatureRow(
    val feature: com.example.gallery.server.Feature,
    val title: String,
    val subtitle: String,
    val enabled: Boolean,
    val problem: String?,
    val fixLabel: String?,
)

@Composable
fun SettingsScreen(
    rows: List<FeatureRow>,
    ringing: Boolean,
    onToggle: (FeatureRow, Boolean) -> Unit,
    onFix: (FeatureRow) -> Unit,
    onStopRinging: () -> Unit,
    onBack: () -> Unit,
    lockMinutes: Int = 5,
    onLockMinutes: (Int) -> Unit = {},
    blockCapture: Boolean = true,
    onBlockCapture: (Boolean) -> Unit = {},
    idleMinutes: Int = 30,
    onIdleMinutes: (Int) -> Unit = {},
) = ScreenFrame {
    Title("What your computer can use")
    Body("Switch on only what you need. Your computer can only reach what you switch on, and only after it is paired.")
    rows.forEach { row ->
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(row.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(row.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = row.enabled, onCheckedChange = { onToggle(row, it) })
                }
                if (row.enabled && row.feature == com.example.gallery.server.Feature.AUTO_DISCONNECT) {
                    Spacer(Modifier.height(8.dp))
                    Text("Disconnect after being idle for", style = MaterialTheme.typography.bodySmall)
                    Row {
                        com.example.gallery.android.IdlePrefs.CHOICES.forEach { m ->
                            TextButton(onClick = { onIdleMinutes(m) }) {
                                Text(if (m == idleMinutes) "• $m min" else "$m min", fontWeight = if (m == idleMinutes) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                }
                if (row.enabled && row.feature == com.example.gallery.server.Feature.IDLE_LOCK) {
                    Spacer(Modifier.height(8.dp))
                    Text("Lock after", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row {
                        com.example.gallery.android.IdleLockPrefs.CHOICES.forEach { m ->
                            TextButton(onClick = { onLockMinutes(m) }) {
                                Text(
                                    "$m min",
                                    fontWeight = if (m == lockMinutes) FontWeight.Bold else FontWeight.Normal,
                                    color = if (m == lockMinutes) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (row.enabled && row.problem != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(row.problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    if (row.fixLabel != null) {
                        TextButton(onClick = { onFix(row) }) { Text(row.fixLabel) }
                    }
                }
            }
        }
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Block screenshots and screen recording", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "This app shows black in screenshots, recordings and the recent-apps preview",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = blockCapture, onCheckedChange = onBlockCapture)
        }
    }
    if (ringing) {
        AppButton(onClick = onStopRinging, modifier = Modifier.fillMaxWidth()) { Text("Stop ringing") }
        Spacer(Modifier.height(10.dp))
    }
    AppButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Done") }
}
